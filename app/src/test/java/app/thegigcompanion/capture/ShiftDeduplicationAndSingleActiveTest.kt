package app.thegigcompanion.capture

import app.thegigcompanion.android.location.PendingAcceptedOfferAction
import app.thegigcompanion.android.location.ShiftPendingActionsStore
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.UberEatsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShiftDeduplicationAndSingleActiveTest {

    private fun sampleShift(
        isActive: Boolean,
        shiftId: String?,
        startedAtMs: Long = 1_700_000_000_000L,
        totalMiles: Double = 0.0,
        earningsUsd: Double = 0.0,
        acceptedOrders: Int = 0,
    ) = ShiftSnapshot(
        isActive = isActive,
        shiftId = shiftId,
        platform = "DoorDash",
        startedAtMs = startedAtMs,
        totalMiles = totalMiles,
        earningsUsd = earningsUsd,
        netPerHourUsd = 0.0,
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

    @Test
    fun doorDashCompletionDeduplicatesEvenWhenOnlineTimeTicksOneMinute() {
        val tracker = OfferStateTracker(registry = OfferParserRegistry(listOf(DoorDashParser())))

        val firstFrame = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 1_700_001_000_000L,
            visibleTexts = listOf(
                "This dash so far",
                "$12.50",
                "Total online time",
                "18 min",
                "Offers accepted",
                "1 out of 1",
                "This offer",
                "$12.50",
                "Continue dashing",
            ),
        )
        val firstResolved = tracker.onScreenRead(firstFrame, isShiftActive = true)
        assertNotNull(firstResolved)
        assertEquals(OfferOutcome.COMPLETED, firstResolved!!.outcome)
        assertEquals(1, tracker.getCompletedOrderLedger().size)
        assertEquals(12.50, tracker.getActiveShiftTotals().earningsUsd, 0.001)
        assertEquals(1, tracker.getActiveShiftTotals().completedOrders)

        // Second frame 15 seconds later on the same DoorDash screen where online time ticks 18 -> 19 min
        // AND the driver expands Base Pay / Customer Tip breakdown: must NOT double-count pay or orders.
        val secondFrameTicked = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 1_700_001_015_000L,
            visibleTexts = listOf(
                "This dash so far",
                "$12.50",
                "Total online time",
                "19 min",
                "Offers accepted",
                "1 out of 1",
                "This offer",
                "$12.50",
                "Base Pay",
                "$3.50",
                "Customer Tip",
                "$9.00",
                "Continue dashing",
            ),
        )
        val secondResolved = tracker.onScreenRead(secondFrameTicked, isShiftActive = true)
        assertNull("Repeated DoorDash completion redraw after timer tick must be deduplicated", secondResolved)
        assertEquals(1, tracker.getCompletedOrderLedger().size)
        assertEquals(12.50, tracker.getActiveShiftTotals().earningsUsd, 0.001)
        assertEquals(1, tracker.getActiveShiftTotals().completedOrders)
        // Expanded breakdown still enriches the existing ledger entry in place
        assertEquals(3.50, tracker.getCompletedOrderLedger()[0].summary.basePay!!, 0.001)
        assertEquals(9.00, tracker.getCompletedOrderLedger()[0].summary.customerTip!!, 0.001)
    }

    @Test
    fun persistedShiftStateCompletionFingerprintBlocksDuplicateEventsWithinWindow() {
        val seen = mutableSetOf<String>()
        val t0 = 1_700_001_000_000L
        val firstKey = DoorDashCompletionSummary.buildDedupeKey(12.50, 18, 1, 12.50)
        val firstFp = ShiftStateStore.buildCompletionFingerprint(
            platform = "DoorDash",
            payoutUsd = 12.50,
            capturedAtMs = t0,
            dashTotalUsd = 12.50,
            offersAccepted = 1,
        )
        assertFalse(
            ShiftStateStore.isDuplicateCompletionFingerprint(
                seenFingerprints = seen,
                dedupeKey = firstKey,
                platform = "DoorDash",
                payoutUsd = 12.50,
                capturedAtMs = t0,
                dashTotalUsd = 12.50,
                offersAccepted = 1,
            ),
        )
        seen.add(firstKey)
        seen.add(firstFp)

        // Same DoorDash completion with ticked online time (19 min) -> blocked by fingerprint
        val tickedKey = DoorDashCompletionSummary.buildDedupeKey(12.50, 19, 1, 12.50)
        assertTrue(
            ShiftStateStore.isDuplicateCompletionFingerprint(
                seenFingerprints = seen,
                dedupeKey = tickedKey,
                platform = "DoorDash",
                payoutUsd = 12.50,
                capturedAtMs = t0 + 15_000L,
                dashTotalUsd = 12.50,
                offersAccepted = 1,
            ),
        )

        // Next genuinely new DoorDash delivery (#2) -> NOT blocked
        val nextKey = DoorDashCompletionSummary.buildDedupeKey(21.00, 34, 2, 8.50)
        assertFalse(
            ShiftStateStore.isDuplicateCompletionFingerprint(
                seenFingerprints = seen,
                dedupeKey = nextKey,
                platform = "DoorDash",
                payoutUsd = 8.50,
                capturedAtMs = t0 + 900_000L,
                dashTotalUsd = 21.00,
                offersAccepted = 2,
            ),
        )
    }

    @Test
    fun multiPlatformDuplicateCompletionWithinWindowIsDeduplicated() {
        val tracker = OfferStateTracker(registry = OfferParserRegistry(listOf(UberEatsParser())))
        val frame1 = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 1_700_002_000_000L,
            visibleTexts = listOf("Trip completed", "You earned", "$14.75", "4.3 mi", "22 min"),
        )
        val first = tracker.onScreenRead(frame1, isShiftActive = true)
        assertNotNull(first)
        assertEquals(1, tracker.getOrderCompletionLedger().size)
        assertEquals(14.75, tracker.getActiveShiftTotals().earningsUsd, 0.001)

        // Slight UI redraw 20s later where duration changed slightly (22 -> 23 min) on same payout
        val frame2 = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 1_700_002_020_000L,
            visibleTexts = listOf("Trip completed", "You earned", "$14.75", "4.3 mi", "23 min"),
        )
        val second = tracker.onScreenRead(frame2, isShiftActive = true)
        assertNull("Duplicate Uber Eats completion within 2-minute window must not double-count", second)
        assertEquals(1, tracker.getOrderCompletionLedger().size)
        assertEquals(14.75, tracker.getActiveShiftTotals().earningsUsd, 0.001)
    }

    @Test
    fun completingPreviouslyAcceptedOfferConsumesPendingAcceptedRowSoPayIsNotDoubled() {
        val pendingOffers = listOf(
            PendingAcceptedOfferAction(
                id = "ord_nat_abc_1",
                shiftId = "shift_one",
                platform = "DoorDash",
                payoutUsd = 9.50,
                miles = 3.2,
                estimatedMinutes = 16,
                merchantName = "Chipotle",
                acceptedAtMs = 1_700_000_500_000L,
                status = "accepted",
            ),
            PendingAcceptedOfferAction(
                id = "ord_nat_abc_2",
                shiftId = "shift_one",
                platform = "DoorDash",
                payoutUsd = 4.00,
                miles = 6.5,
                estimatedMinutes = 25,
                merchantName = "Lowball",
                acceptedAtMs = 1_700_000_400_000L,
                status = "declined",
            ),
        )

        // Completion arrives with a +$1.50 hidden tip ($11.00 total)
        val (remaining, matched) = ShiftPendingActionsStore.removeMatchingAcceptedOffer(
            items = pendingOffers,
            shiftId = "shift_one",
            platform = "DoorDash",
            payoutUsd = 11.00,
        )
        assertNotNull(matched)
        assertEquals("ord_nat_abc_1", matched!!.id)
        assertEquals(1, remaining.size)
        assertEquals("declined", remaining[0].status)
    }

    @Test
    fun preventsTwoSimultaneousActiveShiftsAndCollapsesDuplicateActiveRows() {
        val active = sampleShift(
            isActive = true,
            shiftId = "shift_primary_1",
            startedAtMs = 1_700_000_000_000L,
            totalMiles = 8.4,
            earningsUsd = 31.25,
            acceptedOrders = 3,
        )

        // Attempting to start a second shift while one is already active reuses the single active shift
        val reused = ShiftStateStore.startOrReuseActiveShift(
            current = active,
            platform = "Uber Eats",
            nowMs = 1_700_001_000_000L,
            newShiftIdProvider = { "shift_should_not_be_created" },
        )
        assertEquals("shift_primary_1", reused.shiftId)
        assertEquals(8.4, reused.totalMiles, 0.001)
        assertEquals(31.25, reused.earningsUsd, 0.001)
        assertEquals(3, reused.acceptedOrders)

        // If 2 active shift rows already existed in storage, enforceSingleActiveShift collapses them to 1
        val duplicateActive = sampleShift(
            isActive = true,
            shiftId = "shift_dup_2",
            startedAtMs = 1_700_000_600_000L,
            totalMiles = 9.1,
            earningsUsd = 39.75,
            acceptedOrders = 4,
        )
        val closedOlder = sampleShift(
            isActive = false,
            shiftId = "shift_closed_0",
            startedAtMs = 1_699_900_000_000L,
            totalMiles = 22.0,
            earningsUsd = 84.00,
            acceptedOrders = 8,
        )

        val cleaned = ShiftStateStore.enforceSingleActiveShift(listOf(active, duplicateActive, closedOlder))
        val activeRows = cleaned.filter { it.isActive }
        assertEquals("Strictly ONE active shift may exist after cleanup", 1, activeRows.size)
        assertEquals("shift_primary_1", activeRows[0].shiftId)
        assertEquals(9.1, activeRows[0].totalMiles, 0.001)
        assertEquals(39.75, activeRows[0].earningsUsd, 0.001)
        assertEquals(4, activeRows[0].acceptedOrders)
        assertEquals(2, cleaned.size) // 1 active + 1 closed
    }
}
