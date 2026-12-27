package app.thegigcompanion.android.twa

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.BridgedOrderCompletionAction
import app.thegigcompanion.android.location.NativeGpsFix
import app.thegigcompanion.android.location.PendingAcceptedOfferAction
import app.thegigcompanion.android.location.PendingCashTipAction
import app.thegigcompanion.android.location.PendingQuickNoteAction
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.CaptureHealthEvaluator
import app.thegigcompanion.capture.CaptureHealthSnapshot
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Native-to-PWA shift bridge contract aligned with `~/gigcompanion/web/src/utils/autoDriveBridge.ts`
 * (`window.gigCompanionBridge.onShiftStateChange(state, platform, { source: 'native_twa' })`).
 *
 * In v1.1a, Trusted Web Activities run in Chrome's verified origin container, so shift state
 * signals are forwarded via verified HTTPS deep-link query parameters (and a structured
 * `postMessage` / JS snippet envelope ready for Custom Tabs postMessage or v1.1b auto-drive).
 */
object GigCompanionBridge {
    const val PWA_APP_URL = "https://thegigcompanion.app/"
    const val PWA_SHIFT_URL = PWA_APP_URL
    const val DEFAULT_DIRECT_APK_URL = "https://thegigcompanion.app/download/latest.apk"
    const val BRIDGE_SOURCE = "native_twa"
    const val CUSTOM_SCHEME = "gigcompanion"
    const val GPS_REQUEST_HOST = "gc-request-gps"
    const val SHIFT_SYNC_HOST = "gc-shift-sync"
    const val PERMISSIONS_HOST = "gc-permissions"
    const val RERUN_SETUP_HOST = "gc-rerun-setup"
    const val DOWNLOAD_APK_HOST = "gc-download-apk"
    const val NAV_SETTINGS_HOST = "gc-nav-settings"
    const val EXTRA_OPEN_MODE = "gc_open_mode"
    const val EXTRA_RETURN_URL = "gc_return_url"
    const val EXTRA_QUICK_ACTION = "gc_quick_action"
    const val OPEN_MODE_PERMISSIONS = "permissions"
    const val OPEN_MODE_RERUN_SETUP = "rerun_setup"
    const val OPEN_MODE_NATIVE_SETUP = "native_setup"

    /** Opens the web half of the Native Setup walkthrough. Older web versions ignore the query. */
    const val PWA_NATIVE_SETUP_URL = "https://thegigcompanion.app/?setup=native"
    const val FRAGMENT_LAT_KEY = "gc_lat"
    const val FRAGMENT_LNG_KEY = "gc_lng"
    const val FRAGMENT_ACC_KEY = "gc_acc"
    const val FRAGMENT_TS_KEY = "gc_ts"
    const val FRAGMENT_SRC_KEY = "gc_src"
    const val FRAGMENT_SHIFT_ACTIVE_KEY = "gc_shift_active"
    const val FRAGMENT_SHIFT_ID_KEY = "gc_shift_id"
    const val FRAGMENT_SHIFT_START_KEY = "gc_shift_start"
    const val FRAGMENT_SHIFT_PLATFORM_KEY = "gc_shift_platform"
    const val FRAGMENT_SHIFT_MILES_KEY = "gc_shift_miles"
    const val FRAGMENT_SHIFT_EARNINGS_KEY = "gc_shift_earnings"
    const val FRAGMENT_SHIFT_NET_HR_KEY = "gc_shift_net_hr"
    const val FRAGMENT_BG_GPS_KEY = "gc_bg_gps"
    const val FRAGMENT_SHIFT_TS_KEY = "gc_shift_ts"
    const val FRAGMENT_QUICK_ACTION_KEY = "gc_quick_action"
    const val FRAGMENT_PENDING_TIPS_KEY = "gc_pending_tips"
    const val FRAGMENT_PENDING_NOTES_KEY = "gc_pending_notes"
    const val FRAGMENT_PENDING_OFFERS_KEY = "gc_pending_offers"
    const val FRAGMENT_COMPLETED_ORDERS_KEY = "gc_completed_orders"
    const val FRAGMENT_HEALTH_A11Y_KEY = "gc_health_a11y"
    const val FRAGMENT_HEALTH_NOTIF_KEY = "gc_health_notif"
    const val FRAGMENT_HEALTH_FINE_LOC_KEY = "gc_health_fine_loc"
    const val FRAGMENT_OVERLAY_ACTIVE_KEY = "gc_overlay_active"
    const val FRAGMENT_NAV_MODE_KEY = "gc_nav_mode"
    const val FRAGMENT_BUBBLE_MAPS_TOGGLE_KEY = "gc_bubble_maps_toggle"

