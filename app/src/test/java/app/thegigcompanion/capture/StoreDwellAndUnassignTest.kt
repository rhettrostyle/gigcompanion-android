package app.thegigcompanion.capture

import app.thegigcompanion.android.location.BridgedOrderCompletionAction
import app.thegigcompanion.android.location.PendingAcceptedOfferAction
import app.thegigcompanion.android.location.ShiftPendingActionsStore
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.GrubhubParser
import app.thegigcompanion.capture.parsers.UberEatsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreDwellAndUnassignTest {

    private fun newTracker(): OfferStateTracker =
        OfferStateTracker(
            registry = OfferParserRegistry(
                listOf(
                    DoorDashParser(),
                    UberEatsParser(),
                    GrubhubParser(),
                ),
            ),
        )

    @Test
    fun completionGpsTrigger_firesOnHandoffAndPhotoSubmitCues() {
        val cues = listOf(
            "Handed order to customer",
            "Submit photo",
            "Photo submitted",
        )
        for ((idx, cue) in cues.withIndex()) {
            val trigger = CompletionGpsTrigger()
            val ctx = ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = 1_000_000L + idx * 60_000L,
                visibleTexts = listOf(cue),
            )
            val platform = trigger.shouldRequestCompletionGps(ctx, isShiftActive = true)
            assertEquals("Expected trigger for cue: $cue", GigPlatform.DOORDASH, platform)
        }
    }

    @Test
    fun offerStateTracker_computesStoreDwellSecBetweenArrivalAndConfirmPickup() {
        val tracker = newTracker()
        val pkg = "com.doordash.driverapp"

        // 1. Incoming offer card
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 1_000_000L,
                visibleTexts = listOf("Popeyes", "$9.50", "3.2 mi", "Accept", "Decline"),
            ),
            isShiftActive = true,
        )

        // 2. Accepted -> Active trip (heading to store)
        val accepted = tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 1_005_000L,
                visibleTexts = listOf("Head to Popeyes", "Directions"),
            ),
            isShiftActive = true,
        )
        assertEquals(OfferOutcome.ACCEPTED, accepted?.outcome)

        // 3. Driver taps Arrived at store (t = 1_125_000)
        tracker.recordArrival(GigPlatform.DOORDASH, "Popeyes", 1_125_000L)
        val arrival = tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 1_125_000L,
                visibleTexts = listOf("Arrived at store", "Popeyes"),
            ),
            isShiftActive = true,
        )
        assertNull(arrival)

        // Repeated arrival redraw should NOT overwrite the initial arrival timestamp
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 1_185_000L,
                visibleTexts = listOf("Arrived at store", "Popeyes"),
            ),
            isShiftActive = true,
        )

        // 4. Driver taps Confirm pickup 6 minutes (360s) later
        tracker.recordPickup(GigPlatform.DOORDASH, "Popeyes", 1_485_000L)
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 1_485_000L,
                visibleTexts = listOf("Confirm pickup", "Popeyes"),
            ),
            isShiftActive = true,
        )

        // 5. DoorDash completion summary
        val completed = tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 1_900_000L,
                visibleTexts = listOf(
                    "This dash so far",
                    "$9.50",
                    "Continue dashing",
                    "Offer total $9.50",
                ),
            ),
            isShiftActive = true,
        )

        assertNotNull(completed)
        assertEquals(OfferOutcome.COMPLETED, completed?.outcome)
        assertEquals(360, completed?.storeDwellSec)
        assertEquals(360, completed?.orderCompletion?.storeDwellSec)
    }

    @Test
    fun seeingTheArriveButtonIsNotArriving() {
        val tracker = newTracker()
        readDoorDash(tracker, 2_000_000L, "Wingstop", "$8.25", "2.4 mi", "Accept", "Decline")
        readDoorDash(tracker, 2_005_000L, "Arrived at store", "Wingstop")
        assertNull(readDoorDash(tracker, 2_665_000L, "Worry-free unassign", "Order unassigned", "Wingstop")!!.storeDwellSec)
    }

    @Test
    fun offerStateTracker_unassignEmitsUnassignedAndPreventsFalseIdleCompletion() {
        val tracker = newTracker()
        val pkg = "com.doordash.driverapp"

        // 1. Offer card -> Accepted
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 2_000_000L,
                visibleTexts = listOf("Wingstop", "$8.25", "2.4 mi", "Accept", "Decline"),
            ),
            isShiftActive = true,
        )
        val accepted = tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 2_005_000L,
                visibleTexts = listOf("Arrived at store", "Wingstop"),
            ),
            isShiftActive = true,
        )
        assertEquals(OfferOutcome.ACCEPTED, accepted?.outcome)

        // 2. Driver taps Arrived at store, waits 11 minutes (660s), then hits Worry-Free Unassign
        tracker.recordArrival(GigPlatform.DOORDASH, "Wingstop", 2_005_000L)
        val unassigned = tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 2_665_000L,
                visibleTexts = listOf("Worry-free unassign", "Order unassigned", "Wingstop"),
            ),
            isShiftActive = true,
        )

        assertNotNull(unassigned)
        assertEquals(OfferOutcome.UNASSIGNED, unassigned?.outcome)
        assertEquals(false, unassigned?.unassignPenalized)
        assertEquals(660, unassigned?.storeDwellSec)
        assertEquals("Wingstop", unassigned?.offer?.merchantName)
        assertNull(tracker.getActiveAcceptedOffer(GigPlatform.DOORDASH))

        // 3. Returning to idle searching screen afterwards must NOT create a synthetic completion
        val idleAfterUnassign = tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 2_670_000L,
                visibleTexts = listOf("Looking for offers", "Dash Along the Way"),
            ),
            isShiftActive = true,
        )
        assertNull(idleAfterUnassign)
        assertTrue(tracker.getOrderCompletionLedger().isEmpty())
    }

    @Test
    fun offerStateTracker_penalizedUnassignSetsPenalizedTrue() {
        val tracker = newTracker()
        val pkg = "com.ubercab.driver"

        tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 3_000_000L,
                visibleTexts = listOf("McDonald's", "$7.00", "2.1 mi", "15 min", "Accept"),
            ),
            isShiftActive = true,
        )
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 3_004_000L,
                visibleTexts = listOf("Start delivery", "McDonald's"),
            ),
            isShiftActive = true,
        )

        val unassigned = tracker.onScreenRead(
            ScreenReadContext(
                packageName = pkg,
                capturedAtMs = 3_060_000L,
                visibleTexts = listOf("Delivery unassigned"),
            ),
            isShiftActive = true,
        )

        assertNotNull(unassigned)
        assertEquals(OfferOutcome.UNASSIGNED, unassigned?.outcome)
        assertEquals(true, unassigned?.unassignPenalized)
        assertNull(unassigned?.storeDwellSec)
    }

    private fun acceptWingstop(tracker: OfferStateTracker) {
        readDoorDash(tracker, 2_000_000L, "Wingstop", "$8.25", "2.4 mi", "Accept", "Decline")
        val accepted = readDoorDash(tracker, 2_005_000L, "Arrived at store", "Wingstop")
        assertEquals(OfferOutcome.ACCEPTED, accepted?.outcome)
    }

    private fun readDoorDash(tracker: OfferStateTracker, atMs: Long, vararg texts: String): ResolvedOfferEvent? =
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = atMs,
                visibleTexts = texts.toList(),
            ),
            isShiftActive = true,
        )

    @Test
    fun offerStateTracker_helpMenusAndPromptsDoNotUnassignOrReverseEarnings() {
        val tracker = newTracker()
        acceptWingstop(tracker)

        val menus = listOf(
            arrayOf("Help", "Unassign", "Cancel delivery", "Contact support"),
            arrayOf("Worry-free unassign", "Unassign this order"),
            arrayOf("Are you sure you want to unassign?", "Unassign", "Go back"),
            arrayOf("Order canceled by store?", "If your order was canceled, contact support"),
        )
        menus.forEachIndexed { idx, menu ->
            val event = readDoorDash(tracker, 2_060_000L + idx * 10_000L, *menu)
            assertNull("Menu must not resolve the order: ${menu.toList()}", event)
            assertNotNull(tracker.getActiveAcceptedOffer(GigPlatform.DOORDASH))
        }

        // The order still completes normally with its full earnings.
        val completed = readDoorDash(
            tracker,
            2_900_000L,
            "This dash so far",
            "$8.25",
            "This offer",
            "$8.25",
            "Continue dashing",
        )
        assertEquals(OfferOutcome.COMPLETED, completed?.outcome)
        assertEquals(8.25, completed?.orderCompletion?.payoutUsd ?: 0.0, 0.001)
    }

    @Test
    fun offerStateTracker_confirmationCopyUnassigns() {
        val confirmations = listOf(
            "Order unassigned",
            "You have been unassigned",
            "You\u2019ve been unassigned from this order.",
        )
        for (copy in confirmations) {
            val tracker = newTracker()
            acceptWingstop(tracker)
            val event = readDoorDash(tracker, 2_300_000L, copy)
            assertEquals(copy, OfferOutcome.UNASSIGNED, event?.outcome)
            assertEquals(copy, true, event?.unassignPenalized)
        }
    }

    @Test
    fun offerStateTracker_worryFreeMenuThenConfirmationIsNotPenalized() {
        val tracker = newTracker()
        acceptWingstop(tracker)
        assertNull(readDoorDash(tracker, 2_600_000L, "Worry-free unassign", "Unassign"))

        val event = readDoorDash(tracker, 2_605_000L, "Order unassigned")
        assertEquals(OfferOutcome.UNASSIGNED, event?.outcome)
        assertEquals(false, event?.unassignPenalized)
    }

    @Test
    fun bridgeAndPendingStore_roundTripStoreDwellSecAndUnassignStatus() {
        val completion = BridgedOrderCompletionAction(
            dedupeKey = "doordash_completion|9.50|3.2|15|1|na",
            shiftId = "shift_1",
            platform = "DoorDash",
            totalPay = 9.50,
            completedAt = 1_900_000L,
            merchantName = "Popeyes",
            storeDwellSec = 420,
        )
        val completedJson = ShiftPendingActionsStore.serializeCompletedOrdersJson(listOf(completion))
        val parsedCompletions = ShiftPendingActionsStore.parseCompletedOrdersJson(completedJson)
        assertEquals(1, parsedCompletions.size)
        assertEquals(420, parsedCompletions.first().storeDwellSec)

        val bridgeCompletedPayload = GigCompanionBridge.serializeCompletedOrdersPayload(listOf(completion))
        assertTrue(bridgeCompletedPayload.contains("\"storeDwellSec\":420"))

        val unassignOffer = PendingAcceptedOfferAction(
            id = "ord_nat_1",
            shiftId = "shift_1",
            platform = "DoorDash",
            payoutUsd = 8.25,
            miles = 2.4,
            estimatedMinutes = 16,
            merchantName = "Wingstop",
            acceptedAtMs = 2_665_000L,
            status = "unassigned_worry_free",
            stableKey = "dd_wingstop",
            storeDwellSec = 660,
            cancelPayUsd = 4.13,
            cancelPayEstimated = true,
        )
        val fragment = GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = ShiftSnapshot(
                isActive = true,
                shiftId = "shift_1",
                platform = "DoorDash",
                startedAtMs = 1_000_000L,
                totalMiles = 5.0,
                earningsUsd = 18.0,
                netPerHourUsd = 22.0,
                acceptedOrders = 1,
                lastLat = null,
                lastLng = null,
                lastGeohash = null,
                lastFixAtMs = 1_000_000L,
                fixCount = 1,
                ttsEnabled = false,
                advancedDebugMode = false,
                vehiclePreset = SimpleVehiclePreset.GAS_CAR,
                activeOffer = null,
            ),
            backgroundGpsRunning = true,
            pendingAcceptedOffers = listOf(unassignOffer),
            pendingCompletedOrders = listOf(completion),
        )
        assertTrue(fragment.contains("gc_pending_offers="))
        assertTrue(fragment.contains("unassigned_worry_free"))
        assertTrue(fragment.contains("storeDwellSec"))
        assertTrue(java.net.URLDecoder.decode(fragment, "UTF-8").contains("\"cancelPay\":4.13,\"cancelPayEstimated\":true"))

        val parsedOffers = ShiftPendingActionsStore.parseAcceptedOffersJson(
            """[{"id":"ord_nat_1","shiftId":"shift_1","platform":"DoorDash","payoutUsd":0.0,"merchantName":"Wingstop","acceptedAtMs":2665000,"status":"unassigned_worry_free","storeDwellSec":660,"cancelPayUsd":4.13,"cancelPayEstimated":true}]""",
        )
        assertEquals(1, parsedOffers.size)
        assertEquals("unassigned_worry_free", parsedOffers.first().status)
        assertEquals(660, parsedOffers.first().storeDwellSec)
        assertEquals(4.13, parsedOffers.first().cancelPayUsd!!, 0.001)
        assertTrue(parsedOffers.first().cancelPayEstimated)
        assertFalse(parsedOffers.first().merchantName.isNullOrBlank())
    }

    /** Accept, then unassign through the real tracker, and return the action sent to the web cockpit. */
    private fun autoDetectUnassign(vararg helpScreen: String): PendingAcceptedOfferAction {
        val tracker = newTracker()
        fun read(atMs: Long, vararg texts: String) = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = atMs,
                visibleTexts = texts.toList(),
            ),
            isShiftActive = true,
        )
        read(1_000_000L, "Popeyes", "$9.50", "3.2 mi", "Accept", "Decline")
        assertEquals(OfferOutcome.ACCEPTED, read(1_005_000L, "Head to Popeyes", "Directions")?.outcome)
        if (helpScreen.isNotEmpty()) read(1_100_000L, *helpScreen)
        val event = read(1_120_000L, "Order unassigned")
        assertEquals(OfferOutcome.UNASSIGNED, event?.outcome)
        return ShiftStateStore.buildUnassignedOfferAction(
            offer = event!!.offer,
            shiftId = "shift_1",
            unassignedAtMs = event.resolvedAtMs,
            penalized = event.unassignPenalized ?: true,
            storeDwellSec = event.storeDwellSec,
        )
    }

    @Test
    fun autoDetectedUnassign_isSentAsPenalizedSoCompletionRateUpdates() {
        val action = autoDetectUnassign()
        assertEquals("unassigned", action.status)
        assertEquals("DoorDash", action.platform)
        // The web cockpit only counts native orders, recognized by this ID prefix
        assertTrue(action.id.startsWith("ord_nat_"))
    }

    @Test
    fun autoDetectedWorryFreeUnassign_isSentAsWorryFreeSoCompletionRateIsUnchanged() {
        val action = autoDetectUnassign("Worry-free unassign", "Continue")
        assertEquals("unassigned_worry_free", action.status)
        assertTrue(action.id.startsWith("ord_nat_"))
    }

    @Test
    fun offerStateTracker_canceledOrdersNeverLowerCompletionRate() {
        val screens = listOf(
            // DoorDash SafeDash sheet
            arrayOf(
                "SafeDash", "This order was canceled",
                "You won't be assigned to any of this customer's future orders on DoorDash. Learn more",
                "Earnings", "Half pay", "Ratings", "None impacted", "Got it",
            ),
            // DoorDash customer-issue screen
            arrayOf(
                "This order is being canceled due to a customer issue",
                "You will receive half pay for this order.",
                "Please leave the items with a store associate.",
            ),
            arrayOf("Delivery canceled"),
            arrayOf("This order was cancelled. You can keep dashing."),
        )
        for (screen in screens) {
            val tracker = newTracker()
            acceptWingstop(tracker)
            val event = readDoorDash(tracker, 2_300_000L, *screen)
            assertEquals(screen[0], OfferOutcome.UNASSIGNED, event?.outcome)
            assertEquals(screen[0], false, event?.unassignPenalized)
            assertNull(tracker.getActiveAcceptedOffer(GigPlatform.DOORDASH))
        }
    }

    @Test
    fun offerStateTracker_offlineInsightAndConfirmScreenDoNotUnassignByThemselves() {
        val tracker = newTracker()
        acceptWingstop(tracker)
        val screens = listOf(
            arrayOf(
                "Your insights", "Orders canceled when app was offline", "Why you\u2019re seeing this",
                "Orders were canceled when your Dasher app was offline during deliveries.", "Got it",
            ),
            CONFIRM_UNASSIGN_SCREEN,
        )
        screens.forEachIndexed { idx, screen ->
            assertNull(screen[0], readDoorDash(tracker, 2_060_000L + idx * 10_000L, *screen))
            assertNotNull(tracker.getActiveAcceptedOffer(GigPlatform.DOORDASH))
        }
    }

    @Test
    fun offerStateTracker_longWaitWorryFreeOptionIsNotPenalized() {
        for (label in listOf("Worry-free", "Worry\u2013free", "Worry\u2011free")) {
            val tracker = newTracker()
            acceptWingstop(tracker)
            assertNull(
                readDoorDash(
                    tracker, 2_600_000L,
                    "Order has long wait time", "Resolution options", "Wait for the order",
                    "$label unassign with no pay", "Your Completion Rate will not be affected.",
                    "Continue", "Contact support",
                ),
            )
            val event = readDoorDash(tracker, 2_605_000L, "Order unassigned")
            assertEquals(label, false, event?.unassignPenalized)
        }
    }

    @Test
    fun offerStateTracker_confirmUnassignThenSearchingIsUnassignedNotCompleted() {
        val tracker = newTracker()
        acceptWingstop(tracker)
        assertNull(readDoorDash(tracker, 2_600_000L, *CONFIRM_UNASSIGN_SCREEN))
        val event = readDoorDash(tracker, 2_610_000L, "Looking for offers")
        assertEquals(OfferOutcome.UNASSIGNED, event?.outcome)
        assertEquals(true, event?.unassignPenalized)
    }

    @Test
    fun offerStateTracker_exitingConfirmUnassignKeepsTheOrder() {
        val tracker = newTracker()
        acceptWingstop(tracker)
        readDoorDash(tracker, 2_600_000L, *CONFIRM_UNASSIGN_SCREEN)
        readDoorDash(tracker, 2_605_000L, "Arrived at store", "Wingstop")
        val event = readDoorDash(tracker, 2_640_000L, "Looking for offers")
        assertEquals(OfferOutcome.COMPLETED, event?.outcome)
    }

    @Test
    fun offerStateTracker_doorDashNoPayUnassignThatProtectsRatingIsNotPenalized() {
        val tracker = newTracker()
        acceptWingstop(tracker)
        assertNull(
            readDoorDash(
                tracker, 2_600_000L,
                "Order has long wait time", "Resolution options", "Select from the options below",
                "Unassign with no pay", "Your Completion Rate will not be affected.",
                "You won\u2019t receive merchant delay pay", "Unassign order",
            ),
        )
        val event = readDoorDash(tracker, 2_610_000L, "Looking for offers")
        assertEquals(OfferOutcome.UNASSIGNED, event?.outcome)
        assertEquals(false, event?.unassignPenalized)
    }

    @Test
    fun offerStateTracker_safetyUnassignIsNotPenalized() {
        val tracker = newTracker()
        acceptWingstop(tracker)
        val event = readDoorDash(
            tracker, 2_600_000L,
            "SafeDash", "You were unassigned from the order to keep you safe from verbal abuse in chat",
            "Your Dasher ratings, such as completion rate, will not be impacted.",
            "Your pay", "You\u2019ll receive half pay, which is $14.00.", "Got it",
        )
        assertEquals(OfferOutcome.UNASSIGNED, event?.outcome)
        assertEquals(false, event?.unassignPenalized)
    }

    @Test
    fun offerStateTracker_grubhubCannotDeliverThenTasksIsUnassignedNotCompleted() {
        val tracker = newTracker()
        fun read(atMs: Long, vararg texts: String) = tracker.onScreenRead(
            ScreenReadContext(
                packageName = GigPlatform.GRUBHUB.packageName,
                capturedAtMs = atMs,
                visibleTexts = texts.toList(),
            ),
            isShiftActive = true,
        )
        read(2_000_000L, "New offer", "Corner Cafe", "8 mi total", "$9.68", "Accept offer", "Reject offer")
        assertEquals(
            OfferOutcome.ACCEPTED,
            read(2_005_000L, "Restaurant", "Order", "Get order", "Leaving", "There's a problem")?.outcome,
        )
        assertNull(read(2_300_000L, "Why can't you deliver this order?", "Distance is too far", "My block has ended"))
        assertEquals(
            OfferOutcome.UNASSIGNED,
            read(2_310_000L, "Tasks", "Taking offers", "No upcoming tasks")?.outcome,
        )
    }

    private companion object {
        val CONFIRM_UNASSIGN_SCREEN = arrayOf(
            "Confirm your unassign", "You would be unassigning from:", "3 items",
            "I understand I will be unassigned from the current order.",
            "Please confirm before continuing.", "Confirm Unassign", "Exit",
        )
    }
}
