package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.ScreenReadContext
import java.util.Locale

/**
 * Shared, read-only text-node extraction and false-positive guard helpers for
 * order-completion / trip-summary parsers.
 *
 * Raw screen text is processed strictly in-memory and never logged or persisted.
 */
internal object CompletionParserHelpers {

    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val CURRENCY_REGEX = Regex("""\$\s*(\d{1,4}(?:,\d{3})*(?:\.\d{1,2})?)""")
    private val PER_UNIT_CURRENCY_REGEX = Regex(
        """\$\s*\d+(?:\.\d{1,2})?\s*/\s*(?:mi|mile|hr|hour|item|min)""",
        RegexOption.IGNORE_CASE,
    )
    private val HOURS_MINS_REGEX = Regex(
        """\b(\d{1,2})\s*(?:hr|hrs|hour|hours|h)\s*(\d{1,2})\s*(?:min|mins|minute|minutes|m)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MINS_SECS_REGEX = Regex(
        """\b(\d{1,3})\s*(?:min|mins|m)\s*(\d{1,2})\s*(?:sec|secs|s)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val MINS_ONLY_REGEX = Regex(
        """\b(\d{1,3})\s*(?:min|mins|minute|minutes)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HOURS_ONLY_REGEX = Regex(
        """\b(\d{1,2})\s*(?:hr|hrs|hour|hours)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val HH_MM_SS_REGEX = Regex("""\b(\d{1,2}):([0-5]\d):([0-5]\d)\b""")
    private val MILES_REGEX = Regex(
        """\b(\d{1,3}(?:\.\d{1,2})?)\s*(?:mi|miles?)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val STACKED_COUNT_REGEX = Regex(
        """\b(\d{1,2})\s*(?:-\s*)?(?:orders?|deliveries|stops?|trips?|drop-?offs?|customers?|diners?|tasks?|shop\s*(?:&|and)\s*deliver)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val BATCH_OF_COUNT_REGEX = Regex(
        """\b(?:batch|bundle|stack)\s+of\s+(\d{1,2})\b""",
        RegexOption.IGNORE_CASE,
    )

    private val OFFER_BUTTON_EXACT = setOf(
        "accept",
        "accept offer",
        "accept batch",
        "accept delivery",
        "decline",
        "reject",
        "reject offer",
        "hide batch",
        "match",
    )

    private val OFFER_SCREEN_CUES = listOf(
        "tap to accept",
        "offer expires",
        "round robin",
        "first come, first serve",
        "first come first serve",
        "trip radar",
        "just for you",
        "guaranteed (incl. tips)",
        "available batches",
        "new offer",
        "offer commitment",
        "add a delivery",
    )

    private val ACTIVE_ROUTE_CUES = listOf(
        "start delivery",
        "start trip",
        "start shopping",
        "resume trip",
        "go to checkout",
        "confirm pickup",
        "confirm arrival",
        "arrived at store",
        "arrived at restaurant",
        "arrived at diner",
        "got order",
        "scan barcode",
        "pick up by",
        "complete delivery steps",
        "take a photo",
        "take photo",
        "drop-off instructions",
        "delivery instructions",
        "diner notes",
        "parking bay",
        "bay #",
    )

    private val EARNINGS_OVERVIEW_CUES = listOf(
        "weekly earnings",
        "this week",
        "last week",
        "weekly summary",
        "earnings activity",
        "payout history",
        "pay periods",
        "recent trips",
        "see all trips",
        "cash out",
        "instant cashout",
        "daily summary",
        "today's earnings",
        "earnings history",
        "week of ",
        "all earnings",
        "balance",
    )

    fun collectOrderedLines(context: ScreenReadContext): List<String> {
        val source = if (context.visibleTexts.isNotEmpty()) {
            context.visibleTexts
        } else {
            context.viewIdToText.values.toList()
        }
        val result = ArrayList<String>(source.size + 4)
        for (raw in source) {
            if (raw.isBlank()) continue
            raw.split('\n', '|').forEach { part ->
                val clean = part.trim().replace(WHITESPACE_REGEX, " ")
                if (clean.isNotEmpty()) result.add(clean)
            }
        }
        return result
    }

    fun buildAllLowerTexts(
        context: ScreenReadContext,
        orderedLines: List<String>,
    ): List<String> {
        val combined = ArrayList<String>(orderedLines.size + context.viewIdToText.size + 1)
        context.windowTitle?.trim()?.replace(WHITESPACE_REGEX, " ")?.takeIf { it.isNotEmpty() }?.let {
            combined.add(it.lowercase(Locale.US))
        }
        orderedLines.forEach { combined.add(it.lowercase(Locale.US)) }
        context.viewIdToText.values.forEach { raw ->
            val trimmed = raw.trim().replace(WHITESPACE_REGEX, " ")
            if (trimmed.isNotEmpty()) combined.add(trimmed.lowercase(Locale.US))
        }
        return combined
    }

    /**
     * Guard against false positives on incoming offer cards, active route/navigation views,
     * and weekly/daily earnings list overviews.
     */
    fun isFalsePositiveScreen(
        orderedLines: List<String>,
        allLowerTexts: List<String>,
    ): Boolean {
        if (orderedLines.any { it.trim().lowercase(Locale.US) in OFFER_BUTTON_EXACT }) {
            return true
        }
        val joined = allLowerTexts.joinToString(" ")
        if (OFFER_SCREEN_CUES.any { joined.contains(it) }) {
            return true
        }
        if (ACTIVE_ROUTE_CUES.any { joined.contains(it) }) {
            return true
        }
        if (joined.contains("navigate") && (joined.contains("pick up") || joined.contains("drop off") || joined.contains("directions"))) {
            return true
        }
        if (EARNINGS_OVERVIEW_CUES.any { joined.contains(it) }) {
            return true
        }
        return false
    }

    fun parseCurrency(
        text: String,
        allowZero: Boolean = false,
    ): Double? {
        if (PER_UNIT_CURRENCY_REGEX.containsMatchIn(text)) return null
        val match = CURRENCY_REGEX.find(text) ?: return null
        val rawNumber = match.groupValues[1].replace(",", "")
        val value = rawNumber.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value > 2500.0) return null
        if (allowZero) {
            if (value < 0.0) return null
        } else {
            if (value <= 0.0) return null
        }
        return kotlin.math.round(value * 100.0) / 100.0
    }

    fun extractAssociatedCurrency(
        lines: List<String>,
        anchorIdx: Int,
        allowPreceding: Boolean,
        allowZero: Boolean,
        isSectionLabel: (String) -> Boolean,
    ): Double? {
        parseCurrency(lines[anchorIdx], allowZero = allowZero)?.let { return it }

        val maxForward = minOf(lines.lastIndex, anchorIdx + 2)
        for (i in (anchorIdx + 1)..maxForward) {
            val candidate = lines[i]
            if (isSectionLabel(candidate)) break
            parseCurrency(candidate, allowZero = allowZero)?.let { return it }
        }

        if (allowPreceding && anchorIdx > 0) {
            val prev = lines[anchorIdx - 1]
            val prevOwner = if (anchorIdx >= 2) lines[anchorIdx - 2] else null
            val ownedByPreviousLabel = prevOwner != null && isSectionLabel(prevOwner)
            if (!isSectionLabel(prev) && !ownedByPreviousLabel) {
                parseCurrency(prev, allowZero = allowZero)?.let { return it }
            }
        }
        return null
    }

    fun extractLabeledCurrency(
        lines: List<String>,
        labelRegex: Regex,
        excludeRegex: Regex? = null,
        allowPreceding: Boolean = false,
        allowZero: Boolean = false,
        isSectionLabel: (String) -> Boolean,
    ): Double? {
        val anchorIdx = lines.indexOfFirst { line ->
            labelRegex.containsMatchIn(line) &&
                (excludeRegex == null || !excludeRegex.containsMatchIn(line))
        }
        if (anchorIdx < 0) return null
        return extractAssociatedCurrency(
            lines = lines,
            anchorIdx = anchorIdx,
            allowPreceding = allowPreceding,
            allowZero = allowZero,
            isSectionLabel = isSectionLabel,
        )
    }

    fun extractCurrencyFromViewId(
        viewIdToText: Map<String, String>,
        allowZero: Boolean = false,
        keyMatcher: (String) -> Boolean,
    ): Double? {
        return viewIdToText.entries.firstOrNull { (id, _) ->
            keyMatcher(id.lowercase(Locale.US))
        }?.let { (_, value) -> parseCurrency(value, allowZero = allowZero) }
    }

    fun parseDistanceMiles(text: String): Double? {
        val match = MILES_REGEX.find(text) ?: return null
        val miles = match.groupValues[1].toDoubleOrNull() ?: return null
        return if (miles.isFinite() && miles in 0.05..250.0) {
            kotlin.math.round(miles * 100.0) / 100.0
        } else {
            null
        }
    }

    fun extractDistanceMiles(
        lines: List<String>,
        viewIdToText: Map<String, String>,
        isSectionLabel: (String) -> Boolean,
    ): Double? {
        val labelIdx = lines.indexOfFirst { line ->
            val lower = line.lowercase(Locale.US)
            lower.contains("distance") || lower.contains("mileage") || lower.contains("total miles")
        }
        if (labelIdx >= 0) {
            parseDistanceMiles(lines[labelIdx])?.let { return it }
            val maxForward = minOf(lines.lastIndex, labelIdx + 2)
            for (i in (labelIdx + 1)..maxForward) {
                if (isSectionLabel(lines[i])) break
                parseDistanceMiles(lines[i])?.let { return it }
            }
            if (labelIdx > 0 && !isSectionLabel(lines[labelIdx - 1])) {
                parseDistanceMiles(lines[labelIdx - 1])?.let { return it }
            }
        }

        for (line in lines) {
            if (PER_UNIT_CURRENCY_REGEX.containsMatchIn(line)) continue
            parseDistanceMiles(line)?.let { return it }
        }

        viewIdToText.entries.firstOrNull { (id, _) ->
            val key = id.lowercase(Locale.US)
            key.contains("distance") || key.contains("miles") || key.contains("mileage")
        }?.let { (_, value) -> parseDistanceMiles(value)?.let { return it } }

        return null
    }

    fun parseDurationMinutes(text: String): Int? {
        HOURS_MINS_REGEX.find(text)?.let { m ->
            val hrs = m.groupValues[1].toIntOrNull() ?: 0
            val mins = m.groupValues[2].toIntOrNull() ?: 0
            val total = hrs * 60 + mins
            if (total in 1..600) return total
        }
        MINS_SECS_REGEX.find(text)?.let { m ->
            val mins = m.groupValues[1].toIntOrNull() ?: 0
            val secs = m.groupValues[2].toIntOrNull() ?: 0
            val rounded = mins + if (secs >= 30) 1 else 0
            if (rounded in 1..600) return rounded
        }
        HH_MM_SS_REGEX.find(text)?.let { m ->
            val hrs = m.groupValues[1].toIntOrNull() ?: 0
            val mins = m.groupValues[2].toIntOrNull() ?: 0
            val secs = m.groupValues[3].toIntOrNull() ?: 0
            val total = hrs * 60 + mins + if (secs >= 30) 1 else 0
            if (total in 1..600) return total
        }
        MINS_ONLY_REGEX.find(text)?.let { m ->
            val mins = m.groupValues[1].toIntOrNull() ?: 0
            if (mins in 1..600) return mins
        }
        HOURS_ONLY_REGEX.find(text)?.let { m ->
            val hrs = m.groupValues[1].toIntOrNull() ?: 0
            val total = hrs * 60
            if (total in 1..600) return total
        }
        return null
    }

    fun extractDurationMinutes(
        lines: List<String>,
        viewIdToText: Map<String, String>,
        isSectionLabel: (String) -> Boolean,
    ): Int? {
        val labelIdx = lines.indexOfFirst { line ->
            val lower = line.lowercase(Locale.US)
            lower.contains("duration") ||
                lower.contains("active time") ||
                lower.contains("trip time") ||
                lower.contains("batch time") ||
                lower.contains("delivery time") ||
                lower.contains("total time") ||
                lower == "time"
        }
        if (labelIdx >= 0) {
            parseDurationMinutes(lines[labelIdx])?.let { return it }
            val maxForward = minOf(lines.lastIndex, labelIdx + 2)
            for (i in (labelIdx + 1)..maxForward) {
                if (isSectionLabel(lines[i])) break
                parseDurationMinutes(lines[i])?.let { return it }
            }
            if (labelIdx > 0 && !isSectionLabel(lines[labelIdx - 1])) {
                parseDurationMinutes(lines[labelIdx - 1])?.let { return it }
            }
        }

        for (line in lines) {
            val lower = line.lowercase(Locale.US)
            // Ignore tip-settlement windows like "Customers have 1 hour to adjust tip" or "up to 24 hours"
            if (lower.contains("adjust") || lower.contains("up to ") || lower.contains("after delivery") || lower.contains("to update")) {
                continue
            }
            parseDurationMinutes(line)?.let { return it }
        }

        viewIdToText.entries.firstOrNull { (id, _) ->
            val key = id.lowercase(Locale.US)
            key.contains("duration") || key.contains("time")
        }?.let { (_, value) -> parseDurationMinutes(value)?.let { return it } }

        return null
    }

    fun extractOrderCount(
        lines: List<String>,
        allLowerTexts: List<String>,
    ): Int {
        for (line in lines) {
            BATCH_OF_COUNT_REGEX.find(line)?.let { m ->
                val count = m.groupValues[1].toIntOrNull() ?: 0
                if (count in 1..30) return count
            }
            STACKED_COUNT_REGEX.find(line)?.let { m ->
                val count = m.groupValues[1].toIntOrNull() ?: 0
                if (count in 1..30) return count
            }
        }
        val joined = allLowerTexts.joinToString(" ")
        return when {
            joined.contains("triple batch") || joined.contains("triple order") || joined.contains("triple delivery") -> 3
            joined.contains("double batch") || joined.contains("double order") || joined.contains("double delivery") || joined.contains("stacked delivery") || joined.contains("stacked order") -> 2
            else -> 1
        }
    }

    /**
     * Resolves final payout when total is explicit, or sums `basePayUsd + tipUsd` cleanly.
     */
    fun resolveTotalPayout(
        explicitTotal: Double?,
        basePay: Double?,
        tip: Double?,
    ): Double? {
        if (explicitTotal != null && explicitTotal > 0.0) return explicitTotal
        if (basePay != null && basePay > 0.0) {
            val sum = basePay + (tip?.coerceAtLeast(0.0) ?: 0.0)
            return kotlin.math.round(sum * 100.0) / 100.0
        }
        return null
    }
}
