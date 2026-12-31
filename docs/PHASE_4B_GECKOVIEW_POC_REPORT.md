# Phase 4B: GeckoView Multi-Profile Proxy Isolation — Proof of Concept Report

**Project:** Ample AutoPilot Mobile (`skhizarabbas/AmpleAutoPilot`)  
**Developer:** Ample Tech  
**Date:** 2026-12-30  
**Scope:** Strictly isolated experimental Proof of Concept (PoC) evaluating Mozilla GeckoView for simultaneous dual-session independent storage and proxy routing (`Session A → Proxy A`, `Session B → Proxy B`). Production WebView engine (`AndroidWebViewBrowserEngine`), Room database v4, DataStore, WorkManager, and Phase 1–3.1 features remain untouched.

---

## 1. Architecture & Implementation Summary

The PoC was built completely separate from the production `BrowserEngine`, `WebBrowserEngine`, and `ProxyEngine` code paths:

1. **Separate Experimental Interface (`ExperimentalGeckoProxyEngine`):**
   - Lives strictly under `com.example.experimental.geckoview`.
   - Manages two simultaneously open session slots (`SESSION_A` → `contextId = "ample_poc_session_a"`, `SESSION_B` → `contextId = "ample_poc_session_b"`).
   - `GeckoRuntime` is **never** initialized at app startup; it is lazily instantiated only if the user explicitly opens **Settings → Experimental Labs (Phase 4B PoC) → Open Lab** and taps **Start A & B**.
2. **Storage Partitioning (`GeckoSessionSettings.Builder.contextId` + `StorageController`):**
   - Each `GeckoSession` is constructed with its own deterministic `contextId` (`ample_poc_session_a` vs. `ample_poc_session_b`), isolating cookies, `localStorage`, IndexedDB, and cache per context.
   - Targeted storage cleanup calls `runtime.storageController.clearDataForSessionContext(slot.contextId)`.
3. **Built-in WebExtension Proxy Router (`assets/experimental_gecko_proxy_ext/`):**
   - Installed via `GeckoRuntime.webExtensionController.ensureBuiltIn("resource://android/assets/experimental_gecko_proxy_ext/", "ample-poc-proxy@ampletech.local")`.
   - Connects to Kotlin over GeckoView's native messaging `WebExtension.Port` (`ample_poc_proxy_router`).
   - **Zero-Network Session-to-`tabId` Handshake:** When each `GeckoSession` opens, it loads `about:blank` (zero external network traffic). `session_probe.js` (`match_about_blank: true`) queries the session-scoped `geckoSession.webExtensionController.setMessageDelegate(..., "ample_poc_session_bridge")`, which returns the exact Kotlin `sessionId` (`session_a` or `session_b`), and forwards it to `background.js` via `browser.runtime.sendMessage`. `background.js` captures Gecko's exact `sender.tab.id` and `sender.tab.cookieStoreId`, binds `tabId → sessionId`, and reports the observed values to the live PoC telemetry panel.
   - **Dual-Key Proxy Resolution (`browser.proxy.onRequest`):** Resolves each request by `tabId` (primary) or `cookieStoreId` (secondary), returning an independent `proxy.ProxyInfo` (`http`, `https`, or `socks` with `proxyDNS: true` and optional SOCKS5 `username`/`password`).
   - **HTTP/HTTPS Proxy Authentication (`browser.webRequest.onAuthRequired`):** Supplies credentials **only** when `details.isProxy === true` and `details.challenger.host`/`port` match the session's assigned proxy, with a 2-attempt cap per `requestId` to prevent infinite `407` loops. Origin `401` challenges are ignored so proxy credentials never leak to web servers.
   - **Two-Layer Fail-Closed Enforcement:**
     1. *Native Pre-Flight Gate (`GeckoViewPocEngineImpl.loadUrl`)*: Refuses `http://`/`https://` navigation if the WebExtension native port is not connected or no active proxy is assigned on a fail-closed session.
     2. *WebExtension Blocking Guard (`webRequest.onBeforeRequest` + `proxy.onRequest`)*: Hard-cancels (`{ cancel: true }`) unmapped/disabled/invalid fail-closed requests before socket creation and **never** appends `{ type: "direct" }` fallback rules (using closed loopback `127.0.0.1:1` as a last-resort blackhole inside `proxy.onRequest`).
4. **Isolated Dual-Session Test Lab UI (`ExperimentalGeckoPocScreen`):**
   - Renders Session A and Session B simultaneously (side-by-side on wide screens, stacked on phones) with independent Proxy A / Proxy B configurators (HTTP, HTTPS, SOCKS5, Host, Port, Username, masked Password, Remote DNS, Fail-Closed), configurable test URLs (plus quick `Check IP`, `Set Cookie`, `Read Cookies` presets), live `GeckoView` viewports, live memory/startup diagnostics, and a real-time redacted proxy telemetry feed.

---

## 2. Files Added or Modified

