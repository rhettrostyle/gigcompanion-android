package app.thegigcompanion.android.auto

import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.SimpleVehiclePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShiftStatusCarSummaryTest {

    private fun baseSnapshot(
        isActive: Boolean = false,
        platform: String = "DoorDash",
        totalMiles: Double = 0.0,
        earningsUsd: Double = 0.0,
        netPerHourUsd: Double = 0.0,
        acceptedOrders: Int = 0,
    ): ShiftSnapshot {
        return ShiftSnapshot(
            isActive = isActive,
            shiftId = if (isActive) "sh_1" else null,
            platform = platform,
            startedAtMs = if (isActive) 1_700_000_000_000L else 0L,
            totalMiles = totalMiles,
            earningsUsd = earningsUsd,
            netPerHourUsd = netPerHourUsd,
            acceptedOrders = acceptedOrders,
            lastLat = null,
            lastLng = null,
            lastGeohash = null,
            lastFixAtMs = 0L,
            fixCount = 0,
            ttsEnabled = true,
            advancedDebugMode = false,
            vehiclePreset = SimpleVehiclePreset.GAS_CAR,
            activeOffer = null,
        )
    }

    @Test
    fun inactiveShiftFormatsCleanly() {
        val summary = ShiftStatusCarSummary.fromSnapshot(baseSnapshot(isActive = false))
        assertEquals("Shift Inactive", summary.statusTitle)
        assertEquals("$0.00 earned · 0 orders", summary.earningsTitle)
        assertEquals("0.00 miles", summary.milesTitle)
        assertTrue(summary.statusDetail.contains("Ready to drive"))
    }

    @Test
    fun activeShiftFormatsEarningsMilesAndPluralOrders() {
        val summary = ShiftStatusCarSummary.fromSnapshot(
            baseSnapshot(
                isActive = true,
                platform = "Uber Eats",
                totalMiles = 14.35,
                earningsUsd = 68.50,
                netPerHourUsd = 27.40,
                acceptedOrders = 6,
            ),
        )
        assertEquals("Shift Active · Uber Eats", summary.statusTitle)
        assertEquals("$68.50 earned · 6 orders", summary.earningsTitle)
        assertEquals("$27.40/hr net pace", summary.earningsDetail)
        assertEquals("14.35 miles", summary.milesTitle)
    }

    @Test
    fun singleOrderUsesSingularLabel() {
        val summary = ShiftStatusCarSummary.fromSnapshot(
            baseSnapshot(
                isActive = true,
                earningsUsd = 12.25,
                totalMiles = 3.1,
                acceptedOrders = 1,
            ),
        )
        assertEquals("$12.25 earned · 1 order", summary.earningsTitle)
    }
}
