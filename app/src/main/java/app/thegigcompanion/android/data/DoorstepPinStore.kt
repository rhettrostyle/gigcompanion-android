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
    val sharedTip: String? = null,
    val privateNote: String? = null,
    val sharedTipHidden: Boolean = false,
    val privateOnly: Boolean = false,
    /** Quick warnings for other drivers. */
    val tags: List<NoteTag> = emptyList(),
    /** Set once this pin's note is shared. A secret: it can change or delete the shared note. */
    val shareId: String? = null,
) {
    fun displayTitle(): String {
        val cleanLabel = label?.trim().orEmpty()
        return if (cleanLabel.isNotEmpty()) {
            "$cleanLabel · $addressKey"
        } else {
            addressKey
        }
    }

    fun effectiveSharedTip(): String? {
        if (privateOnly || sharedTipHidden) return null
        val raw = sharedTip ?: notes
        return PinContentFilter.sanitizeSharedTipForDisplayOrNull(raw)
    }

    fun effectivePrivateNote(): String? {
        return PinContentFilter.sanitizeForDisplayOrNull(privateNote)
    }

    /**
     * Strips `privateNote` before ever sharing or broadcasting a pin to other drivers.
     */
    fun forOtherDriver(): DoorstepPinRecord {
        if (privateOnly) {
            return copy(
                label = null,
                notes = null,
                sharedTip = null,
                privateNote = null,
                sharedTipHidden = true,
                privateOnly = true,
                tags = emptyList(),
                shareId = null,
            )
        }
        val safeShared = effectiveSharedTip()
        return copy(
            label = PinContentFilter.sanitizeSharedTipForDisplayOrNull(label),
            notes = safeShared,
            sharedTip = safeShared,
            privateNote = null,
            shareId = null,
        )
    }
}

