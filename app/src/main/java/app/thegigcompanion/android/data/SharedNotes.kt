package app.thegigcompanion.android.data

import android.content.Context
import android.content.SharedPreferences
import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.ActiveTrip
import app.thegigcompanion.capture.TripStage
import app.thegigcompanion.capture.stackpilot.DriverSharing
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** Quick warnings a driver can share. [GATED] says a gate needs a code, never what the code is. */
enum class NoteTag(val wire: String, val label: String) {
    DOG("dog", "Dog warning"),
    STAIRS("stairs", "Stairs"),
    NO_ELEVATOR("no_elevator", "No elevator"),
    HARD_TO_FIND("hard_to_find", "Hard to find"),
    LONG_WALK("long_walk", "Long walk"),
    GATED("gated", "Gate code needed"),
    ;

    companion object {
        fun fromWire(raw: String): NoteTag? = entries.firstOrNull { it.wire == raw }
    }
}

/** Another driver's note for one address, and the exact spot they marked. */
data class SharedNote(val ref: String, val lat: Double, val lng: Double, val tags: List<NoteTag>, val text: String?)

/** Wording for shared delivery notes, in one place for later translation. */
object SharedNoteCopy {
    const val BADGE = "Driver note"
    const val SECTION = "SHARE WITH DRIVERS (OPTIONAL)"
    /** Until sharing is on, only the driver sees their tip. */
    const val SECTION_OFF = "DELIVERY TIP (OPTIONAL · ONLY YOU FOR NOW)"
    const val SECTION_HINT = "Other drivers delivering to this address see this and the spot you pinned. No names, codes, or details about people."
    const val PERSONAL = "Keep names, codes, and details about people in your private note."
    const val TOO_LONG = "Keep shared notes under 140 letters."
    const val FILL = "Use my private note, without codes or names"
    const val FILLED = "Check it before you save. Only this part is shared."
    const val NOTHING_TO_SHARE = "Nothing in your private note is safe to share."
    const val MOVED = "Codes and personal details were moved to your private note. Check it, then save again."
    const val GO_TO_SPOT = "Go to their pin"
    const val REPORT = "Report note"
    const val REPORTED = "Reported. You will not see that note again."
    const val SHARED_TOAST = "Pin saved. Your note is shared with drivers."
    const val NO_ADDRESS_TOAST = "Pin saved. Not shared, because this pin has no street address."

    fun line(note: SharedNote): String =
        listOfNotNull(note.tags.joinToString(", ") { it.label }.ifEmpty { null }, note.text).joinToString(". ")

    fun summary(notes: List<SharedNote>): String = "Other drivers: " + notes.joinToString(" · ") { line(it) }
}

/**
 * Notes drivers share about a delivery address. A phone only asks about the address it is delivering
 * to, so nobody can browse notes. The address goes as a one-way code. No account, customer, order, gate
 * code, or private note is ever sent.
 */
object SharedNotes {
    private const val API = "https://thegigcompanion.app/api/shared-notes"
    private const val PREFS = "gc_shared_notes_v1"
    private const val OUTBOX = "outbox:"
    private const val KEY_REPORTED = "reported_refs"
    private const val KEY_REPORTER = "reporter_id"
    private const val RETRY_MS = 60_000L
    private const val MAX_FIX_AGE_MS = 15 * 60_000L
    const val MAX_TEXT = 140
    /** Two towns can have the same street address, so a note only shows close to its spot. */
    const val SHOW_WITHIN_MILES = 2.0
    /** Far enough to help at a place the map gets wrong. */
    const val ALERT_WITHIN_MILES = 0.5

