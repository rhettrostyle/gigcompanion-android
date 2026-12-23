package app.thegigcompanion.android.twa

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.auto.CarAlertCoordinator
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.NativeGpsFix
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftPendingActionsStore
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.CaptureHealthEvaluator
import com.google.androidbrowserhelper.trusted.LauncherActivity

/**
 * Full-screen Trusted Web Activity (TWA) host wrapping `https://thegigcompanion.app/app`.
 *
 * Supports:
 * 1. Verified full-screen TWA launch with [GigCompanionDelegationService] location delegation.
 * 2. Instant native-to-TWA GPS handoff via local-only `#gc_lat=...&gc_lng=...&gc_acc=...`
 *    URL hash fragment so the web cockpit immediately receives the exact same
 *    `FusedLocationProviderClient` fix used by `MainActivity`'s `Pin This Spot` button.
 * 3. On-demand `gigcompanion://gc-request-gps` custom scheme refresh that fetches a fresh
 *    native GPS fix and resumes the TWA with updated `#gc_lat=...` coordinates.
 */
class TwaLauncherActivity : LauncherActivity() {

    private var pendingNativeFix: NativeGpsFix? = null
    private var pendingReturnUrl: String? = null
    private var pendingQuickAction: String? = null
    private var awaitingNativeGpsFetch: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        if (isShiftSyncIntent(intent)) {
            handleShiftSyncUri(intent?.data)
        }
        awaitingNativeGpsFetch = isGpsRefreshIntent(intent)
        super.onCreate(savedInstanceState)

