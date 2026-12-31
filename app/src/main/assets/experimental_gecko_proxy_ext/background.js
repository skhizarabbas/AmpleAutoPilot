"use strict";

/**
 * Ample AutoPilot — Phase 4B.1.2 Hardened GeckoView Proxy Router
 *
 * Security & Reliability Invariants:
 *  1. Deterministic session binding via privileged moz-extension:// handshake + single-use nonce
 *     + trusted Gecko sender.tab.id + strict cross-session conflict rejection.
 *  2. Exact request mapping only (tabId or provably unique non-default cookieStoreId). Never
 *     guesses Session A/B, never maps generic ("", "firefox-default", "firefox-private") stores,
 *     and rejects any duplicate cookieStoreId for ALL colliding sessions (order-independent).
 *  3. Background / Service Worker requests (tabId < 0) without a unique session cookieStoreId
 *     are explicitly classified as background/unmapped and blocked fail-closed.
 *  4. Authoritative lifecycle cleanup: register_handshake, unbind_session, sync_routes, and
 *     native port disconnect deterministically clear stale bindings and rebuild ownership.
 *  5. Two-layer fail-closed: webRequest.onBeforeRequest hard-cancels unmapped/disabled/invalid
 *     requests before socket creation; proxy.onRequest never returns { type: "direct" } when
 *     fail-closed applies (uses closed loopback 127.0.0.1:1 blackhole as defense-in-depth).
 *  6. Proxy authentication (407): verifies details.isProxy === true, exact host/port match,
 *     and bounded attempt cap; never leaks credentials to origin 401 challenges.
 *  7. Telemetry privacy: strips query strings, fragments, and URL userinfo; never emits
 *     proxy passwords, usernames, Authorization headers, or sensitive URLs in collision events.
 */

const NATIVE_APP_ID = "ample_poc_proxy_router";
const MAX_AUTH_ATTEMPTS_PER_REQUEST = 2;
const FAIL_CLOSED_BLACKHOLE = { type: "http", host: "127.0.0.1", port: 1 };
const GENERIC_COOKIE_STORE_IDS = new Set([
  "",
  "firefox-default",
  "firefox-private"
]);

// Maps sessionId ("session_a" | "session_b") -> route config object
const routesBySessionId = new Map();
// Authoritative per-session observed non-generic cookieStoreId: sessionId -> cookieStoreId
const observedCookieStoreIdBySessionId = new Map();
// Derived: exact unique non-generic cookieStoreId -> sessionId (never populated for collisions)
const sessionIdByUniqueCookieStoreId = new Map();
// Derived: non-generic cookieStoreIds claimed by 2+ sessions (rejected for ALL sessions)
const collidedCookieStoreIds = new Set();
// Maps trusted numeric Gecko tabId -> sessionId (strictly 1-to-1)
const sessionIdByTabId = new Map();
// Maps sessionId -> { nonce, contextId } awaiting handshake confirmation
const pendingHandshakesBySessionId = new Map();
// Tracks per-request proxy auth retry counts to prevent infinite 407 loops
const authAttemptsByRequestId = new Map();

let globalFailClosedForUnmapped = true;
let nativePort = null;
// Strictly scoped ephemeral loopback port (> 1024) for Phase 4B.2 local no-proxy storage probes only (0 = disabled)
let authorizedLoopbackProbePort = 0;

function isAuthorizedLocalLoopbackProbeUrl(rawUrl) {
  if (!authorizedLoopbackProbePort || authorizedLoopbackProbePort <= 1024) {
    return false;
  }
  if (!rawUrl || typeof rawUrl !== "string") {
    return false;
  }
  try {
    const parsed = new URL(rawUrl);
    return (
      parsed.protocol === "http:" &&
      parsed.hostname === "127.0.0.1" &&
      Number(parsed.port) === authorizedLoopbackProbePort &&
      parsed.pathname.startsWith("/poc_probe/")
    );
  } catch (_ignored) {
    return false;
  }
}

function normalizeCookieStoreId(raw) {
  return typeof raw === "string" ? raw.trim() : "";
}

