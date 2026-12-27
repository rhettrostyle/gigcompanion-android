package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.ScreenReadContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure, privacy-safe regex extractors for read-only offer & delivery-note parsing.
 * Raw screen/notification text is processed strictly in-memory and never logged or persisted.
 */
internal object ParserUtils {
    private val DOLLAR_REGEX = Regex("""\$\s*(\d{1,4}(?:\.\d{1,2})?)\+?""")
    private val PER_UNIT_DOLLAR_REGEX = Regex("""\$\s*\d+(?:\.\d{1,2})?\s*/\s*(?:mi|mile|hr|hour|item)""", RegexOption.IGNORE_CASE)
    private val BREAKDOWN_LINE_REGEX = Regex("""\b(base pay|batch pay|base|tip|tips|unconfirmed tip|promo|peak pay|incentive|extra earnings)\b""", RegexOption.IGNORE_CASE)
    private val TOTAL_PAY_HINT_REGEX = Regex("""\b(total|guaranteed|est\.?|payout|offer|earnings|incl\.?\s*(?:expected\s*)?tips?)\b""", RegexOption.IGNORE_CASE)

    private val BARE_NUMBER_REGEX = Regex("""\d{1,3}(?:\.\d{1,2})?""")
    private val BARE_UNIT_REGEX = Regex("""(?:mi|miles?|min|mins|minutes?)""", RegexOption.IGNORE_CASE)
    private val PAREN_MILES_REGEX = Regex("""\(\s*(\d{1,3}(?:\.\d{1,2})?)\s*(?:mi|miles?)\s*\)""", RegexOption.IGNORE_CASE)
    private val MILES_REGEX = Regex("""(\d{1,3}(?:\.\d{1,2})?)\s*(?:mi|miles?)\b""", RegexOption.IGNORE_CASE)
    private val HOURS_MINS_REGEX = Regex("""(\d{1,2})\s*(?:hr|hrs|hour|hours)\s*(\d{1,2})\s*(?:min|mins|m)\b""", RegexOption.IGNORE_CASE)
    private val HOURS_ONLY_REGEX = Regex("""(\d{1,2})\s*(?:hr|hrs|hour|hours)\b""", RegexOption.IGNORE_CASE)
    private val MINS_REGEX = Regex("""(\d{1,3})\s*(?:min|mins|minute|minutes)\b""", RegexOption.IGNORE_CASE)

    private val ITEM_COUNT_REGEX = Regex("""(\d{1,3})\s*(?:items?|units?)\b""", RegexOption.IGNORE_CASE)
    private val STOP_COUNT_REGEX = Regex("""(\d{1,2})\s*(?:stops?|drop-?offs?|drops?|orders?|deliveries)\b""", RegexOption.IGNORE_CASE)

    private val ORDER_COUNT_REGEX = Regex("""\b(\d{1,2})\s*(?:orders?|deliveries)\b""", RegexOption.IGNORE_CASE)

    /** Labels and buttons on offer screens that were once saved as store names. */
    private val NOT_A_STORE_REGEX = Regex(
        """\(?incl\.? (?:expected )?tips?\)?|open settings|red card(?: required)?|high[- ]pay(?:ing)?\b.*|""" +
            """help|(?:this|current) (?:dash|order|offer)(?: so far)?|""" +
            """(?:restaurant |store )?pick[- ]?up(?: from)?(?: \(\d+ orders?\))?|(?:customer )?drop[- ]?off""",
        RegexOption.IGNORE_CASE,
    )
    private val ICON_PREFIX_REGEX = Regex("""^\[[a-z ]*]\s*""", RegexOption.IGNORE_CASE)

    private val COUNTDOWN_MM_SS_REGEX = Regex("""\b0?:([0-5]\d)\b""")
    private val COUNTDOWN_SEC_REGEX = Regex("""\b(\d{1,3})\s*(?:s|sec|secs|seconds?)\b""", RegexOption.IGNORE_CASE)