    enum class ShiftBridgeState(val wireValue: String) {
        START("start"),
        STOP("stop"),
        DASH_NOW("dash_now"),
        END_DASH("end_dash"),
    }

    /**
     * Builds an HTTPS deep-link URI carrying native shift state & GPS miles to the PWA.
     */
    fun buildBridgeDeepLink(
        state: ShiftBridgeState,
        platform: String = "Multi-App",
        trackedMiles: Double? = null,
    ): Uri {
        val builder = Uri.parse(PWA_APP_URL).buildUpon()
            .appendQueryParameter("bridge_state", state.wireValue)
            .appendQueryParameter("bridge_platform", platform.ifBlank { "Multi-App" })
            .appendQueryParameter("bridge_source", BRIDGE_SOURCE)
        if (trackedMiles != null) {
            builder.appendQueryParameter(
                "bridge_miles",
                String.format(Locale.US, "%.2f", trackedMiles),
            )
        }
        return builder.build()
    }

    /**
     * JSON envelope ready for Chrome Custom Tabs `CustomTabsSession.postMessage(...)`.
     */
    fun buildPostMessagePayload(
        state: ShiftBridgeState,
        platform: String = "Multi-App",
        trackedMiles: Double? = null,
    ): String {
        return JSONObject().apply {
            put("type", "gigcompanion_bridge")
            put("method", "onShiftStateChange")
            put("state", state.wireValue)
            put("platform", platform.ifBlank { "Multi-App" })
            put("source", BRIDGE_SOURCE)
            if (trackedMiles != null) {
                put("tracked_miles", String.format(Locale.US, "%.2f", trackedMiles).toDouble())
            }
        }.toString()
    }

    /**
     * JavaScript snippet matching `window.gigCompanionBridge.onShiftStateChange(...)` for
     * WebView fallback or Custom Tabs bridge injection.
     */
    fun buildJsBridgeCall(
        state: ShiftBridgeState,
        platform: String = "Multi-App",
    ): String {
        val safePlatform = JSONObject.quote(platform.ifBlank { "Multi-App" })
        return "window.gigCompanionBridge?.onShiftStateChange('${state.wireValue}', $safePlatform, { source: '$BRIDGE_SOURCE' });"
    }

    /**
     * Pure-Kotlin formatter for the local-only URL hash fragment handing native
     * `FusedLocationProvider` coordinates to the TWA web cockpit without ever
     * sending coordinates to the server.
     */
    fun buildNativeGpsFragmentString(
        lat: Double,
        lng: Double,
        accuracyMeters: Float? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ): String {
        val parts = mutableListOf(
            "$FRAGMENT_LAT_KEY=${String.format(Locale.US, "%.6f", lat)}",
            "$FRAGMENT_LNG_KEY=${String.format(Locale.US, "%.6f", lng)}",
        )
        if (accuracyMeters != null && accuracyMeters.isFinite() && accuracyMeters >= 0f) {
            parts.add("$FRAGMENT_ACC_KEY=${accuracyMeters.roundToInt()}")
        }
        parts.add("$FRAGMENT_TS_KEY=$timestampMs")
        parts.add("$FRAGMENT_SRC_KEY=$BRIDGE_SOURCE")
        return parts.joinToString("&")
    }

