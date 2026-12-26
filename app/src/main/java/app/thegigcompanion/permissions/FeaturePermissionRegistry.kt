package app.thegigcompanion.permissions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.AutoCaptureConsentManager
import app.thegigcompanion.capture.AutoCapturePermissionType
import app.thegigcompanion.capture.PermissionTapAction

/**
 * How Android requests/grants a registered permission.
 */
enum class PermissionKind {
    /** Standard Android runtime permission dialog (e.g., Location). */
    RUNTIME,

    /** Special Android Settings screen (e.g., Accessibility, Notification Access, Overlay). */
    SPECIAL_SETTINGS,
}

/**
 * Single-source descriptor for any Android permission used by GigCompanion.
 *
 * RULE (enforced across README.md and ROADMAP.md):
 * Every future Android permission-requiring feature MUST be added to
 * [FeaturePermissionRegistry.DEFAULT_SPECS] so it automatically appears in:
 * 1. The live ON/OFF Permissions Settings list (`MainActivity` + TWA Settings bridge)
 * 2. The full "Rerun Initial Setup" walkthrough (Intro -> Opt-In -> Disclosure -> OS Prompt/Settings)
 */
data class FeaturePermissionSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val introHeading: String,
    val introBody: String,
    val kind: PermissionKind,
    val requiresProminentDisclosure: Boolean,
    val runtimePermissions: List<String> = emptyList(),
    val autoCaptureType: AutoCapturePermissionType? = null,
    val isRequiredForCore: Boolean = false,
    val isGranted: (Context) -> Boolean,
    val settingsIntentFactory: ((Context) -> Intent)? = null,
)

/**
 * Pure step decision for a single permission inside the setup walkthrough.
 */
enum class OnboardingStepOutcome {
    SHOW_PROMINENT_DISCLOSURE,
    LAUNCH_RUNTIME_PROMPT,
    OPEN_SETTINGS_DIRECTLY,
    SKIPPED_NOT_NOW,
}

/**
 * Pure, testable session state for walking through every permission in [FeaturePermissionRegistry].
 */
data class PermissionSetupSession(
    val steps: List<FeaturePermissionSpec>,
    val currentIndex: Int = 0,
    val isRerun: Boolean = true,
) {
    val currentSpec: FeaturePermissionSpec?
        get() = steps.getOrNull(currentIndex)

    val totalSteps: Int
        get() = steps.size

    val isComplete: Boolean
        get() = currentIndex >= steps.size

    fun advance(): PermissionSetupSession = copy(currentIndex = currentIndex + 1)
}

/**
 * Single Source of Truth Permission Registry for GigCompanion Android.
 *
 * Adding a new [FeaturePermissionSpec] to [DEFAULT_SPECS] automatically surfaces it in:
 * - In-app Settings (`gigcompanion://gc-permissions` -> `MainActivity` Permissions card)
 * - "Rerun Initial Setup" (`gigcompanion://gc-rerun-setup` & native button)
 */
object FeaturePermissionRegistry {
    const val ID_LOCATION = "location"
    const val ID_ACCESSIBILITY = "accessibility"
    const val ID_NOTIFICATION_LISTENER = "notification_listener"
    const val ID_OVERLAY_FALLBACK = "overlay_fallback"

