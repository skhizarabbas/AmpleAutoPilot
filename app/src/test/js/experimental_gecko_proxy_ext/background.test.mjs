import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";

const BACKGROUND_JS_PATH = path.resolve(
  process.cwd(),
  "app/src/main/assets/experimental_gecko_proxy_ext/background.js"
);
const BACKGROUND_JS_SOURCE = fs.readFileSync(BACKGROUND_JS_PATH, "utf8");

/**
 * Minimal deterministic WebExtension harness executing the real `background.js`
 * source directly inside a clean Node.js `vm` context.
 *
 * NOTE: This tests the actual JavaScript router implementation against a mocked
 * `browser.*` WebExtension API surface. It does NOT run native GeckoView (`libxul.so`)
 * or prove physical-device network isolation.
 */
function createBackgroundHarness() {
  const telemetry = [];
  let nativeMessageListener = null;
  let nativeDisconnectListener = null;
  let runtimeMessageListener = null;
  let onBeforeRequestListener = null;
  let proxyOnRequestListener = null;
  let onAuthRequiredListener = null;

  let connectNativeCalls = 0;
  let portDisconnectCalls = 0;
  const pendingTimers = [];

  const nativePort = {
    onMessage: {
      addListener(fn) {
        nativeMessageListener = fn;
      }
    },
    onDisconnect: {
      addListener(fn) {
        nativeDisconnectListener = fn;
      }
    },
    postMessage(msg) {
      telemetry.push(msg);
    },
    disconnect() {
      portDisconnectCalls += 1;
    }
  };

  const browser = {
    runtime: {
      connectNative() {
        connectNativeCalls += 1;
        return nativePort;
      },
      getURL(resourcePath) {
        return `moz-extension://test-ext-uuid/${resourcePath}`;
      },
      onMessage: {
        addListener(fn) {
          runtimeMessageListener = fn;
        }
      }
    },
    privacy: {
      network: {
        webRTCIPHandlingPolicy: {
          async set() {},
          async get() {
            return { value: "proxy_only", levelOfControl: "controlled_by_this_extension" };
          }
        }
      }
    },
    webRequest: {
      onBeforeRequest: {
        addListener(fn) {
          onBeforeRequestListener = fn;
        }
      },
      onAuthRequired: {
        addListener(fn) {
          onAuthRequiredListener = fn;
        }
      },
      onCompleted: { addListener() {} },
      onErrorOccurred: { addListener() {} }
    },
    proxy: {
      onRequest: {
        addListener(fn) {
          proxyOnRequestListener = fn;
        }
      },
      onError: { addListener() {} }
    }
  };

  const context = vm.createContext({
    browser,
    URL,
    Date,
    console,
    Map,
    Set,
    Array,
    Object,
    String,
    Number,
    Boolean,
    Promise,
    setTimeout(fn, delayMs) {
      pendingTimers.push({ fn, delayMs });
      return pendingTimers.length;
    }
  });
  vm.runInContext(BACKGROUND_JS_SOURCE, context, { filename: BACKGROUND_JS_PATH });

  return {
    telemetry,
    getConnectNativeCalls() {
      return connectNativeCalls;
    },
    getPortDisconnectCalls() {
      return portDisconnectCalls;
    },
    runPendingTimers() {
      const copy = pendingTimers.splice(0, pendingTimers.length);
      for (const timer of copy) {
        timer.fn();
      }
    },
    clearTelemetry() {
      telemetry.length = 0;
    },
    sendNativeCommand(cmd) {
      assert.ok(nativeMessageListener, "native message listener must be registered");
      nativeMessageListener(cmd);
    },
    disconnectNativePort() {
      assert.ok(nativeDisconnectListener, "native disconnect listener must be registered");
      nativeDisconnectListener();
    },
    async sendHandshake({ sessionId, nonce, tabId, cookieStoreId }) {
      assert.ok(runtimeMessageListener, "runtime.onMessage listener must be registered");
      return runtimeMessageListener(
        { type: "poc_session_handshake", sessionId, nonce },
        { tab: { id: tabId, cookieStoreId } }
      );
    },
    onBeforeRequest(details) {
      assert.ok(onBeforeRequestListener, "webRequest.onBeforeRequest listener must be registered");
      return structuredClone(onBeforeRequestListener(details));
    },
    proxyOnRequest(details) {
      assert.ok(proxyOnRequestListener, "proxy.onRequest listener must be registered");
      return structuredClone(proxyOnRequestListener(details));
    },
    onAuthRequired(details) {
      assert.ok(onAuthRequiredListener, "webRequest.onAuthRequired listener must be registered");
      return structuredClone(onAuthRequiredListener(details));
    }
  };
}

