package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OrderCompletionParser
import app.thegigcompanion.capture.OrderCompletionSummary
import app.thegigcompanion.capture.ScreenReadContext
import java.util.Locale

/**
 * Read-only order-completion / trip-summary parser for Walmart Spark Driver
 * (`com.walmart.sparkdriver`).
 *
 * Trigger conditions:
 * - Strictly gated behind `isShiftActive == true`
 * - Package must resolve to [GigPlatform.WALMART_SPARK] (`com.walmart.sparkdriver`)
 * - Screen must match a Spark trip/delivery completion anchor AND pass false-positive guards.
 * - Never throws on partial or malformed text nodes; fails silently with `null`.
 */
class SparkCompletionParser : OrderCompletionParser {

    override val platform: GigPlatform = GigPlatform.WALMART_SPARK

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
                key.contains("trip_earnings") ||
                    key.contains("trip_total") ||
                    key.contains("estimated_total") ||
                    key.contains("confirmed_earnings")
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

        val hasSummaryHeader = joined.contains("trip summary") || joined.contains("thanks for delivering")
        val hasPayCue = joined.contains("trip earnings") ||
            joined.contains("confirmed earnings") ||
            joined.contains("delivery pay") ||
            joined.contains("unconfirmed tip") ||
            joined.contains("estimated earnings")
        return hasSummaryHeader && hasPayCue
    }

    private fun isSectionLabel(line: String): Boolean {
        val lower = line.trim().lowercase(Locale.US)
        return TOTAL_PAY_LABEL_REGEX.containsMatchIn(line) ||
            BASE_PAY_LABEL_REGEX.containsMatchIn(line) ||
            TIP_LABEL_REGEX.containsMatchIn(line) ||
            lower.contains("distance") ||
            lower.contains("total miles") ||
            lower.contains("trip time") ||
            lower.contains("duration") ||
            lower.contains("done") ||
            lower.contains("home")
    }

    companion object {
        private val DIRECT_COMPLETION_ANCHORS = listOf(
            "trip completed",
            "trip complete",
            "completed trip",
            "delivery completed",
            "delivery complete",
            "all stops completed",
            "order completed",
            "order complete",
        )

        private val TOTAL_PAY_LABEL_REGEX = Regex(
            """(?i)\b(?:trip\s+earnings|total\s+earnings|estimated\s+total|estimated\s+earnings|confirmed\s+earnings|trip\s+total|total\s+payout|total)\b""",
        )
        private val BASE_PAY_LABEL_REGEX = Regex(
            """(?i)\b(?:delivery\s+pay|base\s+pay|trip\s+pay|shop\s*(?:&|and)\s*deliver\s+pay)\b""",
        )
        private val TIP_LABEL_REGEX = Regex(
            """(?i)\b(?:unconfirmed\s+tips?|confirmed\s+tips?|customer\s+tips?|tips?)\b""",
        )
        private val TIP_NOTE_NOISE_REGEX = Regex(
            """(?i)\b(?:customers?\s+have|24\s+hours|after\s+delivery|subject\s+to\s+change)\b""",
        )
    }
}
