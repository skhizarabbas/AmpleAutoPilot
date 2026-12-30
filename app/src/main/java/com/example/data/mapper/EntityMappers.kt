package com.example.data.mapper

import com.example.data.local.db.dao.BrowserSessionWithTabCount
import com.example.data.local.db.entity.ActivityLogEntity
import com.example.data.local.db.entity.AppSettingsEntity
import com.example.data.local.db.entity.AutomationScheduleEntity
import com.example.data.local.db.entity.BrowserSessionEntity
import com.example.data.local.db.entity.ProxyProfileEntity
import com.example.data.local.db.entity.SessionTabEntity
import com.example.domain.model.ActivityLog
import com.example.domain.model.AppSettings
import com.example.domain.model.AutomationSchedule
import com.example.domain.model.BrowserSession
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionTab

fun BrowserSessionWithTabCount.toDomain(): BrowserSession = session.toDomain(tabCount)

fun BrowserSessionEntity.toDomain(tabCount: Int = 0): BrowserSession = BrowserSession(
    id = id,
    name = name,
    startUrl = startUrl,
    profileGroup = profileGroup,
    userAgentPreset = userAgentPreset,
    proxyProfileId = proxyProfileId,
    status = status,
    notes = notes,
    isPinned = isPinned,
    tabCount = tabCount,
    activeTabId = activeTabId,
    lastOpenedAtMillis = lastOpenedAtMillis,
    webkitProfileName = webkitProfileName,
    storageMode = storageMode,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis
)

fun BrowserSession.toEntity(): BrowserSessionEntity = BrowserSessionEntity(
    id = id,
    name = name.trim(),
    startUrl = startUrl.trim(),
    profileGroup = profileGroup.trim().ifEmpty { "Default" },
    userAgentPreset = userAgentPreset.trim().ifEmpty { "Android Mobile Standard" },
    proxyProfileId = proxyProfileId,
    status = status,
    notes = notes.trim(),
    isPinned = isPinned,
    activeTabId = activeTabId,
    lastOpenedAtMillis = lastOpenedAtMillis,
    webkitProfileName = webkitProfileName.trim(),
    storageMode = storageMode.trim().ifEmpty { "UNASSIGNED" },
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis
)

fun SessionTabEntity.toDomain(): SessionTab = SessionTab(
    id = id,
    sessionId = sessionId,
    title = title,
    url = url,
    sortOrder = sortOrder,
    isActive = isActive,
    canGoBack = canGoBack,
    canGoForward = canGoForward,
    lastVisitedAtMillis = lastVisitedAtMillis,
    createdAtMillis = createdAtMillis
)

fun SessionTab.toEntity(): SessionTabEntity = SessionTabEntity(
    id = id,
    sessionId = sessionId,
    title = title.trim(),
    url = url.trim(),
    sortOrder = sortOrder,
    isActive = isActive,
    canGoBack = canGoBack,
    canGoForward = canGoForward,
    lastVisitedAtMillis = lastVisitedAtMillis,
    createdAtMillis = createdAtMillis
)

fun ProxyProfileEntity.toDomain(): ProxyProfile = ProxyProfile(
    id = id,
    name = name,
    host = host,
    port = port,
    protocol = protocol,
    username = username,
    notes = notes,
    isEnabled = isEnabled,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis
)

fun ProxyProfile.toEntity(): ProxyProfileEntity = ProxyProfileEntity(
    id = id,
    name = name.trim(),
    host = host.trim(),
    port = port,
    protocol = protocol,
    username = username.trim(),
    notes = notes.trim(),
    isEnabled = isEnabled,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis
)

fun AutomationScheduleEntity.toDomain(): AutomationSchedule = AutomationSchedule(
    id = id,
    name = name,
    targetSessionId = targetSessionId,
    intervalMinutes = intervalMinutes,
    description = description,
    isEnabled = isEnabled,
    lastEvaluatedAtMillis = lastEvaluatedAtMillis,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis
)

fun AutomationSchedule.toEntity(): AutomationScheduleEntity = AutomationScheduleEntity(
    id = id,
    name = name.trim(),
    targetSessionId = targetSessionId,
    intervalMinutes = intervalMinutes,
    description = description.trim(),
    isEnabled = isEnabled,
    lastEvaluatedAtMillis = lastEvaluatedAtMillis,
    createdAtMillis = createdAtMillis,
    updatedAtMillis = updatedAtMillis
)

fun ActivityLogEntity.toDomain(): ActivityLog = ActivityLog(
    id = id,
    category = category,
    message = message,
    severity = severity,
    timestampMillis = timestampMillis
)

fun AppSettings.toEntity(): AppSettingsEntity = AppSettingsEntity(
    id = 1,
    defaultStartupTab = defaultStartupTab,
    compactSessionCards = compactSessionCards,
    confirmBeforeDelete = confirmBeforeDelete,
    lowMemoryMode = lowMemoryMode,
    activityLogRetentionDays = activityLogRetentionDays,
    autoMaintenanceEnabled = autoMaintenanceEnabled,
    lastMaintenanceRunMillis = lastMaintenanceRunMillis,
    updatedAtMillis = System.currentTimeMillis()
)
