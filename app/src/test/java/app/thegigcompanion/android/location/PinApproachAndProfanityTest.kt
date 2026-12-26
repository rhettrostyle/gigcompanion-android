package app.thegigcompanion.android.location

import app.thegigcompanion.android.auto.CarTtsFormatter
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.capture.overlay.FloatingPinApproachOverlayManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PinApproachAndProfanityTest {

    @Test
    fun profanityFilter_allowsNormalDeliveryNotesAndTrickyStreetNames() {
        val allowedSamples = listOf(
            "Gate #4421 · Leave on side porch behind Bldg C",
            "3rd floor no elevator · Park near north stairs",
            "Ring buzzer 104 · Watch for loose dog",
            "1420 Hancock Ave Apt 2B",
            "810 Dickson St near Peacock Ln",
            "900 Dickinson Blvd · Babcock Dr entrance",
            "200 Cummings Ave · Sussex Dr & Essex Ave",
            "Tallahassee Bypass near Canal St & Shell station",
            "Scunthorpe Bldg · Pass code #5107 · Mitchell Ct",
            "Shiitake Market loading dock on Hoover Dam Rd",
            "Glass door by basement stairs on Cockburn St",
        )
        for (sample in allowedSamples) {
            assertFalse("Expected allowed note: $sample", PinContentFilter.containsProfanityOrAbuse(sample))
            assertTrue(PinContentFilter.validate(sample).allowed)
            assertEquals(sample, PinContentFilter.sanitizeForDisplayOrNull(sample))
        }
    }

    @Test
    fun profanityFilter_blocksProfanitySlursThreatsAndLeetspeakBypasses() {
        val blockedSamples = listOf(
            "This fucking gate never works",
            "What a piece of shit complex",
            "Stupid bitch did not tip",
            "Total asshole customer",
            "Damn crappy parking lot",
            "Go die or kill yourself",
            "F@ck this building",
            "sh1t entrance and b!tch stairs",
            "a\$\$hole security guard",
            "f*ck this dropoff",
            "f u c k this complex",
            "shiiiit gate code",
            "n1gg3r slur test",
            "f@gg0t slur test",
            "retard directions",
        )
        for (sample in blockedSamples) {
            assertTrue("Expected blocked note", PinContentFilter.containsProfanityOrAbuse(sample))
            val res = PinContentFilter.validate(sample)
            assertFalse(res.allowed)
            assertEquals(PinContentFilter.REJECTION_MESSAGE, res.errorMessage)
            assertNull(PinContentFilter.sanitizeForDisplayOrNull(sample))
        }
    }

    @Test
    fun pinApproachEvaluator_triggersWithinRadiusRespectsCooldownExitAndSpeedGuard() {
        val pin = DoorstepPinRecord(
            id = "pin_apt_1",
            addressKey = "1420 hancock ave apt 204",
            label = "Bldg C Rear Gate",
            notes = "Gate #4421 · Park by north stairs",
            lat = 31.311294,
            lng = -92.445137,
            platform = "DoorDash",
            updatedAt = "2026-12-25T00:00:00Z",
            isSample = false,
        )
        val evaluator = PinApproachEvaluator()

        // 1. Far away (~0.5 mi) -> no alert
        assertNull(
            evaluator.evaluate(
                lat = 31.3185,
                lng = -92.445137,
                savedPins = listOf(pin),
                nowMs = 1_000L,
                speedMph = 20.0,
            ),
        )

        // 2. Within radius (~300 ft) at highway speed (60 mph) -> suppressed pass-by
        assertNull(
            evaluator.evaluate(
                lat = 31.3119,
                lng = -92.445137,
                savedPins = listOf(pin),
                nowMs = 5_000L,
                speedMph = 60.0,
            ),
        )

        // 3. Within radius (~220 ft) at neighborhood speed (18 mph) -> fires alert with TTS text
        val firstAlert = evaluator.evaluate(
            lat = 31.3119,
            lng = -92.445137,
            savedPins = listOf(pin),
            nowMs = 10_000L,
            speedMph = 18.0,
        )
        assertNotNull(firstAlert)
        assertEquals("Bldg C Rear Gate", firstAlert!!.safeTitle)
        assertEquals("Gate #4421 · Park by north stairs", firstAlert.safeNote)
        assertFalse(firstAlert.noteWasSuppressed)
        assertNotNull(firstAlert.spokenText)
        assertTrue(firstAlert.spokenText!!.contains("Gate code 4421"))

        // 4. Staying inside radius -> never repeats on same approach
        assertNull(
            evaluator.evaluate(
                lat = 31.3114,
                lng = -92.445137,
                savedPins = listOf(pin),
                nowMs = 30_000L,
                speedMph = 5.0,
            ),
        )

        // 5. Leaving exit hysteresis (> 250 m) and returning BEFORE 10-min cooldown -> still suppressed
        assertNull(
            evaluator.evaluate(
                lat = 31.3160,
                lng = -92.445137,
                savedPins = listOf(pin),
                nowMs = 120_000L,
                speedMph = 25.0,
            ),
        )
        assertNull(
            evaluator.evaluate(
                lat = 31.3116,
                lng = -92.445137,
                savedPins = listOf(pin),
                nowMs = 180_000L,
                speedMph = 15.0,
            ),
        )

        // 6. Leaving exit hysteresis and returning AFTER 10-min cooldown -> fires cleanly again
        assertNull(
            evaluator.evaluate(
                lat = 31.3160,
                lng = -92.445137,
                savedPins = listOf(pin),
                nowMs = 700_000L,
                speedMph = 25.0,
            ),
        )
        val secondVisit = evaluator.evaluate(
            lat = 31.3116,
            lng = -92.445137,
            savedPins = listOf(pin),
            nowMs = 720_000L,
            speedMph = 15.0,
        )
        assertNotNull(secondVisit)
    }

    @Test
    fun pinApproachAndTts_suppressLegacyFilteredNoteAndNeverPassToTts() {
        val dirtyPin = DoorstepPinRecord(
            id = "pin_legacy_dirty",
            addressKey = "100 oak st",
            label = "South Gate",
            notes = "Legacy f@cking gate note",
            lat = 31.311294,
            lng = -92.445137,
            platform = "DoorDash",
            updatedAt = "",
            isSample = false,
        )
        val evaluator = PinApproachEvaluator()
        val alert = evaluator.evaluate(
            lat = 31.3114,
            lng = -92.445137,
            savedPins = listOf(dirtyPin),
            nowMs = 10_000L,
            speedMph = 12.0,
        )
        assertNotNull(alert)
        assertTrue(alert!!.noteWasSuppressed)
        assertNull("Filtered legacy note must be hidden from overlay card", alert.safeNote)
        assertNull("Filtered legacy note must never be passed to TTS", alert.spokenText)
        assertEquals("", CarTtsFormatter.formatDoorstepArrivalNote(dirtyPin))
    }

    @Test
    fun floatingPinApproachOverlay_positionsAboveMapControlsAndWiresControls() {
        // On a 2400px @ 3.0 density screen, 84dp = 252px (~10.5% from top, well above 35%-48% compass/layers)
        val topOffset = FloatingPinApproachOverlayManager.resolveTopOffsetPx(2400, 3.0f)
        assertEquals((84f * 3.0f).toInt(), topOffset)
        assertTrue(topOffset < (2400 * 0.25f).toInt())

        val cwd = File(System.getProperty("user.dir") ?: ".")
        val moduleDir = if (File(cwd, "src/main/AndroidManifest.xml").exists()) cwd else File(cwd, "app")
        val locationSvcSrc = File(moduleDir, "src/main/java/app/thegigcompanion/android/location/ShiftLocationService.kt").readText()
        val settingsSrc = File(moduleDir, "src/main/java/app/thegigcompanion/android/CompanionSettingsActivity.kt").readText()
        val quickMenuSrc = File(moduleDir, "src/main/java/app/thegigcompanion/capture/overlay/FloatingQuickMenuManager.kt").readText()
        val quickDialogSrc = File(moduleDir, "src/main/java/app/thegigcompanion/capture/overlay/QuickActionDialogActivity.kt").readText()

        assertTrue(locationSvcSrc.contains("FloatingPinApproachOverlayManager.show("))
        assertTrue(locationSvcSrc.contains("ShiftStateStore.isPinApproachTtsEnabled("))
        assertTrue(settingsSrc.contains("switchPinApproachTts"))
        assertTrue(quickMenuSrc.contains("PinContentFilter.validate("))
        assertTrue(quickMenuSrc.contains("PinContentFilter.validateSharedTip("))
        assertTrue(quickDialogSrc.contains("PinContentFilter.validate("))
        assertTrue(quickDialogSrc.contains("PinContentFilter.validateSharedTip("))
    }

    @Test
    fun sharedTipFilter_blocksGateCodesPiiAndKeywordsWhileAllowingStreetsAndBuildings() {
        val blockedSamples = listOf(
            "#1234",
            "code 4567",
            "gate: 8821",
            "pin #9012",
            "keypad-4321",
            "318-555-0192",
            "test@example.com",
            "lockbox by porch",
            "use fob at side door",
            "alarm code needed",
            "wifi password inside",
            "wi-fi on porch",
            "passcode required",
            "ring buzzer at lobby",
            "dial 104 to enter",
        )
        for (sample in blockedSamples) {
            assertTrue("Expected shared field to block sensitive text", PinContentFilter.containsSharedTipSensitiveInfo(sample))
            val res = PinContentFilter.validateSharedTip(sample)
            assertFalse(res.allowed)
            assertEquals(PinContentFilter.SHARED_TIP_SENSITIVE_MESSAGE, res.errorMessage)
            assertNull(PinContentFilter.sanitizeSharedTipForDisplayOrNull(sample))
        }

        val allowedSamples = listOf(
            "1234 Main St",
            "1234 Oak St",
            "Bldg 4",
            "Bldg 204",
            "Apt 3B",
            "Apt 205",
            "park by visitor spots",
            "Rear gate entrance behind Bldg C",
        )
        for (sample in allowedSamples) {
            assertFalse("Expected non-sensitive address/tip allowed: $sample", PinContentFilter.containsSharedTipSensitiveInfo(sample))
            assertTrue(PinContentFilter.validateSharedTip(sample).allowed)
        }
    }

    @Test
    fun pinApproachAndSharing_showsBothToOwnerAndStripsPrivateForOthers() {
        val splitPin = DoorstepPinRecord(
            id = "pin_split_1",
            addressKey = "1234 main st",
            label = "Bldg 4 Rear",
            notes = "Park by visitor spots",
            lat = 31.311294,
            lng = -92.445137,
            platform = "DoorDash",
            updatedAt = "2026-12-26T00:00:00Z",
            isSample = false,
            sharedTip = "Park by visitor spots",
            privateNote = "Gate #4821",
            sharedTipHidden = false,
        )

        // Owner's own approach alert includes BOTH private gate code and shared delivery tip
        val evaluator = PinApproachEvaluator()
        val alert = evaluator.evaluate(
            lat = 31.3114,
            lng = -92.445137,
            savedPins = listOf(splitPin),
            nowMs = 10_000L,
            speedMph = 15.0,
        )
        assertNotNull(alert)
        assertEquals("Gate #4821", alert!!.safePrivateNote)
        assertEquals("Park by visitor spots", alert.safeSharedTip)
        assertTrue(alert.spokenText!!.contains("Gate code 4821"))
        assertTrue(alert.spokenText!!.contains("Park by visitor spots"))

        // Other drivers ONLY receive sharedTip, NEVER privateNote
        val otherView = splitPin.forOtherDriver()
        assertEquals("Park by visitor spots", otherView.sharedTip)
        assertNull(otherView.privateNote)

        // Flagged/hidden shared tip is suppressed for other drivers
        val hiddenView = splitPin.copy(sharedTipHidden = true).forOtherDriver()
        assertNull(hiddenView.sharedTip)
        assertNull(hiddenView.notes)
        assertNull(hiddenView.privateNote)

        // Legacy migration scrubber moves gate code to private and preserves clean logistics
        val scrubbed = PinContentFilter.scrubSharedTipForMigration("Gate #4821 · Park by visitor spots")
        assertTrue(scrubbed.hadSensitiveInfo)
        assertEquals("Park by visitor spots", scrubbed.cleanedSharedTip)
        assertEquals("Gate #4821", scrubbed.extractedPrivateNote)
    }
}