/**
 * Persistent local store for synced/saved Doorstep Pins shared between the native companion
 * launcher and the Android Auto information panel.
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
        val parsed = parsePinsJson(raw)
        var anyMigrated = false
        val migrated = parsed.map { pin ->
            val rawShared = pin.sharedTip ?: pin.notes
            val scrub = PinContentFilter.scrubSharedTipForMigration(rawShared)
            if (scrub.hadSensitiveInfo) {
                anyMigrated = true
                val existingPriv = pin.privateNote?.trim().orEmpty()
                val extracted = scrub.extractedPrivateNote.orEmpty()
                val mergedPriv = when {
                    extracted.isEmpty() -> existingPriv.ifEmpty { null }
                    existingPriv.isEmpty() -> extracted
                    existingPriv.contains(extracted, ignoreCase = true) -> existingPriv
                    else -> "$existingPriv · $extracted".take(500)
                }
                pin.copy(
                    notes = scrub.cleanedSharedTip,
                    sharedTip = scrub.cleanedSharedTip,
                    privateNote = mergedPriv,
                )
            } else {
                pin
            }
        }
        if (anyMigrated) {
            savePins(context, migrated)
        }
        return migrated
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
                notes = "Park by north stairs [Sample]",
                lat = anchorLat - 0.009,
                lng = anchorLng + 0.007,
                platform = "DoorDash",
                updatedAt = "",
                isSample = true,
                sharedTip = "Park by north stairs [Sample]",
                privateNote = "Gate #4421",
            ),
            DoorstepPinRecord(
                id = "sample_pin_2",
                addressKey = "810 oakridge dr unit 12b",
                label = "Side Porch Drop",
                notes = "Leave by side awning [Sample]",
                lat = anchorLat + 0.006,
                lng = anchorLng - 0.008,
                platform = "Uber Eats",
                updatedAt = "",
                isSample = true,
                sharedTip = "Leave by side awning [Sample]",
                privateNote = null,
            ),
        )
    }

    @Synchronized
    fun savePins(context: Context, pins: List<DoorstepPinRecord>) {
        val arr = JSONArray()
        for (pin in pins.take(100)) {
            val sharedVal = if (pin.privateOnly) null else (pin.sharedTip ?: pin.notes)
            arr.put(
                JSONObject().apply {
                    put("id", pin.id)
                    put("address_key", pin.addressKey)
                    put("label", pin.label ?: JSONObject.NULL)
                    put("notes", sharedVal ?: JSONObject.NULL)
                    put("shared_tip", sharedVal ?: JSONObject.NULL)
                    put("private_note", pin.privateNote ?: JSONObject.NULL)
                    put("shared_tip_hidden", pin.sharedTipHidden)
                    put("private_only", pin.privateOnly)
                    put("tags", JSONArray(pin.tags.map { it.wire }))
                    pin.shareId?.let { put("share_id", it) }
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
        sharedTip: String? = null,
        privateNote: String? = null,
        privateOnly: Boolean = false,
    ): DoorstepPinRecord {
        val resolvedRaw = buildOneTapAddressKey(lat, lng, addressKey)
        val normKey = normalizeAddressKey(resolvedRaw)
        val existing = readSavedPins(context)
        val matched = existing.firstOrNull { it.addressKey == normKey }
        // Pinning the same spot again must not wipe what the driver already wrote there
        val kept = matched?.takeIf { label == null && notes == null && sharedTip == null }
        val safeLabel = PinContentFilter.sanitizeSharedTipForDisplayOrNull(label)?.take(80)
        val rawShared = if (privateOnly) null else (sharedTip ?: notes)
        val safeShared = PinContentFilter.sanitizeSharedTipForDisplayOrNull(rawShared)?.take(500)
        val safePrivate = PinContentFilter.sanitizeForDisplayOrNull(privateNote)?.take(500)
        val record = DoorstepPinRecord(
            id = matched?.id ?: "pin_${UUID.randomUUID().toString().replace("-", "").take(16)}",
            addressKey = normKey,
            label = safeLabel ?: kept?.label,
            notes = safeShared ?: kept?.notes,
            lat = lat,
            lng = lng,
            platform = platform?.trim()?.take(64)?.ifEmpty { null } ?: matched?.platform,
            updatedAt = System.currentTimeMillis().toString(),
            isSample = false,
            sharedTip = safeShared ?: kept?.sharedTip,
            privateNote = kept?.privateNote ?: safePrivate,
            sharedTipHidden = kept?.sharedTipHidden ?: false,
            privateOnly = kept?.privateOnly ?: privateOnly,
            tags = kept?.tags.orEmpty(),
            shareId = matched?.shareId,
        )
        val next = listOf(record) + existing.filterNot { it.addressKey == normKey }
        savePins(context, next)
        return record
    }

    /**
     * Creator direct edit parity with `PATCH /api/pins/:id`.
     * Updates label, sharedTip, privateNote, and/or coordinates for an existing pin by id.
     */
    @Synchronized
    fun updatePin(
        context: Context,
        id: String,
        label: String? = null,
        notes: String? = null,
        lat: Double? = null,
        lng: Double? = null,
        sharedTip: String? = null,
        privateNote: String? = null,
        tags: List<NoteTag>? = null,
    ): DoorstepPinRecord? {
        val existing = readSavedPins(context)
        val idx = existing.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val current = existing[idx]
        val nextLat = if (lat != null && lng != null && isValidCoordinate(lat, lng)) lat else current.lat
        val nextLng = if (lat != null && lng != null && isValidCoordinate(lat, lng)) lng else current.lng
        val safeLabel = label?.let { PinContentFilter.sanitizeSharedTipForDisplayOrNull(it)?.take(80) }
        val rawShared = sharedTip ?: notes
        val safeShared = rawShared?.let { PinContentFilter.sanitizeSharedTipForDisplayOrNull(it)?.take(500) }
        val safePrivate = privateNote?.let { PinContentFilter.sanitizeForDisplayOrNull(it)?.take(500) }
        // An empty tip clears the old one. Leaving it out keeps it.
        val nextShared = safeShared ?: (current.sharedTip ?: current.notes).takeUnless { rawShared?.isBlank() == true }
        val nextTags = tags ?: current.tags
        val nextPrivateOnly = if (safeShared != null || nextTags.isNotEmpty()) false else current.privateOnly
        val updated = current.copy(
            label = safeLabel ?: current.label,
            notes = if (nextPrivateOnly) null else nextShared,
            sharedTip = if (nextPrivateOnly) null else nextShared,
            privateNote = safePrivate ?: current.privateNote,
            lat = nextLat,
            lng = nextLng,
            updatedAt = System.currentTimeMillis().toString(),
            privateOnly = nextPrivateOnly,
            tags = nextTags,
        )
        val next = existing.toMutableList()
        next[idx] = updated
        savePins(context, next)
        return updated
    }

    @Synchronized
    fun setShareId(context: Context, id: String, shareId: String?) =
        savePins(context, readSavedPins(context).map { if (it.id == id) it.copy(shareId = shareId) else it })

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
                    val privateOnly = obj.optBoolean("private_only", false) ||
                        obj.optInt("private_only", 0) == 1
                    val legacyNotes = obj.optString("notes", "").trim().ifEmpty { null }
                        ?.takeIf { it != "null" }
                    val sharedTipRaw = if (privateOnly) {
                        null
                    } else {
                        obj.optString("shared_tip", "").trim().ifEmpty { null }
                            ?.takeIf { it != "null" }
                            ?: legacyNotes
                    }
                    val privateNoteRaw = obj.optString("private_note", "").trim().ifEmpty { null }
                        ?.takeIf { it != "null" }
                    val sharedTipHidden = obj.optBoolean("shared_tip_hidden", false) ||
                        obj.optInt("shared_tip_hidden", 0) == 1
                    val tags = obj.optJSONArray("tags") ?: JSONArray()
                    add(
                        DoorstepPinRecord(
                            id = id,
                            addressKey = addressKey,
                            label = obj.optString("label", "").trim().ifEmpty { null }
                                ?.takeIf { it != "null" },
                            notes = sharedTipRaw,
                            lat = lat,
                            lng = lng,
                            platform = obj.optString("platform", "").trim().ifEmpty { null }
                                ?.takeIf { it != "null" },
                            updatedAt = obj.optString("updated_at", ""),
                            isSample = false,
                            sharedTip = sharedTipRaw,
                            privateNote = privateNoteRaw,
                            sharedTipHidden = sharedTipHidden,
                            privateOnly = privateOnly,
                            tags = (0 until tags.length()).mapNotNull { NoteTag.fromWire(tags.optString(it)) },
                            shareId = obj.optString("share_id", "").ifEmpty { null },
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
