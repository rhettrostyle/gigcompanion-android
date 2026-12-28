package app.thegigcompanion.capture.stackpilot

import android.content.Context
import app.thegigcompanion.android.BuildConfig
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.DropOffAddress
import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.android.location.OfferGradingStore
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.AutoCaptureDiagnostics
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.StoreTimes
import app.thegigcompanion.capture.overlay.FloatingPinApproachOverlayManager
import java.util.Locale

/** StackPilot wording, in one place for later translation. */
object StackPilotCopy {
    const val BADGE = "StackPilot (Pro)"
    const val NUDGE = "Stacked order: tap the task menu once for StackPilot."

    fun headline(advice: PilotAdvice): String {
        val next = advice.next?.let { ", then ${it.label}" }.orEmpty()
        return "Jump to ${advice.first.label} first$next."
    }

    fun savings(advice: PilotAdvice): String {
        val miles = Math.round(advice.savedMiles * 10) / 10.0
        val minutes = Math.round(advice.savedMinutes)
        val saved = listOfNotNull(
            String.format(Locale.US, "%.1f mi", miles).takeIf { miles > 0.0 },
            "$minutes min".takeIf { minutes > 0 },
        ).joinToString(" and ")
        return if (saved.isEmpty()) "Keeps every drop-off on time." else "Saves about $saved. Every drop-off stays on time."
    }

    fun wait(advice: PilotAdvice): String? = advice.waitStore?.let {
        val pickups = when {
            it.waitShared -> "other drivers"
            it.waitRuns == 1 -> "1 pickup"
            else -> "${it.waitRuns} pickups"
        }
        "${it.label}: ${Math.round(it.waitMinutes)} min average wait ($pickups)."
    }

    /** A drop-off is read by its place on the list, never by address, in case someone else is in the car. */
    fun spoken(advice: PilotAdvice): String {
        val first = if (advice.first.type == StopType.PICKUP) advice.first.label else "drop-off, stop ${advice.firstPosition + 1} on the list,"
        return "StackPilot. Jump to $first first. ${savings(advice).replace(" mi", " miles").replace(" min.", " minutes.")}"
    }
}

/** Places a stop using only what this phone already knows. Addresses are never looked up online. */
object StopLocator {
    private const val MAX_AWAY_MILES = 30.0
    private const val SAME_PLACE_MILES = 0.25

    fun locate(stop: ListedStop, visits: List<StoreVisit>, pins: List<DoorstepPinRecord>, near: PilotPoint): PilotPoint? {
        val key = StoreWaits.addressKey(stop.address) ?: return null
        val known = if (stop.type == StopType.PICKUP) {
            visits.filter { it.addressKey != null && DropOffAddress.sameBuilding(it.addressKey, key) }.map { PilotPoint(it.lat, it.lng) }
        } else {
            pins.filter { !it.isSample && DropOffAddress.sameBuilding(it.addressKey, key) }.map { PilotPoint(it.lat, it.lng) }
        }.filter { apart(it, near) <= MAX_AWAY_MILES }
        val best = known.firstOrNull() ?: return null
        // The same street and number in two towns
        return best.takeIf { known.all { other -> apart(it, other) <= SAME_PLACE_MILES } }
    }

    private fun apart(a: PilotPoint, b: PilotPoint) = GeoMath.haversineMiles(a.lat, a.lng, b.lat, b.lng)
}

/** Shows one suggestion per stack, and again only when a stop is added. */
class StackAlerts {
    private var shownIds: Set<Int> = emptySet()
    private var checkedIds: Set<Int> = emptySet()
    private var checkedAtMs = 0L

    fun shouldCheck(ids: Set<Int>, nowMs: Long): Boolean {
        if (shownIds.isNotEmpty() && shownIds.containsAll(ids)) return false
        if (ids == checkedIds && nowMs - checkedAtMs < RECHECK_MS) return false
        checkedIds = ids
        checkedAtMs = nowMs
        return true
    }

    fun markShown(ids: Set<Int>) {
        shownIds = ids
    }

    fun clear() {
        shownIds = emptySet()
        checkedIds = emptySet()
        checkedAtMs = 0L
    }

    private companion object {
        const val RECHECK_MS = 30_000L
    }
}

/**
 * Suggests a better stop order for stacked DoorDash orders. Advice only: it reads the task list the
 * driver opened, never taps, and keeps addresses and deadlines in memory on this phone.
 */
object StackPilot {
    private const val NUDGE_MS = 10_000L
    private const val ADVICE_MS = 30_000L
    /** GPS stays quiet while parked, so an older fix is still where the driver is. */
    private const val MAX_FIX_AGE_MS = 15 * 60_000L

    val arrivals = ArrivalTrack()
    private val alerts = StackAlerts()

    fun isEnabled(context: Context): Boolean =
        BuildConfig.PRO_STACK_PILOT_ENABLED && ShiftStateStore.isStackPilotEnabled(context)

    fun resetShift() {
        arrivals.clear()
        alerts.clear()
    }

    fun isStack(offer: OfferSnapshot, open: List<OfferSnapshot>): Boolean =
        open.size >= 2 || offer.isAddOn || (offer.orderCount ?: 1) >= 2

