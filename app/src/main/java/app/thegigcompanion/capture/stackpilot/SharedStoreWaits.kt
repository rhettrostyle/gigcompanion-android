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

/** Why a store counts as busy. */
sealed interface BusyWait {
    data class Often(val long: Int, val visits: Int) : BusyWait
    data class Usual(val minutes: Int, val own: Boolean, val atThisTime: Boolean) : BusyWait
}

/** Wording for shared store times, in one place for later translation. */
object SharedStoreCopy {
    const val BADGE = "Busy store"

    fun offerNote(store: SharedStore, shopping: Boolean): String? = when {
        shopping -> store.itemsPerMinute?.let { String.format(Locale.US, "Drivers shop about %.1f items a min here", it) }
        store.waitMinutes == null || store.waitMinutes < 1 -> null
        store.atThisTime -> "Drivers wait about ${store.waitMinutes} min here around this time"
        else -> "Drivers usually wait about ${store.waitMinutes} min here"
    }

    fun busy(wait: BusyWait): String = when (wait) {
        is BusyWait.Often -> "You waited ${SharedStoreWaits.BUSY_MINUTES} min or more on ${wait.long} of your last ${wait.visits} visits here."
        is BusyWait.Usual -> (if (wait.own) "You" else "Drivers") + " usually wait about ${wait.minutes} min here" +
            if (wait.atThisTime) " around this time." else "."
    }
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
    /** More than 2. */
    private const val MIN_LONG_WAITS = 3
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
        worker.execute { DriverSharing.post(API, body) }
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
            val stores = DriverSharing.post("$API/lookup", body).body?.let { runCatching { parse(it) }.getOrNull() }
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

    /**
     * Whether to warn about this store. Until waits go by day and hour, more than 2 long waits among the
     * driver's last visits is enough. Null when the store is not known to be busy.
     */
    fun busyWait(
        own: List<StoreVisit>,
        shared: List<SharedStore>,
        lat: Double,
        lng: Double,
        bucket: String,
        stage: Int = DriverSharing.stage,
    ): BusyWait? {
        val mine = own.filter { GeoMath.haversineMiles(lat, lng, it.lat, it.lng) <= SAME_STORE_MILES }
        if (stage >= DriverSharing.BY_TIME) {
            val now = mine.filter { it.timeBucket == bucket }
            if (now.size >= MIN_OWN_VISITS) {
                return usual(Math.round(StoreWaits.expected(now, bucket).minutes).toInt(), own = true, atThisTime = true)
            }
        } else {
            val recent = mine.sortedByDescending { it.finishedAtMs }.take(StoreWaits.RECENT_VISITS)
            val long = recent.count { it.waitMinutes >= BUSY_MINUTES }
            if (long >= MIN_LONG_WAITS) return BusyWait.Often(long, recent.size)
        }
        if (stage < DriverSharing.SHARED) return null
        return shared
            .filter { (it.atThisTime || stage < DriverSharing.BY_TIME) && GeoMath.haversineMiles(lat, lng, it.lat, it.lng) <= SAME_STORE_MILES }
            .minByOrNull { GeoMath.haversineMiles(lat, lng, it.lat, it.lng) }
            ?.let { store -> store.waitMinutes?.let { usual(it, own = false, atThisTime = store.atThisTime) } }
    }

    private fun usual(minutes: Int, own: Boolean, atThisTime: Boolean) =
        BusyWait.Usual(minutes, own, atThisTime).takeIf { minutes >= BUSY_MINUTES }

    /** The driver tapped that they arrived. Warns once per visit if the store is usually busy right now. */
    fun onArrived(context: Context, storeName: String?, nowMs: Long) {
        val key = StoreTimes.normalize(storeName)
        if (key.isEmpty()) return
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
            val text = SharedStoreCopy.busy(busyWait(own, shared, lat, lng, StoreWaits.timeBucket(nowMs)) ?: return)
            FloatingPinApproachOverlayManager.showBusyStore(context, text, ALERT_MS)
            CarTtsManager.speak(context, "Busy store. ${text.replace(" min ", " minutes ")}")
        }
        near(context, storeName, null, nowMs) { warn(near(context, storeName, null, nowMs).orEmpty()) }?.let(::warn)
    }
}