    val DEFAULT_SPECS: List<FeaturePermissionSpec> = listOf(
        FeaturePermissionSpec(
            id = ID_LOCATION,
            title = "Shift GPS Location",
            subtitle = "Automatic tax mileage & Doorstep Pin coordinates",
            introHeading = "Track shift miles & save exact doors",
            introBody = "Allows GigCompanion to track IRS mileage while a shift is active and pin tricky apartment gates or loading docks with one tap.",
            kind = PermissionKind.RUNTIME,
            requiresProminentDisclosure = false,
            runtimePermissions = listOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
            isRequiredForCore = false,
            isGranted = ::isLocationGranted,
        ),
        FeaturePermissionSpec(
            id = ID_ACCESSIBILITY,
            title = "Screen Reader",
            subtitle = "GigScreenReaderService · Accessibility",
            introHeading = "Read offer cards hands-free during shifts",
            introBody = "Strictly read-only while your shift is active on DoorDash, Uber Eats, Instacart, Grubhub, and Walmart Spark. Calculates real $/hr and $/mi without auto-tapping.",
            kind = PermissionKind.SPECIAL_SETTINGS,
            requiresProminentDisclosure = true,
            autoCaptureType = AutoCapturePermissionType.ACCESSIBILITY,
            isRequiredForCore = false,
            isGranted = { ctx -> AutoCaptureConsentManager.isAccessibilityServiceEnabled(ctx) },
            settingsIntentFactory = { ctx ->
                AutoCaptureConsentManager.buildSettingsIntent(ctx, AutoCapturePermissionType.ACCESSIBILITY)
            },
        ),
        FeaturePermissionSpec(
            id = ID_NOTIFICATION_LISTENER,
            title = "Offer Notifications",
            subtitle = "GigNotificationListenerService · Notification Access",
            introHeading = "Catch incoming offer & tip alerts",
            introBody = "Reads offer and tip notifications only from the 5 supported delivery apps during active shifts. Personal SMS, OTP codes, and banking alerts are ignored.",
            kind = PermissionKind.SPECIAL_SETTINGS,
            requiresProminentDisclosure = true,
            autoCaptureType = AutoCapturePermissionType.NOTIFICATION_LISTENER,
            isRequiredForCore = false,
            isGranted = { ctx -> AutoCaptureConsentManager.isNotificationListenerEnabled(ctx) },
            settingsIntentFactory = { ctx ->
                AutoCaptureConsentManager.buildSettingsIntent(ctx, AutoCapturePermissionType.NOTIFICATION_LISTENER)
            },
        ),
        FeaturePermissionSpec(
            id = ID_OVERLAY_FALLBACK,
            title = "Floating Overlay Fallback",
            subtitle = "Display Over Other Apps · Optional",
            introHeading = "Show Green / Yellow / Red offer card overlay",
            introBody = "Optional fallback permission that lets GigCompanion draw a non-blocking offer grade card on top of gig apps if the built-in accessibility overlay is unavailable.",
            kind = PermissionKind.SPECIAL_SETTINGS,
            requiresProminentDisclosure = true,
            autoCaptureType = AutoCapturePermissionType.OVERLAY_FALLBACK,
            isRequiredForCore = false,
            isGranted = { ctx -> AutoCaptureConsentManager.isOverlayFallbackEnabled(ctx) },
            settingsIntentFactory = { ctx ->
                AutoCaptureConsentManager.buildSettingsIntent(ctx, AutoCapturePermissionType.OVERLAY_FALLBACK)
            },
        ),
    )

    /**
     * Returns all permissions to display in the Settings Permissions section, in registry order.
     */
    fun getSettingsItems(
        specs: List<FeaturePermissionSpec> = DEFAULT_SPECS,
    ): List<FeaturePermissionSpec> = specs.toList()

    /**
     * Resolves the ordered list of permissions to walk through during setup.
     *
     * - When [isRerun] is `true` ("Rerun Initial Setup"): ignores [dismissedIds] and [grantedIds]
     *   so EVERY registered permission is offered in order, allowing drivers to enable previously
     *   skipped permissions or review current ones.
     * - When [isRerun] is `false` (first-run / passive check): skips permissions that are already
     *   granted or previously dismissed ("Not Now") so drivers are never nagged.
     */
    fun buildOnboardingSequence(
        specs: List<FeaturePermissionSpec> = DEFAULT_SPECS,
        dismissedIds: Set<String> = emptySet(),
        grantedIds: Set<String> = emptySet(),
        isRerun: Boolean = false,
    ): List<FeaturePermissionSpec> {
        if (isRerun) {
            return specs.toList()
        }
        return specs.filter { spec ->
            spec.id !in dismissedIds && spec.id !in grantedIds
        }
    }

