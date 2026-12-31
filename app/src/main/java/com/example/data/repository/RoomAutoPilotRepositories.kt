package com.example.data.repository

import com.example.data.local.datastore.UserPreferencesDataStore
import com.example.data.local.db.dao.ActivityLogDao
import com.example.data.local.db.dao.AppSettingsDao
import com.example.data.local.db.dao.AutomationScheduleDao
import com.example.data.local.db.dao.BrowserSessionDao
import com.example.data.local.db.dao.ProxyProfileDao
import com.example.data.local.db.dao.SessionTabDao
import com.example.data.local.db.entity.ActivityLogEntity
import com.example.data.mapper.toDomain
import com.example.data.mapper.toEntity
import com.example.domain.model.ActivityLog
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.AppSettings
import com.example.domain.model.AutomationSchedule
import com.example.domain.model.BrowserSession
import com.example.domain.model.DashboardOverview
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import com.example.domain.repository.ActivityLogRepository
import com.example.domain.repository.AutomationRepository
import com.example.domain.repository.DashboardRepository
import com.example.domain.repository.ProxyRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.engine.profile.WebKitProfileNaming
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

class RoomSessionRepository(
    private val sessionDao: BrowserSessionDao,
    private val tabDao: SessionTabDao,
    private val activityLogRepository: ActivityLogRepository
) : SessionRepository {

    override fun observeSessions(query: String, statusFilter: SessionStatus?): Flow<List<BrowserSession>> {
        return sessionDao.observeSessionsWithTabCount(query.trim(), statusFilter)
            .map { rows -> rows.map { it.toDomain() } }
    }

    override fun observeSessionById(sessionId: Long): Flow<BrowserSession?> {
        return combine(
            sessionDao.observeById(sessionId),
            tabDao.observeTabsForSession(sessionId)
        ) { entity, tabs ->
            entity?.toDomain(tabs.size)
        }
    }

    override fun observeTabsForSession(sessionId: Long): Flow<List<SessionTab>> {
        return tabDao.observeTabsForSession(sessionId).map { list -> list.map { it.toDomain() } }
    }

    override suspend fun getTabsForSessionOnce(sessionId: Long): List<SessionTab> {
        return tabDao.getTabsForSessionOnce(sessionId).map { it.toDomain() }
    }

    override suspend fun getSessionById(id: Long): BrowserSession? {
        val entity = sessionDao.getById(id) ?: return null
        val count = tabDao.countTabsForSession(id)
        return entity.toDomain(count)
    }

    override suspend fun createSession(session: BrowserSession): Long {
        val now = System.currentTimeMillis()
        val id = sessionDao.insert(
            session.copy(
                createdAtMillis = now,
                updatedAtMillis = now
            ).toEntity()
        )
        // Seed an initial primary tab matching the session's start URL
        val initialTabId = tabDao.insert(
            SessionTab(
                sessionId = id,
                title = session.name.trim(),
                url = session.startUrl.trim(),
                sortOrder = 0,
                isActive = true,
                lastVisitedAtMillis = now,
                createdAtMillis = now
            ).toEntity()
        )
        val profileName = WebKitProfileNaming.resolveForSession(id, session.webkitProfileName)
        sessionDao.updateProfileStorageInfo(
            sessionId = id,
            profileName = profileName,
            storageMode = session.storageMode.ifBlank { "UNASSIGNED" },
            updatedAt = now
        )
        sessionDao.updateActiveTab(
            sessionId = id,
            activeTabId = initialTabId,
            lastOpenedAt = now,
            updatedAt = now
        )
        activityLogRepository.log(
            category = "SESSION",
            message = "Created session \"${session.name.trim()}\" (${session.profileGroup.trim().ifEmpty { "Default" }}) · profile $profileName"
        )
        return id
    }

    override suspend fun updateSession(session: BrowserSession) {
        val updated = session.copy(updatedAtMillis = System.currentTimeMillis())
        sessionDao.update(updated.toEntity())
        activityLogRepository.log(
            category = "SESSION",
            message = "Updated session \"${updated.name.trim()}\""
        )
    }

    override suspend fun deleteSession(sessionId: Long, sessionName: String) {
        sessionDao.deleteById(sessionId)
        activityLogRepository.log(
            category = "SESSION",
            message = "Deleted session \"$sessionName\" and cascaded saved tabs",
            severity = ActivitySeverity.WARNING
        )
    }

    override suspend fun togglePin(sessionId: Long, pinned: Boolean) {
        sessionDao.updatePinned(sessionId, pinned, System.currentTimeMillis())
    }

    override suspend fun updateStatus(sessionId: Long, status: SessionStatus) {
        sessionDao.updateStatus(sessionId, status, System.currentTimeMillis())
        activityLogRepository.log(
            category = "SESSION",
            message = "Changed session #$sessionId status to ${status.label}"
        )
    }

    override suspend fun addTab(tab: SessionTab): Long {
        val now = System.currentTimeMillis()
        val existingCount = tabDao.countTabsForSession(tab.sessionId)
        val id = tabDao.insert(
            tab.copy(
                sortOrder = existingCount,
                lastVisitedAtMillis = now,
                createdAtMillis = now
            ).toEntity()
        )
        if (tab.isActive || existingCount == 0) {
            tabDao.setActiveTabExclusive(tab.sessionId, id)
            sessionDao.updateActiveTab(tab.sessionId, id, now, now)
        }
        activityLogRepository.log(
            category = "TAB",
            message = "Added tab \"${tab.title.trim()}\" to session #${tab.sessionId}"
        )
        return id
    }

    override suspend fun deleteTab(tabId: Long) {
        tabDao.deleteById(tabId)
        activityLogRepository.log(
            category = "TAB",
            message = "Removed saved tab #$tabId"
        )
    }

    override suspend fun setActiveTab(sessionId: Long, tabId: Long?) {
        val now = System.currentTimeMillis()
        tabDao.setActiveTabExclusive(sessionId, tabId)
        sessionDao.updateActiveTab(sessionId, tabId, now, now)
    }

    override suspend fun updateTabMetadata(
        tabId: Long,
        title: String,
        url: String,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) {
        tabDao.updateTabNavigationState(
            tabId = tabId,
            title = title.trim().ifEmpty { url },
            url = url.trim(),
            canGoBack = canGoBack,
            canGoForward = canGoForward,
            lastVisitedAtMillis = System.currentTimeMillis()
        )
    }

    override suspend fun closeTabAndSelectNext(sessionId: Long, tabId: Long): Long? {
        val existing = tabDao.getTabsForSessionOnce(sessionId)
        val index = existing.indexOfFirst { it.id == tabId }
        val sessionActiveId = sessionDao.getById(sessionId)?.activeTabId
        val currentActiveId = sessionActiveId?.takeIf { id -> existing.any { it.id == id } }
            ?: existing.firstOrNull { it.isActive }?.id
        tabDao.deleteById(tabId)

        val remaining = existing.filterNot { it.id == tabId }
        val nextActiveId = when {
            remaining.isEmpty() -> null
            currentActiveId != null && currentActiveId != tabId && remaining.any { it.id == currentActiveId } ->
                currentActiveId
            index <= 0 -> remaining.first().id
            index >= remaining.size -> remaining.last().id
            else -> remaining[index].id
        }

        val now = System.currentTimeMillis()
        tabDao.setActiveTabExclusive(sessionId, nextActiveId)
        sessionDao.updateActiveTab(sessionId, nextActiveId, now, now)
        activityLogRepository.log(
            category = "TAB",
            message = "Closed tab #$tabId in session #$sessionId"
        )
        return nextActiveId
    }

    override suspend fun closeAllTabs(sessionId: Long) {
        val now = System.currentTimeMillis()
        tabDao.deleteAllTabsForSession(sessionId)
        sessionDao.updateActiveTab(sessionId, null, now, now)
        activityLogRepository.log(
            category = "TAB",
            message = "Closed all tabs in session #$sessionId",
            severity = ActivitySeverity.WARNING
        )
    }

    override suspend fun markSessionOpened(sessionId: Long) {
        val now = System.currentTimeMillis()
        sessionDao.updateLastOpened(sessionId, now, now)
    }

    override suspend fun updateSessionProfileMetadata(
        sessionId: Long,
        profileName: String,
        storageMode: String
    ) {
        val resolvedName = WebKitProfileNaming.resolveForSession(sessionId, profileName)
        sessionDao.updateProfileStorageInfo(
            sessionId = sessionId,
            profileName = resolvedName,
            storageMode = storageMode,
            updatedAt = System.currentTimeMillis()
        )
    }
}

