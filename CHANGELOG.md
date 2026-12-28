# Changelog

All notable changes to **GigCompanion Android** (`app.thegigcompanion.android`) are documented in this file.

## [Unreleased]

### Added
- **Drop-Off Spots (`DropOffSpots.kt`, `GigScreenReaderService.kt`, `MainActivity.kt`):** When an order ends with a photo, signature, or hand-off, the exact spot is sent to our database with a one-way code of the address. No name, notes, gate code, or account. Drivers who already set up the app are asked once, and there is a switch in Companion Settings.
- **Shared Delivery Notes, off until the launch event (`SharedNotes.kt`, `NoteTagChips.kt`, `ShiftLocationService.kt`, `FloatingMapsCardManager.kt`):** When you pin a spot, you will be able to share a warning such as Dog, Stairs, Hard to find, or Gate code needed, plus a short note and the spot. Drivers delivering to that address see and hear it. Gate codes and private notes are never shared. One tap fills in the shared note from your private one, without codes, names, or personal details, for you to check before saving.

### Changed
- **Busy Store Alert Uses Only Your Own Waits in Beta (`SharedStoreWaits.kt`, `DriverSharing.kt`):** It shows once more than 2 of your last 10 visits to a store took 10 minutes or longer, at any time of day. Store waits are no longer sent to or from other drivers. `DRIVER_SHARING_STAGE` turns sharing on at launch, and later narrows waits to the day and hour.
- **Shorter Phone Setup (`AndroidOnboardingFlow.kt`, `CompanionSettingsActivity.kt`):** Removed the "Ready to Drive" screen. After location and battery, first-time setup opens the dashboard. Rerunning from Android Settings stays there. `Rerun native setup` still explains each setting.

### Fixed
- **Delivery Tip Label (`QuickActionDialogActivity.kt`, `FloatingQuickMenuManager.kt`):** Pin screens said the tip was visible to drivers. It is not yet, so they now say only you see it for now.
- **Clearing a Shared Tip (`DoorstepPinStore.kt`):** Emptying the shared tip on a pin now removes it. Before, the old one came back.

## [1.3.0-beta.40] (Build 40) — 2026-12-28

### Fixed
- **Overlays on Foldables (`OverlayScreenWatcher.kt`, `FloatingOfferOverlayManager.kt`, `FloatingPinApproachOverlayManager.kt`, `FloatingQuickMenuManager.kt`):** The offer card, pin card, and quick menu stay phone-sized on an unfolded screen, and move back on screen after you fold or unfold. A note you are typing is kept.

### Changed
- **Build 40 (`versionCode = 40`, `versionName = "1.3.0"`):** Overlay fixes for foldable phones.

## [1.3.0-beta.39] (Build 39) — 2026-12-28

### Added
- **Busy Store Alert (`SharedStoreWaits.kt`, `GigScreenReaderService.kt`):** When you tap that you arrived, a card and voice alert tell you if the wait there is usually 10 minutes or more on this day and hour. It uses your own waits first, then other drivers'.
- **Shared Store Waits and Shopping Speed (`SharedStoreWaits.kt`, `OfferOverlayMapper.kt`, `CompanionSettingsActivity.kt`):** The offer card shows how long drivers usually wait at the store, or how many items a minute they shop. Shared under a random ID, never with your account, pay, or customers. One switch in settings turns off both sending and seeing them.

### Changed
- **Build 39 (`versionCode = 39`, `versionName = "1.3.0"`):** Busy store alert, and store waits and shopping speed shared between drivers.
- **StackPilot Knows More Stores (`StackPilot.kt`):** For a store you have not been to, it uses other drivers' waits and the store's location, so it can send you to the quicker store first.

## [1.3.0-beta.38] (Build 38) — 2026-12-28

### Added
- **StackPilot, Pro and unlocked for beta (`capture/stackpilot/`, `GigScreenReaderService.kt`, `CompanionSettingsActivity.kt`):** With stacked DoorDash orders, open the task menu once. If another stop order saves at least 1 mile or 4 minutes, or keeps a drop-off from being late, a card says which stop to jump to. It never suggests an order that leaves a drop-off less than 5 minutes to spare, and never taps for you. It needs stops already known on this phone. Flag `PRO_STACK_PILOT_ENABLED`; new local setting `stack_pilot_enabled`.
- **Gate Check (`SavedGateCodes.kt`, `ShiftLocationService.kt`, `FloatingPinApproachOverlayManager.kt`, `FloatingMapsCardManager.kt`):** If an order shows no gate code and you saved one within about a quarter mile, a silent card shows your saved codes when you have nearly stopped, once per delivery. They also stay on the Google Maps card while you are close. Your codes stay on your phone and are never read aloud.

### Changed
- **Build 38 (`versionCode = 38`, `versionName = "1.3.0"`):** StackPilot for stacked DoorDash orders, an accurate store wait timer, and Gate Check.
- **Store Wait Timer (`OfferStateTracker.kt`, `GigScreenReaderService.kt`, `StoreWaits.kt`):** Waits now run from your tap on Arrived at store to your tap on Confirm pickup. GPS fills in a missed tap, in every supported app, and each stacked order gets its own store's wait. They save with finished orders as before.

### Fixed
- **Drive Time Counted as Waiting (`OfferStateTracker.kt`):** The timer used to start as soon as the Arrived at store button was on screen, which can be before you get there.

## [1.3.0-beta.37] (Build 37) — 2026-12-27

### Changed
- **Build 37 (`versionCode = 37`, `versionName = "1.3.0"`):** Four offer colors, matching $/hr, learned store times, and better DoorDash store names.
- **Four Offer Colors (`OfferEvaluator.kt`, `OfferOverlayMapper.kt`, `FloatingOfferOverlayManager.kt`, `AutoCompanionHelper.kt`):** Rainbow for S and A offers, green for B, yellow for C, and red for D and F. B offers now say ACCEPT instead of CAUTION, and must pay at least your minimum per mile. Offers below it are yellow, even when the hourly pay is good. Android Auto shows rainbow offers in green, because car screens allow one color.