    private val GATE_CODE_EXPLICIT_REGEX = Regex(
        """(?i)(?:gate\s*code|access\s*code|entry\s*code|door\s*code|call\s*box|keypad|security\s*code|buzzer|code\s*(?:is|:)|gate(?=\s*#))\s*[:\-]?\s*([*#]?\d{3,8}[*#]?)""",
    )
    private val GATE_CODE_HASH_FALLBACK_REGEX = Regex(
        """(?i)(?:gate|code|box|keypad|entry|enter)\b[^0-9*#]{0,18}([*#]\d{3,8}[*#]?)""",
    )

    private val NOTE_KEYWORD_REGEX = Regex(
        """(?i)\b(gate|code|keypad|call\s*box|buzzer|buzz|leave\s+at|hand\s+it|porch|rear|back\s+door|side\s+door|apt|apartment|bldg|building|unit|suite|stairs|floor|elevator|loading\s+dock|dock|do\s+not\s+(?:knock|ring)|don'?t\s+(?:knock|ring)|dog|parking|driveway|lobby|front\s+desk|drop-?off\s+instructions?|delivery\s+instructions?|customer\s+notes?)\b""",
    )

    // Privacy scrubbers to keep phone numbers and emails out of extracted drop-off notes.
    private val PHONE_PII_REGEX = Regex("""(?:\+?1[-.\s]?)?(?:\(\d{3}\)|\d{3})[-.\s]\d{3}[-.\s]\d{4}""")
    private val EMAIL_PII_REGEX = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

    // Android accessibility class/package strings that must NEVER be treated as merchant names.
    private val ANDROID_CLASS_OR_PACKAGE_REGEX = Regex(
        """^(?:android|androidx|java|javax|kotlin|kotlinx|com\.android|com\.google\.android|com\.doordash|com\.dd|com\.dasher|com\.ubercab|com\.uber|com\.instacart|com\.grubhub|com\.walmart|com\.spark)\.[A-Za-z0-9_.$]+$""",
        RegexOption.IGNORE_CASE,
    )
    private val GENERIC_FQCN_REGEX = Regex(
        """^[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*){1,}\.[A-Za-z_][A-Za-z0-9_$]*$""",
    )
    private val BARE_ANDROID_VIEW_CLASSES = setOf(
        "view",
        "viewgroup",
        "framelayout",
        "linearlayout",
        "relativelayout",
        "constraintlayout",
        "coordinatorlayout",
        "recyclerview",
        "scrollview",
        "nestedscrollview",
        "textview",
        "edittext",
        "imageview",
        "imagebutton",
        "button",
        "composeview",
        "webview",
        "dialog",
        "popupwindow",
        "decorview",
        "surfaceview",
    )

    fun isAndroidClassOrPackageName(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        if (ANDROID_CLASS_OR_PACKAGE_REGEX.matches(trimmed)) return true
        if (!trimmed.contains(' ') && GENERIC_FQCN_REGEX.matches(trimmed)) return true
        return trimmed.lowercase(Locale.US) in BARE_ANDROID_VIEW_CLASSES
    }

    // A line that is only a street address. Customer addresses must never be saved as a store name.
    private val STREET_ADDRESS_REGEX = Regex(
        """^\d{1,6}\s+.*\b(?:st|street|ave|avenue|rd|road|dr|drive|ln|lane|blvd|boulevard|ct|court|pkwy|parkway|""" +
            """hwy(?:\s+\d+)?|highway(?:\s+\d+)?|way|pl|place|cir|circle|ter|terrace|trl|trail|loop)\.?""" +
            """(?:\s+[nsew]{1,2})?(?:\s*(?:,|#|\b(?:apt|unit|ste|suite)\b).*)?$""",
        RegexOption.IGNORE_CASE,
    )

    fun isStreetAddress(line: String): Boolean = STREET_ADDRESS_REGEX.matches(line.trim())

    fun sanitizeMerchantName(raw: String?): String? {
        val trimmed = raw?.trim()?.replace(Regex("""\s+"""), " ").orEmpty().replace(ICON_PREFIX_REGEX, "")
        if (trimmed.length < 2) return null
        if (isAndroidClassOrPackageName(trimmed)) return null
        if (STREET_ADDRESS_REGEX.matches(trimmed)) return null
        if (NOT_A_STORE_REGEX.matches(trimmed)) return null
        return trimmed.take(64)
    }

