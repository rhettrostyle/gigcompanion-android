package app.thegigcompanion.capture.stackpilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StackPilotSolverTest {
    private val now = 1_800_000_000_000L

    /** Points on a straight road, in road miles. */
    private fun at(miles: Double) = PilotPoint(38.0 + miles / StackPilotConfig.ROAD_FACTOR / 69.0934, -120.0)
    private fun due(min: Double) = now + (min * 60_000).toLong()
    private fun pickup(name: String, at: Double, wait: Double = 0.0, by: Double? = null) =
        PilotStop(StopType.PICKUP, name, at(at), by?.let(::due), wait, if (wait > 0) 5 else 0)
    private fun drop(name: String, at: Double, by: Double?, vararg needs: Int) =
        PilotStop(StopType.DROPOFF, name, at(at), by?.let(::due), needs = needs.toSet())
    private fun solve(vararg stops: PilotStop, pace: Double = 1.0) = StackPilotSolver.solve(stops.toList(), at(0.0), now, pace)

    @Test
    fun straightRoadHelperMeasuresRoadMiles() = assertEquals(4.0, at(0.0).roadMilesTo(at(4.0)), 0.01)

    @Test
    fun suggestsTheCloserStopWhenItSavesMiles() {
        // Listed: 4 miles out, back to 1, then on to 5
        val advice = solve(drop("100 Sample Dr", 4.0, 60.0), drop("20 Test Ln", 1.0, 60.0), drop("9 Demo Ct", 5.0, 60.0))!!
        assertEquals("20 Test Ln", advice.first.label)
        assertEquals("100 Sample Dr", advice.next!!.label)
        assertEquals(6.0, advice.savedMiles, 0.05)
        assertEquals(15.0, advice.savedMinutes, 0.2)
        assertEquals("Jump to 20 Test Ln first, then 100 Sample Dr.", StackPilotCopy.headline(advice))
        assertEquals("Saves about 6.0 mi and 15 min. Every drop-off stays on time.", StackPilotCopy.savings(advice))
        assertNull(StackPilotCopy.wait(advice))
    }

    @Test
    fun neverPutsADropOffBeforeItsPickup() {
        val stops = listOf(pickup("A", 3.0), pickup("B", 1.0), drop("a", 1.0, 90.0, 0), drop("b", 4.0, 90.0, 1))
        val orders = StackPilotSolver.validOrders(stops).toList()
        assertEquals(6, orders.size)
        assertTrue(orders.all { it.indexOf(0) < it.indexOf(2) && it.indexOf(1) < it.indexOf(3) })
    }

    @Test
    fun fourOrdersAreFullyCompared() {
        val stops = List(4) { pickup("P$it", it.toDouble()) } + List(4) { drop("D$it", it.toDouble(), 120.0, it) }
        assertEquals(2520, StackPilotSolver.validOrders(stops).count())
    }

    @Test
    fun aRouteThatCutsADeadlineIsNeverSuggested() {
        // Doing the near stop first gets to the far one at 12 min (4 mi, plus one hand-off)
        fun far(by: Double) = solve(drop("Far", 4.0, by), drop("Near", 1.0, 60.0), drop("Farther", 5.0, 60.0))
        assertNotNull(far(17.1))
        assertNull(far(16.9))
    }

    @Test
    fun deadlinesUseNormalSpeedEvenForAFastDriver() {
        assertNull(solve(drop("Far", 4.0, 16.9), drop("Near", 1.0, 60.0), drop("Farther", 5.0, 60.0), pace = 0.5))
    }

    @Test
    fun smallSavingsAndMissingDeadlinesStaySilent() {
        // Saves 0.8 mi and 2 min
        assertNull(solve(drop("A", 0.8, 60.0), drop("B", 0.4, 60.0), drop("C", 2.0, 60.0)))
        assertNull(solve(drop("A", 4.0, null), drop("B", 1.0, 60.0), drop("C", 5.0, 60.0)))
    }

    @Test
    fun staysSilentWhenAlreadyAtTheFirstStop() {
        assertNull(solve(drop("Here", 0.05, 4.0), drop("B", 1.0, 60.0)))
    }

    @Test
    fun aLongerWaitGoesFirstWhenTheDriveIsAboutTheSame() {
        // Two stores next door to each other, both on the way
        val advice = solve(
            drop("9 Demo Ct", 5.0, 90.0),
            pickup("Taco Bell", 1.0, wait = 3.0),
            pickup("Chili's", 1.2, wait = 14.0),
            drop("20 Test Ln", 2.0, 90.0, 1),
            drop("30 Test Ln", 2.2, 90.0, 2),
        )!!
        assertEquals("Chili's", advice.first.label)
        assertEquals("Taco Bell", advice.next!!.label)
        assertEquals("Chili's: 14 min average wait (5 pickups).", StackPilotCopy.wait(advice))
    }

    @Test
    fun aLongWaitGoesLastWhenItWouldMakeTheOtherOrderLate() {
        val stops = arrayOf(
            pickup("Chili's", 1.0, wait = 14.0),
            pickup("Taco Bell", 1.2),
            drop("20 Test Ln", 2.0, 15.0, 1),
            drop("30 Test Ln", 2.2, 90.0, 0),
        )
        val advice = solve(*stops)!!
        assertTrue(advice.fixesDeadline)
        assertEquals(listOf(1, 2), advice.plan.order.take(2))
        assertEquals("Chili's", advice.waitStore!!.label)
        // Without the wait, DoorDash's order is fine
        assertNull(solve(stops[0].copy(waitMinutes = 0.0, waitRuns = 0), stops[1], stops[2], stops[3]))
    }

    @Test
    fun aPickupIsNeverMadeLate() {
        fun far(by: Double) = solve(pickup("Far", 4.0, by = by), drop("Near", 1.0, 60.0), drop("Farther", 5.0, 60.0, 0))
        assertNull(far(11.0))
        assertNotNull(far(13.0))
    }

    @Test
    fun spokenAdviceLeavesOutTheAddress() {
        val advice = solve(drop("100 Sample Dr", 4.0, 60.0), drop("20 Test Ln", 1.0, 60.0), drop("9 Demo Ct", 5.0, 60.0))!!
        val spoken = StackPilotCopy.spoken(advice)
        assertFalse(spoken.contains("Test Ln") || spoken.contains("Sample"))
        assertTrue(spoken.contains("stop 2 on the list"))
    }

    @Test
    fun eachStackIsSuggestedOnceUntilAStopIsAdded() {
        val alerts = StackAlerts()
        assertTrue(alerts.shouldCheck(setOf(1, 2, 3), now))
        alerts.markShown(setOf(1, 2, 3))
        assertFalse(alerts.shouldCheck(setOf(1, 2, 3), now + 600_000))
        assertFalse("a finished stop is not a new stack", alerts.shouldCheck(setOf(2, 3), now + 600_000))
        assertTrue(alerts.shouldCheck(setOf(2, 3, 4), now + 600_000))
    }
}