function makeRoute(sessionId, overrides = {}) {
  const isA = sessionId === "session_a";
  return {
    sessionId,
    contextId: isA ? "ample_poc_session_a" : "ample_poc_session_b",
    isOpen: true,
    observedCookieStoreId: "",
    enabled: true,
    failClosed: true,
    protocol: isA ? "HTTP" : "SOCKS5",
    host: isA ? "10.0.0.11" : "10.0.0.22",
    port: isA ? 8080 : 1080,
    remoteDns: true,
    username: isA ? "secretUserA" : "secretUserB",
    password: isA ? "SuperSecretPassA!" : "SuperSecretPassB!",
    ...overrides
  };
}

test("1. Distinct non-generic cookieStoreIds map independently for Session A and Session B", () => {
  const h = createBackgroundHarness();
  h.clearTelemetry();

  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-a" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-b" })
    ]
  });

  // Zero collision events emitted
  assert.equal(h.telemetry.filter((e) => e.type === "cookie_store_collision").length, 0);

  // Unknown tabId falls back cleanly to distinct unique cookieStoreIds
  const beforeA = h.onBeforeRequest({
    url: "https://example.com/a",
    tabId: -1,
    cookieStoreId: "firefox-container-a",
    type: "xmlhttprequest"
  });
  const proxyA = h.proxyOnRequest({
    url: "https://example.com/a",
    tabId: -1,
    cookieStoreId: "firefox-container-a",
    type: "xmlhttprequest"
  });
  assert.deepEqual(beforeA, {});
  assert.equal(proxyA.host, "10.0.0.11");
  assert.equal(proxyA.port, 8080);

  const proxyB = h.proxyOnRequest({
    url: "https://example.com/b",
    tabId: -1,
    cookieStoreId: "firefox-container-b",
    type: "xmlhttprequest"
  });
  assert.equal(proxyB.host, "10.0.0.22");
  assert.equal(proxyB.port, 1080);
});

test("2. Duplicate cookieStoreId is rejected for BOTH sessions regardless of iteration order", () => {
  // Check both [A, B] and [B, A] route orderings
  for (const order of [
    ["session_a", "session_b"],
    ["session_b", "session_a"]
  ]) {
    const h = createBackgroundHarness();
    h.clearTelemetry();

    h.sendNativeCommand({
      command: "sync_routes",
      globalFailClosedForUnmapped: true,
      routes: order.map((id) =>
        makeRoute(id, { observedCookieStoreId: "firefox-container-shared" })
      )
    });

    const collisions = h.telemetry.filter((e) => e.type === "cookie_store_collision");
    assert.equal(collisions.length, 1);
    assert.equal(collisions[0].cookieStoreId, "firefox-container-shared");
    assert.equal(collisions[0].sessionId, null);

    // Neither Session A nor Session B receives the collided cookieStoreId
    const before = h.onBeforeRequest({
      url: "https://example.com/leak-check?token=sensitive",
      tabId: 999,
      cookieStoreId: "firefox-container-shared",
      type: "main_frame"
    });
    assert.deepEqual(before, { cancel: true });

    const proxy = h.proxyOnRequest({
      url: "https://example.com/leak-check?token=sensitive",
      tabId: 999,
      cookieStoreId: "firefox-container-shared",
      type: "main_frame"
    });
    assert.deepEqual(proxy, { type: "http", host: "127.0.0.1", port: 1 });
  }
});

test("3. Trusted Session A tabId still routes to Session A despite cookieStoreId collision", async () => {
  const h = createBackgroundHarness();

  // Bind Session A (tabId=10) and Session B (tabId=20) with the SAME non-generic cookieStoreId
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_a", nonce: "nA" });
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_b", nonce: "nB" });

  const resA = await h.sendHandshake({
    sessionId: "session_a",
    nonce: "nA",
    tabId: 10,
    cookieStoreId: "firefox-container-shared"
  });
  const resB = await h.sendHandshake({
    sessionId: "session_b",
    nonce: "nB",
    tabId: 20,
    cookieStoreId: "firefox-container-shared"
  });
  assert.equal(resA.ok, true);
  assert.equal(resB.ok, true);

  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-shared" })
    ]
  });

  // Request with trusted Session A tabId=10 still resolves to Session A's proxy
  const beforeA = h.onBeforeRequest({
    url: "https://api.ipify.org",
    tabId: 10,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });
  const proxyA = h.proxyOnRequest({
    url: "https://api.ipify.org",
    tabId: 10,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });
  assert.deepEqual(beforeA, {});
  assert.equal(proxyA.host, "10.0.0.11");
  assert.equal(proxyA.port, 8080);

  // Request with trusted Session B tabId=20 still resolves to Session B's proxy
  const proxyB = h.proxyOnRequest({
    url: "https://api.ipify.org",
    tabId: 20,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });
  assert.equal(proxyB.host, "10.0.0.22");
  assert.equal(proxyB.port, 1080);
});

