package app.thegigcompanion.capture.stackpilot

import app.thegigcompanion.capture.ScreenReadContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/** Made-up layouts. The real task list still needs a driver screenshot. */
class TaskListParserTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private val now = ZonedDateTime.of(2026, 12, 28, 17, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun parse(vararg lines: String, accepted: List<String?> = listOf("Chili's", "Taco Bell")) = TaskListParser.parse(
        ScreenReadContext(packageName = "com.doordash.driverapp", capturedAtMs = now, visibleTexts = lines.toList()),
        accepted, zone,
    )

    private fun minutes(ms: Long?) = (ms!! - now) / 60_000

    @Test
    fun readsEveryStopWithItsDeadline() {
        val list = parse(
            "Pickup", "Chili's", "500 Main St", "Pick up by 5:10 PM",
            "Pickup", "Taco Bell", "620 Main St", "Pick up by 5:10 PM",
            "Drop-off", "Jane D", "100 Sample Dr", "Deliver by 5:40 PM",
            "Drop-off", "John S", "20 Test Ln, Sampleville", "Deliver by 5:40 PM",
        )!!
        assertTrue(list.complete)
        assertEquals(listOf("Chili's", "Taco Bell", null, null), list.stops.map { it.storeName })
        assertEquals(listOf(10L, 10L, 40L, 40L), list.stops.map { minutes(it.dueAtMs) })
        // Which order each drop-off belongs to is unknown, so both pickups come first
        assertEquals(setOf(0, 1), list.stops[2].needs)
        assertFalse("customer names are not kept", list.toString().contains("Jane"))
    }

    @Test
    fun pairsADropOffWithTheStoreItNames() {
        val list = parse(
            "Pick up by 5:10 PM", "Chili's", "500 Main St",
            "Pick up by 5:15 PM", "Taco Bell", "620 Main St",
            "Deliver by 5:30 PM", "Jane D", "100 Sample Dr", "Order from Taco Bell",
            "Deliver by 5:45 PM", "John S", "20 Test Ln", "Order from Chili's",
        )!!
        assertTrue(list.complete)
        assertEquals(setOf(1), list.stops[2].needs)
        assertEquals(setOf(0), list.stops[3].needs)
    }

    @Test
    fun ordersAlreadyPickedUpNeedNoPickup() {
        val list = parse(
            "Pickup from", "Chili's", "500 Main St", "Pick up by 5:10 PM",
            "Delivery for", "Jane D", "100 Sample Dr", "Deliver by 5:30 PM", "Taco Bell order",
            "Delivery for", "John S", "20 Test Ln", "Deliver by 5:45 PM", "Chili's order",
        )!!
        assertEquals(emptySet<Int>(), list.stops[1].needs)
        assertEquals(setOf(0), list.stops[2].needs)
    }

    @Test
    fun aHalfReadListGivesNoAdvice() {
        // The second drop-off is off screen, then has no deadline
        assertFalse(parse("Pickup", "Chili's", "500 Main St", "Drop-off", "Jane D", "100 Sample Dr", "Deliver by 5:40 PM")!!.complete)
        assertFalse(
            parse("Drop-off", "Jane D", "100 Sample Dr", "Deliver by 5:40 PM", "Drop-off", "John S", "20 Test Ln")!!.complete,
        )
    }

    @Test
    fun otherScreensAreNotTheList() {
        // One stop's own screen
        assertNull(parse("Delivery for", "Jane D", "100 Sample Dr", "Deliver by 5:40 PM", "Leave it at the door", "Complete delivery steps"))
        assertNull(parse("Pickup from", "Chili's", "500 Main St", "Pick up by 5:10 PM", "Deliver by 5:40 PM", "Directions"))
        // Another stacked order's detail page
        assertNull(parse("100 Sample Canyon Drive", "Deliver at 5:47 PM", "Instructions", "Order Details", "Call Store", "Jump to this task"))
        // An offer
        assertNull(parse("Decline", "$11.00", "2.9 mi", "Deliver by 5:40 PM", "Pickup", "Chili's", "Drop-off", "100 Sample Dr", "Accept"))
    }

    @Test
    fun timesWithoutADateUseTheClosestMatch() {
        fun near(text: String, atMs: Long = now) = (TaskListParser.timeNear(text, atMs, zone)!! - atMs) / 60_000
        assertEquals(40, near("5:40 PM"))
        assertEquals(40, near("5:40"))
        val lateNight = now + 6 * 3_600_000L + 50 * 60_000L // 11:50 PM
        assertEquals(20, near("12:10 AM", lateNight))
        assertEquals(-20, near("11:30 PM", lateNight))
    }
}