        if (awaitingNativeGpsFetch) {
            pendingReturnUrl = GigCompanionBridge.resolveSafeReturnUrl(
                intent?.data?.getQueryParameter("return_url"),
            )
            NativeLocationHelper.fetchFreshOrCachedFix(this) { fix ->
                pendingNativeFix = fix
                awaitingNativeGpsFetch = false
                if (!isFinishing && !isDestroyed) {
                    launchTwa()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (isShiftSyncIntent(intent)) {
            handleShiftSyncUri(intent.data)
            if (!isFinishing && !isDestroyed) {
                launchTwa()
            }
            return
        }
        if (isGpsRefreshIntent(intent)) {
            pendingReturnUrl = GigCompanionBridge.resolveSafeReturnUrl(
                intent.data?.getQueryParameter("return_url"),
            )
            NativeLocationHelper.fetchFreshOrCachedFix(this) { fix ->
                pendingNativeFix = fix
                if (!isFinishing && !isDestroyed) {
                    launchTwa()
                }
            }
        }
    }

    override fun shouldLaunchImmediately(): Boolean {
        return !awaitingNativeGpsFetch
    }

    override fun getLaunchingUrl(): Uri {
        val baseUri = resolveBaseLaunchingUrl()
        val nativeFix = pendingNativeFix
            ?: NativeLocationHelper.readCachedShiftFix(this)
        val shiftSnapshot = ShiftStateStore.read(this)
        val extraQuickAction = intent?.getStringExtra(GigCompanionBridge.EXTRA_QUICK_ACTION)
            ?.trim()
            ?.ifBlank { null }
        if (extraQuickAction != null) {
            intent?.removeExtra(GigCompanionBridge.EXTRA_QUICK_ACTION)
        }
        val quickAction = pendingQuickAction ?: extraQuickAction ?: baseUri.getQueryParameter("gc_action")
        pendingQuickAction = null
        val pendingTips = ShiftPendingActionsStore.drainCashTips(this)
        val pendingNotes = ShiftPendingActionsStore.drainQuickNotes(this)
        val pendingOffers = ShiftPendingActionsStore.readShiftOffersForShift(this, shiftSnapshot.shiftId)
        val health = CaptureHealthEvaluator.captureCurrentHealth(this)
        return GigCompanionBridge.appendNativeBridgeFragment(
            baseUri = baseUri,
            fix = nativeFix,
            shiftSnapshot = shiftSnapshot,
            backgroundGpsRunning = ShiftLocationService.isTrackingActive,
            quickAction = quickAction,
            pendingCashTips = pendingTips,
            pendingQuickNotes = pendingNotes,
            pendingAcceptedOffers = pendingOffers,
            health = health,
        )
    }

    private fun resolveBaseLaunchingUrl(): Uri {
        pendingReturnUrl?.let { return Uri.parse(it) }
        val incoming = intent?.data
        if (incoming != null && incoming.scheme == "https") {
            val host = incoming.host?.lowercase()
            if (host == "thegigcompanion.app" || host == "web.thegigcompanion.app") {
                ingestBridgeQueryParams(incoming)
                return incoming
            }
        }
        return Uri.parse(GigCompanionBridge.PWA_APP_URL)
    }

    private fun isGpsRefreshIntent(targetIntent: Intent?): Boolean {
        val data = targetIntent?.data ?: return false
        return GigCompanionBridge.isGpsRequestUri(data.scheme, data.host)
    }

    private fun isShiftSyncIntent(targetIntent: Intent?): Boolean {
        val data = targetIntent?.data ?: return false
        return GigCompanionBridge.isShiftSyncUri(data.scheme, data.host)
    }

    private fun handleShiftSyncUri(uri: Uri?) {
        if (uri == null) return
        pendingReturnUrl = GigCompanionBridge.resolveSafeReturnUrl(
            uri.getQueryParameter("return_url"),
        )
        pendingQuickAction = uri.getQueryParameter("action")?.trim()?.ifBlank { null }
        val state = uri.getQueryParameter("state")?.trim()?.lowercase().orEmpty()
        val platform = uri.getQueryParameter("platform")?.trim().orEmpty().ifEmpty { "Multi-App" }
        val startedAtMs = uri.getQueryParameter("started_at_ms")?.toLongOrNull()
        val earnings = uri.getQueryParameter("earnings")?.toDoubleOrNull()
        val netHr = uri.getQueryParameter("net_hr")?.toDoubleOrNull()
        val orders = uri.getQueryParameter("orders")?.toIntOrNull()
        applyBridgeShiftState(state, platform, startedAtMs)
        if (earnings != null || netHr != null || orders != null) {
            val current = ShiftStateStore.read(this)
            ShiftStateStore.updateCockpitMetrics(
                context = this,
                earningsUsd = earnings ?: current.earningsUsd,
                netPerHourUsd = netHr ?: current.netPerHourUsd,
                acceptedOrders = orders ?: current.acceptedOrders,
            )
        }
    }

    private fun applyBridgeShiftState(
        state: String,
        platform: String,
        startedAtMs: Long? = null,
    ) {
        val hasLocation = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED

        when (state) {
            "start", "dash_now" -> {
                ShiftStateStore.startShift(this, platform)
                if (startedAtMs != null && startedAtMs > 0L) {
                    ShiftStateStore.updateActiveShiftStartTime(this, startedAtMs)
                }
                if (hasLocation) {
                    try {
                        ShiftLocationService.start(this, platform)
                    } catch (_: Exception) {
                        // ShiftStateStore.isActive is already synced even if FGS start is restricted
                    }
                }
            }
            "update_start" -> {
                if (startedAtMs != null && startedAtMs > 0L) {
                    ShiftStateStore.updateActiveShiftStartTime(this, startedAtMs)
                }
            }
            "stop", "end_dash" -> {
                ShiftStateStore.stopShift(this)
                try {
                    ShiftLocationService.stop(this)
                } catch (_: Exception) {
                    // Already stopped
                }
            }
            "query", "sync" -> {
                // Read-only state sync: return authoritative native ShiftStateStore snapshot via fragment
            }
        }
    }

    private fun ingestBridgeQueryParams(uri: Uri) {
        val bridgeState = uri.getQueryParameter("bridge_state")?.trim()?.lowercase().orEmpty()
        if (bridgeState.isNotEmpty()) {
            val bridgePlatform = uri.getQueryParameter("bridge_platform")?.trim().orEmpty().ifEmpty { "Multi-App" }
            applyBridgeShiftState(bridgeState, bridgePlatform)
        }
        val pinAddr = uri.getQueryParameter("sync_pin_addr")?.trim().orEmpty()
        val pinLat = uri.getQueryParameter("sync_pin_lat")?.toDoubleOrNull()
        val pinLng = uri.getQueryParameter("sync_pin_lng")?.toDoubleOrNull()
        if (pinAddr.isNotEmpty() && pinLat != null && pinLng != null &&
            DoorstepPinStore.isValidCoordinate(pinLat, pinLng)
        ) {
            val savedPin = DoorstepPinStore.upsertPin(
                context = this,
                addressKey = pinAddr,
                lat = pinLat,
                lng = pinLng,
                label = uri.getQueryParameter("sync_pin_label"),
                notes = uri.getQueryParameter("sync_pin_notes"),
                platform = uri.getQueryParameter("sync_pin_platform"),
            )
            if (uri.getQueryParameter("announce_pin") == "1") {
                CarAlertCoordinator.announceDoorstepArrival(this, savedPin)
            }
        }

        val offerTitle = uri.getQueryParameter("sync_offer_title")?.trim().orEmpty()
        val offerPayout = uri.getQueryParameter("sync_offer_payout")?.toDoubleOrNull()
        val offerMiles = uri.getQueryParameter("sync_offer_miles")?.toDoubleOrNull()
        val offerNetHr = uri.getQueryParameter("sync_offer_net_hr")?.toDoubleOrNull()
        if (offerTitle.isNotEmpty() && offerPayout != null && offerMiles != null && offerNetHr != null) {
            val offer = ActiveOfferSnapshot(
                title = offerTitle,
                platform = uri.getQueryParameter("sync_offer_platform")?.trim().orEmpty().ifEmpty { "DoorDash" },
                payoutUsd = offerPayout,
                miles = offerMiles,
                netPerHourUsd = offerNetHr,
                gradeLetter = uri.getQueryParameter("sync_offer_grade")?.trim().orEmpty().ifEmpty { "A" },
                notes = uri.getQueryParameter("sync_offer_notes"),
                lat = uri.getQueryParameter("sync_offer_lat")?.toDoubleOrNull(),
                lng = uri.getQueryParameter("sync_offer_lng")?.toDoubleOrNull(),
            )
            ShiftStateStore.setActiveOffer(this, offer)
            CarAlertCoordinator.announceOffer(this, offer)
        }

        val earnings = uri.getQueryParameter("sync_earnings")?.toDoubleOrNull()
        val netHr = uri.getQueryParameter("sync_net_hr")?.toDoubleOrNull()
        val orders = uri.getQueryParameter("sync_orders")?.toIntOrNull() ?: 0
        if (earnings != null || netHr != null) {
            ShiftStateStore.updateCockpitMetrics(
                context = this,
                earningsUsd = earnings ?: 0.0,
                netPerHourUsd = netHr ?: 0.0,
                acceptedOrders = orders,
            )
        }
    }
}