test("4. Unknown tabId or background request with collided cookieStoreId is unmapped and fail-closed", () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-shared" })
    ]
  });
  h.clearTelemetry();

  // Unknown tabId
  const beforeTab = h.onBeforeRequest({
    url: "https://example.org/data",
    tabId: 777,
    cookieStoreId: "firefox-container-shared",
    type: "sub_frame"
  });
  assert.deepEqual(beforeTab, { cancel: true });

  // Background / Service Worker request (tabId = -1)
  const beforeBg = h.onBeforeRequest({
    url: "https://example.org/sw.js",
    tabId: -1,
    cookieStoreId: "firefox-container-shared",
    type: "script"
  });
  assert.deepEqual(beforeBg, { cancel: true });

  const bgEvent = h.telemetry.find(
    (e) => e.type === "background_ambiguous_cookie_store_blocked"
  );
  assert.ok(bgEvent);
  assert.equal(bgEvent.sessionId, null);
  assert.equal(bgEvent.matchedBy, "unmapped_background_ambiguous_cookie_store");
});

test("5. Generic cookieStoreIds ('', 'firefox-default', 'firefox-private') are always rejected", () => {
  const h = createBackgroundHarness();
  h.clearTelemetry();

  for (const genericStore of ["", "firefox-default", "firefox-private", "   "]) {
    h.sendNativeCommand({
      command: "sync_routes",
      globalFailClosedForUnmapped: true,
      routes: [
        makeRoute("session_a", { observedCookieStoreId: genericStore }),
        makeRoute("session_b", { observedCookieStoreId: genericStore })
      ]
    });

    // Generic stores should not be treated as unique mappings and must fail closed without tabId
    const before = h.onBeforeRequest({
      url: "https://example.com",
      tabId: 500,
      cookieStoreId: genericStore,
      type: "main_frame"
    });
    assert.deepEqual(before, { cancel: true });
  }

  // Generic stores must not trigger false non-generic collision alerts
  assert.equal(h.telemetry.filter((e) => e.type === "cookie_store_collision").length, 0);
});

test("6. Repeated sync_routes calls never reintroduce or overwrite collided mappings", () => {
  const h = createBackgroundHarness();
  const payload = {
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-dup" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-dup" })
    ]
  };

  for (let i = 0; i < 4; i++) {
    h.sendNativeCommand(payload);
    const before = h.onBeforeRequest({
      url: "https://example.com/repeated",
      tabId: -1,
      cookieStoreId: "firefox-container-dup",
      type: "xmlhttprequest"
    });
    assert.deepEqual(before, { cancel: true });
  }
});

test("7. Closing or unbinding one session lets the remaining session claim its now-unique cookieStoreId", () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-shared" })
    ]
  });

  // Blocked while both sessions claim the same cookieStoreId
  assert.deepEqual(
    h.onBeforeRequest({
      url: "https://example.com",
      tabId: -1,
      cookieStoreId: "firefox-container-shared",
      type: "xmlhttprequest"
    }),
    { cancel: true }
  );

  // Close/unbind Session B -> Session A is now the sole legitimate owner
  h.sendNativeCommand({ command: "unbind_session", sessionId: "session_b" });

  const afterUnbindProxy = h.proxyOnRequest({
    url: "https://example.com",
    tabId: -1,
    cookieStoreId: "firefox-container-shared",
    type: "xmlhttprequest"
  });
  assert.equal(afterUnbindProxy.host, "10.0.0.11");
  assert.equal(afterUnbindProxy.port, 8080);

  // Subsequent sync_routes with Session B closed (isOpen: false) preserves Session A's unique ownership
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared", isOpen: true }),
      makeRoute("session_b", { observedCookieStoreId: "", isOpen: false })
    ]
  });
  const afterResyncProxy = h.proxyOnRequest({
    url: "https://example.com",
    tabId: -1,
    cookieStoreId: "firefox-container-shared",
    type: "xmlhttprequest"
  });
  assert.equal(afterResyncProxy.host, "10.0.0.11");
});

