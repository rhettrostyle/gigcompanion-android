package app.thegigcompanion.android.auto

import android.Manifest
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.tax.MileageRateConfig
import java.util.Locale

data class ShiftStatusCarSummary(
    val statusTitle: String,
    val statusDetail: String,
    val earningsTitle: String,
    val earningsDetail: String,
    val milesTitle: String,
    val milesDetail: String,
) {
    companion object {
        fun fromSnapshot(snapshot: ShiftSnapshot): ShiftStatusCarSummary {
            val statusTitle = if (snapshot.isActive) {
                "Shift Active · ${snapshot.platform}"
            } else {
                "Shift Inactive"
            }
            val statusDetail = if (snapshot.isActive) {
                "Live tracking active · ${snapshot.vehiclePreset.displayName}"
            } else {
                "Ready to drive · ${snapshot.vehiclePreset.displayName}"
            }

            val orderWord = if (snapshot.acceptedOrders == 1) "order" else "orders"
            val earningsTitle = String.format(
                Locale.US,
                "$%.2f earned · %d %s",
                snapshot.earningsUsd,
                snapshot.acceptedOrders,
                orderWord,
            )
            val earningsDetail = if (snapshot.netPerHourUsd > 0.0) {
                String.format(Locale.US, "$%.2f/hr net pace", snapshot.netPerHourUsd)
            } else if (snapshot.isActive) {
                "Completed orders sync automatically"
            } else {
                "Start a shift to track live earnings"
            }

            val milesTitle = String.format(Locale.US, "%.2f miles", snapshot.totalMiles)
            val milesDetail = if (snapshot.isActive) {
                "Background GPS mileage active"
            } else {
                val rate = MileageRateConfig.periodFor()
                "${rate.taxYear} IRS rate: ${rate.rateLabel}"
            }

            return ShiftStatusCarSummary(
                statusTitle = AutoCompanionHelper.truncateForCar(statusTitle, 44),
                statusDetail = AutoCompanionHelper.truncateForCar(statusDetail, 48),
                earningsTitle = AutoCompanionHelper.truncateForCar(earningsTitle, 44),
                earningsDetail = AutoCompanionHelper.truncateForCar(earningsDetail, 48),
                milesTitle = AutoCompanionHelper.truncateForCar(milesTitle, 44),
                milesDetail = AutoCompanionHelper.truncateForCar(milesDetail, 48),
            )
        }
    }
}

/**
 * Android Auto `IOT` root screen (`PaneTemplate`) showing live shift status:
 * active/inactive state, earnings, tracked miles, and completed order count
 * from [ShiftStateStore].
 */
class DriverCompanionScreen(carContext: CarContext) : Screen(carContext) {

    private val stateListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        invalidate()
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                ShiftStateStore.registerListener(carContext, stateListener)
                invalidate()
            }

            override fun onStop(owner: LifecycleOwner) {
                ShiftStateStore.unregisterListener(carContext, stateListener)
            }
        })
    }

    override fun onGetTemplate(): Template {
        val snapshot = ShiftStateStore.read(carContext)
        val summary = ShiftStatusCarSummary.fromSnapshot(snapshot)

        val toggleShiftAction = Action.Builder()
            .setTitle(if (snapshot.isActive) "End Shift" else "Start Shift")
            .setBackgroundColor(if (snapshot.isActive) CarColor.RED else CarColor.GREEN)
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

        val savedPinsAction = Action.Builder()
            .setTitle("Saved Pins")
            .setOnClickListener {
                screenManager.push(DoorstepPinListScreen(carContext))
            }
            .build()

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle("Refresh")
                    .setOnClickListener { invalidate() }
                    .build(),
            )
            .build()

        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(summary.statusTitle)
                    .addText(summary.statusDetail)
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle(summary.earningsTitle)
                    .addText(summary.earningsDetail)
                    .build(),
            )
            .addRow(
                Row.Builder()
                    .setTitle(summary.milesTitle)
                    .addText(summary.milesDetail)
                    .build(),
            )
            .addAction(toggleShiftAction)
            .addAction(savedPinsAction)
            .build()

        return PaneTemplate.Builder(pane)
            .setTitle("GigCompanion")
            .setHeaderAction(Action.APP_ICON)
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
