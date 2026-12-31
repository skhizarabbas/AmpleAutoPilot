# Phase 4B / 4B.1 / 4B.1.2 / 4B.1.3: GeckoView Multi-Profile Proxy Isolation — Proof of Concept Report

**Project:** Ample AutoPilot Mobile (`skhizarabbas/AmpleAutoPilot`)  
**Developer:** Ample Tech  
**Last Updated:** 2026-12-30 (Phase 4B.1.3)  
**Scope:** Strictly isolated experimental Proof of Concept (PoC) evaluating Mozilla GeckoView for simultaneous dual-session independent storage and proxy routing (`Session A → Proxy A`, `Session B → Proxy B`). Production WebView engine (`AndroidWebViewBrowserEngine`), Room database v4, DataStore, WorkManager, `applicationId`, `namespace`, `minSdk = 24`, `targetSdk = 36`, and Phase 1–3.1 features remain completely untouched.

### Revision History at a Glance
- **Phase 4B (Initial PoC):** Introduced isolated `com.example.experimental.geckoview` engine, GeckoView `143.0.20251003115653`, built-in proxy WebExtension, dual-session Lab UI, and initial JVM/Robolectric tests. *(Historical: originally used an `about:blank` content script `session_probe.js`, which was removed in Phase 4B.1.)*
- **Phase 4B.1 (Reliability & Security Fixes):** Removed `session_probe.js` and replaced the `about:blank` probe with the **current privileged local `moz-extension://` handshake** (`handshake.html` + `handshake.js` + single-use nonce + trusted `sender.tab.id` + timeout/retry), tightened fail-closed gating and router-disconnect handling, hardened proxy auth checks, removed substring `cookieStoreId` matching, and added telemetry URL/credential redaction.
- **Phase 4B.1.2 (Cookie-Store Collision Hardening & Report Cleanup):** Fixed duplicate `cookieStoreId` overwrite risk in `background.js` and `ExperimentalProxyRoutingPolicy.kt` via order-independent deterministic ownership rebuilding, added stale-state cleanup across handshake/unbind/disconnect lifecycles, added a zero-dependency Node.js test suite directly executing `background.js`, expanded Kotlin tests, and reconciled this report.
- **Phase 4B.1.3 (Mandatory Ambiguous-Store Fail-Closed — Current):** Closed the remaining bypass where `globalFailClosedForUnmapped === false` could allow collided/ambiguous `cookieStoreId` requests to fall through to `DIRECT` routing; enforced unconditional cancel/blackhole blocking for ambiguous stores independent of `globalFailClosedForUnmapped` in both `background.js` and `ExperimentalProxyRoutingPolicy.kt`, added 8 JS + 1 Kotlin regression tests, and preserved existing `DIRECT` behavior for unrelated unmapped requests when global fail-closed is disabled.

---

## 1. Current Architecture & Implementation Summary (As of Phase 4B.1.3)

The PoC is built completely separate from the production `BrowserEngine`, `WebBrowserEngine`, and `ProxyEngine` code paths:

1. **Separate Experimental Interface (`ExperimentalGeckoProxyEngine`):**
   - Lives strictly under `com.example.experimental.geckoview`.
   - Manages two simultaneously open session slots (`SESSION_A` → `contextId = "ample_poc_session_a"`, `SESSION_B` → `contextId = "ample_poc_session_b"`).
   - `GeckoRuntime` is **never** initialized at app startup; it is lazily instantiated only if the user explicitly opens **Settings → Experimental Labs (Phase 4B PoC) → Open Lab** and taps **Start A & B**.
2. **Storage Partitioning (`GeckoSessionSettings.Builder.contextId` + `StorageController`):**
   - Each `GeckoSession` is constructed with its own deterministic `contextId` (`ample_poc_session_a` vs. `ample_poc_session_b`), intended to isolate cookies, `localStorage`, IndexedDB, and cache per context (runtime verification on physical hardware still required).
   - Targeted storage cleanup calls `runtime.storageController.clearDataForSessionContext(slot.contextId)`.
