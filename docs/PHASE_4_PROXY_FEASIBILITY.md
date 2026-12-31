# Phase 4A: Proxy Architecture Feasibility Audit

**Project:** Ample AutoPilot Mobile (`skhizarabbas/AmpleAutoPilot`)  
**Developer:** Ample Tech  
**Audit Scope:** Research, repository inspection, official Android/WebKit/browser-engine API evaluation, and architecture recommendation for genuine proxy management—specifically independent proxy routing for multiple simultaneous browser sessions.  
**Implementation Status:** Research & recommendation only. No application code, Gradle configuration, manifest, Room schema, or tests were modified in this phase.

---

## 1. Executive Summary

**Headline Finding:** Android's official `androidx.webkit.ProxyController` API is **strictly process-wide**. Inside Ample AutoPilot's current single-process `WebView` architecture, `ProxyController` **cannot** assign different proxies to simultaneous browser sessions, tabs, or AndroidX WebKit named `Profile` instances. Calling `ProxyController.getInstance().setProxyOverride(...)` immediately rewrites proxy routing for **every** `WebView` and **every** named `Profile` in the app process.

Key conclusions from auditing the existing Phase 1–3.1 codebase alongside official Android, Chromium/AndroidX WebKit, and Mozilla GeckoView documentation:

1. **Single-Process WebView (`Option A`) Cannot Deliver Simultaneous Multi-Session Proxies:** It can only support **one active app-wide WebView proxy at a time**. Furthermore, the current `SafeDownloadHelper` delegates downloads to Android's system `DownloadManager`, which runs in an external OS process and silently bypasses `ProxyController`.
2. **Multi-Process WebView (`Option B`) Is Technically Possible Only on API 28+, With Severe Operational Trade-Offs:** Using static manifest worker processes (`android:process`) with `ProcessGlobalConfig` / `WebView.setDataDirectorySuffix()` isolates `ProxyController` per OS process, but caps concurrent proxy slots statically, breaks below API 28 (the app's `minSdk` is `24`), cannot share Phase 3's single-process `ProfileStore`, and imposes heavy RAM overhead (~120–250 MB per live WebView process) that triggers aggressive background process kills on mid-range devices such as the Redmi Note 14.
3. **Custom Interception / VPN Workarounds (`Option D`) Fail Fundamental Browser Requirements:** `WebViewClient.shouldInterceptRequest()` cannot read HTTP `POST` bodies or intercept WebSockets/WebRTC/Service Workers reliably; Android's `VpnService` operates per-UID rather than per-session inside the same app UID and conflicts with user VPNs.
4. **Mozilla GeckoView (`Option C`) Is the Only Technically Sound Path for True Simultaneous Per-Session Proxies on API 24–36:** Because Ample AutoPilot already separates browser internals behind the `WebBrowserEngine` and `ProxyEngine` contracts, a pluggable GeckoView engine module can combine `GeckoSessionSettings.Builder.contextId` storage containers with a bundled WebExtension using `browser.proxy.onRequest` (including `proxyDNS: true` for SOCKS5 and `webRequest.onAuthRequired` for HTTP/HTTPS proxy auth)—at the trade-off of a larger binary footprint (~45–60 MB per ABI, mitigated via ABI splits / App Bundles).

**Go / No-Go Summary:**
- **NO-GO** on claiming per-session or simultaneous multi-session proxy routing with single-process Android `WebView` + `ProxyController`.
- **CONDITIONAL GO** on a time-boxed **Phase 4B Proof-of-Concept Spike** for **Option C (pluggable GeckoView engine)** if true simultaneous per-session proxies are a mandatory requirement, **OR** on **Option A (explicitly labeled single-active app-wide WebView proxy)** only if the product owner explicitly chooses to defer simultaneous multi-proxy sessions.

---

## 2. Existing Architecture Findings

All conclusions below are grounded directly in the current Phase 1–3.1 repository source code.

### 2.1 Process Configuration, SDK Targets, and Network Security
- **Manifest (`app/src/main/AndroidManifest.xml`):**
  - Runs in a **single default OS process** (`android:name=".AmpleAutoPilotApplication"`). No `android:process` attributes exist on any `Activity`, `Service`, or `Provider`.
  - Declares a single exported `MainActivity` (`android:configChanges="orientation|screenSize|smallestScreenSize|keyboardHidden"`).
  - Requests only two normal install-time permissions: `android.permission.INTERNET` and `android.permission.ACCESS_NETWORK_STATE`.
  - Enforces `android:networkSecurityConfig="@xml/network_security_config"`.
- **Network Security (`app/src/main/res/xml/network_security_config.xml`):**
  - Permits cleartext HTTP (`cleartextTrafficPermitted="true"`) solely so users can navigate explicit `http://` URLs (flagged visually in the UI).
  - Restricts TLS trust anchors exclusively to `<certificates src="system" />`. User-installed or self-signed CA bypasses are prohibited.
- **Build & Dependencies (`app/build.gradle.kts`, `gradle/libs.versions.toml`):**
  - `namespace = "com.example"`, `applicationId = "com.aistudio.ampleautopilot.vqxkrm"`.
  - `minSdk = 24`, `targetSdk = 36`, `compileSdk = 37`.
  - Active libraries: `androidx.webkit:webkit:1.13.0`, Room `2.7.0`, DataStore `1.1.7`, WorkManager `2.10.0`, Compose BOM `2026.06.01`, Navigation Compose `2.8.9`, Coil `2.7.0`. (`okhttp` and `retrofit` are currently commented out.)
- **Application Lifecycle (`AmpleAutoPilotApplication.kt`, `MainActivity.kt`, `AppContainer.kt`):**
  - `AmpleAutoPilotApplication.onCreate()` instantiates a single process-scoped `AppContainer` and syncs WorkManager maintenance. Neither `ProcessGlobalConfig` nor `WebView.setDataDirectorySuffix()` is called.
  - `AppContainer` exposes process-wide singletons: `AmpleAutoPilotDatabase`, `AndroidWebViewBrowserEngine` (as `browserEngine`, `webBrowserEngine`, `browserViewportHost`), and `Phase1ProxyEngineAdapter` (as `proxyEngine`).

### 2.2 WebView Creation, Pool, and Named-Profile Isolation (Phases 2, 3, and 3.1)
- **Bounded LRU Pool (`app/src/main/java/com/example/engine/webview/AndroidWebViewBrowserEngine.kt`):**
  - Manages live `WebView` instances in-process with a bounded LRU cap (**3** live instances on standard memory devices; **1** on low-memory devices via `ActivityManager.isLowRamDevice`).
  - Wraps each `WebView` in a `MutableContextWrapper(appContext)` so the Activity context can be swapped cleanly across recompositions and configuration changes, saving/restoring `WebView` state into `Bundle` snapshots on LRU eviction.
  - Crucially, **all pooled `WebView` instances share the same Android OS process and Chromium network service instance**.
- **AndroidX WebKit Multi-Profile Integration (`WebKitProfileContract.kt`, `AndroidXWebKitProfileBridge.kt`):**
  - Probes `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` at runtime.
  - Assigns each `BrowserSession` a deterministic named profile (`ample_session_<id>`) via `ProfileStore.getInstance().getOrCreateProfile(name)` and binds it via `WebViewCompat.setProfile(webView, name)` prior to any navigation.
  - Uses `Profile.cookieManager` and `Profile.webStorage` for profile-scoped cookie and storage cleanup, with Phase 3.1 verifying boolean callback propagation and guarding Room session deletion against cleanup failure (`SessionsViewModel.deleteSession()`).
  - **Audit Finding:** Named profiles isolate cookies, local storage, IndexedDB, cache, and service worker storage—they do **not** isolate proxy settings.
- **Security Clients & Download Handoff (`WebViewSecurityClients.kt`, `SafeDownloadHelper.kt`):**
  - `WebViewSecurityClients.kt` hardens `WebSettings` (`allowFileAccess = false`, `allowContentAccess = false`, `MIXED_CONTENT_NEVER_ALLOW`, no JS bridges, Safe Browsing on API 26+) and strictly cancels all SSL certificate errors (`handler.cancel()`, never `handler.proceed()`).
  - `SecureAutoPilotWebViewClient` does **not** currently override `onReceivedHttpAuthRequest()`.
  - **Critical Proxy-Leak Finding in `SafeDownloadHelper.kt`:** File downloads are handed off to Android's system `DownloadManager`. `DownloadManager` executes in a completely separate system process (`com.android.providers.downloads`) and **ignores `WebView` `ProxyController` overrides**. Any proxy architecture that keeps `DownloadManager` active would silently leak user download requests over the direct network.

### 2.3 Existing Proxy Contracts and Room Persistence (Room v4)
- **Domain & Room Schema (`BrowserSession.kt`, `AutoPilotEntities.kt`, `AmpleAutoPilotDatabase.kt`):**
  - Database is at **version 4** with verified migrations `MIGRATION_1_2`, `MIGRATION_2_3`, and `MIGRATION_3_4`.
  - `browser_sessions` already stores a nullable indexed `proxy_profile_id: Long?`, alongside `webkit_profile_name`, `storage_mode`, and `active_tab_id`.
  - `proxy_profiles` stores `id`, `name`, `host`, `port`, `protocol` (`HTTP`, `HTTPS`, `SOCKS5`), `username`, `notes`, `is_enabled`, `created_at_millis`, and `updated_at_millis`.
  - **Critical Credential Gap:** `proxy_profiles` intentionally has **no password column** today. Authenticated proxy support will require an encrypted local credential vault backed by Android Keystore rather than plaintext SQLite columns, and passwords must never be written to `ActivityLog` or Logcat.
- **Engine Contract (`ProxyEngine.kt`, `Phase1EngineStubs.kt`, `ProxiesViewModel.kt`):**
  - `ProxyEngine` defines `inspectStatus()`, `validateProfileSyntax(profile)`, `bindProfileToSession(sessionId, profile)`, and `unbindSession(sessionId)`.
  - `Phase1ProxyEngineAdapter` currently performs syntax validation only and returns `EngineResult.NotImplementedInPhase1` on bind/unbind, honestly reporting `supportsIsolation = false` and `supportsFingerprintProtection = false`.
  - `ProxiesViewModel` provides full CRUD persistence for `ProxyProfile` records with honest status messaging.

---

## 3. Official API Findings with Source Links

### 3.1 Proxy Scope Distinction Matrix

| Scope | Android `WebView` / `androidx.webkit` Support? | Official Mechanism / Limitation |
|---|---|---|
| **Per-process proxy configuration** | **Yes** (feature-gated) | `ProxyController.getInstance().setProxyOverride(...)` guarded by `WebViewFeature.PROXY_OVERRIDE`. Affects **every** `WebView` and **every** named `Profile` in that OS process. |
| **Per-WebView proxy configuration** | **No** | Neither `android.webkit.WebView` nor `androidx.webkit.WebViewCompat` provides any per-WebView proxy API. |
| **Per-profile proxy configuration** | **No** | `androidx.webkit.Profile` (verified through `webkit:1.13.0`, `1.14.0`, and `1.15.0`) exposes `getCookieManager()`, `getWebStorage()`, `getGeolocationPermissions()`, `getServiceWorkerController()`, prefetch/prerender APIs, and `getName()`. It has **no** proxy override API. |
| **Per-session proxy configuration** | **No** (in single-process WebView) | Achievable only via (a) dedicated OS worker processes per session slot (`ProcessGlobalConfig` / `setDataDirectorySuffix`) with severe trade-offs, or (b) an alternative engine with per-request/per-context routing (e.g., Mozilla GeckoView). |

### 3.2 Detailed Official API Audit

1. **`androidx.webkit.ProxyController` & `WebViewFeature.PROXY_OVERRIDE`**
   - **Behavior:** `ProxyController.getInstance().setProxyOverride(proxyConfig, executor, listener)` configures a custom proxy override for **all WebViews in the calling application process**. `clearProxyOverride(executor, listener)` reverts to system defaults. Must be checked at runtime via `WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)` (and `WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS` if using reverse bypass).
   - **Official Docs:**
     - [ProxyController — Android Developers](https://developer.android.com/reference/androidx/webkit/ProxyController)
     - [WebViewFeature — Android Developers](https://developer.android.com/reference/androidx/webkit/WebViewFeature)

2. **`androidx.webkit.ProxyConfig` & `ProxyConfig.Builder`**
   - **Behavior:** Defines ordered proxy rules (`addProxyRule(proxyUrl)` / `addProxyRule(proxyUrl, schemeFilter)` using `MATCH_HTTP`, `MATCH_HTTPS`, `MATCH_ALL_SCHEMES`), bypass rules (`addBypassRule`), reverse bypass (`setReverseBypassEnabled`), and optional fallback (`addDirect()`).
   - **Critical Fail-Closed Rule:** Calling `.addDirect()` instructs Chromium to fall back to a **direct connection** if the proxy fails. To enforce fail-closed behavior, **`.addDirect()` must NOT be called** (and implicit local bypass rules should be audited carefully).
   - **Schemes & Auth Limitation:** `ProxyConfig` passes rule strings (`http://`, `https://`, `socks://`/`socks4://`/`socks5://` depending on underlying Chromium WebView build) to Chromium's proxy service, but **`ProxyConfig` does not accept embedded `username:password` credentials**. HTTP/HTTPS proxy authentication challenges (`407 Proxy Authentication Required`) are surfaced via `WebViewClient.onReceivedHttpAuthRequest()`, whereas **authenticated SOCKS5 (`RFC 1929`) is not natively supported by Chromium's `net::ProxyConfig` / WebView auth handler** without an intermediate local forwarding proxy.
   - **Official Docs:**
     - [ProxyConfig — Android Developers](https://developer.android.com/reference/androidx/webkit/ProxyConfig)
     - [ProxyConfig.Builder — Android Developers](https://developer.android.com/reference/androidx/webkit/ProxyConfig.Builder)

3. **`WebView.setDataDirectorySuffix()` & `androidx.webkit.ProcessGlobalConfig`**
   - **Behavior:** Starting on Android 9 (API 28), multiple OS processes in the same app are prohibited from sharing a single `WebView` data directory. Each non-default process using `WebView` must call `WebView.setDataDirectorySuffix(suffix)` (API 28+) or `ProcessGlobalConfig.setDataDirectorySuffix(context, suffix)` + `ProcessGlobalConfig.apply(config)` (guarded by `WebViewFeature.isStartupFeatureSupported(context, WebViewFeature.STARTUP_FEATURE_SET_DATA_DIRECTORY_SUFFIX)`) **once per process before any `WebView` class is loaded**.
   - **Key Consequence:** Separate processes get separate data directories (cookies/storage) **and** independent `ProxyController` instances, **but** Android requires process names to be statically declared in `AndroidManifest.xml`, and API 24–27 devices lack `WebView.setDataDirectorySuffix()`.
   - **Official Docs:**
     - [WebView.setDataDirectorySuffix — Android Developers](https://developer.android.com/reference/android/webkit/WebView#setDataDirectorySuffix(java.lang.String))
     - [ProcessGlobalConfig — Android Developers](https://developer.android.com/reference/androidx/webkit/ProcessGlobalConfig)
     - [WebView Data Directory Behavior Change (Android 9) — Android Developers](https://developer.android.com/about/versions/pie/android-9.0-changes-28#web-data-dirs)

4. **`androidx.webkit.Profile` & `androidx.webkit.ProfileStore`**
   - **Behavior:** Provides single-process storage isolation (`MULTI_PROFILE`) for cookies, web storage, geolocation permissions, service workers, and prefetch/prerender caches. Verified in AndroidX WebKit `1.13.0` (installed in this repo) as well as release notes for `1.14.0` and `1.15.0`: **no per-profile proxy override API exists**.
   - **Official Docs:**
     - [Profile — Android Developers](https://developer.android.com/reference/androidx/webkit/Profile)
     - [ProfileStore — Android Developers](https://developer.android.com/reference/androidx/webkit/ProfileStore)
     - [AndroidX WebKit Releases — Android Developers](https://developer.android.com/jetpack/androidx/releases/webkit)

5. **`WebViewClient.onReceivedHttpAuthRequest()` & `shouldInterceptRequest()`**
   - **`onReceivedHttpAuthRequest`:** Receives HTTP `401` origin challenges and HTTP `407` proxy challenges, providing `HttpAuthHandler.proceed(username, password)` or `cancel()`. Note: the callback signature `(view, handler, host, realm)` does not include an explicit `isProxy` boolean parameter; matching against the active proxy host/port requires careful validation so origin servers cannot trick the client into sending proxy credentials to a third-party host.
   - **`shouldInterceptRequest`:** `WebResourceRequest` exposes URL, method, and headers, **but does NOT expose HTTP `POST`/`PUT` request bodies** and does not intercept WebSockets or WebRTC traffic.
   - **Official Docs:**
     - [WebViewClient — Android Developers](https://developer.android.com/reference/android/webkit/WebViewClient)
     - [WebResourceRequest — Android Developers](https://developer.android.com/reference/android/webkit/WebResourceRequest)

6. **`android.net.VpnService`**
   - **Behavior:** Creates a device-level TUN interface routing IP packets. Can filter by app package/UID (`addAllowedApplication`), but **cannot distinguish traffic originating from Session A vs. Session B inside the same app UID**. Only one active `VpnService` is allowed per Android device, meaning enabling it disconnects any user VPN.
   - **Official Docs:**
     - [VpnService — Android Developers](https://developer.android.com/reference/android/net/VpnService)

7. **Mozilla GeckoView & WebExtensions `proxy` API (Option C)**
   - **Behavior:**
     - `GeckoSessionSettings.Builder.contextId(String)` partitions cookies, local storage, IndexedDB, and cache per session container inside a single runtime.
     - Bundled built-in WebExtensions installed via `GeckoRuntime.webExtensionController` can register `browser.proxy.onRequest.addListener(...)`, returning a `proxy.ProxyInfo` object per request—supporting `http`, `https`, `socks` (SOCKS5), `socks4`, `username`/`password` (for SOCKS), and **`proxyDNS: true`** (remote DNS resolution via SOCKS to prevent local DNS leaks).
     - HTTP/HTTPS proxy authentication (`407`) is handled via `browser.webRequest.onAuthRequired` (which explicitly provides `details.isProxy`).
     - WebRTC proxy containment can be controlled via Gecko runtime preferences (`media.peerconnection.ice.proxy_only_if_behind_proxy` or disabling WebRTC peer connections where policy requires).
   - **Official Docs:**
     - [GeckoSessionSettings.Builder — Mozilla GeckoView JavaDoc](https://mozilla.github.io/geckoview/javadoc/mozilla-central/org/mozilla/geckoview/GeckoSessionSettings.Builder.html)
     - [proxy.onRequest — MDN WebExtensions](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/proxy/onRequest)
     - [proxy.ProxyInfo — MDN WebExtensions](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/proxy/ProxyInfo)
     - [webRequest.onAuthRequired — MDN WebExtensions](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/webRequest/onAuthRequired)

---

## 4. Architecture Options Comparison

### Evaluated Options
- **Option A:** Single-process `WebView` + `ProxyController`
- **Option B:** Multi-process `WebView` + `ProcessGlobalConfig` / `setDataDirectorySuffix` + per-process `ProxyController` (fixed worker processes + IPC)
- **Option C:** Pluggable Alternative Browser Engine (**Mozilla GeckoView**) behind `WebBrowserEngine` + built-in WebExtension `proxy.onRequest`
- **Option D:** Custom Networking / Proxy Layer:
  - **D1:** `WebViewClient.shouldInterceptRequest` + custom HTTP client (e.g., OkHttp)
  - **D2:** In-process local loopback HTTP/SOCKS forwarder
  - **D3:** Android `VpnService` local TUN router

| Evaluation Dimension | Option A: Single-Process WebView + `ProxyController` | Option B: Multi-Process WebView Slots (`setDataDirectorySuffix` + `ProxyController`) | Option C: Pluggable Mozilla GeckoView + WebExtension `proxy.onRequest` | Option D1: `shouldInterceptRequest` + Custom HTTP Client | Option D2: Local Loopback Forwarder (with Single-Process WebView) | Option D3: Android `VpnService` |
|---|---|---|---|---|---|---|
| **1. Simultaneous multi-session different proxies** | **No.** Process-wide only; switching proxy changes all open sessions simultaneously. | **Partial (Fixed Slots).** Only up to the static count of manifest-declared processes (e.g., 2–4). Cannot scale dynamically. | **Yes.** Per-request dynamic routing keyed by session/container/tab inside one engine runtime. | **Broken.** Breaks web apps (no POST body, no WebSockets, broken redirects/cookies). | **No (alone).** WebView still sends all sessions to the same `ProxyController` endpoint with no session ID. *(Useful only as a SOCKS5 auth helper inside A/B.)* | **No.** `VpnService` filters by OS UID, not by session inside the same app process. |
| **2. Cookie & storage isolation** | Preserves Phase 3/3.1 WebKit `ProfileStore` isolation. | Process-level data directory isolation (`setDataDirectorySuffix`), **incompatible** with reusing Phase 3 single-process `ProfileStore` across arbitrary slots. | Strong container isolation via `GeckoSessionSettings.contextId` + Gecko `StorageController`. | Breaks WebView cookie jar sync on redirects/fetch unless fragile manual header syncing is added. | Preserves Phase 3 `ProfileStore` (same WebView). | Preserves Phase 3 `ProfileStore`, but no per-session network separation. |
| **3. Process-recreation survival** | Good. App restores session & re-applies single `ProxyController` override before loading. | Fragile. Slot-to-session remapping across OS process death + Room/DataStore IPC synchronization is error-prone. | Good. Room restores sessions/proxies; `GeckoRuntime` re-registers WebExtension & routing table before tab load. | Poor; brittle state restoration. | Requires restarting local loopback server and re-binding `ProxyController` before any load. | Requires foreground service + VPN re-establishment; OS or another VPN app can revoke it anytime. |
| **4. Navigation, redirects, HTTPS, downloads** | Navigation/redirects/HTTPS work natively; **`DownloadManager` bypasses proxy** (must replace with proxy-aware downloader). | Same as A per slot, plus cross-process UI hosting (`Activity` switching or `SurfaceControlViewHost`) breaks seamless single-Activity Compose UX. | Full native browser rendering, redirects, HTTPS, HTTP/2/3, WebSockets, and proxy-routed Gecko downloads. | **Severe breakage:** loses `POST` payloads, breaks WebSockets, Service Workers, streaming media, and HSTS/redirect semantics. | Same as A; adds localhost socket hop latency and proxy-aware download requirement. | Captures TCP/UDP packets (including downloads if app-owned), but cannot route per session. |
| **5. Authentication support & limitations** | HTTP/HTTPS via `onReceivedHttpAuthRequest` (must guard host matching to avoid credential leakage to origin servers). **SOCKS5 auth unsupported natively** in WebView `ProxyConfig`. | Same limitations as A per worker process; credentials must cross IPC securely (never via Intent extras/Disk). | **Strong:** `webRequest.onAuthRequired` (explicit `isProxy` flag) for HTTP/HTTPS; native `username`/`password` in `ProxyInfo` for SOCKS5. | Custom client can auth HTTP/SOCKS, but fails on basic web compatibility (see row 4). | **Can bridge SOCKS5 auth** for WebView by exposing unauthenticated local HTTP/SOCKS listener that authenticates upstream (still cannot do multi-session in single process). | Must implement full userspace TCP/IP stack (`tun2socks`) + upstream proxy auth; still cannot isolate sessions. |
| **6. Memory & CPU overhead (Redmi Note 14 focus)** | **Low.** Keeps existing 1–3 WebView LRU pool (~80–160 MB typical). | **Very High / Dangerous.** Each WebView process loads its own Chromium stack (~120–250 MB each); 3–4 processes easily exceed 600 MB–1 GB and trigger HyperOS/MIUI LMK kills on Redmi Note 14. | **Moderate–High (Single Runtime).** One Gecko runtime + content process (~180–300 MB baseline, manageable on 6–8 GB Redmi Note 14 with LRU session suspension). Adds ~45–60 MB/ABI to APK. | Moderate CPU/RAM, but unusable due to broken web semantics. | Low overhead (+5–15 MB for lightweight local forwarder). | Moderate–High CPU (userspace packet tunneling + battery drain + persistent foreground notification). |
| **7. Android version compatibility (`minSdk 24`–`36`)** | API 24–36 (requires runtime `WebViewFeature.PROXY_OVERRIDE` check; modern Play-updated WebView supports it on API 24+). | **Fails `minSdk 24`:** `WebView.setDataDirectorySuffix()` requires **API 28+**; API 24–27 cannot safely run multi-process WebView. | Supports API 24–36 (GeckoView ships its own self-contained engine independent of vendor System WebView version). | API 24–36, but fundamentally broken on all versions. | API 24–36 (subject to `PROXY_OVERRIDE` support). | API 24–36, but disrupts user's system VPN and requires explicit VPN permission dialog + Play policy scrutiny. |
| **8. Implementation complexity** | **Low–Medium** (if scoped strictly to single active app-wide proxy + Keystore + proxy-aware downloader). | **Very High** (manifest worker slots, AIDL/Binder IPC, multi-process Room/DataStore locks, cross-process UI navigation, process-slot eviction). | **High** (GeckoView dependency, `GeckoViewBrowserEngine` implementing `WebBrowserEngine`, bundled WebExtension bridge, ABI splits). | High effort for a permanently broken browser. | Medium (only as an auth bridge helper, not a standalone multi-session solution). | Very High (native `tun2socks`, foreground service lifecycle, DNS tunneling) and still fails multi-session isolation. |
| **9. Risks to Phase 1–3.1 architecture** | **Low.** Minimal impact on Room/Navigation/Phase 3.1 `ProfileStore`. | **Very High.** Undermines single-process `AppContainer`, breaks single-Activity Compose tab/session switching, complicates Room multi-process invalidation, and replaces Phase 3 `ProfileStore` model. | **Low–Medium (Isolated).** Phase 1–3.1 cleanly abstracted `WebBrowserEngine` & `ProxyEngine`, so GeckoView can be added as an optional/pluggable engine without deleting or breaking `AndroidWebViewBrowserEngine`. | High (requires invasive JS injection & `@JavascriptInterface`, violating Phase 2 security hardening). | Low if used strictly as an optional auth bridge; dangerous if misrepresented as multi-session isolation. | High (adds VPN permission, foreground service, Play policy surface, conflicts with offline-first clean design). |

---

## 5. Confirmed Capabilities vs. Unverified Assumptions

To prevent architectural mistakes or false security claims, every technical statement is classified strictly below.

### 5.1 Confirmed Capabilities (Backed by Official Docs or Inspected Repository Source)
- **Confirmed:** `androidx.webkit.ProxyController` applies proxy overrides across **all `WebView` instances in the OS process**, regardless of `WebViewCompat.setProfile()`.
- **Confirmed:** `androidx.webkit.Profile` (through `webkit:1.15.0`) provides storage isolation (`cookieManager`, `webStorage`, etc.) and **does not** expose any per-profile proxy API.
- **Confirmed:** `WebView.setDataDirectorySuffix()` is restricted to **Android 9 (API 28)+**, while Ample AutoPilot targets `minSdk = 24`.
- **Confirmed:** `WebViewClient.shouldInterceptRequest()` receives `WebResourceRequest` **without** `POST`/`PUT` request bodies and cannot transparently proxy WebSockets or WebRTC.
- **Confirmed:** Android's `VpnService` routes at the OS/app-UID packet layer and cannot distinguish two browser sessions running under the same app UID; only one VPN can be active device-wide.
- **Confirmed:** The existing `SafeDownloadHelper.kt` delegates downloads to Android's system `DownloadManager`, which runs outside the app process and will bypass `WebView` `ProxyController` overrides.
- **Confirmed:** The existing `SecureAutoPilotWebViewClient` cancels all SSL errors (`handler.cancel()`) and `network_security_config.xml` trusts system CAs only.
- **Confirmed:** `proxy_profiles` in Room v4 stores `protocol` (`HTTP`, `HTTPS`, `SOCKS5`) and `username`, with no password column yet.
- **Confirmed:** Mozilla GeckoView supports `GeckoSessionSettings.Builder.contextId` for storage partitioning and bundled WebExtensions exposing `browser.proxy.onRequest` (`ProxyInfo` with `http`, `https`, `socks`, `socks4`, `username`, `password`, and `proxyDNS: true`) and `browser.webRequest.onAuthRequired` (`isProxy`).

### 5.2 Unverified Assumptions Requiring Physical-Device PoC Testing (Phase 4B)
The following behaviors **must not be assumed** and must be verified experimentally on a physical Android device (e.g., Redmi Note 14) before any production claim is made:

1. **GeckoView `cookieStoreId` / `tabId` Mapping Fidelity on Android:** Official MDN docs note container/tab metadata differences between Desktop Firefox and GeckoView on Android. A Phase 4B spike must experimentally verify whether `requestDetails.cookieStoreId` or `requestDetails.tabId` reliably maps every subresource, redirect, fetch, Service Worker, and WebSocket request back to the exact `GeckoSession` / `contextId` on Android.
2. **GeckoView WebRTC ICE/UDP Containment on Android:** Whether setting Gecko runtime preferences (`media.peerconnection.ice.proxy_only_if_behind_proxy` or disabling `media.peerconnection.enabled` when a proxy is active) completely eliminates local/ISP IP leakage over STUN/TURN UDP on physical hardware.
3. **GeckoView Memory Stability on Redmi Note 14 (HyperOS/MIUI):** Measured PSS/RSS memory usage with 1, 3, and 5 active/suspended `GeckoSession`s under realistic pages, and behavior after HyperOS background memory pressure.
4. **WebView `ProxyController` Behavior Across Devices (if Option A is considered):**
   - Exact behavior of `socks://` / `socks5://` rules across OEM WebView builds on API 24–36 (including whether DNS resolves locally or remotely for SOCKS5 in Chromium WebView).
   - Whether `ProxyController.setProxyOverride(...)` without `.addDirect()` reliably fails closed (returns proxy error instead of silently falling back to direct network) across target WebView versions, including for `localhost` / IP literal edge cases.
   - Whether Chromium WebView's internal HTTP proxy auth cache leaks cached `407` credentials across named `Profile`s or retains credentials after `clearProxyOverride()`.
   - Whether WebView WebRTC traffic bypasses `ProxyController` on physical devices (widely reported in Chromium WebView; must be treated as a **likely leak** unless proven otherwise).
5. **Proxy-Aware Download Streaming:** Exact handling of authenticated redirects, `Content-Disposition` filenames, and `MediaStore` writes when replacing `DownloadManager` with an in-app proxy-routed downloader.

---

## 6. Recommended Architecture

### Primary Recommendation (For True Simultaneous Per-Session Independent Proxies): **Option C — Pluggable Mozilla GeckoView Engine Behind `WebBrowserEngine`**

If Ample AutoPilot's Phase 4 goal is **genuine, independent proxy routing for multiple simultaneous browser sessions** across `minSdk = 24` to `targetSdk = 36` on mid-range Android hardware (Redmi Note 14):

1. **Preserve Phase 1–3.1 Completely:** Keep `AndroidWebViewBrowserEngine` intact behind the existing `WebBrowserEngine` interface and keep Room v4 entities, DAOs, migrations, DataStore, and Compose UI decoupled from engine internals.
2. **Introduce a Pluggable Engine Module (`GeckoViewBrowserEngine`)** implementing `WebBrowserEngine` + `BrowserViewportHost`:
   - Each `BrowserSession` maps deterministically to a unique Gecko `contextId` (`ample_session_<id>`), preserving true cookie/storage/cache isolation.
   - A bundled, signed-in-APK built-in WebExtension registers `browser.proxy.onRequest` and `browser.webRequest.onAuthRequired` and communicates with Kotlin via GeckoView's native messaging port (`WebExtension.Port`).
   - Every session's active `ProxyProfile` (including `HTTP`, `HTTPS`, and `SOCKS5` with `proxyDNS: true` and strict fail-closed routing) is pushed to the extension routing table before any tab loads.
   - Unreachable proxies, missing credentials, or unmapped proxied sessions return a fail-closed cancellation/error rather than `{ type: "direct" }`.
   - WebRTC policy is locked down for proxied sessions (proxy-only ICE or disabled `RTCPeerConnection` when proxy mode is active) to prevent UDP IP leaks.
   - Downloads for proxied sessions execute through Gecko/in-app proxy-routed streams rather than Android's system `DownloadManager`.
3. **Encrypted Credential Vault (`AndroidKeyStore`):**
   - Keep `proxy_profiles` free of plaintext passwords; store proxy passwords encrypted via Android Keystore (`AES/GCM/NoPadding`) keyed by `proxyProfileId`, persisted in encrypted binary form (e.g., DataStore/file encrypted with Keystore key) and deleted atomically whenever a `ProxyProfile` is deleted.
4. **Binary Size Mitigation:**
   - Use Android App Bundle (`.aab`) or ABI-specific APK splits (`arm64-v8a`, `armeabi-v7a`) so users only download the single native ABI for their device (~45–60 MB delta instead of ~150+ MB fat APK).

### Pragmatic Alternative (ONLY If Product Scope Explicitly Drops Simultaneous Multi-Session Proxies): **Option A — Single Active App-Wide WebView Proxy**

If a ~45–60 MB binary size increase (GeckoView) is unacceptable and the product owner explicitly agrees to **defer simultaneous multi-session proxy routing**:
- Implement **Option A** (`ProxyController` + `WebViewFeature.PROXY_OVERRIDE`) strictly as a **Single Active App-Wide Proxy Mode**:
  - Only **one** proxy profile can be active for the browser runtime at any time.
  - The UI must explicitly disclose: *"App-Wide WebView Proxy — all open sessions share this proxy route; WebRTC traffic is not guaranteed to follow WebView proxy rules."*
  - Replace `SafeDownloadHelper`'s `DownloadManager` handoff with a proxy-aware in-app downloader whenever the proxy is active.
  - Enforce fail-closed behavior (never call `.addDirect()`), validate `onReceivedHttpAuthRequest()` strictly against the configured proxy host, and explicitly label SOCKS5 authentication as unsupported unless paired with a vetted local auth-forwarding bridge.
- **Never** market Option A as per-session proxy isolation.

### Why Options B and D Are Not Recommended
- **Option B (Multi-Process WebView)** fails `minSdk = 24` (requires API 28+), caps concurrent sessions to static manifest slots, breaks single-process `ProfileStore` reuse and seamless Compose UI hosting, and risks severe RAM exhaustion / LMK termination on Redmi Note 14.
- **Option D1 (`shouldInterceptRequest`)** permanently breaks modern web compatibility (`POST` bodies, WebSockets, Service Workers, streaming).
- **Option D3 (`VpnService`)** cannot distinguish sessions inside one app UID, breaks user VPNs, and adds unnecessary OS permission and Play policy burden.

---

## 7. Staged Implementation Roadmap

### Stage 1 — Phase 4B: Time-Boxed Proof-of-Concept Spike (Gate Before Full Build)
- **Goal:** Empirically validate the unverified assumptions in Section 5.2 on a physical Redmi Note 14 before touching production UI or Room schemas.
- **Deliverables:**
  - Isolated experimental PoC branch/spike validating:
    1. Two simultaneous sessions routed through two distinct real test proxies (e.g., HTTP proxy A + SOCKS5 proxy B) verifying distinct observed exit IPs.
    2. Exact `cookieStoreId` / `tabId` mapping for main frames, subresources, XHR/fetch, redirects, and WebSockets in GeckoView.
    3. HTTP `407` auth (`webRequest.onAuthRequired` with `isProxy == true`) and SOCKS5 `username`/`password` + `proxyDNS: true`.
    4. Fail-closed verification (shut down proxy server → navigation fails with explicit proxy error; zero direct-network packets observed).
    5. WebRTC leak test (`RTCPeerConnection` ICE candidates) and DNS leak test.
    6. Measured Redmi Note 14 RAM usage (PSS/RSS) and single-ABI APK size.
- **Exit Gate:** Proceed to Phase 4C only if all 6 PoC checks pass documented thresholds.

### Stage 2 — Phase 4C: Security Vault, Domain Contracts & Fail-Closed `ProxyEngine`
- **Goal:** Build the engine-agnostic proxy control plane and secure credential storage.
- **Deliverables:**
  - `ProxyCredentialVault` backed by `AndroidKeyStore` (`AES/GCM/NoPadding`), with atomic cleanup on profile delete and zero logging of secrets.
  - Extend `ProxyProfile` metadata (Room migration `MIGRATION_4_5`, preserving all existing v4 data) for non-secret flags (`hasCredentials`, `proxyDnsEnabled`, `failClosed`, `lastVerificationStatus`, `lastVerifiedAtMillis`).
  - Concrete `ProxyEngine` implementation replacing `Phase1ProxyEngineAdapter` with real runtime capability probing, strict fail-closed routing state machine, and explicit error types (unreachable, auth rejected, TLS error, unsupported scheme).

### Stage 3 — Phase 4D: Engine Integration, Proxy-Aware Downloads & Honest UI
- **Goal:** Connect `ProxyEngine` to the browser runtime and eliminate proxy bypass paths.
- **Deliverables:**
  - Wire chosen browser engine behind `WebBrowserEngine` (preserving Phase 1–3.1 WebView tests & contracts).
  - Replace `SafeDownloadHelper`'s direct `DownloadManager` handoff with a proxy-routed in-app download pipeline writing safely to `MediaStore` whenever a proxy is active.
  - Update Sessions, Proxies, and Browser screens with:
    - Clear proxy binding controls per session (or global selector if Option A was chosen).
    - Live proxy status indicator (Connected / Auth Required / Proxy Error / Direct) and explicit fail-closed error banners.
    - Explicit capability disclosures (honestly stating what is and is not isolated).

### Stage 4 — Phase 4E: Verification, Leak Audit & Release Hardening
- **Goal:** Prove correctness, zero regressions to Phase 1–3.1, and resistance to leaks.
- **Deliverables:**
  - Unit tests & Robolectric tests for `ProxyCredentialVault` contract, Room `MIGRATION_4_5`, fail-closed state transitions, auth host-matching rules, and session deletion cleanup.
  - Physical-device verification report (Redmi Note 14 + API 24–27 check) covering IP isolation, DNS leak tests, WebRTC containment, invalid TLS rejection, download proxy verification, and process-death recovery.

---

## 8. Risks, Limitations, and Testing Requirements

### 8.1 Security & Privacy Invariants (Non-Negotiable)
1. **Encrypted Credential Storage Only:** Proxy passwords must be encrypted using Android Keystore (`AES/GCM/NoPadding`)—never stored in plaintext Room columns, DataStore preferences, Intent extras, crash logs, `ActivityLog`, or Logcat.
2. **Strict HTTPS / TLS Verification:** End-to-end TLS certificate validation must remain strictly enforced (`handler.cancel()` on SSL errors; system CA trust anchors only). HTTPS traffic over HTTP/HTTPS proxies must use standard `CONNECT` tunneling—never install custom MITM CAs or disable hostname verification.
3. **Fail-Closed Proxy Enforcement:** When a session has an assigned proxy, if the proxy is unreachable, rejects credentials, or the runtime fails to apply the rule, **navigation must be blocked with a clear, actionable proxy error**. Silent fallback to a direct connection (`addDirect()` or `{ type: "direct" }`) is strictly forbidden.
4. **Proxy Auth Isolation & Host Verification:** Credentials must only be supplied for actual proxy authentication challenges (`407` / matching active proxy host+port), never leaked to arbitrary origin servers issuing HTTP `401` challenges, and never shared across sessions with different proxy profiles.
5. **DNS Leak Prevention:** HTTP/HTTPS proxies resolve target hostnames remotely during `CONNECT`/request forwarding; SOCKS5 proxies **must** resolve DNS remotely (`proxyDNS: true` in GeckoView) rather than resolving locally via Android's `DnsResolver` before dialing.
6. **WebRTC UDP/ICE Leak Prevention:** WebRTC STUN/TURN UDP packets can bypass HTTP/SOCKS proxies and expose local or ISP IP addresses. Under Option C, enforce proxy-only ICE or disable WebRTC for proxied sessions. Under Option A, WebView provides no reliable API to force WebRTC through `ProxyController`; this must be disclosed prominently as an unmitigated limitation (or WebRTC blocked via policy if unsupported).
7. **Download Leak Prevention:** System `DownloadManager` must not be invoked for proxied sessions; all downloads must flow through the session's active proxy tunnel or be explicitly blocked with user notice.
8. **No False Fingerprint Claims:** Proxy routing isolates network egress IP (and, when configured properly, DNS)—it does **not** constitute browser fingerprint protection. Existing UI disclosures (`supportsFingerprintProtection = false`) must remain honest.

### 8.2 Operational Risks & Limitations
- **APK Size (Option C):** Bundling GeckoView adds ~45–60 MB per ABI. Mitigation: ship ABI splits / Play App Bundles.
- **Memory & HyperOS Process Management (Redmi Note 14):** Mid-range OEM ROMs aggressively kill heavy background processes. Mitigation: retain bounded LRU active-tab/session suspension and test under real memory pressure.
- **WebView Ecosystem Fragmentation (Option A/B):** Proxy features depend on the device's installed System WebView/Trichrome version, requiring runtime `WebViewFeature` probes and graceful degradation.

### 8.3 Mandatory Testing Requirements (Before Shipping Any Phase 4 Code)
- **Automated JVM / Robolectric Tests:**
  - `ProxyProfile` validation (IPv4, IPv6, hostname, port bounds `1..65535`, scheme normalization).
  - Room `MIGRATION_4_5` preserving existing Phase 1–3.1 sessions, tabs, and proxy profiles.
  - Fail-closed engine state machine tests (verify navigation is rejected—never routed direct—when proxy apply fails or proxy is unset on a proxy-required session).
  - Credential redaction tests asserting passwords never appear in `ActivityLog`, exception messages, or UI error strings.
  - Regression run of all existing Phase 1–3.1 tests (43+ tests).
- **Physical-Device Test Matrix (Redmi Note 14 + API 24–27 check):**
  - Controlled local proxy lab (e.g., `mitmproxy`/`3proxy`/`dante` in standard forward mode without CA trust):
    1. **Dual-Session Egress Verification:** Session 1 → Proxy A, Session 2 → Proxy B simultaneously; verify each session hits only its assigned proxy log and reports its assigned exit IP.
    2. **Fail-Closed Verification:** Stop Proxy A while Session 1 loads a page; inspect device/router logs to confirm **zero** direct connections to destination host and visible proxy error UI.
    3. **Authentication Tests:** Valid HTTP `407` credentials, wrong HTTP `407` credentials (no infinite retry loop), valid SOCKS5 credentials, and origin `401` challenge (verify proxy credentials are **not** sent to origin server).
    4. **TLS Integrity Test:** Navigate to an invalid/self-signed HTTPS endpoint through the proxy; confirm strict rejection (`handler.cancel()` / Gecko cert error) with no bypass option.
    5. **DNS & WebRTC Leak Tests:** Capture DNS queries on local network during SOCKS5 navigation and run WebRTC ICE candidate check in proxied session.
    6. **Download Proxy Test:** Trigger file download inside a proxied session and verify the download request appears in the proxy server log (zero direct requests).
    7. **Cross-Session Storage Isolation Regression:** Confirm cookies/localStorage remain completely isolated between Session 1 and Session 2 after process death and recreation.

---

## 9. Clear Go / No-Go Recommendation

| Architecture Path | Decision | Rationale & Conditions |
|---|---|---|
| **Single-process WebView + `ProxyController` claimed as per-session / simultaneous multi-proxy** | **NO-GO** | Technically impossible: `ProxyController` is strictly process-wide across all `WebView`s and named `Profile`s. Claiming per-session isolation would be factually false and cause cross-session IP leakage. |
| **Option D1 (`shouldInterceptRequest`) & Option D3 (`VpnService`)** | **NO-GO** | D1 breaks `POST` bodies, WebSockets, and modern sites. D3 operates per-UID (cannot separate sessions in one app) and conflicts with user VPNs. |
| **Option B (Multi-process WebView slots)** | **NO-GO** | Incompatible with `minSdk = 24` (requires API 28+), statically capped session slots, breaks single-process `ProfileStore`, and creates unacceptable RAM/LMK risk on Redmi Note 14. |
| **Option C (Pluggable Mozilla GeckoView engine behind `WebBrowserEngine`)** | **CONDITIONAL GO (to Phase 4B PoC Spike)** | **Recommended path** if simultaneous independent per-session proxies are required. Proceed **only** with a time-boxed Phase 4B physical-device spike first to confirm `cookieStoreId`/`tabId` routing fidelity, WebRTC/DNS containment, Redmi Note 14 RAM, and acceptable ABI-split binary size before committing to full Phase 4C–4E implementation. |
| **Option A (Single-process WebView + `ProxyController` as Single Active App-Wide Proxy)** | **CONDITIONAL GO (Scope-Reduced Fallback Only)** | Viable **only** if the product owner explicitly chooses to defer simultaneous multi-session proxy routing to avoid GeckoView's ~45–60 MB binary footprint. Requires strict fail-closed enforcement, Keystore credential vault, replacement of `DownloadManager`, and explicit UI disclosure that one proxy is shared across all open sessions. |

**Recommended Immediate Next Action:** Confirm with the product owner whether Phase 4 must deliver **true simultaneous multi-session independent proxies** (→ proceed to **Phase 4B GeckoView PoC Spike**) or accept a **single active app-wide proxy** with minimal binary size (→ proceed to **Phase 4B Single-Proxy WebView PoC**).
