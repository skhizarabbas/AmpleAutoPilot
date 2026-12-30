# Ample AutoPilot Mobile — Phase 2 (Real Browser Runtime & Session Management)

**Developer:** Ample Tech  
**Platform:** Android (Kotlin · Jetpack Compose · Material 3 · Min SDK 24 · Target SDK 36)  
**Architecture:** Offline-First MVVM + Clean Architecture (No Mandatory Cloud Backend)

---

## What's Implemented

### Phase 1 Foundation (Preserved)
- Dark-themed Obsidian/Cyan/Emerald telemetry dashboard and 5-tab adaptive navigation (`Dashboard`, `Sessions`, `Proxies`, `Automation`, `Settings`) with state restoration.
- Offline-first Room persistence across all 6 entities (`BrowserSession`, `SessionTab`, `ProxyProfile`, `AutomationSchedule`, `ActivityLog`, `AppSettings`).
- Jetpack DataStore user preferences and battery-safe 24h WorkManager log-pruning maintenance.
- Decoupled `BrowserEngine` and `ProxyEngine` contracts (`ProxyEngine` remains Phase 1 configuration registry only).

### Phase 2 Browser Runtime & Tabs
- **Decoupled Android WebView Engine (`com.example.engine.webview.AndroidWebViewBrowserEngine`)**:
  - Real HTTP/HTTPS website rendering embedded via `AndroidBrowserViewportHost` (zero `WebView`/`WebSettings` coupling inside ViewModels or Compose screens).
  - Pure-Kotlin `BrowserUrlValidator` normalizing valid HTTP/HTTPS/about:blank URLs and blocking unsafe schemes (`javascript:`, `file:`, `content:`, `data:`, `intent:`).
  - Back, forward, reload, stop, page loading progress, live page title & URL tracking, and Android system Back handling.
  - Hardened security defaults: strict SSL error cancellation (`handler.cancel()`—never bypassed), `setWebContentsDebuggingEnabled(BuildConfig.DEBUG)`, zero JavaScript bridges (`addJavascriptInterface`), blocked file/content/mixed-content access, and user-confirmed safe downloads via Android `DownloadManager`.
  - Memory-leak-free lifecycle: `MutableContextWrapper(applicationContext)` prevents `Activity` retention, bounded LRU live-WebView pool (3 in standard mode, 1 in Low-Memory Mode) with `Bundle` state save/restore for mid-range devices (e.g., Redmi Note 14).
- **Tabs & Session Persistence (Room v3 via `MIGRATION_2_3`)**:
  - Create tabs, switch tabs via bottom sheet, close individual tabs (auto-selecting adjacent tab), and close all tabs with confirmation dialog.
  - Persists active tab (`active_tab_id`), session recency (`last_opened_at_millis`), and tab URL/title/navigation metadata (`can_go_back`, `can_go_forward`, `last_visited_at_millis`) across process recreation.
- **Profile Storage & Isolation Transparency**:
  - Full architectural evaluation documented in [`docs/PROFILE_ISOLATION_RESEARCH.md`](docs/PROFILE_ISOLATION_RESEARCH.md).
  - Honestly reports `Shared Process Storage` (`supportsIsolation = false`) and provides a real **Clear Shared Cookies & Site Data** action.

---

## Room Database Migrations

1. **`MIGRATION_1_2`** (Phase 1): Adds `profile_group`, `is_pinned`, and `index_browser_sessions_is_pinned` to `browser_sessions`.
2. **`MIGRATION_2_3`** (Phase 2): Adds `active_tab_id` and `last_opened_at_millis` to `browser_sessions`, plus `can_go_back`, `can_go_forward`, and `last_visited_at_millis` to `session_tabs`.

---

## Building & Testing

```bash
# Run all JVM unit tests and Robolectric Room migration + WebView tests
./gradlew :app:testDebugUnitTest

# Build Debug APK
./gradlew :app:assembleDebug
```

GitHub Actions automatically runs tests and uploads the Debug APK via `.github/workflows/android-debug-apk.yml`.
