package app.thegigcompanion.android.auto

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.widget.Toast
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.CarColor
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.ForegroundCarColorSpan
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import java.util.Locale

/** GigCompanion colors for car screens. Each needs a light and dark value; the car may adjust for contrast. */
object CarBrand {
    val EMERALD: CarColor = CarColor.createCustom(0xFF047857.toInt(), 0xFF10B981.toInt())
    val AMBER: CarColor = CarColor.createCustom(0xFFB45309.toInt(), 0xFFF59E0B.toInt())
    val CRIMSON: CarColor = CarColor.createCustom(0xFFB91C1C.toInt(), 0xFFEF4444.toInt())
}

enum class TierColorKey {
    /** Best offers. Car screens allow one color per item, so they show it as green. */
    RAINBOW,
    GREEN,
    YELLOW,
    RED,
}

/**
 * Pure helpers & safe Android Auto navigation handoff utilities.
 * Keeps Android Auto row limits, 3-char marker limits, and moving-vehicle text lengths safe.
 */
object AutoCompanionHelper {
    const val DEFAULT_ANCHOR_LAT = 31.311294
    const val DEFAULT_ANCHOR_LNG = -92.445137
    const val MAX_SAFE_PLACE_LIST_ROWS = 6
    const val MAX_SAFE_PANE_ROWS = 4

    fun buildGoogleNavigationUriString(lat: Double?, lng: Double?): String? {
        if (lat == null || lng == null || !DoorstepPinStore.isValidCoordinate(lat, lng)) {
            return null
        }
        return String.format(Locale.US, "google.navigation:q=%.6f,%.6f&mode=d", lat, lng)
    }

    fun buildGeoFallbackUriString(lat: Double?, lng: Double?): String? {
        if (lat == null || lng == null || !DoorstepPinStore.isValidCoordinate(lat, lng)) {
            return null
        }
        return String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f", lat, lng, lat, lng)
    }

