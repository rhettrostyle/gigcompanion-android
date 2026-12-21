package app.thegigcompanion.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.auto.AutoCompanionHelper
import app.thegigcompanion.android.auto.CarAlertCoordinator
import app.thegigcompanion.android.auto.CarNotificationHelper
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.android.twa.GigCompanionBridge
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import java.util.Locale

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
    private lateinit var switchAdvancedDebug: MaterialSwitch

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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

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
        switchAdvancedDebug = findViewById(R.id.switchAdvancedDebug)

        CarTtsManager.init(this)
        CarNotificationHelper.ensureAlertChannel(this)

        btnOpenTwa.setOnClickListener {
            GigCompanionBridge.openTwa(this)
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
            GigCompanionBridge.openTwa(this, deepLink)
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

        switchAdvancedDebug.setOnCheckedChangeListener { _, isChecked ->
            if (ShiftStateStore.isAdvancedDebugMode(this) != isChecked) {
                ShiftStateStore.setAdvancedDebugMode(this, isChecked)
                renderShiftState()
                renderDebugAndVoiceControls()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ShiftStateStore.registerListener(this, shiftPrefListener)
        renderShiftState()
        renderVehiclePresets()
        renderDebugAndVoiceControls()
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
        val client = LocationServices.getFusedLocationProviderClient(this)

        fun savePinFromLocation(lat: Double, lng: Double, accuracyMeters: Float?) {
            DoorstepPinStore.upsertPin(
                context = this,
                lat = lat,
                lng = lng,
                platform = snapshot.platform,
            )
            if (accuracyMeters != null) {
                ShiftStateStore.recordFix(this, lat, lng, accuracyMeters)
            }
            Toast.makeText(this, "Spot pinned for Google Maps", Toast.LENGTH_SHORT).show()
            renderShiftState()
            renderDebugAndVoiceControls()
        }

        val highAccToken = CancellationTokenSource()
        client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, highAccToken.token)
            .addOnSuccessListener { freshLoc ->
                if (freshLoc != null && DoorstepPinStore.isValidCoordinate(freshLoc.latitude, freshLoc.longitude)) {
                    savePinFromLocation(freshLoc.latitude, freshLoc.longitude, freshLoc.accuracy)
                    return@addOnSuccessListener
                }
                // Fallback 1: cached lastLocation
                client.lastLocation.addOnSuccessListener { cachedLoc ->
                    if (cachedLoc != null && DoorstepPinStore.isValidCoordinate(cachedLoc.latitude, cachedLoc.longitude)) {
                        savePinFromLocation(cachedLoc.latitude, cachedLoc.longitude, cachedLoc.accuracy)
                        return@addOnSuccessListener
                    }
                    // Fallback 2: balanced power (Wi-Fi/cell fused indoor fix)
                    val balancedToken = CancellationTokenSource()
                    client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, balancedToken.token)
                        .addOnSuccessListener { balancedLoc ->
                            if (balancedLoc != null && DoorstepPinStore.isValidCoordinate(balancedLoc.latitude, balancedLoc.longitude)) {
                                savePinFromLocation(balancedLoc.latitude, balancedLoc.longitude, balancedLoc.accuracy)
                            } else if (snapshot.lastLat != null && snapshot.lastLng != null &&
                                DoorstepPinStore.isValidCoordinate(snapshot.lastLat, snapshot.lastLng)
                            ) {
                                savePinFromLocation(snapshot.lastLat, snapshot.lastLng, null)
                            } else {
                                Toast.makeText(
                                    this,
                                    "Unable to read GPS location right now. Make sure Location is turned on.",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                        .addOnFailureListener {
                            Toast.makeText(this, "Unable to read GPS location right now.", Toast.LENGTH_SHORT).show()
                        }
                }.addOnFailureListener {
                    Toast.makeText(this, "Unable to read GPS location right now.", Toast.LENGTH_SHORT).show()
                }
            }
            .addOnFailureListener {
                Toast.makeText(this, "Unable to read GPS location right now.", Toast.LENGTH_SHORT).show()
            }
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
            tvShiftStatus.text = getString(R.string.status_active_shift)
            tvShiftStatus.setTextColor(ContextCompat.getColor(this, R.color.gc_emerald))
            tvShiftMeta.text = if (snapshot.advancedDebugMode) {
                val geo = snapshot.lastGeohash?.let { " · $it" } ?: ""
                "Tracking shift miles · ${snapshot.fixCount} GPS updates$geo"
            } else {
                "Tracking your tax miles automatically while you deliver."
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
}
