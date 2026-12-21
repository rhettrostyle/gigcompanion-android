# Changelog

All notable changes to **GigCompanion Android** (`app.thegigcompanion.android`) are documented in this file.

## [1.2.2] (Build 17) — 2026-12-21

### Android Auto Coolwalk `ListTemplate` Polish & Readable Pin Labels
- **Map-Free `ListTemplate` Companion (`DriverCompanionScreen.kt`):** Replaced `PlaceListMapTemplate` with `androidx.car.app.model.ListTemplate` (`<= 6` rows) so Android Auto Coolwalk split-screen displays a crisp side panel next to Google Maps with no duplicate map, while keeping Shift status, Offer Preview, Doorstep Pins, and `google.navigation:q=$lat,$lng&mode=d` tap handoffs intact.
- **Car App `ActionStrip` Fix (`ic_car_refresh.xml`):** Kept `"Pins"` as the single custom-titled text action and converted Refresh to an icon-only `CarIcon` action to satisfy the `ListTemplate` `<= 1` custom-titled action constraint.
- **Shortened Doorstep Pin Labels (`AutoCompanionHelper.kt`, `CompanionDetailScreens.kt`):** Replaced raw coordinate keys (e.g., `pinned spot 31 2968 -92 4866`) with concise labels (`Doorstep Pin · X.X mi`, or the pin's custom label/address/note) readable at `800x480` and `1280x720`, backed by expanded unit tests (`29/29` passing).

## [1.2.1] (Build 16) — 2026-12-20

### TWA Location Delegation, Instant Native GPS Handoff & Edge-to-Edge Insets
- **TWA Location Delegation (`GigCompanionDelegationService`):** Added `com.google.androidbrowserhelper:locationdelegation:1.1.2`, registered `.twa.GigCompanionDelegationService` (`TRUSTED_WEB_ACTIVITY_SERVICE`) + translucent `PermissionRequestActivity` and `ADDITIONAL_TRUSTED_ORIGINS` (`https://web.thegigcompanion.app`), added an Android 14–16 BAL permission fast-path preventing `TIMEOUT`, and kept `locationdelegation` classes intact under R8 (`proguard-rules.pro`).
- **Native-to-TWA GPS Handoff (`NativeLocationHelper`, `GigCompanionBridge`, `TwaLauncherActivity`):** Shares `FusedLocationProviderClient` fixes from `MainActivity` directly into the TWA via local-only `#gc_lat=...&gc_lng=...&gc_acc=...` hash fragments and on-demand `gigcompanion://gc-request-gps` custom-scheme refreshes (plus `gcRequestGps` extraCommand).
- **Status-Bar Inset Polish (`MainActivity` & `activity_main.xml`):** Applied `WindowInsetsCompat` (`systemBars() or displayCutout()`) padding to `rootContentContainer` so the `GIGCOMPANION` header clears the Android status bar clock and display cutout on Android 15/16.
- **Unit Tests:** Added `TwaLocationDelegationTest` (7 JUnit tests) verifying BAL fast-path, manifest declarations, `#gc_lat` fragment formatting, safe return URL enforcement, and status-bar inset layout.

## [1.2.0] (Build 15) — 2026-12-20

### Milestone v1.1b — Simple Driver Mode (Zero-Jargon Consumer Polish)
- **`Advanced / Debug` Toggle (OFF by default):** Added persisted `advanced_debug_mode` (`ShiftStateStore`, default `false`) and a clean switch in `MainActivity`. When OFF, hides GPS fix counters, raw lat/lng strings, geohashes, sync bridge, and debug test triggers across `MainActivity`, `DriverCompanionScreen`, and `CompanionDetailScreens`; when ON, reveals all v1.1a diagnostic readouts & test buttons intact.
- **Zero-Typing `"What do you drive?"` Presets:** Added `SimpleVehiclePreset` (**Gas Car**, **Hybrid**, **EV**, **Scooter**) with one-tap buttons in `MainActivity` auto-filling realistic MPG/energy cost, `$0.76/mi` 2026 H2 IRS mileage rate, and target `$/hr`.
- **One-Tap `"Pin This Spot"` Doorstep Memory:** Added one-tap **Pin This Spot** in `MainActivity` and `ShiftDetailScreen` capturing current GPS immediately with optional address/label/notes (`DoorstepPinStore.buildOneTapAddressKey`).
- **Plain-English Copy Pass & Unit Tests:** Replaced technical jargon with clear verdicts (`"Take It — $24/hr"` / `"Pass — $9/hr"`) and friendly prompts, and added JUnit tests in `SimpleDriverModeTest.kt`.

## [1.1.1] (Build 14) — 2026-12-20

### Hands-Free Car-Speaker TTS & `CarAppExtender` Heads-Up Banners (Milestone v1.1a)
- **Car-Speaker TTS Engine (`CarTtsManager`, `CarTtsFormatter`):** Added `TextToSpeech` guidance with `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE` + `CONTENT_TYPE_SPEECH`, transient ducking audio focus (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`) released cleanly via `UtteranceProgressListener`, concise natural templates for offer verdicts & doorstep arrival gate notes, and persistent `tts_enabled` mute toggle (`ShiftStateStore`).
- **`CarAppExtender` Heads-Up Banners (`CarNotificationHelper`, `CarAlertCoordinator`):** Added `IMPORTANCE_HIGH` channel (`gigcompanion_car_alerts`), color-coded `CarAppExtender` alerts (`CarColor.GREEN` / `YELLOW` / `RED`) over Google Maps, `CarPendingIntent` tap & **Navigate** actions, and Android 13+ `POST_NOTIFICATIONS` permission guards.
- **Android Auto, Phone & Geofence Integration:** Added **Test Alert** / **Mute TTS** in `ShiftDetailScreen`, **Read Note** in `DoorstepPinDetailScreen`, **Test Voice & Banner** + **Voice Alerts** toggle in `MainActivity`, ~100m saved-pin arrival geofence announcements in `ShiftLocationService`, bridge offer/pin announcements in `TwaLauncherActivity`, and JUnit coverage (`CarTtsAndAlertsTest`).
- **Release Signing, Signed `.aab` & Play Internal Testing CI:** Added `signingConfigs.release` (`key.properties` local + `KEYSTORE_PATH`/`KEYSTORE_PASSWORD`/`KEY_ALIAS`/`KEY_PASSWORD` CI env fallback) in `app/build.gradle.kts`, verified signed R8-minified `app-release.aab` (`3,341,080` bytes), added Gradle 8.13 wrapper (`./gradlew`), and created `.github/workflows/play-internal.yml` uploading signed `.aab` bundles to the Google Play `internal` track.

## [1.1.0] (Build 13) — 2026-12-20

### Milestone v1.1a — Verified TWA Shell, Background GPS, Doorstep Pin Memory & Android Auto POI Companion
- **Verified Trusted Web Activity (TWA):** Configured `TwaLauncherActivity` + `GigCompanionBridge` wrapping `https://thegigcompanion.app/app` full-screen with Digital Asset Links (`/.well-known/assetlinks.json`), adaptive/legacy `2048x2048` launcher icons, and query-parameter bridge sync (`sync_pin_*`, `sync_earnings`, `sync_net_hr`).
- **Continuous Background Shift GPS:** Implemented `ShiftLocationService` (`FOREGROUND_SERVICE_LOCATION` + `FusedLocationProviderClient`), haversine/geohash calculations (`GeoMath`), and `ShiftStateStore` tracking live miles, earnings, personal net `$/hr`, GPS fix counts, and active offer snapshots across app switches.
- **Exact Doorstep Coordinate Memory (`DoorstepPinStore`):** Added local persistent Doorstep Pin storage aligned with Cloudflare D1 `0003_doorstep_coordinates.sql` (`doorstep_pins` + `GET /api/doorstep-pins`), normalized `address_key` parity, live listeners, and v1.1a sample preview pins.
- **Android Auto `POI` Companion (`PlaceListMapTemplate`):** Polished `DriverCompanionScreen` and `CompanionDetailScreens` (`ShiftDetailScreen`, `DoorstepPinListScreen`, `DoorstepPinDetailScreen`) with `ConstraintManager` row caps, 3-character marker sanitization, color-coded tier/pin markers (`CarColor.GREEN` / `YELLOW` / `RED`), and one-tap native turn-by-turn handoff via `CarContext.startCarApp(Intent(CarContext.ACTION_NAVIGATE, Uri.parse("google.navigation:q=$lat,$lng&mode=d")))` with `geo:`/toast fallback.
- **Testing & Repo Setup:** Added JUnit suites (`GeoMathTest`, `AutoCompanionHelpersTest`), standardized `.gitignore`, bumped `versionCode = 13` / `versionName = "1.1.0"`, and documented build, D1 sync, and versioning workflows.
