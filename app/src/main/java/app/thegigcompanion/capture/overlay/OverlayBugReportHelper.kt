package app.thegigcompanion.capture.overlay

import app.thegigcompanion.android.feedback.FeedbackClient
import app.thegigcompanion.capture.GigPlatform
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class CapturedNodeEntry(
    val depth: Int,
    val className: String?,
    val viewId: String?,
    val text: String?,
    val contentDescription: String?,
)

data class OverlayBugReportMetadata(
    val appVersion: String,
    val buildNumber: Int,
    val foregroundPackage: String,
    val foregroundPlatformName: String?,
    val androidVersion: String,
    val apiLevel: Int,
    val deviceModel: String,
    val screenWidthPx: Int,
    val screenHeightPx: Int,
    val timestampIsoUtc: String,
    val lastParserState: String,
    val screenshotCaptured: Boolean,
)

/**
 * Pure helper for sanitizing `AccessibilityNodeInfo` tree dumps (stripping customer PII) and
 * formatting overlay bug reports to fit cleanly within [FeedbackClient.MAX_DESCRIPTION_CHARS].
 */
object OverlayBugReportHelper {

    private val EMAIL_REGEX = Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")
    private val PHONE_REGEX = Regex("""(?<!\d)(?:\+?1[\s.\-]?)?(?:\(\d{3}\)|\d{3})[\s.\-]?\d{3}[\s.\-]?\d{4}(?!\d)""")
    private val STREET_ADDRESS_REGEX = Regex(
        """\b\d{1,6}\s+(?:[NSEW]\.?\s+)?[A-Za-z0-9.'\-]+(?:\s+[A-Za-z0-9.'\-]+){0,3}\s+(?:St|Street|Ave|Avenue|Rd|Road|Dr|Drive|Ln|Lane|Blvd|Boulevard|Ct|Court|Pl|Place|Cir|Circle|Way|Pkwy|Parkway|Hwy|Highway|Trl|Trail|Ter|Terrace|Loop|Run|Pass|Row)\b(?:[.,]?\s*(?:Apt|Suite|Ste|Unit|Bldg|Lot|#)\s*[A-Za-z0-9\-]+)?(?:,?\s*[A-Za-z\s]{2,20},?\s*[A-Z]{2}\s*\d{5}(?:-\d{4})?)?""",
        RegexOption.IGNORE_CASE,
    )
    private val CUSTOMER_NAME_COLON_CUE_REGEX = Regex(
        """((?:customer|recipient|name)\s*[:\-]\s*)([A-Z][a-zA-Z'’\-]+(?:\s+[A-Z][a-zA-Z'’.\-]+){0,2})""",
        RegexOption.IGNORE_CASE,
    )
    private val CUSTOMER_NAME_PHRASE_CUE_REGEX = Regex(
        """((?:deliver\s+to|drop[\s\-]?off\s+(?:for|to)|order\s+for)\s*[:\-]?\s+)([A-Z][a-zA-Z'’\-]+(?:\s+(?!at\b|on\b|in\b|near\b|by\b)[A-Z][a-zA-Z'’.\-]+){0,2})""",
        RegexOption.IGNORE_CASE,
    )
    private val STATE_ZIP_REGEX = Regex("""\b([A-Z]{2})\s+\d{5}(?:-\d{4})?\b""")

