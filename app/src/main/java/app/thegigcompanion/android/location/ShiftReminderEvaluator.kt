package app.thegigcompanion.android.location

import kotlin.math.max

enum class ShiftReminderKind {
    IDLE_STATIONARY,
    DURATION_8H,
    DURATION_12H,
}

data class ShiftReminderInput(
    val isActive: Boolean,
    val startedAtMs: Long,
    val nowMs: Long,
    val offersLoggedCount: Int,
    val idleAnchorLat: Double?,
    val idleAnchorLng: Double?,
    val idleAnchorAtMs: Long,
    val lastLat: Double?,
    val lastLng: Double?,
    val idleReminderSent: Boolean,
    val checkin8hSent: Boolean,
    val checkin12hSent: Boolean,
)

data class ShiftReminderDecision(
    val kind: ShiftReminderKind?,
    val title: String? = null,
    val message: String? = null,
    val elapsedMs: Long = 0L,
    val shouldPromptTrim: Boolean = false,
)

/**
 * Pure evaluator for forgotten-shift alerts:
 * 1. Idle / stationary check: < 0.1 mi movement for 50 minutes (45-60m window) with 0 offers logged.
 * 2. Duration check-ins at 8 hours and 12 hours (12h prompts "Trim end time" on the Shift screen).
 */
object ShiftReminderEvaluator {
    const val IDLE_DISTANCE_THRESHOLD_MILES = 0.1
    const val IDLE_DURATION_THRESHOLD_MS = 50L * 60_000L // 50 minutes (within 45-60 min target)
    const val DURATION_CHECKIN_8H_MS = 8L * 60L * 60_000L
    const val DURATION_CHECKIN_12H_MS = 12L * 60L * 60_000L

    fun formatElapsedDuration(elapsedMs: Long): String {
        val safeMs = max(0L, elapsedMs)
        val totalMinutes = safeMs / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours <= 0L && minutes <= 0L -> "<1m"
            hours <= 0L -> "${minutes}m"
            minutes == 0L -> "${hours}h"
            else -> "${hours}h ${minutes}m"
        }
    }

    fun formatElapsedClock(elapsedMs: Long): String {
        val safeSec = max(0L, elapsedMs / 1_000L)
        val hrs = safeSec / 3600L
        val mins = (safeSec % 3600L) / 60L
        val secs = safeSec % 60L
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", hrs, mins, secs)
    }

    fun evaluate(input: ShiftReminderInput): ShiftReminderDecision {
        if (!input.isActive || input.startedAtMs <= 0L || input.nowMs < input.startedAtMs) {
            return ShiftReminderDecision(kind = null)
        }

        val elapsedMs = input.nowMs - input.startedAtMs
        val elapsedLabel = formatElapsedDuration(elapsedMs)

        // 1. 12-hour check-in (highest priority; prompts Trim End Time)
        if (elapsedMs >= DURATION_CHECKIN_12H_MS && !input.checkin12hSent) {
            return ShiftReminderDecision(
                kind = ShiftReminderKind.DURATION_12H,
                title = "Shift still active ($elapsedLabel)",
                message = "Still dashing? Your shift has been active for $elapsedLabel — tap to end or trim end time.",
                elapsedMs = elapsedMs,
                shouldPromptTrim = true,
            )
        }

        // 2. 8-hour check-in
        if (elapsedMs >= DURATION_CHECKIN_8H_MS && !input.checkin8hSent) {
            return ShiftReminderDecision(
                kind = ShiftReminderKind.DURATION_8H,
                title = "8-hour shift check-in",
                message = "Still dashing? Your shift has been active for $elapsedLabel — tap to end.",
                elapsedMs = elapsedMs,
                shouldPromptTrim = false,
            )
        }

        // 3. Idle / stationary check (< 0.1 mi for 45-60 min with zero offers logged)
        if (input.offersLoggedCount <= 0 && !input.idleReminderSent) {
            val anchorAtMs = if (input.idleAnchorAtMs > 0L) input.idleAnchorAtMs else input.startedAtMs
            val idleMs = input.nowMs - anchorAtMs
            if (idleMs >= IDLE_DURATION_THRESHOLD_MS) {
                val movedDistance = if (
                    input.idleAnchorLat != null &&
                    input.idleAnchorLng != null &&
                    input.lastLat != null &&
                    input.lastLng != null
                ) {
                    GeoMath.haversineMiles(
                        input.idleAnchorLat,
                        input.idleAnchorLng,
                        input.lastLat,
                        input.lastLng,
                    )
                } else {
                    0.0
                }
                if (movedDistance < IDLE_DISTANCE_THRESHOLD_MILES) {
                    return ShiftReminderDecision(
                        kind = ShiftReminderKind.IDLE_STATIONARY,
                        title = "Still dashing?",
                        message = "Still dashing? Your shift has been active for $elapsedLabel — tap to end.",
                        elapsedMs = elapsedMs,
                        shouldPromptTrim = false,
                    )
                }
            }
        }

        return ShiftReminderDecision(kind = null, elapsedMs = elapsedMs)
    }

    fun isShiftOver12Hours(snapshot: ShiftSnapshot, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (!snapshot.isActive || snapshot.startedAtMs <= 0L) return false
        return (nowMs - snapshot.startedAtMs) >= DURATION_CHECKIN_12H_MS
    }
}
