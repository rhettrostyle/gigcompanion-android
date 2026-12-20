# Changelog

All notable changes to **GigCompanion Android** (`app.thegigcompanion.android`) are documented in this file.

## [1.1.0] (Build 13) — 2026-12-20

### Milestone v1.1a — Verified TWA Shell, Background GPS, Doorstep Pin Memory & Android Auto POI Companion
- **Verified Trusted Web Activity (TWA):** Configured `TwaLauncherActivity` + `GigCompanionBridge` wrapping `https://thegigcompanion.app/app` full-screen with Digital Asset Links (`/.well-known/assetlinks.json`), adaptive/legacy `2048x2048` launcher icons, and query-parameter bridge sync (`sync_pin_*`, `sync_earnings`, `sync_net_hr`).
- **Continuous Background Shift GPS:** Implemented `ShiftLocationService` (`FOREGROUND_SERVICE_LOCATION` + `FusedLocationProviderClient`), haversine/geohash calculations (`GeoMath`), and `ShiftStateStore` tracking live miles, earnings, personal net `$/hr`, GPS fix counts, and active offer snapshots across app switches.
- **Exact Doorstep Coordinate Memory (`DoorstepPinStore`):** Added local persistent Doorstep Pin storage aligned with Cloudflare D1 `0003_doorstep_coordinates.sql` (`doorstep_pins` + `GET /api/doorstep-pins`), normalized `address_key` parity, live listeners, and v1.1a sample preview pins.
- **Android Auto `POI` Companion (`PlaceListMapTemplate`):** Polished `DriverCompanionScreen` and `CompanionDetailScreens` (`ShiftDetailScreen`, `DoorstepPinListScreen`, `DoorstepPinDetailScreen`) with `ConstraintManager` row caps, 3-character marker sanitization, color-coded tier/pin markers (`CarColor.GREEN` / `YELLOW` / `RED`), and one-tap native turn-by-turn handoff via `CarContext.startCarApp(Intent(CarContext.ACTION_NAVIGATE, Uri.parse("google.navigation:q=$lat,$lng&mode=d")))` with `geo:`/toast fallback.
- **Testing & Repo Setup:** Added JUnit suites (`GeoMathTest`, `AutoCompanionHelpersTest`), standardized `.gitignore`, bumped `versionCode = 13` / `versionName = "1.1.0"`, and documented build, D1 sync, and versioning workflows.