    /**
     * Computes realized trip duration in minutes from acceptance timestamp to completion timestamp.
     * Returns `null` if timestamps are missing or represent < 30 seconds (invalid / instant redraw).
     */
    fun computeActualMinutes(acceptedAtMs: Long?, completedAtMs: Long?): Int? {
        if (acceptedAtMs == null || acceptedAtMs <= 0L) return null
        if (completedAtMs == null || completedAtMs <= acceptedAtMs) return null
        val elapsedMs = completedAtMs - acceptedAtMs
        if (elapsedMs < 30_000L) return null
        return (elapsedMs.toDouble() / 60_000.0).roundToInt().coerceIn(1, 360)
    }

    fun collectLines(context: ScreenReadContext): List<String> {
        val seen = LinkedHashSet<String>()
        fun addText(raw: String?) {
            if (raw.isNullOrBlank()) return
            raw.split('\n', '|').forEach { part ->
                val clean = part.trim()
                if (clean.isNotEmpty() && !isAndroidClassOrPackageName(clean)) seen.add(clean)
            }
        }
        if (!isAndroidClassOrPackageName(context.windowTitle)) {
            addText(context.windowTitle)
        }
        context.visibleTexts.forEach { addText(it) }
        context.viewIdToText.values.forEach { addText(it) }
        return seen.toList()
    }

    /** Joins a bare number with a unit shown on its own line ("2.1" + "miles" becomes "2.1 miles"). */
    fun joinSplitUnits(lines: List<String>): List<String> {
        val joined = mutableListOf<String>()
        for (line in lines) {
            val previous = joined.lastOrNull()
            if (previous != null && BARE_NUMBER_REGEX.matches(previous) && BARE_UNIT_REGEX.matches(line)) {
                joined[joined.lastIndex] = "$previous $line"
            } else {
                joined.add(line)
            }
        }
        return joined
    }

    fun extractPayoutUsd(lines: List<String>): Double? {
        val candidates = mutableListOf<Pair<Int, Double>>()
        for (line in lines) {
            if (PER_UNIT_DOLLAR_REGEX.containsMatchIn(line)) continue
            val isBreakdown = BREAKDOWN_LINE_REGEX.containsMatchIn(line) &&
                !line.contains("incl", ignoreCase = true) &&
                !line.contains("guaranteed", ignoreCase = true) &&
                !line.contains("total", ignoreCase = true)
            val isTotalHint = TOTAL_PAY_HINT_REGEX.containsMatchIn(line)

            for (match in DOLLAR_REGEX.findAll(line)) {
                val amount = match.groupValues[1].toDoubleOrNull() ?: continue
                if (amount <= 0.0 || amount > 1500.0) continue
                val priority = when {
                    isTotalHint && !isBreakdown -> 3
                    !isBreakdown -> 2
                    else -> 1
                }
                candidates.add(priority to amount)
            }
        }
        if (candidates.isEmpty()) return null
        val maxPriority = candidates.maxOf { it.first }
        // Within highest priority tier, pick the largest dollar figure (the full offer payout).
        return candidates.filter { it.first == maxPriority }.maxOfOrNull { it.second }
    }

    fun extractMiles(lines: List<String>): Double? {
        val matches = mutableListOf<Pair<Int, Double>>()
        for (line in lines) {
            for (match in PAREN_MILES_REGEX.findAll(line)) {
                val value = match.groupValues[1].toDoubleOrNull() ?: continue
                if (value <= 0.0 || value > 250.0) continue
                matches.add(3 to value)
            }
            val isTotalHint = line.contains("total", ignoreCase = true) ||
                line.contains("trip", ignoreCase = true) ||
                line.contains("est", ignoreCase = true) ||
                line.contains("stop", ignoreCase = true)
            for (match in MILES_REGEX.findAll(line)) {
                val value = match.groupValues[1].toDoubleOrNull() ?: continue
                if (value <= 0.0 || value > 250.0) continue
                matches.add((if (isTotalHint) 2 else 1) to value)
            }
        }
        if (matches.isEmpty()) return null
        val maxPriority = matches.maxOf { it.first }
        return matches.filter { it.first == maxPriority }.maxOfOrNull { it.second }
    }

