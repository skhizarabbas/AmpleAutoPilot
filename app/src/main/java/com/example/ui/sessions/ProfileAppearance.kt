package com.example.ui.sessions

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.Campaign
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.ShoppingBag
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.example.ui.theme.AlertCoral
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.SignalEmerald
import com.example.ui.theme.TelemetryAmber
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

enum class ProfileSortOption(val label: String) {
    RECENT("Recent"),
    NAME_ASC("Name A–Z"),
    LAST_OPENED("Last Opened"),
    MOST_TABS("Most Tabs"),
    STATUS("Status")
}

enum class ProfileIconOption(
    val key: String,
    val label: String,
    val icon: ImageVector
) {
    GLOBE("globe", "Browser", Icons.Outlined.Public),
    STORE("store", "Store", Icons.Outlined.Storefront),
    WORK("work", "Work", Icons.Outlined.WorkOutline),
    SHIELD("shield", "Private", Icons.Outlined.Shield),
    SHOPPING("shopping", "Shop", Icons.Outlined.ShoppingBag),
    CAMPAIGN("campaign", "Ads", Icons.Outlined.Campaign),
    ANALYTICS("analytics", "Stats", Icons.Outlined.Analytics),
    PERSON("person", "Account", Icons.Outlined.PersonOutline);

    companion object {
        fun fromKey(key: String?): ProfileIconOption =
            entries.firstOrNull { it.key == key } ?: GLOBE
    }
}

enum class ProfileColorOption(
    val key: String,
    val label: String,
    val accent: Color,
    val container: Color
) {
    CYAN("cyan", "Cyan", ElectricCyan, Color(0xFF0D2E42)),
    EMERALD("emerald", "Emerald", SignalEmerald, Color(0xFF0B2F26)),
    AMBER("amber", "Amber", TelemetryAmber, Color(0xFF332309)),
    INDIGO("indigo", "Indigo", Color(0xFF818CF8), Color(0xFF1E224A)),
    TEAL("teal", "Teal", Color(0xFF2DD4BF), Color(0xFF0B3133)),
    CORAL("coral", "Coral", AlertCoral, Color(0xFF3B121D));

    companion object {
        fun fromKey(key: String?): ProfileColorOption =
            entries.firstOrNull { it.key == key } ?: CYAN
    }
}

@Serializable
data class ProfileAppearance(
    val iconKey: String = ProfileIconOption.GLOBE.key,
    val colorKey: String = ProfileColorOption.CYAN.key
) {
    fun iconOption(): ProfileIconOption = ProfileIconOption.fromKey(iconKey)
    fun colorOption(): ProfileColorOption = ProfileColorOption.fromKey(colorKey)

    companion object {
        val Default = ProfileAppearance()
    }
}

/**
 * Lightweight local store for optional profile icon and accent color metadata.
 * Kept in Preferences DataStore so the Room database schema remains completely unchanged.
 */
interface ProfileAppearanceStore {
    fun observeAppearances(): Flow<Map<Long, ProfileAppearance>>
    suspend fun setAppearance(sessionId: Long, appearance: ProfileAppearance)
    suspend fun getAppearance(sessionId: Long): ProfileAppearance?
    suspend fun removeAppearance(sessionId: Long)
}

class InMemoryProfileAppearanceStore : ProfileAppearanceStore {
    private val state = MutableStateFlow<Map<Long, ProfileAppearance>>(emptyMap())

    override fun observeAppearances(): Flow<Map<Long, ProfileAppearance>> = state

    override suspend fun setAppearance(sessionId: Long, appearance: ProfileAppearance) {
        state.value = state.value + (sessionId to appearance)
    }

    override suspend fun getAppearance(sessionId: Long): ProfileAppearance? =
        state.value[sessionId]

    override suspend fun removeAppearance(sessionId: Long) {
        state.value = state.value - sessionId
    }
}

class DataStoreProfileAppearanceStore(
    private val preferencesDataStore: com.example.data.local.datastore.UserPreferencesDataStore
) : ProfileAppearanceStore {

    override fun observeAppearances(): Flow<Map<Long, ProfileAppearance>> =
        preferencesDataStore.profileAppearancesFlow

    override suspend fun setAppearance(sessionId: Long, appearance: ProfileAppearance) {
        preferencesDataStore.setProfileAppearance(sessionId, appearance)
    }

    override suspend fun getAppearance(sessionId: Long): ProfileAppearance? =
        preferencesDataStore.getProfileAppearance(sessionId)

    override suspend fun removeAppearance(sessionId: Long) {
        preferencesDataStore.removeProfileAppearance(sessionId)
    }
}

fun defaultAppearanceForSession(sessionId: Long): ProfileAppearance {
    val colors = ProfileColorOption.entries
    val color = colors[(kotlin.math.abs(sessionId) % colors.size).toInt()]
    return ProfileAppearance(
        iconKey = ProfileIconOption.GLOBE.key,
        colorKey = color.key
    )
}
