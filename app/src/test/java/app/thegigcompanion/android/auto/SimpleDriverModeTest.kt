package app.thegigcompanion.android.auto

import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleDriverModeTest {

    @Test
    fun advancedDebugMode_defaultsToFalseForSimpleDriverMode() {
        assertFalse(ShiftStateStore.DEFAULT_ADVANCED_DEBUG_MODE)
    }

    @Test
    fun simpleVehiclePresets_populateExpectedNumericDefaultsAnd2026IrsRate() {
        assertEquals(4, SimpleVehiclePreset.entries.size)
        for (preset in SimpleVehiclePreset.entries) {
            assertEquals(0.76, preset.irsMileageRate2026H2, 0.0001)
            assertTrue(preset.mpg > 20.0)
            assertTrue(preset.fuelCostPerUnit > 0.0)
            assertTrue(preset.targetHourlyUsd >= 20.0)
        }
        assertEquals(SimpleVehiclePreset.GAS_CAR, SimpleVehiclePreset.fromWireKey(null))
        assertEquals(SimpleVehiclePreset.HYBRID, SimpleVehiclePreset.fromWireKey("hybrid"))
        assertEquals(SimpleVehiclePreset.EV, SimpleVehiclePreset.fromWireKey("ev"))
        assertEquals(SimpleVehiclePreset.SCOOTER, SimpleVehiclePreset.fromWireKey("scooter"))
        assertEquals(SimpleVehiclePreset.GAS_CAR, SimpleVehiclePreset.fromWireKey("unknown"))
    }

    @Test
    fun oneTapPinThisSpot_generatesValidAddressKeyWithoutNotesOrTyping() {
        val generated = DoorstepPinStore.buildOneTapAddressKey(
            lat = 31.311294,
            lng = -92.445137,
            customAddress = null,
        )
        assertEquals("Pinned Spot 31.3113 -92.4451", generated)

        val normalized = DoorstepPinStore.normalizeAddressKey(generated)
        assertTrue(normalized.isNotEmpty())
        assertEquals("pinned spot 31 3113 -92 4451", normalized)

        val custom = DoorstepPinStore.buildOneTapAddressKey(
            lat = 31.311294,
            lng = -92.445137,
            customAddress = "1420 Jackson St #4B",
        )
        assertEquals("1420 jackson st apt 4b", DoorstepPinStore.normalizeAddressKey(custom))
    }

    @Test
    fun formatPlainOfferVerdict_outputsFriendlyConsumerLanguage() {
        assertEquals("Take It — $24/hr", AutoCompanionHelper.formatPlainOfferVerdict("A", 24.4))
        assertEquals("Take It — $35/hr", AutoCompanionHelper.formatPlainOfferVerdict("S", 34.8))
        assertEquals("Good — $18/hr", AutoCompanionHelper.formatPlainOfferVerdict("B", 18.2))
        assertEquals("Borderline — $15/hr", AutoCompanionHelper.formatPlainOfferVerdict("C", 15.2))
        assertEquals("Pass — $9/hr", AutoCompanionHelper.formatPlainOfferVerdict("D", 9.1))
    }
}
