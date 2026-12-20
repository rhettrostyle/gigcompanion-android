package app.thegigcompanion.android

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.twa.GigCompanionBridge
import com.google.android.material.button.MaterialButton
import java.util.Locale

/**
 * Native v1.1a Companion Shell:
 * - Launches the full-screen Trusted Web Activity (`https://thegigcompanion.app/app`)
 * - Requests foreground location & notification permissions
 * - Starts/stops [ShiftLocationService] so GPS mileage survives switching to gig apps
 * - Exposes a shift bridge deep-link hook ready for `window.gigCompanionBridge.onShiftStateChange`
 */
class MainActivity : AppCompatActivity() {

    private lateinit var tvShiftStatus: TextView
    private lateinit var tvTrackedMiles: TextView
    private lateinit var tvShiftMeta: TextView
    private lateinit var tvPermissionSummary: TextView
    private lateinit var btnOpenTwa: MaterialButton
    private lateinit var btnToggleShift: MaterialButton
    private lateinit var btnBridgeSync: MaterialButton

    private val shiftPrefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        runOnUiThread { renderShiftState() }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val fineGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val coarseGranted = grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)

        renderPermissionSummary()
        if (fineGranted || coarseGranted) {
            ShiftLocationService.start(this, platform = "Multi-App")
            Toast.makeText(this, "Shift started", Toast.LENGTH_SHORT).show()
            renderShiftState()
        } else {
            Toast.makeText(
                this,
                "Location permission is required to track shift miles.",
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
        tvPermissionSummary = findViewById(R.id.tvPermissionSummary)
        btnOpenTwa = findViewById(R.id.btnOpenTwa)
        btnToggleShift = findViewById(R.id.btnToggleShift)
        btnBridgeSync = findViewById(R.id.btnBridgeSync)

        btnOpenTwa.setOnClickListener {
            GigCompanionBridge.openTwa(this)
        }

        btnToggleShift.setOnClickListener {
            val current = ShiftStateStore.read(this)
            if (current.isActive) {
                ShiftLocationService.stop(this)
                Toast.makeText(this, "Shift stopped", Toast.LENGTH_SHORT).show()
                renderShiftState()
            } else {
                requestPermissionsAndStartShift()
            }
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
    }

    override fun onStart() {
        super.onStart()
        ShiftStateStore.registerListener(this, shiftPrefListener)
        renderShiftState()
        renderPermissionSummary()
    }

    override fun onStop() {
        ShiftStateStore.unregisterListener(this, shiftPrefListener)
        super.onStop()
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
            tvShiftMeta.text = "Tracking shift miles · ${snapshot.fixCount} GPS updates"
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

    private fun renderPermissionSummary() {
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
        tvPermissionSummary.text =
            "Location: $fine · Notifications: $notif · Doorstep Pins: $pinLabel\n" +
                "Shift miles keep tracking while you switch to delivery apps or Google Maps."
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}
