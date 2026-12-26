package app.thegigcompanion.android

import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 4-step native Android first-run & rerun onboarding flow (OS-level permissions & handoff only).
 *
 * - [RESTRICTED_SETTINGS]: shown ONLY for sideloaded APKs on Android 13+ (API 33+);
 *   automatically skipped on Google Play Store builds and Android <= 12.
 * - [OVERLAY_AND_ACCESSIBILITY]: read-only Accessibility, Notification Access, and
 *   optional Display Over Other Apps (always via Play-compliant Prominent Disclosure).
 * - [LOCATION_AND_BATTERY]: Precise Location for Shift GPS + Unrestricted Battery tip.
 * - [IN_APP_SETTINGS_HANDOFF]: hands off cleanly back to the existing dashboard task
 *   (or explicit [MainActivity] with `CLEAR_TOP | SINGLE_TOP`) so the driver can finish
 *   app-level preferences (offer minimums, Navigation Mode, Google Maps bubble toggle,
 *   and optional Leaderboard handle) inside the web cockpit without duplicate prompts.
 */
enum class AndroidOnboardingStep {
    RESTRICTED_SETTINGS,
    OVERLAY_AND_ACCESSIBILITY,
    LOCATION_AND_BATTERY,
    IN_APP_SETTINGS_HANDOFF,
}

/**
 * Driver navigation setup mode shared between native Android and the web cockpit.
 * Editable in [CompanionSettingsActivity] and during Web onboarding (`OnboardingWizard.tsx`).
 */
enum class NavigationMode(
    val wireValue: String,
    val displayName: String,
    val subtitle: String,
) {
    PHONE_ONLY(
        wireValue = "phone_only",
        displayName = "Phone-Only",
        subtitle = "Keep gig apps and turn-by-turn maps on your phone screen",
    ),
    ANDROID_AUTO_EXTERNAL_MAPS(
        wireValue = "android_auto",
        displayName = "Android Auto / External Maps",
        subtitle = "Run Google Maps on your car display or split-screen alongside GigCompanion",
    );

    companion object {
        fun fromWireValue(raw: String?): NavigationMode {
            val cleaned = raw?.trim()?.lowercase().orEmpty()
            return when (cleaned) {
                "android_auto", "android_auto_external_maps", "external_maps" -> ANDROID_AUTO_EXTERNAL_MAPS
                else -> PHONE_ONLY
            }
        }
    }
}

/**
 * Outcome evaluated in `onResume()` when returning from Android Settings during
 * [AndroidOnboardingStep.RESTRICTED_SETTINGS].
 */
enum class RestrictedSettingsResumeAction {
    AUTO_ADVANCE,
    HIGHLIGHT_APP_INFO_BUTTON,
    SHOW_INITIAL_STATE,
}

/**
 * Handoff navigation strategy for [AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF]
 * to avoid spawning duplicate Chrome / TWA tasks via raw `ACTION_VIEW` browser intents.
 */
enum class DashboardHandoffAction {
    FINISH_TO_EXISTING_TASK,
    LAUNCH_MAIN_ACTIVITY_CLEAR_TOP,
}

/**
 * Plain-English copy for each step of [AndroidOnboardingFlow].
 */
data class AndroidOnboardingStepCopy(
    val step: AndroidOnboardingStep,
    val title: String,
    val heading: String,
    val body: String,
    val primaryCta: String,
    val secondaryCta: String,
)

/**
 * Structured copy for the guided two-button [AndroidOnboardingStep.RESTRICTED_SETTINGS] step.
 */
data class RestrictedSettingsGuidance(
    val button1Label: String,
    val button1NoteHtml: String,
    val button2Label: String,
    val button2NoteHtml: String,
    val skipLinkLabel: String,
)

/**
 * Pure, unit-testable session state for stepping through [AndroidOnboardingFlow].
 */
data class AndroidOnboardingSession(
    val steps: List<AndroidOnboardingStep>,
    val currentIndex: Int = 0,
    val hasVisitedAccessibilityForUnlock: Boolean = false,
) {
    val currentStep: AndroidOnboardingStep?
        get() = steps.getOrNull(currentIndex)

    val totalSteps: Int
        get() = steps.size

    val stepNumber: Int
        get() = (currentIndex + 1).coerceAtMost(totalSteps.coerceAtLeast(1))

    val isComplete: Boolean
        get() = currentIndex >= steps.size

    fun advance(): AndroidOnboardingSession = copy(currentIndex = currentIndex + 1)

    fun markVisitedAccessibilityForUnlock(): AndroidOnboardingSession =
        copy(hasVisitedAccessibilityForUnlock = true)
}

