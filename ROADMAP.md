# GigCompanion Android Technical Build Roadmap & Live State

> **Sync Policy:** Kept in sync with `gigcompanion/ROADMAP.md` and `GEMINI.md` on every engineering milestone.

## Live System Snapshot
- **Package & Target:** `app.thegigcompanion.android` · API 36 (Android 16) / Min SDK 26 · `v1.3.0` (Build 40).
- **Onboarding & Navigation Parity:** 4-step `AndroidOnboardingFlow` (`RESTRICTED_SETTINGS` [sideloaded Android 13+ only] → `OVERLAY_AND_ACCESSIBILITY` → `LOCATION_AND_BATTERY` → `IN_APP_SETTINGS_HANDOFF`) wired to `CompanionSettingsActivity`, `ShiftStateStore`, `GigCompanionBridge`, and the floating bubble Google Maps double-tap toggle (`com.google.android.apps.maps` in `<queries>`).
- **Single Source of Truth Permissions:** All permission-requiring features register in `FeaturePermissionRegistry.DEFAULT_SPECS` so in-app Settings (`gigcompanion://gc-permissions`) and **Rerun phone setup** (`gigcompanion://gc-rerun-setup`) stay in sync.
- **Future-Proofing, Internationalization & B2B Data Rules (Permanent):** All new native features, parsers, storage models, and UI screens must stay i18n-ready (no hardcoded `$`/`mi`/`mpg`/`USD`, canonical metric or unit-paired storage, centralized Android string resources), keep read-only offer parsers modular and keyed by `platform_id` and tax/mileage rules keyed by `country_code`, strictly separate PII from k-anonymous operational telemetry (supporting one-click Export/Delete for GDPR/CCPA), preserve nullable `org_id`/`fleet_id` hooks and server-driven tier/regional flags (`free`/`pro`/`fleet`), keep active-driving & double-tap navigation toggles free of intrusive ads, and maintain Web + Android onboarding parity (see `GEMINI.md`).

## Completed Milestones
- [x] **v1.1a Foundation:** TWA wrapper (`TwaLauncherActivity`), Digital Asset Links, foreground `ShiftLocationService` GPS tracking, local `DoorstepPinStore`, Android Auto `POI` companion (`DriverCompanionScreen`, `CarTtsManager`, `CarNotificationHelper`), and release Play App Signing `.aab`.
- [x] **v1.1b Simple Driver Mode:** Default `advanced_debug_mode = false`, one-tap `"Pin This Spot"`, smart vehicle presets, and plain-English verdicts across phone & Android Auto.
- [x] **v1.3 Read-Only Auto-Capture & Floating Bubble:** 5-app read-only offer & order-completion parsers (`DoorDash`, `Uber Eats`, `Instacart`, `Grubhub`, `Walmart Spark`), Play-compliant Prominent Disclosure, non-blocking floating offer overlay, single-source TWA shift sync, and `singleTask` external Chrome / `DownloadManager` APK handoff.
- [x] **v1.3.x 5-Step Onboarding & Floating Bubble Google Maps Toggle:** Added `com.google.android.apps.maps` to `AndroidManifest.xml` `<queries>`, built 5-step `AndroidOnboardingFlow.kt`, and wired Navigation Mode (`Phone-Only` vs `Android Auto / External Maps`) + `"Toggle to Google Maps while navigating"` across native Settings, the floating bubble, and the TWA bridge.

- [x] **Auto-Detected Unassigns Update Completion Rate (Build 27):** Penalized unassigns lower it and worry-free ones never do; the calculation runs in the web cockpit (`applyNativeUnassignsToTierMap`).