    /**
     * One-tap phone Google Maps turn-by-turn handoff using
     * `google.navigation:q=$latitude,$longitude&mode=d` targeting `com.google.android.apps.maps`,
     * falling back to `geo:$latitude,$longitude?q=$latitude,$longitude` if Google Maps isn't installed.
     */
    fun launchPhoneGoogleMapsNavigation(
        context: Context,
        lat: Double?,
        lng: Double?,
    ): Boolean {
        val navUri = buildGoogleNavigationUriString(lat, lng) ?: return false
        val mapsIntent = Intent(Intent.ACTION_VIEW, Uri.parse(navUri)).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(mapsIntent)
            true
        } catch (_: Exception) {
            val geoUri = buildGeoFallbackUriString(lat, lng) ?: return false
            val fallbackIntent = Intent(Intent.ACTION_VIEW, Uri.parse(geoUri)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(fallbackIntent)
                true
            } catch (_: Exception) {
                Toast.makeText(context, "No maps app available to navigate.", Toast.LENGTH_SHORT).show()
                false
            }
        }
    }

    /**
     * Launches native Google Maps turn-by-turn navigation on Android Auto via
     * `CarContext.startCarApp(Intent(CarContext.ACTION_NAVIGATE, Uri.parse("google.navigation:q=$lat,$lng&mode=d")))`.
     * Falls back safely to `geo:` or a CarToast if coordinates are missing or the host cannot handle it.
     */
    fun launchCarNavigation(
        carContext: CarContext,
        destinationLabel: String,
        lat: Double?,
        lng: Double?,
    ): Boolean {
        val cleanLabel = truncateForCar(destinationLabel.ifBlank { "Saved Pin" }, 34)
        val navUri = buildGoogleNavigationUriString(lat, lng)
        if (navUri == null) {
            CarToast.makeText(
                carContext,
                "No GPS coordinates saved for $cleanLabel",
                CarToast.LENGTH_SHORT,
            ).show()
            return false
        }

        try {
            val intent = Intent(CarContext.ACTION_NAVIGATE, Uri.parse(navUri))
            carContext.startCarApp(intent)
            return true
        } catch (_: Exception) {
            val geoUri = buildGeoFallbackUriString(lat, lng)
            if (geoUri != null) {
                try {
                    carContext.startCarApp(Intent(CarContext.ACTION_NAVIGATE, Uri.parse(geoUri)))
                    return true
                } catch (_: Exception) {
                    // Fall through to safe toast (e.g. DHU without a nav app installed)
                }
            }
            CarToast.makeText(
                carContext,
                String.format(Locale.US, "Nav ready: %s (%.5f, %.5f)", cleanLabel, lat, lng),
                CarToast.LENGTH_LONG,
            ).show()
            return false
        }
    }

    fun resolveTierColorKey(gradeLetter: String?, netPerHourUsd: Double?): TierColorKey {
        val normalized = gradeLetter?.trim()?.uppercase(Locale.US).orEmpty()
        return when (normalized) {
            "S", "A" -> TierColorKey.RAINBOW
            "B" -> TierColorKey.GREEN
            "C" -> TierColorKey.YELLOW
            "D", "F" -> TierColorKey.RED
            else -> when {
                netPerHourUsd == null -> TierColorKey.YELLOW
                netPerHourUsd >= 24.0 -> TierColorKey.RAINBOW
                netPerHourUsd >= 17.5 -> TierColorKey.GREEN
                netPerHourUsd >= 11.0 -> TierColorKey.YELLOW
                else -> TierColorKey.RED
            }
        }
    }

    fun resolvePinColorKey(pin: DoorstepPinRecord): TierColorKey {
        val text = "${pin.label.orEmpty()} ${pin.notes.orEmpty()}".lowercase(Locale.US)
        val hasAccessNote = listOf(
            "gate",
            "code",
            "stairs",
            "3rd",
            "dog",
            "unlit",
            "buzzer",
            "rear",
            "caution",
            "elevator",
        ).any { keyword -> text.contains(keyword) }
        return if (hasAccessNote) TierColorKey.YELLOW else TierColorKey.GREEN
    }

    fun toCarColor(key: TierColorKey): CarColor = when (key) {
        TierColorKey.RAINBOW, TierColorKey.GREEN -> CarBrand.EMERALD
        TierColorKey.YELLOW -> CarBrand.AMBER
        TierColorKey.RED -> CarBrand.CRIMSON
    }

    fun formatPlainOfferVerdict(gradeLetter: String?, netPerHourUsd: Double): String {
        val rounded = kotlin.math.round(netPerHourUsd).toInt()
        return when (resolveTierColorKey(gradeLetter, netPerHourUsd)) {
            TierColorKey.RAINBOW -> "Take It — \$$rounded/hr"
            TierColorKey.GREEN -> "Good — \$$rounded/hr"
            TierColorKey.YELLOW -> "Borderline — \$$rounded/hr"
            TierColorKey.RED -> "Pass — \$$rounded/hr"
        }
    }

    private val RAW_PINNED_SPOT_REGEX = Regex("^pinned\\s+spot(?:\\s+[-0-9.,\\s]+)?$", RegexOption.IGNORE_CASE)
    private val RAW_COORD_PAIR_REGEX = Regex("^-?\\d{1,3}[.\\s]\\d{3,6}[,\\s]+-?\\d{1,3}[.\\s]\\d{3,6}$")

    /**
     * Detects auto-generated coordinate fallback keys such as `"pinned spot 31 2968 -92 4866"`
     * or `"31.2968, -92.4866"` so Android Auto rows show a clean at-a-glance label instead.
     */
    fun isRawCoordinateLabel(raw: String?): Boolean {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return true
        return RAW_PINNED_SPOT_REGEX.matches(trimmed) || RAW_COORD_PAIR_REGEX.matches(trimmed)
    }

    fun formatMilesShort(miles: Double): String {
        val safe = miles.coerceAtLeast(0.0)
        return String.format(Locale.US, "%.1f mi", safe)
    }

    /**
     * Formats a concise, readable Android Auto title for a Doorstep Pin without clipping at
     * `800x480` or `1280x720`. Replaces raw coordinate keys (`pinned spot 31 2968 -92 4866`)
     * with the pin's note/name if available, or `"Doorstep Pin · 2.6 mi"`.
     */
    fun formatCarPinTitle(
        pin: DoorstepPinRecord,
        distMiles: Double? = null,
        maxChars: Int = 38,
    ): String {
        val customLabel = pin.label?.trim()?.takeIf { it.isNotEmpty() && !isRawCoordinateLabel(it) }
        if (customLabel != null) {
            return truncateForCar(customLabel, maxChars)
        }
        val cleanAddress = pin.addressKey.trim().takeIf { it.isNotEmpty() && !isRawCoordinateLabel(it) }
        if (cleanAddress != null) {
            return truncateForCar(cleanAddress, maxChars)
        }
        val cleanNote = pin.notes?.trim()?.takeIf { it.isNotEmpty() && !isRawCoordinateLabel(it) }
        if (cleanNote != null) {
            return truncateForCar(cleanNote, maxChars)
        }
        return if (distMiles != null && distMiles.isFinite()) {
            "Doorstep Pin · ${formatMilesShort(distMiles)}"
        } else {
            "Doorstep Pin"
        }
    }

    /**
     * Builds a concise single-line Android Auto subtitle with a color-coded status badge
     * (without duplicating distance when the title already includes mileage).
     */
    fun buildColoredStatusLine(
        badgeText: String,
        badgeColor: CarColor,
        suffix: String = "",
    ): SpannableString {
        val cleanBadge = badgeText.trim()
        val cleanSuffix = suffix.trim()
        val full = if (cleanSuffix.isNotEmpty()) "$cleanBadge · $cleanSuffix" else cleanBadge
        val span = SpannableString(full)
        if (cleanBadge.isNotEmpty()) {
            span.setSpan(
                ForegroundCarColorSpan.create(badgeColor),
                0,
                cleanBadge.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        return span
    }

    /**
     * Android Auto enforces a strict 3-character maximum on `PlaceMarker.Builder.setLabel`.
     */
    fun sanitizeMarkerLabel(raw: String): String {
        val cleaned = raw.trim().uppercase(Locale.US).replace(Regex("[^A-Z0-9+]"), "")
        return cleaned.take(3).ifEmpty { "P" }
    }

    fun truncateForCar(raw: String?, maxChars: Int): String {
        val singleLine = raw.orEmpty()
            .replace(Regex("[\\r\\n\\t]+"), " · ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (singleLine.length <= maxChars) return singleLine
        val safeCut = (maxChars - 1).coerceAtLeast(1)
        return singleLine.take(safeCut).trimEnd() + "…"
    }

    /**
     * Builds a DistanceSpan-prefixed line with an optional color-coded status badge.
     * Android Auto replaces index [0, 1) with the formatted DistanceSpan string.
     */
    fun buildDistanceLine(
        miles: Double,
        badgeText: String? = null,
        badgeColor: CarColor? = null,
        suffix: String = "",
    ): SpannableString {
        val cleanBadge = badgeText?.trim().orEmpty()
        val cleanSuffix = suffix.trim()
        val full = buildString {
            append("  ")
            if (cleanBadge.isNotEmpty()) {
                append("· ")
                append(cleanBadge)
            }
            if (cleanSuffix.isNotEmpty()) {
                append(" · ")
                append(cleanSuffix)
            }
        }
        val span = SpannableString(full)
        span.setSpan(
            DistanceSpan.create(Distance.create(miles.coerceAtLeast(0.0), Distance.UNIT_MILES)),
            0,
            1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        if (cleanBadge.isNotEmpty() && badgeColor != null) {
            val badgeStart = full.indexOf(cleanBadge)
            if (badgeStart >= 0) {
                span.setSpan(
                    ForegroundCarColorSpan.create(badgeColor),
                    badgeStart,
                    badgeStart + cleanBadge.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        return span
    }

    /**
     * Queries the head unit's live ConstraintManager limit (Car API >= 2) and caps at 6 items
     * so we never crash on strict driving templates or Desktop Head Unit (DHU).
     */
    fun resolvePlaceListLimit(carContext: CarContext): Int {
        return try {
            if (carContext.carAppApiLevel >= 2) {
                val manager = carContext.getCarService(ConstraintManager::class.java)
                val limit = manager.getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_PLACE_LIST)
                limit.coerceIn(3, MAX_SAFE_PLACE_LIST_ROWS)
            } else {
                MAX_SAFE_PLACE_LIST_ROWS
            }
        } catch (_: Exception) {
            MAX_SAFE_PLACE_LIST_ROWS
        }
    }

    fun resolveListLimit(carContext: CarContext): Int {
        return try {
            if (carContext.carAppApiLevel >= 2) {
                val manager = carContext.getCarService(ConstraintManager::class.java)
                val limit = manager.getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
                limit.coerceIn(3, MAX_SAFE_PLACE_LIST_ROWS)
            } else {
                MAX_SAFE_PLACE_LIST_ROWS
            }
        } catch (_: Exception) {
            MAX_SAFE_PLACE_LIST_ROWS
        }
    }
}
