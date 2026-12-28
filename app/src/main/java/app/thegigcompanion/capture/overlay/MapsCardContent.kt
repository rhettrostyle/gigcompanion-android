package app.thegigcompanion.capture.overlay

import app.thegigcompanion.android.auto.CarCopy
import app.thegigcompanion.android.auto.TripContent
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.GateCheckCopy
import app.thegigcompanion.android.data.NearbyGateCode
import app.thegigcompanion.android.data.SharedNote
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.ActiveTrip
import app.thegigcompanion.capture.GigPlatform
import kotlin.math.roundToInt

/** All wording on the Google Maps card, in one place for later translation. */
object MapsCardCopy {
    const val THIS_DASH = "This dash"
    const val MORE = "Show more"
    const val LESS = "Show less"
    const val HIDE = "Hide"
    const val READ_NOTES = "Read notes aloud"
    const val COPY_GATE_CODE = "Copy gate code"
    const val PIN_SPOT = "Pin this spot"
    const val SHOW_CARD = "Show info card"
    const val HIDDEN_TOAST = "Hidden until your next stop"
    const val COPIED_TOAST = "Gate code copied"
    const val CANNOT_READ_TOAST = "Could not read these notes aloud"

    fun backTo(app: String) = "Back to $app"
    fun appMissing(app: String) = "$app is not installed"
    fun orderPay(usd: Double, orders: Int) =
        if (orders > 1) "${CarCopy.money(usd)} for $orders orders" else "${CarCopy.money(usd)} order"
    fun dashLine(totals: String) = "Dash $totals"
    fun dashTotals(earned: Double, hourly: Double) =
        CarCopy.money(earned) + if (hourly > 0.0) " · $${hourly.roundToInt()}/hr" else ""
    fun yourPin(note: String) = "Your pin: $note"
}

/** What the card shows. Two equal models look the same, so the card is only redrawn on a change. */
data class MapsCardModel(
    /** Changes with every new stop; a hidden card comes back when this does. */
    val stopKey: String,
    val title: String,
    /** Always visible: stop type or due time, and pay. */
    val summary: String,
    val notes: String? = null,
    val pinNote: String? = null,
    /** The driver's own gate codes saved nearby, when this order shows none. */
    val gateCheck: String? = null,
    /** What other drivers shared about this address. */
    val sharedNotes: List<SharedNote> = emptyList(),
    val dash: String? = null,
    val gateCode: String? = null,
    val spokenNotes: String? = null,
    val backTo: GigPlatform? = null,
)

object MapsCardContent {
    fun build(
        snapshot: ShiftSnapshot,
        trip: ActiveTrip?,
        pin: DoorstepPinRecord?,
        lastGigApp: GigPlatform?,
        nowMs: Long,
        nearbyGateCodes: List<NearbyGateCode> = emptyList(),
        sharedNotes: List<SharedNote> = emptyList(),
    ): MapsCardModel {
        val totals = MapsCardCopy.dashTotals(snapshot.earningsUsd, ShiftStateStore.computeLiveHourlyRate(snapshot, nowMs))
        if (trip == null) {
            return MapsCardModel(stopKey = "dash", title = MapsCardCopy.THIS_DASH, summary = totals, backTo = lastGigApp)
        }
        val destination = TripContent.destinationLines(trip)
        val pay = trip.payUsd?.let { MapsCardCopy.orderPay(it, trip.orderCount) }
        return MapsCardModel(
            stopKey = trip.stopKey,
            title = destination.first(),
            summary = listOfNotNull(trip.dueBy ?: destination.last(), pay).joinToString(" · "),
            notes = TripContent.notesText(trip, pin = null),
            pinNote = (pin?.effectivePrivateNote() ?: pin?.effectiveSharedTip())?.let { MapsCardCopy.yourPin(it) },
            gateCheck = nearbyGateCodes.takeIf { it.isNotEmpty() }?.let { GateCheckCopy.summary(it) },
            sharedNotes = sharedNotes.take(2),
            dash = MapsCardCopy.dashLine(totals),
            gateCode = trip.gateCode,
            spokenNotes = TripContent.notesText(trip, pin),
            backTo = trip.platform,
        )
    }
}

enum class MapsCardVisibility { SHOW, KEEP, HIDE }

object MapsCardPolicy {
    private const val WIDTH_DP = 320f
    private const val EDGE_DP = 8f
    private const val DEFAULT_BOTTOM_DP = 120f
    private const val MIN_TOP_DP = 36f

    /** Only ever over Google Maps. The volume panel and notification shade do not count as leaving. */
    fun visibilityFor(foregroundPackage: String?): MapsCardVisibility = when (foregroundPackage) {
        MultiAppLauncher.GOOGLE_MAPS_PACKAGE -> MapsCardVisibility.SHOW
        null, "com.android.systemui" -> MapsCardVisibility.KEEP
        else -> MapsCardVisibility.HIDE
    }

    fun edgePx(density: Float): Int = (EDGE_DP * density).toInt()

    /** Leaves the floating button's strip on the right edge clear at any height. */
    fun widthPx(screenWidthPx: Int, density: Float): Int {
        val buttonStrip = (FloatingBubblePositionPolicy.BUBBLE_SIZE_DP * density).toInt()
        return (WIDTH_DP * density).toInt().coerceAtMost(screenWidthPx - buttonStrip - 2 * edgePx(density))
    }

    /** Distance from the bottom of the screen. The default clears Google Maps' arrival bar. */
    fun bottomPx(savedPx: Int?, cardHeightPx: Int, screenHeightPx: Int, density: Float): Int {
        val min = edgePx(density)
        val max = (screenHeightPx - cardHeightPx - (MIN_TOP_DP * density).toInt()).coerceAtLeast(min)
        return (savedPx ?: (DEFAULT_BOTTOM_DP * density).toInt()).coerceIn(min, max)
    }
}
