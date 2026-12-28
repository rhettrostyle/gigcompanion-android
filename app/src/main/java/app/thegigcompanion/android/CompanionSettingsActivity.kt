package app.thegigcompanion.android

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.text.HtmlCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.thegigcompanion.android.auto.AutoCompanionHelper
import app.thegigcompanion.android.auto.CarAlertCoordinator
import app.thegigcompanion.android.auto.CarNotificationHelper
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.SharedNotes
import app.thegigcompanion.android.feedback.AttachmentReadResult
import app.thegigcompanion.android.feedback.FeedbackAttachment
import app.thegigcompanion.android.feedback.FeedbackClient
import app.thegigcompanion.android.feedback.FeedbackMetadata
import app.thegigcompanion.android.feedback.FeedbackSubmitResult
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.android.update.BetaApkDownloadResult
import app.thegigcompanion.android.update.BetaManifestFetchResult
import app.thegigcompanion.android.update.BetaReleaseManifest
import app.thegigcompanion.android.update.BetaUpdateClient
import app.thegigcompanion.android.update.BetaUpdateStatus
import app.thegigcompanion.capture.AutoCaptureConsentManager
import app.thegigcompanion.capture.DropOffSpots
import app.thegigcompanion.capture.AutoCaptureDiagnostics
import app.thegigcompanion.capture.BrokenHealthGate
import app.thegigcompanion.capture.CaptureHealthEvaluator
import app.thegigcompanion.capture.stackpilot.DriverSharing
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import app.thegigcompanion.permissions.FeaturePermissionRegistry
import app.thegigcompanion.permissions.FeaturePermissionSpec
import app.thegigcompanion.permissions.OnboardingStepOutcome
import app.thegigcompanion.permissions.PermissionSetupSession
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Dedicated native Companion Settings screen housing all Android-only controls:
 * - Auto-Capture & Permissions (`FeaturePermissionRegistry` + Prominent Disclosure + live ON/OFF)
 * - Opt-in "Prompt to start shift when a gig app opens" toggle (default OFF)
 * - Vehicle Preset (`Gas Car`, `Hybrid`, `EV`, `Scooter`)
 * - Voice & Android Auto controls + gated `Advanced / Debug` mode
 * - Optional local-only greeting name (no gig-app login required) & native Photo Picker feedback dialog
 *
 * Also handles `gigcompanion://gc-permissions` and `gigcompanion://gc-rerun-setup` deep links
 * directly from the TWA without ever launching [MainActivity].
 */
class CompanionSettingsActivity : AppCompatActivity() {

    private lateinit var settingsScrollView: ScrollView
    private lateinit var cardAutoCapturePermissions: View
    private lateinit var tvVehiclePresetSummary: TextView
    private lateinit var tvPermissionSummary: TextView
    private lateinit var btnPresetGas: MaterialButton
    private lateinit var btnPresetHybrid: MaterialButton
    private lateinit var btnPresetEv: MaterialButton
    private lateinit var btnPresetScooter: MaterialButton
    private lateinit var btnToggleTts: MaterialButton
    private lateinit var btnTestVoiceBanner: MaterialButton
    private lateinit var btnSendFeedback: MaterialButton
    private lateinit var btnRerunInitialSetup: MaterialButton
    private lateinit var btnRerunNativeSetup: MaterialButton
    private lateinit var switchAdvancedDebug: MaterialSwitch
    private lateinit var switchPromptOnGigAppOpen: MaterialSwitch
    private lateinit var switchAutoSavePrivatePin: MaterialSwitch
    private lateinit var switchDropOffSpots: MaterialSwitch
    private lateinit var switchOfferTts: MaterialSwitch
    private lateinit var switchRecordableOfferTts: MaterialSwitch
    private lateinit var switchCarCustomerDetails: MaterialSwitch
    private lateinit var switchPinApproachTts: MaterialSwitch
    private lateinit var etLocalDisplayName: EditText
    private lateinit var btnSaveDisplayName: MaterialButton
    private lateinit var rowPermLocation: View
    private lateinit var rowPermAccessibility: View
    private lateinit var rowPermNotificationListener: View
    private lateinit var rowPermOverlayFallback: View
    private lateinit var tvPermLocationStatus: TextView
    private lateinit var tvPermAccessibilityStatus: TextView
    private lateinit var tvPermNotificationListenerStatus: TextView
    private lateinit var tvPermOverlayFallbackStatus: TextView
    private lateinit var dynamicExtraPermissionsContainer: LinearLayout
    private lateinit var autoCaptureDiagnosticsContainer: View
    private lateinit var tvAutoCaptureDiagnosticsToggle: TextView
    private lateinit var tvAutoCaptureDiagnosticsBody: TextView
    private lateinit var cardBetaUpdates: View
    private lateinit var tvBetaUpdateStatus: TextView
    private lateinit var tvBetaUpdateNotes: TextView
    private lateinit var btnBetaUpdateAction: MaterialButton
    private lateinit var switchBubbleMapsToggle: MaterialSwitch
    private lateinit var switchMapsCard: MaterialSwitch
    private lateinit var switchStackPilot: MaterialSwitch
    private lateinit var switchStoreWaits: MaterialSwitch
    private lateinit var switchSharedNotes: MaterialSwitch

    private var diagnosticsExpanded = false
    private var nativeSetupDialog: AlertDialog? = null
    private var activeSetupSession: PermissionSetupSession? = null
    private var activeOnboardingSession: AndroidOnboardingSession? = null
    private var awaitingSettingsReturnForSetup = false
    private var awaitingSettingsReturnForOnboarding = false
    private var awaitingDirectGateReturn = false
    private var launchedFromWelcome = false
    private var pendingReturnUrl: String? = null
    private var availableBetaManifest: BetaReleaseManifest? = null
    private var pendingInstallAfterPermission: BetaReleaseManifest? = null
    private var betaUpdateBusy = false

    private val feedbackExecutor = Executors.newSingleThreadExecutor()
    private val betaUpdateExecutor = Executors.newSingleThreadExecutor()
    private var activeFeedbackAttachment: FeedbackAttachment? = null
    private var activeFeedbackAttachmentCallback: ((AttachmentReadResult?) -> Unit)? = null

