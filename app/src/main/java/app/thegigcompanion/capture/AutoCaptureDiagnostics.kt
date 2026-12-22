package app.thegigcompanion.capture

import java.util.Locale

data class AutoCaptureDiagnosticsSnapshot(
    val accessibilityBound: Boolean = false,
    val notificationListenerBound: Boolean = false,
    val lastAllowlistedPackage: String? = null,
    val lastEventSource: String? = null,
    val lastEventAtMs: Long = 0L,
    val lastOutcomeReason: String? = null,
    val nonAllowlistedDroppedCount: Int = 0,
)

/**
 * Privacy-safe, in-memory diagnostic telemetry for debugging auto-capture behavior.
 *
 * Strict privacy guarantee:
 * - NEVER logs or stores raw screen text, notification text, SMS, OTP codes, or banking content.
 * - NEVER records package names for non-allowlisted apps — only increments a generic
 *   `nonAllowlistedDroppedCount` counter.
 */
object AutoCaptureDiagnostics {

    @Volatile
    private var snapshot = AutoCaptureDiagnosticsSnapshot()

    @Synchronized
    fun setAccessibilityBound(bound: Boolean) {
        snapshot = snapshot.copy(accessibilityBound = bound)
    }

    @Synchronized
    fun setNotificationListenerBound(bound: Boolean) {
        snapshot = snapshot.copy(notificationListenerBound = bound)
    }

    /**
     * Increments only the generic non-allowlisted drop counter (never stores package name or content).
     */
    @Synchronized
    fun recordNonAllowlistedDrop() {
        snapshot = snapshot.copy(
            nonAllowlistedDroppedCount = snapshot.nonAllowlistedDroppedCount + 1,
        )
    }

    /**
     * Records a sanitized diagnostic reason strictly for an allowlisted gig package.
     * Any non-allowlisted package is routed to [recordNonAllowlistedDrop] without storing its name.
     */
    @Synchronized
    fun recordAllowlistedEvent(
        packageName: String?,
        source: String,
        reason: String,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        if (!GigPlatform.isAllowed(packageName)) {
            recordNonAllowlistedDrop()
            return
        }
        val cleanPkg = packageName!!.trim()
        val cleanSource = source.trim().take(16)
        val cleanReason = reason.trim().replace(Regex("""\s+"""), " ").take(96)
        snapshot = snapshot.copy(
            lastAllowlistedPackage = cleanPkg,
            lastEventSource = cleanSource,
            lastEventAtMs = timestampMs,
            lastOutcomeReason = cleanReason,
        )
    }

    fun read(): AutoCaptureDiagnosticsSnapshot = snapshot

    @Synchronized
    fun resetForTest() {
        snapshot = AutoCaptureDiagnosticsSnapshot()
    }

    fun formatOfferParseReason(offer: OfferSnapshot): String {
        val pay = offer.payoutUsd
        val miles = offer.miles
        return when {
            pay != null && miles != null ->
                String.format(Locale.US, "Parsed: $%.2f (%.1f mi)", pay, miles)
            pay != null && miles == null ->
                String.format(Locale.US, "Parse failed: missing miles ($%.2f)", pay)
            pay == null && miles != null ->
                String.format(Locale.US, "Parse failed: missing payout (%.1f mi)", miles)
            else -> "Parse failed: missing payout & miles"
        }
    }

    fun formatSummary(
        diag: AutoCaptureDiagnosticsSnapshot,
        isShiftActive: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val a11yState = if (diag.accessibilityBound) "Bound" else "Unbound"
        val notifState = if (diag.notificationListenerBound) "Bound" else "Unbound"
        val lastLine = if (diag.lastAllowlistedPackage != null && diag.lastEventAtMs > 0L) {
            val ageSec = ((nowMs - diag.lastEventAtMs).coerceAtLeast(0L) / 1000L)
            val src = diag.lastEventSource?.let { "[$it] " } ?: ""
            val reason = diag.lastOutcomeReason ?: "Seen"
            "Last: $src${diag.lastAllowlistedPackage} (${ageSec}s ago) · $reason"
        } else {
            "Last: none yet (waiting for allowlisted gig app)"
        }
        return buildString {
            append("Services: A11y=").append(a11yState)
            append(" · Notif=").append(notifState).append('\n')
            append("ShiftStateStore.isActive=").append(isShiftActive).append('\n')
            append(lastLine).append('\n')
            append("Non-allowlisted dropped: ").append(diag.nonAllowlistedDroppedCount)
        }
    }
}