3. **Built-in WebExtension Proxy Router (`assets/experimental_gecko_proxy_ext/`, manifest v`0.2.0`):**
   - Installed via `GeckoRuntime.webExtensionController.ensureBuiltIn("resource://android/assets/experimental_gecko_proxy_ext/", "ample-poc-proxy@ampletech.local")`.
   - Connects to Kotlin over GeckoView's native messaging `WebExtension.Port` (`ample_poc_proxy_router`).
   - **Privileged Local `moz-extension://` Handshake (Current — Replaced Historical `session_probe.js`):**
     - `GeckoViewPocEngineImpl` registers a single-use nonce with `background.js` (`register_handshake`), loads the privileged zero-network local page `moz-extension://<ext-uuid>/handshake.html?nonce=<nonce>&session=<sessionId>` inside the target `GeckoSession`, and arms a 5,000 ms timeout (`HandshakeTimeoutScheduler`).
     - `handshake.js` calls `browser.tabs.getCurrent()` and `browser.runtime.sendMessage(...)`. `background.js` validates the exact single-use nonce, inspects Gecko's trusted `sender.tab.id >= 0`, rejects any cross-session `tabId` collision (`session_handshake_conflict`), updates authoritative `observedCookieStoreIdBySessionId`, rebuilds unique cookie-store ownership deterministically, and confirms via `session_handshake_confirmed`.
     - Explicit `ExperimentalHandshakeState` (`UNBOUND`, `PENDING`, `BOUND`, `TIMED_OUT`, `FAILED`) and a **Retry Handshake** recovery control are surfaced in the PoC Lab UI.
     - *(Historical note: Phase 4B originally attempted an `about:blank` content script via `session_probe.js`; that file was deleted in Phase 4B.1 because top-level `about:blank` has a null principal and does not reliably execute `<all_urls>` content scripts.)*
   - **Strict Request Mapping with Duplicate `cookieStoreId` Collision Protection (`background.js` & `ExperimentalProxyRoutingPolicy.kt`):**
     - Primary key: exact trusted `tabId` (`tabId >= 0`). Preserved even if `cookieStoreId` ownership is collided/ambiguous.
     - Secondary key: exact provably **unique** non-generic `cookieStoreId`. Generic stores (`""`, `"firefox-default"`, `"firefox-private"`) are always excluded.
     - **Collision rejection (Phase 4B.1.2):** If Session A and Session B report the same non-generic `cookieStoreId`, ownership is deterministically rejected for **both** sessions regardless of iteration order, a sanitized `cookie_store_collision` event is emitted (zero credentials/URLs), and any request lacking a trusted `tabId` is classified as unmapped and blocked fail-closed.
     - Background / Service Worker requests (`tabId < 0`) without a unique non-generic `cookieStoreId` are classified as unmapped background traffic and blocked fail-closed.
   - **HTTP/HTTPS Proxy Authentication (`browser.webRequest.onAuthRequired`):**
     - Supplies credentials **only** when `details.isProxy === true` and `details.challenger.host`/`port` match the session's assigned proxy, capped at `MAX_AUTH_ATTEMPTS_PER_REQUEST = 2`. Origin `401` challenges are ignored so proxy credentials never leak to web servers.
     - SOCKS5 credentials use `proxy.ProxyInfo` (`username`/`password` for RFC 1929 auth) and `proxyDNS: true` (no GSSAPI, no interactive `407`; physical-device verification still required).
   - **Two-Layer Fail-Closed Enforcement:**
     1. *Native Pre-Flight Gate (`GeckoViewPocEngineImpl.loadUrl` / `reload`)*: Refuses external `http://`/`https://` navigation unless `nativePortConnected && handshakeState == BOUND && boundTabId != null`, an active valid proxy is configured (when fail-closed), and `!authFailed`. On native port disconnect, open sessions receive best-effort `stop()`, bindings invalidate to `FAILED`, stale `observedCookieStoreId` is cleared, and new external loads/reloads are blocked (noting already in-flight TCP/TLS sockets cannot be guaranteed to abort instantaneously).
     2. *WebExtension Blocking Guard (`webRequest.onBeforeRequest` + `proxy.onRequest`)*: Hard-cancels (`{ cancel: true }`) unmapped/ambiguous/disabled/invalid fail-closed requests before socket creation and uses closed loopback `127.0.0.1:1` as a defense-in-depth blackhole inside `proxy.onRequest` (never `{ type: "direct" }` when fail-closed applies).
   - **Telemetry Privacy:** URLs strip query strings, fragments, and `user:pass@` userinfo (non-HTTP schemes masked to `scheme://[internal]`); proxy passwords, usernames, and `Authorization`/`Proxy-Authorization` headers are redacted.
4. **Isolated Dual-Session Test Lab UI (`ExperimentalGeckoPocScreen`):**
   - Renders Session A and Session B simultaneously (side-by-side on wide screens, stacked on phones) with independent Proxy A / Proxy B configurators, handshake state/retry controls, honest unverified diagnostics (`debugYamlConfigWritten`, `webRtcPolicyStatus`, `LEAK_PROTECTION_DISCLAIMER`, `SOCKS Remote DNS (unverified)`), live `GeckoView` viewports, memory/startup snapshots, and a redacted telemetry feed.

---

