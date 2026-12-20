package app.thegigcompanion.android.location

import android.content.Context
import android.content.SharedPreferences
import java.util.UUID

data class ActiveOfferSnapshot(
    val title: String,
    val platform: String,
    val payoutUsd: Double,
    val miles: Double,
    val netPerHourUsd: Double,
    val gradeLetter: String,
    val notes: String?,
    val lat: Double?,
    val lng: Double?,
)

data class ShiftSnapshot(
    val isActive: Boolean,
    val shiftId: String?,
    val platform: String,
    val startedAtMs: Long,
    val totalMiles: Double,
    val earningsUsd: Double,
    val netPerHourUsd: Double,
    val acceptedOrders: Int,
    val lastLat: Double?,
    val lastLng: Double?,
    val lastGeohash: String?,
    val lastFixAtMs: Long,
    val fixCount: Int,
    val ttsEnabled: Boolean,
    val activeOffer: ActiveOfferSnapshot?,
)

/**
 * Local persistent store for the active background GPS shift so tracked mileage survives
 * app switching (DoorDash / Uber Eats / Google Maps) and process restarts.
 */
object ShiftStateStore {
    private const val PREFS_NAME = "gc_shift_state_v1"

    private const val KEY_ACTIVE = "is_active"
    private const val KEY_SHIFT_ID = "shift_id"
    private const val KEY_PLATFORM = "platform"
    private const val KEY_STARTED_AT = "started_at_ms"
    private const val KEY_TOTAL_MILES_BITS = "total_miles_bits"
    private const val KEY_EARNINGS_BITS = "earnings_usd_bits"
    private const val KEY_NET_PER_HR_BITS = "net_per_hr_bits"
    private const val KEY_ACCEPTED_ORDERS = "accepted_orders"
    private const val KEY_HAS_LAST_FIX = "has_last_fix"
    private const val KEY_LAST_LAT_BITS = "last_lat_bits"
    private const val KEY_LAST_LNG_BITS = "last_lng_bits"
    private const val KEY_LAST_GEOHASH = "last_geohash"
    private const val KEY_LAST_FIX_AT = "last_fix_at_ms"
    private const val KEY_FIX_COUNT = "fix_count"
    private const val KEY_TTS_ENABLED = "tts_enabled"
    private const val KEY_HAS_OFFER = "has_active_offer"
    private const val KEY_OFFER_TITLE = "offer_title"
    private const val KEY_OFFER_PLATFORM = "offer_platform"
    private const val KEY_OFFER_PAYOUT_BITS = "offer_payout_bits"
    private const val KEY_OFFER_MILES_BITS = "offer_miles_bits"
    private const val KEY_OFFER_NET_HR_BITS = "offer_net_hr_bits"
    private const val KEY_OFFER_GRADE = "offer_grade"
    private const val KEY_OFFER_NOTES = "offer_notes"
    private const val KEY_OFFER_HAS_COORDS = "offer_has_coords"
    private const val KEY_OFFER_LAT_BITS = "offer_lat_bits"
    private const val KEY_OFFER_LNG_BITS = "offer_lng_bits"

    // Filter out stationary GPS jitter (< ~26 ft) and implausible GPS teleport spikes (> 2 mi / tick)
    private const val MAX_ACCEPTABLE_ACCURACY_METERS = 50f
    private const val MIN_DELTA_MILES = 0.005
    private const val MAX_DELTA_MILES = 2.0

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun read(context: Context): ShiftSnapshot {
        val p = prefs(context)
        val hasFix = p.getBoolean(KEY_HAS_LAST_FIX, false)
        val hasOffer = p.getBoolean(KEY_HAS_OFFER, false)
        val offer = if (hasOffer) {
            val offerHasCoords = p.getBoolean(KEY_OFFER_HAS_COORDS, false)
            ActiveOfferSnapshot(
                title = p.getString(KEY_OFFER_TITLE, "Active Offer") ?: "Active Offer",
                platform = p.getString(KEY_OFFER_PLATFORM, "DoorDash") ?: "DoorDash",
                payoutUsd = Double.fromBits(p.getLong(KEY_OFFER_PAYOUT_BITS, 0.0.toRawBits())),
                miles = Double.fromBits(p.getLong(KEY_OFFER_MILES_BITS, 0.0.toRawBits())),
                netPerHourUsd = Double.fromBits(p.getLong(KEY_OFFER_NET_HR_BITS, 0.0.toRawBits())),
                gradeLetter = p.getString(KEY_OFFER_GRADE, "A") ?: "A",
                notes = p.getString(KEY_OFFER_NOTES, null),
                lat = if (offerHasCoords) Double.fromBits(p.getLong(KEY_OFFER_LAT_BITS, 0L)) else null,
                lng = if (offerHasCoords) Double.fromBits(p.getLong(KEY_OFFER_LNG_BITS, 0L)) else null,
            )
        } else {
            null
        }
        return ShiftSnapshot(
            isActive = p.getBoolean(KEY_ACTIVE, false),
            shiftId = p.getString(KEY_SHIFT_ID, null),
            platform = p.getString(KEY_PLATFORM, "Multi-App") ?: "Multi-App",
            startedAtMs = p.getLong(KEY_STARTED_AT, 0L),
            totalMiles = Double.fromBits(p.getLong(KEY_TOTAL_MILES_BITS, 0.0.toRawBits())),
            earningsUsd = Double.fromBits(p.getLong(KEY_EARNINGS_BITS, 0.0.toRawBits())),
            netPerHourUsd = Double.fromBits(p.getLong(KEY_NET_PER_HR_BITS, 0.0.toRawBits())),
            acceptedOrders = p.getInt(KEY_ACCEPTED_ORDERS, 0),
            lastLat = if (hasFix) Double.fromBits(p.getLong(KEY_LAST_LAT_BITS, 0L)) else null,
            lastLng = if (hasFix) Double.fromBits(p.getLong(KEY_LAST_LNG_BITS, 0L)) else null,
            lastGeohash = p.getString(KEY_LAST_GEOHASH, null),
            lastFixAtMs = p.getLong(KEY_LAST_FIX_AT, 0L),
            fixCount = p.getInt(KEY_FIX_COUNT, 0),
            ttsEnabled = p.getBoolean(KEY_TTS_ENABLED, true),
            activeOffer = offer,
        )
    }