- [x] **Cancellation & Unassign Accuracy (Build 28):** Canceled orders never lower Completion Rate; DoorDash worry-free and confirm-unassign screens are recognized.
- [x] **Screen Wording Index:** Real app wording by platform, with sources and missing screens, in `SCREEN_WORDING_INDEX.md`; covered by `RealScreenWordingTest.kt`.
- [ ] **Driver screenshots needed:** See the **Needed** rows in `SCREEN_WORDING_INDEX.md` (mainly Uber Eats, Grubhub, and Instacart).
- [x] **Stacked orders and new screenshots:** Unassigning an added order keeps the first one. Uber Eats `Confirm` offers, Grubhub delivery codes, and Instacart inactivity cancels are read. Customer addresses are never saved as store names. No schema or flag changes.
- [ ] **Remaining reader gaps:** Two orders in one offer, Uber Eats `I have the order`, and the Grubhub reassigned notice. See `SCREEN_WORDING_INDEX.md`.
- [x] **One $/hr estimate with the web app:** `StoreTimes.kt` matches `worker/storeTimes.ts` and shares its test cases. Learns store waits and shopping speed on the phone. New local store `gc_offer_grading`; no database or flag changes.
- [x] **Four offer colors:** Rainbow (S, A), green (B), yellow (C), red (D, F). Green also needs the driver's minimum per mile. No schema or flag changes.
- [x] **Half pay on canceled orders (Build 29):** DoorDash half pay is added to earnings, using the amount shown or half the offer as an estimate. No schema or flag changes.
- [ ] **Confirm half pay on a real cancellation:** DoorDash does not publish how it is calculated.
- [x] **Native Setup walkthrough (Build 30):** `NativeSetupFlow` explains in-app settings and continues in the web app; `Rerun phone setup` and `Rerun native setup` sit together. No schema change.
- [x] **New offers read aloud (Build 30):** Each captured offer is spoken once during a shift. New local setting `offer_tts_enabled`, on by default.
- [x] **Three-app double-tap with matching icon (Build 30):** Gig app → Google Maps (if on) → GigCompanion → gig app.
- [x] **Blank screen after double-tap, and menu over the button (Build 31):** Fixed in code. No schema change.
- [ ] **Confirm the blank-screen fix on a real phone:** The cause was found in code, not reproduced.
- [ ] **Check spoken offers and Native Setup on a real phone:** See `TESTING_CHECKLIST.md`.
- [x] **Android Auto redesign (Build 31):** Current stop and notes, or dash so far, in an information panel with no map of its own. New local setting `car_customer_details_enabled` (off by default). No schema change.
- [ ] **Drop-off wording for other apps:** Only DoorDash screens have been seen. Others may show no stop until we have screenshots.
- [x] **Discord link on the Welcome screen:** Next build. No schema change.
- [x] **Address-based drop-off pins (Build 34):** Saves address, unit, gate code, and notes on the phone. Alerts need an address match. No schema change. Older pins with no address stay saved but quiet.
- [x] **Quiet pins and earnings fix (Build 36):** Pins save silently and alert only on an address match. Each delivery is paid once, and declined add-ons stay declined. No schema or flag changes.
- [x] **Drop-off spots (next build):** Every finished drop-off sends its exact spot once the driver has agreed. The consent flag is `drop_off_spots`, and unsent spots wait in `gc_dropoff_spots_v1`. The signature button wording is a guess and needs a real screen.
- [x] **Sharing held for launch (next build):** `DRIVER_SHARING_STAGE = 1`, so waits and notes stay personal. Launch steps are in the web repo's `ROADMAP.md`.
- [x] **Shared delivery notes, built and switched off (next build):** New fields `tags` and `share_id` on saved pins, and local file `gc_shared_notes_v1`. No new permission. Not tried on a phone yet.
- [x] **Shared store waits and busy store alert (Build 39):** Sends each wait or shopping speed under a random ID and looks up one nearby store at a time. Local setting on by default; off stops both. No new permission. Not tried on a real delivery yet.
- [x] **StackPilot (Pro, unlocked for beta, Build 38):** Suggests a better stop order for stacked DoorDash orders. Flag `PRO_STACK_PILOT_ENABLED = true`, local setting `stack_pilot_enabled`, and a phone-only SQLite file `stack_pilot.db` (store waits and store locations, no customers). No D1 or Alembic change.
- [ ] **StackPilot needs a real task list screenshot:** The reader was written without one. See the Needed row in `SCREEN_WORDING_INDEX.md`.
- [ ] **StackPilot stop locations:** It only knows stores and drop-offs saved on this phone, so it stays quiet at new addresses. Looking up an address would send it to an outside service, which needs an owner decision and a privacy page change.
- [x] **Store wait timer (Build 38):** Starts and ends on the driver's taps, with GPS as backup in every app. Saves to `storeDwellSec` on each order. No schema change.
- [ ] **Store buttons in other apps:** Only DoorDash's arrived and pickup buttons are known. Others rely on GPS until we have screenshots.
- [x] **DoorDash store names:** Read from the store's place on the offer card instead of the first text on screen. No schema or flag changes.
- [ ] **Check store names on a real dash:** Any offer still logged without its store needs a screenshot of the offer card.
- [ ] **Check earnings on a real dash:** Compare the shift total with DoorDash's "This dash" after a dash with a declined add-on.
- [x] **Overlays on foldables (Build 40):** Offer card, pin card, and quick menu cap at 440dp and move back on screen after folding or unfolding. No schema, flag, or permission changes. Needs a test on a real foldable.
- [x] **Gate check (Build 38):** Shows the driver's own gate codes saved within 0.25 mi when an order has none. No schema, flag, or permission changes.
- [ ] **Try the gate check at a real gate:** Confirm it shows before the keypad and stays quiet when driving past.
- [ ] **Try drop-off pins on real deliveries:** Confirm no restaurant pins, one pin per address, and an alert on a repeat delivery.
- [x] **Recordable offer speech (Build 33):** New local setting `recordable_offer_tts_enabled`, off by default. No schema change. Needs an on-phone test with a screen recorder.
- [x] **Info card over Google Maps on the phone (Build 32):** Stop, notes, due time, pay, dash, and quick buttons. New local settings `maps_card_enabled` (on), `maps_card_expanded`, `maps_card_bottom_px`. No schema change. Needs an on-phone test.
- [ ] **Android Auto in a real car:** Needs a Google Play install (Internal Testing). Website APKs may not appear there, and "Unknown sources" does not apply to this kind of app.
- [ ] **Driver testing:** Work through `TESTING_CHECKLIST.md`.

## Upcoming Milestones (v1.4+)
- [ ] **On-Device Pre-Submission QA & Play Store Internal Track Launch:** Complete `cap-1`–`cap-7`, `pol-1`–`pol-4`, `core-3` 2+ hr recovery QA, Accessibility declaration video, and Play Console Data Safety submission.
- [ ] **Internationalization & Multi-Region Parser Expansion:** Add `country_code`, `currency`, and `units` (`imperial`/`metric`) preferences to `AndroidOnboardingFlow` + `ShiftStateStore` and modular regional parsers (`skipthedishes`, `deliveroo`, `justeat`, `menulog`).
- [ ] **Map & Navigation Enhancements:** Visual Doorstep Pin clustering/filter chips, post-delivery / Android Auto `"Pin Here"` quick-drop, and saved pickup hotspots.
