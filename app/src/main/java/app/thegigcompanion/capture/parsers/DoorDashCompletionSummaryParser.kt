package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.DoorDashCompletionSummary
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.ScreenReadContext
import java.util.Locale

/**
 * Read-only parser for the DoorDash Dasher (`com.dd.driver`) order-completion summary screen.
 *
 * Trigger conditions:
 * - Strictly gated behind `isShiftActive == true`
 * - Package must be `com.dd.driver`
 * - Both screen anchors ("This dash so far" and "Continue dashing") must be visible in the node tree
 *
 * Never throws on partial or slightly reworded UI text; fails silently and returns `null` if
 * gated off, wrong package, or either trigger anchor is missing.
 */
class DoorDashCompletionSummaryParser {

    fun parse(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): DoorDashCompletionSummary? {
        if (!isShiftActive) return null
        if (GigPlatform.fromPackage(context.packageName) != GigPlatform.DOORDASH) return null

        return try {
            val orderedLines = collectOrderedLines(context)
            if (orderedLines.isEmpty()) return null

            val allTextsLower = buildAllLowerTexts(context, orderedLines)
            val hasDashSoFarAnchor = allTextsLower.any { it.contains(ANCHOR_THIS_DASH_SO_FAR) }
            val hasContinueDashingAnchor = allTextsLower.any { it.contains(ANCHOR_CONTINUE_DASHING) }
            if (!hasDashSoFarAnchor || !hasContinueDashingAnchor) {
                return null
            }

            val dashTotal = extractDashTotal(orderedLines, context.viewIdToText)
            val onlineTimeMinutes = extractOnlineTimeMinutes(orderedLines, context.viewIdToText)
            val (offersAccepted, offersTotal) = extractOffersRatio(orderedLines, context.viewIdToText)
            val offerPayout = extractOfferPayout(orderedLines, context.viewIdToText)
            val basePay = extractBreakdownCurrency(orderedLines, BASE_PAY_LABEL_REGEX, excludeRegex = null)
            val customerTip = extractBreakdownCurrency(
                orderedLines,
                CUSTOMER_TIP_LABEL_REGEX,
                excludeRegex = INCLUDED_TIPS_NOISE_REGEX,
            )
            val isPriorityTier = detectPriorityTier(allTextsLower)

            DoorDashCompletionSummary(
                capturedAtMs = context.capturedAtMs,
                dashTotal = dashTotal,
                onlineTimeMinutes = onlineTimeMinutes,
                offersAccepted = offersAccepted,
                offersTotal = offersTotal,
                offerPayout = offerPayout,
                basePay = basePay,
                customerTip = customerTip,
                isPriorityTier = isPriorityTier,
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Preserves exact DFS node order AND duplicate text values (e.g., "$7.00" appearing for both
     * "This dash so far" and "This offer").
     */
    private fun collectOrderedLines(context: ScreenReadContext): List<String> {
        val source = if (context.visibleTexts.isNotEmpty()) {
            context.visibleTexts
        } else {
            context.viewIdToText.values.toList()
        }
        val result = ArrayList<String>(source.size + 4)
        for (raw in source) {
            if (raw.isBlank()) continue
            raw.split('\n', '|').forEach { part ->
                val clean = part.trim()
                if (clean.isNotEmpty()) result.add(clean)
            }
        }
        return result
    }

    private fun buildAllLowerTexts(
        context: ScreenReadContext,
        orderedLines: List<String>,
    ): List<String> {
        val combined = ArrayList<String>(orderedLines.size + context.viewIdToText.size + 1)
        context.windowTitle?.trim()?.takeIf { it.isNotEmpty() }?.let {
            combined.add(it.lowercase(Locale.US))
        }
        orderedLines.forEach { combined.add(it.lowercase(Locale.US)) }
        context.viewIdToText.values.forEach { raw ->
            val trimmed = raw.trim()
            if (trimmed.isNotEmpty()) {
                combined.add(trimmed.lowercase(Locale.US))
            }
        }
        return combined
    }

    private fun extractDashTotal(
        lines: List<String>,
        viewIdToText: Map<String, String>,
    ): Double? {
        val anchorIdx = lines.indexOfFirst {
            it.lowercase(Locale.US).contains(ANCHOR_THIS_DASH_SO_FAR)
        }
        if (anchorIdx >= 0) {
            extractAssociatedCurrency(lines, anchorIdx, allowPreceding = true)?.let { return it }
        }
        return extractCurrencyFromViewId(viewIdToText) { key ->
            key.contains("dash_total") || key.contains("this_dash") || key.contains("dash_earnings")
        }
    }

    private fun extractOfferPayout(
        lines: List<String>,
        viewIdToText: Map<String, String>,
    ): Double? {
        val anchorIdx = lines.indexOfFirst { isThisOfferRowLabel(it) }
        if (anchorIdx >= 0) {
            extractAssociatedCurrency(lines, anchorIdx, allowPreceding = true)?.let { return it }
        }
        return extractCurrencyFromViewId(viewIdToText) { key ->
            key.contains("this_offer") || key.contains("offer_payout") || key.contains("offer_total")
        }
    }

    private fun extractBreakdownCurrency(
        lines: List<String>,
        labelRegex: Regex,
        excludeRegex: Regex?,
    ): Double? {
        // "DoorDash pay" can be a heading with no amount above the real "Base pay" row, so try each match.
        return lines.indices
            .filter { i ->
                labelRegex.containsMatchIn(lines[i]) &&
                    (excludeRegex == null || !excludeRegex.containsMatchIn(lines[i]))
            }
            .firstNotNullOfOrNull { extractAssociatedCurrency(lines, it, allowPreceding = false) }
    }

    private fun extractAssociatedCurrency(
        lines: List<String>,
        anchorIdx: Int,
        allowPreceding: Boolean,
    ): Double? {
        // 1. Same line as the anchor label
        parseCurrency(lines[anchorIdx])?.let { return it }

        // 2. Immediately following 1-2 lines before hitting another section label
        val maxForward = minOf(lines.lastIndex, anchorIdx + 2)
        for (i in (anchorIdx + 1)..maxForward) {
            val candidate = lines[i]
            if (isAnySectionLabel(candidate)) break
            parseCurrency(candidate)?.let { return it }
        }

        // 3. Immediately preceding line (for value-above-label card layouts)
        if (allowPreceding && anchorIdx > 0) {
            val prev = lines[anchorIdx - 1]
            val prevOwner = if (anchorIdx >= 2) lines[anchorIdx - 2] else null
            val ownedByPreviousLabel = prevOwner != null && isAnySectionLabel(prevOwner)
            if (!isAnySectionLabel(prev) && !ownedByPreviousLabel) {
                parseCurrency(prev)?.let { return it }
            }
        }

        return null
    }

    private fun extractOnlineTimeMinutes(
        lines: List<String>,
        viewIdToText: Map<String, String>,
    ): Int? {
        var anchorIdx = lines.indexOfFirst {
            it.lowercase(Locale.US).contains(LABEL_TOTAL_ONLINE_TIME)
        }
        if (anchorIdx < 0) {
            anchorIdx = lines.indexOfFirst {
                it.lowercase(Locale.US).contains(LABEL_ONLINE_TIME_FALLBACK)
            }
        }
        if (anchorIdx >= 0) {
            parseDurationMinutes(lines[anchorIdx])?.let { return it }

            val maxForward = minOf(lines.lastIndex, anchorIdx + 2)
            for (i in (anchorIdx + 1)..maxForward) {
                val candidate = lines[i]
                if (isAnySectionLabel(candidate)) break
                parseDurationMinutes(candidate)?.let { return it }
            }

            if (anchorIdx > 0) {
                val prev = lines[anchorIdx - 1]
                val prevOwner = if (anchorIdx >= 2) lines[anchorIdx - 2] else null
                val ownedByPreviousLabel = prevOwner != null && isAnySectionLabel(prevOwner)
                if (!isAnySectionLabel(prev) && !ownedByPreviousLabel) {
                    parseDurationMinutes(prev)?.let { return it }
                }
            }
        }

        viewIdToText.entries.firstOrNull { (id, _) ->
            val key = id.lowercase(Locale.US)
            key.contains("online_time") || key.contains("dash_time")
        }?.let { (_, value) ->
            parseDurationMinutes(value)?.let { return it }
        }

        return null
    }

    private fun extractOffersRatio(
        lines: List<String>,
        viewIdToText: Map<String, String>,
    ): Pair<Int?, Int?> {
        val anchorIdx = lines.indexOfFirst {
            it.lowercase(Locale.US).contains(LABEL_OFFERS_ACCEPTED)
        }
        if (anchorIdx >= 0) {
            parseOfferRatio(lines[anchorIdx], allowSlashFallback = true)?.let { return it }

            val maxForward = minOf(lines.lastIndex, anchorIdx + 2)
            for (i in (anchorIdx + 1)..maxForward) {
                val candidate = lines[i]
                if (isAnySectionLabel(candidate)) break
                parseOfferRatio(candidate, allowSlashFallback = true)?.let { return it }
            }

            if (anchorIdx > 0) {
                val prev = lines[anchorIdx - 1]
                if (!isAnySectionLabel(prev)) {
                    parseOfferRatio(prev, allowSlashFallback = true)?.let { return it }
                }
            }
        }

        // Fallback: scan lines for explicit "<accepted> out of <total>" phrasing
        for (line in lines) {
            parseOfferRatio(line, allowSlashFallback = false)?.let { return it }
        }

        viewIdToText.entries.firstOrNull { (id, _) ->
            val key = id.lowercase(Locale.US)
            key.contains("offers_accepted") || key.contains("acceptance")
        }?.let { (_, value) ->
            parseOfferRatio(value, allowSlashFallback = true)?.let { return it }
        }

        return null to null
    }

    private fun detectPriorityTier(allTextsLower: List<String>): Boolean {
        return allTextsLower.any { line ->
            line.contains("priority for this offer") ||
                line.contains("priority access") ||
                line.contains("high priority") ||
                (
                    line.contains("priority") &&
                        (
                            line.contains("platinum") ||
                                line.contains("gold") ||
                                line.contains("silver") ||
                                line.contains("status") ||
                                line.contains("tier") ||
                                line.contains("offer")
                            )
                    )
        }
    }

    private fun extractCurrencyFromViewId(
        viewIdToText: Map<String, String>,
        keyMatcher: (String) -> Boolean,
    ): Double? {
        return viewIdToText.entries.firstOrNull { (id, _) ->
            keyMatcher(id.lowercase(Locale.US))
        }?.let { (_, value) -> parseCurrency(value) }
    }

    private fun isThisOfferRowLabel(line: String): Boolean {
        val lower = line.trim().lowercase(Locale.US)
        if (lower.contains("priority")) return false
        return THIS_OFFER_ROW_REGEX.containsMatchIn(lower)
    }

    private fun isAnySectionLabel(line: String): Boolean {
        val lower = line.trim().lowercase(Locale.US)
        return lower.contains(ANCHOR_THIS_DASH_SO_FAR) ||
            lower.contains(ANCHOR_CONTINUE_DASHING) ||
            lower.contains(LABEL_TOTAL_ONLINE_TIME) ||
            lower.contains(LABEL_ONLINE_TIME_FALLBACK) ||
            lower.contains(LABEL_OFFERS_ACCEPTED) ||
            isThisOfferRowLabel(line) ||
            BASE_PAY_LABEL_REGEX.containsMatchIn(line) ||
            (CUSTOMER_TIP_LABEL_REGEX.containsMatchIn(line) && !INCLUDED_TIPS_NOISE_REGEX.containsMatchIn(line)) ||
            OTHER_BREAKDOWN_LABEL_REGEX.containsMatchIn(line) ||
            lower.contains("priority for this offer")
    }

    companion object {
        private const val ANCHOR_THIS_DASH_SO_FAR = "this dash so far"
        private const val ANCHOR_CONTINUE_DASHING = "continue dashing"
        private const val LABEL_TOTAL_ONLINE_TIME = "total online time"
        private const val LABEL_ONLINE_TIME_FALLBACK = "online time"
        private const val LABEL_OFFERS_ACCEPTED = "offers accepted"

        private val CURRENCY_REGEX = Regex("""\$\s*(\d{1,4}(?:,\d{3})*(?:\.\d{1,2})?)""")
        private val PER_UNIT_CURRENCY_REGEX = Regex(
            """\$\s*\d+(?:\.\d{1,2})?\s*/\s*(?:mi|mile|hr|hour|item)""",
            RegexOption.IGNORE_CASE,
        )

        private val HOURS_AND_MINS_REGEX = Regex(
            """(\d{1,2})\s*(?:hrs?|hours?|h)\s*(?:,|\band\b)?\s*(\d{1,2})\s*(?:mins?|minutes?|m)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val MINS_ONLY_REGEX = Regex(
            """(\d{1,4})\s*(?:mins?|minutes?|m)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val HOURS_ONLY_REGEX = Regex(
            """(\d{1,2})\s*(?:hrs?|hours?|h)\b""",
            RegexOption.IGNORE_CASE,
        )

        private val OUT_OF_RATIO_REGEX = Regex(
            """(\d{1,4})\s+out\s+of\s+(\d{1,4})""",
            RegexOption.IGNORE_CASE,
        )
        private val SLASH_RATIO_REGEX = Regex("""\b(\d{1,4})\s*/\s*(\d{1,4})\b""")

        private val BASE_PAY_LABEL_REGEX = Regex(
            """\b(?:doordash\s+)?base\s+pay\b|\bdoordash\s+pay\b|\bdasher\s+pay\b""",
            RegexOption.IGNORE_CASE,
        )
        private val CUSTOMER_TIP_LABEL_REGEX = Regex(
            """\b(?:customer\s+)?tips?\b""",
            RegexOption.IGNORE_CASE,
        )
        private val INCLUDED_TIPS_NOISE_REGEX = Regex(
            """\b(?:incl\.?|including|includes)\s*(?:expected\s*)?tips?\b|\btips?\s+included\b""",
            RegexOption.IGNORE_CASE,
        )
        private val OTHER_BREAKDOWN_LABEL_REGEX = Regex(
            """\b(?:peak\s+pay|promo|promotions?|incentive|challenge|streak|extra\s+pay)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val THIS_OFFER_ROW_REGEX = Regex(
            """^(?:\$\s*\d+(?:,\d{3})*(?:\.\d{1,2})?\s+)?this\s+offer(?:\b|[:(\s▾⌄^])""",
        )

        internal fun parseCurrency(text: String): Double? {
            if (PER_UNIT_CURRENCY_REGEX.containsMatchIn(text)) return null
            val match = CURRENCY_REGEX.find(text) ?: return null
            val value = match.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null
            if (!value.isFinite() || value < 0.0 || value > 5000.0) return null
            return value
        }

        internal fun parseDurationMinutes(text: String): Int? {
            HOURS_AND_MINS_REGEX.find(text)?.let { m ->
                val hrs = m.groupValues[1].toIntOrNull() ?: return null
                val mins = m.groupValues[2].toIntOrNull() ?: return null
                val total = hrs * 60 + mins
                return if (total in 0..1440) total else null
            }
            MINS_ONLY_REGEX.find(text)?.let { m ->
                val mins = m.groupValues[1].toIntOrNull() ?: return null
                return if (mins in 0..1440) mins else null
            }
            HOURS_ONLY_REGEX.find(text)?.let { m ->
                val hrs = m.groupValues[1].toIntOrNull() ?: return null
                val total = hrs * 60
                return if (total in 0..1440) total else null
            }
            return null
        }

        internal fun parseOfferRatio(
            text: String,
            allowSlashFallback: Boolean,
        ): Pair<Int?, Int?>? {
            OUT_OF_RATIO_REGEX.find(text)?.let { m ->
                val accepted = m.groupValues[1].toIntOrNull() ?: return null
                val total = m.groupValues[2].toIntOrNull() ?: return null
                if (accepted >= 0 && total >= 0) return accepted to total
            }
            if (allowSlashFallback) {
                SLASH_RATIO_REGEX.find(text)?.let { m ->
                    val accepted = m.groupValues[1].toIntOrNull() ?: return null
                    val total = m.groupValues[2].toIntOrNull() ?: return null
                    if (accepted >= 0 && total >= 0) return accepted to total
                }
            }
            return null
        }
    }
}