### Added Files (Strictly Isolated to Phase 4B PoC & Docs)
- `app/src/main/assets/experimental_gecko_proxy_ext/manifest.json`
- `app/src/main/assets/experimental_gecko_proxy_ext/background.js`
- `app/src/main/assets/experimental_gecko_proxy_ext/session_probe.js`
- `app/src/main/java/com/example/experimental/geckoview/ExperimentalGeckoModels.kt`
- `app/src/main/java/com/example/experimental/geckoview/ExperimentalProxyRoutingPolicy.kt`
- `app/src/main/java/com/example/experimental/geckoview/ExperimentalGeckoProxyEngine.kt`
- `app/src/main/java/com/example/experimental/geckoview/GeckoViewPocEngineImpl.kt`
- `app/src/main/java/com/example/experimental/geckoview/ui/ExperimentalGeckoViewModel.kt`
- `app/src/main/java/com/example/experimental/geckoview/ui/ExperimentalGeckoPocScreen.kt`
- `app/src/test/java/com/example/experimental/geckoview/ExperimentalProxyRoutingPolicyTest.kt`
- `app/src/test/java/com/example/experimental/geckoview/GeckoViewPocEngineLifecycleTest.kt`
- `docs/PHASE_4B_GECKOVIEW_POC_REPORT.md`

### Modified Files (Minimal Dependency & Entry-Point Wiring Only)
- `settings.gradle.kts` — Added `https://maven.mozilla.org/maven2/` repository.
- `gradle/libs.versions.toml` — Added `mozilla-geckoview = "org.mozilla.geckoview:geckoview:143.0.20251003115653"`.
- `app/build.gradle.kts` — Added `implementation(libs.mozilla.geckoview)` (no changes to `applicationId`, `namespace`, `minSdk`, `targetSdk`, `signingConfigs`, or production WebView/Room dependencies).
- `app/src/main/java/com/example/ui/navigation/AppDestinations.kt` — Added `AppRoute.ExperimentalGeckoPoc`.
- `app/src/main/java/com/example/ui/settings/SettingsScreen.kt` — Added optional `onOpenExperimentalGeckoPoc` callback and an "Experimental Labs (Phase 4B PoC)" card at the bottom of Settings.
- `app/src/main/java/com/example/ui/AmpleAutoPilotApp.kt` — Registered `AppRoute.ExperimentalGeckoPoc` route with lazily scoped `ExperimentalGeckoViewModel`.
- `app/src/main/res/values/strings.xml` — Added Phase 4B experimental lab labels.

**Production Code Preserved:** Zero edits to `AndroidWebViewBrowserEngine`, `WebKitProfileBridge`, `WebViewSecurityClients`, `SafeDownloadHelper`, `ProxyEngine`, Room entities/DAOs/migrations, DataStore, WorkManager, or production Dashboard/Sessions/Proxies/Automation/Browser screens.

---

## 3. GeckoView API & Version Findings (Critical `minSdk` Discovery)

| Artifact Tested | Maven Repository | AAR Size | Manifest `minSdkVersion` | Bundled ABIs | Compatibility Status |
|---|---|---|---|---|---|
| `org.mozilla.geckoview:geckoview:162.0.20261218144139` *(current latest stable)* | `https://maven.mozilla.org/maven2/` | **240 MB** | **`26`** (Android 8.0) | `arm64-v8a`, `armeabi-v7a`, `x86_64` | **Incompatible with `minSdk = 24`** (fails Android manifest merger unless project `minSdk` is raised to `26`). |
| `org.mozilla.geckoview:geckoview:143.0.20251003115653` *(used in Phase 4B PoC)* | `https://maven.mozilla.org/maven2/` | **291 MB** | **`21`** (Android 5.0) | `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86` | **Compiles & builds cleanly with `minSdk = 24`**, **HOWEVER** GeckoView 143 is the final EOL release for Android 7 and receives **no further Mozilla security updates**. |

### Key Verified API Signatures in `geckoview:143.0.20251003115653` (via `javap` on `classes.jar`)
- `GeckoSessionSettings.Builder.contextId(String)` — verified present.
- `StorageController.clearDataForSessionContext(String)` — verified present.
- `WebExtensionController.ensureBuiltIn(String uri, String id)` — verified present.
- `WebExtension.setMessageDelegate(MessageDelegate, String)` & `WebExtension.SessionController.setMessageDelegate(WebExtension, MessageDelegate, String)` — verified present.
- `WebExtension.Port.postMessage(JSONObject)` & `WebExtension.PortDelegate.onPortMessage(Object, Port)` — verified present.
- `GeckoRuntimeSettings.Builder.configFilePath(String)` — verified present (note: GeckoView restricts `configFilePath` parsing to debuggable builds in standard Gecko security configurations).
- `WebRequestError.ERROR_CATEGORY_PROXY`, `ERROR_PROXY_CONNECTION_REFUSED`, `ERROR_CATEGORY_SECURITY` — verified present.
- **Merged Manifest Permissions:** GeckoView's AAR merges `WAKE_LOCK`, `MODIFY_AUDIO_SETTINGS`, and `HIGH_SAMPLING_RATE_SENSORS` into the final merged manifest in addition to the app's `INTERNET` and `ACCESS_NETWORK_STATE`.