test("8. Changing one session's cookieStoreId via handshake or sync_routes rebuilds ownership and drops stale IDs", async () => {
  const h = createBackgroundHarness();

  // Start with collision on store-1
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_a", nonce: "nA1" });
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_b", nonce: "nB1" });
  await h.sendHandshake({ sessionId: "session_a", nonce: "nA1", tabId: 1, cookieStoreId: "store-1" });
  await h.sendHandshake({ sessionId: "session_b", nonce: "nB1", tabId: 2, cookieStoreId: "store-1" });
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "store-1" }),
      makeRoute("session_b", { observedCookieStoreId: "store-1" })
    ]
  });

  // store-1 is currently ambiguous
  assert.deepEqual(
    h.onBeforeRequest({ url: "https://example.com", tabId: -1, cookieStoreId: "store-1", type: "fetch" }),
    { cancel: true }
  );

  // Session B retries handshake and receives distinct store-2
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_b", nonce: "nB2" });
  const resB2 = await h.sendHandshake({
    sessionId: "session_b",
    nonce: "nB2",
    tabId: 2,
    cookieStoreId: "store-2"
  });
  assert.equal(resB2.ok, true);

  // Now store-1 belongs uniquely to Session A and store-2 belongs uniquely to Session B
  assert.equal(
    h.proxyOnRequest({ url: "https://example.com", tabId: -1, cookieStoreId: "store-1", type: "fetch" }).host,
    "10.0.0.11"
  );
  assert.equal(
    h.proxyOnRequest({ url: "https://example.com", tabId: -1, cookieStoreId: "store-2", type: "fetch" }).host,
    "10.0.0.22"
  );

  // Session A changes from store-1 to store-3 -> old store-1 must be stale and blocked fail-closed
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_a", nonce: "nA2" });
  await h.sendHandshake({ sessionId: "session_a", nonce: "nA2", tabId: 1, cookieStoreId: "store-3" });
  assert.deepEqual(
    h.onBeforeRequest({ url: "https://example.com", tabId: -1, cookieStoreId: "store-1", type: "fetch" }),
    { cancel: true }
  );
  assert.equal(
    h.proxyOnRequest({ url: "https://example.com", tabId: -1, cookieStoreId: "store-3", type: "fetch" }).host,
    "10.0.0.11"
  );
});

test("9. Unbind and native router disconnect remove all stale tab and cookieStoreId ownership", async () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_a", nonce: "nA" });
  await h.sendHandshake({ sessionId: "session_a", nonce: "nA", tabId: 15, cookieStoreId: "store-a" });
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [makeRoute("session_a", { observedCookieStoreId: "store-a" })]
  });

  // Sanity check: both tabId=15 and store-a route before disconnect
  assert.equal(
    h.proxyOnRequest({ url: "https://example.com", tabId: 15, cookieStoreId: "store-a", type: "main_frame" }).host,
    "10.0.0.11"
  );

  // Router disconnects -> all routes, tab bindings, and cookieStoreId mappings must clear immediately
  h.disconnectNativePort();

  assert.deepEqual(
    h.onBeforeRequest({ url: "https://example.com", tabId: 15, cookieStoreId: "store-a", type: "main_frame" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.onBeforeRequest({ url: "https://example.com", tabId: -1, cookieStoreId: "store-a", type: "fetch" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.proxyOnRequest({ url: "https://example.com", tabId: 15, cookieStoreId: "store-a", type: "main_frame" }),
    { type: "http", host: "127.0.0.1", port: 1 }
  );
});

test("10. Collision telemetry contains no credentials, usernames, URLs, or query strings", () => {
  const h = createBackgroundHarness();
  h.clearTelemetry();

  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", {
        observedCookieStoreId: "firefox-container-shared",
        username: "aliceSecretUser",
        password: "AliceSuperPassword!99"
      }),
      makeRoute("session_b", {
        observedCookieStoreId: "firefox-container-shared",
        username: "bobSecretUser",
        password: "BobSuperPassword!88"
      })
    ]
  });

  const collisionEvents = h.telemetry.filter((e) => e.type === "cookie_store_collision");
  assert.equal(collisionEvents.length, 1);

  const serialized = JSON.stringify(collisionEvents[0]);
  assert.equal(collisionEvents[0].url, undefined);
  assert.ok(!serialized.includes("aliceSecretUser"));
  assert.ok(!serialized.includes("AliceSuperPassword!99"));
  assert.ok(!serialized.includes("bobSecretUser"));
  assert.ok(!serialized.includes("BobSuperPassword!88"));
  assert.ok(!serialized.includes("http://"));
  assert.ok(!serialized.includes("https://"));
  assert.ok(!serialized.includes("?"));
});

