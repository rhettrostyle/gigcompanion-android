package app.thegigcompanion.android

import androidx.annotation.StringRes

/**
 * Steps of the Native Setup walkthrough: plain-English explanations of the in-app switches on
 * [CompanionSettingsActivity]. Android permissions stay in [AndroidOnboardingFlow] (phone setup).
 *
 * Setup Walkthrough Rule: when a setting that could confuse drivers is added or changed, update
 * this flow and the web `NativeSetupWalkthrough.tsx` in the same PR.
 */
enum class NativeSetupStep(
    @StringRes val titleRes: Int,
    @StringRes val bodyRes: Int,
) {
    AUTO_CAPTURE(R.string.native_setup_capture_title, R.string.native_setup_capture_body),
    FLOATING_BUTTON(R.string.native_setup_bubble_title, R.string.native_setup_bubble_body),
    OFFER_CARD(R.string.native_setup_offer_title, R.string.native_setup_offer_body),
    PRIVATE_PINS(R.string.native_setup_pins_title, R.string.native_setup_pins_body),
    VOICE_ALERTS(R.string.native_setup_voice_title, R.string.native_setup_voice_body),
    MAPS_AND_AUTO(R.string.native_setup_maps_title, R.string.native_setup_maps_body),
    APP_SETTINGS(R.string.native_setup_app_title, R.string.native_setup_app_body),
}

/** How the last step returns to the web cockpit. */
enum class NativeSetupFinishAction {
    /** The web walkthrough opened this screen and is still waiting underneath. */
    RETURN_TO_WEB_WALKTHROUGH,

    /** Started on this screen, so open the web half (offer minimums, gas, Status Cushion). */
    OPEN_WEB_WALKTHROUGH,
}

/**
 * Walkthrough position only. It never holds or writes settings, so re-running, going back, or
 * skipping cannot reset a driver's saved choices.
 */
data class NativeSetupSession(
    val startedFromWeb: Boolean = false,
    val currentIndex: Int = 0,
) {
    val currentStep: NativeSetupStep get() = NativeSetupStep.entries[currentIndex]
    val stepNumber: Int get() = currentIndex + 1
    val totalSteps: Int get() = NativeSetupStep.entries.size
    val isFirst: Boolean get() = currentIndex == 0
    val isLast: Boolean get() = currentIndex == NativeSetupStep.entries.lastIndex

    val finishAction: NativeSetupFinishAction
        get() = if (startedFromWeb) {
            NativeSetupFinishAction.RETURN_TO_WEB_WALKTHROUGH
        } else {
            NativeSetupFinishAction.OPEN_WEB_WALKTHROUGH
        }

    fun next(): NativeSetupSession = if (isLast) this else copy(currentIndex = currentIndex + 1)

    fun back(): NativeSetupSession = if (isFirst) this else copy(currentIndex = currentIndex - 1)
}
