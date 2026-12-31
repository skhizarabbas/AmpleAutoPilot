package com.example.experimental.geckoview

import kotlinx.coroutines.flow.StateFlow
import org.mozilla.geckoview.GeckoSession

/**
 * Separate experimental interface for the Phase 4B/4B.1 GeckoView multi-profile proxy PoC.
 * Intentionally isolated from production [com.example.engine.BrowserEngine],
 * [com.example.engine.WebBrowserEngine], and [com.example.engine.ProxyEngine].
 */
interface ExperimentalGeckoProxyEngine {
    val runtimeDiagnostics: StateFlow<ExperimentalRuntimeDiagnostics>
    val sessions: StateFlow<Map<ExperimentalSessionSlot, ExperimentalSessionState>>
    val telemetryEvents: StateFlow<List<ExperimentalProxyTelemetryEvent>>

    fun initializeRuntime(): Result<Unit>
    fun openSession(slot: ExperimentalSessionSlot): Result<Unit>
    fun retrySessionHandshake(slot: ExperimentalSessionSlot): Result<Unit>
    fun assignProxy(slot: ExperimentalSessionSlot, config: ExperimentalProxyConfig?): Result<Unit>
    fun setGlobalFailClosedForUnmapped(enabled: Boolean)
    fun loadUrl(slot: ExperimentalSessionSlot, rawUrl: String): Result<Unit>
    fun reload(slot: ExperimentalSessionSlot)
    fun stop(slot: ExperimentalSessionSlot)
    fun clearSessionStorage(slot: ExperimentalSessionSlot): Result<Unit>
    fun closeSession(slot: ExperimentalSessionSlot): Result<Unit>
    fun clearTelemetry()
    fun refreshMemoryMetrics()
    fun getLiveGeckoSession(slot: ExperimentalSessionSlot): GeckoSession?
    fun shutdown()
}
