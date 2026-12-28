package app.thegigcompanion.android

import android.content.ActivityNotFoundException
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
import app.thegigcompanion.capture.DropOffSpots
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Minimal Welcome Launch Screen for GigCompanion Android:
 * - Always lands drivers on the clean centered Welcome screen on app open (GigCompanion logo,
 *   local greeting with No Gig-App Login Required note, "Start Driving" CTA, Discord link, and top-right gear icon for native
 *   [CompanionSettingsActivity]) rather than auto-skipping straight into the full TWA/browser view.
 * - In-shift actions from the web cockpit (`Start Shift`, `Pin This Spot`) and notifications
 *   continue routing via [app.thegigcompanion.android.twa.BridgeDispatchActivity] and
 *   [app.thegigcompanion.android.twa.TwaLauncherActivity] without bouncing back here.
 */
class MainActivity : AppCompatActivity() {

    private var noticeShowing = false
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

        // Only skip the simplified launch screen if a caller explicitly requests direct TWA routing
        if (shouldRouteDirectlyToTwa(intent)) {
            routeToTwaAfterNotice()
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
            if (AndroidOnboardingFlow.shouldRunFirstTimeOnboarding(
                    androidOnboardingCompleted = ShiftStateStore.isAndroidOnboardingCompleted(this),
                    welcomeCompleted = ShiftStateStore.isWelcomeCompleted(this),
                )
            ) {
                val onboardingIntent = Intent(this, CompanionSettingsActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    data = Uri.parse(
                        "${GigCompanionBridge.CUSTOM_SCHEME}://${GigCompanionBridge.RERUN_SETUP_HOST}",
                    )
                    putExtra(CompanionSettingsActivity.EXTRA_LAUNCHED_FROM_WELCOME, true)
                }
                startActivity(onboardingIntent)
            } else {
                ShiftStateStore.setWelcomeCompleted(this, true)
                launchTwaShiftTabAndFinish()
            }
        }

        findViewById<MaterialButton>(R.id.btnJoinDiscord).setOnClickListener { openDiscordInvite() }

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
            routeToTwaAfterNotice()
        }
    }

    override fun onResume() {
        super.onResume()
        FloatingQuickMenuManager.markGigCompanionForegrounded()
        renderGreeting()
    }

    /** Drivers who agreed before drop-off spots existed see this once, never during a shift. */
    private fun routeToTwaAfterNotice() {
        if (noticeShowing) return
        if (!DropOffSpots.needsNotice(this)) {
            launchTwaShiftTabAndFinish()
            return
        }
        noticeShowing = true
        fun choose(on: Boolean) {
            DropOffSpots.setOn(this, on)
            launchTwaShiftTabAndFinish()
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.drop_off_spots_notice_title)
            .setMessage(R.string.drop_off_spots_notice_body)
            .setCancelable(false)
            .setPositiveButton(R.string.drop_off_spots_agree) { _, _ -> choose(true) }
            .setNegativeButton(R.string.drop_off_spots_decline) { _, _ -> choose(false) }
            .show()
    }

    private fun openDiscordInvite() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.discord_invite_url))))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.discord_open_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun renderGreeting() {
        val localName = ShiftStateStore.getLocalDisplayName(this)
        tvWelcomeGreeting?.text = WelcomeLaunchRouter.formatWelcomeGreeting(localName)
    }

    private fun shouldRouteDirectlyToTwa(incomingIntent: Intent?): Boolean {
        val forceStay = incomingIntent?.getBooleanExtra(EXTRA_STAY_ON_WELCOME, false) == true
        val explicitDirect = incomingIntent?.getBooleanExtra(EXTRA_DIRECT_TO_TWA, false) == true
        val snapshot = ShiftStateStore.read(this)
        val ctx = WelcomeLaunchContext(
            welcomeCompleted = ShiftStateStore.isWelcomeCompleted(this),
            isShiftActive = snapshot.isActive,
            autoCaptureDisclosureAccepted = ShiftStateStore.isAutoCaptureDisclosureAccepted(this),
            locationGranted = NativeLocationHelper.hasLocationPermission(this),
            accessibilityEnabled = AutoCaptureConsentManager.isAccessibilityServiceEnabled(this),
            notificationListenerEnabled = AutoCaptureConsentManager.isNotificationListenerEnabled(this),
            forceStayOnWelcome = forceStay,
            explicitDirectToTwa = explicitDirect,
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
        const val EXTRA_DIRECT_TO_TWA = "gc_direct_to_twa"
    }
}
