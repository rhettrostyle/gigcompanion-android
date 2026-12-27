package app.thegigcompanion.capture

import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.InstacartParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Added ("stacked") orders: finishing or unassigning one must not lose or miscount the other. */
class StackedOrderTest {
    private val tracker = OfferStateTracker(registry = OfferParserRegistry(listOf(DoorDashParser(), InstacartParser())))

    private fun read(atMs: Long, vararg texts: String, pkg: String = "com.dd.driver"): ResolvedOfferEvent? =
        tracker.onScreenRead(
            ScreenReadContext(packageName = pkg, capturedAtMs = atMs, visibleTexts = texts.toList()),
            isShiftActive = true,
        )

    private fun active() = tracker.getActiveAcceptedOffer(GigPlatform.DOORDASH)?.payoutUsd

    /** Wingstop $8.25, then Corner Cafe +\$7.75 added to the route. */
    private fun acceptStack() {
        read(1_000_000L, "Decline", "\$8.25", "Guaranteed", "2.4 mi", "Pickup", "Wingstop", "Accept")
        assertEquals(OfferOutcome.ACCEPTED, read(1_005_000L, "Arrived at store", "Wingstop")?.outcome)
        read(1_100_000L, "Decline", "+\$7.75", "Guaranteed", "Additional 2.8 mi", "Pickup", "Corner Cafe", "Add to route")
        val added = read(1_105_000L, "Arrived at store", "Corner Cafe")
        assertEquals(OfferOutcome.ACCEPTED, added?.outcome)
        assertEquals(7.75, added?.offer?.payoutUsd)
    }

    @Test
    fun unassigningTheAddedOrderKeepsTheFirstOne() {
        acceptStack()
        val event = read(1_200_000L, "Order unassigned")
        assertEquals(OfferOutcome.UNASSIGNED, event?.outcome)
        assertEquals(7.75, event?.offer?.payoutUsd)
        assertEquals(8.25, active())
    }

    @Test
    fun repeatedMessageDoesNotUnassignTheOtherOrder() {
        acceptStack()
        read(1_200_000L, "Order unassigned")
        assertNull(read(1_201_000L, "Order unassigned"))
        assertNull(read(1_212_000L, "Order unassigned"))
        assertNull(read(1_224_000L, "Order unassigned"))
        assertEquals(8.25, active())
        // A later, separate unassign still counts.
        read(1_250_000L, "Arrived at store", "Wingstop")
        assertEquals(8.25, read(1_400_000L, "Order unassigned")?.offer?.payoutUsd)
        assertNull(active())
    }

    @Test
    fun confirmScreenNamingTheFirstStoreUnassignsThatOne() {
        acceptStack()
        read(1_200_000L, "Confirm your unassign", "You would be unassigning from:", "Wingstop", "Confirm Unassign", "Exit")
        assertEquals(8.25, read(1_205_000L, "Order unassigned")?.offer?.payoutUsd)
        assertEquals(7.75, active())
    }

    @Test
    fun worryFreeCueAppliesToOneOrderOnly() {
        acceptStack()
        assertEquals(
            false,
            read(1_200_000L, "Order unassigned", "Your Completion Rate will not be affected.")?.unassignPenalized,
        )
        read(1_201_000L, "Order unassigned", "Your Completion Rate will not be affected.")
        read(1_250_000L, "Arrived at store", "Wingstop")
        assertEquals(true, read(1_400_000L, "Order unassigned")?.unassignPenalized)
    }

    @Test
    fun wholeStackUnassignedIsNeverLoggedAsPaid() {
        acceptStack()
        read(1_300_000L, "Order unassigned")
        assertNull(read(1_400_000L, "Looking for orders"))
        assertNull(read(1_500_000L, "Looking for orders"))
        assertNull(active())
        assertEquals(0, tracker.getOrderCompletionLedger().size)
    }

    @Test
    fun finishingBothOrdersLogsEachOnce() {
        acceptStack()
        val first = read(
            1_900_000L, "This dash so far", "\$8.25", "Offers accepted", "2 out of 2", "This offer", "\$8.25", "Continue dashing",
        )
        assertEquals("Wingstop", first?.offer?.merchantName)
        assertEquals(7.75, active())
        val second = read(
            2_500_000L, "This dash so far", "\$16.00", "Offers accepted", "2 out of 2", "This offer", "\$7.75", "Continue dashing",
        )
        assertEquals("Corner Cafe", second?.offer?.merchantName)
        assertNull(read(2_600_000L, "Looking for orders"))
        assertEquals(2, tracker.getOrderCompletionLedger().size)
    }

    @Test
    fun combinedPayScreenClosesTheWholeStack() {
        acceptStack()
        read(
            1_900_000L, "This dash so far", "\$16.00", "Offers accepted", "2 out of 2", "This offer", "\$16.00", "Continue dashing",
        )
        assertNull(active())
        assertNull(read(2_600_000L, "Looking for orders"))
        assertEquals(1, tracker.getOrderCompletionLedger().size)
    }

    @Test
    fun instacartInactivityCancelIsNotPenalized() {
        val pkg = "com.instacart.shopper"
        read(1_000_000L, "\$21.37", "2 shop and deliver", "4.3 mi", "36 items (67 units)", "Market 32", "Accept", pkg = pkg)
        read(1_005_000L, "Start shopping", "Market 32", pkg = pkg)
        val event = read(
            1_900_000L, "1 available batch", "Batch canceled due to inactivity",
            "This time it won\u2019t affect your cancellation rate.", "Close", "Find more batches", pkg = pkg,
        )
        assertEquals(OfferOutcome.UNASSIGNED, event?.outcome)
        assertEquals(false, event?.unassignPenalized)
    }
}
