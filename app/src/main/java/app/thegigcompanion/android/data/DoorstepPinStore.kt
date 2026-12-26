package app.thegigcompanion.android.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Mirrors Cloudflare D1 `doorstep_pins` schema (`0003_doorstep_coordinates.sql`).
 */
data class DoorstepPinRecord(
    val id: String,
    val addressKey: String,
    val label: String?,
    val notes: String?,
    val lat: Double,
    val lng: Double,
    val platform: String?,
    val updatedAt: String,
    val isSample: Boolean = false,
) {
    fun displayTitle(): String {
        val cleanLabel = label?.trim().orEmpty()
        return if (cleanLabel.isNotEmpty()) {
            "$cleanLabel · $addressKey"
        } else {
            addressKey
        }
    }
}

/**
 * Persistent local store for synced/saved Doorstep Pins shared between the native companion
 * launcher and the Android Auto `POI` companion screen.
 */
object DoorstepPinStore {
    private const val PREFS_NAME = "gc_doorstep_pins_v1"
    private const val KEY_PINS_JSON = "pins_json"
    private const val KEY_LAST_SYNC_MS = "last_sync_ms"
    private const val API_PINS_URL = "https://thegigcompanion.app/api/doorstep-pins"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun readSavedPins(context: Context): List<DoorstepPinRecord> {
        val raw = prefs(context).getString(KEY_PINS_JSON, null) ?: return emptyList()
        return parsePinsJson(raw)
    }

    /**
     * Returns saved pins when present, or clearly labeled v1.1a sample pins anchored near
     * [anchorLat]/[anchorLng] so Android Auto & DHU testing always shows realistic pins.
     */
    fun readDisplayPins(
        context: Context,
        anchorLat: Double,
        anchorLng: Double,
    ): List<DoorstepPinRecord> {
        val saved = readSavedPins(context)
        if (saved.isNotEmpty()) return saved
        return listOf(
            DoorstepPinRecord(
                id = "sample_pin_1",
                addressKey = "1420 jackson st apt 204",
                label = "Bldg C Rear Gate",
                notes = "Gate #4421 · Park by north stairs [Sample]",
                lat = anchorLat - 0.009,
                lng = anchorLng + 0.007,
                platform = "DoorDash",
                updatedAt = "",
                isSample = true,
            ),
            DoorstepPinRecord(
                id = "sample_pin_2",
                addressKey = "810 oakridge dr unit 12b",
                label = "Side Porch Drop",
                notes = "Leave by side awning · No buzzer [Sample]",
                lat = anchorLat + 0.006,
                lng = anchorLng - 0.008,
                platform = "Uber Eats",
                updatedAt = "",
                isSample = true,
            ),
        )
    }

    @Synchronized
    fun savePins(context: Context, pins: List<DoorstepPinRecord>) {
        val arr = JSONArray()
        for (pin in pins.take(100)) {
            arr.put(
                JSONObject().apply {
                    put("id", pin.id)
                    put("address_key", pin.addressKey)
                    put("label", pin.label ?: JSONObject.NULL)
                    put("notes", pin.notes ?: JSONObject.NULL)
                    put("lat", pin.lat)
                    put("lng", pin.lng)
                    put("platform", pin.platform ?: JSONObject.NULL)
                    put("updated_at", pin.updatedAt)
                },
            )
        }
        prefs(context).edit()
            .putString(KEY_PINS_JSON, arr.toString())
            .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
            .apply()
    }

    @Synchronized
    fun upsertPin(
        context: Context,
        addressKey: String? = null,
        lat: Double,
        lng: Double,
        label: String? = null,
        notes: String? = null,
        platform: String? = null,
    ): DoorstepPinRecord {
        val resolvedRaw = buildOneTapAddressKey(lat, lng, addressKey)
        val normKey = normalizeAddressKey(resolvedRaw)
        val existing = readSavedPins(context)
        val matched = existing.firstOrNull { it.addressKey == normKey }
        val safeLabel = PinContentFilter.sanitizeForDisplayOrNull(label)?.take(80)
        val safeNotes = PinContentFilter.sanitizeForDisplayOrNull(notes)?.take(500)
        val record = DoorstepPinRecord(
            id = matched?.id ?: "pin_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            addressKey = normKey,
            label = safeLabel,
            notes = safeNotes,
            lat = lat,
            lng = lng,
            platform = platform?.trim()?.take(64)?.ifEmpty { null } ?: matched?.platform,
            updatedAt = System.currentTimeMillis().toString(),
            isSample = false,
        )
        val next = listOf(record) + existing.filterNot { it.addressKey == normKey }
        savePins(context, next)
        return record
    }

