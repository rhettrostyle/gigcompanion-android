package app.thegigcompanion.android.twa

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.location.NativeGpsFix
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.OfferGradingStore
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftPendingActionsStore
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.CaptureHealthEvaluator
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager

data class ShiftSyncDispatchResult(
    val returnUrl: String,
    val quickAction: String?,
)

/**
 * Shared background processor for JS-to-native shift & GPS bridge actions.
 * Runs purely against [ShiftStateStore] and [ShiftLocationService] without ever
 * launching `MainActivity`.
 */
object ShiftBridgeActionProcessor {

    fun handleShiftSyncUri(context: Context, uri: Uri?): ShiftSyncDispatchResult {
        if (uri == null) {
            return ShiftSyncDispatchResult(
                returnUrl = GigCompanionBridge.PWA_APP_URL,
                quickAction = null,
            )
        }
        OfferGradingStore.saveFromWeb(context, uri)
        val returnUrl = GigCompanionBridge.resolveSafeReturnUrl(
            uri.getQueryParameter("return_url"),
        )
        val quickAction = uri.getQueryParameter("action")?.trim()?.ifBlank { null }
        val state = uri.getQueryParameter("state")?.trim()?.lowercase().orEmpty()
        val platform = uri.getQueryParameter("platform")?.trim().orEmpty().ifEmpty { "Multi-App" }
        val startedAtMs = uri.getQueryParameter("started_at_ms")?.toLongOrNull()
        val earnings = uri.getQueryParameter("earnings")?.toDoubleOrNull()
        val netHr = uri.getQueryParameter("net_hr")?.toDoubleOrNull()
        val orders = uri.getQueryParameter("orders")?.toIntOrNull()

        applyShiftState(context, state, platform, startedAtMs)

        if (earnings != null || netHr != null || orders != null) {
            val current = ShiftStateStore.read(context)
            ShiftStateStore.updateCockpitMetrics(
                context = context,
                earningsUsd = earnings ?: current.earningsUsd,
                netPerHourUsd = netHr ?: current.netPerHourUsd,
                acceptedOrders = orders ?: current.acceptedOrders,
            )
        }

        return ShiftSyncDispatchResult(
            returnUrl = returnUrl,
            quickAction = quickAction,
        )
    }

    fun applyShiftState(
        context: Context,
        state: String,
        platform: String,
        startedAtMs: Long? = null,
    ) {
        val hasLocation = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

        when (state.trim().lowercase()) {
            "start", "dash_now" -> {
                ShiftStateStore.startShift(context, platform)
                if (startedAtMs != null && startedAtMs > 0L) {
                    ShiftStateStore.updateActiveShiftStartTime(context, startedAtMs)
                }
                if (hasLocation) {
                    try {
                        ShiftLocationService.start(context, platform)
                    } catch (_: Exception) {
                        // ShiftStateStore.isActive is already synced even if OS restricts FGS start
                    }
                }
            }
            "update_start" -> {
                if (startedAtMs != null && startedAtMs > 0L) {
                    ShiftStateStore.updateActiveShiftStartTime(context, startedAtMs)
                }
            }
            "stop", "end_dash" -> {
                ShiftStateStore.stopShift(context)
                try {
                    ShiftLocationService.stop(context)
                } catch (_: Exception) {
                    // Already stopped
                }
            }
            "query", "sync" -> {
                // Read-only state sync: return authoritative native ShiftStateStore snapshot via fragment
            }
        }
    }

    fun handleNavSettingsUri(context: Context, uri: Uri?): String {
        if (uri == null) return GigCompanionBridge.PWA_APP_URL
        OfferGradingStore.saveFromWeb(context, uri)
        val returnUrl = GigCompanionBridge.resolveSafeReturnUrl(
            uri.getQueryParameter("return_url"),
        )
        val rawMode = uri.getQueryParameter("mode")?.trim()
        if (!rawMode.isNullOrEmpty()) {
            val mode = app.thegigcompanion.android.NavigationMode.fromWireValue(rawMode)
            ShiftStateStore.setNavigationMode(context, mode)
        }
        val rawToggle = uri.getQueryParameter("bubble_maps_toggle")?.trim()?.lowercase()
        if (rawToggle != null) {
            val enabled = rawToggle == "1" || rawToggle == "true"
            ShiftStateStore.setBubbleMapsToggleEnabled(context, enabled)
            FloatingQuickMenuManager.refreshFloatingButtonIcon()
        }
        return returnUrl
    }

    fun buildNativeBridgeUri(
        context: Context,
        baseUri: Uri,
        nativeFix: NativeGpsFix? = null,
        quickAction: String? = null,
    ): Uri {
        val resolvedFix = nativeFix ?: NativeLocationHelper.readCachedShiftFix(context)
        val shiftSnapshot = ShiftStateStore.read(context)
        if (shiftSnapshot.isActive) {
            try {
                FloatingQuickMenuManager.show(context, isShiftActive = true)
            } catch (_: Exception) {
                // Optional overlay; if unavailable, gc_overlay_active=0 keeps web bubble visible
            }
        }
        val overlayActive = FloatingQuickMenuManager.isShowing()
        val pendingTips = ShiftPendingActionsStore.drainCashTips(context)
        val pendingNotes = ShiftPendingActionsStore.drainQuickNotes(context)
        val pendingOffers = ShiftPendingActionsStore.readShiftOffersForShift(context, shiftSnapshot.shiftId)
        val pendingCompletedOrders = ShiftPendingActionsStore.readCompletedOrdersForShift(context, shiftSnapshot.shiftId)
        val health = CaptureHealthEvaluator.captureCurrentHealth(context)
        val navigationMode = ShiftStateStore.getNavigationMode(context)
        val bubbleMapsToggleEnabled = ShiftStateStore.isBubbleMapsToggleEnabled(context)
        return GigCompanionBridge.appendNativeBridgeFragment(
            baseUri = baseUri,
            fix = resolvedFix,
            shiftSnapshot = shiftSnapshot,
            backgroundGpsRunning = ShiftLocationService.isTrackingActive,
            quickAction = quickAction,
            pendingCashTips = pendingTips,
            pendingQuickNotes = pendingNotes,
            pendingAcceptedOffers = pendingOffers,
            health = health,
            overlayActive = overlayActive,
            pendingCompletedOrders = pendingCompletedOrders,
            navigationMode = navigationMode,
            bubbleMapsToggleEnabled = bubbleMapsToggleEnabled,
        )
    }
}
