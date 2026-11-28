package com.trimail

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.trimail.domain.repository.SettingsRepository
import com.trimail.sync.ImapIdleService
import com.trimail.sync.NotificationHelper
import com.trimail.sync.SyncScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class TriMailApp : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var notifier: NotificationHelper
    @Inject lateinit var scheduler: SyncScheduler
    @Inject lateinit var settings: SettingsRepository

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        notifier.createChannels()
        scheduler.schedulePeriodic()
        appScope.launch {
            settings.settings.map { it.imapIdle }.distinctUntilChanged().collect { on ->
                runCatching {
                    if (on) ImapIdleService.start(this@TriMailApp) else ImapIdleService.stop(this@TriMailApp)
                }
            }
        }
    }
}