    /**
     * Pure-Kotlin formatter for the authoritative native shift state fragment
     * handed to the TWA web cockpit so Start/End Shift, timer, and Background Shift GPS
     * never desync from native Android.
     */
    fun buildNativeShiftFragmentString(
        snapshot: ShiftSnapshot,
        backgroundGpsRunning: Boolean,
        syncedAtMs: Long = System.currentTimeMillis(),
        quickAction: String? = null,
        pendingCashTips: List<PendingCashTipAction> = emptyList(),
        pendingQuickNotes: List<PendingQuickNoteAction> = emptyList(),
        pendingAcceptedOffers: List<PendingAcceptedOfferAction> = emptyList(),
        health: CaptureHealthSnapshot? = null,
        overlayActive: Boolean = false,
        pendingCompletedOrders: List<BridgedOrderCompletionAction> = emptyList(),
        navigationMode: app.thegigcompanion.android.NavigationMode? = null,
        bubbleMapsToggleEnabled: Boolean? = null,
    ): String {
        val parts = mutableListOf(
            "$FRAGMENT_SHIFT_ACTIVE_KEY=${if (snapshot.isActive) "1" else "0"}",
            "$FRAGMENT_SHIFT_PLATFORM_KEY=${urlEncode(snapshot.platform.ifBlank { "Multi-App" })}",
            "$FRAGMENT_SHIFT_MILES_KEY=${String.format(Locale.US, "%.2f", snapshot.totalMiles)}",
            "$FRAGMENT_SHIFT_EARNINGS_KEY=${String.format(Locale.US, "%.2f", snapshot.earningsUsd)}",
            "$FRAGMENT_SHIFT_NET_HR_KEY=${String.format(Locale.US, "%.2f", ShiftStateStore.computeLiveHourlyRate(snapshot, syncedAtMs))}",
            "$FRAGMENT_BG_GPS_KEY=${if (backgroundGpsRunning && snapshot.isActive) "1" else "0"}",
            "$FRAGMENT_OVERLAY_ACTIVE_KEY=${if (overlayActive) "1" else "0"}",
            "$FRAGMENT_SHIFT_TS_KEY=$syncedAtMs",
            "$FRAGMENT_SRC_KEY=$BRIDGE_SOURCE",
        )
        if (navigationMode != null) {
            parts.add("$FRAGMENT_NAV_MODE_KEY=${urlEncode(navigationMode.wireValue)}")
        }
        if (bubbleMapsToggleEnabled != null) {
            parts.add("$FRAGMENT_BUBBLE_MAPS_TOGGLE_KEY=${if (bubbleMapsToggleEnabled) "1" else "0"}")
        }
        if (health != null) {
            parts.add("$FRAGMENT_HEALTH_A11Y_KEY=${if (health.accessibilityEnabled) "1" else "0"}")
            parts.add("$FRAGMENT_HEALTH_NOTIF_KEY=${if (health.notificationListenerEnabled) "1" else "0"}")
            parts.add("$FRAGMENT_HEALTH_FINE_LOC_KEY=${if (health.preciseLocationGranted) "1" else "0"}")
        }
        if (!snapshot.shiftId.isNullOrBlank()) {
            parts.add("$FRAGMENT_SHIFT_ID_KEY=${urlEncode(snapshot.shiftId)}")
        }
        if (snapshot.startedAtMs > 0L) {
            parts.add("$FRAGMENT_SHIFT_START_KEY=${snapshot.startedAtMs}")
        }
        if (!quickAction.isNullOrBlank()) {
            parts.add("$FRAGMENT_QUICK_ACTION_KEY=${urlEncode(quickAction.trim())}")
        }
        if (pendingCashTips.isNotEmpty()) {
            val tipsJson = pendingCashTips.takeLast(12).joinToString(prefix = "[", postfix = "]") { tip ->
                buildString {
                    append("{\"id\":").append(jsonQuote(tip.id))
                    append(",\"amount\":").append(String.format(Locale.US, "%.2f", tip.amountUsd))
                    append(",\"platform\":").append(jsonQuote(tip.platform))
                    append(",\"ts\":").append(tip.recordedAtMs)
                    append('}')
                }
            }
            parts.add("$FRAGMENT_PENDING_TIPS_KEY=${urlEncode(tipsJson)}")
        }
        if (pendingQuickNotes.isNotEmpty()) {
            val notesJson = pendingQuickNotes.takeLast(12).joinToString(prefix = "[", postfix = "]") { note ->
                buildString {
                    append("{\"id\":").append(jsonQuote(note.id))
                    append(",\"text\":").append(jsonQuote(note.text.take(180)))
                    if (!note.addressOrDrop.isNullOrBlank()) {
                        append(",\"addr\":").append(jsonQuote(note.addressOrDrop.take(80)))
                    }
                    append(",\"platform\":").append(jsonQuote(note.platform))
                    if (note.lat != null && note.lng != null) {
                        append(",\"lat\":").append(String.format(Locale.US, "%.6f", note.lat))
                        append(",\"lng\":").append(String.format(Locale.US, "%.6f", note.lng))
                    }
                    append(",\"ts\":").append(note.recordedAtMs)
                    append('}')
                }
            }
            parts.add("$FRAGMENT_PENDING_NOTES_KEY=${urlEncode(notesJson)}")
        }
        if (pendingAcceptedOffers.isNotEmpty()) {
            val offersJson = pendingAcceptedOffers.takeLast(25).joinToString(prefix = "[", postfix = "]") { item ->
                buildString {
                    append("{\"id\":").append(jsonQuote(item.id))
                    if (!item.shiftId.isNullOrBlank()) {
                        append(",\"shiftId\":").append(jsonQuote(item.shiftId))
                    }
                    append(",\"platform\":").append(jsonQuote(item.platform))
                    append(",\"status\":").append(jsonQuote(item.status.ifBlank { "accepted" }))
                    append(",\"payout\":").append(String.format(Locale.US, "%.2f", item.payoutUsd))
                    if (item.miles != null) {
                        append(",\"miles\":").append(String.format(Locale.US, "%.2f", item.miles))
                    }
                    if (item.estimatedMinutes != null) {
                        append(",\"mins\":").append(item.estimatedMinutes)
                    }
                    if (!item.merchantName.isNullOrBlank()) {
                        append(",\"merchant\":").append(jsonQuote(item.merchantName.take(64)))
                    }
                    if (item.storeDwellSec != null && item.storeDwellSec >= 0) {
                        append(",\"storeDwellSec\":").append(item.storeDwellSec)
                    }
                    if (item.cancelPayUsd != null) {
                        append(",\"cancelPay\":").append(String.format(Locale.US, "%.2f", item.cancelPayUsd))
                        append(",\"cancelPayEstimated\":").append(item.cancelPayEstimated)
                    }
                    append(",\"ts\":").append(item.acceptedAtMs)
                    append('}')
                }
            }
            parts.add("$FRAGMENT_PENDING_OFFERS_KEY=${urlEncode(offersJson)}")
        }
        if (pendingCompletedOrders.isNotEmpty()) {
            val completedJson = serializeCompletedOrdersPayload(pendingCompletedOrders.takeLast(25))
            parts.add("$FRAGMENT_COMPLETED_ORDERS_KEY=${urlEncode(completedJson)}")
        }
        return parts.joinToString("&")
    }