## 2. Current Experimental Files & Wiring (As of Phase 4B.1.2)

### Active Experimental Files
- `app/src/main/assets/experimental_gecko_proxy_ext/manifest.json` *(v0.2.0; `content_scripts` removed in 4B.1)*
- `app/src/main/assets/experimental_gecko_proxy_ext/background.js` *(hardened in 4B.1 & 4B.1.2)*
- `app/src/main/assets/experimental_gecko_proxy_ext/handshake.html` *(added in 4B.1)*
- `app/src/main/assets/experimental_gecko_proxy_ext/handshake.js` *(added in 4B.1)*
- `app/src/main/java/com/example/experimental/geckoview/ExperimentalGeckoModels.kt`
- `app/src/main/java/com/example/experimental/geckoview/ExperimentalProxyRoutingPolicy.kt`
- `app/src/main/java/com/example/experimental/geckoview/ExperimentalGeckoProxyEngine.kt`
- `app/src/main/java/com/example/experimental/geckoview/GeckoViewPocEngineImpl.kt`
- `app/src/main/java/com/example/experimental/geckoview/ui/ExperimentalGeckoViewModel.kt`
- `app/src/main/java/com/example/experimental/geckoview/ui/ExperimentalGeckoPocScreen.kt`
- `app/src/test/js/experimental_gecko_proxy_ext/background.test.mjs` *(added in 4B.1.2 — zero-dependency Node.js test harness executing real `background.js`)*
- `app/src/test/java/com/example/experimental/geckoview/ExperimentalProxyRoutingPolicyTest.kt`
- `app/src/test/java/com/example/experimental/geckoview/GeckoViewPocEngineLifecycleTest.kt`
- `docs/PHASE_4B_GECKOVIEW_POC_REPORT.md`

### Removed Historical Phase 4B Files
- ~~`app/src/main/assets/experimental_gecko_proxy_ext/session_probe.js`~~ — **Deleted in Phase 4B.1** (obsolete `about:blank` content-script probe; replaced by `handshake.html` + `handshake.js`).

### Minimal Entry-Point & Dependency Wiring (Introduced in Phase 4B; Untouched in 4B.1 / 4B.1.2)
- `settings.gradle.kts` — Added `https://maven.mozilla.org/maven2/` repository.
- `gradle/libs.versions.toml` — Added `mozilla-geckoview = "org.mozilla.geckoview:geckoview:143.0.20251003115653"`.
- `app/build.gradle.kts` — Added `implementation(libs.mozilla.geckoview)` (no changes to `applicationId`, `namespace`, `minSdk`, `targetSdk`, `signingConfigs`, or production dependencies).
- `app/src/main/java/com/example/ui/navigation/AppDestinations.kt` — Added `AppRoute.ExperimentalGeckoPoc`.
- `app/src/main/java/com/example/ui/settings/SettingsScreen.kt` — Added optional `onOpenExperimentalGeckoPoc` callback and an "Experimental Labs (Phase 4B PoC)" card.
- `app/src/main/java/com/example/ui/AmpleAutoPilotApp.kt` — Registered `AppRoute.ExperimentalGeckoPoc` route with lazily scoped `ExperimentalGeckoViewModel`.
- `app/src/main/res/values/strings.xml` — Added Phase 4B experimental lab labels.

**Production Code Preserved:** Zero edits to `AndroidWebViewBrowserEngine`, `WebKitProfileBridge`, `WebViewSecurityClients`, `SafeDownloadHelper`, `ProxyEngine`, Room entities/DAOs/migrations, DataStore, WorkManager, or production Dashboard/Sessions/Proxies/Automation/Browser screens.

---

## 3. GeckoView API & Version Findings (Critical `minSdk` Discovery)

| Artifact Tested | Maven Repository | AAR Size | Manifest `minSdkVersion` | Bundled ABIs | Compatibility Status |
|---|---|---|---|---|---|
| `org.mozilla.geckoview:geckoview:162.0.20261218144139` *(evaluated in Phase 4B)* | `https://maven.mozilla.org/maven2/` | **240 MB** | **`26`** (Android 8.0) | `arm64-v8a`, `armeabi-v7a`, `x86_64` | **Incompatible with `minSdk = 24`** (fails Android manifest merger unless project `minSdk` is raised to `26`). |
| `org.mozilla.geckoview:geckoview:143.0.20251003115653` *(pinned in Phase 4B–4B.1.2 PoC)* | `https://maven.mozilla.org/maven2/` | **291 MB** | **`21`** (Android 5.0) | `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` | **Compiles & builds cleanly with `minSdk = 24`**, **HOWEVER** GeckoView 143 is EOL and receives **no further Mozilla security updates** (not safe for production). |

