"use strict";

/**
 * Ample AutoPilot — Phase 4B Experimental GeckoView Proxy Router
 *
 * Isolates proxy routing per GeckoSession by correlating both:
 *  1) tabId (bound via session-scoped native handshake or tab tracking), and
 *  2) cookieStoreId (if GeckoView surfaces session contextId).
 *
 * Security invariants:
 *  - Fail-closed: never silently falls back to { type: "direct" } when failClosed is enabled.
 *  - Auth host/port verification: only supplies proxy credentials when details.isProxy === true
 *    and challenger host/port match the session's assigned proxy.
 *  - Never transmits or logs raw proxy passwords in telemetry messages.
 */

const NATIVE_APP_ID = "ample_poc_proxy_router";
const MAX_AUTH_ATTEMPTS_PER_REQUEST = 2;
const FAIL_CLOSED_BLACKHOLE = { type: "http", host: "127.0.0.1", port: 1 };

// Maps sessionId ("session_a" | "session_b") -> route config object from Android native layer
const routesBySessionId = new Map();
// Maps contextId ("ample_poc_session_a" | "ample_poc_session_b") -> sessionId
const sessionIdByContextId = new Map();
// Maps numeric Gecko tabId -> sessionId
const sessionIdByTabId = new Map();
// Tracks per-request proxy auth retry counts to prevent infinite 407 loops
const authAttemptsByRequestId = new Map();

let globalFailClosedForUnmapped = true;
let nativePort = null;

function connectNativePort() {
  try {
    nativePort = browser.runtime.connectNative(NATIVE_APP_ID);
    nativePort.onMessage.addListener(handleNativeCommand);
    nativePort.onDisconnect.addListener(() => {
      nativePort = null;
    });
    sendTelemetry({
      type: "port_ready",
      detail: "Native messaging port connected"
    });
  } catch (err) {
    // Keep extension alive; native host can inspect status if port never connects
    nativePort = null;
  }
}

function sendTelemetry(payload) {
  if (!nativePort) {
    return;
  }
  try {
    nativePort.postMessage(
      Object.assign(
        {
          timestampMs: Date.now()
        },
        payload
      )
    );
  } catch (_ignored) {
    // Avoid throwing inside network request listeners
  }
}

function sanitizeProxySummary(route) {
  if (!route || !route.enabled) {
    return "NONE";
  }
  const authTag = route.username ? " [auth]" : "";
  const dnsTag = route.protocol === "SOCKS5" && route.remoteDns ? " [remoteDNS]" : "";
  return `${route.protocol}://${route.host}:${route.port}${authTag}${dnsTag}`;
}

function applyWebRtcPrivacyPolicy() {
  if (
    !browser.privacy ||
    !browser.privacy.network ||
    !browser.privacy.network.webRTCIPHandlingPolicy
  ) {
    sendTelemetry({
      type: "webrtc_policy_status",
      status: "API_UNAVAILABLE",
      detail: "browser.privacy.network.webRTCIPHandlingPolicy is not exposed in this GeckoView build"
    });
    return;
  }

  browser.privacy.network.webRTCIPHandlingPolicy
    .set({ value: "proxy_only" })
    .then(() => browser.privacy.network.webRTCIPHandlingPolicy.get({}))
    .then((result) => {
      sendTelemetry({
        type: "webrtc_policy_status",
        status: "APPLIED",
        detail: `webRTCIPHandlingPolicy=${result && result.value ? result.value : "unknown"} (level=${result && result.levelOfControl ? result.levelOfControl : "unknown"})`
      });
    })
    .catch((err) => {
      sendTelemetry({
        type: "webrtc_policy_status",
        status: "FAILED",
        detail: String(err && err.message ? err.message : err)
      });
    });
}

