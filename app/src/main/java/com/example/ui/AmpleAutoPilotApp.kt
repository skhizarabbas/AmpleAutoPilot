package com.example.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.compose.ui.platform.LocalContext
import com.example.di.AppContainer
import com.example.experimental.geckoview.ui.ExperimentalGeckoPocScreen
import com.example.experimental.geckoview.ui.ExperimentalGeckoViewModel
import com.example.ui.automation.AutomationScreen
import com.example.ui.automation.AutomationViewModel
import com.example.ui.browser.BrowserScreen
import com.example.ui.browser.BrowserViewModel
import com.example.ui.dashboard.DashboardScreen
import com.example.ui.dashboard.DashboardViewModel
import com.example.ui.navigation.AppRoute
import com.example.ui.navigation.TopLevelDestination
import com.example.ui.proxies.ProxiesScreen
import com.example.ui.proxies.ProxiesViewModel
import com.example.ui.sessions.SessionsScreen
import com.example.ui.sessions.SessionsViewModel
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel

@Composable
fun AmpleAutoPilotApp(
    container: AppContainer,
    modifier: Modifier = Modifier
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val isInBrowserRoute = currentDestination?.hasRoute(AppRoute.Browser::class) == true ||
        currentDestination?.hasRoute(AppRoute.ExperimentalGeckoPoc::class) == true
    var openCreateSessionRequested by rememberSaveable { mutableStateOf(false) }

    val dashboardViewModel: DashboardViewModel = viewModel(
        factory = DashboardViewModel.provideFactory(
            dashboardRepository = container.dashboardRepository,
            browserEngine = container.browserEngine,
            proxyEngine = container.proxyEngine,
            maintenanceScheduler = container.maintenanceScheduler
        )
    )
    val sessionsViewModel: SessionsViewModel = viewModel(
        factory = SessionsViewModel.provideFactory(
            sessionRepository = container.sessionRepository,
            proxyRepository = container.proxyRepository,
            settingsRepository = container.settingsRepository,
            webBrowserEngine = container.webBrowserEngine,
            activityLogRepository = container.activityLogRepository,
            appearanceStore = container.profileAppearanceStore
        )
    )
    val proxiesViewModel: ProxiesViewModel = viewModel(
        factory = ProxiesViewModel.provideFactory(
            proxyRepository = container.proxyRepository,
            proxyEngine = container.proxyEngine
        )
    )
    val automationViewModel: AutomationViewModel = viewModel(
        factory = AutomationViewModel.provideFactory(
            automationRepository = container.automationRepository,
            sessionRepository = container.sessionRepository,
            settingsRepository = container.settingsRepository,
            maintenanceScheduler = container.maintenanceScheduler
        )
    )
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.provideFactory(
            settingsRepository = container.settingsRepository,
            activityLogRepository = container.activityLogRepository,
            maintenanceScheduler = container.maintenanceScheduler,
            browserEngine = container.browserEngine,
            proxyEngine = container.proxyEngine
        )
    )

    fun navigateToTopLevel(destination: TopLevelDestination) {
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    var appliedStartupPreference by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!appliedStartupPreference) {
            appliedStartupPreference = true
            val startupKey = runCatching {
                container.settingsRepository.getSettingsSnapshot().defaultStartupTab
            }.getOrDefault("dashboard")
            val target = TopLevelDestination.fromKey(startupKey)
            if (target != TopLevelDestination.DASHBOARD) {
                navigateToTopLevel(target)
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = if (isInBrowserRoute) WindowInsets(0, 0, 0, 0) else WindowInsets.safeDrawing,
            bottomBar = {
                if (!useNavigationRail && !isInBrowserRoute) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp
                    ) {
                        TopLevelDestination.entries.forEach { destination ->
                            val selected = currentDestination?.hasRoute(destination.route::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTopLevel(destination) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                                        contentDescription = destination.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = destination.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(destination.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail && !isInBrowserRoute) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        TopLevelDestination.entries.forEach { destination ->
                            val selected = currentDestination?.hasRoute(destination.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTopLevel(destination) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                                        contentDescription = destination.label
                                    )
                                },
                                label = { Text(destination.label, maxLines = 1) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(destination.testTag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = AppRoute.Dashboard,
                    modifier = Modifier.weight(1f)
                ) {
                    composable<AppRoute.Dashboard> {
                        DashboardScreen(
                            viewModel = dashboardViewModel,
                            onNavigateToSessions = { openCreate ->
                                openCreateSessionRequested = openCreate
                                navigateToTopLevel(TopLevelDestination.SESSIONS)
                            },
                            onNavigateToProxies = {
                                navigateToTopLevel(TopLevelDestination.PROXIES)
                            },
                            onNavigateToAutomation = {
                                navigateToTopLevel(TopLevelDestination.AUTOMATION)
                            }
                        )
                    }
                    composable<AppRoute.Sessions> {
                        SessionsScreen(
                            viewModel = sessionsViewModel,
                            openCreateInitially = openCreateSessionRequested,
                            onConsumeCreateRequest = { openCreateSessionRequested = false },
                            onLaunchSession = { sessionId ->
                                navController.navigate(AppRoute.Browser(sessionId = sessionId))
                            }
                        )
                    }
                    composable<AppRoute.Proxies> {
                        ProxiesScreen(viewModel = proxiesViewModel)
                    }
                    composable<AppRoute.Automation> {
                        AutomationScreen(viewModel = automationViewModel)
                    }
                    composable<AppRoute.Settings> {
                        SettingsScreen(
                            viewModel = settingsViewModel,
                            onOpenExperimentalGeckoPoc = {
                                navController.navigate(AppRoute.ExperimentalGeckoPoc)
                            }
                        )
                    }
                    composable<AppRoute.Browser> { entry ->
                        val route = entry.toRoute<AppRoute.Browser>()
                        val browserViewModel: BrowserViewModel = viewModel(
                            key = "browser_session_${route.sessionId}",
                            factory = BrowserViewModel.provideFactory(
                                sessionId = route.sessionId,
                                sessionRepository = container.sessionRepository,
                                settingsRepository = container.settingsRepository,
                                activityLogRepository = container.activityLogRepository,
                                browserEngine = container.webBrowserEngine
                            )
                        )
                        BrowserScreen(
                            viewModel = browserViewModel,
                            viewportHost = container.browserViewportHost,
                            onExitBrowser = { navController.popBackStack() }
                        )
                    }
                    composable<AppRoute.ExperimentalGeckoPoc> {
                        val appContext = LocalContext.current.applicationContext
                        val pocViewModel: ExperimentalGeckoViewModel = viewModel(
                            key = "phase4b_gecko_poc",
                            factory = ExperimentalGeckoViewModel.provideFactory(appContext)
                        )
                        ExperimentalGeckoPocScreen(
                            viewModel = pocViewModel,
                            onNavigateBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
