package app.thegigcompanion.capture

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.capture.parsers.ParserUtils

/**
 * Input snapshot evaluated when a read-only drop-off / order-completion event fires.
 */
data class PassiveDropOffPinInput(
    val isAutoSaveEnabled: Boolean,
    val isShiftActive: Boolean,
    val fix: DeviceGpsFix?,
    val existingPins: List<DoorstepPinRecord>,
    val platform: String? = null,
    val merchantName: String? = null,
    val dropoffHint: String? = null,
)

/**
 * Pure decision returned by [PassiveDropOffPinEvaluator.evaluate].
 */
sealed class PassiveDropOffPinDecision {
    /**
     * Save a strictly private-only Doorstep Pin (`sharedTip = null`, `privateNote = null`,
     * `privateOnly = true`) using the existing two-field Doorstep Pin storage path.
     */
    data class SavePrivatePin(
        val addressKey: String,
        val label: String?,
        val lat: Double,
        val lng: Double,
        val platform: String?,
        val accuracyMeters: Double,
        val sharedTip: String? = null,
        val privateNote: String? = null,
        val privateOnly: Boolean = true,
    ) : PassiveDropOffPinDecision()

    data class Skip(
        val reason: String,
        val nearestPinId: String? = null,
        val nearestDistanceMeters: Double? = null,
    ) : PassiveDropOffPinDecision()
}

/**
 * Pure, JVM unit-testable evaluator for **Optional Passive Auto-Save Private Pin on Drop-Off**.
 *
 * Rules:
 * 1. Strictly opt-in (`isAutoSaveEnabled == true`, default OFF) and active-shift only.
 * 2. Requires a valid GPS fix with `accuracyMeters <= 30.0` m.
 * 3. Spatial deduplication: skips saving if any non-sample saved pin (private or shared) already
 *    exists within `40.0` m of the drop-off coordinates.
 * 4. Privacy boundary: always creates a **private-only** pin (`sharedTip = null`, `notes = null`,
 *    `privateNote = null`, `privateOnly = true`) so it never auto-publishes to shared community pins
 *    and leaves gate-code/note fields cleanly empty for later driver editing.
 */
object PassiveDropOffPinEvaluator {
    const val MAX_ACCURACY_METERS = 30.0
    const val DEDUPE_RADIUS_METERS = 40.0
    const val MAX_CACHED_FIX_AGE_MS = 60_000L

    const val REASON_TOGGLE_OFF = "toggle_off"
    const val REASON_SHIFT_INACTIVE = "shift_inactive"
    const val REASON_INVALID_COORDINATES = "invalid_coordinates"
    const val REASON_ACCURACY_EXCEEDS_30M = "accuracy_exceeds_30m"
    const val REASON_DUPLICATE_WITHIN_40M = "duplicate_within_40m"

    const val AUTO_SAVED_FEEDBACK_MESSAGE =
        "Private pin auto-saved — tap to add gate code/note"

    fun evaluate(input: PassiveDropOffPinInput): PassiveDropOffPinDecision {
        if (!input.isAutoSaveEnabled) {
            return PassiveDropOffPinDecision.Skip(reason = REASON_TOGGLE_OFF)
        }
        if (!input.isShiftActive) {
            return PassiveDropOffPinDecision.Skip(reason = REASON_SHIFT_INACTIVE)
        }
        val fix = input.fix
        if (fix == null || !DoorstepPinStore.isValidCoordinate(fix.lat, fix.lng)) {
            return PassiveDropOffPinDecision.Skip(reason = REASON_INVALID_COORDINATES)
        }
        if (!fix.accuracyMeters.isFinite() ||
            fix.accuracyMeters < 0.0 ||
            fix.accuracyMeters > MAX_ACCURACY_METERS
        ) {
            return PassiveDropOffPinDecision.Skip(reason = REASON_ACCURACY_EXCEEDS_30M)
        }

        // Deduplicate against all existing non-sample saved pins (private and shared) within 40 m
        var nearestPin: DoorstepPinRecord? = null
        var nearestDistMeters = Double.MAX_VALUE
        for (pin in input.existingPins) {
            if (pin.isSample) continue
            if (!DoorstepPinStore.isValidCoordinate(pin.lat, pin.lng)) continue
            val dist = PinCaptureCoordinator.distanceMeters(pin.lat, pin.lng, fix.lat, fix.lng)
            if (dist <= DEDUPE_RADIUS_METERS && dist < nearestDistMeters) {
                nearestDistMeters = dist
                nearestPin = pin
            }
        }
        if (nearestPin != null) {
            return PassiveDropOffPinDecision.Skip(
                reason = REASON_DUPLICATE_WITHIN_40M,
                nearestPinId = nearestPin.id,
                nearestDistanceMeters = nearestDistMeters,
            )
        }

        val cleanPlatform = input.platform?.trim()?.take(64)?.ifEmpty { null }
        val safeDropoffHint = input.dropoffHint
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { PinContentFilter.sanitizeSharedTipForDisplayOrNull(it) }
            ?.take(80)
        val safeMerchant = ParserUtils.sanitizeMerchantName(input.merchantName)
            ?.let { PinContentFilter.sanitizeSharedTipForDisplayOrNull(it) }
            ?.take(60)

        val label = buildPrivatePinLabel(
            dropoffHint = safeDropoffHint,
            merchantName = safeMerchant,
            platform = cleanPlatform,
        )
        val rawAddressKey = DoorstepPinStore.buildOneTapAddressKey(
            lat = fix.lat,
            lng = fix.lng,
            customAddress = safeDropoffHint,
        )
        val normalizedAddressKey = DoorstepPinStore.normalizeAddressKey(rawAddressKey)

        return PassiveDropOffPinDecision.SavePrivatePin(
            addressKey = normalizedAddressKey,
            label = label,
            lat = fix.lat,
            lng = fix.lng,
            platform = cleanPlatform,
            accuracyMeters = fix.accuracyMeters,
            sharedTip = null,
            privateNote = null,
            privateOnly = true,
        )
    }

    internal fun buildPrivatePinLabel(
        dropoffHint: String?,
        merchantName: String?,
        platform: String?,
    ): String {
        val cleanHint = dropoffHint?.trim()?.ifEmpty { null }
        if (cleanHint != null) return cleanHint.take(80)
        val cleanMerchant = merchantName?.trim()?.ifEmpty { null }
        if (cleanMerchant != null) return "Drop-off · $cleanMerchant".take(80)
        val cleanPlatform = platform?.trim()?.ifEmpty { null }
        if (cleanPlatform != null) return "$cleanPlatform Drop-off".take(80)
        return "Auto-Saved Drop-off"
    }
}
