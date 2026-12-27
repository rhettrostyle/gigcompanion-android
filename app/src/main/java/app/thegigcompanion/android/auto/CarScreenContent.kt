package app.thegigcompanion.android.auto

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DropOffAddress
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.ActiveTrip
import app.thegigcompanion.capture.TripStage
import java.util.Locale
import kotlin.math.roundToInt

/** All wording on the main car screens, in one place for later translation. */
object CarCopy {
    const val APP_TITLE = "GigCompanion"
    const val THIS_DASH = "This dash"
    const val TIME_AND_MILES = "Time and miles"
    const val OFFERS = "Offers"
    const val SAVED_PINS = "Saved pins"
    const val GOING_TO = "Going to"
    const val CUSTOMER = "Customer"
    const val NOTES = "Gate code and notes"

    const val START_SHIFT = "Start shift"
    const val SHIFT_DETAILS = "Shift details"
    const val CURRENT_ORDER = "Current order"
    const val NAVIGATE = "Navigate"
    const val READ_ALOUD = "Read aloud"

    const val PICKUP = "Pickup"
    const val DROP_OFF = "Drop-off"
    const val NO_SHIFT = "No shift running"
    const val START_TO_TRACK = "Start a shift to track it"
    const val NO_NOTES = "None seen yet"
    const val NO_NAME = "Name not seen yet"

    fun money(usd: Double): String = String.format(Locale.US, "$%.2f", usd)
    fun miles(miles: Double): String = String.format(Locale.US, "%.1f mi", miles)
    fun duration(minutes: Long): String = if (minutes < 60) "${minutes}m" else "${minutes / 60}h ${minutes % 60}m"
}

enum class CarRowIcon { MONEY, CLOCK, CHECK, PLACE, PERSON, NOTES }

/**
 * One row on a car screen. [title] must stay fixed for the life of a screen: Android Auto counts a
 * changed title as a new step and stops an app that goes past five. Live values go in [lines].
 */
data class CarRow(val title: String, val lines: List<String>, val icon: CarRowIcon)

/** Shown between orders: how the dash is going. */
object DashReviewContent {
    fun rows(snapshot: ShiftSnapshot, nowMs: Long): List<CarRow> {
        if (!snapshot.isActive) {
            return listOf(
                CarRow(CarCopy.THIS_DASH, listOf(CarCopy.NO_SHIFT), CarRowIcon.MONEY),
                CarRow(CarCopy.TIME_AND_MILES, listOf(CarCopy.START_TO_TRACK), CarRowIcon.CLOCK),
                CarRow(CarCopy.OFFERS, listOf(CarCopy.START_TO_TRACK), CarRowIcon.CHECK),
            )
        }
        val hourly = ShiftStateStore.computeLiveHourlyRate(snapshot, nowMs)
        val minutes = ((nowMs - snapshot.startedAtMs) / 60_000L).coerceAtLeast(0L)
        val earned = CarCopy.money(snapshot.earningsUsd) + " earned"
        return listOf(
            CarRow(
                CarCopy.THIS_DASH,
                listOf(if (hourly > 0.0) "$earned · $${hourly.roundToInt()}/hr" else earned),
                CarRowIcon.MONEY,
            ),
            CarRow(
                CarCopy.TIME_AND_MILES,
                listOf("${CarCopy.duration(minutes)} · ${CarCopy.miles(snapshot.totalMiles)}"),
                CarRowIcon.CLOCK,
            ),
            CarRow(
                CarCopy.OFFERS,
                listOf("${snapshot.acceptedOrders} taken · ${snapshot.declinedOrders} passed"),
                CarRowIcon.CHECK,
            ),
        )
    }
}

/** Shown during an order: where the driver is going and what to know when they get there. */
object TripContent {
    private const val MAX_LINE = 60

    fun rows(trip: ActiveTrip, pin: DoorstepPinRecord?, showCustomer: Boolean): List<CarRow> = listOfNotNull(
        CarRow(CarCopy.GOING_TO, destinationLines(trip), CarRowIcon.PLACE),
        CarRow(CarCopy.CUSTOMER, listOf(trip.customerName ?: CarCopy.NO_NAME), CarRowIcon.PERSON)
            .takeIf { showCustomer },
        CarRow(
            CarCopy.NOTES,
            listOf(AutoCompanionHelper.truncateForCar(notesText(trip, pin) ?: CarCopy.NO_NOTES, MAX_LINE * 2)),
            CarRowIcon.NOTES,
        ),
    )

    fun destinationLines(trip: ActiveTrip): List<String> {
        val app = trip.platform.displayName
        return when (trip.stage) {
            TripStage.PICKUP -> listOf(
                trip.storeName ?: trip.address ?: "Store shown in $app",
                listOfNotNull(CarCopy.PICKUP, trip.address.takeIf { trip.storeName != null }).joinToString(" · "),
            )
            TripStage.DROPOFF -> listOf(
                trip.address ?: "Address shown in $app",
                listOfNotNull(CarCopy.DROP_OFF, trip.storeName?.let { "from $it" }).joinToString(" · "),
            )
        }.map { AutoCompanionHelper.truncateForCar(it, MAX_LINE) }
    }

    /** Gate code first, then the customer's instructions, then the driver's own saved note. */
    fun notesText(trip: ActiveTrip, pin: DoorstepPinRecord?): String? {
        val parts = mutableListOf<String>()
        trip.gateCode?.takeIf { trip.notes?.contains(it) != true }?.let { parts.add("Gate code $it") }
        trip.notes?.let { parts.add(it) }
        (pin?.effectivePrivateNote() ?: pin?.effectiveSharedTip())?.let { parts.add("Your pin: $it") }
        return parts.joinToString(" · ").ifEmpty { null }
    }

    /**
     * The driver's saved pin for this drop-off, only when the address matches. Being close by is never
     * enough, so stores and neighbors stay quiet.
     */
    fun matchingPin(trip: ActiveTrip?, pins: List<DoorstepPinRecord>): DoorstepPinRecord? {
        if (trip == null || trip.stage != TripStage.DROPOFF) return null
        return (trip.addressKey ?: trip.address)?.let { pinAtAddress(it, pins) }
    }

    /** Prefers a pin for the exact unit over one for the whole building. */
    fun pinAtAddress(address: String, pins: List<DoorstepPinRecord>): DoorstepPinRecord? =
        pins.filter { !it.isSample && DropOffAddress.matches(it.addressKey, address) }
            .maxByOrNull { it.addressKey.length }
}
