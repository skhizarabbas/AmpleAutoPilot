package com.example.di

import android.content.Context
import com.example.data.local.datastore.UserPreferencesDataStore
import com.example.data.local.db.AmpleAutoPilotDatabase
import com.example.data.repository.OfflineSettingsRepository
import com.example.data.repository.RoomActivityLogRepository
import com.example.data.repository.RoomAutomationRepository
import com.example.data.repository.RoomDashboardRepository
import com.example.data.repository.RoomProxyRepository
import com.example.data.repository.RoomSessionRepository
import com.example.domain.repository.ActivityLogRepository
import com.example.domain.repository.AutomationRepository
import com.example.domain.repository.DashboardRepository
import com.example.domain.repository.ProxyRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.engine.BrowserEngine
import com.example.engine.Phase1BrowserEngineAdapter
import com.example.engine.Phase1ProxyEngineAdapter
import com.example.engine.ProxyEngine
import com.example.work.MaintenanceScheduler
import com.example.work.WorkManagerMaintenanceScheduler

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: AmpleAutoPilotDatabase by lazy {
        AmpleAutoPilotDatabase.getInstance(appContext)
    }

    val userPreferencesDataStore: UserPreferencesDataStore by lazy {
        UserPreferencesDataStore(appContext)
    }

    val profileAppearanceStore: com.example.ui.sessions.ProfileAppearanceStore by lazy {
        com.example.ui.sessions.DataStoreProfileAppearanceStore(userPreferencesDataStore)
    }

    val activityLogRepository: ActivityLogRepository by lazy {
        RoomActivityLogRepository(database.activityLogDao())
    }

    val settingsRepository: SettingsRepository by lazy {
        OfflineSettingsRepository(
            preferencesDataStore = userPreferencesDataStore,
            appSettingsDao = database.appSettingsDao(),
            activityLogRepository = activityLogRepository
        )
    }

    val sessionRepository: SessionRepository by lazy {
        RoomSessionRepository(
            sessionDao = database.browserSessionDao(),
            tabDao = database.sessionTabDao(),
            activityLogRepository = activityLogRepository
        )
    }

    val proxyRepository: ProxyRepository by lazy {
        RoomProxyRepository(
            proxyDao = database.proxyProfileDao(),
            activityLogRepository = activityLogRepository
        )
    }

    val automationRepository: AutomationRepository by lazy {
        RoomAutomationRepository(
            scheduleDao = database.automationScheduleDao(),
            activityLogRepository = activityLogRepository
        )
    }

    val dashboardRepository: DashboardRepository by lazy {
        RoomDashboardRepository(
            sessionDao = database.browserSessionDao(),
            tabDao = database.sessionTabDao(),
            proxyDao = database.proxyProfileDao(),
            scheduleDao = database.automationScheduleDao(),
            activityLogRepository = activityLogRepository,
            settingsRepository = settingsRepository
        )
    }

    val webViewEngine: com.example.engine.webview.AndroidWebViewBrowserEngine by lazy {
        com.example.engine.webview.AndroidWebViewBrowserEngine(appContext)
    }

    val browserEngine: BrowserEngine get() = webViewEngine
    val webBrowserEngine: com.example.engine.WebBrowserEngine get() = webViewEngine
    val browserViewportHost: com.example.engine.webview.AndroidBrowserViewportHost get() = webViewEngine

    val proxyEngine: ProxyEngine by lazy { Phase1ProxyEngineAdapter() }

    val maintenanceScheduler: MaintenanceScheduler by lazy {
        WorkManagerMaintenanceScheduler(appContext)
    }
}
