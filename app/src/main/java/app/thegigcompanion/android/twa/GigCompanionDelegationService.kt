package app.thegigcompanion.android.twa

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.RemoteException
import android.util.Log
import androidx.browser.trusted.TrustedWebActivityCallbackRemote
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftPendingActionsStore
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.CaptureHealthEvaluator
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import com.google.androidbrowserhelper.locationdelegation.LocationDelegationExtraCommandHandler
import com.google.androidbrowserhelper.trusted.DelegationService
import com.google.androidbrowserhelper.trusted.ExtraCommandHandler

/**
 * Trusted Web Activity delegation service enabling Chrome to delegate
 * `navigator.geolocation` permission checks and FusedLocationProvider fixes
 * directly to the native GigCompanion Android app.
 *
 * Without this service registered under `TRUSTED_WEB_ACTIVITY_SERVICE`, Chrome
 * running a verified TWA cannot delegate Android location updates and web
 * geolocation calls can stall until `TIMEOUT`.
 */
class GigCompanionDelegationService : DelegationService() {
    override fun onCreate() {
        super.onCreate()
        registerExtraCommandHandler(
            GigCompanionLocationCommandHandler(
                delegate = LocationDelegationExtraCommandHandler(),
            ),
        )
    }
}

/**
 * Wraps [LocationDelegationExtraCommandHandler] with an Android 14–16 Background
 * Activity Launch (BAL) fast-path:
 *
 * In `locationdelegation:1.1.2`, `checkAndroidLocationPermission` always launches
 * `PermissionRequestActivity` from the bound service even when location permission
 * has already been granted. On Android 14+ (targetSdk 36), launching an Activity
 * from a bound service can be throttled by BAL rules, causing Chrome's geolocation
 * request to hang until `TIMEOUT`.
 *
 * When fine or coarse location is already granted, this handler replies directly
 * through [TrustedWebActivityCallbackRemote] with zero Activity launch. Otherwise,
 * and for `startLocation` / `stopLocation`, it delegates directly to
 * [LocationDelegationExtraCommandHandler].
 */