### Key Verified API Signatures & Limitations in `geckoview:143.0.20251003115653`
- `GeckoSessionSettings.Builder.contextId(String)` and `StorageController.clearDataForSessionContext(String)` — verified present.
- `WebExtensionController.ensureBuiltIn(String uri, String id)`, `WebExtension.setMessageDelegate(...)`, `WebExtension.Port.postMessage(JSONObject)`, and `WebExtension.PortDelegate.onPortMessage(...)` — verified present.
- **No public `GeckoSession.getTabId()` API:** Requires the privileged local `moz-extension://` handshake to bind each `GeckoSession` to its trusted WebExtension `tabId`.
- **`configFilePath` is debug-only:** `GeckoRuntimeSettings.Builder.configFilePath(String)` is only applied on debuggable builds (`android:debuggable="true"`). Release builds cannot rely on YAML preferences for `network.proxy.socks_remote_dns` or `media.peerconnection.*`.
- **Background & Service Worker traffic (`tabId == -1`):** If GeckoView does not populate a session-unique non-generic `cookieStoreId` on `tabId == -1` requests, Service Workers and detached fetches cannot be mapped per session and are blocked fail-closed.
- **SOCKS5 authentication scope:** Firefox/GeckoView `proxy.ProxyInfo` supports no-auth and RFC 1929 username/password (`username` + `password`) alongside `proxyDNS: true`, not GSSAPI and not interactive `onAuthRequired` challenges.
- **In-flight socket termination boundary:** Stopping a `GeckoSession` and disconnecting/blocking at the router prevents new external requests, but cannot guarantee instantaneous teardown of already established in-flight TCP/TLS sockets.
- **Merged Manifest Permissions:** GeckoView's AAR merges `WAKE_LOCK`, `MODIFY_AUDIO_SETTINGS`, and `HIGH_SAMPLING_RATE_SENSORS` into the final merged manifest in addition to `INTERNET` and `ACCESS_NETWORK_STATE`.

---

## 4. Measured APK Footprint (Historical & Current)

All byte counts below were measured directly on `app/build/outputs/apk/debug/app-debug.apk` in this build environment:

| Build Milestone | Artifact Status | Measured `app-debug.apk` Size | Notes |
|---|---|---|---|
| **Phase 3.1 Baseline (Historical)** | Pre-GeckoView WebView app | `23,060,255 bytes` (**21.99 MiB**) | Historical baseline before GeckoView |
| **Phase 4B Initial PoC (Historical)** | Universal 4-ABI debug APK | `717,308,356 bytes` (**684.08 MiB**) | Historical Phase 4B build |
| **Phase 4B.1 Hardening (Historical)** | Universal 4-ABI debug APK | `717,310,752 bytes` (**684.08 MiB**, reported as **684.1 MiB**) | Historical Phase 4B.1 build |
| **Phase 4B.1.2 Collision Hardening (Historical)** | Universal 4-ABI debug APK | `717,418,979 bytes` (**684.18 MiB**) | Historical Phase 4B.1.2 build |
| **Phase 4B.1.3 Current Build (Measured)** | Universal 4-ABI debug APK | **`717,419,032 bytes`** (**684.18 MiB** / `685M` in `ls -lh`) | Measured via `./gradlew :app:assembleDebug` |

### Measured Native Payload Breakdown Inside the Universal Debug APK (Measured in Phase 4B)
- **GeckoView AAR in Gradle cache:** `291 MB` (`geckoview:143` with 4 ABIs; `240 MB` for `geckoview:162` with 3 ABIs).
- **Uncompressed `.so` libraries per ABI stored in APK (`extractNativeLibs=false`):** `arm64-v8a`: **158.58 MB** · `armeabi-v7a`: **124.12 MB** · `x86_64`: **175.42 MB** · `x86`: **188.88 MB**.
- **Gecko `assets/omni.ja`:** **15.67 MB**.
- **Unmeasured Distribution Note:** No Android App Bundle (`.aab`) or single-ABI split build has been executed or measured yet. Production adoption would require building and measuring an `.aab` or ABI-split APK rather than distributing the `684.18 MiB` universal debug APK.

### Pending Physical-Device Performance Measurements
- **Cold `GeckoRuntime` startup cost (ms):** Instrumented via `runtimeStartupMs` — **pending physical-device run**.
- **Live memory usage with two active `GeckoSession`s (PSS & JVM heap MB):** Instrumented via `Debug.getMemoryInfo` — **pending physical-device run**.

---

## 5. Phase 4B.1 — Historical Summary of Reliability & Security Fixes

