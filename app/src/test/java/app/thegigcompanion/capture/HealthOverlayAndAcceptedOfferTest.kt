package app.thegigcompanion.capture

import app.thegigcompanion.android.location.PendingAcceptedOfferAction
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.capture.overlay.OfferOverlayMapper
import app.thegigcompanion.capture.overlay.OverlayUpdateAction
import app.thegigcompanion.capture.parsers.DoorDashParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthOverlayAndAcceptedOfferTest {

    @Test
    fun healthEvaluator_hidesIndicatorWhenHealthyAndShowsSingleWarningWhenBroken() {
        // All healthy -> null (indicator completely hidden)
        val healthy = CaptureHealthSnapshot(
            accessibilityEnabled = true,
            notificationListenerEnabled = true,
            preciseLocationGranted = true,
            backgroundGpsRunning = true,
            isShiftActive = true,
        )
        assertNull(CaptureHealthEvaluator.evaluate(healthy))

        // Precise location off takes top priority
        val noFineLoc = CaptureHealthEvaluator.evaluate(
            healthy.copy(preciseLocationGranted = false, accessibilityEnabled = false),
        )
        assertNotNull(noFineLoc)
        assertEquals(BrokenHealthGate.PRECISE_LOCATION, noFineLoc!!.gate)
        assertTrue(noFineLoc.message.contains("Precise Location is Off"))
        assertEquals(2, noFineLoc.brokenCount)

        // Accessibility off only
        val noA11y = CaptureHealthEvaluator.evaluate(
            healthy.copy(accessibilityEnabled = false),
        )
        assertNotNull(noA11y)
        assertEquals(BrokenHealthGate.ACCESSIBILITY, noA11y!!.gate)
        assertTrue(noA11y.message.contains("Accessibility is Off"))
        assertEquals(1, noA11y.brokenCount)

        // Notification Listener off only
        val noNotif = CaptureHealthEvaluator.evaluate(
            healthy.copy(notificationListenerEnabled = false),
        )
        assertNotNull(noNotif)
        assertEquals(BrokenHealthGate.NOTIFICATION_LISTENER, noNotif!!.gate)
        assertTrue(noNotif.message.contains("Notifications Off"))

        // Active shift but Background GPS off
        val noBgGps = CaptureHealthEvaluator.evaluate(
            healthy.copy(backgroundGpsRunning = false),
        )
        assertNotNull(noBgGps)
        assertEquals(BrokenHealthGate.SHIFT_SYNC, noBgGps!!.gate)
    }

    @Test
    fun overlayStableKeyAndUpdateAction_preventFlashingOnCountdownTicks() {
        val tick38 = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = 1_000L,
            payoutUsd = 14.50,
            miles = 3.6,
            estimatedMinutes = 19,
            merchantName = null, // First frame before merchant resolves
            offerTimeoutSec = 38,
        )
        val tick37Same = tick38.copy(capturedAtMs = 2_000L, offerTimeoutSec = 37)
        val tick36Enriched = tick38.copy(
            capturedAtMs = 3_000L,
            offerTimeoutSec = 36,
            merchantName = "Chipotle",
        )
        val differentOffer = tick38.copy(capturedAtMs = 4_000L, payoutUsd = 18.25, miles = 4.2)

        assertEquals(
            OfferOverlayMapper.buildStableOfferKey(tick38),
            OfferOverlayMapper.buildStableOfferKey(tick37Same),
        )
        assertEquals(
            OfferOverlayMapper.buildStableOfferKey(tick38),
            OfferOverlayMapper.buildStableOfferKey(tick36Enriched),
        )
        assertFalse(
            OfferOverlayMapper.buildStableOfferKey(tick38) ==
                OfferOverlayMapper.buildStableOfferKey(differentOffer),
        )

        val state38 = OfferOverlayMapper.toOverlayState(tick38, OfferEvaluator.evaluate(tick38)!!)
        val state37 = OfferOverlayMapper.toOverlayState(tick37Same, OfferEvaluator.evaluate(tick37Same)!!)
        val state36Enriched = OfferOverlayMapper.toOverlayState(
            tick36Enriched,
            OfferEvaluator.evaluate(tick36Enriched)!!,
        )
        val stateDiff = OfferOverlayMapper.toOverlayState(
            differentOffer,
            OfferEvaluator.evaluate(differentOffer)!!,
        )

        // First draw -> ADD_NEW
        assertEquals(
            OverlayUpdateAction.ADD_NEW,
            OfferOverlayMapper.resolveUpdateAction(false, null, state38),
        )
        // Countdown tick with identical fields -> NO_OP_KEEP_VISIBLE (zero View/Drawable churn!)
        assertEquals(
            OverlayUpdateAction.NO_OP_KEEP_VISIBLE,
            OfferOverlayMapper.resolveUpdateAction(true, state38, state37),
        )
        // Newly populated merchant field -> UPDATE_IN_PLACE (never removes/re-adds WindowManager view!)
        assertEquals(
            OverlayUpdateAction.UPDATE_IN_PLACE,
            OfferOverlayMapper.resolveUpdateAction(true, state38, state36Enriched),
        )
        // Subsequent tick after enriched -> NO_OP_KEEP_VISIBLE
        assertEquals(
            OverlayUpdateAction.NO_OP_KEEP_VISIBLE,
            OfferOverlayMapper.resolveUpdateAction(true, state36Enriched, state36Enriched),
        )
        // Different offer -> ADD_NEW
        assertEquals(
            OverlayUpdateAction.ADD_NEW,
            OfferOverlayMapper.resolveUpdateAction(true, state36Enriched, stateDiff),
        )
    }

    @Test
    fun accessibilityEventDebouncer_throttlesRapidContentBurstsButPassesWindowStateChanges() {
        val debouncer = AccessibilityEventDebouncer(debounceWindowMs = 300L)
        val pkg = "com.doordash.driverapp"

        assertTrue(debouncer.shouldProcess(pkg, isContentChangeBurstEvent = true, nowMs = 1_000L))
        assertFalse(debouncer.shouldProcess(pkg, isContentChangeBurstEvent = true, nowMs = 1_120L))
        assertFalse(debouncer.shouldProcess(pkg, isContentChangeBurstEvent = true, nowMs = 1_299L))
        assertTrue(debouncer.shouldProcess(pkg, isContentChangeBurstEvent = true, nowMs = 1_300L))

        // Structural TYPE_WINDOW_STATE_CHANGED passes immediately even 50ms later
        assertTrue(debouncer.shouldProcess(pkg, isContentChangeBurstEvent = false, nowMs = 1_350L))
    }

    @Test
    fun offerStateTracker_preservesPendingOfferAcrossPartialRedrawsAndLogsAccepted() {
        val registry = OfferParserRegistry(listOf(DoorDashParser()))
        val tracker = OfferStateTracker(registry = registry)

        // 1. Full valid DoorDash offer arrives
        val fullOffer = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = 10_000L,
            payoutUsd = 16.50,
            miles = 4.1,
            estimatedMinutes = 20,
            merchantName = "Panera Bread",
            gateCode = "#1234",
        )
        tracker.recordOffer(fullOffer)

        // 2. Partial/re-rendered screen read arrives right before user taps Accept (missing payout & merchant!)
        val partialRedraw = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = 11_000L,
            payoutUsd = null,
            miles = 4.1,
            estimatedMinutes = null,
            merchantName = null,
        )
        tracker.recordOffer(partialRedraw)

        val stillPending = tracker.getPendingOffer(GigPlatform.DOORDASH)
        assertNotNull(stillPending)
        assertEquals(16.50, stillPending!!.payoutUsd!!, 0.001)
        assertEquals(4.1, stillPending.miles!!, 0.001)
        assertEquals("Panera Bread", stillPending.merchantName)
        assertEquals("#1234", stillPending.gateCode)

        // 3. Even if a transient 1-frame IDLE_WAITING flashes 1s before ACTIVE_TRIP loads,
        //    the accepted transition recovers and resolves OfferOutcome.ACCEPTED cleanly!
        tracker.onStateTransition(GigPlatform.DOORDASH, ScreenState.IDLE_WAITING, observedAtMs = 11_500L)
        val acceptedEvent = tracker.onStateTransition(
            GigPlatform.DOORDASH,
            ScreenState.ACTIVE_TRIP,
            observedAtMs = 12_500L,
        )
        assertNotNull(acceptedEvent)
        assertEquals(OfferOutcome.ACCEPTED, acceptedEvent!!.outcome)
        assertEquals(16.50, acceptedEvent.offer.payoutUsd!!, 0.001)
        assertEquals("Panera Bread", acceptedEvent.offer.merchantName)

        // 4. Bridge serialization carries health flags & pending accepted offers cleanly
        val snap = ShiftSnapshot(
            isActive = true,
            shiftId = "shift_live_77",
            platform = "DoorDash",
            startedAtMs = 1_766_000_000_000L,
            totalMiles = 8.4,
            earningsUsd = 16.50,
            netPerHourUsd = 33.0,
            acceptedOrders = 1,
            lastLat = 31.31,
            lastLng = -92.44,
            lastGeohash = "9vqu123",
            lastFixAtMs = 1_766_001_000_000L,
            fixCount = 5,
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
                    id = "ord_nat_1",
                    shiftId = "shift_live_77",
                    platform = "DoorDash",
                    payoutUsd = 16.50,
                    miles = 4.1,
                    estimatedMinutes = 20,
                    merchantName = "Panera Bread",
                    acceptedAtMs = 12_500L,
                ),
            ),
            health = CaptureHealthSnapshot(
                accessibilityEnabled = false,
                notificationListenerEnabled = true,
                preciseLocationGranted = true,
                backgroundGpsRunning = true,
                isShiftActive = true,
            ),
        )
        assertTrue(fragment.contains("gc_health_a11y=0"))
        assertTrue(fragment.contains("gc_health_notif=1"))
        assertTrue(fragment.contains("gc_health_fine_loc=1"))
        assertTrue(fragment.contains("gc_pending_offers="))
        assertTrue(fragment.contains("Panera"))
    }
}