test("11. [4B.1.3] Collision + globalFailClosedForUnmapped=false + unknown tabId still cancels and blackholes", () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: false,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-shared" })
    ]
  });
  h.clearTelemetry();

  const before = h.onBeforeRequest({
    url: "https://target.example/private?token=leak123",
    tabId: 888,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });
  const proxy = h.proxyOnRequest({
    url: "https://target.example/private?token=leak123",
    tabId: 888,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });

  assert.deepEqual(before, { cancel: true });
  assert.deepEqual(proxy, { type: "http", host: "127.0.0.1", port: 1 });
  assert.notEqual(proxy.type, "direct");
});

test("12. [4B.1.3] Collision + globalFailClosedForUnmapped=false + background tabId=-1 still cancels and blackholes", () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: false,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-shared" })
    ]
  });
  h.clearTelemetry();

  const before = h.onBeforeRequest({
    url: "https://sw.example/worker.js?auth=secret",
    tabId: -1,
    cookieStoreId: "firefox-container-shared",
    type: "script"
  });
  const proxy = h.proxyOnRequest({
    url: "https://sw.example/worker.js?auth=secret",
    tabId: -1,
    cookieStoreId: "firefox-container-shared",
    type: "script"
  });

  assert.deepEqual(before, { cancel: true });
  assert.deepEqual(proxy, { type: "http", host: "127.0.0.1", port: 1 });
  assert.notEqual(proxy.type, "direct");
});

test("13. [4B.1.3] Collision + globalFailClosedForUnmapped=false + trusted Session A tabId routes via Proxy A", async () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_a", nonce: "nA" });
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_b", nonce: "nB" });
  await h.sendHandshake({
    sessionId: "session_a",
    nonce: "nA",
    tabId: 101,
    cookieStoreId: "firefox-container-shared"
  });
  await h.sendHandshake({
    sessionId: "session_b",
    nonce: "nB",
    tabId: 202,
    cookieStoreId: "firefox-container-shared"
  });
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: false,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-shared" })
    ]
  });

  assert.deepEqual(
    h.onBeforeRequest({
      url: "https://api.ipify.org",
      tabId: 101,
      cookieStoreId: "firefox-container-shared",
      type: "main_frame"
    }),
    {}
  );
  const proxyA = h.proxyOnRequest({
    url: "https://api.ipify.org",
    tabId: 101,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });
  assert.equal(proxyA.type, "http");
  assert.equal(proxyA.host, "10.0.0.11");
  assert.equal(proxyA.port, 8080);
});

test("14. [4B.1.3] Collision + globalFailClosedForUnmapped=false + trusted Session B tabId routes via Proxy B", async () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_a", nonce: "nA" });
  h.sendNativeCommand({ command: "register_handshake", sessionId: "session_b", nonce: "nB" });
  await h.sendHandshake({
    sessionId: "session_a",
    nonce: "nA",
    tabId: 101,
    cookieStoreId: "firefox-container-shared"
  });
  await h.sendHandshake({
    sessionId: "session_b",
    nonce: "nB",
    tabId: 202,
    cookieStoreId: "firefox-container-shared"
  });
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: false,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-shared" })
    ]
  });

  assert.deepEqual(
    h.onBeforeRequest({
      url: "https://api.ipify.org",
      tabId: 202,
      cookieStoreId: "firefox-container-shared",
      type: "main_frame"
    }),
    {}
  );
  const proxyB = h.proxyOnRequest({
    url: "https://api.ipify.org",
    tabId: 202,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });
  assert.equal(proxyB.type, "socks");
  assert.equal(proxyB.host, "10.0.0.22");
  assert.equal(proxyB.port, 1080);
});

