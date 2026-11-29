package com.trimail.sync

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.trimail.R
import com.trimail.data.local.TriMailDatabase
import com.trimail.data.remote.yahoo.YahooImapProvider
import com.trimail.domain.model.AccountType
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.mail.Store

/**
 * Optional near-instant Yahoo delivery via IMAP IDLE. Runs as a low-priority foreground service
 * (Gmail has no IMAP IDLE over the REST API, so Gmail relies on the 15-minute WorkManager sync).
 */
@AndroidEntryPoint
class ImapIdleService : Service() {

    @Inject lateinit var db: TriMailDatabase
    @Inject lateinit var yahoo: YahooImapProvider
    @Inject lateinit var coordinator: SyncCoordinator

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = mutableListOf<Job>()
    private val stores = mutableListOf<Store>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = NotificationCompat.Builder(this, NotificationHelper.CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Push sync active")
            .setContentText("Listening for new Yahoo mail")
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build()
        val started = runCatching {
            ServiceCompat.startForeground(
                this, 4711, n,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        }.isSuccess
        if (!started) {
            // Android refused (app in background): fall back to the 15-minute sync and try again on next app open.
            stopSelf()
            return START_NOT_STICKY
        }
        if (jobs.isEmpty()) startIdling()
        // Not sticky: a system restart from the background isn't allowed to go foreground and would crash.
        return START_NOT_STICKY
    }

    private fun startIdling() {
        scope.launch {
            val yahooAccounts = db.accountDao().getAll().filter { it.type == AccountType.YAHOO.name }
            if (yahooAccounts.isEmpty()) { stopSelf(); return@launch }
            yahooAccounts.forEach { account ->
                jobs += scope.launch {
                    var backoff = 15_000L
                    while (isActive) {
                        val started = System.currentTimeMillis()
                        try {
                            yahoo.idleOnce(
                                account,
                                onStore = { synchronized(stores) { stores += it } },
                                onDone = { synchronized(stores) { stores -= it } },
                            ) { requestSync() }
                            backoff = 15_000L
                            // Never reconnect in a tight loop if the server keeps ending IDLE straight away.
                            val elapsed = System.currentTimeMillis() - started
                            if (elapsed < 5_000) delay(5_000 - elapsed)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            delay(backoff)
                            backoff = (backoff * 2).coerceAtMost(15 * 60_000L)
                        }
                    }
                }
            }
        }
    }

    /** Coalesces bursts of "new mail" pushes into one sync at a time (plus one queued). */
    private val syncRequests = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var syncLoop: Job? = null

    private fun requestSync() {
        if (syncLoop == null) synchronized(this) {
            if (syncLoop == null) syncLoop = scope.launch {
                for (r in syncRequests) runCatching { coordinator.run() }
            }
        }
        syncRequests.trySend(Unit)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 limits dataSync services to ~6h/day; WorkManager keeps syncing afterwards.
        stopSelf()
    }

    override fun onDestroy() {
        synchronized(stores) { stores.forEach { runCatching { it.close() } } }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, ImapIdleService::class.java))

        fun stop(context: Context) {
            context.stopService(Intent(context, ImapIdleService::class.java))
        }
    }
}