---

## 4. Test Results & Actual Build Output

### 4.1 `./gradlew :app:testDebugUnitTest`
- **Result:** **PASS** (`BUILD SUCCESSFUL in 53s`, exit code `0`).
- **Executed Test Suites (13 suites, 53 tests total, 0 skipped, 0 failures, 0 errors):**
  - Existing Phase 1–3.1 regression suites (**43 tests passed**):
    - `AmpleAutoPilotDatabaseTest` (3/3)
    - `BrowserTabStateStoreTest` (3/3)
    - `BrowserUrlValidatorTest` (3/3)
    - `BrowserViewModelTest` (2/2)
    - `ExampleRobolectricTest` (1/1)
    - `ExampleUnitTest` (1/1)
    - `InputValidatorAndEngineTest` (4/4)
    - `Phase2DatabaseAndWebViewTest` (6/6)
    - `Phase31CleanupReliabilityTest` (9/9)
    - `Phase3ProfileIsolationTest` (9/9)
    - `SessionsViewModelTest` (2/2)
  - New Phase 4B experimental PoC suites (**10 tests passed**):
    - `ExperimentalProxyRoutingPolicyTest` (6/6): distinct session/context IDs, proxy host/port/auth validation, simultaneous dual-session route resolution (`tabId` & `cookieStoreId`), fail-closed blocking for unmapped/disabled/invalid routes, strict `onAuthRequired` `isProxy` + host/port + retry-cap checks, sync JSON payload structure, YAML pref output, and password redaction.
    - `GeckoViewPocEngineLifecycleTest` (4/4): dual-session open & simultaneous proxy assignment, fail-closed pre-flight blocking when port is disconnected or proxy is unassigned, `proxy_auth_rejected` password redaction & `ERROR_CATEGORY_PROXY` reporting, and targeted `clearDataForSessionContext` + single-session close/shutdown isolation.

### 4.2 `./gradlew :app:assembleDebug`
- **Result:** **PASS** (`BUILD SUCCESSFUL in 2m 5s`, exit code `0`).
- **Notable Build Warning:** `:app:stripDebugDebugSymbols` reported that prebuilt GeckoView `.so` libraries (`libxul.so`, `libnss3.so`, `libgkcodecs.so`, etc.) could not be stripped in this environment and were packaged as-is.

---

## 5. Proxy Isolation Evidence (Honest Distinction)

### Verified in This Environment (JVM / Build / Code Inspection)
- **Verified:** Two independent `ExperimentalSessionSlot` instances (`SESSION_A` / `SESSION_B`) map to distinct `contextId` values (`ample_poc_session_a`, `ample_poc_session_b`) and serialize distinct proxy configs (`HTTP` vs. `SOCKS5` + separate credentials + `remoteDns`) into the WebExtension sync command without cross-contamination.
- **Verified:** Native pre-flight gating blocks external `http://`/`https://` loads when the WebExtension port is disconnected or a fail-closed session lacks an active proxy.
- **Verified:** Auth evaluation rejects origin `401` challenges, mismatched proxy hosts/ports, and repeated `407` failures, and redacts passwords from `toString()`, telemetry, and UI errors.

### **NOT Yet Verified (Requires Physical Android Device)**
- **Real end-to-end network proxy isolation has NOT been experimentally proven yet**, because this cloud build environment has no Android emulator or physical Android device (`libxul.so` cannot execute under Robolectric on JVM).
- Mocked/bridged JVM tests validate Kotlin logic and contracts only—they **do not** prove that real Gecko network sockets route Session A strictly through Proxy A and Session B strictly through Proxy B without leaks.
- The interactive **GeckoView Proxy PoC Lab** inside the built APK is ready for physical-device verification (Section 9).

---

## 6. DNS & WebRTC Findings

- **SOCKS5 Remote DNS:** Implemented at two layers—`proxyDNS: true` inside `ProxyInfo` returned by `browser.proxy.onRequest` (supported by Firefox WebExtensions for `socks`/`socks4`) and `network.proxy.socks_remote_dns: true` in `geckoview-poc-config.yaml` (debuggable builds). **Physical-device packet capture is still required** to confirm zero local DNS resolution during SOCKS5 requests.
- **WebRTC Bypass Risk:**
  - Implemented `browser.privacy.network.webRTCIPHandlingPolicy.set({ value: "proxy_only" })` inside `background.js`, with live status reported back to the Diagnostics card (`APPLIED`, `API_UNAVAILABLE`, or `FAILED`).
  - Also wrote `media.peerconnection.ice.proxy_only: true`, `media.peerconnection.ice.proxy_only_if_behind_proxy: true`, and `media.peerconnection.ice.default_address_only: true` to `geckoview-poc-config.yaml` via `GeckoRuntimeSettings.Builder.configFilePath(...)`.
  - **Important Limitation:** `configFilePath` is only honored by GeckoView on **debuggable** builds; release builds would rely on `browser.privacy.network.webRTCIPHandlingPolicy` (whose runtime availability and actual ICE candidate suppression on GeckoView 143/162 must be verified on a real Android device).

