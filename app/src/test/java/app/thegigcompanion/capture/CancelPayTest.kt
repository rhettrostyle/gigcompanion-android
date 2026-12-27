package app.thegigcompanion.capture

import app.thegigcompanion.capture.parsers.DoorDashParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Half pay on canceled DoorDash orders. */
class CancelPayTest {
    private val tracker = OfferStateTracker(registry = OfferParserRegistry(listOf(DoorDashParser())))

    private fun read(atMs: Long, vararg texts: String): ResolvedOfferEvent? =
        tracker.onScreenRead(
            ScreenReadContext(packageName = "com.dd.driver", capturedAtMs = atMs, visibleTexts = texts.toList()),
            isShiftActive = true,
        )

    private fun accept(vararg extra: String) {
        read(1_000_000L, "Decline", "\$9.50", "Guaranteed", "2.4 mi", "Pickup", "Wingstop", *extra, "Accept")
        assertEquals(OfferOutcome.ACCEPTED, read(1_005_000L, "Arrived at store", "Wingstop")?.outcome)
    }

    @Test
    fun shownAmountIsUsed() {
        accept()
        val event = read(
            1_200_000L, "You were unassigned from the order to keep you safe from verbal abuse in chat",
            "Your Dasher ratings, such as completion rate, will not be impacted.",
            "Your pay", "You\u2019ll receive half pay, which is \$14.00.", "Got it",
        )
        assertEquals(CancelPay(14.0, estimated = false), event?.cancelPay)
        assertEquals(false, event?.unassignPenalized)
    }

    @Test
    fun halfPayWithoutAmountIsEstimatedFromTheOffer() {
        for (line in listOf("Half pay", "You will receive half pay for this order.")) {
            tracker.resetShift()
            accept()
            val event = read(1_200_000L, "This order was canceled", "Earnings", line, "Ratings", "None impacted")
            assertEquals(line, CancelPay(4.75, estimated = true), event?.cancelPay)
        }
    }

    @Test
    fun amountOnTheNextLineIsUsed() {
        accept()
        assertEquals(
            CancelPay(5.25, estimated = false),
            read(1_200_000L, "This order was canceled", "Half pay", "\$5.25", "Got it")?.cancelPay,
        )
    }

    @Test
    fun noPayIsAddedWithoutAClearHalfPayLine() {
        for (line in listOf("You will not receive half pay.", "You may receive half pay if you arrived.", "Unassign with no pay")) {
            tracker.resetShift()
            accept()
            val event = read(1_200_000L, "This order was canceled", line)
            assertEquals(line, OfferOutcome.UNASSIGNED, event?.outcome)
            assertNull(line, event?.cancelPay)
        }
    }

    @Test
    fun multiOrderOfferIsNotEstimated() {
        accept("2 orders")
        assertNull(read(1_200_000L, "This order was canceled", "Half pay")?.cancelPay)
    }

    @Test
    fun payShownLaterIsAddedOnceAndAnExactAmountReplacesAnEstimate() {
        accept()
        assertNull(read(1_200_000L, "This order was canceled")?.cancelPay)
        val late = read(1_203_000L, "This order was canceled", "Half pay")
        assertEquals(true, late?.isLateCancelPay)
        assertEquals(CancelPay(4.75, estimated = true), late?.cancelPay)
        assertNull(read(1_204_000L, "This order was canceled", "Half pay"))
        val exact = read(1_210_000L, "You\u2019ll receive half pay, which is \$5.00.")
        assertEquals(CancelPay(5.0, estimated = false), exact?.cancelPay)
        assertNull(read(1_211_000L, "You\u2019ll receive half pay, which is \$5.00."))
        assertNull(read(1_212_000L, "Half pay"))
    }

    @Test
    fun halfPayWithoutACanceledOrderIsIgnored() {
        accept()
        assertNull(read(1_100_000L, "Half pay"))
        assertEquals(9.50, tracker.getActiveAcceptedOffer(GigPlatform.DOORDASH)?.payoutUsd)
    }

    @Test
    fun paySummaryForTheCanceledOrderIsNotLoggedAgain() {
        fun summary(atMs: Long, pay: String) = read(
            atMs, "This dash so far", "\$22.15", "Offers accepted", "2 out of 3", "This offer", pay, "Continue dashing",
        )
        accept()
        read(1_200_000L, "This order was canceled", "Half pay")
        assertNull(summary(1_210_000L, "\$4.75"))
        assertNotNull(summary(1_220_000L, "\$8.00"))
    }
}
