package app.thegigcompanion.capture

import app.thegigcompanion.android.location.PendingAcceptedOfferAction
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.capture.overlay.FloatingBubblePositionPolicy
import app.thegigcompanion.capture.overlay.FloatingOfferOverlayManager
import app.thegigcompanion.capture.parsers.DoorDashParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DoorDashOverlayAndOfferLoggingTest {

    @Test
    fun overlayYPosition_defaultsToSafeMidLowerZoneAndRespectsSavedDragOffset() {
        val screenHeightPx = 2400
        val density = 3.0f // 800dp tall phone

        // Default position (~48% of screen height = 1152px = 384dp):
        // well below top-right Decline (~40-130dp) and well above bottom Accept bar (>560dp).
        val defaultY = FloatingOfferOverlayManager.resolveOverlayYOffsetPx(
            savedYPx = null,
            screenHeightPx = screenHeightPx,
            density = density,
        )
        assertEquals(1152, defaultY)
        assertTrue("Default Y must stay >= 160dp below top Decline", defaultY >= (160f * density).toInt())
        assertTrue("Default Y must stay >= 240dp above bottom Accept", defaultY <= screenHeightPx - (240f * density).toInt())

        // Valid saved user drag offset is preserved verbatim
        val savedValid = FloatingOfferOverlayManager.resolveOverlayYOffsetPx(
            savedYPx = 920,
            screenHeightPx = screenHeightPx,
            density = density,
        )
        assertEquals(920, savedValid)

        // Unsafe saved offset near top Decline is clamped down to minY (160dp = 480px)
        val clampedTop = FloatingOfferOverlayManager.resolveOverlayYOffsetPx(
            savedYPx = 60,
            screenHeightPx = screenHeightPx,
            density = density,
        )
        assertEquals(480, clampedTop)

        // Unsafe saved offset near bottom Accept bar is clamped up to maxY (2400 - 720 = 1680px)
        val clampedBottom = FloatingOfferOverlayManager.resolveOverlayYOffsetPx(
            savedYPx = 2350,
            screenHeightPx = screenHeightPx,
            density = density,
        )
        assertEquals(1680, clampedBottom)
    }

    @Test
    fun overlayWidth_fillsPhonesAndIsCappedOnUnfoldedScreens() {
        val fullWidth = android.view.WindowManager.LayoutParams.MATCH_PARENT
        // 360dp and 412dp phones, and a narrow foldable cover screen
        assertEquals(fullWidth, FloatingOfferOverlayManager.resolveOverlayWidthPx(1080, 3.0f))
        assertEquals(fullWidth, FloatingOfferOverlayManager.resolveOverlayWidthPx(1236, 3.0f))
        assertEquals(fullWidth, FloatingOfferOverlayManager.resolveOverlayWidthPx(904, 2.625f))
        // Unfolded inner screen (~841dp wide)
        assertEquals(1155, FloatingOfferOverlayManager.resolveOverlayWidthPx(2208, 2.625f))
    }

    @Test
    fun overlayPositions_stayOnScreenAfterFolding() {
        val density = 2.625f
        val shorterScreenPx = 1840
        val cardY = FloatingOfferOverlayManager.resolveOverlayYOffsetPx(2200, shorterScreenPx, density)
        assertTrue(cardY <= shorterScreenPx - (240f * density).toInt())
        val bubbleY = FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(2200, shorterScreenPx, density)
        assertTrue(bubbleY + (FloatingBubblePositionPolicy.BUBBLE_SIZE_DP * density).toInt() < shorterScreenPx)
    }

    @Test
    fun doorDashNextScreenTransitions_detectAcceptedFromPickupSignals() {
        val registry = OfferParserRegistry(listOf(DoorDashParser()))
        val tracker = OfferStateTracker(registry = registry)

        val offerCtx = ScreenReadContext(
            packageName = "com.doordash.driverapp",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "$14.50",
                "3.6 mi",
                "Chick-fil-A",
                "Accept",
                "Decline",
            ),
        )
        val onOffer = tracker.onScreenRead(offerCtx, isShiftActive = true)
        assertEquals(null, onOffer)
        val pending = tracker.getPendingOffer(GigPlatform.DOORDASH)
        assertNotNull(pending)
        assertEquals(14.50, pending!!.payoutUsd!!, 0.001)

        // Next screen transitions to active pickup cues (Head to / Directions / Pick up by)
        val pickupCtx = ScreenReadContext(
            packageName = "com.doordash.driverapp",
            capturedAtMs = 13_500L,
            visibleTexts = listOf(
                "Head to Chick-fil-A",
                "Directions",
                "Pick up by 6:42 PM",
            ),
        )
        val resolved = tracker.onScreenRead(pickupCtx, isShiftActive = true)
        assertNotNull("Expected ACCEPTED resolution on pickup transition", resolved)
        assertEquals(OfferOutcome.ACCEPTED, resolved!!.outcome)
        assertEquals(14.50, resolved.offer.payoutUsd!!, 0.001)
        assertEquals(3.6, resolved.offer.miles!!, 0.001)
    }

    @Test
    fun doorDashNextScreenTransitions_detectDeclinedFromIdleDeclineConfirmAndNewOffer() {
        val registry = OfferParserRegistry(listOf(DoorDashParser()))
        val tracker = OfferStateTracker(registry = registry)

        // Case A: Offer -> Idle / Looking for offers / Pause orders -> DECLINED
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = 20_000L,
                visibleTexts = listOf("$4.25", "7.8 mi", "McDonald's", "Accept", "Decline"),
            ),
            isShiftActive = true,
        )
        val idleResolved = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = 23_000L,
                visibleTexts = listOf("Looking for offers", "Pause orders", "Dash Along the Way"),
            ),
            isShiftActive = true,
        )
        assertNotNull(idleResolved)
        assertEquals(OfferOutcome.DECLINED, idleResolved!!.outcome)
        assertEquals(4.25, idleResolved.offer.payoutUsd!!, 0.001)

        // Case B: Offer -> Decline confirmation dialog -> DECLINED
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = 30_000L,
                visibleTexts = listOf("$5.00", "6.2 mi", "Taco Bell", "Accept", "Decline"),
            ),
            isShiftActive = true,
        )
        val confirmDeclineResolved = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = 32_000L,
                visibleTexts = listOf(
                    "Are you sure you want to decline?",
                    "Your acceptance rate will drop to 71%",
                    "Decline",
                ),
            ),
            isShiftActive = true,
        )
        assertNotNull(confirmDeclineResolved)
        assertEquals(OfferOutcome.DECLINED, confirmDeclineResolved!!.outcome)
        assertEquals(5.00, confirmDeclineResolved.offer.payoutUsd!!, 0.001)

        // Case C: Offer 1 replaced directly by brand-new Offer 2 -> Offer 1 DECLINED, Offer 2 pending
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = 40_000L,
                visibleTexts = listOf("$4.50", "8.1 mi", "Wendy's", "Accept", "Decline"),
            ),
            isShiftActive = true,
        )
        val replacedResolved = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = 44_000L,
                visibleTexts = listOf("$15.75", "3.2 mi", "Chipotle", "Accept", "Decline"),
            ),
            isShiftActive = true,
        )
        assertNotNull("Previous offer should resolve as DECLINED when replaced by a brand-new offer", replacedResolved)
        assertEquals(OfferOutcome.DECLINED, replacedResolved!!.outcome)
        assertEquals(4.50, replacedResolved.offer.payoutUsd!!, 0.001)

        val newPending = tracker.getPendingOffer(GigPlatform.DOORDASH)
        assertNotNull("New replacement offer must remain pending", newPending)
        assertEquals(15.75, newPending!!.payoutUsd!!, 0.001)
    }

    @Test
    fun shiftStateStoreHelpers_commitAcceptedToActiveShiftAndLogDeclinedWithoutInflatingEarnings() {
        val shiftStartMs = 1_766_000_000_000L
        val nowMs = shiftStartMs + 30 * 60_000L // 30 minutes into shift

        val baseSnapshot = ShiftSnapshot(
            isActive = true,
            shiftId = "shift_dd_live_1",
            platform = "DoorDash",
            startedAtMs = shiftStartMs,
            totalMiles = 2.0,
            earningsUsd = 0.0,
            netPerHourUsd = 0.0,
            acceptedOrders = 0,
            declinedOrders = 0,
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

        val declinedOffer = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = nowMs - 60_000L,
            payoutUsd = 4.25,
            miles = 7.8,
            estimatedMinutes = 24,
            merchantName = "McDonald's",
        )
        val afterDecline = ShiftStateStore.applyDeclinedOfferToSnapshot(
            baseSnapshot,
            declinedOffer,
            nowMs - 60_000L,
        )
        assertEquals("shift_dd_live_1", afterDecline.shiftId)
        assertEquals(1, afterDecline.declinedOrders)
        assertEquals(0, afterDecline.acceptedOrders)
        assertEquals(0.0, afterDecline.earningsUsd, 0.001)
        assertEquals(0.0, afterDecline.netPerHourUsd, 0.001)

        val acceptedOffer = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = nowMs,
            payoutUsd = 16.50,
            miles = 4.1,
            estimatedMinutes = 20,
            merchantName = "Panera Bread",
        )
        val afterAccept = ShiftStateStore.applyAcceptedOfferToSnapshot(afterDecline, acceptedOffer, nowMs)
        assertEquals("shift_dd_live_1", afterAccept.shiftId)
        assertEquals(1, afterAccept.acceptedOrders)
        assertEquals(1, afterAccept.declinedOrders)
        assertEquals(16.50, afterAccept.earningsUsd, 0.001)
        assertEquals(33.0, afterAccept.netPerHourUsd, 0.1)
    }

    @Test
    fun bridgeFragmentBuilder_serializesAcceptedAndDeclinedAndStripsStaleShiftParams() {
        // Stripping managed shift params preserves unrelated GPS params while allowing fresh pending offers
        val stripped = GigCompanionBridge.stripManagedShiftFragmentParams(
            "gc_lat=31.311200&gc_lng=-92.445100&gc_acc=12&gc_ts=12345&gc_shift_active=1&gc_shift_id=stale_shift&gc_src=native_twa",
        )
        assertEquals("gc_lat=31.311200&gc_lng=-92.445100&gc_acc=12&gc_ts=12345", stripped)
        assertFalse(stripped.contains("gc_shift_active="))

        val snap = ShiftSnapshot(
            isActive = true,
            shiftId = "shift_dd_live_1",
            platform = "DoorDash",
            startedAtMs = 1_766_000_000_000L,
            totalMiles = 6.5,
            earningsUsd = 16.50,
            netPerHourUsd = 33.0,
            acceptedOrders = 1,
            declinedOrders = 1,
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
        val fragment = GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = snap,
            backgroundGpsRunning = true,
            pendingAcceptedOffers = listOf(
                PendingAcceptedOfferAction(
                    id = "ord_nat_acc_1",
                    shiftId = "shift_dd_live_1",
                    platform = "DoorDash",
                    payoutUsd = 16.50,
                    miles = 4.1,
                    estimatedMinutes = 20,
                    merchantName = "Panera Bread",
                    acceptedAtMs = 1_766_001_000_000L,
                    status = "accepted",
                ),
                PendingAcceptedOfferAction(
                    id = "ord_nat_dec_1",
                    shiftId = "shift_dd_live_1",
                    platform = "DoorDash",
                    payoutUsd = 4.25,
                    miles = 7.8,
                    estimatedMinutes = 24,
                    merchantName = "McDonald's",
                    acceptedAtMs = 1_766_000_500_000L,
                    status = "declined",
                ),
            ),
        )
        assertTrue(fragment.contains("gc_pending_offers="))
        assertTrue(fragment.contains("accepted"))
        assertTrue(fragment.contains("declined"))
        assertTrue(fragment.contains("Panera"))
        assertTrue(fragment.contains("McDonald"))
    }
}
