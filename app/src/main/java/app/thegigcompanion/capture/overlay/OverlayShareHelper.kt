package app.thegigcompanion.capture.overlay

import android.content.Intent
import java.util.Locale

/**
 * Pure zero-PII helper for the floating shortcut overlay's **Share** action
 * (30-Mile Zone Unlock `X/5` invite message & native Android share sheet intent).
 */
object OverlayShareHelper {
    const val DEFAULT_ZONE_SLUG = "local-zone"

    /**
     * Derives a coarse, zero-PII `zone_slug` (~15-30 mile geohash prefix or sanitized label).
     * Never includes exact coordinates, street addresses, user IDs, or names.
     */
    fun resolveCoarseZoneSlug(rawGeohashOrLabel: String?): String {
        val raw = rawGeohashOrLabel?.trim()?.lowercase(Locale.US).orEmpty()
        if (raw.isEmpty()) return DEFAULT_ZONE_SLUG
        // If it looks like a geohash (alphanumeric >= 5 chars), truncate strictly to coarse 4-char cell
        val isGeohash = raw.length >= 5 && raw.all { it in '0'..'9' || it in 'a'..'z' }
        val candidate = if (isGeohash) raw.take(4) else raw
        val cleaned = candidate
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(40)
        return if (cleaned.length >= 2) cleaned else DEFAULT_ZONE_SLUG
    }

    fun buildZoneUnlockInviteUrl(zoneSlug: String): String {
        val safe = resolveCoarseZoneSlug(zoneSlug)
        return "https://thegigcompanion.app?ref=$safe"
    }

    fun buildZoneUnlockShareMessage(zoneSlug: String): String {
        val safe = resolveCoarseZoneSlug(zoneSlug)
        return "I'm tracking real active $/hr and $/mi on GigCompanion (no gig-app login required). Join my 30-mile zone so we hit 5/5 drivers and unlock live local pay benchmarks for all of us: https://thegigcompanion.app?ref=$safe"
    }

    fun buildShareTextIntent(shareText: String): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Unlock Your 30-Mile Zone — GigCompanion")
            putExtra(Intent.EXTRA_TEXT, shareText)
        }
        return Intent.createChooser(sendIntent, "Invite Local Drivers").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
