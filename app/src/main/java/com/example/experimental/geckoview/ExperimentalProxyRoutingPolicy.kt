package com.example.experimental.geckoview

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure, deterministic routing, validation, authentication-challenge, and fail-closed policy engine
 * for the Phase 4B GeckoView PoC.
 *
 * Mirrors the exact routing and security invariants executed inside
 * `assets/experimental_gecko_proxy_ext/background.js`, allowing thorough JVM unit testing
 * without claiming that JVM unit tests prove real device network isolation.
 */
object ExperimentalProxyRoutingPolicy {

    const val MAX_AUTH_ATTEMPTS_PER_REQUEST = 2
    const val FAIL_CLOSED_BLACKHOLE_HOST = "127.0.0.1"
    const val FAIL_CLOSED_BLACKHOLE_PORT = 1

    sealed interface RouteResolution {
        data class Proxied(
            val sessionId: String,
            val matchedBy: String,
            val proxyType: String,
            val host: String,
            val port: Int,
            val proxyDns: Boolean?,
            val hasSocksCredentials: Boolean
        ) : RouteResolution

        data class Direct(
            val sessionId: String?,
            val matchedBy: String
        ) : RouteResolution

        data class FailClosedBlocked(
            val sessionId: String?,
            val matchedBy: String,
            val reason: String
        ) : RouteResolution
    }

    sealed interface AuthDecision {
        data class SupplyCredentials(val username: String, val password: String) : AuthDecision
        data object IgnoreOriginAuth : AuthDecision
        data class Cancel(val reason: String) : AuthDecision
    }

    fun validateProxyConfig(config: ExperimentalProxyConfig): ExperimentalValidationResult {
        if (!config.enabled) {
            return ExperimentalValidationResult.Valid
        }
        val host = config.host.trim()
        if (host.isEmpty()) {
            return ExperimentalValidationResult.Invalid("Proxy host is required.")
        }
        if (host.any { it.isWhitespace() } || host.contains("://") || host.contains("/")) {
            return ExperimentalValidationResult.Invalid("Proxy host must be a bare hostname or IP without scheme/path.")
        }
        if (config.port !in 1..65535) {
            return ExperimentalValidationResult.Invalid("Proxy port must be between 1 and 65535.")
        }
        if (config.password.isNotEmpty() && config.username.isBlank()) {
            return ExperimentalValidationResult.Invalid("Username is required when a proxy password is provided.")
        }
        return ExperimentalValidationResult.Valid
    }

