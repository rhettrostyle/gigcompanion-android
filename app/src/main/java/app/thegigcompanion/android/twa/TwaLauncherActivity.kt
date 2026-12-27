package app.thegigcompanion.android.twa

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.trusted.TrustedWebActivityIntentBuilder
import app.thegigcompanion.android.auto.CarAlertCoordinator
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.NativeGpsFix
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import com.google.androidbrowserhelper.trusted.LauncherActivity
import com.google.androidbrowserhelper.trusted.SessionStore
import com.google.androidbrowserhelper.trusted.SharedPreferencesTokenStore
import com.google.androidbrowserhelper.trusted.TwaLauncher
import com.google.androidbrowserhelper.trusted.splashscreens.SplashScreenStrategy

/**
 * Full-screen Trusted Web Activity (TWA) host wrapping `https://thegigcompanion.app/` (Shift tab).
 *
 * Supports:
 * 1. Verified full-screen TWA launch with [GigCompanionDelegationService] location delegation.
 * 2. Instant native-to-TWA GPS & Shift state handoff via local-only `#gc_lat=...&gc_shift_*=...`
 *    URL hash fragment so the web cockpit stays synced with [ShiftStateStore] &
 *    [app.thegigcompanion.android.location.ShiftLocationService].
 * 3. In-shift `gigcompanion://gc-shift-sync` and `gigcompanion://gc-request-gps` actions are
 *    handled directly by [BridgeDispatchActivity] so drivers stay inside the TWA without
 *    bouncing back to `MainActivity`.
 */
class TwaLauncherActivity : LauncherActivity() {

    private var pendingNativeFix: NativeGpsFix? = null
    private var pendingReturnUrl: String? = null
    private var pendingQuickAction: String? = null
    private var awaitingNativeGpsFetch: Boolean = false
    private var handledExternalDownload: Boolean = false
    private var browserLaunched: Boolean = false
    private var lastQuickAction: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val launchTimeout = Runnable { recoverStuckLaunch() }

    override fun onCreate(savedInstanceState: Bundle?) {
        val incomingUrl = intent?.dataString
        if (GigCompanionBridge.isExternalDownloadUrl(incomingUrl)) {
            handledExternalDownload = true
            super.onCreate(savedInstanceState)
            GigCompanionBridge.openExternalApkDownload(this, incomingUrl)
            finish()
            return
        }

        FloatingQuickMenuManager.markGigCompanionForegrounded()
        ShiftStateStore.setWelcomeCompleted(this, true)
        if (isShiftSyncIntent(intent)) {
            val dispatched = ShiftBridgeActionProcessor.handleShiftSyncUri(this, intent?.data)
            pendingReturnUrl = dispatched.returnUrl
            pendingQuickAction = dispatched.quickAction
        }
        awaitingNativeGpsFetch = isGpsRefreshIntent(intent)
        // Before launching, so the first URL already says the floating button is showing. A second
        // sync launch right after this one would race it.
        showFloatingButtonIfOnShift()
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
        val incomingUrl = intent.dataString
        if (GigCompanionBridge.isExternalDownloadUrl(incomingUrl)) {
            GigCompanionBridge.openExternalApkDownload(this, incomingUrl)
            return
        }
        // This instance has already used up its one launch, so it would stay blank (or close itself).
        // Hand the request to a clean one.
        restartFresh(intent, attempt = 0)
    }

    override fun onStart() {
        super.onStart()
        mainHandler.removeCallbacks(launchTimeout)
        if (!browserLaunched && !isFinishing) {
            mainHandler.postDelayed(launchTimeout, TwaLaunchRecovery.LAUNCH_TIMEOUT_MS)
        }
    }

    override fun onStop() {
        super.onStop()
        mainHandler.removeCallbacks(launchTimeout)
        // Chrome is on screen now. Leaving this empty screen underneath is what the shortcut button
        // could land on later.
        if (browserLaunched && !isFinishing) finish()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(launchTimeout)
        super.onDestroy()
    }

    override fun createTwaLauncher(): TwaLauncher = object : TwaLauncher(
        this,
        null,
        SessionStore.makeSessionId(taskId),
        SharedPreferencesTokenStore(this),
    ) {
        override fun launch(
            twaBuilder: TrustedWebActivityIntentBuilder,
            customTabsCallback: CustomTabsCallback,
            splashScreenStrategy: SplashScreenStrategy?,
            completionCallback: Runnable?,
            fallbackStrategy: FallbackStrategy,
        ) {
            super.launch(
                twaBuilder,
                customTabsCallback,
                splashScreenStrategy,
                {
                    onBrowserLaunched()
                    completionCallback?.run()
                },
                fallbackStrategy,
            )
        }
    }

