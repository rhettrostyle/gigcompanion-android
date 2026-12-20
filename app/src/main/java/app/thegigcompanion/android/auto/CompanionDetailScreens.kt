package app.thegigcompanion.android.auto

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import java.util.Locale

/**
 * `PaneTemplate` showing full active shift metrics + v1.1a GPS/geohash developer readouts
 * with a primary Start/Stop Shift toggle button (strictly <= 4 rows, <= 2 actions).
 */
class ShiftDetailScreen(carContext: CarContext) : Screen(carContext) {

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        invalidate()
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                ShiftStateStore.registerListener(carContext, listener)
                DoorstepPinStore.registerListener(carContext, listener)
                invalidate()
            }

            override fun onStop(owner: LifecycleOwner) {
                ShiftStateStore.unregisterListener(carContext, listener)
                DoorstepPinStore.unregisterListener(carContext, listener)
            }
        })
    }

    override fun onGetTemplate(): Template {
        val snapshot = ShiftStateStore.read(carContext)
        val savedPinCount = DoorstepPinStore.readSavedPins(carContext).size

        val statusTitle = if (snapshot.isActive) {
            "Active Shift · ${snapshot.platform}"
        } else {
            "Standby · ${snapshot.platform}"
        }
        val milesText = String.format(Locale.US, "%.2f mi tracked", snapshot.totalMiles)
        val earningsLine = if (snapshot.earningsUsd > 0.0 || snapshot.netPerHourUsd > 0.0) {
            String.format(
                Locale.US,
                "$%.2f earned · $%.0f/hr net (%d orders)",
                snapshot.earningsUsd,
                snapshot.netPerHourUsd,
                snapshot.acceptedOrders,
            )
        } else {
            "Log offers in cockpit to sync earnings & $/hr"
        }

        val gpsDebugLine = if (snapshot.lastLat != null && snapshot.lastLng != null) {
            String.format(
                Locale.US,
                "%d GPS fixes · %s · %.4f, %.4f",
                snapshot.fixCount,
                snapshot.lastGeohash ?: "geo",
                snapshot.lastLat,
                snapshot.lastLng,
            )
        } else {
            "${snapshot.fixCount} GPS fixes · Waiting for location lock"
        }

        val pinSummaryLine = if (savedPinCount > 0) {
            "$savedPinCount saved doorstep pins synced for exact handoff"
        } else {
            "Sample pins active · Save pins in cockpit for D1 sync"
        }

        val toggleAction = Action.Builder()
            .setTitle(if (snapshot.isActive) "Stop Shift" else "Start Shift")
            .setBackgroundColor(if (snapshot.isActive) CarColor.RED else CarColor.GREEN)
            .setOnClickListener {
                if (snapshot.isActive) {
                    ShiftLocationService.stop(carContext)
                    CarToast.makeText(carContext, "Shift stopped", CarToast.LENGTH_SHORT).show()
                    invalidate()
                } else if (hasLocationPermission()) {
                    ShiftLocationService.start(carContext, snapshot.platform)
                    CarToast.makeText(carContext, "Background GPS shift started", CarToast.LENGTH_SHORT).show()
                    invalidate()
                } else {
                    CarToast.makeText(
                        carContext,
                        "Grant Location permission on phone to start shift",
                        CarToast.LENGTH_LONG,
                    ).show()
                }
            }
            .build()

        val refreshAction = Action.Builder()
            .setTitle("Refresh")
            .setOnClickListener { invalidate() }
            .build()

        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(statusTitle)
                    .addText(milesText)
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("Earnings & Pace")
                    .addText(earningsLine)
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("v1.1a GPS Telemetry")
                    .addText(gpsDebugLine)
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("Exact Doorstep Pins")
                    .addText(pinSummaryLine)
                    .build(),
            )
            .addAction(toggleAction)
            .addAction(refreshAction)
            .build()

        return PaneTemplate.Builder(pane)
            .setTitle("Shift Overview")
            .setHeaderAction(Action.BACK)
            .build()
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            carContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            carContext,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }
}

/**
 * `ListTemplate` browsing saved Doorstep Pins so drivers can inspect full notes in
 * [DoorstepPinDetailScreen] before launching Google Maps navigation.
 */
class DoorstepPinListScreen(carContext: CarContext) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val snapshot = ShiftStateStore.read(carContext)
        val anchorLat = snapshot.lastLat ?: AutoCompanionHelper.DEFAULT_ANCHOR_LAT
        val anchorLng = snapshot.lastLng ?: AutoCompanionHelper.DEFAULT_ANCHOR_LNG
        val pins = DoorstepPinStore.readDisplayPins(carContext, anchorLat, anchorLng)
        val maxItems = AutoCompanionHelper.resolveListLimit(carContext)

        val listBuilder = ItemList.Builder()
            .setNoItemsMessage("No saved Doorstep Pins yet. Save one from the cockpit.")

        for (pin in pins.take(maxItems)) {
            val distMiles = GeoMath.haversineMiles(anchorLat, anchorLng, pin.lat, pin.lng)
            val notePreview = AutoCompanionHelper.truncateForCar(
                pin.notes ?: "Exact GPS doorstep saved",
                52,
            )
            val distText = String.format(Locale.US, "%.1f mi · %s", distMiles, notePreview)
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(AutoCompanionHelper.truncateForCar(pin.displayTitle(), 44))
                    .addText(distText)
                    .setBrowsable(true)
                    .setOnClickListener {
                        screenManager.push(DoorstepPinDetailScreen(carContext, pin))
                    }
                    .build(),
            )
        }

        return ListTemplate.Builder()
            .setTitle("Saved Doorstep Pins")
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}

/**
 * `PaneTemplate` detail view for a single saved Doorstep Pin with a color-coded primary
 * "Navigate to Exact Pin" action launching `google.navigation:q=lat,lng&mode=d`.
 */
class DoorstepPinDetailScreen(
    carContext: CarContext,
    private val pin: DoorstepPinRecord,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val colorKey = AutoCompanionHelper.resolvePinColorKey(pin)
        val primaryColor = AutoCompanionHelper.toCarColor(colorKey)
        val coordsText = String.format(
            Locale.US,
            "%.6f, %.6f%s",
            pin.lat,
            pin.lng,
            pin.platform?.let { " · $it" } ?: "",
        )
        val notesText = AutoCompanionHelper.truncateForCar(
            pin.notes ?: "Exact standing GPS coordinate saved for this doorstep.",
            120,
        )

        val navAction = Action.Builder()
            .setTitle("Navigate")
            .setBackgroundColor(primaryColor)
            .setOnClickListener {
                AutoCompanionHelper.launchCarNavigation(
                    carContext = carContext,
                    destinationLabel = pin.displayTitle(),
                    lat = pin.lat,
                    lng = pin.lng,
                )
            }
            .build()

        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(AutoCompanionHelper.truncateForCar(pin.label ?: "Exact Doorstep Pin", 42))
                    .addText(AutoCompanionHelper.truncateForCar(pin.addressKey, 64))
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("Gate & Drop-Off Notes")
                    .addText(notesText)
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("Saved GPS Pin")
                    .addText(coordsText)
                    .build(),
            )
            .addAction(navAction)
            .build()

        return PaneTemplate.Builder(pane)
            .setTitle(if (pin.isSample) "Doorstep Pin (Sample)" else "Doorstep Pin")
            .setHeaderAction(Action.BACK)
            .build()
    }
}