test("15. [4B.1.3] Non-collided unique cookieStoreId continues to route correctly with globalFailClosedForUnmapped=false", () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: false,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-unique-a" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-unique-b" })
    ]
  });

  assert.deepEqual(
    h.onBeforeRequest({
      url: "https://example.com/a",
      tabId: -1,
      cookieStoreId: "firefox-container-unique-a",
      type: "xmlhttprequest"
    }),
    {}
  );
  assert.equal(
    h.proxyOnRequest({
      url: "https://example.com/a",
      tabId: -1,
      cookieStoreId: "firefox-container-unique-a",
      type: "xmlhttprequest"
    }).host,
    "10.0.0.11"
  );
  assert.equal(
    h.proxyOnRequest({
      url: "https://example.com/b",
      tabId: -1,
      cookieStoreId: "firefox-container-unique-b",
      type: "xmlhttprequest"
    }).host,
    "10.0.0.22"
  );
});

test("16. [4B.1.3] Unrelated unmapped request preserves existing DIRECT behavior when globalFailClosedForUnmapped=false", () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: false,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-shared" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-shared" })
    ]
  });
  h.clearTelemetry();

  // Unrelated unknown tabId with generic firefox-default (not a collided store)
  const before = h.onBeforeRequest({
    url: "https://unrelated.example/ping",
    tabId: 555,
    cookieStoreId: "firefox-default",
    type: "main_frame"
  });
  const proxy = h.proxyOnRequest({
    url: "https://unrelated.example/ping",
    tabId: 555,
    cookieStoreId: "firefox-default",
    type: "main_frame"
  });

  assert.deepEqual(before, {});
  assert.deepEqual(proxy, { type: "direct" });

  // Unrelated non-collided unknown cookieStoreId also follows globalFailClosedForUnmapped=false
  const proxyOther = h.proxyOnRequest({
    url: "https://unrelated.example/ping2",
    tabId: 556,
    cookieStoreId: "firefox-container-other-unmapped",
    type: "main_frame"
  });
  assert.deepEqual(proxyOther, { type: "direct" });
});

test("17. [4B.1.3] Repeated sync_routes with globalFailClosedForUnmapped=false never restores DIRECT for ambiguous stores", () => {
  const h = createBackgroundHarness();
  const payload = {
    command: "sync_routes",
    globalFailClosedForUnmapped: false,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-dup" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-dup" })
    ]
  };

  for (let i = 0; i < 4; i++) {
    h.sendNativeCommand(payload);
    assert.deepEqual(
      h.onBeforeRequest({
        url: "https://example.com/repeated",
        tabId: 999,
        cookieStoreId: "firefox-container-dup",
        type: "main_frame"
      }),
      { cancel: true }
    );
    assert.deepEqual(
      h.proxyOnRequest({
        url: "https://example.com/repeated",
        tabId: -1,
        cookieStoreId: "firefox-container-dup",
        type: "xmlhttprequest"
      }),
      { type: "http", host: "127.0.0.1", port: 1 }
    );
  }
});

test("18. [4B.1.3] Ambiguous-store block telemetry distinguishes collision reason without exposing URLs, credentials, or query strings", () => {
  const h = createBackgroundHarness();
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: false,
    routes: [
      makeRoute("session_a", {
        observedCookieStoreId: "firefox-container-shared",
        username: "secretAlice",
        password: "AlicePassword!777"
      }),
      makeRoute("session_b", {
        observedCookieStoreId: "firefox-container-shared",
        username: "secretBob",
        password: "BobPassword!888"
      })
    ]
  });
  h.clearTelemetry();

  const sensitiveUrl = "https://user:pw@secret-host.example/account?session_token=TOP_SECRET_999#frag";
  h.onBeforeRequest({
    url: sensitiveUrl,
    tabId: 777,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });
  h.onBeforeRequest({
    url: sensitiveUrl,
    tabId: -1,
    cookieStoreId: "firefox-container-shared",
    type: "script"
  });
  h.proxyOnRequest({
    url: sensitiveUrl,
    tabId: 777,
    cookieStoreId: "firefox-container-shared",
    type: "main_frame"
  });

  const tabBlockEvent = h.telemetry.find((e) => e.type === "ambiguous_cookie_store_blocked");
  const bgBlockEvent = h.telemetry.find((e) => e.type === "background_ambiguous_cookie_store_blocked");
  const blackholeEvent = h.telemetry.find((e) => e.type === "proxy_ambiguous_cookie_store_blackhole");

  assert.ok(tabBlockEvent, "expected ambiguous_cookie_store_blocked telemetry");
  assert.ok(bgBlockEvent, "expected background_ambiguous_cookie_store_blocked telemetry");
  assert.ok(blackholeEvent, "expected proxy_ambiguous_cookie_store_blackhole telemetry");

  assert.equal(tabBlockEvent.matchedBy, "unmapped_ambiguous_cookie_store");
  assert.equal(bgBlockEvent.matchedBy, "unmapped_background_ambiguous_cookie_store");
  assert.equal(blackholeEvent.proxySummary, "FAIL_CLOSED_BLACKHOLE_AMBIGUOUS_STORE");

  for (const evt of [tabBlockEvent, bgBlockEvent, blackholeEvent]) {
    assert.equal(evt.url, undefined);
    const serialized = JSON.stringify(evt);
    assert.ok(!serialized.includes("secret-host.example"));
    assert.ok(!serialized.includes("TOP_SECRET_999"));
    assert.ok(!serialized.includes("secretAlice"));
    assert.ok(!serialized.includes("AlicePassword!777"));
    assert.ok(!serialized.includes("secretBob"));
    assert.ok(!serialized.includes("BobPassword!888"));
    assert.ok(!serialized.includes("http://"));
    assert.ok(!serialized.includes("https://"));
    assert.ok(!serialized.includes("?"));
  }
});

