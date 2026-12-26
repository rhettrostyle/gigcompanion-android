package app.thegigcompanion.android.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.data.DoorstepPinStore
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.concurrent.atomic.AtomicBoolean

data class NativeGpsFix(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Float?,
    val timestampMs: Long,
)

/**
 * Shared native `FusedLocationProviderClient` helper used by [app.thegigcompanion.android.MainActivity],
 * [app.thegigcompanion.android.twa.TwaLauncherActivity], and
 * [app.thegigcompanion.android.twa.GigCompanionDelegationService] so the TWA web cockpit gets the
 * exact same instant native GPS fix as the native `Pin This Spot` button.
 */
object NativeLocationHelper {
    const val DEFAULT_CACHED_MAX_AGE_MS = 300_000L
    const val QUICK_SHIFT_FRESH_AGE_MS = 30_000L

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun readCachedShiftFix(
        context: Context,
        maxAgeMs: Long = DEFAULT_CACHED_MAX_AGE_MS,
        nowMs: Long = System.currentTimeMillis(),
    ): NativeGpsFix? {
        val snapshot = ShiftStateStore.read(context)
        val lat = snapshot.lastLat ?: return null
        val lng = snapshot.lastLng ?: return null
        if (!DoorstepPinStore.isValidCoordinate(lat, lng)) return null
        val fixAt = snapshot.lastFixAtMs
        if (fixAt <= 0L || (nowMs - fixAt) > maxAgeMs) return null
        return NativeGpsFix(
            lat = lat,
            lng = lng,
            accuracyMeters = snapshot.lastFixAccuracyMeters,
            timestampMs = fixAt,
        )
    }

