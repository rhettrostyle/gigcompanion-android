package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OrderCompletionParser
import app.thegigcompanion.capture.OrderCompletionSummary
import app.thegigcompanion.capture.ScreenReadContext
import java.util.Locale

/**
 * Read-only order-completion / delivery-summary parser for Grubhub for Drivers
 * (`com.grubhub.driver`).
 *
 * Trigger conditions:
 * - Strictly gated behind `isShiftActive == true`
 * - Package must resolve to [GigPlatform.GRUBHUB] (`com.grubhub.driver`)
 * - Screen must match a Grubhub delivery/task completion anchor AND pass false-positive guards.
 * - Never throws on partial or malformed text nodes; fails silently with `null`.
 */
class GrubhubCompletionParser : OrderCompletionParser {

    override val platform: GigPlatform = GigPlatform.GRUBHUB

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
                key.contains("total_pay") ||
                    key.contains("delivery_total") ||
                    key.contains("order_total") ||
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

        val hasSummaryCue = joined.contains("delivery summary") || joined.contains("you earned")
        val hasPayCue = joined.contains("delivery pay") ||
            joined.contains("time & mileage") ||
            joined.contains("time and mileage") ||
            joined.contains("diner tip") ||
            joined.contains("total pay")
        return hasSummaryCue && hasPayCue
    }

    private fun isSectionLabel(line: String): Boolean {
        val lower = line.trim().lowercase(Locale.US)
        return TOTAL_PAY_LABEL_REGEX.containsMatchIn(line) ||
            BASE_PAY_LABEL_REGEX.containsMatchIn(line) ||
            TIP_LABEL_REGEX.containsMatchIn(line) ||
            lower.contains("distance") ||
            lower.contains("mileage") ||
            lower.contains("duration") ||
            lower.contains("delivery time") ||
            lower.contains("done") ||
            lower.contains("continue")
    }

    companion object {
        private val DIRECT_COMPLETION_ANCHORS = listOf(
            "delivery complete",
            "delivery completed",
            "order complete",
            "order completed",
            "drop-off complete",
            "dropoff complete",
            "task completed",
            "all tasks completed",
        )

        private val TOTAL_PAY_LABEL_REGEX = Regex(
            """(?i)\b(?:total\s+pay|total\s+earnings|order\s+total|delivery\s+total|you\s+earned|total)\b""",
        )
        private val BASE_PAY_LABEL_REGEX = Regex(
            """(?i)\b(?:delivery\s+pay|base\s+pay|time\s*(?:&|and)\s*mileage|mileage\s+pay)\b""",
        )
        private val TIP_LABEL_REGEX = Regex(
            """(?i)\b(?:diner\s+tips?|customer\s+tips?|tips?)\b""",
        )
        private val TIP_NOTE_NOISE_REGEX = Regex(
            """(?i)\b(?:includes?\s+tip|incl\.?\s+tip)\b""",
        )
    }
}
