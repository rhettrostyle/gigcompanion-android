package app.thegigcompanion.capture.stackpilot

import app.thegigcompanion.capture.ScreenReadContext
import app.thegigcompanion.capture.StoreTimes
import app.thegigcompanion.capture.parsers.ParserUtils
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** A stop as shown in the task list. Held in memory only, and never logged. */
data class ListedStop(
    val type: StopType,
    /** Pickups only. A customer's name is never kept. */
    val storeName: String?,
    val address: String?,
    val dueAtMs: Long?,
    /** Positions of the pickups that must come before this drop-off. */
    val needs: Set<Int> = emptySet(),
    /** Tells stops apart without keeping what they say. */
    val id: Int,
)

data class TaskList(
    val stops: List<ListedStop>,
    /** False when a stop could not be fully read, so no advice is given. */
    val complete: Boolean,
) {
    val ids: Set<Int> = stops.map { it.id }.toSet()
}

/**
 * Reads the stops from DoorDash's task list. No screenshot of this screen has been confirmed yet, so it
 * only accepts stops labeled as a pickup or drop-off, and anything unclear means no advice.
 * See SCREEN_WORDING_INDEX.md.
 */
object TaskListParser {
    private val TIME = """(\d{1,2}:\d{2}(?:\s*[ap]\.?m\b\.?)?)"""
    private val TIMED_REGEX =
        Regex("""^(pick[ -]?up|drop[ -]?off|deliver(?:y)?)\s+(?:by|at)\s+$TIME.*$""", RegexOption.IGNORE_CASE)
    private val BY_TIME_REGEX = Regex("""^by\s+$TIME$""", RegexOption.IGNORE_CASE)
    private val HEADER_REGEX = Regex(
        """^(?:(?:restaurant|store|customer)\s+)?(pick[ -]?up|drop[ -]?off|delivery|deliver)(?:\s*:\s*|\s+(?:from|to|for)\b:?\s*|$)(.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val COUNT_REGEX = Regex("""^\d+\s+\w+$|^[\d\W]+$""")
    private val BUTTONS = setOf(
        "directions", "navigate", "call", "call store", "call customer", "text", "chat", "message", "help",
        "instructions", "order details", "jump to this task", "jump to task", "continue", "continue to task", "details",
    )
    private val OFFER_BUTTONS = setOf("accept", "decline", "add to route", "add to your route")
    private const val HALF_DAY_MS = 12 * 3_600_000L

    private class Draft(val type: StopType) {
        var hasLabel = false
        var name: String? = null
        var nameNext = true
        var address: String? = null
        var dueAtMs: Long? = null
        val lines = mutableListOf<String>()
    }

    fun parse(
        context: ScreenReadContext,
        acceptedStores: List<String?> = emptyList(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): TaskList? {
        // Unlike other screens, repeated lines matter here: two stops can share a label or a time
        val lines = context.visibleTexts.flatMap { it.split('\n', '|', '·', '•') }.map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.any { it.lowercase(Locale.US) in OFFER_BUTTONS }) return null

        val drafts = mutableListOf<Draft>()
        for (line in lines) read(line, drafts, context.capturedAtMs, zone)
        val kept = drafts.filter { if (it.type == StopType.PICKUP) it.name != null else it.address != null }
        // One stop's own screen is not the list
        if (kept.size < 2 || kept.none { it.dueAtMs != null }) return null

        val stops = kept.mapIndexed { i, draft ->
            val store = draft.name?.takeIf { draft.type == StopType.PICKUP }
            ListedStop(
                type = draft.type,
                storeName = store,
                address = draft.address,
                dueAtMs = draft.dueAtMs,
                needs = if (draft.type == StopType.DROPOFF) pickupsBefore(i, kept, acceptedStores) else emptySet(),
                id = listOf(draft.type, draft.name?.lowercase(Locale.US), draft.address?.lowercase(Locale.US)).hashCode(),
            )
        }
        val dropOffs = stops.filter { it.type == StopType.DROPOFF }
        return TaskList(
            stops = stops,
            complete = kept.size == drafts.size &&
                dropOffs.all { it.dueAtMs != null } &&
                // Every order still has a drop-off ahead. Fewer means some are off screen
                dropOffs.size >= maxOf(stops.size - dropOffs.size, acceptedStores.size),
        )
    }

    private fun read(line: String, drafts: MutableList<Draft>, nowMs: Long, zone: ZoneId) {
        val timed = TIMED_REGEX.find(line)
        if (timed != null) {
            val type = typeOf(timed.groupValues[1])
            val stop = drafts.lastOrNull()?.takeIf { it.type == type && it.dueAtMs == null } ?: Draft(type).also(drafts::add)
            stop.dueAtMs = timeNear(timed.groupValues[2], nowMs, zone)
            return
        }
        val header = HEADER_REGEX.find(line)
        if (header != null) {
            val type = typeOf(header.groupValues[1])
            val stop = drafts.lastOrNull()
                ?.takeIf { it.type == type && !it.hasLabel && it.name == null && it.address == null }
                ?: Draft(type).also(drafts::add)
            stop.hasLabel = true
            header.groupValues[2].trim().takeIf { it.isNotEmpty() }?.let { read(it, drafts, nowMs, zone) }
            return
        }
        val stop = drafts.lastOrNull() ?: return
        val byTime = BY_TIME_REGEX.find(line)
        when {
            byTime != null -> if (stop.dueAtMs == null) stop.dueAtMs = timeNear(byTime.groupValues[1], nowMs, zone)
            ParserUtils.isStreetAddress(line) -> {
                if (stop.address == null) stop.address = line.take(80)
                stop.nameNext = false
            }
            line.lowercase(Locale.US) in BUTTONS || COUNT_REGEX.matches(line) -> Unit
            stop.nameNext && stop.name == null -> {
                stop.name = if (stop.type == StopType.PICKUP) ParserUtils.sanitizeMerchantName(line) else line
                stop.nameNext = false
            }
            else -> stop.lines.add(line)
        }
    }

    /**
     * The order's own pickup when the screen names it. Otherwise every pickup listed earlier, which can
     * only rule routes out, never allow a wrong one.
     */
    private fun pickupsBefore(index: Int, drafts: List<Draft>, acceptedStores: List<String?>): Set<Int> {
        val pickups = drafts.indices.filter { drafts[it].type == StopType.PICKUP }
        val dropOff = drafts[index]
        val customer = dropOff.name
        val named = pickups.filter { i ->
            mentions(dropOff.lines, drafts[i].name) || mentions(drafts[i].lines, customer)
        }
        if (named.size == 1) return named.toSet()
        val alreadyPickedUp = named.isEmpty() && acceptedStores.any { mentions(dropOff.lines, it) }
        return if (alreadyPickedUp) emptySet() else pickups.filter { it < index }.toSet()
    }

    private fun mentions(lines: List<String>, name: String?): Boolean {
        val key = StoreTimes.normalize(name)
        return key.length >= 3 && lines.any { " ${StoreTimes.normalize(it)} ".contains(" $key ") }
    }

    private fun typeOf(word: String): StopType =
        if (word.startsWith("p", ignoreCase = true)) StopType.PICKUP else StopType.DROPOFF

    /** The screen shows no date, and sometimes no AM or PM, so use the closest match to now. */
    internal fun timeNear(text: String, nowMs: Long, zone: ZoneId): Long? {
        val digits = Regex("""(\d{1,2}):(\d{2})""").find(text) ?: return null
        val hour = digits.groupValues[1].toInt()
        val minute = digits.groupValues[2].toInt()
        if (hour > 23 || minute > 59) return null
        val lower = text.lowercase(Locale.US)
        val hours = when {
            lower.contains('p') -> listOf(hour % 12 + 12)
            lower.contains('a') -> listOf(hour % 12)
            hour in 1..12 -> listOf(hour % 12, hour % 12 + 12)
            else -> listOf(hour)
        }
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return (-1L..1L).flatMap { day -> hours.map { ZonedDateTime.of(today.plusDays(day), LocalTime.of(it, minute), zone) } }
            .map { it.toInstant().toEpochMilli() }
            .minByOrNull { kotlin.math.abs(it - nowMs) }
            ?.takeIf { kotlin.math.abs(it - nowMs) <= HALF_DAY_MS }
    }
}
