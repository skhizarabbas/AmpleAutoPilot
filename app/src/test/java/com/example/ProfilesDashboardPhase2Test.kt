package com.example

import android.content.Context
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.db.AmpleAutoPilotDatabase
import com.example.data.repository.RoomActivityLogRepository
import com.example.data.repository.RoomProxyRepository
import com.example.data.repository.RoomSessionRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.BrowserSession
import com.example.domain.model.ProxyProfile
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import com.example.domain.repository.SettingsRepository
import com.example.engine.profile.WebKitProfileBridge
import com.example.engine.profile.WebKitProfileNaming
import com.example.engine.webview.AndroidWebViewBrowserEngine
import com.example.ui.sessions.InMemoryProfileAppearanceStore
import com.example.ui.sessions.ProfileColorOption
import com.example.ui.sessions.ProfileIconOption
import com.example.ui.sessions.ProfileSortOption
import com.example.ui.sessions.SessionsScreen
import com.example.ui.sessions.SessionsViewModel
import com.example.ui.state.UiState
import com.example.ui.theme.AmpleAutoPilotTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProfilesDashboardPhase2Test {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AmpleAutoPilotDatabase
    private lateinit var logRepo: RoomActivityLogRepository
    private lateinit var sessionRepo: RoomSessionRepository
    private lateinit var proxyRepo: RoomProxyRepository
    private lateinit var settingsRepo: Phase2SettingsRepo
    private lateinit var appearanceStore: InMemoryProfileAppearanceStore
    private lateinit var bridge: Phase2RecordingProfileBridge
    private lateinit var engine: AndroidWebViewBrowserEngine
    private lateinit var viewModel: SessionsViewModel

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AmpleAutoPilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        logRepo = RoomActivityLogRepository(db.activityLogDao())
        sessionRepo = RoomSessionRepository(db.browserSessionDao(), db.sessionTabDao(), logRepo)
        proxyRepo = RoomProxyRepository(db.proxyProfileDao(), logRepo)
        settingsRepo = Phase2SettingsRepo()
        appearanceStore = InMemoryProfileAppearanceStore()
        bridge = Phase2RecordingProfileBridge()
        engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)
        viewModel = SessionsViewModel(
            sessionRepository = sessionRepo,
            proxyRepository = proxyRepo,
            settingsRepository = settingsRepo,
            webBrowserEngine = engine,
            activityLogRepository = logRepo,
            appearanceStore = appearanceStore
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `empty state shows friendly create profile action and opens creation dialog`() {
        composeRule.setContent {
            AmpleAutoPilotTheme {
                SessionsScreen(
                    viewModel = viewModel,
                    openCreateInitially = false,
                    onConsumeCreateRequest = {},
                    onLaunchSession = {}
                )
            }
        }

        waitUntilLoaded()
        composeRule.onNodeWithText("No Profiles Yet").assertIsDisplayed()
        composeRule.onNodeWithTag("sessions_empty_action_button").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("session_name_input").assertIsDisplayed()
        composeRule.onNodeWithTag("session_url_input").assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_advanced_settings").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `create profile with icon color inline proxy and edit preserves tabs`() {
        composeRule.setContent {
            AmpleAutoPilotTheme {
                SessionsScreen(
                    viewModel = viewModel,
                    openCreateInitially = false,
                    onConsumeCreateRequest = {},
                    onLaunchSession = {}
                )
            }
        }

        waitUntilLoaded()
        composeRule.onNodeWithTag("create_session_fab").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("session_name_input").performTextInput("Store Alpha")
        composeRule.onNodeWithTag("session_url_input").performTextClearance()
        composeRule.onNodeWithTag("session_url_input").performTextInput("https://store.example")
        // Scroll the outer dialog container past the picker rows so both icon & color swatches are fully exposed
        composeRule.onNodeWithTag("toggle_inline_proxy_button").performScrollTo()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_icon_store").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("profile_color_emerald").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Configure an inline proxy inside profile creation
        composeRule.onNodeWithTag("toggle_inline_proxy_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inline_proxy_name_input").performScrollTo().performTextInput("US Proxy")
        composeRule.onNodeWithTag("inline_proxy_host_input").performScrollTo().performTextInput("198.51.100.10")
        composeRule.onNodeWithTag("inline_proxy_port_input").performScrollTo().performTextInput("8080")
        composeRule.onNodeWithTag("inline_proxy_save_button").performScrollTo().performClick()
        waitUntilProxyCount(1)

        // Expand advanced settings and add a group
        composeRule.onNodeWithTag("toggle_advanced_settings").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("session_group_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("session_group_input").performScrollTo().performTextInput("Retail")

        composeRule.onNodeWithTag("session_save_button").performClick()
        waitUntilSessionCount(1)

        val created = runBlocking { sessionRepo.observeSessions().first().first() }
        assertEquals("Store Alpha", created.name)
        assertEquals("https://store.example", created.startUrl)
        assertEquals("Retail", created.profileGroup)
        assertNotNull(created.proxyProfileId)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            runBlocking { appearanceStore.getAppearance(created.id) != null }
        }
        val savedAppearance = runBlocking { appearanceStore.getAppearance(created.id) }
        assertEquals(
            "Expected store/emerald but got $savedAppearance",
            ProfileIconOption.STORE.key,
            savedAppearance?.iconKey
        )
        assertEquals(
            "Expected store/emerald but got $savedAppearance",
            ProfileColorOption.EMERALD.key,
            savedAppearance?.colorKey
        )

        // Add an extra tab and verify editing keeps existing tabs intact
        runBlocking {
            sessionRepo.addTab(
                SessionTab(sessionId = created.id, title = "Orders", url = "https://store.example/orders")
            )
        }
        composeRule.waitForIdle()

        // Wait for the creation snackbar to auto-dismiss on compact viewports before tapping Edit
        composeRule.mainClock.advanceTimeBy(5_000)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sessions_list")
            .performScrollToNode(hasTestTag("edit_session_${created.id}"))
        composeRule.onNodeWithTag("edit_session_${created.id}").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            runCatching {
                composeRule.onNodeWithTag("session_name_input").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("session_name_input").performTextClearance()
        composeRule.onNodeWithTag("session_name_input").performTextInput("Store Alpha Pro")
        composeRule.onNodeWithTag("session_save_button").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            runBlocking { sessionRepo.getSessionById(created.id)?.name == "Store Alpha Pro" }
        }
        assertEquals(2, runBlocking { sessionRepo.getTabsForSessionOnce(created.id).size })
    }

    @Test
    fun `duplicate creates independent profile container and delete requires confirmation`() {
        var launchedSessionId: Long? = null
        val originalId = runBlocking {
            val id = sessionRepo.createSession(
                BrowserSession(name = "Main Ads", startUrl = "https://ads.example", profileGroup = "Growth")
            )
            sessionRepo.addTab(
                SessionTab(sessionId = id, title = "Reports", url = "https://ads.example/reports")
            )
            appearanceStore.setAppearance(
                id,
                com.example.ui.sessions.ProfileAppearance(
                    iconKey = ProfileIconOption.CAMPAIGN.key,
                    colorKey = ProfileColorOption.AMBER.key
                )
            )
            id
        }

        composeRule.setContent {
            AmpleAutoPilotTheme {
                SessionsScreen(
                    viewModel = viewModel,
                    openCreateInitially = false,
                    onConsumeCreateRequest = {},
                    onLaunchSession = { launchedSessionId = it }
                )
            }
        }

        waitUntilSessionCount(1)

        // Duplicate profile
        composeRule.onNodeWithTag("duplicate_session_$originalId").performClick()
        waitUntilSessionCount(2)

        val sessions = runBlocking { sessionRepo.observeSessions().first() }
        val copy = sessions.first { it.id != originalId }
        assertEquals("Main Ads (Copy)", copy.name)
        assertEquals("Growth", copy.profileGroup)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            runBlocking {
                sessionRepo.getTabsForSessionOnce(copy.id).size == 2 &&
                    appearanceStore.getAppearance(copy.id)?.iconKey == ProfileIconOption.CAMPAIGN.key
            }
        }
        assertEquals(2, runBlocking { sessionRepo.getTabsForSessionOnce(copy.id).size })
        assertEquals(
            ProfileIconOption.CAMPAIGN.key,
            runBlocking { appearanceStore.getAppearance(copy.id)?.iconKey }
        )

        // Confirm independent WebKit profile names when launching both profiles
        val originalProfileName = WebKitProfileNaming.forSessionId(originalId)
        val copyProfileName = WebKitProfileNaming.forSessionId(copy.id)
        assertNotEquals(originalProfileName, copyProfileName)
        engine.obtainViewportView(context, tabId = 1001L, sessionId = originalId, initialUrl = "https://ads.example", initialTitle = "Main", profileName = originalProfileName)
        engine.obtainViewportView(context, tabId = 1002L, sessionId = copy.id, initialUrl = "https://ads.example", initialTitle = "Copy", profileName = copyProfileName)
        assertTrue(bridge.assignedProfiles.values.contains(originalProfileName))
        assertTrue(bridge.assignedProfiles.values.contains(copyProfileName))

        // Verify clicking Open launches that specific profile
        composeRule.onNodeWithTag("sessions_list")
            .performScrollToNode(hasTestTag("launch_session_${copy.id}"))
        composeRule.onNodeWithTag("launch_session_${copy.id}").performClick()
        assertEquals(copy.id, launchedSessionId)

        // Delete requires confirmation: clicking delete opens dialog, Cancel keeps profile
        composeRule.onNodeWithTag("delete_session_${copy.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete Profile?").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(2, runBlocking { sessionRepo.observeSessions().first().size })

        // Confirming delete removes the copy and cleans up its appearance metadata
        composeRule.onNodeWithTag("delete_session_${copy.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_delete_session_button").performClick()
        waitUntilSessionCount(1)
        assertEquals(null, runBlocking { appearanceStore.getAppearance(copy.id) })
    }

    @Test
    fun `search and sorting order profiles accurately`() {
        runBlocking {
            val zId = sessionRepo.createSession(
                BrowserSession(name = "Zulu Shop", startUrl = "https://zulu.example", status = SessionStatus.PAUSED)
            )
            val aId = sessionRepo.createSession(
                BrowserSession(name = "Alpha Work", startUrl = "https://alpha.example", status = SessionStatus.ACTIVE)
            )
            sessionRepo.addTab(SessionTab(sessionId = zId, title = "T2", url = "https://zulu.example/2"))
            sessionRepo.addTab(SessionTab(sessionId = zId, title = "T3", url = "https://zulu.example/3"))
            sessionRepo.createSession(
                BrowserSession(name = "Middle Labs", startUrl = "https://middle.example", status = SessionStatus.ARCHIVED)
            )
            // Keep unused variable explicit
            assertTrue(aId > 0L)
        }

        composeRule.setContent {
            AmpleAutoPilotTheme {
                SessionsScreen(
                    viewModel = viewModel,
                    openCreateInitially = false,
                    onConsumeCreateRequest = {},
                    onLaunchSession = {}
                )
            }
        }

        waitUntilSessionCount(3)

        // Sort Name A–Z
        composeRule.onNodeWithTag("profile_sort_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sort_option_name_asc").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            (viewModel.uiState.value as? UiState.Success)?.data?.sortOption == ProfileSortOption.NAME_ASC
        }
        val byName = (viewModel.uiState.value as UiState.Success).data.sessions.map { it.name }
        assertEquals(listOf("Alpha Work", "Middle Labs", "Zulu Shop"), byName)

        // Sort Most Tabs
        composeRule.onNodeWithTag("profile_sort_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sort_option_most_tabs").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            (viewModel.uiState.value as? UiState.Success)?.data?.sortOption == ProfileSortOption.MOST_TABS
        }
        val byTabs = (viewModel.uiState.value as UiState.Success).data.sessions
        assertEquals("Zulu Shop", byTabs.first().name)
        assertEquals(3, byTabs.first().tabCount)

        // Sort Status (Active -> Paused -> Archived)
        composeRule.onNodeWithTag("profile_sort_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("sort_option_status").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            (viewModel.uiState.value as? UiState.Success)?.data?.sortOption == ProfileSortOption.STATUS
        }
        val byStatus = (viewModel.uiState.value as UiState.Success).data.sessions.map { it.status }
        assertEquals(listOf(SessionStatus.ACTIVE, SessionStatus.PAUSED, SessionStatus.ARCHIVED), byStatus)

        // Search filter
        composeRule.onNodeWithTag("sessions_search_input").performTextInput("Alpha")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            (viewModel.uiState.value as? UiState.Success)?.data?.sessions?.size == 1
        }
        assertEquals("Alpha Work", (viewModel.uiState.value as UiState.Success).data.sessions.first().name)
    }

    private fun waitUntilLoaded() {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            viewModel.uiState.value is UiState.Success
        }
        composeRule.waitForIdle()
    }

    private fun waitUntilSessionCount(expected: Int) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            (viewModel.uiState.value as? UiState.Success)?.data?.sessions?.size == expected
        }
        composeRule.waitForIdle()
    }

    private fun waitUntilProxyCount(expected: Int) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            ShadowLooper.idleMainLooper()
            runBlocking { proxyRepo.observeProxies().first().size == expected }
        }
        composeRule.waitForIdle()
    }

    private class Phase2SettingsRepo : SettingsRepository {
        private val flow = MutableStateFlow(AppSettings())
        override fun observeSettings(): Flow<AppSettings> = flow
        override suspend fun getSettingsSnapshot(): AppSettings = flow.value
        override suspend fun updateDefaultStartupTab(tabKey: String) = Unit
        override suspend fun updateCompactSessionCards(compact: Boolean) = Unit
        override suspend fun updateConfirmBeforeDelete(confirm: Boolean) = Unit
        override suspend fun updateLowMemoryMode(enabled: Boolean) = Unit
        override suspend fun updateLogRetentionDays(days: Int) = Unit
        override suspend fun updateAutoMaintenanceEnabled(enabled: Boolean) = Unit
        override suspend fun recordMaintenanceRun(timestampMillis: Long) = Unit
    }

    private class Phase2RecordingProfileBridge : WebKitProfileBridge {
        val createdProfiles = linkedSetOf<String>()
        val assignedProfiles = mutableMapOf<WebView, String>()

        override fun isMultiProfileSupported(): Boolean = true

        override fun getOrCreateProfile(profileName: String): Boolean {
            createdProfiles.add(profileName)
            return true
        }

        override fun setWebViewProfile(webView: WebView, profileName: String): Boolean {
            assignedProfiles[webView] = profileName
            return true
        }

        override fun getWebViewProfileName(webView: WebView): String? = assignedProfiles[webView]

        override fun clearProfileCookies(profileName: String, onComplete: (Boolean) -> Unit): Boolean {
            onComplete(true)
            return true
        }

        override fun clearProfileWebStorage(profileName: String): Boolean = true

        override fun deleteProfile(profileName: String): Boolean {
            createdProfiles.remove(profileName)
            return true
        }

        override fun getAllProfileNames(): List<String> = createdProfiles.toList()
    }
}