    /**
     * Clears persisted `dismissed` permission flags and starts a fresh full-registry Rerun Initial
     * Setup session across every spec in [specs].
     */
    fun startRerunSetupSession(
        context: Context,
        specs: List<FeaturePermissionSpec> = DEFAULT_SPECS,
    ): PermissionSetupSession {
        ShiftStateStore.clearDismissedPermissionIds(context)
        return PermissionSetupSession(
            steps = buildOnboardingSequence(specs = specs, dismissedIds = emptySet(), isRerun = true),
            currentIndex = 0,
            isRerun = true,
        )
    }

    /**
     * Pure version of [startRerunSetupSession] for unit tests (takes current dismissed set and
     * returns both cleared dismissed set + full ordered session).
     */
    fun startRerunSetupSessionPure(
        specs: List<FeaturePermissionSpec> = DEFAULT_SPECS,
        priorDismissedIds: Set<String> = emptySet(),
    ): Pair<Set<String>, PermissionSetupSession> {
        val clearedDismissed = emptySet<String>()
        val sequence = buildOnboardingSequence(
            specs = specs,
            dismissedIds = priorDismissedIds, // intentionally ignored when isRerun = true
            isRerun = true,
        )
        return clearedDismissed to PermissionSetupSession(
            steps = sequence,
            currentIndex = 0,
            isRerun = true,
        )
    }

    /**
     * Resolves what happens when the driver taps a permission row in Settings.
     * Preserves Play Policy `pol-1` (OFF special permission -> Prominent Disclosure first).
     */
    fun resolveSettingsRowAction(
        spec: FeaturePermissionSpec,
        isCurrentlyGranted: Boolean,
    ): OnboardingStepOutcome {
        return when (spec.kind) {
            PermissionKind.RUNTIME -> {
                if (isCurrentlyGranted) {
                    OnboardingStepOutcome.OPEN_SETTINGS_DIRECTLY
                } else {
                    OnboardingStepOutcome.LAUNCH_RUNTIME_PROMPT
                }
            }
            PermissionKind.SPECIAL_SETTINGS -> {
                if (!isCurrentlyGranted && spec.requiresProminentDisclosure) {
                    val tapAction = AutoCaptureConsentManager.resolveToggleTapAction(false)
                    if (tapAction == PermissionTapAction.SHOW_PROMINENT_DISCLOSURE) {
                        OnboardingStepOutcome.SHOW_PROMINENT_DISCLOSURE
                    } else {
                        OnboardingStepOutcome.OPEN_SETTINGS_DIRECTLY
                    }
                } else {
                    OnboardingStepOutcome.OPEN_SETTINGS_DIRECTLY
                }
            }
        }
    }

    /**
     * Resolves what happens when the driver taps "Turn It On" inside a setup step.
     */
    fun resolveOptInTurnOnAction(spec: FeaturePermissionSpec): OnboardingStepOutcome {
        return when {
            spec.kind == PermissionKind.RUNTIME -> OnboardingStepOutcome.LAUNCH_RUNTIME_PROMPT
            spec.requiresProminentDisclosure -> OnboardingStepOutcome.SHOW_PROMINENT_DISCLOSURE
            else -> OnboardingStepOutcome.OPEN_SETTINGS_DIRECTLY
        }
    }

    /**
     * Pure helper when the driver taps "Not Now" during setup: records dismissal for non-rerun
     * flows, never records disclosure consent, and guarantees manual flows remain enabled.
     */
    fun onStepDismissedNotNow(
        spec: FeaturePermissionSpec,
        currentDismissed: Set<String>,
    ): Pair<Set<String>, Boolean> {
        val declined = AutoCaptureConsentManager.onDisclosureDeclined()
        val updatedDismissed = currentDismissed + spec.id
        return updatedDismissed to declined.manualFlowsRemainEnabled
    }

    fun findById(
        id: String,
        specs: List<FeaturePermissionSpec> = DEFAULT_SPECS,
    ): FeaturePermissionSpec? = specs.firstOrNull { it.id == id }

    fun isLocationGranted(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }
}