    /**
     * Strips obvious customer PII (emails, phone numbers, street addresses, ZIPs, and labeled
     * customer names) while preserving offer payouts, miles, minutes, store names, and UI labels.
     */
    fun sanitizePiiText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var cleaned = raw.replace(Regex("""[\r\n\t]+"""), " ").trim()
        cleaned = EMAIL_REGEX.replace(cleaned, "[REDACTED_EMAIL]")
        cleaned = PHONE_REGEX.replace(cleaned, "[REDACTED_PHONE]")
        cleaned = STREET_ADDRESS_REGEX.replace(cleaned, "[REDACTED_ADDRESS]")
        cleaned = STATE_ZIP_REGEX.replace(cleaned, "$1 [REDACTED_ZIP]")
        cleaned = CUSTOMER_NAME_COLON_CUE_REGEX.replace(cleaned) { match ->
            "${match.groupValues[1]}[REDACTED_NAME]"
        }
        cleaned = CUSTOMER_NAME_PHRASE_CUE_REGEX.replace(cleaned) { match ->
            "${match.groupValues[1]}[REDACTED_NAME]"
        }
        return cleaned.replace(Regex("""\s{2,}"""), " ").trim()
    }

    /**
     * Formats a compact, sanitized node-tree dump suitable for debugging parser misses without
     * leaking customer PII or overflowing the feedback endpoint limit.
     */
    fun formatSanitizedNodeTree(
        nodes: List<CapturedNodeEntry>,
        maxChars: Int = 900,
    ): String {
        if (nodes.isEmpty() || maxChars <= 0) return "(no accessibility nodes captured)"
        val sb = StringBuilder()
        var truncated = false
        for (node in nodes) {
            val cleanText = sanitizePiiText(node.text)
            val cleanDesc = sanitizePiiText(node.contentDescription)
            val shortId = node.viewId
                ?.substringAfterLast('/')
                ?.trim()
                ?.take(48)
                ?.ifEmpty { null }
            val shortClass = node.className
                ?.substringAfterLast('.')
                ?.trim()
                ?.take(28)
                ?.ifEmpty { null }
                ?: "View"

            if (cleanText.isEmpty() && cleanDesc.isEmpty() && shortId == null) {
                continue
            }

            val line = buildString {
                append("d").append(node.depth).append(' ').append(shortClass)
                if (shortId != null) append(" #").append(shortId)
                if (cleanText.isNotEmpty()) append(" \"").append(cleanText.take(90)).append('"')
                if (cleanDesc.isNotEmpty() && cleanDesc != cleanText) {
                    append(" [").append(cleanDesc.take(70)).append(']')
                }
            }
            if (sb.length + line.length + 1 > maxChars) {
                truncated = true
                break
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(line)
        }
        if (sb.isEmpty()) return "(no readable nodes captured)"
        if (truncated && sb.length + 14 <= maxChars) {
            sb.append("\n...(truncated)")
        }
        return sb.toString()
    }

    fun formatUtcTimestamp(epochMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return fmt.format(Date(epochMs))
    }

    fun resolvePlatformDisplayName(packageName: String?): String? =
        GigPlatform.fromPackage(packageName)?.displayName

    /**
     * Combines the user's bug note, overlay metadata, and sanitized node tree into a single
     * feedback description guaranteed to stay within [FeedbackClient.MAX_DESCRIPTION_CHARS].
     */
    fun buildCombinedDescription(
        userNote: String?,
        metadata: OverlayBugReportMetadata,
        sanitizedNodeDump: String,
    ): String {
        val cleanNote = userNote?.trim().orEmpty().ifEmpty { "Overlay bug report (no note entered)" }
        val appLabel = metadata.foregroundPlatformName?.let {
            "${metadata.foregroundPackage} ($it)"
        } ?: metadata.foregroundPackage.ifBlank { "unknown" }

        val headerBlock = buildString {
            append(cleanNote.take(650))
            append("\n\n[Overlay Bug Report]\n")
            append("- App: v").append(metadata.appVersion).append(" (Build ").append(metadata.buildNumber).append(")\n")
            append("- Foreground: ").append(appLabel).append('\n')
            append("- Device: ").append(metadata.deviceModel)
                .append(" · Android ").append(metadata.androidVersion)
                .append(" (API ").append(metadata.apiLevel).append(") · ")
                .append(metadata.screenWidthPx).append('x').append(metadata.screenHeightPx).append('\n')
            append("- Time: ").append(metadata.timestampIsoUtc).append('\n')
            append("- Last Parser: ").append(metadata.lastParserState.ifBlank { "none" }).append('\n')
            append("- Screenshot: ").append(if (metadata.screenshotCaptured) "attached" else "unavailable")
        }

        val treePrefix = "\n\n[Sanitized Node Tree]\n"
        val remaining = FeedbackClient.MAX_DESCRIPTION_CHARS - headerBlock.length - treePrefix.length
        if (remaining <= 24) {
            return headerBlock.take(FeedbackClient.MAX_DESCRIPTION_CHARS)
        }
        val safeDump = sanitizedNodeDump.trim().ifEmpty { "(empty)" }
        val fittedDump = if (safeDump.length <= remaining) {
            safeDump
        } else {
            safeDump.take((remaining - 14).coerceAtLeast(10)) + "\n...(truncated)"
        }
        return (headerBlock + treePrefix + fittedDump).take(FeedbackClient.MAX_DESCRIPTION_CHARS)
    }
}
