package app.thegigcompanion.capture

import android.content.Context
import android.content.SharedPreferences
import app.thegigcompanion.android.data.DropOffAddress
import app.thegigcompanion.android.data.SharedNotes
import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.stackpilot.DriverSharing
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONObject

/** How an order was handed off, as far as the gig app's own buttons say. */
enum class DropOffProof(val wire: String) { PHOTO("photo"), SIGNATURE("signature"), HANDED("handed"), OTHER("other") }

/**
 * Sends the exact spot of every finished drop-off to our database, so a door can be confirmed by several
 * drivers. The address goes as a one-way code. No name, note, gate code, order, account, or time of day.
 */
object DropOffSpots {
    private const val API = "https://thegigcompanion.app/api/dropoff-spots"
    private const val PREFS = "gc_dropoff_spots_v1"
    private const val OUTBOX = "outbox:"
    private const val KEY_PHONE = "phone_secret"
    private const val MAX_WAITING = 200

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "dropoff-spots").apply { isDaemon = true } }

    fun isOn(context: Context): Boolean = ShiftStateStore.dropOffSpotsChoice(context) == true

    /** Drivers who agreed before this existed were told addresses stay on the phone, so they are asked once. */
    fun needsNotice(context: Context): Boolean =
        ShiftStateStore.dropOffSpotsChoice(context) == null &&
            ShiftStateStore.isAutoCaptureDisclosureAccepted(context) &&
            !ShiftStateStore.read(context).isActive

    /** The same checks as an auto-saved pin: a real address, stopped, a good GPS fix, and not at the store. */
    fun spotOf(trip: ActiveTrip, fix: DeviceGpsFix?, isShiftActive: Boolean, pickupSpots: List<Pair<Double, Double>>) =
        PassiveDropOffPinEvaluator.evaluate(
            PassiveDropOffPinInput(true, isShiftActive, fix, existingPins = emptyList(), trip = trip, pickupSpots = pickupSpots),
        ) as? PassiveDropOffPinDecision.SavePrivatePin

    fun body(phone: String, spot: PassiveDropOffPinDecision.SavePrivatePin, proof: DropOffProof): JSONObject? {
        val address = SharedNotes.addressCode(spot.addressKey) ?: return null
        val area = GeoMath.encodeGeohash(spot.lat, spot.lng, 4)
        return JSONObject()
            .put("address", address)
            .put("building", SharedNotes.addressCode(DropOffAddress.building(spot.addressKey)) ?: address)
            // Different at every address, so one driver's drop-offs cannot be tied together
            .put("reporter", sha256("$phone|$address|$area").take(32))
            .put("lat", Math.round(spot.lat * 1e5) / 1e5)
            .put("lng", Math.round(spot.lng * 1e5) / 1e5)
            .put("accuracy", Math.round(spot.accuracyMeters).toInt())
            .put("proof", proof.wire)
            .put("platform", spot.platform)
    }

    fun record(context: Context, spot: PassiveDropOffPinDecision.SavePrivatePin, proof: DropOffProof) {
        val store = prefs(context)
        val phone = store.getString(KEY_PHONE, null)
            ?: UUID.randomUUID().toString().also { store.edit().putString(KEY_PHONE, it).apply() }
        val body = body(phone, spot, proof) ?: return
        if (store.all.size <= MAX_WAITING) {
            store.edit().putString(OUTBOX + body.getString("reporter"), body.toString()).apply()
        }
        worker.execute {
            for ((key, value) in store.all) {
                if (!key.startsWith(OUTBOX) || value !is String || !isOn(context)) continue
                val status = DriverSharing.post(API, JSONObject(value)).status
                // Kept while there is no signal
                if (status == 200 || status == 400) store.edit().remove(key).apply()
            }
        }
    }

    /** Anything still waiting to be sent is dropped when the driver turns this off. */
    fun setOn(context: Context, on: Boolean) {
        ShiftStateStore.setDropOffSpotsChoice(context, on)
        if (on) return
        val store = prefs(context)
        store.edit().apply { store.all.keys.filter { it.startsWith(OUTBOX) }.forEach(::remove) }.apply()
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
}