    fun extractEstimatedMinutes(lines: List<String>): Int? {
        for (line in lines) {
            HOURS_MINS_REGEX.find(line)?.let { m ->
                val hrs = m.groupValues[1].toIntOrNull() ?: 0
                val mins = m.groupValues[2].toIntOrNull() ?: 0
                val total = hrs * 60 + mins
                if (total in 1..480) return total
            }
            MINS_REGEX.find(line)?.let { m ->
                val mins = m.groupValues[1].toIntOrNull() ?: 0
                if (mins in 1..480) return mins
            }
            HOURS_ONLY_REGEX.find(line)?.let { m ->
                val hrs = m.groupValues[1].toIntOrNull() ?: 0
                val total = hrs * 60
                if (total in 1..480) return total
            }
        }
        return null
    }

    fun extractItemCount(lines: List<String>): Int? {
        for (line in lines) {
            ITEM_COUNT_REGEX.find(line)?.let { m ->
                val count = m.groupValues[1].toIntOrNull() ?: 0
                if (count in 1..500) return count
            }
        }
        return null
    }

    fun extractStopCount(lines: List<String>): Int? {
        for (line in lines) {
            STOP_COUNT_REGEX.find(line)?.let { m ->
                val count = m.groupValues[1].toIntOrNull() ?: 0
                if (count in 1..50) return count
            }
        }
        return null
    }

    /** Orders only. One DoorDash order already has two stops: the store and the customer. */
    fun extractOrderCount(lines: List<String>): Int? =
        lines.firstNotNullOfOrNull { ORDER_COUNT_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { n -> n in 1..50 } }

    fun extractTimeoutSeconds(lines: List<String>): Int? {
        for (line in lines) {
            val lower = line.lowercase(Locale.US)
            if (lower.contains("deliver by") || lower.contains("pick up by") || lower.contains("arrive by")) {
                continue
            }
            if (lower.contains("am") || lower.contains("pm")) continue
            COUNTDOWN_SEC_REGEX.find(line)?.let { m ->
                val sec = m.groupValues[1].toIntOrNull() ?: 0
                if (sec in 5..180) return sec
            }
            if (lower.contains("expire") || lower.contains("accept") || line.trim().matches(Regex("""^0?:\d{2}$"""))) {
                COUNTDOWN_MM_SS_REGEX.find(line)?.let { m ->
                    val sec = m.groupValues[1].toIntOrNull() ?: 0
                    if (sec in 5..180) return sec
                }
            }
        }
        return null
    }

    fun extractGateCode(lines: List<String>): String? {
        for (line in lines) {
            GATE_CODE_EXPLICIT_REGEX.find(line)?.let { m ->
                val code = m.groupValues[1].trim()
                if (code.isNotEmpty()) return code
            }
            GATE_CODE_HASH_FALLBACK_REGEX.find(line)?.let { m ->
                val code = m.groupValues[1].trim()
                if (code.isNotEmpty()) return code
            }
        }
        return null
    }

    fun extractDeliveryNotes(lines: List<String>): String? {
        val noteLines = mutableListOf<String>()
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.length < 4) continue
            val lower = trimmed.lowercase(Locale.US)
            if (lower == "drop-off instructions" ||
                lower == "delivery instructions" ||
                lower == "customer notes" ||
                lower == "notes"
            ) {
                continue
            }
            if (NOTE_KEYWORD_REGEX.containsMatchIn(trimmed)) {
                val scrubbed = scrubPii(trimmed)
                if (scrubbed.isNotEmpty() && scrubbed !in noteLines) {
                    noteLines.add(scrubbed)
                }
            }
        }
        if (noteLines.isEmpty()) return null
        return noteLines.joinToString(" · ").take(180)
    }

    fun scrubPii(text: String): String {
        return text
            .replace(PHONE_PII_REGEX, "[redacted]")
            .replace(EMAIL_PII_REGEX, "[redacted]")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}
