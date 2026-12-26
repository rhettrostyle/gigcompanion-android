package app.thegigcompanion.capture.overlay

import app.thegigcompanion.android.auto.AutoCompanionHelper
import app.thegigcompanion.android.auto.TierColorKey
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.capture.OfferEvaluation
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.OfferVerdict
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * Visual stoplight tint for the floating Offer Overlay card.
 * Mapped 1:1 from [OfferEvaluation.verdict] without duplicating any $/mi or $/hr thresholds.
 */
enum class OverlayTint {
    GREEN,
    YELLOW,
    RED,
}

enum class OverlayUpdateAction {
    ADD_NEW,
    UPDATE_IN_PLACE,
    NO_OP_KEEP_VISIBLE,
}

/**
 * Immutable presentation model for the read-only floating Offer Overlay card.
 */
data class OfferOverlayState(
    val fingerprint: String,
    val stableOfferKey: String = fingerprint,
    val platformName: String,
    val tint: OverlayTint,
    val verdict: OfferVerdict,
    val verdictBadgeText: String,
    val payoutText: String,
    val milesText: String,
    val grossPerMileText: String,
    val netPerMileText: String,
    val netPerHourText: String,
    val merchantText: String?,
    val doorstepNoteText: String?,
    val autoDismissMs: Long,
) {
    /**
     * Returns true only if this update populates a previously missing/placeholder field
     * or changes the verdict/tint, preventing redundant redraws on countdown ticks.
     */
    fun hasNewPopulatedFieldsComparedTo(previous: OfferOverlayState): Boolean {
        if (tint != previous.tint || verdictBadgeText != previous.verdictBadgeText) return true
        if (previous.merchantText.isNullOrBlank() && !merchantText.isNullOrBlank()) return true
        if (previous.doorstepNoteText.isNullOrBlank() && !doorstepNoteText.isNullOrBlank()) return true
        if (previous.milesText == "— mi" && milesText != "— mi") return true
        if (previous.grossPerMileText == "—/mi" && grossPerMileText != "—/mi") return true
        if (previous.netPerMileText == "—/mi" && netPerMileText != "—/mi") return true
        if (previous.netPerHourText != netPerHourText && previous.milesText == "— mi") return true
        return false
    }
}

/**
 * Pure, threshold-free mapper from [OfferEvaluation] + [OfferSnapshot] + saved [DoorstepPinRecord]s
 * to [OfferOverlayState].
 *
 * Strictly reuses [OfferEvaluator] verdicts and [TierColorKey] — contains ZERO hardcoded $/mi
 * or $/hr cutoffs.
 */
object OfferOverlayMapper {
    const val DEFAULT_AUTO_DISMISS_MS = 35_000L
    const val MIN_AUTO_DISMISS_MS = 15_000L
    const val MAX_AUTO_DISMISS_MS = 45_000L

    fun mapVerdictToTint(verdict: OfferVerdict): OverlayTint = when (verdict) {
        OfferVerdict.ACCEPT_STRONG -> OverlayTint.GREEN
        OfferVerdict.BORDERLINE_CAUTION -> OverlayTint.YELLOW
        OfferVerdict.DECLINE_WEAK -> OverlayTint.RED
    }

    fun mapTierColorToTint(tierColorKey: TierColorKey): OverlayTint = when (tierColorKey) {
        TierColorKey.GREEN -> OverlayTint.GREEN
        TierColorKey.YELLOW -> OverlayTint.YELLOW
        TierColorKey.RED -> OverlayTint.RED
    }

    fun resolveAutoDismissMs(offerTimeoutSec: Int?): Long {
        if (offerTimeoutSec == null || offerTimeoutSec <= 0) return DEFAULT_AUTO_DISMISS_MS
        return (offerTimeoutSec * 1_000L).coerceIn(MIN_AUTO_DISMISS_MS, MAX_AUTO_DISMISS_MS)
    }

    fun findMatchingDoorstepPin(
        offer: OfferSnapshot,
        savedPins: List<DoorstepPinRecord>,
    ): DoorstepPinRecord? {
        if (savedPins.isEmpty()) return null
        val candidates = listOfNotNull(offer.dropoffHint, offer.merchantName)
            .map { DoorstepPinStore.normalizeAddressKey(it) }
            .filter { it.length >= 4 }
        if (candidates.isEmpty()) return null

        return savedPins.firstOrNull { pin ->
            val pinKey = DoorstepPinStore.normalizeAddressKey(pin.addressKey)
            val pinLabel = pin.label?.let { DoorstepPinStore.normalizeAddressKey(it) }.orEmpty()
            candidates.any { candidate ->
                (pinKey.length >= 4 && (candidate.contains(pinKey) || pinKey.contains(candidate))) ||
                    (pinLabel.length >= 4 && (candidate.contains(pinLabel) || pinLabel.contains(candidate)))
            }
        }
    }

