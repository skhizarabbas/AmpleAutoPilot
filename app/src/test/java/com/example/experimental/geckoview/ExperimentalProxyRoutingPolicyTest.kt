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
 * JVM/Robolectric unit tests for Phase 4B routing, session-to-context mapping, proxy auth
 * verification, SOCKS5 remote DNS serialization, and fail-closed policy.
 *
 * NOTE: These tests verify Kotlin policy & serialization logic only. They do NOT prove
 * real network-level isolation on physical Android hardware.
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

        val blankHost = validHttp.copy(host = "   ")
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(blankHost) is ExperimentalValidationResult.Invalid)

        val schemeInHost = validHttp.copy(host = "http://192.168.1.50")
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(schemeInHost) is ExperimentalValidationResult.Invalid)

        val invalidPortZero = validHttp.copy(port = 0)
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(invalidPortZero) is ExperimentalValidationResult.Invalid)

        val invalidPortHigh = validHttp.copy(port = 70000)
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(invalidPortHigh) is ExperimentalValidationResult.Invalid)

        val passwordWithoutUsername = validHttp.copy(username = "", password = "secretOnly")
        assertTrue(ExperimentalProxyRoutingPolicy.validateProxyConfig(passwordWithoutUsername) is ExperimentalValidationResult.Invalid)
    }

    @Test
    fun simultaneousSessionsResolveToIndependentProxiesByTabIdAndContextId() {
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
        val ctxMap = mapOf(
            "ample_poc_session_a" to "session_a",
            "ample_poc_session_b" to "session_b"
        )

        val routeA = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 101,
            cookieStoreId = "firefox-default",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByContextId = ctxMap
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.Proxied

        val routeB = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 202,
            cookieStoreId = "firefox-default",
            routesBySessionId = routes,
            sessionIdByTabId = tabMap,
            sessionIdByContextId = ctxMap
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

        // Also verify cookieStoreId fallback resolution when tabId is unavailable (-1)
        val routeByCookieStore = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = -1,
            cookieStoreId = "ample_poc_session_b",
            routesBySessionId = routes,
            sessionIdByTabId = emptyMap(),
            sessionIdByContextId = ctxMap
        ) as ExperimentalProxyRoutingPolicy.RouteResolution.Proxied

        assertEquals("session_b", routeByCookieStore.sessionId)
        assertEquals("cookieStoreId", routeByCookieStore.matchedBy)
        assertEquals("10.0.0.22", routeByCookieStore.host)
    }

    @Test
    fun failClosedBlocksUnmappedDisabledAndInvalidRoutesWithoutDirectFallback() {
        val unmappedBlocked = ExperimentalProxyRoutingPolicy.resolveRoute(
            tabId = 999,
            cookieStoreId = "",
            routesBySessionId = emptyMap(),
            sessionIdByTabId = emptyMap(),
            sessionIdByContextId = emptyMap(),
            globalFailClosedForUnmapped = true
        )
        assertTrue(unmappedBlocked is ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked)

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
            sessionIdByContextId = emptyMap()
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
            sessionIdByContextId = emptyMap()
        )
        assertTrue(invalidResult is ExperimentalProxyRoutingPolicy.RouteResolution.FailClosedBlocked)
    }

    @Test
    fun authChallengeStrictlyVerifiesIsProxyHostPortAndRetryCap() {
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

        // Mismatched challenger host/port is canceled
        val mismatchDecision = ExperimentalProxyRoutingPolicy.evaluateAuthChallenge(
            isProxyChallenge = true,
            challengerHost = "evil-proxy.example",
            challengerPort = 3128,
            assignedConfig = proxyA,
            attemptNumber = 1
        )
        assertTrue(mismatchDecision is ExperimentalProxyRoutingPolicy.AuthDecision.Cancel)

        // Exceeding retry limit cancels cleanly to prevent infinite 407 loop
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
    fun syncPayloadPreservesIndependentSessionRoutesAndRedactsPasswordsInLogs() {
        val proxyA = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.HTTP,
            host = "10.0.0.10",
            port = 8080,
            username = "uA",
            password = "SUPER_SECRET_A"
        )
        val proxyB = ExperimentalProxyConfig(
            protocol = ExperimentalProxyProtocol.SOCKS5,
            host = "10.0.0.20",
            port = 1080,
            username = "uB",
            password = "SUPER_SECRET_B",
            remoteDns = true
        )

        // Password must never appear in toString(), redactedSummary(), or redactSecrets()
        assertFalse(proxyA.toString().contains("SUPER_SECRET_A"))
        assertFalse(proxyA.redactedSummary().contains("SUPER_SECRET_A"))
        assertFalse(
            ExperimentalProxyRoutingPolicy.redactSecrets(
                "Error with SUPER_SECRET_A and SUPER_SECRET_B",
                listOf(proxyA, proxyB)
            ).contains("SUPER_SECRET")
        )

        val sessions = mapOf(
            ExperimentalSessionSlot.SESSION_A to ExperimentalSessionState(
                slot = ExperimentalSessionSlot.SESSION_A,
                isOpen = true,
                boundTabId = 11,
                assignedProxy = proxyA
            ),
            ExperimentalSessionSlot.SESSION_B to ExperimentalSessionState(
                slot = ExperimentalSessionSlot.SESSION_B,
                isOpen = true,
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
        val first = routes.getJSONObject(0)
        val second = routes.getJSONObject(1)
        assertEquals("session_a", first.getString("sessionId"))
        assertEquals("ample_poc_session_a", first.getString("contextId"))
        assertEquals(11, first.getInt("tabId"))
        assertEquals("HTTP", first.getString("protocol"))
        assertEquals("10.0.0.10", first.getString("host"))

        assertEquals("session_b", second.getString("sessionId"))
        assertEquals("ample_poc_session_b", second.getString("contextId"))
        assertEquals(22, second.getInt("tabId"))
        assertEquals("SOCKS5", second.getString("protocol"))
        assertEquals("10.0.0.20", second.getString("host"))
        assertTrue(second.getBoolean("remoteDns"))

        val yaml = ExperimentalProxyRoutingPolicy.buildGeckoConfigYaml(disableWebRtcCompletely = false)
        assertTrue(yaml.contains("network.proxy.socks_remote_dns: true"))
        assertTrue(yaml.contains("media.peerconnection.ice.proxy_only: true"))
    }
}
