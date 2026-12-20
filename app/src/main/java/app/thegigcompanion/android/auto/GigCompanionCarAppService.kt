package app.thegigcompanion.android.auto

import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/**
 * Android Auto Car App Library entrypoint (`androidx.car.app.category.POI`).
 *
 * Allows all hosts in debug builds for Desktop Head Unit (DHU) and sideloaded
 * Android Auto Developer Mode testing, and uses the official Car App allowlist
 * in release builds.
 */
class GigCompanionCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        return if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(): Session = GigCompanionCarSession()
}
