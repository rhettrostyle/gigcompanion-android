package app.thegigcompanion.capture.stackpilot

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.DropOffAddress
import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.capture.StoreTimes
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/** One finished pickup: which store, where it is, and how long the driver waited. */
data class StoreVisit(
    val storeKey: String,
    val addressKey: String?,
    val timeBucket: String,
    val waitMinutes: Double,
    val lat: Double,
    val lng: Double,
    val finishedAtMs: Long,
)

data class ExpectedWait(val minutes: Double, val runs: Int)

object StoreWaits {
    /** Only the latest pickups count, so a store that has slowed down shows it quickly. */
    const val RECENT_VISITS = 10
    private const val MIN_BUCKET_VISITS = 2
    val NONE = ExpectedWait(0.0, 0)

    fun timeBucket(atMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val time = Instant.ofEpochMilli(atMs).atZone(zone)
        val weekend = time.dayOfWeek == DayOfWeek.SATURDAY || time.dayOfWeek == DayOfWeek.SUNDAY
        val part = when (time.hour) {
            in 5..10 -> "BREAKFAST"
            in 11..13 -> "LUNCH"
            in 14..16 -> "AFTERNOON"
            in 17..20 -> "DINNER"
            else -> "LATE"
        }
        return if (weekend) "WEEKEND_$part" else "WEEKDAY_$part"
    }

    /** This time of day after 2 pickups, then any time of day, then no wait at all. */
    fun expected(visits: List<StoreVisit>, timeBucket: String): ExpectedWait {
        val now = visits.filter { it.timeBucket == timeBucket }
        val used = (if (now.size >= MIN_BUCKET_VISITS) now else visits)
            .sortedByDescending { it.finishedAtMs }.take(RECENT_VISITS)
        return if (used.isEmpty()) NONE else ExpectedWait(used.map { it.waitMinutes }.average(), used.size)
    }

    fun addressKey(address: String?): String? =
        address?.substringBefore(',')?.let(DoorstepPinStore::normalizeAddressKey)?.takeIf { it.isNotEmpty() }

    /** Two branches of a chain never share a wait. With no address to compare, the name has to do. */
    fun sameStore(visits: List<StoreVisit>, address: String?): List<StoreVisit> {
        val key = addressKey(address)
        return visits.filter {
            if (key == null || it.addressKey == null) key == null && it.addressKey == null
            else DropOffAddress.sameBuilding(it.addressKey, key)
        }
    }
}

/**
 * Remembers this shift's recent GPS points, in memory only, to tell when the driver reached the store.
 * It covers a forgotten "arrived" tap, and apps whose buttons are not known yet.
 */
class ArrivalTrack {
    private data class Fix(val lat: Double, val lng: Double, val atMs: Long)

    private val fixes = ArrayDeque<Fix>()

    @Synchronized
    fun add(lat: Double, lng: Double, atMs: Long) {
        fixes.addLast(Fix(lat, lng, atMs))
        while (fixes.isNotEmpty() && (fixes.size > MAX_FIXES || atMs - fixes.first().atMs > KEEP_MS)) fixes.removeFirst()
    }

    data class Stay(
        val lat: Double,
        val lng: Double,
        val sinceMs: Long,
        /** False when the driver was already here at the first GPS point, so [sinceMs] is too late. */
        val arrivalSeen: Boolean,
    ) {
        /** The wait for an order starts on arrival, or on accepting it if the driver was already there. */
        fun waitStart(acceptedAtMs: Long, nowMs: Long): Long? = when {
            nowMs - sinceMs < MIN_STAY_MS -> null
            !arrivalSeen && sinceMs > acceptedAtMs -> null
            else -> maxOf(sinceMs, acceptedAtMs).takeIf { nowMs - it in 0..MAX_WAIT_MS }
        }
    }

    /** Where the driver is now, and since when. */
    @Synchronized
    fun stay(): Stay? {
        val here = fixes.lastOrNull() ?: return null
        val before = fixes.indexOfLast { GeoMath.haversineMiles(here.lat, here.lng, it.lat, it.lng) > STORE_RADIUS_MILES }
        return Stay(here.lat, here.lng, fixes[before + 1].atMs, arrivalSeen = before >= 0)
    }

    @Synchronized
    fun clear() = fixes.clear()

    companion object {
        /** About 130 m, enough for a parking lot. */
        const val STORE_RADIUS_MILES = 0.08
        /** Shorter is a red light, not a pickup. */
        const val MIN_STAY_MS = 60_000L
        const val MAX_WAIT_MS = 90 * 60_000L
        private const val KEEP_MS = 2 * 3_600_000L
        private const val MAX_FIXES = 2_500
    }
}

/** Store waits, kept on this phone only. Holds stores, never customers. */
class StoreWaitDb private constructor(context: Context) : SQLiteOpenHelper(context, "stack_pilot.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE store_visits (id INTEGER PRIMARY KEY, store_key TEXT NOT NULL, address_key TEXT, " +
                "time_bucket TEXT NOT NULL, wait_minutes REAL NOT NULL, lat REAL NOT NULL, lng REAL NOT NULL, " +
                "finished_at_ms INTEGER NOT NULL)",
        )
        db.execSQL("CREATE INDEX store_visits_by_store ON store_visits (store_key, finished_at_ms)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun visits(storeName: String?): List<StoreVisit> {
        val key = StoreTimes.normalize(storeName)
        if (key.isEmpty()) return emptyList()
        return readableDatabase.rawQuery(
            "SELECT store_key, address_key, time_bucket, wait_minutes, lat, lng, finished_at_ms " +
                "FROM store_visits WHERE store_key = ? ORDER BY finished_at_ms DESC LIMIT 200",
            arrayOf(key),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        StoreVisit(
                            c.getString(0), if (c.isNull(1)) null else c.getString(1), c.getString(2),
                            c.getDouble(3), c.getDouble(4), c.getDouble(5), c.getLong(6),
                        ),
                    )
                }
            }
        }
    }

    /** Several orders from one stop, or a second look at the pickup screen, still count as one visit. */
    fun add(visit: StoreVisit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(
                "store_visits",
                "store_key = ? AND COALESCE(address_key, '') = ? AND finished_at_ms > ${visit.finishedAtMs - SAME_VISIT_MS}",
                arrayOf(visit.storeKey, visit.addressKey.orEmpty()),
            )
            db.insert(
                "store_visits", null,
                ContentValues().apply {
                    put("store_key", visit.storeKey)
                    put("address_key", visit.addressKey)
                    put("time_bucket", visit.timeBucket)
                    put("wait_minutes", visit.waitMinutes)
                    put("lat", visit.lat)
                    put("lng", visit.lng)
                    put("finished_at_ms", visit.finishedAtMs)
                },
            )
            db.execSQL(
                "DELETE FROM store_visits WHERE id NOT IN " +
                    "(SELECT id FROM store_visits ORDER BY finished_at_ms DESC LIMIT $MAX_VISITS)",
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private const val SAME_VISIT_MS = 10 * 60_000L
        private const val MAX_VISITS = 3_000

        @Volatile
        private var instance: StoreWaitDb? = null

        fun get(context: Context): StoreWaitDb = instance ?: synchronized(this) {
            instance ?: StoreWaitDb(context.applicationContext).also { instance = it }
        }
    }
}
