package app.thegigcompanion.capture

import app.thegigcompanion.android.location.PendingAcceptedOfferAction
import app.thegigcompanion.android.location.ShiftPendingActionsStore
import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.ParserUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Each delivery is paid once, and an offer turned down during a trip is never logged as accepted. */
class DeclinedAddOnAndDoubleCountTest {
    private val tracker = OfferStateTracker(registry = OfferParserRegistry(listOf(DoorDashParser())))
    private val paid = LinkedHashMap<String, Double>()

    init {
        tracker.onOrderCompletionEnriched = { key, summary -> summary.payoutUsd?.let { paid[key] = it } }
    }

    private fun read(atMs: Long, vararg texts: String): ResolvedOfferEvent? {
        val event = tracker.onScreenRead(
            ScreenReadContext(packageName = "com.dd.driver", capturedAtMs = atMs, visibleTexts = texts.toList()),
            isShiftActive = true,
        )
        if (event?.outcome == OfferOutcome.COMPLETED) {
            paid[event.orderCompletion!!.dedupeKey] = event.orderCompletion.payoutUsd ?: 0.0
        }
        return event
    }

    private fun active() = tracker.getActiveAcceptedOffers(GigPlatform.DOORDASH).map { it.payoutUsd }

    private fun acceptFirst() {
        read(1_000_000L, "Decline", "\$8.25", "Guaranteed", "2.4 mi", "Pickup", "Wingstop", "Accept")
        assertEquals(OfferOutcome.ACCEPTED, read(1_005_000L, "Head to Wingstop", "Directions")?.outcome)
    }

    private fun showAddOn(atMs: Long, store: String = "Corner Cafe") =
        read(atMs, "Decline", "+\$3.00", "Guaranteed", "Additional 2.8 mi", "Pickup", store, "Add to route")

    private fun payScreen(atMs: Long, dash: String, offers: String, pay: String?) = read(
        atMs, *listOfNotNull("This dash so far", dash, "Offers accepted", offers, pay?.let { "This offer" }, pay, "Continue dashing").toTypedArray(),
    )

    @Test
    fun addOnDeclinedOnTheConfirmScreenStaysDeclined() {
        acceptFirst()
        showAddOn(1_400_000L)
        assertEquals(OfferOutcome.DECLINED, read(1_402_000L, "Are you sure you want to decline?", "Decline offer")?.outcome)
        // The confirm screen redraws, then the trip comes back.
        assertNull(read(1_403_000L, "Are you sure you want to decline?", "Decline offer"))
        assertNull(read(1_404_000L, "Head to Wingstop", "Directions"))
        assertEquals(listOf(8.25), active())
    }

    @Test
    fun addOnThatRunsOutIsNotAccepted() {
        acceptFirst()
        showAddOn(1_400_000L)
        assertNull(read(1_440_000L, "Head to Wingstop", "Directions"))
        assertEquals(listOf(8.25), active())
        payScreen(2_000_000L, "\$8.25", "1 out of 2", "\$8.25")
        assertEquals(OfferOutcome.TIMED_OUT, read(2_010_000L, "Looking for orders")?.outcome)
        assertEquals(8.25, paid.values.sum(), 0.001)
    }

    @Test
    fun addOnIsAcceptedOnceItsStoreShowsOnTheTrip() {
        acceptFirst()
        showAddOn(1_400_000L)
        assertNull(read(1_405_000L, "Head to Wingstop", "Directions"))
        assertEquals(OfferOutcome.ACCEPTED, read(1_500_000L, "Head to Corner Cafe", "Directions")?.outcome)
        assertEquals(listOf(8.25, 3.0), active())
    }

    @Test
    fun addOnFromTheSameStoreCountsWhenItIsPaid() {
        acceptFirst()
        showAddOn(1_400_000L, store = "Wingstop")
        assertNull(read(1_405_000L, "Head to Wingstop", "Directions"))
        payScreen(2_000_000L, "\$8.25", "2 out of 2", "\$8.25")
        val second = payScreen(2_400_000L, "\$11.25", "2 out of 2", "\$3.00")
        assertEquals(2.8, second?.offer?.miles)
        assertNull(read(2_410_000L, "Looking for orders"))
        assertEquals(11.25, paid.values.sum(), 0.001)
    }

    @Test
    fun openingCurrentDashDuringATripDoesNotFinishIt() {
        acceptFirst()
        assertNull(read(1_500_000L, "Current dash", "Pause orders", "This dash", "\$20.00", "End dash"))
        assertEquals(listOf(8.25), active())
    }

    @Test
    fun orderClosedEarlyIsNotPaidAgainByItsPayScreen() {
        acceptFirst()
        assertEquals(OfferOutcome.COMPLETED, read(1_500_000L, "Looking for orders")?.outcome)
        assertNull(payScreen(2_000_000L, "\$9.75", "1 out of 1", "\$9.75"))
        assertEquals(listOf(9.75), paid.values.toList())
        assertEquals(1, tracker.getActiveShiftTotals().completedOrders)
        // The next order still counts.
        payScreen(3_000_000L, "\$14.75", "2 out of 2", "\$5.00")
        assertEquals(14.75, paid.values.sum(), 0.001)
    }