    fun isTtsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TTS_ENABLED, true)

    @Synchronized
    fun setTtsEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_TTS_ENABLED, enabled)
            .apply()
        return enabled
    }

    @Synchronized
    fun toggleTtsEnabled(context: Context): Boolean {
        val next = !isTtsEnabled(context)
        return setTtsEnabled(context, next)
    }

    @Synchronized
    fun startShift(context: Context, platform: String = "Multi-App"): ShiftSnapshot {
        val current = read(context)
        if (current.isActive) return current

        val now = System.currentTimeMillis()
        val newShiftId = "shift_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        prefs(context).edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_SHIFT_ID, newShiftId)
            .putString(KEY_PLATFORM, platform.ifBlank { "Multi-App" }.take(64))
            .putLong(KEY_STARTED_AT, now)
            .putLong(KEY_TOTAL_MILES_BITS, 0.0.toRawBits())
            .putLong(KEY_EARNINGS_BITS, 0.0.toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, 0.0.toRawBits())
            .putInt(KEY_ACCEPTED_ORDERS, 0)
            .putBoolean(KEY_HAS_LAST_FIX, false)
            .remove(KEY_LAST_GEOHASH)
            .putLong(KEY_LAST_FIX_AT, 0L)
            .putInt(KEY_FIX_COUNT, 0)
            .apply()
        return read(context)
    }

    @Synchronized
    fun updateCockpitMetrics(
        context: Context,
        earningsUsd: Double,
        netPerHourUsd: Double,
        acceptedOrders: Int = 0,
    ): ShiftSnapshot {
        prefs(context).edit()
            .putLong(KEY_EARNINGS_BITS, earningsUsd.coerceAtLeast(0.0).toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, netPerHourUsd.toRawBits())
            .putInt(KEY_ACCEPTED_ORDERS, acceptedOrders.coerceAtLeast(0))
            .apply()
        return read(context)
    }

    @Synchronized
    fun setActiveOffer(context: Context, offer: ActiveOfferSnapshot?): ShiftSnapshot {
        val editor = prefs(context).edit()
        if (offer == null) {
            editor.putBoolean(KEY_HAS_OFFER, false)
        } else {
            editor
                .putBoolean(KEY_HAS_OFFER, true)
                .putString(KEY_OFFER_TITLE, offer.title.take(80))
                .putString(KEY_OFFER_PLATFORM, offer.platform.take(64))
                .putLong(KEY_OFFER_PAYOUT_BITS, offer.payoutUsd.toRawBits())
                .putLong(KEY_OFFER_MILES_BITS, offer.miles.toRawBits())
                .putLong(KEY_OFFER_NET_HR_BITS, offer.netPerHourUsd.toRawBits())
                .putString(KEY_OFFER_GRADE, offer.gradeLetter.take(2))
                .putString(KEY_OFFER_NOTES, offer.notes?.take(240))
            if (offer.lat != null && offer.lng != null) {
                editor
                    .putBoolean(KEY_OFFER_HAS_COORDS, true)
                    .putLong(KEY_OFFER_LAT_BITS, offer.lat.toRawBits())
                    .putLong(KEY_OFFER_LNG_BITS, offer.lng.toRawBits())
            } else {
                editor.putBoolean(KEY_OFFER_HAS_COORDS, false)
            }
        }
        editor.apply()
        return read(context)
    }

    @Synchronized
    fun recordFix(
        context: Context,
        lat: Double,
        lng: Double,
        accuracyMeters: Float,
    ): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current
        if (accuracyMeters > MAX_ACCEPTABLE_ACCURACY_METERS) return current

        var updatedMiles = current.totalMiles
        if (current.lastLat != null && current.lastLng != null) {
            val delta = GeoMath.haversineMiles(current.lastLat, current.lastLng, lat, lng)
            if (delta in MIN_DELTA_MILES..MAX_DELTA_MILES) {
                updatedMiles += delta
            }
        }

        val geohash = GeoMath.encodeGeohash(lat, lng, precision = 7)
        prefs(context).edit()
            .putLong(KEY_TOTAL_MILES_BITS, updatedMiles.toRawBits())
            .putBoolean(KEY_HAS_LAST_FIX, true)
            .putLong(KEY_LAST_LAT_BITS, lat.toRawBits())
            .putLong(KEY_LAST_LNG_BITS, lng.toRawBits())
            .putString(KEY_LAST_GEOHASH, geohash)
            .putLong(KEY_LAST_FIX_AT, System.currentTimeMillis())
            .putInt(KEY_FIX_COUNT, current.fixCount + 1)
            .apply()
        return read(context)
    }

    @Synchronized
    fun stopShift(context: Context): ShiftSnapshot {
        prefs(context).edit()
            .putBoolean(KEY_ACTIVE, false)
            .apply()
        return read(context)
    }

    fun registerListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }
}
