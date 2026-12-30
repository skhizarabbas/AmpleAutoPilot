package com.example.data.local.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SessionStatus

@Entity(
    tableName = "browser_sessions",
    indices = [
        Index(value = ["name"]),
        Index(value = ["status"]),
        Index(value = ["is_pinned"]),
        Index(value = ["proxy_profile_id"])
    ]
)
data class BrowserSessionEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    @ColumnInfo(name = "start_url")
    val startUrl: String,
    @ColumnInfo(name = "profile_group", defaultValue = "Default")
    val profileGroup: String = "Default",
    @ColumnInfo(name = "user_agent_preset")
    val userAgentPreset: String = "Android Mobile Standard",
    @ColumnInfo(name = "proxy_profile_id")
    val proxyProfileId: Long? = null,
    val status: SessionStatus = SessionStatus.ACTIVE,
    val notes: String = "",
    @ColumnInfo(name = "is_pinned", defaultValue = "0")
    val isPinned: Boolean = false,
    @ColumnInfo(name = "active_tab_id")
    val activeTabId: Long? = null,
    @ColumnInfo(name = "last_opened_at_millis")
    val lastOpenedAtMillis: Long? = null,
    @ColumnInfo(name = "webkit_profile_name", defaultValue = "")
    val webkitProfileName: String = "",
    @ColumnInfo(name = "storage_mode", defaultValue = "UNASSIGNED")
    val storageMode: String = "UNASSIGNED",
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "session_tabs",
    foreignKeys = [
        ForeignKey(
            entity = BrowserSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["session_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["session_id"])]
)
data class SessionTabEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    @ColumnInfo(name = "session_id")
    val sessionId: Long,
    val title: String,
    val url: String,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int = 0,
    @ColumnInfo(name = "is_active")
    val isActive: Boolean = false,
    @ColumnInfo(name = "can_go_back", defaultValue = "0")
    val canGoBack: Boolean = false,
    @ColumnInfo(name = "can_go_forward", defaultValue = "0")
    val canGoForward: Boolean = false,
    @ColumnInfo(name = "last_visited_at_millis", defaultValue = "0")
    val lastVisitedAtMillis: Long = 0L,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "proxy_profiles",
    indices = [Index(value = ["name"])]
)
data class ProxyProfileEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val host: String,
    val port: Int,
    val protocol: ProxyProtocol = ProxyProtocol.HTTP,
    val username: String = "",
    val notes: String = "",
    @ColumnInfo(name = "is_enabled")
    val isEnabled: Boolean = true,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "automation_schedules",
    foreignKeys = [
        ForeignKey(
            entity = BrowserSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["target_session_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index(value = ["target_session_id"])]
)
data class AutomationScheduleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    @ColumnInfo(name = "target_session_id")
    val targetSessionId: Long? = null,
    @ColumnInfo(name = "interval_minutes")
    val intervalMinutes: Int = 60,
    val description: String = "",
    @ColumnInfo(name = "is_enabled")
    val isEnabled: Boolean = false,
    @ColumnInfo(name = "last_evaluated_at_millis")
    val lastEvaluatedAtMillis: Long? = null,
    @ColumnInfo(name = "created_at_millis")
    val createdAtMillis: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "activity_logs",
    indices = [Index(value = ["timestamp_millis"])]
)
data class ActivityLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val category: String,
    val message: String,
    val severity: ActivitySeverity = ActivitySeverity.INFO,
    @ColumnInfo(name = "timestamp_millis")
    val timestampMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "app_settings")
data class AppSettingsEntity(
    @PrimaryKey
    val id: Int = 1,
    @ColumnInfo(name = "default_startup_tab")
    val defaultStartupTab: String = "dashboard",
    @ColumnInfo(name = "compact_session_cards")
    val compactSessionCards: Boolean = false,
    @ColumnInfo(name = "confirm_before_delete")
    val confirmBeforeDelete: Boolean = true,
    @ColumnInfo(name = "low_memory_mode")
    val lowMemoryMode: Boolean = false,
    @ColumnInfo(name = "activity_log_retention_days")
    val activityLogRetentionDays: Int = 14,
    @ColumnInfo(name = "auto_maintenance_enabled")
    val autoMaintenanceEnabled: Boolean = true,
    @ColumnInfo(name = "last_maintenance_run_millis")
    val lastMaintenanceRunMillis: Long? = null,
    @ColumnInfo(name = "updated_at_millis")
    val updatedAtMillis: Long = System.currentTimeMillis()
)
