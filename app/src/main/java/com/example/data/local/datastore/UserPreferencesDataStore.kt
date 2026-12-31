package com.example.data.local.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.AppSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.userPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "ample_autopilot_preferences"
)

class UserPreferencesDataStore(private val dataStore: DataStore<Preferences>) {

    constructor(context: Context) : this(context.applicationContext.userPreferencesDataStore)

    private object Keys {
        val DEFAULT_STARTUP_TAB = stringPreferencesKey("default_startup_tab")
        val COMPACT_SESSION_CARDS = booleanPreferencesKey("compact_session_cards")
        val CONFIRM_BEFORE_DELETE = booleanPreferencesKey("confirm_before_delete")
        val LOW_MEMORY_MODE = booleanPreferencesKey("low_memory_mode")
        val LOG_RETENTION_DAYS = intPreferencesKey("activity_log_retention_days")
        val AUTO_MAINTENANCE_ENABLED = booleanPreferencesKey("auto_maintenance_enabled")
        val LAST_MAINTENANCE_RUN = longPreferencesKey("last_maintenance_run_millis")
        val PROFILE_APPEARANCES_JSON = stringPreferencesKey("profile_appearances_json")
    }

    private val appearanceJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    val preferencesFlow: Flow<AppSettings> = dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { prefs ->
            AppSettings(
                id = 1,
                defaultStartupTab = prefs[Keys.DEFAULT_STARTUP_TAB] ?: "dashboard",
                compactSessionCards = prefs[Keys.COMPACT_SESSION_CARDS] ?: false,
                confirmBeforeDelete = prefs[Keys.CONFIRM_BEFORE_DELETE] ?: true,
                lowMemoryMode = prefs[Keys.LOW_MEMORY_MODE] ?: false,
                activityLogRetentionDays = prefs[Keys.LOG_RETENTION_DAYS] ?: 14,
                autoMaintenanceEnabled = prefs[Keys.AUTO_MAINTENANCE_ENABLED] ?: true,
                lastMaintenanceRunMillis = prefs[Keys.LAST_MAINTENANCE_RUN]
            )
        }

    val profileAppearancesFlow: Flow<Map<Long, com.example.ui.sessions.ProfileAppearance>> = dataStore.data
        .catch { exception ->
            if (exception is IOException) emit(emptyPreferences()) else throw exception
        }
        .map { prefs -> decodeAppearances(prefs[Keys.PROFILE_APPEARANCES_JSON]) }

    suspend fun getSnapshot(): AppSettings = preferencesFlow.first()

    suspend fun getProfileAppearance(sessionId: Long): com.example.ui.sessions.ProfileAppearance? {
        return profileAppearancesFlow.first()[sessionId]
    }

    suspend fun setProfileAppearance(
        sessionId: Long,
        appearance: com.example.ui.sessions.ProfileAppearance
    ) {
        dataStore.edit { prefs ->
            val current = decodeAppearances(prefs[Keys.PROFILE_APPEARANCES_JSON]).toMutableMap()
            current[sessionId] = appearance
            prefs[Keys.PROFILE_APPEARANCES_JSON] = encodeAppearances(current)
        }
    }

    suspend fun removeProfileAppearance(sessionId: Long) {
        dataStore.edit { prefs ->
            val current = decodeAppearances(prefs[Keys.PROFILE_APPEARANCES_JSON]).toMutableMap()
            if (current.remove(sessionId) != null) {
                prefs[Keys.PROFILE_APPEARANCES_JSON] = encodeAppearances(current)
            }
        }
    }

    private fun decodeAppearances(raw: String?): Map<Long, com.example.ui.sessions.ProfileAppearance> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val stringMap = appearanceJson.decodeFromString<Map<String, com.example.ui.sessions.ProfileAppearance>>(raw)
            stringMap.mapNotNull { (k, v) -> k.toLongOrNull()?.let { it to v } }.toMap()
        }.getOrDefault(emptyMap())
    }

    private fun encodeAppearances(map: Map<Long, com.example.ui.sessions.ProfileAppearance>): String {
        val stringMap = map.mapKeys { (k, _) -> k.toString() }
        return appearanceJson.encodeToString(stringMap)
    }

    suspend fun setDefaultStartupTab(tabKey: String) {
        dataStore.edit { it[Keys.DEFAULT_STARTUP_TAB] = tabKey }
    }

    suspend fun setCompactSessionCards(compact: Boolean) {
        dataStore.edit { it[Keys.COMPACT_SESSION_CARDS] = compact }
    }

    suspend fun setConfirmBeforeDelete(confirm: Boolean) {
        dataStore.edit { it[Keys.CONFIRM_BEFORE_DELETE] = confirm }
    }

    suspend fun setLowMemoryMode(enabled: Boolean) {
        dataStore.edit { it[Keys.LOW_MEMORY_MODE] = enabled }
    }

    suspend fun setLogRetentionDays(days: Int) {
        dataStore.edit { it[Keys.LOG_RETENTION_DAYS] = days.coerceIn(1, 365) }
    }

    suspend fun setAutoMaintenanceEnabled(enabled: Boolean) {
        dataStore.edit { it[Keys.AUTO_MAINTENANCE_ENABLED] = enabled }
    }

    suspend fun setLastMaintenanceRun(timestampMillis: Long) {
        dataStore.edit { it[Keys.LAST_MAINTENANCE_RUN] = timestampMillis }
    }
}
