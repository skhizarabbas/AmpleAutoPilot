# Phase 2C — Android Browser Profile Storage & Isolation Research

**Project:** Ample AutoPilot Mobile (Ample Tech)  
**Scope:** Architectural evaluation of Android WebView storage isolation vs. alternative browser engines before implementing isolated profiles in Phase 3+.

---

## 1. Executive Summary

In Phase 2, Ample AutoPilot implements a genuine Android WebView browser runtime (`AndroidWebViewBrowserEngine`) behind the decoupled `BrowserEngine` / `WebBrowserEngine` contract.

**Critical Finding:** Creating multiple `android.webkit.WebView` instances inside a single Android application process **does NOT isolate cookies, `localStorage`, IndexedDB, HTTP caches, or Service Workers**. All `BrowserSession` workspaces running in the default WebView runtime share the same process-wide `CookieManager` and `WebStorage` singletons.

Accordingly, Ample AutoPilot **never** displays an `"Isolated"` or `"Protected"` badge in Phase 2. Instead, `EngineStatus` explicitly reports:
- `supportsIsolation = false`
- `supportsFingerprintProtection = false`
- `storageModel = ProfileStorageModel.SHARED_PROCESS_WEBVIEW`

---

## 2. Detailed Android Platform Evaluation

### 2.1 Android WebView Data Directory & Process Restrictions
- Since Android 9 (API 28), Chromium-based Android WebView enforces a strict one-process-per-data-directory lock. Attempting to access the default WebView data directory from two OS processes simultaneously throws `RuntimeException: Using WebView from more than one process at once with the same data directory is not supported`.
- Every app process owns a single default WebView data directory under `/data/data/<applicationId>/app_webview/`.

### 2.2 `WebView.setDataDirectorySuffix(String)` Requirements & Limits
- Introduced in API 28 (Android 9). Not available on API 24–27 (`minSdk = 24`).
- Must be called **once per process** inside `Application.onCreate()` **before** any class touches `WebView`, `CookieManager`, `WebStorage`, or `WebSettings`.
- Once initialized, the suffix **cannot be changed** for the lifetime of that OS process.
- Implication: Switching profiles inside one process cannot use `setDataDirectorySuffix` dynamically. Using it for simultaneous profiles requires pre-declaring dedicated Android manifest processes (`android:process=":profile_1"`, `:profile_2`, etc.).

### 2.3 `CookieManager` Behavior
- `CookieManager.getInstance()` returns a **process-wide singleton** bound to the process's active WebView profile/data directory.
- Cookies set in Session A's `WebView` are immediately visible to Session B's `WebView` in the same process.
- Calling `CookieManager.getInstance().removeAllCookies()` clears cookies for **all** tabs and sessions sharing that process.

### 2.4 `WebStorage` Behavior
- `WebStorage.getInstance()` (managing HTML5 `localStorage`, `sessionStorage` backing, WebSQL/IndexedDB origins) is likewise a **process-wide singleton** in standard Android WebView.
- Separate `WebView` instances visiting the same origin read and write the same `localStorage` and IndexedDB store.

### 2.5 Process Lifecycle & Profile Ownership
- Android's Low Memory Killer (`lmkd`) aggressively terminates background processes on mid-range devices (such as the Redmi Note 14 with 6–8 GB RAM).
- Running multiple separate `:profile_N` WebView processes multiplies native Chromium renderer overhead (~120–250 MB RAM per active process), causing rapid background process kills and poor UX if more than 2–3 profiles are open simultaneously.

### 2.6 Are Simultaneous Independent Profiles Technically Achievable?
Yes, **but NOT with vanilla single-process `android.webkit.WebView`**. Three valid architectural paths exist:

