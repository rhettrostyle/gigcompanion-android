# Changelog

All notable changes to **GigCompanion Android** (`app.thegigcompanion.android`) are documented in this file.

## [Unreleased — `feat/v1.3-auto-capture`] — 2026-12-22

### Milestone v1.3 — Read-Only Multi-App Offer Capture, Floating Offer Overlay & In-App Feedback
- **Read-Only Floating Offer Overlay & Canonical Offer Evaluator (`e99172e`):** Added `OfferEvaluator` (reusing `SimpleVehiclePreset`, user vehicle wear rate in `ShiftStateStore`, and `AutoCompanionHelper.resolveTierColorKey`), threshold-free `OfferOverlayMapper` (`GREEN`/`YELLOW`/`RED` 1:1 tint mapping + matched Doorstep Pin / gate code notes), non-blocking `FloatingOfferOverlayManager` + `overlay_offer_card.xml` (`TYPE_ACCESSIBILITY_OVERLAY` with `SYSTEM_ALERT_WINDOW` fallback, `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL`, translucent stoplight tint/border wash, gated on `isShiftActive == true`, auto-dismiss on offer leave / 30–45s timeout / tap), `GigNotificationListenerService`, and Play-compliant `AndroidManifest.xml` registration for both `GigScreenReaderService` and `GigNotificationListenerService` (`canPerformGestures="false"`, `isAccessibilityTool` unset, all 5 gig apps named in `accessibility_service_description`; **62/62** unit tests passing via `.\gradlew.bat testDebugUnitTest`).
- **In-App "Send Feedback / Report Issue" Dialog (`e1fde98`):** Added `FeedbackClient.kt`, `dialog_feedback.xml`, and `MainActivity.kt` integration wired to `POST https://thegigcompanion.app/api/feedback` (`X-GigCompanion-Client: gigcompanion-android`) using Android's native Photo Picker (`ActivityResultContracts.PickVisualMedia`, zero broad storage permissions, PNG/JPEG/WebP <= 5 MB magic-byte validation), auto-attached device/shift metadata JSON, clear submitting/success/error states, and `FeedbackClientTest.kt` (**57/57** unit tests passing at `e1fde98`).
- **DoorDash Order-Completion Summary Parser & Reconciliation (`a589977`):** Added `DoorDashCompletionSummary`, `DoorDashCompletionSummaryParser` (`com.dd.driver`, `isShiftActive == true`, `"This dash so far"` + `"Continue dashing"` anchors, multi-hour online time, expanded nullable Base Pay / Tip, Platinum priority tier), `(dashTotal, onlineTimeMinutes, offersAccepted, offerPayout)` redraw deduplication, `OfferOutcome.COMPLETED` reconciliation preserving pre-order miles & gate codes, `ShiftStateStore.applyDoorDashCompletionSummary`, and `DoorDashCompletionSummaryParserTest.kt` (**53/53** unit tests passing at `a589977`).
- **5-App Modular Read-Only Capture Suite & Pin-on-Shutter (`1064086`, `c5f6741`, `ffbbd20`, `16fed62`):** Implemented isolated read-only parsers for DoorDash (`com.dd.driver`), Uber Eats (`com.ubercab.driver`), Instacart (`com.instacart.client.shopper`), Grubhub (`com.grubhub.driver`), and Walmart Spark (`com.walmart.sparkdriver`), `OfferStateTracker`, `PinCaptureCoordinator`, `CompletionGpsTrigger`, and native FusedLocationProvider TWA GPS handoff (`083aaa8`).

### Pending on `feat/v1.3-auto-capture`
- Reinstall debug APK on emulator/device and clear QA checklist items `cap-1`–`cap-7` and `pol-1`–`pol-4`.
- Implement remaining 4 platform order-completion summary parsers (Uber Eats, Instacart, Grubhub, Walmart Spark).
- Bridge reconciled `CompletedOrderLedgerEntry` events to the TWA cockpit (`GigCompanionBridge` / `TwaLauncherActivity`).
- Complete pre-submission checklist items `core-3` (battery saver / 2+ hr kill recovery), `sub-1` (60–90s Unlisted YouTube declaration video), and `sub-3` (Play Console App Access demo notes).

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
