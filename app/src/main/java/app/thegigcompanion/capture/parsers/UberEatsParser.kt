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
 * Read-only Uber Eats (`com.ubercab.driver`) offer & outcome parser.
 * Uses [ParserUtils] for strictly in-memory extraction and PII scrubbing;
 * never logs or persists raw screen/notification text.
 */
class UberEatsParser(
    private val completionParser: UberEatsCompletionParser = UberEatsCompletionParser(),
) : OfferParser {
    override val platform: GigPlatform = GigPlatform.UBER_EATS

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

        val combinedLower = lines.joinToString(" ").lowercase(Locale.US)
        if (isPromoNoise(combinedLower)) return null

        val payoutUsd = ParserUtils.extractPayoutUsd(lines)
        val miles = ParserUtils.extractMiles(lines)
        val estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines)
        val stopCount = extractUberStopCount(lines, combinedLower)
        val isAddOn = combinedLower.contains("add a delivery") ||
            combinedLower.contains("add to route") ||
            combinedLower.contains("add-on")
        val merchantName = extractMerchant(emptyMap(), lines)
        val deliveryNotes = ParserUtils.extractDeliveryNotes(lines)
        val gateCode = ParserUtils.extractGateCode(lines)

        if (payoutUsd == null && miles == null && deliveryNotes == null && gateCode == null) {
            return null
        }

        val offerType = when {
            isAddOn -> "Add-On"
            (stopCount ?: 1) >= 2 -> "Stacked Delivery"
            else -> "Delivery"
        }

        return OfferSnapshot(
            platform = platform,
            captureSource = CaptureSource.NOTIFICATION,
            capturedAtMs = payload.postedAtMs,
            payoutUsd = payoutUsd,
            miles = miles,
            estimatedMinutes = estimatedMinutes,
            merchantName = merchantName,
            deliveryNotes = deliveryNotes,
            gateCode = gateCode,
            offerType = offerType,
            stopCount = stopCount,
            isAddOn = isAddOn,
        )
    }

    override fun detectScreenState(context: ScreenReadContext): ScreenState {
        if (GigPlatform.fromPackage(context.packageName) != platform) return ScreenState.OTHER
        val lines = ParserUtils.collectLines(context)
        if (lines.isEmpty()) return ScreenState.OTHER

        val joined = lines.joinToString(" ").lowercase(Locale.US)

        val hasAccept = lines.any { it.equals("accept", ignoreCase = true) || it.equals("match", ignoreCase = true) } ||
            joined.contains("tap to accept") ||
            joined.contains("accept delivery") ||
            joined.contains("add a delivery") ||
            // Some offer cards use "Confirm"; require the trip total so other dialogs do not match.
            (lines.any { it.equals("confirm", ignoreCase = true) } && lines.any { TRIP_TOTAL_REGEX.containsMatchIn(it) })
        val hasOfferHint = joined.contains("incl. expected tip") ||
            joined.contains("includes expected tip") ||
            joined.contains("delivery (") ||
            joined.contains("trip radar") ||
            joined.contains("exclusive") ||
            joined.contains("add a delivery")

        if (hasAccept && (hasOfferHint || joined.contains("$") || joined.contains(" mi") || joined.contains("min"))) {
            return ScreenState.OFFER_CARD
        }

        val hasActiveTripCue = joined.contains("start delivery") ||
            joined.contains("confirm pickup") ||
            joined.contains("complete delivery") ||
            joined.contains("delivered") ||
            joined.contains("leave at door") ||
            joined.contains("meet at door") ||
            joined.contains("take photo") ||
            joined.contains("take a photo") ||
            joined.contains("delivery notes") ||
            joined.contains("drop-off notes") ||
            (joined.contains("navigate") && (joined.contains("pick up") || joined.contains("drop off")))

        if (hasActiveTripCue) {
            return ScreenState.ACTIVE_TRIP
        }

        val hasIdleCue = joined.contains("finding trips") ||
            joined.contains("you're online") ||
            joined.contains("searching for trips") ||
            joined.contains("go online") ||
            joined.contains("you're offline")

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

        val payoutUsd = ParserUtils.extractPayoutUsd(lines)
        val miles = ParserUtils.extractMiles(lines)
        val estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines)
        val stopCount = extractUberStopCount(lines, joinedLower)
        val itemCount = ParserUtils.extractItemCount(lines)
        val gateCode = ParserUtils.extractGateCode(lines)
        val deliveryNotes = ParserUtils.extractDeliveryNotes(lines)
        val offerTimeoutSec = ParserUtils.extractTimeoutSeconds(lines)
        val isAddOn = joinedLower.contains("add a delivery") || joinedLower.contains("add-on")
        val merchantName = extractMerchant(context.viewIdToText, lines)

        if (state == ScreenState.ACTIVE_TRIP && deliveryNotes == null && gateCode == null && merchantName == null) {
            return null
        }
        if (state == ScreenState.OFFER_CARD && payoutUsd == null && miles == null) {
            return null
        }

        val offerType = when {
            isAddOn -> "Add-On"
            (stopCount ?: 1) >= 2 -> "Stacked Delivery"
            joinedLower.contains("shop & pay") || joinedLower.contains("shop and pay") -> "Shop & Deliver"
            else -> "Delivery"
        }

        return OfferSnapshot(
            platform = platform,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = context.capturedAtMs,
            payoutUsd = payoutUsd,
            miles = miles,
            estimatedMinutes = estimatedMinutes,
            merchantName = merchantName,
            deliveryNotes = deliveryNotes,
            gateCode = gateCode,
            offerType = offerType,
            stopCount = stopCount,
            itemCount = itemCount,
            isAddOn = isAddOn,
            offerTimeoutSec = offerTimeoutSec,
        )
    }

    private fun extractUberStopCount(lines: List<String>, joinedLower: String): Int? {
        DELIVERY_PAREN_COUNT_REGEX.find(joinedLower)?.let { m ->
            val n = m.groupValues[1].toIntOrNull()
            if (n != null && n in 1..20) return n
        }
        return ParserUtils.extractStopCount(lines)
    }

    private fun isPromoNoise(combinedLower: String): Boolean {
        if (combinedLower.contains("$") && (combinedLower.contains(" mi") || combinedLower.contains("min"))) {
            return false
        }
        return combinedLower.contains("surge") ||
            combinedLower.contains("quest") ||
            combinedLower.contains("boost") ||
            combinedLower.contains("earnings opportunity")
    }

    private fun extractMerchant(viewIdToText: Map<String, String>, lines: List<String>): String? {
        viewIdToText.entries.firstOrNull { (viewId, value) ->
            val key = viewId.lowercase(Locale.US)
            ParserUtils.sanitizeMerchantName(value) != null &&
                (key.contains("restaurant") || key.contains("merchant") || key.contains("pickup") || key.contains("store"))
        }?.let { return ParserUtils.sanitizeMerchantName(it.value)?.take(60) }

        return lines.firstOrNull { line ->
            val trimmed = ParserUtils.sanitizeMerchantName(line) ?: return@firstOrNull false
            val lower = trimmed.lowercase(Locale.US)
            trimmed.length in 2..60 &&
                !trimmed.contains("$") &&
                lower !in BOILERPLATE_LABELS &&
                BOILERPLATE_PREFIXES.none { lower.startsWith(it) } &&
                !MILES_TIME_ONLY_REGEX.matches(trimmed) &&
                ParserUtils.extractMiles(listOf(trimmed)) == null &&
                ParserUtils.extractEstimatedMinutes(listOf(trimmed)) == null &&
                ParserUtils.extractGateCode(listOf(trimmed)) == null &&
                trimmed.any { it.isLetter() }
        }?.let { ParserUtils.sanitizeMerchantName(it) }
    }

    companion object {
        private val DELIVERY_PAREN_COUNT_REGEX = Regex("""delivery\s*\(\s*(\d{1,2})\s*\)""", RegexOption.IGNORE_CASE)
        private val TRIP_TOTAL_REGEX = Regex("""min\s*\([\d.]+\s*(?:mi|km)\)\s*total""", RegexOption.IGNORE_CASE)
        private val MILES_TIME_ONLY_REGEX = Regex(
            """^(?:\(?[\d.]+\s*(?:mi|miles?|min|mins|s|sec|stops?|deliveries)\)?\s*[·•()+-]?\s*)+$""",
            RegexOption.IGNORE_CASE,
        )
        private val BOILERPLATE_LABELS = setOf(
            "accept",
            "match",
            "confirm",
            "decline",
            "exclusive",
            "delivery",
            "trip radar",
            "radar",
            "guaranteed",
            "new offers",
            "uber eats",
            "navigate",
            "start delivery",
            "complete delivery",
            "add a delivery",
            "finding trips",
            "you're online",
            "delivery notes",
            "drop-off notes",
            "leave at door",
            "meet at door",
        )
        private val BOILERPLATE_PREFIXES = listOf(
            "incl",
            "includes ",
            "expected tip",
            "delivery (",
            "tap to ",
            "total ",
            "est.",
            "estimated",
            "pick up ",
            "drop off ",
            "gate ",
            "leave ",
            "meet ",
            "call ",
        )
    }
}
