package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.CompletionGpsTrigger
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.NotificationPayload
import app.thegigcompanion.capture.OfferOutcome
import app.thegigcompanion.capture.OfferParserRegistry
import app.thegigcompanion.capture.OfferStateTracker
import app.thegigcompanion.capture.ScreenReadContext
import app.thegigcompanion.capture.ScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UberInstacartGrubhubParsersTest {

    private val uberParser = UberEatsParser()
    private val instacartParser = InstacartParser()
    private val grubhubParser = GrubhubParser()

    // --- Uber Eats Tests ---

    @Test
    fun uberEatsParsesStackedOfferAndTracksAcceptedAndDeclinedOutcomes() {
        val registry = OfferParserRegistry(listOf(uberParser))
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 30_000L)

        val stackedOffer = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 1_000L,
            visibleTexts = listOf(
                "Delivery (2)",
                "\$21.45",
                "Includes expected tip",
                "34 mins (7.8 mi) total",
                "Raising Cane's",
                "Accept",
            ),
        )
        assertEquals(ScreenState.OFFER_CARD, uberParser.detectScreenState(stackedOffer))
        val parsed = uberParser.parseScreen(stackedOffer)
        assertNotNull(parsed)
        assertEquals(GigPlatform.UBER_EATS, parsed!!.platform)
        assertEquals(21.45, parsed.payoutUsd!!, 0.001)
        assertEquals(7.8, parsed.miles!!, 0.001)
        assertEquals(34, parsed.estimatedMinutes)
        assertEquals(2, parsed.stopCount)
        assertEquals("Stacked Delivery", parsed.offerType)
        assertEquals("Raising Cane's", parsed.merchantName)

        assertNull(tracker.onScreenRead(stackedOffer))
        val activeTrip = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 8_000L,
            visibleTexts = listOf("Start delivery", "Leave at door", "Gate code #9910"),
        )
        assertEquals(ScreenState.ACTIVE_TRIP, uberParser.detectScreenState(activeTrip))
        val accepted = tracker.onScreenRead(activeTrip)
        assertEquals(OfferOutcome.ACCEPTED, accepted?.outcome)

        // Declined second offer
        val lowOffer = stackedOffer.copy(
            capturedAtMs = 50_000L,
            visibleTexts = listOf("Delivery", "\$3.50", "5.2 mi", "19 min", "Accept"),
        )
        assertNull(tracker.onScreenRead(lowOffer))
        val idle = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 55_000L,
            visibleTexts = listOf("You're online", "Finding trips"),
        )
        assertEquals(ScreenState.IDLE_WAITING, uberParser.detectScreenState(idle))
        assertEquals(OfferOutcome.DECLINED, tracker.onScreenRead(idle)?.outcome)
    }

    // --- Instacart Tests ---

    @Test
    fun instacartParsesBatchPayPlusTipItemsStoreAndCompletionCues() {
        val batchOffer = ScreenReadContext(
            packageName = "com.instacart.client.shopper",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Available Batches",
                "Costco",
                "Batch pay \$11.40",
                "Tip \$18.60",
                "2 shop and deliver",
                "28 items (34 units)",
                "6.2 mi",
                "48 min",
                "Accept",
            ),
        )
        assertEquals(ScreenState.OFFER_CARD, instacartParser.detectScreenState(batchOffer))
        val parsed = instacartParser.parseScreen(batchOffer)
        assertNotNull(parsed)
        assertEquals(GigPlatform.INSTACART, parsed!!.platform)
        assertEquals(30.00, parsed.payoutUsd!!, 0.001)
        assertEquals(6.2, parsed.miles!!, 0.001)
        assertEquals(28, parsed.itemCount)
        assertEquals(2, parsed.stopCount)
        assertEquals("Costco", parsed.merchantName)
        assertEquals("Multi-Order Shop & Deliver", parsed.offerType)

        // Completion cue fires silent GPS trigger ONLY when isShiftActive == true
        val trigger = CompletionGpsTrigger()
        val dropoffCompleteCtx = ScreenReadContext(
            packageName = "com.instacart.client.shopper",
            capturedAtMs = 90_000L,
            visibleTexts = listOf(
                "Delivery instructions",
                "Leave at door · Call box #305 · text 555-123-4567",
                "Take a photo",
                "Complete delivery",
            ),
        )
        assertEquals(ScreenState.ACTIVE_TRIP, instacartParser.detectScreenState(dropoffCompleteCtx))
        val activeParsed = instacartParser.parseScreen(dropoffCompleteCtx)
        assertNotNull(activeParsed)
        assertEquals("#305", activeParsed!!.gateCode)
        assertFalse(activeParsed.deliveryNotes!!.contains("555-123-4567"))

        assertNull(trigger.shouldRequestCompletionGps(dropoffCompleteCtx, isShiftActive = false))
        assertEquals(
            GigPlatform.INSTACART,
            trigger.shouldRequestCompletionGps(dropoffCompleteCtx, isShiftActive = true),
        )
    }

    // --- Grubhub Tests ---

    @Test
    fun grubhubParsesNotificationOfferCardAndOutcomeTransitions() {
        val registry = OfferParserRegistry(listOf(grubhubParser))
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 45_000L)

        val notif = NotificationPayload(
            packageName = "com.grubhub.driver",
            postedAtMs = 5_000L,
            title = "New Offer",
            text = "Panera Bread · \$16.25 · 4.1 mi · 21 min",
        )
        val fromNotif = grubhubParser.parseNotification(notif)
        assertNotNull(fromNotif)
        assertEquals(16.25, fromNotif!!.payoutUsd!!, 0.001)
        assertEquals(4.1, fromNotif.miles!!, 0.001)
        assertEquals(21, fromNotif.estimatedMinutes)

        val offerCtx = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 6_000L,
            visibleTexts = listOf(
                "New Offer",
                "Panera Bread",
                "\$16.25",
                "Includes tip",
                "4.1 mi",
                "21 min",
                "Accept Offer",
                "Reject Offer",
            ),
        )
        assertEquals(ScreenState.OFFER_CARD, grubhubParser.detectScreenState(offerCtx))
        val parsed = grubhubParser.parseScreen(offerCtx)
        assertNotNull(parsed)
        assertEquals("Panera Bread", parsed!!.merchantName)
        assertEquals(16.25, parsed.payoutUsd!!, 0.001)
        assertEquals(4.1, parsed.miles!!, 0.001)
        assertEquals(21, parsed.estimatedMinutes)

        assertNull(tracker.onScreenRead(offerCtx))
        val activeCtx = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 12_000L,
            visibleTexts = listOf("Arrived at restaurant", "Got order", "Panera Bread"),
        )
        assertEquals(ScreenState.ACTIVE_TRIP, grubhubParser.detectScreenState(activeCtx))
        assertEquals(OfferOutcome.ACCEPTED, tracker.onScreenRead(activeCtx)?.outcome)

        // Timed out offer returning to Taking offers
        val secondOffer = offerCtx.copy(capturedAtMs = 100_000L)
        assertNull(tracker.onScreenRead(secondOffer))
        val idleCtx = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 150_000L,
            visibleTexts = listOf("Taking offers", "Available"),
        )
        assertEquals(ScreenState.IDLE_WAITING, grubhubParser.detectScreenState(idleCtx))
        assertEquals(OfferOutcome.TIMED_OUT, tracker.onScreenRead(idleCtx)?.outcome)
        assertTrue(GigPlatform.isAllowed("com.grubhub.driver"))
    }
}