function isGenericCookieStoreId(cookieStoreId) {
  const normalized = normalizeCookieStoreId(cookieStoreId);
  return !normalized || GENERIC_COOKIE_STORE_IDS.has(normalized);
}

/**
 * Deterministically rebuilds unique cookieStoreId ownership from the authoritative
 * `observedCookieStoreIdBySessionId` map.
 * - Order-independent: never lets a later session overwrite an earlier session.
 * - Generic IDs ("", "firefox-default", "firefox-private") are always excluded.
 * - Duplicate non-generic IDs claimed by 2+ distinct sessions are rejected for ALL
 *   colliding sessions, recorded in `collidedCookieStoreIds`, and reported via a
 *   sanitized `cookie_store_collision` diagnostic event (zero credentials or URLs).
 */
function rebuildUniqueCookieStoreOwnership(triggerSource) {
  sessionIdByUniqueCookieStoreId.clear();
  collidedCookieStoreIds.clear();

  const ownersByStoreId = new Map();
  for (const [sessionId, rawStoreId] of observedCookieStoreIdBySessionId.entries()) {
    const storeId = normalizeCookieStoreId(rawStoreId);
    if (isGenericCookieStoreId(storeId)) {
      continue;
    }
    let owners = ownersByStoreId.get(storeId);
    if (!owners) {
      owners = new Set();
      ownersByStoreId.set(storeId, owners);
    }
    owners.add(sessionId);
  }

  for (const [storeId, owners] of ownersByStoreId.entries()) {
    if (owners.size === 1) {
      const onlySessionId = owners.values().next().value;
      sessionIdByUniqueCookieStoreId.set(storeId, onlySessionId);
    } else if (owners.size > 1) {
      collidedCookieStoreIds.add(storeId);
      const sortedSessions = Array.from(owners).sort();
      sendTelemetry({
        type: "cookie_store_collision",
        sessionId: null,
        tabId: -1,
        cookieStoreId: storeId,
        matchedBy: "ambiguous_cookieStoreId",
        detail: `Duplicate cookieStoreId '${storeId}' claimed by [${sortedSessions.join(", ")}] during ${triggerSource}; mapping rejected for all colliding sessions (tabId routing preserved; unmapped fallback fail-closed)`
      });
    }
  }
}

function clearAllRouterOwnershipState() {
  routesBySessionId.clear();
  observedCookieStoreIdBySessionId.clear();
  sessionIdByUniqueCookieStoreId.clear();
  collidedCookieStoreIds.clear();
  sessionIdByTabId.clear();
  pendingHandshakesBySessionId.clear();
  authAttemptsByRequestId.clear();
  authorizedLoopbackProbePort = 0;
}