class RoomProxyRepository(
    private val proxyDao: ProxyProfileDao,
    private val activityLogRepository: ActivityLogRepository
) : ProxyRepository {

    override fun observeProxies(): Flow<List<ProxyProfile>> =
        proxyDao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun upsertProxy(profile: ProxyProfile): Long {
        val now = System.currentTimeMillis()
        val isNew = profile.id == 0L
        val id = proxyDao.upsert(
            profile.copy(
                createdAtMillis = if (isNew) now else profile.createdAtMillis,
                updatedAtMillis = now
            ).toEntity()
        )
        activityLogRepository.log(
            category = "PROXY",
            message = "${if (isNew) "Registered" else "Updated"} proxy config \"${profile.name.trim()}\" (${profile.protocol.label} ${profile.host.trim()}:${profile.port})"
        )
        return id
    }

    override suspend fun deleteProxy(profile: ProxyProfile) {
        proxyDao.deleteById(profile.id)
        activityLogRepository.log(
            category = "PROXY",
            message = "Removed proxy config \"${profile.name}\"",
            severity = ActivitySeverity.WARNING
        )
    }

    override suspend fun setProxyEnabled(proxyId: Long, enabled: Boolean) {
        proxyDao.updateEnabled(proxyId, enabled, System.currentTimeMillis())
    }
}

