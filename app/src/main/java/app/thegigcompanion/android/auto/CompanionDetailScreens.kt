package app.thegigcompanion.android.auto

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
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
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.tax.MileageRateConfig
import app.thegigcompanion.capture.ActiveTripStore
import app.thegigcompanion.capture.DropOffPinDraft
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
            "Shift Active · ${snapshot.platform}"
        } else {
            "Ready to Drive · ${snapshot.vehiclePreset.displayName}"
        }
        val milesText = String.format(Locale.US, "%.2f mi tracked", snapshot.totalMiles)
        val earningsLine = if (snapshot.earningsUsd > 0.0 || snapshot.netPerHourUsd > 0.0) {
            String.format(
                Locale.US,
                "$%.2f earned · $%.0f/hr (%d orders)",
                snapshot.earningsUsd,
                snapshot.netPerHourUsd,
                snapshot.acceptedOrders,
            )
        } else {
            "Tax deduction: ${MileageRateConfig.periodFor().rateLabel} active automatically"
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

        val voiceStateLabel = if (snapshot.ttsEnabled) "Voice Alerts: On" else "Voice Alerts: Muted"
        val pinSummaryLine = if (savedPinCount > 0) {
            "$savedPinCount saved drop-off spots · $voiceStateLabel"
        } else {
            "Tap Pin This Spot at any tricky gate · $voiceStateLabel"
        }

        val toggleAction = Action.Builder()
            .setTitle(if (snapshot.isActive) "End Shift" else "Start Shift")
            .setBackgroundColor(if (snapshot.isActive) CarBrand.CRIMSON else CarBrand.EMERALD)
            .setOnClickListener {
                if (snapshot.isActive) {
                    ShiftLocationService.stop(carContext)
                    CarToast.makeText(carContext, "Shift ended", CarToast.LENGTH_SHORT).show()
                    invalidate()
                } else if (hasLocationPermission()) {
                    ShiftLocationService.start(carContext, snapshot.platform)
                    CarToast.makeText(carContext, "Shift started", CarToast.LENGTH_SHORT).show()
                    invalidate()
                } else {
                    CarToast.makeText(
                        carContext,
                        "Allow Location on your phone to start tracking",
                        CarToast.LENGTH_LONG,
                    ).show()
                }
            }
            .build()

        val secondaryAction = if (snapshot.advancedDebugMode) {
            Action.Builder()
                .setTitle("Test Alert")
                .setOnClickListener {
                    val anchorLat = snapshot.lastLat ?: AutoCompanionHelper.DEFAULT_ANCHOR_LAT
                    val anchorLng = snapshot.lastLng ?: AutoCompanionHelper.DEFAULT_ANCHOR_LNG
                    val testOffer = snapshot.activeOffer ?: ActiveOfferSnapshot(
                        title = "Dining Corridor",
                        platform = snapshot.platform,
                        payoutUsd = 26.50,
                        miles = 4.6,
                        netPerHourUsd = 86.0,
                        gradeLetter = "S",
                        notes = "Test voice & banner alert",
                        lat = anchorLat + 0.008,
                        lng = anchorLng + 0.006,
                    )
                    val (spoke, posted) = CarAlertCoordinator.announceOffer(
                        context = carContext,
                        offer = testOffer,
                        forceSpeak = true,
                    )
                    val msg = when {
                        spoke && posted -> "Voice + heads-up banner sent"
                        spoke -> "Voice alert spoken (enable Notifications for banner)"
                        else -> "Alert triggered"
                    }
                    CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                }
                .build()
        } else {
            Action.Builder()
                .setTitle("Pin Spot")
                .setOnClickListener {
                    val lat = snapshot.lastLat
                    val lng = snapshot.lastLng
                    if (lat != null && lng != null && DoorstepPinStore.isValidCoordinate(lat, lng)) {
                        val trip = ActiveTripStore.currentDropOff()
                        DoorstepPinStore.upsertPin(
                            context = carContext,
                            addressKey = trip?.addressKey,
                            lat = lat,
                            lng = lng,
                            platform = snapshot.platform,
                            privateNote = trip?.let(DropOffPinDraft::noteFor),
                        )
                        CarToast.makeText(carContext, "Spot pinned", CarToast.LENGTH_SHORT).show()
                        invalidate()
                    } else {
                        CarToast.makeText(
                            carContext,
                            "Start shift first to pin your current spot",
                            CarToast.LENGTH_SHORT,
                        ).show()
                    }
                }
                .build()
        }

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (snapshot.ttsEnabled) "Mute Voice" else "Voice On")
                    .setOnClickListener {
                        val next = ShiftStateStore.toggleTtsEnabled(carContext)
                        if (!next) CarTtsManager.stop()
                        CarToast.makeText(
                            carContext,
                            if (next) "Voice alerts on" else "Voice alerts muted",
                            CarToast.LENGTH_SHORT,
                        ).show()
                        invalidate()
                    }
                    .build(),
            )
            .build()

        val paneBuilder = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(statusTitle)
                    .addText(milesText)
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("Earnings & Tax Rate")
                    .addText(earningsLine)
                    .build(),
            )

        if (snapshot.advancedDebugMode) {
            paneBuilder.addRow(
                Row.Builder()
                    .setTitle("GPS Diagnostics")
                    .addText(gpsDebugLine)
                    .build(),
            )
        }

        paneBuilder
            .addRow(
                Row.Builder()
                    .setTitle("Saved Spots & Voice")
                    .addText(pinSummaryLine)
                    .build(),
            )
            .addAction(toggleAction)
            .addAction(secondaryAction)

        return PaneTemplate.Builder(paneBuilder.build())
            .setTitle("Shift Overview")
            .setHeaderAction(Action.BACK)
            .setActionStrip(actionStrip)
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
            val rowTitle = AutoCompanionHelper.formatCarPinTitle(pin, distMiles = distMiles, maxChars = 38)
            val notePreview = AutoCompanionHelper.truncateForCar(
                pin.notes ?: "Exact GPS doorstep saved",
                44,
            )
            val distText = if (rowTitle.startsWith("Doorstep Pin · ")) {
                notePreview
            } else {
                String.format(Locale.US, "%.1f mi · %s", distMiles, notePreview)
            }
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(rowTitle)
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
        val advancedDebug = ShiftStateStore.isAdvancedDebugMode(carContext)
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
            pin.notes ?: "Exact drop-off spot saved for Google Maps.",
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

        val readNoteAction = Action.Builder()
            .setTitle("Read Note")
            .setOnClickListener {
                val (spoke, posted) = CarAlertCoordinator.announceDoorstepArrival(
                    context = carContext,
                    pin = pin,
                    forceSpeak = true,
                )
                val feedback = if (spoke && posted) {
                    "Reading note aloud"
                } else {
                    "Reading drop-off note"
                }
                CarToast.makeText(carContext, feedback, CarToast.LENGTH_SHORT).show()
            }
            .build()

        val cleanAddressText = if (AutoCompanionHelper.isRawCoordinateLabel(pin.addressKey)) {
            pin.platform?.let { "Saved via $it · Exact GPS ready" } ?: "Exact GPS drop-off saved"
        } else {
            AutoCompanionHelper.truncateForCar(pin.addressKey, 64)
        }

        val paneBuilder = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(AutoCompanionHelper.formatCarPinTitle(pin, maxChars = 40))
                    .addText(cleanAddressText)
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle("Gate & Drop-Off Notes")
                    .addText(notesText)
                    .build(),
            )

        if (advancedDebug) {
            paneBuilder.addRow(
                Row.Builder()
                    .setTitle("Saved GPS Coordinates")
                    .addText(coordsText)
                    .build(),
            )
        } else {
            paneBuilder.addRow(
                Row.Builder()
                    .setTitle("Google Maps Ready")
                    .addText("Tap Navigate to route straight to this door.")
                    .build(),
            )
        }

        paneBuilder
            .addAction(navAction)
            .addAction(readNoteAction)

        return PaneTemplate.Builder(paneBuilder.build())
            .setTitle(if (pin.isSample) "Saved Spot (Sample)" else "Saved Spot")
            .setHeaderAction(Action.BACK)
            .build()
    }
}
