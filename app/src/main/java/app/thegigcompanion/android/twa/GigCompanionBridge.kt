package app.thegigcompanion.android.twa

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.util.Locale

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
     * Launches the full-screen Trusted Web Activity at [uri].
     */
    fun openTwa(context: Context, uri: Uri = Uri.parse(PWA_APP_URL)) {
        val intent = Intent(context, TwaLauncherActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = uri
        }
        context.startActivity(intent)
    }
}