### Fixed
- **Same $/hr as Offer Check (`StoreTimes.kt`, `OfferEvaluator.kt`, `OfferGradingStore.kt`):** The offer card now uses your pace, shopping speed, MPG, gas price, wear, and offer minimums from the web app. It used to assume a fixed pace, 28 MPG, $3.35 gas, and $0.10 per mile wear. Wear is now 0 unless you turn it on.
- **Shopping Orders Looked Too Good (`StoreTimes.kt`):** Shopping time now counts toward $/hr.
- **DoorDash Store Names Missing or Wrong (`DoorDashParser.kt`, `ParserUtils.kt`):** The store is now read from under the pickup label, or from between the miles and the Accept button. Text above the offer, such as "This dash", "Help", or "High pay for Platinum", is no longer saved as the store. If the store has not loaded yet, it is filled in on the next read.
- **Customer Names (`DoorDashParser.kt`):** DoorDash drop-off screens are no longer used to guess a missing store name, so a customer's name cannot be saved as one.

### Added
- **Your Own Store Waits and Shopping Speed (`OfferGradingStore.kt`):** The offer card learns from finished orders: your usual wait after 2 orders at a store, and your seconds per item after 2 shops at a store or 3 anywhere. Item counts are now sent to the web app with finished orders.

## [1.3.0-beta.36] (Build 36) — 2026-12-27

### Fixed
- **Deliveries Counted Twice (`OfferStateTracker.kt`, `DoorDashParser.kt`, `ShiftStateStore.kt`, `ShiftPendingActionsStore.kt`, `GigCompanionBridge.kt`):** Declining an add-on or opening "Current dash" no longer finishes the order in progress. If an order is closed early, its pay screen now updates that order instead of adding a second one with no miles. DoorDash's "This dash so far" total is used to check, and is never logged as one order's pay.
- **Declined Add-ons Logged as Accepted (`OfferStateTracker.kt`):** An offer shown during a trip counts as accepted only once its store shows on the trip or it is paid.
- **One Order Shown as "2 orders" (`ParserUtils.kt`):** "2 stops" is the store and the customer, not two orders.
- **Wrong Store Names (`ParserUtils.kt`):** "incl. tips", "Open Settings", "Red Card", and "High paying offer" are no longer read as stores.

### Changed
- **Build 36 (`versionCode = 36`, `versionName = "1.3.0"`):** Each delivery counts once, and quiet drop-off pins.
- **Quiet Drop-off Pins (`GigScreenReaderService.kt`, `ShiftLocationService.kt`, `CarNotificationHelper.kt`):** Saving a pin no longer shows a message or notification. You are alerted only when the delivery address matches a saved pin: one card, plus voice if it is on. A phone notification is used only when the card cannot show or Android Auto is connected.

## [1.3.0-beta.35] (Build 35) — 2026-12-27

### Added
- **Join our Discord (`activity_main.xml`, `MainActivity.kt`):** Button on the Welcome screen, under Start Driving.

### Changed
- **Build 35 (`versionCode = 35`, `versionName = "1.3.0"`):** Discord link on the Welcome screen.

## [1.3.0-beta.34] (Build 34) — 2026-12-27

### Changed
- **Build 34 (`versionCode = 34`, `versionName = "1.3.0"`):** Address-based drop-off pins.
- **Drop-off Pins Save the Address and Notes (`DropOffAddress.kt`, `PassiveDropOffPinEvaluator.kt`, `ActiveTrip.kt`):** A pin saved during a delivery now keeps the address, unit, gate code, and useful notes, on the phone only. The customer's name is removed, and shared copies never include the gate code.
- **Pin Alerts Only for the Right Delivery (`ShiftLocationService.kt`, `CarScreenContent.kt`):** A pin shows or speaks only when its address matches the delivery on screen. Being nearby is no longer enough.

### Fixed
- **No More Restaurant Pins (`GigScreenReaderService.kt`):** "Complete delivery steps" and "Handed order to customer" are buttons that show before you arrive, so seeing them no longer counts as a finished drop-off. Tapping "Handed order to customer" does, the same as taking a photo. Spots where an order was picked up are skipped.
- **Offer Card Pins (`OfferOverlayMapper.kt`):** A saved pin no longer shows on every offer from the same store.

## [1.3.0-beta.33] (Build 33) — 2026-12-27

### Added
- **Let Screen Recorders Hear Offers (`CarTtsManager.kt`, `CompanionSettingsActivity.kt`):** Optional switch, off by default, that plays offer speech as media so internal-audio recordings pick it up. Gate codes and notes are never included. Also in Native Setup.

### Changed
- **Build 33 (`versionCode = 33`, `versionName = "1.3.0"`):** Optional recordable offer speech.

## [1.3.0-beta.32] (Build 32) — 2026-12-27

### Added
- **Info Card Over Google Maps (`FloatingMapsCardManager.kt`, `MapsCardContent.kt`, `FloatingQuickMenuManager.kt`):** During a shift, shows your next stop, gate code and notes, deliver-by time, pay, dash so far, and saved pin note. Buttons: read notes aloud, copy gate code, pin this spot, back to your gig app, and hide. Tap to open, drag to move. On by default, with a switch in Settings and Native Setup.

### Changed
- **Build 32 (`versionCode = 32`, `versionName = "1.3.0"`):** Info card over Google Maps.
- **Show Customer Name and Address (`strings.xml`):** The same off-by-default switch now also covers the address on the Google Maps card. Saved pins match with it off.

### Fixed
- **Stops on Stacked Orders (`ActiveTrip.kt`):** One customer's gate code no longer carries to the next when the switch is off, and a store is named only when it is certain.

## [1.3.0-beta.31] (Build 31) — 2026-12-27

