package com.example

import android.app.Application
import com.example.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AmpleAutoPilotApplication : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // Lightweight, non-blocking startup sync of WorkManager periodic maintenance
        appScope.launch {
            runCatching {
                val settings = container.settingsRepository.getSettingsSnapshot()
                container.maintenanceScheduler.syncPeriodicMaintenance(settings.autoMaintenanceEnabled)
            }
        }
    }
}
