package app.thegigcompanion.capture.stackpilot

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.data.DropOffAddress
import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.StoreTimes
import app.thegigcompanion.capture.overlay.FloatingPinApproachOverlayManager
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.json.JSONObject

/** What other drivers see at one store. Only sent once several drivers have been there. */
data class SharedStore(
    val lat: Double,
    val lng: Double,
    val waitMinutes: Int?,
    /** The wait is for this weekday, within an hour of now. */
    val atThisTime: Boolean,
    val itemsPerMinute: Double?,
)

/** Wording for shared store times, in one place for later translation. */
object SharedStoreCopy {
    const val BADGE = "Busy store"

    fun offerNote(store: SharedStore, shopping: Boolean): String? = when {
        shopping -> store.itemsPerMinute?.let { String.format(Locale.US, "Drivers shop about %.1f items a min here", it) }
        store.waitMinutes == null || store.waitMinutes < 1 -> null
        store.atThisTime -> "Drivers wait about ${store.waitMinutes} min here around this time"
        else -> "Drivers usually wait about ${store.waitMinutes} min here"
    }

    fun busy(minutes: Int, own: Boolean): String =
        if (own) "You usually wait about $minutes min here around this time."
        else "Drivers usually wait about $minutes min here around this time."
}

/**
 * Shares store waits and shopping speed between drivers. It sends the store, its spot, the weekday and
 * hour, and the time taken, under a random id made on this phone. Never an account, customer, order, or
 * pay. A store's street address is only sent as a one-way code, to tell two branches apart.
 */
object SharedStoreWaits {
    private const val API = "https://thegigcompanion.app/api/store-waits"
    private const val CACHE_MS = 30 * 60_000L
    /** After a failed lookup, such as no signal. */
    private const val RETRY_MS = 60_000L
    private const val MAX_FIX_AGE_MS = 15 * 60_000L
    private const val SAME_STORE_MILES = 0.15
    const val BUSY_MINUTES = 10
    private const val MIN_OWN_VISITS = 3
    private const val ALERT_GAP_MS = 30 * 60_000L
    private const val ALERT_MS = 15_000L

