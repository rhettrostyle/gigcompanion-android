package app.thegigcompanion.android.data

import app.thegigcompanion.capture.ActiveTrip
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.TripStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedGateCodesTest {
    private val lat = 31.3
    private val lng = -92.4
    private val trip = ActiveTrip(
        platform = GigPlatform.DOORDASH, stage = TripStage.DROPOFF, notes = "Leave it at the door",
        addressKey = "100 sample st apt 310", tripId = 1L,
    )

    private fun pin(address: String, note: String?, north: Double = 0.001) = DoorstepPinRecord(
        id = address, addressKey = address, label = null, notes = null, lat = lat + north, lng = lng,
        platform = null, updatedAt = "", privateNote = note, privateOnly = true,
    )

    private fun near(vararg pins: DoorstepPinRecord, trip: ActiveTrip? = this.trip) =
        SavedGateCodes.near(trip, pins.toList(), lat, lng)

    @Test
    fun findsGateCodesInNotes() {
        assertEquals("4421", SavedGateCodes.codeIn("Gate code 4421 · Side stairs"))
        assertEquals("#4421", SavedGateCodes.codeIn("gate is #4421"))
        assertEquals("4421", SavedGateCodes.codeIn("Gate 4421"))
        assertEquals("4421", SavedGateCodes.codeIn("Gate # 4421"))
        assertEquals("0815", SavedGateCodes.codeIn("Call box: 0815"))
        assertEquals("4421#", SavedGateCodes.codeIn("access code 4421#"))
        for (note in listOf(
            null, "Door code 4421", "Buzzer 104", "Leave by the gate", "Gate 1420 Jackson St", "Gate 555-0100",
            "House past the gate on the left, number 1420",
        )) {
            assertNull(note, SavedGateCodes.codeIn(note))
        }
    }

    @Test
    fun showsNearbyCodes_sameBuildingFirst_withoutTheUnit() {
        val codes = near(
            pin("9 oak ln", "Gate code 1111", north = 0.0005),
            pin("100 sample street apt 204", "Gate code 2222", north = 0.002),
            pin("12 oak ln", "Gate code 1111", north = 0.001),
            pin("5 far rd", "Gate code 3333", north = 0.01),
            pin("7 oak ln", "Side stairs"),
        )
        assertEquals(listOf(NearbyGateCode("2222", "100 sample street"), NearbyGateCode("1111", "9 oak ln")), codes)
        assertEquals("saved spot", near(pin("pinned spot 31.3000 -92.4000", "Gate 4421")).single().place)
    }

    @Test
    fun quietWhenNotNeeded() {
        val saved = pin("9 oak ln", "Gate code 1111")
        assertEquals(1, near(saved).size)
        assertTrue(near(saved, trip = null).isEmpty())
        assertTrue(near(saved, trip = trip.copy(stage = TripStage.PICKUP)).isEmpty())
        assertTrue(near(saved, trip = trip.copy(gateCode = "9999")).isEmpty())
        assertTrue(near(saved, trip = trip.copy(notes = "Gate 9999")).isEmpty())
        // The pin alert for this address already shows its code
        assertTrue(near(saved, pin("100 sample st apt 310", "Gate code 2222")).isEmpty())
        assertTrue(near(saved.copy(isSample = true)).isEmpty())
        assertTrue(SavedGateCodes.near(trip, listOf(saved), null, null).isEmpty())
    }

    @Test
    fun oneCardPerDelivery_andNeverWhileDrivingPast() {
        val tracker = GateCheckTracker()
        assertFalse(tracker.shouldShow("a", speedMph = 35.0))
        assertFalse(tracker.shouldShow("a", speedMph = null))
        assertTrue(tracker.shouldShow("a", speedMph = 5.0))
        tracker.markShown("a")
        assertFalse(tracker.shouldShow("a", speedMph = 0.0))
        assertTrue(tracker.shouldShow("b", speedMph = 0.0))
    }
}
