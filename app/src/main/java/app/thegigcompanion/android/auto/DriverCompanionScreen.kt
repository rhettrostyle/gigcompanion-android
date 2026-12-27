package app.thegigcompanion.android.auto

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.thegigcompanion.android.R
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.ActiveTrip
import app.thegigcompanion.capture.ActiveTripStore

internal fun hasCarLocationPermission(carContext: CarContext): Boolean =
    listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any {
        ContextCompat.checkSelfPermission(carContext, it) == PackageManager.PERMISSION_GRANTED
    }

private fun carIcon(carContext: CarContext, icon: CarRowIcon): CarIcon {
    val res = when (icon) {
        CarRowIcon.MONEY -> R.drawable.ic_car_money
        CarRowIcon.CLOCK -> R.drawable.ic_car_clock
        CarRowIcon.CHECK -> R.drawable.ic_car_check
        CarRowIcon.PLACE -> R.drawable.ic_shift_location
        CarRowIcon.PERSON -> R.drawable.ic_car_person
        CarRowIcon.NOTES -> R.drawable.ic_car_notes
    }
    return CarIcon.Builder(IconCompat.createWithResource(carContext, res)).setTint(CarBrand.EMERALD).build()
}

private fun CarRow.toBuilder(carContext: CarContext): Row.Builder {
    val builder = Row.Builder().setTitle(title)
    lines.forEach { builder.addText(it) }
    builder.setImage(carIcon(carContext, icon), Row.IMAGE_TYPE_ICON)
    return builder
}

/**
 * Android Auto home screen: an information panel with the dash so far. It has no map of its own; Android
 * Auto decides whether to show it next to Google Maps.
 * Opens [TripScreen] by itself when an order starts, and comes back when it ends.
 */
class DriverCompanionScreen(carContext: CarContext) : Screen(carContext) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastOpenedTripId: Long? = null
    private var shownRows: List<CarRow>? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshIfChanged() }
    private val tripListener = ActiveTripStore.Listener { mainHandler.post { onTripMaybeChanged() } }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                ShiftStateStore.registerListener(carContext, prefsListener)
                ActiveTripStore.addListener(tripListener)
                invalidate()
                mainHandler.post { openNewTrip() }
            }

            override fun onStop(owner: LifecycleOwner) {
                ShiftStateStore.unregisterListener(carContext, prefsListener)
                ActiveTripStore.removeListener(tripListener)
                mainHandler.removeCallbacksAndMessages(null)
            }
        })
    }

    private fun currentRows(): List<CarRow> = DashReviewContent.rows(
        snapshot = ShiftStateStore.read(carContext),
        nowMs = System.currentTimeMillis(),
    )

    /** GPS writes state every few seconds; only redraw when the driver would see a difference. */
    private fun refreshIfChanged() {
        if (currentRows() != shownRows) invalidate()
    }

    private fun onTripMaybeChanged() {
        invalidate()
        openNewTrip()
    }

    /** Opens each trip once, so a driver who taps Back is not pulled in again. */
    private fun openNewTrip() {
        val trip = ActiveTripStore.current() ?: return
        if (trip.tripId == lastOpenedTripId || screenManager.top !== this) return
        openTrip(trip)
    }

    private fun openTrip(trip: ActiveTrip) {
        lastOpenedTripId = trip.tripId
        screenManager.push(TripScreen(carContext, trip))
    }

    override fun onGetTemplate(): Template {
        val rows = currentRows()
        shownRows = rows
        val isShiftActive = ShiftStateStore.read(carContext).isActive
        val trip = ActiveTripStore.current()

        val pane = Pane.Builder()
        rows.forEach { pane.addRow(it.toBuilder(carContext).build()) }
        pane.addAction(
            Action.Builder()
                .setTitle(if (isShiftActive) CarCopy.SHIFT_DETAILS else CarCopy.START_SHIFT)
                .setBackgroundColor(CarBrand.EMERALD)
                .setOnClickListener {
                    if (isShiftActive) screenManager.push(ShiftDetailScreen(carContext)) else startShift()
                }
                .build(),
        )
        pane.addAction(
            Action.Builder()
                .setTitle(CarCopy.SAVED_PINS)
                .setOnClickListener { screenManager.push(DoorstepPinListScreen(carContext)) }
                .build(),
        )

        val template = PaneTemplate.Builder(pane.build())
            .setTitle(CarCopy.APP_TITLE)
            .setHeaderAction(Action.APP_ICON)
        if (trip != null) {
            val open = Action.Builder().setTitle(CarCopy.CURRENT_ORDER).setOnClickListener {
                ActiveTripStore.current()?.let { openTrip(it) }
            }
            template.setActionStrip(ActionStrip.Builder().addAction(open.build()).build())
        }
        return template.build()
    }

    private fun startShift() {
        val message = if (hasCarLocationPermission(carContext)) {
            ShiftLocationService.start(carContext, ShiftStateStore.read(carContext).platform)
            "Shift started"
        } else {
            "When parked, allow Location on your phone"
        }
        CarToast.makeText(carContext, message, CarToast.LENGTH_LONG).show()
        invalidate()
    }
}

/** The current stop: where to, who for, and notes. Follows the live trip and closes when it ends. */
class TripScreen(carContext: CarContext, private var trip: ActiveTrip) : Screen(carContext) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val tripListener = ActiveTripStore.Listener { mainHandler.post { sync() } }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                ActiveTripStore.addListener(tripListener)
                mainHandler.post { sync() }
            }

            override fun onStop(owner: LifecycleOwner) {
                ActiveTripStore.removeListener(tripListener)
                mainHandler.removeCallbacksAndMessages(null)
            }
        })
    }

    private fun sync() {
        val latest = ActiveTripStore.current()
        if (latest == null || latest.tripId != trip.tripId) {
            finish()
        } else if (latest != trip) {
            trip = latest
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val pin = TripContent.matchingPin(trip, DoorstepPinStore.readSavedPins(carContext))
        val showCustomer = ShiftStateStore.isCarCustomerDetailsEnabled(carContext)
        val pane = Pane.Builder()
        TripContent.rows(trip, pin, showCustomer).forEach { pane.addRow(it.toBuilder(carContext).build()) }
        if (pin != null) {
            pane.addAction(
                Action.Builder()
                    .setTitle(CarCopy.NAVIGATE)
                    .setBackgroundColor(CarBrand.EMERALD)
                    .setOnClickListener {
                        AutoCompanionHelper.launchCarNavigation(carContext, "your saved pin", pin.lat, pin.lng)
                    }
                    .build(),
            )
        }
        TripContent.notesText(trip, pin)?.let { notes ->
            pane.addAction(
                Action.Builder()
                    .setTitle(CarCopy.READ_ALOUD)
                    .setOnClickListener { CarTtsManager.speak(carContext, notes, ignoreUserToggle = true) }
                    .build(),
            )
        }
        return PaneTemplate.Builder(pane.build())
            .setTitle(CarCopy.CURRENT_ORDER)
            .setHeaderAction(Action.BACK)
            .build()
    }
}
