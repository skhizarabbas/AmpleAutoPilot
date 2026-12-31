package com.example.experimental.geckoview

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebRequestError
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric lifecycle & security tests for [GeckoViewPocEngineImpl] using a fake backend bridge
 * and deterministic timeout scheduler.
 *
 * IMPORTANT: Because native Gecko (`libxul.so`) cannot execute inside a JVM test runner, these
 * tests validate Kotlin state transitions, deterministic handshake binding/timeouts, cross-session
 * conflict rejection, fail-closed gating, router disconnect handling, telemetry redaction, and
 * storage cleanup—NOT live GeckoView network isolation on physical Android hardware.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeckoViewPocEngineLifecycleTest {

    private class FakeHandshakeTimeoutScheduler : HandshakeTimeoutScheduler {
        private data class ScheduledTask(val delayMs: Long, val task: Runnable, var cancelled: Boolean = false)
        private val tasks = mutableListOf<ScheduledTask>()

        override fun schedule(delayMs: Long, task: Runnable): () -> Unit {
            val entry = ScheduledTask(delayMs, task)
            tasks.add(entry)
            return { entry.cancelled = true }
        }

        fun pendingCount(): Int = tasks.count { !it.cancelled }

        fun fireAllPending() {
            val snapshot = tasks.filter { !it.cancelled }
            snapshot.forEach {
                if (!it.cancelled) {
                    it.cancelled = true
                    it.task.run()
                }
            }
        }
    }

    private class FakeGeckoBackendBridge : GeckoBackendBridge {
        var callbacks: GeckoBackendBridge.Callbacks? = null
        var runtimeInitCalls = 0
        val openedSlots = mutableListOf<ExperimentalSessionSlot>()
        val closedSlots = mutableListOf<ExperimentalSessionSlot>()
        val stoppedSlots = mutableListOf<ExperimentalSessionSlot>()
        val reloadedSlots = mutableListOf<ExperimentalSessionSlot>()
        val postedCommands = mutableListOf<JSONObject>()
        val loadedUris = mutableListOf<Pair<ExperimentalSessionSlot, String>>()
        val clearedContextIds = mutableListOf<String>()
        var failStorageClear = false
        var shutdownCalled = false

        override fun initializeRuntime(
            callbacks: GeckoBackendBridge.Callbacks
        ): Result<GeckoBackendBridge.RuntimeInitResult> {
            this.callbacks = callbacks
            runtimeInitCalls++
            return Result.success(
                GeckoBackendBridge.RuntimeInitResult(
                    startupMs = 42L,
                    configFileWritten = true
                )
            )
        }

        override fun openSession(
            slot: ExperimentalSessionSlot,
            callbacks: GeckoBackendBridge.Callbacks
        ): Result<Unit> {
            this.callbacks = callbacks
            openedSlots.add(slot)
            return Result.success(Unit)
        }

        override fun postPortCommand(command: JSONObject): Boolean {
            postedCommands.add(command)
            return true
        }

        override fun loadUri(slot: ExperimentalSessionSlot, uri: String): Result<Unit> {
            loadedUris.add(slot to uri)
            return Result.success(Unit)
        }

        override fun reload(slot: ExperimentalSessionSlot) {
            reloadedSlots.add(slot)
        }

        override fun stop(slot: ExperimentalSessionSlot) {
            stoppedSlots.add(slot)
        }

        override fun clearSessionContextStorage(contextId: String): Result<Unit> {
            if (failStorageClear) {
                return Result.failure(IllegalStateException("Simulated Gecko storage clear error"))
            }
            clearedContextIds.add(contextId)
            return Result.success(Unit)
        }

        override fun closeSession(slot: ExperimentalSessionSlot) {
            closedSlots.add(slot)
        }

        override fun getLiveSession(slot: ExperimentalSessionSlot): GeckoSession? = null

        override fun readMemorySnapshotMb(): Pair<Double?, Double?> = 148.5 to 34.2

        override fun shutdown() {
            shutdownCalled = true
        }
    }

    private fun createEngine(
        fake: FakeGeckoBackendBridge = FakeGeckoBackendBridge(),
        scheduler: FakeHandshakeTimeoutScheduler = FakeHandshakeTimeoutScheduler()
    ): Triple<GeckoViewPocEngineImpl, FakeGeckoBackendBridge, FakeHandshakeTimeoutScheduler> {
        var counter = 0
        val engine = GeckoViewPocEngineImpl(
            backend = fake,
            timeoutScheduler = scheduler,
            handshakeTimeoutMs = 5_000L,
            clockMillis = { 1_700_000_000_000L },
            nonceGenerator = { slot -> "nonce_${slot.sessionId}_${++counter}" }
        )
        return Triple(engine, fake, scheduler)
    }

    private fun connectExtensionReady(fake: FakeGeckoBackendBridge) {
        fake.callbacks?.onExtensionInstalled(
            installed = true,
            handshakeUrl = "moz-extension://test-uuid/handshake.html",
            error = null
        )
        fake.callbacks?.onNativePortConnected(true)
    }

    private fun lastRegisteredNonceFor(fake: FakeGeckoBackendBridge, slot: ExperimentalSessionSlot): String =
        fake.postedCommands
            .last { it.optString("command") == "register_handshake" && it.optString("sessionId") == slot.sessionId }
            .getString("nonce")

    private fun confirmHandshake(
        fake: FakeGeckoBackendBridge,
        slot: ExperimentalSessionSlot,
        tabId: Int,
        nonce: String = lastRegisteredNonceFor(fake, slot),
        cookieStoreId: String = "firefox-default"
    ) {
        fake.callbacks?.onTelemetryMessage(
            JSONObject().apply {
                put("type", "session_handshake_confirmed")
                put("sessionId", slot.sessionId)
                put("nonce", nonce)
                put("tabId", tabId)
                put("cookieStoreId", cookieStoreId)
                put("detail", "Bound ${slot.sessionId} to tabId=$tabId")
            }
        )
    }

    @Test
    fun handshakeSuccessBindsIndependentSessionsAndAllowsSimultaneousNavigation() {
        val (engine, fake, scheduler) = createEngine()

        assertTrue(engine.initializeRuntime().isSuccess)
        connectExtensionReady(fake)

        assertTrue(engine.openSession(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertTrue(engine.openSession(ExperimentalSessionSlot.SESSION_B).isSuccess)

        // Both sessions must load the local moz-extension:// handshake page with distinct nonces
        val nonceA = lastRegisteredNonceFor(fake, ExperimentalSessionSlot.SESSION_A)
        val nonceB = lastRegisteredNonceFor(fake, ExperimentalSessionSlot.SESSION_B)
        assertTrue(fake.loadedUris.any { it.first == ExperimentalSessionSlot.SESSION_A && it.second.contains("nonce=$nonceA") })
        assertTrue(fake.loadedUris.any { it.first == ExperimentalSessionSlot.SESSION_B && it.second.contains("nonce=$nonceB") })
        assertEquals(ExperimentalHandshakeState.PENDING, engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).handshakeState)
        assertEquals(ExperimentalHandshakeState.PENDING, engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B).handshakeState)

        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "192.168.10.1",
            port = 8080,
            username = "userA",
            password = "passA"
        )
        val proxyB = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.SOCKS5,
            host = "192.168.10.2",
            port = 1080,
            username = "userB",
            password = "passB",
            remoteDns = true
        )
        assertTrue(engine.assignProxy(ExperimentalSessionSlot.SESSION_A, proxyA).isSuccess)
        assertTrue(engine.assignProxy(ExperimentalSessionSlot.SESSION_B, proxyB).isSuccess)

        // Confirm both handshakes with distinct trusted tabIds
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_A, tabId = 11, nonce = nonceA)
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_B, tabId = 22, nonce = nonceB)

        val stateA = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        val stateB = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B)
        assertEquals(ExperimentalHandshakeState.BOUND, stateA.handshakeState)
        assertEquals(ExperimentalHandshakeState.BOUND, stateB.handshakeState)
        assertEquals(11, stateA.boundTabId)
        assertEquals(22, stateB.boundTabId)
        assertEquals(0, scheduler.pendingCount())

        // External navigation now succeeds on both sessions simultaneously
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://api.ipify.org?format=json").isSuccess)
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_B, "https://api.ipify.org?format=json").isSuccess)
        assertTrue(fake.loadedUris.contains(ExperimentalSessionSlot.SESSION_A to "https://api.ipify.org?format=json"))
        assertTrue(fake.loadedUris.contains(ExperimentalSessionSlot.SESSION_B to "https://api.ipify.org?format=json"))
    }

    @Test
    fun handshakeTimeoutBlocksNavigationFailClosedAndRecoversOnRetry() {
        val (engine, fake, scheduler) = createEngine()

        engine.initializeRuntime()
        connectExtensionReady(fake)
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.assignProxy(
            ExperimentalSessionSlot.SESSION_A,
            ExperimentalProxyConfig(ExperimentalProxyProtocol.HTTP, "10.0.0.1", 8080)
        )

        // Handshake never confirms -> timeout fires
        assertEquals(1, scheduler.pendingCount())
        scheduler.fireAllPending()

        val timedOutState = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertEquals(ExperimentalHandshakeState.TIMED_OUT, timedOutState.handshakeState)
        assertNull(timedOutState.boundTabId)
        assertTrue(timedOutState.handshakeError.orEmpty().contains("timed out"))

        // External navigation MUST be blocked fail-closed
        val blocked = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.com")
        assertTrue(blocked.isFailure)
        assertFalse(fake.loadedUris.any { it.second == "https://example.com" })

        // Explicit retry starts a fresh nonce handshake and succeeds upon confirmation
        assertTrue(engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertEquals(ExperimentalHandshakeState.PENDING, engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).handshakeState)
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_A, tabId = 41)

        val recovered = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertEquals(ExperimentalHandshakeState.BOUND, recovered.handshakeState)
        assertEquals(41, recovered.boundTabId)
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.com").isSuccess)
    }

    @Test
    fun sessionIdentityConflictAndInvalidNonceAreRejectedFailClosed() {
        val (engine, fake, _) = createEngine()

        engine.initializeRuntime()
        connectExtensionReady(fake)
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.openSession(ExperimentalSessionSlot.SESSION_B)
        engine.assignProxy(
            ExperimentalSessionSlot.SESSION_A,
            ExperimentalProxyConfig(ExperimentalProxyProtocol.HTTP, "10.0.0.1", 8080)
        )
        engine.assignProxy(
            ExperimentalSessionSlot.SESSION_B,
            ExperimentalProxyConfig(ExperimentalProxyProtocol.HTTP, "10.0.0.2", 8080)
        )

        // Session A binds cleanly to tabId = 10
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_A, tabId = 10)
        assertEquals(ExperimentalHandshakeState.BOUND, engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).handshakeState)

        // Attempt 1: Session B sends wrong nonce -> MUST fail closed
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_B, tabId = 20, nonce = "forged_nonce")
        val afterBadNonce = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B)
        assertEquals(ExperimentalHandshakeState.FAILED, afterBadNonce.handshakeState)
        assertNull(afterBadNonce.boundTabId)
        assertTrue(afterBadNonce.handshakeError.orEmpty().contains("nonce mismatch"))

        // Attempt 2: Retry Session B, then try to claim Session A's already-bound tabId = 10 -> MUST fail closed
        engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_B)
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_B, tabId = 10)

        val afterConflict = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B)
        assertEquals(ExperimentalHandshakeState.FAILED, afterConflict.handshakeState)
        assertNull(afterConflict.boundTabId)
        assertTrue(afterConflict.handshakeError.orEmpty().contains("already exclusively bound"))

        // Session A remains undisturbed and exclusively bound to tabId = 10
        val stateA = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertEquals(ExperimentalHandshakeState.BOUND, stateA.handshakeState)
        assertEquals(10, stateA.boundTabId)

        // Session B cannot navigate externally while FAILED
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_B, "https://example.org").isFailure)
    }

    @Test
    fun failClosedBlocksExternalNavigationBeforePortHandshakeOrProxyAssignment() {
        val (engine, fake, _) = createEngine()

        engine.initializeRuntime()
        engine.openSession(ExperimentalSessionSlot.SESSION_A)

        // 1. Router port not connected -> blocked
        val beforePort = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.com")
        assertTrue(beforePort.isFailure)
        assertFalse(fake.loadedUris.any { it.second == "https://example.com" })

        // 2. Port connected, handshake still PENDING -> blocked
        connectExtensionReady(fake)
        val whilePending = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.com")
        assertTrue(whilePending.isFailure)
        assertFalse(fake.loadedUris.any { it.second == "https://example.com" })

        // 3. Handshake confirmed, but no proxy assigned on fail-closed session -> blocked
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_A, tabId = 7)
        val withoutProxy = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.com")
        assertTrue(withoutProxy.isFailure)
        assertFalse(fake.loadedUris.any { it.second == "https://example.com" })
        assertTrue(
            engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
                .lastError.orEmpty()
                .contains("Fail-closed")
        )
    }

    @Test
    fun routerDisconnectionStopsOpenSessionsInvalidatesBindingsAndBlocksNewNavigation() {
        val (engine, fake, _) = createEngine()

        engine.initializeRuntime()
        connectExtensionReady(fake)
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.assignProxy(
            ExperimentalSessionSlot.SESSION_A,
            ExperimentalProxyConfig(ExperimentalProxyProtocol.HTTP, "10.0.0.5", 8080)
        )
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_A, tabId = 55)
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.com").isSuccess)

        // Router disconnects unexpectedly
        fake.callbacks?.onNativePortConnected(false)

        val stateAfterDisconnect = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertFalse(engine.runtimeDiagnostics.value.nativePortConnected)
        assertTrue(fake.stoppedSlots.contains(ExperimentalSessionSlot.SESSION_A))
        assertEquals(ExperimentalHandshakeState.FAILED, stateAfterDisconnect.handshakeState)
        assertNull(stateAfterDisconnect.boundTabId)
        assertTrue(stateAfterDisconnect.lastError.orEmpty().contains("in-flight sockets"))

        // New external loadUrl and reload must both be blocked fail-closed
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://blocked-after-disconnect.example").isFailure)
        assertFalse(fake.loadedUris.any { it.second.contains("blocked-after-disconnect") })

        engine.reload(ExperimentalSessionSlot.SESSION_A)
        assertTrue(fake.reloadedSlots.isEmpty())
    }

    @Test
    fun proxyAuthFailureStaysBlockedAndTelemetryRedactsCredentialsAndUrlQueries() {
        val (engine, fake, _) = createEngine()

        engine.initializeRuntime()
        connectExtensionReady(fake)
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        val secretProxy = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.5",
            port = 8080,
            username = "secretUserA",
            password = "UltraSecretPassword123!"
        )
        engine.assignProxy(ExperimentalSessionSlot.SESSION_A, secretProxy)
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_A, tabId = 7)

        // Simulate proxy auth rejection telemetry containing password, username, auth header, and query token
        fake.callbacks?.onTelemetryMessage(
            JSONObject().apply {
                put("type", "proxy_auth_rejected")
                put("sessionId", "session_a")
                put("tabId", 7)
                put("url", "https://alice:pw@target.example/api?api_key=TOPSECRET#hash")
                put(
                    "detail",
                    "Auth failed for secretUserA / UltraSecretPassword123! Proxy-Authorization: Basic dGVzdDp0ZXN0"
                )
            }
        )

        val stateAfterAuthFail = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertTrue(stateAfterAuthFail.authFailed)
        assertFalse(stateAfterAuthFail.lastError.orEmpty().contains("UltraSecretPassword123!"))
        assertFalse(stateAfterAuthFail.lastError.orEmpty().contains("secretUserA"))
        assertFalse(stateAfterAuthFail.lastError.orEmpty().contains("dGVzdDp0ZXN0"))
        assertTrue(stateAfterAuthFail.lastError.orEmpty().contains("***REDACTED***"))

        val authEvent = engine.telemetryEvents.value.first { it.type == "proxy_auth_rejected" }
        assertEquals("https://target.example/api?[REDACTED]", authEvent.url)
        assertFalse(authEvent.url.contains("TOPSECRET"))
        assertFalse(authEvent.url.contains("alice:pw"))
        assertFalse(authEvent.detail.contains("UltraSecretPassword123!"))
        assertFalse(authEvent.detail.contains("secretUserA"))

        // While authFailed is true on a fail-closed session, navigation and reload stay blocked
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://retry-should-block.example").isFailure)
        assertFalse(fake.loadedUris.any { it.second.contains("retry-should-block") })
        engine.reload(ExperimentalSessionSlot.SESSION_A)
        assertTrue(fake.reloadedSlots.isEmpty())

        // Re-assigning proxy credentials clears authFailed and permits navigation again
        engine.assignProxy(
            ExperimentalSessionSlot.SESSION_A,
            secretProxy.copy(password = "UpdatedValidPassword456!")
        )
        assertFalse(engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).authFailed)
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://retry-after-fix.example").isSuccess)

        // Simulate GeckoView ERROR_CATEGORY_PROXY load error with sensitive query string
        fake.callbacks?.onSessionLoadError(
            slot = ExperimentalSessionSlot.SESSION_A,
            uri = "https://example.com/path?token=leakedToken",
            category = WebRequestError.ERROR_CATEGORY_PROXY,
            code = WebRequestError.ERROR_PROXY_CONNECTION_REFUSED
        )
        val stateAfterProxyError = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertTrue(stateAfterProxyError.lastError.orEmpty().contains("PROXY_ERROR"))
        assertFalse(stateAfterProxyError.lastError.orEmpty().contains("leakedToken"))
    }

    @Test
    fun storageCleanupAndCloseSessionOperateOnlyOnTargetedSessionContext() {
        val (engine, fake, _) = createEngine()

        engine.initializeRuntime()
        connectExtensionReady(fake)
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.openSession(ExperimentalSessionSlot.SESSION_B)

        // Clear only Session A's storage context
        assertTrue(engine.clearSessionStorage(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertEquals(listOf("ample_poc_session_a"), fake.clearedContextIds)
        assertNull(engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B).lastStorageCleanupStatus)

        // Close only Session A; Session B must remain open
        assertTrue(engine.closeSession(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertFalse(engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).isOpen)
        assertEquals(ExperimentalHandshakeState.UNBOUND, engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).handshakeState)
        assertTrue(engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B).isOpen)
        assertEquals(listOf(ExperimentalSessionSlot.SESSION_A), fake.closedSlots)
        assertTrue(
            fake.postedCommands.any {
                it.optString("command") == "unbind_session" && it.optString("sessionId") == "session_a"
            }
        )

        // Shutdown closes remaining sessions cleanly
        engine.shutdown()
        assertFalse(engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B).isOpen)
        assertTrue(fake.shutdownCalled)
    }

    @Test
    fun cookieStoreCollisionTelemetryRedactsSecretsAndLifecycleClearsStaleCookieStoreOwnership() {
        val (engine, fake, _) = createEngine()

        engine.initializeRuntime()
        connectExtensionReady(fake)
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.openSession(ExperimentalSessionSlot.SESSION_B)

        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.11",
            port = 8080,
            username = "aliceSecretUser",
            password = "AliceSecretPassword!1"
        )
        val proxyB = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.SOCKS5,
            host = "10.0.0.22",
            port = 1080,
            username = "bobSecretUser",
            password = "BobSecretPassword!2"
        )
        engine.assignProxy(ExperimentalSessionSlot.SESSION_A, proxyA)
        engine.assignProxy(ExperimentalSessionSlot.SESSION_B, proxyB)

        // Both sessions confirm handshake reporting the same non-generic cookieStoreId
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_A, tabId = 11, cookieStoreId = "store-shared")
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_B, tabId = 22, cookieStoreId = "store-shared")

        // Extension emits cookie_store_collision telemetry
        fake.callbacks?.onTelemetryMessage(
            JSONObject().apply {
                put("type", "cookie_store_collision")
                put("sessionId", JSONObject.NULL)
                put("tabId", -1)
                put("cookieStoreId", "store-shared")
                put("matchedBy", "ambiguous_cookieStoreId")
                put("detail", "Duplicate cookieStoreId 'store-shared' claimed by [session_a, session_b]")
            }
        )

        val collisionEvent = engine.telemetryEvents.value.first { it.type == "cookie_store_collision" }
        assertNull(collisionEvent.sessionId)
        assertEquals("", collisionEvent.url)
        assertEquals("store-shared", collisionEvent.cookieStoreId)
        assertFalse(collisionEvent.detail.contains("AliceSecretPassword!1"))
        assertFalse(collisionEvent.detail.contains("aliceSecretUser"))
        assertFalse(collisionEvent.detail.contains("BobSecretPassword!2"))
        assertFalse(collisionEvent.detail.contains("bobSecretUser"))

        // Closing Session B clears Session B's observedCookieStoreId in sync_routes while Session A keeps its own
        engine.closeSession(ExperimentalSessionSlot.SESSION_B)
        val lastSyncAfterCloseB = fake.postedCommands.last { it.optString("command") == "sync_routes" }
        val routesAfterClose = lastSyncAfterCloseB.getJSONArray("routes")
        val routeA = (0 until routesAfterClose.length())
            .map { routesAfterClose.getJSONObject(it) }
            .first { it.getString("sessionId") == "session_a" }
        val routeB = (0 until routesAfterClose.length())
            .map { routesAfterClose.getJSONObject(it) }
            .first { it.getString("sessionId") == "session_b" }
        assertEquals("store-shared", routeA.getString("observedCookieStoreId"))
        assertEquals("", routeB.getString("observedCookieStoreId"))
        assertFalse(routeB.getBoolean("isOpen"))

        // Router disconnect clears Session A's stale observedCookieStoreId as well
        fake.callbacks?.onNativePortConnected(false)
        assertEquals("", engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).observedCookieStoreId)
    }

    @Test
    fun sameMillisecondTelemetryEventsHaveStrictlyUniqueEventIdsForComposeKeys() {
        // Reproduces the Stage 2 crash where back-to-back assignProxy/routes_synced and cookie
        // probe events land in the exact same millisecond with identical type/sessionId/url.
        val fixedTimestamp = 1_760_000_000_123L
        val fake = FakeGeckoBackendBridge()
        val scheduler = FakeHandshakeTimeoutScheduler()
        val engine = GeckoViewPocEngineImpl(
            backend = fake,
            timeoutScheduler = scheduler,
            handshakeTimeoutMs = 5_000L,
            clockMillis = { fixedTimestamp }
        )

        engine.initializeRuntime()
        connectExtensionReady(fake)
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.openSession(ExperimentalSessionSlot.SESSION_B)

        // Emit identical same-millisecond routes_synced and loopback cookie probe events
        repeat(4) {
            fake.callbacks?.onTelemetryMessage(
                JSONObject().apply {
                    put("timestampMs", fixedTimestamp)
                    put("type", "routes_synced")
                    put("sessionId", JSONObject.NULL)
                    put("url", "")
                    put("detail", "Synced 2 session routes")
                }
            )
            fake.callbacks?.onTelemetryMessage(
                JSONObject().apply {
                    put("timestampMs", fixedTimestamp)
                    put("type", "local_loopback_probe_allowed")
                    put("sessionId", "session_a")
                    put("tabId", 11)
                    put("url", "http://127.0.0.1:44444/poc_probe/set?probe=set_a&marker=secret_marker")
                    put("detail", "Allowed local loopback storage probe")
                }
            )
        }

        val events = engine.telemetryEvents.value
        val distinctIds = events.map { it.eventId }.toSet()
        assertEquals(
            "Every telemetry event must have a strictly unique eventId so LazyColumn keys never collide",
            events.size,
            distinctIds.size
        )
        assertTrue(events.count { it.type == "routes_synced" && it.timestampMillis == fixedTimestamp } == 4)
        assertTrue(events.count { it.type == "local_loopback_probe_allowed" && it.timestampMillis == fixedTimestamp } == 4)
    }

    @Test
    fun staleAsyncCallbacksAfterSessionCloseAndDuplicateCloseAreSafelyIgnored() {
        val (engine, fake, _) = createEngine()

        engine.initializeRuntime()
        connectExtensionReady(fake)
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.openSession(ExperimentalSessionSlot.SESSION_B)
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_A, tabId = 101, cookieStoreId = "firefox-container-a")
        confirmHandshake(fake, ExperimentalSessionSlot.SESSION_B, tabId = 202, cookieStoreId = "firefox-container-b")

        // Clear Session A storage while Session B stays active
        assertTrue(engine.clearSessionStorage(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertEquals(ExperimentalHandshakeState.BOUND, engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B).handshakeState)
        assertEquals(202, engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B).boundTabId)

        // Close Session A twice (duplicate cleanup must remain idempotent and never crash)
        assertTrue(engine.closeSession(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertTrue(engine.closeSession(ExperimentalSessionSlot.SESSION_A).isSuccess)

        val stateAClosed = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertFalse(stateAClosed.isOpen)
        assertEquals(ExperimentalHandshakeState.UNBOUND, stateAClosed.handshakeState)

        // Simulate stale async callbacks arriving for closed Session A
        fake.callbacks?.onSessionPageStart(ExperimentalSessionSlot.SESSION_A, "http://127.0.0.1:12345/poc_probe/read")
        fake.callbacks?.onSessionLocationChanged(ExperimentalSessionSlot.SESSION_A, "http://127.0.0.1:12345/poc_probe/read")
        fake.callbacks?.onSessionTitleChanged(ExperimentalSessionSlot.SESSION_A, "Stale Title")
        fake.callbacks?.onSessionProgressChanged(ExperimentalSessionSlot.SESSION_A, 75)
        fake.callbacks?.onSessionPageStop(ExperimentalSessionSlot.SESSION_A, true)
        fake.callbacks?.onSessionLoadError(
            slot = ExperimentalSessionSlot.SESSION_A,
            uri = "http://127.0.0.1:12345/poc_probe/read",
            category = WebRequestError.ERROR_CATEGORY_NETWORK,
            code = WebRequestError.ERROR_NET_RESET
        )
        fake.callbacks?.onTelemetryMessage(
            JSONObject().apply {
                put("type", "session_handshake_confirmed")
                put("sessionId", "session_a")
                put("nonce", "stale_nonce")
                put("tabId", 101)
                put("cookieStoreId", "firefox-container-a")
            }
        )

        // Session A must remain closed and unmutated; Session B must remain active and bound
        val stateAAfterStale = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertFalse(stateAAfterStale.isOpen)
        assertEquals(ExperimentalHandshakeState.UNBOUND, stateAAfterStale.handshakeState)
        assertFalse(stateAAfterStale.isLoading)
        assertEquals(0, stateAAfterStale.progress)
        assertNull(stateAAfterStale.boundTabId)

        val stateB = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B)
        assertTrue(stateB.isOpen)
        assertEquals(ExperimentalHandshakeState.BOUND, stateB.handshakeState)
        assertEquals(202, stateB.boundTabId)
    }

    @Test
    fun loopbackProbeServerSurvivesMalformedQueryAndAbruptSocketDisconnect() {
        val server = LocalPocLoopbackProbeServer()
        val port = server.start().getOrThrow()
        try {
            server.configureControlledMarkers("marker_a_test", "marker_b_test")

            // 1. Abruptly close a client socket before sending an HTTP request line
            java.net.Socket("127.0.0.1", port).use { /* close immediately */ }

            // 2. Send a malformed percent-encoded query parameter (%ZZ) that previously threw IllegalArgumentException
            val parsed = LocalPocLoopbackProbeServer.parseQueryParams("probe=bad%ZZ&slot=session_a")
            assertEquals("bad%ZZ", parsed["probe"])
            assertEquals("session_a", parsed["slot"])

            // 3. Subsequent valid HTTP probe over loopback still succeeds cleanly
            val conn = java.net.URL(server.buildSetUrl("valid_after_error", ExperimentalSessionSlot.SESSION_A))
                .openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 2_000
            conn.readTimeout = 2_000
            assertEquals(200, conn.responseCode)
            conn.disconnect()

            val observation = server.getObservation("valid_after_error")
            assertEquals(
                LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_A,
                observation?.cookieState
            )
        } finally {
            server.stop()
        }
    }
}