Phase 4B.1 fixed four defect classes identified after initial Phase 4B review:
1. **Replaced unreliable `about:blank` content script (`session_probe.js`)** with the privileged local `moz-extension://<uuid>/handshake.html` + `handshake.js` handshake, single-use nonces, trusted `sender.tab.id`, cross-session `tabId` conflict rejection, 5,000 ms timeout (`HandshakeTimeoutScheduler`), explicit `ExperimentalHandshakeState`, and a UI **Retry Handshake** control.
2. **Removed substring `cookieStoreId` matching** and excluded generic stores (`""`, `"firefox-default"`, `"firefox-private"`), classifying main-frame, subresource, and background/Service Worker (`tabId < 0`) requests and blocking unmapped requests fail-closed.
3. **Hardened fail-closed pre-flight gating & router disconnect handling:** Blocked external `loadUrl()` / `reload()` whenever disconnected, unbound, lacking an active proxy, or in `authFailed = true`; best-effort `stop()` on open sessions upon router disconnect while documenting in-flight socket limits.
4. **Honest diagnostics & telemetry redaction:** Renamed `webRtcConfigFileApplied` → `debugYamlConfigWritten`, added `LEAK_PROTECTION_DISCLAIMER` and `(unverified)` labels, stripped URL queries/fragments/`user:pass@` userinfo, and redacted passwords, usernames, and `Authorization`/`Proxy-Authorization` headers.

*(Historical Phase 4B.1 test snapshot: 60/60 JVM/Robolectric tests passed — 43 production + 17 experimental; superseded by Phase 4B.1.2 below.)*

---

## 6. Phase 4B.1.2 — Cookie-Store Collision Hardening & Report Consistency (Historical Snapshot)

### 6.1 Problem Found in GitHub Source Audit
In Phase 4B.1, `app/src/main/assets/experimental_gecko_proxy_ext/background.js` rebuilt `sessionIdByUniqueCookieStoreId` inside `sync_routes` by iterating through `message.routes` and calling `sessionIdByUniqueCookieStoreId.set(route.observedCookieStoreId, route.sessionId)` without checking for duplicate ownership across sessions. If GeckoView reported the same non-generic `cookieStoreId` for both Session A and Session B, the later entry in the array silently overwrote the earlier session's mapping. Similarly, handshake confirmation only skipped overwriting an existing owner (leaving Session A bound to a collided ID rather than rejecting both), and `register_handshake`, `unbind_session`, and `nativePort.onDisconnect` did not deterministically rebuild or purge stale `cookieStoreId` ownership.

### 6.2 Fixes Implemented in Phase 4B.1.2
1. **Deterministic, Order-Independent `cookieStoreId` Ownership in `background.js`:**
   - Introduced an authoritative `observedCookieStoreIdBySessionId` map plus derived `sessionIdByUniqueCookieStoreId` and `collidedCookieStoreIds` structures rebuilt exclusively by `rebuildUniqueCookieStoreOwnership(triggerSource)`.
   - Excludes generic IDs (`""`, `"firefox-default"`, `"firefox-private"`), maps only single-owner IDs into `sessionIdByUniqueCookieStoreId`, rejects duplicate IDs for **all** colliding sessions, and emits sanitized `cookie_store_collision` telemetry (zero credentials or URLs).
2. **Complete Stale-Ownership Lifecycle Cleanup (`background.js`, `ExperimentalProxyRoutingPolicy.kt`, `GeckoViewPocEngineImpl.kt`):**
   - Rebuilt ownership cleanly across `sync_routes`, `register_handshake`, `unbind_session`, and `nativePort.onDisconnect` (`clearAllRouterOwnershipState()`); added Kotlin `buildUniqueCookieStoreOwnership()`, gated `observedCookieStoreId` in `buildSyncRoutesPayload()` to `isOpen && BOUND` sessions, and cleared stale `observedCookieStoreId` on timeout, handshake failure, and disconnect.
3. **Direct JavaScript Test Harness (`app/src/test/js/experimental_gecko_proxy_ext/background.test.mjs`):**
   - Added a zero-dependency Node.js `node:test` + `node:vm` suite executing the real `background.js`.

*(Historical Phase 4B.1.2 test snapshot: 10/10 Node.js JS tests + 63/63 Android JVM/Robolectric tests passed; debug APK `717,418,979 bytes`. Superseded by Phase 4B.1.3 below.)*

---

## 7. Phase 4B.1.3 — Mandatory Fail-Closed Protection for Ambiguous Cookie-Store Requests (Current)

