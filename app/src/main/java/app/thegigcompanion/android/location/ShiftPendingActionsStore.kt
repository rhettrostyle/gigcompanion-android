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
            // Never downgrade an already-accepted offer back to declined
            if (existing.status == "accepted" && item.status != "accepted") {
                return
            }
            list[matchIdx] = item.copy(id = existing.id)
        } else {
            list.add(item)
        }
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
                },
            )
        }
        prefs(context).edit().putString(KEY_ACCEPTED_OFFERS_JSON, arr.toString()).apply()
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
                    if (!payout.isFinite() || payout <= 0.0) continue
                    val miles = if (obj.has("miles")) obj.optDouble("miles").takeIf { it.isFinite() && it >= 0.0 } else null
                    val mins = if (obj.has("estimatedMinutes")) obj.optInt("estimatedMinutes", 0).takeIf { it > 0 } else null
                    val status = obj.optString("status", "accepted").trim().lowercase()
                        .takeIf { it == "accepted" || it == "declined" } ?: "accepted"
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