function sanitizeUrlForTelemetry(rawUrl) {
  if (!rawUrl || typeof rawUrl !== "string") {
    return "";
  }
  try {
    const parsed = new URL(rawUrl);
    if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
      return `${parsed.protocol}//[internal]`;
    }
    const portSuffix = parsed.port ? `:${parsed.port}` : "";
    const hasQuery = Boolean(parsed.search && parsed.search.length > 0);
    const hasHash = Boolean(parsed.hash && parsed.hash.length > 0);
    const suffix = hasQuery || hasHash ? "?[REDACTED]" : "";
    return `${parsed.protocol}//${parsed.hostname}${portSuffix}${parsed.pathname}${suffix}`;
  } catch (_ignored) {
    // Strip query/fragment manually if URL parsing fails
    return rawUrl.split(/[?#]/)[0];
  }
}

function sanitizeProxySummary(route) {
  if (!route || !route.enabled) {
    return "NONE";
  }
  const authTag = route.username ? " [auth]" : "";
  const dnsTag =
    route.protocol === "SOCKS5" && route.remoteDns ? " [remoteDNS]" : "";
  return `${route.protocol}://${route.host}:${route.port}${authTag}${dnsTag}`;
}

function classifyRequestOrigin(details) {
  const tabId = typeof details.tabId === "number" ? details.tabId : -1;
  if (tabId < 0) {
    return "background_or_service_worker";
  }
  if (details.type === "main_frame") {
    return "main_frame";
  }
  return `subresource(${details.type || "other"})`;
}

function connectNativePort() {
  try {
    nativePort = browser.runtime.connectNative(NATIVE_APP_ID);
    nativePort.onMessage.addListener(handleNativeCommand);
    nativePort.onDisconnect.addListener(() => {
      nativePort = null;
      // Remove all stale session/tab/cookieStoreId ownership on router disconnect
      clearAllRouterOwnershipState();
    });

    let handshakeUrl = "";
    try {
      handshakeUrl = browser.runtime.getURL("handshake.html");
    } catch (_ignored) {
      handshakeUrl = "";
    }

    sendTelemetry({
      type: "port_ready",
      handshakeUrl: handshakeUrl,
      detail: handshakeUrl
        ? "Native messaging port connected; handshake page URL ready"
        : "Native messaging port connected; handshakeUrl unavailable"
    });
  } catch (_err) {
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
    // Never throw inside network hooks
  }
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
      detail:
        "browser.privacy.network.webRTCIPHandlingPolicy is not exposed in this GeckoView runtime"
    });
    return;
  }

  browser.privacy.network.webRTCIPHandlingPolicy
    .set({ value: "proxy_only" })
    .then(() => browser.privacy.network.webRTCIPHandlingPolicy.get({}))
    .then((result) => {
      const value = result && result.value ? result.value : "unknown";
      const control =
        result && result.levelOfControl ? result.levelOfControl : "unknown";
      sendTelemetry({
        type: "webrtc_policy_status",
        status: value === "proxy_only" ? "APPLIED" : "NOT_EFFECTIVE",
        detail: `webRTCIPHandlingPolicy=${value} (levelOfControl=${control})`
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

function removeTabBindingsForSession(sessionId) {
  for (const [tabId, mappedSession] of sessionIdByTabId.entries()) {
    if (mappedSession === sessionId) {
      sessionIdByTabId.delete(tabId);
    }
  }
}

function handleNativeCommand(message) {
  if (!message || typeof message !== "object") {
    return;
  }

  switch (message.command) {
    case "register_handshake": {
      if (message.sessionId && message.nonce) {
        const sessionId = String(message.sessionId);
        pendingHandshakesBySessionId.set(sessionId, {
          nonce: String(message.nonce),
          contextId: String(message.contextId || "")
        });
        removeTabBindingsForSession(sessionId);
        // Clear any stale cookieStoreId claim while a new handshake is pending
        observedCookieStoreIdBySessionId.delete(sessionId);
        rebuildUniqueCookieStoreOwnership("register_handshake");
        sendTelemetry({
          type: "handshake_registered",
          sessionId,
          detail: `Awaiting deterministic handshake for ${sessionId}`
        });
      }
      break;
    }

    case "sync_routes": {
      routesBySessionId.clear();
      observedCookieStoreIdBySessionId.clear();
      if (typeof message.globalFailClosedForUnmapped === "boolean") {
        globalFailClosedForUnmapped = message.globalFailClosedForUnmapped;
      }
      const routes = Array.isArray(message.routes) ? message.routes : [];
      for (const route of routes) {
        if (!route || !route.sessionId) continue;
        const sessionId = String(route.sessionId);
        routesBySessionId.set(sessionId, route);
        // Only record observedCookieStoreId for open/active sessions when non-generic
        const isSessionActive = route.isOpen !== false;
        const normalizedStoreId = normalizeCookieStoreId(
          route.observedCookieStoreId
        );
        if (isSessionActive && !isGenericCookieStoreId(normalizedStoreId)) {
          observedCookieStoreIdBySessionId.set(sessionId, normalizedStoreId);
        }
      }
      rebuildUniqueCookieStoreOwnership("sync_routes");
      sendTelemetry({
        type: "routes_synced",
        detail: `Synced ${routesBySessionId.size} route(s); boundTabs=${sessionIdByTabId.size}; uniqueCookieStores=${sessionIdByUniqueCookieStoreId.size}; collisions=${collidedCookieStoreIds.size}`
      });
      break;
    }

    case "unbind_session": {
      if (message.sessionId) {
        const sessionId = String(message.sessionId);
        routesBySessionId.delete(sessionId);
        pendingHandshakesBySessionId.delete(sessionId);
        removeTabBindingsForSession(sessionId);
        observedCookieStoreIdBySessionId.delete(sessionId);
        rebuildUniqueCookieStoreOwnership("unbind_session");
        sendTelemetry({
          type: "session_unbound",
          sessionId,
          detail: `Cleared route, tab, and cookieStoreId bindings for ${sessionId}`
        });
      }
      break;
    }

    case "apply_webrtc_policy": {
      applyWebRtcPrivacyPolicy();
      break;
    }

    case "set_local_loopback_probe_port": {
      const requestedPort = Number(message.port);
      if (Number.isInteger(requestedPort) && requestedPort > 1024 && requestedPort <= 65535) {
        authorizedLoopbackProbePort = requestedPort;
        sendTelemetry({
          type: "loopback_probe_port_configured",
          detail: `Authorized strictly scoped 127.0.0.1:${authorizedLoopbackProbePort}/poc_probe/ for bound-session local storage verification`
        });
      } else {
        authorizedLoopbackProbePort = 0;
        sendTelemetry({
          type: "loopback_probe_port_cleared",
          detail: "Cleared local loopback probe port authorization"
        });
      }
      break;
    }

    case "disconnect_port_for_test": {
      const reconnectAfterMs = Number(message.reconnectAfterMs || 0);
      const portToClose = nativePort;
      nativePort = null;
      clearAllRouterOwnershipState();
      if (portToClose && typeof portToClose.disconnect === "function") {
        try {
          portToClose.disconnect();
        } catch (_ignored) {
          // Ignore disconnect errors in test harness
        }
      }
      if (
        Number.isFinite(reconnectAfterMs) &&
        reconnectAfterMs > 0 &&
        typeof setTimeout === "function"
      ) {
        setTimeout(() => {
          if (!nativePort) {
            connectNativePort();
          }
        }, Math.min(reconnectAfterMs, 10000));
      }
      break;
    }

    default:
      break;
  }
}

/**
 * Resolves a network request to a registered session without ever guessing.
 * Explicitly distinguishes four resolution kinds:
 *  1) "trusted_tab": Exact trusted tabId match (tabId >= 0) — works even when cookieStoreId collides.
 *  2) "unique_cookie_store": Exact provably unique non-generic cookieStoreId match.
 *  3) "ambiguous_cookie_store": No trusted tabId AND cookieStoreId is collided — MUST fail closed
 *     unconditionally, even if globalFailClosedForUnmapped is false.
 *  4) "unmapped": All other unmapped requests — governed by globalFailClosedForUnmapped.
 */
function resolveSessionForRequest(details) {
  const tabId = typeof details.tabId === "number" ? details.tabId : -1;
  const cookieStoreId = normalizeCookieStoreId(details.cookieStoreId);
  const requestKind = classifyRequestOrigin(details);

  if (tabId >= 0 && sessionIdByTabId.has(tabId)) {
    const sessionId = sessionIdByTabId.get(tabId);
    return {
      resolutionKind: "trusted_tab",
      isAmbiguousCookieStore: false,
      sessionId,
      route: routesBySessionId.get(sessionId) || null,
      matchedBy: "tabId",
      tabId,
      cookieStoreId,
      requestKind
    };
  }

  if (
    !isGenericCookieStoreId(cookieStoreId) &&
    !collidedCookieStoreIds.has(cookieStoreId) &&
    sessionIdByUniqueCookieStoreId.has(cookieStoreId)
  ) {
    const sessionId = sessionIdByUniqueCookieStoreId.get(cookieStoreId);
    return {
      resolutionKind: "unique_cookie_store",
      isAmbiguousCookieStore: false,
      sessionId,
      route: routesBySessionId.get(sessionId) || null,
      matchedBy: "cookieStoreId",
      tabId,
      cookieStoreId,
      requestKind
    };
  }

  if (collidedCookieStoreIds.has(cookieStoreId)) {
    return {
      resolutionKind: "ambiguous_cookie_store",
      isAmbiguousCookieStore: true,
      sessionId: null,
      route: null,
      matchedBy:
        tabId < 0
          ? "unmapped_background_ambiguous_cookie_store"
          : "unmapped_ambiguous_cookie_store",
      tabId,
      cookieStoreId,
      requestKind
    };
  }

  return {
    resolutionKind: "unmapped",
    isAmbiguousCookieStore: false,
    sessionId: null,
    route: null,
    matchedBy: tabId < 0 ? "unmapped_background" : "unmapped_tab",
    tabId,
    cookieStoreId,
    requestKind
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
    // Firefox/GeckoView ProxyInfo supports RFC 1929 username/password auth and proxyDNS on SOCKS5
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

// Deterministic privileged handshake handler from moz-extension://<uuid>/handshake.html
browser.runtime.onMessage.addListener((message, sender) => {
  if (!message || message.type !== "poc_session_handshake") {
    return undefined;
  }

  const sessionId = String(message.sessionId || "");
  const nonce = String(message.nonce || "");
  const trustedTabId =
    sender && sender.tab && typeof sender.tab.id === "number"
      ? sender.tab.id
      : -1;
  const trustedCookieStoreId = normalizeCookieStoreId(
    sender && sender.tab ? sender.tab.cookieStoreId : ""
  );

  const pending = pendingHandshakesBySessionId.get(sessionId);
  if (!pending || pending.nonce !== nonce) {
    sendTelemetry({
      type: "session_handshake_rejected",
      sessionId: sessionId || null,
      tabId: trustedTabId,
      cookieStoreId: trustedCookieStoreId,
      detail: "Rejected handshake: unknown or mismatched single-use nonce"
    });
    return Promise.resolve({ ok: false, reason: "nonce_mismatch" });
  }

  if (trustedTabId < 0) {
    sendTelemetry({
      type: "session_handshake_rejected",
      sessionId,
      tabId: trustedTabId,
      cookieStoreId: trustedCookieStoreId,
      detail: "Rejected handshake: Gecko did not provide a valid sender.tab.id"
    });
    return Promise.resolve({ ok: false, reason: "missing_sender_tab_id" });
  }

  // Prevent Session A and Session B from ever sharing or overwriting each other's tabId
  const existingOwner = sessionIdByTabId.get(trustedTabId);
  if (existingOwner && existingOwner !== sessionId) {
    sendTelemetry({
      type: "session_handshake_conflict",
      sessionId,
      tabId: trustedTabId,
      cookieStoreId: trustedCookieStoreId,
      detail: `Rejected handshake: tabId=${trustedTabId} is already bound to ${existingOwner}`
    });
    return Promise.resolve({ ok: false, reason: "tab_id_conflict" });
  }

  // Commit exclusive tab binding and consume single-use nonce
  removeTabBindingsForSession(sessionId);
  sessionIdByTabId.set(trustedTabId, sessionId);
  pendingHandshakesBySessionId.delete(sessionId);

  // Update authoritative observed cookieStoreId and deterministically rebuild uniqueness
  if (!isGenericCookieStoreId(trustedCookieStoreId)) {
    observedCookieStoreIdBySessionId.set(sessionId, trustedCookieStoreId);
  } else {
    observedCookieStoreIdBySessionId.delete(sessionId);
  }
  rebuildUniqueCookieStoreOwnership("handshake");

  sendTelemetry({
    type: "session_handshake_confirmed",
    sessionId,
    nonce,
    tabId: trustedTabId,
    cookieStoreId: trustedCookieStoreId,
    detail: `Confirmed exclusive binding: ${sessionId} -> tabId=${trustedTabId} (cookieStoreId=${trustedCookieStoreId || "empty"})`
  });

  return Promise.resolve({
    ok: true,
    tabId: trustedTabId,
    cookieStoreId: trustedCookieStoreId
  });
});

// Layer 1 Fail-Closed Guard: cancel ambiguous-store and unmapped/disabled/invalid HTTP(S) requests before socket creation
browser.webRequest.onBeforeRequest.addListener(
  (details) => {
    if (
      !details.url ||
      (!details.url.startsWith("http://") && !details.url.startsWith("https://"))
    ) {
      return {};
    }

    const resolved = resolveSessionForRequest(details);

    // Mandatory fail-closed for collided/ambiguous cookieStoreId regardless of globalFailClosedForUnmapped
    if (resolved.resolutionKind === "ambiguous_cookie_store") {
      const isBackground = resolved.tabId < 0;
      sendTelemetry({
        type: isBackground
          ? "background_ambiguous_cookie_store_blocked"
          : "ambiguous_cookie_store_blocked",
        sessionId: null,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        proxySummary: "BLOCKED_AMBIGUOUS_COOKIE_STORE",
        detail: isBackground
          ? `Mandatory fail-closed: blocked background/Service Worker request with ambiguous collided cookieStoreId (${resolved.requestKind})`
          : `Mandatory fail-closed: blocked request with ambiguous collided cookieStoreId (${resolved.requestKind})`
      });
      return { cancel: true };
    }

    const safeUrl = sanitizeUrlForTelemetry(details.url);

    // Strictly scoped Phase 4B.2 local loopback storage probe: ONLY for bound trusted_tab sessions
    // targeting http://127.0.0.1:<authorizedLoopbackProbePort>/poc_probe/... (never external hosts or ambiguous/unmapped requests)
    if (
      resolved.resolutionKind === "trusted_tab" &&
      isAuthorizedLocalLoopbackProbeUrl(details.url)
    ) {
      sendTelemetry({
        type: "local_loopback_probe_allowed",
        sessionId: resolved.sessionId,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: safeUrl,
        proxySummary: "LOCAL_LOOPBACK_PROBE",
        detail: `Allowed strictly scoped local 127.0.0.1 storage probe for bound ${resolved.sessionId}`
      });
      return {};
    }

    if (!resolved.route) {
      if (globalFailClosedForUnmapped) {
        const isBackground = resolved.tabId < 0;
        sendTelemetry({
          type: isBackground
            ? "background_request_blocked_fail_closed"
            : "request_blocked_fail_closed",
          sessionId: resolved.sessionId,
          tabId: resolved.tabId,
          cookieStoreId: resolved.cookieStoreId,
          matchedBy: resolved.matchedBy,
          url: safeUrl,
          proxySummary: "BLOCKED",
          detail: isBackground
            ? `Fail-closed: blocked unmapped background/Service Worker request (${resolved.requestKind})`
            : `Fail-closed: blocked unmapped tab request (${resolved.requestKind})`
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
          url: safeUrl,
          proxySummary: "BLOCKED",
          detail: `Fail-closed: ${resolved.sessionId} has no active proxy (${resolved.requestKind})`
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
        url: safeUrl,
        proxySummary: "INVALID_CONFIG",
        detail: `Fail-closed: invalid proxy configuration on ${resolved.sessionId}`
      });
      return { cancel: true };
    }

    return {};
  },
  { urls: ["<all_urls>"] },
  ["blocking"]
);

// Layer 2 Per-Session Proxy Router: assigns distinct ProxyInfo per session with mandatory fail-closed on ambiguous stores
browser.proxy.onRequest.addListener(
  (details) => {
    const resolved = resolveSessionForRequest(details);

    // Mandatory fail-closed blackhole for collided/ambiguous cookieStoreId regardless of globalFailClosedForUnmapped
    if (resolved.resolutionKind === "ambiguous_cookie_store") {
      sendTelemetry({
        type: "proxy_ambiguous_cookie_store_blackhole",
        sessionId: null,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        proxySummary: "FAIL_CLOSED_BLACKHOLE_AMBIGUOUS_STORE",
        detail: `Mandatory fail-closed: routed ${resolved.requestKind} with ambiguous collided cookieStoreId to blackhole (independent of globalFailClosedForUnmapped)`
      });
      return FAIL_CLOSED_BLACKHOLE;
    }

    const safeUrl = sanitizeUrlForTelemetry(details.url);

    // Strictly scoped Phase 4B.2 local loopback storage probe: ONLY for bound trusted_tab sessions
    if (
      resolved.resolutionKind === "trusted_tab" &&
      isAuthorizedLocalLoopbackProbeUrl(details.url)
    ) {
      sendTelemetry({
        type: "proxy_local_loopback_probe",
        sessionId: resolved.sessionId,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: safeUrl,
        proxySummary: "LOCAL_LOOPBACK_PROBE",
        detail: `Routed strictly scoped 127.0.0.1 storage probe locally for bound ${resolved.sessionId}`
      });
      return { type: "direct" };
    }

    if (!resolved.route) {
      if (globalFailClosedForUnmapped) {
        sendTelemetry({
          type: "proxy_fail_closed_blackhole",
          sessionId: null,
          tabId: resolved.tabId,
          cookieStoreId: resolved.cookieStoreId,
          matchedBy: resolved.matchedBy,
          url: safeUrl,
          proxySummary: "FAIL_CLOSED_BLACKHOLE",
          detail: `Unmapped ${resolved.requestKind} routed to fail-closed blackhole (no direct fallback)`
        });
        return FAIL_CLOSED_BLACKHOLE;
      }
      sendTelemetry({
        type: "proxy_direct",
        sessionId: null,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: safeUrl,
        proxySummary: "DIRECT",
        detail: `Unmapped ${resolved.requestKind} allowed direct (fail-closed disabled)`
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
        url: safeUrl,
        proxySummary: "DIRECT",
        detail: `Session explicitly configured Direct (${resolved.requestKind})`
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
      url: safeUrl,
      proxySummary: sanitizeProxySummary(resolved.route),
      detail: `Routed ${resolved.requestKind} via ${sanitizeProxySummary(resolved.route)}`
    });

    // Return single ProxyInfo with NO direct fallback
    return proxyInfo;
  },
  { urls: ["<all_urls>"] }
);

// Layer 3 HTTP/HTTPS Proxy Authentication (407) with strict host/port & isProxy verification
browser.webRequest.onAuthRequired.addListener(
  (details) => {
    if (!details.isProxy) {
      // Never supply proxy credentials to origin server HTTP 401 challenges
      return {};
    }

    const safeUrl = sanitizeUrlForTelemetry(details.url);
    const resolved = resolveSessionForRequest(details);
    const route = resolved.route;
    if (!route || !route.enabled || !route.username) {
      sendTelemetry({
        type: "proxy_auth_missing",
        sessionId: resolved.sessionId,
        tabId: resolved.tabId,
        cookieStoreId: resolved.cookieStoreId,
        matchedBy: resolved.matchedBy,
        url: safeUrl,
        proxySummary: sanitizeProxySummary(route),
        detail: "Proxy requested 407 auth but no credentials configured; canceled (fail-closed)"
      });
      return { cancel: true };
    }

    const challengerHost =
      details.challenger && details.challenger.host ? details.challenger.host : "";
    const challengerPort =
      details.challenger && details.challenger.port
        ? Number(details.challenger.port)
        : -1;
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
        url: safeUrl,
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
        url: safeUrl,
        proxySummary: sanitizeProxySummary(route),
        detail: `Proxy rejected credentials after ${MAX_AUTH_ATTEMPTS_PER_REQUEST} attempts; canceled (fail-closed)`
      });
      return { cancel: true };
    }

    sendTelemetry({
      type: "proxy_auth_supplied",
      sessionId: resolved.sessionId,
      tabId: resolved.tabId,
      cookieStoreId: resolved.cookieStoreId,
      matchedBy: resolved.matchedBy,
      url: safeUrl,
      proxySummary: sanitizeProxySummary(route),
      detail: `Supplied HTTP/HTTPS proxy auth for ${route.host}:${route.port} (attempt ${attempts}/${MAX_AUTH_ATTEMPTS_PER_REQUEST})`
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

function cleanupRequestTracking(details) {
  if (details && details.requestId) {
    authAttemptsByRequestId.delete(details.requestId);
  }
}
browser.webRequest.onCompleted.addListener(cleanupRequestTracking, {
  urls: ["<all_urls>"]
});
browser.webRequest.onErrorOccurred.addListener(cleanupRequestTracking, {
  urls: ["<all_urls>"]
});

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
