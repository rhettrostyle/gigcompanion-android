package app.thegigcompanion.android.location

import app.thegigcompanion.android.auto.CarTtsFormatter
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.PinContentFilter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Presentation payload emitted when the driver approaches a saved Doorstep Pin during an active shift.
 */
data class PinApproachAlert(
    val pin: DoorstepPinRecord,
    val distanceMiles: Double,
    val distanceFeet: Int,
    val distanceLabel: String,
    val safeTitle: String,
    val safeNote: String?,
    val noteWasSuppressed: Boolean,
    val spokenText: String?,
    val safeSharedTip: String? = null,
    val safePrivateNote: String? = null,
)

/**
 * Pure, JVM unit-testable geofence approach evaluator for pinned-location alerts.
 *
 * - Triggers when within [approachRadiusMiles] (~150 m / ~500 ft) at neighborhood speeds
 *   (`<= maxApproachSpeedMph`, ignoring highway pass-bys > 45 mph).
 * - Prevents duplicate spam on the same approach via both exit hysteresis
 *   ([exitResetRadiusMiles] ~250 m) and a per-pin cooldown ([cooldownMs] default 10 minutes).
 * - Applies [PinContentFilter] display/TTS suppression so filtered notes are never displayed or spoken.
 */
class PinApproachEvaluator(
    private val approachRadiusMiles: Double = APPROACH_RADIUS_MILES,
    private val exitResetRadiusMiles: Double = EXIT_RESET_RADIUS_MILES,
    private val cooldownMs: Long = PIN_APPROACH_COOLDOWN_MS,
    private val maxApproachSpeedMph: Double = MAX_APPROACH_SPEED_MPH,
) {
    private val currentlyInsidePinIds = mutableSetOf<String>()
    private val lastTriggeredAtMsByPinId = mutableMapOf<String, Long>()

    @Synchronized
    fun evaluate(
        lat: Double,
        lng: Double,
        savedPins: List<DoorstepPinRecord>,
        nowMs: Long,
        speedMph: Double? = null,
    ): PinApproachAlert? {
        if (savedPins.isEmpty()) return null

        // Update hysteresis state: release pins once the driver moves cleanly outside exit radius
        val iterator = currentlyInsidePinIds.iterator()
        while (iterator.hasNext()) {
            val id = iterator.next()
            val pin = savedPins.firstOrNull { it.id == id }
            if (pin == null) {
                iterator.remove()
                continue
            }
            val dist = GeoMath.haversineMiles(lat, lng, pin.lat, pin.lng)
            if (dist >= exitResetRadiusMiles) {
                iterator.remove()
            }
        }

        // Ignore highway pass-bys (only suppress when speed is known and clearly highway speed)
        if (speedMph != null && speedMph.isFinite() && speedMph > maxApproachSpeedMph) {
            return null
        }

        var bestPin: DoorstepPinRecord? = null
        var bestDistMiles = Double.MAX_VALUE

        for (pin in savedPins) {
            if (pin.isSample) continue
            val dist = GeoMath.haversineMiles(lat, lng, pin.lat, pin.lng)
            if (dist > approachRadiusMiles) continue
            if (pin.id in currentlyInsidePinIds) continue
            val lastMs = lastTriggeredAtMsByPinId[pin.id]
            if (lastMs != null && (nowMs - lastMs) < cooldownMs) continue

            if (dist < bestDistMiles) {
                bestDistMiles = dist
                bestPin = pin
            }
        }

        val matched = bestPin ?: return null
        currentlyInsidePinIds.add(matched.id)
        lastTriggeredAtMsByPinId[matched.id] = nowMs

        val rawShared = (matched.sharedTip ?: matched.notes)?.trim().orEmpty()
        val rawPrivate = matched.privateNote?.trim().orEmpty()

        val sharedProfanitySuppressed =
            rawShared.isNotEmpty() && PinContentFilter.containsProfanityOrAbuse(rawShared)
        val privateProfanitySuppressed =
            rawPrivate.isNotEmpty() && PinContentFilter.containsProfanityOrAbuse(rawPrivate)
        val noteWasSuppressed = sharedProfanitySuppressed || privateProfanitySuppressed

        val safeSharedTip = if (matched.sharedTipHidden || sharedProfanitySuppressed) {
            null
        } else {
            PinContentFilter.sanitizeSharedTipForDisplayOrNull(rawShared)
        }
        val safePrivateNote = if (privateProfanitySuppressed) {
            null
        } else {
            PinContentFilter.sanitizeForDisplayOrNull(rawPrivate)
        }

        // Legacy fallback: if an unmigrated pin only had a gate code in `notes` (not profane),
        // treat it privately on the driver's own approach overlay so they don't lose access.
        val effectivePrivateNote = safePrivateNote ?: if (
            !sharedProfanitySuppressed &&
            rawShared.isNotEmpty() &&
            safeSharedTip == null &&
            PinContentFilter.containsSharedTipSensitiveInfo(rawShared)
        ) {
            PinContentFilter.sanitizeForDisplayOrNull(rawShared)
        } else {
            null
        }

        val combinedSafeNote = listOfNotNull(effectivePrivateNote, safeSharedTip)
            .joinToString(" · ")
            .ifBlank { null }

        val safeLabel = PinContentFilter.sanitizeForDisplayOrNull(matched.label)
        val safeAddress = PinContentFilter.sanitizeForDisplayOrNull(matched.addressKey) ?: "Saved Spot"
        val safeTitle = safeLabel ?: safeAddress

        val distFeet = (bestDistMiles * 5280.0).roundToInt().coerceAtLeast(0)
        val distanceLabel = formatDistanceLabel(distFeet, bestDistMiles)

        // Never pass suppressed/filtered note text to TTS
        val spokenText = if (noteWasSuppressed) {
            null
        } else {
            CarTtsFormatter.formatPinApproachSpokenText(safeTitle, combinedSafeNote)
                .takeIf { it.isNotEmpty() }
        }

        return PinApproachAlert(
            pin = matched,
            distanceMiles = bestDistMiles,
            distanceFeet = distFeet,
            distanceLabel = distanceLabel,
            safeTitle = safeTitle,
            safeNote = combinedSafeNote,
            noteWasSuppressed = noteWasSuppressed,
            spokenText = spokenText,
            safeSharedTip = safeSharedTip,
            safePrivateNote = effectivePrivateNote,
        )
    }

    @Synchronized
    fun markPinRecentlySaved(pinId: String, nowMs: Long = System.currentTimeMillis()) {
        if (pinId.isBlank()) return
        currentlyInsidePinIds.add(pinId)
        lastTriggeredAtMsByPinId[pinId] = nowMs
    }

    @Synchronized
    fun reset() {
        currentlyInsidePinIds.clear()
        lastTriggeredAtMsByPinId.clear()
    }

    companion object {
        // ~150 meters (~500 ft) approach trigger radius for 10–20s heads-up while arriving
        const val APPROACH_RADIUS_MILES = 0.095
        // ~250 meters (~820 ft) exit hysteresis to prevent GPS boundary jitter
        const val EXIT_RESET_RADIUS_MILES = 0.16
        // 10-minute per-pin cooldown prevents duplicate alerts on the same approach
        const val PIN_APPROACH_COOLDOWN_MS = 10 * 60 * 1_000L
        // Skip highway pass-bys faster than 45 mph
        const val MAX_APPROACH_SPEED_MPH = 45.0

        fun formatDistanceLabel(distanceFeet: Int, distanceMiles: Double): String {
            return if (distanceFeet < 1000) {
                val roundedFeet = ((distanceFeet + 25) / 50 * 50).coerceAtLeast(50)
                "$roundedFeet ft"
            } else {
                String.format(Locale.US, "%.1f mi", distanceMiles)
            }
        }
    }
}
