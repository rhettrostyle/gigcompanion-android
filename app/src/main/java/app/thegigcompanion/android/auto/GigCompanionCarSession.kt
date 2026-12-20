package app.thegigcompanion.android.auto

import android.content.Intent
import androidx.car.app.Screen
import androidx.car.app.Session

/**
 * Android Auto session hosting GigCompanion's POI companion screen.
 */
class GigCompanionCarSession : Session() {
    override fun onCreateScreen(intent: Intent): Screen = DriverCompanionScreen(carContext)
}