---

## 7. APK Size, Dependency Footprint & Performance Measurements

### Measured Directly in Build Environment
| Metric | Pre-GeckoView Baseline (Phase 3.1) | Phase 4B With `geckoview:143.0.20251003115653` | Delta |
|---|---|---|---|
| **Universal `app-debug.apk` size** | `23,060,255 bytes` (**21.99 MiB**) | `717,308,356 bytes` (**684.08 MiB**) | **`+694,248,101 bytes` (+662.09 MiB / ~31.1×)** |
| **GeckoView AAR footprint (in cache)** | `0 MB` | **`291 MB`** (4 ABIs) *(240 MB for `geckoview:162` with 3 ABIs)* | `+291 MB` |
| **Uncompressed `.so` per ABI in APK** | `< 1 MB` | `arm64-v8a`: **158.58 MB** · `armeabi-v7a`: **124.12 MB** · `x86_64`: **175.42 MB** · `x86`: **188.88 MB** | Stored uncompressed (`extractNativeLibs=false`) |
| **Gecko `assets/omni.ja`** | `0 MB` | **15.67 MB** | `+15.67 MB` |

**Key APK Takeaway:** Shipping a single universal multi-ABI APK with GeckoView produces a **684 MiB** debug APK (unacceptable for direct sideload distribution). Production adoption **requires** Android App Bundles (`.aab`) or single-ABI packaging (e.g., `arm64-v8a` only for Redmi Note 14), which still adds ~**175 MB uncompressed on-disk / ~75–90 MB compressed download** compared to the 22 MiB WebView APK.

### Pending Physical-Device Measurements
- **Cold `GeckoRuntime` startup cost (ms):** Instrumented via `runtimeStartupMs` in the PoC Diagnostics card — **pending physical-device run**.
- **Memory usage with two active `GeckoSession`s (PSS & JVM heap MB):** Instrumented via `Debug.getMemoryInfo` in the PoC Diagnostics card — **pending physical-device run on Redmi Note 14**.

---

## 8. Known Limitations

1. **`minSdk = 24` vs. Supported GeckoView (`minSdk = 26`):** All actively security-maintained GeckoView versions (144+) require Android 8.0 (`minSdk 26`). Staying on GeckoView 143 preserves `minSdk 24` for this PoC only, and is **not safe for production** due to EOL status.
2. **Universal APK Bloat:** `684 MiB` universal Debug APK unless ABI splits or Play App Bundles are used.
3. **`configFilePath` Debug-Only Restriction:** GeckoView's YAML preference file applies in debug builds; release builds cannot rely on `configFilePath` for WebRTC/DNS prefs without verifying WebExtension `privacy` API enforcement.
4. **In-Memory PoC Credentials Only:** Passwords in the PoC lab exist only in memory during the lab session (never persisted to Room or disk); production Phase 4C would require an `AndroidKeyStore`-encrypted credential vault.
5. **Unverified `cookieStoreId` Exposure in GeckoView:** Whether GeckoView surfaces `geckoViewSessionContextId` inside `requestDetails.cookieStoreId` or relies primarily on our `tabId` handshake must be confirmed in the PoC Lab telemetry panel on a real device (especially for Service Workers and background fetches where `tabId == -1`).

---

## 9. Physical-Device Verification Checklist (Still Required Before Phase 4C)

Install `app/build/outputs/apk/debug/app-debug.apk` on a physical Android device (e.g., **Redmi Note 14**) connected to a controlled test network with two real proxy servers (**Proxy A**: HTTP with auth; **Proxy B**: SOCKS5 with auth) and execute:

