package com.example.data.local.db.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.local.db.entity.ActivityLogEntity
import com.example.data.local.db.entity.AppSettingsEntity
import com.example.data.local.db.entity.AutomationScheduleEntity
import com.example.data.local.db.entity.BrowserSessionEntity
import com.example.data.local.db.entity.ProxyProfileEntity
import com.example.data.local.db.entity.SessionTabEntity
import com.example.domain.model.SessionStatus
import kotlinx.coroutines.flow.Flow

data class BrowserSessionWithTabCount(
    @Embedded val session: BrowserSessionEntity,
    @ColumnInfo(name = "tab_count") val tabCount: Int
)

@Dao
interface BrowserSessionDao {
    @Query(
        """
        SELECT bs.*, COUNT(st.id) AS tab_count
        FROM browser_sessions bs
        LEFT JOIN session_tabs st ON bs.id = st.session_id
        WHERE (:status IS NULL OR bs.status = :status)
          AND (
            :query = ''
            OR bs.name LIKE '%' || :query || '%'
            OR bs.start_url LIKE '%' || :query || '%'
            OR bs.profile_group LIKE '%' || :query || '%'
            OR bs.notes LIKE '%' || :query || '%'
          )
        GROUP BY bs.id
        ORDER BY bs.is_pinned DESC, bs.updated_at_millis DESC
        """
    )
    fun observeSessionsWithTabCount(
        query: String,
        status: SessionStatus?
    ): Flow<List<BrowserSessionWithTabCount>>

    @Query("SELECT * FROM browser_sessions WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): BrowserSessionEntity?

    @Query("SELECT * FROM browser_sessions WHERE id = :id LIMIT 1")
    fun observeById(id: Long): Flow<BrowserSessionEntity?>

    @Query("SELECT COUNT(*) FROM browser_sessions")
    fun observeTotalCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM browser_sessions WHERE status = :status")
    fun observeCountByStatus(status: SessionStatus): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: BrowserSessionEntity): Long

    @Update
    suspend fun update(entity: BrowserSessionEntity)

    @Query("UPDATE browser_sessions SET is_pinned = :pinned, updated_at_millis = :updatedAt WHERE id = :id")
    suspend fun updatePinned(id: Long, pinned: Boolean, updatedAt: Long)

    @Query("UPDATE browser_sessions SET status = :status, updated_at_millis = :updatedAt WHERE id = :id")
    suspend fun updateStatus(id: Long, status: SessionStatus, updatedAt: Long)

    @Query(
        """
        UPDATE browser_sessions
        SET active_tab_id = :activeTabId,
            last_opened_at_millis = :lastOpenedAt,
            updated_at_millis = :updatedAt
        WHERE id = :sessionId
        """
    )
    suspend fun updateActiveTab(
        sessionId: Long,
        activeTabId: Long?,
        lastOpenedAt: Long,
        updatedAt: Long
    )

    @Query("UPDATE browser_sessions SET last_opened_at_millis = :lastOpenedAt, updated_at_millis = :updatedAt WHERE id = :sessionId")
    suspend fun updateLastOpened(sessionId: Long, lastOpenedAt: Long, updatedAt: Long)

    @Query(
        """
        UPDATE browser_sessions
        SET webkit_profile_name = :profileName,
            storage_mode = :storageMode,
            updated_at_millis = :updatedAt
        WHERE id = :sessionId
        """
    )
    suspend fun updateProfileStorageInfo(
        sessionId: Long,
        profileName: String,
        storageMode: String,
        updatedAt: Long
    )

    @Query("DELETE FROM browser_sessions WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface SessionTabDao {
    @Query("SELECT * FROM session_tabs WHERE session_id = :sessionId ORDER BY sort_order ASC, created_at_millis ASC")
    fun observeTabsForSession(sessionId: Long): Flow<List<SessionTabEntity>>

    @Query("SELECT * FROM session_tabs WHERE session_id = :sessionId ORDER BY sort_order ASC, created_at_millis ASC")
    suspend fun getTabsForSessionOnce(sessionId: Long): List<SessionTabEntity>

    @Query("SELECT COUNT(*) FROM session_tabs")
    fun observeTotalTabCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM session_tabs WHERE session_id = :sessionId")
    suspend fun countTabsForSession(sessionId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: SessionTabEntity): Long

    @Update
    suspend fun update(entity: SessionTabEntity)

    @Query("UPDATE session_tabs SET is_active = 0 WHERE session_id = :sessionId")
    suspend fun clearActiveFlags(sessionId: Long)

    @Query("UPDATE session_tabs SET is_active = 1 WHERE id = :tabId")
    suspend fun markTabActive(tabId: Long)

    @Transaction
    suspend fun setActiveTabExclusive(sessionId: Long, tabId: Long?) {
        clearActiveFlags(sessionId)
        if (tabId != null) {
            markTabActive(tabId)
        }
    }

    @Query(
        """
        UPDATE session_tabs
        SET title = :title,
            url = :url,
            can_go_back = :canGoBack,
            can_go_forward = :canGoForward,
            last_visited_at_millis = :lastVisitedAtMillis
        WHERE id = :tabId
        """
    )
    suspend fun updateTabNavigationState(
        tabId: Long,
        title: String,
        url: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
        lastVisitedAtMillis: Long
    )

    @Query("DELETE FROM session_tabs WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM session_tabs WHERE session_id = :sessionId")
    suspend fun deleteAllTabsForSession(sessionId: Long)
}

@Dao
interface ProxyProfileDao {
    @Query("SELECT * FROM proxy_profiles ORDER BY updated_at_millis DESC")
    fun observeAll(): Flow<List<ProxyProfileEntity>>

    @Query("SELECT COUNT(*) FROM proxy_profiles")
    fun observeCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProxyProfileEntity): Long

    @Query("UPDATE proxy_profiles SET is_enabled = :enabled, updated_at_millis = :updatedAt WHERE id = :id")
    suspend fun updateEnabled(id: Long, enabled: Boolean, updatedAt: Long)

    @Query("DELETE FROM proxy_profiles WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface AutomationScheduleDao {
    @Query("SELECT * FROM automation_schedules ORDER BY is_enabled DESC, updated_at_millis DESC")
    fun observeAll(): Flow<List<AutomationScheduleEntity>>

    @Query("SELECT COUNT(*) FROM automation_schedules")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM automation_schedules WHERE is_enabled = 1")
    fun observeEnabledCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AutomationScheduleEntity): Long

    @Query("UPDATE automation_schedules SET is_enabled = :enabled, updated_at_millis = :updatedAt WHERE id = :id")
    suspend fun updateEnabled(id: Long, enabled: Boolean, updatedAt: Long)

    @Query("DELETE FROM automation_schedules WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface ActivityLogDao {
    @Query("SELECT * FROM activity_logs ORDER BY timestamp_millis DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ActivityLogEntity>>

    @Query("SELECT COUNT(*) FROM activity_logs")
    suspend fun countAll(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: ActivityLogEntity): Long

    @Query("DELETE FROM activity_logs WHERE timestamp_millis < :cutoffMillis")
    suspend fun deleteOlderThan(cutoffMillis: Long): Int

    @Query("DELETE FROM activity_logs")
    suspend fun clearAll()
}

@Dao
interface AppSettingsDao {
    @Query("SELECT * FROM app_settings WHERE id = 1 LIMIT 1")
    fun observeSettings(): Flow<AppSettingsEntity?>

    @Query("SELECT * FROM app_settings WHERE id = 1 LIMIT 1")
    suspend fun getSettings(): AppSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AppSettingsEntity)
}
