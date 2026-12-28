package app.thegigcompanion.android.location

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.R
import app.thegigcompanion.android.auto.CarAlertCoordinator
import app.thegigcompanion.android.auto.GigCompanionCarSession
import app.thegigcompanion.android.auto.TripContent
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.GateCheckTracker
import app.thegigcompanion.android.data.SavedGateCodes
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.data.SharedNoteCopy
import app.thegigcompanion.android.data.SharedNotes
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.android.twa.TwaLauncherActivity
import app.thegigcompanion.capture.ActiveTripStore
import app.thegigcompanion.capture.overlay.FloatingOfferOverlayManager
import app.thegigcompanion.capture.overlay.FloatingPinApproachOverlayManager
import app.thegigcompanion.capture.stackpilot.StackPilot
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.Locale

/**
 * Pure, unit-testable preflight guard for Android 14+ (API 34+) `FOREGROUND_SERVICE_LOCATION`
 * compliance. Prevents calling `startForeground(..., FOREGROUND_SERVICE_TYPE_LOCATION)` when
 * neither fine nor coarse location permission is granted, avoiding uncaught `SecurityException`.
 */
object ShiftServiceStartGuard {
    fun canStartLocationForegroundService(
        hasFineLocation: Boolean,
        hasCoarseLocation: Boolean,
    ): Boolean = hasFineLocation || hasCoarseLocation

    fun resolveForegroundServiceType(sdkInt: Int): Int {
        return if (sdkInt >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }
    }
}

/**
 * Continuous foreground GPS shift mileage service (`FOREGROUND_SERVICE_LOCATION`).
 *
 * Keeps high-accuracy mileage tracking alive when the driver switches foreground apps
 * (DoorDash, Uber Eats, Grubhub, Spark, Instacart, or Google Maps) or locks the screen.
 *
 * Background permission note:
 * Because this service is started while GigCompanion is in the foreground, Android allows
 * continuous location updates under `FOREGROUND_SERVICE_LOCATION` + `ACCESS_FINE_LOCATION`
 * without requiring `ACCESS_BACKGROUND_LOCATION`. Only request `ACCESS_BACKGROUND_LOCATION`
 * later (incrementally, with a prominent disclosure) if v1.1b auto-starts shifts while the
 * app is completely in the background.
 */
class ShiftLocationService : Service() {

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var locationUpdatesActive = false
    private val pinApproachEvaluator = PinApproachEvaluator()
    private val gateCheckTracker = GateCheckTracker()
    private var sharedNoteStopKey: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private val periodicCheckRunnable = object : Runnable {
        override fun run() {
            val snapshot = ShiftStateStore.read(this@ShiftLocationService)
            if (!snapshot.isActive) {
                stopTrackingAndShutdown()
                return
            }
            updateNotification(snapshot)
            evaluateAndNotifyReminders(snapshot)
            if (!FloatingQuickMenuManager.isShowing()) {
                try {
                    FloatingQuickMenuManager.show(
                        this@ShiftLocationService,
                        isShiftActive = true,
                        syncToTwaIfForeground = true,
                    )
                } catch (_: Exception) {
                    // Overlay permission is optional
                }
            }
            mainHandler.postDelayed(this, PERIODIC_CHECK_INTERVAL_MS)
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            for (loc in result.locations) {
                val updated = ShiftStateStore.recordFix(
                    context = this@ShiftLocationService,
                    lat = loc.latitude,
                    lng = loc.longitude,
                    accuracyMeters = loc.accuracy,
                )
                StackPilot.arrivals.add(loc.latitude, loc.longitude, System.currentTimeMillis())
                updateNotification(updated)
                evaluateAndNotifyReminders(updated)
                val speedMph = if (loc.hasSpeed()) loc.speed * 2.236936 else null
                checkDoorstepArrivalGeofence(loc.latitude, loc.longitude, speedMph)
                checkSharedNotes(loc.latitude, loc.longitude, speedMph)
                checkForGate(loc.latitude, loc.longitude, speedMph)
            }
        }
    }