1. **Runtime & Handshake Check:** Open **Settings → Experimental Labs (Phase 4B PoC) → Open Lab → Start A & B**. Record `runtimeStartupMs`, `WebExtension: INSTALLED`, `Native Port: CONNECTED`, `WebRTC Policy`, and whether `tabId` and `cookieStoreId` bind distinctly for Session A and Session B.
2. **Simultaneous Dual-Proxy Egress Check:** Assign Proxy A to Session A and Proxy B to Session B; tap **Load Both URLs** (`https://api.ipify.org?format=json` or your controlled echo endpoint). Verify Session A displays Proxy A's exit IP while Session B simultaneously displays Proxy B's exit IP, and inspect proxy server logs for zero cross-routing.
3. **Cookie & Storage Isolation Check:** In Session A load `https://httpbin.org/cookies/set?ample_poc=sessionA`; in Session B load `https://httpbin.org/cookies/set?ample_poc=sessionB`; then load `https://httpbin.org/cookies` in both. Confirm Session A sees only `sessionA` and Session B sees only `sessionB`, and confirm **Clear Storage** on Session A does not clear Session B's cookies.
4. **Proxy Auth Failure Check:** Enter wrong credentials for Proxy A and load a page. Confirm request cancels cleanly after 2 attempts with a visible error (no infinite `407` loop, no password in telemetry).
5. **Fail-Closed Verification:** Shut down Proxy A (or set an unreachable port) while Proxy B remains live. Load a page in Session A and verify via router/packet capture that **zero** direct packets leave for the destination host and Session A shows a proxy/fail-closed error while Session B continues working.
6. **DNS & WebRTC Leak Check:** Capture local DNS traffic during SOCKS5 navigation in Session B (`remoteDns = ON`) and test WebRTC ICE candidates on a controlled WebRTC leak page in both sessions.
7. **Memory & Stability Check:** Record live PSS and JVM heap MB in the Diagnostics card with both sessions loaded on Redmi Note 14, background the app for 2 minutes under HyperOS, and confirm recovery behavior.

---

## 10. Final Recommendation: **CONDITIONAL GO**

- **Verdict:** **CONDITIONAL GO** (do **not** migrate production browser to GeckoView yet; hold Phase 4C pending physical-device PoC sign-off and two product decisions).
- **Mandatory Conditions to Convert to Full GO for Phase 4C:**
  1. **Physical-Device Verification Passes:** All 7 tests in Section 9 pass on the Redmi Note 14—specifically confirming distinct dual-session exit IPs, fail-closed zero-direct-leak behavior, `tabId`/`cookieStoreId` stability (including redirects/subresources), SOCKS5 remote DNS, WebRTC containment, and acceptable RAM usage.
  2. **Explicit Approval to Raise `minSdk` from `24` to `26`:** Required so production can use a **currently supported, security-patched GeckoView release (`162+`)** instead of EOL GeckoView `143`.
  3. **Explicit Approval of Distribution Footprint:** Accept App Bundle / single-ABI `arm64-v8a` builds (~175 MB uncompressed / ~75–90 MB download delta) rather than a 684 MiB universal APK.
- **If any of conditions 1–3 is rejected:** Switch to **NO-GO on GeckoView** and either accept a clearly labeled **single active app-wide WebView proxy** (Option A from Phase 4A) or keep ProxyEngine deferred.

---

## Phase 4B.1 — Reliability and Security Audit

Phase 4B.1 was executed as a focused reliability, security, and honesty patch strictly inside the isolated experimental GeckoView PoC (`com.example.experimental.geckoview.*`, `assets/experimental_gecko_proxy_ext/*`, experimental tests, and this report). Production `AndroidWebViewBrowserEngine`, Room database, DataStore, WorkManager, Phase 1–3.1 features, `applicationId`, `namespace`, `minSdk = 24`, `targetSdk = 36`, and signing configuration were left completely untouched.

### 1. Problems Found in Phase 4B

1. **Unreliable `about:blank` Content-Script Handshake (`session_probe.js`):**
   - Phase 4B relied on injecting `session_probe.js` into `about:blank` via `content_scripts` with `match_about_blank: true` and `<all_urls>`. In Firefox/GeckoView, top-level `about:blank` carries a null principal and does **not** reliably execute `<all_urls>` content scripts.
   - `manifest.json` also lacked `"nativeMessagingFromContent"`, and the handshake had no single-use nonce verification, no cross-session `tabId` conflict check, no timeout state, and no hard pre-flight navigation gate preventing external loads before binding completed.
2. **Overly Loose `cookieStoreId` Fallback Matching & Unclassified Background Traffic:**
   - `background.js` and `ExperimentalProxyRoutingPolicy` accepted substring matching (`cookieStoreId.includes(contextId)`) and did not explicitly reject generic stores (`""`, `"firefox-default"`, `"firefox-private"`), risking accidental cross-session routing if GeckoView returned shared default cookie stores.
   - Background / Service Worker requests (`tabId < 0`) were not distinctly classified or surfaced in telemetry vs. unmapped tab requests.
3. **Fail-Closed & Disconnect Gaps:**
   - `loadUrl()` permitted external navigation when `boundTabId == null` once the native port was connected, risking requests hitting the network before a session's tab identity was bound.
   - `onNativePortConnected(false)` did not stop active loads, invalidate stale `boundTabId` bindings, block `reload()`, or clarify the real OS/socket boundary (blocking new requests vs. already in-flight TCP/TLS sockets).
   - After proxy authentication failure, subsequent `loadUrl()` / `reload()` calls were not gated in pre-flight until updated credentials were applied.
4. **Overstated Privacy/WebRTC Labels & Incomplete Telemetry Redaction:**
   - `ExperimentalRuntimeDiagnostics` displayed `"YAML Prefs Applied: true"` without clarifying that GeckoView's `configFilePath` is only parsed on debuggable builds and that WebRTC/DNS containment is unverified until packet-captured on hardware.
   - `ExperimentalProxyConfig.redactedSummary()` included proxy usernames (`username@host:port`), `toString()` exposed `username`, and telemetry URLs retained raw query strings, fragments, and embedded `user:pass@` userinfo.

