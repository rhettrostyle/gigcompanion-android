package app.thegigcompanion.android.location

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class PendingCashTipAction(
    val id: String,
    val shiftId: String?,
    val amountUsd: Double,
    val platform: String,
    val recordedAtMs: Long,
)

data class PendingQuickNoteAction(
    val id: String,
    val shiftId: String?,
    val text: String,
    val addressOrDrop: String?,
    val platform: String,
    val lat: Double?,
    val lng: Double?,
    val recordedAtMs: Long,
)

data class PendingAcceptedOfferAction(
    val id: String,
    val shiftId: String?,
    val platform: String,
    val payoutUsd: Double,
    val miles: Double?,
    val estimatedMinutes: Int?,
    val merchantName: String?,
    val acceptedAtMs: Long,
    val status: String = "accepted",
    val stableKey: String? = null,
    val storeDwellSec: Int? = null,
    val cancelPayUsd: Double? = null,
    val cancelPayEstimated: Boolean = false,
)

/**
 * Compact, URL/message-safe representation of a reconciled [app.thegigcompanion.capture.OrderCompletionLedgerEntry]
 * persisted for replay on TWA attach/resume and live `hashchange` sync.
 * Deduplicated strictly by [dedupeKey] so breakdown enrichments overwrite in place.
 */
data class BridgedOrderCompletionAction(
    val dedupeKey: String,
    val shiftId: String?,
    val platform: String,
    val totalPay: Double,
    val basePay: Double? = null,
    val tip: Double? = null,
    val distanceMiles: Double? = null,
    val orderCount: Int = 1,
    val completedAt: Long,
    val updatedAt: Long = completedAt,
    val actualMinutes: Int? = null,
    val estimatedMinutes: Int? = null,
    val merchantName: String? = null,
    val storeDwellSec: Int? = null,
    /** Items on a shopping order. */
    val itemCount: Int? = null,
    /** Ids of the accepted offers this order replaces, so the web app never counts them as well. */
    val offerIds: List<String> = emptyList(),
)

/**
 * Lightweight local queue for cash tips & quick notes captured from the floating quick-action
 * overlay so they immediately update native shift stats AND sync cleanly into the TWA web cockpit
 * on next resume without requiring any network login.
 */
