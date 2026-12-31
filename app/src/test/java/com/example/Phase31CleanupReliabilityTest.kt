package com.example

import android.content.Context
import android.webkit.WebView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.db.AmpleAutoPilotDatabase
import com.example.data.repository.RoomActivityLogRepository
import com.example.data.repository.RoomAutomationRepository
import com.example.data.repository.RoomSessionRepository
import com.example.domain.model.ActivityLog
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.AppSettings
import com.example.domain.model.AutomationSchedule
import com.example.domain.model.BrowserSession
import com.example.domain.model.ProxyProfile
import com.example.domain.model.SessionStatus
import com.example.domain.model.SessionTab
import com.example.domain.repository.ActivityLogRepository
import com.example.domain.repository.ProxyRepository
import com.example.domain.repository.SessionRepository
import com.example.domain.repository.SettingsRepository
import com.example.engine.EngineReadiness
import com.example.engine.EngineResult
import com.example.engine.EngineStatus
import com.example.engine.WebBrowserEngine
import com.example.engine.browser.BrowserTabRuntimeState
import com.example.engine.browser.BrowserTabStateStore
import com.example.engine.browser.ProfileStorageModel
import com.example.engine.profile.ProfileOperationResult
import com.example.engine.profile.ProfileStorageStatus
import com.example.engine.profile.WebKitProfileBridge
import com.example.engine.profile.WebKitProfileNaming
import com.example.engine.webview.AndroidWebViewBrowserEngine
import com.example.ui.browser.BrowserViewModel
import com.example.ui.sessions.SessionsViewModel
import com.example.ui.state.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Phase 3.1 Cleanup Reliability tests (unit + Robolectric JVM tests).
 *
 * Uses deterministic fakes/mocks for WebKitProfileBridge and WebBrowserEngine to verify
 * cookie cleanup result propagation, session retention on failed profile deletion,
 * retry flows, duplicate-deletion deduplication, and shared-storage fallback safety.
 * Note: Mocked tests do NOT prove actual Chromium on-disk storage isolation on a physical device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase31CleanupReliabilityTest {

    private lateinit var context: Context
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `clearProfileCookies reports Success only when cookie manager callback returns true`() {
        val bridge = ConfigurableCookieBridge(
            supported = true,
            cookieCallbackResult = true
        )
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        val results = mutableListOf<ProfileOperationResult>()
        engine.clearProfileCookies(1L, "ample_session_1") { results.add(it) }

        assertEquals(1, results.size)
        val result = results.single()
        assertTrue("Expected Success, got $result", result is ProfileOperationResult.Success)
        assertTrue((result as ProfileOperationResult.Success).message.contains("ample_session_1"))
    }

    @Test
    fun `clearProfileCookies reports Failure when cookie manager callback returns false`() {
        val bridge = ConfigurableCookieBridge(
            supported = true,
            cookieCallbackResult = false
        )
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        val results = mutableListOf<ProfileOperationResult>()
        engine.clearProfileCookies(2L, "ample_session_2") { results.add(it) }

        assertEquals(1, results.size)
        val result = results.single()
        assertTrue("Expected Failure when callback returns false, got $result", result is ProfileOperationResult.Failure)
        val failure = result as ProfileOperationResult.Failure
        assertTrue(failure.reason.contains("ample_session_2"))
        assertTrue(failure.reason.contains("false", ignoreCase = true))
    }

    @Test
    fun `clearProfileCookies reports Failure with cause when bridge throws exception`() {
        val bridge = ConfigurableCookieBridge(
            supported = true,
            throwOnClearCookies = IllegalStateException("ProfileStore IPC failure")
        )
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        val results = mutableListOf<ProfileOperationResult>()
        engine.clearProfileCookies(3L, "ample_session_3") { results.add(it) }

        assertEquals(1, results.size)
        val result = results.single()
        assertTrue("Expected Failure when exception thrown, got $result", result is ProfileOperationResult.Failure)
        val failure = result as ProfileOperationResult.Failure
        assertTrue(failure.reason.contains("ProfileStore IPC failure"))
        assertTrue(failure.cause is IllegalStateException)
    }

    @Test
    fun `clearProfileCookies invokes caller callback at most once even if bridge misbehaves`() {
        val bridge = ConfigurableCookieBridge(
            supported = true,
            cookieCallbackResult = false,
            returnFalseAfterInvokingCallback = true
        )
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        val results = mutableListOf<ProfileOperationResult>()
        engine.clearProfileCookies(4L, "ample_session_4") { results.add(it) }

        assertEquals("onComplete must only be invoked once", 1, results.size)
        assertTrue(results.single() is ProfileOperationResult.Failure)
    }

    @Test
    fun `cookie cleanup failure propagates cleanly to BrowserViewModel and SessionsViewModel without false success`() = runTest {
        val sessionRepo = InMemorySessionRepo()
        val logRepo = InMemoryLogRepo()
        val sessionId = sessionRepo.createSession(
            BrowserSession(name = "QA Profile", startUrl = "https://example.org", webkitProfileName = "ample_session_1")
        )
        val session = sessionRepo.getSessionById(sessionId)!!

        val bridge = ConfigurableCookieBridge(supported = true, cookieCallbackResult = false)
        val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)

        // BrowserViewModel propagation
        val browserVm = BrowserViewModel(
            sessionId = sessionId,
            sessionRepository = sessionRepo,
            settingsRepository = InMemorySettingsRepo(),
            activityLogRepository = logRepo,
            browserEngine = engine
        )
        val browserJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            browserVm.uiState.collect()
        }
        advanceUntilIdle()

        browserVm.clearProfileCookies()
        advanceUntilIdle()

        val browserMsg = browserVm.snackbarMessage.value
        assertNotNull(browserMsg)
        assertTrue(browserMsg!!.contains("did not succeed", ignoreCase = true))
        assertTrue(logRepo.logs.any { it.category == "PROFILE" && it.severity == ActivitySeverity.ERROR })
        browserJob.cancel()

        // SessionsViewModel propagation
        val sessionsVm = SessionsViewModel(
            sessionRepository = sessionRepo,
            proxyRepository = EmptyProxyRepo(),
            settingsRepository = InMemorySettingsRepo(),
            webBrowserEngine = engine,
            activityLogRepository = logRepo
        )
        sessionsVm.clearSessionProfileCookies(session)
        advanceUntilIdle()

        val sessionsMsg = sessionsVm.snackbarMessage.value
        assertNotNull(sessionsMsg)
        assertFalse("Must not report success on false callback", sessionsMsg!!.startsWith("Cleared cookies"))
        assertTrue(sessionsMsg.contains("did not succeed", ignoreCase = true))
    }

    @Test
    fun `session deletion succeeds and removes Room record only after profile cleanup succeeds`() = runTest {
        val sessionRepo = InMemorySessionRepo()
        val logRepo = InMemoryLogRepo()
        val id = sessionRepo.createSession(
            BrowserSession(name = "Clean Me", startUrl = "https://example.org")
        )
        val session = sessionRepo.getSessionById(id)!!

        val fakeEngine = ControlledDeletionWebBrowserEngine(
            nextDeleteResult = { ProfileOperationResult.Success("Deleted isolated WebKit profile ample_session_$id.") }
        )

        val vm = SessionsViewModel(
            sessionRepository = sessionRepo,
            proxyRepository = EmptyProxyRepo(),
            settingsRepository = InMemorySettingsRepo(),
            webBrowserEngine = fakeEngine,
            activityLogRepository = logRepo
        )
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect()
        }
        advanceUntilIdle()

        vm.deleteSession(session)
        advanceUntilIdle()

        assertEquals(1, fakeEngine.deleteCallCount)
        assertNull("Room session record should be deleted after successful profile cleanup", sessionRepo.getSessionById(id))
        assertEquals(0, (vm.uiState.value as UiState.Success).data.sessions.size)
        assertNull(vm.failedDeletion.value)
        assertTrue(vm.deletingSessionIds.value.isEmpty())
        assertTrue(vm.snackbarMessage.value!!.contains("Deleted \"Clean Me\""))
        collectJob.cancel()
    }

    @Test
    fun `failed profile cleanup preserves Room session record metadata and allows clean retry`() = runTest {
        val sessionRepo = InMemorySessionRepo()
        val logRepo = InMemoryLogRepo()
        val id = sessionRepo.createSession(
            BrowserSession(
                name = "Keep Until Cleaned",
                startUrl = "https://ample.tech",
                webkitProfileName = "ample_session_1",
                storageMode = ProfileStorageStatus.ISOLATED_STORAGE.storageModeKey
            )
        )
        val session = sessionRepo.getSessionById(id)!!

        var shouldFail = true
        val fakeEngine = ControlledDeletionWebBrowserEngine(
            nextDeleteResult = {
                if (shouldFail) {
                    ProfileOperationResult.Failure("ProfileStore.deleteProfile(ample_session_1) returned false.")
                } else {
                    ProfileOperationResult.Success("Deleted isolated WebKit profile ample_session_1.")
                }
            }
        )

        val vm = SessionsViewModel(
            sessionRepository = sessionRepo,
            proxyRepository = EmptyProxyRepo(),
            settingsRepository = InMemorySettingsRepo(),
            webBrowserEngine = fakeEngine,
            activityLogRepository = logRepo
        )
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect()
        }
        advanceUntilIdle()

        // Attempt 1: Profile cleanup fails -> Room record MUST be retained
        vm.deleteSession(session)
        advanceUntilIdle()

        val retained = sessionRepo.getSessionById(id)
        assertNotNull("Room session record MUST be preserved when profile cleanup fails", retained)
        assertEquals("ample_session_1", retained!!.webkitProfileName)
        assertEquals(ProfileStorageStatus.ISOLATED_STORAGE.storageModeKey, retained.storageMode)
        assertEquals(1, (vm.uiState.value as UiState.Success).data.sessions.size)
        assertTrue(vm.deletingSessionIds.value.isEmpty())

        val failure = vm.failedDeletion.value
        assertNotNull("UI must expose failedDeletion state for retry", failure)
        assertEquals(id, failure!!.session.id)
        assertEquals("ample_session_1", failure.profileName)
        assertTrue(failure.reason.contains("retained", ignoreCase = true))
        assertTrue(vm.snackbarMessage.value!!.contains("retained", ignoreCase = true))
        assertTrue(logRepo.logs.any { it.category == "PROFILE" && it.severity == ActivitySeverity.ERROR })

        // Attempt 2: Retry succeeds -> Room record is now deleted and failure UI cleared
        shouldFail = false
        vm.retryFailedDeletion()
        advanceUntilIdle()

        assertEquals(2, fakeEngine.deleteCallCount)
        assertNull("Session should be deleted once retry cleanup succeeds", sessionRepo.getSessionById(id))
        assertEquals(0, (vm.uiState.value as UiState.Success).data.sessions.size)
        assertNull(vm.failedDeletion.value)
        assertTrue(vm.deletingSessionIds.value.isEmpty())
        assertTrue(vm.snackbarMessage.value!!.contains("Deleted \"Keep Until Cleaned\""))
        collectJob.cancel()
    }

    @Test
    fun `exception during profile deletion preserves Room record and avoids duplicate concurrent runs`() = runTest {
        val sessionRepo = InMemorySessionRepo()
        val id = sessionRepo.createSession(
            BrowserSession(name = "Throwing Session", startUrl = "https://example.org")
        )
        val session = sessionRepo.getSessionById(id)!!

        val fakeEngine = ControlledDeletionWebBrowserEngine(
            nextDeleteResult = { throw RuntimeException("Disk I/O locked") }
        )

        val vm = SessionsViewModel(
            sessionRepository = sessionRepo,
            proxyRepository = EmptyProxyRepo(),
            settingsRepository = InMemorySettingsRepo(),
            webBrowserEngine = fakeEngine
        )

        // Rapid double-call before coroutine executes -> deduplicated to 1 deletion attempt
        vm.deleteSession(session)
        vm.deleteSession(session)
        assertTrue(id in vm.deletingSessionIds.value)
        advanceUntilIdle()

        assertEquals("Duplicate concurrent deletion should be ignored", 1, fakeEngine.deleteCallCount)
        assertNotNull("Room session MUST remain intact after exception", sessionRepo.getSessionById(id))
        assertTrue(vm.deletingSessionIds.value.isEmpty())
        assertNotNull(vm.failedDeletion.value)
        assertTrue(vm.failedDeletion.value!!.reason.contains("Disk I/O locked"))
    }

    @Test
    fun `shared-storage fallback deletes session without wiping shared cookies or falsely reporting isolation`() = runTest {
        val sessionRepo = InMemorySessionRepo()
        val id = sessionRepo.createSession(
            BrowserSession(name = "Fallback Session", startUrl = "https://example.org")
        )
        val session = sessionRepo.getSessionById(id)!!

        val fakeEngine = ControlledDeletionWebBrowserEngine(
            multiProfileSupported = false,
            nextDeleteResult = {
                ProfileOperationResult.UnsupportedFallback(
                    "Shared storage mode active: closed session tabs without deleting cookies shared with other sessions."
                )
            }
        )

        val vm = SessionsViewModel(
            sessionRepository = sessionRepo,
            proxyRepository = EmptyProxyRepo(),
            settingsRepository = InMemorySettingsRepo(),
            webBrowserEngine = fakeEngine
        )
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            vm.uiState.collect()
        }
        advanceUntilIdle()

        assertEquals(
            ProfileStorageStatus.SHARED_STORAGE,
            (vm.uiState.value as UiState.Success).data.deviceStorageStatus
        )

        vm.deleteSession(session)
        advanceUntilIdle()

        assertFalse("Shared cookies/WebStorage must NEVER be wiped when deleting one session", fakeEngine.sharedDataWiped)
        assertNull(sessionRepo.getSessionById(id))
        assertNull(vm.failedDeletion.value)
        assertTrue(vm.snackbarMessage.value!!.contains("shared cookies kept", ignoreCase = true))
        assertFalse(vm.snackbarMessage.value!!.contains("isolated", ignoreCase = true))
        collectJob.cancel()
    }

    @Test
    fun `delete inactive profile with saved tabs and linked schedule cascades tabs and clears schedule FK`() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, AmpleAutoPilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val logRepo = RoomActivityLogRepository(db.activityLogDao())
            val sessionRepo = RoomSessionRepository(db.browserSessionDao(), db.sessionTabDao(), logRepo)
            val automationRepo = RoomAutomationRepository(db.automationScheduleDao(), logRepo)

            val sessionId = sessionRepo.createSession(
                BrowserSession(name = "Inactive Profile", startUrl = "https://example.org")
            )
            sessionRepo.addTab(
                SessionTab(sessionId = sessionId, title = "Second Tab", url = "https://example.org/two")
            )
            val scheduleId = automationRepo.upsertSchedule(
                AutomationSchedule(
                    name = "Health Check",
                    targetSessionId = sessionId,
                    intervalMinutes = 60,
                    description = "Page Refresh",
                    isEnabled = true
                )
            )
            assertEquals(2, sessionRepo.getTabsForSessionOnce(sessionId).size)

            // Strict bridge simulating real Chromium ProfileStore: inactive profile exists on disk,
            // is NOT loaded into memory, so deleteProfile succeeds cleanly.
            val bridge = StrictProfileStoreBridge(
                existingOnDisk = mutableSetOf("ample_session_$sessionId"),
                loadedInMemory = mutableSetOf()
            )
            val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)
            val vm = SessionsViewModel(
                sessionRepository = sessionRepo,
                proxyRepository = EmptyProxyRepo(),
                settingsRepository = InMemorySettingsRepo(),
                webBrowserEngine = engine,
                activityLogRepository = logRepo
            )
            val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                vm.uiState.collect()
            }
            advanceUntilIdle()

            val session = sessionRepo.getSessionById(sessionId)!!
            vm.deleteSession(session)
            advanceUntilIdle()

            assertNull("Inactive session must be removed from Room", sessionRepo.getSessionById(sessionId))
            assertTrue("All session_tabs must cascade-delete", sessionRepo.getTabsForSessionOnce(sessionId).isEmpty())
            val updatedSchedule = db.automationScheduleDao().observeAll().first().firstOrNull { it.id == scheduleId }
            assertNotNull("AutomationSchedule must be preserved", updatedSchedule)
            assertNull("AutomationSchedule.targetSessionId must be SET NULL", updatedSchedule!!.targetSessionId)
            assertNull(vm.failedDeletion.value)
            assertFalse("Profile must be removed from ProfileStore", "ample_session_$sessionId" in bridge.existingOnDisk)
            collectJob.cancel()
        } finally {
            db.close()
        }
    }

    @Test
    fun `delete profile with active WebViews releases WebViews before ProfileStore deletion`() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, AmpleAutoPilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val logRepo = RoomActivityLogRepository(db.activityLogDao())
            val sessionRepo = RoomSessionRepository(db.browserSessionDao(), db.sessionTabDao(), logRepo)

            val sessionId = sessionRepo.createSession(
                BrowserSession(name = "Active Tabs Profile", startUrl = "https://example.org")
            )
            val tab2Id = sessionRepo.addTab(
                SessionTab(sessionId = sessionId, title = "Tab 2", url = "https://example.org/tab2")
            )
            val tabs = sessionRepo.getTabsForSessionOnce(sessionId)
            val profileName = "ample_session_$sessionId"

            var activeCountAtDeleteCall = -1
            val bridge = StrictProfileStoreBridge(
                existingOnDisk = mutableSetOf(profileName),
                loadedInMemory = mutableSetOf(),
                allowDeleteWhenLoaded = true
            )
            val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)
            bridge.onBeforeDelete = { activeCountAtDeleteCall = engine.activeWebViewCountForSession(sessionId) }

            // Attach two live WebViews to the session
            tabs.forEach { tab ->
                engine.obtainViewportView(
                    hostContext = context,
                    tabId = tab.id,
                    sessionId = sessionId,
                    initialUrl = tab.url,
                    initialTitle = tab.title,
                    profileName = profileName
                )
            }
            assertEquals(2, engine.activeWebViewCountForSession(sessionId))
            assertTrue(tab2Id > 0L)

            val vm = SessionsViewModel(
                sessionRepository = sessionRepo,
                proxyRepository = EmptyProxyRepo(),
                settingsRepository = InMemorySettingsRepo(),
                webBrowserEngine = engine,
                activityLogRepository = logRepo
            )
            val session = sessionRepo.getSessionById(sessionId)!!
            vm.deleteSession(session)
            advanceUntilIdle()

            assertEquals("All live WebViews must be released BEFORE ProfileStore.deleteProfile", 0, activeCountAtDeleteCall)
            assertEquals(0, engine.activeWebViewCountForSession(sessionId))
            assertNull("Session must be deleted from Room once cleanup succeeds", sessionRepo.getSessionById(sessionId))
            assertTrue("Tabs must cascade-delete", sessionRepo.getTabsForSessionOnce(sessionId).isEmpty())
            assertNull(vm.failedDeletion.value)
        } finally {
            db.close()
        }
    }

    @Test
    fun `delete profile loaded in WebView memory retains Room session and tabs with actionable error and succeeds on retry`() = runTest {
        val db = Room.inMemoryDatabaseBuilder(context, AmpleAutoPilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val logRepo = RoomActivityLogRepository(db.activityLogDao())
            val sessionRepo = RoomSessionRepository(db.browserSessionDao(), db.sessionTabDao(), logRepo)

            val sessionId = sessionRepo.createSession(
                BrowserSession(name = "Opened Session", startUrl = "https://example.org")
            )
            sessionRepo.addTab(
                SessionTab(sessionId = sessionId, title = "Secondary Tab", url = "https://example.org/2")
            )
            val profileName = "ample_session_$sessionId"

            // Strict bridge simulating real Chromium WebView: opening the profile loads it into memory,
            // so ProfileStore.deleteProfile throws IllegalStateException until process restart clears memory.
            val bridge = StrictProfileStoreBridge(
                existingOnDisk = mutableSetOf(profileName),
                loadedInMemory = mutableSetOf(),
                allowDeleteWhenLoaded = false
            )
            val engine = AndroidWebViewBrowserEngine(context, profileBridge = bridge)
            engine.prepareSessionProfile(sessionId, profileName)
            assertTrue(profileName in bridge.loadedInMemory)

            val vm = SessionsViewModel(
                sessionRepository = sessionRepo,
                proxyRepository = EmptyProxyRepo(),
                settingsRepository = InMemorySettingsRepo(),
                webBrowserEngine = engine,
                activityLogRepository = logRepo
            )

            // Attempt 1: Chromium throws IllegalStateException because profile is loaded in memory
            val session = sessionRepo.getSessionById(sessionId)!!
            vm.deleteSession(session)
            advanceUntilIdle()

            // Room session AND its tabs MUST remain intact
            assertNotNull("Room session MUST NOT be deleted when browser cleanup fails", sessionRepo.getSessionById(sessionId))
            assertEquals("Saved tabs MUST NOT be deleted when browser cleanup fails", 2, sessionRepo.getTabsForSessionOnce(sessionId).size)

            val failure = vm.failedDeletion.value
            assertNotNull(failure)
            assertEquals("Profile Loaded In Memory", failure!!.title)
            assertTrue(
                "Error must expose real root cause (IllegalStateException), got: ${failure.reason}",
                failure.reason.contains("IllegalStateException") && failure.reason.contains("loaded in memory", ignoreCase = true)
            )
            assertTrue(
                "Error must give actionable next step (reopen app), got: ${failure.reason}",
                failure.reason.contains("reopen", ignoreCase = true)
            )

            // Simulate app restart (profile still on disk, no longer loaded in memory) -> retry succeeds
            bridge.loadedInMemory.clear()
            vm.retryFailedDeletion()
            advanceUntilIdle()

            assertNull("Session should be deleted once ProfileStore cleanup succeeds", sessionRepo.getSessionById(sessionId))
            assertTrue("Tabs should cascade-delete on retry success", sessionRepo.getTabsForSessionOnce(sessionId).isEmpty())
            assertNull(vm.failedDeletion.value)
        } finally {
            db.close()
        }
    }

    @Test
    fun `database error during session deletion reports Database Deletion Failed instead of Profile Cleanup Failed`() = runTest {
        val throwingRepo = object : InMemorySessionRepo() {
            override suspend fun deleteSession(sessionId: Long, sessionName: String) {
                throw IllegalStateException("SQLite database is locked")
            }
        }
        val id = throwingRepo.createSession(BrowserSession(name = "Locked DB Session", startUrl = "https://example.org"))
        val session = throwingRepo.getSessionById(id)!!

        val fakeEngine = ControlledDeletionWebBrowserEngine(
            nextDeleteResult = { ProfileOperationResult.Success("Deleted isolated WebKit profile ample_session_$id.") }
        )
        val vm = SessionsViewModel(
            sessionRepository = throwingRepo,
            proxyRepository = EmptyProxyRepo(),
            settingsRepository = InMemorySettingsRepo(),
            webBrowserEngine = fakeEngine
        )

        vm.deleteSession(session)
        advanceUntilIdle()

        val failure = vm.failedDeletion.value
        assertNotNull(failure)
        assertEquals("Database Deletion Failed", failure!!.title)
        assertTrue(failure.reason.contains("SQLite database is locked"))
        assertNotNull(throwingRepo.getSessionById(id))
    }

    private class StrictProfileStoreBridge(
        val existingOnDisk: MutableSet<String>,
        val loadedInMemory: MutableSet<String>,
        private val allowDeleteWhenLoaded: Boolean = false
    ) : WebKitProfileBridge {
        var onBeforeDelete: (() -> Unit)? = null

        override fun isMultiProfileSupported(): Boolean = true

        override fun getOrCreateProfile(profileName: String): Boolean {
            existingOnDisk.add(profileName)
            loadedInMemory.add(profileName)
            return true
        }

        override fun setWebViewProfile(webView: WebView, profileName: String): Boolean {
            existingOnDisk.add(profileName)
            loadedInMemory.add(profileName)
            return true
        }

        override fun getWebViewProfileName(webView: WebView): String? = loadedInMemory.lastOrNull()

        override fun clearProfileCookies(profileName: String, onComplete: (Boolean) -> Unit): Boolean {
            onComplete(true)
            return true
        }

        override fun clearProfileWebStorage(profileName: String): Boolean = true

        override fun deleteProfile(profileName: String): Boolean {
            onBeforeDelete?.invoke()
            if (profileName !in existingOnDisk) return true
            if (!allowDeleteWhenLoaded && profileName in loadedInMemory) {
                throw IllegalStateException("Cannot delete profile $profileName because it is loaded in memory")
            }
            loadedInMemory.remove(profileName)
            return existingOnDisk.remove(profileName)
        }

        override fun getAllProfileNames(): List<String> = existingOnDisk.toList()
    }

    private class ConfigurableCookieBridge(
        private val supported: Boolean,
        private val cookieCallbackResult: Boolean = true,
        private val throwOnClearCookies: Throwable? = null,
        private val returnFalseAfterInvokingCallback: Boolean = false
    ) : WebKitProfileBridge {
        override fun isMultiProfileSupported(): Boolean = supported
        override fun getOrCreateProfile(profileName: String): Boolean = supported
        override fun setWebViewProfile(webView: WebView, profileName: String): Boolean = supported
        override fun getWebViewProfileName(webView: WebView): String? = null

        override fun clearProfileCookies(profileName: String, onComplete: (Boolean) -> Unit): Boolean {
            if (!supported) return false
            throwOnClearCookies?.let { throw it }
            onComplete(cookieCallbackResult)
            return !returnFalseAfterInvokingCallback
        }

        override fun clearProfileWebStorage(profileName: String): Boolean = supported
        override fun deleteProfile(profileName: String): Boolean = supported
        override fun getAllProfileNames(): List<String> = emptyList()
    }

    private class ControlledDeletionWebBrowserEngine(
        private val multiProfileSupported: Boolean = true,
        private val nextDeleteResult: () -> ProfileOperationResult
    ) : WebBrowserEngine {
        private val store = BrowserTabStateStore()
        var deleteCallCount: Int = 0
        var sharedDataWiped: Boolean = false

        override val engineId: String = "controlled-test-engine"
        override val displayName: String = "Controlled Test Engine"

        override fun inspectStatus(): EngineStatus = EngineStatus(
            engineId = engineId,
            displayName = displayName,
            readiness = EngineReadiness.READY,
            summary = "Controlled test engine",
            supportsIsolation = multiProfileSupported,
            supportsFingerprintProtection = false,
            storageModel = if (multiProfileSupported) {
                ProfileStorageModel.ISOLATED_CONTAINER
            } else {
                ProfileStorageModel.SHARED_PROCESS_WEBVIEW
            },
            storageStatus = if (multiProfileSupported) {
                ProfileStorageStatus.ISOLATED_STORAGE
            } else {
                ProfileStorageStatus.SHARED_STORAGE
            }
        )

        override suspend fun prepareSession(session: BrowserSession): EngineResult<Unit> = EngineResult.Success(Unit)
        override suspend fun openTab(session: BrowserSession, tab: SessionTab): EngineResult<Unit> = EngineResult.Success(Unit)
        override suspend fun releaseSession(sessionId: Long): EngineResult<Unit> = EngineResult.Success(Unit)
        override fun observeTabState(
            tabId: Long,
            sessionId: Long,
            initialUrl: String,
            initialTitle: String
        ): StateFlow<BrowserTabRuntimeState> = store.getOrCreate(tabId, sessionId, initialUrl, initialTitle)

        override fun loadUrl(tabId: Long, rawUrl: String): EngineResult<String> = EngineResult.Success(rawUrl)
        override fun goBack(tabId: Long): EngineResult<Unit> = EngineResult.Success(Unit)
        override fun goForward(tabId: Long): EngineResult<Unit> = EngineResult.Success(Unit)
        override fun reload(tabId: Long): EngineResult<Unit> = EngineResult.Success(Unit)
        override fun stopLoading(tabId: Long): EngineResult<Unit> = EngineResult.Success(Unit)
        override fun dismissError(tabId: Long) = Unit
        override fun clearPendingDownload(tabId: Long) = Unit
        override fun releaseTab(tabId: Long) = Unit
        override fun pauseEngine() = Unit
        override fun resumeTab(tabId: Long) = Unit
        override fun configureLowMemoryMode(enabled: Boolean) = Unit
        override fun clearSharedBrowsingData(onComplete: (Boolean) -> Unit) {
            sharedDataWiped = true
            onComplete(true)
        }
        override fun setMetadataPersistenceCallback(
            callback: ((Long, String, String, Boolean, Boolean) -> Unit)?
        ) = Unit

        override fun isMultiProfileSupported(): Boolean = multiProfileSupported
        override fun getSessionStorageStatus(sessionId: Long): ProfileStorageStatus =
            if (multiProfileSupported) ProfileStorageStatus.ISOLATED_STORAGE else ProfileStorageStatus.SHARED_STORAGE

        override fun getSessionProfileName(sessionId: Long, persistedName: String?): String =
            WebKitProfileNaming.resolveForSession(sessionId, persistedName)

        override fun prepareSessionProfile(sessionId: Long, persistedName: String?): ProfileStorageStatus =
            getSessionStorageStatus(sessionId)

        override fun clearProfileCookies(
            sessionId: Long,
            profileName: String,
            onComplete: (ProfileOperationResult) -> Unit
        ) {
            onComplete(ProfileOperationResult.Success("Cleared"))
        }

        override fun clearProfileWebStorage(sessionId: Long, profileName: String): ProfileOperationResult =
            ProfileOperationResult.Success("Cleared")

        override fun deleteProfileData(
            sessionId: Long,
            profileName: String,
            releaseActiveWebViewsFirst: Boolean
        ): ProfileOperationResult {
            deleteCallCount += 1
            return nextDeleteResult()
        }

        override fun activeWebViewCountForSession(sessionId: Long): Int = 0
    }

    private open class InMemorySessionRepo : SessionRepository {
        private val sessions = MutableStateFlow<List<BrowserSession>>(emptyList())
        private val tabs = MutableStateFlow<List<SessionTab>>(emptyList())
        private var nextId = 1L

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
            val id = nextId++
            val profileName = WebKitProfileNaming.resolveForSession(id, session.webkitProfileName)
            sessions.value = sessions.value + session.copy(id = id, webkitProfileName = profileName)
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
        override suspend fun addTab(tab: SessionTab): Long = 1L
        override suspend fun deleteTab(tabId: Long) = Unit
        override suspend fun setActiveTab(sessionId: Long, tabId: Long?) = Unit
        override suspend fun updateTabMetadata(tabId: Long, title: String, url: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
        override suspend fun closeTabAndSelectNext(sessionId: Long, tabId: Long): Long? = null
        override suspend fun closeAllTabs(sessionId: Long) = Unit
        override suspend fun markSessionOpened(sessionId: Long) = Unit
        override suspend fun updateSessionProfileMetadata(sessionId: Long, profileName: String, storageMode: String) {
            sessions.value = sessions.value.map {
                if (it.id == sessionId) it.copy(webkitProfileName = profileName, storageMode = storageMode) else it
            }
        }
    }

    private class InMemoryLogRepo : ActivityLogRepository {
        val logs = mutableListOf<ActivityLog>()
        override fun observeRecentLogs(limit: Int): Flow<List<ActivityLog>> = MutableStateFlow(logs)
        override suspend fun log(category: String, message: String, severity: ActivitySeverity) {
            logs.add(ActivityLog(category = category, message = message, severity = severity))
        }
        override suspend fun pruneOlderThan(cutoffMillis: Long): Int = 0
        override suspend fun clearAll() = logs.clear()
    }

    private class EmptyProxyRepo : ProxyRepository {
        override fun observeProxies(): Flow<List<ProxyProfile>> = MutableStateFlow(emptyList())
        override suspend fun upsertProxy(profile: ProxyProfile): Long = 1L
        override suspend fun deleteProxy(profile: ProxyProfile) = Unit
        override suspend fun setProxyEnabled(proxyId: Long, enabled: Boolean) = Unit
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
