package app.thegigcompanion.android.auto

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.capture.ActiveTrip
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.TripStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class CarScreenContentTest {
    private val start = 1_700_000_000_000L

    private fun snapshot(active: Boolean = true, earnings: Double = 0.0, net: Double = 0.0, orders: Int = 0) =
        ShiftSnapshot(
            isActive = active, shiftId = "sh_1", platform = "DoorDash", startedAtMs = start,
            totalMiles = 14.2, earningsUsd = earnings, netPerHourUsd = net, acceptedOrders = orders,
            lastLat = null, lastLng = null, lastGeohash = null, lastFixAtMs = 0L, fixCount = 0,
            ttsEnabled = true, advancedDebugMode = false, vehiclePreset = SimpleVehiclePreset.GAS_CAR,
            activeOffer = null, declinedOrders = 3,
        )

    private fun trip(stage: TripStage = TripStage.DROPOFF) = ActiveTrip(
        platform = GigPlatform.DOORDASH, stage = stage, storeName = "Sample Cuisine",
        address = "100 Sample Canyon Drive", customerName = "Sam T", notes = "Leave at door", gateCode = "4421",
    )

    private fun pin(address: String, sample: Boolean = false) = DoorstepPinRecord(
        id = "p1", addressKey = address, label = null, notes = null, lat = 31.3, lng = -92.4,
        platform = null, updatedAt = "", isSample = sample, privateNote = "Side stairs",
    )

    @Test
    fun dashReview_showsPayTimeMilesAndOffers() {
        val rows = DashReviewContent.rows(snapshot(earnings = 68.5, net = 27.4, orders = 6), start + 160 * 60_000L)
        assertEquals(listOf("$68.50 earned · $27/hr"), rows[0].lines)
        assertEquals(listOf("2h 40m · 14.2 mi"), rows[1].lines)
        assertEquals(listOf("6 taken · 3 passed"), rows[2].lines)
    }

    @Test
    fun dashReview_titlesNeverChange_soLiveUpdatesDoNotUseUpAndroidAutoSteps() {
        val before = DashReviewContent.rows(snapshot(active = false), start)
        val after = DashReviewContent.rows(snapshot(earnings = 90.0, orders = 9), start + 60_000L)
        assertEquals(before.map { it.title }, after.map { it.title })
        assertEquals(listOf(CarCopy.NO_SHIFT), before[0].lines)
    }

    @Test
    fun trip_showsDestinationCustomerAndNotes_withTheSameTitlesAtPickupAndDropOff() {
        val dropOff = TripContent.rows(trip(), null, showCustomer = true)
        assertEquals(listOf("100 Sample Canyon Drive", "Drop-off · from Sample Cuisine"), dropOff[0].lines)
        assertEquals(listOf("Sam T"), dropOff[1].lines)
        assertEquals(listOf("Gate code 4421 · Leave at door"), dropOff[2].lines)

        val pickup = TripContent.rows(trip(TripStage.PICKUP), null, showCustomer = true)
        assertEquals(listOf("Sample Cuisine", "Pickup · 100 Sample Canyon Drive"), pickup[0].lines)
        assertEquals(dropOff.map { it.title }, pickup.map { it.title })
    }

    @Test
    fun trip_customerRowIsHiddenUntilTheDriverTurnsItOn() {
        assertFalse(ShiftStateStore.DEFAULT_CAR_CUSTOMER_DETAILS_ENABLED)
        val rows = TripContent.rows(trip().copy(customerName = null, address = null), null, showCustomer = false)
        assertEquals(listOf(CarCopy.GOING_TO, CarCopy.NOTES), rows.map { it.title })
        assertEquals("Address shown in DoorDash", rows[0].lines[0])
    }

    @Test
    fun trip_usesSavedPinOnlyForTheSameDropOffAddress() {
        val match = pin("100 sample canyon drive")
        assertEquals(match, TripContent.matchingPin(trip(), listOf(pin("9 Other St"), match)))
        assertNull(TripContent.matchingPin(trip(), listOf(pin("100 Sample Canyon Drive", sample = true))))
        assertNull(TripContent.matchingPin(trip(TripStage.PICKUP), listOf(match)))
        assertNull(TripContent.matchingPin(null, listOf(match)))
        // Older pins with no address can't be checked, so they stay quiet
        assertNull(TripContent.matchingPin(trip(), listOf(pin("pinned spot 31 3000 -92 4000"))))
        assertEquals("Gate code 4421 · Leave at door · Your pin: Side stairs", TripContent.notesText(trip(), match))
    }

    @Test
    fun savedPin_isOnlyForItsOwnUnit() {
        val at204 = trip().copy(addressKey = "100 sample canyon dr apt 204")
        val building = pin("100 Sample Canyon Drive")
        val unit = pin("100 Sample Canyon Drive #204")
        assertEquals(unit, TripContent.matchingPin(at204, listOf(building, unit)))
        assertEquals(building, TripContent.matchingPin(at204, listOf(building, pin("100 sample canyon drive unit 310"))))
        assertNull(TripContent.matchingPin(trip(), listOf(unit)))
    }
}
