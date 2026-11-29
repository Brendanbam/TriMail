package com.trimail.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.trimail.domain.repository.SettingsRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BootEntryPoint {
    fun settings(): SettingsRepository
    fun scheduler(): SyncScheduler
}

/** Restarts Yahoo push after a reboot (boot is one of the moments Android allows it) and re-arms sync. */
class BootReceiver : BroadcastReceiver() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, BootEntryPoint::class.java)
        val pending = goAsync()
        scope.launch {
            try {
                ep.scheduler().schedulePeriodic()
                if (ep.settings().current().imapIdle) runCatching { ImapIdleService.start(context.applicationContext) }
            } finally {
                pending.finish()
            }
        }
    }
}