    private data class Cached(val stores: List<SharedStore>?, val atMs: Long)

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "store-waits").apply { isDaemon = true } }
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val cache = ConcurrentHashMap<String, Cached>()
    private val alertedAt = HashMap<String, Long>()

    fun parse(body: String): List<SharedStore> {
        val list = JSONObject(body).optJSONArray("branches") ?: return emptyList()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { o ->
            SharedStore(
                lat = o.getDouble("lat"),
                lng = o.getDouble("lng"),
                waitMinutes = if (o.isNull("wait_minutes")) null else o.getInt("wait_minutes"),
                atThisTime = o.optBoolean("at_this_time"),
                itemsPerMinute = if (o.isNull("items_per_minute")) null else o.getDouble("items_per_minute"),
            )
        }
    }

    /** A one-way code for a store's street address, the same for "Street" and "St". */
    fun addressHash(address: String?): String? = StoreWaits.addressKey(address)?.let { key ->
        MessageDigest.getInstance("SHA-256").digest(DropOffAddress.building(key).toByteArray())
            .take(8).joinToString("") { "%02x".format(it) }
    }

    /** Sunday is 0, as on the server. */
    private fun JSONObject.putTime(atMs: Long): JSONObject {
        val time = Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault())
        return put("dow", time.dayOfWeek.value % 7).put("hour", time.hour)
    }

    fun reportBody(
        contributor: String,
        platform: String,
        storeKey: String,
        address: String?,
        lat: Double,
        lng: Double,
        waitSec: Int,
        items: Int?,
        startedAtMs: Long,
    ): JSONObject = JSONObject()
        .put("id", randomId())
        .put("contributor", contributor)
        .put("platform", platform)
        .put("store", storeKey)
        .put("geohash", GeoMath.encodeGeohash(lat, lng, 8))
        .put("wait_sec", waitSec)
        .putTime(startedAtMs)
        .apply {
            addressHash(address)?.let { put("address_hash", it) }
            items?.let { put("items", it) }
        }

    fun randomId(): String = UUID.randomUUID().toString().replace("-", "")

    fun report(context: Context, pickup: MeasuredPickup, storeKey: String, address: String?, nowMs: Long) {
        val stay = pickup.stay ?: return
        if (!ShiftStateStore.isStoreWaitSharingEnabled(context)) return
        val body = reportBody(
            contributor = ShiftStateStore.storeWaitContributorId(context),
            platform = pickup.offer.platform.displayName,
            storeKey = storeKey,
            address = address,
            lat = stay.lat,
            lng = stay.lng,
            waitSec = pickup.waitSec,
            items = StoreTimes.shopItems(pickup.offer),
            startedAtMs = nowMs - pickup.waitSec * 1_000L,
        )
        worker.execute { post(API, body) }
    }

    /**
     * Stores with this name near the driver, or null while they are not known yet. A first call starts
     * the lookup, and [onReady] then runs once on the main thread, even if it failed.
     */
    fun near(context: Context, storeName: String?, address: String?, nowMs: Long, onReady: (() -> Unit)? = null): List<SharedStore>? {
        val key = StoreTimes.normalize(storeName)
        if (key.length < 2 || !ShiftStateStore.isStoreWaitSharingEnabled(context)) return emptyList()
        val fix = ShiftStateStore.read(context)
        val lat = fix.lastLat
        val lng = fix.lastLng
        if (lat == null || lng == null || nowMs - fix.lastFixAtMs > MAX_FIX_AGE_MS) return emptyList()
        val hash = addressHash(address)
        val body = JSONObject().put("store", key).put("geohash", GeoMath.encodeGeohash(lat, lng, 5)).putTime(nowMs)
            .apply { hash?.let { put("address_hash", it) } }
        val cacheKey = listOf(key, body["geohash"], body["dow"], body["hour"], hash).joinToString("|")
        val known = cache[cacheKey]
        if (known != null && nowMs - known.atMs < (if (known.stores == null) RETRY_MS else CACHE_MS)) {
            return known.stores ?: if (onReady == null) null else emptyList()
        }
        cache[cacheKey] = Cached(null, nowMs)
        worker.execute {
            val stores = post("$API/lookup", body)?.let { runCatching { parse(it) }.getOrNull() }
            if (cache.size > 200) cache.clear()
            cache[cacheKey] = Cached(stores, nowMs)
            if (onReady != null) main.post { onReady() }
        }
        return null
    }

    /** One line for the offer card. With two branches in town, the offer does not say which, so no line. */
    fun offerNote(context: Context, offer: OfferSnapshot, nowMs: Long): String? =
        near(context, offer.merchantName, null, nowMs)?.singleOrNull()
            ?.let { SharedStoreCopy.offerNote(it, shopping = StoreTimes.shopItems(offer) != null) }

    /** The wait to warn about, and whether it is the driver's own. Null when the store is not busy now. */
    fun busyWait(own: List<StoreVisit>, shared: List<SharedStore>, lat: Double, lng: Double, bucket: String): Pair<Int, Boolean>? {
        val mine = own.filter {
            it.timeBucket == bucket && GeoMath.haversineMiles(lat, lng, it.lat, it.lng) <= SAME_STORE_MILES
        }
        val found = if (mine.size >= MIN_OWN_VISITS) {
            Math.round(StoreWaits.expected(mine, bucket).minutes).toInt() to true
        } else {
            shared.filter { it.atThisTime && GeoMath.haversineMiles(lat, lng, it.lat, it.lng) <= SAME_STORE_MILES }
                .minByOrNull { GeoMath.haversineMiles(lat, lng, it.lat, it.lng) }?.waitMinutes?.let { it to false }
        }
        return found?.takeIf { it.first >= BUSY_MINUTES }
    }

    /** The driver tapped that they arrived. Warns once per visit if the store is usually busy right now. */
    fun onArrived(context: Context, storeName: String?, nowMs: Long) {
        val key = StoreTimes.normalize(storeName)
        if (key.isEmpty() || !ShiftStateStore.isStoreWaitSharingEnabled(context)) return
        if (nowMs - (alertedAt[key] ?: 0L) < ALERT_GAP_MS) return
        alertedAt[key] = nowMs
        fun warn(shared: List<SharedStore>) {
            val fix = ShiftStateStore.read(context)
            val lat = fix.lastLat ?: return
            val lng = fix.lastLng ?: return
            if (!fix.isActive) return
            val own = try {
                StoreWaitDb.get(context).visits(storeName)
            } catch (_: android.database.SQLException) {
                emptyList()
            }
            val (minutes, isOwn) = busyWait(own, shared, lat, lng, StoreWaits.timeBucket(nowMs)) ?: return
            val text = SharedStoreCopy.busy(minutes, isOwn)
            FloatingPinApproachOverlayManager.showBusyStore(context, text, ALERT_MS)
            CarTtsManager.speak(context, "Busy store. ${text.replace(" min ", " minutes ")}")
        }
        near(context, storeName, null, nowMs) { warn(near(context, storeName, null, nowMs).orEmpty()) }?.let(::warn)
    }

    private fun post(url: String, body: JSONObject): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 5_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
        } catch (_: java.io.IOException) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