function handleNativeCommand(message) {
  if (!message || typeof message !== "object") {
    return;
  }

  switch (message.command) {
    case "sync_routes": {
      routesBySessionId.clear();
      sessionIdByContextId.clear();
      if (typeof message.globalFailClosedForUnmapped === "boolean") {
        globalFailClosedForUnmapped = message.globalFailClosedForUnmapped;
      }
      const routes = Array.isArray(message.routes) ? message.routes : [];
      for (const route of routes) {
        if (!route || !route.sessionId) continue;
        routesBySessionId.set(route.sessionId, route);
        if (route.contextId) {
          sessionIdByContextId.set(route.contextId, route.sessionId);
        }
        if (typeof route.tabId === "number" && route.tabId >= 0) {
          sessionIdByTabId.set(route.tabId, route.sessionId);
        }
      }
      sendTelemetry({
        type: "routes_synced",
        routeCount: routesBySessionId.size,
        tabBindingCount: sessionIdByTabId.size,
        detail: `Synced ${routesBySessionId.size} session route(s)`
      });
      break;
    }

    case "bind_tab": {
      if (typeof message.tabId === "number" && message.tabId >= 0 && message.sessionId) {
        sessionIdByTabId.set(message.tabId, message.sessionId);
        sendTelemetry({
          type: "tab_bound",
          sessionId: message.sessionId,
          tabId: message.tabId,
          detail: `Bound tabId=${message.tabId} to ${message.sessionId}`
        });
      }
      break;
    }

    case "unbind_session": {
      if (message.sessionId) {
        routesBySessionId.delete(message.sessionId);
        for (const [tabId, mappedSession] of sessionIdByTabId.entries()) {
          if (mappedSession === message.sessionId) {
            sessionIdByTabId.delete(tabId);
          }
        }
        for (const [ctx, mappedSession] of sessionIdByContextId.entries()) {
          if (mappedSession === message.sessionId) {
            sessionIdByContextId.delete(ctx);
          }
        }
        sendTelemetry({
          type: "session_unbound",
          sessionId: message.sessionId,
          detail: `Cleared proxy route & tab bindings for ${message.sessionId}`
        });
      }
      break;
    }

    case "apply_webrtc_policy": {
      applyWebRtcPrivacyPolicy();
      break;
    }

    default:
      break;
  }
}

function resolveSessionForRequest(details) {
  const tabId = typeof details.tabId === "number" ? details.tabId : -1;
  const cookieStoreId = typeof details.cookieStoreId === "string" ? details.cookieStoreId : "";

  if (tabId >= 0 && sessionIdByTabId.has(tabId)) {
    const sessionId = sessionIdByTabId.get(tabId);
    return {
      sessionId,
      route: routesBySessionId.get(sessionId) || null,
      matchedBy: "tabId",
      tabId,
      cookieStoreId
    };
  }

  if (cookieStoreId && sessionIdByContextId.has(cookieStoreId)) {
    const sessionId = sessionIdByContextId.get(cookieStoreId);
    return {
      sessionId,
      route: routesBySessionId.get(sessionId) || null,
      matchedBy: "cookieStoreId",
      tabId,
      cookieStoreId
    };
  }

  // Also check if cookieStoreId contains a known contextId suffix
  if (cookieStoreId) {
    for (const [ctx, sessionId] of sessionIdByContextId.entries()) {
      if (cookieStoreId.includes(ctx)) {
        return {
          sessionId,
          route: routesBySessionId.get(sessionId) || null,
          matchedBy: "cookieStoreId_substring",
          tabId,
          cookieStoreId
        };
      }
    }
  }

  return {
    sessionId: null,
    route: null,
    matchedBy: "unmapped",
    tabId,
    cookieStoreId
  };
}

function buildProxyInfo(route) {
  if (!route || !route.enabled || !route.host || !route.port) {
    return null;
  }
  const protocol = String(route.protocol || "").toUpperCase();
  if (protocol === "HTTP") {
    return {
      type: "http",
      host: route.host,
      port: Number(route.port)
    };
  }
  if (protocol === "HTTPS") {
    return {
      type: "https",
      host: route.host,
      port: Number(route.port)
    };
  }
  if (protocol === "SOCKS5") {
    const info = {
      type: "socks",
      host: route.host,
      port: Number(route.port),
      proxyDNS: route.remoteDns !== false
    };
    if (route.username) {
      info.username = route.username;
      info.password = route.password || "";
    }
    return info;
  }
  return null;
}

