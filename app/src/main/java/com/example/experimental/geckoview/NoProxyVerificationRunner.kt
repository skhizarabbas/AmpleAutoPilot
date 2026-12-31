package com.example.experimental.geckoview

import android.os.Build
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Orchestrates the Phase 4B.2 No-Proxy Physical Device Verification Suite on top of
 * [ExperimentalGeckoProxyEngine] and [LocalPocLoopbackProbeServer].
 *
 * Scope & Honesty Invariants:
 * - Verifies ONLY local, no-proxy capabilities: GeckoView privileged session handshakes,
 *   timeout & retry, duplicate tab ownership rejection, local 127.0.0.1 cookie & localStorage
 *   isolation across `contextId`s, session lifecycle, invalid/expired nonce rejection,
 *   fail-closed blocking without proxy, and router disconnect/reconnect recovery.
 * - NEVER claims proxy routing, distinct exit IPs, SOCKS5 auth, DNS privacy, or WebRTC
 *   leak protection have been verified.
 * - NEVER logs or surfaces raw cookie values, passwords, or auth headers.
 */
class NoProxyVerificationRunner internal constructor(
    private val engine: ExperimentalGeckoProxyEngine,
    private val probeServer: LocalPocLoopbackProbeServer = LocalPocLoopbackProbeServer(),
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    deviceLabel: String = defaultDeviceLabel(),
    private val pollTimeoutMs: Long = 8_000L,
    private val pollIntervalMs: Long = 100L,
    private val handshakeTimeoutProbeMs: Long = 350L,
    private val storageClearSettleDelayMs: Long = 600L,
    private val reconnectAfterMs: Long = 1_500L
) {
    private val _state = MutableStateFlow(
        NoProxyVerificationState(deviceLabel = deviceLabel)
    )
    val state: StateFlow<NoProxyVerificationState> = _state.asStateFlow()

    private var activeJob: Job? = null

    fun runAllChecks() {
        launchSuite("Running full No-Proxy verification suite…") {
            executeHandshakeStage()
            executeStorageIsolationStage()
            executeLifecycleAndFailClosedStage()
        }
    }

    fun runHandshakeChecks() {
        launchSuite("Stage 1: Running Handshake & Identity checks…") {
            executeHandshakeStage()
        }
    }

    fun runStorageIsolationChecks() {
        launchSuite("Stage 2: Running Local Cookie & Storage Isolation checks…") {
            executeStorageIsolationStage()
        }
    }

    fun runLifecycleAndFailClosedChecks() {
        launchSuite("Stage 3: Running Lifecycle & Fail-Closed checks…") {
            executeLifecycleAndFailClosedStage()
        }
    }

    fun reset() {
        activeJob?.cancel()
        activeJob = null
        engine.setAuthorizedLoopbackProbePort(0)
        probeServer.stop()
        _state.update {
            NoProxyVerificationState(deviceLabel = it.deviceLabel)
        }
    }

    fun shutdown() {
        activeJob?.cancel()
        activeJob = null
        engine.setAuthorizedLoopbackProbePort(0)
        probeServer.stop()
    }

    private fun launchSuite(bannerLabel: String, block: suspend () -> Unit) {
        if (_state.value.isRunning) return
        activeJob = scope.launch {
            _state.update {
                it.copy(
                    isRunning = true,
                    activeStepLabel = bannerLabel,
                    lastRunSummary = null
                )
            }
            try {
                block()
            } finally {
                val snapshot = _state.value
                val summary = "Completed: ${snapshot.passCount} PASS · ${snapshot.failCount} FAIL · ${snapshot.notTestedCount} NOT TESTED"
                _state.update {
                    it.copy(
                        isRunning = false,
                        activeStepLabel = null,
                        lastRunSummary = summary
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Stage 1: Session Handshake & Identity
    // -------------------------------------------------------------------------

    internal suspend fun executeHandshakeStage() {
        runCheck1SessionAHandshake()
        runCheck2SessionBHandshake()
        runCheck3HandshakeTimeoutAndRetry()
        runCheck4DuplicateTabOwnershipRejection()
    }

    private suspend fun runCheck1SessionAHandshake() {
        markRunning(NoProxyCheckId.HANDSHAKE_SESSION_A, "Initializing GeckoRuntime & binding Session A…")
        val initResult = engine.initializeRuntime()
        if (initResult.isFailure) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_SESSION_A,
                observed = "GeckoRuntime initialization failed.",
                failure = initResult.exceptionOrNull()?.message ?: "Unable to initialize GeckoRuntime."
            )
            return
        }

        // Wait for WebExtension native port before opening if still starting
        val portReady = awaitCondition { engine.runtimeDiagnostics.value.nativePortConnected }
        if (!portReady) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_SESSION_A,
                observed = "WebExtension installed=${engine.runtimeDiagnostics.value.extensionInstalled}, nativePortConnected=false.",
                failure = "Built-in WebExtension proxy router did not connect within ${pollTimeoutMs}ms."
            )
            return
        }

        val stateBefore = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
        val openOrRetry = if (stateBefore?.isOpen == true) {
            if (stateBefore.handshakeState == ExperimentalHandshakeState.BOUND) {
                Result.success(Unit)
            } else {
                engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_A)
            }
        } else {
            engine.openSession(ExperimentalSessionSlot.SESSION_A)
        }
        if (openOrRetry.isFailure) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_SESSION_A,
                observed = "openSession/retry failed.",
                failure = openOrRetry.exceptionOrNull()?.message ?: "Could not open Session A."
            )
            return
        }

        val boundA = awaitCondition {
            val s = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            s != null && s.isOpen && s.handshakeState == ExperimentalHandshakeState.BOUND && (s.boundTabId ?: -1) >= 0
        }
        val stateA = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
        if (boundA && stateA != null && (stateA.boundTabId ?: -1) >= 0) {
            val storeLabel = stateA.observedCookieStoreId.ifBlank { "(empty/unreported)" }
            markPass(
                id = NoProxyCheckId.HANDSHAKE_SESSION_A,
                observed = "BOUND · tabId=${stateA.boundTabId} · cookieStoreId=$storeLabel · contextId=${stateA.slot.contextId}"
            )
        } else {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_SESSION_A,
                observed = "state=${stateA?.handshakeState?.label ?: "null"}, tabId=${stateA?.boundTabId}",
                failure = stateA?.handshakeError ?: "Session A did not reach BOUND within ${pollTimeoutMs}ms."
            )
        }
    }

    private suspend fun runCheck2SessionBHandshake() {
        markRunning(NoProxyCheckId.HANDSHAKE_SESSION_B, "Opening & binding Session B…")
        if (!engine.runtimeDiagnostics.value.nativePortConnected) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_SESSION_B,
                observed = "nativePortConnected=false",
                failure = "WebExtension router port is not connected."
            )
            return
        }

        val stateBefore = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
        val openOrRetry = if (stateBefore?.isOpen == true) {
            if (stateBefore.handshakeState == ExperimentalHandshakeState.BOUND) {
                Result.success(Unit)
            } else {
                engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_B)
            }
        } else {
            engine.openSession(ExperimentalSessionSlot.SESSION_B)
        }
        if (openOrRetry.isFailure) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_SESSION_B,
                observed = "openSession/retry failed.",
                failure = openOrRetry.exceptionOrNull()?.message ?: "Could not open Session B."
            )
            return
        }

        val boundB = awaitCondition {
            val s = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            s != null && s.isOpen && s.handshakeState == ExperimentalHandshakeState.BOUND && (s.boundTabId ?: -1) >= 0
        }
        val stateA = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
        val stateB = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
        val tabA = stateA?.boundTabId
        val tabB = stateB?.boundTabId

        if (!boundB || stateB == null || tabB == null || tabB < 0) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_SESSION_B,
                observed = "state=${stateB?.handshakeState?.label ?: "null"}, tabId=$tabB",
                failure = stateB?.handshakeError ?: "Session B did not reach BOUND within ${pollTimeoutMs}ms."
            )
            return
        }

        if (tabA != null && tabA == tabB) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_SESSION_B,
                observed = "Session A tabId=$tabA collided with Session B tabId=$tabB",
                failure = "Session B received the same tabId as Session A."
            )
            return
        }

        val storeA = stateA?.observedCookieStoreId.orEmpty().ifBlank { "(empty)" }
        val storeB = stateB.observedCookieStoreId.ifBlank { "(empty)" }
        val storeNote = when {
            storeA == storeB -> "identical/generic ($storeB; tabId is primary binding)"
            else -> "distinct (A=$storeA, B=$storeB)"
        }
        markPass(
            id = NoProxyCheckId.HANDSHAKE_SESSION_B,
            observed = "BOUND · tabId A=${tabA ?: "?"} vs B=$tabB (distinct) · cookieStoreId: $storeNote"
        )
    }

    private suspend fun runCheck3HandshakeTimeoutAndRetry() {
        markRunning(NoProxyCheckId.HANDSHAKE_TIMEOUT_AND_RETRY, "Testing handshake timeout & retry recovery…")
        if (!ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_A)) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_TIMEOUT_AND_RETRY,
                observed = "Session A could not reach initial BOUND state.",
                failure = "Precondition failed: Session A must be open and bound before timeout test."
            )
            return
        }

        val probeResult = engine.probeHandshakeTimeout(
            slot = ExperimentalSessionSlot.SESSION_A,
            timeoutMs = handshakeTimeoutProbeMs
        )
        if (probeResult.isFailure) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_TIMEOUT_AND_RETRY,
                observed = "probeHandshakeTimeout failed.",
                failure = probeResult.exceptionOrNull()?.message ?: "Could not start timeout probe."
            )
            return
        }

        val timedOut = awaitCondition {
            val s = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            s != null && s.handshakeState == ExperimentalHandshakeState.TIMED_OUT && s.boundTabId == null
        }
        if (!timedOut) {
            val cur = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            markFail(
                id = NoProxyCheckId.HANDSHAKE_TIMEOUT_AND_RETRY,
                observed = "Session A state=${cur?.handshakeState?.label}, tabId=${cur?.boundTabId}",
                failure = "Handshake did not transition to TIMED_OUT within ${pollTimeoutMs}ms."
            )
            return
        }

        val blockedNav = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.invalid/")
        if (blockedNav.isSuccess) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_TIMEOUT_AND_RETRY,
                observed = "TIMED_OUT reached, but external loadUrl() unexpectedly succeeded.",
                failure = "Fail-closed violation: external navigation was allowed while handshake was TIMED_OUT."
            )
            return
        }

        val retryResult = engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_A)
        if (retryResult.isFailure) {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_TIMEOUT_AND_RETRY,
                observed = "retrySessionHandshake() returned failure.",
                failure = retryResult.exceptionOrNull()?.message ?: "Retry handshake failed."
            )
            return
        }

        val recovered = awaitCondition {
            val s = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            s != null && s.handshakeState == ExperimentalHandshakeState.BOUND && (s.boundTabId ?: -1) >= 0
        }
        val stateAfter = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
        if (recovered && stateAfter != null) {
            markPass(
                id = NoProxyCheckId.HANDSHAKE_TIMEOUT_AND_RETRY,
                observed = "TIMED_OUT triggered (external nav blocked fail-closed) -> retry recovered BOUND (tabId=${stateAfter.boundTabId})"
            )
        } else {
            markFail(
                id = NoProxyCheckId.HANDSHAKE_TIMEOUT_AND_RETRY,
                observed = "After retry: state=${stateAfter?.handshakeState?.label}, tabId=${stateAfter?.boundTabId}",
                failure = stateAfter?.handshakeError ?: "Session A did not recover to BOUND after retry."
            )
        }
    }

    private suspend fun runCheck4DuplicateTabOwnershipRejection() {
        markRunning(NoProxyCheckId.DUPLICATE_TAB_REJECTION, "Testing duplicate tabId ownership rejection…")
        if (!ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_A) ||
            !ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_B)
        ) {
            markFail(
                id = NoProxyCheckId.DUPLICATE_TAB_REJECTION,
                observed = "Sessions A & B not both BOUND.",
                failure = "Precondition failed: both sessions must be bound before duplicate-tab test."
            )
            return
        }

        val originalTabA = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]?.boundTabId
        val baselineConflictCount = engine.telemetryEvents.value.count {
            it.type == "session_handshake_conflict" && it.sessionId == ExperimentalSessionSlot.SESSION_B.sessionId
        }

        val probeResult = engine.probeDuplicateTabOwnership(
            targetSlot = ExperimentalSessionSlot.SESSION_B,
            carrierSlot = ExperimentalSessionSlot.SESSION_A
        )
        if (probeResult.isFailure) {
            markFail(
                id = NoProxyCheckId.DUPLICATE_TAB_REJECTION,
                observed = "probeDuplicateTabOwnership() failed.",
                failure = probeResult.exceptionOrNull()?.message ?: "Unable to dispatch duplicate-tab probe."
            )
            return
        }

        val conflictObserved = awaitCondition {
            val currentConflicts = engine.telemetryEvents.value.count {
                it.type == "session_handshake_conflict" && it.sessionId == ExperimentalSessionSlot.SESSION_B.sessionId
            }
            val stateB = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            currentConflicts > baselineConflictCount &&
                stateB?.handshakeState == ExperimentalHandshakeState.FAILED &&
                stateB.boundTabId == null
        }

        val stateAAfter = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
        val stateBAfter = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
        val sessionAIntact = stateAAfter?.handshakeState == ExperimentalHandshakeState.BOUND &&
            stateAAfter.boundTabId == originalTabA

        if (!conflictObserved || !sessionAIntact) {
            markFail(
                id = NoProxyCheckId.DUPLICATE_TAB_REJECTION,
                observed = "conflictObserved=$conflictObserved · Session A=${stateAAfter?.handshakeState?.label}(tabId=${stateAAfter?.boundTabId}) · Session B=${stateBAfter?.handshakeState?.label}(tabId=${stateBAfter?.boundTabId})",
                failure = if (!sessionAIntact) {
                    "Session A binding was altered during duplicate-tab claim."
                } else {
                    "Router did not emit session_handshake_conflict and fail-close Session B."
                }
            )
            engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_B)
            return
        }

        // Restore Session B cleanly to its own distinct tabId
        engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_B)
        val restoredB = awaitCondition {
            val s = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            s != null && s.handshakeState == ExperimentalHandshakeState.BOUND &&
                s.boundTabId != null && s.boundTabId != originalTabA
        }
        val tabBAfterRestore = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]?.boundTabId
        if (restoredB) {
            markPass(
                id = NoProxyCheckId.DUPLICATE_TAB_REJECTION,
                observed = "Conflict rejected (session_handshake_conflict); Session A kept tabId=$originalTabA undisturbed; Session B re-bound cleanly to tabId=$tabBAfterRestore"
            )
        } else {
            markFail(
                id = NoProxyCheckId.DUPLICATE_TAB_REJECTION,
                observed = "Conflict was rejected, but Session B failed to restore afterward.",
                failure = "Session B could not re-bind cleanly after duplicate-tab rejection test."
            )
        }
    }

    // -------------------------------------------------------------------------
    // Stage 2: Cookie & Storage Isolation (127.0.0.1 Loopback Only)
    // -------------------------------------------------------------------------

    internal suspend fun executeStorageIsolationStage() {
        if (!ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_A) ||
            !ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_B)
        ) {
            val reason = "Precondition failed: both Session A and Session B must be open & BOUND."
            markFail(NoProxyCheckId.STORAGE_SET_AND_ISOLATE, "Sessions not ready.", reason)
            markFail(NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B, "Skipped (sessions not ready).", reason)
            markFail(NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE, "Skipped (sessions not ready).", reason)
            return
        }

        val portResult = withContext(ioDispatcher) { probeServer.start() }
        if (portResult.isFailure) {
            val reason = portResult.exceptionOrNull()?.message ?: "Unable to start local 127.0.0.1 probe server."
            markFail(NoProxyCheckId.STORAGE_SET_AND_ISOLATE, "Loopback probe server failed to start.", reason)
            markFail(NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B, "Skipped (server failed).", reason)
            markFail(NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE, "Skipped (server failed).", reason)
            return
        }

        val port = portResult.getOrThrow()
        _state.update { it.copy(loopbackProbePort = port) }

        try {
            val authorized = engine.setAuthorizedLoopbackProbePort(port)
            if (!authorized) {
                val reason = "Could not authorize loopback probe port $port on WebExtension router."
                markFail(NoProxyCheckId.STORAGE_SET_AND_ISOLATE, "Port authorization failed.", reason)
                markFail(NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B, "Skipped.", reason)
                markFail(NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE, "Skipped.", reason)
                return
            }

            // Ensure no proxy is assigned during no-proxy local verification
            engine.assignProxy(ExperimentalSessionSlot.SESSION_A, null)
            engine.assignProxy(ExperimentalSessionSlot.SESSION_B, null)

            // Synthetic controlled test markers — never logged or displayed in UI
            val runTag = clockMillis().toString(36)
            probeServer.configureControlledMarkers(
                sessionAMarker = "poc_slot_a_$runTag",
                sessionBMarker = "poc_slot_b_$runTag"
            )

            // Check 5: Set distinct markers in A & B and verify isolation
            val isolatedOk = runCheck5SetAndIsolate()
            if (!isolatedOk) {
                markFail(
                    id = NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B,
                    observed = "Skipped because initial storage isolation check failed.",
                    failure = "Resolve Check 5 before verifying selective cleanup."
                )
                markFail(
                    id = NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE,
                    observed = "Skipped because initial storage isolation check failed.",
                    failure = "Resolve Check 5 before verifying close/reopen persistence."
                )
                return
            }

            // Check 6: Clear Session A storage and confirm B remains intact
            runCheck6ClearSessionAPreservesB()

            // Check 7: Close & reopen both sessions and verify persistence/clearing
            runCheck7CloseReopenPersistence()
        } finally {
            engine.setAuthorizedLoopbackProbePort(0)
            withContext(ioDispatcher) { probeServer.stop() }
            _state.update { it.copy(loopbackProbePort = 0) }
        }
    }

    private suspend fun runCheck5SetAndIsolate(): Boolean {
        markRunning(NoProxyCheckId.STORAGE_SET_AND_ISOLATE, "Writing & reading controlled local markers in A & B…")

        logCookieStep("check5_write_a_start", ExperimentalSessionSlot.SESSION_A)
        val setA = triggerAndAwaitProbe(
            slot = ExperimentalSessionSlot.SESSION_A,
            probeId = "set_a",
            url = probeServer.buildSetUrl("set_a", ExperimentalSessionSlot.SESSION_A)
        )
        logCookieStep("check5_write_b_start", ExperimentalSessionSlot.SESSION_B)
        val setB = triggerAndAwaitProbe(
            slot = ExperimentalSessionSlot.SESSION_B,
            probeId = "set_b",
            url = probeServer.buildSetUrl("set_b", ExperimentalSessionSlot.SESSION_B)
        )
        if (setA == null || !setA.setAcknowledged || setB == null || !setB.setAcknowledged) {
            markFail(
                id = NoProxyCheckId.STORAGE_SET_AND_ISOLATE,
                observed = "setA_ack=${setA?.setAcknowledged ?: false}, setB_ack=${setB?.setAcknowledged ?: false}",
                failure = "Local 127.0.0.1 storage set probe did not complete in both sessions."
            )
            return false
        }

        logCookieStep("check5_read_a_start", ExperimentalSessionSlot.SESSION_A)
        val readA = triggerAndAwaitProbe(
            slot = ExperimentalSessionSlot.SESSION_A,
            probeId = "read_a_1",
            url = probeServer.buildReadUrl("read_a_1", ExperimentalSessionSlot.SESSION_A)
        )
        logCookieStep("check5_read_b_start", ExperimentalSessionSlot.SESSION_B)
        val readB = triggerAndAwaitProbe(
            slot = ExperimentalSessionSlot.SESSION_B,
            probeId = "read_b_1",
            url = probeServer.buildReadUrl("read_b_1", ExperimentalSessionSlot.SESSION_B)
        )

        val aOk = readA != null &&
            readA.cookieState == LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_A &&
            readA.localStorageState == LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_A
        val bOk = readB != null &&
            readB.cookieState == LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_B &&
            readB.localStorageState == LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_B

        val summary = "Session A: cookie=${readA?.cookieState ?: "TIMEOUT"}, localStorage=${readA?.localStorageState ?: "TIMEOUT"} | " +
            "Session B: cookie=${readB?.cookieState ?: "TIMEOUT"}, localStorage=${readB?.localStorageState ?: "TIMEOUT"} (values redacted)"

        if (aOk && bOk) {
            markPass(NoProxyCheckId.STORAGE_SET_AND_ISOLATE, summary)
            return true
        } else {
            markFail(
                id = NoProxyCheckId.STORAGE_SET_AND_ISOLATE,
                observed = summary,
                failure = "Cross-session leakage or missing storage persistence detected between Session A and Session B."
            )
            return false
        }
    }

    private suspend fun runCheck6ClearSessionAPreservesB() {
        markRunning(NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B, "Clearing Session A storage & verifying Session B…")

        logCookieStep("check6_clear_a_while_b_active", ExperimentalSessionSlot.SESSION_A)
        val clearResult = engine.clearSessionStorage(ExperimentalSessionSlot.SESSION_A)
        if (clearResult.isFailure) {
            markFail(
                id = NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B,
                observed = "clearSessionStorage(SESSION_A) returned failure.",
                failure = clearResult.exceptionOrNull()?.message ?: "Storage cleanup failed."
            )
            return
        }

        if (storageClearSettleDelayMs > 0L) {
            delay(storageClearSettleDelayMs)
        }

        logCookieStep("check6_read_a_after_clear", ExperimentalSessionSlot.SESSION_A)
        val readA = triggerAndAwaitProbe(
            slot = ExperimentalSessionSlot.SESSION_A,
            probeId = "read_a_2",
            url = probeServer.buildReadUrl("read_a_2", ExperimentalSessionSlot.SESSION_A)
        )
        logCookieStep("check6_read_b_after_clear_a", ExperimentalSessionSlot.SESSION_B)
        val readB = triggerAndAwaitProbe(
            slot = ExperimentalSessionSlot.SESSION_B,
            probeId = "read_b_2",
            url = probeServer.buildReadUrl("read_b_2", ExperimentalSessionSlot.SESSION_B)
        )

        val aCleared = readA != null &&
            readA.cookieState == LocalPocLoopbackProbeServer.MarkerClassification.ABSENT &&
            readA.localStorageState == LocalPocLoopbackProbeServer.MarkerClassification.ABSENT
        val bPreserved = readB != null &&
            readB.cookieState == LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_B &&
            readB.localStorageState == LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_B

        val summary = "After clearing A -> Session A: cookie=${readA?.cookieState ?: "TIMEOUT"}, localStorage=${readA?.localStorageState ?: "TIMEOUT"} | " +
            "Session B: cookie=${readB?.cookieState ?: "TIMEOUT"}, localStorage=${readB?.localStorageState ?: "TIMEOUT"} (values redacted)"

        if (aCleared && bPreserved) {
            markPass(NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B, summary)
        } else {
            markFail(
                id = NoProxyCheckId.STORAGE_CLEAR_A_PRESERVES_B,
                observed = summary,
                failure = when {
                    !aCleared && !bPreserved -> "Session A was not cleared AND Session B was affected."
                    !aCleared -> "Session A storage still contained data after clearDataForSessionContext()."
                    else -> "Clearing Session A unexpectedly affected Session B's isolated storage."
                }
            )
        }
    }

    private suspend fun runCheck7CloseReopenPersistence() {
        markRunning(NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE, "Closing & reopening A & B to verify persistence…")

        logCookieStep("check7_close_a_b", ExperimentalSessionSlot.SESSION_A)
        engine.closeSession(ExperimentalSessionSlot.SESSION_A)
        engine.closeSession(ExperimentalSessionSlot.SESSION_B)

        logCookieStep("check7_reopen_a_b", ExperimentalSessionSlot.SESSION_A)
        val reopenedA = engine.openSession(ExperimentalSessionSlot.SESSION_A)
        val reopenedB = engine.openSession(ExperimentalSessionSlot.SESSION_B)
        if (reopenedA.isFailure || reopenedB.isFailure) {
            markFail(
                id = NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE,
                observed = "Reopen failed (A=${reopenedA.isSuccess}, B=${reopenedB.isSuccess}).",
                failure = "Could not reopen both sessions after closing."
            )
            return
        }

        val bothRebound = awaitCondition {
            val a = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            val b = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            a != null && b != null &&
                a.handshakeState == ExperimentalHandshakeState.BOUND &&
                b.handshakeState == ExperimentalHandshakeState.BOUND &&
                a.boundTabId != null && b.boundTabId != null &&
                a.boundTabId != b.boundTabId
        }
        if (!bothRebound) {
            val a = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            val b = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            markFail(
                id = NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE,
                observed = "Re-bind incomplete: A=${a?.handshakeState?.label}(tab=${a?.boundTabId}), B=${b?.handshakeState?.label}(tab=${b?.boundTabId})",
                failure = "Sessions did not re-bind with distinct tabIds after close & reopen."
            )
            return
        }

        val readA = triggerAndAwaitProbe(
            slot = ExperimentalSessionSlot.SESSION_A,
            probeId = "read_a_3",
            url = probeServer.buildReadUrl("read_a_3", ExperimentalSessionSlot.SESSION_A)
        )
        val readB = triggerAndAwaitProbe(
            slot = ExperimentalSessionSlot.SESSION_B,
            probeId = "read_b_3",
            url = probeServer.buildReadUrl("read_b_3", ExperimentalSessionSlot.SESSION_B)
        )

        val aStillCleared = readA != null &&
            readA.cookieState == LocalPocLoopbackProbeServer.MarkerClassification.ABSENT &&
            readA.localStorageState == LocalPocLoopbackProbeServer.MarkerClassification.ABSENT
        val bPersisted = readB != null &&
            readB.cookieState == LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_B &&
            readB.localStorageState == LocalPocLoopbackProbeServer.MarkerClassification.MATCHED_SESSION_B

        val tabA = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]?.boundTabId
        val tabB = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]?.boundTabId
        val summary = "Reopened (tabId A=$tabA, B=$tabB) -> Session A: cookie=${readA?.cookieState ?: "TIMEOUT"}, localStorage=${readA?.localStorageState ?: "TIMEOUT"} | " +
            "Session B: cookie=${readB?.cookieState ?: "TIMEOUT"}, localStorage=${readB?.localStorageState ?: "TIMEOUT"} (values redacted)"

        if (aStillCleared && bPersisted) {
            markPass(NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE, summary)
        } else {
            markFail(
                id = NoProxyCheckId.STORAGE_CLOSE_REOPEN_PERSISTENCE,
                observed = summary,
                failure = "Expected Session A to stay ABSENT and Session B to persist MATCHED_SESSION_B after close/reopen."
            )
        }
    }

    // -------------------------------------------------------------------------
    // Stage 3: Lifecycle & Fail-Closed Protection
    // -------------------------------------------------------------------------

    internal data class RouterDisconnectTransitionEvidence(
        val initiallyConnected: Boolean,
        val disconnectTriggered: Boolean,
        val disconnectObserved: Boolean,
        val failureReason: String? = null
    ) {
        val isConfirmedDisconnect: Boolean
            get() = initiallyConnected && disconnectTriggered && disconnectObserved
    }

    internal suspend fun executeLifecycleAndFailClosedStage() {
        runCheck8LifecycleCreateDestroyReopen()
        runCheck9FailClosedBlockWithoutProxy()
        runCheck10InvalidExpiredNonceRejection()
        val disconnectEvidence = runCheck11RouterDisconnectBlocksNavAndReload()
        runCheck12RouterReconnectRecovery(disconnectEvidence = disconnectEvidence)
    }

    private suspend fun runCheck8LifecycleCreateDestroyReopen() {
        markRunning(NoProxyCheckId.LIFECYCLE_CREATE_DESTROY_REOPEN, "Testing close Session A while B stays active…")
        if (!ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_A) ||
            !ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_B)
        ) {
            markFail(
                id = NoProxyCheckId.LIFECYCLE_CREATE_DESTROY_REOPEN,
                observed = "Sessions A & B not both BOUND.",
                failure = "Precondition failed: both sessions must be bound before lifecycle test."
            )
            return
        }

        val tabBBefore = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]?.boundTabId
        engine.closeSession(ExperimentalSessionSlot.SESSION_A)
        val aClosed = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
        val bWhileAClosed = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]

        if (aClosed?.isOpen != false ||
            aClosed.handshakeState != ExperimentalHandshakeState.UNBOUND ||
            aClosed.boundTabId != null ||
            bWhileAClosed?.isOpen != true ||
            bWhileAClosed.handshakeState != ExperimentalHandshakeState.BOUND ||
            bWhileAClosed.boundTabId != tabBBefore
        ) {
            markFail(
                id = NoProxyCheckId.LIFECYCLE_CREATE_DESTROY_REOPEN,
                observed = "After closing A: A.open=${aClosed?.isOpen}, A.state=${aClosed?.handshakeState?.label}; B.open=${bWhileAClosed?.isOpen}, B.tab=${bWhileAClosed?.boundTabId}",
                failure = "Closing Session A did not cleanly isolate Session A from Session B."
            )
            return
        }

        engine.openSession(ExperimentalSessionSlot.SESSION_A)
        val aRebound = awaitCondition {
            val a = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            a != null && a.isOpen && a.handshakeState == ExperimentalHandshakeState.BOUND &&
                a.boundTabId != null && a.boundTabId != tabBBefore
        }
        val aFinal = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
        if (aRebound && aFinal != null) {
            markPass(
                id = NoProxyCheckId.LIFECYCLE_CREATE_DESTROY_REOPEN,
                observed = "Closed A (UNBOUND) while B remained BOUND (tabId=$tabBBefore); reopened A -> BOUND (tabId=${aFinal.boundTabId})"
            )
        } else {
            markFail(
                id = NoProxyCheckId.LIFECYCLE_CREATE_DESTROY_REOPEN,
                observed = "Reopened A state=${aFinal?.handshakeState?.label}, tabId=${aFinal?.boundTabId}",
                failure = "Session A did not re-bind cleanly after reopen."
            )
        }
    }

    private suspend fun runCheck9FailClosedBlockWithoutProxy() {
        markRunning(NoProxyCheckId.FAIL_CLOSED_NO_PROXY_BLOCK, "Testing fail-closed block without assigned proxy…")
        if (!ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_A)) {
            markFail(
                id = NoProxyCheckId.FAIL_CLOSED_NO_PROXY_BLOCK,
                observed = "Session A not BOUND.",
                failure = "Precondition failed: Session A must be bound before testing no-proxy fail-closed block."
            )
            return
        }

        engine.setGlobalFailClosedForUnmapped(true)
        engine.assignProxy(ExperimentalSessionSlot.SESSION_A, null)
        val baselineBlocks = engine.telemetryEvents.value.count {
            it.type == "preflight_fail_closed_blocked" && it.sessionId == ExperimentalSessionSlot.SESSION_A.sessionId
        }

        val loadResult = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.invalid/")
        val currentBlocks = engine.telemetryEvents.value.count {
            it.type == "preflight_fail_closed_blocked" && it.sessionId == ExperimentalSessionSlot.SESSION_A.sessionId
        }
        val reason = loadResult.exceptionOrNull()?.message.orEmpty()

        if (loadResult.isFailure && currentBlocks > baselineBlocks && reason.contains("Fail-closed", ignoreCase = true)) {
            markPass(
                id = NoProxyCheckId.FAIL_CLOSED_NO_PROXY_BLOCK,
                observed = "Blocked https://example.invalid/ fail-closed (preflight_fail_closed_blocked emitted; zero direct socket created)."
            )
        } else {
            markFail(
                id = NoProxyCheckId.FAIL_CLOSED_NO_PROXY_BLOCK,
                observed = "loadUrl.isFailure=${loadResult.isFailure}, blockEventsDelta=${currentBlocks - baselineBlocks}",
                failure = "External HTTPS request without an assigned proxy was NOT blocked fail-closed."
            )
        }
    }

    private suspend fun runCheck10InvalidExpiredNonceRejection() {
        markRunning(NoProxyCheckId.INVALID_EXPIRED_NONCE_REJECTION, "Testing invalid/expired handshake nonce rejection…")
        if (!ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_B)) {
            markFail(
                id = NoProxyCheckId.INVALID_EXPIRED_NONCE_REJECTION,
                observed = "Session B not BOUND.",
                failure = "Precondition failed: Session B must be open & bound."
            )
            return
        }

        val baselineRejects = engine.telemetryEvents.value.count {
            it.type == "session_handshake_rejected" && it.sessionId == ExperimentalSessionSlot.SESSION_B.sessionId
        }

        val probeResult = engine.probeInvalidHandshakeNonce(ExperimentalSessionSlot.SESSION_B)
        if (probeResult.isFailure) {
            markFail(
                id = NoProxyCheckId.INVALID_EXPIRED_NONCE_REJECTION,
                observed = "probeInvalidHandshakeNonce() failed.",
                failure = probeResult.exceptionOrNull()?.message ?: "Could not launch invalid-nonce probe."
            )
            return
        }

        val rejected = awaitCondition {
            val rejects = engine.telemetryEvents.value.count {
                it.type == "session_handshake_rejected" && it.sessionId == ExperimentalSessionSlot.SESSION_B.sessionId
            }
            val stateB = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            rejects > baselineRejects &&
                stateB?.handshakeState == ExperimentalHandshakeState.FAILED &&
                stateB.boundTabId == null
        }

        val navWhileFailed = engine.loadUrl(ExperimentalSessionSlot.SESSION_B, "https://example.invalid/")
        // Restore Session B cleanly
        engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_B)
        val restored = awaitCondition {
            val s = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            s != null && s.handshakeState == ExperimentalHandshakeState.BOUND && (s.boundTabId ?: -1) >= 0
        }

        if (rejected && navWhileFailed.isFailure && restored) {
            markPass(
                id = NoProxyCheckId.INVALID_EXPIRED_NONCE_REJECTION,
                observed = "Invalid nonce rejected (session_handshake_rejected), session FAILED & external nav blocked, then retry restored BOUND."
            )
        } else {
            markFail(
                id = NoProxyCheckId.INVALID_EXPIRED_NONCE_REJECTION,
                observed = "rejected=$rejected, navBlockedWhileFailed=${navWhileFailed.isFailure}, restored=$restored",
                failure = "Invalid/expired nonce was not cleanly rejected and recovered."
            )
        }
    }

    private suspend fun runCheck11RouterDisconnectBlocksNavAndReload(): RouterDisconnectTransitionEvidence {
        markRunning(NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD, "Triggering real native port disconnect…")
        if (!ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_A) ||
            !ensureSessionOpenAndBound(ExperimentalSessionSlot.SESSION_B) ||
            !engine.runtimeDiagnostics.value.nativePortConnected
        ) {
            val reason = "Precondition failed: native port must be connected and both sessions must be BOUND before disconnect test."
            markFail(
                id = NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD,
                observed = "nativePortConnected=${engine.runtimeDiagnostics.value.nativePortConnected}, Sessions A & B not both BOUND.",
                failure = reason
            )
            return RouterDisconnectTransitionEvidence(
                initiallyConnected = false,
                disconnectTriggered = false,
                disconnectObserved = false,
                failureReason = reason
            )
        }

        val disconnectResult = engine.triggerSimulatedRouterDisconnect(reconnectAfterMs = reconnectAfterMs)
        if (disconnectResult.isFailure) {
            val reason = disconnectResult.exceptionOrNull()?.message ?: "Could not request port disconnect."
            markFail(
                id = NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD,
                observed = "triggerSimulatedRouterDisconnect() failed (nativePortConnected=${engine.runtimeDiagnostics.value.nativePortConnected}).",
                failure = reason
            )
            return RouterDisconnectTransitionEvidence(
                initiallyConnected = true,
                disconnectTriggered = false,
                disconnectObserved = false,
                failureReason = reason
            )
        }

        val disconnected = awaitCondition {
            val diag = engine.runtimeDiagnostics.value
            val a = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            val b = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            !diag.nativePortConnected &&
                a?.handshakeState == ExperimentalHandshakeState.FAILED && a.boundTabId == null &&
                b?.handshakeState == ExperimentalHandshakeState.FAILED && b.boundTabId == null
        }
        if (!disconnected) {
            val reason = "Native port did not disconnect and invalidate bindings within ${pollTimeoutMs}ms."
            markFail(
                id = NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD,
                observed = "nativePortConnected=${engine.runtimeDiagnostics.value.nativePortConnected}",
                failure = reason
            )
            return RouterDisconnectTransitionEvidence(
                initiallyConnected = true,
                disconnectTriggered = true,
                disconnectObserved = false,
                failureReason = reason
            )
        }

        val baselineReloadBlocks = engine.telemetryEvents.value.count {
            it.type == "preflight_fail_closed_blocked" && it.detail.contains("cannot reload", ignoreCase = true)
        }
        val loadBlocked = engine.loadUrl(ExperimentalSessionSlot.SESSION_A, "https://example.invalid/")
        engine.reload(ExperimentalSessionSlot.SESSION_A)
        val afterReloadBlocks = engine.telemetryEvents.value.count {
            it.type == "preflight_fail_closed_blocked" && it.detail.contains("cannot reload", ignoreCase = true)
        }

        if (loadBlocked.isFailure && afterReloadBlocks > baselineReloadBlocks) {
            markPass(
                id = NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD,
                observed = "Port disconnected -> bindings invalidated (A & B FAILED), loadUrl() refused, and reload() blocked fail-closed."
            )
        } else {
            markFail(
                id = NoProxyCheckId.ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD,
                observed = "loadBlocked=${loadBlocked.isFailure}, reloadBlockedDelta=${afterReloadBlocks - baselineReloadBlocks}",
                failure = "Either new loadUrl() or reload() was not blocked while router port was disconnected."
            )
        }

        // Disconnect transition itself was explicitly observed; Check 12 can proceed to verify recovery.
        return RouterDisconnectTransitionEvidence(
            initiallyConnected = true,
            disconnectTriggered = true,
            disconnectObserved = true
        )
    }

    private suspend fun runCheck12RouterReconnectRecovery(
        disconnectEvidence: RouterDisconnectTransitionEvidence
    ) {
        markRunning(NoProxyCheckId.ROUTER_RECONNECT_RECOVERY, "Waiting for router port reconnect & re-handshake…")

        // Never treat an already-connected initial port state as a reconnect success.
        if (!disconnectEvidence.isConfirmedDisconnect) {
            val stageDetail = when {
                !disconnectEvidence.initiallyConnected -> "native port was not initially connected with bound sessions"
                !disconnectEvidence.disconnectTriggered -> "disconnect trigger failed"
                else -> "native port was never observed disconnected"
            }
            val reason = buildString {
                append("Reconnect could not be verified because disconnect was not confirmed ($stageDetail)")
                if (!disconnectEvidence.failureReason.isNullOrBlank()) {
                    append(": ${disconnectEvidence.failureReason}")
                }
                append(".")
            }
            markFail(
                id = NoProxyCheckId.ROUTER_RECONNECT_RECOVERY,
                observed = "initiallyConnected=${disconnectEvidence.initiallyConnected}, disconnectTriggered=${disconnectEvidence.disconnectTriggered}, disconnectObserved=${disconnectEvidence.disconnectObserved}, currentPortConnected=${engine.runtimeDiagnostics.value.nativePortConnected}",
                failure = reason
            )
            return
        }

        val reconnected = awaitCondition { engine.runtimeDiagnostics.value.nativePortConnected }
        if (!reconnected) {
            markFail(
                id = NoProxyCheckId.ROUTER_RECONNECT_RECOVERY,
                observed = "Disconnect was confirmed, but nativePortConnected remained false after ${pollTimeoutMs}ms.",
                failure = "Router disconnect was observed, but native port reconnection timed out after ${pollTimeoutMs}ms."
            )
            return
        }

        val retryA = engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_A)
        val retryB = engine.retrySessionHandshake(ExperimentalSessionSlot.SESSION_B)

        val bothRecovered = awaitCondition {
            val a = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
            val b = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
            val tabA = a?.boundTabId
            val tabB = b?.boundTabId
            a != null && b != null &&
                a.handshakeState == ExperimentalHandshakeState.BOUND &&
                b.handshakeState == ExperimentalHandshakeState.BOUND &&
                tabA != null && tabA >= 0 &&
                tabB != null && tabB >= 0 &&
                tabA != tabB
        }
        val stateA = engine.sessions.value[ExperimentalSessionSlot.SESSION_A]
        val stateB = engine.sessions.value[ExperimentalSessionSlot.SESSION_B]
        val tabA = stateA?.boundTabId
        val tabB = stateB?.boundTabId
        if (bothRecovered && stateA != null && stateB != null && tabA != null && tabB != null) {
            markPass(
                id = NoProxyCheckId.ROUTER_RECONNECT_RECOVERY,
                observed = "Confirmed connected -> disconnected -> reconnected transition; both sessions re-bound with distinct non-negative tabIds (Session A tabId=$tabA, Session B tabId=$tabB)."
            )
        } else {
            val failureDetail = when {
                retryA.isFailure -> "Session A retry handshake failed: ${retryA.exceptionOrNull()?.message}"
                retryB.isFailure -> "Session B retry handshake failed: ${retryB.exceptionOrNull()?.message}"
                stateA?.handshakeState != ExperimentalHandshakeState.BOUND ->
                    "Session A failed to re-bind after router reconnect (state=${stateA?.handshakeState?.label}, tabId=$tabA)."
                stateB?.handshakeState != ExperimentalHandshakeState.BOUND ->
                    "Session B failed to re-bind after router reconnect (state=${stateB?.handshakeState?.label}, tabId=$tabB)."
                tabA == null || tabA < 0 || tabB == null || tabB < 0 ->
                    "One or both sessions re-bound with an invalid negative/null tabId (A=$tabA, B=$tabB)."
                tabA == tabB ->
                    "Session A and Session B collided on the same tabId=$tabA after reconnect."
                else ->
                    "Sessions did not both recover to BOUND with distinct non-negative tabIds after reconnect."
            }
            markFail(
                id = NoProxyCheckId.ROUTER_RECONNECT_RECOVERY,
                observed = "Reconnect observed, but recovery incomplete: A=${stateA?.handshakeState?.label}(tab=$tabA), B=${stateB?.handshakeState?.label}(tab=$tabB)",
                failure = failureDetail
            )
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private suspend fun ensureSessionOpenAndBound(slot: ExperimentalSessionSlot): Boolean {
        if (!engine.runtimeDiagnostics.value.runtimeInitialized) {
            if (engine.initializeRuntime().isFailure) return false
        }
        if (!awaitCondition { engine.runtimeDiagnostics.value.nativePortConnected }) {
            return false
        }
        val cur = engine.sessions.value[slot]
        if (cur == null || !cur.isOpen) {
            if (engine.openSession(slot).isFailure) return false
        } else if (cur.handshakeState != ExperimentalHandshakeState.BOUND) {
            if (engine.retrySessionHandshake(slot).isFailure) return false
        }
        return awaitCondition {
            val s = engine.sessions.value[slot]
            s != null && s.isOpen && s.handshakeState == ExperimentalHandshakeState.BOUND && (s.boundTabId ?: -1) >= 0
        }
    }

    private suspend fun triggerAndAwaitProbe(
        slot: ExperimentalSessionSlot,
        probeId: String,
        url: String
    ): LocalPocLoopbackProbeServer.StorageProbeObservation? {
        val result = engine.loadLocalLoopbackProbeUri(slot, url)
        if (result.isFailure) return null
        awaitCondition { probeServer.getObservation(probeId)?.setAcknowledged == true }
        return probeServer.getObservation(probeId)
    }

    private suspend fun awaitCondition(condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + pollTimeoutMs * 1_000_000L
        while (true) {
            if (condition()) return true
            if (System.nanoTime() >= deadline) return false
            delay(pollIntervalMs)
        }
    }

    private fun markRunning(id: NoProxyCheckId, stepLabel: String) {
        _state.update { current ->
            val updated = current.checks + (
                id to NoProxyCheckResult(
                    id = id,
                    status = VerificationStatus.RUNNING,
                    observedSummary = stepLabel,
                    failureExplanation = null,
                    updatedAtMillis = clockMillis()
                )
            )
            current.copy(activeStepLabel = stepLabel, checks = updated)
        }
    }

    private fun markPass(id: NoProxyCheckId, observed: String) {
        _state.update { current ->
            val updated = current.checks + (
                id to NoProxyCheckResult(
                    id = id,
                    status = VerificationStatus.PASS,
                    observedSummary = observed,
                    failureExplanation = null,
                    updatedAtMillis = clockMillis()
                )
            )
            current.copy(checks = updated)
        }
    }

    private fun markFail(id: NoProxyCheckId, observed: String, failure: String) {
        _state.update { current ->
            val updated = current.checks + (
                id to NoProxyCheckResult(
                    id = id,
                    status = VerificationStatus.FAIL,
                    observedSummary = observed,
                    failureExplanation = failure,
                    updatedAtMillis = clockMillis()
                )
            )
            current.copy(checks = updated)
        }
    }

    private fun logCookieStep(step: String, slot: ExperimentalSessionSlot) {
        val state = engine.sessions.value[slot]
        val otherSlot = if (slot == ExperimentalSessionSlot.SESSION_A) {
            ExperimentalSessionSlot.SESSION_B
        } else {
            ExperimentalSessionSlot.SESSION_A
        }
        val otherState = engine.sessions.value[otherSlot]
        runCatching {
            android.util.Log.d(
                LOG_TAG,
                "step=$step slot=${slot.sessionId} isOpen=${state?.isOpen} handshake=${state?.handshakeState} " +
                    "tabId=${state?.boundTabId} cookieStoreId=${state?.observedCookieStoreId.orEmpty().ifBlank { "none" }} " +
                    "peer=${otherSlot.sessionId}(open=${otherState?.isOpen},tabId=${otherState?.boundTabId})"
            )
        }
    }

    companion object {
        private const val LOG_TAG = "AmpleGeckoVerify"

        fun defaultDeviceLabel(): String {
            val model = Build.MODEL.orEmpty().ifBlank { "Unknown Device" }
            val release = Build.VERSION.RELEASE.orEmpty().ifBlank { "?" }
            return "$model · Android $release (API ${Build.VERSION.SDK_INT})"
        }
    }
}
