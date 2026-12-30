package com.example.domain.repository

import com.example.domain.model.ActivityLog
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.AppSettings
import com.example.domain.model.AutomationSchedule
import com.example.domain.model.BrowserSession
import com.example.domain.model.DashboardOverview
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import kotlinx.coroutines.flow.Flow

interface SessionRepository {
    fun observeSessions(query: String = "", statusFilter: SessionStatus? = null): Flow<List<BrowserSession>>
    fun observeSessionById(sessionId: Long): Flow<BrowserSession?>
    fun observeTabsForSession(sessionId: Long): Flow<List<SessionTab>>
    suspend fun getTabsForSessionOnce(sessionId: Long): List<SessionTab>
    suspend fun getSessionById(id: Long): BrowserSession?
    suspend fun createSession(session: BrowserSession): Long
    suspend fun updateSession(session: BrowserSession)
    suspend fun deleteSession(sessionId: Long, sessionName: String)
    suspend fun togglePin(sessionId: Long, pinned: Boolean)
    suspend fun updateStatus(sessionId: Long, status: SessionStatus)
    suspend fun addTab(tab: SessionTab): Long
    suspend fun deleteTab(tabId: Long)
    suspend fun setActiveTab(sessionId: Long, tabId: Long?)
    suspend fun updateTabMetadata(
        tabId: Long,
        title: String,
        url: String,
        canGoBack: Boolean,
        canGoForward: Boolean
    )
    suspend fun closeTabAndSelectNext(sessionId: Long, tabId: Long): Long?
    suspend fun closeAllTabs(sessionId: Long)
    suspend fun markSessionOpened(sessionId: Long)
    suspend fun updateSessionProfileMetadata(
        sessionId: Long,
        profileName: String,
        storageMode: String
    )
}

interface ProxyRepository {
    fun observeProxies(): Flow<List<ProxyProfile>>
    suspend fun upsertProxy(profile: ProxyProfile): Long
    suspend fun deleteProxy(profile: ProxyProfile)
    suspend fun setProxyEnabled(proxyId: Long, enabled: Boolean)
}

interface AutomationRepository {
    fun observeSchedules(): Flow<List<AutomationSchedule>>
    suspend fun upsertSchedule(schedule: AutomationSchedule): Long
    suspend fun deleteSchedule(schedule: AutomationSchedule)
    suspend fun setScheduleEnabled(scheduleId: Long, enabled: Boolean)
}

interface ActivityLogRepository {
    fun observeRecentLogs(limit: Int = 25): Flow<List<ActivityLog>>
    suspend fun log(category: String, message: String, severity: ActivitySeverity = ActivitySeverity.INFO)
    suspend fun pruneOlderThan(cutoffMillis: Long): Int
    suspend fun clearAll()
}

interface SettingsRepository {
    fun observeSettings(): Flow<AppSettings>
    suspend fun getSettingsSnapshot(): AppSettings
    suspend fun updateDefaultStartupTab(tabKey: String)
    suspend fun updateCompactSessionCards(compact: Boolean)
    suspend fun updateConfirmBeforeDelete(confirm: Boolean)
    suspend fun updateLowMemoryMode(enabled: Boolean)
    suspend fun updateLogRetentionDays(days: Int)
    suspend fun updateAutoMaintenanceEnabled(enabled: Boolean)
    suspend fun recordMaintenanceRun(timestampMillis: Long)
}

interface DashboardRepository {
    fun observeOverview(): Flow<DashboardOverview>
}
