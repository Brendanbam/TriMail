package com.trimail.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.trimail.domain.repository.AccountRepository
import com.trimail.domain.repository.MailRepository
import com.trimail.domain.repository.SettingsRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SyncScheduler @Inject constructor(@ApplicationContext private val context: Context) {
    private val wm get() = WorkManager.getInstance(context)
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedulePeriodic() {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(network)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** Sync as soon as there's a connection. KEEP: a second tap never cancels a sync that's already running. */
    fun syncNow() {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(network)
            .build()
        wm.enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
    }

    /** Retries queued server changes shortly, once online (kept separate so it can't cancel a running sync). */
    fun scheduleRetry() {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(network)
            .setInitialDelay(30, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniqueWork(RETRY, ExistingWorkPolicy.KEEP, req)
    }

    /** Redraws the widget after the refresh button's hourglass would have expired (covers offline taps). */
    fun scheduleWidgetTimeout() {
        val req = OneTimeWorkRequestBuilder<com.trimail.widget.WidgetTimeoutWorker>()
            .setInitialDelay(com.trimail.widget.WidgetSyncState.MAX_MS + 2_000, TimeUnit.MILLISECONDS)
            .build()
        wm.enqueueUniqueWork(WIDGET_TIMEOUT, ExistingWorkPolicy.REPLACE, req)
    }

    fun scheduleSnooze(key: String, until: Long) {
        val delay = (until - System.currentTimeMillis()).coerceAtLeast(0)
        val req = OneTimeWorkRequestBuilder<SnoozeWorker>()
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(SnoozeWorker.KEY to key))
            .build()
        wm.enqueueUniqueWork("snooze_$key", ExistingWorkPolicy.REPLACE, req)
    }

    fun cancelSnooze(key: String) {
        wm.cancelUniqueWork("snooze_$key")
    }

    companion object {
        const val PERIODIC = "trimail_periodic_sync"
        const val NOW = "trimail_sync_now"
        const val RETRY = "trimail_retry"
        const val WIDGET_TIMEOUT = "trimail_widget_timeout"
    }
}

/** Serialises syncs coming from WorkManager, pull-to-refresh and IMAP IDLE. */
@Singleton
class SyncCoordinator @Inject constructor(
    private val repo: MailRepository,
    private val accounts: AccountRepository,
    private val settings: SettingsRepository,
    private val notifier: NotificationHelper,
    private val widget: com.trimail.widget.WidgetUpdater,
) {
    private val mutex = Mutex()
    private val _syncing = MutableStateFlow(false)
    val syncing = _syncing.asStateFlow()

    suspend fun run(): List<String> = mutex.withLock {
        _syncing.value = true
        try {
            widget.syncStarted()
            runLocked()
        } finally {
            // Clears the spinner even if the sync failed.
            _syncing.value = false
            widget.refresh(syncFinished = true)
        }
    }

    private suspend fun runLocked(autoClean: Boolean = true): List<String> {
        // Reconcile server flags first (especially protection from cleanup); repository overlays unresolved user intents.
        val summary = repo.syncAll()
        repo.replayPending()
        val accountList = accounts.getAccounts()
        val s = settings.current()
        when (s.notifyMode) {
            com.trimail.domain.model.NotifyMode.ALL -> notifier.notifyNew(summary.newMessages, accountList)
            com.trimail.domain.model.NotifyMode.IMPORTANT -> notifier.notifyNew(
                summary.newMessages.filter { com.trimail.domain.classify.NotifyFilter.reason(it) != null }, accountList,
            )
            com.trimail.domain.model.NotifyMode.OFF -> Unit
        }
        accountList.filter { it.needsReauth }.forEach { notifier.notifyReauth(it) }
        if (autoClean) try { maybeAutoClean() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        return summary.errors
    }

    /** Runs Auto-Clean at most once every ~20 hours, right after a successful sync. */
    private suspend fun maybeAutoClean() {
        val s = settings.current()
        if (!s.autoClean.enabled) return
        val now = System.currentTimeMillis()
        if (now - s.lastAutoClean < 20L * 60 * 60 * 1000) return
        val plan = repo.planAutoClean(s.autoClean).copy(automatic = true)
        val cleaned = repo.executeAutoClean(plan)
        settings.setLastAutoClean(now)
        // A tidy-up summary isn't worth interrupting for in "Important only" mode.
        if (cleaned > 0 && s.notifyMode == com.trimail.domain.model.NotifyMode.ALL) notifier.notifyCleaned(cleaned, plan.byCategory)
    }

    private val backfillMutex = Mutex()

    /**
     * Older-mail download. Separate lock from [run], so pull-to-refresh never waits behind it.
     * Called by the background worker only.
     */
    suspend fun backfill() = backfillMutex.withLock {
        if (repo.backfillAll() > 0) widget.refresh()
    }

    /** Manual "Clean now" from the Auto-Clean screen. */
    suspend fun cleanNow(confirmedPlan: com.trimail.domain.model.CleanPlan): Int = mutex.withLock {
        runLocked(autoClean = false)
        val n = repo.executeAutoClean(confirmedPlan)
        settings.setLastAutoClean(System.currentTimeMillis())
        n
    }
}

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val coordinator: SyncCoordinator,
    private val widget: com.trimail.widget.WidgetUpdater,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result = try {
        val errors = coordinator.run()
        coordinator.backfill()
        if (errors.isNotEmpty() && runAttemptCount < 3) Result.retry()
        else if (errors.isNotEmpty()) Result.failure()
        else Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) {
        widget.refresh(syncFinished = true)
        throw e
    } catch (e: Exception) {
        widget.refresh(syncFinished = true)
        if (runAttemptCount < 3) Result.retry() else Result.failure()
    }
}

@HiltWorker
class SnoozeWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repo: MailRepository,
    private val accounts: AccountRepository,
    private val notifier: NotificationHelper,
    private val widget: com.trimail.widget.WidgetUpdater,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val key = inputData.getString(KEY) ?: return Result.success()
        val msg = repo.getMessage(key) ?: return Result.success()
        if (msg.snoozedUntil == null) return Result.success()
        repo.unsnooze(key)
        repo.getMessage(key)?.let { notifier.notifyNew(listOf(it), accounts.getAccounts(), snoozed = true) }
        widget.refresh()
        return Result.success()
    }

    companion object { const val KEY = "key" }
}
