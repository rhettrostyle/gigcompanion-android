package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.CaptureSource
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

class DoorDashAndSparkParsersTest {

    private val doorDashParser = DoorDashParser()
    private val sparkParser = SparkParser()

    // --- DoorDash Tests ---

    @Test
    fun doorDashParsesRealisticNotificationAndIgnoresPromoNoise() {
        val offerNotif = NotificationPayload(
            packageName = "com.dd.driver",
            postedAtMs = 1_000L,
            title = "New Order: Outback Steakhouse",
            text = "Guaranteed $18.75 (incl. tips) · 4.3 mi · 22 min",
        )
        val parsed = doorDashParser.parseNotification(offerNotif)
        assertNotNull(parsed)
        assertEquals(GigPlatform.DOORDASH, parsed!!.platform)
        assertEquals(CaptureSource.NOTIFICATION, parsed.captureSource)
        assertEquals(18.75, parsed.payoutUsd!!, 0.001)
        assertEquals(4.3, parsed.miles!!, 0.001)
        assertEquals(22, parsed.estimatedMinutes)
        assertEquals("Outback Steakhouse", parsed.merchantName)
        assertEquals("Delivery", parsed.offerType)

        val promoNotif = NotificationPayload(
            packageName = "com.dd.driver",
            postedAtMs = 2_000L,
            title = "It's very busy in Alexandria!",
            text = "Tap Dash Now to earn extra peak pay.",
        )
        assertNull(doorDashParser.parseNotification(promoNotif))
    }

    @Test
    fun doorDashParsesOfferCardAndClassifiesAcceptedVsDeclinedTransitions() {
        val registry = OfferParserRegistry(listOf(doorDashParser))
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 45_000L)