/**
 * Pure, unit-testable controller for the 4-step native Android onboarding flow.
 *
 * Permanent Onboarding Sync Rule:
 * Whenever a new feature requires an OS permission, navigation/Android Auto setting,
 * or initial user preference, this flow MUST be updated in the same PR alongside
 * `FeaturePermissionRegistry.DEFAULT_SPECS` and the web `OnboardingWizard`.
 */
object AndroidOnboardingFlow {

    const val ANDROID_13_API_LEVEL = 33
    const val PLAY_STORE_INSTALLER_PACKAGE = "com.android.vending"
    const val DASHBOARD_HANDOFF_INTENT_FLAGS =
        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

    val restrictedSettingsGuidance = RestrictedSettingsGuidance(
        button1Label = "Open Accessibility (to unlock)",
        button1NoteHtml = "Tap <b>GigCompanion</b> and try toggling it on once. If Android shows 'Restricted setting', tap <b>OK</b>, then press Back to return here.",
        button2Label = "Open App Info → Allow restricted settings",
        button2NoteHtml = "Tap <b>⋮</b> (top-right) → <b>Allow restricted settings</b> and confirm with your PIN or fingerprint. On some Android builds, this option appears near the bottom under <b>Advanced</b>. Once allowed, go back to Accessibility to turn GigCompanion on.",
        skipLinkLabel = "Skip / I don't see the 3 dots",
    )

    /**
     * Resolves the ordered list of OS-level onboarding steps for the given Android SDK level
     * and build distribution channel.
     *
     * - [AndroidOnboardingStep.RESTRICTED_SETTINGS] is included ONLY when
     *   [isSideloadedBuild] is `true` AND [sdkInt] >= 33 (Android 13+).
     * - Play Store builds (`isSideloadedBuild == false`) and Android <= 12 skip
     *   `RESTRICTED_SETTINGS` and start directly at [AndroidOnboardingStep.OVERLAY_AND_ACCESSIBILITY].
     */
    fun resolveSteps(
        sdkInt: Int = Build.VERSION.SDK_INT,
        isSideloadedBuild: Boolean,
    ): List<AndroidOnboardingStep> {
        val steps = mutableListOf<AndroidOnboardingStep>()
        if (isSideloadedBuild && sdkInt >= ANDROID_13_API_LEVEL) {
            steps.add(AndroidOnboardingStep.RESTRICTED_SETTINGS)
        }
        steps.add(AndroidOnboardingStep.OVERLAY_AND_ACCESSIBILITY)
        steps.add(AndroidOnboardingStep.LOCATION_AND_BATTERY)
        steps.add(AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF)
        return steps
    }

    /**
     * Pure helper determining whether this installation should be treated as a sideloaded APK
     * (requiring Android 13+ "Allow restricted settings") vs. a Google Play Store install.
     */
    fun isSideloadedDistribution(
        enableBetaUpdater: Boolean,
        installerPackageName: String?,
    ): Boolean {
        if (enableBetaUpdater) return true
        val normalized = installerPackageName?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return false
        return normalized != PLAY_STORE_INSTALLER_PACKAGE
    }

