package app.thegigcompanion.capture.parsers

import app.thegigcompanion.capture.CaptureSource
import app.thegigcompanion.capture.DoorDashCompletionSummary
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.NotificationPayload
import app.thegigcompanion.capture.OfferParser
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.ScreenReadContext
import app.thegigcompanion.capture.ScreenState
import java.util.Locale

/**
 * Read-only DoorDash Dasher (`com.dd.driver`) offer & drop-off note parser.
 * Processes visible text strictly in-memory; never logs or stores raw screen/notification text.
 */
class DoorDashParser(
    private val completionSummaryParser: DoorDashCompletionSummaryParser = DoorDashCompletionSummaryParser(),
) : OfferParser {
    override val platform: GigPlatform = GigPlatform.DOORDASH

    fun parseCompletionSummary(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): DoorDashCompletionSummary? = completionSummaryParser.parse(context, isShiftActive)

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
        val gateCode = ParserUtils.extractGateCode(lines)
        val deliveryNotes = ParserUtils.extractDeliveryNotes(lines)
        val merchantName = extractMerchantFromNotification(lines)
        val isAddOn = combinedLower.contains("add to your route") ||
            combinedLower.contains("on your route") ||
            combinedLower.contains("add-on")
        val itemCount = ParserUtils.extractItemCount(lines)

        // Require meaningful offer or drop-off data so generic notifications are ignored.
        if (payoutUsd == null && (merchantName == null || miles == null) && deliveryNotes == null && gateCode == null) {
            return null
        }

        val offerType = resolveOfferType(combinedLower, isAddOn, itemCount)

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
            itemCount = itemCount,
            isAddOn = isAddOn,
        )
    }

    override fun detectScreenState(context: ScreenReadContext): ScreenState {
        if (GigPlatform.fromPackage(context.packageName) != platform) return ScreenState.OTHER
        val lines = ParserUtils.collectLines(context)
        if (lines.isEmpty()) return ScreenState.OTHER

        val joined = lines.joinToString(" ").lowercase(Locale.US)

        // Check DoorDash decline-confirmation dialogs first so "Decline" inside a confirmation
        // popup is classified as IDLE_WAITING (declined) rather than an active OFFER_CARD.
        if (isDeclineConfirmation(joined)) return ScreenState.IDLE_WAITING

        // "Earn by time" explainer: shows "Accept" and dollar amounts but is not an offer.
        if (joined.contains("guaranteed active hourly rate")) return ScreenState.OTHER

        val hasAccept = lines.any { it.equals("accept", ignoreCase = true) } ||
            joined.contains("accept order") ||
            joined.contains("accept offer") ||
            joined.contains("add to route") ||
            joined.contains("add to your route")
        val hasDecline = lines.any { it.equals("decline", ignoreCase = true) } ||
            joined.contains("decline offer")
        val hasOfferHint = joined.contains("guaranteed (incl. tips)") ||
            joined.contains("guaranteed") ||
            joined.contains("total may be higher") ||
            joined.contains("new order") ||
            joined.contains("new delivery") ||
            joined.contains("high-paying offer") ||
            joined.contains("add to your route")

        if ((hasAccept && (hasDecline || hasOfferHint || joined.contains("$") || joined.contains(" mi"))) ||
            (hasDecline && joined.contains("$") && joined.contains(" mi"))
        ) {
            return ScreenState.OFFER_CARD
        }

        val hasActiveTripCue = joined.contains("arrived at store") ||
            joined.contains(OTHER_TASK_CUE) ||
            joined.contains("continue to task") ||
            joined.contains("confirm pickup") ||
            joined.contains("complete delivery") ||
            joined.contains("start shopping") ||
            joined.contains("head to ") ||
            joined.contains("picking up") ||
            joined.contains("pick up by") ||
            joined.contains("pickup by") ||
            joined.contains("deliver by") ||
            joined.contains("drive to ") ||
            joined.contains("drop-off instructions") ||
            joined.contains("delivery instructions") ||
            joined.contains("leave at my door") ||
            joined.contains("leave at door") ||
            joined.contains("leave it at the door") ||
            joined.contains("no-contact delivery") ||
            joined.contains("handed order directly to customer") ||
            joined.contains("hand it to me") ||
            (joined.contains("directions") && !hasAccept && !hasDecline)

        if (hasActiveTripCue) {
            return ScreenState.ACTIVE_TRIP
        }

        // "Current dash" can be opened during a delivery, so it says nothing about the order.
        if ((joined.contains("current dash") || joined.contains("end dash")) && SEARCHING_CUES.none { joined.contains(it) }) {
            return ScreenState.OTHER
        }

        val hasIdleCue = joined.contains("looking for orders") ||
            joined.contains("looking for offers") ||
            joined.contains("searching for orders") ||
            joined.contains("searching for offers") ||
            joined.contains("finding orders") ||
            lines.any { it.equals("searching", ignoreCase = true) || it.startsWith("searching", ignoreCase = true) } ||
            joined.contains("dash now") ||
            joined.contains("paused dash") ||
            joined.contains("pause orders") ||
            joined.contains("orders paused") ||
            joined.contains("resume dash") ||
            joined.contains("dash along the way") ||
            (joined.contains("hotspot") && !joined.contains("directions"))

        if (hasIdleCue) {
            return ScreenState.IDLE_WAITING
        }

        return ScreenState.OTHER
    }

    override fun parseScreen(context: ScreenReadContext): OfferSnapshot? {
        if (GigPlatform.fromPackage(context.packageName) != platform) return null
        val state = detectScreenState(context)
        if (state != ScreenState.OFFER_CARD && state != ScreenState.ACTIVE_TRIP) {
            return null
        }

        val lines = ParserUtils.collectLines(context)
        val joinedLower = lines.joinToString(" ").lowercase(Locale.US)

        // Details of a different stacked order: its address, items, and notes are not the current order's.
        if (state == ScreenState.ACTIVE_TRIP && joinedLower.contains(OTHER_TASK_CUE)) return null

        val payoutUsd = ParserUtils.extractPayoutUsd(lines)
        val miles = ParserUtils.extractMiles(lines)
        val estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines)
        val itemCount = ParserUtils.extractItemCount(lines)
        val stopCount = ParserUtils.extractStopCount(lines)
        val gateCode = ParserUtils.extractGateCode(lines)
        val deliveryNotes = ParserUtils.extractDeliveryNotes(lines)
        val offerTimeoutSec = ParserUtils.extractTimeoutSeconds(lines)
        val isAddOn = joinedLower.contains("add to your route") ||
            joinedLower.contains("add to route") ||
            joinedLower.contains("on your route") ||
            joinedLower.contains("additional")
        val merchantName = extractMerchantFromScreen(context, lines)

        if (state == ScreenState.ACTIVE_TRIP && deliveryNotes == null && gateCode == null && merchantName == null) {
            return null
        }
        if (state == ScreenState.OFFER_CARD && payoutUsd == null && miles == null && merchantName == null) {
            return null
        }

        val offerType = resolveOfferType(joinedLower, isAddOn, itemCount)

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
            orderCount = ParserUtils.extractOrderCount(lines),
            itemCount = itemCount,
            isAddOn = isAddOn,
            offerTimeoutSec = offerTimeoutSec,
        )
    }

    private fun resolveOfferType(joinedLower: String, isAddOn: Boolean, itemCount: Int?): String {
        return when {
            joinedLower.contains("shop & deliver") ||
                joinedLower.contains("shop and deliver") ||
                joinedLower.contains("red card") ||
                (itemCount != null && joinedLower.contains("shop")) -> "Shop & Deliver"
            isAddOn -> "Add-On"
            else -> "Delivery"
        }
    }

    private fun isPromoNoise(combinedLower: String): Boolean {
        val hasDollar = combinedLower.contains("$")
        if (hasDollar && (combinedLower.contains(" mi") || combinedLower.contains("guaranteed") || combinedLower.contains("new order"))) {
            return false
        }
        return combinedLower.contains("very busy") ||
            combinedLower.contains("it's busy") ||
            combinedLower.contains("dash now") ||
            combinedLower.contains("peak pay") && !combinedLower.contains(" mi")
    }

    private fun extractMerchantFromNotification(lines: List<String>): String? {
        for (line in lines) {
            NEW_ORDER_MERCHANT_REGEX.find(line)?.let { m ->
                val name = ParserUtils.sanitizeMerchantName(m.groupValues[1].trim().trimEnd('.', ',', '-'))
                if (name != null && name.length in 2..60 && !name.contains("$")) return name
            }
        }
        return lines.firstOrNull { isPlausibleMerchantLine(it) }?.let { ParserUtils.sanitizeMerchantName(it) }
    }

    private fun extractMerchantFromScreen(context: ScreenReadContext, lines: List<String>): String? {
        context.viewIdToText.entries.firstOrNull { (viewId, value) ->
            val key = viewId.lowercase(Locale.US)
            ParserUtils.sanitizeMerchantName(value) != null &&
                (key.contains("merchant") || key.contains("store") || key.contains("restaurant"))
        }?.let { return ParserUtils.sanitizeMerchantName(it.value)?.take(60) }

        return lines.firstOrNull { isPlausibleMerchantLine(it) }?.let { ParserUtils.sanitizeMerchantName(it) }
    }

    private fun isPlausibleMerchantLine(line: String): Boolean {
        val trimmed = ParserUtils.sanitizeMerchantName(line) ?: return false
        if (trimmed.length !in 2..60) return false
        if (trimmed.contains("$")) return false
        val lower = trimmed.lowercase(Locale.US)
        if (lower in BOILERPLATE_LABELS) return false
        if (BOILERPLATE_PREFIXES.any { lower.startsWith(it) }) return false
        if (MILES_OR_TIME_ONLY_REGEX.matches(trimmed)) return false
        if (ParserUtils.extractMiles(listOf(trimmed)) != null || ParserUtils.extractEstimatedMinutes(listOf(trimmed)) != null) {
            return false
        }
        if (ParserUtils.extractGateCode(listOf(trimmed)) != null) return false
        if (trimmed.contains("leave at", ignoreCase = true) || trimmed.contains("hand it to me", ignoreCase = true)) {
            return false
        }
        return trimmed.any { it.isLetter() }
    }

    companion object {
        private val SEARCHING_CUES = listOf("looking for", "searching", "finding orders", "dash now")

        fun isDeclineConfirmation(context: ScreenReadContext): Boolean =
            isDeclineConfirmation(ParserUtils.collectLines(context).joinToString(" ").lowercase(Locale.US))

        private fun isDeclineConfirmation(joinedLower: String): Boolean =
            joinedLower.contains("are you sure you want to decline") ||
                joinedLower.contains("confirm decline") ||
                joinedLower.contains("decline this offer") ||
                joinedLower.contains("acceptance rate will drop") ||
                joinedLower.contains("why are you declining") ||
                joinedLower.contains("reason for declining")

        private const val OTHER_TASK_CUE = "jump to this task"
        private val NEW_ORDER_MERCHANT_REGEX = Regex(
            """(?i)(?:new\s+order\s*[:\-]\s*|go\s+to\s+|pickup\s+at\s+|add\s+to\s+(?:your\s+)?route\s*[:·\-]\s*)([^|\n$]+?)(?:\s+for\s+\$|\s*·|\s*\(|$)""",
        )
        private val MILES_OR_TIME_ONLY_REGEX = Regex(
            """^(?:\d+(?:\.\d+)?\s*(?:mi|miles|min|mins|s|sec|items?|units?|stops?)\s*·?\s*)+$""",
            RegexOption.IGNORE_CASE,
        )
        private val BOILERPLATE_LABELS = setOf(
            "accept",
            "decline",
            "dasher",
            "doordash",
            "directions",
            "arrived at store",
            "confirm pickup",
            "complete delivery",
            "drop-off instructions",
            "delivery instructions",
            "customer instructions",
            "high-paying offer",
            "guaranteed (incl. tips)",
            "total may be higher",
            "add to your route",
            "add to route",
            "shop & deliver",
            "shop and deliver",
            "red card required",
            "red card",
            "looking for orders",
            "looking for offers",
            "pickup",
            "restaurant pickup",
            "store pickup",
            "customer dropoff",
            "customer drop-off",
            "instructions",
            "order details",
            "task instructions",
            "continue to task",
            "order food and take photos",
        )
        private val BOILERPLATE_PREFIXES = listOf(
            "guaranteed",
            "total ",
            "deliver by",
            "deliver at",
            "pick up by",
            "pickup by",
            "est.",
            "estimated",
            "new order",
            "new delivery",
            "add to ",
            "on your route",
            "high-paying",
            "high paying order",
            "high pay order",
            "additional ",
            "platinum",
            "gold ",
            "silver ",
            "your ",
            "gate ",
            "call ",
            "leave ",
            "ring ",
            "do not ",
            "don't ",
            "head to ",
            "drive to ",
            "arrived at ",
            "picking up",
            "handed ",
            "complete ",
            "confirm ",
            "take a ",
        )
    }
}
