package com.example

import com.example.domain.model.AppSettings
import com.example.domain.model.BrowserSession
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import com.example.domain.repository.ProxyRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.ui.sessions.SessionsViewModel
import com.example.ui.state.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionsViewModelTest {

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
    fun `create search edit and delete session updates uiState reactively`() = runTest {
        val fakeSessions = FakeSessionRepository()
        val viewModel = SessionsViewModel(
            sessionRepository = fakeSessions,
            proxyRepository = FakeProxyRepository(),
            settingsRepository = FakeSettingsRepository()
        )

        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect()
        }

        advanceUntilIdle()
        var saved = false
        viewModel.saveSession(
            editingId = null,
            name = "Staging QA",
            startUrl = "https://staging.example.org",
            profileGroup = "QA",
            userAgentPreset = "Android Mobile Standard",
            proxyProfileId = null,
            status = SessionStatus.ACTIVE,
            notes = "Smoke checks",
            isPinned = true,
            onSuccess = { saved = true }
        )
        advanceUntilIdle()

        assertTrue(saved)
        val stateAfterCreate = viewModel.uiState.value as UiState.Success
        assertEquals(1, stateAfterCreate.data.sessions.size)
        val created = stateAfterCreate.data.sessions.first()
        assertEquals("Staging QA", created.name)

        // Search filtering
        viewModel.onSearchQueryChange("nonexistent")
        advanceUntilIdle()
        assertEquals(0, (viewModel.uiState.value as UiState.Success).data.sessions.size)

        viewModel.onSearchQueryChange("Staging")
        advanceUntilIdle()
        assertEquals(1, (viewModel.uiState.value as UiState.Success).data.sessions.size)

        // Edit session
        viewModel.saveSession(
            editingId = created.id,
            name = "Staging QA Updated",
            startUrl = "https://staging.example.org/v2",
            profileGroup = "QA",
            userAgentPreset = "Android Mobile Standard",
            proxyProfileId = null,
            status = SessionStatus.PAUSED,
            notes = "Updated note",
            isPinned = false,
            onSuccess = {}
        )
        advanceUntilIdle()
        val updated = (viewModel.uiState.value as UiState.Success).data.sessions.first()
        assertEquals("Staging QA Updated", updated.name)
        assertEquals(SessionStatus.PAUSED, updated.status)

        // Delete session
        viewModel.deleteSession(updated)
        advanceUntilIdle()
        assertEquals(0, (viewModel.uiState.value as UiState.Success).data.sessions.size)

        collectJob.cancel()
    }

    @Test
    fun `invalid session input sets actionError instead of saving`() = runTest {
        val viewModel = SessionsViewModel(
            sessionRepository = FakeSessionRepository(),
            proxyRepository = FakeProxyRepository(),
            settingsRepository = FakeSettingsRepository()
        )
        viewModel.saveSession(
            editingId = null,
            name = "",
            startUrl = "invalid-url",
            profileGroup = "Default",
            userAgentPreset = "Android Mobile Standard",
            proxyProfileId = null,
            status = SessionStatus.ACTIVE,
            notes = "",
            isPinned = false,
            onSuccess = {}
        )
        assertNotNull(viewModel.actionError.value)
    }

    private class FakeSessionRepository : SessionRepository {
        private val sessions = MutableStateFlow<List<BrowserSession>>(emptyList())
        private val tabs = MutableStateFlow<List<SessionTab>>(emptyList())
        private var nextId = 1L

        override fun observeSessions(query: String, statusFilter: SessionStatus?): Flow<List<BrowserSession>> =
            sessions.map { list ->
                list.filter { s ->
                    (statusFilter == null || s.status == statusFilter) &&
                        (query.isBlank() || s.name.contains(query, ignoreCase = true) || s.startUrl.contains(query, ignoreCase = true))
                }
            }

        override fun observeSessionById(sessionId: Long): Flow<BrowserSession?> =
            sessions.map { list -> list.firstOrNull { it.id == sessionId } }

        override fun observeTabsForSession(sessionId: Long): Flow<List<SessionTab>> =
            tabs.map { list -> list.filter { it.sessionId == sessionId } }

        override suspend fun getTabsForSessionOnce(sessionId: Long): List<SessionTab> =
            tabs.value.filter { it.sessionId == sessionId }

        override suspend fun getSessionById(id: Long): BrowserSession? =
            sessions.value.firstOrNull { it.id == id }

        override suspend fun createSession(session: BrowserSession): Long {
            val id = nextId++
            sessions.value = sessions.value + session.copy(id = id, tabCount = 1)
            return id
        }

        override suspend fun updateSession(session: BrowserSession) {
            sessions.value = sessions.value.map { if (it.id == session.id) session else it }
        }

        override suspend fun deleteSession(sessionId: Long, sessionName: String) {
            sessions.value = sessions.value.filterNot { it.id == sessionId }
        }

        override suspend fun togglePin(sessionId: Long, pinned: Boolean) {
            sessions.value = sessions.value.map { if (it.id == sessionId) it.copy(isPinned = pinned) else it }
        }

        override suspend fun updateStatus(sessionId: Long, status: SessionStatus) {
            sessions.value = sessions.value.map { if (it.id == sessionId) it.copy(status = status) else it }
        }

        override suspend fun addTab(tab: SessionTab): Long {
            val id = nextId++
            tabs.value = tabs.value + tab.copy(id = id)
            return id
        }

        override suspend fun deleteTab(tabId: Long) {
            tabs.value = tabs.value.filterNot { it.id == tabId }
        }

        override suspend fun setActiveTab(sessionId: Long, tabId: Long?) {
            sessions.value = sessions.value.map { if (it.id == sessionId) it.copy(activeTabId = tabId) else it }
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
            tabs.value = tabs.value.filterNot { it.id == tabId }
            val nextId = tabs.value.firstOrNull { it.sessionId == sessionId }?.id
            setActiveTab(sessionId, nextId)
            return nextId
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

    private class FakeProxyRepository : ProxyRepository {
        override fun observeProxies(): Flow<List<ProxyProfile>> = MutableStateFlow(emptyList())
        override suspend fun upsertProxy(profile: ProxyProfile): Long = 1L
        override suspend fun deleteProxy(profile: ProxyProfile) = Unit
        override suspend fun setProxyEnabled(proxyId: Long, enabled: Boolean) = Unit
    }

    private class FakeSettingsRepository : SettingsRepository {
        private val state = MutableStateFlow(AppSettings())
        override fun observeSettings(): Flow<AppSettings> = state
        override suspend fun getSettingsSnapshot(): AppSettings = state.value
        override suspend fun updateDefaultStartupTab(tabKey: String) = Unit
        override suspend fun updateCompactSessionCards(compact: Boolean) = Unit
        override suspend fun updateConfirmBeforeDelete(confirm: Boolean) = Unit
        override suspend fun updateLowMemoryMode(enabled: Boolean) = Unit
        override suspend fun updateLogRetentionDays(days: Int) = Unit
        override suspend fun updateAutoMaintenanceEnabled(enabled: Boolean) = Unit
        override suspend fun recordMaintenanceRun(timestampMillis: Long) = Unit
    }
}
