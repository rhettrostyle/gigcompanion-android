package app.thegigcompanion.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.thegigcompanion.android.auto.CarNotificationHelper
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.capture.AutoCaptureConsentManager
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import com.google.android.material.button.MaterialButton

/**
 * Minimal first-run Welcome Screen & fast launcher router for GigCompanion Android:
 * - Returning users who have already completed onboarding/permissions (or have an active shift)
 *   are routed immediately into the full-screen TWA Shift tab (`/`) and this activity finishes
 *   so drivers are never bounced back here during shifts.
 * - First-time drivers see a clean centered Welcome screen (GigCompanion logo, local zero-login
 *   greeting, and a single "Start Driving" CTA) plus a top-right gear icon for native
 *   [CompanionSettingsActivity].
 */
class MainActivity : AppCompatActivity() {

    private var tvWelcomeGreeting: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FloatingQuickMenuManager.markGigCompanionForegrounded()

        // Deep links targeting permissions/setup route directly to CompanionSettingsActivity
        if (forwardSettingsDeepLinkIfNeeded(intent)) {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }

        // Returning users & active shifts bypass the Welcome screen straight into the TWA Shift tab
        if (shouldRouteDirectlyToTwa(intent)) {
            launchTwaShiftTabAndFinish()
            return
        }

        setContentView(R.layout.activity_main)
        applySystemBarInsets(findViewById(R.id.rootContentContainer))

        CarTtsManager.init(this)
        CarNotificationHelper.ensureAlertChannel(this)

        tvWelcomeGreeting = findViewById(R.id.tvWelcomeGreeting)
        val btnStartDriving = findViewById<MaterialButton>(R.id.btnStartDriving)
        val btnCompanionSettings = findViewById<ImageButton>(R.id.btnCompanionSettings)

        renderGreeting()

        btnStartDriving.setOnClickListener {
            ShiftStateStore.setWelcomeCompleted(this, true)
            launchTwaShiftTabAndFinish()
        }

        btnCompanionSettings.setOnClickListener {
            startActivity(Intent(this, CompanionSettingsActivity::class.java))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (forwardSettingsDeepLinkIfNeeded(intent)) {
            finish()
            return
        }
        if (shouldRouteDirectlyToTwa(intent)) {
            launchTwaShiftTabAndFinish()
        }
    }

    override fun onResume() {
        super.onResume()
        FloatingQuickMenuManager.markGigCompanionForegrounded()
        renderGreeting()
    }

    private fun renderGreeting() {
        val localName = ShiftStateStore.getLocalDisplayName(this)
        tvWelcomeGreeting?.text = WelcomeLaunchRouter.formatWelcomeGreeting(localName)
    }

    private fun shouldRouteDirectlyToTwa(incomingIntent: Intent?): Boolean {
        val forceStay = incomingIntent?.getBooleanExtra(EXTRA_STAY_ON_WELCOME, false) == true
        val snapshot = ShiftStateStore.read(this)
        val ctx = WelcomeLaunchContext(
            welcomeCompleted = ShiftStateStore.isWelcomeCompleted(this),
            isShiftActive = snapshot.isActive,
            autoCaptureDisclosureAccepted = ShiftStateStore.isAutoCaptureDisclosureAccepted(this),
            locationGranted = NativeLocationHelper.hasLocationPermission(this),
            accessibilityEnabled = AutoCaptureConsentManager.isAccessibilityServiceEnabled(this),
            notificationListenerEnabled = AutoCaptureConsentManager.isNotificationListenerEnabled(this),
            forceStayOnWelcome = forceStay,
        )
        return WelcomeLaunchRouter.shouldRouteDirectlyToTwa(ctx)
    }

    private fun forwardSettingsDeepLinkIfNeeded(incomingIntent: Intent?): Boolean {
        val data = incomingIntent?.data ?: return false
        val isSettingsLink = GigCompanionBridge.isPermissionsUri(data.scheme, data.host) ||
            GigCompanionBridge.isRerunSetupUri(data.scheme, data.host)
        if (!isSettingsLink) return false
        val settingsIntent = Intent(this, CompanionSettingsActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            this.data = data
            putExtras(incomingIntent)
        }
        startActivity(settingsIntent)
        return true
    }

    private fun launchTwaShiftTabAndFinish() {
        val cachedFix = try {
            NativeLocationHelper.readCachedShiftFix(this)
        } catch (_: Exception) {
            null
        }
        try {
            GigCompanionBridge.openTwa(
                context = this,
                uri = Uri.parse(GigCompanionBridge.PWA_APP_URL),
                nativeFix = cachedFix,
            )
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Unable to launch browser cockpit — check Chrome is enabled",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun applySystemBarInsets(container: View) {
        val baseLeft = container.paddingLeft
        val baseTop = container.paddingTop
        val baseRight = container.paddingRight
        val baseBottom = container.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom + bars.bottom,
            )
            insets
        }
        ViewCompat.requestApplyInsets(container)
    }

    companion object {
        const val EXTRA_STAY_ON_WELCOME = "gc_stay_on_welcome"
    }
}
