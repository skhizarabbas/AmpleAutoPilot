package com.example.experimental.geckoview

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.GeckoSession
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Deterministic JVM/Robolectric tests for Phase 4B.2 No-Proxy Physical Device Verification Suite:
 *  - [LocalPocLoopbackProbeServer] real 127.0.0.1 HTTP Set-Cookie / Cookie / localStorage classification
 *    and raw-value redaction.
 *  - [ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl] strict positive/negative checks.
 *  - [NoProxyVerificationRunner] full 12-check pass path, failure detection, and reset behavior.
 *
 * IMPORTANT: Because native Gecko (`libxul.so`) cannot execute in a JVM test runner, these tests
 * verify the local loopback probe server, runner orchestration, and Kotlin state transitions—NOT
 * native GeckoView behavior on Redmi Note 14 physical hardware.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NoProxyVerificationSuiteTest {

    private class ImmediateTimeoutScheduler : HandshakeTimeoutScheduler {
        private val pending = mutableListOf<Pair<Long, Runnable>>()
        override fun schedule(delayMs: Long, task: Runnable): () -> Unit {
            val pair = delayMs to task
            pending.add(pair)
            // Fire short timeout probes (<= 500ms) immediately via a background trigger or manual call
            return { pending.remove(pair) }
        }

        fun fireShortTimeouts() {
            val snapshot = pending.filter { it.first <= 500L }
            snapshot.forEach { entry ->
                if (pending.remove(entry)) {
                    entry.second.run()
                }
            }
        }
    }

    /**
     * Simulates the GeckoView + built-in WebExtension router behavior against the REAL
     * [LocalPocLoopbackProbeServer] over 127.0.0.1 so the runner's full end-to-end HTTP probe
     * pipeline, per-contextId cookie/localStorage partitioning, handshake conflicts, invalid nonces,
     * and router disconnect/reconnect lifecycle are exercised deterministically.
     */
    private class SimulatedDeviceBridge(
        private val scheduler: ImmediateTimeoutScheduler,
        private val simulateCrossSessionStorageLeak: Boolean = false,
        private val simulatePortConnectFailure: Boolean = false,
        private val failDisconnectCommand: Boolean = false,
        private val ignoreDisconnectCommand: Boolean = false,
        private val disableReconnectAfterDisconnect: Boolean = false,
        private val failRebindSlotAfterReconnect: ExperimentalSessionSlot? = null
    ) : GeckoBackendBridge {

        var callbacks: GeckoBackendBridge.Callbacks? = null
        private val tabIdBySlot = mutableMapOf<ExperimentalSessionSlot, Int>()
        private val pendingNonces = mutableMapOf<String, String>()
        private val boundSessionByTabId = mutableMapOf<Int, String>()
        private var nextTabId = 100
        private var portConnected = false
        private var hasReconnectedOnce = false
        private var authorizedLoopbackPort = 0

        // Per-contextId simulated browser cookie & localStorage jars
        private val cookiesByContext = mutableMapOf<String, String>()
        private val localStorageByContext = mutableMapOf<String, String>()

        override fun initializeRuntime(
            callbacks: GeckoBackendBridge.Callbacks
        ): Result<GeckoBackendBridge.RuntimeInitResult> {
            this.callbacks = callbacks
            callbacks.onExtensionInstalled(
                installed = true,
                handshakeUrl = "moz-extension://sim-poc/handshake.html",
                error = null
            )
            if (!simulatePortConnectFailure) {
                portConnected = true
                callbacks.onNativePortConnected(true)
            }
            return Result.success(
                GeckoBackendBridge.RuntimeInitResult(startupMs = 15L, configFileWritten = true)
            )
        }

        override fun openSession(
            slot: ExperimentalSessionSlot,
            callbacks: GeckoBackendBridge.Callbacks
        ): Result<Unit> {
            this.callbacks = callbacks
            tabIdBySlot[slot] = nextTabId++
            return Result.success(Unit)
        }

        override fun postPortCommand(command: JSONObject): Boolean {
            if (!portConnected) return false
            when (command.optString("command")) {
                "register_handshake" -> {
                    val sessionId = command.getString("sessionId")
                    val nonce = command.getString("nonce")
                    pendingNonces[sessionId] = nonce
                    boundSessionByTabId.entries.removeIf { it.value == sessionId }
                }
                "unbind_session" -> {
                    val sessionId = command.getString("sessionId")
                    pendingNonces.remove(sessionId)
                    boundSessionByTabId.entries.removeIf { it.value == sessionId }
                }
                "set_local_loopback_probe_port" -> {
                    authorizedLoopbackPort = command.optInt("port", 0)
                }
                "disconnect_port_for_test" -> {
                    if (failDisconnectCommand) {
                        return false
                    }
                    if (ignoreDisconnectCommand) {
                        return true
                    }
                    val reconnectAfterMs = command.optLong("reconnectAfterMs", 0L)
                    portConnected = false
                    pendingNonces.clear()
                    boundSessionByTabId.clear()
                    authorizedLoopbackPort = 0
                    callbacks?.onNativePortConnected(false)
                    if (!disableReconnectAfterDisconnect && reconnectAfterMs > 0L) {
                        Thread {
                            Thread.sleep(reconnectAfterMs.coerceAtMost(80L))
                            portConnected = true
                            hasReconnectedOnce = true
                            callbacks?.onNativePortConnected(true)
                        }.start()
                    }
                }
            }
            return true
        }

        override fun loadUri(slot: ExperimentalSessionSlot, uri: String): Result<Unit> {
            if (uri == "about:blank") {
                scheduler.fireShortTimeouts()
                return Result.success(Unit)
            }

            if (uri.startsWith("moz-extension://")) {
                val parsed = URI(uri)
                val params = LocalPocLoopbackProbeServer.parseQueryParams(parsed.rawQuery.orEmpty())
                val claimedSessionId = params["session"].orEmpty()
                val nonce = params["nonce"].orEmpty()
                val senderTabId = tabIdBySlot[slot] ?: -1
                val expectedNonce = pendingNonces[claimedSessionId]

                if (hasReconnectedOnce && failRebindSlotAfterReconnect?.sessionId == claimedSessionId) {
                    callbacks?.onTelemetryMessage(
                        JSONObject().apply {
                            put("type", "session_handshake_rejected")
                            put("sessionId", claimedSessionId)
                            put("tabId", senderTabId)
                            put("detail", "Simulated post-reconnect handshake failure for $claimedSessionId")
                        }
                    )
                    return Result.success(Unit)
                }

                if (expectedNonce == null || expectedNonce != nonce) {
                    callbacks?.onTelemetryMessage(
                        JSONObject().apply {
                            put("type", "session_handshake_rejected")
                            put("sessionId", claimedSessionId)
                            put("tabId", senderTabId)
                            put("detail", "Rejected handshake: missing or mismatched single-use nonce")
                        }
                    )
                    return Result.success(Unit)
                }

                val existingOwner = boundSessionByTabId[senderTabId]
                if (existingOwner != null && existingOwner != claimedSessionId) {
                    callbacks?.onTelemetryMessage(
                        JSONObject().apply {
                            put("type", "session_handshake_conflict")
                            put("sessionId", claimedSessionId)
                            put("tabId", senderTabId)
                            put("detail", "Rejected handshake: tabId=$senderTabId already bound to $existingOwner")
                        }
                    )
                    return Result.success(Unit)
                }

                pendingNonces.remove(claimedSessionId)
                boundSessionByTabId[senderTabId] = claimedSessionId
                callbacks?.onTelemetryMessage(
                    JSONObject().apply {
                        put("type", "session_handshake_confirmed")
                        put("sessionId", claimedSessionId)
                        put("nonce", nonce)
                        put("tabId", senderTabId)
                        put("cookieStoreId", "firefox-container-${slot.sessionId}")
                        put("detail", "Confirmed exclusive binding")
                    }
                )
                return Result.success(Unit)
            }

            // Real HTTP call to 127.0.0.1 loopback probe server
            if (ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(uri, authorizedLoopbackPort)) {
                executeRealLoopbackHttpProbe(slot, uri)
                return Result.success(Unit)
            }

            return Result.success(Unit)
        }

        private fun executeRealLoopbackHttpProbe(slot: ExperimentalSessionSlot, uri: String) {
            val jarKey = if (simulateCrossSessionStorageLeak) "shared_leaked_jar" else slot.contextId
            val parsed = URI(uri)
            val params = LocalPocLoopbackProbeServer.parseQueryParams(parsed.rawQuery.orEmpty())
            val probeId = params["probe"].orEmpty()

            val conn = (URL(uri).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_000
                readTimeout = 2_000
                val existingCookie = cookiesByContext[jarKey]
                if (!existingCookie.isNullOrBlank()) {
                    setRequestProperty("Cookie", existingCookie)
                }
            }
            conn.responseCode
            val setCookieHeader = conn.getHeaderField("Set-Cookie")
            conn.disconnect()

            when (parsed.rawPath) {
                "/poc_probe/set" -> {
                    if (!setCookieHeader.isNullOrBlank()) {
                        cookiesByContext[jarKey] = setCookieHeader.substringBefore(';')
                    }
                    val marker = params["marker"].orEmpty()
                    localStorageByContext[jarKey] = marker
                    // Execute ack_set just like the page JS script does
                    val ackConn = URL("http://127.0.0.1:$authorizedLoopbackPort/poc_probe/ack_set?probe=$probeId&ls_ok=1")
                        .openConnection() as HttpURLConnection
                    ackConn.responseCode
                    ackConn.disconnect()
                }
                "/poc_probe/read" -> {
                    val lsVal = localStorageByContext[jarKey].orEmpty()
                    val lsState = when {
                        lsVal.startsWith("poc_slot_a_") -> "a"
                        lsVal.startsWith("poc_slot_b_") -> "b"
                        lsVal.isNotEmpty() -> "other"
                        else -> "absent"
                    }
                    val ackConn = URL("http://127.0.0.1:$authorizedLoopbackPort/poc_probe/ack_read?probe=$probeId&ls_state=$lsState")
                        .openConnection() as HttpURLConnection
                    ackConn.responseCode
                    ackConn.disconnect()
                }
            }
        }

        override fun reload(slot: ExperimentalSessionSlot) {}
        override fun stop(slot: ExperimentalSessionSlot) {}

        override fun clearSessionContextStorage(contextId: String): Result<Unit> {
            cookiesByContext.remove(contextId)
            localStorageByContext.remove(contextId)
            return Result.success(Unit)
        }

        override fun closeSession(slot: ExperimentalSessionSlot) {
            tabIdBySlot.remove(slot)
        }

        override fun getLiveSession(slot: ExperimentalSessionSlot): GeckoSession? = null
        override fun readMemorySnapshotMb(): Pair<Double?, Double?> = 120.0 to 25.0
        override fun shutdown() {
            tabIdBySlot.clear()
        }
    }

    @Test
    fun loopbackProbeUrlValidatorStrictlyEnforcesLocalhostPortAndPath() {
        assertTrue(
            ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(
                "http://127.0.0.1:45123/poc_probe/set?probe=set_a",
                45123
            )
        )
        assertFalse(
            ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(
                "http://127.0.0.1:45123/poc_probe/set",
                0
            )
        )
        assertFalse(
            ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(
                "http://127.0.0.1:80/poc_probe/set",
                80
            )
        )
        assertFalse(
            ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(
                "https://127.0.0.1:45123/poc_probe/set",
                45123
            )
        )
        assertFalse(
            ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(
                "http://example.com:45123/poc_probe/set",
                45123
            )
        )
        assertFalse(
            ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(
                "http://127.0.0.1:45124/poc_probe/set",
                45123
            )
        )
        assertFalse(
            ExperimentalProxyRoutingPolicy.isAuthorizedLocalLoopbackProbeUrl(
                "http://127.0.0.1:45123/admin",
                45123
            )
        )
    }

    @Test
    fun loopbackProbeServerClassifiesCookiesWithoutExposingRawCookieValues() {
        val server = LocalPocLoopbackProbeServer()
        val port = server.start().getOrThrow()
        try {
            assertTrue(port > 1024)
            val secretMarkerA = "SECRET_MARKER_ALPHA_9981"
            val secretMarkerB = "SECRET_MARKER_BETA_7742"
            server.configureControlledMarkers(secretMarkerA, secretMarkerB)

            // 1) Hit /poc_probe/set for Session A
            val setConn = URL(server.buildSetUrl("p_set", ExperimentalSessionSlot.SESSION_A))
                .openConnection() as HttpURLConnection
            assertEquals(200, setConn.responseCode)
            val setCookie = setConn.getHeaderField("Set-Cookie")
            assertNotNull(setCookie)
            assertTrue(setCookie.contains("${LocalPocLoopbackProbeServer.COOKIE_NAME}=$secretMarkerA"))
            setConn.disconnect()

            // 2) Hit /poc_probe/read with Session A's cookie
            val readConnA = URL(server.buildReadUrl("p_read_a", ExperimentalSessionSlot.SESSION_A))
                .openConnection() as HttpURLConnection
            readConnA.setRequestProperty("Cookie", "${LocalPocLoopbackProbeServer.COOKIE_NAME}=$secretMarkerA")
            assertEquals(200, readConnA.responseCode)
            readConnA.disconnect()

            val ackConnA = URL("http://127.0.0.1:$port/poc_probe/ack_read?probe=p_read_a&ls_state=a")
                .openConnection() as HttpURLConnection
            assertEquals(200, ackConnA.responseCode)
            ackConnA.disconnect()

            val obsA = server.getObservation("p_read_a")
            assertNotNull(obsA)
            assertEquals(LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_A, obsA!!.cookieState)
            assertEquals(LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_A, obsA.localStorageState)
            assertTrue(obsA.setAcknowledged)
            // Raw cookie value MUST NOT appear in serialized observation
            assertFalse(obsA.toString().contains(secretMarkerA))
            assertFalse(obsA.toString().contains(secretMarkerB))

            // 3) Hit /poc_probe/read with NO cookie -> ABSENT
            val readConnEmpty = URL(server.buildReadUrl("p_read_empty", ExperimentalSessionSlot.SESSION_A))
                .openConnection() as HttpURLConnection
            assertEquals(200, readConnEmpty.responseCode)
            readConnEmpty.disconnect()
            assertEquals(
                LocalPocLoopbackProbeServer.MarkerClassification.ABSENT,
                server.getObservation("p_read_empty")?.cookieState
            )
        } finally {
            server.stop()
            assertFalse(server.isRunning)
        }
    }

    @Test
    fun fullNoProxyVerificationSuitePassesAll12ChecksAndRedactsMarkers() = runBlocking {
        val scheduler = ImmediateTimeoutScheduler()
        val bridge = SimulatedDeviceBridge(scheduler = scheduler)
        val engine = GeckoViewPocEngineImpl(
            backend = bridge,
            timeoutScheduler = scheduler,
            handshakeTimeoutMs = 5_000L,
            clockMillis = { 1_700_000_000_000L }
        )
        val probeServer = LocalPocLoopbackProbeServer()
        val runner = NoProxyVerificationRunner(
            engine = engine,
            probeServer = probeServer,
            scope = this,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { 1_700_000_000_000L },
            deviceLabel = "24117RN76G · Android 16 (API 36)",
            pollTimeoutMs = 2_000L,
            pollIntervalMs = 10L,
            handshakeTimeoutProbeMs = 100L,
            storageClearSettleDelayMs = 0L,
            reconnectAfterMs = 40L
        )

        runner.executeHandshakeStage()
        runner.executeStorageIsolationStage()
        runner.executeLifecycleAndFailClosedStage()

        val state = runner.state.value
        assertEquals(12, state.passCount)
        assertEquals(0, state.failCount)
        assertEquals(0, state.notTestedCount)
        assertEquals(0, state.loopbackProbePort)
        assertFalse(probeServer.isRunning)

        state.checks.values.forEach { check ->
            assertEquals("Expected PASS for ${check.id}", VerificationStatus.PASS, check.status)
            assertNotNull("Expected timestamp for ${check.id}", check.updatedAtMillis)
            assertNull("Expected no failure explanation for ${check.id}", check.failureExplanation)
            // Ensure raw synthetic markers never leak into UI check summaries
            assertFalse(check.observedSummary.contains("poc_slot_a_"))
            assertFalse(check.observedSummary.contains("poc_slot_b_"))
        }

        // Verify reset restores NOT_TESTED cleanly
        runner.reset()
        assertEquals(0, runner.state.value.passCount)
        assertEquals(12, runner.state.value.notTestedCount)
    }

    @Test
    fun storageLeakageCausesClearFailAndSkipsDependentStorageChecks() = runBlocking {
        val scheduler = ImmediateTimeoutScheduler()
        val bridge = SimulatedDeviceBridge(
            scheduler = scheduler,
            simulateCrossSessionStorageLeak = true
        )
        val engine = GeckoViewPocEngineImpl(
            backend = bridge,
            timeoutScheduler = scheduler,
            clockMillis = { 1_700_000_000_000L }
        )
        val probeServer = LocalPocLoopbackProbeServer()
        val runner = NoProxyVerificationRunner(
            engine = engine,
            probeServer = probeServer,
            scope = this,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { 1_700_000_000_000L },
            pollTimeoutMs = 1_500L,
            pollIntervalMs = 10L,
            storageClearSettleDelayMs = 0L
        )

        runner.executeStorageIsolationStage()

        val state = runner.state.value
        val isolateResult = state.checks.getValue(NoProxyCheckId.STORAGE_SET_AND_ISOLATE)
        assertEquals(VerificationStatus.FAIL, isolateResult.status)
        assertTrue(isolateResult.failureExplanation.orEmpty().contains("leakage", ignoreCase = true))
        assertEquals(VerificationStatus.FAIL, state.checks.getValue(NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B).status)
        assertEquals(VerificationStatus.FAIL, state.checks.getValue(NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE).status)
        assertFalse(probeServer.isRunning)
    }

    @Test
    fun disconnectedPortCausesHandshakeCheckToFailClearlyWithExplanation() = runBlocking {
        val scheduler = ImmediateTimeoutScheduler()
        val bridge = SimulatedDeviceBridge(
            scheduler = scheduler,
            simulatePortConnectFailure = true
        )
        val engine = GeckoViewPocEngineImpl(
            backend = bridge,
            timeoutScheduler = scheduler,
            clockMillis = { 1_700_000_000_000L }
        )
        val runner = NoProxyVerificationRunner(
            engine = engine,
            scope = this,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { 1_700_000_000_000L },
            pollTimeoutMs = 120L,
            pollIntervalMs = 10L
        )

        runner.executeHandshakeStage()

        val check1 = runner.state.value.checks.getValue(NoProxyCheckId.HANDSHAKE_SESSION_A)
        assertEquals(VerificationStatus.FAIL, check1.status)
        assertTrue(check1.failureExplanation.orEmpty().contains("WebExtension proxy router did not connect"))
    }

    @Test
    fun check12FailsWhenDisconnectTriggerFailsWhilePortRemainsConnected() = runBlocking {
        val scheduler = ImmediateTimeoutScheduler()
        val bridge = SimulatedDeviceBridge(
            scheduler = scheduler,
            failDisconnectCommand = true
        )
        val engine = GeckoViewPocEngineImpl(
            backend = bridge,
            timeoutScheduler = scheduler,
            clockMillis = { 1_700_000_000_000L }
        )
        val runner = NoProxyVerificationRunner(
            engine = engine,
            scope = this,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { 1_700_000_000_000L },
            pollTimeoutMs = 200L,
            pollIntervalMs = 10L,
            reconnectAfterMs = 40L
        )

        runner.executeLifecycleAndFailClosedStage()

        // Native port remained connected the entire time; Check 12 MUST NOT report a false PASS
        assertTrue(engine.runtimeDiagnostics.value.nativePortConnected)
        val check11 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD)
        val check12 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_RECONNECT_RECOVERY)
        assertEquals(VerificationStatus.FAIL, check11.status)
        assertEquals(VerificationStatus.FAIL, check12.status)
        assertTrue(
            "Expected Check 12 to explain disconnect was not confirmed: ${check12.failureExplanation}",
            check12.failureExplanation.orEmpty().contains("disconnect was not confirmed", ignoreCase = true)
        )
        assertTrue(check12.failureExplanation.orEmpty().contains("disconnect trigger failed", ignoreCase = true))
    }

    @Test
    fun check12FailsWhenDisconnectIsNeverObservedWhilePortRemainsConnected() = runBlocking {
        val scheduler = ImmediateTimeoutScheduler()
        val bridge = SimulatedDeviceBridge(
            scheduler = scheduler,
            ignoreDisconnectCommand = true
        )
        val engine = GeckoViewPocEngineImpl(
            backend = bridge,
            timeoutScheduler = scheduler,
            clockMillis = { 1_700_000_000_000L }
        )
        val runner = NoProxyVerificationRunner(
            engine = engine,
            scope = this,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { 1_700_000_000_000L },
            pollTimeoutMs = 150L,
            pollIntervalMs = 10L,
            reconnectAfterMs = 40L
        )

        runner.executeLifecycleAndFailClosedStage()

        // Disconnect command was posted, but nativePortConnected never transitioned to false
        assertTrue(engine.runtimeDiagnostics.value.nativePortConnected)
        val check11 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD)
        val check12 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_RECONNECT_RECOVERY)
        assertEquals(VerificationStatus.FAIL, check11.status)
        assertEquals(VerificationStatus.FAIL, check12.status)
        assertTrue(check12.failureExplanation.orEmpty().contains("disconnect was not confirmed", ignoreCase = true))
        assertTrue(check12.failureExplanation.orEmpty().contains("never observed disconnected", ignoreCase = true))
    }

    @Test
    fun check12FailsWithTimeoutReasonWhenDisconnectOccursButReconnectNeverHappens() = runBlocking {
        val scheduler = ImmediateTimeoutScheduler()
        val bridge = SimulatedDeviceBridge(
            scheduler = scheduler,
            disableReconnectAfterDisconnect = true
        )
        val engine = GeckoViewPocEngineImpl(
            backend = bridge,
            timeoutScheduler = scheduler,
            clockMillis = { 1_700_000_000_000L }
        )
        val runner = NoProxyVerificationRunner(
            engine = engine,
            scope = this,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { 1_700_000_000_000L },
            pollTimeoutMs = 150L,
            pollIntervalMs = 10L,
            reconnectAfterMs = 40L
        )

        runner.executeLifecycleAndFailClosedStage()

        assertFalse(engine.runtimeDiagnostics.value.nativePortConnected)
        val check11 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD)
        val check12 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_RECONNECT_RECOVERY)
        assertEquals(VerificationStatus.PASS, check11.status)
        assertEquals(VerificationStatus.FAIL, check12.status)
        assertTrue(check12.failureExplanation.orEmpty().contains("reconnection timed out", ignoreCase = true))
    }

    @Test
    fun check12FailsWhenReconnectOccursButOneSessionFailsToRebind() = runBlocking {
        val scheduler = ImmediateTimeoutScheduler()
        val bridge = SimulatedDeviceBridge(
            scheduler = scheduler,
            failRebindSlotAfterReconnect = ExperimentalSessionSlot.SESSION_B
        )
        val engine = GeckoViewPocEngineImpl(
            backend = bridge,
            timeoutScheduler = scheduler,
            clockMillis = { 1_700_000_000_000L }
        )
        val runner = NoProxyVerificationRunner(
            engine = engine,
            scope = this,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { 1_700_000_000_000L },
            pollTimeoutMs = 200L,
            pollIntervalMs = 10L,
            reconnectAfterMs = 30L
        )

        runner.executeLifecycleAndFailClosedStage()

        assertTrue(engine.runtimeDiagnostics.value.nativePortConnected)
        assertEquals(
            ExperimentalHandshakeState.BOUND,
            engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A).handshakeState
        )
        assertEquals(
            ExperimentalHandshakeState.FAILED,
            engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B).handshakeState
        )
        val check11 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD)
        val check12 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_RECONNECT_RECOVERY)
        assertEquals(VerificationStatus.PASS, check11.status)
        assertEquals(VerificationStatus.FAIL, check12.status)
        assertTrue(check12.failureExplanation.orEmpty().contains("Session B failed to re-bind", ignoreCase = true))
    }

    @Test
    fun check12PassesOnlyAfterConfirmedDisconnectReconnectAndDistinctNonNegativeTabRebind() = runBlocking {
        val scheduler = ImmediateTimeoutScheduler()
        val bridge = SimulatedDeviceBridge(scheduler = scheduler)
        val engine = GeckoViewPocEngineImpl(
            backend = bridge,
            timeoutScheduler = scheduler,
            clockMillis = { 1_700_000_000_000L }
        )
        val runner = NoProxyVerificationRunner(
            engine = engine,
            scope = this,
            ioDispatcher = Dispatchers.IO,
            clockMillis = { 1_700_000_000_000L },
            pollTimeoutMs = 1_500L,
            pollIntervalMs = 10L,
            reconnectAfterMs = 30L
        )

        runner.executeLifecycleAndFailClosedStage()

        val check11 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD)
        val check12 = runner.state.value.checks.getValue(NoProxyCheckId.ROUTER_RECONNECT_RECOVERY)
        assertEquals(VerificationStatus.PASS, check11.status)
        assertEquals(VerificationStatus.PASS, check12.status)
        assertNull(check12.failureExplanation)
        assertTrue(check12.observedSummary.contains("connected -> disconnected -> reconnected"))

        val stateA = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_A)
        val stateB = engine.sessions.value.getValue(ExperimentalSessionSlot.SESSION_B)
        assertEquals(ExperimentalHandshakeState.BOUND, stateA.handshakeState)
        assertEquals(ExperimentalHandshakeState.BOUND, stateB.handshakeState)
        assertNotNull(stateA.boundTabId)
        assertNotNull(stateB.boundTabId)
        assertTrue(stateA.boundTabId!! >= 0)
        assertTrue(stateB.boundTabId!! >= 0)
        assertTrue(stateA.boundTabId != stateB.boundTabId)
    }
}