### 2. Fixes Implemented in Phase 4B.1

1. **Deterministic Local Extension Handshake (Replacing `session_probe.js`):**
   - Deleted `app/src/main/assets/experimental_gecko_proxy_ext/session_probe.js` and removed `content_scripts` from `manifest.json` (bumped to `0.2.0`, added `web_accessible_resources: ["handshake.html", "handshake.js"]`).
   - Added privileged local zero-network `handshake.html` + `handshake.js` loaded at `moz-extension://<ext-uuid>/handshake.html?nonce=<nonce>&session=<sessionId>`.
   - `GeckoViewPocEngineImpl` registers a single-use nonce with `background.js` (`register_handshake`), loads the local `moz-extension://` URL inside the target `GeckoSession`, and arms a 5,000 ms timeout (`HandshakeTimeoutScheduler`).
   - `handshake.js` resolves `browser.tabs.getCurrent()` and calls `browser.runtime.sendMessage(...)`; `background.js` verifies the exact single-use nonce, reads trusted `sender.tab.id >= 0`, rejects cross-session `tabId` collisions (`session_handshake_conflict`), binds the session exclusively, and confirms via `session_handshake_confirmed`.
   - Added explicit `ExperimentalHandshakeState` (`UNBOUND`, `PENDING`, `BOUND`, `TIMED_OUT`, `FAILED`) and a **Retry Handshake** recovery button in the PoC Lab UI (`ExperimentalGeckoPocScreen.kt` / `ExperimentalGeckoViewModel.kt`).
2. **Strict Request Mapping & Background/Service Worker Classification:**
   - Removed all substring `cookieStoreId` matching from both `background.js` and `ExperimentalProxyRoutingPolicy.kt`.
   - Explicitly reject generic stores (`""`, `"firefox-default"`, `"firefox-private"`) and allow fallback only on an **exact** unique non-default `cookieStoreId` observed exclusively for one session.
   - Classified requests into `main_frame`, `subresource(...)`, and `background_or_service_worker` (`tabId < 0`), blocking unmapped `tabId < 0` requests fail-closed (`background_request_blocked_fail_closed`) and never silently assigning unknown traffic to Session A or Session B.
3. **Hardened Proxy Auth & Fail-Closed Enforcement:**
   - Enforced `isProxy === true`, exact host/port match, and `MAX_AUTH_ATTEMPTS_PER_REQUEST = 2` in `background.js` and `ExperimentalProxyRoutingPolicy`.
   - Added pre-flight fail-closed gating in `GeckoViewPocEngineImpl.loadUrl()` and `reload()`: external `http://`/`https://` navigation is refused unless `nativePortConnected && handshakeState == BOUND && boundTabId != null`, an enabled valid proxy exists (when fail-closed), and `!authFailed`.
   - On `onNativePortConnected(false)` (`handleRouterDisconnected()`), open sessions receive best-effort `stop()`, bindings transition to `FAILED` (`boundTabId = null`), all new external `loadUrl()` / `reload()` calls are blocked fail-closed, and UI/telemetry explicitly note that already in-flight TCP/TLS sockets cannot be guaranteed to abort instantaneously.
4. **Honest WebRTC/DNS/SOCKS5 Diagnostics & Strict Telemetry Redaction:**
   - Renamed `webRtcConfigFileApplied` → `debugYamlConfigWritten`, initialized `webRtcPolicyStatus = "UNVERIFIED (PENDING)"`, added prominent `LEAK_PROTECTION_DISCLAIMER` in `RuntimeDiagnosticsCard`, labeled SOCKS5 remote DNS as `(unverified)`, and added an inline SOCKS5 auth capability note.
   - Added `sanitizeUrlForTelemetry()` in both `background.js` and `ExperimentalProxyRoutingPolicy.kt` to strip query strings, fragments, and `user:pass@` userinfo (and mask non-HTTP schemes to `scheme://[internal]`).
   - Removed usernames and passwords from `ExperimentalProxyConfig.redactedSummary()` (emits `[auth]` only) and `toString()`, and upgraded `redactSecrets()` to redact passwords, non-trivial usernames, and `Authorization` / `Proxy-Authorization` headers.

### 3. GeckoView 143 API Limitations (Confirmed)

