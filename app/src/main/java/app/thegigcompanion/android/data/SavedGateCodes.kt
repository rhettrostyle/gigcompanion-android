package app.thegigcompanion.android.data

import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.capture.ActiveTrip
import app.thegigcompanion.capture.TripStage

/** A gate code from one of the driver's own pins near the current stop. */
data class NearbyGateCode(val code: String, val place: String)

/** Wording for the gate check, in one place for later translation. */
object GateCheckCopy {
    const val BADGE = "GATE CHECK"
    const val TITLE = "Gated? Check your saved codes"
    const val NONE_ON_ORDER = "No gate code seen on this order"

    fun line(saved: NearbyGateCode) = "${saved.code} · ${saved.place}"
    fun summary(codes: List<NearbyGateCode>) = "Saved gate codes nearby: " + codes.joinToString(", ") { line(it) }
}

/**
 * Finds the driver's own saved gate codes near a drop-off whose order shows none. The app cannot see a
 * gate, so this is only a hint: it is never read aloud, sent, or logged.
 */
object SavedGateCodes {
    /** About 400 m. A gate is often a few streets from the door where the pin was saved. */
    const val RADIUS_MILES = 0.25
    const val MAX_SPEED_MPH = 10.0
    private const val MAX_CODES = 3

    // Codes that open a shared gate. A door or buzzer code is no use to the neighbors.
    private val GATE_CODE_REGEX = Regex(
        """(?i)\b(?:gate|call\s*box|keypad|(?:access|entry|security)\s*code)\b(?:\s*(?:code|pin|number|is|#(?=\s)|[:=\-])){0,3}\s*([*#]?\d{3,8}[*#]?)(?![\d-]|\s+[a-z]+\s+(?:st|street|ave|avenue|rd|road|dr|drive|ln|lane|blvd|ct|court)\b)""",
    )
    private val UNIT_REGEX = Regex("""\s(?:apt|apartment|unit|ste|suite)\s+.+$""")

    fun codeIn(note: String?): String? = note?.let { GATE_CODE_REGEX.find(it)?.groupValues?.get(1) }

    fun near(trip: ActiveTrip?, pins: List<DoorstepPinRecord>, lat: Double?, lng: Double?): List<NearbyGateCode> {
        if (trip == null || trip.stage != TripStage.DROPOFF || lat == null || lng == null) return emptyList()
        if (trip.gateCode != null || codeIn(trip.notes) != null) return emptyList()
        val address = trip.addressKey
        val saved = pins.filterNot { it.isSample }
            .mapNotNull { pin -> codeIn(pin.effectivePrivateNote())?.let { pin to it } }
        // This address has its own saved code, and its pin alert already shows it
        if (address != null && saved.any { DropOffAddress.matches(it.first.addressKey, address) }) return emptyList()
        return saved
            .map { (pin, code) -> Triple(pin, code, GeoMath.haversineMiles(lat, lng, pin.lat, pin.lng)) }
            .filter { it.third <= RADIUS_MILES }
            .sortedWith(
                compareBy(
                    { address == null || !DropOffAddress.sameBuilding(it.first.addressKey, address) },
                    { it.third },
                ),
            )
            .distinctBy { it.second }
            .take(MAX_CODES)
            .map { (pin, code, _) -> NearbyGateCode(code, placeOf(pin)) }
    }

    /** The street only. The unit is not needed at the gate. */
    private fun placeOf(pin: DoorstepPinRecord): String =
        PinContentFilter.sanitizeForDisplayOrNull(pin.addressKey.replace(UNIT_REGEX, ""))
            ?.takeUnless { it.startsWith("pinned spot", ignoreCase = true) }
            ?: "saved spot"
}

/** One silent card per delivery, and only when nearly stopped, so driving past saved pins stays quiet. */
class GateCheckTracker {
    private var shownStopKey: String? = null

    fun shouldShow(stopKey: String, speedMph: Double?): Boolean =
        stopKey != shownStopKey && speedMph != null && speedMph <= SavedGateCodes.MAX_SPEED_MPH

    fun markShown(stopKey: String) {
        shownStopKey = stopKey
    }
}
