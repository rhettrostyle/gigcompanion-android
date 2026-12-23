package app.thegigcompanion.android

/**
 * Pure inputs describing whether the driver has already completed onboarding / permissions
 * and should be routed straight into the TWA Shift tab on app launch.
 */
data class WelcomeLaunchContext(
    val welcomeCompleted: Boolean = false,
    val isShiftActive: Boolean = false,
    val autoCaptureDisclosureAccepted: Boolean = false,
    val locationGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val notificationListenerEnabled: Boolean = false,
    val forceStayOnWelcome: Boolean = false,
)

/**
 * Pure routing & greeting helpers for the streamlined [MainActivity] Welcome Screen.
 * Zero login required — display names live strictly in local SharedPreferences.
 */
object WelcomeLaunchRouter {
    const val MAX_DISPLAY_NAME_LENGTH = 32

    /**
     * Returns `true` for returning users who have already completed onboarding/permissions
     * (or have an active shift) so launcher taps go straight to the TWA Shift tab (`/`)
     * instead of stopping on [MainActivity].
     */
    fun shouldRouteDirectlyToTwa(ctx: WelcomeLaunchContext): Boolean {
        if (ctx.forceStayOnWelcome) return false
        return ctx.welcomeCompleted ||
            ctx.isShiftActive ||
            ctx.autoCaptureDisclosureAccepted ||
            ctx.locationGranted ||
            ctx.accessibilityEnabled ||
            ctx.notificationListenerEnabled
    }

    /**
     * Sanitizes an optional local-only display name / handle for the Welcome greeting.
     */
    fun sanitizeLocalDisplayName(raw: String?): String? {
        val cleaned = raw
            ?.replace(Regex("[\\p{Cntrl}]+"), " ")
            ?.trim()
            ?.replace(Regex("\\s+"), " ")
            ?.take(MAX_DISPLAY_NAME_LENGTH)
            ?.trim()
            .orEmpty()
        return cleaned.ifEmpty { null }
    }

    /**
     * Returns `"Welcome"` when no local display name is saved, or `"Welcome, <name>"`
     * when the driver has saved a local display name / handle in preferences.
     */
    fun formatWelcomeGreeting(localDisplayName: String?): String {
        val cleaned = sanitizeLocalDisplayName(localDisplayName)
        return if (cleaned != null) "Welcome, $cleaned" else "Welcome"
    }
}
