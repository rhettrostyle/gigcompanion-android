package app.thegigcompanion.android.auto

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure spoken-alert templates and sanitization for car-speaker Text-to-Speech.
 * Designed for plain-spoken, concise audio readouts with zero technical jargon.
 */
object CarTtsFormatter {
    const val MAX_SPOKEN_CHARS = 180

    fun shouldSpeak(ttsEnabled: Boolean, ignoreUserToggle: Boolean = false): Boolean {
        return ignoreUserToggle || ttsEnabled
    }

    private fun spokenGrade(gradeLetter: String, netPerHourUsd: Double): String =
        when (gradeLetter.trim().uppercase(Locale.US)) {
            "S" -> "S-Tier offer"
            "A" -> "A-Tier offer"
            "B" -> "B-Tier offer"
            "C" -> "Caution offer"
            "D", "F" -> "Low value offer"
            else -> {
                when (AutoCompanionHelper.resolveTierColorKey(null, netPerHourUsd)) {
                    TierColorKey.RAINBOW -> "High paying offer"
                    TierColorKey.GREEN -> "Good offer"
                    TierColorKey.YELLOW -> "Caution offer"
                    TierColorKey.RED -> "Low value offer"
                }
            }
        }

    private fun spokenMiles(miles: Double): String {
        val milesClean = miles.coerceAtLeast(0.0)
        return if (abs(milesClean - 1.0) < 0.05) {
            "1 mile"
        } else {
            String.format(Locale.US, "%.1f miles", milesClean)
        }
    }

    /** Spoken once when auto-capture reads a new offer. Leaves out anything it could not read. */
    fun formatCapturedOffer(
        platformName: String,
        payoutUsd: Double,
        miles: Double?,
        netPerHourUsd: Double,
        gradeLetter: String,
    ): String {
        val pay = String.format(Locale.US, "$%.2f", payoutUsd)
        val distance = miles?.let { " for ${spokenMiles(it)}" }.orEmpty()
        val hourly = netPerHourUsd.roundToInt()
        val rate = if (hourly > 0) ", $$hourly per hour net" else ""
        return cleanSpokenText(
            "$platformName, $pay$distance. ${spokenGrade(gradeLetter, netPerHourUsd)}$rate.",
            MAX_SPOKEN_CHARS,
        )
    }

    fun formatOfferVerdict(offer: ActiveOfferSnapshot): String {
        val prefix = spokenGrade(offer.gradeLetter, offer.netPerHourUsd)
        val netHrRounded = offer.netPerHourUsd.roundToInt()
        val milesText = spokenMiles(offer.miles)

        val sentence = String.format(
            Locale.US,
            "%s, $%d per hour net, %s.",
            prefix,
            netHrRounded,
            milesText,
        )
        return cleanSpokenText(sentence, MAX_SPOKEN_CHARS)
    }

    fun formatDoorstepArrivalNote(pin: DoorstepPinRecord): String {
        val rawShared = (pin.sharedTip ?: pin.notes)
            ?.replace(Regex("\\[Sample\\]", RegexOption.IGNORE_CASE), "")
            ?.trim()
            .orEmpty()
        val rawPrivate = pin.privateNote
            ?.replace(Regex("\\[Sample\\]", RegexOption.IGNORE_CASE), "")
            ?.trim()
            .orEmpty()

        val sharedProfane = rawShared.isNotEmpty() && PinContentFilter.containsProfanityOrAbuse(rawShared)
        val privateProfane = rawPrivate.isNotEmpty() && PinContentFilter.containsProfanityOrAbuse(rawPrivate)
        // Display/TTS fallback: never speak a pin whose note contains filtered language
        if (sharedProfane || privateProfane) {
            return ""
        }

        val safePrivate = PinContentFilter.sanitizeForDisplayOrNull(rawPrivate)
        val safeShared = if (pin.sharedTipHidden) null else PinContentFilter.sanitizeForDisplayOrNull(rawShared)
        val combined = listOfNotNull(safePrivate, safeShared).joinToString(" · ").ifBlank { null }

        val safeLabel = PinContentFilter.sanitizeForDisplayOrNull(pin.label)
        val safeAddress = PinContentFilter.sanitizeForDisplayOrNull(pin.addressKey)
        val destination = safeLabel ?: safeAddress ?: return ""
        return formatPinApproachSpokenText(destination, combined)
    }

    fun formatPinApproachSpokenText(
        safeTitle: String,
        safeNote: String?,
    ): String {
        val cleanTitle = PinContentFilter.sanitizeForDisplayOrNull(safeTitle) ?: return ""
        val cleanNote = safeNote?.let { PinContentFilter.sanitizeForDisplayOrNull(it) }
        if (!safeNote.isNullOrBlank() && cleanNote == null) return ""

        val cleanedDest = expandSpeechAbbreviations(cleanTitle)
        val expandedNotes = cleanNote?.let { expandSpeechAbbreviations(it) }
        val raw = if (expandedNotes != null) {
            "Arriving at $cleanedDest. $expandedNotes."
        } else {
            "Arriving at $cleanedDest. Exact doorstep pin saved."
        }
        return cleanSpokenText(raw, MAX_SPOKEN_CHARS)
    }

    fun expandSpeechAbbreviations(raw: String): String {
        return raw
            .replace(Regex("\\bBldg\\.?\\b", RegexOption.IGNORE_CASE), "Building")
            .replace(Regex("\\bApt\\.?\\b", RegexOption.IGNORE_CASE), "Apartment")
            .replace(Regex("\\bSte\\.?\\b", RegexOption.IGNORE_CASE), "Suite")
            .replace(Regex("\\bDr\\.?\\b", RegexOption.IGNORE_CASE), "Drive")
            .replace(Regex("\\bAve\\.?\\b", RegexOption.IGNORE_CASE), "Avenue")
            .replace(Regex("\\bSt\\.?\\b", RegexOption.IGNORE_CASE), "Street")
            .replace(Regex("\\bGate\\s*#\\s*(\\d+)", RegexOption.IGNORE_CASE), "Gate code $1")
            .replace(Regex("#(\\d+)"), "number $1")
    }

    fun cleanSpokenText(raw: String, maxChars: Int = MAX_SPOKEN_CHARS): String {
        val normalized = raw
            .replace(Regex("[\\r\\n\\t]+"), ". ")
            .replace("·", ". ")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\.{2,}"), ".")
            .replace(Regex("\\.\\s*\\."), ".")
            .replace(Regex("\\s+\\."), ".")
            .trim()

        if (normalized.length <= maxChars) return normalized
        val cutAt = normalized.lastIndexOf(' ', (maxChars - 1).coerceAtLeast(1))
        val clipped = if (cutAt > maxChars / 2) {
            normalized.substring(0, cutAt)
        } else {
            normalized.take((maxChars - 1).coerceAtLeast(1))
        }.trimEnd('.', ',', ' ', ';', ':')
        return "$clipped."
    }
}