    /**
     * Pure-Kotlin compact JSON serializer for bridged [BridgedOrderCompletionAction] entries
     * safe for URL hash fragments (`#gc_completed_orders=...`) and delegation service bundles.
     */
    fun serializeCompletedOrdersPayload(items: List<BridgedOrderCompletionAction>): String {
        return items.joinToString(prefix = "[", postfix = "]") { item ->
            buildString {
                append("{\"dedupeKey\":").append(jsonQuote(item.dedupeKey))
                if (!item.shiftId.isNullOrBlank()) {
                    append(",\"shiftId\":").append(jsonQuote(item.shiftId))
                }
                append(",\"platform\":").append(jsonQuote(item.platform.ifBlank { "DoorDash" }))
                append(",\"totalPay\":").append(String.format(Locale.US, "%.2f", item.totalPay))
                if (item.basePay != null) {
                    append(",\"basePay\":").append(String.format(Locale.US, "%.2f", item.basePay))
                }
                if (item.tip != null) {
                    append(",\"tip\":").append(String.format(Locale.US, "%.2f", item.tip))
                }
                if (item.distanceMiles != null) {
                    append(",\"distanceMiles\":").append(String.format(Locale.US, "%.2f", item.distanceMiles))
                }
                if (item.actualMinutes != null && item.actualMinutes > 0) {
                    append(",\"actualMinutes\":").append(item.actualMinutes)
                }
                if (item.estimatedMinutes != null && item.estimatedMinutes > 0) {
                    append(",\"estimatedMinutes\":").append(item.estimatedMinutes)
                }
                if (!item.merchantName.isNullOrBlank()) {
                    append(",\"merchantName\":").append(jsonQuote(item.merchantName.take(64)))
                }
                if (item.storeDwellSec != null && item.storeDwellSec >= 0) {
                    append(",\"storeDwellSec\":").append(item.storeDwellSec)
                }
                if (item.itemCount != null) append(",\"itemCount\":").append(item.itemCount)
                append(",\"orderCount\":").append(item.orderCount.coerceAtLeast(1))
                if (item.offerIds.isNotEmpty()) {
                    append(",\"offerIds\":").append(item.offerIds.joinToString(",", "[", "]") { jsonQuote(it) })
                }
                append(",\"completedAt\":").append(item.completedAt)
                append(",\"updatedAt\":").append(maxOf(item.completedAt, item.updatedAt))
                append('}')
            }
        }
    }

