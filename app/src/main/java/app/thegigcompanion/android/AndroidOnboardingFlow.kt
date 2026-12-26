package app.thegigcompanion.android

import android.content.Context
import android.os.Build

/**
 * 5-step native Android first-run & rerun onboarding flow.
 *
 * - [RESTRICTED_SETTINGS]: shown ONLY for sideloaded APKs on Android 13+ (API 33+);
 *   automatically skipped on Google Play Store builds and Android <= 12.
 * - [OVERLAY_AND_ACCESSIBILITY]: read-only Accessibility, Notification Access, and
 *   optional Display Over Other Apps (always via Play-compliant Prominent Disclosure).
 * - [LOCATION_AND_BATTERY]: Precise Location for Shift GPS + Unrestricted Battery tip.
 * - [NAVIGATION_AND_ANDROID_AUTO]: Navigation Mode (`Phone-Only` vs `Android Auto / External Maps`)
 *   and the floating bubble `"Toggle to Google Maps while navigating"` switch.
 * - [IN_APP_SETTINGS_HANDOFF]: hands off cleanly into the TWA web cockpit so the driver
 *   can finish offer minimums, optional Leaderboard handle, or start driving immediately.
 */
enum class AndroidOnboardingStep {
    RESTRICTED_SETTINGS,
    OVERLAY_AND_ACCESSIBILITY,
    LOCATION_AND_BATTERY,
    NAVIGATION_AND_ANDROID_AUTO,
    IN_APP_SETTINGS_HANDOFF,
}

/**
 * Driver navigation setup mode shared between native Android and the web cockpit.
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
 * Pure, unit-testable session state for stepping through [AndroidOnboardingFlow].
 */
data class AndroidOnboardingSession(
    val steps: List<AndroidOnboardingStep>,
    val currentIndex: Int = 0,
    val navigationMode: NavigationMode = NavigationMode.PHONE_ONLY,
    val bubbleMapsToggleEnabled: Boolean = false,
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

    fun withNavigationPrefs(
        mode: NavigationMode,
        bubbleMapsToggle: Boolean,
    ): AndroidOnboardingSession = copy(
        navigationMode = mode,
        bubbleMapsToggleEnabled = bubbleMapsToggle,
    )
}

/**
 * Pure, unit-testable controller for the 5-step native Android onboarding flow.
 *
 * Permanent Onboarding Sync Rule:
 * Whenever a new feature requires an OS permission, navigation/Android Auto setting,
 * or initial user preference, this flow MUST be updated in the same PR alongside
 * `FeaturePermissionRegistry.DEFAULT_SPECS` and the web `OnboardingWizard`.
 */
object AndroidOnboardingFlow {

    const val ANDROID_13_API_LEVEL = 33
    const val PLAY_STORE_INSTALLER_PACKAGE = "com.android.vending"

    /**
     * Resolves the ordered list of onboarding steps for the given Android SDK level
     * and build distribution channel.
     *
     * - [AndroidOnboardingStep.RESTRICTED_SETTINGS] is included ONLY when
     *   [isSideloadedBuild] is `true` AND [sdkInt] >= 33 (Android 13+).
     * - Play Store builds (`isSideloadedBuild == false`) skip `RESTRICTED_SETTINGS`
     *   and start directly at [AndroidOnboardingStep.OVERLAY_AND_ACCESSIBILITY].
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
        steps.add(AndroidOnboardingStep.NAVIGATION_AND_ANDROID_AUTO)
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
     * Builds a fresh [AndroidOnboardingSession] preloaded with the driver's saved navigation prefs.
     */
    fun createSession(
        sdkInt: Int = Build.VERSION.SDK_INT,
        isSideloadedBuild: Boolean,
        navigationMode: NavigationMode = NavigationMode.PHONE_ONLY,
        bubbleMapsToggleEnabled: Boolean = false,
    ): AndroidOnboardingSession {
        return AndroidOnboardingSession(
            steps = resolveSteps(sdkInt = sdkInt, isSideloadedBuild = isSideloadedBuild),
            currentIndex = 0,
            navigationMode = navigationMode,
            bubbleMapsToggleEnabled = bubbleMapsToggleEnabled,
        )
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
            body = "Because this is a sideloaded Founding Beta APK, Android locks Accessibility until you tap App Info -> ⋮ (top-right) -> \"Allow restricted settings\". Tap below to open App Info now, then come back.",
            primaryCta = "Open App Info",
            secondaryCta = "Already Allowed / Skip",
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
        AndroidOnboardingStep.NAVIGATION_AND_ANDROID_AUTO -> AndroidOnboardingStepCopy(
            step = step,
            title = "Navigation & Maps",
            heading = "Choose how you navigate on shifts",
            body = "Pick Phone-Only or Android Auto / External Maps, and choose whether double-tapping the floating bubble should toggle straight to Google Maps while you're navigating.",
            primaryCta = "Save & Continue",
            secondaryCta = "Use Defaults",
        )
        AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF -> AndroidOnboardingStepCopy(
            step = step,
            title = "Ready to Drive",
            heading = "Finish your quick cockpit setup",
            body = "Next, open GigCompanion to set your offer minimums, vehicle preset, and optional Leaderboard @handle (or stay anonymous). You can re-run this setup anytime in Settings.",
            primaryCta = "Open GigCompanion",
            secondaryCta = "Stay in Settings",
        )
    }
}