    /**
     * Creator direct edit parity with `PATCH /api/pins/:id`.
     * Updates label, notes, and/or coordinates for an existing pin by id and refreshes `updatedAt`.
     */
    @Synchronized
    fun updatePin(
        context: Context,
        id: String,
        label: String? = null,
        notes: String? = null,
        lat: Double? = null,
        lng: Double? = null,
    ): DoorstepPinRecord? {
        val existing = readSavedPins(context)
        val idx = existing.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val current = existing[idx]
        val nextLat = if (lat != null && lng != null && isValidCoordinate(lat, lng)) lat else current.lat
        val nextLng = if (lat != null && lng != null && isValidCoordinate(lat, lng)) lng else current.lng
        val safeLabel = label?.let { PinContentFilter.sanitizeForDisplayOrNull(it)?.take(80) }
        val safeNotes = notes?.let { PinContentFilter.sanitizeForDisplayOrNull(it)?.take(500) }
        val updated = current.copy(
            label = safeLabel ?: current.label,
            notes = safeNotes ?: current.notes,
            lat = nextLat,
            lng = nextLng,
            updatedAt = System.currentTimeMillis().toString(),
        )
        val next = existing.toMutableList()
        next[idx] = updated
        savePins(context, next)
        return updated
    }

    fun buildOneTapAddressKey(
        lat: Double,
        lng: Double,
        customAddress: String? = null,
    ): String {
        val clean = customAddress?.trim().orEmpty()
        if (clean.isNotEmpty()) return clean
        return String.format(java.util.Locale.US, "Pinned Spot %.4f %.4f", lat, lng)
    }

    fun normalizeAddressKey(raw: String): String {
        return raw
            .trim()
            .lowercase()
            .replace("#", " apt ")
            .replace(Regex("[.,/\\\\]+"), " ")
            .replace(Regex("[^a-z0-9\\s-]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(160)
    }

    /**
     * Parses either a JSON array or Cloudflare Worker `{ "pins": [...] }` payload.
     */
    fun parsePinsJson(rawJson: String): List<DoorstepPinRecord> {
        return try {
            val trimmed = rawJson.trim()
            val array: JSONArray = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> JSONObject(trimmed).optJSONArray("pins") ?: JSONArray()
                else -> return emptyList()
            }
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val addressKey = obj.optString("address_key", "").trim()
                    val lat = obj.optDouble("lat", Double.NaN)
                    val lng = obj.optDouble("lng", Double.NaN)
                    if (addressKey.isEmpty() || !isValidCoordinate(lat, lng)) continue
                    val id = obj.optString("id", "").trim().ifEmpty { "pin_$i" }
                    add(
                        DoorstepPinRecord(
                            id = id,
                            addressKey = addressKey,
                            label = obj.optString("label", "").trim().ifEmpty { null }
                                ?.takeIf { it != "null" },
                            notes = obj.optString("notes", "").trim().ifEmpty { null }
                                ?.takeIf { it != "null" },
                            lat = lat,
                            lng = lng,
                            platform = obj.optString("platform", "").trim().ifEmpty { null }
                                ?.takeIf { it != "null" },
                            updatedAt = obj.optString("updated_at", ""),
                            isSample = false,
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun isValidCoordinate(lat: Double, lng: Double): Boolean {
        return lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0
    }

    /**
     * Optional background sync against Cloudflare Worker `GET /api/doorstep-pins`
     * when a valid session cookie is available. Never throws on network/auth failure.
     */
    fun syncFromCloudAsync(
        context: Context,
        sessionCookie: String? = null,
        onComplete: ((Int) -> Unit)? = null,
    ) {
        if (sessionCookie.isNullOrBlank()) {
            onComplete?.invoke(readSavedPins(context).size)
            return
        }
        Thread {
            var syncedCount = readSavedPins(context).size
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(API_PINS_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Cookie", sessionCookie)
                }
                if (conn.responseCode == 200) {
                    val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
                    val parsed = parsePinsJson(body)
                    savePins(context, parsed)
                    syncedCount = parsed.size
                }
            } catch (_: Exception) {
                // Offline-safe: keep existing cached pins
            } finally {
                conn?.disconnect()
            }
            onComplete?.invoke(syncedCount)
        }.start()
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