    private data class Cached(val notes: List<SharedNote>?, val atMs: Long)

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "shared-notes").apply { isDaemon = true } }
    private val cache = ConcurrentHashMap<String, Cached>()

    private val PLACE_NUMBER = Regex("""\b(?:bldg|building|lot|bay|tower|floor)\s*#?\s*\d+\b|\b\d+\s*(?:ft|feet|yards?|yds|steps|min|minutes)\b""", RegexOption.IGNORE_CASE)
    private val LONG_NUMBER = Regex("""\d(?:[\s.-]*\d){2,}""")
    private val ABOUT_PEOPLE = Regex(
        """\b(?:ask for|name is|named|mr|mrs|ms|miss|lives? alone|home alone|not home|out of town|on vacation|spare key|hidden key|key (?:is )?under|key box|woman|women|lady|girls?|old man|elderly|disabled|wheelchair|pregnant|kids?|child|children|baby)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun isEnabled(context: Context): Boolean = DriverSharing.isOn && ShiftStateStore.isNoteSharingEnabled(context)

    /** Why this text cannot be shared, or null if it can. The server checks the same things again. */
    fun problemWith(text: String): String? {
        val pins = PinContentFilter.validateSharedTip(text)
        return when {
            text.isBlank() -> null
            !pins.allowed -> pins.errorMessage
            text.trim().length > MAX_TEXT -> SharedNoteCopy.TOO_LONG
            LONG_NUMBER.containsMatchIn(PLACE_NUMBER.replace(text, "")) || ABOUT_PEOPLE.containsMatchIn(text) ->
                SharedNoteCopy.PERSONAL
            else -> null
        }
    }

    /** The part of a note that can be public, the warnings it mentions, and what was left out. */
    data class Cleaned(val text: String, val tags: List<NoteTag>, val removed: String)

    private val PHRASE_END = Regex("""[\n;·!?,]+|\.(?=\s|$)""")
    // A customer writes about themselves, and a name usually has a capital letter
    private val CUSTOMER_WORDS = Regex("""\b(?:i|i['’]?m|my|me|mine|we|our|us|husband|wife|mom|dad|son|daughter|thanks|thank you)\b|['’]s\b""", RegexOption.IGNORE_CASE)
    private val CAPITAL_LATER = Regex("""\s\p{Lu}""")
    private val TAG_WORDS = listOf(
        NoteTag.DOG to """(?<!\bno )(?<!hot )\b(?:dogs?|pit ?bulls?)\b""",
        NoteTag.STAIRS to """\b(?:stairs?|staircase|upstairs|stairwell)\b""",
        NoteTag.NO_ELEVATOR to """\bno elevator\b|\belevator (?:is )?(?:broken|out|down)\b""",
        NoteTag.HARD_TO_FIND to """\bhard to (?:find|see)\b|\b(?:gps|maps?) (?:is |are )?(?:wrong|off)\b""",
        NoteTag.LONG_WALK to """\blong walk\b""",
        NoteTag.GATED to """\bgate code\b|\bgated\b""",
    ).map { (tag, words) -> tag to Regex(words, RegexOption.IGNORE_CASE) }

    /**
     * Leaves out every phrase with a code or personal detail. [fromCustomer] is for saved notes, which are
     * often the customer's own words, so anything that could be a name or about them is left out too.
     * No filter catches everything, so the driver always sees the result before it is shared.
     */
    fun clean(note: String, fromCustomer: Boolean): Cleaned {
        val (keep, remove) = note.split(PHRASE_END).map { it.trim() }.filter { it.isNotEmpty() }.partition { phrase ->
            problemWith(phrase) == null &&
                (!fromCustomer || (phrase.contains(' ') && !CUSTOMER_WORDS.containsMatchIn(phrase) && !CAPITAL_LATER.containsMatchIn(phrase)))
        }
        val tags = TAG_WORDS.filter { it.second.containsMatchIn(note) }.map { it.first }.toSet() +
            setOfNotNull(NoteTag.GATED.takeIf { SavedGateCodes.codeIn(note) != null })
        val fitting = keep.fold("") { text, phrase ->
            val next = if (text.isEmpty()) phrase else "$text. $phrase"
            // Numbers from two phrases can look like a code once they are joined
            if (next.length <= MAX_TEXT && problemWith(next) == null) next else text
        }
        return Cleaned(fitting, NoteTag.entries.filter { it in tags }, remove.joinToString(", "))
    }

    /** A one-way code for an address, or null when there is no street address, such as a dropped pin. */
    fun addressCode(addressKey: String?): String? {
        val (street, unit) = DropOffAddress.split(addressKey ?: return null)
        if (!street.matches(Regex("""\d+[a-z]?\s+.*[a-z]{2}.*"""))) return null
        return sha256("$street|${unit.orEmpty()}").take(16)
    }

    /** This exact address, and its whole building. The same rule as the driver's own pins. */
    fun lookupCodes(addressKey: String?): List<String> {
        val key = addressKey ?: return emptyList()
        return listOfNotNull(addressCode(key), addressCode(DropOffAddress.building(key))).distinct()
    }

    /** What others see as a note's id. The id itself stays on this phone, because it can change or delete the note. */
    fun refOf(id: String): String = sha256(id).take(16)

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    fun saveBody(shareId: String, pin: DoorstepPinRecord): JSONObject? {
        val code = addressCode(pin.addressKey) ?: return null
        val text = pin.effectiveSharedTip()?.trim()?.takeIf { it.isNotEmpty() && problemWith(it) == null }
        if (pin.privateOnly || (text == null && pin.tags.isEmpty())) return null
        return JSONObject()
            .put("id", shareId)
            .put("address", code)
            .put("lat", Math.round(pin.lat * 1e5) / 1e5)
            .put("lng", Math.round(pin.lng * 1e5) / 1e5)
            .put("tags", JSONArray(pin.tags.map { it.wire }))
            .apply { text?.let { put("text", it) } }
    }

    fun parse(body: String): List<SharedNote> {
        val list = JSONObject(body).optJSONArray("notes") ?: return emptyList()
        return (0 until list.length()).mapNotNull { list.optJSONObject(it) }.map { o ->
            val tags = o.optJSONArray("tags") ?: JSONArray()
            SharedNote(
                ref = o.getString("ref"),
                lat = o.getDouble("lat"),
                lng = o.getDouble("lng"),
                tags = (0 until tags.length()).mapNotNull { NoteTag.fromWire(tags.optString(it)) },
                text = if (o.isNull("text")) null else PinContentFilter.sanitizeSharedTipForDisplayOrNull(o.getString("text")),
            )
        }.filter { it.tags.isNotEmpty() || it.text != null }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Shares what the driver just saved on this pin, or takes it back if they cleared it.
     * Returns what to tell them.
     */
    fun publish(context: Context, pin: DoorstepPinRecord): String? {
        if (!isEnabled(context)) return null
        val shareId = pin.shareId ?: UUID.randomUUID().toString().replace("-", "")
        val body = saveBody(shareId, pin)
        if (body == null) {
            if (pin.shareId != null) {
                queue(context, pin.shareId, null)
                DoorstepPinStore.setShareId(context, pin.id, null)
            }
            return SharedNoteCopy.NO_ADDRESS_TOAST.takeIf { !pin.privateOnly && (pin.tags.isNotEmpty() || pin.effectiveSharedTip() != null) }
        }
        DoorstepPinStore.setShareId(context, pin.id, shareId)
        queue(context, shareId, body)
        return SharedNoteCopy.SHARED_TOAST
    }

    /** The driver turned sharing off, so everything this phone shared is deleted. */
    fun removeAll(context: Context) {
        cache.clear()
        val shared = DoorstepPinStore.readSavedPins(context).filter { it.shareId != null }
        shared.forEach { pin ->
            queue(context, pin.shareId!!, null)
            DoorstepPinStore.setShareId(context, pin.id, null)
        }
    }

    /** Kept until the server has it, because hard-to-find places often have no signal. */
    private fun queue(context: Context, shareId: String, body: JSONObject?) {
        prefs(context).edit().putString(OUTBOX + shareId, body?.toString().orEmpty()).apply()
        flush(context)
    }

    private fun flush(context: Context) {
        val store = prefs(context)
        worker.execute {
            for ((key, value) in store.all) {
                if (!key.startsWith(OUTBOX) || value !is String) continue
                val status = if (value.isEmpty()) {
                    DriverSharing.post("$API/remove", JSONObject().put("id", key.removePrefix(OUTBOX)))
                } else {
                    DriverSharing.post(API, JSONObject(value))
                }.status
                val done = status == 200 || status == 400
                // The driver may have edited it again while it was being sent
                if (done && store.getString(key, null) == value) store.edit().remove(key).apply()
            }
        }
    }

    /** Other drivers' notes for this drop-off, near its spot. Empty until the lookup is back. */
    fun forTrip(context: Context, trip: ActiveTrip?, lat: Double?, lng: Double?, nowMs: Long): List<SharedNote> {
        if (trip == null || trip.stage != TripStage.DROPOFF || lat == null || lng == null || !isEnabled(context)) return emptyList()
        val codes = lookupCodes(trip.addressKey)
        if (codes.isEmpty()) return emptyList()
        val cacheKey = "${trip.tripId}/${codes.joinToString("/")}"
        val known = cache[cacheKey]
        if (known == null || (known.notes == null && nowMs - known.atMs > RETRY_MS)) lookup(context, cacheKey, codes, nowMs)
        return near(known?.notes.orEmpty(), lat, lng, SHOW_WITHIN_MILES)
    }

    fun near(notes: List<SharedNote>, lat: Double, lng: Double, miles: Double): List<SharedNote> =
        notes.map { it to GeoMath.haversineMiles(lat, lng, it.lat, it.lng) }
            .filter { it.second <= miles }.sortedBy { it.second }.map { it.first }

    private fun lookup(context: Context, cacheKey: String, codes: List<String>, nowMs: Long) {
        val fix = ShiftStateStore.read(context)
        val lat = fix.lastLat ?: return
        val lng = fix.lastLng ?: return
        if (nowMs - fix.lastFixAtMs > MAX_FIX_AGE_MS) return
        if (cache.size > 100) cache.clear()
        cache[cacheKey] = Cached(null, nowMs)
        flush(context)
        val body = JSONObject().put("addresses", JSONArray(codes)).put("geohash", GeoMath.encodeGeohash(lat, lng, 5))
        worker.execute {
            val found = DriverSharing.post("$API/lookup", body).body?.let { runCatching { parse(it) }.getOrNull() }
            val skip = DoorstepPinStore.readSavedPins(context).mapNotNull { it.shareId?.let(::refOf) }.toSet() + reported(context)
            cache[cacheKey] = Cached(found?.filterNot { it.ref in skip }, nowMs)
        }
    }

    private fun reported(context: Context): Set<String> = prefs(context).getStringSet(KEY_REPORTED, null).orEmpty()

    /** Hides these notes on this phone now, and for everyone once two drivers report them. */
    fun report(context: Context, notes: List<SharedNote>) {
        val store = prefs(context)
        val phone = store.getString(KEY_REPORTER, null) ?: UUID.randomUUID().toString()
        val refs = notes.map { it.ref }.toSet()
        store.edit().putString(KEY_REPORTER, phone).putStringSet(KEY_REPORTED, reported(context) + refs).apply()
        cache.forEach { (key, value) -> cache[key] = value.copy(notes = value.notes?.filterNot { it.ref in refs }) }
        worker.execute {
            refs.forEach { ref ->
                // Different for every note, so reports cannot be tied together
                DriverSharing.post("$API/report", JSONObject().put("ref", ref).put("reporter", sha256("$phone|$ref").take(32)))
            }
        }
    }
}
