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
 * Read-only Walmart Spark (`com.walmart.sparkdriver`) parser.
 * Relies primarily on [parseScreen] because Spark push alerts are frequently generic;
 * extracts offer type (`Curbside Pickup`, `Express Shop`, `Shop & Deliver`, `GM/Batch`),
 * payout, miles, stop count, drop-off notes/gate codes, and [ScreenState] transitions.
 * Never logs or persists raw notification/screen text.
 */
class SparkParser(
    private val completionParser: SparkCompletionParser = SparkCompletionParser(),
) : OfferParser {
    override val platform: GigPlatform = GigPlatform.WALMART_SPARK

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

        // Spark notifications are usually generic ("You have 1 new offer to accept").
        // Only emit a snapshot from notifications if explicit payout or mileage appears.
        val payoutUsd = ParserUtils.extractPayoutUsd(lines)
        val miles = ParserUtils.extractMiles(lines)
        if (payoutUsd == null && miles == null) return null

        val joinedLower = lines.joinToString(" ").lowercase(Locale.US)
        val stopCount = ParserUtils.extractStopCount(lines)
        val itemCount = ParserUtils.extractItemCount(lines)
        val offerType = classifySparkOfferType(joinedLower, stopCount)

        return OfferSnapshot(
            platform = platform,
            captureSource = CaptureSource.NOTIFICATION,
            capturedAtMs = payload.postedAtMs,
            payoutUsd = payoutUsd,
            miles = miles,
            estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines),
            merchantName = extractMerchant(emptyMap(), lines),
            deliveryNotes = ParserUtils.extractDeliveryNotes(lines),
            gateCode = ParserUtils.extractGateCode(lines),
            offerType = offerType,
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
            joined.contains("accept offer")
        val hasReject = lines.any { it.equals("reject", ignoreCase = true) || it.equals("decline", ignoreCase = true) }
        val hasSparkOfferCue = joined.contains("round robin") ||
            joined.contains("just for you") ||
            joined.contains("first come, first serve") ||
            joined.contains("first come first serve") ||
            joined.contains("offer expires") ||
            joined.contains("curbside pickup") ||
            joined.contains("express shop") ||
            joined.contains("shop & deliver") ||
            joined.contains("shopping & delivery") ||
            joined.contains("general merchandise")

        if ((hasAccept && (hasReject || hasSparkOfferCue || joined.contains("$") || joined.contains(" mi") || joined.contains("stop"))) ||
            (hasReject && joined.contains("$") && (joined.contains(" mi") || joined.contains("stop")))
        ) {
            return ScreenState.OFFER_CARD
        }

        val hasActiveTripCue = joined.contains("start trip") ||
            joined.contains("resume trip") ||
            joined.contains("confirm arrival") ||
            joined.contains("start shopping") ||
            joined.contains("confirm pickup") ||
            joined.contains("start delivery") ||
            joined.contains("complete delivery") ||
            joined.contains("at drop-off location") ||
            joined.contains("confirm drop-off") ||
            joined.contains("complete drop-off") ||
            joined.contains("start scanning") ||
            joined.contains("done shopping") ||
            joined.contains("left the store") ||
            joined.contains("scan barcode") ||
            joined.contains("parking bay") ||
            joined.contains("bay #") ||
            joined.contains("customer notes") ||
            joined.contains("drop-off notes") ||
            joined.contains("delivery instructions")

        if (hasActiveTripCue) {
            return ScreenState.ACTIVE_TRIP
        }

        val hasIdleCue = joined.contains("spark now") ||
            joined.contains("searching for offers") ||
            joined.contains("no offers available") ||
            joined.contains("waiting for offers") ||
            joined.contains("turn on spark") ||
            (joined.contains("offers") && joined.contains("trips") && !hasAccept)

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

        val payoutUsd = ParserUtils.extractPayoutUsd(lines)
        val miles = ParserUtils.extractMiles(lines)
        val estimatedMinutes = ParserUtils.extractEstimatedMinutes(lines)
        val stopCount = ParserUtils.extractStopCount(lines)
        val itemCount = ParserUtils.extractItemCount(lines)
        val gateCode = ParserUtils.extractGateCode(lines)
        val deliveryNotes = ParserUtils.extractDeliveryNotes(lines)
        val offerTimeoutSec = ParserUtils.extractTimeoutSeconds(lines)
        val offerType = classifySparkOfferType(joinedLower, stopCount)
        val merchantName = extractMerchant(context.viewIdToText, lines)

        if (state == ScreenState.ACTIVE_TRIP && deliveryNotes == null && gateCode == null && merchantName == null) {
            return null
        }
        if (state == ScreenState.OFFER_CARD && payoutUsd == null && miles == null && stopCount == null) {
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
            offerType = offerType,
            stopCount = stopCount,
            itemCount = itemCount,
            offerTimeoutSec = offerTimeoutSec,
        )
    }

    internal fun classifySparkOfferType(joinedLower: String, stopCount: Int?): String {
        return when {
            joinedLower.contains("express") && (
                joinedLower.contains("shop") ||
                    joinedLower.contains("s&d") ||
                    joinedLower.contains("order")
                ) -> OFFER_TYPE_EXPRESS_SHOP

            joinedLower.contains("shop & deliver") ||
                joinedLower.contains("shop and deliver") ||
                joinedLower.contains("shopping & delivery") ||
                joinedLower.contains("shopping and delivery") ||
                joinedLower.contains("shopping") -> OFFER_TYPE_SHOP_AND_DELIVER

            joinedLower.contains("gm/batch") ||
                joinedLower.contains("general merchandise") ||
                joinedLower.contains("gmd") ||
                joinedLower.contains("dotcom") ||
                joinedLower.contains("dot.com") ||
                joinedLower.contains("batch order") ||
                joinedLower.contains("batch") ||
                (stopCount != null && stopCount >= 4) -> OFFER_TYPE_GM_BATCH

            joinedLower.contains("curbside") ||
                joinedLower.contains("pickup") ||
                joinedLower.contains("grocery") -> OFFER_TYPE_CURBSIDE_PICKUP

            else -> OFFER_TYPE_CURBSIDE_PICKUP
        }
    }

    private fun extractMerchant(viewIdToText: Map<String, String>, lines: List<String>): String? {
        viewIdToText.entries.firstOrNull { (viewId, value) ->
            val key = viewId.lowercase(Locale.US)
            ParserUtils.sanitizeMerchantName(value) != null &&
                (key.contains("store") || key.contains("merchant") || key.contains("pickup"))
        }?.let { return ParserUtils.sanitizeMerchantName(it.value)?.take(60) }

        for (line in lines) {
            KNOWN_SPARK_STORE_REGEX.find(line)?.let { m ->
                return ParserUtils.sanitizeMerchantName(m.value)?.take(60)
            }
        }
        return null
    }

    companion object {
        const val OFFER_TYPE_CURBSIDE_PICKUP = "Curbside Pickup"
        const val OFFER_TYPE_EXPRESS_SHOP = "Express Shop"
        const val OFFER_TYPE_SHOP_AND_DELIVER = "Shop & Deliver"
        const val OFFER_TYPE_GM_BATCH = "GM/Batch"

        private val KNOWN_SPARK_STORE_REGEX = Regex(
            """(?i)\b(?:Walmart(?:\s+Supercenter|\s+Neighborhood\s+Market)?|Sam'?s\s+Club|Home\s+Depot|Advance\s+Auto\s+Parts|Sally\s+Beauty|GameStop)(?:\s*#\d+)?""",
        )
    }
}
