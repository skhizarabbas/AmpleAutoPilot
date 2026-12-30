package com.example.domain.model

enum class SessionStatus(val label: String) {
    ACTIVE("Active"),
    PAUSED("Paused"),
    ARCHIVED("Archived")
}

enum class ProxyProtocol(val label: String) {
    HTTP("HTTP"),
    HTTPS("HTTPS"),
    SOCKS5("SOCKS5")
}

enum class ActivitySeverity(val label: String) {
    INFO("INFO"),
    WARNING("WARN"),
    ERROR("ERROR")
}

data class BrowserSession(
    val id: Long = 0L,
    val name: String,
    val startUrl: String,
    val profileGroup: String = "Default",
    val userAgentPreset: String = "Android Mobile Standard",
    val proxyProfileId: Long? = null,
    val status: SessionStatus = SessionStatus.ACTIVE,
    val notes: String = "",
    val isPinned: Boolean = false,
    val tabCount: Int = 0,
    val activeTabId: Long? = null,
    val lastOpenedAtMillis: Long? = null,
    val webkitProfileName: String = "",
    val storageMode: String = "UNASSIGNED",
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

data class SessionTab(
    val id: Long = 0L,
    val sessionId: Long,
    val title: String,
    val url: String,
    val sortOrder: Int = 0,
    val isActive: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val lastVisitedAtMillis: Long = 0L,
    val createdAtMillis: Long = System.currentTimeMillis()
)

data class ProxyProfile(
    val id: Long = 0L,
    val name: String,
    val host: String,
    val port: Int,
    val protocol: ProxyProtocol = ProxyProtocol.HTTP,
    val username: String = "",
    val notes: String = "",
    val isEnabled: Boolean = true,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

data class AutomationSchedule(
    val id: Long = 0L,
    val name: String,
    val targetSessionId: Long? = null,
    val intervalMinutes: Int = 60,
    val description: String = "",
    val isEnabled: Boolean = false,
    val lastEvaluatedAtMillis: Long? = null,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis()
)

data class ActivityLog(
    val id: Long = 0L,
    val category: String,
    val message: String,
    val severity: ActivitySeverity = ActivitySeverity.INFO,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class AppSettings(
    val id: Int = 1,
    val defaultStartupTab: String = "dashboard",
    val compactSessionCards: Boolean = false,
    val confirmBeforeDelete: Boolean = true,
    val lowMemoryMode: Boolean = false,
    val activityLogRetentionDays: Int = 14,
    val autoMaintenanceEnabled: Boolean = true,
    val lastMaintenanceRunMillis: Long? = null,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

data class DashboardOverview(
    val totalSessions: Int = 0,
    val activeSessions: Int = 0,
    val pausedSessions: Int = 0,
    val totalTabs: Int = 0,
    val totalProxies: Int = 0,
    val totalSchedules: Int = 0,
    val enabledSchedules: Int = 0,
    val recentLogs: List<ActivityLog> = emptyList(),
    val lastMaintenanceRunMillis: Long? = null
)
