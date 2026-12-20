package app.thegigcompanion.android.auto

import android.content.Intent
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ShiftStateStore

/**
 * Android Auto session hosting GigCompanion's POI companion screen, pre-warming
 * car-speaker TTS, and routing `CarAppExtender` heads-up banner taps cleanly.
 */
class GigCompanionCarSession : Session() {

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                CarTtsManager.init(carContext)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                CarTtsManager.stop()
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen {
        val rootScreen = DriverCompanionScreen(carContext)
        handleBannerIntent(intent, pushOnTop = false)
        return rootScreen
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleBannerIntent(intent, pushOnTop = true)
    }

    private fun handleBannerIntent(intent: Intent, pushOnTop: Boolean) {
        if (intent.action != CarNotificationHelper.ACTION_OPEN_CAR_ALERT) return

        val alertType = intent.getStringExtra(CarNotificationHelper.EXTRA_ALERT_TYPE)
        val pinId = intent.getStringExtra(CarNotificationHelper.EXTRA_PIN_ID)
        val navLabel = intent.getStringExtra(CarNotificationHelper.EXTRA_NAV_LABEL) ?: "Saved Pin"
        val hasCoords =
            intent.hasExtra(CarNotificationHelper.EXTRA_NAV_LAT) &&
                intent.hasExtra(CarNotificationHelper.EXTRA_NAV_LNG)
        val lat = if (hasCoords) intent.getDoubleExtra(CarNotificationHelper.EXTRA_NAV_LAT, Double.NaN) else null
        val lng = if (hasCoords) intent.getDoubleExtra(CarNotificationHelper.EXTRA_NAV_LNG, Double.NaN) else null

        if (alertType == CarNotificationHelper.ALERT_TYPE_DOORSTEP && !pinId.isNullOrBlank()) {
            val snapshot = ShiftStateStore.read(carContext)
            val anchorLat = snapshot.lastLat ?: AutoCompanionHelper.DEFAULT_ANCHOR_LAT
            val anchorLng = snapshot.lastLng ?: AutoCompanionHelper.DEFAULT_ANCHOR_LNG
            val matched = DoorstepPinStore.readDisplayPins(carContext, anchorLat, anchorLng)
                .firstOrNull { it.id == pinId }
            if (matched != null && pushOnTop) {
                carContext.getCarService(androidx.car.app.ScreenManager::class.java)
                    .push(DoorstepPinDetailScreen(carContext, matched))
                return
            }
        }

        if (lat != null && lng != null && DoorstepPinStore.isValidCoordinate(lat, lng)) {
            AutoCompanionHelper.launchCarNavigation(
                carContext = carContext,
                destinationLabel = navLabel,
                lat = lat,
                lng = lng,
            )
        }
    }
}
