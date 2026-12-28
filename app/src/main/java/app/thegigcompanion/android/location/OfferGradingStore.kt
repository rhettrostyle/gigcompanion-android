package app.thegigcompanion.android.location

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import app.thegigcompanion.capture.OfferEvaluation
import app.thegigcompanion.capture.OfferEvaluator
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.StoreTimes
import app.thegigcompanion.capture.TripSample
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the offer card needs to grade like Offer Check in the web app: the driver's own settings sent
 * by the web app, and how long their finished orders took. Kept on this phone only.
 */
object OfferGradingStore {
    private const val PREFS = "gc_offer_grading"
    private const val KEY_TRIPS = "trips_json"
    private const val KEY_LAST_MPG = "last_mpg"
    private const val MAX_TRIPS = 200

    /** Web setting names and the values accepted for each. */
    private val SETTINGS = mapOf(
        "pace" to 0.5..1.5,
        "sec_item" to 15.0..300.0,
        "mpg" to 8.0..150.0,
        "gas" to 0.5..15.0,
        "wear" to 0.0..2.0,
        "min_dpm" to 0.1..20.0,
        "min_pay" to 0.1..200.0,
    )

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun parseSetting(name: String, raw: String?): Double? =
        raw?.toDoubleOrNull()?.takeIf { it.isFinite() && SETTINGS[name]?.contains(it) == true }

    /** Saves the grading settings carried by a web sync link. Links from older web versions have none. */
    fun saveFromWeb(context: Context, uri: Uri) {
        val p = prefs(context)
        val edit = p.edit()
        for (name in SETTINGS.keys) {
            val value = parseSetting(name, uri.getQueryParameter("g_$name")) ?: continue
            // A vehicle picked on this phone stays until the vehicle is changed in the web app.
            if (name == "mpg") {
                if (p.getFloat(KEY_LAST_MPG, -1f) == value.toFloat()) continue
                edit.putFloat(KEY_LAST_MPG, value.toFloat())
            }
            edit.putFloat(name, value.toFloat())
        }
        edit.apply()
    }

    fun onVehiclePickedOnPhone(context: Context) = prefs(context).edit().remove("mpg").apply()

    private fun setting(p: SharedPreferences, name: String): Double? =
        if (p.contains(name)) Math.round(p.getFloat(name, 0f) * 1_000.0) / 1_000.0 else null

    fun pace(context: Context): Double = setting(prefs(context), "pace") ?: OfferEvaluator.DEFAULT_PACE_MULTIPLIER

    fun evaluate(context: Context, offer: OfferSnapshot, preset: SimpleVehiclePreset): OfferEvaluation? {
        val p = prefs(context)
        val mpg = setting(p, "mpg")
        return OfferEvaluator.evaluate(
            offer = offer,
            vehiclePreset = preset,
            wearRatePerMileUsd = setting(p, "wear") ?: ShiftStateStore.getWearRatePerMileUsd(context),
            paceMultiplier = setting(p, "pace") ?: OfferEvaluator.DEFAULT_PACE_MULTIPLIER,
            minDollarsPerMile = setting(p, "min_dpm") ?: OfferEvaluator.DEFAULT_MIN_DOLLARS_PER_MILE,
            minOrderPayout = setting(p, "min_pay") ?: OfferEvaluator.DEFAULT_MIN_ORDER_PAYOUT,
            secondsPerItem = setting(p, "sec_item") ?: StoreTimes.DEFAULT_SECONDS_PER_ITEM,
            mpg = mpg ?: preset.mpg,
            // An EV picked on this phone does not use the web app's gas price.
            fuelPrice = setting(p, "gas").takeIf { mpg != null || preset != SimpleVehiclePreset.EV }
                ?: preset.fuelCostPerUnit,
            samples = StoreTimes.withoutOverlaps(parseTrips(p.getString(KEY_TRIPS, null))),
        )
    }

    @Synchronized
    fun recordTrip(context: Context, store: String?, miles: Double?, minutes: Int?, items: Int?, orders: Int, atMs: Long) {
        // An order with no store or miles still counts, because it shows which orders overlapped.
        if (minutes == null || minutes <= 0) return
        val sample = TripSample(
            store = StoreTimes.normalize(store).take(64),
            miles = miles?.takeIf { orders <= 1 && it.isFinite() && it > 0.0 } ?: 0.0,
            minutes = minutes,
            items = items,
            completedAtMs = atMs,
        )
        val p = prefs(context)
        val trips = (parseTrips(p.getString(KEY_TRIPS, null)) + sample).takeLast(MAX_TRIPS)
        p.edit().putString(KEY_TRIPS, serializeTrips(trips)).apply()
    }

    fun serializeTrips(trips: List<TripSample>): String = JSONArray().apply {
        trips.forEach { t ->
            put(
                JSONObject().put("s", t.store).put("mi", t.miles).put("min", t.minutes).put("at", t.completedAtMs)
                    .apply { t.items?.let { put("n", it) } },
            )
        }
    }.toString()

    fun parseTrips(raw: String?): List<TripSample> = try {
        val arr = JSONArray(raw ?: "[]")
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { o ->
            TripSample(
                store = o.optString("s"),
                miles = o.optDouble("mi", 0.0),
                minutes = o.optInt("min"),
                items = o.optInt("n").takeIf { it > 0 },
                completedAtMs = o.optLong("at"),
            )
        }
    } catch (_: Exception) {
        emptyList()
    }
}
