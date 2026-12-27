package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.ScreenReadContext
import app.thegigcompanion.capture.ScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Wording transcribed from the gig apps' own help pages and store screenshots.
 * Sources and gaps are listed in SCREEN_WORDING_INDEX.md. Names are made up.
 */
class RealScreenWordingTest {
    private fun screen(pkg: String, vararg texts: String) =
        ScreenReadContext(
            packageName = pkg,
            capturedAtMs = 1_000_000L,
            visibleTexts = texts.toList(),
        )

    private val doorDash = DoorDashParser()
    private val uberEats = UberEatsParser()
    private val instacart = InstacartParser()
    private val grubhub = GrubhubParser()
    private val spark = SparkParser()

    @Test
    fun doorDash_anotherStackedOrdersDetailsAreIgnored() {
        val ctx = screen(
            DD, "100 Sample Canyon Drive", "Deliver at 1:47 PM", "Instructions", "Leave at my door: ring the bell",
            "Order Details", "Call Store", "Edamame", "Jump to this task",
        )
        assertEquals(ScreenState.ACTIVE_TRIP, doorDash.detectScreenState(ctx))
        assertNull(doorDash.parseScreen(ctx))
    }

    @Test
    fun streetAddressesAreNeverStoreNames() {
        listOf("100 Sample Canyon Drive", "1640 Sample Pkwy, Springfield", "12 Main St NW", "12 Main St. Apt 4").forEach {
            assertNull(it, ParserUtils.sanitizeMerchantName(it))
        }
        listOf("54th Street Grill", "99 Ranch Market", "7 Brew Coffee", "Market 32", "5 Guys", "100 Main Street Cafe").forEach {
            assertEquals(it, ParserUtils.sanitizeMerchantName(it))
        }
    }

    @Test
    fun doorDash_photoTaskKeepsStoreName() {
        val ctx = screen(
            DD, "Order food and take photos", "Est 27 min · 0.69 mi", "Sample Cuisine LLC", "100 S State St, Springfield",
            "Task instructions", "Order food and take clear photos of the food.", "Continue to task", "Directions",
        )
        assertEquals(ScreenState.ACTIVE_TRIP, doorDash.detectScreenState(ctx))
        assertEquals("Sample Cuisine LLC", doorDash.parseScreen(ctx)?.merchantName)
    }

    @Test
    fun doorDash_thisDashSoFarReadsBasePayUnderItsHeading() {
        val summary = DoorDashCompletionSummaryParser().parse(
            screen(
                DD, "\$22.15", "This dash", "This dash so far", "\$22.15", "Total online time", "23 min",
                "Offers accepted", "1 out of 2", "This offer", "\$22.15", "DoorDash pay", "Base pay", "\$2.15",
                "Customer tips", "Sample Store", "\$20.00", "Continue dashing",
            ),
            isShiftActive = true,
        )
        assertEquals(22.15, summary?.offerPayout)
        assertEquals(2.15, summary?.basePay)
        assertEquals(20.0, summary?.customerTip)
    }

    @Test
    fun doorDash_summariesAreNotOffersOrTrips() {
        listOf(
            screen(
                DD, "Mar 16-22", "\$1,677.35", "Active time in California", "44h 50m", "Dash time", "65h 5m",
                "Completed deliveries", "150", "Dashes", "Monday, Mar 16", "\$79.75",
            ),
            screen(
                DD, "Dash summary", "\$101.67", "Total online time", "4 hr 11 min", "Offers accepted", "8 out of 36",
                "Earnings this week", "\$156.25", "See your Driving Insights", "Schedule next dash", "Usually busy",
            ),
        ).forEach { assertEquals(ScreenState.OTHER, doorDash.detectScreenState(it)) }
    }

    @Test
    fun uberEats_confirmButtonOffer() {
        val ctx = screen(
            "com.ubercab.driver", "Delivery (2)", "\$14.03", "1 hr 12 min (11.5 mi) total", "Burrito Bar", "Springfield", "Confirm",
        )
        assertEquals(ScreenState.OFFER_CARD, uberEats.detectScreenState(ctx))
        val offer = uberEats.parseScreen(ctx)
        assertEquals(14.03, offer?.payoutUsd)
        assertEquals(72, offer?.estimatedMinutes)
        assertEquals(2, offer?.stopCount)
        assertEquals("Burrito Bar", offer?.merchantName)
        assertEquals(
            ScreenState.OTHER,
            uberEats.detectScreenState(screen("com.ubercab.driver", "Cash out \$50.00", "Arrives in 5 min", "Confirm")),
        )
    }

