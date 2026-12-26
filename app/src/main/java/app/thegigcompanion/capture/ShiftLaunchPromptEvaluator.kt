package app.thegigcompanion.capture

/**
 * Pure input model for deciding whether to post the opt-in 1-tap
 * "Start GigCompanion shift?" notification when an allowlisted gig app opens off-duty.
 */
data class ShiftLaunchPromptInput(
    val packageName: String?,
    val isWindowStateChanged: Boolean,
    val isShiftActive: Boolean,
    val isOptInEnabled: Boolean,
    val nowMs: Long,
    val cooldownUntilMs: Long = 0L,
    val lastPostedAtMs: Long = 0L,
)

/**
 * Pure decision output from [ShiftLaunchPromptEvaluator].
 */
data class ShiftLaunchPromptDecision(
    val shouldPrompt: Boolean,
    val platform: GigPlatform? = null,
    val title: String? = null,
    val body: String? = null,
)

/**
 * Pure, testable evaluator for opt-in "Auto-Prompt Shift on Gig App Launch".
 *
 * Guarantees:
 * - Default OFF: never prompts unless [ShiftLaunchPromptInput.isOptInEnabled] is `true`.
 * - Strictly off-duty: never prompts when [ShiftLaunchPromptInput.isShiftActive] is `true`.
 * - Strictly structural event: only triggers on `TYPE_WINDOW_STATE_CHANGED`, never on content bursts.
 * - Strict 5-app allowlist ([GigPlatform.fromPackage]): DoorDash, Uber Eats, Walmart Spark,
 *   Instacart, and Grubhub only.
 * - Respects per-app 2-hour "Not Now" cooldown ([NOT_NOW_COOLDOWN_MS]) and a short 60-second
 *   re-post dedupe window ([POST_DEDUPE_WINDOW_MS]) so in-app activity transitions never spam.
 * - Never reads screen content and never silently starts background foreground services.
 */
object ShiftLaunchPromptEvaluator {
    const val NOT_NOW_COOLDOWN_MS: Long = 2L * 60L * 60L * 1000L // 2 hours
    const val POST_DEDUPE_WINDOW_MS: Long = 60_000L // 60 seconds

    fun resolveAllowlistedPlatform(packageName: String?): GigPlatform? {
        return GigPlatform.fromPackage(packageName)
    }

    fun computeNotNowCooldownUntilMs(nowMs: Long): Long {
        return nowMs + NOT_NOW_COOLDOWN_MS
    }

    fun evaluate(input: ShiftLaunchPromptInput): ShiftLaunchPromptDecision {
        if (!input.isOptInEnabled) return ShiftLaunchPromptDecision(shouldPrompt = false)
        if (input.isShiftActive) return ShiftLaunchPromptDecision(shouldPrompt = false)
        if (!input.isWindowStateChanged) return ShiftLaunchPromptDecision(shouldPrompt = false)

        val platform = resolveAllowlistedPlatform(input.packageName)
            ?: return ShiftLaunchPromptDecision(shouldPrompt = false)

        if (input.cooldownUntilMs > 0L && input.nowMs < input.cooldownUntilMs) {
            return ShiftLaunchPromptDecision(shouldPrompt = false, platform = platform)
        }
        if (input.lastPostedAtMs > 0L &&
            input.nowMs >= input.lastPostedAtMs &&
            (input.nowMs - input.lastPostedAtMs) < POST_DEDUPE_WINDOW_MS
        ) {
            return ShiftLaunchPromptDecision(shouldPrompt = false, platform = platform)
        }

        val title = "${platform.displayName} opened — Start GigCompanion shift?"
        val body = "Tap Start Shift to track mileage and show live offer grades."
        return ShiftLaunchPromptDecision(
            shouldPrompt = true,
            platform = platform,
            title = title,
            body = body,
        )
    }
}