    private val MANAGED_SHIFT_FRAGMENT_KEYS = setOf(
        FRAGMENT_SHIFT_ACTIVE_KEY,
        FRAGMENT_SHIFT_ID_KEY,
        FRAGMENT_SHIFT_START_KEY,
        FRAGMENT_SHIFT_PLATFORM_KEY,
        FRAGMENT_SHIFT_MILES_KEY,
        FRAGMENT_SHIFT_EARNINGS_KEY,
        FRAGMENT_SHIFT_NET_HR_KEY,
        FRAGMENT_BG_GPS_KEY,
        FRAGMENT_SHIFT_TS_KEY,
        FRAGMENT_QUICK_ACTION_KEY,
        FRAGMENT_PENDING_TIPS_KEY,
        FRAGMENT_PENDING_NOTES_KEY,
        FRAGMENT_PENDING_OFFERS_KEY,
        FRAGMENT_COMPLETED_ORDERS_KEY,
        FRAGMENT_HEALTH_A11Y_KEY,
        FRAGMENT_HEALTH_NOTIF_KEY,
        FRAGMENT_HEALTH_FINE_LOC_KEY,
        FRAGMENT_OVERLAY_ACTIVE_KEY,
        FRAGMENT_NAV_MODE_KEY,
        FRAGMENT_BUBBLE_MAPS_TOGGLE_KEY,
        FRAGMENT_SRC_KEY,
    )

    internal fun stripManagedShiftFragmentParams(existingFragment: String): String {
        if (existingFragment.isBlank()) return ""
        return existingFragment
            .split('&')
            .filter { pair ->
                val trimmed = pair.trim()
                if (trimmed.isEmpty()) return@filter false
                val eq = trimmed.indexOf('=')
                val key = if (eq >= 0) trimmed.substring(0, eq) else trimmed
                key !in MANAGED_SHIFT_FRAGMENT_KEYS
            }
            .joinToString("&")
    }