    private fun evaluateAndNotifyReminders(snapshot: ShiftSnapshot) {
        val decision = ShiftReminderEvaluator.evaluate(
            ShiftReminderInput(
                isActive = snapshot.isActive,
                startedAtMs = snapshot.startedAtMs,
                nowMs = System.currentTimeMillis(),
                offersLoggedCount = snapshot.acceptedOrders,
                idleAnchorLat = snapshot.idleAnchorLat,
                idleAnchorLng = snapshot.idleAnchorLng,
                idleAnchorAtMs = snapshot.idleAnchorAtMs,
                lastLat = snapshot.lastLat,
                lastLng = snapshot.lastLng,
                idleReminderSent = snapshot.idleReminderSent,
                checkin8hSent = snapshot.checkin8hSent,
                checkin12hSent = snapshot.checkin12hSent,
            ),
        )
        val kind = decision.kind ?: return
        ShiftStateStore.markReminderSent(this, kind)
        ShiftReminderNotifier.postReminder(this, decision)
    }

    private fun checkDoorstepArrivalGeofence(
        lat: Double,
        lng: Double,
        speedMph: Double? = null,
    ) {
        val pin = TripContent.matchingPin(ActiveTripStore.current(), DoorstepPinStore.readSavedPins(this)) ?: return
        val alert = pinApproachEvaluator.evaluate(
            lat = lat,
            lng = lng,
            savedPins = listOf(pin),
            nowMs = System.currentTimeMillis(),
            speedMph = speedMph,
        ) ?: return

        val shouldSpeak = ShiftStateStore.isTtsEnabled(this) &&
            ShiftStateStore.isPinApproachTtsEnabled(this) &&
            !alert.spokenText.isNullOrBlank()
        val cardShown = FloatingPinApproachOverlayManager.show(
            context = this,
            alert = alert,
            isShiftActive = true,
            ttsWillSpeak = shouldSpeak,
        )
        CarAlertCoordinator.announceDoorstepArrival(
            context = this,
            pin = alert.pin,
            allowTts = ShiftStateStore.isPinApproachTtsEnabled(this),
            // The card is the alert. A notification is only for when it cannot show, or for the car screen.
            showNotification = !cardShown || GigCompanionCarSession.isConnected,
        )
    }

    /** Other drivers' warnings for this address, once per stop. The driver's own pin alert comes first. */
    private fun checkSharedNotes(lat: Double, lng: Double, speedMph: Double?) {
        val trip = ActiveTripStore.currentDropOff() ?: return
        val found = SharedNotes.forTrip(this, trip, lat, lng, System.currentTimeMillis())
        if (trip.stopKey == sharedNoteStopKey || FloatingPinApproachOverlayManager.isShowing()) return
        if (speedMph != null && speedMph > PinApproachEvaluator.MAX_APPROACH_SPEED_MPH) return
        val notes = SharedNotes.near(found, lat, lng, SharedNotes.ALERT_WITHIN_MILES).take(2)
        if (notes.isEmpty() || !FloatingPinApproachOverlayManager.showSharedNotes(this, notes)) return
        sharedNoteStopKey = trip.stopKey
        if (ShiftStateStore.isPinApproachTtsEnabled(this)) {
            CarTtsManager.speak(this, "${SharedNoteCopy.BADGE}. " + notes.joinToString(". ") { SharedNoteCopy.line(it) })
        }
    }

