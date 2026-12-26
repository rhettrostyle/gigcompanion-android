package app.thegigcompanion.capture

import java.util.Locale

/**
 * Typed, read-only summary extracted from the DoorDash (`com.dd.driver`) post-delivery
 * order-completion screen ("This dash so far" + "Continue dashing").
 *
 * Raw screen text is processed strictly in-memory and never logged or persisted.
 */
data class DoorDashCompletionSummary(
    val capturedAtMs: Long,
    val dashTotal: Double? = null,
    val onlineTimeMinutes: Int? = null,
    val offersAccepted: Int? = null,
    val offersTotal: Int? = null,
    val offerPayout: Double? = null,
    val basePay: Double? = null,
    val customerTip: Double? = null,
    val isPriorityTier: Boolean = false,
) {
    /**
     * Stable deduplication key across repeated accessibility/UI redraw events for the same
     * `(dashTotal, onlineTimeMinutes, offersAccepted, offerPayout)`.
     */
    val dedupeKey: String
        get() = buildDedupeKey(
            dashTotal = dashTotal,
            onlineTimeMinutes = onlineTimeMinutes,
            offersAccepted = offersAccepted,
            offerPayout = offerPayout,
        )

    companion object {
        fun buildDedupeKey(
            dashTotal: Double?,
            onlineTimeMinutes: Int?,
            offersAccepted: Int?,
            offerPayout: Double?,
        ): String {
            val dashPart = dashTotal?.let { String.format(Locale.US, "%.2f", it) } ?: "na"
            val timePart = onlineTimeMinutes?.toString() ?: "na"
            val acceptedPart = offersAccepted?.toString() ?: "na"
            val offerPart = offerPayout?.let { String.format(Locale.US, "%.2f", it) } ?: "na"
            return "dd_completion|$dashPart|$timePart|$acceptedPart|$offerPart"
        }
    }
}

/**
 * Single deduplicated ledger record created when a DoorDash completion summary reconciles
 * a completed delivery.
 */
data class CompletedOrderLedgerEntry(
    val offer: OfferSnapshot,
    val outcome: OfferOutcome = OfferOutcome.COMPLETED,
    val summary: DoorDashCompletionSummary,
    val completedAtMs: Long,
)

/**
 * In-memory active shift totals updated from read-only completion summaries.
 */
data class ActiveShiftTotals(
    val earningsUsd: Double = 0.0,
    val onlineTimeMinutes: Int = 0,
    val offersAccepted: Int = 0,
    val offersTotal: Int = 0,
    val completedOrders: Int = 0,
)