### 7.1 Global-Fail-Closed Bypass Gap Found in Audit
After Phase 4B.1.2, source audit identified one remaining security gap: in both `background.js` (`webRequest.onBeforeRequest` and `proxy.onRequest`) and `ExperimentalProxyRoutingPolicy.resolveRoute()`, requests with a collided/ambiguous `cookieStoreId` (and no trusted `tabId`) fell into the general `!resolved.route` / `sessionId == null` branch, which only enforced fail-closed when `globalFailClosedForUnmapped === true`. If a user or test toggled `globalFailClosedForUnmapped` to `false`, an ambiguous-store request could escape directly via `{ type: "direct" }`.

### 7.2 Independent Ambiguous-Store Fail-Closed Fix
1. **Explicit Four-Way Request Resolution (`background.js` — `resolveSessionForRequest`):**
   - Distinguishes four explicit `resolutionKind` states:
     1. `"trusted_tab"` — exact trusted `tabId >= 0` match (routes via that session's configured proxy even if its `cookieStoreId` is collided).
     2. `"unique_cookie_store"` — exact provably unique non-generic, non-collided `cookieStoreId` match.
     3. `"ambiguous_cookie_store"` — no trusted `tabId` match **and** `collidedCookieStoreIds.has(cookieStoreId)` (`isAmbiguousCookieStore: true`).
     4. `"unmapped"` — all other unmapped requests (governed by `globalFailClosedForUnmapped`).
2. **Mandatory Fail-Closed Independent of `globalFailClosedForUnmapped`:**
   - In `browser.webRequest.onBeforeRequest`: whenever `resolved.resolutionKind === "ambiguous_cookie_store"`, immediately returns `{ cancel: true }` and emits distinct, URL-free, credential-free telemetry (`ambiguous_cookie_store_blocked` or `background_ambiguous_cookie_store_blocked`) **even when `globalFailClosedForUnmapped === false`**.
   - In `browser.proxy.onRequest`: whenever `resolved.resolutionKind === "ambiguous_cookie_store"`, immediately returns `FAIL_CLOSED_BLACKHOLE` (`127.0.0.1:1`) and emits URL-free, credential-free `proxy_ambiguous_cookie_store_blackhole` telemetry—**never** `{ type: "direct" }`.
   - Unrelated `"unmapped"` requests (e.g., generic `firefox-default` or unknown non-collided store IDs) preserve their existing `globalFailClosedForUnmapped === false` → `{ type: "direct" }` behavior.
3. **Kotlin Policy Consistency (`ExperimentalProxyRoutingPolicy.kt`):**
   - Updated `resolveRoute()` so `if (isCollidedStore || globalFailClosedForUnmapped)` unconditionally returns `RouteResolution.FailClosedBlocked` for collided stores even when `globalFailClosedForUnmapped == false`, while preserving `RouteResolution.Proxied` for trusted `tabId`s / unique stores and `RouteResolution.Direct` for unrelated unmapped requests when global fail-closed is disabled.

### 7.3 Verified vs. Unverified Behavior (Current Status)

| Capability | Status | Evidence / Test Type |
| :--- | :---: | :--- |
| `background.js` duplicate `cookieStoreId` rejection (both sessions, order-independent), mandatory cancel/blackhole on collided stores even with `globalFailClosedForUnmapped=false` (unknown tab + `tabId=-1`), preserved trusted `tabId` A/B routing, unique store routing, unrelated unmapped `DIRECT` preservation, repeated sync, unbind/disconnect cleanup, & URL/credential-free collision/block telemetry | **Verified (Mocked WebExtension JS Harness)** | `node --test app/src/test/js/experimental_gecko_proxy_ext/background.test.mjs` (**18/18 passed**) executing real `background.js` |
| Kotlin `buildUniqueCookieStoreOwnership`, strict exact `tabId`/unique `cookieStoreId` policy, mandatory collided-store fail-closed independent of `globalFailClosedForUnmapped`, auth checks, URL/credential redaction, & bound-only sync payload | **Verified (JVM/Robolectric Unit Tests)** | `ExperimentalProxyRoutingPolicyTest` (**13/13 passed**) |
| Kotlin engine handshake state machine, timeout/retry, conflict rejection, fail-closed pre-flight gating, router disconnect & stale `observedCookieStoreId` cleanup, & collision telemetry redaction | **Verified (Mocked Bridge Robolectric)** | `GeckoViewPocEngineLifecycleTest` (**8/8 passed**) |
| Existing Phase 1–3.1 production app, Room DB, WebView multi-profile, & cleanup reliability | **Verified (JVM/Robolectric)** | 11 production test suites (**43/43 passed**) |
| Real `moz-extension://handshake.html` execution & `browser.tabs.getCurrent()` in GeckoView 143 | **UNVERIFIED (Physical Device Required)** | Native `libxul.so` cannot execute in JVM or Node.js |
| Simultaneous dual-session distinct exit IPs (Session A → Proxy A, Session B → Proxy B) | **UNVERIFIED (Physical Device Required)** | Requires physical Android device + two live proxies |
| Real RFC 1929 SOCKS5 auth & `proxyDNS: true` (zero local DNS leak) | **UNVERIFIED (Physical Device Required)** | Requires packet capture on physical device + live SOCKS5 server |
| WebRTC `privacy.network.webRTCIPHandlingPolicy` enforcement on debug & release builds | **UNVERIFIED (Physical Device Required)** | Requires WebRTC leak test & packet capture on physical device |
| Actual GeckoView 143 `cookieStoreId` runtime values & Service Worker (`tabId == -1`) behavior | **UNVERIFIED (Physical Device Required)** | Must be observed in live PoC Lab telemetry on device |

### 7.4 Actual Executed Test & Build Results (Phase 4B.1.3)

> **Honest Scope Reminder:** Neither the Node.js WebExtension harness nor the JVM/Robolectric tests execute native GeckoView (`libxul.so`) or real device network stacks. They verify JavaScript router logic and Kotlin policy/lifecycle logic only—they do **not** verify live GeckoView networking, dual-proxy egress isolation, SOCKS5 authentication, DNS privacy, or WebRTC containment on physical hardware.

#### 1. JavaScript Extension Tests: `node --test app/src/test/js/experimental_gecko_proxy_ext/background.test.mjs`
- **Runtime:** Node.js `v22.24.0` (built-in `node:test`, zero added packages)
- **Result:** **PASS** — **18 tests executed, 18 passed, 0 failed, 0 skipped** (`205.07 ms`, exit code `0`):
  - **Phase 4B.1.2 baseline suite (Tests 1–10):** Distinct cookieStoreIds, duplicate rejection order-independently, trusted `tabId` preservation, unknown/background fail-closed, generic store rejection, repeated sync, close/unbind recovery, handshake cookieStoreId change, unbind/disconnect cleanup, and collision telemetry privacy.
  - **New Phase 4B.1.3 regression suite (Tests 11–18):**
    - Test 11: Collision + `globalFailClosedForUnmapped: false` + unknown `tabId` → `onBeforeRequest` cancels (`{ cancel: true }`) & `proxy.onRequest` returns blackhole (`127.0.0.1:1`, never `direct`).
    - Test 12: Collision + `globalFailClosedForUnmapped: false` + background `tabId: -1` → `onBeforeRequest` cancels & `proxy.onRequest` returns blackhole.
    - Test 13: Collision + `globalFailClosedForUnmapped: false` + trusted Session A `tabId` → routes via Proxy A (`10.0.0.11:8080`).
    - Test 14: Collision + `globalFailClosedForUnmapped: false` + trusted Session B `tabId` → routes via Proxy B (`10.0.0.22:1080`).
    - Test 15: Non-collided unique `cookieStoreId`s → continue to route cleanly with `globalFailClosedForUnmapped: false`.
    - Test 16: Unrelated unmapped requests (`firefox-default` & non-collided unknown store) with `globalFailClosedForUnmapped: false` → preserve existing `{ type: "direct" }` behavior.
    - Test 17: Repeated `sync_routes` with `globalFailClosedForUnmapped: false` → never restores `DIRECT` routing for ambiguous stores.
    - Test 18: Ambiguous-store block telemetry (`ambiguous_cookie_store_blocked`, `background_ambiguous_cookie_store_blocked`, `proxy_ambiguous_cookie_store_blackhole`) → reports distinct collision blocking reason with zero URLs, query strings, usernames, or passwords.

#### 2. Android Unit & Robolectric Tests: `./gradlew :app:testDebugUnitTest`
- **Result:** **PASS** (`BUILD SUCCESSFUL in 23s`, exit code `0`)
- **Total:** **64 tests executed, 64 passed, 0 failed, 0 errors, 0 skipped** across 13 suites:
  - **Production Phase 1–3.1 suites (43 tests, 0 failures):**
    - `com.example.AmpleAutoPilotDatabaseTest`: 3/3
    - `com.example.BrowserTabStateStoreTest`: 3/3
    - `com.example.BrowserUrlValidatorTest`: 3/3
    - `com.example.BrowserViewModelTest`: 2/2
    - `com.example.ExampleRobolectricTest`: 1/1
    - `com.example.ExampleUnitTest`: 1/1
    - `com.example.InputValidatorAndEngineTest`: 4/4
    - `com.example.Phase2DatabaseAndWebViewTest`: 6/6
    - `com.example.Phase31CleanupReliabilityTest`: 9/9
    - `com.example.Phase3ProfileIsolationTest`: 9/9
    - `com.example.SessionsViewModelTest`: 2/2
  - **Experimental Phase 4B.1.3 suites (21 tests, 0 failures):**
    - `com.example.experimental.geckoview.ExperimentalProxyRoutingPolicyTest`: 13/13 *(includes new `ambiguousCookieStoreFailsClosedEvenWhenGlobalFailClosedIsDisabled` test)*
    - `com.example.experimental.geckoview.GeckoViewPocEngineLifecycleTest`: 8/8

#### 3. Debug APK Build: `./gradlew :app:assembleDebug`
- **Result:** **PASS** (`BUILD SUCCESSFUL in 4s`, exit code `0`)
- **Output Artifact:** `app/build/outputs/apk/debug/app-debug.apk`
- **Measured APK Size:** **`717,419,032 bytes`** (**684.18 MiB** / `685M` in `ls -lh`; universal multi-ABI debug APK bundling all 4 GeckoView ABIs).

---

## 8. Physical-Device Verification Checklist (Still Required Before Phase 4C)

Install `app/build/outputs/apk/debug/app-debug.apk` on a physical Android device (e.g., Redmi Note 14) connected to a controlled test network with two real proxy servers (**Proxy A**: authenticated HTTP/HTTPS; **Proxy B**: authenticated RFC 1929 SOCKS5) and execute:

1. **Deterministic Local Handshake Check:** Open **Settings → Experimental Labs (Phase 4B PoC) → Open Lab → Start A & B**. Confirm `moz-extension://<uuid>/handshake.html` loads cleanly in both Session A and Session B, both reach `Handshake: Bound` with distinct non-negative `tabId`s, and record actual `cookieStoreId` values emitted by GeckoView 143 (verifying whether they are distinct, generic, or trigger `cookie_store_collision`).
2. **Simultaneous Dual-Proxy Egress & Subresources:** Assign Proxy A to Session A and Proxy B to Session B; tap **Load Both URLs** (`https://api.ipify.org?format=json` and a multi-subresource page). Confirm via proxy server logs that Session A exits strictly via Proxy A and Session B exits strictly via Proxy B with zero cross-routing.
3. **Cookie & Storage Isolation Check:** Set distinct cookies in Session A and Session B (`httpbin.org/cookies/set`), confirm each reads only its own cookie, and confirm **Clear Storage** on Session A leaves Session B's cookies intact.
4. **Background / Service Worker & Ambiguous-Store Check:** Load a Service Worker page and verify telemetry shows whether `tabId == -1` requests are blocked fail-closed as designed; verify zero credentials, URLs (on collision/ambiguous blocks), or query strings appear in telemetry.
5. **Proxy Auth Failure & Recovery Check:** Supply wrong credentials for HTTP Proxy A and SOCKS5 Proxy B; confirm clean fail-closed cancellation after 2 attempts (`authFailed` stays blocked until updated credentials are applied).
6. **Fail-Closed & Disconnect Check:** Shut down Proxy A while Proxy B remains live; verify via router/packet capture that zero direct packets leave for the destination host while Session B continues operating.
7. **DNS, WebRTC & Memory Check:** Capture local DNS traffic during SOCKS5 navigation (`remoteDns = ON`), test WebRTC ICE candidates (with and without debug `configFilePath` expectations), and record live `runtimeStartupMs`, PSS MB, and JVM heap MB on Redmi Note 14 (including 2-minute backgrounding recovery).

---

## 9. Overall Audit Recommendation: **CONDITIONAL GO**

- **Verdict:** **CONDITIONAL GO** — Phase 4B.1.3 closes the `globalFailClosedForUnmapped === false` bypass for ambiguous/collided `cookieStoreId` requests in both the real WebExtension router and the Kotlin policy layer, making the PoC source hardened and ready for physical-device verification once reviewed.
- **Do NOT proceed to Phase 4C yet.** Full GO for Phase 4C remains gated on:
  1. **Passing Physical-Device Verification:** All 7 tests in Section 8 pass on physical hardware with live HTTP and RFC 1929 SOCKS5 proxies and packet capture.
  2. **Explicit Approval to Raise `minSdk` from `24` to `26`:** Required so production can use a currently supported, security-patched GeckoView release (`162+`) instead of EOL GeckoView `143`.
  3. **Explicit Approval of Packaging & Footprint Strategy:** Build and measure an Android App Bundle (`.aab`) or single-ABI split before production sign-off rather than shipping the `684.18 MiB` universal debug APK.
- **If any gate fails or is declined:** Switch to **NO-GO on GeckoView** and keep the production WebView engine intact.