object ShiftPendingActionsStore {
    private const val PREFS_NAME = "gc_pending_actions_v1"
    private const val KEY_CASH_TIPS_JSON = "pending_cash_tips_json"
    private const val KEY_QUICK_NOTES_JSON = "pending_quick_notes_json"
    private const val KEY_ACCEPTED_OFFERS_JSON = "pending_accepted_offers_json"
    private const val KEY_COMPLETED_ORDERS_JSON = "pending_completed_orders_json"
    private const val MAX_QUEUED_ITEMS = 40

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun enqueueCashTip(context: Context, item: PendingCashTipAction) {
        val list = readCashTips(context).toMutableList()
        list.add(item)
        val trimmed = list.takeLast(MAX_QUEUED_ITEMS)
        val arr = JSONArray()
        for (entry in trimmed) {
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("shiftId", entry.shiftId ?: JSONObject.NULL)
                    put("amountUsd", entry.amountUsd)
                    put("platform", entry.platform)
                    put("recordedAtMs", entry.recordedAtMs)
                },
            )
        }
        prefs(context).edit().putString(KEY_CASH_TIPS_JSON, arr.toString()).apply()
    }

    @Synchronized
    fun readCashTips(context: Context): List<PendingCashTipAction> {
        val raw = prefs(context).getString(KEY_CASH_TIPS_JSON, null) ?: return emptyList()
        return parseCashTipsJson(raw)
    }

    @Synchronized
    fun drainCashTips(context: Context): List<PendingCashTipAction> {
        val items = readCashTips(context)
        if (items.isNotEmpty()) {
            prefs(context).edit().remove(KEY_CASH_TIPS_JSON).apply()
        }
        return items
    }

    @Synchronized
    fun enqueueQuickNote(context: Context, item: PendingQuickNoteAction) {
        val list = readQuickNotes(context).toMutableList()
        list.add(item)
        val trimmed = list.takeLast(MAX_QUEUED_ITEMS)
        val arr = JSONArray()
        for (entry in trimmed) {
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("shiftId", entry.shiftId ?: JSONObject.NULL)
                    put("text", entry.text.take(240))
                    put("addressOrDrop", entry.addressOrDrop?.take(120) ?: JSONObject.NULL)
                    put("platform", entry.platform)
                    if (entry.lat != null && entry.lng != null) {
                        put("lat", entry.lat)
                        put("lng", entry.lng)
                    }
                    put("recordedAtMs", entry.recordedAtMs)
                },
            )
        }
        prefs(context).edit().putString(KEY_QUICK_NOTES_JSON, arr.toString()).apply()
    }

    @Synchronized
    fun readQuickNotes(context: Context): List<PendingQuickNoteAction> {
        val raw = prefs(context).getString(KEY_QUICK_NOTES_JSON, null) ?: return emptyList()
        return parseQuickNotesJson(raw)
    }

    @Synchronized
    fun drainQuickNotes(context: Context): List<PendingQuickNoteAction> {
        val items = readQuickNotes(context)
        if (items.isNotEmpty()) {
            prefs(context).edit().remove(KEY_QUICK_NOTES_JSON).apply()
        }
        return items
    }

    @Synchronized
    fun enqueueAcceptedOffer(context: Context, item: PendingAcceptedOfferAction) {
        upsertShiftOffer(context, item)
    }

    /**
     * Persists an accepted or declined offer in the active shift's local ledger so repeated
     * TWA launches / resumes never lose offers and Web deduplicates idempotently by `id`.
     * If a matching offer was previously logged as `"declined"` and upgrades to `"accepted"`
     * (e.g., transient map flash right before pickup screen), it upgrades in place without duplicating.
     */
    @Synchronized
    fun upsertShiftOffer(context: Context, item: PendingAcceptedOfferAction) {
        val list = readAcceptedOffers(context).toMutableList()
        val matchIdx = list.indexOfLast { existing ->
            existing.id == item.id ||
                (!item.stableKey.isNullOrBlank() &&
                    existing.stableKey == item.stableKey &&
                    existing.shiftId == item.shiftId)
        }
        if (matchIdx >= 0) {
            val existing = list[matchIdx]
            // Never downgrade an already-accepted offer back to declined (unassigned IS allowed)
            if (existing.status == "accepted" && item.status == "declined") {
                return
            }
            list[matchIdx] = item.copy(id = existing.id)
        } else {
            list.add(item)
        }
        writeAcceptedOffers(context, list)
    }

    @Synchronized
    fun readShiftOffersForShift(context: Context, shiftId: String?): List<PendingAcceptedOfferAction> {
        val all = readAcceptedOffers(context)
        if (shiftId.isNullOrBlank()) return all
        return all.filter { it.shiftId == null || it.shiftId == shiftId }
    }

    @Synchronized
    fun clearShiftOffers(context: Context) {
        prefs(context).edit().remove(KEY_ACCEPTED_OFFERS_JSON).apply()
    }

    /**
     * Removes and returns the most recent matching `"accepted"` pending offer for [platform]
     * in [shiftId] when a reconciled order-completion event supersedes it, preventing the same
     * delivery from being bridged twice (once as accepted and once as completed).
     */
    @Synchronized
    fun consumeMatchingAcceptedOffer(
        context: Context,
        shiftId: String?,
        platform: String,
        payoutUsd: Double?,
    ): PendingAcceptedOfferAction? {
        val current = readAcceptedOffers(context)
        val (remaining, matched) = removeMatchingAcceptedOffer(current, shiftId, platform, payoutUsd)
        if (matched != null) {
            writeAcceptedOffers(context, remaining)
        }
        return matched
    }

    /** Removes every accepted offer a pay screen finished. See [removeFinishedOffers]. */
    @Synchronized
    fun consumeFinishedOffers(
        context: Context,
        shiftId: String?,
        platform: String,
        payoutUsd: Double?,
        closedPayouts: List<Double>?,
    ): List<PendingAcceptedOfferAction> {
        val (remaining, matched) = removeFinishedOffers(
            readAcceptedOffers(context), shiftId, platform, payoutUsd, closedPayouts,
        )
        if (matched.isNotEmpty()) writeAcceptedOffers(context, remaining)
        return matched
    }

    /**
     * [closedPayouts] are the accepted amounts of the offers that were finished. Null when the reader
     * restarted and does not know them; then the final pay picks the offer.
     */
    fun removeFinishedOffers(
        items: List<PendingAcceptedOfferAction>,
        shiftId: String?,
        platform: String,
        payoutUsd: Double?,
        closedPayouts: List<Double>?,
    ): Pair<List<PendingAcceptedOfferAction>, List<PendingAcceptedOfferAction>> {
        var remaining = items
        val matched = ArrayList<PendingAcceptedOfferAction>()
        for (pay in closedPayouts ?: listOf(payoutUsd)) {
            val (rest, offer) = removeMatchingAcceptedOffer(remaining, shiftId, platform, pay)
            remaining = rest
            if (offer != null) matched.add(offer)
        }
        return remaining to matched
    }

    /**
     * Prunes any queued offers or completed orders belonging to a stale/different shift ID so
     * only items for the single active [activeShiftId] remain in storage.
     */
    @Synchronized
    fun pruneStaleShiftItems(context: Context, activeShiftId: String?) {
        if (activeShiftId.isNullOrBlank()) return
        val offers = readAcceptedOffers(context)
        val keptOffers = offers.filter { it.shiftId == null || it.shiftId == activeShiftId }
        if (keptOffers.size != offers.size) {
            writeAcceptedOffers(context, keptOffers)
        }
        val completed = readCompletedOrders(context)
        val keptCompleted = completed.filter { it.shiftId == null || it.shiftId == activeShiftId }
        if (keptCompleted.size != completed.size) {
            prefs(context).edit()
                .putString(KEY_COMPLETED_ORDERS_JSON, serializeCompletedOrdersJson(keptCompleted))
                .apply()
        }
    }

    private fun writeAcceptedOffers(context: Context, list: List<PendingAcceptedOfferAction>) {
        val trimmed = list.takeLast(MAX_QUEUED_ITEMS)
        val arr = JSONArray()
        for (entry in trimmed) {
            arr.put(
                JSONObject().apply {
                    put("id", entry.id)
                    put("shiftId", entry.shiftId ?: JSONObject.NULL)
                    put("platform", entry.platform)
                    put("payoutUsd", entry.payoutUsd)
                    if (entry.miles != null) put("miles", entry.miles)
                    if (entry.estimatedMinutes != null) put("estimatedMinutes", entry.estimatedMinutes)
                    if (!entry.merchantName.isNullOrBlank()) put("merchantName", entry.merchantName.take(64))
                    put("acceptedAtMs", entry.acceptedAtMs)
                    put("status", entry.status)
                    if (!entry.stableKey.isNullOrBlank()) put("stableKey", entry.stableKey)
                    if (entry.storeDwellSec != null && entry.storeDwellSec >= 0) {
                        put("storeDwellSec", entry.storeDwellSec)
                    }
                    if (entry.cancelPayUsd != null) {
                        put("cancelPayUsd", entry.cancelPayUsd)
                        put("cancelPayEstimated", entry.cancelPayEstimated)
                    }
                },
            )
        }
        prefs(context).edit().putString(KEY_ACCEPTED_OFFERS_JSON, arr.toString()).apply()
    }

    /**
     * Pure helper matching and removing the most recent `"accepted"` offer for [platform] in
     * [shiftId] when a completion arrives for that delivery (prefers close payout match, falls
     * back to the latest accepted offer for the same platform within the active shift).
     */
    fun removeMatchingAcceptedOffer(
        items: List<PendingAcceptedOfferAction>,
        shiftId: String?,
        platform: String,
        payoutUsd: Double?,
    ): Pair<List<PendingAcceptedOfferAction>, PendingAcceptedOfferAction?> {
        val candidates = items.indices.filter { idx ->
            val item = items[idx]
            item.status == "accepted" &&
                item.platform.equals(platform, ignoreCase = true) &&
                (shiftId.isNullOrBlank() || item.shiftId == null || item.shiftId == shiftId)
        }
        if (candidates.isEmpty()) return items to null

        val exactIdx = if (payoutUsd != null && payoutUsd > 0.0) {
            candidates.lastOrNull { idx ->
                kotlin.math.abs(items[idx].payoutUsd - payoutUsd) < 0.01
            }
        } else {
            null
        }
        // Hidden-tip match: final payout >= accepted payout (typically up to +$50)
        val hiddenTipIdx = exactIdx ?: if (payoutUsd != null && payoutUsd > 0.0) {
            candidates.lastOrNull { idx ->
                val diff = payoutUsd - items[idx].payoutUsd
                diff >= -0.50 && diff <= 50.0
            }
        } else {
            null
        }
        val matchIdx = hiddenTipIdx ?: candidates.last()
        val matched = items[matchIdx]
        val remaining = items.filterIndexed { index, _ -> index != matchIdx }
        return remaining to matched
    }

    /**
     * Upserts a reconciled order-completion record strictly by [BridgedOrderCompletionAction.dedupeKey].
     * Re-sending the same `dedupeKey` (e.g., delayed base/tip breakdown expansion) updates the
     * existing entry in place and advances `updatedAt` without creating a duplicate row.
     */
    @Synchronized
    fun upsertCompletedOrder(
        context: Context,
        item: BridgedOrderCompletionAction,
    ): List<BridgedOrderCompletionAction> {
        val current = readCompletedOrders(context)
        val merged = mergeCompletedOrderList(current, item).takeLast(MAX_QUEUED_ITEMS)
        prefs(context).edit()
            .putString(KEY_COMPLETED_ORDERS_JSON, serializeCompletedOrdersJson(merged))
            .apply()
        return merged
    }

    @Synchronized
    fun readCompletedOrders(context: Context): List<BridgedOrderCompletionAction> {
        val raw = prefs(context).getString(KEY_COMPLETED_ORDERS_JSON, null) ?: return emptyList()
        return parseCompletedOrdersJson(raw)
    }

    @Synchronized
    fun readCompletedOrdersForShift(
        context: Context,
        shiftId: String?,
    ): List<BridgedOrderCompletionAction> {
        val all = readCompletedOrders(context)
        if (shiftId.isNullOrBlank()) return all
        return all.filter { it.shiftId == null || it.shiftId == shiftId }
    }

    @Synchronized
    fun clearCompletedOrders(context: Context) {
        prefs(context).edit().remove(KEY_COMPLETED_ORDERS_JSON).apply()
    }

    /**
     * Pure merge helper deduplicating strictly by `dedupeKey` and enriching nullable
     * breakdown fields (`basePay`, `tip`, `distanceMiles`) in place.
     */
    fun mergeCompletedOrderList(
        existing: List<BridgedOrderCompletionAction>,
        incoming: BridgedOrderCompletionAction,
    ): List<BridgedOrderCompletionAction> {
        val cleanKey = incoming.dedupeKey.trim()
        if (cleanKey.isEmpty() || !incoming.totalPay.isFinite() || incoming.totalPay <= 0.0) {
            return existing
        }
        val list = existing.toMutableList()
        val matchIdx = list.indexOfLast { it.dedupeKey == cleanKey }
        if (matchIdx >= 0) {
            val prev = list[matchIdx]
            val merged = prev.copy(
                shiftId = prev.shiftId ?: incoming.shiftId,
                platform = incoming.platform.ifBlank { prev.platform },
                totalPay = if (incoming.totalPay > 0.0) incoming.totalPay else prev.totalPay,
                basePay = incoming.basePay ?: prev.basePay,
                tip = incoming.tip ?: prev.tip,
                distanceMiles = incoming.distanceMiles ?: prev.distanceMiles,
                orderCount = maxOf(prev.orderCount.coerceAtLeast(1), incoming.orderCount.coerceAtLeast(1)),
                completedAt = if (prev.completedAt > 0L) prev.completedAt else incoming.completedAt,
                updatedAt = maxOf(prev.updatedAt, incoming.updatedAt),
                actualMinutes = incoming.actualMinutes ?: prev.actualMinutes,
                estimatedMinutes = incoming.estimatedMinutes ?: prev.estimatedMinutes,
                merchantName = incoming.merchantName ?: prev.merchantName,
                storeDwellSec = incoming.storeDwellSec ?: prev.storeDwellSec,
                itemCount = incoming.itemCount ?: prev.itemCount,
                offerIds = (prev.offerIds + incoming.offerIds).distinct(),
            )
            list[matchIdx] = merged
        } else {
            list.add(
                incoming.copy(
                    dedupeKey = cleanKey,
                    orderCount = incoming.orderCount.coerceAtLeast(1),
                    updatedAt = maxOf(incoming.completedAt, incoming.updatedAt),
                ),
            )
        }
        return list
    }

    fun serializeCompletedOrdersJson(items: List<BridgedOrderCompletionAction>): String {
        val arr = JSONArray()
        for (entry in items) {
            arr.put(
                JSONObject().apply {
                    put("dedupeKey", entry.dedupeKey)
                    if (!entry.shiftId.isNullOrBlank()) put("shiftId", entry.shiftId)
                    put("platform", entry.platform)
                    put("totalPay", entry.totalPay)
                    if (entry.basePay != null) put("basePay", entry.basePay)
                    if (entry.tip != null) put("tip", entry.tip)
                    if (entry.distanceMiles != null) put("distanceMiles", entry.distanceMiles)
                    if (entry.actualMinutes != null && entry.actualMinutes > 0) put("actualMinutes", entry.actualMinutes)
                    if (entry.estimatedMinutes != null && entry.estimatedMinutes > 0) put("estimatedMinutes", entry.estimatedMinutes)
                    if (!entry.merchantName.isNullOrBlank()) put("merchantName", entry.merchantName.take(64))
                    if (entry.storeDwellSec != null && entry.storeDwellSec >= 0) put("storeDwellSec", entry.storeDwellSec)
                    if (entry.itemCount != null) put("itemCount", entry.itemCount)
                    put("orderCount", entry.orderCount.coerceAtLeast(1))
                    if (entry.offerIds.isNotEmpty()) put("offerIds", JSONArray(entry.offerIds))
                    put("completedAt", entry.completedAt)
                    put("updatedAt", entry.updatedAt)
                },
            )
        }
        return arr.toString()
    }

    fun parseCompletedOrdersJson(raw: String): List<BridgedOrderCompletionAction> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val key = obj.optString("dedupeKey").trim()
                    if (key.isEmpty()) continue
                    val totalPay = obj.optDouble("totalPay", 0.0)
                    if (!totalPay.isFinite() || totalPay <= 0.0) continue
                    val basePay = if (obj.has("basePay") && !obj.isNull("basePay")) {
                        obj.optDouble("basePay").takeIf { it.isFinite() && it >= 0.0 }
                    } else {
                        null
                    }
                    val tip = if (obj.has("tip") && !obj.isNull("tip")) {
                        obj.optDouble("tip").takeIf { it.isFinite() && it >= 0.0 }
                    } else {
                        null
                    }
                    val distanceMiles = if (obj.has("distanceMiles") && !obj.isNull("distanceMiles")) {
                        obj.optDouble("distanceMiles").takeIf { it.isFinite() && it >= 0.0 }
                    } else {
                        null
                    }
                    val actualMinutes = if (obj.has("actualMinutes") && !obj.isNull("actualMinutes")) {
                        obj.optInt("actualMinutes", 0).takeIf { it > 0 }
                    } else {
                        null
                    }
                    val estimatedMinutes = if (obj.has("estimatedMinutes") && !obj.isNull("estimatedMinutes")) {
                        obj.optInt("estimatedMinutes", 0).takeIf { it > 0 }
                    } else {
                        null
                    }
                    val storeDwellSec = if (obj.has("storeDwellSec") && !obj.isNull("storeDwellSec")) {
                        obj.optInt("storeDwellSec", -1).takeIf { it >= 0 }
                    } else {
                        null
                    }
                    val merchantName = obj.optString("merchantName").trim().ifBlank { null }
                    val completedAt = obj.optLong("completedAt", 0L)
                    val updatedAt = obj.optLong("updatedAt", completedAt)
                    add(
                        BridgedOrderCompletionAction(
                            dedupeKey = key,
                            shiftId = obj.optString("shiftId").ifBlank { null },
                            platform = obj.optString("platform", "DoorDash").trim().ifBlank { "DoorDash" },
                            totalPay = totalPay,
                            basePay = basePay,
                            tip = tip,
                            distanceMiles = distanceMiles,
                            orderCount = obj.optInt("orderCount", 1).coerceAtLeast(1),
                            completedAt = completedAt,
                            updatedAt = maxOf(completedAt, updatedAt),
                            actualMinutes = actualMinutes,
                            estimatedMinutes = estimatedMinutes,
                            merchantName = merchantName,
                            storeDwellSec = storeDwellSec,
                            itemCount = obj.optInt("itemCount").takeIf { it > 0 },
                            offerIds = obj.optJSONArray("offerIds")?.let { ids ->
                                (0 until ids.length()).mapNotNull { ids.optString(it).ifBlank { null } }
                            }.orEmpty(),
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun readAcceptedOffers(context: Context): List<PendingAcceptedOfferAction> {
        val raw = prefs(context).getString(KEY_ACCEPTED_OFFERS_JSON, null) ?: return emptyList()
        return parseAcceptedOffersJson(raw)
    }

    @Synchronized
    fun drainAcceptedOffers(context: Context): List<PendingAcceptedOfferAction> {
        val items = readAcceptedOffers(context)
        if (items.isNotEmpty()) {
            prefs(context).edit().remove(KEY_ACCEPTED_OFFERS_JSON).apply()
        }
        return items
    }

    fun parseAcceptedOffersJson(raw: String): List<PendingAcceptedOfferAction> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val payout = obj.optDouble("payoutUsd", 0.0)
                    val status = obj.optString("status", "accepted").trim().lowercase()
                        .takeIf {
                            it == "accepted" || it == "declined" ||
                                it == "unassigned" || it == "unassigned_worry_free"
                        } ?: "accepted"
                    val isUnassign = status == "unassigned" || status == "unassigned_worry_free"
                    if (!payout.isFinite() || (!isUnassign && payout <= 0.0) || payout < 0.0) continue
                    val miles = if (obj.has("miles")) obj.optDouble("miles").takeIf { it.isFinite() && it >= 0.0 } else null
                    val mins = if (obj.has("estimatedMinutes")) obj.optInt("estimatedMinutes", 0).takeIf { it > 0 } else null
                    val storeDwellSec = if (obj.has("storeDwellSec") && !obj.isNull("storeDwellSec")) {
                        obj.optInt("storeDwellSec", -1).takeIf { it >= 0 }
                    } else {
                        null
                    }
                    add(
                        PendingAcceptedOfferAction(
                            id = obj.optString("id", "acc_$i"),
                            shiftId = obj.optString("shiftId").ifBlank { null },
                            platform = obj.optString("platform", "DoorDash"),
                            payoutUsd = payout,
                            miles = miles,
                            estimatedMinutes = mins,
                            merchantName = obj.optString("merchantName").ifBlank { null },
                            acceptedAtMs = obj.optLong("acceptedAtMs", 0L),
                            status = status,
                            stableKey = obj.optString("stableKey").ifBlank { null },
                            storeDwellSec = storeDwellSec,
                            cancelPayUsd = obj.optDouble("cancelPayUsd").takeIf { it.isFinite() && it > 0.0 },
                            cancelPayEstimated = obj.optBoolean("cancelPayEstimated", false),
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseCashTipsJson(raw: String): List<PendingCashTipAction> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val amt = obj.optDouble("amountUsd", 0.0)
                    if (!amt.isFinite() || amt <= 0.0) continue
                    add(
                        PendingCashTipAction(
                            id = obj.optString("id", "cash_$i"),
                            shiftId = obj.optString("shiftId").ifBlank { null },
                            amountUsd = amt,
                            platform = obj.optString("platform", "Multi-App"),
                            recordedAtMs = obj.optLong("recordedAtMs", 0L),
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseQuickNotesJson(raw: String): List<PendingQuickNoteAction> {
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("text", "").trim()
                    if (text.isEmpty()) continue
                    val hasCoords = obj.has("lat") && obj.has("lng")
                    add(
                        PendingQuickNoteAction(
                            id = obj.optString("id", "note_$i"),
                            shiftId = obj.optString("shiftId").ifBlank { null },
                            text = text,
                            addressOrDrop = obj.optString("addressOrDrop").ifBlank { null },
                            platform = obj.optString("platform", "Multi-App"),
                            lat = if (hasCoords) obj.optDouble("lat") else null,
                            lng = if (hasCoords) obj.optDouble("lng") else null,
                            recordedAtMs = obj.optLong("recordedAtMs", 0L),
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
