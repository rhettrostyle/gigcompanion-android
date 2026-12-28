package app.thegigcompanion.capture.overlay

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.NearbyGateCode
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.capture.ActiveTrip
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.TripStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapsCardContentTest {
    private val snapshot = ShiftSnapshot(
        isActive = true, shiftId = "sh_1", platform = "DoorDash", startedAtMs = 0L, totalMiles = 2.1,
        earningsUsd = 68.5, netPerHourUsd = 27.4, acceptedOrders = 6, lastLat = null, lastLng = null,
        lastGeohash = null, lastFixAtMs = 0L, fixCount = 0, ttsEnabled = true, advancedDebugMode = false,
        vehiclePreset = SimpleVehiclePreset.GAS_CAR, activeOffer = null,
    )
    private val trip = ActiveTrip(
        platform = GigPlatform.DOORDASH, stage = TripStage.DROPOFF, storeName = "Sample Cuisine",
        address = "100 Sample Canyon Drive", notes = "Leave at door", gateCode = "4421",
        dueBy = "Deliver by 1:50 PM", payUsd = 7.75, addressKey = "100 sample canyon drive", tripId = 3L,
    )
    private val pin = DoorstepPinRecord(
        id = "p1", addressKey = "100 sample canyon drive", label = null, notes = null, lat = 31.3, lng = -92.4,
        platform = null, updatedAt = "", privateNote = "Side stairs",
    )

    private fun card(trip: ActiveTrip?, pin: DoorstepPinRecord? = null) =
        MapsCardContent.build(snapshot, trip, pin, GigPlatform.UBER_EATS, nowMs = 1L)

    @Test
    fun duringAnOrder_showsEverythingAboutTheStop() {
        val card = card(trip, pin)
        assertEquals("100 Sample Canyon Drive", card.title)
        assertEquals("Deliver by 1:50 PM · $7.75 order", card.summary)
        assertEquals("Gate code 4421 · Leave at door", card.notes)
        assertEquals("Your pin: Side stairs", card.pinNote)
        assertEquals("Dash $68.50 · $27/hr", card.dash)
        assertEquals("4421", card.gateCode)
        assertEquals("Gate code 4421 · Leave at door · Your pin: Side stairs", card.spokenNotes)
        assertEquals(GigPlatform.DOORDASH, card.backTo)
    }

    @Test
    fun noGateCodeOnTheOrder_showsSavedCodesNearby() {
        val card = MapsCardContent.build(
            snapshot, trip.copy(gateCode = null), null, null, nowMs = 1L,
            nearbyGateCodes = listOf(NearbyGateCode("4421", "9 oak ln")),
        )
        assertEquals("Saved gate codes nearby: 4421 · 9 oak ln", card.gateCheck)
        assertNull(card(trip).gateCheck)
    }

    @Test
    fun missingDetails_areLeftOut() {
        val card = card(trip.copy(address = null, notes = null, gateCode = null, dueBy = null, payUsd = null))
        assertEquals("Address shown in DoorDash", card.title)
        assertEquals("Drop-off · from Sample Cuisine", card.summary)
        assertNull(card.notes)
        assertNull(card.spokenNotes)
        assertEquals("$13.75 for 2 orders", MapsCardCopy.orderPay(13.75, 2))
    }

    @Test
    fun betweenOrders_showsTheDash() {
        val card = card(null)
        assertEquals("This dash", card.title)
        assertEquals("$68.50 · $27/hr", card.summary)
        assertEquals(GigPlatform.UBER_EATS, card.backTo)
    }

    @Test
    fun hiddenCardComesBackAtTheNextStop_notWhenDetailsUpdate() {
        val key = card(trip).stopKey
        assertEquals(key, card(trip.copy(notes = "Ring the bell", dueBy = null)).stopKey)
        assertNotEquals(key, card(trip.copy(addressKey = "9 other st")).stopKey)
        assertNotEquals(key, card(null).stopKey)
    }

    @Test
    fun showsOnlyOverGoogleMaps() {
        assertEquals(MapsCardVisibility.SHOW, MapsCardPolicy.visibilityFor(MultiAppLauncher.GOOGLE_MAPS_PACKAGE))
        assertEquals(MapsCardVisibility.HIDE, MapsCardPolicy.visibilityFor("com.doordash.driverapp"))
        assertEquals(MapsCardVisibility.KEEP, MapsCardPolicy.visibilityFor(null))
    }

    @Test
    fun neverReachesTheFloatingButton_andStaysOnScreen() {
        val density = 2f
        val button = (FloatingBubblePositionPolicy.BUBBLE_SIZE_DP * density).toInt()
        for (widthDp in listOf(320, 360, 412, 900)) {
            val screen = (widthDp * density).toInt()
            val right = MapsCardPolicy.edgePx(density) + MapsCardPolicy.widthPx(screen, density)
            assertTrue(right <= screen - button)
        }
        assertEquals(240, MapsCardPolicy.bottomPx(null, 300, 1800, density))
        assertEquals(1428, MapsCardPolicy.bottomPx(9_999, 300, 1800, density))
        assertEquals(16, MapsCardPolicy.bottomPx(-50, 300, 1800, density))
    }
}
