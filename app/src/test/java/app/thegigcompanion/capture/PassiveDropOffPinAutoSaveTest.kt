package app.thegigcompanion.capture

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.AutoSavedPinNotifier
import app.thegigcompanion.android.location.PinApproachEvaluator
import app.thegigcompanion.android.location.ShiftStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PassiveDropOffPinAutoSaveTest {

    private val baseLat = 31.311294
    private val baseLng = -92.445137

    @Test
    fun defaultSettingIsOffAndToggleOffSkipsSaving() {
        assertFalse(
            "Auto-save private pin on drop-off must default to OFF",
            ShiftStateStore.DEFAULT_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF,
        )

        val decision = PassiveDropOffPinEvaluator.evaluate(
            PassiveDropOffPinInput(
                isAutoSaveEnabled = false,
                isShiftActive = true,
                fix = DeviceGpsFix(
                    lat = baseLat,
                    lng = baseLng,
                    accuracyMeters = 8.0,
                    capturedAtMs = 10_000L,
                ),
                existingPins = emptyList(),
                platform = "DoorDash",
                merchantName = "Chipotle",
            ),
        )

        assertTrue(decision is PassiveDropOffPinDecision.Skip)
        assertEquals(
            PassiveDropOffPinEvaluator.REASON_TOGGLE_OFF,
            (decision as PassiveDropOffPinDecision.Skip).reason,
        )
    }

    @Test
    fun inactiveShiftSkipsSavingEvenWhenToggleIsOn() {
        val decision = PassiveDropOffPinEvaluator.evaluate(
            PassiveDropOffPinInput(
                isAutoSaveEnabled = true,
                isShiftActive = false,
                fix = DeviceGpsFix(
                    lat = baseLat,
                    lng = baseLng,
                    accuracyMeters = 8.0,
                    capturedAtMs = 10_000L,
                ),
                existingPins = emptyList(),
                platform = "DoorDash",
            ),
        )

        assertTrue(decision is PassiveDropOffPinDecision.Skip)
        assertEquals(
            PassiveDropOffPinEvaluator.REASON_SHIFT_INACTIVE,
            (decision as PassiveDropOffPinDecision.Skip).reason,
        )
    }

    @Test
    fun gpsAccuracyGreaterThan30MetersIsSkipped() {
        val inaccurateFixes = listOf(30.1, 45.0, 120.0, Double.NaN, -1.0)
        for (acc in inaccurateFixes) {
            val decision = PassiveDropOffPinEvaluator.evaluate(
                PassiveDropOffPinInput(
                    isAutoSaveEnabled = true,
                    isShiftActive = true,
                    fix = DeviceGpsFix(
                        lat = baseLat,
                        lng = baseLng,
                        accuracyMeters = acc,
                        capturedAtMs = 10_000L,
                    ),
                    existingPins = emptyList(),
                    platform = "Uber Eats",
                ),
            )
            assertTrue("Expected skip for accuracy=$acc", decision is PassiveDropOffPinDecision.Skip)
            assertEquals(
                PassiveDropOffPinEvaluator.REASON_ACCURACY_EXCEEDS_30M,
                (decision as PassiveDropOffPinDecision.Skip).reason,
            )
        }

        // Exact 30.0m boundary is accepted
        val boundaryDecision = PassiveDropOffPinEvaluator.evaluate(
            PassiveDropOffPinInput(
                isAutoSaveEnabled = true,
                isShiftActive = true,
                fix = DeviceGpsFix(
                    lat = baseLat,
                    lng = baseLng,
                    accuracyMeters = 30.0,
                    capturedAtMs = 10_000L,
                ),
                existingPins = emptyList(),
                platform = "Uber Eats",
            ),
        )
        assertTrue(boundaryDecision is PassiveDropOffPinDecision.SavePrivatePin)
    }

    @Test
    fun existingPrivateOrSharedPinWithin40MetersIsDeduplicatedAndSkipped() {
        // ~22m north of baseLat (0.0002 deg lat ~ 22.2 m)
        val nearbyPrivatePin = DoorstepPinRecord(
            id = "pin_existing_private",
            addressKey = "pinned spot 31 3115 -92 4451",
            label = "Drop-off · Chick-fil-A",
            notes = null,
            lat = baseLat + 0.0002,
            lng = baseLng,
            platform = "DoorDash",
            updatedAt = "1000",
            isSample = false,
            sharedTip = null,
            privateNote = "Gate #4421",
            privateOnly = true,
        )
        val privateSkip = PassiveDropOffPinEvaluator.evaluate(
            PassiveDropOffPinInput(
                isAutoSaveEnabled = true,
                isShiftActive = true,
                fix = DeviceGpsFix(baseLat, baseLng, accuracyMeters = 12.0, capturedAtMs = 20_000L),
                existingPins = listOf(nearbyPrivatePin),
                platform = "DoorDash",
            ),
        )
        assertTrue(privateSkip is PassiveDropOffPinDecision.Skip)
        privateSkip as PassiveDropOffPinDecision.Skip
        assertEquals(PassiveDropOffPinEvaluator.REASON_DUPLICATE_WITHIN_40M, privateSkip.reason)
        assertEquals("pin_existing_private", privateSkip.nearestPinId)
        assertNotNull(privateSkip.nearestDistanceMeters)
        assertTrue(privateSkip.nearestDistanceMeters!! <= 40.0)

        // ~33m north of baseLat (0.0003 deg lat ~ 33.3 m) — shared community pin also deduplicates
        val nearbySharedPin = DoorstepPinRecord(
            id = "pin_existing_shared",
            addressKey = "1420 jackson st",
            label = "North Stairs",
            notes = "Park by north stairs",
            lat = baseLat + 0.0003,
            lng = baseLng,
            platform = "Instacart",
            updatedAt = "1000",
            isSample = false,
            sharedTip = "Park by north stairs",
            privateNote = null,
            privateOnly = false,
        )
        val sharedSkip = PassiveDropOffPinEvaluator.evaluate(
            PassiveDropOffPinInput(
                isAutoSaveEnabled = true,
                isShiftActive = true,
                fix = DeviceGpsFix(baseLat, baseLng, accuracyMeters = 10.0, capturedAtMs = 25_000L),
                existingPins = listOf(nearbySharedPin),
                platform = "Instacart",
            ),
        )
        assertTrue(sharedSkip is PassiveDropOffPinDecision.Skip)
        assertEquals(
            PassiveDropOffPinEvaluator.REASON_DUPLICATE_WITHIN_40M,
            (sharedSkip as PassiveDropOffPinDecision.Skip).reason,
        )
    }

    @Test
    fun samplePinsAndPinsBeyond40MetersDoNotBlockValidDropOffSave() {
        // Sample pin at exact same coordinates must never suppress real auto-save
        val samplePin = DoorstepPinRecord(
            id = "sample_pin_1",
            addressKey = "1420 jackson st apt 204",
            label = "Sample Pin",
            notes = "Sample",
            lat = baseLat,
            lng = baseLng,
            platform = "DoorDash",
            updatedAt = "",
            isSample = true,
            sharedTip = "Sample",
            privateNote = null,
        )
        // Real pin ~55m north (0.0005 deg lat ~ 55.6 m > 40 m)
        val farPin = DoorstepPinRecord(
            id = "pin_far_55m",
            addressKey = "200 main st",
            label = "Far Building",
            notes = "Front entrance",
            lat = baseLat + 0.0005,
            lng = baseLng,
            platform = "DoorDash",
            updatedAt = "1000",
            isSample = false,
            sharedTip = "Front entrance",
            privateNote = null,
        )

        val decision = PassiveDropOffPinEvaluator.evaluate(
            PassiveDropOffPinInput(
                isAutoSaveEnabled = true,
                isShiftActive = true,
                fix = DeviceGpsFix(
                    lat = baseLat,
                    lng = baseLng,
                    accuracyMeters = 14.5,
                    capturedAtMs = 30_000L,
                ),
                existingPins = listOf(samplePin, farPin),
                platform = "DoorDash",
                merchantName = "Raising Cane's",
            ),
        )

        assertTrue(decision is PassiveDropOffPinDecision.SavePrivatePin)
        decision as PassiveDropOffPinDecision.SavePrivatePin
        assertTrue(decision.privateOnly)
        assertNull("Auto-saved private pin must never auto-populate sharedTip", decision.sharedTip)
        assertNull("Auto-saved private pin leaves privateNote empty for later editing", decision.privateNote)
        assertEquals("DoorDash", decision.platform)
        assertEquals("Drop-off · Raising Cane's", decision.label)
        assertEquals(baseLat, decision.lat, 1e-6)
        assertEquals(baseLng, decision.lng, 1e-6)
        assertTrue(decision.addressKey.isNotBlank())
    }

    @Test
    fun validDropOffStripsAndroidClassNamesFromMerchantAndEnforcesPrivateOnlyBoundary() {
        val decision = PassiveDropOffPinEvaluator.evaluate(
            PassiveDropOffPinInput(
                isAutoSaveEnabled = true,
                isShiftActive = true,
                fix = DeviceGpsFix(baseLat, baseLng, accuracyMeters = 9.0, capturedAtMs = 40_000L),
                existingPins = emptyList(),
                platform = "Walmart Spark",
                merchantName = "android.view.View",
                dropoffHint = null,
            ),
        )

        assertTrue(decision is PassiveDropOffPinDecision.SavePrivatePin)
        decision as PassiveDropOffPinDecision.SavePrivatePin
        assertEquals("Walmart Spark Drop-off", decision.label)
        assertTrue(decision.privateOnly)
        assertNull(decision.sharedTip)
        assertNull(decision.privateNote)

        // Verify DoorstepPinRecord privacy boundary when privateOnly == true
        val savedRecord = DoorstepPinRecord(
            id = "pin_auto_1",
            addressKey = decision.addressKey,
            label = decision.label,
            notes = null,
            lat = decision.lat,
            lng = decision.lng,
            platform = decision.platform,
            updatedAt = "40000",
            isSample = false,
            sharedTip = null,
            privateNote = null,
            privateOnly = true,
        )
        assertNull(savedRecord.effectiveSharedTip())
        assertNull(savedRecord.effectivePrivateNote())
        val forOthers = savedRecord.forOtherDriver()
        assertNull(forOthers.label)
        assertNull(forOthers.sharedTip)
        assertNull(forOthers.notes)
        assertNull(forOthers.privateNote)
        assertTrue(forOthers.privateOnly)

        // Verify non-intrusive notification text
        val (notifTitle, notifBody) = AutoSavedPinNotifier.buildNotificationText(savedRecord)
        assertEquals("Private pin auto-saved", notifTitle)
        assertTrue(notifBody.contains("tap to add gate code/note", ignoreCase = true))

        // Note: parsePinsJson uses org.json.JSONArray (mocked in pure JVM unit tests unless Robolectric);
        // verify DoorstepPinRecord fields & privacy boundary directly above.
    }

    @Test
    fun pinApproachEvaluatorSuppressesImmediateSelfTriggerAfterAutoSave() {
        val autoPin = DoorstepPinRecord(
            id = "pin_auto_new",
            addressKey = "pinned spot 31 3113 -92 4451",
            label = "DoorDash Drop-off",
            notes = null,
            lat = baseLat,
            lng = baseLng,
            platform = "DoorDash",
            updatedAt = "10000",
            isSample = false,
            sharedTip = null,
            privateNote = null,
            privateOnly = true,
        )
        val approach = PinApproachEvaluator()
        approach.markPinRecentlySaved(autoPin.id, nowMs = 10_000L)

        // Immediately at the drop-off location -> suppressed (no noisy PIN AHEAD popup)
        assertNull(
            approach.evaluate(
                lat = baseLat,
                lng = baseLng,
                savedPins = listOf(autoPin),
                nowMs = 15_000L,
                speedMph = 5.0,
            ),
        )

        // Leave 250m hysteresis and return after 10-min cooldown -> alerts normally on next visit
        assertNull(
            approach.evaluate(
                lat = baseLat + 0.005,
                lng = baseLng,
                savedPins = listOf(autoPin),
                nowMs = 650_000L,
                speedMph = 20.0,
            ),
        )
        assertNotNull(
            approach.evaluate(
                lat = baseLat + 0.0005,
                lng = baseLng,
                savedPins = listOf(autoPin),
                nowMs = 660_000L,
                speedMph = 12.0,
            ),
        )
    }

    @Test
    fun companionSettingsLayoutHasOptInAutoSaveToggleDefaultOff() {
        val resDir = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
        ).firstOrNull { it.isDirectory }
        assertNotNull("Expected Android res directory", resDir)

        val layoutXml = File(resDir!!, "layout/activity_companion_settings.xml").readText()
        val stringsXml = File(resDir, "values/strings.xml").readText()

        assertTrue(layoutXml.contains("android:id=\"@+id/switchAutoSavePrivatePin\""))
        assertTrue(layoutXml.contains("android:text=\"@string/switch_auto_save_private_pin\""))
        assertTrue(layoutXml.contains("android:id=\"@+id/tvAutoSavePrivatePinDesc\""))
        assertTrue(stringsXml.contains(">Auto-save private pin on drop-off<"))
        assertTrue(stringsXml.contains("name=\"switch_auto_save_private_pin_desc\""))
    }
}
