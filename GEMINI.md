# GigCompanion Android Agent Instructions

- **Architecture & Stack:** Native Android Kotlin companion (`app.thegigcompanion.android`, API 36 / Min SDK 26) wrapping the local-first PWA (`https://thegigcompanion.app/app`) via Trusted Web Activity (`TwaLauncherActivity` + `GigCompanionBridge`), continuous background shift GPS (`ShiftLocationService` + `ShiftStateStore`), Android Auto `POI` companion (`DriverCompanionScreen`, `CarTtsManager`, `CarNotificationHelper`), read-only 5-app offer/completion capture (`GigScreenReaderService` with `canPerformGestures="false"` and `isAccessibilityTool` unset + `GigNotificationListenerService`), floating quick-action bubble (`FloatingQuickMenuManager`, `FloatingButtonGestureController`), and 4-step onboarding flow (`AndroidOnboardingFlow.kt`).
- **Simple Driver Mode Convention (Enforce on All Future Builds):** Keep `advanced_debug_mode = false` as the default UX in `ShiftStateStore`. All new features MUST present plain-English, glanceable driver UI with zero required manual setup; gate parser logs, raw coordinates, confidence scores, GPS fix counters, and diagnostic/test triggers behind `Settings → Advanced / Debug`.
- **Play Store Isolation:** Keep `REQUEST_INSTALL_PACKAGES`, the APK `FileProvider`, and in-app beta self-update UI strictly inside `debug`/sideload builds (`BuildConfig.ENABLE_BETA_UPDATER` + `app/src/debug/AndroidManifest.xml`), never in Play Store `release` builds.
- **Single Source of Truth Permission Registry:** Every future Android permission-requiring feature MUST be added to `FeaturePermissionRegistry.DEFAULT_SPECS` (`app/src/main/java/app/thegigcompanion/permissions/FeaturePermissionRegistry.kt`) so it automatically surfaces in both in-app Settings (`gigcompanion://gc-permissions`) and **Rerun Initial Setup** (`gigcompanion://gc-rerun-setup`).
- **Onboarding & Initial Setup Sync Rule (Permanent Release Check):** Whenever a new feature requires an **OS permission**, **navigation / Android Auto setting**, or **initial user preference**, the first-time onboarding / initial setup flow (`AndroidOnboardingFlow.kt` + `FeaturePermissionRegistry.DEFAULT_SPECS` and `gigcompanion` `web/src/components/OnboardingWizard.tsx`) **MUST be updated in the same PR**.
- **Setup Walkthrough Sync Rule (Permanent Release Check):** Whenever a setting that a driver could find confusing is added, renamed, changed, or removed, update BOTH walkthroughs and check their rerun buttons in the same PR: **Phone Setup** (`Rerun phone setup`: `AndroidOnboardingFlow.kt` + `FeaturePermissionRegistry.DEFAULT_SPECS`) and **Native Setup** (`Rerun native setup`: `NativeSetupFlow.kt` + `strings.xml`, and `gigcompanion` `web/src/config/nativeSetupCopy.ts` + `NativeSetupWalkthrough.tsx`). If one needs no change, say why in the PR. Keep steps skippable, short enough for 320–412 px screens, and never reset saved data or preferences on a rerun.
- **Android APK Versioning, OneDrive Archiving & R2 `/download` Rule:** For local Windows builds, ALWAYS use `.\scripts\build-and-deploy-onedrive.ps1` (which increments `versionCode`, runs `.\gradlew.bat testDebugUnitTest assembleDebug`, archives previous APKs, and uploads to R2). For cloud releases, trigger `.github/workflows/build-and-publish-beta.yml`.
- **Git Hygiene & Changelog:** Stage, commit, and push verified changes; add user-facing entries under `## [Unreleased]` in `CHANGELOG.md`.

## Future-Proofing, Internationalization & B2B Data Rules

All new features, schema changes, parsers, and UI components MUST follow these architecture rules so the app can scale into international markets (CA, UK, AU, EU), affiliate monetization, and B2B/data licensing without major rewrites:

### 1. Units, Currency & Localization (i18n-ready)
- **No hardcoded US assumptions:** Never hardcode `$`, `mi`, `mpg`, or `USD` in UI components, parsers, or 9:16 share cards.
- **Canonical storage:** Store distances in canonical metric units (meters/km) or paired with the user's explicit unit preference (`imperial` / `metric`). Always read currency symbol and code from the user profile (`USD`, `CAD`, `GBP`, `AUD`).
- **Centralized strings:** Keep user-facing UI labels, onboarding copy, and tooltips in a centralized dictionary/resource file rather than scattering raw text inside business logic so future translations (e.g., French for Canada, Spanish) are drop-in.

### 2. Country-Keyed Tax & Platform Engine
- **Tax rules by jurisdiction:** Never hardcode IRS mileage rates (e.g., `$0.725`/`$0.76`) inline. Keep all tax deduction rates and fiscal-year boundaries in a config/rules map keyed by `country_code` (`US`, `CA`, `UK`, `AU`). In this repo that is `app/src/main/java/app/thegigcompanion/android/tax/MileageRateConfig.kt`; add only published rates, and keep `gigcompanion` `web/src/config/irsMileageRates.ts` in step.
- **Platform/parser registry:** Keep read-only offer parsers modular and keyed by platform ID (`doordash`, `ubereats`, `instacart`, `spark`, `grubhub`, `skipthedishes`, `deliveroo`, `justeat`, `menulog`) so adding regional apps doesn't touch core grading or shift logic.

### 3. Privacy-First Data Separation (B2B / Data Licensing Ready)
- **Strict PII vs. telemetry split:** Keep PII (`email`, `phone`, `vehicle_vin`, `private_gate_codes`, exact home address) in isolated tables completely separated from anonymized operational telemetry (`timestamp`, `city`/`region`/`h3_hex`, `platform_id`, `merchant_category`, `pickup_wait_seconds`, `offer_payout`, `distance_meters`, `net_hourly`).
- **Zero-PII aggregation:** Any future B2B analytics or data-licensing export must query only the anonymized telemetry layer with minimum aggregation thresholds (k-anonymity) so no individual driver or private note can ever be re-identified.
- **GDPR / CCPA readiness:** Maintain a clean, one-click **Export My Data** and **Delete Account & All PII** path for UK/EU and California privacy requirements.

### 4. Multi-Tenant & Fleet/B2B Readiness
- **Workspace/Org ID hook:** Include a nullable `org_id` / `fleet_id` reference on shifts and vehicles so a future small-fleet dashboard can group drivers under one dispatcher without migrating tables.
- **Feature flags & entitlements:** Gate paid tiers (`free`, `pro`, `fleet`) and experimental/regional features via server-driven feature flags rather than hardcoded checks.

### 5. Monetization & Affiliate Hooks
- **Non-intrusive contextual placements:** Route gas cashback, insurance, dash cam, and tax software affiliate links through a single configurable partner registry (with `country_code` filtering and server-side click tracking). Never disrupt core active-delivery safety or double-tap navigation toggles with ads.

### 6. Onboarding Parity Rule (Mandatory)
- Whenever a new feature introduces an OS permission, navigation/Android Auto setting, regional preference (`country_code`, `currency`, `units`), or initial user choice, the **first-time onboarding / initial setup flow** in BOTH `gigcompanion` and `gigcompanion-android` MUST be updated in the same PR.
