package app.thegigcompanion.android

import android.Manifest
import android.annotation.SuppressLint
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.thegigcompanion.android.auto.AutoCompanionHelper
import app.thegigcompanion.android.auto.CarAlertCoordinator
import app.thegigcompanion.android.auto.CarNotificationHelper
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.feedback.AttachmentReadResult
import app.thegigcompanion.android.feedback.FeedbackAttachment
import app.thegigcompanion.android.feedback.FeedbackClient
import app.thegigcompanion.android.feedback.FeedbackMetadata
import app.thegigcompanion.android.feedback.FeedbackSubmitResult
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftReminderEvaluator
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.capture.AutoCaptureConsentManager
import app.thegigcompanion.capture.AutoCaptureDiagnostics
import app.thegigcompanion.capture.AutoCapturePermissionType
import app.thegigcompanion.capture.BrokenHealthGate
import app.thegigcompanion.capture.CaptureHealthEvaluator
import app.thegigcompanion.capture.PermissionTapAction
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
 * Native GigCompanion Shell (Simple Driver Mode by default; Advanced / Debug opt-in):
 * - Launches the full-screen Trusted Web Activity (`https://thegigcompanion.app/app`)
 * - Starts/stops background IRS shift mileage tracking ([ShiftLocationService])
 * - One-tap "Pin This Spot" doorstep memory + 4-choice "What do you drive?" smart presets
 * - Tucks GPS diagnostics, sync bridge, and voice/banner test triggers behind `Advanced / Debug`
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvShiftStatus: TextView
    private lateinit var tvTrackedMiles: TextView
    private lateinit var tvShiftMeta: TextView
    private lateinit var tvVehiclePresetSummary: TextView
    private lateinit var tvPermissionSummary: TextView
    private lateinit var btnOpenTwa: MaterialButton
    private lateinit var btnToggleShift: MaterialButton
    private lateinit var btnPinThisSpot: MaterialButton
    private lateinit var btnBridgeSync: MaterialButton
    private lateinit var btnPresetGas: MaterialButton
    private lateinit var btnPresetHybrid: MaterialButton
    private lateinit var btnPresetEv: MaterialButton
    private lateinit var btnPresetScooter: MaterialButton
    private lateinit var btnToggleTts: MaterialButton
    private lateinit var btnTestVoiceBanner: MaterialButton
    private lateinit var btnSendFeedback: MaterialButton
    private lateinit var btnRerunInitialSetup: MaterialButton
    private lateinit var switchAdvancedDebug: MaterialSwitch
    private lateinit var switchPromptOnGigAppOpen: MaterialSwitch
    private lateinit var rootScrollView: ScrollView
    private lateinit var cardAutoCapturePermissions: View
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
    private var diagnosticsExpanded = false
    private var activeSetupSession: PermissionSetupSession? = null
    private var awaitingSettingsReturnForSetup = false
    private var awaitingDirectGateReturn = false
    private var pendingReturnUrl: String? = null

    private val feedbackExecutor = Executors.newSingleThreadExecutor()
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
            renderShiftState()
            renderVehiclePresets()
            renderDebugAndVoiceControls()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val fineGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarseGranted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)

        renderDebugAndVoiceControls()
        if (fineGranted || coarseGranted) {
            ShiftLocationService.start(this, platform = "Multi-App")
            Toast.makeText(this, "Shift started", Toast.LENGTH_SHORT).show()
            renderShiftState()
        } else {
            Toast.makeText(
                this,
                "Allow location access to track your shift miles.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        renderDebugAndVoiceControls()
        dispatchTestVoiceAndBanner(notifyDenied = !granted)
    }

    private val pinLocationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        renderDebugAndVoiceControls()
        if (granted) {
            fetchAndPinCurrentSpot()
        } else {
            Toast.makeText(
                this,
                "Allow location access to pin this spot.",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private val setupRuntimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        renderDebugAndVoiceControls()
        renderAutoCapturePermissionStatus()
        if (activeSetupSession != null) {
            advanceSetupSessionAndShowNext()
        } else if (awaitingDirectGateReturn) {
            awaitingDirectGateReturn = false
            returnToTwaWithFreshHealthIfPending()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        applySystemBarInsets(findViewById(R.id.rootContentContainer))

        rootScrollView = findViewById(R.id.rootScrollView)
        cardAutoCapturePermissions = findViewById(R.id.cardAutoCapturePermissions)
        tvShiftStatus = findViewById(R.id.tvShiftStatus)
        tvTrackedMiles = findViewById(R.id.tvTrackedMiles)
        tvShiftMeta = findViewById(R.id.tvShiftMeta)
        tvVehiclePresetSummary = findViewById(R.id.tvVehiclePresetSummary)
        tvPermissionSummary = findViewById(R.id.tvPermissionSummary)
        btnOpenTwa = findViewById(R.id.btnOpenTwa)
        btnToggleShift = findViewById(R.id.btnToggleShift)
        btnPinThisSpot = findViewById(R.id.btnPinThisSpot)
        btnBridgeSync = findViewById(R.id.btnBridgeSync)
        btnPresetGas = findViewById(R.id.btnPresetGas)
        btnPresetHybrid = findViewById(R.id.btnPresetHybrid)
        btnPresetEv = findViewById(R.id.btnPresetEv)
        btnPresetScooter = findViewById(R.id.btnPresetScooter)
        btnToggleTts = findViewById(R.id.btnToggleTts)
        btnTestVoiceBanner = findViewById(R.id.btnTestVoiceBanner)
        btnSendFeedback = findViewById(R.id.btnSendFeedback)
        btnRerunInitialSetup = findViewById(R.id.btnRerunInitialSetup)
        switchAdvancedDebug = findViewById(R.id.switchAdvancedDebug)
        switchPromptOnGigAppOpen = findViewById(R.id.switchPromptOnGigAppOpen)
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

        CarTtsManager.init(this)
        CarNotificationHelper.ensureAlertChannel(this)

        btnOpenTwa.setOnClickListener {
            val targetUrl = pendingReturnUrl ?: GigCompanionBridge.PWA_APP_URL
            NativeLocationHelper.fetchQuickFixForLaunch(this) { fix ->
                GigCompanionBridge.openTwa(this, Uri.parse(targetUrl), nativeFix = fix)
            }
        }

        btnToggleShift.setOnClickListener {
            val current = ShiftStateStore.read(this)
            if (current.isActive) {
                ShiftLocationService.stop(this)
                Toast.makeText(this, "Shift ended", Toast.LENGTH_SHORT).show()
                renderShiftState()
            } else {
                requestPermissionsAndStartShift()
            }
        }

        btnPinThisSpot.setOnClickListener {
            handlePinThisSpot()
        }

        btnBridgeSync.setOnClickListener {
            val snapshot = ShiftStateStore.read(this)
            val bridgeState = if (snapshot.isActive) {
                GigCompanionBridge.ShiftBridgeState.START
            } else {
                GigCompanionBridge.ShiftBridgeState.STOP
            }
            val deepLink = GigCompanionBridge.buildBridgeDeepLink(
                state = bridgeState,
                platform = snapshot.platform,
                trackedMiles = snapshot.totalMiles,
            )
            NativeLocationHelper.fetchQuickFixForLaunch(this) { fix ->
                GigCompanionBridge.openTwa(this, deepLink, nativeFix = fix)
            }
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
                renderShiftState()
                renderDebugAndVoiceControls()
                renderAutoCaptureDiagnostics()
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
        renderShiftState()
        renderVehiclePresets()
        renderDebugAndVoiceControls()
        renderAutoCapturePermissionStatus()
    }

    override fun onResume() {
        super.onResume()
        renderAutoCapturePermissionStatus()
        if (awaitingSettingsReturnForSetup && activeSetupSession != null) {
            awaitingSettingsReturnForSetup = false
            advanceSetupSessionAndShowNext()
        } else if (awaitingDirectGateReturn) {
            awaitingDirectGateReturn = false
            returnToTwaWithFreshHealthIfPending()
        }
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

    @SuppressLint("MissingPermission")
    private fun handlePinThisSpot() {
        val snapshot = ShiftStateStore.read(this)
        val hasRecentShiftFix = snapshot.isActive &&
            snapshot.lastLat != null &&
            snapshot.lastLng != null &&
            (System.currentTimeMillis() - snapshot.lastFixAtMs) <= 120_000L &&
            DoorstepPinStore.isValidCoordinate(snapshot.lastLat, snapshot.lastLng)

        if (hasRecentShiftFix) {
            DoorstepPinStore.upsertPin(
                context = this,
                lat = snapshot.lastLat!!,
                lng = snapshot.lastLng!!,
                platform = snapshot.platform,
            )
            Toast.makeText(this, "Spot pinned for Google Maps", Toast.LENGTH_SHORT).show()
            renderDebugAndVoiceControls()
            return
        }

        val hasLocation = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION) ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (!hasLocation) {
            pinLocationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
            return
        }

        fetchAndPinCurrentSpot()
    }

    @SuppressLint("MissingPermission")
    private fun fetchAndPinCurrentSpot() {
        val snapshot = ShiftStateStore.read(this)
        NativeLocationHelper.fetchFreshOrCachedFix(this) { fix ->
            if (fix != null && DoorstepPinStore.isValidCoordinate(fix.lat, fix.lng)) {
                DoorstepPinStore.upsertPin(
                    context = this,
                    lat = fix.lat,
                    lng = fix.lng,
                    platform = snapshot.platform,
                )
                Toast.makeText(this, "Spot pinned for Google Maps", Toast.LENGTH_SHORT).show()
                renderShiftState()
                renderDebugAndVoiceControls()
            } else {
                Toast.makeText(
                    this,
                    "Unable to read GPS location right now. Make sure Location is turned on.",
                    Toast.LENGTH_LONG,
                ).show()
            }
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

    private fun requestPermissionsAndStartShift() {
        val needed = mutableListOf<String>()
        if (!hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (!hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)) {
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isEmpty()) {
            ShiftLocationService.start(this, platform = "Multi-App")
            Toast.makeText(this, "Shift started", Toast.LENGTH_SHORT).show()
            renderShiftState()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun renderShiftState() {
        val snapshot = ShiftStateStore.read(this)
        val milesText = String.format(Locale.US, "%.2f mi", snapshot.totalMiles)
        tvTrackedMiles.text = milesText

        if (snapshot.isActive) {
            val elapsedMs = if (snapshot.startedAtMs > 0L) {
                (System.currentTimeMillis() - snapshot.startedAtMs).coerceAtLeast(0L)
            } else {
                0L
            }
            val elapsedLabel = ShiftReminderEvaluator.formatElapsedDuration(elapsedMs)
            val isOver12h = ShiftReminderEvaluator.isShiftOver12Hours(snapshot)
            tvShiftStatus.text = "${getString(R.string.status_active_shift)} · $elapsedLabel"
            tvShiftStatus.setTextColor(
                ContextCompat.getColor(this, if (isOver12h) R.color.gc_amber else R.color.gc_emerald),
            )
            tvShiftMeta.text = when {
                isOver12h ->
                    "Shift active for $elapsedLabel — open GigCompanion to trim end time or end shift."
                snapshot.advancedDebugMode -> {
                    val geo = snapshot.lastGeohash?.let { " · $it" } ?: ""
                    "Tracking shift miles · ${snapshot.fixCount} GPS updates$geo"
                }
                else -> "Tracking your tax miles automatically while you deliver."
            }
            btnToggleShift.text = getString(R.string.cta_stop_shift)
            btnToggleShift.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.gc_crimson))
        } else {
            tvShiftStatus.text = getString(R.string.status_standby)
            tvShiftStatus.setTextColor(ContextCompat.getColor(this, R.color.gc_amber))
            tvShiftMeta.text = getString(R.string.shift_standby_hint)
            btnToggleShift.text = getString(R.string.cta_start_shift)
            btnToggleShift.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.gc_surface_border))
        }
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

    private fun renderDebugAndVoiceControls() {
        val advancedDebug = ShiftStateStore.isAdvancedDebugMode(this)
        if (switchAdvancedDebug.isChecked != advancedDebug) {
            switchAdvancedDebug.isChecked = advancedDebug
        }
        val promptOnLaunch = ShiftStateStore.isPromptShiftOnGigAppOpenEnabled(this)
        if (switchPromptOnGigAppOpen.isChecked != promptOnLaunch) {
            switchPromptOnGigAppOpen.isChecked = promptOnLaunch
        }

        val ttsEnabled = ShiftStateStore.isTtsEnabled(this)
        btnToggleTts.text = getString(if (ttsEnabled) R.string.cta_tts_on else R.string.cta_tts_off)

        val debugVis = if (advancedDebug) View.VISIBLE else View.GONE
        btnBridgeSync.visibility = debugVis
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
            setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.gc_obsidian_bg))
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
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.gc_text_primary))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val subtitleTv = TextView(this).apply {
            text = spec.subtitle
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.gc_text_muted))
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
                rootScrollView.post { startRerunInitialSetup() }
            }
            GigCompanionBridge.isPermissionsUri(data.scheme, data.host) && !gateParam.isNullOrEmpty() -> {
                focusPermissionsCard()
                rootScrollView.post { handleDirectHealthGateFix(gateParam) }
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
        NativeLocationHelper.fetchQuickFixForLaunch(this) { fix ->
            GigCompanionBridge.openTwa(this, Uri.parse(returnUrl), nativeFix = fix)
        }
    }

    private fun focusPermissionsCard() {
        renderAutoCapturePermissionStatus()
        rootScrollView.post {
            rootScrollView.smoothScrollTo(0, cardAutoCapturePermissions.top)
        }
    }

    private fun startRerunInitialSetup() {
        awaitingSettingsReturnForSetup = false
        activeSetupSession = FeaturePermissionRegistry.startRerunSetupSession(this)
        showCurrentSetupStep()
    }

    private fun advanceSetupSessionAndShowNext() {
        val current = activeSetupSession ?: return
        val next = current.advance()
        if (next.isComplete) {
            activeSetupSession = null
            renderAutoCapturePermissionStatus()
            Toast.makeText(this, "Initial setup complete", Toast.LENGTH_SHORT).show()
            val returnUrl = pendingReturnUrl
            if (returnUrl != null) {
                MaterialAlertDialogBuilder(this)
                    .setTitle("Permissions Setup Complete")
                    .setMessage("Manual Offer Check, Doorstep Pins, and any enabled auto-capture helpers are ready.")
                    .setPositiveButton("Return to GigCompanion") { dialog, _ ->
                        dialog.dismiss()
                        NativeLocationHelper.fetchQuickFixForLaunch(this) { fix ->
                            GigCompanionBridge.openTwa(this, Uri.parse(returnUrl), nativeFix = fix)
                        }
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
                currentRoute = "android/MainActivity",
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
}