    private val feedbackPhotoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        feedbackExecutor.execute {
            val result = FeedbackClient.readAttachmentFromUri(applicationContext, uri)
            runOnUiThread {
                if (result is AttachmentReadResult.Valid) {
                    activeFeedbackAttachment = result.attachment
                }
                activeFeedbackAttachmentCallback?.invoke(result)
            }
        }
    }

    private val shiftPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread {
            renderVehiclePresets()
            renderNavigationControls()
            renderDebugAndVoiceControls()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        renderDebugAndVoiceControls()
        dispatchTestVoiceAndBanner(notifyDenied = !granted)
    }

    private val setupRuntimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        renderDebugAndVoiceControls()
        renderAutoCapturePermissionStatus()
        if (activeSetupSession != null) {
            advanceSetupSessionAndShowNext()
        } else if (activeOnboardingSession != null) {
            advanceOnboardingFlowAndShowNext()
        } else if (awaitingDirectGateReturn) {
            awaitingDirectGateReturn = false
            returnToTwaWithFreshHealthIfPending()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_companion_settings)

        applySystemBarInsets(findViewById(R.id.settingsContentContainer))

        settingsScrollView = findViewById(R.id.settingsScrollView)
        cardAutoCapturePermissions = findViewById(R.id.cardAutoCapturePermissions)
        tvVehiclePresetSummary = findViewById(R.id.tvVehiclePresetSummary)
        tvPermissionSummary = findViewById(R.id.tvPermissionSummary)
        btnPresetGas = findViewById(R.id.btnPresetGas)
        btnPresetHybrid = findViewById(R.id.btnPresetHybrid)
        btnPresetEv = findViewById(R.id.btnPresetEv)
        btnPresetScooter = findViewById(R.id.btnPresetScooter)
        btnToggleTts = findViewById(R.id.btnToggleTts)
        btnTestVoiceBanner = findViewById(R.id.btnTestVoiceBanner)
        btnSendFeedback = findViewById(R.id.btnSendFeedback)
        btnRerunInitialSetup = findViewById(R.id.btnRerunInitialSetup)
        btnRerunNativeSetup = findViewById(R.id.btnRerunNativeSetup)
        switchAdvancedDebug = findViewById(R.id.switchAdvancedDebug)
        switchPromptOnGigAppOpen = findViewById(R.id.switchPromptOnGigAppOpen)
        switchAutoSavePrivatePin = findViewById(R.id.switchAutoSavePrivatePin)
        switchDropOffSpots = findViewById(R.id.switchDropOffSpots)
        switchOfferTts = findViewById(R.id.switchOfferTts)
        switchRecordableOfferTts = findViewById(R.id.switchRecordableOfferTts)
        switchCarCustomerDetails = findViewById(R.id.switchCarCustomerDetails)
        switchPinApproachTts = findViewById(R.id.switchPinApproachTts)
        etLocalDisplayName = findViewById(R.id.etLocalDisplayName)
        btnSaveDisplayName = findViewById(R.id.btnSaveDisplayName)
        rowPermLocation = findViewById(R.id.rowPermLocation)
        rowPermAccessibility = findViewById(R.id.rowPermAccessibility)
        rowPermNotificationListener = findViewById(R.id.rowPermNotificationListener)
        rowPermOverlayFallback = findViewById(R.id.rowPermOverlayFallback)
        tvPermLocationStatus = findViewById(R.id.tvPermLocationStatus)
        tvPermAccessibilityStatus = findViewById(R.id.tvPermAccessibilityStatus)
        tvPermNotificationListenerStatus = findViewById(R.id.tvPermNotificationListenerStatus)
        tvPermOverlayFallbackStatus = findViewById(R.id.tvPermOverlayFallbackStatus)
        dynamicExtraPermissionsContainer = findViewById(R.id.dynamicExtraPermissionsContainer)
        autoCaptureDiagnosticsContainer = findViewById(R.id.autoCaptureDiagnosticsContainer)
        tvAutoCaptureDiagnosticsToggle = findViewById(R.id.tvAutoCaptureDiagnosticsToggle)
        tvAutoCaptureDiagnosticsBody = findViewById(R.id.tvAutoCaptureDiagnosticsBody)
        cardBetaUpdates = findViewById(R.id.cardBetaUpdates)
        tvBetaUpdateStatus = findViewById(R.id.tvBetaUpdateStatus)
        tvBetaUpdateNotes = findViewById(R.id.tvBetaUpdateNotes)
        btnBetaUpdateAction = findViewById(R.id.btnBetaUpdateAction)
        switchBubbleMapsToggle = findViewById(R.id.switchBubbleMapsToggle)
        switchMapsCard = findViewById(R.id.switchMapsCard)
        switchStackPilot = findViewById(R.id.switchStackPilot)
        switchStoreWaits = findViewById(R.id.switchStoreWaits)
        switchSharedNotes = findViewById(R.id.switchSharedNotes)
        if (!DriverSharing.isOn) findViewById<View>(R.id.groupDriverSharing).visibility = View.GONE
        if (!BuildConfig.PRO_STACK_PILOT_ENABLED) {
            switchStackPilot.visibility = View.GONE
            findViewById<View>(R.id.tvStackPilotNote).visibility = View.GONE
        }

        if (BuildConfig.ENABLE_BETA_UPDATER) {
            cardBetaUpdates.visibility = View.VISIBLE
            tvBetaUpdateStatus.text =
                "Installed: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})"
            btnBetaUpdateAction.setOnClickListener {
                if (betaUpdateBusy) return@setOnClickListener
                val manifest = availableBetaManifest
                if (manifest != null && manifest.build > BuildConfig.VERSION_CODE) {
                    startBetaApkDownloadAndInstall(manifest)
                } else {
                    checkForBetaUpdate()
                }
            }
        } else {
            cardBetaUpdates.visibility = View.GONE
        }

        CarTtsManager.init(this)
        CarNotificationHelper.ensureAlertChannel(this)

        findViewById<ImageButton>(R.id.btnSettingsBack).setOnClickListener {
            finish()
        }

        etLocalDisplayName.setText(ShiftStateStore.getLocalDisplayName(this).orEmpty())
        btnSaveDisplayName.setOnClickListener {
            val saved = ShiftStateStore.setLocalDisplayName(this, etLocalDisplayName.text?.toString())
            etLocalDisplayName.setText(saved.orEmpty())
            Toast.makeText(
                this,
                if (saved != null) "Greeting set to Welcome, $saved" else "Greeting reset to Welcome",
                Toast.LENGTH_SHORT,
            ).show()
        }

        btnPresetGas.setOnClickListener { selectVehiclePreset(SimpleVehiclePreset.GAS_CAR) }
        btnPresetHybrid.setOnClickListener { selectVehiclePreset(SimpleVehiclePreset.HYBRID) }
        btnPresetEv.setOnClickListener { selectVehiclePreset(SimpleVehiclePreset.EV) }
        btnPresetScooter.setOnClickListener { selectVehiclePreset(SimpleVehiclePreset.SCOOTER) }

        btnToggleTts.setOnClickListener {
            val enabled = ShiftStateStore.toggleTtsEnabled(this)
            if (!enabled) CarTtsManager.stop()
            renderDebugAndVoiceControls()
            Toast.makeText(
                this,
                if (enabled) "Voice alerts on" else "Voice alerts muted",
                Toast.LENGTH_SHORT,
            ).show()
        }

        btnTestVoiceBanner.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                dispatchTestVoiceAndBanner(notifyDenied = false)
            }
        }

        btnSendFeedback.setOnClickListener {
            showFeedbackDialog()
        }

        btnRerunInitialSetup.setOnClickListener {
            startRerunInitialSetup()
        }
        btnRerunNativeSetup.setOnClickListener {
            startNativeSetup()
        }

        rowPermLocation.setOnClickListener {
            FeaturePermissionRegistry.findById(FeaturePermissionRegistry.ID_LOCATION)?.let {
                handleRegistryPermissionTap(it)
            }
        }
        rowPermAccessibility.setOnClickListener {
            FeaturePermissionRegistry.findById(FeaturePermissionRegistry.ID_ACCESSIBILITY)?.let {
                handleRegistryPermissionTap(it)
            }
        }
        rowPermNotificationListener.setOnClickListener {
            FeaturePermissionRegistry.findById(FeaturePermissionRegistry.ID_NOTIFICATION_LISTENER)?.let {
                handleRegistryPermissionTap(it)
            }
        }
        rowPermOverlayFallback.setOnClickListener {
            FeaturePermissionRegistry.findById(FeaturePermissionRegistry.ID_OVERLAY_FALLBACK)?.let {
                handleRegistryPermissionTap(it)
            }
        }
        tvAutoCaptureDiagnosticsToggle.setOnClickListener {
            diagnosticsExpanded = !diagnosticsExpanded
            renderAutoCaptureDiagnostics()
        }

        switchAdvancedDebug.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isAdvancedDebugMode(this) != isChecked) {
                ShiftStateStore.setAdvancedDebugMode(this, isChecked)
                renderDebugAndVoiceControls()
                renderAutoCaptureDiagnostics()
            }
        }

        switchRecordableOfferTts.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isRecordableOfferTtsEnabled(this) != isChecked) {
                ShiftStateStore.setRecordableOfferTtsEnabled(this, isChecked)
                // Said out loud so the driver can check a test recording without waiting for an offer
                if (isChecked) {
                    CarTtsManager.speak(
                        this,
                        getString(R.string.recordable_offer_tts_sample),
                        ignoreUserToggle = true,
                        isOffer = true,
                    )
                }
            }
        }
        switchOfferTts.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isOfferTtsEnabled(this) != isChecked) {
                ShiftStateStore.setOfferTtsEnabled(this, isChecked)
                if (!isChecked) CarTtsManager.stop()
            }
        }

        switchCarCustomerDetails.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isCarCustomerDetailsEnabled(this) != isChecked) {
                ShiftStateStore.setCarCustomerDetailsEnabled(this, isChecked)
            }
        }

        switchPinApproachTts.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isPinApproachTtsEnabled(this) != isChecked) {
                ShiftStateStore.setPinApproachTtsEnabled(this, isChecked)
                if (!isChecked) CarTtsManager.stop()
                Toast.makeText(
                    this,
                    if (isChecked) "Pin approach read-out enabled" else "Pin approach read-out off",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        switchPromptOnGigAppOpen.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isPromptShiftOnGigAppOpenEnabled(this) != isChecked) {
                ShiftStateStore.setPromptShiftOnGigAppOpenEnabled(this, isChecked)
                if (isChecked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
                ) {
                    setupRuntimePermissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                }
                Toast.makeText(
                    this,
                    if (isChecked) "Shift launch prompt enabled" else "Shift launch prompt off",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        switchDropOffSpots.setOnCheckedChangeListener { _, isChecked ->
            if (DropOffSpots.isOn(this) != isChecked) DropOffSpots.setOn(this, isChecked)
        }
        switchAutoSavePrivatePin.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isAutoSavePrivatePinOnDropOffEnabled(this) != isChecked) {
                ShiftStateStore.setAutoSavePrivatePinOnDropOffEnabled(this, isChecked)
                Toast.makeText(
                    this,
                    if (isChecked) {
                        "Auto-save private pin on drop-off enabled"
                    } else {
                        "Auto-save private pin on drop-off off"
                    },
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        switchStackPilot.setOnCheckedChangeListener { _, isChecked ->
            ShiftStateStore.setStackPilotEnabled(this, isChecked)
        }
        switchStoreWaits.setOnCheckedChangeListener { _, isChecked ->
            ShiftStateStore.setStoreWaitSharingEnabled(this, isChecked)
        }
        switchSharedNotes.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isNoteSharingEnabled(this) != isChecked) {
                ShiftStateStore.setNoteSharingEnabled(this, isChecked)
                if (!isChecked) SharedNotes.removeAll(this)
            }
        }
        switchMapsCard.setOnCheckedChangeListener { _, isChecked ->
            ShiftStateStore.setMapsCardEnabled(this, isChecked)
        }
        switchBubbleMapsToggle.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isBubbleMapsToggleEnabled(this) != isChecked) {
                ShiftStateStore.setBubbleMapsToggleEnabled(this, isChecked)
                FloatingQuickMenuManager.refreshFloatingButtonIcon()
                Toast.makeText(
                    this,
                    if (isChecked) {
                        "Floating bubble Google Maps toggle on"
                    } else {
                        "Floating bubble Google Maps toggle off"
                    },
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        handleDeepLinkIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLinkIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        ShiftStateStore.registerListener(this, shiftPrefListener)
        renderVehiclePresets()
        renderNavigationControls()
        renderDebugAndVoiceControls()
        renderAutoCapturePermissionStatus()
    }

    override fun onResume() {
        super.onResume()
        FloatingQuickMenuManager.markGigCompanionForegrounded()
        renderAutoCapturePermissionStatus()
        renderNavigationControls()
        if (awaitingSettingsReturnForSetup && activeSetupSession != null) {
            awaitingSettingsReturnForSetup = false
            advanceSetupSessionAndShowNext()
        } else if (awaitingSettingsReturnForOnboarding && activeOnboardingSession != null) {
            awaitingSettingsReturnForOnboarding = false
            val session = activeOnboardingSession
            if (session?.currentStep == AndroidOnboardingStep.RESTRICTED_SETTINGS) {
                val accessibilityEnabled = AutoCaptureConsentManager.isAccessibilityServiceEnabled(this)
                val visitedUnlock = ShiftStateStore.hasVisitedAccessibilityForUnlock(this)
                when (
                    AndroidOnboardingFlow.resolveRestrictedSettingsResumeAction(
                        isAccessibilityEnabled = accessibilityEnabled,
                        hasVisitedAccessibilityForUnlock = visitedUnlock,
                    )
                ) {
                    RestrictedSettingsResumeAction.AUTO_ADVANCE -> {
                        advanceOnboardingFlowAndShowNext()
                    }
                    RestrictedSettingsResumeAction.HIGHLIGHT_APP_INFO_BUTTON,
                    RestrictedSettingsResumeAction.SHOW_INITIAL_STATE -> {
                        activeOnboardingSession = if (visitedUnlock) {
                            session.markVisitedAccessibilityForUnlock()
                        } else {
                            session
                        }
                        showCurrentOnboardingStep()
                    }
                }
            } else {
                advanceOnboardingFlowAndShowNext()
            }
        } else if (awaitingDirectGateReturn) {
            awaitingDirectGateReturn = false
            returnToTwaWithFreshHealthIfPending()
        } else if (BuildConfig.ENABLE_BETA_UPDATER && pendingInstallAfterPermission != null) {
            val pending = pendingInstallAfterPermission
            pendingInstallAfterPermission = null
            if (pending != null &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls())
            ) {
                startBetaApkDownloadAndInstall(pending)
            }
        }
    }

    private fun checkForBetaUpdate() {
        if (!BuildConfig.ENABLE_BETA_UPDATER || betaUpdateBusy) return
        betaUpdateBusy = true
        btnBetaUpdateAction.isEnabled = false
        btnBetaUpdateAction.text = getString(R.string.beta_update_checking)
        tvBetaUpdateStatus.text = getString(R.string.beta_update_checking)
        tvBetaUpdateNotes.visibility = View.GONE

        betaUpdateExecutor.execute {
            val fetchResult = BetaUpdateClient.fetchLatestManifest()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                betaUpdateBusy = false
                btnBetaUpdateAction.isEnabled = true

                when (fetchResult) {
                    is BetaManifestFetchResult.Success -> {
                        val manifest = fetchResult.manifest
                        when (BetaUpdateClient.evaluateUpdateStatus(manifest, BuildConfig.VERSION_CODE)) {
                            is BetaUpdateStatus.UpToDate -> {
                                availableBetaManifest = null
                                tvBetaUpdateStatus.text = "Up to date (Build ${BuildConfig.VERSION_CODE})"
                                tvBetaUpdateNotes.visibility = View.GONE
                                btnBetaUpdateAction.text = getString(R.string.cta_check_beta_update)
                            }
                            is BetaUpdateStatus.UpdateAvailable -> {
                                availableBetaManifest = manifest
                                tvBetaUpdateStatus.text =
                                    "Update available: ${manifest.versionName} (Installed: Build ${BuildConfig.VERSION_CODE})"
                                if (manifest.notes.isNotBlank()) {
                                    tvBetaUpdateNotes.text = manifest.notes
                                    tvBetaUpdateNotes.visibility = View.VISIBLE
                                } else {
                                    tvBetaUpdateNotes.visibility = View.GONE
                                }
                                btnBetaUpdateAction.text = "Download & Install Build ${manifest.build}"
                            }
                        }
                    }
                    is BetaManifestFetchResult.Error -> {
                        availableBetaManifest = null
                        tvBetaUpdateStatus.text = fetchResult.message
                        tvBetaUpdateNotes.visibility = View.GONE
                        btnBetaUpdateAction.text = getString(R.string.cta_check_beta_update)
                    }
                }
            }
        }
    }

    private fun startBetaApkDownloadAndInstall(manifest: BetaReleaseManifest) {
        if (!BuildConfig.ENABLE_BETA_UPDATER || betaUpdateBusy) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingInstallAfterPermission = manifest
            Toast.makeText(
                this,
                getString(R.string.beta_update_allow_unknown_sources),
                Toast.LENGTH_LONG,
            ).show()
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:$packageName"),
                    ),
                )
            } catch (_: Exception) {
                pendingInstallAfterPermission = null
                openBetaDownloadFallbackInBrowser(manifest.apkUrl)
            }
            return
        }

        betaUpdateBusy = true
        btnBetaUpdateAction.isEnabled = false
        btnBetaUpdateAction.text = "Downloading Build ${manifest.build}..."
        tvBetaUpdateStatus.text = "Downloading ${manifest.versionName}..."

        betaUpdateExecutor.execute {
            val downloadResult = BetaUpdateClient.downloadApkToCache(
                context = applicationContext,
                manifest = manifest,
                onProgress = { pct ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            btnBetaUpdateAction.text = "Downloading Build ${manifest.build}... $pct%"
                        }
                    }
                },
            )
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                betaUpdateBusy = false
                btnBetaUpdateAction.isEnabled = true

                when (downloadResult) {
                    is BetaApkDownloadResult.Success -> {
                        tvBetaUpdateStatus.text = "Opening installer for Build ${manifest.build}..."
                        btnBetaUpdateAction.text = "Download & Install Build ${manifest.build}"
                        try {
                            val installIntent = BetaUpdateClient.buildInstallIntent(
                                context = this,
                                apkFile = downloadResult.apkFile,
                            )
                            startActivity(installIntent)
                        } catch (_: Exception) {
                            tvBetaUpdateStatus.text = "Could not launch installer — opening /download in browser."
                            openBetaDownloadFallbackInBrowser(manifest.apkUrl)
                        }
                    }
                    is BetaApkDownloadResult.Error -> {
                        tvBetaUpdateStatus.text = downloadResult.message
                        btnBetaUpdateAction.text = "Download & Install Build ${manifest.build}"
                        Toast.makeText(this, downloadResult.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun openBetaDownloadFallbackInBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(this, "Open $url in your browser to update.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        nativeSetupDialog?.dismiss()
        super.onDestroy()
    }

    override fun onStop() {
        ShiftStateStore.unregisterListener(this, shiftPrefListener)
        super.onStop()
    }

    private fun selectVehiclePreset(preset: SimpleVehiclePreset) {
        ShiftStateStore.setVehiclePreset(this, preset)
        renderVehiclePresets()
        Toast.makeText(
            this,
            "${preset.displayName} selected · \$0.76/mi IRS rate active",
            Toast.LENGTH_SHORT,
        ).show()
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

    private fun dispatchTestVoiceAndBanner(notifyDenied: Boolean) {
        val snapshot = ShiftStateStore.read(this)
        val anchorLat = snapshot.lastLat ?: AutoCompanionHelper.DEFAULT_ANCHOR_LAT
        val anchorLng = snapshot.lastLng ?: AutoCompanionHelper.DEFAULT_ANCHOR_LNG
        val sampleOffer = snapshot.activeOffer ?: ActiveOfferSnapshot(
            title = "Dining Corridor",
            platform = snapshot.platform,
            payoutUsd = 26.50,
            miles = 4.6,
            netPerHourUsd = 86.0,
            gradeLetter = "S",
            notes = "Test voice & heads-up banner",
            lat = anchorLat + 0.008,
            lng = anchorLng + 0.006,
        )
        val (spoke, posted) = CarAlertCoordinator.announceOffer(
            context = this,
            offer = sampleOffer,
            forceSpeak = true,
        )
        val msg = when {
            spoke && posted -> "Spoken verdict + Android Auto banner sent"
            notifyDenied -> "Spoken verdict played (grant Notifications for heads-up banner)"
            spoke -> "Spoken verdict played"
            else -> "Alert triggered"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun renderVehiclePresets() {
        val active = ShiftStateStore.getVehiclePreset(this)
        val emerald = ContextCompat.getColor(this, R.color.gc_emerald)
        val border = ContextCompat.getColor(this, R.color.gc_surface_border)
        val primaryText = ContextCompat.getColor(this, R.color.gc_text_primary)
        val mutedText = ContextCompat.getColor(this, R.color.gc_text_muted)

        val mapping = listOf(
            btnPresetGas to SimpleVehiclePreset.GAS_CAR,
            btnPresetHybrid to SimpleVehiclePreset.HYBRID,
            btnPresetEv to SimpleVehiclePreset.EV,
            btnPresetScooter to SimpleVehiclePreset.SCOOTER,
        )
        for ((btn, preset) in mapping) {
            val selected = preset == active
            btn.strokeColor = ColorStateList.valueOf(if (selected) emerald else border)
            btn.setTextColor(if (selected) emerald else mutedText.takeIf { !selected } ?: primaryText)
        }

        tvVehiclePresetSummary.text = String.format(
            Locale.US,
            "%s · %.0f MPG est. · $%.2f/mi IRS · $%.0f/hr target",
            active.displayName,
            active.mpg,
            active.irsMileageRate2026H2,
            active.targetHourlyUsd,
        )
    }

    private fun renderNavigationControls() {
        switchMapsCard.isChecked = ShiftStateStore.isMapsCardEnabled(this)
        switchStackPilot.isChecked = ShiftStateStore.isStackPilotEnabled(this)
        if (DriverSharing.isOn) {
            switchStoreWaits.isChecked = ShiftStateStore.isStoreWaitSharingEnabled(this)
            switchSharedNotes.isChecked = ShiftStateStore.isNoteSharingEnabled(this)
        }
        val bubbleMapsToggle = ShiftStateStore.isBubbleMapsToggleEnabled(this)
        if (switchBubbleMapsToggle.isChecked != bubbleMapsToggle) {
            switchBubbleMapsToggle.isChecked = bubbleMapsToggle
        }
    }

    private fun renderDebugAndVoiceControls() {
        val advancedDebug = ShiftStateStore.isAdvancedDebugMode(this)
        if (switchAdvancedDebug.isChecked != advancedDebug) {
            switchAdvancedDebug.isChecked = advancedDebug
        }
        val promptOnLaunch = ShiftStateStore.isPromptShiftOnGigAppOpenEnabled(this)
        if (switchPromptOnGigAppOpen.isChecked != promptOnLaunch) {
            switchPromptOnGigAppOpen.isChecked = promptOnLaunch
        }
        val autoSavePrivatePin = ShiftStateStore.isAutoSavePrivatePinOnDropOffEnabled(this)
        switchDropOffSpots.isChecked = DropOffSpots.isOn(this)
        if (switchAutoSavePrivatePin.isChecked != autoSavePrivatePin) {
            switchAutoSavePrivatePin.isChecked = autoSavePrivatePin
        }
        switchRecordableOfferTts.isChecked = ShiftStateStore.isRecordableOfferTtsEnabled(this)
        val offerTts = ShiftStateStore.isOfferTtsEnabled(this)
        if (switchOfferTts.isChecked != offerTts) {
            switchOfferTts.isChecked = offerTts
        }
        val carCustomerDetails = ShiftStateStore.isCarCustomerDetailsEnabled(this)
        if (switchCarCustomerDetails.isChecked != carCustomerDetails) {
            switchCarCustomerDetails.isChecked = carCustomerDetails
        }
        val pinApproachTts = ShiftStateStore.isPinApproachTtsEnabled(this)
        if (switchPinApproachTts.isChecked != pinApproachTts) {
            switchPinApproachTts.isChecked = pinApproachTts
        }

        val ttsEnabled = ShiftStateStore.isTtsEnabled(this)
        btnToggleTts.text = getString(if (ttsEnabled) R.string.cta_tts_on else R.string.cta_tts_off)

        val debugVis = if (advancedDebug) View.VISIBLE else View.GONE
        btnTestVoiceBanner.visibility = debugVis
        tvPermissionSummary.visibility = debugVis

        if (advancedDebug) {
            val fine = if (hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) "Granted" else "Needed"
            val notif = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                "Granted"
            } else {
                "Needed"
            }
            val savedPins = DoorstepPinStore.readSavedPins(this).size
            val pinLabel = if (savedPins > 0) "$savedPins saved" else "Sample preview"
            val voiceLabel = if (ttsEnabled) "On" else "Muted"
            val snapshot = ShiftStateStore.read(this)
            val coordLabel = if (snapshot.lastLat != null && snapshot.lastLng != null) {
                String.format(Locale.US, " · %.4f, %.4f", snapshot.lastLat, snapshot.lastLng)
            } else {
                ""
            }
            tvPermissionSummary.text =
                "Location: $fine · Notifications: $notif · Voice: $voiceLabel · Pins: $pinLabel$coordLabel"
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun renderAutoCapturePermissionStatus() {
        val items = FeaturePermissionRegistry.getSettingsItems()
        val staticPillById = mapOf(
            FeaturePermissionRegistry.ID_LOCATION to tvPermLocationStatus,
            FeaturePermissionRegistry.ID_ACCESSIBILITY to tvPermAccessibilityStatus,
            FeaturePermissionRegistry.ID_NOTIFICATION_LISTENER to tvPermNotificationListenerStatus,
            FeaturePermissionRegistry.ID_OVERLAY_FALLBACK to tvPermOverlayFallbackStatus,
        )

        dynamicExtraPermissionsContainer.removeAllViews()
        for (spec in items) {
            val granted = spec.isGranted(this)
            val staticPill = staticPillById[spec.id]
            if (staticPill != null) {
                bindPermissionPill(staticPill, granted)
            } else {
                dynamicExtraPermissionsContainer.addView(buildDynamicPermissionRow(spec, granted))
            }
        }
        renderAutoCaptureDiagnostics()
    }

    private fun buildDynamicPermissionRow(spec: FeaturePermissionSpec, granted: Boolean): View {
        val density = resources.displayMetrics.density
        val padH = (12 * density).toInt()
        val padV = (8 * density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = (52 * density).toInt()
            setBackgroundColor(ContextCompat.getColor(this@CompanionSettingsActivity, R.color.gc_obsidian_bg))
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (8 * density).toInt()
            }
            setOnClickListener { handleRegistryPermissionTap(spec) }
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleTv = TextView(this).apply {
            text = spec.title
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@CompanionSettingsActivity, R.color.gc_text_primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val subtitleTv = TextView(this).apply {
            text = spec.subtitle
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@CompanionSettingsActivity, R.color.gc_text_muted))
        }
        textCol.addView(titleTv)
        textCol.addView(subtitleTv)

        val statusTv = TextView(this).apply {
            textSize = 12f
            typeface = android.graphics.Typeface.MONOSPACE
            setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
        }
        bindPermissionPill(statusTv, granted)

        row.addView(textCol)
        row.addView(statusTv)
        return row
    }

    private fun handleDeepLinkIntent(incomingIntent: Intent?) {
        launchedFromWelcome = incomingIntent?.getBooleanExtra(EXTRA_LAUNCHED_FROM_WELCOME, false) == true
        val data = incomingIntent?.data ?: return
        val returnParam = data.getQueryParameter("return_url")
            ?: incomingIntent.getStringExtra(GigCompanionBridge.EXTRA_RETURN_URL)
        if (!returnParam.isNullOrBlank()) {
            pendingReturnUrl = GigCompanionBridge.resolveSafeReturnUrl(returnParam)
        }

        val modeParam = data.getQueryParameter("mode")?.trim()?.lowercase(Locale.US)
        val gateParam = data.getQueryParameter("gate")?.trim()?.lowercase(Locale.US)
        when {
            GigCompanionBridge.isRerunSetupUri(data.scheme, data.host) ||
                (GigCompanionBridge.isPermissionsUri(data.scheme, data.host) &&
                    modeParam == GigCompanionBridge.OPEN_MODE_RERUN_SETUP) -> {
                focusPermissionsCard()
                settingsScrollView.post { startRerunInitialSetup() }
            }
            GigCompanionBridge.isPermissionsUri(data.scheme, data.host) &&
                modeParam == GigCompanionBridge.OPEN_MODE_NATIVE_SETUP -> {
                settingsScrollView.post { startNativeSetup(startedFromWeb = true) }
            }
            GigCompanionBridge.isPermissionsUri(data.scheme, data.host) && !gateParam.isNullOrEmpty() -> {
                focusPermissionsCard()
                settingsScrollView.post { handleDirectHealthGateFix(gateParam) }
            }
            GigCompanionBridge.isPermissionsUri(data.scheme, data.host) -> {
                focusPermissionsCard()
            }
        }
    }

    private fun handleDirectHealthGateFix(gateWireKey: String) {
        when (gateWireKey) {
            BrokenHealthGate.ACCESSIBILITY.wireKey -> {
                awaitingDirectGateReturn = true
                FeaturePermissionRegistry.findById(FeaturePermissionRegistry.ID_ACCESSIBILITY)?.let {
                    handleRegistryPermissionTap(it)
                }
            }
            BrokenHealthGate.NOTIFICATION_LISTENER.wireKey -> {
                awaitingDirectGateReturn = true
                FeaturePermissionRegistry.findById(FeaturePermissionRegistry.ID_NOTIFICATION_LISTENER)?.let {
                    handleRegistryPermissionTap(it)
                }
            }
            BrokenHealthGate.PRECISE_LOCATION.wireKey -> {
                awaitingDirectGateReturn = true
                val fineGranted = CaptureHealthEvaluator.isPreciseLocationGranted(this)
                if (!fineGranted) {
                    setupRuntimePermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                } else {
                    returnToTwaWithFreshHealthIfPending()
                }
            }
            BrokenHealthGate.SHIFT_SYNC.wireKey -> {
                val snap = ShiftStateStore.read(this)
                if (snap.isActive && CaptureHealthEvaluator.isPreciseLocationGranted(this)) {
                    try {
                        ShiftLocationService.start(this, snap.platform)
                    } catch (_: Exception) {
                        // Ignore restricted start
                    }
                    returnToTwaWithFreshHealthIfPending()
                } else {
                    awaitingDirectGateReturn = true
                    setupRuntimePermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        ),
                    )
                }
            }
        }
    }

    private fun returnToTwaWithFreshHealthIfPending() {
        val returnUrl = pendingReturnUrl ?: return
        val cachedFix = NativeLocationHelper.readCachedShiftFix(this)
        GigCompanionBridge.openTwa(this, Uri.parse(returnUrl), nativeFix = cachedFix)
        finish()
    }

    private fun focusPermissionsCard() {
        renderAutoCapturePermissionStatus()
        settingsScrollView.post {
            settingsScrollView.smoothScrollTo(0, cardAutoCapturePermissions.top)
        }
    }

    private fun startRerunInitialSetup() {
        awaitingSettingsReturnForSetup = false
        awaitingSettingsReturnForOnboarding = false
        activeSetupSession = null
        ShiftStateStore.clearDismissedPermissionIds(this)
        val initialSession = AndroidOnboardingFlow.createSession(
            sdkInt = Build.VERSION.SDK_INT,
            isSideloadedBuild = AndroidOnboardingFlow.isSideloadedBuild(this),
            hasVisitedAccessibilityForUnlock = ShiftStateStore.hasVisitedAccessibilityForUnlock(this),
        )
        activeOnboardingSession = if (
            initialSession.currentStep == AndroidOnboardingStep.RESTRICTED_SETTINGS &&
            AutoCaptureConsentManager.isAccessibilityServiceEnabled(this)
        ) {
            initialSession.advance()
        } else {
            initialSession
        }
        showCurrentOnboardingStep()
    }

    private fun advanceOnboardingFlowAndShowNext() {
        val current = activeOnboardingSession ?: return
        val next = current.advance()
        if (next.isComplete) {
            activeOnboardingSession = null
            ShiftStateStore.setAndroidOnboardingCompleted(this, true)
            ShiftStateStore.setWelcomeCompleted(this, true)
            renderAutoCapturePermissionStatus()
            renderNavigationControls()
            Toast.makeText(this, "Initial setup complete", Toast.LENGTH_SHORT).show()
            return
        }
        activeOnboardingSession = next
        showCurrentOnboardingStep()
    }

    private fun showCurrentOnboardingStep() {
        val session = activeOnboardingSession ?: return
        val step = session.currentStep ?: run {
            advanceOnboardingFlowAndShowNext()
            return
        }
        val copy = AndroidOnboardingFlow.copyFor(step)
        val title = "Step ${session.stepNumber} of ${session.totalSteps} · ${copy.title}"

        when (step) {
            AndroidOnboardingStep.RESTRICTED_SETTINGS -> {
                val guidance = AndroidOnboardingFlow.restrictedSettingsGuidance
                val visitedUnlock = session.hasVisitedAccessibilityForUnlock ||
                    ShiftStateStore.hasVisitedAccessibilityForUnlock(this)
                val density = resources.displayMetrics.density
                val padH = (20 * density).toInt()
                val padV = (12 * density).toInt()
                val emerald = ContextCompat.getColor(this, R.color.gc_emerald)
                val obsidian = ContextCompat.getColor(this, R.color.gc_obsidian_bg)
                val border = ContextCompat.getColor(this, R.color.gc_surface_border)
                val primaryText = ContextCompat.getColor(this, R.color.gc_text_primary)
                val mutedText = ContextCompat.getColor(this, R.color.gc_text_muted)

                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padH, padV, padH, (8 * density).toInt())
                }

                val headingTv = TextView(this).apply {
                    text = copy.heading
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(primaryText)
                }
                container.addView(headingTv)

                val note1Tv = TextView(this).apply {
                    text = HtmlCompat.fromHtml(
                        guidance.button1NoteHtml,
                        HtmlCompat.FROM_HTML_MODE_COMPACT,
                    )
                    textSize = 13f
                    setTextColor(mutedText)
                    setPadding(0, (12 * density).toInt(), 0, (8 * density).toInt())
                }
                container.addView(note1Tv)

                val btnOpenAccessibility = MaterialButton(this).apply {
                    text = guidance.button1Label
                    isAllCaps = false
                    minimumHeight = (48 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    if (!visitedUnlock) {
                        backgroundTintList = ColorStateList.valueOf(emerald)
                        setTextColor(obsidian)
                    } else {
                        backgroundTintList = ColorStateList.valueOf(obsidian)
                        strokeColor = ColorStateList.valueOf(border)
                        strokeWidth = (1 * density).toInt()
                        setTextColor(primaryText)
                    }
                }
                container.addView(btnOpenAccessibility)

                val note2Tv = TextView(this).apply {
                    text = HtmlCompat.fromHtml(
                        guidance.button2NoteHtml,
                        HtmlCompat.FROM_HTML_MODE_COMPACT,
                    )
                    textSize = 13f
                    setTextColor(if (visitedUnlock) primaryText else mutedText)
                    setPadding(0, (16 * density).toInt(), 0, (8 * density).toInt())
                }
                container.addView(note2Tv)

                val btnOpenAppInfo = MaterialButton(this).apply {
                    text = guidance.button2Label
                    isAllCaps = false
                    minimumHeight = (48 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    if (visitedUnlock) {
                        backgroundTintList = ColorStateList.valueOf(emerald)
                        setTextColor(obsidian)
                    } else {
                        backgroundTintList = ColorStateList.valueOf(obsidian)
                        strokeColor = ColorStateList.valueOf(border)
                        strokeWidth = (1 * density).toInt()
                        setTextColor(primaryText)
                    }
                }
                container.addView(btnOpenAppInfo)

                val tvSkipLink = TextView(this).apply {
                    text = guidance.skipLinkLabel
                    textSize = 12f
                    gravity = Gravity.CENTER
                    minimumHeight = (48 * density).toInt()
                    setTextColor(mutedText)
                    paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                    setPadding(0, (8 * density).toInt(), 0, 0)
                    isClickable = true
                    isFocusable = true
                }
                container.addView(tvSkipLink)

                val scrollContainer = ScrollView(this).apply {
                    addView(container)
                }

                val dialog = MaterialAlertDialogBuilder(this)
                    .setTitle(title)
                    .setView(scrollContainer)
                    .setCancelable(true)
                    .setOnCancelListener {
                        activeOnboardingSession = null
                        awaitingSettingsReturnForOnboarding = false
                    }
                    .create()

                btnOpenAccessibility.setOnClickListener {
                    ShiftStateStore.setHasVisitedAccessibilityForUnlock(this, true)
                    activeOnboardingSession = session.markVisitedAccessibilityForUnlock()
                    awaitingSettingsReturnForOnboarding = true
                    dialog.dismiss()
                    launchAndroidPermissionSettings(
                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
                    )
                }

                btnOpenAppInfo.setOnClickListener {
                    awaitingSettingsReturnForOnboarding = true
                    dialog.dismiss()
                    launchAndroidPermissionSettings(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", packageName, null),
                        ),
                    )
                }

                tvSkipLink.setOnClickListener {
                    dialog.dismiss()
                    advanceOnboardingFlowAndShowNext()
                }

                dialog.show()
            }

            AndroidOnboardingStep.OVERLAY_AND_ACCESSIBILITY -> {
                val specialSpecs = FeaturePermissionRegistry.DEFAULT_SPECS.filter {
                    it.id != FeaturePermissionRegistry.ID_LOCATION
                }
                val grantedCount = specialSpecs.count { it.isGranted(this) }
                MaterialAlertDialogBuilder(this)
                    .setTitle(title)
                    .setMessage(
                        "${copy.heading} ($grantedCount/${specialSpecs.size} active)\n\n${copy.body}",
                    )
                    .setCancelable(true)
                    .setPositiveButton(copy.primaryCta) { dialog, _ ->
                        dialog.dismiss()
                        activeSetupSession = PermissionSetupSession(
                            steps = specialSpecs,
                            currentIndex = 0,
                            isRerun = true,
                        )
                        showCurrentSetupStep()
                    }
                    .setNegativeButton(copy.secondaryCta) { dialog, _ ->
                        dialog.dismiss()
                        advanceOnboardingFlowAndShowNext()
                    }
                    .setOnCancelListener {
                        activeOnboardingSession = null
                        awaitingSettingsReturnForOnboarding = false
                    }
                    .show()
            }

            AndroidOnboardingStep.LOCATION_AND_BATTERY -> {
                val locGranted = FeaturePermissionRegistry.isLocationGranted(this)
                val statusText = if (locGranted) "Location: ON" else "Location: OFF"
                MaterialAlertDialogBuilder(this)
                    .setTitle(title)
                    .setMessage("${copy.heading} ($statusText)\n\n${copy.body}")
                    .setCancelable(true)
                    .setPositiveButton(if (locGranted) "Continue" else copy.primaryCta) { dialog, _ ->
                        dialog.dismiss()
                        if (locGranted) {
                            advanceOnboardingFlowAndShowNext()
                        } else {
                            setupRuntimePermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                ),
                            )
                        }
                    }
                    .setNeutralButton("Battery Settings") { dialog, _ ->
                        dialog.dismiss()
                        awaitingSettingsReturnForOnboarding = true
                        launchAndroidPermissionSettings(
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                        )
                    }
                    .setNegativeButton("Skip") { dialog, _ ->
                        dialog.dismiss()
                        advanceOnboardingFlowAndShowNext()
                    }
                    .setOnCancelListener {
                        activeOnboardingSession = null
                        awaitingSettingsReturnForOnboarding = false
                    }
                    .show()
            }

            AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF -> {
                ShiftStateStore.setAndroidOnboardingCompleted(this, true)
                ShiftStateStore.setWelcomeCompleted(this, true)
                renderAutoCapturePermissionStatus()
                renderNavigationControls()
                MaterialAlertDialogBuilder(this)
                    .setTitle(title)
                    .setMessage("${copy.heading}\n\n${copy.body}")
                    .setCancelable(true)
                    .setPositiveButton(copy.primaryCta) { dialog, _ ->
                        dialog.dismiss()
                        activeOnboardingSession = null
                        val launchedFromExistingTwa = pendingReturnUrl != null && !launchedFromWelcome
                        when (AndroidOnboardingFlow.resolveDashboardHandoffAction(launchedFromExistingTwa)) {
                            DashboardHandoffAction.FINISH_TO_EXISTING_TASK -> {
                                finish()
                            }
                            DashboardHandoffAction.LAUNCH_MAIN_ACTIVITY_CLEAR_TOP -> {
                                startActivity(AndroidOnboardingFlow.buildDashboardHandoffIntent(this))
                                finish()
                            }
                        }
                    }
                    .setNegativeButton(copy.secondaryCta) { dialog, _ ->
                        dialog.dismiss()
                        startNativeSetup()
                    }
                    .setOnCancelListener {
                        activeOnboardingSession = null
                    }
                    .show()
            }
        }
    }

    private fun startNativeSetup(startedFromWeb: Boolean = false) {
        activeSetupSession = null
        activeOnboardingSession = null
        awaitingSettingsReturnForSetup = false
        awaitingSettingsReturnForOnboarding = false
        nativeSetupDialog?.dismiss()
        showNativeSetupStep(NativeSetupSession(startedFromWeb = startedFromWeb))
    }

    private fun showNativeSetupStep(session: NativeSetupSession) {
        val step = session.currentStep
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(
                getString(
                    R.string.native_setup_step_title,
                    session.stepNumber,
                    session.totalSteps,
                    getString(step.titleRes),
                ),
            )
            .setView(buildNativeSetupStepView(step))
            .setPositiveButton(
                if (session.isLast) R.string.native_setup_continue_in_app else R.string.native_setup_next,
            ) { _, _ ->
                if (session.isLast) finishNativeSetup(session) else showNativeSetupStep(session.next())
            }
            .setNeutralButton(R.string.native_setup_skip, null)
        if (!session.isFirst) {
            builder.setNegativeButton(R.string.native_setup_back) { _, _ ->
                showNativeSetupStep(session.back())
            }
        }
        nativeSetupDialog = builder.show()
    }

    private fun finishNativeSetup(session: NativeSetupSession) {
        if (session.finishAction == NativeSetupFinishAction.OPEN_WEB_WALKTHROUGH) {
            GigCompanionBridge.openTwa(
                context = this,
                uri = Uri.parse(GigCompanionBridge.PWA_NATIVE_SETUP_URL),
                nativeFix = NativeLocationHelper.readCachedShiftFix(this),
            )
        }
        finish()
    }

    /**
     * Each control starts at the saved value and drives the matching control on this screen, so
     * saving and permission prompts work exactly as they do outside the walkthrough.
     */
    private fun buildNativeSetupStepView(step: NativeSetupStep): View {
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * density).toInt(), (8 * density).toInt(), (24 * density).toInt(), 0)
        }

        fun addText(text: String) {
            container.addView(
                TextView(this).apply {
                    this.text = text
                    textSize = 14f
                    setTextColor(ContextCompat.getColor(context, R.color.gc_text_primary))
                    setPadding(0, 0, 0, (10 * density).toInt())
                },
            )
        }

        fun addSwitch(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
            container.addView(
                MaterialSwitch(this).apply {
                    setText(label)
                    textSize = 14f
                    minimumHeight = (48 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    isChecked = checked
                    setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
                },
            )
        }

        addText(getString(step.bodyRes))
        when (step) {
            NativeSetupStep.AUTO_CAPTURE -> {
                val readerOn = AutoCaptureConsentManager.isAccessibilityServiceEnabled(this)
                addText(
                    getString(
                        if (readerOn) R.string.native_setup_capture_on else R.string.native_setup_capture_off,
                    ),
                )
                addSwitch(
                    R.string.switch_prompt_on_gig_app_open,
                    ShiftStateStore.isPromptShiftOnGigAppOpenEnabled(this),
                ) { switchPromptOnGigAppOpen.isChecked = it }
            }
            NativeSetupStep.FLOATING_BUTTON -> {
                addSwitch(
                    R.string.native_setup_bubble_switch,
                    ShiftStateStore.isBubbleMapsToggleEnabled(this),
                ) { switchBubbleMapsToggle.isChecked = it }
                if (!AutoCaptureConsentManager.isAccessibilityServiceEnabled(this)) {
                    addText(getString(R.string.native_setup_bubble_reader_off))
                }
            }
            NativeSetupStep.OFFER_CARD -> {
                val saved = ShiftStateStore.getVehiclePreset(this)
                val group = RadioGroup(this)
                for (preset in SimpleVehiclePreset.entries) {
                    group.addView(
                        RadioButton(this).apply {
                            id = View.generateViewId()
                            text = preset.displayName
                            textSize = 14f
                            minimumHeight = (48 * density).toInt()
                            isChecked = preset == saved
                            setOnClickListener {
                                if (ShiftStateStore.getVehiclePreset(context) != preset) {
                                    selectVehiclePreset(preset)
                                }
                            }
                        },
                    )
                }
                container.addView(group)
            }
            NativeSetupStep.PRIVATE_PINS -> {
                addSwitch(
                    R.string.switch_auto_save_private_pin,
                    ShiftStateStore.isAutoSavePrivatePinOnDropOffEnabled(this),
                ) { switchAutoSavePrivatePin.isChecked = it }
                addSwitch(R.string.switch_drop_off_spots, DropOffSpots.isOn(this)) { switchDropOffSpots.isChecked = it }
                addText(getString(R.string.drop_off_spots_note))
                if (DriverSharing.isOn) {
                    addSwitch(R.string.switch_shared_notes, ShiftStateStore.isNoteSharingEnabled(this)) {
                        switchSharedNotes.isChecked = it
                    }
                    addText(getString(R.string.shared_notes_note))
                }
            }
            NativeSetupStep.VOICE_ALERTS -> {
                addSwitch(
                    R.string.native_setup_voice_switch,
                    ShiftStateStore.isTtsEnabled(this),
                ) { if (ShiftStateStore.isTtsEnabled(this) != it) btnToggleTts.performClick() }
                addSwitch(
                    R.string.switch_offer_tts,
                    ShiftStateStore.isOfferTtsEnabled(this),
                ) { switchOfferTts.isChecked = it }
                addSwitch(
                    R.string.switch_recordable_offer_tts,
                    ShiftStateStore.isRecordableOfferTtsEnabled(this),
                ) { switchRecordableOfferTts.isChecked = it }
                addText(getString(R.string.recordable_offer_tts_note))
                addSwitch(
                    R.string.switch_pin_approach_tts,
                    ShiftStateStore.isPinApproachTtsEnabled(this),
                ) { switchPinApproachTts.isChecked = it }
            }
            NativeSetupStep.MAPS_AND_AUTO -> {
                addSwitch(R.string.switch_maps_card, ShiftStateStore.isMapsCardEnabled(this)) {
                    switchMapsCard.isChecked = it
                }
                if (BuildConfig.PRO_STACK_PILOT_ENABLED) {
                    addSwitch(R.string.switch_stack_pilot, ShiftStateStore.isStackPilotEnabled(this)) {
                        switchStackPilot.isChecked = it
                    }
                }
                if (DriverSharing.isOn) {
                    addSwitch(R.string.switch_store_waits, ShiftStateStore.isStoreWaitSharingEnabled(this)) {
                        switchStoreWaits.isChecked = it
                    }
                    addText(getString(R.string.store_waits_note))
                }
                if (!AutoCaptureConsentManager.isAccessibilityServiceEnabled(this)) {
                    addText(getString(R.string.maps_card_reader_off))
                }
                addSwitch(
                    R.string.switch_car_customer_details,
                    ShiftStateStore.isCarCustomerDetailsEnabled(this),
                ) { switchCarCustomerDetails.isChecked = it }
                addText(getString(R.string.car_customer_details_note))
                if (AndroidOnboardingFlow.isSideloadedBuild(this)) {
                    addText(getString(R.string.native_setup_maps_beta))
                }
            }
            NativeSetupStep.APP_SETTINGS -> Unit
        }
        return ScrollView(this).apply { addView(container) }
    }

    private fun advanceSetupSessionAndShowNext() {
        val current = activeSetupSession ?: return
        val next = current.advance()
        if (next.isComplete) {
            activeSetupSession = null
            renderAutoCapturePermissionStatus()
            if (activeOnboardingSession != null) {
                advanceOnboardingFlowAndShowNext()
                return
            }
            ShiftStateStore.setWelcomeCompleted(this, true)
            ShiftStateStore.setAndroidOnboardingCompleted(this, true)
            Toast.makeText(this, "Initial setup complete", Toast.LENGTH_SHORT).show()
            val returnUrl = pendingReturnUrl
            if (returnUrl != null) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Permissions Setup Complete")
                    .setMessage("Manual Offer Check, Doorstep Pins, and any enabled auto-capture helpers are ready.")
                    .setPositiveButton("Return to GigCompanion") { dialog, _ ->
                        dialog.dismiss()
                        val cachedFix = NativeLocationHelper.readCachedShiftFix(this)
                        GigCompanionBridge.openTwa(this, Uri.parse(returnUrl), nativeFix = cachedFix)
                        finish()
                    }
                    .setNegativeButton("Stay Here", null)
                    .show()
            }
            return
        }
        activeSetupSession = next
        showCurrentSetupStep()
    }

    private fun showCurrentSetupStep() {
        val session = activeSetupSession ?: return
        val spec = session.currentSpec ?: run {
            advanceSetupSessionAndShowNext()
            return
        }
        val stepNumber = session.currentIndex + 1
        val currentlyGranted = spec.isGranted(this)
        val statusLabel = if (currentlyGranted) "Currently ON" else "Currently OFF"
        val primaryLabel = if (currentlyGranted) "Review / Keep On" else "Turn It On"

        MaterialAlertDialogBuilder(this)
            .setTitle("Step $stepNumber of ${session.totalSteps} · ${spec.title}")
            .setMessage("${spec.introHeading} ($statusLabel)\n\n${spec.introBody}\n\nOptional: tapping Not Now keeps manual Offer Check and Doorstep Pins 100% functional.")
            .setCancelable(true)
            .setPositiveButton(primaryLabel) { dialog, _ ->
                dialog.dismiss()
                if (currentlyGranted) {
                    advanceSetupSessionAndShowNext()
                    return@setPositiveButton
                }
                when (FeaturePermissionRegistry.resolveOptInTurnOnAction(spec)) {
                    OnboardingStepOutcome.SHOW_PROMINENT_DISCLOSURE -> {
                        showProminentDisclosureDialog(spec, fromSetupSession = true)
                    }
                    OnboardingStepOutcome.LAUNCH_RUNTIME_PROMPT -> {
                        if (spec.runtimePermissions.isNotEmpty()) {
                            setupRuntimePermissionLauncher.launch(spec.runtimePermissions.toTypedArray())
                        } else {
                            advanceSetupSessionAndShowNext()
                        }
                    }
                    OnboardingStepOutcome.OPEN_SETTINGS_DIRECTLY -> {
                        val settingsIntent = buildIntentForSpec(spec)
                        if (settingsIntent != null) {
                            awaitingSettingsReturnForSetup = true
                            launchAndroidPermissionSettings(settingsIntent)
                        } else {
                            advanceSetupSessionAndShowNext()
                        }
                    }
                    OnboardingStepOutcome.SKIPPED_NOT_NOW -> advanceSetupSessionAndShowNext()
                }
            }
            .setNegativeButton(getString(R.string.disclosure_cta_not_now)) { dialog, _ ->
                dialog.dismiss()
                ShiftStateStore.markPermissionDismissed(this, spec.id)
                AutoCaptureConsentManager.onDisclosureDeclined()
                advanceSetupSessionAndShowNext()
            }
            .setOnCancelListener {
                activeSetupSession = null
                awaitingSettingsReturnForSetup = false
            }
            .show()
    }

    private fun renderAutoCaptureDiagnostics() {
        val visible = BuildConfig.DEBUG || ShiftStateStore.isAdvancedDebugMode(this)
        autoCaptureDiagnosticsContainer.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return

        tvAutoCaptureDiagnosticsToggle.text = getString(
            if (diagnosticsExpanded) R.string.diagnostics_toggle_expanded else R.string.diagnostics_toggle_collapsed,
        )
        tvAutoCaptureDiagnosticsBody.visibility = if (diagnosticsExpanded) View.VISIBLE else View.GONE
        if (diagnosticsExpanded) {
            val shiftActive = ShiftStateStore.read(this).isActive
            tvAutoCaptureDiagnosticsBody.text = AutoCaptureDiagnostics.formatSummary(
                diag = AutoCaptureDiagnostics.read(),
                isShiftActive = shiftActive,
            )
        }
    }

    private fun bindPermissionPill(view: TextView, enabled: Boolean) {
        val emerald = ContextCompat.getColor(this, R.color.gc_emerald)
        val amber = ContextCompat.getColor(this, R.color.gc_amber)
        view.text = getString(if (enabled) R.string.perm_status_on else R.string.perm_status_off)
        view.setTextColor(if (enabled) emerald else amber)
    }

    private fun handleRegistryPermissionTap(spec: FeaturePermissionSpec) {
        val isEnabled = spec.isGranted(this)
        when (FeaturePermissionRegistry.resolveSettingsRowAction(spec, isEnabled)) {
            OnboardingStepOutcome.SHOW_PROMINENT_DISCLOSURE -> {
                showProminentDisclosureDialog(spec, fromSetupSession = false)
            }
            OnboardingStepOutcome.LAUNCH_RUNTIME_PROMPT -> {
                if (spec.runtimePermissions.isNotEmpty()) {
                    setupRuntimePermissionLauncher.launch(spec.runtimePermissions.toTypedArray())
                }
            }
            OnboardingStepOutcome.OPEN_SETTINGS_DIRECTLY -> {
                val intent = buildIntentForSpec(spec)
                    ?: Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName"),
                    )
                launchAndroidPermissionSettings(intent)
            }
            OnboardingStepOutcome.SKIPPED_NOT_NOW -> Unit
        }
    }

    private fun buildIntentForSpec(spec: FeaturePermissionSpec): Intent? {
        spec.settingsIntentFactory?.let { return it(this) }
        spec.autoCaptureType?.let { return AutoCaptureConsentManager.buildSettingsIntent(this, it) }
        return null
    }

    private fun showProminentDisclosureDialog(
        spec: FeaturePermissionSpec,
        fromSetupSession: Boolean,
    ) {
        val dialogView = layoutInflater.inflate(R.layout.dialog_prominent_disclosure, null)
        if (DriverSharing.isOn) {
            dialogView.findViewById<TextView>(R.id.tvDisclosureDataHandling).append("\n\n" + getString(R.string.disclosure_sharing_body))
        }
        val btnAgree = dialogView.findViewById<MaterialButton>(R.id.btnDisclosureAgree)
        val btnNotNow = dialogView.findViewById<MaterialButton>(R.id.btnDisclosureNotNow)

        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        btnNotNow.setOnClickListener {
            // Play Policy pol-2: Never record consent on "Not Now"; keep all manual flows 100% functional.
            ShiftStateStore.markPermissionDismissed(this, spec.id)
            AutoCaptureConsentManager.onDisclosureDeclined()
            dialog.dismiss()
            if (fromSetupSession) {
                advanceSetupSessionAndShowNext()
            }
        }

        btnAgree.setOnClickListener {
            // Play Policy pol-1: Record explicit disclosure acceptance, then open requested Settings screen.
            val autoType = spec.autoCaptureType
            val intent = if (autoType != null) {
                AutoCaptureConsentManager.recordAcceptedAndBuildIntent(this, autoType)
            } else {
                ShiftStateStore.recordAutoCaptureDisclosureAccepted(this)
                buildIntentForSpec(spec)
            }
            dialog.dismiss()
            if (intent != null) {
                if (fromSetupSession) {
                    awaitingSettingsReturnForSetup = true
                }
                launchAndroidPermissionSettings(intent)
            } else if (fromSetupSession) {
                advanceSetupSessionAndShowNext()
            }
        }

        dialog.setOnCancelListener {
            if (fromSetupSession) {
                activeSetupSession = null
                awaitingSettingsReturnForSetup = false
            }
        }

        dialog.show()
    }

    private fun launchAndroidPermissionSettings(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(
                this,
                "Unable to open this Android Settings screen on this device.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun showFeedbackDialog() {
        activeFeedbackAttachment = null
        val dialogView = layoutInflater.inflate(R.layout.dialog_feedback, null)
        val etDescription = dialogView.findViewById<EditText>(R.id.etFeedbackDescription)
        val tvCharCount = dialogView.findViewById<TextView>(R.id.tvFeedbackCharCount)
        val btnPickScreenshot = dialogView.findViewById<MaterialButton>(R.id.btnPickFeedbackScreenshot)
        val btnRemoveScreenshot = dialogView.findViewById<MaterialButton>(R.id.btnRemoveFeedbackScreenshot)
        val tvAttachmentInfo = dialogView.findViewById<TextView>(R.id.tvFeedbackAttachmentInfo)
        val progressRow = dialogView.findViewById<View>(R.id.feedbackProgressRow)
        val tvStatus = dialogView.findViewById<TextView>(R.id.tvFeedbackStatus)
        val btnOpenIssue = dialogView.findViewById<MaterialButton>(R.id.btnOpenFeedbackIssue)
        val btnCancel = dialogView.findViewById<MaterialButton>(R.id.btnCancelFeedback)
        val btnSubmit = dialogView.findViewById<MaterialButton>(R.id.btnSubmitFeedback)

        val emerald = ContextCompat.getColor(this, R.color.gc_emerald)
        val crimson = ContextCompat.getColor(this, R.color.gc_crimson)
        val muted = ContextCompat.getColor(this, R.color.gc_text_muted)

        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        etDescription.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val len = s?.length ?: 0
                tvCharCount.text = String.format(Locale.US, "%d / %d", len, FeedbackClient.MAX_DESCRIPTION_CHARS)
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        fun renderAttachmentUi(errorMessage: String? = null) {
            val att = activeFeedbackAttachment
            if (errorMessage != null) {
                tvAttachmentInfo.text = errorMessage
                tvAttachmentInfo.setTextColor(crimson)
                btnRemoveScreenshot.visibility = if (att != null) View.VISIBLE else View.GONE
            } else if (att != null) {
                val kb = att.bytes.size / 1024.0
                val sizeStr = if (kb >= 1024.0) {
                    String.format(Locale.US, "%.2f MB", kb / 1024.0)
                } else {
                    String.format(Locale.US, "%.1f KB", kb)
                }
                tvAttachmentInfo.text = "Attached: ${att.fileName} ($sizeStr)"
                tvAttachmentInfo.setTextColor(emerald)
                btnRemoveScreenshot.visibility = View.VISIBLE
            } else {
                tvAttachmentInfo.text = getString(R.string.feedback_attachment_hint)
                tvAttachmentInfo.setTextColor(muted)
                btnRemoveScreenshot.visibility = View.GONE
            }
        }

        activeFeedbackAttachmentCallback = { res ->
            when (res) {
                is AttachmentReadResult.Valid -> renderAttachmentUi(null)
                is AttachmentReadResult.Invalid -> renderAttachmentUi(res.errorMessage)
                null -> renderAttachmentUi(null)
            }
        }

        btnPickScreenshot.setOnClickListener {
            feedbackPhotoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }

        btnRemoveScreenshot.setOnClickListener {
            activeFeedbackAttachment = null
            renderAttachmentUi(null)
        }

        btnCancel.setOnClickListener {
            dialog.dismiss()
        }

        btnSubmit.setOnClickListener {
            val cleanDesc = FeedbackClient.validateDescription(etDescription.text?.toString())
            if (cleanDesc == null) {
                tvStatus.visibility = View.VISIBLE
                tvStatus.setTextColor(crimson)
                tvStatus.text = "Please describe what happened (1 to ${FeedbackClient.MAX_DESCRIPTION_CHARS} characters)."
                return@setOnClickListener
            }

            val snapshot = ShiftStateStore.read(this)
            val deviceModel = listOf(Build.MANUFACTURER.orEmpty().trim(), Build.MODEL.orEmpty().trim())
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .ifEmpty { "Android Device" }
            val metadata = FeedbackMetadata(
                appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                branch = "feat/v1.3-auto-capture",
                androidVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
                deviceModel = deviceModel,
                isShiftActive = snapshot.isActive,
                currentRoute = "android/CompanionSettingsActivity",
            )
            val attachmentSnapshot = activeFeedbackAttachment

            progressRow.visibility = View.VISIBLE
            tvStatus.visibility = View.GONE
            btnOpenIssue.visibility = View.GONE
            etDescription.isEnabled = false
            btnPickScreenshot.isEnabled = false
            btnRemoveScreenshot.isEnabled = false
            btnSubmit.isEnabled = false
            btnCancel.isEnabled = false
            dialog.setCancelable(false)

            feedbackExecutor.execute {
                val result = FeedbackClient.submitFeedback(
                    description = cleanDesc,
                    metadata = metadata,
                    attachment = attachmentSnapshot,
                )
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressRow.visibility = View.GONE
                    btnCancel.isEnabled = true
                    dialog.setCancelable(true)

                    when (result) {
                        is FeedbackSubmitResult.Success -> {
                            tvStatus.visibility = View.VISIBLE
                            tvStatus.setTextColor(emerald)
                            val numSuffix = result.issueNumber?.let { " · Issue #$it" } ?: ""
                            tvStatus.text = "Thanks! Feedback sent$numSuffix."
                            if (!result.issueUrl.isNullOrBlank()) {
                                btnOpenIssue.visibility = View.VISIBLE
                                btnOpenIssue.setOnClickListener {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(result.issueUrl)))
                                }
                            }
                            btnSubmit.visibility = View.GONE
                        }
                        is FeedbackSubmitResult.Error -> {
                            tvStatus.visibility = View.VISIBLE
                            tvStatus.setTextColor(crimson)
                            tvStatus.text = result.message
                            etDescription.isEnabled = true
                            btnPickScreenshot.isEnabled = true
                            btnRemoveScreenshot.isEnabled = true
                            btnSubmit.isEnabled = true
                        }
                    }
                }
            }
        }

        dialog.setOnDismissListener {
            activeFeedbackAttachment = null
            activeFeedbackAttachmentCallback = null
        }

        dialog.show()
    }

    companion object {
        const val EXTRA_LAUNCHED_FROM_WELCOME = "gc_launched_from_welcome"
    }
}
