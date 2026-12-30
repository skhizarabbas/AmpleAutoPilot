# Ample AutoPilot Mobile — Phase 1 Foundation

**Developer:** Ample Tech  
**Platform:** Android (Kotlin · Jetpack Compose · Material 3 · Min SDK 24 · Target SDK 36)  
**Architecture:** Offline-First MVVM + Clean Architecture (No Mandatory Cloud Backend)

---

## Phase 1 Scope & Honesty Guarantee

Phase 1 delivers the offline-first application foundation, local Room persistence, Jetpack DataStore preferences, WorkManager maintenance scheduling, decoupled engine interfaces, dark-themed telemetry UI, unit/database tests, and CI workflow:

- **Decoupled Engine Boundaries (`com.example.engine`)**: `BrowserEngine` and `ProxyEngine` interfaces are strictly separated from Jetpack Compose UI and ViewModels for future Phase 2+ runtime and VPN/proxy transport integration.
- **No Unimplemented Claims**: Phase 1 does **not** perform proxy isolation, traffic routing, browser fingerprint modification, or automated browser execution. All UI notices and engine status cards accurately report Phase 1 boundaries.
- **Mid-Range Device Optimization**: Built for smooth performance on devices such as the Redmi Note 14 with offline-first SQLite queries, reactive `Flow` scoping (`WhileSubscribed(5000)`), battery-safe 24-hour WorkManager constraints, and a configurable Low-Memory Device Profile in Settings.

---

## Architecture Overview

```text
app/src/main/java/com/example/
├── AmpleAutoPilotApplication.kt    # Initializes manual DI AppContainer & WorkManager sync
├── MainActivity.kt                 # Edge-to-edge dark Material 3 host activity
├── di/AppContainer.kt              # Constructor-injection dependency graph
├── domain/
│   ├── model/                      # Domain entities & InputValidator
│   └── repository/                 # Repository interfaces
├── engine/
│   ├── BrowserEngine.kt            # Decoupled browser runtime interface
│   ├── ProxyEngine.kt              # Decoupled proxy/VPN transport interface
│   └── Phase1EngineStubs.kt        # Honest Phase 1 contract adapters
├── data/
│   ├── local/db/                   # AmpleAutoPilotDatabase (v2), 6 Entities, 6 DAOs, MIGRATION_1_2
│   ├── local/datastore/            # UserPreferencesDataStore
│   ├── mapper/                     # Entity <-> Domain mappers
│   └── repository/                 # Offline Room + DataStore repository implementations
├── work/
│   ├── MaintenanceWorker.kt        # Local ActivityLog retention pruning worker
│   └── MaintenanceScheduler.kt     # Battery-safe WorkManager scheduler
└── ui/
    ├── theme/                      # Dark Obsidian/Cyan/Emerald M3 theme & bundled fonts
    ├── navigation/                 # @Serializable Navigation Compose routes & state restoration
    ├── dashboard/                  # Telemetry dashboard, KPI cards, engine status, activity feed
    ├── sessions/                   # Session CRUD, search, status filters, pinning, saved tabs
    ├── proxies/                    # Local ProxyProfile configuration registry
    ├── automation/                 # WorkManager maintenance + local AutomationSchedule registry
    └── settings/                   # DataStore + Room preferences & device optimization controls
```

---

## Room Database Schema (Version 2)

Six local entities are persisted in `ample_autopilot.db`:
1. `browser_sessions` (`BrowserSessionEntity`)
2. `session_tabs` (`SessionTabEntity` — FK `CASCADE` to `browser_sessions`)
3. `proxy_profiles` (`ProxyProfileEntity`)
4. `automation_schedules` (`AutomationScheduleEntity` — FK `SET_NULL` to `browser_sessions`)
5. `activity_logs` (`ActivityLogEntity`)
6. `app_settings` (`AppSettingsEntity`)

### Migrations
- **`MIGRATION_1_2`** (`DatabaseMigrations.kt`): Non-destructively adds `profile_group` (`TEXT NOT NULL DEFAULT 'Default'`), `is_pinned` (`INTEGER NOT NULL DEFAULT 0`), and `index_browser_sessions_is_pinned` to `browser_sessions`.

---

## Building & Testing

```bash
# Run JVM unit tests and Robolectric Room database + migration tests
./gradlew :app:testDebugUnitTest

# Build Debug APK
./gradlew :app:assembleDebug
```

GitHub Actions automatically runs tests and uploads the Debug APK artifact via `.github/workflows/android-debug-apk.yml`.
