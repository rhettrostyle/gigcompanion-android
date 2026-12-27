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
 * Read-only Grubhub for Drivers (`com.grubhub.driver`) parser.
 * Extracts payout, miles, estimated time, merchant name, drop-off notes/gate codes,
 * and classifies offer/outcome [ScreenState] transitions strictly in-memory.
 */
class GrubhubParser(
    private val completionParser: GrubhubCompletionParser = GrubhubCompletionParser(),
) : OfferParser {
    override val platform: GigPlatform = GigPlatform.GRUBHUB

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

        val payoutUsd = ParserUtils.extractPayoutUsd(lines)
        val miles = ParserUtils.extractMiles(lines)
        val estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines)
        val deliveryNotes = ParserUtils.extractDeliveryNotes(lines)
        val gateCode = ParserUtils.extractGateCode(lines)
        val merchantName = extractMerchant(emptyMap(), lines)

        if (payoutUsd == null && miles == null && deliveryNotes == null && gateCode == null) {
            return null
        }

        val combinedLower = lines.joinToString(" ").lowercase(Locale.US)
        val isAddOn = combinedLower.contains("add-on") || combinedLower.contains("add to route")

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
            offerType = if (isAddOn) "Add-On" else "Delivery",
            stopCount = ParserUtils.extractStopCount(lines),
            isAddOn = isAddOn,
        )
    }

    override fun detectScreenState(context: ScreenReadContext): ScreenState {
        if (GigPlatform.fromPackage(context.packageName) != platform) return ScreenState.OTHER
        val lines = ParserUtils.collectLines(context)
        if (lines.isEmpty()) return ScreenState.OTHER

        val joined = lines.joinToString(" ").lowercase(Locale.US)

        val hasAccept = lines.any { it.equals("accept", ignoreCase = true) } ||
            joined.contains("accept offer")
        val hasReject = lines.any { it.equals("reject", ignoreCase = true) || it.equals("decline", ignoreCase = true) } ||
            joined.contains("reject offer")
        val hasOfferHint = joined.contains("offer commitment") ||
            joined.contains("new offer") ||
            joined.contains("includes tip") ||
            joined.contains("add-on")

        if ((hasAccept && (hasReject || hasOfferHint || joined.contains("$") || joined.contains(" mi"))) ||
            (hasReject && joined.contains("$") && joined.contains(" mi"))
        ) {
            return ScreenState.OFFER_CARD
        }

        val hasActiveTripCue = joined.contains("got order") ||
            joined.contains(DELIVERY_CODE_CUE) ||
            joined.contains("arrived at restaurant") ||
            joined.contains("arrived at diner") ||
            joined.contains("leaving") ||
            joined.contains("complete delivery") ||
            joined.contains("delivered") ||
            joined.contains("diner notes") ||
            joined.contains("drop-off instructions") ||
            joined.contains("delivery instructions") ||
            joined.contains("take a photo")

        if (hasActiveTripCue) {
            return ScreenState.ACTIVE_TRIP
        }

        val hasIdleCue = joined.contains("taking offers") ||
            joined.contains("looking for offers") ||
            joined.contains("waiting for offers") ||
            lines.any { it.equals("available", ignoreCase = true) || it.equals("unavailable", ignoreCase = true) }

        if (hasIdleCue) {
            return ScreenState.IDLE_WAITING
        }

        return ScreenState.OTHER
    }

    override fun parseScreen(context: ScreenReadContext): OfferSnapshot? {
        if (GigPlatform.fromPackage(context.packageName) != platform) return null
        val state = detectScreenState(context)
        if (state != ScreenState.OFFER_CARD && state != ScreenState.ACTIVE_TRIP) return null

        val lines = ParserUtils.joinSplitUnits(ParserUtils.collectLines(context))
        val joinedLower = lines.joinToString(" ").lowercase(Locale.US)

        // The customer's delivery code screen has no store or drop-off notes to save.
        if (state == ScreenState.ACTIVE_TRIP && joinedLower.contains(DELIVERY_CODE_CUE)) return null

        val payoutUsd = ParserUtils.extractPayoutUsd(lines)
        val miles = ParserUtils.extractMiles(lines)
        val estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines)
        val stopCount = ParserUtils.extractStopCount(lines)
        val gateCode = ParserUtils.extractGateCode(lines)
        val deliveryNotes = ParserUtils.extractDeliveryNotes(lines)
        val offerTimeoutSec = ParserUtils.extractTimeoutSeconds(lines)
        val isAddOn = joinedLower.contains("add-on") || joinedLower.contains("add to route")
        val merchantName = extractMerchant(context.viewIdToText, lines)

        if (state == ScreenState.ACTIVE_TRIP && deliveryNotes == null && gateCode == null && merchantName == null) {
            return null
        }
        if (state == ScreenState.OFFER_CARD && payoutUsd == null && miles == null) {
            return null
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
            offerType = when {
                isAddOn -> "Add-On"
                (stopCount ?: 1) >= 2 -> "Stacked Delivery"
                else -> "Delivery"
            },
            stopCount = stopCount,
            isAddOn = isAddOn,
            offerTimeoutSec = offerTimeoutSec,
        )
    }

    private fun extractMerchant(viewIdToText: Map<String, String>, lines: List<String>): String? {
        viewIdToText.entries.firstOrNull { (viewId, value) ->
            val key = viewId.lowercase(Locale.US)
            ParserUtils.sanitizeMerchantName(value) != null &&
                (key.contains("merchant") || key.contains("restaurant") || key.contains("pickup"))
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
        private const val DELIVERY_CODE_CUE = "enter delivery code"
        private val MILES_TIME_ONLY_REGEX = Regex(
            """^(?:\(?[\d.]+\s*(?:mi|miles?|min|mins|s|sec|stops?|orders?)\)?\s*[·•()+-]?\s*)+$""",
            RegexOption.IGNORE_CASE,
        )
        private val BOILERPLATE_LABELS = setOf(
            "accept",
            "accept offer",
            "reject",
            "reject offer",
            "decline",
            "grubhub",
            "food delivery",
            "tasks",
            "grubhub driver",
            "new offer",
            "offer commitment",
            "taking offers",
            "available",
            "unavailable",
            "got order",
            "arrived",
            "leaving",
            "complete delivery",
            "diner notes",
            "drop-off instructions",
            "delivery instructions",
        )
        private val BOILERPLATE_PREFIXES = listOf(
            "includes ",
            "incl",
            "pick up ",
            "pickup ",
            "deliver ",
            "est.",
            "estimated",
            "total ",
            "gate ",
            "leave ",
            "call ",
        )
    }
}
