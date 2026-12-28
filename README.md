# GigCompanion Android (`app.thegigcompanion.android`)

Native Android Kotlin companion for **GigCompanion** ([thegigcompanion.app](https://thegigcompanion.app)), targeting **API 36 (Android 16)** with **Min SDK 26**.

## Overview
- **Full-Screen Trusted Web Activity (TWA):** Wraps `https://thegigcompanion.app/app` via `TwaLauncherActivity` with Digital Asset Links (`/.well-known/assetlinks.json`) verification and `GigCompanionBridge` deep-link hooks aligned with `window.gigCompanionBridge.onShiftStateChange(...)`.
- **Background Shift GPS (`ForegroundService`):** Continuous IRS mileage tracking via `ShiftLocationService` (`FOREGROUND_SERVICE_LOCATION` + `FusedLocationProviderClient`), haversine distance deltas (`GeoMath`), and local persistence (`ShiftStateStore`) that stays active when switching to DoorDash, Uber Eats, or Google Maps.
- **Doorstep Coordinate Memory (`DoorstepPinStore`):** Local persistent store aligned with the Cloudflare D1 `doorstep_pins` schema (`0003_doorstep_coordinates.sql` / `GET /api/doorstep-pins`) with live change listeners and optional cloud sync.
- **Google Maps Info Card:** A floating card over Google Maps on the phone with the current stop, notes, pay, and quick buttons (`FloatingMapsCardManager`, wording in `MapsCardContent.kt`).
- **Android Auto Information Panel (`PaneTemplate`):** Current stop and notes, or the dash so far, with no map of its own (`DriverCompanionScreen`, `TripScreen`), one-tap turn-by-turn handoff via `google.navigation:q=<lat>,<lng>&mode=d`, hands-free car-speaker **TTS** with transient audio ducking (`CarTtsManager`), and color-accented `CarAppExtender` heads-up banners over Google Maps (`CarNotificationHelper`).
- **Read-Only v1.3 Offer Capture & Floating Offer Overlay (`feat/v1.3-auto-capture`):** Isolated read-only parsers for DoorDash, Uber Eats, Instacart, Grubhub, and Walmart Spark (`GigScreenReaderService` with `canPerformGestures="false"` and `isAccessibilityTool` unset + `GigNotificationListenerService`), DoorDash order-completion summary reconciliation, canonical `OfferEvaluator`, and non-blocking click-through `FloatingOfferOverlayManager` gated on `isShiftActive == true`.
- **StackPilot (Pro · Unlocked for Beta):** With stacked DoorDash orders, reads the task list the driver opened and suggests a better stop order, only if every drop-off keeps a 5-minute buffer (`capture/stackpilot/`). Advice only. Addresses and deadlines never leave the phone.
- **Store Wait Timer:** Times each pickup from the driver's Arrived at store and Confirm pickup taps, with GPS as backup in every supported app. Saved with the order (`storeDwellSec`), and on the phone for StackPilot (`stack_pilot.db`).
- **Shared Store Waits:** Sends each wait or shopping speed under a random ID, and looks up one nearby store at a time (`SharedStoreWaits.kt`). Used on the offer card, for a busy store alert on arrival, and by StackPilot. One switch turns it off.
- **Gate Check:** At a drop-off with no gate code, silently shows the driver's own saved codes nearby (`SavedGateCodes.kt`).
- **In-App Feedback / Issue Reporting:** Native Photo Picker (`PickVisualMedia`, zero broad storage permissions) feedback dialog in `MainActivity` wired to `POST https://thegigcompanion.app/api/feedback` (`FeedbackClient`).

## Repository Structure & Key Files
- `app/src/main/AndroidManifest.xml` — Permissions (`FOREGROUND_SERVICE_LOCATION`), TWA App Links, and `CarAppService` (`androidx.car.app.category.IOT`) declaration.
- `app/src/main/java/app/thegigcompanion/android/MainActivity.kt` — Simple Driver Mode launcher by default (one-tap **Pin This Spot**, 4-choice **"What do you drive?"** presets, Voice toggle) with all v1.1a GPS diagnostics & test controls tucked cleanly behind an **Advanced / Debug** switch (OFF by default).
- `app/src/main/java/app/thegigcompanion/android/twa/TwaLauncherActivity.kt` & `GigCompanionBridge.kt` — Verified TWA host and bridge query-parameter ingestion (`sync_pin_*`, `sync_earnings`, `sync_net_hr`).
- `app/src/main/java/app/thegigcompanion/android/location/ShiftLocationService.kt`, `ShiftStateStore.kt`, `GeoMath.kt` — Foreground GPS tracking service, haversine/geohash math, `SimpleVehiclePreset` defaults, `advanced_debug_mode`, and persistent shift + active offer state.
- `app/src/main/java/app/thegigcompanion/android/tax/MileageRateConfig.kt` — Only place for standard mileage rates, keyed by `country_code` and tax year (web mirror: `gigcompanion` `web/src/config/irsMileageRates.ts`).
- `app/src/main/java/app/thegigcompanion/android/data/DoorstepPinStore.kt` — Local/D1-aligned Doorstep Pin store and normalized `address_key` matcher (supporting zero-typing one-tap pins).
- `app/src/main/java/app/thegigcompanion/android/auto/DriverCompanionScreen.kt` — Primary Android Auto `PaneTemplate` showing the dash so far, plus `TripScreen` for the current stop. Row wording lives in `CarScreenContent.kt`.
- `app/src/main/java/app/thegigcompanion/android/auto/CompanionDetailScreens.kt` & `AutoCompanionHelper.kt` — `ShiftDetailScreen` (`PaneTemplate`), `DoorstepPinListScreen` (`ListTemplate`), `DoorstepPinDetailScreen` (`PaneTemplate`), tier/pin color mapping, `ConstraintManager` row caps, and `CarContext.startCarApp` navigation helpers.
- `app/src/main/java/app/thegigcompanion/android/auto/CarTtsManager.kt`, `CarTtsFormatter.kt` & `CarNotificationHelper.kt` — Navigation-guidance car-speaker TTS with `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`, persistent `tts_enabled` mute toggle, and `IMPORTANCE_HIGH` `CarAppExtender` heads-up banners (`gigcompanion_car_alerts`).
- `app/src/main/java/app/thegigcompanion/android/feedback/FeedbackClient.kt` — Permission-free native Photo Picker (`PickVisualMedia`) multipart feedback uploader targeting `POST https://thegigcompanion.app/api/feedback`.
- `app/src/main/java/app/thegigcompanion/capture/` — Read-only 5-app offer & DoorDash completion parsers (`parsers/`), `OfferStateTracker`, `OfferEvaluator`, `PinCaptureCoordinator`, `GigScreenReaderService`, `GigNotificationListenerService`, and `overlay/` (`OfferOverlayMapper`, `FloatingOfferOverlayManager`).
- `app/src/main/java/app/thegigcompanion/permissions/FeaturePermissionRegistry.kt` — **Single Source of Truth Permission Registry** (`DEFAULT_SPECS`: Location, Accessibility, Notification Access, Display Over Other Apps) driving both live ON/OFF Settings rows (`gigcompanion://gc-permissions`) and the full **Rerun Initial Setup** walkthrough (`gigcompanion://gc-rerun-setup`).
- `app/src/test/java/app/thegigcompanion/` — 15 JUnit unit test suites (`75/75` tests passing via `.\gradlew.bat testDebugUnitTest`), covering Auto helpers, TTS/alerts, Simple Driver Mode, feedback client, GPS/TWA delegation, single-source Permission Registry & Rerun Initial Setup, all 5 parsers, DoorDash completion summaries, Pin-on-Shutter, and OfferEvaluator/Overlay/Play-Policy manifest verification.

## Single Source of Truth Permission Registry & Onboarding Sync Rule (Enforce on All Future Features)
- **Every future Android permission-requiring feature MUST be added to `FeaturePermissionRegistry.DEFAULT_SPECS`** (`app/src/main/java/app/thegigcompanion/permissions/FeaturePermissionRegistry.kt`) rather than hardcoding standalone prompts or Settings rows.
- **Permanent Onboarding Sync Rule:** Whenever a new feature requires an **OS permission**, **navigation / Android Auto setting**, or **initial user preference**, the first-time onboarding / initial setup flow (`app/src/main/java/app/thegigcompanion/android/AndroidOnboardingFlow.kt` + `FeaturePermissionRegistry.DEFAULT_SPECS` and the web `OnboardingWizard.tsx`) **MUST be updated in the same PR**.
- Adding a new `FeaturePermissionSpec` to `DEFAULT_SPECS` automatically surfaces it in:
  1. **In-App & Native Settings** (`SettingsDrawer` → **Auto-Capture & Permissions** → `gigcompanion://gc-permissions` → `CompanionSettingsActivity` live ON/OFF controls), and
  2. **Rerun Initial Setup** (`gigcompanion://gc-rerun-setup` & native `Rerun phone setup` button), which clears prior `dismissed` flags and walks through the 4-step `AndroidOnboardingFlow` (`RESTRICTED_SETTINGS` [sideloaded Android 13+ only] → `OVERLAY_AND_ACCESSIBILITY` → `LOCATION_AND_BATTERY` → `IN_APP_SETTINGS_HANDOFF`) while keeping manual Offer Check and Doorstep Pins 100% functional if skipped.

## Prerequisites & Mandatory Build / Deploy Command
- **JDK 21** (for Gradle 8.13; Java 17 bytecode target) and **Android SDK Platform 36** (`local.properties` sets `sdk.dir`).
- **Mandatory OneDrive & R2 Beta Build/Deploy Command (Windows PowerShell):**
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\scripts\build-and-deploy-onedrive.ps1
  ```
  Automatically increments `versionCode` by `+1` in `app/build.gradle.kts`, syncs cross-repo versions (`npm run version:sync`), runs `.\gradlew.bat testDebugUnitTest assembleDebug`, moves previous root `.apk` files into `C:\Users\rhett\OneDrive\GigCompanion-Builds\Archive\`, copies `GigCompanion-v<versionName>-b<versionCode>-debug.apk` to the OneDrive root, rotates/uploads Cloudflare R2 `gigcompanion-builds` (`latest/` -> `archive/`) for `https://thegigcompanion.app/download`, and optionally posts a Discord release embed if `$env:DISCORD_BUILDS_WEBHOOK_URL` is set (keep distinct from the bot's polling channel to avoid duplicate posts).
- Run standalone unit tests or signed Play release `.aab`:
  ```bash
  ./gradlew clean testDebugUnitTest assembleDebug
  ./gradlew bundleRelease
  ```
  *(On Windows PowerShell with JDK 21: set `JAVA_HOME` to JDK 21 and run `.\gradlew.bat clean testDebugUnitTest assembleDebug` or `.\gradlew.bat bundleRelease`.)*
- Output artifacts (gitignored):
  - Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
  - Signed Release AAB: `app/build/outputs/bundle/release/app-release.aab` (requires local gitignored `key.properties` or CI env vars `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`)
- Automated Play Internal Testing CI: `.github/workflows/play-internal.yml` runs `./gradlew testDebugUnitTest bundleRelease` on `workflow_dispatch` or `v*` tags and uploads `app-release.aab` to the Google Play `internal` track using repository secrets (`UPLOAD_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON`).
- Sideload onto a connected Android device:
  ```bash
  adb install -r app/build/outputs/apk/debug/app-debug.apk
  ```
- Test Android Auto on Google's **Desktop Head Unit (DHU)**. In a real car, install from Google Play (Internal Testing or Internal App Sharing): the **Unknown sources** option [does not apply](https://developer.android.com/training/cars/testing) to Car App Library apps like this one.

## Pairing With the Web / Cloudflare Worker Repo (`~/gigcompanion`)
1. **Digital Asset Links:** Keep the signing keystore's SHA-256 fingerprint synced with `ANDROID_SHA256_CERT_FINGERPRINTS` in `~/gigcompanion/wrangler.jsonc` and `~/gigcompanion/web/public/.well-known/assetlinks.json`.
2. **Cloudflare D1 Doorstep Pins:** `DoorstepPinStore` mirrors `migrations/0003_doorstep_coordinates.sql` (`doorstep_pins`) and `GET/POST/DELETE /api/doorstep-pins` (`worker/doorstepPins.ts`) with identical `address_key` normalization.
3. **Beta APK Hosting (`/download`):** Run `.\scripts\build-and-deploy-onedrive.ps1` to archive old builds and publish the new versioned APK to OneDrive and Cloudflare R2 `gigcompanion-builds` (`latest/` & `archive/`), served at `https://thegigcompanion.app/download`.

## Simple Driver Mode Convention (Enforce on All Future Builds)
- **`advanced_debug_mode = false` is the default UX** in `ShiftStateStore` (`SharedPreferences`) across `MainActivity` and all Android Auto screens (`DriverCompanionScreen`, `CompanionDetailScreens`).
- **Plain-English, Zero-Setup Driver UI:** Every new native or Android Auto feature must ship with concise, glanceable driver copy (`"Take It — $24/hr"` / `"Pass — $9/hr"`, one-tap `"Pin This Spot"`, smart vehicle presets) and zero required manual setup.
- **Gate All Diagnostics Behind `Settings → Advanced / Debug`:** Keep parser logs, raw `lat/lng` coordinates, geohashes, GPS fix counters, confidence scores, sync bridge actions, and voice/banner test triggers hidden unless `advanced_debug_mode` is toggled ON.

## Versioning & Release Sync (Single Release Rule)
- **Shared Semantic Version:** Web/PWA (`~/gigcompanion/package.json`, `~/gigcompanion/web/package.json`, and the in-app Settings badge) and Android (`app/build.gradle.kts` `versionName`) share the **exact same semantic version** (currently `1.3.0`).
- **Monotonic `versionCode`:** Android `versionCode` increments by **`+1`** for every Play or internal/OneDrive build (currently `18`) so upgrades install cleanly without `INSTALL_FAILED_VERSION_DOWNGRADE`.
- **Update Both Repos Together:** Before every build or deployment, run the single bump script in `~/gigcompanion` (`npm run version:sync -- <semver> <versionCode>`, e.g. `npm run version:sync -- 1.3.1 18`) and verify with `npm run version:check`, updating `CHANGELOG.md` alongside each release.

## v1.4+ / Upcoming Features *(Roadmap Summary — Tracked in `~/gigcompanion/TODO.md`)*
- **Map & Navigation Improvements:** One-tap Google Maps / Waze deep-link launch from captured offers or Doorstep Pins, visual pin clustering & filter chips (Gate Codes, Entry, Parking, Stairs/Cargo), post-delivery / Android Auto `"Pin Here"` quick-drop with reverse-geocoded fallback, and saved pickup hotspots / dead-zone overlays.
- **Quick-Launch Multi-App Toolbar / Overlay Pill:** Floating edge pill / notification action (`SYSTEM_ALERT_WINDOW`) for one-tap switching across DoorDash, Uber Eats, Instacart, Grubhub, and Walmart Spark.
- **Local Earnings Benchmarks & Peak-Hour Heat Insights:** Pure SQL/D1 personal `$/hr` & `$/mi` analytics by day-of-week and hour-of-day plus coarse area averages.
- **Tax Tool Phase 2 (Post-v1.3):** Receipt photo/OCR storage for deductible expenses, shift start/end odometer prompts paired with GPS tracking, and remote IRS mileage rate sync config.
- **Commercial / Pricing Lock Reference:** Play Console Pro SKUs ready for `BILLING_ENABLED="true"` at **$7.99/mo** and **$69.99/yr** (~$5.83/mo), plus **$49.99/yr** for Founding Members — keeping Manual Offer Check, Doorstep Pins, and Basic CSV export free while gating Auto-Capture, Android Auto cockpit, and advanced analytics/tax insights under Pro.
