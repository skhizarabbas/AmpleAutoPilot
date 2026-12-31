package com.example.experimental.geckoview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * JVM/Robolectric unit tests for Phase 4B.1 routing policy, strict tabId/cookieStoreId
 * identity matching, background/Service Worker fail-closed handling, proxy auth verification,
 * handshake payload generation, telemetry URL sanitization, and credential redaction.
 *
 * IMPORTANT: These are pure/mocked JVM tests verifying Kotlin policy logic only.
 * They do NOT execute live GeckoView (`libxul.so`) or prove real physical-device network isolation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExperimentalProxyRoutingPolicyTest {

    @Test
    fun sessionSlotsHaveDistinctContextIdsAndSessionIds() {
        val a = ExperimentalSessionSlot.SESSION_A
        val b = ExperimentalSessionSlot.SESSION_B

        assertNotEquals(a.sessionId, b.sessionId)
        assertNotEquals(a.contextId, b.contextId)
        assertEquals("ample_poc_session_a", a.contextId)
        assertEquals("ample_poc_session_b", b.contextId)
        assertEquals(a, ExperimentalSessionSlot.fromSessionId("session_a"))
        assertEquals(b, ExperimentalSessionSlot.fromSessionId("session_b"))
        assertNull(ExperimentalSessionSlot.fromSessionId("unknown"))
    }

    @Test
    fun proxyValidationRejectsInvalidHostPortAndOrphanPassword() {
        val validHttp = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "192.168.1.50",
            port = 8080,
            username = "userA",
            password = "secretA"
        )
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(validHttp) is ExperimentalValidationResult.Valid)

        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(validHttp.copy(host = "   ")) is ExperimentalValidationResult.Invalid)
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(validHttp.copy(host = "http://192.168.1.50")) is ExperimentalValidationResult.Invalid)
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(validHttp.copy(port = 0)) is ExperimentalValidationResult.Invalid)
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(validHttp.copy(port = 70000)) is ExperimentalValidationResult.Invalid)
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(validHttp.copy(username = "", password = "secretOnly")) is ExperimentalValidationResult.Invalid)
    }

    @Test
    fun simultaneousSessionsResolveIndependentlyByExactTabIdAndUniqueCookieStoreId() {
        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.11",
            port = 8080,
            username = "alice",
            password = "alice-password"
        )
        val proxyB = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.SOCKS5,
            host = "10.0.0.22",
            port = 1080,
            username = "bob",
            password = "bob-password",
            remoteDns = true
        )

        val routes = mapOf(
            ExperimentalSessionSlot.SESSION_A.sessionId to proxyA,
            ExperimentalSessionSlot.SESSION_B.sessionId to proxyB
        )
        val tabMap = mapOf(101 to "session_a", 202 to "session_b")
        val uniqueCookieStores = mapOf(
            "firefox-container-101" to "session_a",
            "firefox-container-202" to "session_b"
        )

        val routeA = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 101,
            cookieStoreId = "firefox-default",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = uniqueCookieStores
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.Proxied

        val routeB = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 202,
            cookieStoreId = "firefox-default",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = uniqueCookieStores
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.Proxied

        assertEquals("session_a", routeA.sessionId)
        assertEquals("tabId", routeA.matchedBy)
        assertEquals("http", routeA.proxyType)
        assertEquals("10.0.0.11", routeA.host)
        assertEquals(8080, routeA.port)
        assertNull(routeA.proxyDns)
        assertFalse(routeA.hasSocksCredentials)

        assertEquals("session_b", routeB.sessionId)
        assertEquals("tabId", routeB.matchedBy)
        assertEquals("socks", routeB.proxyType)
        assertEquals("10.0.0.22", routeB.host)
        assertEquals(1080, routeB.port)
        assertEquals(true, routeB.proxyDns)
        assertTrue(routeB.hasSocksCredentials)

        // Exact unique non-default cookieStoreId resolves cleanly even if tabId is not present
        val routeByExactUniqueStore = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 303,
            cookieStoreId = "firefox-container-202",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = uniqueCookieStores
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.Proxied

        assertEquals("session_b", routeByExactUniqueStore.sessionId)
        assertEquals("cookieStoreId", routeByExactUniqueStore.matchedBy)
        assertEquals("10.0.0.22", routeByExactUniqueStore.host)
    }

    @Test
    fun genericAndUnexpectedCookieStoreIdsAndUnknownTabsNeverMatchAndFailClosed() {
        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.11",
            port = 8080
        )
        val routes = mapOf("session_a" to proxyA)
        val tabMap = mapOf(101 to "session_a")
        // Even if a caller mistakenly tried to map generic stores, policy must reject them
        val uniqueCookieStores = mapOf(
            "firefox-default" to "session_a",
            "firefox-private" to "session_a",
            "firefox-container-101" to "session_a"
        )

        assertTrue(ExperimentalProxyRoutingPolicy.isGenericCookieStoreId(""))
        assertTrue(ExperimentalProxyRoutingPolicy.isGenericCookieStoreId("firefox-default"))
        assertTrue(ExperimentalProxyRoutingPolicy.isGenericCookieStoreId("firefox-private"))
        assertFalse(ExperimentalProxyRoutingPolicy.isGenericCookieStoreId("firefox-container-101"))

        // Unknown tabId with generic firefox-default must NEVER guess Session A
        val genericDefaultBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 999,
            cookieStoreId = "firefox-default",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = uniqueCookieStores,
            globalFailClosedForUnmapped = true
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked
        assertNull(genericDefaultBlocked.sessionId)
        assertEquals("unmapped_tab", genericDefaultBlocked.matchedBy)
        assertFalse(genericDefaultBlocked.isBackgroundRequest)

        // Unknown tabId with generic firefox-private must fail closed
        val genericPrivateBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 999,
            cookieStoreId = "firefox-private",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = uniqueCookieStores,
            globalFailClosedForUnmapped = true
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked
        assertNull(genericPrivateBlocked.sessionId)

        // Substring or unexpected cookieStoreId must NEVER fuzzy-match
        val substringBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 999,
            cookieStoreId = "firefox-container-101-spoofed",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = uniqueCookieStores,
            globalFailClosedForUnmapped = true
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked
        assertNull(substringBlocked.sessionId)
        assertEquals("unmapped_tab", substringBlocked.matchedBy)
    }

    @Test
    fun backgroundServiceWorkerRequestsWithNegativeTabIdAreClassifiedAndBlockedFailClosed() {
        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.11",
            port = 8080
        )
        val routes = mapOf("session_a" to proxyA)
        val tabMap = mapOf(101 to "session_a")

        val bgBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = -1,
            cookieStoreId = "firefox-default",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = emptyMap(),
            globalFailClosedForUnmapped = true
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked

        assertNull(bgBlocked.sessionId)
        assertTrue(bgBlocked.isBackgroundRequest)
        assertEquals("unmapped_background", bgBlocked.matchedBy)
        assertTrue(bgBlocked.reason.contains("Service Worker"))
    }

    @Test
    fun failClosedBlocksMissingDisabledAndInvalidProxyConfigsWithoutDirectFallback() {
        val missingProxy = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 10,
            cookieStoreId = "",
            routesBySessionId = emptyMap(),
            sessionIdByTabId = mapOf(10 to "session_a"),
            sessionIdByUniqueCookieStoreId = emptyMap(),
            globalFailClosedForUnmapped = true
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked
        assertEquals("session_a", missingProxy.sessionId)

        val disabledFailClosed = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.1",
            port = 8080,
            enabled = false,
            failClosed = true
        )
        val disabledResult = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 10,
            cookieStoreId = "",
            routesBySessionId = mapOf("session_a" to disabledFailClosed),
            sessionIdByTabId = mapOf(10 to "session_a"),
            sessionIdByUniqueCookieStoreId = emptyMap()
        )
        assertTrue(disabledResult is ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked)

        val invalidFailClosed = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.SOCKS5,
            host = "",
            port = 0,
            enabled = true,
            failClosed = true
        )
        val invalidResult = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 10,
            cookieStoreId = "",
            routesBySessionId = mapOf("session_a" to invalidFailClosed),
            sessionIdByTabId = mapOf(10 to "session_a"),
            sessionIdByUniqueCookieStoreId = emptyMap()
        )
        assertTrue(invalidResult is ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked)
    }

    @Test
    fun authChallengeStrictlyVerifiesIsProxyHostPortMissingCredsAndRetryCap() {
        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "proxy-a.internal",
            port = 3128,
            username = "userA",
            password = "top-secret-password"
        )

        // Origin server 401 must never receive proxy credentials
        val originDecision = ExperimentalProxyRoutingPolicy.evaluateAuthChallenge(
            isProxyChallenge = false,
            challengerHost = "proxy-a.internal",
            challengerPort = 3128,
            assignedConfig = proxyA,
            attemptNumber = 1
        )
        assertTrue(originDecision is ExperimentalProxyRoutingPolicy.AuthDecision.IgnoreOriginAuth)

        // Valid 407 from exact configured proxy host/port succeeds
        val validDecision = ExperimentalProxyRoutingPolicy.evaluateAuthChallenge(
            isProxyChallenge = true,
            challengerHost = "PROXY-A.INTERNAL",
            challengerPort = 3128,
            assignedConfig = proxyA,
            attemptNumber = 1
        ) as ExperimentalProxyRoutingPolicy.AuthDecision.SupplyCredentials
        assertEquals("userA", validDecision.username)
        assertEquals("top-secret-password", validDecision.password)

        // Host mismatch cancels
        val hostMismatch = ExperimentalProxyRoutingPolicy.evaluateAuthChallenge(
            isProxyChallenge = true,
            challengerHost = "evil-proxy.example",
            challengerPort = 3128,
            assignedConfig = proxyA,
            attemptNumber = 1
        )
        assertTrue(hostMismatch is ExperimentalProxyRoutingPolicy.AuthDecision.Cancel)

        // Port mismatch cancels
        val portMismatch = ExperimentalProxyRoutingPolicy.evaluateAuthChallenge(
            isProxyChallenge = true,
            challengerHost = "proxy-a.internal",
            challengerPort = 8080,
            assignedConfig = proxyA,
            attemptNumber = 1
        )
        assertTrue(portMismatch is ExperimentalProxyRoutingPolicy.AuthDecision.Cancel)

        // Missing credentials cancels
        val noCreds = ExperimentalProxyRoutingPolicy.evaluateAuthChallenge(
            isProxyChallenge = true,
            challengerHost = "proxy-a.internal",
            challengerPort = 3128,
            assignedConfig = proxyA.copy(username = "", password = ""),
            attemptNumber = 1
        )
        assertTrue(noCreds is ExperimentalProxyRoutingPolicy.AuthDecision.Cancel)

        // Exceeding bounded attempt limit cancels cleanly
        val retryExceeded = ExperimentalProxyRoutingPolicy.evaluateAuthChallenge(
            isProxyChallenge = true,
            challengerHost = "proxy-a.internal",
            challengerPort = 3128,
            assignedConfig = proxyA,
            attemptNumber = ExperimentalProxyRoutingPolicy.MAX_AUTH_ATTEMPTS_PER_REQUEST + 1
        )
        assertTrue(retryExceeded is ExperimentalProxyRoutingPolicy.AuthDecision.Cancel)
    }

    @Test
    fun telemetryUrlSanitizationStripsQueryFragmentsUserinfoAndInternalSchemes() {
        assertEquals(
            "https://api.example.com/v1/profile?[REDACTED]",
            ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry(
                "https://alice:SuperSecret99@api.example.com/v1/profile?token=abc123&session=xyz#frag-secret"
            )
        )
        assertEquals(
            "http://10.0.0.5:8080/check",
            ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry("http://user:pass@10.0.0.5:8080/check")
        )
        assertEquals(
            "https://example.org/page?[REDACTED]",
            ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry("https://example.org/page#access_token=secret")
        )
        assertEquals(
            "moz-extension://[internal]",
            ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry("moz-extension://1234-abcd/handshake.html?nonce=secret")
        )
        assertEquals(
            "about://[internal]",
            ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry("about:blank")
        )
        assertEquals("", ExperimentalProxyRoutingPolicy.sanitizeUrlForTelemetry("   "))
    }

    @Test
    fun credentialRedactionStripsPasswordsUsernamesAndAuthHeaders() {
        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.10",
            port = 8080,
            username = "proxyAlice",
            password = "SUPER_SECRET_PASSWORD_A"
        )
        val proxyB = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.SOCKS5,
            host = "10.0.0.20",
            port = 1080,
            username = "proxyBob",
            password = "SUPER_SECRET_PASSWORD_B",
            remoteDns = true
        )

        // Neither password nor username should appear in redactedSummary() or toString()
        assertFalse(proxyA.toString().contains("SUPER_SECRET_PASSWORD_A"))
        assertFalse(proxyA.toString().contains("proxyAlice"))
        assertFalse(proxyA.redactedSummary().contains("SUPER_SECRET_PASSWORD_A"))
        assertFalse(proxyA.redactedSummary().contains("proxyAlice"))
        assertTrue(proxyA.redactedSummary().contains("[auth]"))

        val rawLog = "407 error for proxyAlice / SUPER_SECRET_PASSWORD_A; " +
            "Proxy-Authorization: Basic dXNlcjpwYXNz, Authorization: Bearer secretToken123 " +
            "and proxyBob SUPER_SECRET_PASSWORD_B"
        val sanitized = ExperimentalProxyRoutingPolicy.redactSecrets(rawLog, listOf(proxyA, proxyB))

        assertFalse(sanitized.contains("SUPER_SECRET_PASSWORD_A"))
        assertFalse(sanitized.contains("SUPER_SECRET_PASSWORD_B"))
        assertFalse(sanitized.contains("proxyAlice"))
        assertFalse(sanitized.contains("proxyBob"))
        assertFalse(sanitized.contains("dXNlcjpwYXNz"))
        assertFalse(sanitized.contains("secretToken123"))
        assertTrue(sanitized.contains("***REDACTED***"))
        assertTrue(sanitized.contains("***USER***"))
    }

    @Test
    fun handshakePayloadUriSyncPayloadAndDebugYamlBuildersAreDeterministic() {
        val register = ExperimentalProxyRoutingPolicy.buildRegisterHandshakePayload(
            slot = ExperimentalSessionSlot.SESSION_A,
            nonce = "nonce-123"
        )
        assertEquals("register_handshake", register.getString("command"))
        assertEquals("session_a", register.getString("sessionId"))
        assertEquals("ample_poc_session_a", register.getString("contextId"))
        assertEquals("nonce-123", register.getString("nonce"))

        val uri = ExperimentalProxyRoutingPolicy.buildHandshakeUri(
            handshakeBaseUrl = "moz-extension://ext-uuid/handshake.html",
            slot = ExperimentalSessionSlot.SESSION_B,
            nonce = "nonce-456"
        )
        assertEquals(
            "moz-extension://ext-uuid/handshake.html?nonce=nonce-456&session=session_b",
            uri
        )

        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.10",
            port = 8080,
            username = "uA",
            password = "pA"
        )
        val proxyB = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.SOCKS5,
            host = "10.0.0.20",
            port = 1080,
            username = "uB",
            password = "pB",
            remoteDns = true
        )
        val sessions = mapOf(
            ExperimentalSessionSlot.SESSION_A to ExperimentalSessionState(
                slot = ExperimentalSessionSlot.SESSION_A,
                isOpen = true,
                handshakeState = ExperimentalHandshakeState.BOUND,
                boundTabId = 11,
                assignedProxy = proxyA
            ),
            ExperimentalSessionSlot.SESSION_B to ExperimentalSessionState(
                slot = ExperimentalSessionSlot.SESSION_B,
                isOpen = true,
                handshakeState = ExperimentalHandshakeState.BOUND,
                boundTabId = 22,
                assignedProxy = proxyB
            )
        )

        val payload = ExperimentalProxyRoutingPolicy.buildSyncRoutesPayload(
            sessions = sessions,
            globalFailClosedForUnmapped = true
        )
        assertEquals("sync_routes", payload.getString("command"))
        assertTrue(payload.getBoolean("globalFailClosedForUnmapped"))
        val routes = payload.getJSONArray("routes")
        assertEquals(2, routes.length())
        assertEquals("session_a", routes.getJSONObject(0).getString("sessionId"))
        assertEquals("session_b", routes.getJSONObject(1).getString("sessionId"))
        assertTrue(routes.getJSONObject(1).getBoolean("remoteDns"))

        val yaml = ExperimentalProxyRoutingPolicy.buildGeckoConfigYaml(disableWebRtcCompletely = false)
        assertTrue(yaml.contains("debuggable builds only"))
        assertTrue(yaml.contains("network.proxy.socks_remote_dns: true"))
        assertTrue(yaml.contains("media.peerconnection.ice.proxy_only: true"))
    }

    @Test
    fun duplicateCookieStoreIdOwnershipRejectsBothSessionsOrderIndependentlyAndPreservesTabRouting() {
        val proxyA = ExperimentalProxyConfig(ExperimentalProxyProtocol.HTTP, "10.0.0.11", 8080)
        val proxyB = ExperimentalProxyConfig(ExperimentalProxyProtocol.SOCKS5, "10.0.0.22", 1080)
        val routes = mapOf("session_a" to proxyA, "session_b" to proxyB)
        val tabMap = mapOf(101 to "session_a", 202 to "session_b")

        // Distinct non-generic cookieStoreIds map cleanly to their respective sessions
        val distinct = ExperimentalProxyRoutingPolicy.buildUniqueCookieStoreOwnership(
            mapOf("session_a" to "store-a", "session_b" to "store-b")
        )
        assertEquals(mapOf("store-a" to "session_a", "store-b" to "session_b"), distinct.uniqueOwnerByCookieStoreId)
        assertTrue(distinct.collidedOwnersByCookieStoreId.isEmpty())

        // Duplicate cookieStoreId rejected for BOTH sessions regardless of map insertion order
        val collisionAB = ExperimentalProxyRoutingPolicy.buildUniqueCookieStoreOwnership(
            linkedMapOf("session_a" to "store-shared", "session_b" to "store-shared")
        )
        val collisionBA = ExperimentalProxyRoutingPolicy.buildUniqueCookieStoreOwnership(
            linkedMapOf("session_b" to "store-shared", "session_a" to "store-shared")
        )
        assertTrue(collisionAB.uniqueOwnerByCookieStoreId.isEmpty())
        assertTrue(collisionBA.uniqueOwnerByCookieStoreId.isEmpty())
        assertEquals(listOf("session_a", "session_b"), collisionAB.collidedOwnersByCookieStoreId["store-shared"])
        assertEquals(listOf("session_a", "session_b"), collisionBA.collidedOwnersByCookieStoreId["store-shared"])

        // Trusted tabId still resolves to Session A despite collided cookieStoreId
        val tabMatched = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 101,
            cookieStoreId = "store-shared",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = collisionAB.uniqueOwnerByCookieStoreId,
            collidedCookieStoreIds = collisionAB.collidedOwnersByCookieStoreId.keys
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.Proxied
        assertEquals("session_a", tabMatched.sessionId)
        assertEquals("tabId", tabMatched.matchedBy)

        // Unknown tabId with collided cookieStoreId is unmapped and blocked fail-closed
        val unknownTabBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 999,
            cookieStoreId = "store-shared",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = collisionAB.uniqueOwnerByCookieStoreId,
            collidedCookieStoreIds = collisionAB.collidedOwnersByCookieStoreId.keys
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked
        assertNull(unknownTabBlocked.sessionId)
        assertEquals("unmapped_ambiguous_cookie_store", unknownTabBlocked.matchedBy)

        // Background request (tabId=-1) with collided cookieStoreId is also blocked fail-closed
        val bgBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = -1,
            cookieStoreId = "store-shared",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = collisionAB.uniqueOwnerByCookieStoreId,
            collidedCookieStoreIds = collisionAB.collidedOwnersByCookieStoreId.keys
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked
        assertNull(bgBlocked.sessionId)
        assertTrue(bgBlocked.isBackgroundRequest)
        assertEquals("unmapped_background_ambiguous_cookie_store", bgBlocked.matchedBy)

        // Closing Session B allows Session A to claim store-shared uniquely
        val afterCloseB = ExperimentalProxyRoutingPolicy.buildUniqueCookieStoreOwnership(
            mapOf("session_a" to "store-shared")
        )
        assertEquals(mapOf("store-shared" to "session_a"), afterCloseB.uniqueOwnerByCookieStoreId)
        assertTrue(afterCloseB.collidedOwnersByCookieStoreId.isEmpty())

        // Changing Session B to store-b resolves the collision cleanly
        val afterChangeB = ExperimentalProxyRoutingPolicy.buildUniqueCookieStoreOwnership(
            mapOf("session_a" to "store-shared", "session_b" to "store-b")
        )
        assertEquals(
            mapOf("store-shared" to "session_a", "store-b" to "session_b"),
            afterChangeB.uniqueOwnerByCookieStoreId
        )
        assertTrue(afterChangeB.collidedOwnersByCookieStoreId.isEmpty())

        // Generic stores are always excluded from ownership and never trigger collisions
        val generics = ExperimentalProxyRoutingPolicy.buildUniqueCookieStoreOwnership(
            mapOf("session_a" to "firefox-default", "session_b" to "firefox-default")
        )
        assertTrue(generics.uniqueOwnerByCookieStoreId.isEmpty())
        assertTrue(generics.collidedOwnersByCookieStoreId.isEmpty())
    }

    @Test
    fun syncRoutesPayloadOmitsObservedCookieStoreIdForUnboundOrClosedSessions() {
        val sessions = mapOf(
            ExperimentalSessionSlot.SESSION_A to ExperimentalSessionState(
                slot = ExperimentalSessionSlot.SESSION_A,
                isOpen = true,
                handshakeState = ExperimentalHandshakeState.BOUND,
                boundTabId = 10,
                observedCookieStoreId = "store-a"
            ),
            ExperimentalSessionSlot.SESSION_B to ExperimentalSessionState(
                slot = ExperimentalSessionSlot.SESSION_B,
                isOpen = false,
                handshakeState = ExperimentalHandshakeState.UNBOUND,
                boundTabId = null,
                observedCookieStoreId = "stale-store-a"
            )
        )
        val payload = ExperimentalProxyRoutingPolicy.buildSyncRoutesPayload(
            sessions = sessions,
            globalFailClosedForUnmapped = true
        )
        val routes = payload.getJSONArray("routes")
        assertEquals("store-a", routes.getJSONObject(0).getString("observedCookieStoreId"))
        assertTrue(routes.getJSONObject(0).getBoolean("isOpen"))
        assertEquals("", routes.getJSONObject(1).getString("observedCookieStoreId"))
        assertFalse(routes.getJSONObject(1).getBoolean("isOpen"))
    }

    @Test
    fun ambiguousCookieStoreFailsClosedEvenWhenGlobalFailClosedIsDisabled() {
        val proxyA = ExperimentalProxyConfig(ExperimentalProxyProtocol.HTTP, "10.0.0.11", 8080)
        val proxyB = ExperimentalProxyConfig(ExperimentalProxyProtocol.SOCKS5, "10.0.0.22", 1080)
        val routes = mapOf("session_a" to proxyA, "session_b" to proxyB)
        val tabMap = mapOf(101 to "session_a", 202 to "session_b")

        val collided = ExperimentalProxyRoutingPolicy.buildUniqueCookieStoreOwnership(
            mapOf("session_a" to "store-shared", "session_b" to "store-shared")
        )

        // Unknown tabId + collided cookieStoreId MUST fail closed even when globalFailClosedForUnmapped = false
        val unknownTabBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 999,
            cookieStoreId = "store-shared",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = collided.uniqueOwnerByCookieStoreId,
            globalFailClosedForUnmapped = false,
            collidedCookieStoreIds = collided.collidedOwnersByCookieStoreId.keys
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked
        assertNull(unknownTabBlocked.sessionId)
        assertEquals("unmapped_ambiguous_cookie_store", unknownTabBlocked.matchedBy)

        // Background tabId=-1 + collided cookieStoreId MUST also fail closed when globalFailClosedForUnmapped = false
        val bgBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = -1,
            cookieStoreId = "store-shared",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = collided.uniqueOwnerByCookieStoreId,
            globalFailClosedForUnmapped = false,
            collidedCookieStoreIds = collided.collidedOwnersByCookieStoreId.keys
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked
        assertNull(bgBlocked.sessionId)
        assertTrue(bgBlocked.isBackgroundRequest)
        assertEquals("unmapped_background_ambiguous_cookie_store", bgBlocked.matchedBy)

        // Trusted tabId still resolves cleanly despite collision and globalFailClosedForUnmapped = false
        val trustedA = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 101,
            cookieStoreId = "store-shared",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = collided.uniqueOwnerByCookieStoreId,
            globalFailClosedForUnmapped = false,
            collidedCookieStoreIds = collided.collidedOwnersByCookieStoreId.keys
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.Proxied
        assertEquals("session_a", trustedA.sessionId)

        // Unrelated unmapped request (non-collided) still respects globalFailClosedForUnmapped = false -> Direct
        val unrelatedDirect = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 555,
            cookieStoreId = "firefox-default",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByUniqueCookieStoreId = collided.uniqueOwnerByCookieStoreId,
            globalFailClosedForUnmapped = false,
            collidedCookieStoreIds = collided.collidedOwnersByCookieStoreId.keys
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.Direct
        assertNull(unrelatedDirect.sessionId)
        assertEquals("unmapped_tab", unrelatedDirect.matchedBy)
    }
}
