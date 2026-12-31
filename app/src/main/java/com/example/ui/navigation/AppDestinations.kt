package com.example.ui.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WebAsset
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WebAsset
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.serialization.Serializable

@Serializable
sealed interface AppRoute {
    @Serializable
    data object Dashboard : AppRoute

    @Serializable
    data object Sessions : AppRoute

    @Serializable
    data object Proxies : AppRoute

    @Serializable
    data object Automation : AppRoute

    @Serializable
    data object Settings : AppRoute

    @Serializable
    data class Browser(val sessionId: Long) : AppRoute

    @Serializable
    data object ExperimentalGeckoPoc : AppRoute
}

enum class TopLevelDestination(
    val route: AppRoute,
    val key: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    DASHBOARD(
        route = AppRoute.Dashboard,
        key = "dashboard",
        label = "Dashboard",
        selectedIcon = Icons.Filled.Dashboard,
        unselectedIcon = Icons.Outlined.Dashboard,
        testTag = "nav_dashboard"
    ),
    SESSIONS(
        route = AppRoute.Sessions,
        key = "sessions",
        label = "Sessions",
        selectedIcon = Icons.Filled.WebAsset,
        unselectedIcon = Icons.Outlined.WebAsset,
        testTag = "nav_sessions"
    ),
    PROXIES(
        route = AppRoute.Proxies,
        key = "proxies",
        label = "Proxies",
        selectedIcon = Icons.Filled.Hub,
        unselectedIcon = Icons.Outlined.Hub,
        testTag = "nav_proxies"
    ),
    AUTOMATION(
        route = AppRoute.Automation,
        key = "automation",
        label = "Automation",
        selectedIcon = Icons.Filled.Schedule,
        unselectedIcon = Icons.Outlined.Schedule,
        testTag = "nav_automation"
    ),
    SETTINGS(
        route = AppRoute.Settings,
        key = "settings",
        label = "Settings",
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_settings"
    );

    companion object {
        fun fromKey(key: String): TopLevelDestination =
            entries.firstOrNull { it.key == key } ?: DASHBOARD
    }
}