    @Test
    fun grubhub_deliveryCodeIsActiveTripAndViolationsAreIgnored() {
        val code = screen(
            GH, "Delivery code", "Contact customer",
            "Text or call the customer, and ask them for their 2-digit delivery code.", "Text", "Call",
            "Enter delivery code", "There's a problem",
        )
        assertEquals(ScreenState.ACTIVE_TRIP, grubhub.detectScreenState(code))
        assertNull(grubhub.parseScreen(code))
        assertEquals(
            ScreenState.OTHER,
            grubhub.detectScreenState(
                screen(
                    GH, "Violation Details", "Current violations", "High number of reassignments",
                    "A significant number of your orders were unassigned in the driver app in the past 7 days.",
                    "I understand", "Back to violations",
                ),
            ),
        )
    }

    @Test
    fun doorDash_batchedOffer() {
        val ctx = screen(
            DD, "Decline", "High pay order!", "Your high ratings gave you priority for this order.",
            "$11.00", "Guaranteed", "2.9 mi", "Deliver by 8:22 PM", "Pickup", "Wendy's", "Pickup", "Homeroom",
            "Customer dropoff", "Accept", "77",
        )
        assertEquals(ScreenState.OFFER_CARD, doorDash.detectScreenState(ctx))
        val offer = doorDash.parseScreen(ctx)
        assertEquals(11.0, offer?.payoutUsd)
        assertEquals(2.9, offer?.miles)
        assertEquals("Wendy's", offer?.merchantName)
    }

    @Test
    fun doorDash_addedOrder() {
        val ctx = screen(
            DD, "Decline", "High pay order!", "Your high ratings gave you priority for this order.",
            "+$7.75", "Guaranteed", "Additional 2.8 mi", "Deliver by 8:35 PM", "Pickup", "CAFFE:IN",
            "Customer dropoff", "Add to route", "77",
        )
        assertEquals(ScreenState.OFFER_CARD, doorDash.detectScreenState(ctx))
        val offer = doorDash.parseScreen(ctx)
        assertEquals(7.75, offer?.payoutUsd)
        assertEquals(2.8, offer?.miles)
        assertEquals("CAFFE:IN", offer?.merchantName)
    }

    @Test
    fun doorDash_platinumOffer() {
        val ctx = screen(
            DD, "Decline", "High paying order!", "Your Platinum level gave you priority for this order.",
            "$14.45", "Guaranteed", "5.6 mi", "Deliver by 10:01 PM", "Restaurant pickup", "Chipotle",
            "Customer dropoff", "Accept", "56",
        )
        val offer = doorDash.parseScreen(ctx)
        assertEquals(14.45, offer?.payoutUsd)
        assertEquals("Chipotle", offer?.merchantName)
    }

    @Test
    fun doorDash_textAboveTheOfferIsNotTheStore() {
        val above = listOf(
            listOf("\$0.00", "This dash"),
            listOf("Help", "\$5.00", "this order", "\$3.00", "this dash"),
            listOf("High pay for Platinum"),
            listOf("Some new badge"),
        )
        val below = listOf(
            listOf("Restaurant pickup", "Wingstop", "Customer dropoff"),
            listOf("Restaurant pickup (2 orders)", "Wingstop", "Customer dropoff"),
            listOf("2 stops", "Wingstop"),
        )
        for (top in above) for (bottom in below) {
            val texts = top + listOf("Decline", "\$8.50", "Guaranteed (incl. tips)", "3.5 mi", "Deliver by 4:20 PM") +
                bottom + listOf("Accept", "42")
            assertEquals(texts.toString(), "Wingstop", doorDash.parseScreen(screen(DD, *texts.toTypedArray()))?.merchantName)
        }
    }

    @Test
    fun doorDash_storeStillLoadingIsLeftBlank() {
        val offer = doorDash.parseScreen(
            screen(DD, "Some new badge", "Decline", "\$8.50", "3.5 mi", "Pickup", "Customer dropoff", "Accept"),
        )
        assertEquals(8.5, offer?.payoutUsd)
        assertNull(offer?.merchantName)
    }

    @Test
    fun doorDash_customerNameIsNeverTheStore() {
        val ctx = screen(
            DD, "Deliver by 1:50 PM", "Help", "\$5.00", "this order", "\$0.00", "this dash",
            "Delivery for", "Sample C.", "Leave it at the door", "Complete delivery steps",
        )
        assertNull(doorDash.parseScreen(ctx)?.merchantName)
    }

    @Test
    fun doorDash_dropOffStepsAreActiveTrip() {
        assertEquals(
            ScreenState.ACTIVE_TRIP,
            doorDash.detectScreenState(
                screen(
                    DD, "Deliver by 1:50 PM", "Help", "$5.00", "this order", "$0.00", "this dash",
                    "Delivery for", "Sample C.", "Leave it at the door", "Complete delivery steps",
                ),
            ),
        )
        assertEquals(
            ScreenState.ACTIVE_TRIP,
            doorDash.detectScreenState(
                screen(
                    DD, "No-contact delivery", "Drop-off: Leave it at the door", "Take a photo",
                    "Take a photo showing where you left the order. We'll share it with the customer.",
                    "Handed order directly to customer",
                ),
            ),
        )
    }

