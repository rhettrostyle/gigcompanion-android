package app.thegigcompanion.capture.overlay

import app.thegigcompanion.android.location.ShiftReminderEvaluator
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import java.util.Locale

data class FloatingStatusPillModel(
    val timerText: String,
    val hourlyText: String,
    val milesText: String,
    val isOver12Hours: Boolean,
)

enum class FloatingQuickActionType {
    PIN_THIS_SPOT,
    SNAP_RECEIPT,
    QUICK_NOTE,
    CASH_TIP,
    END_SHIFT,
}

/**
 * Pure presentation & formatting helpers for the floating GigCompanion quick-action menu.
 */
object QuickActionMenuModel {
    val QUICK_CASH_TIP_AMOUNTS: List<Double> = listOf(2.0, 5.0, 10.0, 20.0)

    fun buildStatusPill(
        snapshot: ShiftSnapshot,
        nowMs: Long = System.currentTimeMillis(),
    ): FloatingStatusPillModel {
        val elapsedMs = if (snapshot.isActive && snapshot.startedAtMs > 0L) {
            (nowMs - snapshot.startedAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val hourly = ShiftStateStore.computeLiveHourlyRate(snapshot, nowMs)
        val hourlyText = if (hourly > 0.0 && hourly.isFinite()) {
            String.format(Locale.US, "$%.0f/hr", hourly)
        } else {
            "—/hr"
        }
        return FloatingStatusPillModel(
            timerText = ShiftReminderEvaluator.formatElapsedClock(elapsedMs),
            hourlyText = hourlyText,
            milesText = String.format(Locale.US, "%.1f mi", snapshot.totalMiles.coerceAtLeast(0.0)),
            isOver12Hours = ShiftReminderEvaluator.isShiftOver12Hours(snapshot, nowMs),
        )
    }

    fun formatCashTipChip(amountUsd: Double): String =
        String.format(Locale.US, "+$%.0f", amountUsd)
}
