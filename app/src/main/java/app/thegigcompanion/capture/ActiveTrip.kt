package app.thegigcompanion.capture

import app.thegigcompanion.capture.parsers.ParserUtils
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

enum class TripStage { PICKUP, DROPOFF }

/** The stop the driver is heading to, as last shown by the gig app. */
data class ActiveTrip(
    val platform: GigPlatform,
    val stage: TripStage,
    val storeName: String? = null,
    val address: String? = null,
    val customerName: String? = null,
    val notes: String? = null,
    val gateCode: String? = null,
    /** As shown by the gig app, such as "Deliver by 1:50 PM". */
    val dueBy: String? = null,
    /** Pay for every order in progress, and how many there are. */
    val payUsd: Double? = null,
    val orderCount: Int = 1,
    /** The driver's own saved pin at this drop-off. */
    val savedPinId: String? = null,
    /** Tell one customer from the next without keeping their name or address. */
    val addressHash: Int? = null,
    val nameHash: Int? = null,
    val updatedAtMs: Long = 0L,
    /** Stays the same from pickup to drop-off, and changes with each new trip. */
    val tripId: Long = 0L,
)

/**
 * Reads the current stop from an active-trip screen. Only DoorDash's `Delivery for` wording has been
 * seen on a real screen; anything it does not recognize is left out instead of guessed.
 */