### Added
- **Current Stop on Android Auto (`ActiveTrip.kt`, `CarScreenContent.kt`, `DriverCompanionScreen.kt`):** During an order, an information panel shows where you are going and the drop-off notes, with Navigate if you have a saved pin there. Kept in memory only.
- **Show Customer Name and Address in the Car (`ShiftStateStore.kt`, `CompanionSettingsActivity.kt`):** Off by default. New local setting `car_customer_details_enabled`, also in Native Setup.

### Changed
- **Build 31 (`versionCode = 31`, `versionName = "1.3.0"`):** Blank-screen fix, menu beside the floating button, and the Android Auto information panel.
- **Android Auto Between Orders:** Shows your dash so far as an information panel, in GigCompanion colors.
- **Navigation Mode Hidden:** It did nothing yet. Saved choices are kept.

### Fixed
- **Blank Screen After Double-Tap (`TwaLauncherActivity.kt`, `TwaLaunchRecovery.kt`):** The launcher screen now closes once Chrome opens, and a new request always starts a clean one. If Chrome does not open in 4 seconds it retries once, then opens a normal tab.
- **Menu No Longer Covers the Floating Button (`FloatingButtonGestureController.kt`, `FloatingQuickMenuManager.kt`):** The menu opens beside the button, and the button still works while it is open.

## [1.3.0-beta.30] (Build 30) — 2026-12-27

### Added
- **New Offers Read Aloud (`CapturedOfferAnnouncer.kt`, `CarTtsFormatter.kt`, `ShiftStateStore.kt`):** During a shift, each captured offer is spoken once: app, pay, miles, and grade. On by default, with its own **Read new offers aloud** switch. Stays quiet during phone calls and never reads store or customer details.
- **Native Setup Walkthrough (`NativeSetupFlow.kt`, `CompanionSettingsActivity.kt`):** Short, skippable steps explain auto-capture, the floating button, the offer card, private pins, voice, and Google Maps with Android Auto, then continue in the main app. Reopen it any time with **Rerun native setup**. Nothing is reset.

### Changed
- **Build 30 (`versionCode = 30`, `versionName = "1.3.0"`):** Spoken offers, three-app double-tap, and Native Setup.
- **Double-Tap Goes to the Next App (`FloatingButtonGestureController.kt`, `FloatingQuickMenuManager.kt`):** With Google Maps switched on, the floating button goes gig app → Google Maps → GigCompanion → gig app. With it off, it goes between your gig app and GigCompanion.
- **Clearer Setup Buttons (`activity_companion_settings.xml`):** "Rerun Initial Setup" is now **Rerun phone setup**, next to **Rerun native setup**.

### Fixed
- **Floating Button Icon Always Shows the Next App (`FloatingQuickMenuManager.kt`):** The icon and the double-tap now share one rule, and the icon updates when you open Google Maps or GigCompanion yourself.
- **Voice Alerts on Android 11+ (`AndroidManifest.xml`):** Declares the text-to-speech lookup Android needs to find the phone's voice engine.

## [1.3.0-beta.29] (Build 29) — 2026-12-27

### Changed
- **Build 29 (`versionCode = 29`, `versionName = "1.3.0"`):** Half pay on canceled DoorDash orders.

### Added
- **Half Pay on Canceled Orders (`OfferStateTracker.kt`, `ShiftStateStore.kt`, `GigCompanionBridge.kt`):** When DoorDash says a canceled order gets half pay, that pay is added to shift earnings. Uses the dollar amount on screen, or half the offer marked as an estimate. Offers with two or more orders are not estimated. Needs the matching web update.
- **Driver Testing Checklist (`TESTING_CHECKLIST.md`):** What to try on a real phone and which screenshots are still needed.

## [1.3.0-beta.28] (Build 28) — 2026-12-27

### Changed
- **Build 28 (`versionCode = 28`, `versionName = "1.3.0"`):** Cancellation, stacked-order, and screen-reading fixes.

### Fixed
- **Added Orders Tracked Separately (`OfferStateTracker.kt`):** Unassigning or finishing one order in a stack no longer loses the other, and a leftover order is never logged as paid.
- **Customer Addresses Never Saved as Store Names (`ParserUtils.kt`, `DoorDashParser.kt`):** Street addresses are rejected as store names, and details of another stacked order are ignored.
- **More Screens Read Correctly (`capture/parsers`):** Uber Eats offers with a "Confirm" button, Grubhub's delivery code screen, DoorDash base pay on "This dash so far", and Instacart "Batch canceled due to inactivity" (no penalty).
- **Canceled Orders No Longer Lower Completion Rate (`OfferStateTracker.kt`):** Orders canceled by the customer, store, or app are removed without a penalty, including DoorDash's "is being canceled due to a customer issue" screen.
- **Worry-Free & Missed Unassigns (`OfferStateTracker.kt`):** Recognizes DoorDash's long-wait "Worry-free unassign with no pay" option. Returning to the searching screen within a minute of "Confirm your unassign" now logs an unassign instead of a paid delivery, including Grubhub's "Why can't you deliver this order?" screen.
- **Offer Reading Matched to Real Screens (`capture/parsers`):** DoorDash priority offers keep the real store name instead of "High pay order!". Instacart "Slide to accept" batches are read. Grubhub miles and minutes are read when shown on separate lines. Uber Eats "Expected tip included" and "Guaranteed" are no longer taken as store names. More Spark and DoorDash drop-off steps count as an active trip.

## [1.3.0-beta.27] (Build 27) — 2026-12-27

### Changed
- **Build 27 (`versionCode = 27`, `versionName = "1.3.0"`):** First build to include store wait-time and unassign detection.
- **Auto-Detected Unassigns Update Completion Rate (`ShiftStateStore.kt`):** Unassigns captured from the screen now count toward Completion Rate in the web cockpit. Regular unassigns lower it; worry-free ones never do. Needs the matching web update.

