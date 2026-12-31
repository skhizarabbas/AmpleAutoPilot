package com.example

import android.content.Context
import android.webkit.WebView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.db.AmpleAutoPilotDatabase
import com.example.data.repository.RoomActivityLogRepository
import com.example.data.repository.RoomSessionRepository
import com.example.domain.model.AppSettings
import com.example.domain.model.BrowserSession
import com.example.domain.model.SessionTab
import com.example.domain.repository.SettingsRepository
import com.example.engine.profile.ProfileOperationResult
import com.example.engine.profile.WebKitProfileBridge
import com.example.engine.profile.WebKitProfileNaming
import com.example.engine.webview.AndroidWebViewBrowserEngine
import com.example.ui.browser.BrowserScreen
import com.example.ui.browser.BrowserViewModel
import com.example.ui.browser.extractCompactHost
import com.example.ui.browser.formatCompactTabLabel
import com.example.ui.theme.AmpleAutoPilotTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BrowserTabStripAndMultiTabTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AmpleAutoPilotDatabase
    private lateinit var logRepo: RoomActivityLogRepository
    private lateinit var sessionRepo: RoomSessionRepository
    private lateinit var settingsRepo: TabStripSettingsRepo
    private lateinit var bridge: TabStripRecordingProfileBridge
    private lateinit var engine: AndroidWebViewBrowserEngine

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AmpleAutoPilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        logRepo = RoomActivityLogRepository(db.activityLogDao())
        sessionRepo = RoomSessionRepository(
            sessionDao = db.browserSessionDao(),
            tabDao = db.sessionTabDao(),
            activityLogRepository = logRepo
        )
        settingsRepo = TabStripSettingsRepo()
        bridge = TabStripRecordingProfileBridge()
        engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `formatCompactTabLabel shortens domains and prefers meaningful titles`() {
        assertEquals(
            "Dashboard",
            formatCompactTabLabel(title = "New Tab", url = "https://www.example.com/app", runtimeTitle = "Dashboard")
        )
        assertEquals(
            "example.com",
            formatCompactTabLabel(title = "New Tab", url = "https://www.example.com/path", runtimeTitle = null)
        )
        assertEquals(
            "github.com",
            formatCompactTabLabel(title = "https://m.github.com/repo", url = "https://m.github.com/repo", runtimeTitle = "")
        )
        assertEquals(
            "Saved Title",
            formatCompactTabLabel(title = "Saved Title", url = "https://alpha.example", runtimeTitle = "New Tab")
        )
        assertEquals(
            "New Tab",
            formatCompactTabLabel(title = "New Tab", url = "about:blank", runtimeTitle = null)
        )
        assertEquals("ample.tech", extractCompactHost("https://www.ample.tech/login"))
    }

    @Test
    fun `top tab strip creates 1, 2, 5, and 10 tabs via plus button and keeps all under same profile`() {
        val sessionId = runBlocking {
            sessionRepo.createSession(
                BrowserSession(name = "Shop Alpha", startUrl = "https://alpha.example")
            )
        }
        val viewModel = BrowserViewModel(
            sessionId = sessionId,
            sessionRepository = sessionRepo,
            settingsRepository = settingsRepo,
            activityLogRepository = logRepo,
            browserEngine = engine
        )

        composeRule.setContent {
            AmpleAutoPilotTheme {
                BrowserScreen(
                    viewModel = viewModel,
                    viewportHost = engine,
                    onExitBrowser = {}
                )
            }
        }

        // Wait for 1 initial tab to load
        waitUntilTabCount(sessionId, 1)
        composeRule.onNodeWithTag("browser_top_tab_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("browser_new_tab_button").assertIsDisplayed()

        // Create 2nd tab via top tab strip '+' button
        composeRule.onNodeWithTag("browser_new_tab_button").performClick()
        waitUntilTabCount(sessionId, 2)

        // Create up to 5 tabs via '+' button
        repeat(3) {
            composeRule.onNodeWithTag("browser_new_tab_button").performClick()
        }
        waitUntilTabCount(sessionId, 5)

        // Create up to 10 tabs via '+' button
        repeat(5) {
            composeRule.onNodeWithTag("browser_new_tab_button").performClick()
        }
        waitUntilTabCount(sessionId, 10)

        val allTabs = runBlocking { sessionRepo.getTabsForSessionOnce(sessionId) }
        assertEquals(10, allTabs.size)
        assertTrue("All 10 tabs must stay in the selected session", allTabs.all { it.sessionId == sessionId })

        val expectedProfile = WebKitProfileNaming.forSessionId(sessionId)
        assertTrue(
            "Every attached WebView must stay bound to the session's isolated profile",
            bridge.assignedProfiles.values.all { it == expectedProfile }
        )

        // Verify horizontal scrolling to both ends of the 10-tab strip works directly without any bottom sheet
        val firstTab = allTabs.first()
        val lastTab = allTabs.last()
        composeRule.onNodeWithTag("browser_tab_strip_list")
            .performScrollToNode(hasTestTag("browser_tab_item_${firstTab.id}"))
        composeRule.onNodeWithTag("browser_tab_item_${firstTab.id}").assertIsDisplayed()

        composeRule.onNodeWithTag("browser_tab_strip_list")
            .performScrollToNode(hasTestTag("browser_tab_item_${lastTab.id}"))
        composeRule.onNodeWithTag("browser_tab_item_${lastTab.id}").assertIsDisplayed().assertIsSelected()
    }

    @Test
    fun `switching tabs via top tab strip updates active tab and embedded viewport page`() {
        val (sessionId, tab1Id, tab2Id, tab3Id) = runBlocking {
            val sid = sessionRepo.createSession(
                BrowserSession(name = "Work Profile", startUrl = "https://one.example")
            )
            val t1 = sessionRepo.getTabsForSessionOnce(sid).first().id
            sessionRepo.updateTabMetadata(t1, "Alpha Page", "https://one.example", canGoBack = false, canGoForward = false)
            val t2 = sessionRepo.addTab(
                SessionTab(sessionId = sid, title = "Beta Page", url = "https://two.example", isActive = false)
            )
            val t3 = sessionRepo.addTab(
                SessionTab(sessionId = sid, title = "Gamma Page", url = "https://three.example", isActive = true)
            )
            Quad(sid, t1, t2, t3)
        }

        val viewModel = BrowserViewModel(
            sessionId = sessionId,
            sessionRepository = sessionRepo,
            settingsRepository = settingsRepo,
            activityLogRepository = logRepo,
            browserEngine = engine
        )

        composeRule.setContent {
            AmpleAutoPilotTheme {
                BrowserScreen(
                    viewModel = viewModel,
                    viewportHost = engine,
                    onExitBrowser = {}
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("browser_viewport_$tab3Id")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("browser_tab_item_$tab3Id").assertIsSelected()
        composeRule.onNodeWithTag("browser_viewport_$tab3Id").assertIsDisplayed()

        // Switch directly to tab 1 using the top tab strip
        composeRule.onNodeWithTag("browser_tab_strip_list")
            .performScrollToNode(hasTestTag("browser_tab_item_$tab1Id"))
        composeRule.onNodeWithTag("browser_tab_item_$tab1Id").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("browser_viewport_$tab1Id")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("browser_tab_item_$tab1Id").assertIsSelected()
        composeRule.onNodeWithTag("browser_viewport_$tab1Id").assertIsDisplayed()
        assertEquals(tab1Id, runBlocking { sessionRepo.getSessionById(sessionId)?.activeTabId })

        // Switch directly to tab 2 using the top tab strip
        composeRule.onNodeWithTag("browser_tab_strip_list")
            .performScrollToNode(hasTestTag("browser_tab_item_$tab2Id"))
        composeRule.onNodeWithTag("browser_tab_item_$tab2Id").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("browser_viewport_$tab2Id")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("browser_tab_item_$tab2Id").assertIsSelected()
        composeRule.onNodeWithTag("browser_viewport_$tab2Id").assertIsDisplayed()
        assertEquals(tab2Id, runBlocking { sessionRepo.getSessionById(sessionId)?.activeTabId })
    }

    @Test
    fun `closing inactive tab preserves active tab while closing active tab switches cleanly`() {
        val (sessionId, tab1Id, tab2Id, tab3Id) = runBlocking {
            val sid = sessionRepo.createSession(
                BrowserSession(name = "Ads Profile", startUrl = "https://first.example")
            )
            val t1 = sessionRepo.getTabsForSessionOnce(sid).first().id
            sessionRepo.updateTabMetadata(t1, "First", "https://first.example", canGoBack = false, canGoForward = false)
            val t2 = sessionRepo.addTab(
                SessionTab(sessionId = sid, title = "Second", url = "https://second.example", isActive = false)
            )
            val t3 = sessionRepo.addTab(
                SessionTab(sessionId = sid, title = "Third", url = "https://third.example", isActive = false)
            )
            sessionRepo.setActiveTab(sid, t1)
            Quad(sid, t1, t2, t3)
        }

        val viewModel = BrowserViewModel(
            sessionId = sessionId,
            sessionRepository = sessionRepo,
            settingsRepository = settingsRepo,
            activityLogRepository = logRepo,
            browserEngine = engine
        )

        composeRule.setContent {
            AmpleAutoPilotTheme {
                BrowserScreen(
                    viewModel = viewModel,
                    viewportHost = engine,
                    onExitBrowser = {}
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("browser_viewport_$tab1Id")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("browser_tab_item_$tab1Id").assertIsSelected()

        // Close INACTIVE tab 3 via its inline 'X' button -> tab 1 MUST remain active and visible
        composeRule.onNodeWithTag("browser_tab_strip_list")
            .performScrollToNode(hasTestTag("browser_tab_close_$tab3Id"))
        composeRule.onNodeWithTag("browser_tab_close_$tab3Id").performClick()

        waitUntilTabCount(sessionId, 2)
        composeRule.waitForIdle()
        assertEquals(tab1Id, runBlocking { sessionRepo.getSessionById(sessionId)?.activeTabId })
        composeRule.onNodeWithTag("browser_tab_item_$tab1Id").assertIsSelected()
        composeRule.onNodeWithTag("browser_tab_item_$tab2Id").assertIsNotSelected()
        composeRule.onNodeWithTag("browser_viewport_$tab1Id").assertIsDisplayed()

        // Now close ACTIVE tab 1 -> remaining tab 2 MUST become active and visible
        composeRule.onNodeWithTag("browser_tab_close_$tab1Id").performClick()

        waitUntilTabCount(sessionId, 1)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("browser_viewport_$tab2Id")).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(tab2Id, runBlocking { sessionRepo.getSessionById(sessionId)?.activeTabId })
        composeRule.onNodeWithTag("browser_tab_item_$tab2Id").assertIsSelected()
        composeRule.onNodeWithTag("browser_viewport_$tab2Id").assertIsDisplayed()
    }

    @Test
    fun `compact profile pill replaces bulky status bar and preserves isolation across profiles`() {
        val (sessionAId, sessionBId) = runBlocking {
            val a = sessionRepo.createSession(BrowserSession(name = "Profile A", startUrl = "https://a.example"))
            val b = sessionRepo.createSession(BrowserSession(name = "Profile B", startUrl = "https://b.example"))
            sessionRepo.addTab(SessionTab(sessionId = b, title = "B Tab 2", url = "https://b2.example", isActive = true))
            a to b
        }

        val viewModelA = BrowserViewModel(
            sessionId = sessionAId,
            sessionRepository = sessionRepo,
            settingsRepository = settingsRepo,
            activityLogRepository = logRepo,
            browserEngine = engine
        )

        composeRule.setContent {
            AmpleAutoPilotTheme {
                BrowserScreen(
                    viewModel = viewModelA,
                    viewportHost = engine,
                    onExitBrowser = {}
                )
            }
        }

        waitUntilTabCount(sessionAId, 1)
        // Compact profile pill is shown and bulky full-width status bar is removed
        composeRule.onNodeWithTag("browser_profile_pill").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodes(hasTestTag("browser_storage_status_bar")).fetchSemanticsNodes().isEmpty()
        )
        // Bottom bar retains essential navigation without redundant tab-switcher button
        composeRule.onNodeWithTag("browser_back_button").assertIsDisplayed()
        composeRule.onNodeWithTag("browser_forward_button").assertIsDisplayed()
        composeRule.onNodeWithTag("browser_reload_stop_button").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodes(hasTestTag("browser_tabs_button")).fetchSemanticsNodes().isEmpty()
        )

        // Tapping profile pill opens truthful Storage & Isolation details dialog
        composeRule.onNodeWithTag("browser_profile_pill").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Profile Storage & Isolation").assertIsDisplayed()
        composeRule.onNodeWithText("Profile ID: ${WebKitProfileNaming.forSessionId(sessionAId)}").assertIsDisplayed()

        // Confirm Session A and Session B maintain strictly distinct isolated profiles and tabs
        val sessionATabs = runBlocking { sessionRepo.getTabsForSessionOnce(sessionAId) }
        val sessionBTabs = runBlocking { sessionRepo.getTabsForSessionOnce(sessionBId) }
        assertEquals(1, sessionATabs.size)
        assertEquals(2, sessionBTabs.size)

        engine.obtainViewportView(
            hostContext = context,
            tabId = sessionBTabs.first().id,
            sessionId = sessionBId,
            initialUrl = sessionBTabs.first().url,
            initialTitle = sessionBTabs.first().title,
            profileName = WebKitProfileNaming.forSessionId(sessionBId)
        )
        val profileA = WebKitProfileNaming.forSessionId(sessionAId)
        val profileB = WebKitProfileNaming.forSessionId(sessionBId)
        assertNotEquals(profileA, profileB)
        assertTrue(bridge.assignedProfiles.values.contains(profileA))
        assertTrue(bridge.assignedProfiles.values.contains(profileB))
    }

    private fun waitUntilTabCount(sessionId: Long, expectedCount: Int) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            runBlocking { sessionRepo.getTabsForSessionOnce(sessionId).size == expectedCount }
        }
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()
    }

    private data class Quad(val a: Long, val b: Long, val c: Long, val d: Long)

    private class TabStripSettingsRepo : SettingsRepository {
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

    private class TabStripRecordingProfileBridge : WebKitProfileBridge {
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
