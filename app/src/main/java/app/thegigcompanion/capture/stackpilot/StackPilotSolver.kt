package app.thegigcompanion.capture.stackpilot

import app.thegigcompanion.android.location.GeoMath

/** Limits for StackPilot, in one place so they are easy to tune. */
object StackPilotConfig {
    const val MIN_ON_TIME_BUFFER_MIN = 5.0
    const val MIN_MILE_SAVINGS = 1.0
    const val MIN_TIME_SAVINGS = 4.0

    /** Routes this close in time count as a tie, and the longer wait goes first. */
    const val TIE_MINUTES = 2.0
    const val MAX_STOPS = 8

    /** Roads are longer than a straight line. */
    const val ROAD_FACTOR = 1.3
    const val MINUTES_PER_MILE = 2.5
    const val HANDOFF_MINUTES = 2.0

    /** Deadlines are checked at normal speed, even if the driver's own pace is faster. */
    const val MIN_SAFETY_PACE = 1.0
    const val AT_STOP_MILES = 0.1
}

enum class StopType { PICKUP, DROPOFF }

data class PilotPoint(val lat: Double, val lng: Double) {
    fun roadMilesTo(other: PilotPoint): Double =
        GeoMath.haversineMiles(lat, lng, other.lat, other.lng) * StackPilotConfig.ROAD_FACTOR
}

/** One stop with everything the route needs. Stops are listed in DoorDash's order. */
data class PilotStop(
    val type: StopType,
    /** The store, or the street of a drop-off. Shown on the card and never stored. */
    val label: String,
    val point: PilotPoint,
    val dueAtMs: Long? = null,
    /** The driver's usual wait here. 0 when there is no history. */
    val waitMinutes: Double = 0.0,
    val waitRuns: Int = 0,
    /** The wait comes from other drivers, because this driver has not waited here. */
    val waitShared: Boolean = false,
    /** Positions of the pickups that must come before this drop-off. */
    val needs: Set<Int> = emptySet(),
)

data class PilotPlan(
    val order: List<Int>,
    val miles: Double,
    val minutes: Double,
    /** Projected arrival at each stop, by its position in DoorDash's list. */
    val arrivalsMs: List<Long>,
)

data class PilotAdvice(
    val first: PilotStop,
    val firstPosition: Int,
    val next: PilotStop?,
    val savedMiles: Double,
    val savedMinutes: Double,
    /** DoorDash's order would cut a drop-off too close, and this one does not. */
    val fixesDeadline: Boolean,
    /** The store whose usual wait changed the order, if one did. */
    val waitStore: PilotStop?,
    val plan: PilotPlan,
)

/** Compares every valid stop order with DoorDash's. Returns null unless a better one is also safe. */
object StackPilotSolver {
    fun solve(stops: List<PilotStop>, start: PilotPoint, nowMs: Long, pace: Double): PilotAdvice? {
        if (stops.size !in 2..StackPilotConfig.MAX_STOPS) return null
        // Without a deadline, "on time" cannot be promised
        if (stops.any { it.type == StopType.DROPOFF && it.dueAtMs == null }) return null
        val listed = stops.indices.toList()
        if (!isValid(listed, stops)) return null
        if (start.roadMilesTo(stops[0].point) < StackPilotConfig.AT_STOP_MILES) return null

        val safePace = maxOf(pace, StackPilotConfig.MIN_SAFETY_PACE)
        val current = simulate(listed, stops, start, nowMs, pace)
        val currentAtSafePace = simulate(listed, stops, start, nowMs, safePace)
        val currentIsSafe = dropOffsOnTime(currentAtSafePace, stops)

        val better = validOrders(stops)
            .filter { it.first() != 0 }
            .filter { isSafe(simulate(it, stops, start, nowMs, safePace), currentAtSafePace, stops) }
            .map { simulate(it, stops, start, nowMs, pace) }
            .filter { plan ->
                !currentIsSafe ||
                    current.miles - plan.miles >= StackPilotConfig.MIN_MILE_SAVINGS ||
                    current.minutes - plan.minutes >= StackPilotConfig.MIN_TIME_SAVINGS
            }
            .toList()
        val fastest = better.minByOrNull { it.minutes } ?: return null
        val best = better.filter { it.minutes - fastest.minutes <= StackPilotConfig.TIE_MINUTES }
            .sortedBy { it.minutes }
            .maxByOrNull { plan -> firstPickup(plan, stops)?.waitMinutes ?: 0.0 } ?: fastest

        val first = stops[best.order.first()]
        val waitStore = when {
            best.order.first() != fastest.order.first() -> firstPickup(best, stops)
            !currentIsSafe && dropOffsOnTime(simulate(listed, stops, start, nowMs, safePace, countWaits = false), stops) ->
                stops.filter { it.type == StopType.PICKUP }.maxByOrNull { it.waitMinutes }
            else -> null
        }
        return PilotAdvice(
            first = first,
            firstPosition = best.order.first(),
            next = best.order.getOrNull(1)?.let { stops[it] },
            savedMiles = current.miles - best.miles,
            savedMinutes = current.minutes - best.minutes,
            fixesDeadline = !currentIsSafe,
            waitStore = waitStore?.takeIf { it.waitMinutes > 0.0 },
            plan = best,
        )
    }

