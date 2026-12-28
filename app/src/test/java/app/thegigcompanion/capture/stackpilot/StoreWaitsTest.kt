package app.thegigcompanion.capture.stackpilot

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.capture.CaptureSource
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.OfferStateTracker
import app.thegigcompanion.capture.StoreTap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class StoreWaitsTest {
    private val min = 60_000L

    private fun visit(wait: Double, bucket: String = "WEEKDAY_DINNER", at: Long = 0, address: String? = "500 main st", lat: Double = 38.0) =
        StoreVisit("chili s", address, bucket, wait, lat, -120.0, at)

    @Test
    fun usesThisTimeOfDayThenAnyTimeThenNoWait() {
        val visits = listOf(visit(20.0), visit(10.0), visit(3.0, "WEEKDAY_LUNCH"))
        assertEquals(ExpectedWait(15.0, 2), StoreWaits.expected(visits, "WEEKDAY_DINNER"))
        assertEquals(ExpectedWait(11.0, 3), StoreWaits.expected(visits, "WEEKDAY_LUNCH"))
        assertEquals(ExpectedWait(0.0, 0), StoreWaits.expected(emptyList(), "WEEKDAY_LUNCH"))
    }

    @Test
    fun onlyTheLastTenPickupsCount() {
        val visits = List(10) { visit(12.0, at = 100L + it) } + List(20) { visit(2.0, at = it.toLong()) }
        assertEquals(ExpectedWait(12.0, 10), StoreWaits.expected(visits, "WEEKDAY_DINNER"))
    }

    @Test
    fun branchesOfAChainStayApart() {
        val visits = listOf(visit(5.0), visit(9.0, address = "77 oak ave"), visit(1.0, address = null))
        assertEquals(listOf(5.0), StoreWaits.sameStore(visits, "500 Main Street, Sampleville").map { it.waitMinutes })
        assertEquals(listOf(1.0), StoreWaits.sameStore(visits, null).map { it.waitMinutes })
    }

    @Test
    fun timeBuckets() {
        fun bucket(day: Int, hour: Int): String {
            val zone = ZoneId.of("America/Los_Angeles")
            return StoreWaits.timeBucket(ZonedDateTime.of(2026, 12, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli(), zone)
        }
        assertEquals("WEEKEND_DINNER", bucket(27, 18))
        assertEquals("WEEKDAY_LUNCH", bucket(28, 12))
        assertEquals("WEEKDAY_LATE", bucket(28, 1))
    }

    @Test
    fun stopsAreFoundOnlyFromThisPhone() {
        val here = PilotPoint(38.0, -120.0)
        fun pin(address: String, lat: Double) = DoorstepPinRecord("p$lat", address, null, null, lat, -120.0, null, "")
        fun drop(address: String?) = ListedStop(StopType.DROPOFF, null, address, 1L, id = 1)
        val pins = listOf(pin("100 sample dr apt 4", 38.01), pin("20 test ln", 38.02), pin("20 test ln", 38.2))
        assertEquals(PilotPoint(38.01, -120.0), StopLocator.locate(drop("100 Sample Drive"), emptyList(), pins, here))
        assertNull("new address", StopLocator.locate(drop("5 Demo Ct"), emptyList(), pins, here))
        assertNull("two towns", StopLocator.locate(drop("20 Test Ln"), emptyList(), pins, here))
        assertNull("too far", StopLocator.locate(drop("100 Sample Drive"), emptyList(), pins, PilotPoint(40.0, -120.0)))
        val store = ListedStop(StopType.PICKUP, "Chili's", "500 Main St", 1L, id = 2)
        assertEquals(here, StopLocator.locate(store, listOf(visit(5.0)), emptyList(), PilotPoint(38.1, -120.0)))
    }

    private fun offer(platform: GigPlatform, store: String, pay: Double, addOn: Boolean = false) =
        OfferSnapshot(platform = platform, captureSource = CaptureSource.ACCESSIBILITY_TREE, capturedAtMs = 0, payoutUsd = pay, merchantName = store, isAddOn = addOn)

    /** Drives past, then parks at the store at minute 5. */
    private fun track() = ArrivalTrack().apply {
        add(38.02, -120.0, 1 * min)
        add(38.01, -120.0, 3 * min)
        add(38.0002, -120.0, 5 * min)
        add(38.0, -120.0, 6 * min)
    }

    @Test
    fun gpsTimesThePickupInEveryApp() {
        for (platform in GigPlatform.entries) {
            val tracker = OfferStateTracker().apply { currentStay = track()::stay }
            tracker.markOfferAcceptedManually(platform, 1 * min, offer(platform, "Chili's", 9.0))
            assertEquals(platform.name, 9 * 60, tracker.recordPickup(platform, "Chili's", 14 * min)!!.waitSec)
        }
    }

    @Test
    fun aStackedOrderTimesTheStoreItCameFrom() {
        val tracker = OfferStateTracker().apply { currentStay = track()::stay }
        val dd = GigPlatform.DOORDASH
        tracker.markOfferAcceptedManually(dd, 1 * min, offer(dd, "Chili's", 9.0))
        tracker.markOfferAcceptedManually(dd, 2 * min, offer(dd, "Taco Bell", 5.0, addOn = true))
        assertEquals("Chili's", tracker.recordPickup(dd, "Chili's", 14 * min)!!.offer.merchantName)
        assertNull("not sure which store", tracker.recordPickup(dd, null, 14 * min))
    }

    @Test
    fun tapsOnArrivedAndConfirmPickupTimeTheWaitWithoutGps() {
        val tracker = OfferStateTracker()
        val dd = GigPlatform.DOORDASH
        tracker.markOfferAcceptedManually(dd, 1 * min, offer(dd, "Chili's", 9.0))
        assertNull("no arrival", tracker.recordPickup(dd, "Chili's", 4 * min))
        tracker.recordArrival(dd, "Chili's", 5 * min)
        tracker.recordArrival(dd, "Chili's", 8 * min)
        assertEquals(12 * 60, tracker.recordPickup(dd, "Chili's", 17 * min)!!.waitSec)
        assertNull("already picked up", tracker.recordPickup(dd, "Chili's", 30 * min))
    }

    @Test
    fun onlyTheStoreButtonsCount() {
        assertTrue(StoreTap.arrived(listOf("Arrived at store")))
        assertTrue(StoreTap.pickedUp(listOf(null, "Confirm pickup")))
        assertFalse(StoreTap.pickedUp(listOf("Confirm pickup by 5:10 PM", "Directions")))
        assertFalse(StoreTap.arrived(listOf("Navigate to store")))
    }

    @Test
    fun aWaitStartsWhenTheOrderIsAcceptedIfAlreadyThere() {
        val parked = ArrivalTrack().apply { add(38.0, -120.0, 1 * min) }
        assertEquals(10 * min, parked.stay()!!.waitStart(acceptedAtMs = 10 * min, nowMs = 14 * min))
        assertNull("arrival not seen", parked.stay()!!.waitStart(acceptedAtMs = 0, nowMs = 14 * min))
        assertNull("red light", track().stay()!!.waitStart(acceptedAtMs = 0, nowMs = 5 * min + 30_000))
    }

    @Test
    fun lookingAtThePickupScreenAgainLaterChangesNothing() {
        val route = track()
        val tracker = OfferStateTracker().apply { currentStay = route::stay }
        val dd = GigPlatform.DOORDASH
        tracker.markOfferAcceptedManually(dd, 1 * min, offer(dd, "Chili's", 9.0))
        assertNotNull(tracker.recordPickup(dd, "Chili's", 14 * min))
        route.add(38.05, -120.0, 20 * min)
        assertNull(tracker.recordPickup(dd, "Chili's", 25 * min))
    }
}
