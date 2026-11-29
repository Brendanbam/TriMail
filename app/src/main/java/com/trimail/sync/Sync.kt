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

    fun syncNow() {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(network)
            .build()
        wm.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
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

    suspend fun run(): List<String> = mutex.withLock {
        // Push queued changes first so the sync below doesn't overwrite them with stale server state.
        runCatching { repo.replayPending() }
        val summary = repo.syncAll()
        val accountList = accounts.getAccounts()
        val s = settings.current()
        if (s.notifications) notifier.notifyNew(summary.newMessages, accountList)
        accountList.filter { it.needsReauth }.forEach { notifier.notifyReauth(it) }
        runCatching { maybeAutoClean() }
        widget.refresh(syncFinished = true)
        summary.errors
    }

    /** Runs Auto-Clean at most once every ~20 hours, right after a successful sync. */
    private suspend fun maybeAutoClean() {
        val s = settings.current()
        if (!s.autoClean.enabled) return
        val now = System.currentTimeMillis()
        if (now - s.lastAutoClean < 20L * 60 * 60 * 1000) return
        val plan = repo.planAutoClean(s.autoClean)
        val cleaned = repo.executeAutoClean(plan)
        settings.setLastAutoClean(now)
        if (cleaned > 0 && s.notifications) notifier.notifyCleaned(cleaned, plan.byCategory)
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
    suspend fun cleanNow(): Int = mutex.withLock {
        val s = settings.current()
        val n = repo.executeAutoClean(repo.planAutoClean(s.autoClean))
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
        coordinator.run()
        runCatching { coordinator.backfill() }
        Result.success()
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