// Listen for handshake messages from session_probe.js so we capture Gecko's exact tabId & cookieStoreId
browser.runtime.onMessage.addListener((message, sender) => {
  if (!message || message.type !== "poc_session_handshake") {
    return;
  }
  const tabId = sender && sender.tab && typeof sender.tab.id === "number" ? sender.tab.id : -1;
  const cookieStoreId =
    sender && sender.tab && typeof sender.tab.cookieStoreId === "string"
      ? sender.tab.cookieStoreId
      : "";

  if (message.sessionId && tabId >= 0) {
    sessionIdByTabId.set(tabId, message.sessionId);
  }
  sendTelemetry({
    type: "session_handshake",
    sessionId: message.sessionId || null,
    tabId,
    cookieStoreId,
    detail: `Observed tabId=${tabId}, cookieStoreId=${cookieStoreId || "(empty)"}`
  });
});

// Layer 1 Fail-Closed Guard: hard-cancel requests before DNS/socket creation when fail-closed blocks them
browser.webRequest.onBeforeRequest.addListener(
  (details) => {
    // Allow internal about:/moz-extension:/data: documents used for session handshake
    if (
      !details.url ||
      (!details.url.startsWith("http://") && !details.url.startsWith("https://"))
    ) {
      return {};
    }

    const resolved = resolveSessionForRequest(details);
    if (!resolved.route) {
      if (globalFailClosedForUnmapped) {
        sendTelemetry({
          type: "request_blocked_fail_closed",
          sessionId: resolved.sessionId,
          tabId: resolved.tabId,
          cookieStoreId: resolved.cookieStoreId,
          matchedBy: resolved.matchedBy,
          url: details.url,
          proxySummary: "BLOCKED",
          detail: "Fail-closed: unmapped request canceled before network egress"
        });
        return { cancel: true };
      }
      return {};
    }

    if (!resolved.route.enabled) {
      if (resolved.route.failClosed) {
        sendTelemetry({
          type: "request_blocked_fail_closed",
          sessionId: resolved.sessionId,
          tabId: resolved.tabId,
          cookieStoreId: resolved.cookieStoreId,
          matchedBy: resolved.matchedBy,
          url: details.url,
          proxySummary: "BLOCKED",
          detail: "Fail-closed: session requires proxy but none is active"
        });
        return { cancel: true };
      }
      return {};
    }

    const proxyInfo = buildProxyInfo(resolved.route);
    if (!proxyInfo && resolved.route.failClosed) {
      sendTelemetry({
        type: "request_blocked_fail_closed",
        sessionId: resolved.sessionId,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: details.url,
        proxySummary: "INVALID_CONFIG",
        detail: "Fail-closed: invalid proxy configuration canceled request"
      });
      return { cancel: true };
    }

    return {};
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);

// Layer 2 Per-Session Proxy Router: assigns distinct ProxyInfo per session without direct fallback
browser.proxy.onRequest.addListener(
  (details) => {
    const resolved = resolveSessionForRequest(details);

    if (!resolved.route) {
      if (globalFailClosedForUnmapped) {
        sendTelemetry({
          type: "proxy_fail_closed_blackhole",
          sessionId: null,
          tabId: resolved.tabId,
          cookieStoreId: resolved.cookieStoreId,
          matchedBy: resolved.matchedBy,
          url: details.url,
          proxySummary: "FAIL_CLOSED_BLACKHOLE",
          detail: "Unmapped request routed to fail-closed blackhole (no direct fallback)"
        });
        return FAIL_CLOSED_BLACKHOLE;
      }
      sendTelemetry({
        type: "proxy_direct",
        sessionId: null,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: details.url,
        proxySummary: "DIRECT",
        detail: "Unmapped request allowed direct (fail-closed disabled)"
      });
      return { type: "direct" };
    }

    if (!resolved.route.enabled) {
      if (resolved.route.failClosed) {
        return FAIL_CLOSED_BLACKHOLE;
      }
      sendTelemetry({
        type: "proxy_direct",
        sessionId: resolved.sessionId,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: details.url,
        proxySummary: "DIRECT",
        detail: "Session explicitly set to Direct (fail-closed off)"
      });
      return { type: "direct" };
    }

    const proxyInfo = buildProxyInfo(resolved.route);
    if (!proxyInfo) {
      return resolved.route.failClosed ? FAIL_CLOSED_BLACKHOLE : { type: "direct" };
    }

    sendTelemetry({
      type: "proxy_routed",
      sessionId: resolved.sessionId,
      tabId: resolved.tabId,
      cookieStoreId: resolved.cookieStoreId,
      matchedBy: resolved.matchedBy,
      url: details.url,
      proxySummary: sanitizeProxySummary(resolved.route),
      detail: `Routed via ${sanitizeProxySummary(resolved.route)} (matchedBy=${resolved.matchedBy})`
    });

    // Return single ProxyInfo with NO direct fallback entry
    return proxyInfo;
  },
  { urls: ["<all_urls>"] }
);

// Layer 3 HTTP/HTTPS Proxy Authentication (407) with strict host/port & isProxy verification
browser.webRequest.onAuthRequired.addListener(
  (details) => {
    if (!details.isProxy) {
      // Never leak proxy credentials to origin server 401 challenges
      return {};
    }

    const resolved = resolveSessionForRequest(details);
    const route = resolved.route;
    if (!route || !route.enabled || !route.username) {
      sendTelemetry({
        type: "proxy_auth_missing",
        sessionId: resolved.sessionId,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: details.url,
        proxySummary: sanitizeProxySummary(route),
        detail: "Proxy requested 407 auth but no credentials configured for session"
      });
      return { cancel: true };
    }

    const challengerHost = details.challenger && details.challenger.host ? details.challenger.host : "";
    const challengerPort = details.challenger && details.challenger.port ? Number(details.challenger.port) : -1;
    if (
      challengerHost.toLowerCase() !== String(route.host).toLowerCase() ||
      challengerPort !== Number(route.port)
    ) {
      sendTelemetry({
        type: "proxy_auth_host_mismatch",
        sessionId: resolved.sessionId,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: details.url,
        proxySummary: sanitizeProxySummary(route),
        detail: `Refused auth: challenger ${challengerHost}:${challengerPort} != ${route.host}:${route.port}`
      });
      return { cancel: true };
    }

    const attempts = (authAttemptsByRequestId.get(details.requestId) || 0) + 1;
    authAttemptsByRequestId.set(details.requestId, attempts);
    if (attempts > MAX_AUTH_ATTEMPTS_PER_REQUEST) {
      authAttemptsByRequestId.delete(details.requestId);
      sendTelemetry({
        type: "proxy_auth_rejected",
        sessionId: resolved.sessionId,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: details.url,
        proxySummary: sanitizeProxySummary(route),
        detail: "Proxy rejected credentials after retry limit; canceling request (fail-closed)"
      });
      return { cancel: true };
    }

    sendTelemetry({
      type: "proxy_auth_supplied",
      sessionId: resolved.sessionId,
      tabId: resolved.tabId,
      cookieStoreId: resolved.cookieStoreId,
      matchedBy: resolved.matchedBy,
      url: details.url,
      proxySummary: sanitizeProxySummary(route),
      detail: `Supplied proxy auth for ${route.host}:${route.port} (attempt ${attempts})`
    });

    return {
      authCredentials: {
        username: route.username,
        password: route.password || ""
      }
    };
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);

// Clean up auth retry tracking when requests finish or error
function cleanupRequestTracking(details) {
  if (details && details.requestId) {
    authAttemptsByRequestId.delete(details.requestId);
  }
}
browser.webRequest.onCompleted.addListener(cleanupRequestTracking, { urls: ["<all_urls>"] });
browser.webRequest.onErrorOccurred.addListener(cleanupRequestTracking, { urls: ["<all_urls>"] });

if (browser.proxy && browser.proxy.onError) {
  browser.proxy.onError.addListener((error) => {
    sendTelemetry({
      type: "proxy_error",
      detail: String(error && error.message ? error.message : error)
    });
  });
}

connectNativePort();
applyWebRtcPrivacyPolicy();
