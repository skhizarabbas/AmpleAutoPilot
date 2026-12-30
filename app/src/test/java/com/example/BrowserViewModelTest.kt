package com.example

import com.example.domain.model.ActivityLog
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.AppSettings
import com.example.domain.model.BrowserSession
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import com.example.domain.repository.ActivityLogRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.engine.EngineReadiness
import com.example.engine.EngineResult
import com.example.engine.EngineStatus
import com.example.engine.WebBrowserEngine
import com.example.engine.browser.BrowserTabRuntimeState
import com.example.engine.browser.BrowserTabStateStore
import com.example.engine.browser.BrowserUrlValidator
import com.example.engine.browser.ProfileStorageModel
import com.example.engine.browser.UrlValidationResult
import com.example.engine.profile.ProfileOperationResult
import com.example.engine.profile.ProfileStorageStatus
import com.example.engine.profile.WebKitProfileNaming
import com.example.ui.browser.BrowserViewModel
import com.example.ui.state.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `restores active tab switches creates closes individual and closes all tabs cleanly`() = runTest {
        val repo = InMemoryBrowserSessionRepository()
        val sessionId = repo.createSession(
            BrowserSession(name = "Work", startUrl = "https://example.org")
        )
        val firstTabId = repo.getTabsForSessionOnce(sessionId).first().id
        val secondTabId = repo.addTab(
            SessionTab(sessionId = sessionId, title = "Docs", url = "https://developer.android.com", isActive = true)
        )

        val engine = FakeWebBrowserEngine()
        val logs = InMemoryActivityLogRepo()
        val viewModel = BrowserViewModel(
            sessionId = sessionId,
            sessionRepository = repo,
            settingsRepository = InMemorySettingsRepo(),
            activityLogRepository = logs,
            browserEngine = engine
        )

        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect()
        }
        advanceUntilIdle()

        // Restores previously saved active tab (secondTabId)
        val initial = viewModel.uiState.value as UiState.Success
        assertEquals(2, initial.data.tabs.size)
        assertEquals(secondTabId, initial.data.activeTab?.id)
        assertEquals(ProfileStorageModel.SHARED_PROCESS_WEBVIEW, initial.data.engineStatus.storageModel)
        assertFalse(initial.data.engineStatus.supportsIsolation)

        // Switch back to first tab
        viewModel.switchTab(firstTabId)
        advanceUntilIdle()
        assertEquals(firstTabId, (viewModel.uiState.value as UiState.Success).data.activeTab?.id)

        // Navigate with bare domain normalization
        viewModel.navigateToAddress("kotlinlang.org")
        advanceUntilIdle()
        assertEquals("https://kotlinlang.org", engine.lastLoadedUrl)
        assertNull(viewModel.addressError.value)

        // Reject dangerous javascript: scheme
        viewModel.navigateToAddress("javascript:alert(1)")
        assertNotNull(viewModel.addressError.value)

        // Create third tab
        viewModel.createNewTab("https://example.com")
        advanceUntilIdle()
        val afterCreate = (viewModel.uiState.value as UiState.Success).data
        assertEquals(3, afterCreate.tabs.size)
        val thirdTabId = afterCreate.activeTab!!.id

        // Close active third tab -> selects remaining tab and releases engine tab
        viewModel.closeTab(thirdTabId)
        advanceUntilIdle()
        assertTrue(thirdTabId in engine.releasedTabs)
        val afterCloseOne = (viewModel.uiState.value as UiState.Success).data
        assertEquals(2, afterCloseOne.tabs.size)
        assertNotNull(afterCloseOne.activeTab)

        // Close all tabs -> empty tab state & session released
        viewModel.closeAllTabs()
        advanceUntilIdle()
        assertTrue(sessionId in engine.releasedSessions)
        val afterCloseAll = (viewModel.uiState.value as UiState.Success).data
        assertTrue(afterCloseAll.tabs.isEmpty())
        assertNull(afterCloseAll.activeTab)

        // Clear shared browsing data logs honestly
        viewModel.clearSharedBrowsingData()
        advanceUntilIdle()
        assertTrue(engine.clearedSharedData)
        assertTrue(logs.entries.any { it.category == "BROWSER" })

        job.cancel()
    }

    @Test
    fun `resolveActiveTab handles process recreation fallback hierarchy`() {
        val t1 = SessionTab(id = 1, sessionId = 5, title = "One", url = "https://one.example", isActive = false)
        val t2 = SessionTab(id = 2, sessionId = 5, title = "Two", url = "https://two.example", isActive = true)
        val sessionWithExplicit = BrowserSession(id = 5, name = "S", startUrl = "https://one.example", activeTabId = 1)
        val sessionWithoutExplicit = BrowserSession(id = 5, name = "S", startUrl = "https://one.example", activeTabId = null)

        assertEquals(1L, BrowserViewModel.resolveActiveTab(sessionWithExplicit, listOf(t1, t2))?.id)
        assertEquals(2L, BrowserViewModel.resolveActiveTab(sessionWithoutExplicit, listOf(t1, t2))?.id)
        assertNull(BrowserViewModel.resolveActiveTab(sessionWithExplicit, emptyList()))
    }

    private class FakeWebBrowserEngine : WebBrowserEngine {
        private val store = BrowserTabStateStore()
        var lastLoadedUrl: String? = null
        val releasedTabs = mutableSetOf<Long>()
        val releasedSessions = mutableSetOf<Long>()
        var clearedSharedData = false
        var paused = false
        var lowMemoryConfigured = false

        override val engineId: String = "fake-webview-v2"
        override val displayName: String = "Fake WebView Runtime"

        override fun inspectStatus(): EngineStatus = EngineStatus(
            engineId = engineId,
            displayName = displayName,
            readiness = EngineReadiness.READY,
            summary = "Test runtime",
            supportsIsolation = false,
            supportsFingerprintProtection = false,
            storageModel = ProfileStorageModel.SHARED_PROCESS_WEBVIEW
        )

        override suspend fun prepareSession(session: BrowserSession): EngineResult<Unit> = EngineResult.Success(Unit)
        override suspend fun openTab(session: BrowserSession, tab: SessionTab): EngineResult<Unit> {
            store.getOrCreate(tab.id, session.id, tab.url, tab.title)
            return EngineResult.Success(Unit)
        }
        override suspend fun releaseSession(sessionId: Long): EngineResult<Unit> {
            releasedSessions.add(sessionId)
            store.removeSession(sessionId)
            return EngineResult.Success(Unit)
        }

        override fun observeTabState(
            tabId: Long,
            sessionId: Long,
            initialUrl: String,
            initialTitle: String
        ): StateFlow<BrowserTabRuntimeState> = store.getOrCreate(tabId, sessionId, initialUrl, initialTitle)

        override fun loadUrl(tabId: Long, rawUrl: String): EngineResult<String> {
            return when (val v = BrowserUrlValidator.validateAndNormalize(rawUrl)) {
                is UrlValidationResult.Valid -> {
                    lastLoadedUrl = v.normalizedUrl
                    store.onPageStarted(tabId, v.normalizedUrl, canGoBack = true, canGoForward = false)
                    EngineResult.Success(v.normalizedUrl)
                }
                is UrlValidationResult.Invalid -> EngineResult.Failure(v.reason)
            }
        }

        override fun goBack(tabId: Long): EngineResult<Unit> = EngineResult.Success(Unit)
        override fun goForward(tabId: Long): EngineResult<Unit> = EngineResult.Success(Unit)
        override fun reload(tabId: Long): EngineResult<Unit> = EngineResult.Success(Unit)
        override fun stopLoading(tabId: Long): EngineResult<Unit> {
            store.onStopped(tabId)
            return EngineResult.Success(Unit)
        }
        override fun dismissError(tabId: Long) = store.clearError(tabId)
        override fun clearPendingDownload(tabId: Long) = store.setPendingDownload(tabId, null)
        override fun releaseTab(tabId: Long) {
            releasedTabs.add(tabId)
            store.removeTab(tabId)
        }
        override fun pauseEngine() { paused = true }
        override fun resumeTab(tabId: Long) = Unit
        override fun configureLowMemoryMode(enabled: Boolean) { lowMemoryConfigured = enabled }
        override fun clearSharedBrowsingData(onComplete: (Boolean) -> Unit) {
            clearedSharedData = true
            onComplete(true)
        }
        override fun setMetadataPersistenceCallback(
            callback: ((Long, String, String, Boolean, Boolean) -> Unit)?
        ) = Unit

        override fun isMultiProfileSupported(): Boolean = false

        override fun getSessionStorageStatus(sessionId: Long): ProfileStorageStatus =
            ProfileStorageStatus.SHARED_STORAGE

        override fun getSessionProfileName(sessionId: Long, persistedName: String?): String =
            WebKitProfileNaming.resolveForSession(sessionId, persistedName)

        override fun prepareSessionProfile(sessionId: Long, persistedName: String?): ProfileStorageStatus =
            ProfileStorageStatus.SHARED_STORAGE

        override fun clearProfileCookies(
            sessionId: Long,
            profileName: String,
            onComplete: (ProfileOperationResult) -> Unit
        ) {
            onComplete(ProfileOperationResult.UnsupportedFallback("Shared fallback mode"))
        }

        override fun clearProfileWebStorage(sessionId: Long, profileName: String): ProfileOperationResult =
            ProfileOperationResult.UnsupportedFallback("Shared fallback mode")

        override fun deleteProfileData(
            sessionId: Long,
            profileName: String,
            releaseActiveWebViewsFirst: Boolean
        ): ProfileOperationResult =
            ProfileOperationResult.UnsupportedFallback("Shared fallback mode")

        override fun activeWebViewCountForSession(sessionId: Long): Int = 0
    }

    private class InMemoryBrowserSessionRepository : SessionRepository {
        private val sessions = MutableStateFlow<List<BrowserSession>>(emptyList())
        private val tabs = MutableStateFlow<List<SessionTab>>(emptyList())
        private var nextSessionId = 1L
        private var nextTabId = 100L

        override fun observeSessions(query: String, statusFilter: SessionStatus?): Flow<List<BrowserSession>> = sessions
        override fun observeSessionById(sessionId: Long): Flow<BrowserSession?> =
            sessions.map { list -> list.firstOrNull { it.id == sessionId } }
        override fun observeTabsForSession(sessionId: Long): Flow<List<SessionTab>> =
            tabs.map { list -> list.filter { it.sessionId == sessionId } }
        override suspend fun getTabsForSessionOnce(sessionId: Long): List<SessionTab> =
            tabs.value.filter { it.sessionId == sessionId }
        override suspend fun getSessionById(id: Long): BrowserSession? =
            sessions.value.firstOrNull { it.id == id }

        override suspend fun createSession(session: BrowserSession): Long {
            val id = nextSessionId++
            val tabId = nextTabId++
            sessions.value = sessions.value + session.copy(id = id, activeTabId = tabId, tabCount = 1)
            tabs.value = tabs.value + SessionTab(id = tabId, sessionId = id, title = session.name, url = session.startUrl, isActive = true)
            return id
        }

        override suspend fun updateSession(session: BrowserSession) {
            sessions.value = sessions.value.map { if (it.id == session.id) session else it }
        }
        override suspend fun deleteSession(sessionId: Long, sessionName: String) {
            sessions.value = sessions.value.filterNot { it.id == sessionId }
            tabs.value = tabs.value.filterNot { it.sessionId == sessionId }
        }
        override suspend fun togglePin(sessionId: Long, pinned: Boolean) = Unit
        override suspend fun updateStatus(sessionId: Long, status: SessionStatus) = Unit

        override suspend fun addTab(tab: SessionTab): Long {
            val id = nextTabId++
            val updatedTabs = if (tab.isActive) {
                tabs.value.map { if (it.sessionId == tab.sessionId) it.copy(isActive = false) else it }
            } else tabs.value
            tabs.value = updatedTabs + tab.copy(id = id)
            if (tab.isActive) {
                sessions.value = sessions.value.map {
                    if (it.id == tab.sessionId) it.copy(activeTabId = id) else it
                }
            }
            return id
        }

        override suspend fun deleteTab(tabId: Long) {
            tabs.value = tabs.value.filterNot { it.id == tabId }
        }

        override suspend fun setActiveTab(sessionId: Long, tabId: Long?) {
            tabs.value = tabs.value.map {
                if (it.sessionId == sessionId) it.copy(isActive = it.id == tabId) else it
            }
            sessions.value = sessions.value.map {
                if (it.id == sessionId) it.copy(activeTabId = tabId) else it
            }
        }

        override suspend fun updateTabMetadata(
            tabId: Long,
            title: String,
            url: String,
            canGoBack: Boolean,
            canGoForward: Boolean
        ) {
            tabs.value = tabs.value.map {
                if (it.id == tabId) it.copy(title = title, url = url, canGoBack = canGoBack, canGoForward = canGoForward)
                else it
            }
        }

        override suspend fun closeTabAndSelectNext(sessionId: Long, tabId: Long): Long? {
            val existing = tabs.value.filter { it.sessionId == sessionId }
            val remaining = existing.filterNot { it.id == tabId }
            tabs.value = tabs.value.filterNot { it.id == tabId }
            val next = remaining.lastOrNull()?.id
            setActiveTab(sessionId, next)
            return next
        }

        override suspend fun closeAllTabs(sessionId: Long) {
            tabs.value = tabs.value.filterNot { it.sessionId == sessionId }
            setActiveTab(sessionId, null)
        }

        override suspend fun markSessionOpened(sessionId: Long) = Unit

        override suspend fun updateSessionProfileMetadata(
            sessionId: Long,
            profileName: String,
            storageMode: String
        ) {
            sessions.value = sessions.value.map {
                if (it.id == sessionId) {
                    it.copy(webkitProfileName = profileName, storageMode = storageMode)
                } else {
                    it
                }
            }
        }
    }

    private class InMemoryActivityLogRepo : ActivityLogRepository {
        val entries = mutableListOf<ActivityLog>()
        override fun observeRecentLogs(limit: Int): Flow<List<ActivityLog>> = MutableStateFlow(entries)
        override suspend fun log(category: String, message: String, severity: ActivitySeverity) {
            entries.add(ActivityLog(category = category, message = message, severity = severity))
        }
        override suspend fun pruneOlderThan(cutoffMillis: Long): Int = 0
        override suspend fun clearAll() = entries.clear()
    }

    private class InMemorySettingsRepo : SettingsRepository {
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
}
