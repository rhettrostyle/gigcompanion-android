package app.thegigcompanion.capture.parsers

import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.capture.DoorDashCompletionSummary
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OfferOutcome
import app.thegigcompanion.capture.OfferParserRegistry
import app.thegigcompanion.capture.OfferStateTracker
import app.thegigcompanion.capture.ScreenReadContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DoorDashCompletionSummaryParserTest {

    private val completionParser = DoorDashCompletionSummaryParser()
    private val doorDashParser = DoorDashParser(completionParser)

    @Test
    fun parsesExactCollapsedDoorDashCompletionSummaryFixture() {
        val ctx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 120_000L,
            visibleTexts = listOf(
                "This dash so far",
                "$7.00",
                "Total online time",
                "13 min",
                "Offers accepted",
                "1 out of 1",
                "This offer",
                "$7.00",
                "You had priority for this offer due to your Platinum status",
                "Continue dashing",
            ),
        )

        // Strictly gated behind isShiftActive == true
        assertNull(completionParser.parse(ctx, isShiftActive = false))
        assertNull(doorDashParser.parseCompletionSummary(ctx, isShiftActive = false))

        val summary = completionParser.parse(ctx, isShiftActive = true)
        assertNotNull(summary)
        assertEquals(7.00, summary!!.dashTotal!!, 0.001)
        assertEquals(13, summary.onlineTimeMinutes)
        assertEquals(1, summary.offersAccepted)
        assertEquals(1, summary.offersTotal)
        assertEquals(7.00, summary.offerPayout!!, 0.001)
        assertNull(summary.basePay)
        assertNull(summary.customerTip)
        assertTrue(summary.isPriorityTier)
    }

    @Test
    fun parsesExpandedBasePayAndCustomerTipBreakdownSafely() {
        val expandedCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 240_000L,
            visibleTexts = listOf(
                "$19.50",
                "This dash so far",
                "Total online time",
                "1 hr 13 min",
                "Offers accepted",
                "2 out of 3",
                "This offer",
                "$12.50",
                "Base Pay",
                "$3.50",
                "Customer Tip",
                "$9.00",
                "Continue dashing",
            ),
        )

        val summary = doorDashParser.parseCompletionSummary(expandedCtx, isShiftActive = true)
        assertNotNull(summary)
        assertEquals(19.50, summary!!.dashTotal!!, 0.001)
        assertEquals(73, summary.onlineTimeMinutes)
        assertEquals(2, summary.offersAccepted)
        assertEquals(3, summary.offersTotal)
        assertEquals(12.50, summary.offerPayout!!, 0.001)
        assertEquals(3.50, summary.basePay!!, 0.001)
        assertEquals(9.00, summary.customerTip!!, 0.001)
        assertFalse(summary.isPriorityTier)
    }

    @Test
    fun parsesMultiHourOnlineTimeFixture() {
        val multiHourCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 360_000L,
            visibleTexts = listOf(
                "This dash so far",
                "$48.25",
                "Total online time",
                "1 hr 42 min",
                "Offers accepted",
                "5 out of 6",
                "This offer",
                "$11.75",
                "DoorDash pay",
                "$2.75",
                "Customer tips",
                "$9.00",
                "Continue dashing",
            ),
        )

        val summary = completionParser.parse(multiHourCtx, isShiftActive = true)
        assertNotNull(summary)
        assertEquals(48.25, summary!!.dashTotal!!, 0.001)
        assertEquals(102, summary.onlineTimeMinutes)
        assertEquals(5, summary.offersAccepted)
        assertEquals(6, summary.offersTotal)
        assertEquals(11.75, summary.offerPayout!!, 0.001)
        assertEquals(2.75, summary.basePay!!, 0.001)
        assertEquals(9.00, summary.customerTip!!, 0.001)
        assertFalse(summary.isPriorityTier)
    }

    @Test
    fun returnsNullWhenTriggerAnchorMissingOrWrongPackageAndNeverThrowsOnPartialUi() {
        val missingDashSoFar = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf("$7.00", "Total online time", "13 min", "Continue dashing"),
        )
        assertNull(completionParser.parse(missingDashSoFar, isShiftActive = true))

        val missingContinueDashing = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf("This dash so far", "$7.00", "Total online time", "13 min"),
        )
        assertNull(completionParser.parse(missingContinueDashing, isShiftActive = true))

        val wrongPackage = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf("This dash so far", "$7.00", "Continue dashing"),
        )
        assertNull(completionParser.parse(wrongPackage, isShiftActive = true))

        // Partial / slightly reworded UI text must not throw and should parse available fields safely
        val partialCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "This dash so far",
                "$7.00",
                "Online time",
                "--",
                "Offers accepted",
                "N/A",
                "This offer",
                "\$abc",
                "Continue dashing",
            ),
        )
        val partial = completionParser.parse(partialCtx, isShiftActive = true)
        assertNotNull(partial)
        assertEquals(7.00, partial!!.dashTotal!!, 0.001)
        assertNull(partial.onlineTimeMinutes)
        assertNull(partial.offersAccepted)
        assertNull(partial.offersTotal)
        assertNull(partial.offerPayout)
        assertNull(partial.basePay)
        assertNull(partial.customerTip)
    }

    @Test
    fun deduplicatesRepeatedRedrawsAndReconcilesAcceptedOfferPreservingMilesAndGateCode() {
        val registry = OfferParserRegistry(listOf(doorDashParser))
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 45_000L)

        // 1. Incoming pre-order offer card
        val offerCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Guaranteed (incl. tips)",
                "$6.50",
                "Chipotle",
                "2.8 mi",
                "14 min",
                "Accept",
                "Decline",
            ),
        )
        assertNull(tracker.onScreenRead(offerCtx, isShiftActive = true))

        // 2. Driver accepts -> pickup active trip screen
        val pickupCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 18_000L,
            visibleTexts = listOf("Chipotle", "Pick up by 6:20 PM", "Directions", "Arrived at Store"),
        )
        val accepted = tracker.onScreenRead(pickupCtx, isShiftActive = true)
        assertNotNull(accepted)
        assertEquals(OfferOutcome.ACCEPTED, accepted!!.outcome)
        assertEquals(2.8, accepted.offer.miles!!, 0.001)

        // 3. Active trip drop-off instructions reveal gate code
        val dropoffCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 45_000L,
            visibleTexts = listOf(
                "Drop-off Instructions",
                "Leave at my door",
                "Gate code #4821. Bldg B porch.",
                "Complete Delivery Steps",
            ),
        )
        assertNull(tracker.onScreenRead(dropoffCtx, isShiftActive = true))
        assertEquals("#4821", tracker.getActiveAcceptedOffer(GigPlatform.DOORDASH)?.gateCode)

        // 4. Completion summary screen (gated off when shift inactive)
        val completionCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 90_000L,
            visibleTexts = listOf(
                "This dash so far",
                "$7.00",
                "Total online time",
                "13 min",
                "Offers accepted",
                "1 out of 1",
                "This offer",
                "$7.00",
                "You had priority for this offer due to your Platinum status",
                "Continue dashing",
            ),
        )
        assertNull(tracker.onScreenRead(completionCtx, isShiftActive = false))
        assertEquals(0, tracker.getCompletedOrderLedger().size)

        // 5. Same completion screen while shift is active -> reconciles as COMPLETED once
        val completed = tracker.onScreenRead(completionCtx, isShiftActive = true)
        assertNotNull(completed)
        assertEquals(OfferOutcome.COMPLETED, completed!!.outcome)
        assertEquals(7.00, completed.offer.payoutUsd!!, 0.001)
        assertEquals(2.8, completed.offer.miles!!, 0.001)
        assertEquals("#4821", completed.offer.gateCode)
        assertEquals("Chipotle", completed.offer.merchantName)
        assertNotNull(completed.offer.deliveryNotes)
        assertTrue(completed.completionSummary!!.isPriorityTier)
        assertNull(tracker.getActiveAcceptedOffer(GigPlatform.DOORDASH))

        // Verify shift totals and single ledger entry
        assertEquals(1, tracker.getCompletedOrderLedger().size)
        val totalsAfterFirst = tracker.getActiveShiftTotals()
        assertEquals(7.00, totalsAfterFirst.earningsUsd, 0.001)
        assertEquals(13, totalsAfterFirst.onlineTimeMinutes)
        assertEquals(1, totalsAfterFirst.offersAccepted)
        assertEquals(1, totalsAfterFirst.offersTotal)
        assertEquals(1, totalsAfterFirst.completedOrders)

        // 6. Repeated redraw events for the same (dashTotal, onlineTimeMinutes, offersAccepted, offerPayout)
        assertNull(tracker.onScreenRead(completionCtx.copy(capturedAtMs = 90_400L), isShiftActive = true))
        // Even if the user expands "This offer" to reveal Base Pay & Tip on a redraw, do NOT double-log
        val expandedRedraw = completionCtx.copy(
            capturedAtMs = 91_200L,
            visibleTexts = completionCtx.visibleTexts + listOf("Base Pay", "$2.00", "Customer Tip", "$5.00"),
        )
        assertNull(tracker.onScreenRead(expandedRedraw, isShiftActive = true))
        assertEquals(1, tracker.getCompletedOrderLedger().size)
        assertEquals(1, tracker.getActiveShiftTotals().completedOrders)
        assertEquals(2.00, tracker.getCompletedOrderLedger().first().summary.basePay!!, 0.001)
        assertEquals(5.00, tracker.getCompletedOrderLedger().first().summary.customerTip!!, 0.001)

        // 7. Subsequent distinct completed order logs cleanly as entry #2
        val secondCompletionCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 300_000L,
            visibleTexts = listOf(
                "This dash so far",
                "$16.50",
                "Total online time",
                "38 min",
                "Offers accepted",
                "2 out of 2",
                "This offer",
                "$9.50",
                "Continue dashing",
            ),
        )
        val secondEntry = tracker.onDoorDashCompletion(secondCompletionCtx, isShiftActive = true)
        assertNotNull(secondEntry)
        assertEquals(2, tracker.getCompletedOrderLedger().size)
        val totalsAfterSecond = tracker.getActiveShiftTotals()
        assertEquals(16.50, totalsAfterSecond.earningsUsd, 0.001)
        assertEquals(38, totalsAfterSecond.onlineTimeMinutes)
        assertEquals(2, totalsAfterSecond.offersAccepted)
        assertEquals(2, totalsAfterSecond.completedOrders)
    }

    @Test
    fun shiftStateStoreCompletionUpdateRespectsShiftGateAndPreservesOfferMilesAndNotes() {
        val baseOffer = ActiveOfferSnapshot(
            title = "Chipotle",
            platform = "DoorDash",
            payoutUsd = 6.50,
            miles = 2.8,
            netPerHourUsd = 24.0,
            gradeLetter = "A",
            notes = "Gate code #4821 · Leave at door",
            lat = 31.3112,
            lng = -92.4451,
        )
        val inactiveShift = ShiftSnapshot(
            isActive = false,
            shiftId = "shift_1",
            platform = "DoorDash",
            startedAtMs = 1_000L,
            totalMiles = 4.2,
            earningsUsd = 0.0,
            netPerHourUsd = 0.0,
            acceptedOrders = 0,
            lastLat = 31.3112,
            lastLng = -92.4451,
            lastGeohash = "9vpe123",
            lastFixAtMs = 5_000L,
            fixCount = 3,
            ttsEnabled = true,
            advancedDebugMode = false,
            vehiclePreset = SimpleVehiclePreset.GAS_CAR,
            activeOffer = baseOffer,
        )
        val summary = DoorDashCompletionSummary(
            capturedAtMs = 90_000L,
            dashTotal = 7.00,
            onlineTimeMinutes = 13,
            offersAccepted = 1,
            offersTotal = 1,
            offerPayout = 7.00,
            isPriorityTier = true,
        )

        // Inactive shift must not mutate totals
        val unchanged = ShiftStateStore.applyDoorDashCompletionSummary(inactiveShift, summary)
        assertEquals(inactiveShift, unchanged)

        // Active shift updates totals and preserves pre-order offer miles and gate-code notes
        val activeShift = inactiveShift.copy(isActive = true)
        val updated = ShiftStateStore.applyDoorDashCompletionSummary(activeShift, summary)
        assertEquals(7.00, updated.earningsUsd, 0.001)
        assertEquals(1, updated.acceptedOrders)
        assertEquals(4.2, updated.totalMiles, 0.001)
        assertEquals(7.00 / (13.0 / 60.0), updated.netPerHourUsd, 0.01)
        assertNotNull(updated.activeOffer)
        assertEquals(7.00, updated.activeOffer!!.payoutUsd, 0.001)
        assertEquals(2.8, updated.activeOffer!!.miles, 0.001)
        assertEquals("Gate code #4821 · Leave at door", updated.activeOffer!!.notes)
    }
}