| Option | Mechanism | Min Support | Storage Isolation | Simultaneous Profiles | RAM / APK Impact | Proxy Isolation |
|---|---|---|---|---|---|---|
| **A. `androidx.webkit.ProfileStore` (`MULTI_PROFILE`)** | Named WebView profiles via `WebViewCompat.setProfile(webView, name)` | Android System WebView 119+ (runtime feature check via `WebViewFeature.isFeatureSupported(MULTI_PROFILE)`) | Separate cookies, `localStorage`, IndexedDB, cache per named profile | Yes (in-process, dynamic) | Very low APK size (+200 KB), low RAM overhead | Not built-in (requires `ProxyController` / future transport) |
| **B. Multi-Process WebView (`:profile_N` + `setDataDirectorySuffix`)** | Fixed pool of manifest-declared Activity/Service processes | API 28+ (unavailable on API 24–27) | Separate OS data directory per process | Fixed max N slots (e.g., 2–4) | High RAM per slot; complex Compose Activity handoff | Still requires process-scoped proxy config |
| **C. Mozilla GeckoView (`GeckoRuntime` + `GeckoSession` + `contextId`)** | Embedded Gecko engine with first-class contextual storage partitions | API 24+ (uniform across all Android versions!) | True per-`contextId` cookie jar, `localStorage`, cache, storage | Yes (dynamic, unlimited) | High APK size (+45–60 MB per ABI), medium RAM | Strong extensibility for custom networking / future phases |

---

## 3. Recommended Path for Phase 3+

1. **Near-Term (Phase 3A — Low APK Footprint, Mid-Range Friendly):**
   - Integrate `androidx.webkit:webkit` and implement a `MultiProfileWebViewEngine : WebBrowserEngine` behind the existing `BrowserEngine` contract.
   - At runtime, probe `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)`:
     - When supported (WebView 119+, present on modern devices including Redmi Note 14): bind each `BrowserSession` to a dedicated named `Profile` via `ProfileStore.getInstance().getOrCreateProfile("session_${session.id}")` and report `storageModel = ProfileStorageModel.ISOLATED_CONTAINER` and `supportsIsolation = true` (storage-only, still explicitly distinguishing storage isolation from network/proxy isolation!).
     - When unsupported (older WebView / API 24–27 without updated WebView): transparently fall back to `SHARED_PROCESS_WEBVIEW` and keep `supportsIsolation = false`.
2. **Long-Term (Full Cross-Version & Custom Transport Isolation):**
   - Introduce an optional **GeckoView** engine module implementing the exact same `WebBrowserEngine` interface—possible without modifying a single Jetpack Compose screen thanks to the decoupled engine boundary established in Phase 1 and Phase 2.

---

## 4. Phase 3 Implementation Status (`androidx.webkit:webkit:1.13.0`)

Phase 3 implements **Option A (`androidx.webkit.ProfileStore` / `WebViewFeature.MULTI_PROFILE`)** behind `WebKitProfileBridge` and `AndroidWebViewBrowserEngine`:

- **Runtime Capability Check:** Probes `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` at runtime (never assumes API level guarantees support).
- **Stable Profile Naming:** Persists `webkit_profile_name = "ample_session_<id>"` in Room (`MIGRATION_3_4`, schema v4), strictly rejecting the reserved `"Default"` Chromium profile.
- **Strict API Ordering:** Invokes `WebViewCompat.setProfile(webView, profileName)` immediately after `WebView` construction and **before** settings configuration, clients, `restoreState()`, or `loadUrl()`, including after bounded LRU eviction and recreation.
- **Profile-Scoped Cleanup & Safe Deletion:** Uses `Profile.getCookieManager()` and `Profile.getWebStorage()` exclusively for isolated profiles; blocks `ProfileStore.deleteProfile()` if active WebViews remain bound to that profile (releasing/destroying them first on confirmed session deletion).
- **Honest Fallback:** When `MULTI_PROFILE` is unsupported, reports `supportsIsolation = false` and `SHARED_PROCESS_WEBVIEW` (`Shared Storage` badge), keeps the app fully usable, and never deletes shared cookies when removing a single session.

### Scope of Isolation in Phase 3

| Storage / Capability | Isolated in Phase 3 (when `MULTI_PROFILE` supported)? | Notes |
|---|---|---|
| Cookies (`Profile.getCookieManager()`) | **Yes** | Per-profile cookie jar |
| `localStorage` & `sessionStorage` | **Yes** | Partitioned via `Profile.getWebStorage()` |
| IndexedDB & CacheStorage / Service Worker storage | **Yes** | Partitioned inside each WebKit `Profile` directory |
| HTTP disk cache | **Yes** | Scoped per WebKit `Profile` |
| IP Address / Proxy Routing | **No** | `ProxyEngine` remains interface-only |
| Device / Browser Fingerprint | **No** | Standard Android System WebView environment |
| Process Memory Isolation | **No** | Profiles run in-process for mid-range RAM efficiency |

