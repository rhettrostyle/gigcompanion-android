package app.thegigcompanion.android.auto

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarTtsAndAlertsTest {

    @Test
    fun formatOfferVerdict_formatsNaturalSTierReadout() {
        val offer = ActiveOfferSnapshot(
            title = "Outback Steakhouse",
            platform = "DoorDash",
            payoutUsd = 26.50,
            miles = 4.6,
            netPerHourUsd = 86.2,
            gradeLetter = "S",
            notes = null,
            lat = 31.311,
            lng = -92.445,
        )
        assertEquals(
            "S-Tier offer, $86 per hour net, 4.6 miles.",
            CarTtsFormatter.formatOfferVerdict(offer),
        )
    }

    @Test
    fun formatOfferVerdict_handlesSingularMileAndLowValueTier() {
        val offer = ActiveOfferSnapshot(
            title = "Fast Food",
            platform = "Uber Eats",
            payoutUsd = 4.25,
            miles = 1.0,
            netPerHourUsd = 9.4,
            gradeLetter = "F",
            notes = null,
            lat = null,
            lng = null,
        )
        assertEquals(
            "Low value offer, $9 per hour net, 1 mile.",
            CarTtsFormatter.formatOfferVerdict(offer),
        )
    }

    @Test
    fun formatDoorstepArrivalNote_expandsAbbreviationsAndStripsSampleTag() {
        val pin = DoorstepPinRecord(
            id = "pin_1",
            addressKey = "1420 jackson st apt 204",
            label = "Bldg C rear gate",
            notes = "Gate #4821 [Sample]",
            lat = 31.311294,
            lng = -92.445137,
            platform = "DoorDash",
            updatedAt = "",
            isSample = true,
        )
        assertEquals(
            "Arriving at Building C rear gate. Gate code 4821.",
            CarTtsFormatter.formatDoorstepArrivalNote(pin),
        )
    }

    @Test
    fun cleanSpokenText_enforcesMaxLengthAndRemovesNewlines() {
        val longNote =
            "Bldg C rear entrance\nGate #4821 · " +
                "Turn left past the leasing office and park near the covered carport next to staircase three before walking up to apartment four hundred twelve on the third floor near the east breezeway"
        val cleaned = CarTtsFormatter.cleanSpokenText(longNote, CarTtsFormatter.MAX_SPOKEN_CHARS)
        assertFalse(cleaned.contains("\n"))
        assertTrue(cleaned.length <= CarTtsFormatter.MAX_SPOKEN_CHARS)
        assertTrue(cleaned.endsWith("."))
    }

    @Test
    fun shouldSpeak_respectsUserMuteToggleUnlessForced() {
        assertTrue(CarTtsFormatter.shouldSpeak(ttsEnabled = true, ignoreUserToggle = false))
        assertFalse(CarTtsFormatter.shouldSpeak(ttsEnabled = false, ignoreUserToggle = false))
        assertTrue(CarTtsFormatter.shouldSpeak(ttsEnabled = false, ignoreUserToggle = true))
    }
}