### Added
- **Local Store Wait-Time (`storeDwellSec`) & Unassign Detection (`OfferParser.kt`, `OfferStateTracker.kt`, `ShiftStateStore.kt`, `ShiftPendingActionsStore.kt`, `GigCompanionBridge.kt`, `GigScreenReaderService.kt`):**
  - Tracked first-seen `"arrived at store"` / `"arrived at restaurant"` / `"arrived at pickup"` and `"confirm pickup"` / `"order picked up"` / `"start delivery"` timestamps on active accepted trips to compute `storeDwellSec` (`0..7200` seconds) and bridge it to the TWA cockpit.
  - Added `OfferOutcome.UNASSIGNED` detected only from confirmation copy (e.g. `"Order unassigned"`, `"You have been unassigned"`, `"Delivery canceled"`), never from help-menu options like `"Unassign"` or `"Cancel delivery"`, before idle-return reconciliation so unassigned orders are logged with sanitized `merchantName`, `penalized` status (`unassigned` vs. `unassigned_worry_free`), and optional `storeDwellSec` without being mis-reconciled as completed deliveries.

### Fixed
- **Doorstep GPS Completion Cues (`GigScreenReaderService.kt`):** Added `"handed order to customer"`, `"submit photo"`, and `"photo submitted"` to `CompletionGpsTrigger.COMPLETION_CUES` so immediate doorstep GPS pin capture triggers at handoff and photo submission.

## [1.3.0-beta.26] (Build 26) — 2026-12-26

### Added
- **Build 26 (`1.3.0-beta.26`) Companion Release (`versionCode = 26`, `versionName = "1.3.0"`):** Synced Android companion build with the merged Web Build 26 UX bundle (`sw.js` `gigcompanion-shell-v66`):
  - One-time non-blocking `WhatsNewBanner` feature notice pattern (`gc_seen_feature_notices`) surfaced only after onboarding completes.
  - Privacy-safe **9:16 Shareable Shift Recap Card** (`Share Recap` on completed shifts with Privacy Mode ON by default, Gross Pay, Est. Net Profit after gas, Dash/Active `$/hr`, and Web Share API / PNG download).
  - DoorDash **Completion Rate (CR)** penalized vs. worry-free unassign separation and updated `Below Floor` / `At Floor` badge & warning copy.
- **In-Place Upgrade Signing:** Built and signed with the persistent debug keystore (`DEBUG_KEYSTORE_PATH` + `apksigner` SHA-256 `D0:F1:8A:CF:...`) so Build 25 installs upgrade cleanly in place.

## [1.3.0-beta.25] (Build 25) — 2026-12-26

### Fixed
- **Persistent CI Debug Signing (`build-and-publish-beta.yml`):** Decoded `DEBUG_KEYSTORE_BASE64` into `$HOME/.android/debug.keystore` with fail-fast validation before `assembleDebug`, verified and printed the APK's SHA-256 fingerprint in the job summary so TWA Digital Asset Links stay verified (`D0:F1:8A:CF:...`) and future beta builds upgrade in-place without signature conflicts.
- **Guided Two-Button Android 13+ Restricted Settings Flow (`AndroidOnboardingFlow.kt`, `CompanionSettingsActivity.kt`, `ShiftStateStore.kt`):** Replaced the single App Info prompt with a guided two-button unlock flow (**"Open Accessibility (to unlock)"** -> highlights **"Open App Info → Allow restricted settings"** on return + subtle **"Skip / I don't see the 3 dots"** link + `onResume()` auto-advance once Accessibility is enabled), still skipped on Play Store builds and Android < 13.
- **Duplicate App Launch & Handoff Copy (`AndroidOnboardingFlow.kt`, `CompanionSettingsActivity.kt`, `MainActivity.kt`, `GigCompanionBridge.kt`):** Replaced raw `ACTION_VIEW` handoff launches on `IN_APP_SETTINGS_HANDOFF` with `finish()` (when returning to an existing TWA) or an explicit `MainActivity` intent with `FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP`, and updated the buttons to **"Done — Go to Dashboard"** and **"Review Native Settings"**.

### Changed
- **Deduplicated 4-Step Native Android Onboarding (`AndroidOnboardingFlow.kt`, `CompanionSettingsActivity.kt`):** Streamlined native onboarding to OS-level permissions and handoff only (`RESTRICTED_SETTINGS` on sideloaded Android 13+, `OVERLAY_AND_ACCESSIBILITY`, `LOCATION_AND_BATTERY`, `IN_APP_SETTINGS_HANDOFF`), leaving Navigation Mode and the floating bubble Google Maps toggle editable in Companion Settings and Web onboarding without asking twice.

## [1.3.0-beta.24] (Build 24) — 2026-12-26

### Added
- **5-Step Native Onboarding Flow & Floating Bubble Google Maps Toggle (`AndroidManifest.xml`, `AndroidOnboardingFlow.kt`, `MainActivity.kt`, `CompanionSettingsActivity.kt`, `FloatingButtonGestureController.kt`, `FloatingQuickMenuManager.kt`, `MultiAppLauncher.kt`, `GigCompanionBridge.kt`, `BridgeDispatchActivity.kt`, `AndroidOnboardingAndBubbleMapsToggleTest.kt`):** Added `<package android:name="com.google.android.apps.maps" />` to `<queries>`, created `AndroidOnboardingFlow.kt` with the 5-step enum (`RESTRICTED_SETTINGS` for sideloaded Android 13+ APKs only / skipped on Play Store builds, `OVERLAY_AND_ACCESSIBILITY`, `LOCATION_AND_BATTERY`, `NAVIGATION_AND_ANDROID_AUTO`, `IN_APP_SETTINGS_HANDOFF`), exposed Navigation Mode (`Phone-Only` vs `Android Auto / External Maps`) and **"Toggle to Google Maps while navigating"** in Companion Settings and via `gigcompanion://gc-nav-settings` + `#gc_nav_mode`/`#gc_bubble_maps_toggle` TWA bridge sync, and wired double-tap & Quick Menu Google Maps toggling into the floating shortcut bubble.