    @Test
    fun doorDash_nonOfferScreensAreNeverOffers() {
        val screens = listOf(
            screen(
                DD, "+$3.00/hr", "$0.00", "This week", "Busy +$3.00/hr", "Very busy",
                "Earn a guaranteed active hourly rate from dashing", "Active time", "Accept", "Drop-off", "Got it",
            ),
            screen(
                DD, "$42.60", "This week", "Busy", "Lots of offers with a guaranteed rate", "Earning by time",
                "$12.00/active hr + tips", "Dash",
            ),
            screen(
                DD, "Dash Summary", "$53.00", "Weekly goal", "$150.50/$150", "Total online time", "1 hr 2 min",
                "Offers accepted", "3 out of 3", "Weekly payout scheduled for Mon, Mar 22", "Done",
            ),
            screen(
                DD, "Earnings", "This week", "$82.60", "Active 9 hrs 46 min", "Dashed 10 hrs 4 min",
                "View payout details", "Weekly goal", "Earnings history", "Mar 31 - Apr 6", "$92.00",
            ),
            screen(
                DD, "Dasher Rewards", "Platinum level", "Your ratings", "Acceptance rate", "88%",
                "Completion rate", "98%", "Customer rating", "4.8", "On time or early", "94%",
                "Deliveries last 30 days", "172", "Lifetime deliveries", "12,441",
            ),
        )
        for (ctx in screens) {
            assertNull(ctx.visibleTexts.toString(), doorDash.parseScreen(ctx))
            assertNull(ctx.visibleTexts.toString(), DoorDashCompletionSummaryParser().parse(ctx, true))
        }
    }

    @Test
    fun uberEats_exclusiveAndExpectedTipOffers() {
        for (tipLabel in listOf("Expected tip included", "Includes expected tip")) {
            val ctx = screen(
                UE, "Delivery", "Exclusive", "$12.34", tipLabel, "4 min (2.2 mi) total",
                "Pizza Shop", "City Hall, San Francisco", "Accept",
            )
            assertEquals(ScreenState.OFFER_CARD, uberEats.detectScreenState(ctx))
            val offer = uberEats.parseScreen(ctx)
            assertEquals(12.34, offer?.payoutUsd)
            assertEquals(2.2, offer?.miles)
            assertEquals(4, offer?.estimatedMinutes)
            assertEquals("Pizza Shop", offer?.merchantName)
        }
    }

    @Test
    fun uberEats_guaranteedBadgeIsNotTheStore() {
        val ctx = screen(
            UE, "Delivery", "Exclusive", "Guaranteed", "$9.00", "22 min (5.4 mi) total", "Pizza Shop", "Accept",
        )
        assertEquals("Pizza Shop", uberEats.parseScreen(ctx)?.merchantName)
    }

    @Test
    fun uberEats_tripRadarMatchCard() {
        val ctx = screen(
            UE, "Trip Radar", "New Offers", "Delivery", "Radar", "$4.05", "includes expected tip",
            "33 min (5.0 mi) total", "Corner Bar Room", "Match",
        )
        val offer = uberEats.parseScreen(ctx)
        assertEquals(4.05, offer?.payoutUsd)
        assertEquals(5.0, offer?.miles)
        assertEquals("Corner Bar Room", offer?.merchantName)
    }

    @Test
    fun uberEats_weeklyEarningsIsNotAnOffer() {
        val ctx = screen(
            UE, "Earnings", "Feb 4 - Feb 10", "$645.99", "Online", "23h 32m", "Trips", "54", "Points", "73",
            "See details", "Balance: $155.00", "Next payment scheduled for Feb 11", "Cash out",
        )
        assertNull(uberEats.parseScreen(ctx))
        assertNull(uberEats.parseCompletionSummary(ctx, true))
    }

    @Test
    fun instacart_slideToAcceptBatch() {
        val ctx = screen(
            IC, "$32.90", "$22.90 batch earnings + $10 tip", "Earnings estimate", "1 full service order",
            "32 items (37 units)", "4.1 miles", "Heavy order pay included", "Slide to accept",
        )
        assertEquals(ScreenState.OFFER_CARD, instacart.detectScreenState(ctx))
        val offer = instacart.parseScreen(ctx)
        assertEquals(32.90, offer?.payoutUsd)
        assertEquals(4.1, offer?.miles)
        assertEquals(32, offer?.itemCount)
        assertNull(offer?.merchantName)
    }

