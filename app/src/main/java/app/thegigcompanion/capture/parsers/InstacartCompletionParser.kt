package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OrderCompletionParser
import app.thegigcompanion.capture.OrderCompletionSummary
import app.thegigcompanion.capture.ScreenReadContext
import java.util.Locale

/**
 * Read-only order-completion / batch-summary parser for Instacart Shopper
 * (`com.instacart.shopper`, `com.instacart.client.shopper`).
 *
 * Trigger conditions:
 * - Strictly gated behind `isShiftActive == true`
 * - Package must resolve to [GigPlatform.INSTACART]
 * - Screen must match an Instacart batch/delivery completion anchor AND pass false-positive guards.
 * - Never throws on partial or malformed text nodes; fails silently with `null`.
 */
class InstacartCompletionParser : OrderCompletionParser {

    override val platform: GigPlatform = GigPlatform.INSTACART

    override fun parse(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): OrderCompletionSummary? {
        if (!isShiftActive) return null
        if (GigPlatform.fromPackage(context.packageName) != platform) return null

        return try {
            val orderedLines = CompletionParserHelpers.collectOrderedLines(context)
            if (orderedLines.isEmpty()) return null

            val allLower = CompletionParserHelpers.buildAllLowerTexts(context, orderedLines)
            if (CompletionParserHelpers.isFalsePositiveScreen(orderedLines, allLower)) {
                return null
            }
            if (!matchesCompletionAnchor(allLower)) {
                return null
            }

            val explicitTotal = CompletionParserHelpers.extractLabeledCurrency(
                lines = orderedLines,
                labelRegex = TOTAL_PAY_LABEL_REGEX,
                allowPreceding = true,
                allowZero = false,
                isSectionLabel = ::isSectionLabel,
            ) ?: CompletionParserHelpers.extractCurrencyFromViewId(
                context.viewIdToText,
                allowZero = false,
            ) { key ->
                key.contains("batch_total") ||
                    key.contains("batch_earnings") ||
                    key.contains("total_earnings")
            }

            val basePay = CompletionParserHelpers.extractLabeledCurrency(
                lines = orderedLines,
                labelRegex = BASE_PAY_LABEL_REGEX,
                excludeRegex = TOTAL_PAY_LABEL_REGEX,
                allowPreceding = false,
                allowZero = false,
                isSectionLabel = ::isSectionLabel,
            )

            val tip = CompletionParserHelpers.extractLabeledCurrency(
                lines = orderedLines,
                labelRegex = TIP_LABEL_REGEX,
                excludeRegex = TIP_NOTE_NOISE_REGEX,
                allowPreceding = false,
                allowZero = true,
                isSectionLabel = ::isSectionLabel,
            )

            val payoutUsd = CompletionParserHelpers.resolveTotalPayout(
                explicitTotal = explicitTotal,
                basePay = basePay,
                tip = tip,
            ) ?: return null

            val distanceMiles = CompletionParserHelpers.extractDistanceMiles(
                lines = orderedLines,
                viewIdToText = context.viewIdToText,
                isSectionLabel = ::isSectionLabel,
            )
            val durationMinutes = CompletionParserHelpers.extractDurationMinutes(
                lines = orderedLines,
                viewIdToText = context.viewIdToText,
                isSectionLabel = ::isSectionLabel,
            )
            val orderCount = CompletionParserHelpers.extractOrderCount(orderedLines, allLower)

            OrderCompletionSummary(
                platform = platform.displayName,
                gigPlatform = platform,
                capturedAtMs = context.capturedAtMs,
                payoutUsd = payoutUsd,
                basePayUsd = basePay,
                tipUsd = tip,
                distanceMiles = distanceMiles,
                durationMinutes = durationMinutes,
                orderCount = orderCount,
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun matchesCompletionAnchor(allLower: List<String>): Boolean {
        val joined = allLower.joinToString(" ")
        if (DIRECT_COMPLETION_ANCHORS.any { joined.contains(it) }) return true

        val hasBatchHeader = joined.contains("batch summary") || joined.contains("great job")
        val hasPayCue = joined.contains("batch pay") ||
            joined.contains("batch earnings") ||
            joined.contains("total earnings") ||
            joined.contains("instacart payment")
        return hasBatchHeader && hasPayCue
    }

    private fun isSectionLabel(line: String): Boolean {
        val lower = line.trim().lowercase(Locale.US)
        return TOTAL_PAY_LABEL_REGEX.containsMatchIn(line) ||
            BASE_PAY_LABEL_REGEX.containsMatchIn(line) ||
            TIP_LABEL_REGEX.containsMatchIn(line) ||
            lower.contains("distance") ||
            lower.contains("active time") ||
            lower.contains("batch time") ||
            lower.contains("total time") ||
            lower.contains("done") ||
            lower.contains("back to dashboard")
    }

    companion object {
        private val DIRECT_COMPLETION_ANCHORS = listOf(
            "batch complete",
            "batch completed",
            "delivery complete",
            "delivery completed",
            "order complete",
            "order completed",
            "thanks for shopping",
            "all orders delivered",
        )

        private val TOTAL_PAY_LABEL_REGEX = Regex(
            """(?i)\b(?:total\s+earnings|batch\s+earnings|batch\s+total|estimated\s+total|total\s+payout|you\s+earned|total)\b""",
        )
        private val BASE_PAY_LABEL_REGEX = Regex(
            """(?i)\b(?:batch\s+pay|instacart\s+payment|base\s+pay)\b""",
        )
        private val TIP_LABEL_REGEX = Regex(
            """(?i)\b(?:customer\s+tips?|pending\s+tips?|tips?)\b""",
        )
        private val TIP_NOTE_NOISE_REGEX = Regex(
            """(?i)\b(?:customers?\s+have|to\s+adjust|to\s+update|2\s+hours|24\s+hours)\b""",
        )
    }
}