    /**
     * Runtime helper checking whether the current app installation is a sideloaded APK.
     */
    fun isSideloadedBuild(context: Context): Boolean {
        val installer = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        } catch (_: Exception) {
            null
        }
        return isSideloadedDistribution(
            enableBetaUpdater = BuildConfig.ENABLE_BETA_UPDATER,
            installerPackageName = installer,
        )
    }

    /**
     * Builds a fresh [AndroidOnboardingSession].
     */
    fun createSession(
        sdkInt: Int = Build.VERSION.SDK_INT,
        isSideloadedBuild: Boolean,
        hasVisitedAccessibilityForUnlock: Boolean = false,
    ): AndroidOnboardingSession {
        return AndroidOnboardingSession(
            steps = resolveSteps(sdkInt = sdkInt, isSideloadedBuild = isSideloadedBuild),
            currentIndex = 0,
            hasVisitedAccessibilityForUnlock = hasVisitedAccessibilityForUnlock,
        )
    }

    /**
     * Evaluates what [CompanionSettingsActivity.onResume] should do after returning from
     * Android Settings during [AndroidOnboardingStep.RESTRICTED_SETTINGS].
     */
    fun resolveRestrictedSettingsResumeAction(
        isAccessibilityEnabled: Boolean,
        hasVisitedAccessibilityForUnlock: Boolean,
    ): RestrictedSettingsResumeAction = when {
        isAccessibilityEnabled -> RestrictedSettingsResumeAction.AUTO_ADVANCE
        hasVisitedAccessibilityForUnlock -> RestrictedSettingsResumeAction.HIGHLIGHT_APP_INFO_BUTTON
        else -> RestrictedSettingsResumeAction.SHOW_INITIAL_STATE
    }

    /**
     * Resolves how [AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF] returns to the dashboard:
     * - If launched from an existing TWA task, simply finish [CompanionSettingsActivity] to
     *   return cleanly to the existing task without spawning a duplicate Chrome/TWA instance.
     * - Otherwise (first-run Welcome or standalone Settings), route via explicit [MainActivity]
     *   with `FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP` (never a raw `ACTION_VIEW` URL).
     */
    fun resolveDashboardHandoffAction(launchedFromExistingTwa: Boolean): DashboardHandoffAction =
        if (launchedFromExistingTwa) {
            DashboardHandoffAction.FINISH_TO_EXISTING_TASK
        } else {
            DashboardHandoffAction.LAUNCH_MAIN_ACTIVITY_CLEAR_TOP
        }

    /**
     * Builds an explicit [MainActivity] handoff intent (never a raw `ACTION_VIEW` browser URL)
     * with `FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_SINGLE_TOP`.
     */
    fun buildDashboardHandoffIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_DIRECT_TO_TWA, true)
            addFlags(DASHBOARD_HANDOFF_INTENT_FLAGS)
        }

    /**
     * Returns whether first-run native onboarding should launch when tapping "Start Driving"
     * on the Welcome screen.
     */
    fun shouldRunFirstTimeOnboarding(
        androidOnboardingCompleted: Boolean,
        welcomeCompleted: Boolean,
    ): Boolean = !androidOnboardingCompleted && !welcomeCompleted

    /**
     * Plain-English copy for each onboarding step (Simple Driver Mode compliant).
     */
    fun copyFor(step: AndroidOnboardingStep): AndroidOnboardingStepCopy = when (step) {
        AndroidOnboardingStep.RESTRICTED_SETTINGS -> AndroidOnboardingStepCopy(
            step = step,
            title = "Unlock Beta Settings",
            heading = "Allow Restricted Settings (Android 13+ Beta APK)",
            body = "Android hides \"Allow restricted settings\" until you attempt to enable GigCompanion in Accessibility once.",
            primaryCta = restrictedSettingsGuidance.button1Label,
            secondaryCta = restrictedSettingsGuidance.skipLinkLabel,
        )
        AndroidOnboardingStep.OVERLAY_AND_ACCESSIBILITY -> AndroidOnboardingStepCopy(
            step = step,
            title = "Offer Overlay & Reader",
            heading = "Hands-free offer grading & floating bubble",
            body = "Enable the read-only Screen Reader, Offer Notifications, and optional Display Over Other Apps so GigCompanion can grade offers and show your floating shortcut bubble during active shifts. Never taps or logs into gig apps.",
            primaryCta = "Review & Enable",
            secondaryCta = "Not Now",
        )
        AndroidOnboardingStep.LOCATION_AND_BATTERY -> AndroidOnboardingStepCopy(
            step = step,
            title = "GPS & Battery",
            heading = "Keep Shift GPS running in the background",
            body = "Allow Precise Location for automatic 2026 IRS mileage tracking and exact Doorstep Pins. Setting Battery to Unrestricted prevents Android from pausing your shift GPS when you switch to DoorDash or Google Maps.",
            primaryCta = "Allow Location",
            secondaryCta = "Battery Settings / Next",
        )
        AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF -> AndroidOnboardingStepCopy(
            step = step,
            title = "Ready to Drive",
            heading = "Android permissions ready",
            body = "Head to your dashboard to set offer minimums, navigation mode, and your optional Leaderboard @handle — or review native Android settings anytime.",
            primaryCta = "Done — Go to Dashboard",
            secondaryCta = "Review Native Settings",
        )
    }
}