internal class GigCompanionLocationCommandHandler(
    private val delegate: ExtraCommandHandler,
    private val hasLocationPermission: (Context) -> Boolean = ::hasNativeLocationPermission,
    private val sendPermissionGrantedResult: (TrustedWebActivityCallbackRemote) -> Boolean = ::dispatchPermissionGranted,
) : ExtraCommandHandler {

    override fun handleExtraCommand(
        context: Context,
        commandName: String,
        args: Bundle,
        callback: TrustedWebActivityCallbackRemote?,
    ): Bundle {
        if (commandName == GC_SYNC_SHIFT_STATE_COMMAND) {
            FloatingQuickMenuManager.markGigCompanionForegrounded()
            val state = args.getString("state").orEmpty()
            val platform = args.getString("platform")?.trim().orEmpty().ifEmpty { "Multi-App" }
            val startedAtMs = args.getLong("startedAtMs", 0L).takeIf { it > 0L }
            ShiftBridgeActionProcessor.applyShiftState(context, state, platform, startedAtMs)
            if (callback != null) {
                try {
                    callback.runExtraCallback(GC_SYNC_SHIFT_STATE_COMMAND, buildShiftStateBundle(context))
                } catch (err: RemoteException) {
                    Log.w(TAG, "Failed to deliver gcSyncShiftState to TWA", err)
                }
            }
            return Bundle().apply { putBoolean(KEY_SUCCESS, true) }
        }
        if (commandName == GC_GET_SHIFT_STATE_COMMAND && callback != null) {
            FloatingQuickMenuManager.markGigCompanionForegrounded()
            try {
                callback.runExtraCallback(GC_GET_SHIFT_STATE_COMMAND, buildShiftStateBundle(context))
            } catch (err: RemoteException) {
                Log.w(TAG, "Failed to deliver gcGetShiftState to TWA", err)
            }
            return Bundle().apply { putBoolean(KEY_SUCCESS, true) }
        }
        if (commandName == GC_REQUEST_GPS_COMMAND && callback != null) {
            NativeLocationHelper.fetchFreshOrCachedFix(context) { fix ->
                try {
                    val result = Bundle().apply {
                        if (fix != null) {
                            putDouble("lat", fix.lat)
                            putDouble("lng", fix.lng)
                            if (fix.accuracyMeters != null) {
                                putFloat("accuracy", fix.accuracyMeters)
                            }
                            putLong("timestamp", fix.timestampMs)
                            putBoolean(KEY_SUCCESS, true)
                        } else {
                            putBoolean(KEY_SUCCESS, false)
                        }
                    }
                    callback.runExtraCallback(GC_REQUEST_GPS_COMMAND, result)
                } catch (err: RemoteException) {
                    Log.w(TAG, "Failed to deliver gcRequestGps fix to TWA", err)
                }
            }
            return Bundle().apply { putBoolean(KEY_SUCCESS, true) }
        }
        if (shouldFastPathPermissionCheck(
                commandName = commandName,
                hasCallback = callback != null,
                permissionGranted = hasLocationPermission(context),
            )
        ) {
            if (callback != null && sendPermissionGrantedResult(callback)) {
                return Bundle().apply { putBoolean(KEY_SUCCESS, true) }
            }
        }
        return delegate.handleExtraCommand(context, commandName, args, callback)
    }

    private fun buildShiftStateBundle(context: Context): Bundle {
        val snap = ShiftStateStore.read(context)
        val health = CaptureHealthEvaluator.captureCurrentHealth(context)
        val completedOrders = ShiftPendingActionsStore.readCompletedOrdersForShift(context, snap.shiftId)
        return Bundle().apply {
            putBoolean("isShiftActive", snap.isActive)
            putString("activeShiftId", snap.shiftId)
            putLong("shiftStartTimeMs", snap.startedAtMs)
            putString("platform", snap.platform)
            putDouble("trackedMiles", snap.totalMiles)
            putDouble("earningsUsd", snap.earningsUsd)
            putDouble("netPerHourUsd", ShiftStateStore.computeLiveHourlyRate(snap))
            putBoolean("backgroundGpsRunning", ShiftLocationService.isTrackingActive && snap.isActive)
            putBoolean("overlayActive", FloatingQuickMenuManager.isShowing())
            putBoolean("accessibilityEnabled", health.accessibilityEnabled)
            putBoolean("notificationListenerEnabled", health.notificationListenerEnabled)
            putBoolean("preciseLocationGranted", health.preciseLocationGranted)
            if (completedOrders.isNotEmpty()) {
                putString(
                    "completedOrdersJson",
                    GigCompanionBridge.serializeCompletedOrdersPayload(completedOrders),
                )
            }
            putBoolean(KEY_SUCCESS, true)
        }
    }

    companion object {
        private const val TAG = "GigLocationDelegation"
        const val GC_GET_SHIFT_STATE_COMMAND = "gcGetShiftState"
        const val GC_SYNC_SHIFT_STATE_COMMAND = "gcSyncShiftState"
        const val GC_REQUEST_GPS_COMMAND = "gcRequestGps"
        const val CHECK_LOCATION_PERMISSION_COMMAND = "checkAndroidLocationPermission"
        const val START_LOCATION_COMMAND = "startLocation"
        const val STOP_LOCATION_COMMAND = "stopLocation"
        const val KEY_LOCATION_PERMISSION_RESULT = "locationPermissionResult"
        const val KEY_SUCCESS = "success"

        fun shouldFastPathPermissionCheck(
            commandName: String,
            hasCallback: Boolean,
            permissionGranted: Boolean,
        ): Boolean =
            commandName == CHECK_LOCATION_PERMISSION_COMMAND && hasCallback && permissionGranted

        fun hasNativeLocationPermission(context: Context): Boolean {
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

        private fun dispatchPermissionGranted(callback: TrustedWebActivityCallbackRemote): Boolean {
            return try {
                val result = Bundle().apply {
                    putBoolean(KEY_LOCATION_PERMISSION_RESULT, true)
                }
                callback.runExtraCallback(CHECK_LOCATION_PERMISSION_COMMAND, result)
                true
            } catch (err: RemoteException) {
                Log.w(TAG, "Failed to deliver cached location permission result to TWA", err)
                false
            }
        }
    }
}