    fun validateNavigationUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.equals("about:blank", ignoreCase = true)) return "about:blank"
        val lower = trimmed.lowercase()
        return when {
            lower.startsWith("https://") || lower.startsWith("http://") -> trimmed
            lower.contains("://") -> null // Disallow file://, content://, javascript:, etc.
            else -> "https://$trimmed"
        }
    }

    fun resolveRoute(
        tabId: Int,
        cookieStoreId: String,
        routesBySessionId: Map<String, ExperimentalProxyConfig>,
        sessionIdByTabId: Map<Int, String>,
        sessionIdByContextId: Map<String, String>,
        globalFailClosedForUnmapped: Boolean = true
    ): RouteResolution {
        val (sessionId, matchedBy) = when {
            tabId >= 0 && sessionIdByTabId.containsKey(tabId) ->
                sessionIdByTabId[tabId] to "tabId"
            cookieStoreId.isNotEmpty() && sessionIdByContextId.containsKey(cookieStoreId) ->
                sessionIdByContextId[cookieStoreId] to "cookieStoreId"
            cookieStoreId.isNotEmpty() -> {
                val substringMatch = sessionIdByContextId.entries.firstOrNull { (ctx, _) ->
                    cookieStoreId.contains(ctx)
                }
                if (substringMatch != null) {
                    substringMatch.value to "cookieStoreId_substring"
                } else {
                    null to "unmapped"
                }
            }
            else -> null to "unmapped"
        }

        if (sessionId == null) {
            return if (globalFailClosedForUnmapped) {
                RouteResolution.FailClosedBlocked(
                    sessionId = null,
                    matchedBy = matchedBy,
                    reason = "Unmapped session request blocked by fail-closed policy."
                )
            } else {
                RouteResolution.Direct(sessionId = null, matchedBy = matchedBy)
            }
        }

        val config = routesBySessionId[sessionId]
        if (config == null) {
            return if (globalFailClosedForUnmapped) {
                RouteResolution.FailClosedBlocked(
                    sessionId = sessionId,
                    matchedBy = matchedBy,
                    reason = "No proxy configuration bound for session $sessionId."
                )
            } else {
                RouteResolution.Direct(sessionId = sessionId, matchedBy = matchedBy)
            }
        }

        if (!config.enabled) {
            return if (config.failClosed) {
                RouteResolution.FailClosedBlocked(
                    sessionId = sessionId,
                    matchedBy = matchedBy,
                    reason = "Proxy disabled on fail-closed session $sessionId."
                )
            } else {
                RouteResolution.Direct(sessionId = sessionId, matchedBy = matchedBy)
            }
        }

        if (validateProxyConfig(config) is ExperimentalValidationResult.Invalid) {
            return if (config.failClosed) {
                RouteResolution.FailClosedBlocked(
                    sessionId = sessionId,
                    matchedBy = matchedBy,
                    reason = "Invalid proxy configuration on fail-closed session $sessionId."
                )
            } else {
                RouteResolution.Direct(sessionId = sessionId, matchedBy = matchedBy)
            }
        }

        val proxyType = when (config.protocol) {
            ExperimentalProxyProtocol.HTTP -> "http"
            ExperimentalProxyProtocol.HTTPS -> "https"
            ExperimentalProxyProtocol.SOCKS5 -> "socks"
        }
        val proxyDns = if (config.protocol == ExperimentalProxyProtocol.SOCKS5) config.remoteDns else null

        return RouteResolution.Proxied(
            sessionId = sessionId,
            matchedBy = matchedBy,
            proxyType = proxyType,
            host = config.host.trim(),
            port = config.port,
            proxyDns = proxyDns,
            hasSocksCredentials = config.protocol == ExperimentalProxyProtocol.SOCKS5 && config.hasCredentials
        )
    }

    fun evaluateAuthChallenge(
        isProxyChallenge: Boolean,
        challengerHost: String,
        challengerPort: Int,
        assignedConfig: ExperimentalProxyConfig?,
        attemptNumber: Int
    ): AuthDecision {
        if (!isProxyChallenge) {
            return AuthDecision.IgnoreOriginAuth
        }
        if (assignedConfig == null || !assignedConfig.enabled || !assignedConfig.hasCredentials) {
            return AuthDecision.Cancel("No proxy credentials configured for session.")
        }
        if (!challengerHost.equals(assignedConfig.host.trim(), ignoreCase = true) ||
            challengerPort != assignedConfig.port
        ) {
            return AuthDecision.Cancel(
                "Challenger $challengerHost:$challengerPort does not match configured proxy ${assignedConfig.host.trim()}:${assignedConfig.port}."
            )
        }
        if (attemptNumber > MAX_AUTH_ATTEMPTS_PER_REQUEST) {
            return AuthDecision.Cancel("Proxy rejected credentials after $MAX_AUTH_ATTEMPTS_PER_REQUEST attempts.")
        }
        return AuthDecision.SupplyCredentials(
            username = assignedConfig.username.trim(),
            password = assignedConfig.password
        )
    }

    /**
     * Builds the native-messaging sync payload pushed to the GeckoView built-in WebExtension.
     * Note: Never serialize this JSON object directly into logs or ActivityLog, as it carries
     * in-memory session proxy credentials to the private built-in WebExtension port.
     */
    fun buildSyncRoutesPayload(
        sessions: Map<ExperimentalSessionSlot, ExperimentalSessionState>,
        globalFailClosedForUnmapped: Boolean
    ): JSONObject {
        val routesArray = JSONArray()
        sessions.values.forEach { state ->
            val proxy = state.assignedProxy
            val routeObj = JSONObject().apply {
                put("sessionId", state.slot.sessionId)
                put("contextId", state.slot.contextId)
                put("tabId", state.boundTabId ?: -1)
                put("enabled", proxy?.enabled == true)
                put("failClosed", proxy?.failClosed ?: true)
                if (proxy != null && proxy.enabled) {
                    put("protocol", proxy.protocol.label)
                    put("host", proxy.host.trim())
                    put("port", proxy.port)
                    put("remoteDns", proxy.remoteDns)
                    put("username", proxy.username.trim())
                    put("password", proxy.password)
                }
            }
            routesArray.put(routeObj)
        }
        return JSONObject().apply {
            put("command", "sync_routes")
            put("globalFailClosedForUnmapped", globalFailClosedForUnmapped)
            put("routes", routesArray)
        }
    }

    fun buildUnbindSessionPayload(slot: ExperimentalSessionSlot): JSONObject =
        JSONObject().apply {
            put("command", "unbind_session")
            put("sessionId", slot.sessionId)
        }

    fun buildGeckoConfigYaml(disableWebRtcCompletely: Boolean = false): String = buildString {
        appendLine("# Ample AutoPilot Phase 4B GeckoView PoC Runtime Preferences")
        appendLine("prefs:")
        appendLine("  network.proxy.socks_remote_dns: true")
        appendLine("  media.peerconnection.ice.proxy_only: true")
        appendLine("  media.peerconnection.ice.proxy_only_if_behind_proxy: true")
        appendLine("  media.peerconnection.ice.default_address_only: true")
        if (disableWebRtcCompletely) {
            appendLine("  media.peerconnection.enabled: false")
        }
    }

    fun redactSecrets(rawText: String, configs: Collection<ExperimentalProxyConfig?>): String {
        var sanitized = rawText
        configs.filterNotNull().forEach { config ->
            if (config.password.isNotEmpty()) {
                sanitized = sanitized.replace(config.password, "***REDACTED***")
            }
        }
        return sanitized
    }
}