    @Test
    fun instacart_acceptButtonBatch() {
        val ctx = screen(
            IC, "$13.89", "Est. 5.8mi", "$9.89 Batch earnings + $4.00 Tip",
            "1 Shop & Deliver \u2022 19 Items (21 units)", "Accept",
        )
        val offer = instacart.parseScreen(ctx)
        assertEquals(13.89, offer?.payoutUsd)
        assertEquals(5.8, offer?.miles)
        assertEquals(19, offer?.itemCount)
    }

    @Test
    fun instacart_earningsAndBatchListAreNotOffers() {
        val earnings = screen(
            IC, "Earnings", "$83.08", "Current balance", "Cashout $83.08", "Batch earnings", "$45.35", "Batch pay",
            "$45.35", "Tips", "$37.73", "Final tips", "$29.82", "Pending tips", "$7.91", "Total", "$83.08",
            "Weekly earnings", "Current week", "Sept 12-18", "$398.22",
        )
        val list = screen(
            IC, "12 available batches", "$21.30", "1 full service order", "3.2 miles", "20 items (26 units)",
            "Safeway, 15 Marina Blvd, San Francisco", "$32.90", "1 full service order", "4.1 miles",
        )
        assertNull(instacart.parseScreen(earnings))
        assertNull(instacart.parseCompletionSummary(earnings, true))
        assertNull(instacart.parseScreen(list))
    }

    @Test
    fun grubhub_offerWithSplitNumbers() {
        val ctx = screen(
            GH, "Reject", "Food delivery", "Mario's Uptown Pizza", "$18.78", "$13.58 + $5.20 tip",
            "2.1", "miles", "34", "minutes", "$8.94", "per mile", "Accept", ":57",
        )
        assertEquals(ScreenState.OFFER_CARD, grubhub.detectScreenState(ctx))
        val offer = grubhub.parseScreen(ctx)
        assertEquals(18.78, offer?.payoutUsd)
        assertEquals(2.1, offer?.miles)
        assertEquals(34, offer?.estimatedMinutes)
        assertEquals("Mario's Uptown Pizza", offer?.merchantName)
    }

    @Test
    fun grubhub_acceptOfferLayout() {
        val ctx = screen(
            GH, "New offer", "Corner Cafe", "12 Main St, Springfield", "8 mi total | $9.68",
            "Accept offer", "Reject offer",
        )
        val offer = grubhub.parseScreen(ctx)
        assertEquals(9.68, offer?.payoutUsd)
        assertEquals(8.0, offer?.miles)
        assertEquals("Corner Cafe", offer?.merchantName)
    }

    @Test
    fun grubhub_earningsIsNotAnOfferOrCompletedOrder() {
        val ctx = screen(
            GH, "Earnings", "Delivery pay", "$2.00", "Tips", "$4.76", "GH contribution", "$0.00",
            "Adjustment pay", "$0.00", "Mission pay", "$0.00", "Acceptance rate", "25%",
        )
        assertNull(grubhub.parseScreen(ctx))
        assertNull(grubhub.parseCompletionSummary(ctx, true))
    }

    @Test
    fun grubhub_tasksScreenIsWaiting() {
        assertEquals(
            ScreenState.IDLE_WAITING,
            grubhub.detectScreenState(
                screen(
                    GH, "Tasks", "Taking offers", "No upcoming tasks",
                    "Head towards a hot spot - more red equals more orders!", "Scheduling", "Earnings", "Account",
                ),
            ),
        )
    }

    @Test
    fun spark_dropOffAndPickupStepsAreActiveTrip() {
        val steps = listOf(
            arrayOf("AT DROP-OFF LOCATION", "NAVIGATE"),
            arrayOf("CONFIRM DROP-OFF"),
            arrayOf("COMPLETE DROP-OFF"),
            arrayOf("START SCANNING LABELS", "My Parking Spot"),
            arrayOf("You're done shopping!", "Exit Pass"),
            arrayOf("I'VE LEFT THE STORE"),
        )
        for (step in steps) {
            assertEquals(step[0], ScreenState.ACTIVE_TRIP, spark.detectScreenState(screen(SP, *step)))
        }
    }

    @Test
    fun spark_weeklyEarningsIsNotAnOfferOrCompletedTrip() {
        val ctx = screen(
            SP, "Earnings", "Confirmed Earnings", "$412.50", "Dec 14 - Dec 20", "Trips", "Offers", "Home",
        )
        assertNull(spark.parseScreen(ctx))
        assertNull(spark.parseCompletionSummary(ctx, true))
    }

    private companion object {
        val DD = GigPlatform.DOORDASH.packageName
        val UE = GigPlatform.UBER_EATS.packageName
        val IC = GigPlatform.INSTACART.packageName
        val GH = GigPlatform.GRUBHUB.packageName
        val SP = GigPlatform.WALMART_SPARK.packageName
    }
}