    /** Silent. One small card after a stacked order or add-on is accepted. */
    fun onAccepted(context: Context, offer: OfferSnapshot, open: List<OfferSnapshot>) {
        if (offer.platform != GigPlatform.DOORDASH || !isStack(offer, open) || !isEnabled(context)) return
        if (FloatingPinApproachOverlayManager.isShowing()) return
        FloatingPinApproachOverlayManager.showStackPilot(context, StackPilotCopy.NUDGE, emptyList(), NUDGE_MS)
    }

    fun onTaskList(context: Context, packageName: String, list: TaskList, nowMs: Long) {
        if (!isEnabled(context) || !alerts.shouldCheck(list.ids, nowMs)) return
        advise(context, packageName, list, nowMs, askOthers = true)
    }

    /** With [askOthers], stores this phone does not know are looked up first, then this runs once more. */
    private fun advise(context: Context, packageName: String, list: TaskList, nowMs: Long, askOthers: Boolean) {
        // Counts and reasons only. No store, address, or time is ever logged
        fun log(reason: String) =
            AutoCaptureDiagnostics.recordAllowlistedEvent(packageName, "a11y", "StackPilot: ${list.stops.size} stops, $reason")
        if (!list.complete) return log("list not fully read")

        val fix = ShiftStateStore.read(context)
        val lat = fix.lastLat
        val lng = fix.lastLng
        if (lat == null || lng == null || nowMs - fix.lastFixAtMs > MAX_FIX_AGE_MS) return log("no recent GPS")
        val here = PilotPoint(lat, lng)
        val pins = DoorstepPinStore.readSavedPins(context)
        val bucket = StoreWaits.timeBucket(nowMs)
        val visitsByStop = list.stops.map { stop ->
            if (stop.type == StopType.PICKUP) StoreWaitDb.get(context).visits(stop.storeName) else emptyList()
        }
        val waits = list.stops.mapIndexed { i, stop -> StoreWaits.expected(StoreWaits.sameStore(visitsByStop[i], stop.address), bucket) }
        // Without an address, two branches of a chain cannot be told apart
        val askAbout = list.stops.indices.filter {
            list.stops[it].type == StopType.PICKUP && list.stops[it].address != null && waits[it].runs == 0
        }
        var waitingFor = 0
        val shared = askAbout.associateWith { i ->
            val stop = list.stops[i]
            if (askOthers) {
                SharedStoreWaits.near(context, stop.storeName, stop.address, nowMs) {
                    waitingFor -= 1
                    val laterMs = System.currentTimeMillis()
                    if (waitingFor == 0 && laterMs - nowMs < NUDGE_MS && ShiftStateStore.read(context).isActive) {
                        advise(context, packageName, list, laterMs, askOthers = false)
                    }
                }.also { if (it == null) waitingFor += 1 }
            } else {
                SharedStoreWaits.near(context, stop.storeName, stop.address, nowMs)
            }?.singleOrNull()
        }
        if (waitingFor > 0) return log("asking for shared store waits")
        val stops = list.stops.mapIndexed { i, stop ->
            val visits = visitsByStop[i]
            val wait = waits[i]
            val others = shared[i]
            PilotStop(
                type = stop.type,
                label = stop.storeName ?: stop.address!!.substringBefore(','),
                point = StopLocator.locate(stop, visits, pins, here)
                    ?: others?.let { PilotPoint(it.lat, it.lng) }
                    ?: return log("a stop is not known yet"),
                dueAtMs = stop.dueAtMs,
                waitMinutes = if (wait.runs > 0) wait.minutes else others?.waitMinutes?.toDouble() ?: 0.0,
                waitRuns = wait.runs,
                waitShared = wait.runs == 0 && others?.waitMinutes != null,
                needs = stop.needs,
            )
        }
        val advice = StackPilotSolver.solve(stops, here, nowMs, OfferGradingStore.pace(context))
            ?: return log("current order is best")
        val shown = FloatingPinApproachOverlayManager.showStackPilot(
            context,
            StackPilotCopy.headline(advice),
            listOfNotNull(StackPilotCopy.wait(advice), StackPilotCopy.savings(advice)),
            ADVICE_MS,
        )
        if (!shown) return log("card blocked")
        alerts.markShown(list.ids)
        CarTtsManager.speak(context, StackPilotCopy.spoken(advice))
        log("suggestion shown")
    }

    /** Saves and shares a finished pickup. Shopping time is not a wait, so it only counts toward shopping speed. */
    fun recordVisit(context: Context, pickup: MeasuredPickup, storeName: String?, address: String?, nowMs: Long) {
        val key = StoreTimes.normalize(storeName)
        val stay = pickup.stay ?: return
        if (key.isEmpty()) return
        SharedStoreWaits.report(context, pickup, key, address, nowMs)
        if (StoreTimes.shopItems(pickup.offer) != null) return
        try {
            StoreWaitDb.get(context).add(
                StoreVisit(
                    storeKey = key,
                    addressKey = StoreWaits.addressKey(address),
                    timeBucket = StoreWaits.timeBucket(nowMs),
                    waitMinutes = pickup.waitSec / 60.0,
                    lat = stay.lat,
                    lng = stay.lng,
                    finishedAtMs = nowMs,
                ),
            )
        } catch (_: android.database.SQLException) {
            // A full disk must not stop the screen reader
        }
    }
}

/** How long the driver waited for [offer]. */
data class MeasuredPickup(val offer: OfferSnapshot, val waitSec: Int, val stay: ArrivalTrack.Stay?)