## [1.3.0-beta.23] (Build 23) — 2026-12-26

### Fixed
- **Prevent Duplicate GigCompanion Recents Window on APK Downloads (`AndroidManifest.xml`, `TwaLauncherActivity.kt`, `BridgeDispatchActivity.kt`, `GigCompanionBridge.kt`, `ApkDownloadAndSingleTaskTest.kt`):** Set `android:launchMode="singleTask"` on `MainActivity` and `TwaLauncherActivity`, added `gigcompanion://gc-download-apk` on translucent `BridgeDispatchActivity`, and intercepted `/download*` and `*.apk` URLs in `TwaLauncherActivity.onCreate`/`onNewIntent` to hand off directly to Chrome (explicit non-self browser package) with native Android `DownloadManager` fallback instead of spawning a second TWA window in Recents (`versionCode = 23`, `167/167` JUnit tests passing across 29 suites).

## [1.3.0-beta.22] (Build 22) — 2026-12-26

### Added
- **Optional Passive Auto-Save Private Pin on Drop-Off (`PassiveDropOffPinEvaluator`, `AutoSavedPinNotifier`, `DoorstepPinStore`, `GigScreenReaderService`, `CompanionSettingsActivity`, `QuickActionDialogActivity`):** Added opt-in **"Auto-save private pin on drop-off"** toggle (default OFF) with plain-English description in Companion Settings; when enabled during an active shift, passive read-only drop-off/order-completion events save a strictly private-only Doorstep Pin (`privateOnly = true`, empty `sharedTip`/`privateNote` for later editing, never auto-published) only when GPS accuracy is `<= 30 m` and no existing private or shared pin exists within `40 m`, suppress immediate self-approach alerts, and surface non-intrusive Toast + silent tap-to-edit notification (`MODE_EDIT_PIN`).
- **Pin-Approach Floating Overlay Card, Optional Approach TTS Toggle & All-Profanity Location-Note Filter (`PinApproachEvaluator`, `FloatingPinApproachOverlayManager`, `PinContentFilter`, `ShiftLocationService`, `CompanionSettingsActivity`):** Added a compact, click-through upper-top floating overlay card (auto-dismissing after 10s, positioned clear of DoorDash/Google Maps right-edge controls and bottom offer sheets, reusing existing overlay permissions) that fires when approaching a saved Doorstep Pin within ~150 m at neighborhood speed (`<= 45 mph`) with ~250 m exit hysteresis and a 10-minute per-pin cooldown. Added a dedicated **"Read pinned-location notes aloud on approach"** toggle in Companion Settings (`ShiftStateStore.isPinApproachTtsEnabled`) and mirrored the strict all-profanity/abuse filter (`PinContentFilter`) on pin-note inputs, local storage, overlay/Auto display, and TTS (never rendering or speaking suppressed notes; **147/147** unit tests passing across 26 suites).
- **Automated Build, Version-Bump, OneDrive Archiving, R2 Upload & Optional Discord Webhook (`scripts/build-and-deploy-onedrive.ps1`):** Added mandatory Windows PowerShell build/deploy script reading & incrementing `versionCode` in `app/build.gradle.kts`, syncing cross-repo version files, running `.\gradlew.bat testDebugUnitTest assembleDebug`, moving older root OneDrive APKs into `C:\Users\rhett\OneDrive\GigCompanion-Builds\Archive\`, publishing `GigCompanion-v<versionName>-b<versionCode>-debug.apk` to the OneDrive root, rotating/uploading Cloudflare R2 `gigcompanion-builds` `latest/` -> `archive/` for `https://thegigcompanion.app/download`, and optionally posting an instant Discord release embed via `$env:DISCORD_BUILDS_WEBHOOK_URL` after R2 upload succeeds.
- **Right-Edge 43% Default Bubble Position & Per-App Y Persistence (`FloatingBubblePositionPolicy`, `ShiftStateStore`, `FloatingQuickMenuManager`):** Anchored the floating shortcut bubble to the right edge (`Gravity.TOP | Gravity.END`, `x = 0`) at ~43% of screen height (`0.43f * screenHeight`, sitting cleanly below Google Maps' Compass, Mute, and Layers side buttons in Dasher), snapped back to the right edge after drags, and persisted dragged Y-offsets per foreground app package so adjusting it in Uber Eats / Instacart never shifts its position in Dasher.
- **Android Auto Google Maps Navigation Reminder (`CompanionSettingsActivity`, `activity_companion_settings.xml`, `strings.xml`):** Added a concise reminder inside **Voice & Android Auto** settings prompting drivers to set their gig app's navigation option to **Google Maps** (e.g., DoorDash: Account → Settings → Mapping Service → Google Maps) for best Android Auto compatibility.
- **TWA Bridge for Reconciled 5-Platform Order Completions:** Persisted reconciled `OrderCompletionLedgerEntry` records (`BridgedOrderCompletionAction`) in `ShiftPendingActionsStore` (`dedupeKey`, `platform`, `totalPay`, nullable `basePay`/`tip`/`distanceMiles`, `orderCount`, `completedAt`, `updatedAt`), serialized them via `GigCompanionBridge` (`#gc_completed_orders=...`), `ShiftBridgeActionProcessor`, and `GigCompanionDelegationService`, wired live `hashchange` push when foregrounded plus replay-on-resume + in-place breakdown enrichment (`OfferStateTracker.onOrderCompletionEnriched` -> `ShiftStateStore.upsertCompletedOrderBreakdown`), and added `OrderCompletionBridgeTest.kt` (**131/131** unit tests passing across 23 suites; `gigcompanion-debug-2026-12-23-v13.apk`, `9.73 MB`).
- **Multi-Platform Order-Completion Parsers (Uber Eats, Instacart, Walmart Spark & Grubhub):** Added normalized `OrderCompletionSummary` / `OrderCompletionParserRegistry` (`OrderCompletionSummary.kt`), shared read-only `CompletionParserHelpers.kt`, and 4 new platform completion parsers (`UberEatsCompletionParser.kt`, `InstacartCompletionParser.kt`, `SparkCompletionParser.kt`, `GrubhubCompletionParser.kt`) extracting payout/base/tip, optional miles/duration, and stacked `orderCount` with false-positive guards (rejecting incoming offers, active routes, and earnings overview lists) and redraw deduplication; wired all 5 platforms into `OfferStateTracker`, `GigScreenReaderService`, and `ShiftStateStore` (`applyOrderCompletionSummary` / `recordOrderCompletion`), with comprehensive JUnit coverage in `MultiPlatformOrderCompletionParsersTest.kt` (**128/128** unit tests passing across 22 suites; `gigcompanion-debug-2026-12-23-v12.apk`).
- **Minimal Welcome Launch Screen & Dedicated Companion Settings:** Streamlined `MainActivity` (`activity_main.xml`) into a centered launch screen with the GigCompanion logo, local zero-login greeting (`Welcome` / `Welcome, <name>`), a single **Start Driving** button, and a top-right Settings gear opening dedicated `CompanionSettingsActivity` (`activity_companion_settings.xml`) housing Vehicle Preset, Voice & Android Auto, shift-prompt toggle, and Accessibility prominent disclosure + live toggles.
- **Smart Double-Tap Floating Shortcut Toggle & Dynamic Gig-App Icon:** Added `FloatingButtonGestureController` and `DoubleTapAppToggleController` so double-tapping outside GigCompanion saves `lastGigAppPackage` and brings GigCompanion to the foreground, while double-tapping inside GigCompanion returns straight to the last active gig app (with graceful fallback toast). When inside GigCompanion, the floating button dynamically renders the cached launcher icon of the target installed gig app via `packageManager.getApplicationIcon` with a bundled generic delivery-bag/return-arrow vector fallback (`ic_return_gig_app.xml`).
- **Inline Overlay "Report Bug", Pin Note Modal & Share (`X/5`) Actions:** Added **Report Bug** inside the expanded floating menu (temporarily hides overlays for one frame, captures API 30+ `AccessibilityService.takeScreenshot()` + PII-sanitized `AccessibilityNodeInfo` tree dump + device/parser metadata, opens a focusable inline note modal, and submits/queues via `FeedbackClient`), upgraded **Pin** to open an inline note modal attached to the dropped pin, and added **Share** (`OverlayShareHelper.kt`) for zero-PII `?ref=<zone_slug>` 30-mile zone invites and Shift Brag Cards.
- **Pause / Resume GPS Overlay Toggle:** Added an inline **Pause GPS / Resume GPS** control to the native floating menu alongside **Pin**, **Share**, **Snap Receipt**, **+ Cash Tip**, **Report Bug**, **End Shift**, and **Switch App**.
- **Android 11+ `<queries>` Package Visibility:** Declared explicit `<queries>` entries in `AndroidManifest.xml` for supported gig apps (`com.dd.driver`, `com.doordash.driverapp`, `com.ubercab.driver`, `com.instacart.shopper`, `com.walmart.sparkdriver`), `CustomTabsService`, and `http`/`https` without using `QUERY_ALL_PACKAGES`.

### Changed
- **Per-App Default Right-Edge Bubble Y-Offset (`FloatingBubblePositionPolicy`, `FloatingQuickMenuManager`, `GigScreenReaderService`):** Set the default right-edge floating shortcut bubble Y-offset to `52%` (`0.52f`) in DoorDash Dasher (`com.doordash.driverapp`, `com.dd.driver`, `com.dasher.driver`) and standalone Google Maps (`com.google.android.apps.maps`) so it lands cleanly below the upper-right compass and map-layers icons, while keeping other gig apps (Uber Driver/Eats, Instacart Shopper, Grubhub, Walmart Spark) at the `43%` (`0.43f`) default to stay clear of lower offer sheets; forwarded null-package `TYPE_WINDOWS_CHANGED` active-window package transitions (package name only, zero screen text read) so switching into Google Maps repositions the bubble immediately (`142/142` unit tests passing across 25 suites).
- **"No Gig-App Login Required" Welcome & Share Copy Alignment:** Added `<string name="no_gig_app_login_required">No Gig-App Login Required</string>` and a concise gig-app password-free note to the Welcome screen (`activity_main.xml`, `strings.xml`) and updated Companion Settings copy + 30-mile zone share messages (`OverlayShareHelper.kt`, `FloatingShortcutAndBugReportTest.kt`, `WelcomeLaunchAndNoBounceTest.kt`) from "Zero Login Required" to "No Gig-App Login Required".
- **Android Auto `IOT` Shift Status Root Screen (`PaneTemplate`):** Switched `GigCompanionCarAppService` in `AndroidManifest.xml` to `androidx.car.app.category.IOT` (with `automotive_app_desc.xml` `<uses name="template" />`, `minCarApiLevel = 1`, and `androidx.car.app:app:1.7.0`) and simplified `DriverCompanionScreen` to a live `PaneTemplate` displaying current shift status (active/inactive), earnings, miles, and order count from `ShiftStateStore` (`ShiftStatusCarSummaryTest.kt`).
- **Floating Shortcut Menu Cleanup:** Removed the standalone `Quick Note` button from the expanded floating menu in favor of the inline Pin note flow and unified native quick-action controls.

### Fixed
- **Consistent Rapid Gig-App Switching From Floating Shortcut Bubble (`DoubleTapAppToggleController`, `FloatingQuickMenuManager`, `GigScreenReaderService`, `BridgeDispatchActivity`, `GigCompanionDelegationService`):** Switched return-to-gig-app launch flags to `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_REORDER_TO_FRONT`, added `com.dasher.driver` alongside `com.dd.driver` and `com.doordash.driverapp` in `GigPlatform.DOORDASH` / `<queries>` / `accessibility_service_config.xml`, persisted MRU gig-app history in `ShiftStateStore` with full multi-app fallback, marked GigCompanion foregrounded across `BridgeDispatchActivity` and `GigCompanionDelegationService`, and guarded against trailing `TYPE_WINDOW_CONTENT_CHANGED` events and rapid-toggle races so back-and-forth switching never gets stuck or no-ops (`versionCode = 18`, **141/141** unit tests passing across 25 suites, `GigCompanion-v1.3.0-b18-debug.apk`).
- **Order-Completion Deduplication & Single Active Shift Guard:** Added timer-tick-safe & 2-minute window completion fingerprinting in `OfferStateTracker` and persisted `ShiftStateStore` (`KEY_SEEN_COMPLETION_KEYS`) so repeated DoorDash/multi-platform completion redraws never double-count earnings or orders, consumed superseded pending accepted offers on completion (`ShiftPendingActionsStore.consumeMatchingAcceptedOffer`) to eliminate accepted+completed double pay, and added single-active-shift enforcement + stale-shift cleanup (`ShiftStateStore.enforceSingleActiveShift`, `ShiftPendingActionsStore.pruneStaleShiftItems`, `ShiftDeduplicationAndSingleActiveTest.kt`).
- **Unified Single Floating Menu & Live `gc_overlay_active` Sync (`v10` / `v11`):** Emitted `gc_overlay_active=1|0` strictly from `FloatingQuickMenuManager.isShowing()` on overlay attach/detach, TWA resume, and delegation—even while Background Shift GPS is paused—eliminating duplicate or missing floating bubbles inside active shifts.
- **Zero-Bounce TWA Bridge:** Added translucent `BridgeDispatchActivity` and `ShiftBridgeActionProcessor` so web cockpit actions (`Start Shift`, `Pin This Spot`, shift sync) run in the background without bouncing users back over the TWA onto `MainActivity`.
- **Fresh-Install "Start Driving" Crash & Welcome Screen Restore (`v8` / `v9`):** Added `Intent.FLAG_ACTIVITY_NEW_TASK` and safe fallbacks in `GigCompanionBridge.openTwa` / `TwaLauncherActivity` / `MainActivity`, guarded Android 14+ `startForegroundService` and `FOREGROUND_SERVICE_TYPE_LOCATION` via `ShiftServiceStartGuard`, and restored the simplified Welcome launch screen on normal app opens (`117/117` unit tests passing).

## [1.3.0] (Build 17 — `feat/v1.3-auto-capture`) — 2026-12-22

### Milestone v1.3 — Read-Only Multi-App Offer Capture, Floating Offer Overlay & In-App Feedback
- **Opt-In "Auto-Prompt Shift on Gig App Launch" (`v1.3.x` patch, `v1.3.0` / Build 17 held):** Added opt-in Settings toggle *"Prompt to start shift when a gig app opens"* (default OFF in `ShiftStateStore.kt`, `MainActivity.kt`, `activity_main.xml`). Strictly when `isShiftActive == false` and a `TYPE_WINDOW_STATE_CHANGED` event matches one of the 5 allowlisted gig apps (`DoorDash`, `Uber Eats`, `Walmart Spark`, `Instacart`, `Grubhub`), `GigScreenReaderService.kt` reads zero offer content and never silently starts Background Shift GPS—instead posting a high-priority notification (`"[App Name] opened — Start GigCompanion shift?"`, `ShiftLaunchPromptNotifier.kt` + `ShiftLaunchPromptReceiver.kt`) with 1-tap **Start Shift** (notification-interaction FGS exemption) and **Not Now** (2-hour per-app cooldown via `ShiftLaunchPromptEvaluator.kt`; `ShiftLaunchPromptEvaluatorTest.kt`, **97/97** unit tests passing across 19 suites).
- **Draggable Mid-Lower Overlay, Auto Next-Screen Accept/Decline Detection & Lossless TWA Offer Sync (`v1.3.x` patch, `v1.3.0` / Build 17 held):** Anchored `FloatingOfferOverlayManager.kt` in a safe mid-lower zone (`resolveOverlayYOffsetPx`: ~48% height, clamped `>= 160dp` below top-right Decline and `>= 240dp` above bottom Accept) with vertical drag + SharedPreferences Y-offset persistence (`KEY_OFFER_OVERLAY_Y_PX`) and drag handle pill in `overlay_offer_card.xml` (`"Log Offer"` retained as fallback); expanded `DoorDashParser.kt`, `OfferStateTracker.kt` (10s window + replacement-offer detection), and `GigScreenReaderService.kt` to auto-detect next-screen Accepted vs. Declined/Timed-Out transitions and log both (`ShiftStateStore.recordAcceptedOffer` / `recordDeclinedOffer` + non-destructive `ShiftPendingActionsStore.readShiftOffersForShift`); fixed TWA bridge `#gc_pending_offers` drop bug in `GigCompanionBridge.kt` / `TwaLauncherActivity.kt` so accepted and declined offers sync cleanly to the active shift (`DoorDashOverlayAndOfferLoggingTest.kt`; **94/94** unit tests passing across 18 suites).
- **Single-Source Permission Registry, TWA Settings Bridge & Full Rerun Initial Setup (`FeaturePermissionRegistry.kt`):** Added `app.thegigcompanion.permissions.FeaturePermissionRegistry` (`DEFAULT_SPECS`: Location, Accessibility, Notification Access, Display Over Other Apps) as the single source of truth powering both the live ON/OFF Settings rows (`MainActivity` + `gigcompanion://gc-permissions`) and the full **Rerun Initial Setup** walkthrough (`gigcompanion://gc-rerun-setup` & native button, clearing prior `dismissed` flags so every registered permission is re-offered in order via Intro → Opt-In → Prominent Disclosure → OS Settings/Prompt without ever blocking manual Offer Check or Doorstep Pins); added `FeaturePermissionRegistryTest.kt` (**75/75** unit tests passing).
- **Version Bump (`versionCode = 17`, `versionName = "1.3.0"`):** Bumped `app/build.gradle.kts` from Build 15 (`1.2.0`) to Build 17 (`1.3.0`) so debug/release APKs install cleanly over `main` builds (`versionCode` 16/17) without `INSTALL_FAILED_VERSION_DOWNGRADE`.
- **Auto-Capture Root-Cause Fixes, TWA Shift Sync & Privacy-Safe Diagnostics Panel:** Added official Google Play package IDs (`com.doordash.driverapp`, `com.instacart.shopper`) alongside legacy aliases in `GigAppAllowlist.kt` & `accessibility_service_config.xml` (plus `typeViewTextChanged|typeWindowsChanged` and deeper tree traversal `depth 24 / 140 nodes`), wired `gigcompanion://gc-shift-sync` in `GigCompanionBridge` / `TwaLauncherActivity` / `AndroidManifest.xml` so shifts started in the TWA cockpit sync `ShiftStateStore.isActive`, added `DoorstepPinStore.updatePin` parity, and added privacy-safe `AutoCaptureDiagnostics` + collapsible diagnostics line in `MainActivity` (debug builds or `Advanced / Debug` toggle; zero SMS/OTP/banking content or non-allowlisted package names stored; **70/70** unit tests passing via `.\gradlew.bat testDebugUnitTest`).
- **Play-Policy Prominent Disclosure & Live Permission Toggles in `MainActivity` (`76d8ecb`):** Added `AutoCaptureConsentManager`, persisted disclosure consent flags in `ShiftStateStore`, Prominent Disclosure dialog (`dialog_prominent_disclosure.xml`) explicitly naming all 5 apps (`DoorDash`, `Uber Eats`, `Instacart`, `Grubhub`, `Walmart Spark`), active-shift-only read scope, zero automated taps/gestures, ignoring SMS/OTP/banking notifications, local on-device processing, `"Not Now"` (no consent recorded, manual Offer Check & Doorstep Pins stay 100% functional — `pol-2`), and `"I Agree & Open Settings"` (`pol-1`), plus compact live ON/OFF status controls for Screen Reader, Offer Notifications, and Floating Overlay Fallback refreshed in `onResume()` (`AutoCaptureDisclosureAndPermissionsTest.kt`; **67/67** unit tests passing via `.\gradlew.bat testDebugUnitTest`).
- **Read-Only Floating Offer Overlay & Canonical Offer Evaluator (`e99172e`):** Added `OfferEvaluator` (reusing `SimpleVehiclePreset`, user vehicle wear rate in `ShiftStateStore`, and `AutoCompanionHelper.resolveTierColorKey`), threshold-free `OfferOverlayMapper` (`GREEN`/`YELLOW`/`RED` 1:1 tint mapping + matched Doorstep Pin / gate code notes), non-blocking `FloatingOfferOverlayManager` + `overlay_offer_card.xml` (`TYPE_ACCESSIBILITY_OVERLAY` with `SYSTEM_ALERT_WINDOW` fallback, `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL`, translucent stoplight tint/border wash, gated on `isShiftActive == true`, auto-dismiss on offer leave / 30–45s timeout / tap), `GigNotificationListenerService`, and Play-compliant `AndroidManifest.xml` registration for both `GigScreenReaderService` and `GigNotificationListenerService` (`canPerformGestures="false"`, `isAccessibilityTool` unset, all 5 gig apps named in `accessibility_service_description`; **62/62** unit tests passing via `.\gradlew.bat testDebugUnitTest`).
- **In-App "Send Feedback / Report Issue" Dialog (`e1fde98`):** Added `FeedbackClient.kt`, `dialog_feedback.xml`, and `MainActivity.kt` integration wired to `POST https://thegigcompanion.app/api/feedback` (`X-GigCompanion-Client: gigcompanion-android`) using Android's native Photo Picker (`ActivityResultContracts.PickVisualMedia`, zero broad storage permissions, PNG/JPEG/WebP <= 5 MB magic-byte validation), auto-attached device/shift metadata JSON, clear submitting/success/error states, and `FeedbackClientTest.kt` (**57/57** unit tests passing at `e1fde98`).
- **DoorDash Order-Completion Summary Parser & Reconciliation (`a589977`):** Added `DoorDashCompletionSummary`, `DoorDashCompletionSummaryParser` (`com.dd.driver`, `isShiftActive == true`, `"This dash so far"` + `"Continue dashing"` anchors, multi-hour online time, expanded nullable Base Pay / Tip, Platinum priority tier), `(dashTotal, onlineTimeMinutes, offersAccepted, offerPayout)` redraw deduplication, `OfferOutcome.COMPLETED` reconciliation preserving pre-order miles & gate codes, `ShiftStateStore.applyDoorDashCompletionSummary`, and `DoorDashCompletionSummaryParserTest.kt` (**53/53** unit tests passing at `a589977`).
- **5-App Modular Read-Only Capture Suite & Pin-on-Shutter (`1064086`, `c5f6741`, `ffbbd20`, `16fed62`):** Implemented isolated read-only parsers for DoorDash (`com.dd.driver`), Uber Eats (`com.ubercab.driver`), Instacart (`com.instacart.client.shopper`), Grubhub (`com.grubhub.driver`), and Walmart Spark (`com.walmart.sparkdriver`), `OfferStateTracker`, `PinCaptureCoordinator`, `CompletionGpsTrigger`, and native FusedLocationProvider TWA GPS handoff (`083aaa8`).

### Pending on `feat/v1.3-auto-capture`
- Reinstall debug APK on emulator/device and clear QA checklist items `cap-1`–`cap-7` and `pol-1`–`pol-4`.
- Complete pre-submission checklist items `core-3` (battery saver / 2+ hr kill recovery), `sub-1` (60–90s Unlisted YouTube declaration video), and `sub-3` (Play Console App Access demo notes).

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
