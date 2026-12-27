package app.thegigcompanion.capture

/**
 * Final classification of an incoming offer once the offer card leaves the screen.
 */
enum class OfferOutcome {
    PENDING,
    ACCEPTED,
    DECLINED,
    TIMED_OUT,
    COMPLETED,
    UNASSIGNED,
    UNKNOWN,
}

/**
 * High-level screen state detected from an allowlisted driver app window.
 */
enum class ScreenState {
    OFFER_CARD,
    ACTIVE_TRIP,
    IDLE_WAITING,
    OTHER,
}

/**
 * Origin of a parsed offer snapshot.
 */
enum class CaptureSource {
    NOTIFICATION,
    ACCESSIBILITY_TREE,
}

/**
 * Normalized, read-only offer details extracted from a notification or visible offer screen.
 */
data class OfferSnapshot(
    val platform: GigPlatform,
    val captureSource: CaptureSource,
    val capturedAtMs: Long,
    val payoutUsd: Double? = null,
    val miles: Double? = null,
    val estimatedMinutes: Int? = null,
    val merchantName: String? = null,
    val dropoffHint: String? = null,
    val deliveryNotes: String? = null,
    val gateCode: String? = null,
    val offerType: String? = null,
    val stopCount: Int? = null,
    /** Orders in the offer, when shown. One order can have two stops: the store and the customer. */
    val orderCount: Int? = null,
    val itemCount: Int? = null,
    val isAddOn: Boolean = false,
    val offerTimeoutSec: Int? = null,
    val fingerprint: String = buildFingerprint(
        platform = platform,
        payoutUsd = payoutUsd,
        miles = miles,
        merchantName = merchantName,
    ),
) {
    companion object {
        fun buildFingerprint(
            platform: GigPlatform,
            payoutUsd: Double?,
            miles: Double?,
            merchantName: String?,
        ): String {
            val payPart = payoutUsd?.let { "%.2f".format(it) } ?: "na"
            val milesPart = miles?.let { "%.1f".format(it) } ?: "na"
            val merchantPart = merchantName?.trim()?.lowercase()?.ifEmpty { "na" } ?: "na"
            return "${platform.wireKey}|$payPart|$milesPart|$merchantPart"
        }
    }
}

/**
 * Platform-neutral notification snapshot passed into an [OfferParser].
 */
data class NotificationPayload(
    val packageName: String,
    val postedAtMs: Long,
    val title: String? = null,
    val text: String? = null,
    val bigText: String? = null,
    val subText: String? = null,
    val channelId: String? = null,
) {
    fun combinedText(): String =
        listOfNotNull(title, text, bigText, subText)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" | ")
}

/**
 * Platform-neutral read-only UI text/view snapshot extracted from an allowlisted app window.
 */
data class ScreenReadContext(
    val packageName: String,
    val capturedAtMs: Long,
    val windowTitle: String? = null,
    val visibleTexts: List<String> = emptyList(),
    val viewIdToText: Map<String, String> = emptyMap(),
    val sourceEventType: Int = 0,
)

/**
 * Per-platform parser contract implemented by each of the 5 modular gig app parsers.
 */
interface OfferParser {
    val platform: GigPlatform

    fun parseNotification(payload: NotificationPayload): OfferSnapshot? = null

    fun detectScreenState(context: ScreenReadContext): ScreenState = ScreenState.OTHER

    fun parseScreen(context: ScreenReadContext): OfferSnapshot? = null
}