1. **No Public `GeckoSession.getTabId()` API:** Java/Kotlin cannot directly query a `GeckoSession`'s WebExtension `tabId`; the local `moz-extension://` handshake remains required until/unless Mozilla exposes a native tab-ID mapping API.
2. **Background & Service Worker Traffic (`tabId == -1`):** If GeckoView does not populate a session-unique non-default `cookieStoreId` on `tabId == -1` requests, Service Workers, background sync, and detached fetches **cannot** be mapped to Session A vs. Session B and are **blocked fail-closed** in this PoC.
3. **`configFilePath` Is Debug-Only:** `GeckoRuntimeSettings.Builder.configFilePath(...)` is only applied on debuggable Android builds (`android:debuggable="true"`). Release builds cannot rely on YAML preferences for `network.proxy.socks_remote_dns` or `media.peerconnection.*` flags.
4. **SOCKS5 Authentication Scope:** Firefox/GeckoView `proxy.ProxyInfo` supports no-auth and RFC 1929 username/password (`username` + `password` fields) alongside `proxyDNS: true`. It does **not** support SOCKS5 GSSAPI or interactive `webRequest.onAuthRequired` challenges for SOCKS5; physical-device verification against an RFC 1929 SOCKS5 server is still mandatory.
5. **In-Flight Socket Termination Boundary:** Stopping a `GeckoSession` and disconnecting/blocking at the router prevents **new** external requests, but Android/Gecko cannot guarantee instantaneous teardown of already established in-flight TCP/TLS sockets at the exact millisecond the native port drops.
6. **EOL GeckoView Version (`143.0.20251003115653`):** Still pinned solely to preserve `minSdk = 24` during Phase 4B/4B.1; production use still requires raising `minSdk` to `26` and upgrading to a supported GeckoView release.

### 4. Verified vs. Unverified Behavior

| Capability | Status | Evidence / Basis |
| :--- | :---: | :--- |
| Deterministic `moz-extension://` nonce handshake state machine, timeout, retry, & conflict rejection | **Verified (Mocked JVM)** | `GeckoViewPocEngineLifecycleTest` (Robolectric with fake bridge & deterministic timer) |
| Strict exact `tabId` / unique non-default `cookieStoreId` matching & generic store rejection | **Verified (Mocked JVM)** | `ExperimentalProxyRoutingPolicyTest` (10 unit tests) |
| Background (`tabId == -1`) fail-closed classification & blocking policy | **Verified (Mocked JVM)** | `ExperimentalProxyRoutingPolicyTest` |
| Proxy auth `isProxy`, host/port verification, 2-attempt cap, & auth-failure fail-closed gating | **Verified (Mocked JVM)** | `ExperimentalProxyRoutingPolicyTest` + `GeckoViewPocEngineLifecycleTest` |
| Router disconnection (`stop()`, binding invalidation, new navigation/reload blocking) | **Verified (Mocked JVM)** | `GeckoViewPocEngineLifecycleTest` |
| Telemetry URL redaction (query/fragment/userinfo) & credential/header redaction | **Verified (Mocked JVM)** | `ExperimentalProxyRoutingPolicyTest` + `GeckoViewPocEngineLifecycleTest` |
| Existing Phase 1–3.1 production app, Room DB, WebView multi-profile, & cleanup reliability | **Verified (JVM/Robolectric)** | 43 existing unit/Robolectric tests pass unchanged |
| Real `moz-extension://handshake.html` execution & `browser.tabs.getCurrent()` in GeckoView 143 | **UNVERIFIED (Device Required)** | Native `libxul.so` cannot run in JVM Robolectric |
| Simultaneous dual-session distinct exit IPs (Session A → Proxy A, Session B → Proxy B) | **UNVERIFIED (Device Required)** | Requires physical Android device + two live proxies |
| Real RFC 1929 SOCKS5 auth & `proxyDNS: true` (zero local DNS leak) | **UNVERIFIED (Device Required)** | Requires packet capture on physical device + live SOCKS5 server |
| WebRTC `privacy.network.webRTCIPHandlingPolicy` enforcement on debug & release builds | **UNVERIFIED (Device Required)** | Requires WebRTC leak test & packet capture on physical device |
| GeckoView `cookieStoreId` actual runtime values for `geckoViewSessionContextId` & Service Workers | **UNVERIFIED (Device Required)** | Must be observed in live PoC Lab telemetry on device |

### 5. Automated Tests & Actual Results

> **Important Distinction:** All 60 tests below executed under the JVM/Robolectric unit test runner (`./gradlew :app:testDebugUnitTest`). Experimental Phase 4B.1 tests use a mocked `GeckoBackendBridge` and `FakeHandshakeTimeoutScheduler`; they verify Kotlin policy, state transitions, fail-closed gating, and redaction logic—they do **not** execute live GeckoView (`libxul.so`) networking.