    /**
     * Combines local-only native GPS coordinates and authoritative native shift state into
     * the URL hash fragment on [baseUri] without leaking data to the server.
     *
     * Always replaces any stale `gc_shift_*` / `gc_pending_*` / `gc_health_*` params on
     * [baseUri] with the latest authoritative snapshot so pending accepted/declined offers
     * are never silently skipped.
     */
    fun appendNativeBridgeFragment(
        baseUri: Uri,
        fix: NativeGpsFix?,
        shiftSnapshot: ShiftSnapshot?,
        backgroundGpsRunning: Boolean = false,
        quickAction: String? = null,
        pendingCashTips: List<PendingCashTipAction> = emptyList(),
        pendingQuickNotes: List<PendingQuickNoteAction> = emptyList(),
        pendingAcceptedOffers: List<PendingAcceptedOfferAction> = emptyList(),
        health: CaptureHealthSnapshot? = null,
        overlayActive: Boolean = false,
        pendingCompletedOrders: List<BridgedOrderCompletionAction> = emptyList(),
        navigationMode: app.thegigcompanion.android.NavigationMode? = null,
        bubbleMapsToggleEnabled: Boolean? = null,
    ): Uri {
        val sections = mutableListOf<String>()
        val rawExisting = baseUri.encodedFragment.orEmpty().trim()
        val preservedExisting = if (shiftSnapshot != null) {
            stripManagedShiftFragmentParams(rawExisting)
        } else {
            rawExisting
        }
        if (preservedExisting.isNotEmpty()) {
            sections.add(preservedExisting)
        }
        if (fix != null &&
            DoorstepPinStore.isValidCoordinate(fix.lat, fix.lng) &&
            !preservedExisting.contains("$FRAGMENT_LAT_KEY=")
        ) {
            sections.add(
                buildNativeGpsFragmentString(
                    lat = fix.lat,
                    lng = fix.lng,
                    accuracyMeters = fix.accuracyMeters,
                    timestampMs = fix.timestampMs,
                ),
            )
        }
        if (shiftSnapshot != null) {
            sections.add(
                buildNativeShiftFragmentString(
                    snapshot = shiftSnapshot,
                    backgroundGpsRunning = backgroundGpsRunning,
                    quickAction = quickAction,
                    pendingCashTips = pendingCashTips,
                    pendingQuickNotes = pendingQuickNotes,
                    pendingAcceptedOffers = pendingAcceptedOffers,
                    health = health,
                    overlayActive = overlayActive,
                    pendingCompletedOrders = pendingCompletedOrders,
                    navigationMode = navigationMode,
                    bubbleMapsToggleEnabled = bubbleMapsToggleEnabled,
                ),
            )
        }
        if (sections.isEmpty()) return baseUri
        return baseUri.buildUpon().encodedFragment(sections.joinToString("&")).build()
    }

    fun buildShiftStateSyncJsCall(
        snapshot: ShiftSnapshot,
        backgroundGpsRunning: Boolean,
        syncedAtMs: Long = System.currentTimeMillis(),
    ): String {
        val shiftIdVal = snapshot.shiftId?.let { jsonQuote(it) } ?: "null"
        val startVal = if (snapshot.startedAtMs > 0L) snapshot.startedAtMs.toString() else "null"
        val payload = buildString {
            append('{')
            append("\"isShiftActive\":").append(snapshot.isActive)
            append(",\"activeShiftId\":").append(shiftIdVal)
            append(",\"shiftStartTimeMs\":").append(startVal)
            append(",\"platform\":").append(jsonQuote(snapshot.platform.ifBlank { "Multi-App" }))
            append(",\"trackedMiles\":").append(String.format(Locale.US, "%.2f", snapshot.totalMiles))
            append(",\"earningsUsd\":").append(String.format(Locale.US, "%.2f", snapshot.earningsUsd))
            append(",\"netPerHourUsd\":").append(String.format(Locale.US, "%.2f", ShiftStateStore.computeLiveHourlyRate(snapshot, syncedAtMs)))
            append(",\"backgroundGpsRunning\":").append(backgroundGpsRunning && snapshot.isActive)
            append(",\"syncedAtMs\":").append(syncedAtMs)
            append(",\"source\":").append(jsonQuote(BRIDGE_SOURCE))
            append('}')
        }
        return "window.gigCompanionBridge?.syncNativeShiftState($payload);"
    }

