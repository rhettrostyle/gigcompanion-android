package app.thegigcompanion.capture.parsers

import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OfferOutcome
import app.thegigcompanion.capture.OfferParserRegistry
import app.thegigcompanion.capture.OfferStateTracker
import app.thegigcompanion.capture.OrderCompletionParserRegistry
import app.thegigcompanion.capture.OrderCompletionSummary
import app.thegigcompanion.capture.ScreenReadContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiPlatformOrderCompletionParsersTest {

    private val completionRegistry = OrderCompletionParserRegistry.defaultRegistry()
    private val uberParser = UberEatsCompletionParser()
    private val instacartParser = InstacartCompletionParser()
    private val sparkParser = SparkCompletionParser()
    private val grubhubParser = GrubhubCompletionParser()

    // -------------------------------------------------------------------------
    // 1. Registry & Manifest Package ID Alignment
    // -------------------------------------------------------------------------

    @Test
    fun defaultRegistryRegistersAllFiveSupportedPlatformsAndPackageAliases() {
        assertEquals(
            setOf(
                GigPlatform.DOORDASH,
                GigPlatform.UBER_EATS,
                GigPlatform.INSTACART,
                GigPlatform.WALMART_SPARK,
                GigPlatform.GRUBHUB,
            ),
            completionRegistry.registeredPlatforms(),
        )
        assertNotNull(completionRegistry.parserForPackage("com.dd.driver"))
        assertNotNull(completionRegistry.parserForPackage("com.doordash.driverapp"))
        assertNotNull(completionRegistry.parserForPackage("com.ubercab.driver"))
        assertNotNull(completionRegistry.parserForPackage("com.instacart.shopper"))
        assertNotNull(completionRegistry.parserForPackage("com.instacart.client.shopper"))
        assertNotNull(completionRegistry.parserForPackage("com.walmart.sparkdriver"))
        assertNotNull(completionRegistry.parserForPackage("com.grubhub.driver"))
        assertNull(completionRegistry.parserForPackage("com.example.unknown"))
    }

    // -------------------------------------------------------------------------
    // 2. Uber Eats / Uber Driver (`com.ubercab.driver`)
    // -------------------------------------------------------------------------

    @Test
    fun uberEatsParsesSingleTippedNoTipStackedAndLabelVariations() {
        val tippedCtx = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 100_000L,
            visibleTexts = listOf(
                "Delivery Completed",
                "Your earnings",
                "$14.75",
                "Base fare",
                "$4.75",
                "Customer tip",
                "$10.00",
                "Distance",
                "4.3 mi",
                "Duration",
                "24m 15s",
                "Done",
            ),
        )

        // Strictly gated behind isShiftActive == true
        assertNull(uberParser.parse(tippedCtx, isShiftActive = false))

        val tipped = completionRegistry.parse(tippedCtx, isShiftActive = true)
        assertNotNull(tipped)
        assertEquals("Uber Eats", tipped!!.platform)
        assertEquals(GigPlatform.UBER_EATS, tipped.gigPlatform)
        assertEquals(14.75, tipped.payoutUsd!!, 0.001)
        assertEquals(4.75, tipped.basePayUsd!!, 0.001)
        assertEquals(10.00, tipped.tipUsd!!, 0.001)
        assertEquals(4.3, tipped.distanceMiles!!, 0.001)
        assertEquals(24, tipped.durationMinutes)
        assertEquals(1, tipped.orderCount)
        assertEquals(100_000L, tipped.capturedAtMs)

        // Pending / missing tip (no tip dollar value yet, ignores "1 hour" tip-adjust notice)
        val noTipCtx = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 120_000L,
            visibleTexts = listOf(
                "  Trip   Details  ",
                "You earned",
                "$ 6.25",
                "Net fare",
                "$6.25",
                "Customers have up to 1 hour to adjust tip after delivery",
                "19 min",
            ),
        )
        val noTip = uberParser.parse(noTipCtx, isShiftActive = true)
        assertNotNull(noTip)
        assertEquals(6.25, noTip!!.payoutUsd!!, 0.001)
        assertEquals(6.25, noTip.basePayUsd!!, 0.001)
        assertNull(noTip.tipUsd)
        assertNull(noTip.distanceMiles) // Missing optional distance handled gracefully
        assertEquals(19, noTip.durationMinutes)
        assertEquals(1, noTip.orderCount)

        // Stacked 2-delivery completion with explicit $0.00 tip
        val stackedCtx = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 140_000L,
            visibleTexts = listOf(
                "Deliveries Completed",
                "2 deliveries",
                "$18.40",
                "Total earned",
                "Fare",
                "$18.40",
                "Tip",
                "$0.00",
                "7.8 miles",
                "36 min",
            ),
        )
        val stacked = uberParser.parse(stackedCtx, isShiftActive = true)
        assertNotNull(stacked)
        assertEquals(18.40, stacked!!.payoutUsd!!, 0.001)
        assertEquals(0.0, stacked.tipUsd!!, 0.001)
        assertEquals(7.8, stacked.distanceMiles!!, 0.001)
        assertEquals(36, stacked.durationMinutes)
        assertEquals(2, stacked.orderCount)
    }

    @Test
    fun uberEatsRejectsOfferCardsActiveRoutesEarningsListsAndMalformedNodes() {
        val incomingOffer = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Delivery (2)",
                "$14.50",
                "Incl. expected tip",
                "4.1 mi",
                "25 min",
                "Accept",
            ),
        )
        assertNull(uberParser.parse(incomingOffer, isShiftActive = true))

        val activeRoute = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Delivery Completed",
                "Confirm Pickup",
                "Navigate",
                "Pick up at Panda Express",
                "$9.50",
            ),
        )
        assertNull(uberParser.parse(activeRoute, isShiftActive = true))

        val earningsOverview = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Trip Details",
                "This Week",
                "Your earnings",
                "$412.50",
                "Cash Out",
                "See all trips",
            ),
        )
        assertNull(uberParser.parse(earningsOverview, isShiftActive = true))

        val malformed = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf("Delivery Completed", "Your earnings", "\$abc", "   "),
        )
        assertNull(uberParser.parse(malformed, isShiftActive = true))
        assertNull(
            uberParser.parse(
                ScreenReadContext("com.ubercab.driver", 10_000L, visibleTexts = emptyList()),
                isShiftActive = true,
            ),
        )
    }

    // -------------------------------------------------------------------------
    // 3. Instacart Shopper (`com.instacart.shopper` & `com.instacart.client.shopper`)
    // -------------------------------------------------------------------------

    @Test
    fun instacartParsesSingleTippedNoTipAndMultiOrderBatchAcrossBothPackageIds() {
        val singleCtx = ScreenReadContext(
            packageName = "com.instacart.shopper",
            capturedAtMs = 200_000L,
            visibleTexts = listOf(
                "Batch Complete",
                "Total earnings",
                "$31.40",
                "Batch pay",
                "$11.40",
                "Customer tip",
                "$20.00",
                "Delivery distance",
                "6.2 mi",
                "Active time",
                "48 min",
                "Back to dashboard",
            ),
        )
        assertNull(instacartParser.parse(singleCtx, isShiftActive = false))
        val single = completionRegistry.parse(singleCtx, isShiftActive = true)
        assertNotNull(single)
        assertEquals("Instacart", single!!.platform)
        assertEquals(GigPlatform.INSTACART, single.gigPlatform)
        assertEquals(31.40, single.payoutUsd!!, 0.001)
        assertEquals(11.40, single.basePayUsd!!, 0.001)
        assertEquals(20.00, single.tipUsd!!, 0.001)
        assertEquals(6.2, single.distanceMiles!!, 0.001)
        assertEquals(48, single.durationMinutes)
        assertEquals(1, single.orderCount)

        // Legacy package ID + no-tip batch (sums batch pay when no headline total is present)
        val noTipLegacyCtx = ScreenReadContext(
            packageName = "com.instacart.client.shopper",
            capturedAtMs = 220_000L,
            visibleTexts = listOf(
                "Thanks for shopping!",
                "Batch pay",
                "$14.50",
                "Customer tip",
                "$0.00",
                "Customers have 2 hours to adjust tips",
            ),
        )
        val noTip = instacartParser.parse(noTipLegacyCtx, isShiftActive = true)
        assertNotNull(noTip)
        assertEquals(14.50, noTip!!.payoutUsd!!, 0.001)
        assertEquals(14.50, noTip.basePayUsd!!, 0.001)
        assertEquals(0.0, noTip.tipUsd!!, 0.001)
        assertNull(noTip.distanceMiles)
        assertNull(noTip.durationMinutes) // Must NOT grab "2 hours" from tip adjustment notice

        // Stacked 3-order batch with hour+minute duration
        val tripleCtx = ScreenReadContext(
            packageName = "com.instacart.shopper",
            capturedAtMs = 240_000L,
            visibleTexts = listOf(
                "Batch Summary",
                "3-order batch",
                "Batch earnings",
                "$54.80",
                "Batch pay",
                "$16.80",
                "Pending tips",
                "$38.00",
                "11.4 miles",
                "1 hr 15 min",
            ),
        )
        val triple = instacartParser.parse(tripleCtx, isShiftActive = true)
        assertNotNull(triple)
        assertEquals(54.80, triple!!.payoutUsd!!, 0.001)
        assertEquals(16.80, triple.basePayUsd!!, 0.001)
        assertEquals(38.00, triple.tipUsd!!, 0.001)
        assertEquals(11.4, triple.distanceMiles!!, 0.001)
        assertEquals(75, triple.durationMinutes)
        assertEquals(3, triple.orderCount)
    }

    @Test
    fun instacartRejectsOfferCardsActiveShoppingEarningsOverviewAndMalformedText() {
        val batchOffer = ScreenReadContext(
            packageName = "com.instacart.shopper",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Available Batches",
                "$28.50",
                "Batch pay $12.50 + Tip $16.00",
                "32 items",
                "5.1 mi",
                "Accept Batch",
                "Hide Batch",
            ),
        )
        assertNull(instacartParser.parse(batchOffer, isShiftActive = true))

        val activeShopping = ScreenReadContext(
            packageName = "com.instacart.shopper",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Batch Summary",
                "Batch pay $12.50",
                "Start Shopping",
                "Go to Checkout",
            ),
        )
        assertNull(instacartParser.parse(activeShopping, isShiftActive = true))

        val earningsList = ScreenReadContext(
            packageName = "com.instacart.shopper",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Batch Summary",
                "Weekly Summary",
                "Total earnings",
                "$684.20",
                "Payout History",
            ),
        )
        assertNull(instacartParser.parse(earningsList, isShiftActive = true))

        val malformed = ScreenReadContext(
            packageName = "com.instacart.shopper",
            capturedAtMs = 10_000L,
            visibleTexts = listOf("Batch Complete", "Total earnings", "--"),
        )
        assertNull(instacartParser.parse(malformed, isShiftActive = true))
    }

    // -------------------------------------------------------------------------
    // 4. Walmart Spark Driver (`com.walmart.sparkdriver`)
    // -------------------------------------------------------------------------

    @Test
    fun sparkParsesSingleTippedNoTipAndMultiStopBatches() {
        val singleCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 300_000L,
            visibleTexts = listOf(
                "Trip Completed",
                "Trip earnings",
                "$24.00",
                "Delivery pay",
                "$14.00",
                "Unconfirmed tip",
                "$10.00",
                "Distance",
                "5.8 mi",
                "Trip time",
                "31 min",
                "Done",
            ),
        )
        assertNull(sparkParser.parse(singleCtx, isShiftActive = false))
        val single = completionRegistry.parse(singleCtx, isShiftActive = true)
        assertNotNull(single)
        assertEquals("Walmart Spark", single!!.platform)
        assertEquals(GigPlatform.WALMART_SPARK, single.gigPlatform)
        assertEquals(24.00, single.payoutUsd!!, 0.001)
        assertEquals(14.00, single.basePayUsd!!, 0.001)
        assertEquals(10.00, single.tipUsd!!, 0.001)
        assertEquals(5.8, single.distanceMiles!!, 0.001)
        assertEquals(31, single.durationMinutes)
        assertEquals(1, single.orderCount)

        // No-tip GM / Curbside completion with missing optional miles & 24-hour tip disclaimer
        val noTipCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 320_000L,
            visibleTexts = listOf(
                "Completed Trip",
                "Confirmed earnings",
                "$19.50",
                "Delivery pay",
                "$19.50",
                "Customers have 24 hours after delivery to confirm tips",
            ),
        )
        val noTip = sparkParser.parse(noTipCtx, isShiftActive = true)
        assertNotNull(noTip)
        assertEquals(19.50, noTip!!.payoutUsd!!, 0.001)
        assertEquals(19.50, noTip.basePayUsd!!, 0.001)
        assertNull(noTip.tipUsd)
        assertNull(noTip.distanceMiles)
        assertNull(noTip.durationMinutes) // Must ignore "24 hours after delivery"

        // Multi-stop batch (12 stops / GM batch)
        val batchCtx = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 340_000L,
            visibleTexts = listOf(
                "All stops completed",
                "Batch of 12",
                "Estimated total",
                "$47.60",
                "Delivery pay",
                "$47.60",
                "Total miles",
                "22.4 mi",
                "1 hr 25 min",
            ),
        )
        val batch = sparkParser.parse(batchCtx, isShiftActive = true)
        assertNotNull(batch)
        assertEquals(47.60, batch!!.payoutUsd!!, 0.001)
        assertEquals(22.4, batch.distanceMiles!!, 0.001)
        assertEquals(85, batch.durationMinutes)
        assertEquals(12, batch.orderCount)
    }

    @Test
    fun sparkRejectsRoundRobinOffersActiveTripsEarningsHistoryAndMalformedText() {
        val roundRobinOffer = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Just for you",
                "Curbside Pickup",
                "3 stops",
                "$21.00",
                "6.2 mi",
                "Offer expires in 45s",
                "Accept",
                "Reject",
            ),
        )
        assertNull(sparkParser.parse(roundRobinOffer, isShiftActive = true))

        val activeTrip = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Trip Summary",
                "Trip earnings $21.00",
                "Bay #4",
                "Scan barcode",
                "Start Trip",
            ),
        )
        assertNull(sparkParser.parse(activeTrip, isShiftActive = true))

        val earningsHistory = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Trip Summary",
                "Earnings History",
                "This Week",
                "Confirmed earnings",
                "$510.00",
            ),
        )
        assertNull(sparkParser.parse(earningsHistory, isShiftActive = true))

        val malformed = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf("Trip Completed", "Trip earnings", "N/A"),
        )
        assertNull(sparkParser.parse(malformed, isShiftActive = true))
    }

    // -------------------------------------------------------------------------
    // 5. Grubhub for Drivers (`com.grubhub.driver`)
    // -------------------------------------------------------------------------

    @Test
    fun grubhubParsesSingleTippedNoTipStackedAndWhitespaceVariations() {
        val singleCtx = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 400_000L,
            visibleTexts = listOf(
                "Delivery Complete",
                "Total pay",
                "$15.60",
                "Delivery pay",
                "$5.60",
                "Diner tip",
                "$10.00",
                "Mileage",
                "3.7 mi",
                "Delivery time",
                "21 min",
                "Continue",
            ),
        )
        assertNull(grubhubParser.parse(singleCtx, isShiftActive = false))
        val single = completionRegistry.parse(singleCtx, isShiftActive = true)
        assertNotNull(single)
        assertEquals("Grubhub", single!!.platform)
        assertEquals(GigPlatform.GRUBHUB, single.gigPlatform)
        assertEquals(15.60, single.payoutUsd!!, 0.001)
        assertEquals(5.60, single.basePayUsd!!, 0.001)
        assertEquals(10.00, single.tipUsd!!, 0.001)
        assertEquals(3.7, single.distanceMiles!!, 0.001)
        assertEquals(21, single.durationMinutes)
        assertEquals(1, single.orderCount)

        // No-tip / label variation ("You Earned" + "Time & Mileage", missing distance)
        val noTipCtx = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 420_000L,
            visibleTexts = listOf(
                "  Delivery   Summary  ",
                "You Earned",
                "$ 8.15",
                "Time & Mileage",
                "$8.15",
                "Tip",
                "$0.00",
            ),
        )
        val noTip = grubhubParser.parse(noTipCtx, isShiftActive = true)
        assertNotNull(noTip)
        assertEquals(8.15, noTip!!.payoutUsd!!, 0.001)
        assertEquals(8.15, noTip.basePayUsd!!, 0.001)
        assertEquals(0.0, noTip.tipUsd!!, 0.001)
        assertNull(noTip.distanceMiles)
        assertNull(noTip.durationMinutes)

        // Stacked 2-order Grubhub completion
        val stackedCtx = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 440_000L,
            visibleTexts = listOf(
                "All tasks completed",
                "2 orders",
                "Order total",
                "$23.90",
                "Base pay",
                "$7.90",
                "Diner tips",
                "$16.00",
                "6.4 miles",
                "34 min",
            ),
        )
        val stacked = grubhubParser.parse(stackedCtx, isShiftActive = true)
        assertNotNull(stacked)
        assertEquals(23.90, stacked!!.payoutUsd!!, 0.001)
        assertEquals(7.90, stacked.basePayUsd!!, 0.001)
        assertEquals(16.00, stacked.tipUsd!!, 0.001)
        assertEquals(6.4, stacked.distanceMiles!!, 0.001)
        assertEquals(34, stacked.durationMinutes)
        assertEquals(2, stacked.orderCount)
    }

    @Test
    fun grubhubRejectsOfferCardsActiveRouteEarningsOverviewAndMalformedText() {
        val offerCard = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "New Offer",
                "Offer commitment",
                "$13.25",
                "Includes tip",
                "3.4 mi",
                "Accept",
                "Reject",
            ),
        )
        assertNull(grubhubParser.parse(offerCard, isShiftActive = true))

        val activeRoute = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Delivery Summary",
                "Arrived at restaurant",
                "Got Order",
                "Total pay $13.25",
            ),
        )
        assertNull(grubhubParser.parse(activeRoute, isShiftActive = true))

        val earningsOverview = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Delivery Summary",
                "Weekly Earnings",
                "Total pay",
                "$389.00",
                "Instant Cashout",
            ),
        )
        assertNull(grubhubParser.parse(earningsOverview, isShiftActive = true))

        val malformed = ScreenReadContext(
            packageName = "com.grubhub.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf("Delivery Complete", "Total pay", "—"),
        )
        assertNull(grubhubParser.parse(malformed, isShiftActive = true))
    }

    // -------------------------------------------------------------------------
    // 6. Deduplication, Breakdown Enrichment, Offer Reconciliation & ShiftStateStore
    // -------------------------------------------------------------------------

    @Test
    fun trackerDeduplicatesRedrawsEnrichesBreakdownAndReconcilesAcrossAllNewPlatforms() {
        val offerRegistry = OfferParserRegistry(
            listOf(
                DoorDashParser(),
                UberEatsParser(),
                InstacartParser(),
                SparkParser(),
                GrubhubParser(),
            ),
        )
        val tracker = OfferStateTracker(
            registry = offerRegistry,
            completionRegistry = OrderCompletionParserRegistry.defaultRegistry(),
        )

        // 1. Uber Eats incoming offer -> accepted -> drop-off gate code -> completion summary
        val uberOffer = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf(
                "Delivery (1)",
                "$12.00",
                "Incl. expected tip",
                "3.2 mi",
                "18 min",
                "Panda Express",
                "Accept",
            ),
        )
        assertNull(tracker.onScreenRead(uberOffer, isShiftActive = true))

        val uberActive = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 16_000L,
            visibleTexts = listOf(
                "Confirm Pickup",
                "Panda Express",
                "Drop-off notes: Gate code #7712 leave at porch",
            ),
        )
        val accepted = tracker.onScreenRead(uberActive, isShiftActive = true)
        assertNotNull(accepted)
        assertEquals(OfferOutcome.ACCEPTED, accepted!!.outcome)
        assertEquals("#7712", tracker.getActiveAcceptedOffer(GigPlatform.UBER_EATS)?.gateCode)

        // Initial collapsed Uber completion screen (no base/tip breakdown yet)
        val uberCompletionCollapsed = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 60_000L,
            visibleTexts = listOf(
                "Delivery Completed",
                "Your earnings",
                "$14.50",
                "3.2 mi",
                "20 min",
            ),
        )
        val completed = tracker.onScreenRead(uberCompletionCollapsed, isShiftActive = true)
        assertNotNull(completed)
        assertEquals(OfferOutcome.COMPLETED, completed!!.outcome)
        assertEquals("Uber Eats", completed.orderCompletion!!.platform)
        assertEquals(14.50, completed.offer.payoutUsd!!, 0.001)
        assertEquals(3.2, completed.offer.miles!!, 0.001)
        assertEquals("#7712", completed.offer.gateCode)
        assertNull(tracker.getActiveAcceptedOffer(GigPlatform.UBER_EATS))
        assertEquals(1, tracker.getOrderCompletionLedger().size)

        // Repeated identical redraw -> deduplicated (returns null, no double count)
        assertNull(
            tracker.onScreenRead(
                uberCompletionCollapsed.copy(capturedAtMs = 60_500L),
                isShiftActive = true,
            ),
        )

        // Expanded redraw revealing base fare + tip -> still deduplicated AND enriches breakdown in-place
        val uberCompletionExpanded = uberCompletionCollapsed.copy(
            capturedAtMs = 61_200L,
            visibleTexts = uberCompletionCollapsed.visibleTexts + listOf(
                "Base fare",
                "$4.50",
                "Customer tip",
                "$10.00",
            ),
        )
        assertNull(tracker.onScreenRead(uberCompletionExpanded, isShiftActive = true))
        assertEquals(1, tracker.getOrderCompletionLedger().size)
        val enriched = tracker.getOrderCompletionLedger().first().summary
        assertEquals(4.50, enriched.basePayUsd!!, 0.001)
        assertEquals(10.00, enriched.tipUsd!!, 0.001)

        // 2. Subsequent Spark 3-stop batch completion logs cleanly as entry #2 and adds 3 completedOrders
        val sparkBatch = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 180_000L,
            visibleTexts = listOf(
                "All stops completed",
                "3 stops",
                "Trip earnings",
                "$28.00",
                "Delivery pay",
                "$18.00",
                "Unconfirmed tip",
                "$10.00",
                "9.1 mi",
                "40 min",
            ),
        )
        val sparkEntry = tracker.onOrderCompletion(sparkBatch, isShiftActive = true)
        assertNotNull(sparkEntry)
        assertEquals("Walmart Spark", sparkEntry!!.summary.platform)
        assertEquals(3, sparkEntry.summary.orderCount)
        assertEquals(2, tracker.getOrderCompletionLedger().size)

        val totals = tracker.getActiveShiftTotals()
        assertEquals(42.50, totals.earningsUsd, 0.001)
        assertEquals(60, totals.onlineTimeMinutes)
        assertEquals(4, totals.completedOrders)
    }

    @Test
    fun shiftStateStoreApplyOrderCompletionRespectsShiftGateAndPreservesOfferDetails() {
        val baseOffer = ActiveOfferSnapshot(
            title = "Walmart #1042",
            platform = "Walmart Spark",
            payoutUsd = 22.00,
            miles = 6.5,
            netPerHourUsd = 26.0,
            gradeLetter = "A",
            notes = "Gate code *4410 · Side porch",
            lat = 31.3112,
            lng = -92.4451,
        )
        val inactiveShift = ShiftSnapshot(
            isActive = false,
            shiftId = "shift_multi_1",
            platform = "Multi-App",
            startedAtMs = 1_000L,
            totalMiles = 8.4,
            earningsUsd = 10.0,
            netPerHourUsd = 20.0,
            acceptedOrders = 1,
            lastLat = 31.3112,
            lastLng = -92.4451,
            lastGeohash = "9vpe123",
            lastFixAtMs = 5_000L,
            fixCount = 4,
            ttsEnabled = true,
            advancedDebugMode = false,
            vehiclePreset = SimpleVehiclePreset.GAS_CAR,
            activeOffer = baseOffer,
        )
        val summary = OrderCompletionSummary(
            platform = "Walmart Spark",
            gigPlatform = GigPlatform.WALMART_SPARK,
            capturedAtMs = 1_801_000L, // 30 minutes into shift
            payoutUsd = 24.50,
            basePayUsd = 14.50,
            tipUsd = 10.00,
            distanceMiles = 6.5,
            durationMinutes = 30,
            orderCount = 2,
        )

        // Off-duty shift must never mutate
        assertEquals(inactiveShift, ShiftStateStore.applyOrderCompletionSummary(inactiveShift, summary))

        // Active shift updates earnings, acceptedOrders (+orderCount), netPerHour, and preserves miles/notes
        val activeShift = inactiveShift.copy(isActive = true)
        val updated = ShiftStateStore.applyOrderCompletionSummary(activeShift, summary)
        assertEquals(34.50, updated.earningsUsd, 0.001)
        assertEquals(3, updated.acceptedOrders)
        assertEquals(8.4, updated.totalMiles, 0.001)
        assertTrue(updated.netPerHourUsd > 60.0)
        assertEquals(24.50, updated.activeOffer!!.payoutUsd, 0.001)
        assertEquals(6.5, updated.activeOffer!!.miles, 0.001)
        assertEquals("Gate code *4410 · Side porch", updated.activeOffer!!.notes)
    }
}
