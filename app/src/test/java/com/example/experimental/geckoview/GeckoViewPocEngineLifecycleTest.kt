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
 * Robolectric lifecycle & contract tests for [GeckoViewPocEngineImpl] using a fake backend bridge.
 *
 * NOTE: Because native Gecko (`libxul.so`) cannot execute inside a JVM test runner, these tests
 * validate Kotlin state transitions, context separation, fail-closed gating, telemetry handling,
 * storage cleanup calls, and session teardown—NOT real physical-device network isolation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeckoViewPocEngineLifecycleTest {

    private class FakeGeckoBackendBridge : GeckoBackendBridge {
        var callbacks: GeckoBackendBridge.Callbacks? = null
        var runtimeInitCalls = 0
        val openedSlots = mutableListOf<ExperimentalSessionSlot>()
        val closedSlots = mutableListOf<ExperimentalSessionSlot>()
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
                    configFileApplied = true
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

        override fun reload(slot: ExperimentalSessionSlot) = Unit
        override fun stop(slot: ExperimentalSessionSlot) = Unit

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

    @Test
    fun dualSessionsOpenIndependentlyAndSyncDistinctProxies() {
        val fake = FakeGeckoBackendBridge()
        val engine = GeckoViewPocEngineImpl(backend = fake, clockMillis = { 1_700_000_000_000L })

        assertTrue(engine.initializeRuntime().isSuccess)
        fake.callbacks?.onExtensionInstalled(true, null)
        fake.callbacks?.onNativePortConnected(true)

        assertTrue(engine.openSession(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertTrue(engine.openSession(ExperimentalSessionSlot.SESSION_B).isSuccess)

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

        // Simulate handshake telemetry binding distinct tabIds and cookieStoreIds
        fake.callbacks?.onTelemetryMessage(
            JSONObject().apply {
                put("type", "session_handshake")
                put("sessionId", "session_a")
                put("tabId", 1)
                put("cookieStoreId", "firefox-default")
                put("detail", "Observed tabId=1")
            }
        )
        fake.callbacks?.onTelemetryMessage(
            JSONObject().apply {
                put("type", "session_handshake")
                put("sessionId", "session_b")
                put("tabId", 2)
                put("cookieStoreId", "firefox-default")
                put("detail", "Observed tabId=2")
            }
        )

        val stateA = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        val stateB = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B)

        assertTrue(stateA.isOpen)
        assertTrue(stateB.isOpen)
        assertEquals(1, stateA.boundTabId)
        assertEquals(2, stateB.boundTabId)
        assertEquals(proxyA, stateA.assignedProxy)
        assertEquals(proxyB, stateB.assignedProxy)

        // Both sessions can load URLs simultaneously once port is connected and proxies are assigned
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://api.ipify.org").isSuccess)
        assertTrue(engine.loadUrl(ExperimentalSessionSlot.SESSION_B, "https://api.ipify.org").isSuccess)
        assertEquals(
            listOf(
                ExperimentalSessionSlot.SESSION_A to "https://api.ipify.org",
                ExperimentalSessionSlot.SESSION_B to "https://api.ipify.org"
            ),
            fake.loadedUris
        )
    }

    @Test
    fun failClosedBlocksNavigationWhenPortDisconnectedOrProxyUnassigned() {
        val fake = FakeGeckoBackendBridge()
        val engine = GeckoViewPocEngineImpl(backend = fake, clockMillis = { 1_700_000_000_000L })

        engine.initializeRuntime()
        engine.openSession(ExperimentalSessionSlot.SESSION_A)

        // 1. Native port not connected yet -> fail-closed must block external HTTP/HTTPS navigation
        val blockedBeforePort = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.com")
        assertTrue(blockedBeforePort.isFailure)
        assertTrue(fake.loadedUris.isEmpty())

        // 2. Native port connected, but no proxy assigned on Session A -> fail-closed must still block
        fake.callbacks?.onExtensionInstalled(true, null)
        fake.callbacks?.onNativePortConnected(true)

        val blockedNoProxy = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.com")
        assertTrue(blockedNoProxy.isFailure)
        assertTrue(fake.loadedUris.isEmpty())
        assertTrue(
            engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
                .lastError.orEmpty()
                .contains("Fail-closed")
        )
    }

    @Test
    fun proxyErrorAndAuthRejectionSurfaceErrorsWithoutLeakingPasswords() {
        val fake = FakeGeckoBackendBridge()
        val engine = GeckoViewPocEngineImpl(backend = fake, clockMillis = { 1_700_000_000_000L })

        engine.initializeRuntime()
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.assignProxy(
            ExperimentalSessionSlot.SESSION_A,
            ExperimentalProxyConfig(
                protocol = ExperimentalProxyProtocol.HTTP,
                host = "10.0.0.5",
                port = 8080,
                username = "tester",
                password = "UltraSecretPassword123!"
            )
        )

        // Simulate proxy auth rejection telemetry containing a raw secret (must be redacted!)
        fake.callbacks?.onTelemetryMessage(
            JSONObject().apply {
                put("type", "proxy_auth_rejected")
                put("sessionId", "session_a")
                put("tabId", 7)
                put("detail", "Auth failed with UltraSecretPassword123!")
            }
        )

        val stateAfterAuthFail = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertFalse(stateAfterAuthFail.lastError.orEmpty().contains("UltraSecretPassword123!"))
        assertTrue(stateAfterAuthFail.lastError.orEmpty().contains("***REDACTED***"))
        assertTrue(engine.telemetryEvents.value.none { it.detail.contains("UltraSecretPassword123!") })

        // Simulate GeckoView ERROR_CATEGORY_PROXY load error
        fake.callbacks?.onSessionLoadError(
            slot = ExperimentalSessionSlot.SESSION_A,
            uri = "https://example.com",
            category = WebRequestError.ERROR_CATEGORY_PROXY,
            code = WebRequestError.ERROR_PROXY_CONNECTION_REFUSED
        )
        val stateAfterProxyError = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        assertTrue(stateAfterProxyError.lastError.orEmpty().contains("PROXY_ERROR"))
        assertTrue(stateAfterProxyError.lastError.orEmpty().contains("fail-closed"))
    }

    @Test
    fun storageCleanupAndCloseSessionOperateOnlyOnTargetedSessionContext() {
        val fake = FakeGeckoBackendBridge()
        val engine = GeckoViewPocEngineImpl(backend = fake, clockMillis = { 1_700_000_000_000L })

        engine.initializeRuntime()
        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        engine.openSession(ExperimentalSessionSlot.SESSION_B)

        // Clear only Session A's storage context
        assertTrue(engine.clearSessionStorage(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertEquals(listOf("ample_poc_session_a"), fake.clearedContextIds)
        assertNull(engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B).lastStorageCleanupStatus)

        // Close only Session A; Session B must remain open
        assertTrue(engine.closeSession(ExperimentalSessionSlot.SESSION_A).isSuccess)
        assertFalse(engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).isOpen)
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
}