    /**
     * Fast non-blocking fix lookup for TWA launch:
     * 1. Returns immediately if `ShiftStateStore` has a fix newer than 30s.
     * 2. Otherwise reads `FusedLocationProviderClient.lastLocation` (~15ms).
     * 3. If `lastLocation` is null, attempts a quick balanced-power fix bounded by [maxWaitMs].
     */
    @SuppressLint("MissingPermission")
    fun fetchQuickFixForLaunch(
        context: Context,
        maxWaitMs: Long = 1200L,
        onResult: (NativeGpsFix?) -> Unit,
    ) {
        val appContext = context.applicationContext
        val recentShift = readCachedShiftFix(appContext, maxAgeMs = QUICK_SHIFT_FRESH_AGE_MS)
        if (recentShift != null) {
            onResult(recentShift)
            return
        }

        if (!hasLocationPermission(appContext)) {
            onResult(readCachedShiftFix(appContext, maxAgeMs = DEFAULT_CACHED_MAX_AGE_MS))
            return
        }

        val delivered = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val fallbackFix = readCachedShiftFix(appContext, maxAgeMs = DEFAULT_CACHED_MAX_AGE_MS)
        val cancelToken = CancellationTokenSource()

        fun finish(fix: NativeGpsFix?) {
            if (delivered.compareAndSet(false, true)) {
                mainHandler.removeCallbacksAndMessages(null)
                cancelToken.cancel()
                onResult(fix ?: fallbackFix)
            }
        }

        mainHandler.postDelayed({ finish(fallbackFix) }, maxWaitMs)

        val client = LocationServices.getFusedLocationProviderClient(appContext)
        client.lastLocation
            .addOnSuccessListener { cachedLoc ->
                if (cachedLoc != null && DoorstepPinStore.isValidCoordinate(cachedLoc.latitude, cachedLoc.longitude)) {
                    val ts = cachedLoc.time.takeIf { it > 0L } ?: System.currentTimeMillis()
                    val fix = NativeGpsFix(cachedLoc.latitude, cachedLoc.longitude, cachedLoc.accuracy, ts)
                    ShiftStateStore.recordFix(appContext, fix.lat, fix.lng, fix.accuracyMeters ?: 0f)
                    finish(fix)
                    return@addOnSuccessListener
                }
                client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cancelToken.token)
                    .addOnSuccessListener { freshLoc ->
                        if (freshLoc != null && DoorstepPinStore.isValidCoordinate(freshLoc.latitude, freshLoc.longitude)) {
                            val fix = NativeGpsFix(
                                freshLoc.latitude,
                                freshLoc.longitude,
                                freshLoc.accuracy,
                                System.currentTimeMillis(),
                            )
                            ShiftStateStore.recordFix(appContext, fix.lat, fix.lng, fix.accuracyMeters ?: 0f)
                            finish(fix)
                        } else {
                            finish(fallbackFix)
                        }
                    }
                    .addOnFailureListener { finish(fallbackFix) }
            }
            .addOnFailureListener { finish(fallbackFix) }
    }

    /**
     * Full 3-stage fresh native GPS lookup matching `MainActivity.kt`'s proven `Pin This Spot`
     * strategy (`HIGH_ACCURACY` -> `lastLocation` -> `BALANCED_POWER_ACCURACY` -> cached shift fix),
     * bounded by [timeoutMs] so callers never hang indefinitely.
     */
    @SuppressLint("MissingPermission")
    fun fetchFreshOrCachedFix(
        context: Context,
        timeoutMs: Long = 4500L,
        onResult: (NativeGpsFix?) -> Unit,
    ) {
        val appContext = context.applicationContext
        val snapshotFallback = readCachedShiftFix(appContext, maxAgeMs = DEFAULT_CACHED_MAX_AGE_MS)
        if (!hasLocationPermission(appContext)) {
            onResult(snapshotFallback)
            return
        }

        val delivered = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val highAccToken = CancellationTokenSource()
        val balancedToken = CancellationTokenSource()

        fun finish(fix: NativeGpsFix?, persist: Boolean = false) {
            if (delivered.compareAndSet(false, true)) {
                mainHandler.removeCallbacksAndMessages(null)
                highAccToken.cancel()
                balancedToken.cancel()
                if (fix != null && persist) {
                    ShiftStateStore.recordFix(appContext, fix.lat, fix.lng, fix.accuracyMeters ?: 0f)
                }
                onResult(fix ?: snapshotFallback)
            }
        }

        val client = LocationServices.getFusedLocationProviderClient(appContext)

        mainHandler.postDelayed({
            // If high-accuracy is still warming up, grab lastLocation immediately before giving up
            client.lastLocation
                .addOnSuccessListener { cached ->
                    if (cached != null && DoorstepPinStore.isValidCoordinate(cached.latitude, cached.longitude)) {
                        finish(
                            NativeGpsFix(
                                cached.latitude,
                                cached.longitude,
                                cached.accuracy,
                                cached.time.takeIf { it > 0L } ?: System.currentTimeMillis(),
                            ),
                            persist = true,
                        )
                    } else {
                        finish(snapshotFallback)
                    }
                }
                .addOnFailureListener { finish(snapshotFallback) }
        }, timeoutMs)

        client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, highAccToken.token)
            .addOnSuccessListener { freshLoc ->
                if (freshLoc != null && DoorstepPinStore.isValidCoordinate(freshLoc.latitude, freshLoc.longitude)) {
                    finish(
                        NativeGpsFix(
                            freshLoc.latitude,
                            freshLoc.longitude,
                            freshLoc.accuracy,
                            System.currentTimeMillis(),
                        ),
                        persist = true,
                    )
                    return@addOnSuccessListener
                }
                client.lastLocation
                    .addOnSuccessListener { cachedLoc ->
                        if (cachedLoc != null && DoorstepPinStore.isValidCoordinate(cachedLoc.latitude, cachedLoc.longitude)) {
                            finish(
                                NativeGpsFix(
                                    cachedLoc.latitude,
                                    cachedLoc.longitude,
                                    cachedLoc.accuracy,
                                    cachedLoc.time.takeIf { it > 0L } ?: System.currentTimeMillis(),
                                ),
                                persist = true,
                            )
                            return@addOnSuccessListener
                        }
                        client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, balancedToken.token)
                            .addOnSuccessListener { balancedLoc ->
                                if (balancedLoc != null && DoorstepPinStore.isValidCoordinate(balancedLoc.latitude, balancedLoc.longitude)) {
                                    finish(
                                        NativeGpsFix(
                                            balancedLoc.latitude,
                                            balancedLoc.longitude,
                                            balancedLoc.accuracy,
                                            System.currentTimeMillis(),
                                        ),
                                        persist = true,
                                    )
                                } else {
                                    finish(snapshotFallback)
                                }
                            }
                            .addOnFailureListener { finish(snapshotFallback) }
                    }
                    .addOnFailureListener { finish(snapshotFallback) }
            }
            .addOnFailureListener { finish(snapshotFallback) }
    }
}
