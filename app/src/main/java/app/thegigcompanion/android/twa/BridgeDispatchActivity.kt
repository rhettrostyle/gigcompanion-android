package app.thegigcompanion.android.twa

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.trusted.TrustedWebActivityIntentBuilder
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.R
import app.thegigcompanion.android.location.NativeGpsFix
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import com.google.androidbrowserhelper.trusted.SessionStore
import com.google.androidbrowserhelper.trusted.SharedPreferencesTokenStore
import com.google.androidbrowserhelper.trusted.TwaLauncher

/**
 * Translucent, zero-UI trampoline Activity handling `gigcompanion://gc-shift-sync` and
 * `gigcompanion://gc-request-gps` actions dispatched from inside the TWA web cockpit
 * (Start Shift, End Shift, Pin This Spot, GPS refresh, Resume state sync).
 *
 * Why a dedicated dispatcher instead of `LauncherActivity.onNewIntent`:
 * `androidbrowserhelper`'s `LauncherActivity.onRestart()` unconditionally calls `finish()`
 * whenever `mBrowserWasLaunched == true`, which previously tore down in-flight async GPS
 * lookups (`Pin This Spot`) or `Start Shift` syncs and bounced drivers back to `MainActivity`.
 *
 * This dispatcher runs the native service/store work silently, reuses the existing Chrome TWA
 * session (`SessionStore.makeSessionId(taskId)`) to deliver the updated `#gc_shift_*` /
 * `#gc_lat=...` fragment directly back to the web cockpit, and finishes cleanly in `onStop()`
 * without ever launching `MainActivity`.
 */
class BridgeDispatchActivity : Activity() {

    private var twaLauncher: TwaLauncher? = null
    private var browserLaunched = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private val safetyFinishRunnable = Runnable {
        if (!isFinishing && !isDestroyed) {
            finishWithoutAnimation()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)

        ShiftStateStore.setWelcomeCompleted(this, true)
        FloatingQuickMenuManager.markGigCompanionForegrounded()
        mainHandler.postDelayed(safetyFinishRunnable, SAFETY_FINISH_TIMEOUT_MS)

        val data = intent?.data
        if (data == null) {
            finishWithoutAnimation()
            return
        }

        when {
            GigCompanionBridge.isShiftSyncUri(data.scheme, data.host) -> {
                val dispatched = ShiftBridgeActionProcessor.handleShiftSyncUri(this, data)
                val targetUri = ShiftBridgeActionProcessor.buildNativeBridgeUri(
                    context = this,
                    baseUri = Uri.parse(dispatched.returnUrl),
                    nativeFix = null,
                    quickAction = dispatched.quickAction,
                )
                deliverToChromeTwa(targetUri)
            }
            GigCompanionBridge.isGpsRequestUri(data.scheme, data.host) -> {
                val returnUrl = GigCompanionBridge.resolveSafeReturnUrl(
                    data.getQueryParameter("return_url"),
                )
                NativeLocationHelper.fetchFreshOrCachedFix(this) { fix: NativeGpsFix? ->
                    if (isFinishing || isDestroyed) return@fetchFreshOrCachedFix
                    val targetUri = ShiftBridgeActionProcessor.buildNativeBridgeUri(
                        context = this,
                        baseUri = Uri.parse(returnUrl),
                        nativeFix = fix,
                        quickAction = null,
                    )
                    deliverToChromeTwa(targetUri)
                }
            }
            GigCompanionBridge.isDownloadApkUri(data.scheme, data.host) -> {
                val targetUrl = data.getQueryParameter("url")
                GigCompanionBridge.openExternalApkDownload(this, targetUrl)
                finishWithoutAnimation()
            }
            GigCompanionBridge.isNavSettingsUri(data.scheme, data.host) -> {
                val returnUrl = ShiftBridgeActionProcessor.handleNavSettingsUri(this, data)
                val targetUri = ShiftBridgeActionProcessor.buildNativeBridgeUri(
                    context = this,
                    baseUri = Uri.parse(returnUrl),
                    nativeFix = null,
                    quickAction = null,
                )
                deliverToChromeTwa(targetUri)
            }
            else -> finishWithoutAnimation()
        }
    }

    private fun deliverToChromeTwa(targetUri: Uri) {
        if (isFinishing || isDestroyed) return
        val bgColor = ContextCompat.getColor(this, R.color.gc_obsidian_bg)
        val colorParams = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(bgColor)
            .setNavigationBarColor(bgColor)
            .build()

        val additionalOrigins = resources.getStringArray(R.array.additional_trusted_origins).toList()
        val builder = TrustedWebActivityIntentBuilder(targetUri)
            .setDefaultColorSchemeParams(colorParams)
            .setColorSchemeParams(
                androidx.browser.customtabs.CustomTabsIntent.COLOR_SCHEME_DARK,
                colorParams,
            )
            .setAdditionalTrustedOrigins(additionalOrigins)

        val launcher = TwaLauncher(
            this,
            null,
            SessionStore.makeSessionId(taskId),
            SharedPreferencesTokenStore(this),
        )
        twaLauncher = launcher

        try {
            launcher.launch(
                builder,
                CustomTabsCallback(),
                null,
                {
                    browserLaunched = true
                },
                TwaLauncher.CCT_FALLBACK_STRATEGY,
            )
        } catch (_: Exception) {
            GigCompanionBridge.openTwa(this, targetUri)
            finishWithoutAnimation()
        }
    }

    override fun onStop() {
        super.onStop()
        if (browserLaunched && !isFinishing) {
            finishWithoutAnimation()
        }
    }

    override fun onRestart() {
        super.onRestart()
        if (browserLaunched && !isFinishing) {
            finishWithoutAnimation()
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(safetyFinishRunnable)
        twaLauncher?.destroy()
        twaLauncher = null
        super.onDestroy()
    }

    private fun finishWithoutAnimation() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        private const val SAFETY_FINISH_TIMEOUT_MS = 8_000L
    }
}