        val offerCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "High-Paying Offer",
                "Guaranteed (incl. tips)",
                "$24.50",
                "Total may be higher",
                "Chick-fil-A",
                "5.1 mi",
                "19 min",
                "38s",
                "Accept",
                "Decline",
            ),
        )
        assertEquals(ScreenState.OFFER_CARD, doorDashParser.detectScreenState(offerCtx))
        val offer = doorDashParser.parseScreen(offerCtx)
        assertNotNull(offer)
        assertEquals(24.50, offer!!.payoutUsd!!, 0.001)
        assertEquals(5.1, offer.miles!!, 0.001)
        assertEquals(19, offer.estimatedMinutes)
        assertEquals("Chick-fil-A", offer.merchantName)
        assertEquals(38, offer.offerTimeoutSec)

        // Feed into tracker, then transition to active trip -> ACCEPTED
        assertNull(tracker.onScreenRead(offerCtx))
        val activeCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 18_000L,
            visibleTexts = listOf(
                "Chick-fil-A",
                "Pick up by 6:24 PM",
                "Directions",
                "Arrived at Store",
            ),
        )
        assertEquals(ScreenState.ACTIVE_TRIP, doorDashParser.detectScreenState(activeCtx))
        val accepted = tracker.onScreenRead(activeCtx)
        assertNotNull(accepted)
        assertEquals(OfferOutcome.ACCEPTED, accepted!!.outcome)

        // New offer followed by Looking for orders quickly -> DECLINED
        val secondOfferCtx = offerCtx.copy(
            capturedAtMs = 100_000L,
            visibleTexts = listOf("McDonald's", "$4.25", "7.8 mi", "25 min", "Accept", "Decline"),
        )
        assertNull(tracker.onScreenRead(secondOfferCtx))
        val idleCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 106_000L,
            visibleTexts = listOf("Looking for orders", "Hotspot · 2 min ago"),
        )
        assertEquals(ScreenState.IDLE_WAITING, doorDashParser.detectScreenState(idleCtx))
        val declined = tracker.onScreenRead(idleCtx)
        assertNotNull(declined)
        assertEquals(OfferOutcome.DECLINED, declined!!.outcome)
    }

    @Test
    fun doorDashExtractsGateCodeAndScrubsPiiFromDropoffNotes() {
        val dropoffCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 50_000L,
            visibleTexts = listOf(
                "Drop-off Instructions",
                "Leave at my door",
                "Bldg C rear porch. Gate code #4821. Call 318-555-0192 or test@example.com if locked.",
                "Complete Delivery Steps",
            ),
        )
        assertEquals(ScreenState.ACTIVE_TRIP, doorDashParser.detectScreenState(dropoffCtx))
        val parsed = doorDashParser.parseScreen(dropoffCtx)
        assertNotNull(parsed)
        assertEquals("#4821", parsed!!.gateCode)
        assertNotNull(parsed.deliveryNotes)
        assertTrue(parsed.deliveryNotes!!.contains("Bldg C rear porch"))
        assertFalse(parsed.deliveryNotes!!.contains("318-555-0192"))
        assertFalse(parsed.deliveryNotes!!.contains("test@example.com"))
    }

    @Test
    fun doorDashParsesPlatinumHiddenTipPlusAndStackedParenthesizedMilesFixture() {
        val stackedCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 60_000L,
            visibleTexts = listOf(
                "Platinum High-Paying Offer",
                "\$15.70+ incl. tips",
                "2 stops (6.3 mi) · 24 min",
                "Panda Express",
                "Accept",
                "Decline",
            ),
        )
        assertEquals(ScreenState.OFFER_CARD, doorDashParser.detectScreenState(stackedCtx))
        val parsed = doorDashParser.parseScreen(stackedCtx)
        assertNotNull(parsed)
        assertEquals(15.70, parsed!!.payoutUsd!!, 0.001)
        assertEquals(6.3, parsed.miles!!, 0.001)
        assertEquals(24, parsed.estimatedMinutes)
        assertEquals(2, parsed.stopCount)
        assertEquals("Panda Express", parsed.merchantName)
    }

    // --- Walmart Spark Tests ---

    @Test
    fun sparkIgnoresGenericNotificationAndParsesCurbsideOfferScreen() {
        val genericNotif = NotificationPayload(
            packageName = "com.walmart.sparkdriver",
            postedAtMs = 1_000L,
            title = "Spark Driver",
            text = "You have 1 new Round Robin offer to accept",
        )
        assertNull(sparkParser.parseNotification(genericNotif))

        val curbsideCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 5_000L,
            visibleTexts = listOf(
                "Just For You",
                "Curbside Pickup",
                "Walmart Supercenter #539",
                "Est. $28.40",
                "$18.40 base pay",
                "$10.00 unconfirmed tip",
                "3 stops",
                "6.4 miles",
                "42 min",
                "0:55",
                "Accept",
                "Reject",
            ),
        )
        assertEquals(ScreenState.OFFER_CARD, sparkParser.detectScreenState(curbsideCtx))
        val parsed = sparkParser.parseScreen(curbsideCtx)
        assertNotNull(parsed)
        assertEquals(GigPlatform.WALMART_SPARK, parsed!!.platform)
        assertEquals(SparkParser.OFFER_TYPE_CURBSIDE_PICKUP, parsed.offerType)
        assertEquals(28.40, parsed.payoutUsd!!, 0.001)
        assertEquals(6.4, parsed.miles!!, 0.001)
        assertEquals(42, parsed.estimatedMinutes)
        assertEquals(3, parsed.stopCount)
        assertEquals("Walmart Supercenter #539", parsed.merchantName)
        assertEquals(55, parsed.offerTimeoutSec)
    }

    @Test
    fun sparkClassifiesExpressShopShopAndDeliverAndGmBatch() {
        val expressCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Express Shop",
                "Walmart #539",
                "$22.00",
                "2.8 mi",
                "14 items",
                "1 stop",
                "Accept",
                "Reject",
            ),
        )
        val express = sparkParser.parseScreen(expressCtx)
        assertNotNull(express)
        assertEquals(SparkParser.OFFER_TYPE_EXPRESS_SHOP, express!!.offerType)
        assertEquals(22.0, express.payoutUsd!!, 0.001)
        assertEquals(14, express.itemCount)
        assertEquals(1, express.stopCount)

        val shopCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 20_000L,
            visibleTexts = listOf(
                "Shop & Deliver",
                "Walmart #539",
                "$31.50",
                "4.5 mi",
                "36 items",
                "2 stops",
                "55 min",
                "Accept",
                "Reject",
            ),
        )
        val shop = sparkParser.parseScreen(shopCtx)
        assertNotNull(shop)
        assertEquals(SparkParser.OFFER_TYPE_SHOP_AND_DELIVER, shop!!.offerType)
        assertEquals(31.50, shop.payoutUsd!!, 0.001)
        assertEquals(36, shop.itemCount)
        assertEquals(2, shop.stopCount)

        val batchCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 30_000L,
            visibleTexts = listOf(
                "General Merchandise",
                "Walmart #539",
                "$46.00",
                "24.5 miles",
                "12 stops",
                "1 hr 20 min",
                "Accept",
                "Reject",
            ),
        )
        val batch = sparkParser.parseScreen(batchCtx)
        assertNotNull(batch)
        assertEquals(SparkParser.OFFER_TYPE_GM_BATCH, batch!!.offerType)
        assertEquals(46.0, batch.payoutUsd!!, 0.001)
        assertEquals(24.5, batch.miles!!, 0.001)
        assertEquals(12, batch.stopCount)
        assertEquals(80, batch.estimatedMinutes)

        // Verify 4+ stop count classifies as GM/Batch even without explicit "General Merchandise" heading
        val gmdFallbackCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 40_000L,
            visibleTexts = listOf(
                "First Come, First Serve",
                "Walmart #539",
                "$39.25",
                "18.2 mi",
                "8 stops",
                "Accept",
                "Reject",
            ),
        )
        val gmdFallback = sparkParser.parseScreen(gmdFallbackCtx)
        assertNotNull(gmdFallback)
        assertEquals(SparkParser.OFFER_TYPE_GM_BATCH, gmdFallback!!.offerType)
        assertEquals(8, gmdFallback.stopCount)
        assertEquals(39.25, gmdFallback.payoutUsd!!, 0.001)
        assertEquals(18.2, gmdFallback.miles!!, 0.001)
    }

    @Test
    fun sparkTracksActiveTripGateCodeAndIdleTransitions() {
        val registry = OfferParserRegistry(listOf(sparkParser))
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 60_000L)

        val offerCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 1_000L,
            visibleTexts = listOf(
                "Curbside Pickup",
                "Walmart #539",
                "$21.00",
                "5.0 mi",
                "2 stops",
                "Accept",
                "Reject",
            ),
        )
        assertNull(tracker.onScreenRead(offerCtx))

        val activeTripCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 9_000L,
            visibleTexts = listOf(
                "Start Trip",
                "Walmart #539",
                "Parking Bay #7",
                "Customer Notes",
                "Keypad *7742# at north entrance. Side door by garage.",
            ),
        )
        assertEquals(ScreenState.ACTIVE_TRIP, sparkParser.detectScreenState(activeTripCtx))
        val activeParsed = sparkParser.parseScreen(activeTripCtx)
        assertNotNull(activeParsed)
        assertEquals("*7742#", activeParsed!!.gateCode)
        assertTrue(activeParsed.deliveryNotes!!.contains("Side door by garage"))

        val resolvedAccept = tracker.onScreenRead(activeTripCtx)
        assertNotNull(resolvedAccept)
        assertEquals(OfferOutcome.ACCEPTED, resolvedAccept!!.outcome)

        // Second offer times out back to Spark Now / Searching for offers
        val timedOutOfferCtx = offerCtx.copy(capturedAtMs = 100_000L)
        assertNull(tracker.onScreenRead(timedOutOfferCtx))
        val idleCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 165_000L,
            visibleTexts = listOf("Spark Now", "Searching for offers", "No offers available"),
        )
        assertEquals(ScreenState.IDLE_WAITING, sparkParser.detectScreenState(idleCtx))
        val resolvedTimeout = tracker.onScreenRead(idleCtx)
        assertNotNull(resolvedTimeout)
        assertEquals(OfferOutcome.TIMED_OUT, resolvedTimeout!!.outcome)
    }
}
