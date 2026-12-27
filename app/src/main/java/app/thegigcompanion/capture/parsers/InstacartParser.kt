package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.CaptureSource
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.NotificationPayload
import app.thegigcompanion.capture.OfferParser
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.OrderCompletionSummary
import app.thegigcompanion.capture.ScreenReadContext
import app.thegigcompanion.capture.ScreenState
import java.util.Locale

/**
 * Read-only Instacart Shopper (`com.instacart.client.shopper`) parser.
 * Extracts batch payout (incl. batch pay + tip), miles, item count, and store name
 * (to feed anonymized `store_shop_metrics`), plus drop-off completion cues.
 * Never logs or persists raw notification/screen text.
 */
class InstacartParser(
    private val completionParser: InstacartCompletionParser = InstacartCompletionParser(),
) : OfferParser {
    override val platform: GigPlatform = GigPlatform.INSTACART

    fun parseCompletionSummary(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): OrderCompletionSummary? = completionParser.parse(context, isShiftActive)

    override fun parseNotification(payload: NotificationPayload): OfferSnapshot? {
        if (GigPlatform.fromPackage(payload.packageName) != platform) return null

        val lines = listOfNotNull(payload.title, payload.text, payload.bigText, payload.subText)
            .flatMap { it.split('\n') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null

        val payoutUsd = extractBatchTotalPayout(lines)
        val miles = ParserUtils.extractMiles(lines)
        val itemCount = ParserUtils.extractItemCount(lines)
        val storeName = extractStoreName(emptyMap(), lines)

        if (payoutUsd == null && itemCount == null && miles == null) return null

        val joinedLower = lines.joinToString(" ").lowercase(Locale.US)
        val stopCount = extractCustomerOrShopCount(lines, joinedLower)

        return OfferSnapshot(
            platform = platform,
            captureSource = CaptureSource.NOTIFICATION,
            capturedAtMs = payload.postedAtMs,
            payoutUsd = payoutUsd,
            miles = miles,
            estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines),
            merchantName = storeName,
            deliveryNotes = ParserUtils.extractDeliveryNotes(lines),
            gateCode = ParserUtils.extractGateCode(lines),
            offerType = resolveOfferType(joinedLower, stopCount),
            stopCount = stopCount,
            itemCount = itemCount,
        )
    }

    override fun detectScreenState(context: ScreenReadContext): ScreenState {
        if (GigPlatform.fromPackage(context.packageName) != platform) return ScreenState.OTHER
        val lines = ParserUtils.collectLines(context)
        if (lines.isEmpty()) return ScreenState.OTHER

        val joined = lines.joinToString(" ").lowercase(Locale.US)

        val hasAccept = lines.any { it.equals("accept", ignoreCase = true) } ||
            joined.contains("accept batch") ||
            joined.contains("slide to accept") ||
            joined.contains("hide batch")
        val hasBatchOfferCue = joined.contains("batch pay") ||
            joined.contains("batch earnings") ||
            joined.contains("available batches") ||
            joined.contains("heavy pay") ||
            joined.contains("shop and deliver") ||
            joined.contains("shop & deliver") ||
            joined.contains("boost included")

        if (hasAccept && (hasBatchOfferCue || joined.contains("$") || joined.contains("items") || joined.contains(" mi"))) {
            return ScreenState.OFFER_CARD
        }

        val hasActiveTripCue = joined.contains("start shopping") ||
            joined.contains("go to checkout") ||
            joined.contains("start delivery") ||
            joined.contains("confirm arrival") ||
            joined.contains("complete delivery") ||
            joined.contains("mark as delivered") ||
            joined.contains("take a photo") ||
            joined.contains("leave at door") ||
            joined.contains("meet the customer") ||
            joined.contains("delivery instructions")

        if (hasActiveTripCue) {
            return ScreenState.ACTIVE_TRIP
        }

        val hasIdleCue = joined.contains("looking for batches") ||
            joined.contains("no batches available") ||
            joined.contains("waiting for batches") ||
            joined.contains("go online") ||
            joined.contains("you're online")

        if (hasIdleCue) {
            return ScreenState.IDLE_WAITING
        }

        return ScreenState.OTHER
    }

    override fun parseScreen(context: ScreenReadContext): OfferSnapshot? {
        if (GigPlatform.fromPackage(context.packageName) != platform) return null
        val state = detectScreenState(context)
        if (state != ScreenState.OFFER_CARD && state != ScreenState.ACTIVE_TRIP) return null

        val lines = ParserUtils.collectLines(context)
        val joinedLower = lines.joinToString(" ").lowercase(Locale.US)

        val payoutUsd = extractBatchTotalPayout(lines)
        val miles = ParserUtils.extractMiles(lines)
        val estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines)
        val itemCount = ParserUtils.extractItemCount(lines)
        val stopCount = extractCustomerOrShopCount(lines, joinedLower)
        val storeName = extractStoreName(context.viewIdToText, lines)
        val deliveryNotes = ParserUtils.extractDeliveryNotes(lines)
        val gateCode = ParserUtils.extractGateCode(lines)

        if (state == ScreenState.ACTIVE_TRIP && deliveryNotes == null && gateCode == null && storeName == null) {
            return null
        }
        if (state == ScreenState.OFFER_CARD && payoutUsd == null && itemCount == null && miles == null) {
            return null
        }

        return OfferSnapshot(
            platform = platform,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = context.capturedAtMs,
            payoutUsd = payoutUsd,
            miles = miles,
            estimatedMinutes = estimatedMinutes,
            merchantName = storeName,
            deliveryNotes = deliveryNotes,
            gateCode = gateCode,
            offerType = resolveOfferType(joinedLower, stopCount),
            stopCount = stopCount,
            itemCount = itemCount,
        )
    }

    /**
     * Instacart often displays a total headline `$32.40` plus breakdown lines (`Batch pay $12.40`
     * + `Tip $20.00`). If no headline total is present, sum explicit batch pay + tip cleanly.
     */
    private fun extractBatchTotalPayout(lines: List<String>): Double? {
        var batchPay: Double? = null
        var tipPay: Double? = null
        val nonBreakdownAmounts = mutableListOf<Double>()

        for (line in lines) {
            val lower = line.lowercase(Locale.US)
            if (lower.contains("/mi") || lower.contains("/hr")) continue
            val m = DOLLAR_SIMPLE_REGEX.find(line) ?: continue
            val value = m.groupValues[1].toDoubleOrNull() ?: continue
            if (value <= 0.0 || value > 1500.0) continue

            when {
                lower.contains("batch pay") || lower.contains("base pay") -> batchPay = value
                lower.contains("tip") && !lower.contains("incl") && !lower.contains("total") -> tipPay = value
                else -> nonBreakdownAmounts.add(value)
            }
        }

        val headlineMax = nonBreakdownAmounts.maxOrNull()
        if (headlineMax != null) return headlineMax
        if (batchPay != null && tipPay != null) {
            return Math.round((batchPay + tipPay) * 100.0) / 100.0
        }
        return batchPay ?: tipPay ?: ParserUtils.extractPayoutUsd(lines)
    }

    private fun extractCustomerOrShopCount(lines: List<String>, joinedLower: String): Int? {
        SHOP_BATCH_COUNT_REGEX.find(joinedLower)?.let { m ->
            val n = m.groupValues[1].toIntOrNull()
            if (n != null && n in 1..10) return n
        }
        return ParserUtils.extractStopCount(lines)
    }

    private fun resolveOfferType(joinedLower: String, stopCount: Int?): String {
        return when {
            joinedLower.contains("2 stores") || joinedLower.contains("multi-store") -> "Multi-Store Batch"
            (stopCount ?: 1) >= 2 -> "Multi-Order Shop & Deliver"
            else -> "Shop & Deliver"
        }
    }

    private fun extractStoreName(viewIdToText: Map<String, String>, lines: List<String>): String? {
        viewIdToText.entries.firstOrNull { (viewId, value) ->
            val key = viewId.lowercase(Locale.US)
            ParserUtils.sanitizeMerchantName(value) != null &&
                (key.contains("store") || key.contains("retailer") || key.contains("merchant"))
        }?.let { return ParserUtils.sanitizeMerchantName(it.value)?.take(60) }

        for (line in lines) {
            KNOWN_STORES_REGEX.find(line)?.let { m ->
                return ParserUtils.sanitizeMerchantName(m.value)?.take(60)
            }
        }

        return lines.firstOrNull { line ->
            val trimmed = ParserUtils.sanitizeMerchantName(line) ?: return@firstOrNull false
            val lower = trimmed.lowercase(Locale.US)
            trimmed.length in 2..60 &&
                !trimmed.contains("$") &&
                lower !in BOILERPLATE_LABELS &&
                BOILERPLATE_PREFIXES.none { lower.startsWith(it) } &&
                !STATS_ONLY_REGEX.matches(trimmed) &&
                !lower.contains("full service order") &&
                ParserUtils.extractGateCode(listOf(trimmed)) == null &&
                trimmed.any { it.isLetter() }
        }?.let { ParserUtils.sanitizeMerchantName(it) }
    }

    companion object {
        private val DOLLAR_SIMPLE_REGEX = Regex("""\$\s*(\d{1,4}(?:\.\d{1,2})?)\+?""")
        private val SHOP_BATCH_COUNT_REGEX = Regex("""(\d{1,2})\s*(?:shop\s*(?:&|and)\s*deliver|customers?)""", RegexOption.IGNORE_CASE)
        private val KNOWN_STORES_REGEX = Regex(
            """(?i)\b(?:Costco(?:\s+Wholesale)?|Sam'?s\s+Club|ALDI|Kroger|Walmart|Target|Publix|Sprouts|Safeway|Albertsons|Rouses|Super\s*1\s*Foods|Brookshire'?s|H-?E-?B|Wegmans|Meijer|CVS|Walgreens|Dollar\s+General|Lowe'?s|Home\s+Depot|Restaurant\s+Depot|Total\s+Wine|PetSmart|Petco|Sephora|Ulta)\b""",
        )
        private val STATS_ONLY_REGEX = Regex(
            """^(?:\(?[\d.]+\s*(?:mi|miles?|min|mins|items?|units?|stops?|orders?)\)?\s*[·•()+-]?\s*)+$""",
            RegexOption.IGNORE_CASE,
        )
        private val BOILERPLATE_LABELS = setOf(
            "accept",
            "accept batch",
            "slide to accept",
            "earnings estimate",
            "hide batch",
            "instacart",
            "available batches",
            "batch details",
            "heavy pay",
            "shop and deliver",
            "shop & deliver",
            "start shopping",
            "go to checkout",
            "start delivery",
            "complete delivery",
            "delivery instructions",
            "leave at door",
            "meet the customer",
            "looking for batches",
            "no batches available",
        )
        private val BOILERPLATE_PREFIXES = listOf(
            "batch pay",
            "tip ",
            "tips ",
            "boost ",
            "heavy ",
            "est.",
            "estimated",
            "deliver by",
            "shop ",
            "leave ",
            "meet ",
            "gate ",
            "call ",
        )
    }
}