    private fun jsonQuote(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /**
     * Appends native GPS coordinates as a URL fragment (`#gc_lat=...&gc_lng=...&gc_acc=...`)
     * onto [baseUri]. Returns [baseUri] unchanged if coordinates are invalid.
     */
    fun appendNativeGpsFragment(baseUri: Uri, fix: NativeGpsFix?): Uri {
        if (fix == null || !DoorstepPinStore.isValidCoordinate(fix.lat, fix.lng)) {
            return baseUri
        }
        val fragment = buildNativeGpsFragmentString(
            lat = fix.lat,
            lng = fix.lng,
            accuracyMeters = fix.accuracyMeters,
            timestampMs = fix.timestampMs,
        )
        return baseUri.buildUpon().encodedFragment(fragment).build()
    }

    fun isGpsRequestUri(scheme: String?, host: String?): Boolean {
        return scheme.equals(CUSTOM_SCHEME, ignoreCase = true) &&
            host.equals(GPS_REQUEST_HOST, ignoreCase = true)
    }

    fun isShiftSyncUri(scheme: String?, host: String?): Boolean {
        return scheme.equals(CUSTOM_SCHEME, ignoreCase = true) &&
            host.equals(SHIFT_SYNC_HOST, ignoreCase = true)
    }

    fun isPermissionsUri(scheme: String?, host: String?): Boolean {
        return scheme.equals(CUSTOM_SCHEME, ignoreCase = true) &&
            host.equals(PERMISSIONS_HOST, ignoreCase = true)
    }

    fun isRerunSetupUri(scheme: String?, host: String?): Boolean {
        return scheme.equals(CUSTOM_SCHEME, ignoreCase = true) &&
            host.equals(RERUN_SETUP_HOST, ignoreCase = true)
    }

    fun isDownloadApkUri(scheme: String?, host: String?): Boolean {
        return scheme.equals(CUSTOM_SCHEME, ignoreCase = true) &&
            host.equals(DOWNLOAD_APK_HOST, ignoreCase = true)
    }

    fun isNavSettingsUri(scheme: String?, host: String?): Boolean {
        return scheme.equals(CUSTOM_SCHEME, ignoreCase = true) &&
            host.equals(NAV_SETTINGS_HOST, ignoreCase = true)
    }

    /**
     * Returns true when [rawUrl] points to the APK download page or an `.apk` binary on our
     * domain so [TwaLauncherActivity] hands it off to Chrome / Android [DownloadManager] instead
     * of launching a duplicate GigCompanion TWA window in Recents.
     */
    fun isExternalDownloadUrl(rawUrl: String?): Boolean {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return try {
            val parsed = URI(trimmed)
            val scheme = parsed.scheme?.lowercase(Locale.US) ?: return false
            if (scheme != "https" && scheme != "http") return false
            val host = parsed.host?.lowercase(Locale.US) ?: return false
            if (host != "thegigcompanion.app" && host != "web.thegigcompanion.app") return false
            val path = (parsed.path ?: "").lowercase(Locale.US)
            path == "/download" ||
                path == "/download/" ||
                path.startsWith("/download/") ||
                path.startsWith("/downloads/") ||
                path.endsWith(".apk")
        } catch (_: Exception) {
            false
        }
    }

    fun resolveSafeDownloadUrl(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return DEFAULT_DIRECT_APK_URL
        return if (isExternalDownloadUrl(trimmed)) trimmed else DEFAULT_DIRECT_APK_URL
    }

    fun extractDownloadFilename(url: String): String {
        val path = try {
            URI(url).path.orEmpty()
        } catch (_: Exception) {
            ""
        }
        val lastSeg = path.substringAfterLast('/').trim()
        return if (lastSeg.endsWith(".apk", ignoreCase = true) && lastSeg.length >= 5) {
            lastSeg
        } else {
            "GigCompanion-latest.apk"
        }
    }

    /**
     * Opens an APK download URL directly in an external browser (preferring Chrome) so Android
     * App Links never loop back into GigCompanion and spawn a second Recents card. Falls back to
     * Android's native [DownloadManager] if no external browser is available.
     */
    fun openExternalApkDownload(context: Context, rawUrl: String?): Boolean {
        val safeUrl = resolveSafeDownloadUrl(rawUrl)
        val uri = Uri.parse(safeUrl)

        val browserProbe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val externalBrowsers = context.packageManager
            .queryIntentActivities(browserProbe, 0)
            .mapNotNull { it.activityInfo?.packageName?.trim()?.ifEmpty { null } }
            .filter { it != context.packageName }
            .distinct()

        val preferredOrder = listOf(
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.sec.android.app.sbrowser",
            "org.mozilla.firefox",
            "com.microsoft.emmx",
            "com.brave.browser",
        )
        val targetBrowser = preferredOrder.firstOrNull { it in externalBrowsers }
            ?: externalBrowsers.firstOrNull()

        if (targetBrowser != null) {
            val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                setPackage(targetBrowser)
            }
            try {
                context.startActivity(browserIntent)
                return true
            } catch (_: Exception) {
                // Fall through to DownloadManager fallback
            }
        }

        // Native DownloadManager fallback for direct APK downloads
        val directUrl = if (safeUrl.endsWith(".apk", ignoreCase = true)) {
            safeUrl
        } else {
            DEFAULT_DIRECT_APK_URL
        }
        return try {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
                ?: return false
            val filename = extractDownloadFilename(directUrl)
            val request = DownloadManager.Request(Uri.parse(directUrl))
                .setTitle("GigCompanion Beta APK")
                .setDescription("Downloading $filename")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED,
                )
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
            dm.enqueue(request)
            Toast.makeText(
                context.applicationContext,
                "Downloading $filename...",
                Toast.LENGTH_SHORT,
            ).show()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun resolveSafeReturnUrl(rawReturnUrl: String?): String {
        val trimmed = rawReturnUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return PWA_APP_URL
        val lower = trimmed.lowercase(Locale.US)
        val isTrusted = lower.startsWith("https://thegigcompanion.app/") ||
            lower == "https://thegigcompanion.app" ||
            lower.startsWith("https://web.thegigcompanion.app/") ||
            lower == "https://web.thegigcompanion.app"
        return if (isTrusted) trimmed else PWA_APP_URL
    }

    /**
     * Launches the full-screen Trusted Web Activity at [uri].
     *
     * Leaves building the authoritative `#gc_shift_*` + `#gc_pending_offers` fragment to
     * [TwaLauncherActivity.getLaunchingUrl] so pending offers, tips, notes, and health gates
     * are always freshly attached in one place without ever being dropped or stale.
     */
    fun openTwa(
        context: Context,
        uri: Uri = Uri.parse(PWA_APP_URL),
        nativeFix: NativeGpsFix? = null,
        quickAction: String? = null,
    ) {
        val targetUri = if (nativeFix != null) {
            appendNativeGpsFragment(uri, nativeFix)
        } else {
            uri
        }
        val intent = Intent(context, TwaLauncherActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = targetUri
            if (!quickAction.isNullOrBlank()) {
                putExtra(EXTRA_QUICK_ACTION, quickAction.trim())
            }
            // Always set FLAG_ACTIVITY_NEW_TASK | CLEAR_TOP | SINGLE_TOP so androidbrowserhelper's
            // LauncherActivity never spawns a competing duplicate TWA task on return.
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        context.startActivity(intent)
    }
}
