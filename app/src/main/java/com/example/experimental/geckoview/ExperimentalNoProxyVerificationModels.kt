package com.example.experimental.geckoview

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Models for Phase 4B.2 — No-Proxy Physical Device Verification Suite (Redmi Note 14).
 *
 * Strictly distinguishes local no-proxy lifecycle/handshake/storage/fail-closed checks
 * from live proxy routing checks. Never stores raw cookies, passwords, or auth headers.
 */

enum class VerificationStatus(val label: String) {
    NOT_TESTED("NOT TESTED"),
    RUNNING("RUNNING"),
    PASS("PASS"),
    FAIL("FAIL")
}

enum class VerificationCategory(val title: String) {
    HANDSHAKE("1. Session Handshake & Identity"),
    STORAGE_ISOLATION("2. Cookie & Storage Isolation (Local Loopback)"),
    LIFECYCLE_FAIL_CLOSED("3. Lifecycle & Fail-Closed Protection")
}

enum class NoProxyCheckId(
    val category: VerificationCategory,
    val title: String,
    val expectedSummary: String
) {
    HANDSHAKE_SESSION_A(
        category = VerificationCategory.HANDSHAKE,
        title = "Session A Privileged Handshake",
        expectedSummary = "Session A binds via local moz-extension:// handshake with valid tabId >= 0."
    ),
    HANDSHAKE_SESSION_B(
        category = VerificationCategory.HANDSHAKE,
        title = "Session B Handshake & Distinct Tab ID",
        expectedSummary = "Session B binds independently with tabId != Session A and observable cookieStoreId."
    ),
    HANDSHAKE_TIMEOUT_AND_RETRY(
        category = VerificationCategory.HANDSHAKE,
        title = "Handshake Timeout & Retry Recovery",
        expectedSummary = "Unfulfilled handshake enters TIMED_OUT (blocks navigation) and recovers to BOUND on retry."
    ),
    DUPLICATE_TAB_REJECTION(
        category = VerificationCategory.HANDSHAKE,
        title = "Duplicate Tab Ownership Rejection",
        expectedSummary = "Cross-session claim on Session A's bound tabId is rejected without overwriting Session A."
    ),
    STORAGE_SET_AND_ISOLATE(
        category = VerificationCategory.STORAGE_ISOLATION,
        title = "Dual-Session Cookie & localStorage Isolation",
        expectedSummary = "Session A sees only A's marker; Session B sees only B's marker (values redacted)."
    ),
    STORAGE_CLEAR_A_PRESERVES_B(
        category = VerificationCategory.STORAGE_ISOLATION,
        title = "Clear Session A Storage Preserves Session B",
        expectedSummary = "Clearing ample_poc_session_a wipes Session A while Session B stays intact."
    ),
    STORAGE_CLOSE_REOPEN_PERSISTENCE(
        category = VerificationCategory.STORAGE_ISOLATION,
        title = "Close & Reopen Sessions Persistence Check",
        expectedSummary = "After closing & reopening both sessions, handshakes re-bind, A stays cleared, B remains intact."
    ),
    LIFECYCLE_CREATE_DESTROY_REOPEN(
        category = VerificationCategory.LIFECYCLE_FAIL_CLOSED,
        title = "Session Creation, Destruction & Reopen",
        expectedSummary = "Closing Session A unbinds only A while Session B stays open; reopening A re-binds cleanly."
    ),
    FAIL_CLOSED_NO_PROXY_BLOCK(
        category = VerificationCategory.LIFECYCLE_FAIL_CLOSED,
        title = "Fail-Closed Block Without Assigned Proxy",
        expectedSummary = "External https:// navigation is refused fail-closed when no proxy is assigned."
    ),
    INVALID_EXPIRED_NONCE_REJECTION(
        category = VerificationCategory.LIFECYCLE_FAIL_CLOSED,
        title = "Invalid / Expired Binding Nonce Rejected",
        expectedSummary = "Unregistered or expired handshake nonce is rejected and cannot bind a session."
    ),
    ROUTER_DISCONNECT_BLOCKS_NAV_AND_RELOAD(
        category = VerificationCategory.LIFECYCLE_FAIL_CLOSED,
        title = "Router Disconnect Blocks New Navigation & Reload",
        expectedSummary = "Native port disconnect invalidates bindings and blocks both new loadUrl() and reload()."
    ),
    ROUTER_RECONNECT_RECOVERY(
        category = VerificationCategory.LIFECYCLE_FAIL_CLOSED,
        title = "Recovery After Router Reconnect",
        expectedSummary = "After native port reconnects, both sessions re-handshake cleanly to BOUND."
    )
}

data class NoProxyCheckResult(
    val id: NoProxyCheckId,
    val status: VerificationStatus = VerificationStatus.NOT_TESTED,
    val observedSummary: String = "Not executed yet.",
    val failureExplanation: String? = null,
    val updatedAtMillis: Long? = null
) {
    fun formattedTimestamp(): String {
        val ts = updatedAtMillis ?: return "—"
        return SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(ts))
    }
}

data class NoProxyVerificationState(
    val isRunning: Boolean = false,
    val activeStepLabel: String? = null,
    val deviceLabel: String = "",
    val loopbackProbePort: Int = 0,
    val checks: Map<NoProxyCheckId, NoProxyCheckResult> = NoProxyCheckId.entries.associateWith {
        NoProxyCheckResult(id = it)
    },
    val lastRunSummary: String? = null
) {
    val passCount: Int get() = checks.values.count { it.status == VerificationStatus.PASS }
    val failCount: Int get() = checks.values.count { it.status == VerificationStatus.FAIL }
    val notTestedCount: Int get() = checks.values.count { it.status == VerificationStatus.NOT_TESTED }

    companion object {
        const val NO_PROXY_SCOPE_BANNER =
            "NO-PROXY LOCAL VERIFICATION ONLY — Tests GeckoView handshake, local 127.0.0.1 cookie/storage isolation, session lifecycle, and fail-closed gates on device. Does NOT verify live proxy routing, distinct exit IPs, SOCKS5 auth, DNS privacy, or WebRTC leak protection."
    }
}
