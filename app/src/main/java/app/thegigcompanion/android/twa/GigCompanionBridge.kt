package app.thegigcompanion.android.twa

import android.content.Context
import android.content.Intent
import android.net.Uri
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.NativeGpsFix
import org.json.JSONObject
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
    const val PWA_APP_URL = "https://thegigcompanion.app/app"
    const val BRIDGE_SOURCE = "native_twa"
    const val CUSTOM_SCHEME = "gigcompanion"
    const val GPS_REQUEST_HOST = "gc-request-gps"
    const val SHIFT_SYNC_HOST = "gc-shift-sync"
    const val PERMISSIONS_HOST = "gc-permissions"
    const val RERUN_SETUP_HOST = "gc-rerun-setup"
    const val EXTRA_OPEN_MODE = "gc_open_mode"
    const val EXTRA_RETURN_URL = "gc_return_url"
    const val OPEN_MODE_PERMISSIONS = "permissions"
    const val OPEN_MODE_RERUN_SETUP = "rerun_setup"
    const val FRAGMENT_LAT_KEY = "gc_lat"
    const val FRAGMENT_LNG_KEY = "gc_lng"
    const val FRAGMENT_ACC_KEY = "gc_acc"
    const val FRAGMENT_TS_KEY = "gc_ts"
    const val FRAGMENT_SRC_KEY = "gc_src"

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
     * Launches the full-screen Trusted Web Activity at [uri], optionally carrying
     * a native [NativeGpsFix] in the local URL fragment (`#gc_lat=...`).
     */
    fun openTwa(
        context: Context,
        uri: Uri = Uri.parse(PWA_APP_URL),
        nativeFix: NativeGpsFix? = null,
    ) {
        val finalUri = appendNativeGpsFragment(uri, nativeFix)
        val intent = Intent(context, TwaLauncherActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = finalUri
        }
        context.startActivity(intent)
    }
}
