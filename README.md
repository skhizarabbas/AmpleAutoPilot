# Ample AutoPilot Mobile — Phase 3 (True Browser Profile Isolation)

**Developer:** Ample Tech  
**Platform:** Android (Kotlin · Jetpack Compose · Material 3 · Min SDK 24 · Target SDK 36)  
**Architecture:** Offline-First MVVM + Clean Architecture (No Mandatory Cloud Backend)

---

## What's Implemented

### Phase 1 Foundation (Preserved)
- Dark-themed Obsidian/Cyan/Emerald telemetry dashboard and 5-tab adaptive navigation (`Dashboard`, `Sessions`, `Proxies`, `Automation`, `Settings`) with state restoration.
- Offline-first Room persistence across all 6 entities (`BrowserSession`, `SessionTab`, `ProxyProfile`, `AutomationSchedule`, `ActivityLog`, `AppSettings`).
- Jetpack DataStore user preferences and battery-safe 24h WorkManager log-pruning maintenance.
- Decoupled `BrowserEngine` and `ProxyEngine` contracts (`ProxyEngine` remains interface-only configuration registry).

### Phase 2 Browser Runtime & Tabs (Preserved)
- **Decoupled Android WebView Engine (`com.example.engine.webview.AndroidWebViewBrowserEngine`)**:
  - Real HTTP/HTTPS website rendering embedded via `AndroidBrowserViewportHost` (zero `WebView`/`WebSettings` coupling inside ViewModels or Compose screens).
  - Pure-Kotlin `BrowserUrlValidator` normalizing valid HTTP/HTTPS/`about:blank` URLs and blocking unsafe schemes (`javascript:`, `file:`, `content:`, `data:`, `intent:`).
  - Back, forward, reload, stop, page loading progress, live page title & URL tracking, and Android system Back handling.
  - Hardened security defaults: strict SSL error cancellation (`handler.cancel()`—never bypassed), `setWebContentsDebuggingEnabled(BuildConfig.DEBUG)`, zero JavaScript bridges (`addJavascriptInterface`), blocked file/content/mixed-content access, and user-confirmed safe downloads via Android `DownloadManager`.
  - Memory-leak-free lifecycle: `MutableContextWrapper(applicationContext)` prevents `Activity` retention, bounded LRU live-WebView pool (3 in standard mode, 1 in Low-Memory Mode) with `Bundle` state save/restore for mid-range devices (e.g., Redmi Note 14).

### Phase 3 True Browser Profile Isolation
- **Official AndroidX WebKit Multi-Profile API (`androidx.webkit:webkit:1.13.0`)**:
  - Runtime capability probe via `WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)` behind `WebKitProfileBridge` / `AndroidXWebKitProfileBridge`.
  - Deterministic, non-default profile ID per session (`ample_session_<id>`) persisted in Room (`MIGRATION_3_4`, schema v4).
  - Strict API ordering: `WebViewCompat.setProfile(webView, profileName)` is invoked immediately after `WebView` construction and **before** settings, clients, `restoreState()`, or `loadUrl()`, including whenever a tab is evicted by the bounded LRU pool and recreated.
  - All tabs within one session share that session's WebKit `Profile`; different sessions use distinct `Profile` containers.
  - Per-profile cleanup via `Profile.getCookieManager()` and `Profile.getWebStorage()`—never accidentally invoking default-profile `CookieManager.getInstance()` or `WebStorage.getInstance()` for isolated profiles.
  - Safe deletion guard: blocks `ProfileStore.deleteProfile()` while any WebViews bound to the profile remain active, releasing and destroying them first on confirmed session deletion.
- **Honest Fallback & UI Transparency**:
  - On devices without `MULTI_PROFILE`, reports `supportsIsolation = false`, `SHARED_PROCESS_WEBVIEW`, and displays `Shared Storage` (never `Isolated` or `Protected`), with explicit user confirmation before clearing shared data across all sessions.
  - Clearly distinguishes storage isolation (cookies, `localStorage`, IndexedDB, web cache) from out-of-scope network/proxy routing and browser fingerprint protection.
  - Architecture & platform analysis documented in [`docs/PROFILE_ISOLATION_RESEARCH.md`](docs/PROFILE_ISOLATION_RESEARCH.md).

---

## Room Database Migrations

1. **`MIGRATION_1_2`** (Phase 1): Adds `profile_group`, `is_pinned`, and `index_browser_sessions_is_pinned` to `browser_sessions`.
2. **`MIGRATION_2_3`** (Phase 2): Adds `active_tab_id` and `last_opened_at_millis` to `browser_sessions`, plus `can_go_back`, `can_go_forward`, and `last_visited_at_millis` to `session_tabs`.
3. **`MIGRATION_3_4`** (Phase 3): Adds `webkit_profile_name` and `storage_mode` to `browser_sessions` and backfills `ample_session_<id>` for all existing sessions without losing data.

---

## Building & Testing

```bash
# Run all JVM unit tests and Robolectric Room migration + WebView + Phase 3 profile tests
./gradlew :app:testDebugUnitTest

# Build Debug APK
./gradlew :app:assembleDebug
```

GitHub Actions automatically runs tests and uploads the Debug APK via `.github/workflows/android-debug-apk.yml`.