class RoomAutomationRepository(
    private val scheduleDao: AutomationScheduleDao,
    private val activityLogRepository: ActivityLogRepository
) : AutomationRepository {

    override fun observeSchedules(): Flow<List<AutomationSchedule>> =
        scheduleDao.observeAll().map { list -> list.map { it.toDomain() } }

    override suspend fun upsertSchedule(schedule: AutomationSchedule): Long {
        val now = System.currentTimeMillis()
        val isNew = schedule.id == 0L
        val id = scheduleDao.upsert(
            schedule.copy(
                createdAtMillis = if (isNew) now else schedule.createdAtMillis,
                updatedAtMillis = now
            ).toEntity()
        )
        activityLogRepository.log(
            category = "AUTOMATION",
            message = "${if (isNew) "Created" else "Updated"} schedule \"${schedule.name.trim()}\" (${schedule.intervalMinutes}m)"
        )
        return id
    }

    override suspend fun deleteSchedule(schedule: AutomationSchedule) {
        scheduleDao.deleteById(schedule.id)
        activityLogRepository.log(
            category = "AUTOMATION",
            message = "Deleted schedule \"${schedule.name}\"",
            severity = ActivitySeverity.WARNING
        )
    }

    override suspend fun setScheduleEnabled(scheduleId: Long, enabled: Boolean) {
        scheduleDao.updateEnabled(scheduleId, enabled, System.currentTimeMillis())
    }
}

class RoomActivityLogRepository(
    private val activityLogDao: ActivityLogDao
) : ActivityLogRepository {

    override fun observeRecentLogs(limit: Int): Flow<List<ActivityLog>> =
        activityLogDao.observeRecent(limit).map { list -> list.map { it.toDomain() } }

    override suspend fun log(category: String, message: String, severity: ActivitySeverity) {
        activityLogDao.insert(
            ActivityLogEntity(
                category = category,
                message = message,
                severity = severity,
                timestampMillis = System.currentTimeMillis()
            )
        )
    }

    override suspend fun pruneOlderThan(cutoffMillis: Long): Int =
        activityLogDao.deleteOlderThan(cutoffMillis)

    override suspend fun clearAll() {
        activityLogDao.clearAll()
    }
}

