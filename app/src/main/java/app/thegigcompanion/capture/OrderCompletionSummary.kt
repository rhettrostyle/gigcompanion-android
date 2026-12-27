package app.thegigcompanion.capture

import app.thegigcompanion.capture.parsers.DoorDashCompletionSummaryParser
import app.thegigcompanion.capture.parsers.GrubhubCompletionParser
import app.thegigcompanion.capture.parsers.InstacartCompletionParser
import app.thegigcompanion.capture.parsers.SparkCompletionParser
import app.thegigcompanion.capture.parsers.UberEatsCompletionParser
import java.util.Locale

/**
 * Normalized, read-only order-completion summary shared across all 5 supported gig apps
 * (`DoorDash`, `Uber Eats`, `Instacart`, `Walmart Spark`, `Grubhub`).
 *
 * - `platform` uses the flexible `TEXT` / `VARCHAR(64)` display string matching the backend/web
 *   convention (`"DoorDash"`, `"Uber Eats"`, `"Instacart"`, `"Walmart Spark"`, `"Grubhub"`).
 * - Raw screen text is processed strictly in-memory and never logged or persisted.
 */
data class OrderCompletionSummary(
    val platform: String,
    val gigPlatform: GigPlatform,
    val capturedAtMs: Long,
    val payoutUsd: Double? = null,
    val basePayUsd: Double? = null,
    val tipUsd: Double? = null,
    val distanceMiles: Double? = null,
    val durationMinutes: Int? = null,
    val orderCount: Int = 1,
    val shiftTotalUsd: Double? = null,
    val isPriorityTier: Boolean = false,
    val actualMinutes: Int? = null,
    val estimatedMinutes: Int? = null,
    val merchantName: String? = null,
    val storeDwellSec: Int? = null,
) {
    /**
     * Stable deduplication key across repeated accessibility/UI redraw events for the same
     * completed order/batch. Intentionally excludes expandable breakdown fields (`basePayUsd`,
     * `tipUsd`) so expanding tip/base rows enriches the existing entry in-place without
     * double-logging.
     */
    val dedupeKey: String
        get() = buildDedupeKey(
            gigPlatform = gigPlatform,
            payoutUsd = payoutUsd,
            distanceMiles = distanceMiles,
            durationMinutes = durationMinutes,
            orderCount = orderCount,
            shiftTotalUsd = shiftTotalUsd,
        )

    companion object {
        fun buildDedupeKey(
            gigPlatform: GigPlatform,
            payoutUsd: Double?,
            distanceMiles: Double?,
            durationMinutes: Int?,
            orderCount: Int = 1,
            shiftTotalUsd: Double? = null,
        ): String {
            val payoutPart = payoutUsd?.let { String.format(Locale.US, "%.2f", it) } ?: "na"
            val distPart = distanceMiles?.let { String.format(Locale.US, "%.1f", it) } ?: "na"
            val durPart = durationMinutes?.toString() ?: "na"
            val shiftPart = shiftTotalUsd?.let { String.format(Locale.US, "%.2f", it) } ?: "na"
            val safeOrders = orderCount.coerceAtLeast(1)
            return "${gigPlatform.wireKey}_completion|$payoutPart|$distPart|$durPart|$safeOrders|$shiftPart"
        }
    }
}

/**
 * Single deduplicated ledger record created when any supported platform's order-completion
 * summary reconciles a completed delivery/batch.
 */
data class OrderCompletionLedgerEntry(
    val offer: OfferSnapshot,
    val outcome: OfferOutcome = OfferOutcome.COMPLETED,
    val summary: OrderCompletionSummary,
    val completedAtMs: Long,
)

/**
 * Contract for a read-only platform-specific order-completion screen parser.
 */
interface OrderCompletionParser {
    val platform: GigPlatform

    fun parse(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): OrderCompletionSummary?
}

/**
 * Adapter bridging the existing [DoorDashCompletionSummaryParser] into the unified
 * [OrderCompletionParser] registry without changing DoorDash's existing behavior.
 */
class DoorDashOrderCompletionAdapter(
    private val delegate: DoorDashCompletionSummaryParser = DoorDashCompletionSummaryParser(),
) : OrderCompletionParser {
    override val platform: GigPlatform = GigPlatform.DOORDASH

    override fun parse(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): OrderCompletionSummary? {
        val dd = delegate.parse(context, isShiftActive) ?: return null
        return dd.toOrderCompletionSummary()
    }
}

fun DoorDashCompletionSummary.toOrderCompletionSummary(): OrderCompletionSummary =
    OrderCompletionSummary(
        platform = GigPlatform.DOORDASH.displayName,
        gigPlatform = GigPlatform.DOORDASH,
        capturedAtMs = capturedAtMs,
        payoutUsd = offerPayout,
        basePayUsd = basePay,
        tipUsd = customerTip,
        distanceMiles = null,
        durationMinutes = onlineTimeMinutes,
        orderCount = 1,
        shiftTotalUsd = dashTotal,
        isPriorityTier = isPriorityTier,
    )

/**
 * Dispatcher/registry mapping each allowlisted [GigPlatform] to its read-only
 * [OrderCompletionParser].
 */
class OrderCompletionParserRegistry(
    parsers: List<OrderCompletionParser> = emptyList(),
) {
    private val byPlatform = LinkedHashMap<GigPlatform, OrderCompletionParser>()

    init {
        parsers.forEach { register(it) }
    }

    fun register(parser: OrderCompletionParser) {
        byPlatform[parser.platform] = parser
    }

    fun parserFor(platform: GigPlatform): OrderCompletionParser? = byPlatform[platform]

    fun parserForPackage(packageName: String?): OrderCompletionParser? {
        val platform = GigPlatform.fromPackage(packageName) ?: return null
        return byPlatform[platform]
    }

    fun registeredPlatforms(): Set<GigPlatform> = byPlatform.keys.toSet()

    fun parse(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): OrderCompletionSummary? {
        if (!isShiftActive) return null
        val parser = parserForPackage(context.packageName) ?: return null
        return parser.parse(context, isShiftActive = true)
    }

    companion object {
        fun defaultRegistry(
            doorDashParser: DoorDashCompletionSummaryParser = DoorDashCompletionSummaryParser(),
        ): OrderCompletionParserRegistry = OrderCompletionParserRegistry(
            listOf(
                DoorDashOrderCompletionAdapter(doorDashParser),
                UberEatsCompletionParser(),
                InstacartCompletionParser(),
                SparkCompletionParser(),
                GrubhubCompletionParser(),
            ),
        )
    }
}
