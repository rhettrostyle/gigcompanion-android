package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OrderCompletionParser
import app.thegigcompanion.capture.OrderCompletionSummary
import app.thegigcompanion.capture.ScreenReadContext
import java.util.Locale

/**
 * Read-only order-completion / trip-summary parser for Uber Driver / Uber Eats
 * (`com.ubercab.driver`).
 *
 * Trigger conditions:
 * - Strictly gated behind `isShiftActive == true`
 * - Package must resolve to [GigPlatform.UBER_EATS] (`com.ubercab.driver`)
 * - Screen must match an explicit Uber delivery/trip completion anchor AND pass
 *   false-positive guards (rejecting incoming offers, active navigation, and earnings lists).
 * - Never throws on partial or malformed text nodes; fails silently with `null`.
 */
class UberEatsCompletionParser : OrderCompletionParser {

    override val platform: GigPlatform = GigPlatform.UBER_EATS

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
                key.contains("your_earnings") ||
                    key.contains("trip_total") ||
                    key.contains("delivery_total") ||
                    key.contains("total_earned")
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
        val hasDirectCompletionAnchor = DIRECT_COMPLETION_ANCHORS.any { joined.contains(it) }
        if (hasDirectCompletionAnchor) return true

        val hasTripSummaryHeader = joined.contains("trip details") ||
            joined.contains("delivery summary") ||
            joined.contains("trip summary")
        val hasEarningsRow = joined.contains("your earnings") ||
            joined.contains("you earned") ||
            joined.contains("total earned") ||
            joined.contains("fare")
        return hasTripSummaryHeader && hasEarningsRow
    }

    private fun isSectionLabel(line: String): Boolean {
        val lower = line.trim().lowercase(Locale.US)
        return TOTAL_PAY_LABEL_REGEX.containsMatchIn(line) ||
            BASE_PAY_LABEL_REGEX.containsMatchIn(line) ||
            TIP_LABEL_REGEX.containsMatchIn(line) ||
            lower.contains("distance") ||
            lower.contains("duration") ||
            lower.contains("time") ||
            lower.contains("done") ||
            lower.contains("continue")
    }

    companion object {
        private val DIRECT_COMPLETION_ANCHORS = listOf(
            "delivery completed",
            "delivery complete",
            "trip completed",
            "trip complete",
            "thanks for delivering",
            "order delivered",
            "deliveries completed",
        )

        private val TOTAL_PAY_LABEL_REGEX = Regex(
            """(?i)\b(?:your\s+earnings|total\s+earned|you\s+earned|estimated\s+total|trip\s+total|delivery\s+total|total\s+payout|total)\b""",
        )
        private val BASE_PAY_LABEL_REGEX = Regex(
            """(?i)\b(?:base\s+fare|base\s+pay|net\s+fare|trip\s+fare|delivery\s+fare|fare|base)\b""",
        )
        private val TIP_LABEL_REGEX = Regex(
            """(?i)\b(?:customer\s+tips?|expected\s+tips?|upfront\s+tips?|tips?)\b""",
        )
        private val TIP_NOTE_NOISE_REGEX = Regex(
            """(?i)\b(?:incl\.?|includes?|adjust|up\s+to\s+1\s+hour|after\s+delivery|estimate\s+for\s+this\s+trip)\b""",
        )
    }
}