test("19. [4B.2] set_local_loopback_probe_port allows ONLY bound trusted_tab requests to 127.0.0.1:<port>/poc_probe/ and never weakens external or ambiguous fail-closed", async () => {
  const h = createBackgroundHarness();

  // Bind Session A (tabId=11) with NO active proxy (fail-closed)
  h.sendNativeCommand({
    command: "register_handshake",
    sessionId: "session_a",
    contextId: "ample_poc_session_a",
    nonce: "n_loop_a"
  });
  await h.sendHandshake({
    sessionId: "session_a",
    nonce: "n_loop_a",
    tabId: 11,
    cookieStoreId: "store-shared"
  });
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { enabled: false, failClosed: true, observedCookieStoreId: "store-shared" }),
      makeRoute("session_b", { enabled: false, failClosed: true, observedCookieStoreId: "store-shared" })
    ]
  });

  // Authorize ephemeral loopback probe port 45123
  h.sendNativeCommand({ command: "set_local_loopback_probe_port", port: 45123 });

  // 1) Bound trusted_tab hitting exact 127.0.0.1:45123/poc_probe/set -> allowed locally
  const probeUrl = "http://127.0.0.1:45123/poc_probe/set?probe=set_a&marker=secret_marker";
  assert.deepEqual(
    h.onBeforeRequest({ url: probeUrl, tabId: 11, cookieStoreId: "store-shared", type: "main_frame" }),
    {}
  );
  assert.deepEqual(
    h.proxyOnRequest({ url: probeUrl, tabId: 11, cookieStoreId: "store-shared", type: "main_frame" }),
    { type: "direct" }
  );
  // Telemetry must redact query string on loopback probe too
  const probeTelemetry = h.telemetry.find((e) => e.type === "local_loopback_probe_allowed");
  assert.ok(probeTelemetry);
  assert.equal(probeTelemetry.url, "http://127.0.0.1:45123/poc_probe/set?[REDACTED]");
  assert.ok(!JSON.stringify(probeTelemetry).includes("secret_marker"));

  // 2) External HTTPS host on the same bound tab WITHOUT proxy -> STILL blocked fail-closed
  assert.deepEqual(
    h.onBeforeRequest({ url: "https://example.com/", tabId: 11, cookieStoreId: "store-shared", type: "main_frame" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.proxyOnRequest({ url: "https://example.com/", tabId: 11, cookieStoreId: "store-shared", type: "main_frame" }),
    { type: "http", host: "127.0.0.1", port: 1 }
  );

  // 3) Wrong loopback port or wrong path -> STILL blocked fail-closed
  assert.deepEqual(
    h.onBeforeRequest({ url: "http://127.0.0.1:45124/poc_probe/read", tabId: 11, cookieStoreId: "store-shared", type: "main_frame" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.onBeforeRequest({ url: "http://127.0.0.1:45123/other/path", tabId: 11, cookieStoreId: "store-shared", type: "main_frame" }),
    { cancel: true }
  );

  // 4) Unmapped tab or ambiguous collided cookieStoreId hitting the exact loopback probe URL -> STILL blocked fail-closed!
  assert.deepEqual(
    h.onBeforeRequest({ url: probeUrl, tabId: 999, cookieStoreId: "store-shared", type: "main_frame" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.proxyOnRequest({ url: probeUrl, tabId: -1, cookieStoreId: "store-shared", type: "xmlhttprequest" }),
    { type: "http", host: "127.0.0.1", port: 1 }
  );

  // 5) Clearing port (port=0) immediately revokes loopback probe exemption
  h.sendNativeCommand({ command: "set_local_loopback_probe_port", port: 0 });
  assert.deepEqual(
    h.onBeforeRequest({ url: probeUrl, tabId: 11, cookieStoreId: "store-shared", type: "main_frame" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.proxyOnRequest({ url: probeUrl, tabId: 11, cookieStoreId: "store-shared", type: "main_frame" }),
    { type: "http", host: "127.0.0.1", port: 1 }
  );
});

test("20. [4B.2] disconnect_port_for_test invokes port.disconnect(), clears all bindings & loopback port fail-closed, and reconnects on timer", async () => {
  const h = createBackgroundHarness();
  assert.equal(h.getConnectNativeCalls(), 1);

  h.sendNativeCommand({
    command: "register_handshake",
    sessionId: "session_a",
    contextId: "ample_poc_session_a",
    nonce: "n_disc_a"
  });
  await h.sendHandshake({
    sessionId: "session_a",
    nonce: "n_disc_a",
    tabId: 11,
    cookieStoreId: "firefox-container-1"
  });
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [makeRoute("session_a", { observedCookieStoreId: "firefox-container-1" })]
  });
  h.sendNativeCommand({ command: "set_local_loopback_probe_port", port: 45123 });

  // Trigger simulated router disconnect with reconnectAfterMs=1500
  h.sendNativeCommand({ command: "disconnect_port_for_test", reconnectAfterMs: 1500 });
  assert.equal(h.getPortDisconnectCalls(), 1);

  // Immediately after disconnect: tab binding AND loopback port are cleared -> both external & loopback fail closed
  assert.deepEqual(
    h.onBeforeRequest({ url: "https://example.com/", tabId: 11, cookieStoreId: "firefox-container-1", type: "main_frame" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.onBeforeRequest({ url: "http://127.0.0.1:45123/poc_probe/read", tabId: 11, cookieStoreId: "firefox-container-1", type: "main_frame" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.proxyOnRequest({ url: "https://example.com/", tabId: 11, cookieStoreId: "firefox-container-1", type: "main_frame" }),
    { type: "http", host: "127.0.0.1", port: 1 }
  );

  // Scheduled timer reconnects native port cleanly
  h.runPendingTimers();
  assert.equal(h.getConnectNativeCalls(), 2);
});

test("21. [4B.2] Unregistered / expired handshake nonce is rejected and cannot bind or overwrite an active session", async () => {
  const h = createBackgroundHarness();

  // Bind Session A cleanly
  h.sendNativeCommand({
    command: "register_handshake",
    sessionId: "session_a",
    contextId: "ample_poc_session_a",
    nonce: "n_valid_a"
  });
  const okA = await h.sendHandshake({
    sessionId: "session_a",
    nonce: "n_valid_a",
    tabId: 11,
    cookieStoreId: "firefox-container-1"
  });
  assert.equal(okA.ok, true);

  // Send unregistered / expired nonce for Session B
  const badRes = await h.sendHandshake({
    sessionId: "session_b",
    nonce: "expired_invalid_nonce_12345",
    tabId: 22,
    cookieStoreId: "firefox-container-2"
  });
  assert.equal(badRes.ok, false);
  assert.equal(badRes.reason, "nonce_mismatch");

  const rejectEvent = h.telemetry.find(
    (e) => e.type === "session_handshake_rejected" && e.sessionId === "session_b"
  );
  assert.ok(rejectEvent, "expected session_handshake_rejected telemetry event");

  // Session B tabId=22 remains unbound (blocked fail-closed), while Session A tabId=11 remains intact
  h.sendNativeCommand({
    command: "sync_routes",
    globalFailClosedForUnmapped: true,
    routes: [
      makeRoute("session_a", { observedCookieStoreId: "firefox-container-1" }),
      makeRoute("session_b", { observedCookieStoreId: "firefox-container-2" })
    ]
  });
  assert.deepEqual(
    h.onBeforeRequest({ url: "https://example.com/", tabId: 22, cookieStoreId: "firefox-default", type: "main_frame" }),
    { cancel: true }
  );
  assert.deepEqual(
    h.onBeforeRequest({ url: "https://example.com/", tabId: 11, cookieStoreId: "firefox-container-1", type: "main_frame" }),
    {}
  );
});