    fun buildDoorstepNoteLine(
        offer: OfferSnapshot,
        matchedPin: DoorstepPinRecord?,
    ): String? {
        val parts = mutableListOf<String>()
        val gateCode = offer.gateCode?.trim().orEmpty()
        if (gateCode.isNotEmpty()) {
            parts.add("Gate $gateCode")
        }
        val pinLabel = PinContentFilter.sanitizeForDisplayOrNull(matchedPin?.label).orEmpty()
        val pinNotes = PinContentFilter.sanitizeForDisplayOrNull(matchedPin?.notes).orEmpty()
        if (pinLabel.isNotEmpty() || pinNotes.isNotEmpty()) {
            val pinSummary = listOf(pinLabel, pinNotes).filter { it.isNotEmpty() }.joinToString(" · ")
            if (pinSummary.isNotEmpty() && !parts.any { pinSummary.contains(it, ignoreCase = true) }) {
                parts.add("Pin: $pinSummary")
            }
        }
        val offerNotes = offer.deliveryNotes?.trim().orEmpty()
        if (offerNotes.isNotEmpty() && parts.isEmpty()) {
            parts.add(offerNotes)
        }
        if (parts.isEmpty()) return null
        return AutoCompanionHelper.truncateForCar(parts.joinToString(" · "), maxChars = 110)
    }

    /**
     * Stable offer deduplication key (`platform + payout + miles + estMinutes`),
     * strictly excluding countdown timer text or flickering merchant lines so DoorDash's
     * 1-second timer redraws never tear down and re-add the overlay WindowManager view.
     */
    fun buildStableOfferKey(offer: OfferSnapshot): String {
        val payPart = offer.payoutUsd?.let { String.format(Locale.US, "%.2f", it) } ?: "na"
        val milesPart = offer.miles?.let { String.format(Locale.US, "%.1f", it) } ?: "na"
        val minsPart = offer.estimatedMinutes?.takeIf { it > 0 }?.toString() ?: "na"
        return "${offer.platform.wireKey}|$payPart|$milesPart|$minsPart"
    }

    /**
     * Pure update-in-place decision for [FloatingOfferOverlayManager]:
     * - Same [OfferOverlayState.stableOfferKey] -> NEVER remove/re-add view; update in-place ONLY
     *   if a previously missing field became populated, otherwise strictly NO-OP.
     * - Different key or no visible overlay -> ADD_NEW.
     */
    fun resolveUpdateAction(
        currentlyVisible: Boolean,
        currentState: OfferOverlayState?,
        incomingState: OfferOverlayState,
    ): OverlayUpdateAction {
        if (!currentlyVisible || currentState == null) {
            return OverlayUpdateAction.ADD_NEW
        }
        if (currentState.stableOfferKey != incomingState.stableOfferKey) {
            return OverlayUpdateAction.ADD_NEW
        }
        return if (incomingState.hasNewPopulatedFieldsComparedTo(currentState)) {
            OverlayUpdateAction.UPDATE_IN_PLACE
        } else {
            OverlayUpdateAction.NO_OP_KEEP_VISIBLE
        }
    }

    fun toOverlayState(
        offer: OfferSnapshot,
        evaluation: OfferEvaluation,
        savedPins: List<DoorstepPinRecord> = emptyList(),
    ): OfferOverlayState {
        val tint = mapVerdictToTint(evaluation.verdict)
        val badgeLabel = when (tint) {
            OverlayTint.GREEN -> "ACCEPT · ${evaluation.gradeLetter}"
            OverlayTint.YELLOW -> "CAUTION · ${evaluation.gradeLetter}"
            OverlayTint.RED -> "DECLINE · ${evaluation.gradeLetter}"
        }
        val payoutText = String.format(Locale.US, "$%.2f", evaluation.payoutUsd)
        val milesText = evaluation.miles?.let { String.format(Locale.US, "%.1f mi", it) } ?: "— mi"
        val grossPerMileText = evaluation.grossPerMileUsd
            ?.let { String.format(Locale.US, "$%.2f/mi", it) }
            ?: "—/mi"
        val netPerMileText = evaluation.netPerMileUsd
            ?.let { formatSignedPerMile(it) }
            ?: "—/mi"
        val netPerHourText = formatSignedPerHour(evaluation.netPerHourUsd)

        val matchedPin = findMatchingDoorstepPin(offer, savedPins)
        val doorstepNote = buildDoorstepNoteLine(offer, matchedPin)

        return OfferOverlayState(
            fingerprint = offer.fingerprint,
            stableOfferKey = buildStableOfferKey(offer),
            platformName = offer.platform.displayName,
            tint = tint,
            verdict = evaluation.verdict,
            verdictBadgeText = badgeLabel,
            payoutText = payoutText,
            milesText = milesText,
            grossPerMileText = grossPerMileText,
            netPerMileText = netPerMileText,
            netPerHourText = netPerHourText,
            merchantText = offer.merchantName?.trim()?.take(48)?.ifEmpty { null },
            doorstepNoteText = doorstepNote,
            autoDismissMs = resolveAutoDismissMs(offer.offerTimeoutSec),
        )
    }

    private fun formatSignedPerMile(value: Double): String {
        val sign = if (value < 0.0) "-" else ""
        return String.format(Locale.US, "%s$%.2f/mi", sign, abs(value))
    }

    private fun formatSignedPerHour(value: Double): String {
        val rounded = round(value).toInt()
        return if (rounded < 0) "-\$${abs(rounded)}/hr" else "\$$rounded/hr"
    }
}