    internal fun simulate(
        order: List<Int>,
        stops: List<PilotStop>,
        start: PilotPoint,
        nowMs: Long,
        pace: Double,
        countWaits: Boolean = true,
    ): PilotPlan {
        val arrivals = LongArray(stops.size)
        var here = start
        var miles = 0.0
        var minutes = 0.0
        for (i in order) {
            val stop = stops[i]
            val leg = here.roadMilesTo(stop.point)
            miles += leg
            minutes += leg * StackPilotConfig.MINUTES_PER_MILE * pace
            arrivals[i] = nowMs + (minutes * 60_000).toLong()
            minutes += when (stop.type) {
                StopType.PICKUP -> if (countWaits) stop.waitMinutes else 0.0
                StopType.DROPOFF -> StackPilotConfig.HANDOFF_MINUTES
            }
            here = stop.point
        }
        return PilotPlan(order, miles, minutes, arrivals.toList())
    }

    internal fun validOrders(stops: List<PilotStop>): Sequence<List<Int>> = sequence { extend(emptyList(), stops) }

    private suspend fun SequenceScope<List<Int>>.extend(done: List<Int>, stops: List<PilotStop>) {
        if (done.size == stops.size) {
            yield(done)
            return
        }
        for (i in stops.indices) {
            if (i !in done && done.containsAll(stops[i].needs)) extend(done + i, stops)
        }
    }

    private fun isValid(order: List<Int>, stops: List<PilotStop>): Boolean =
        order.withIndex().all { (at, i) -> order.subList(0, at).containsAll(stops[i].needs) }

    /** Every drop-off keeps the buffer, and no pickup becomes late, or later than it already would be. */
    private fun isSafe(plan: PilotPlan, current: PilotPlan, stops: List<PilotStop>): Boolean =
        dropOffsOnTime(plan, stops) && stops.withIndex().all { (i, stop) ->
            stop.type == StopType.DROPOFF || stop.dueAtMs == null ||
                plan.arrivalsMs[i] <= maxOf(stop.dueAtMs, current.arrivalsMs[i])
        }

    private fun dropOffsOnTime(plan: PilotPlan, stops: List<PilotStop>): Boolean =
        stops.withIndex().all { (i, stop) ->
            stop.type == StopType.PICKUP || stop.dueAtMs == null ||
                stop.dueAtMs - plan.arrivalsMs[i] >= StackPilotConfig.MIN_ON_TIME_BUFFER_MIN * 60_000
        }

    private fun firstPickup(plan: PilotPlan, stops: List<PilotStop>): PilotStop? =
        plan.order.map { stops[it] }.firstOrNull { it.type == StopType.PICKUP }
}
