package app.thegigcompanion.capture

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class ActiveTripTest {
    @Before
    @After
    fun reset() = ActiveTripStore.clear()

    private fun parse(vararg texts: String, details: Boolean = true, at: Long = 1_000L, stores: List<String?> = listOf("Sample Cuisine")) = TripScreenParser.parse(
        context = ScreenReadContext(GigPlatform.DOORDASH.packageName, at, visibleTexts = texts.toList()),
        platform = GigPlatform.DOORDASH,
        acceptedStoreNames = stores,
        includeCustomerDetails = details,
        findSavedPinId = { if (it == "100 Sample Canyon Drive") "pin_1" else null },
    )

    private val dropOff = arrayOf(
        "Delivery for", "Sam T", "100 Sample Canyon Drive", "Leave it at the door", "Gate code #4421",
        "Complete delivery steps",
    )

    @Test
    fun readsDropOffStop() {
        val trip = parse(*dropOff)!!
        assertEquals(TripStage.DROPOFF, trip.stage)
        assertEquals("Sam T", trip.customerName)
        assertEquals("100 Sample Canyon Drive", trip.address)
        assertEquals("#4421", trip.gateCode)
    }

    @Test
    fun withoutOptIn_keepsNoCustomerNameOrAddress() {
        val trip = parse(*dropOff, details = false)!!
        assertNull(trip.customerName)
        assertNull(trip.address)
        assertEquals("#4421", trip.gateCode)
        assertEquals("12 Main St", parse("Pick up by 1:30 PM", "12 Main St", details = false)!!.address)
    }

    @Test
    fun withoutOptIn_nextCustomerStillNeverGetsTheLastGateCode() {
        ActiveTripStore.update(parse(*dropOff, details = false)!!)
        ActiveTripStore.update(parse("Delivery for", "Alex", "9 Other St", details = false, at = 2_000L)!!)
        val next = ActiveTripStore.current(2_000L)!!
        assertNull(next.gateCode)
        assertNull(next.savedPinId)
    }

    @Test
    fun findsSavedPinWithoutKeepingTheAddress() {
        val trip = parse(*dropOff, details = false)!!
        assertEquals("pin_1", trip.savedPinId)
        assertNull(trip.address)
    }

    @Test
    fun readsDueTime_forTheCurrentStage() {
        assertEquals("Pick up by 11:27 AM", parse("Pick up by 11:27 AM", "Deliver by 11:50 AM")!!.dueBy)
        assertEquals("Deliver by 1:50 PM", parse("Deliver by 1:50 PM", "Delivery for", "Sam T")!!.dueBy)
        assertNull(parse(*dropOff)!!.dueBy)
    }

    @Test
    fun withSeveralOrders_namesOnlyAStoreShownOnScreen() {
        val stores = listOf("Sample Cuisine", "Test Tacos")
        assertNull(parse(*dropOff, stores = stores)!!.storeName)
        assertEquals("Test Tacos", parse("Pick up by 1:30 PM", "Test Tacos", stores = stores)!!.storeName)
    }

    @Test
    fun buttonsAreNotNames_andOtherOrdersAreIgnored() {
        assertNull(parse("Delivery for", "Directions", "Leave it at the door")!!.customerName)
        assertNull(parse("Delivery for", "Leave it at the door")!!.customerName)
        assertNull(parse(*dropOff, "Jump to this task"))
        assertNull(parse("Earnings", "Ratings"))
    }

    @Test
    fun laterScreensOfTheSameStopKeepEarlierDetails() {
        ActiveTripStore.update(parse(*dropOff)!!)
        ActiveTripStore.update(parse("Take a photo", "Complete delivery", at = 2_000L)!!)
        assertEquals("Sam T", ActiveTripStore.current(2_000L)?.customerName)
    }

    @Test
    fun aDifferentStopNeverInheritsTheLastCustomersDetails() {
        ActiveTripStore.update(parse(*dropOff)!!)
        ActiveTripStore.update(parse("Delivery for", "Alex", "9 Other St", at = 2_000L)!!)
        val next = ActiveTripStore.current(2_000L)!!
        assertEquals("Alex", next.customerName)
        assertNull(next.gateCode)
        assertNull(next.notes)
    }

    @Test
    fun clearsForTheRightApp_expires_andNumbersEachTrip() {
        ActiveTripStore.update(parse(*dropOff)!!)
        val firstId = ActiveTripStore.current(1_000L)!!.tripId
        ActiveTripStore.clear(GigPlatform.UBER_EATS)
        assertNotEquals(null, ActiveTripStore.current(1_000L))
        assertNull(ActiveTripStore.current(1_000L + ActiveTripStore.STALE_AFTER_MS))
        ActiveTripStore.clear(GigPlatform.DOORDASH)
        assertNull(ActiveTripStore.current(1_000L))
        ActiveTripStore.update(parse(*dropOff)!!)
        assertNotEquals(firstId, ActiveTripStore.current(1_000L)!!.tripId)
    }
}
