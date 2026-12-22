package app.thegigcompanion.android.location

import android.content.Context
import android.content.SharedPreferences
import app.thegigcompanion.capture.DoorDashCompletionSummary
import java.util.UUID

enum class SimpleVehiclePreset(
    val wireKey: String,
    val displayName: String,
    val mpg: Double,
    val fuelCostPerUnit: Double,
    val irsMileageRate2026H2: Double,
    val targetHourlyUsd: Double,
) {
    GAS_CAR(
        wireKey = "gas_car",
        displayName = "Gas Car",
        mpg = 28.0,
        fuelCostPerUnit = 3.35,
        irsMileageRate2026H2 = 0.76,
        targetHourlyUsd = 22.0,
    ),
    HYBRID(
        wireKey = "hybrid",
        displayName = "Hybrid",
        mpg = 48.0,
        fuelCostPerUnit = 3.35,
        irsMileageRate2026H2 = 0.76,
        targetHourlyUsd = 22.0,
    ),
    EV(
        wireKey = "ev",
        displayName = "EV",
        mpg = 115.0,
        fuelCostPerUnit = 1.40,
        irsMileageRate2026H2 = 0.76,
        targetHourlyUsd = 22.0,
    ),
    SCOOTER(
        wireKey = "scooter",
        displayName = "Scooter",
        mpg = 85.0,
        fuelCostPerUnit = 3.35,
        irsMileageRate2026H2 = 0.76,
        targetHourlyUsd = 20.0,
    );

    companion object {
        fun fromWireKey(raw: String?): SimpleVehiclePreset {
            return entries.firstOrNull { it.wireKey.equals(raw?.trim(), ignoreCase = true) } ?: GAS_CAR
        }
    }
}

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
    val advancedDebugMode: Boolean,
    val vehiclePreset: SimpleVehiclePreset,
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
    const val DEFAULT_ADVANCED_DEBUG_MODE = false

    private const val KEY_FIX_COUNT = "fix_count"
    private const val KEY_TTS_ENABLED = "tts_enabled"
    private const val KEY_ADVANCED_DEBUG_MODE = "advanced_debug_mode"
    private const val KEY_SIMPLE_VEHICLE_PRESET = "simple_vehicle_preset"
    private const val KEY_WEAR_RATE_PER_MILE_BITS = "wear_rate_per_mile_bits"
    private const val KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED = "auto_capture_disclosure_accepted"
    private const val KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED_AT = "auto_capture_disclosure_accepted_at_ms"
    private const val KEY_DISMISSED_PERMISSION_IDS = "dismissed_permission_ids"
    const val DEFAULT_WEAR_RATE_PER_MILE_USD = 0.10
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
            advancedDebugMode = p.getBoolean(KEY_ADVANCED_DEBUG_MODE, DEFAULT_ADVANCED_DEBUG_MODE),
            vehiclePreset = SimpleVehiclePreset.fromWireKey(
                p.getString(KEY_SIMPLE_VEHICLE_PRESET, SimpleVehiclePreset.GAS_CAR.wireKey),
            ),
            activeOffer = offer,
        )
    }

    fun isAdvancedDebugMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ADVANCED_DEBUG_MODE, DEFAULT_ADVANCED_DEBUG_MODE)

    @Synchronized
    fun setAdvancedDebugMode(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_ADVANCED_DEBUG_MODE, enabled)
            .apply()
        return enabled
    }

    @Synchronized
    fun toggleAdvancedDebugMode(context: Context): Boolean =
        setAdvancedDebugMode(context, !isAdvancedDebugMode(context))

    fun getVehiclePreset(context: Context): SimpleVehiclePreset =
        SimpleVehiclePreset.fromWireKey(
            prefs(context).getString(KEY_SIMPLE_VEHICLE_PRESET, SimpleVehiclePreset.GAS_CAR.wireKey),
        )

    @Synchronized
    fun setVehiclePreset(context: Context, preset: SimpleVehiclePreset): SimpleVehiclePreset {
        prefs(context).edit()
            .putString(KEY_SIMPLE_VEHICLE_PRESET, preset.wireKey)
            .apply()
        return preset
    }

    fun getWearRatePerMileUsd(context: Context): Double {
        val raw = Double.fromBits(
            prefs(context).getLong(
                KEY_WEAR_RATE_PER_MILE_BITS,
                DEFAULT_WEAR_RATE_PER_MILE_USD.toRawBits(),
            ),
        )
        return if (raw.isFinite() && raw in 0.0..2.0) raw else DEFAULT_WEAR_RATE_PER_MILE_USD
    }

    @Synchronized
    fun setWearRatePerMileUsd(context: Context, rateUsd: Double): Double {
        val safe = if (rateUsd.isFinite()) rateUsd.coerceIn(0.0, 2.0) else DEFAULT_WEAR_RATE_PER_MILE_USD
        prefs(context).edit()
            .putLong(KEY_WEAR_RATE_PER_MILE_BITS, safe.toRawBits())
            .apply()
        return safe
    }

    fun isAutoCaptureDisclosureAccepted(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED, false)

    fun getAutoCaptureDisclosureAcceptedAtMs(context: Context): Long =
        prefs(context).getLong(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED_AT, 0L)

    @Synchronized
    fun recordAutoCaptureDisclosureAccepted(
        context: Context,
        acceptedAtMs: Long = System.currentTimeMillis(),
    ): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED, true)
            .putLong(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED_AT, acceptedAtMs)
            .apply()
        return true
    }

    @Synchronized
    fun clearAutoCaptureDisclosureAccepted(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED, false)
            .remove(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED_AT)
            .apply()
    }

    fun getDismissedPermissionIds(context: Context): Set<String> {
        val raw = prefs(context).getStringSet(KEY_DISMISSED_PERMISSION_IDS, emptySet())
        return raw?.toSet() ?: emptySet()
    }

    @Synchronized
    fun markPermissionDismissed(context: Context, permissionId: String): Set<String> {
        val next = getDismissedPermissionIds(context) + permissionId
        prefs(context).edit()
            .putStringSet(KEY_DISMISSED_PERMISSION_IDS, next)
            .apply()
        return next
    }

    @Synchronized
    fun clearDismissedPermissionIds(context: Context) {
        prefs(context).edit()
            .remove(KEY_DISMISSED_PERMISSION_IDS)
            .apply()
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

    /**
     * Pure shift-total reconciliation for a read-only [DoorDashCompletionSummary].
     * Strictly gated behind `current.isActive == true` and never overwrites pre-order
     * offer miles or delivery/gate-code notes with nulls.
     */
    fun applyDoorDashCompletionSummary(
        current: ShiftSnapshot,
        summary: DoorDashCompletionSummary,
    ): ShiftSnapshot {
        if (!current.isActive) return current

        val updatedEarnings = when {
            summary.dashTotal != null -> maxOf(current.earningsUsd, summary.dashTotal.coerceAtLeast(0.0))
            summary.offerPayout != null -> current.earningsUsd + summary.offerPayout.coerceAtLeast(0.0)
            else -> current.earningsUsd
        }
        val updatedAcceptedOrders = summary.offersAccepted
            ?.let { maxOf(current.acceptedOrders, it.coerceAtLeast(0)) }
            ?: (current.acceptedOrders + 1)
        val updatedNetPerHour = if (
            summary.onlineTimeMinutes != null &&
            summary.onlineTimeMinutes > 0 &&
            updatedEarnings > 0.0
        ) {
            updatedEarnings / (summary.onlineTimeMinutes.toDouble() / 60.0)
        } else {
            current.netPerHourUsd
        }
        val updatedActiveOffer = current.activeOffer?.let { active ->
            if (active.platform.equals("DoorDash", ignoreCase = true) && summary.offerPayout != null) {
                active.copy(payoutUsd = summary.offerPayout.coerceAtLeast(0.0))
            } else {
                active
            }
        }

        return current.copy(
            earningsUsd = updatedEarnings,
            netPerHourUsd = updatedNetPerHour,
            acceptedOrders = updatedAcceptedOrders,
            activeOffer = updatedActiveOffer,
        )
    }

    @Synchronized
    fun recordDoorDashCompletion(
        context: Context,
        summary: DoorDashCompletionSummary,
    ): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current
        val updated = applyDoorDashCompletionSummary(current, summary)
        val editor = prefs(context).edit()
            .putLong(KEY_EARNINGS_BITS, updated.earningsUsd.coerceAtLeast(0.0).toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, updated.netPerHourUsd.toRawBits())
            .putInt(KEY_ACCEPTED_ORDERS, updated.acceptedOrders.coerceAtLeast(0))
        if (updated.activeOffer != null && updated.activeOffer.payoutUsd != current.activeOffer?.payoutUsd) {
            editor.putLong(KEY_OFFER_PAYOUT_BITS, updated.activeOffer.payoutUsd.toRawBits())
        }
        editor.apply()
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