class OfflineSettingsRepository(
    private val preferencesDataStore: UserPreferencesDataStore,
    private val appSettingsDao: AppSettingsDao,
    private val activityLogRepository: ActivityLogRepository
) : SettingsRepository {

    override fun observeSettings(): Flow<AppSettings> = preferencesDataStore.preferencesFlow

    override suspend fun getSettingsSnapshot(): AppSettings = preferencesDataStore.getSnapshot()

    override suspend fun updateDefaultStartupTab(tabKey: String) {
        preferencesDataStore.setDefaultStartupTab(tabKey)
        syncToRoom()
    }

    override suspend fun updateCompactSessionCards(compact: Boolean) {
        preferencesDataStore.setCompactSessionCards(compact)
        syncToRoom()
    }

    override suspend fun updateConfirmBeforeDelete(confirm: Boolean) {
        preferencesDataStore.setConfirmBeforeDelete(confirm)
        syncToRoom()
    }

    override suspend fun updateLowMemoryMode(enabled: Boolean) {
        preferencesDataStore.setLowMemoryMode(enabled)
        syncToRoom()
        activityLogRepository.log(
            category = "SETTINGS",
            message = "Low-memory optimization mode ${if (enabled) "enabled" else "disabled"}"
        )
    }

    override suspend fun updateLogRetentionDays(days: Int) {
        preferencesDataStore.setLogRetentionDays(days)
        syncToRoom()
    }

    override suspend fun updateAutoMaintenanceEnabled(enabled: Boolean) {
        preferencesDataStore.setAutoMaintenanceEnabled(enabled)
        syncToRoom()
        activityLogRepository.log(
            category = "MAINTENANCE",
            message = "Periodic WorkManager maintenance ${if (enabled) "enabled" else "paused"}"
        )
    }

    override suspend fun recordMaintenanceRun(timestampMillis: Long) {
        preferencesDataStore.setLastMaintenanceRun(timestampMillis)
        syncToRoom()
    }

    private suspend fun syncToRoom() {
        val current = preferencesDataStore.getSnapshot()
        appSettingsDao.upsert(current.toEntity())
    }
}

class RoomDashboardRepository(
    private val sessionDao: BrowserSessionDao,
    private val tabDao: SessionTabDao,
    private val proxyDao: ProxyProfileDao,
    private val scheduleDao: AutomationScheduleDao,
    private val activityLogRepository: ActivityLogRepository,
    private val settingsRepository: SettingsRepository
) : DashboardRepository {

    override fun observeOverview(): Flow<DashboardOverview> {
        val countsFlow = combine(
            sessionDao.observeTotalCount(),
            sessionDao.observeCountByStatus(SessionStatus.ACTIVE),
            sessionDao.observeCountByStatus(SessionStatus.PAUSED),
            tabDao.observeTotalTabCount(),
            proxyDao.observeCount()
        ) { totalSessions, activeSessions, pausedSessions, totalTabs, totalProxies ->
            CountsSnapshot(
                totalSessions = totalSessions,
                activeSessions = activeSessions,
                pausedSessions = pausedSessions,
                totalTabs = totalTabs,
                totalProxies = totalProxies
            )
        }

        return combine(
            countsFlow,
            scheduleDao.observeCount(),
            scheduleDao.observeEnabledCount(),
            activityLogRepository.observeRecentLogs(limit = 12),
            settingsRepository.observeSettings()
        ) { counts, totalSchedules, enabledSchedules, logs, settings ->
            DashboardOverview(
                totalSessions = counts.totalSessions,
                activeSessions = counts.activeSessions,
                pausedSessions = counts.pausedSessions,
                totalTabs = counts.totalTabs,
                totalProxies = counts.totalProxies,
                totalSchedules = totalSchedules,
                enabledSchedules = enabledSchedules,
                recentLogs = logs,
                lastMaintenanceRunMillis = settings.lastMaintenanceRunMillis
            )
        }
    }

    private data class CountsSnapshot(
        val totalSessions: Int,
        val activeSessions: Int,
        val pausedSessions: Int,
        val totalTabs: Int,
        val totalProxies: Int
    )
}
