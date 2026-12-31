package com.example.experimental.geckoview

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/**
 * Pure, deterministic routing, validation, handshake payload, auth-challenge, fail-closed,
 * and URL/credential redaction policy engine for the Phase 4B.1 GeckoView PoC.
 *
 * Mirrors the exact invariants enforced inside `assets/experimental_gecko_proxy_ext/background.js`.
 * Unit tests exercising this class verify Kotlin policy logic only—they do NOT prove live
 * GeckoView network isolation on physical hardware.
 */
object ExperimentalProxyRoutingPolicy {

    const val MAX_AUTH_ATTEMPTS_PER_REQUEST = 2
    const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 5_000L
    const val FAIL_CLOSED_BLACKHOLE_HOST = "127.0.0.1"
    const val FAIL_CLOSED_BLACKHOLE_PORT = 1

    private val GENERIC_COOKIE_STORE_IDS = setOf(
        "",
        "firefox-default",
        "firefox-private"
    )

    private val AUTH_HEADER_REGEX = Regex(
        pattern = "(?i)(proxy-authorization|authorization)\\s*[:=]\\s*[^\\r\\n,;]+",
        option = RegexOption.IGNORE_CASE
    )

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
            val isBackgroundRequest: Boolean,
            val reason: String
        ) : RouteResolution
    }

    sealed interface AuthDecision {
        data class SupplyCredentials(val username: String, val password: String) : AuthDecision
        data object IgnoreOriginAuth : AuthDecision
        data class Cancel(val reason: String) : AuthDecision
    }

    data class CookieStoreOwnershipResult(
        val uniqueOwnerByCookieStoreId: Map<String, String>,
        val collidedOwnersByCookieStoreId: Map<String, List<String>>
    )

    fun isGenericCookieStoreId(cookieStoreId: String?): Boolean =
        cookieStoreId.isNullOrBlank() || GENERIC_COOKIE_STORE_IDS.contains(cookieStoreId.trim())

    /**
     * Deterministically builds unique non-generic cookieStoreId ownership from authoritative
     * per-session observations. If two or more sessions report the same non-generic cookieStoreId,
     * it is excluded from [CookieStoreOwnershipResult.uniqueOwnerByCookieStoreId] for ALL colliding
     * sessions and recorded in [CookieStoreOwnershipResult.collidedOwnersByCookieStoreId].
     */
    fun buildUniqueCookieStoreOwnership(
        observedCookieStoreIdBySessionId: Map<String, String>
    ): CookieStoreOwnershipResult {
        val ownersByStore = linkedMapOf<String, LinkedHashSet<String>>()
        observedCookieStoreIdBySessionId.forEach { (sessionId, rawStoreId) ->
            val storeId = rawStoreId.trim()
            if (sessionId.isBlank() || isGenericCookieStoreId(storeId)) return@forEach
            ownersByStore.getOrPut(storeId) { linkedSetOf() }.add(sessionId)
        }

        val unique = linkedMapOf<String, String>()
        val collided = linkedMapOf<String, List<String>>()
        ownersByStore.forEach { (storeId, owners) ->
            if (owners.size == 1) {
                unique[storeId] = owners.first()
            } else if (owners.size > 1) {
                collided[storeId] = owners.sorted()
            }
        }
        return CookieStoreOwnershipResult(
            uniqueOwnerByCookieStoreId = unique,
            collidedOwnersByCookieStoreId = collided
        )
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
            lower.contains("://") -> null // Disallow file://, content://, javascript:, data:, etc.
            else -> "https://$trimmed"
        }
    }

    /**
     * Resolves a request strictly by exact trusted [tabId] or exact unique non-default
     * [cookieStoreId]. Never guesses Session A or Session B and never matches generic
     * `firefox-default` / `firefox-private` cookie stores.
     */
    fun resolveRoute(
        tabId: Int,
        cookieStoreId: String,
        routesBySessionId: Map<String, ExperimentalProxyConfig>,
        sessionIdByTabId: Map<Int, String>,
        sessionIdByUniqueCookieStoreId: Map<String, String>,
        globalFailClosedForUnmapped: Boolean = true,
        collidedCookieStoreIds: Set<String> = emptySet()
    ): RouteResolution {
        val isBackground = tabId < 0
        val normalizedStoreId = cookieStoreId.trim()
        val isCollidedStore = normalizedStoreId.isNotEmpty() && collidedCookieStoreIds.contains(normalizedStoreId)
        val (sessionId, matchedBy) = when {
            tabId >= 0 && sessionIdByTabId.containsKey(tabId) ->
                sessionIdByTabId[tabId] to "tabId"
            !isGenericCookieStoreId(normalizedStoreId) &&
                !isCollidedStore &&
                sessionIdByUniqueCookieStoreId.containsKey(normalizedStoreId) ->
                sessionIdByUniqueCookieStoreId[normalizedStoreId] to "cookieStoreId"
            isCollidedStore ->
                null to if (isBackground) "unmapped_background_ambiguous_cookie_store" else "unmapped_ambiguous_cookie_store"
            else ->
                null to if (isBackground) "unmapped_background" else "unmapped_tab"
        }

        if (sessionId == null) {
            return if (isCollidedStore || globalFailClosedForUnmapped) {
                RouteResolution.FailClosedBlocked(
                    sessionId = null,
                    matchedBy = matchedBy,
                    isBackgroundRequest = isBackground,
                    reason = when {
                        isCollidedStore ->
                            "Mandatory fail-closed: ambiguous collided cookieStoreId '$normalizedStoreId' rejected for all sessions (independent of globalFailClosedForUnmapped)."
                        isBackground ->
                            "Background/Service Worker request (tabId=$tabId) has no unique session mapping; blocked fail-closed."
                        else ->
                            "Unmapped tab request (tabId=$tabId) blocked by fail-closed policy."
                    }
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
                    isBackgroundRequest = isBackground,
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
                    isBackgroundRequest = isBackground,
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
                    isBackgroundRequest = isBackground,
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

    fun buildRegisterHandshakePayload(slot: ExperimentalSessionSlot, nonce: String): JSONObject =
        JSONObject().apply {
            put("command", "register_handshake")
            put("sessionId", slot.sessionId)
            put("contextId", slot.contextId)
            put("nonce", nonce)
        }

    fun buildHandshakeUri(
        handshakeBaseUrl: String,
        slot: ExperimentalSessionSlot,
        nonce: String
    ): String {
        val encodedNonce = URLEncoder.encode(nonce, "UTF-8")
        val encodedSession = URLEncoder.encode(slot.sessionId, "UTF-8")
        val separator = if (handshakeBaseUrl.contains("?")) "&" else "?"
        return "${handshakeBaseUrl}${separator}nonce=$encodedNonce&session=$encodedSession"
    }

    /**
     * Builds the native-messaging sync payload pushed to the private built-in WebExtension port.
     * Never log or serialize this JSON into telemetry or ActivityLog.
     */
    fun buildSyncRoutesPayload(
        sessions: Map<ExperimentalSessionSlot, ExperimentalSessionState>,
        globalFailClosedForUnmapped: Boolean
    ): JSONObject {
        val routesArray = JSONArray()
        sessions.values.forEach { state ->
            val proxy = state.assignedProxy
            val authoritativeCookieStoreId = if (
                state.isOpen && state.handshakeState == ExperimentalHandshakeState.BOUND
            ) {
                state.observedCookieStoreId.trim()
            } else {
                ""
            }
            val routeObj = JSONObject().apply {
                put("sessionId", state.slot.sessionId)
                put("contextId", state.slot.contextId)
                put("isOpen", state.isOpen)
                put("observedCookieStoreId", authoritativeCookieStoreId)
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

    fun buildSetLoopbackProbePortPayload(port: Int): JSONObject =
        JSONObject().apply {
            put("command", "set_local_loopback_probe_port")
            put("port", if (port in 1025..65535) port else 0)
        }

    fun buildDisconnectPortForTestPayload(reconnectAfterMs: Long): JSONObject =
        JSONObject().apply {
            put("command", "disconnect_port_for_test")
            put("reconnectAfterMs", reconnectAfterMs.coerceIn(0L, 10_000L))
        }

    fun isAuthorizedLocalLoopbackProbeUrl(rawUrl: String, authorizedPort: Int): Boolean {
        if (authorizedPort !in 1025..65535) return false
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        return runCatching {
            val uri = URI(trimmed)
            uri.scheme.equals("http", ignoreCase = true) &&
                uri.host == "127.0.0.1" &&
                uri.port == authorizedPort &&
                uri.rawPath?.startsWith("/poc_probe/") == true
        }.getOrDefault(false)
    }

    fun buildGeckoConfigYaml(disableWebRtcCompletely: Boolean = false): String = buildString {
        appendLine("# Ample AutoPilot Phase 4B.1 GeckoView PoC Debug Runtime Preferences")
        appendLine("# Note: GeckoView configFilePath is honored on debuggable builds only.")
        appendLine("prefs:")
        appendLine("  network.proxy.socks_remote_dns: true")
        appendLine("  media.peerconnection.ice.proxy_only: true")
        appendLine("  media.peerconnection.ice.proxy_only_if_behind_proxy: true")
        appendLine("  media.peerconnection.ice.default_address_only: true")
        if (disableWebRtcCompletely) {
            appendLine("  media.peerconnection.enabled: false")
        }
    }

    /**
     * Strips sensitive query parameters, fragments, and embedded URL userinfo (`user:pass@`)
     * before storing or rendering URLs in telemetry/diagnostics.
     */
    fun sanitizeUrlForTelemetry(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return@runCatching stripQueryAndFragmentFallback(trimmed)
            if (scheme != "http" && scheme != "https") {
                return@runCatching "$scheme://[internal]"
            }
            val host = uri.host ?: return@runCatching stripQueryAndFragmentFallback(trimmed)
            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            val path = uri.rawPath.orEmpty()
            val hasSensitiveTail = !uri.rawQuery.isNullOrEmpty() || !uri.rawFragment.isNullOrEmpty()
            val suffix = if (hasSensitiveTail) "?[REDACTED]" else ""
            "$scheme://$host$portPart$path$suffix"
        }.getOrElse {
            stripQueryAndFragmentFallback(trimmed)
        }
    }

    private fun stripQueryAndFragmentFallback(rawUrl: String): String {
        val withoutTail = rawUrl.substringBefore('?').substringBefore('#')
        val schemeIdx = withoutTail.indexOf("://")
        if (schemeIdx >= 0) {
            val afterScheme = withoutTail.substring(schemeIdx + 3)
            val atIdx = afterScheme.indexOf('@')
            val slashIdx = afterScheme.indexOf('/')
            if (atIdx >= 0 && (slashIdx < 0 || atIdx < slashIdx)) {
                return withoutTail.substring(0, schemeIdx + 3) + afterScheme.substring(atIdx + 1)
            }
        }
        return withoutTail
    }

    /**
     * Redacts proxy passwords, non-empty proxy usernames, and Authorization/Proxy-Authorization
     * headers from diagnostic strings and telemetry details.
     */
    fun redactSecrets(rawText: String, configs: Collection<ExperimentalProxyConfig?>): String {
        var sanitized = AUTH_HEADER_REGEX.replace(rawText) { match ->
            "${match.groupValues[1]}: ***REDACTED***"
        }
        configs.filterNotNull().forEach { config ->
            if (config.password.isNotEmpty()) {
                sanitized = sanitized.replace(config.password, "***REDACTED***")
            }
            val trimmedUser = config.username.trim()
            if (trimmedUser.length >= 2) {
                sanitized = sanitized.replace(trimmedUser, "***USER***")
            }
        }
        return sanitized
    }
}
