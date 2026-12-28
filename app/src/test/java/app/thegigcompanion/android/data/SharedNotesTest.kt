package app.thegigcompanion.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedNotesTest {
    private fun pin(
        address: String = "100 sample st apt 204",
        tip: String? = null,
        tags: List<NoteTag> = emptyList(),
        privateNote: String? = null,
        privateOnly: Boolean = false,
    ) = DoorstepPinRecord(
        "pin1", address, "Rear door", tip, 31.31131, -92.44512, "DoorDash", "1",
        sharedTip = tip, privateNote = privateNote, privateOnly = privateOnly, tags = tags,
    )

    @Test
    fun sendsOnlyWhatTheDriverChoseToShare() {
        val body = SharedNotes.saveBody("a".repeat(32), pin(tip = "Park by the blue shed", tags = listOf(NoteTag.DOG), privateNote = "Gate code 4412"))!!
        assertEquals(setOf("id", "address", "lat", "lng", "tags", "text"), body.keys().asSequence().toSet())
        listOf("sample", "4412", "Rear door", "pin1").forEach { assertFalse(it, body.toString().contains(it)) }
        assertEquals("[\"dog\"]", body.getJSONArray("tags").toString())
    }

    @Test
    fun privateAndEmptyPinsAreNeverShared() {
        assertNull(SharedNotes.saveBody("a", pin(privateNote = "Gate code 4412")))
        assertNull(SharedNotes.saveBody("a", pin(tip = "Park in back", privateOnly = true)))
        assertNull("no street address", SharedNotes.saveBody("a", pin(address = "pinned spot 31 3113 -92 4451", tags = listOf(NoteTag.DOG))))
    }

    @Test
    fun codesAndPersonalDetailsCannotBeShared() {
        listOf(
            "Gate 4412", "4 4 1 2 then star", "Call 318-555-0100", "Ask for Pat", "Lady in 3 is rude", "Not home until 5",
            "Spare key by the pot", "lockbox on rail", "x".repeat(141),
        ).forEach { assertNotNull(it, SharedNotes.problemWith(it)) }
        listOf(
            "", "Dog is loose in the yard", "Building 204 is behind the pool", "Driveway is 300 ft past the mailbox",
            "Third trailer on the left, no lights", "Take the 2nd entrance",
        ).forEach { assertNull(it, SharedNotes.problemWith(it)) }
    }

    @Test
    fun cleansASavedNoteForSharing() {
        val note = "Gate code 4412 · Dog is loose in the yard, park by the blue shed. Call me at 318-555-0100. Thanks, Pat"
        val cleaned = SharedNotes.clean(note, fromCustomer = true)
        assertEquals("Dog is loose in the yard. park by the blue shed", cleaned.text)
        assertEquals(listOf(NoteTag.DOG, NoteTag.GATED), cleaned.tags)
        assertNull(SharedNotes.problemWith(cleaned.text))
        listOf("Pat", "Leave with Pat at desk", "Pat's house is on the left", "My baby is asleep", "I use a cane", "#4412").forEach {
            assertEquals(it, "", SharedNotes.clean(it, fromCustomer = true).text)
        }
        assertTrue(SharedNotes.clean("No dogs here", fromCustomer = true).tags.isEmpty())
    }

    @Test
    fun movesACodeOutOfWhatTheDriverTyped() {
        val cleaned = SharedNotes.clean("Stairs are icy, gate 4412. Behind the Shell station", fromCustomer = false)
        assertEquals("Stairs are icy. Behind the Shell station", cleaned.text)
        assertEquals("gate 4412", cleaned.removed)
    }

    /** The server makes the same codes. See `scripts/test-shared-notes.mjs` in the web repo. */
    @Test
    fun oneAddressHasOneCode() {
        assertEquals(SharedNotes.addressCode("100 sample street apt 204"), SharedNotes.addressCode("100 sample st apt 204"))
        assertNotEquals(SharedNotes.addressCode("100 sample st apt 204"), SharedNotes.addressCode("100 sample st apt 205"))
        assertNull(SharedNotes.addressCode("bldg c rear gate"))
        assertNull(SharedNotes.addressCode(null))
        // A note for the whole building shows at every unit, and a unit's note only there
        val codes = SharedNotes.lookupCodes("100 sample st apt 204")
        assertTrue(SharedNotes.addressCode("100 sample st")!! in codes)
        assertTrue(SharedNotes.addressCode("100 sample st apt 204")!! in codes)
        assertEquals(1, SharedNotes.lookupCodes("100 sample st").size)
    }

    @Test
    fun readsAndWordsNotes() {
        val notes = SharedNotes.parse(
            """{"ok":true,"notes":[
                {"ref":"r1","lat":31.3,"lng":-92.4,"tags":["dog","new_tag","hard_to_find"],"text":"Third trailer on the left"},
                {"ref":"r2","lat":31.3,"lng":-92.4,"tags":[],"text":"Gate 4412"}]}""",
        )
        assertEquals("a code that got through is dropped here too", 1, notes.size)
        assertEquals("Other drivers: Dog warning, Hard to find. Third trailer on the left", SharedNoteCopy.summary(notes))
        assertTrue(SharedNotes.parse("""{"ok":false}""").isEmpty())
    }

    @Test
    fun theSameAddressInAnotherTownStaysQuiet() {
        val note = SharedNote("r", 31.30, -92.40, listOf(NoteTag.DOG), null)
        assertEquals(1, SharedNotes.near(listOf(note), 31.301, -92.40, SharedNotes.ALERT_WITHIN_MILES).size)
        assertTrue(SharedNotes.near(listOf(note), 31.40, -92.40, SharedNotes.SHOW_WITHIN_MILES).isEmpty())
    }

    @Test
    fun pinsRememberTheirWarnings() {
        val saved = """[{"id":"p","address_key":"100 sample st","lat":31.3,"lng":-92.4,"tags":["stairs"],"share_id":"s1"}]"""
        val read = DoorstepPinStore.parsePinsJson(saved).single()
        assertEquals(listOf(NoteTag.STAIRS), read.tags)
        assertEquals("s1", read.shareId)
        assertNull(read.forOtherDriver().shareId)
    }
}
