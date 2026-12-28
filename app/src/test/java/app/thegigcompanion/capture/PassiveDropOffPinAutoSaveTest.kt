package app.thegigcompanion.capture

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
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
    private val now = 1_000_000L
    private val trip = ActiveTrip(
        platform = GigPlatform.DOORDASH, stage = TripStage.DROPOFF, addressKey = "100 sample st apt 204",
        notes = "Leave it at the door · Rear stairs", gateCode = "4421",
        updatedAtMs = now - 10_000L, stopSinceMs = now - 600_000L,
    )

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
                    capturedAtMs = now,
                ),
                existingPins = emptyList(),
                trip = trip,
            ),
        )
        assertTrue(boundaryDecision is PassiveDropOffPinDecision.SavePrivatePin)
    }

    private fun pin(address: String, lat: Double = baseLat, note: String? = "Side stairs", sample: Boolean = false) =
        DoorstepPinRecord(
            id = "pin_$address", addressKey = address, label = null, notes = null, lat = lat, lng = baseLng,
            platform = "DoorDash", updatedAt = "1000", isSample = sample, privateNote = note, privateOnly = true,
        )

    private fun evaluate(
        trip: ActiveTrip? = this.trip,
        pins: List<DoorstepPinRecord> = emptyList(),
        spots: List<Pair<Double, Double>> = emptyList(),
        speedMph: Double = 0.0,
        atMs: Long = now,
    ) = PassiveDropOffPinEvaluator.evaluate(
        PassiveDropOffPinInput(
            isAutoSaveEnabled = true,
            isShiftActive = true,
            fix = DeviceGpsFix(baseLat, baseLng, accuracyMeters = 9.0, speedMph = speedMph, capturedAtMs = atMs),
            existingPins = pins,
            trip = trip,
            pickupSpots = spots,
        ),
    )

    private fun reason(decision: PassiveDropOffPinDecision) = (decision as PassiveDropOffPinDecision.Skip).reason

    @Test
    fun savesTheAddressAndPrivateNotes() {
        val saved = evaluate() as PassiveDropOffPinDecision.SavePrivatePin
        assertEquals("100 sample st apt 204", saved.addressKey)
        assertEquals("Gate code 4421 · Rear stairs", saved.privateNote)
        assertNull(saved.sharedTip)
        assertTrue(saved.privateOnly)
        assertEquals("DoorDash", saved.platform)
    }

    @Test
    fun neverSavesAStore() {
        assertEquals(PassiveDropOffPinEvaluator.REASON_NO_DROP_OFF_ADDRESS, reason(evaluate(trip = null)))
        assertEquals(
            PassiveDropOffPinEvaluator.REASON_NO_DROP_OFF_ADDRESS,
            reason(evaluate(trip = trip.copy(stage = TripStage.PICKUP))),
        )
        assertEquals(
            PassiveDropOffPinEvaluator.REASON_AT_STORE,
            reason(evaluate(spots = listOf(baseLat + 0.0005 to baseLng))),
        )
        assertTrue(evaluate(spots = listOf(baseLat + 0.01 to baseLng)) is PassiveDropOffPinDecision.SavePrivatePin)
    }

    @Test
    fun skipsWhileMoving_orWhenTheScreenIsTooNewOrTooOld() {
        assertEquals(PassiveDropOffPinEvaluator.REASON_MOVING, reason(evaluate(speedMph = 25.0)))
        val notThisStop = PassiveDropOffPinEvaluator.REASON_NOT_THIS_STOP
        assertEquals(notThisStop, reason(evaluate(trip = trip.copy(stopSinceMs = now - 5_000L))))
        assertEquals(notThisStop, reason(evaluate(atMs = now + 20 * 60_000L)))
    }

    @Test
    fun onePinPerAddress_andNeighborsDoNotBlockIt() {
        assertEquals(
            PassiveDropOffPinEvaluator.REASON_ALREADY_SAVED,
            reason(evaluate(pins = listOf(pin("100 sample street unit 204")))),
        )
        val others = listOf(
            pin("100 sample st apt 310"), pin("102 sample st"), pin("pinned spot 31 3113 -92 4451"),
            pin("100 sample st apt 204", sample = true),
        )
        assertTrue(evaluate(pins = others) is PassiveDropOffPinDecision.SavePrivatePin)
        val blank = pin("100 sample st apt 204", note = null)
        assertEquals(
            PassiveDropOffPinDecision.AddNote(blank.id, "Gate code 4421 · Rear stairs"),
            evaluate(pins = listOf(blank)),
        )
    }

    @Test
    fun tappingHandedOrderCountsLikeAPhoto_butOnlySeeingTheButtonDoesNot() {
        fun finished(vararg lines: String) = DropOffFinished.byScreen(
            ScreenReadContext(GigPlatform.DOORDASH.packageName, now, visibleTexts = lines.toList()),
        )
        assertNull(finished("Deliver to Sam T", "Handed order to customer", "Directions"))
        assertNull(finished("No-contact delivery", "Complete delivery steps"))
        assertEquals(DropOffProof.PHOTO, finished("Submit photo"))
        assertEquals(DropOffProof.SIGNATURE, finished("Signature captured"))
        assertEquals(DropOffProof.HANDED, DropOffFinished.byTap(listOf("Handed order to customer", null)))
        assertEquals(DropOffProof.PHOTO, DropOffFinished.byTap(listOf(null, "Take photo")))
        assertEquals(DropOffProof.SIGNATURE, DropOffFinished.byTap(listOf("Collect signature")))
        assertNull(DropOffFinished.byTap(listOf("Complete delivery steps")))
        // The instruction, not the button
        assertNull(DropOffFinished.byTap(listOf("Hand it to customer")))
        assertNull(DropOffFinished.byTap(listOf("Directions", null)))
        assertEquals(DropOffProof.OTHER, finished("Delivery complete!"))
    }

    @Test
    fun everyFinishedDropOffGivesASpotWithNothingPersonal() {
        val fix = DeviceGpsFix(lat = baseLat, lng = baseLng, accuracyMeters = 8.0, capturedAtMs = now)
        val spot = DropOffSpots.spotOf(trip.copy(customerName = "Sam T"), fix, isShiftActive = true, pickupSpots = emptyList())!!
        val body = DropOffSpots.body("phone-1", spot, DropOffProof.SIGNATURE)!!
        assertEquals(
            setOf("address", "building", "reporter", "lat", "lng", "accuracy", "proof", "platform"),
            body.keys().asSequence().toSet(),
        )
        listOf("Sam", "4421", "stairs", "sample", "phone-1").forEach { assertFalse(it, body.toString().contains(it, ignoreCase = true)) }
        assertEquals("signature", body.getString("proof"))
        assertFalse("a unit is not its building", body.getString("address") == body.getString("building"))
        val next = DropOffSpots.body("phone-1", spot.copy(addressKey = "102 sample st"), DropOffProof.PHOTO)!!
        assertFalse("two addresses cannot be tied to one phone", body.getString("reporter") == next.getString("reporter"))
        assertNull("no street address", DropOffSpots.body("p", spot.copy(addressKey = "pinned spot 31 3113 -92 4451"), DropOffProof.PHOTO))
        assertNull("at the store", DropOffSpots.spotOf(trip, fix, true, listOf(baseLat to baseLng)))
        assertNull("bad GPS", DropOffSpots.spotOf(trip, fix.copy(accuracyMeters = 45.0), true, emptyList()))
        assertNull("off shift", DropOffSpots.spotOf(trip, fix, false, emptyList()))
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