#### Command 1: `./gradlew :app:testDebugUnitTest`
- **Result:** `BUILD SUCCESSFUL in 1m 26s` (exit code `0`)
- **Total:** **60 tests executed, 0 failed, 0 errors, 0 skipped** across 13 test suites:
  - **Production Phase 1–3.1 suites (43 tests, 0 failures):**
    - `com.example.AmpleAutoPilotDatabaseTest`: 3 passed
    - `com.example.BrowserTabStateStoreTest`: 3 passed
    - `com.example.BrowserUrlValidatorTest`: 3 passed
    - `com.example.BrowserViewModelTest`: 2 passed
    - `com.example.ExampleRobolectricTest`: 1 passed
    - `com.example.ExampleUnitTest`: 1 passed
    - `com.example.InputValidatorAndEngineTest`: 4 passed
    - `com.example.Phase2DatabaseAndWebViewTest`: 6 passed
    - `com.example.Phase31CleanupReliabilityTest`: 9 passed
    - `com.example.Phase3ProfileIsolationTest`: 9 passed
    - `com.example.SessionsViewModelTest`: 2 passed
  - **Experimental Phase 4B.1 suites (17 tests, 0 failures):**
    - `com.example.experimental.geckoview.ExperimentalProxyRoutingPolicyTest`: 10 passed (slot isolation, proxy validation, exact `tabId`/unique `cookieStoreId`, generic/substring `cookieStoreId` & unknown tab fail-closed, background `tabId == -1` fail-closed, missing/disabled/invalid fail-closed, auth host/port/origin/retry cap, URL query/fragment/userinfo redaction, password/username/header redaction, handshake/sync/YAML builders)
    - `com.example.experimental.geckoview.GeckoViewPocEngineLifecycleTest`: 7 passed (handshake success & simultaneous navigation, handshake timeout & retry recovery, cross-session `tabId` conflict & invalid nonce rejection, pre-flight fail-closed gating before port/handshake/proxy, router disconnection stopping loads & blocking new loads/reloads, proxy auth failure fail-closed blocking + telemetry redaction, isolated storage cleanup & close/shutdown)

#### Command 2: `./gradlew :app:assembleDebug`
- **Result:** `BUILD SUCCESSFUL in 22s` (exit code `0`)
- **Output Artifact:** `app/build/outputs/apk/debug/app-debug.apk`
- **Actual APK Size:** **`717,310,752 bytes`** (**~684.1 MiB** / `685M` in `ls -lh`; universal multi-ABI debug APK containing all 4 GeckoView ABIs).

### 6. Physical-Device Verification Still Required

Before any Phase 4C decision, install `app-debug.apk` on a physical Android device (e.g., Redmi Note 14) with two real proxies (Proxy A: authenticated HTTP/HTTPS; Proxy B: authenticated RFC 1929 SOCKS5) and verify:
1. **Deterministic Local Handshake:** Confirm `moz-extension://<uuid>/handshake.html` loads cleanly in both Session A and Session B, both reach `Handshake: Bound` with distinct non-negative `tabId`s, and tapping **Retry Handshake** recovers cleanly if triggered.
2. **Simultaneous Dual-Proxy Egress & Subresources:** Load IP-echo and multi-subresource pages concurrently in Session A and Session B; verify via server logs and telemetry that Session A exits strictly via Proxy A and Session B exits strictly via Proxy B with zero cross-routing.
3. **Observed `cookieStoreId` & Service Worker Handling:** Inspect telemetry for actual `cookieStoreId` strings emitted by GeckoView 143 and test a Service Worker page to confirm whether `tabId == -1` requests are blocked fail-closed as designed.
4. **Proxy Auth Failure & Recovery:** Supply wrong HTTP proxy credentials and wrong SOCKS5 credentials; confirm clean cancellation after 2 attempts, `authFailed` fail-closed blocking, zero credentials/queries in telemetry, and recovery after applying valid credentials.
5. **Fail-Closed & Disconnect Behavior:** Kill Proxy A and verify via router/packet capture zero direct egress packets while Session B continues operating; also test backgrounding/process suspension behavior.
6. **DNS & WebRTC Packet Capture:** Capture local DNS traffic during SOCKS5 navigation (`remoteDns = ON`) and test WebRTC ICE candidates in both debug and release-like conditions (without `configFilePath`).
7. **Cold Startup & RAM Footprint:** Record real `runtimeStartupMs`, PSS MB, and JVM heap MB with both sessions active on Redmi Note 14.

### 7. Updated Recommendation: **CONDITIONAL GO** (Unchanged Verdict, Higher Technical Readiness)

- **Verdict:** **CONDITIONAL GO** — Phase 4B.1 eliminated the major code-level handshake, routing-guess, fail-closed, and telemetry-leak defects identified during the Phase 4B audit, making the PoC ready for physical-device proxy testing.
- **Do NOT proceed to Phase 4C yet.** Full GO for Phase 4C remains gated on:
  1. Passing all 7 physical-device verification checks above (especially real handshake reliability, dual-proxy egress isolation, SOCKS5 RFC 1929 auth + remote DNS, WebRTC containment without debug YAML, and Redmi Note 14 RAM/stability).
  2. Explicit product sign-off to raise `minSdk` from `24` to `26` to move off EOL GeckoView `143` onto a supported GeckoView release (`162+`).
  3. Explicit distribution sign-off for ABI splits / App Bundle packaging (`~175 MB` per-ABI uncompressed / `~75–90 MB` download delta vs. `684 MiB` universal APK).