    private fun onBrowserLaunched() {
        browserLaunched = true
        mainHandler.removeCallbacks(launchTimeout)
    }

    private fun recoverStuckLaunch() {
        if (browserLaunched || isFinishing || isDestroyed) return
        if (awaitingNativeGpsFetch) {
            // Still waiting on GPS, which has its own time limit, so Chrome has not been asked yet.
            mainHandler.postDelayed(launchTimeout, TwaLaunchRecovery.LAUNCH_TIMEOUT_MS)
            return
        }
        val attempt = intent?.getIntExtra(EXTRA_LAUNCH_ATTEMPT, 0) ?: 0
        when (TwaLaunchRecovery.afterTimeout(attempt)) {
            TwaLaunchRecovery.RETRY -> restartFresh(intent, attempt + 1)
            TwaLaunchRecovery.BROWSER_TAB -> openInBrowser(getLaunchingUrl())
        }
    }

    private fun restartFresh(source: Intent?, attempt: Int) {
        val next = Intent(source ?: Intent()).apply {
            setClass(this@TwaLauncherActivity, TwaLauncherActivity::class.java)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
            if (data == null) data = Uri.parse(GigCompanionBridge.PWA_APP_URL)
            putExtra(EXTRA_LAUNCH_ATTEMPT, attempt)
            if (attempt > 0) lastQuickAction?.let { putExtra(GigCompanionBridge.EXTRA_QUICK_ACTION, it) }
        }
        finish()
        startActivity(next)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    override fun onResume() {
        super.onResume()
        FloatingQuickMenuManager.markGigCompanionForegrounded()
    }

    private fun showFloatingButtonIfOnShift() {
        if (!ShiftStateStore.read(this).isActive) return
        try {
            FloatingQuickMenuManager.show(this, isShiftActive = true)
        } catch (_: Exception) {
            // Optional overlay; web bubble remains visible when gc_overlay_active=0
        }
    }

    override fun shouldLaunchImmediately(): Boolean {
        return !awaitingNativeGpsFetch && !handledExternalDownload
    }

    override fun launchTwa() {
        try {
            super.launchTwa()
        } catch (_: Exception) {
            // Graceful fallback if no Custom Tabs / TWA provider is available on device
            val fallbackUri = try {
                getLaunchingUrl()
            } catch (_: Exception) {
                Uri.parse(GigCompanionBridge.PWA_APP_URL)
            }
            openInBrowser(fallbackUri)
        }
    }

    private fun openInBrowser(url: Uri) {
        val browserIntent = Intent(Intent.ACTION_VIEW, url).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val resolved = packageManager
            .queryIntentActivities(browserIntent, 0)
            .firstOrNull { it.activityInfo?.packageName != packageName }
        if (resolved != null) {
            browserIntent.setPackage(resolved.activityInfo.packageName)
            try {
                startActivity(browserIntent)
                onBrowserLaunched()
                finish()
                return
            } catch (_: Exception) {
                // Fall through to toast
            }
        }
        Toast.makeText(
            this,
            "Please enable Chrome or a web browser to open GigCompanion",
            Toast.LENGTH_LONG,
        ).show()
        finish()
    }

    override fun getLaunchingUrl(): Uri {
        val baseUri = resolveBaseLaunchingUrl()
        val extraQuickAction = intent?.getStringExtra(GigCompanionBridge.EXTRA_QUICK_ACTION)
            ?.trim()
            ?.ifBlank { null }
        if (extraQuickAction != null) {
            intent?.removeExtra(GigCompanionBridge.EXTRA_QUICK_ACTION)
        }
        val quickAction = pendingQuickAction ?: extraQuickAction ?: baseUri.getQueryParameter("gc_action")
        pendingQuickAction = null
        lastQuickAction = quickAction
        return ShiftBridgeActionProcessor.buildNativeBridgeUri(
            context = this,
            baseUri = baseUri,
            nativeFix = pendingNativeFix,
            quickAction = quickAction,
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

    private fun ingestBridgeQueryParams(uri: Uri) {
        val bridgeState = uri.getQueryParameter("bridge_state")?.trim()?.lowercase().orEmpty()
        if (bridgeState.isNotEmpty()) {
            val bridgePlatform = uri.getQueryParameter("bridge_platform")?.trim().orEmpty().ifEmpty { "Multi-App" }
            ShiftBridgeActionProcessor.applyShiftState(this, bridgeState, bridgePlatform)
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

    private companion object {
        const val EXTRA_LAUNCH_ATTEMPT = "gc_launch_attempt"
    }
}
