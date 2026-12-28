package app.thegigcompanion.capture.stackpilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedStoreWaitsTest {
    private val lat = 31.3113
    private val lng = -92.4451
    private val fridayNight = "WEEKDAY_DINNER"

    private fun store(wait: Int?, now: Boolean = true, speed: Double? = null, at: Double = lat) = SharedStore(at, lng, wait, now, speed)
    private fun visit(wait: Double, bucket: String = fridayNight, at: Double = lat) = StoreVisit("taco bell", null, bucket, wait, at, lng, 1L)

    @Test
    fun readsWhatTheServerSends() {
        val stores = SharedStoreWaits.parse(
            """{"ok":true,"branches":[
                {"lat":31.3,"lng":-92.4,"wait_minutes":18,"at_this_time":true,"items_per_minute":null},
                {"lat":31.2,"lng":-92.5,"wait_minutes":null,"at_this_time":false,"items_per_minute":1.4}]}""",
        )
        assertEquals(SharedStore(31.3, -92.4, 18, true, null), stores[0])
        assertEquals(SharedStore(31.2, -92.5, null, false, 1.4), stores[1])
        assertTrue(SharedStoreWaits.parse("""{"ok":false}""").isEmpty())
    }

    @Test
    fun warnsOnlyWhenThisStoreIsBusyRightNow() {
        fun busy(own: List<StoreVisit>, shared: List<SharedStore>) = SharedStoreWaits.busyWait(own, shared, lat, lng, fridayNight)
        assertEquals(18 to false, busy(emptyList(), listOf(store(18))))
        assertNull("busy at another time", busy(emptyList(), listOf(store(18, now = false))))
        assertNull("a short wait", busy(emptyList(), listOf(store(9))))
        assertNull("another branch", busy(emptyList(), listOf(store(18, at = lat + 0.02))))
        assertNull(busy(emptyList(), emptyList()))
    }

    @Test
    fun theDriversOwnWaitsComeFirst() {
        fun busy(own: List<StoreVisit>) = SharedStoreWaits.busyWait(own, listOf(store(18)), lat, lng, fridayNight)
        assertEquals(12 to true, busy(List(3) { visit(12.0) }))
        assertNull("always quick for this driver", busy(List(3) { visit(3.0) }))
        assertEquals("two visits are too few", 18 to false, busy(List(2) { visit(3.0) }))
        assertEquals("other times do not count", 18 to false, busy(List(3) { visit(3.0, bucket = "WEEKDAY_LUNCH") }))
        assertEquals("other branches do not count", 18 to false, busy(List(3) { visit(3.0, at = lat + 0.02) }))
    }

    @Test
    fun wordsTheOfferLine() {
        assertEquals("Drivers wait about 18 min here around this time", SharedStoreCopy.offerNote(store(18), shopping = false))
        assertEquals("Drivers usually wait about 7 min here", SharedStoreCopy.offerNote(store(7, now = false), shopping = false))
        assertEquals("Drivers shop about 1.4 items a min here", SharedStoreCopy.offerNote(store(18, speed = 1.4), shopping = true))
        assertNull(SharedStoreCopy.offerNote(store(18), shopping = true))
        assertNull(SharedStoreCopy.offerNote(store(null, speed = 1.4), shopping = false))
    }

    @Test
    fun sendsNoReadableAddressOrAccount() {
        val body = SharedStoreWaits.reportBody(
            SharedStoreWaits.randomId(), "DoorDash", "taco bell", "100 Sample Street, Alexandria, LA", lat, lng, 600, null, 1_798_000_000_000L,
        )
        assertFalse(body.toString().contains("sample", ignoreCase = true))
        assertEquals(
            setOf("id", "contributor", "platform", "store", "geohash", "wait_sec", "dow", "hour", "address_hash"),
            body.keys().asSequence().toSet(),
        )
        assertEquals(8, body.getString("geohash").length)
        assertTrue(body.getString("contributor").matches(Regex("[0-9a-f]{32}")))
    }

    @Test
    fun oneAddressHasOneCodeHoweverItIsWritten() {
        val code = SharedStoreWaits.addressHash("100 Sample Street, Alexandria, LA")
        assertEquals(code, SharedStoreWaits.addressHash("100 Sample St"))
        assertNotEquals(code, SharedStoreWaits.addressHash("102 Sample St"))
        assertTrue(code!!.matches(Regex("[0-9a-f]{16}")))
        assertNull(SharedStoreWaits.addressHash(null))
    }

    @Test
    fun stackPilotSaysWhenAWaitIsFromOtherDrivers() {
        val taco = PilotStop(StopType.PICKUP, "Taco Bell", PilotPoint(lat, lng), waitMinutes = 18.0, waitShared = true)
        val advice = PilotAdvice(taco, 0, null, 0.0, 5.0, false, taco, PilotPlan(listOf(0), 0.0, 0.0, listOf(0L)))
        assertEquals("Taco Bell: 18 min average wait (other drivers).", StackPilotCopy.wait(advice))
    }
}