object TripScreenParser {
    private val DUE_BY_REGEX =
        Regex("""\b(deliver|drop[ -]?off|pick[ -]?up)\s+by\s+(\d{1,2}:\d{2}(?:\s*[ap]\.?m\b)?)""", RegexOption.IGNORE_CASE)
    private const val LEAVE_AT_DOOR = "Leave it at the door"
    private const val OTHER_TASK_CUE = "jump to this task"
    private val PICKUP_CUES = listOf(
        "pickup from", "pick up from", "pick up by", "pickup by", "arrived at store",
        "confirm pickup", "picking up", "start shopping",
    )
    private val DROPOFF_CUES = listOf(
        "delivery for", "deliver to ", "delivering to ", "leave it at the door", "leave at my door",
        "leave at door", "hand it to me", "no-contact delivery", "complete delivery",
        "handed order directly", "drop-off instructions", "delivery instructions",
    )
    private val NAME_CUE_REGEX = Regex("""^(?:delivery for|deliver to|delivering to|order for)\b:?\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val PERSON_NAME_REGEX = Regex("""^\p{Lu}[\p{L}'’-]*(?:\s+\p{Lu}[\p{L}'’-]*\.?){0,2}$""")
    private val NOT_A_NAME = setOf(
        "directions", "navigate", "call", "text", "chat", "message", "help", "instructions", "continue",
        "order details", "leave it at the door", "complete delivery", "complete delivery steps", "customer",
    )

    /**
     * @param includeCustomerDetails the driver's own opt-in. When false, the customer's name and
     * drop-off address are never kept.
     */
    fun parse(
        context: ScreenReadContext,
        platform: GigPlatform,
        acceptedStoreNames: List<String?>,
        includeCustomerDetails: Boolean,
        findSavedPinId: (address: String) -> String? = { null },
    ): ActiveTrip? {
        val lines = ParserUtils.collectLines(context)
        val joined = lines.joinToString(" ").lowercase(Locale.US)
        if (joined.contains(OTHER_TASK_CUE)) return null
        val stage = when {
            PICKUP_CUES.any { joined.contains(it) } -> TripStage.PICKUP
            DROPOFF_CUES.any { joined.contains(it) } -> TripStage.DROPOFF
            else -> return null
        }
        val address = lines.firstOrNull { ParserUtils.isStreetAddress(it) }?.take(80)
        val customerName = findCustomerName(lines)
        return ActiveTrip(
            platform = platform,
            stage = stage,
            storeName = findStoreName(acceptedStoreNames, joined),
            address = address?.takeIf { stage == TripStage.PICKUP || includeCustomerDetails },
            customerName = customerName?.takeIf { includeCustomerDetails },
            dueBy = findDueBy(lines, stage),
            savedPinId = address?.takeIf { stage == TripStage.DROPOFF }?.let(findSavedPinId),
            addressHash = address?.lowercase(Locale.US)?.hashCode(),
            nameHash = customerName?.lowercase(Locale.US)?.hashCode(),
            notes = ParserUtils.extractDeliveryNotes(lines.filterNot { ParserUtils.isStreetAddress(it) })
                ?: LEAVE_AT_DOOR.takeIf { joined.contains(it.lowercase(Locale.US)) },
            gateCode = ParserUtils.extractGateCode(lines),
            updatedAtMs = context.capturedAtMs,
        )
    }

    /** With several orders in progress, only a store named on this screen is certain. */
    private fun findStoreName(accepted: List<String?>, joined: String): String? {
        val names = accepted.mapNotNull { ParserUtils.sanitizeMerchantName(it) }.distinct()
        return names.singleOrNull() ?: names.firstOrNull { joined.contains(it.lowercase(Locale.US)) }
    }

    private fun findDueBy(lines: List<String>, stage: TripStage): String? {
        val due = lines.mapNotNull { DUE_BY_REGEX.find(it) }.map { match ->
            val dueStage =
                if (match.groupValues[1].startsWith("pick", ignoreCase = true)) TripStage.PICKUP else TripStage.DROPOFF
            dueStage to match.groupValues[2].uppercase(Locale.US)
        }
        val (dueStage, time) = due.firstOrNull { it.first == stage } ?: due.firstOrNull() ?: return null
        return if (dueStage == TripStage.PICKUP) "Pick up by $time" else "Deliver by $time"
    }

    private fun findCustomerName(lines: List<String>): String? {
        lines.forEachIndexed { index, line ->
            val match = NAME_CUE_REGEX.find(line.trim()) ?: return@forEachIndexed
            val sameLine = match.groupValues[1].trim()
            val candidate = sameLine.ifEmpty { lines.getOrNull(index + 1)?.trim().orEmpty() }
            if (candidate.length in 2..40 &&
                candidate.lowercase(Locale.US) !in NOT_A_NAME &&
                PERSON_NAME_REGEX.matches(candidate)
            ) {
                return candidate
            }
        }
        return null
    }
}

/**
 * Holds the current trip in memory only. It is never written to storage, logged, or sent anywhere,
 * and is cleared when the order or shift ends.
 */
object ActiveTripStore {
    const val STALE_AFTER_MS = 90 * 60_000L

    fun interface Listener {
        fun onTripChanged(trip: ActiveTrip?)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()
    private var nextTripId = 1L

    @Volatile
    private var trip: ActiveTrip? = null

    fun current(nowMs: Long = System.currentTimeMillis()): ActiveTrip? =
        trip?.takeIf { nowMs - it.updatedAtMs < STALE_AFTER_MS }

    @Synchronized
    fun update(seen: ActiveTrip) {
        val previous = current(seen.updatedAtMs)
        val next = merge(previous, seen).copy(tripId = previous?.tripId ?: nextTripId++)
        trip = next
        if (previous?.copy(updatedAtMs = 0L) != next.copy(updatedAtMs = 0L)) notifyListeners(next)
    }

    /** Clears the trip. With [platform], only if the trip belongs to that app. */
    @Synchronized
    fun clear(platform: GigPlatform? = null) {
        val existing = trip ?: return
        if (platform != null && existing.platform != platform) return
        trip = null
        notifyListeners(null)
    }

    /** Fills gaps from earlier screens of the same stop. A different stop never inherits details. */
    internal fun merge(previous: ActiveTrip?, seen: ActiveTrip): ActiveTrip {
        if (previous == null || previous.platform != seen.platform) return seen
        val sameStop = previous.stage == seen.stage &&
            !differs(previous.address, seen.address) &&
            !differs(previous.customerName, seen.customerName) &&
            !differs(previous.storeName, seen.storeName) &&
            !differs(previous.addressHash, seen.addressHash) &&
            !differs(previous.nameHash, seen.nameHash)
        if (!sameStop) return seen
        return seen.copy(
            storeName = seen.storeName ?: previous.storeName,
            address = seen.address ?: previous.address,
            customerName = seen.customerName ?: previous.customerName,
            notes = seen.notes ?: previous.notes,
            gateCode = seen.gateCode ?: previous.gateCode,
            dueBy = seen.dueBy ?: previous.dueBy,
            payUsd = seen.payUsd ?: previous.payUsd,
            savedPinId = seen.savedPinId ?: previous.savedPinId,
            addressHash = seen.addressHash ?: previous.addressHash,
            nameHash = seen.nameHash ?: previous.nameHash,
        )
    }

    private fun differs(a: String?, b: String?): Boolean =
        a != null && b != null && !a.equals(b, ignoreCase = true)

    private fun differs(a: Int?, b: Int?): Boolean = a != null && b != null && a != b

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    private fun notifyListeners(value: ActiveTrip?) = listeners.forEach { it.onTripChanged(value) }
}