    @Test
    fun payScreenRightAfterAnEarlyCloseCountsOnceEvenWhenItRedraws() {
        acceptFirst()
        read(1_500_000L, "Looking for orders")
        assertNull(payScreen(1_530_000L, "\$30.25", "4 out of 9", "\$8.25"))
        assertNull(payScreen(1_800_000L, "\$30.25", "4 out of 9", "\$8.25"))
        assertEquals(8.25, paid.values.sum(), 0.001)
        // Already paid, so a later order is never folded into it.
        payScreen(2_800_000L, "\$42.25", "5 out of 10", "\$12.00")
        assertEquals(20.25, paid.values.sum(), 0.001)
    }

    @Test
    fun missedAcceptAfterAnEarlyCloseStillCounts() {
        acceptFirst()
        read(1_500_000L, "Looking for orders")
        // The dash total covers both orders, so this is a new one.
        assertEquals(OfferOutcome.COMPLETED, payScreen(3_000_000L, "\$18.00", "2 out of 2", "\$9.75")?.outcome)
        assertEquals(18.0, paid.values.sum(), 0.001)
    }

    /** Two orders closed early, then both pay screens arrive, one with a bigger tip than offered. */
    @Test
    fun severalEarlyClosesAreEachPaidOnce() {
        acceptFirst()
        read(1_500_000L, "Looking for orders")
        read(1_600_000L, "Decline", "\$16.40", "Guaranteed", "6.1 mi", "Pickup", "Corner Cafe", "Accept")
        read(1_605_000L, "Head to Corner Cafe", "Directions")
        read(2_000_000L, "Looking for orders")
        assertEquals(24.65, paid.values.sum(), 0.001)
        assertNull(payScreen(2_100_000L, "\$8.25", "1 out of 3", "\$8.25"))
        assertNull(payScreen(2_900_000L, "\$28.75", "2 out of 4", "\$20.50"))
        assertEquals(28.75, paid.values.sum(), 0.001)
        assertEquals(2, tracker.getActiveShiftTotals().completedOrders)
    }

    @Test
    fun oneOrderWithTwoStopsIsOneOrderAndLabelsAreNotStores() {
        val offer = DoorDashParser().parseScreen(
            ScreenReadContext(
                packageName = "com.dd.driver",
                capturedAtMs = 1L,
                visibleTexts = listOf(
                    "[icon] High paying offer!", "Open Settings", "Decline", "\$7.10", "Guaranteed", "(incl. tips)",
                    "Red Card", "5.2 mi", "2 stops", "Wingstop", "Accept",
                ),
            ),
        )
        assertEquals("Wingstop", offer?.merchantName)
        assertNull(offer?.orderCount)
        assertEquals(2, ParserUtils.extractOrderCount(listOf("Restaurant pickup (2 orders)")))
    }

    @Test
    fun dashTotalIsNeverLoggedAsOneOrder() {
        assertNull(payScreen(1_000_000L, "\$41.10", "5 out of 9", null))
        // The pay loads a moment later.
        assertEquals(6.4, payScreen(1_001_000L, "\$41.10", "5 out of 9", "\$6.40")?.orderCompletion?.payoutUsd)
    }

    @Test
    fun hiddenTipOnAStackKeepsTheOtherOrder() {
        acceptFirst()
        showAddOn(1_100_000L)
        read(1_200_000L, "Head to Corner Cafe", "Directions")
        val first = payScreen(2_000_000L, "\$12.00", "2 out of 2", "\$12.00")
        assertEquals("Wingstop", first?.offer?.merchantName)
        assertEquals(listOf(3.0), active())
    }

    @Test
    fun oneCombinedPayScreenReplacesEveryOfferItCovers() {
        fun offer(id: String, pay: Double) = PendingAcceptedOfferAction(
            id = id, shiftId = "s1", platform = "DoorDash", payoutUsd = pay, miles = 2.0,
            estimatedMinutes = null, merchantName = null, acceptedAtMs = 1L, status = "accepted",
        )
        val offers = listOf(offer("a", 8.25), offer("b", 3.0), offer("c", 6.0))
        val (left, done) = ShiftPendingActionsStore.removeFinishedOffers(offers, "s1", "DoorDash", 11.25, listOf(8.25, 3.0))
        assertEquals(listOf("c"), left.map { it.id })
        assertEquals(listOf("a", "b"), done.map { it.id })
        // Paid for an add-on that was never logged as accepted: nothing else is removed.
        assertEquals(offers, ShiftPendingActionsStore.removeFinishedOffers(offers, "s1", "DoorDash", 4.0, emptyList()).first)
    }
}
