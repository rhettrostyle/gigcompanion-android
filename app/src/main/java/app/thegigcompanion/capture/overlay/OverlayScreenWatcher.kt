package app.thegigcompanion.capture.overlay

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration

/**
 * Moves the floating overlays back into place when the screen size changes: folding or unfolding a
 * foldable, rotating, or split screen. Overlay windows keep their old size and position otherwise.
 */
object OverlayScreenWatcher {
    private var lastScreen: Triple<Int, Int, Float>? = null

    /** Safe to call every time an overlay is shown; registers once per process. Main thread only. */
    fun ensureWatching(context: Context) {
        if (lastScreen != null) return
        val app = context.applicationContext ?: return
        lastScreen = screenOf(app)
        app.registerComponentCallbacks(
            object : ComponentCallbacks {
                override fun onConfigurationChanged(newConfig: Configuration) {
                    val screen = screenOf(app)
                    if (screen == lastScreen) return
                    lastScreen = screen
                    FloatingOfferOverlayManager.onScreenChanged(app)
                    FloatingPinApproachOverlayManager.onScreenChanged(app)
                    FloatingQuickMenuManager.onScreenChanged()
                }

                @Deprecated("Required by ComponentCallbacks")
                override fun onLowMemory() = Unit
            },
        )
    }

    private fun screenOf(context: Context): Triple<Int, Int, Float> {
        val dm = context.resources.displayMetrics
        return Triple(dm.widthPixels, dm.heightPixels, dm.density)
    }
}
