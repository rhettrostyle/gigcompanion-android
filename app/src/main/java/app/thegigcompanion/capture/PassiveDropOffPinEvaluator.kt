package app.thegigcompanion.capture

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.DropOffAddress
import java.util.Locale

/**
 * Input snapshot evaluated when a read-only drop-off / order-completion event fires.
 */
data class PassiveDropOffPinInput(
    val isAutoSaveEnabled: Boolean,
    val isShiftActive: Boolean,
    val fix: DeviceGpsFix?,
    val existingPins: List<DoorstepPinRecord>,
    /** The delivery that just ended, as last shown by the gig app. */
    val trip: ActiveTrip? = null,
    /** Where recent orders were picked up, as latitude and longitude. */
    val pickupSpots: List<Pair<Double, Double>> = emptyList(),
)

/**
 * Pure decision returned by [PassiveDropOffPinEvaluator.evaluate].
 */
sealed class PassiveDropOffPinDecision {
    /**
     * Save a strictly private-only Doorstep Pin (`sharedTip = null`,
     * `privateOnly = true`) using the existing two-field Doorstep Pin storage path.
     */
    data class SavePrivatePin(
        val addressKey: String,
        val lat: Double,
        val lng: Double,
        val platform: String?,
        val accuracyMeters: Double,
        val sharedTip: String? = null,
        val privateNote: String? = null,
        val privateOnly: Boolean = true,
    ) : PassiveDropOffPinDecision()

    /** This address is already pinned, but the driver has no note there yet. */
    data class AddNote(val pinId: String, val privateNote: String) : PassiveDropOffPinDecision()

    data class Skip(
        val reason: String,
        val nearestPinId: String? = null,
    ) : PassiveDropOffPinDecision()
}

/**
 * Pure, JVM unit-testable evaluator for **Optional Passive Auto-Save Private Pin on Drop-Off**.
 *
 * Rules:
 * 1. Strictly opt-in (`isAutoSaveEnabled == true`, default OFF) and active-shift only.
 * 2. Requires a valid GPS fix with `accuracyMeters <= 30.0` m.
 * 3. Must be a real drop-off: an address on the gig app's screen, stopped, and away from any store an
 *    order was just picked up from.
 * 4. One pin per address and unit. An existing pin only gains a note if it had none.
 * 5. Privacy boundary: always **private-only**. The gate code and directions go in the private note,
 *    never the shared tip, and the customer's name is never saved.
 */
object PassiveDropOffPinEvaluator {
    const val MAX_ACCURACY_METERS = 30.0
    const val STORE_RADIUS_METERS = 100.0
    const val MAX_SPEED_MPH = 8.0

    /** With stacked orders, the next customer can already be on screen. Too soon to be at their door. */
    const val MIN_STOP_AGE_MS = 60_000L
    const val MAX_SCREEN_AGE_MS = 5 * 60_000L
    const val MAX_CACHED_FIX_AGE_MS = 60_000L

    const val REASON_TOGGLE_OFF = "toggle_off"
    const val REASON_SHIFT_INACTIVE = "shift_inactive"
    const val REASON_INVALID_COORDINATES = "invalid_coordinates"
    const val REASON_ACCURACY_EXCEEDS_30M = "accuracy_exceeds_30m"
    const val REASON_NO_DROP_OFF_ADDRESS = "no_drop_off_address"
    const val REASON_NOT_THIS_STOP = "not_this_stop"
    const val REASON_MOVING = "moving"
    const val REASON_AT_STORE = "at_store"
    const val REASON_ALREADY_SAVED = "already_saved"

    const val AUTO_SAVED_FEEDBACK_MESSAGE =
        "Drop-off pin saved. Only you can see it."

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

        val trip = input.trip
        val addressKey = trip?.addressKey
        if (trip == null || trip.stage != TripStage.DROPOFF || addressKey == null) {
            return PassiveDropOffPinDecision.Skip(reason = REASON_NO_DROP_OFF_ADDRESS)
        }
        val stopAgeMs = fix.capturedAtMs - trip.stopSinceMs
        if (stopAgeMs < MIN_STOP_AGE_MS || fix.capturedAtMs - trip.updatedAtMs > MAX_SCREEN_AGE_MS) {
            return PassiveDropOffPinDecision.Skip(reason = REASON_NOT_THIS_STOP)
        }
        if (fix.speedMph > MAX_SPEED_MPH) {
            return PassiveDropOffPinDecision.Skip(reason = REASON_MOVING)
        }
        if (input.pickupSpots.any {
                PinCaptureCoordinator.distanceMeters(it.first, it.second, fix.lat, fix.lng) <= STORE_RADIUS_METERS
            }
        ) {
            return PassiveDropOffPinDecision.Skip(reason = REASON_AT_STORE)
        }
        val note = DropOffPinDraft.noteFor(trip)
        val sameUnit = input.existingPins.firstOrNull {
            !it.isSample && DropOffAddress.matches(it.addressKey, addressKey) &&
                DropOffAddress.matches(addressKey, it.addressKey)
        }
        if (sameUnit != null) {
            if (note != null && sameUnit.privateNote.isNullOrBlank()) {
                return PassiveDropOffPinDecision.AddNote(sameUnit.id, note)
            }
            return PassiveDropOffPinDecision.Skip(reason = REASON_ALREADY_SAVED, nearestPinId = sameUnit.id)
        }

        return PassiveDropOffPinDecision.SavePrivatePin(
            addressKey = addressKey,
            lat = fix.lat,
            lng = fix.lng,
            platform = trip.platform.displayName,
            accuracyMeters = fix.accuracyMeters,
            privateNote = note,
        )
    }
}

/** What to save with a pin dropped during a delivery. The customer's name is never part of it. */
object DropOffPinDraft {
    // Standard gig app wording, not something the customer wrote about this door
    private val STANDARD_NOTES = setOf(
        "leave it at the door", "leave at door", "leave at my door", "hand it to customer", "hand it to me",
        "please knock or ring doorbell and hand it to the customer", "meet at door", "meet at my door",
    )

    /** The gate code and the customer's directions, for the driver's private note only. */
    fun noteFor(trip: ActiveTrip): String? {
        val directions = trip.notes.orEmpty().split(" · ")
            .map { it.trim().trim('"', '\u201c', '\u201d').trim() }
            .filter { it.isNotEmpty() && it.trimEnd('.', '!').lowercase(Locale.US) !in STANDARD_NOTES }
        val code = trip.gateCode?.takeIf { code -> directions.none { it.contains(code) } }?.let { "Gate code $it" }
        return (listOfNotNull(code) + directions).joinToString(" · ").take(500).ifEmpty { null }
    }
}
