package app.thegigcompanion.capture.overlay

import android.content.Context
import android.content.Intent
import app.thegigcompanion.capture.GigPlatform

data class MultiAppJumpOption(
    val platform: GigPlatform,
    val shortLabel: String,
    val accentColorArgb: Int,
)

/**
 * Read-only 1-tap multi-app switcher for the 5 supported delivery apps.
 * Uses Android's standard `PackageManager.getLaunchIntentForPackage` only;
 * never injects gestures or automated taps.
 */
object MultiAppLauncher {

    val DEFAULT_OPTIONS: List<MultiAppJumpOption> = listOf(
        MultiAppJumpOption(GigPlatform.DOORDASH, "DoorDash", 0xFFFF3008.toInt()),
        MultiAppJumpOption(GigPlatform.UBER_EATS, "Uber Eats", 0xFF06C167.toInt()),
        MultiAppJumpOption(GigPlatform.WALMART_SPARK, "Spark", 0xFF0071DC.toInt()),
        MultiAppJumpOption(GigPlatform.INSTACART, "Instacart", 0xFF43B02A.toInt()),
        MultiAppJumpOption(GigPlatform.GRUBHUB, "Grubhub", 0xFFFF8000.toInt()),
    )

    /**
     * Resolves candidate package names in priority order (official Play ID first, then alias).
     */
    fun candidatePackagesFor(platform: GigPlatform): List<String> = when (platform) {
        GigPlatform.DOORDASH -> listOf("com.doordash.driverapp", "com.dd.driver", "com.dasher.driver")
        GigPlatform.UBER_EATS -> listOf("com.ubercab.driver")
        GigPlatform.WALMART_SPARK -> listOf("com.walmart.sparkdriver")
        GigPlatform.INSTACART -> listOf("com.instacart.shopper", "com.instacart.client.shopper")
        GigPlatform.GRUBHUB -> listOf("com.grubhub.driver")
    }

    /**
     * All supported gig app package candidates in default priority order.
     */
    val ALL_FALLBACK_PACKAGES: List<String> =
        DEFAULT_OPTIONS.flatMap { candidatePackagesFor(it.platform) }.distinct()

    /**
     * Pure helper to pick the first installed package from [installedPackages].
     */
    fun resolveInstalledPackage(
        platform: GigPlatform,
        installedPackages: Set<String>,
    ): String? {
        return candidatePackagesFor(platform).firstOrNull { it in installedPackages }
    }

    const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"

    /**
     * Launches Google Maps using standard read-only Android launch intents
     * (enabled via `<queries><package android:name="com.google.android.apps.maps" /></queries>`).
     * Returns `true` if launched, `false` if Google Maps is not installed or blocked.
     */
    fun launchGoogleMaps(context: Context): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(GOOGLE_MAPS_PACKAGE)
            ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        return try {
            context.startActivity(launchIntent)
            FloatingQuickMenuManager.onGoogleMapsLaunched()
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Launches the selected gig app using standard read-only Android launch intents.
     * Returns `true` if the app was launched, `false` if not installed or blocked.
     */
    fun launchApp(context: Context, platform: GigPlatform): Boolean {
        val pm = context.packageManager
        for (pkg in candidatePackagesFor(platform)) {
            val launchIntent = pm.getLaunchIntentForPackage(pkg) ?: continue
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            return try {
                context.startActivity(launchIntent)
                FloatingQuickMenuManager.onGigAppLaunched(pkg, context)
                true
            } catch (_: Exception) {
                false
            }
        }
        return false
    }
}