    /** The order shows no gate code, but the driver has saved some nearby. No sound, voice, or notification. */
    private fun checkForGate(lat: Double, lng: Double, speedMph: Double?) {
        val trip = ActiveTripStore.current() ?: return
        // A pin alert for this address comes first
        if (!gateCheckTracker.shouldShow(trip.stopKey, speedMph) || FloatingPinApproachOverlayManager.isShowing()) return
        val codes = SavedGateCodes.near(trip, DoorstepPinStore.readSavedPins(this), lat, lng)
        if (codes.isNotEmpty() && FloatingPinApproachOverlayManager.showGateCheck(this, codes)) {
            gateCheckTracker.markShown(trip.stopKey)
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeServiceRef = java.lang.ref.WeakReference(this)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
        ensureNotificationChannel()
        // Saving a pin is silent now, so its old notification and channel go away.
        getSystemService(NotificationManager::class.java)?.apply {
            cancel(1105)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) deleteNotificationChannel("gc_auto_saved_pins")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SHIFT -> {
                stopTrackingAndShutdown()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_GPS -> {
                isTrackingActive = false
                stopLocationUpdates()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DISMISS_REMINDER -> {
                ShiftReminderNotifier.cancel(this)
                ShiftStateStore.resetIdleTimer(this)
                return START_STICKY
            }
            ACTION_START_SHIFT, null -> {
                pinApproachEvaluator.reset()
                val platform = intent?.getStringExtra(EXTRA_PLATFORM) ?: "Multi-App"
                val hasFine = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
                val hasCoarse = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
                if (!ShiftServiceStartGuard.canStartLocationForegroundService(hasFine, hasCoarse)) {
                    // Android 14+ throws SecurityException if FOREGROUND_SERVICE_TYPE_LOCATION starts without location permission.
                    isTrackingActive = false
                    stopSelf()
                    return START_NOT_STICKY
                }
                val snapshot = ShiftStateStore.startShift(this, platform)
                isTrackingActive = true
                ShiftReminderNotifier.ensureChannel(this)
                if (!startForegroundWithNotification(snapshot)) {
                    stopTrackingAndShutdown()
                    return START_NOT_STICKY
                }
                startLocationUpdates()
                startPeriodicCheckLoop()
                try {
                    FloatingQuickMenuManager.show(
                        this,
                        isShiftActive = true,
                        syncToTwaIfForeground = true,
                    )
                } catch (_: Exception) {
                    // Overlay permission is optional; never crash the GPS shift service
                }
                return START_STICKY
            }
            else -> return START_STICKY
        }
    }

    override fun onDestroy() {
        if (activeServiceRef?.get() === this) {
            activeServiceRef = null
        }
        isTrackingActive = false
        stopPeriodicCheckLoop()
        stopLocationUpdates()
        if (!ShiftStateStore.read(this).isActive) {
            FloatingQuickMenuManager.dismiss()
        }
        super.onDestroy()
    }

    private fun startPeriodicCheckLoop() {
        mainHandler.removeCallbacks(periodicCheckRunnable)
        mainHandler.postDelayed(periodicCheckRunnable, PERIODIC_CHECK_INTERVAL_MS)
    }

    private fun stopPeriodicCheckLoop() {
        mainHandler.removeCallbacks(periodicCheckRunnable)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundWithNotification(snapshot: ShiftSnapshot): Boolean {
        return try {
            val notification = buildNotification(snapshot)
            val serviceType = ShiftServiceStartGuard.resolveForegroundServiceType(Build.VERSION.SDK_INT)
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun startLocationUpdates() {
        if (locationUpdatesActive) return
        val hasFine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            stopTrackingAndShutdown()
            return
        }

        val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5_000L)
            .setMinUpdateIntervalMillis(3_000L)
            .setMinUpdateDistanceMeters(5f)
            .build()

        try {
            // Seed an immediate initial GPS fix so stationary/just-started shifts lock right away
            val initToken = CancellationTokenSource()
            fusedLocationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, initToken.token)
                .addOnSuccessListener { loc ->
                    if (loc != null) {
                        val updated = ShiftStateStore.recordFix(
                            context = this@ShiftLocationService,
                            lat = loc.latitude,
                            lng = loc.longitude,
                            accuracyMeters = loc.accuracy,
                        )
                        updateNotification(updated)
                        val initSpeedMph = if (loc.hasSpeed()) loc.speed * 2.236936 else null
                        checkDoorstepArrivalGeofence(loc.latitude, loc.longitude, initSpeedMph)
                    }
                }
            fusedLocationClient.requestLocationUpdates(
                request,
                locationCallback,
                Looper.getMainLooper(),
            )
            locationUpdatesActive = true
        } catch (_: SecurityException) {
            stopTrackingAndShutdown()
        }
    }

    private fun stopLocationUpdates() {
        if (!locationUpdatesActive) return
        fusedLocationClient.removeLocationUpdates(locationCallback)
        locationUpdatesActive = false
    }

    private fun stopTrackingAndShutdown() {
        isTrackingActive = false
        stopPeriodicCheckLoop()
        stopLocationUpdates()
        ShiftReminderNotifier.cancel(this)
        FloatingOfferOverlayManager.dismiss()
        FloatingPinApproachOverlayManager.dismiss()
        FloatingQuickMenuManager.dismiss()
        ShiftStateStore.stopShift(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotification(snapshot: ShiftSnapshot) {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification(snapshot))
    }

    private fun buildNotification(snapshot: ShiftSnapshot): Notification {
        val openIntent = Intent(this, TwaLauncherActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(GigCompanionBridge.PWA_APP_URL)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, ShiftLocationService::class.java).apply {
            action = ACTION_STOP_SHIFT
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val milesFormatted = String.format(Locale.US, "%.2f mi", snapshot.totalMiles)
        val elapsedMs = if (snapshot.startedAtMs > 0L) {
            (System.currentTimeMillis() - snapshot.startedAtMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val elapsedFormatted = ShiftReminderEvaluator.formatElapsedDuration(elapsedMs)
        val earningsSuffix = if (snapshot.earningsUsd > 0.0) {
            String.format(Locale.US, " · $%.2f", snapshot.earningsUsd)
        } else {
            ""
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shift_location)
            .setContentTitle("Shift Active · $elapsedFormatted")
            .setContentText("$milesFormatted tracked (${snapshot.platform})$earningsSuffix")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPending)
            .addAction(0, "End Shift", stopPending)

        if (snapshot.startedAtMs > 0L) {
            builder.setWhen(snapshot.startedAtMs).setUsesChronometer(true)
        }
        return builder.build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.shift_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.shift_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        @Volatile
        private var activeServiceRef: java.lang.ref.WeakReference<ShiftLocationService>? = null

        @Volatile
        var isTrackingActive: Boolean = false
            private set

        fun suppressApproachForRecentlySavedPin(pinId: String) {
            activeServiceRef?.get()?.pinApproachEvaluator?.markPinRecentlySaved(pinId)
        }

        const val CHANNEL_ID = "gc_shift_tracking"
        const val NOTIFICATION_ID = 1101
        const val ACTION_START_SHIFT = "app.thegigcompanion.android.action.START_SHIFT"
        const val ACTION_STOP_SHIFT = "app.thegigcompanion.android.action.STOP_SHIFT"
        const val ACTION_PAUSE_GPS = "app.thegigcompanion.android.action.PAUSE_GPS"
        const val ACTION_DISMISS_REMINDER = "app.thegigcompanion.android.action.DISMISS_REMINDER"
        const val EXTRA_PLATFORM = "extra_platform"
        private const val PERIODIC_CHECK_INTERVAL_MS = 60_000L

        fun start(context: Context, platform: String = "Multi-App"): Boolean {
            if (!NativeLocationHelper.hasLocationPermission(context)) {
                try {
                    Toast.makeText(
                        context.applicationContext,
                        "Grant Location permission in Companion Settings for background shift GPS",
                        Toast.LENGTH_SHORT,
                    ).show()
                } catch (_: Exception) {
                    // Ignore non-UI context toast failures
                }
                return false
            }
            val intent = Intent(context, ShiftLocationService::class.java).apply {
                action = ACTION_START_SHIFT
                putExtra(EXTRA_PLATFORM, platform)
            }
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalStateException) {
                false
            } catch (_: Exception) {
                false
            }
        }

        fun pauseGps(context: Context) {
            isTrackingActive = false
            val intent = Intent(context, ShiftLocationService::class.java).apply {
                action = ACTION_PAUSE_GPS
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                // Already paused
            }
        }

        fun stop(context: Context) {
            isTrackingActive = false
            ShiftReminderNotifier.cancel(context)
            FloatingOfferOverlayManager.dismiss()
            FloatingPinApproachOverlayManager.dismiss()
            FloatingQuickMenuManager.dismiss()
            ShiftStateStore.stopShift(context)
            val intent = Intent(context, ShiftLocationService::class.java).apply {
                action = ACTION_STOP_SHIFT
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                // Service already stopped
            }
        }
    }
}
