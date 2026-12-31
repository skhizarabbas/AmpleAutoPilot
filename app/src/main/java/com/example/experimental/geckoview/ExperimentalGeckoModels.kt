package com.example.experimental.geckoview

/**
 * Strictly isolated Phase 4B/4B.1 experimental models for Mozilla GeckoView multi-session proxy PoC.
 * Completely decoupled from production Room entities, WebView engine, and Phase 1-3.1 models.
 */

enum class ExperimentalProxyProtocol(val label: String) {
    HTTP("HTTP"),
    HTTPS("HTTPS"),
    SOCKS5("SOCKS5")
}

enum class ExperimentalHandshakeState(val label: String) {
    UNBOUND("Unbound"),
    PENDING("Binding…"),
    BOUND("Bound"),
    TIMED_OUT("Timed Out"),
    FAILED("Failed")
}

enum class ExperimentalSessionSlot(
    val sessionId: String,
    val contextId: String,
    val displayName: String
) {
    SESSION_A(
        sessionId = "session_a",
        contextId = "ample_poc_session_a",
        displayName = "Session A"
    ),
    SESSION_B(
        sessionId = "session_b",
        contextId = "ample_poc_session_b",
        displayName = "Session B"
    );

    companion object {
        fun fromSessionId(sessionId: String?): ExperimentalSessionSlot? =
            entries.firstOrNull { it.sessionId == sessionId }
    }
}

/**
 * Per-session proxy configuration for the Phase 4B.1 experiment.
 * Both username and password are redacted from [toString] and omitted from [redactedSummary]
 * so telemetry and diagnostic UI never leak proxy credentials.
 */
data class ExperimentalProxyConfig(
    val protocol: ExperimentalProxyProtocol,
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
    val remoteDns: Boolean = true,
    val failClosed: Boolean = true,
    val enabled: Boolean = true
) {
    val hasCredentials: Boolean get() = username.isNotBlank()

    fun redactedSummary(): String {
        if (!enabled) return if (failClosed) "Disabled (Fail-Closed)" else "Direct (No Proxy)"
        val authPart = if (hasCredentials) " [auth]" else ""
        val dnsPart = if (protocol == ExperimentalProxyProtocol.SOCKS5 && remoteDns) " [remoteDNS]" else ""
        return "${protocol.label}://${host.trim()}:$port$authPart$dnsPart"
    }

    override fun toString(): String =
        "ExperimentalProxyConfig(protocol=$protocol, host=$host, port=$port, " +
            "hasCredentials=$hasCredentials, remoteDns=$remoteDns, " +
            "failClosed=$failClosed, enabled=$enabled)"
}

sealed interface ExperimentalValidationResult {
    data object Valid : ExperimentalValidationResult
    data class Invalid(val reason: String) : ExperimentalValidationResult
}

data class ExperimentalProxyTelemetryEvent(
    val timestampMillis: Long,
    val type: String,
    val sessionId: String? = null,
    val tabId: Int = -1,
    val cookieStoreId: String = "",
    val matchedBy: String = "",
    val url: String = "",
    val proxySummary: String = "",
    val detail: String = "",
    val eventId: Long = nextEventId()
) {
    companion object {
        private val sequence = java.util.concurrent.atomic.AtomicLong(0L)
        fun nextEventId(): Long = sequence.incrementAndGet()
    }
}

data class ExperimentalSessionState(
    val slot: ExperimentalSessionSlot,
    val isOpen: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val currentUrl: String = "",
    val title: String = "",
    val assignedProxy: ExperimentalProxyConfig? = null,
    val handshakeState: ExperimentalHandshakeState = ExperimentalHandshakeState.UNBOUND,
    val handshakeError: String? = null,
    val boundTabId: Int? = null,
    val observedCookieStoreId: String = "",
    val lastMatchedBy: String = "",
    val lastRoutedProxySummary: String = "Not yet routed",
    val authFailed: Boolean = false,
    val lastError: String? = null,
    val lastStorageCleanupStatus: String? = null
)

data class ExperimentalRuntimeDiagnostics(
    val geckoViewVersion: String = GECKOVIEW_POC_VERSION,
    val runtimeInitialized: Boolean = false,
    val runtimeStartupMs: Long? = null,
    val extensionInstalled: Boolean = false,
    val nativePortConnected: Boolean = false,
    val handshakeUrlReady: Boolean = false,
    val webRtcPolicyStatus: String = "UNVERIFIED (PENDING)",
    val debugYamlConfigWritten: Boolean = false,
    val globalFailClosedForUnmapped: Boolean = true,
    val processPssMb: Double? = null,
    val jvmHeapUsedMb: Double? = null,
    val lastRuntimeError: String? = null
) {
    companion object {
        const val GECKOVIEW_POC_VERSION = "143.0.20251003115653"
        const val LEAK_PROTECTION_DISCLAIMER =
            "UNVERIFIED: DNS & WebRTC leak containment and SOCKS5 remote DNS require physical-device packet capture. Service Worker/background requests (tabId=-1) cannot be mapped per session and are blocked fail-closed."
    }
}
