package app.thegigcompanion.android.auto

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.car.app.CarContext
import androidx.car.app.model.CarColor
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.R
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.android.twa.TwaLauncherActivity
import java.util.Locale

/**
 * Posts Android Auto `CarAppExtender` heads-up notifications (HUNs) over Google Maps
 * using a dedicated `IMPORTANCE_HIGH` channel (`gigcompanion_car_alerts`).
 */
object CarNotificationHelper {
    const val CHANNEL_ID = "gigcompanion_car_alerts"
    const val NOTIFICATION_ID_OFFER = 1201
    const val NOTIFICATION_ID_DOORSTEP = 1202
    const val NOTIFICATION_ID_TRIP = 1203

    const val ACTION_OPEN_CAR_ALERT = "app.thegigcompanion.android.auto.OPEN_CAR_ALERT"
    const val EXTRA_ALERT_TYPE = "extra_alert_type"
    const val EXTRA_PIN_ID = "extra_pin_id"
    const val EXTRA_NAV_LAT = "extra_nav_lat"
    const val EXTRA_NAV_LNG = "extra_nav_lng"
    const val EXTRA_NAV_LABEL = "extra_nav_label"

    const val ALERT_TYPE_OFFER = "offer"
    const val ALERT_TYPE_DOORSTEP = "doorstep"
    const val ALERT_TYPE_TRIP = "trip"

    fun ensureAlertChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.car_alert_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.car_alert_channel_desc)
            enableVibration(true)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun postOfferBanner(context: Context, offer: ActiveOfferSnapshot): Boolean {
        val tierKey = AutoCompanionHelper.resolveTierColorKey(offer.gradeLetter, offer.netPerHourUsd)
        val carColor = AutoCompanionHelper.toCarColor(tierKey)
        val title = AutoCompanionHelper.truncateForCar(
            String.format(
                Locale.US,
                "%s-Tier · $%.0f/hr Net · $%.2f",
                offer.gradeLetter.uppercase(Locale.US),
                offer.netPerHourUsd,
                offer.payoutUsd,
            ),
            44,
        )
        val notePart = offer.notes?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
        val text = AutoCompanionHelper.truncateForCar(
            String.format(Locale.US, "%.1f mi · %s%s", offer.miles, offer.platform, notePart),
            68,
        )

        return postCarHeadsUpNotification(
            context = context,
            notificationId = NOTIFICATION_ID_OFFER,
            title = title,
            text = text,
            carColor = carColor,
            alertType = ALERT_TYPE_OFFER,
            pinId = null,
            lat = offer.lat,
            lng = offer.lng,
            navLabel = offer.title,
        )
    }

    fun postDoorstepBanner(context: Context, pin: DoorstepPinRecord): Boolean {
        val colorKey = AutoCompanionHelper.resolvePinColorKey(pin)
        val carColor = AutoCompanionHelper.toCarColor(colorKey)
        val safeLabel = PinContentFilter.sanitizeForDisplayOrNull(pin.label)
        val safeAddress = PinContentFilter.sanitizeForDisplayOrNull(pin.addressKey) ?: "Saved Spot"
        val safeNotes = PinContentFilter.sanitizeForDisplayOrNull(pin.notes)
        val title = AutoCompanionHelper.truncateForCar(
            "Doorstep · ${safeLabel ?: safeAddress}",
            44,
        )
        val text = AutoCompanionHelper.truncateForCar(
            safeNotes ?: "Exact doorstep GPS pin saved",
            68,
        )

        return postCarHeadsUpNotification(
            context = context,
            notificationId = NOTIFICATION_ID_DOORSTEP,
            title = title,
            text = text,
            carColor = carColor,
            alertType = ALERT_TYPE_DOORSTEP,
            pinId = pin.id,
            lat = pin.lat,
            lng = pin.lng,
            navLabel = pin.displayTitle(),
        )
    }

    /** Drop-off notes on the car screen. The phone copy stays generic so a lock screen shows no gate code. */
    fun postTripBanner(context: Context, notes: String): Boolean = postCarHeadsUpNotification(
        context = context,
        notificationId = NOTIFICATION_ID_TRIP,
        title = CarCopy.DROP_OFF,
        text = AutoCompanionHelper.truncateForCar(notes, 68),
        carColor = CarBrand.EMERALD,
        alertType = ALERT_TYPE_TRIP,
        pinId = null,
        lat = null,
        lng = null,
        navLabel = CarCopy.DROP_OFF,
        phoneText = "Drop-off notes are on your car screen",
    )

    fun cancelTripBanner(context: Context) = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_TRIP)

    private fun postCarHeadsUpNotification(
        context: Context,
        notificationId: Int,
        title: String,
        text: String,
        carColor: CarColor,
        alertType: String,
        pinId: String?,
        lat: Double?,
        lng: Double?,
        navLabel: String,
        phoneText: String = text,
    ): Boolean {
        if (!hasNotificationPermission(context)) return false
        ensureAlertChannel(context)

        val phoneIntent = Intent(context, TwaLauncherActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = Uri.parse(GigCompanionBridge.PWA_APP_URL)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val phonePending = PendingIntent.getActivity(
            context,
            notificationId,
            phoneIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val carTapIntent = Intent(ACTION_OPEN_CAR_ALERT).apply {
            component = ComponentName(context, GigCompanionCarAppService::class.java)
            putExtra(EXTRA_ALERT_TYPE, alertType)
            if (pinId != null) putExtra(EXTRA_PIN_ID, pinId)
            putExtra(EXTRA_NAV_LABEL, navLabel)
            if (lat != null && lng != null) {
                putExtra(EXTRA_NAV_LAT, lat)
                putExtra(EXTRA_NAV_LNG, lng)
            }
        }
        val carContentPending = buildSafeCarPendingIntent(context, notificationId + 100, carTapIntent)

        val extenderBuilder = CarAppExtender.Builder()
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_shift_location)
            .setColor(carColor)
            .setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)

        if (carContentPending != null) {
            extenderBuilder.setContentIntent(carContentPending)
        }

        // Attach a direct one-tap Navigate action on the Android Auto heads-up banner when coordinates exist
        val navUriString = AutoCompanionHelper.buildGoogleNavigationUriString(lat, lng)
        if (navUriString != null) {
            val navPending = buildSafeNavPendingIntent(
                context = context,
                requestCode = notificationId + 200,
                navUriString = navUriString,
                fallbackCarIntent = carTapIntent,
            )
            if (navPending != null) {
                extenderBuilder.addAction(R.drawable.ic_shift_location, "Navigate", navPending)
            }
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shift_location)
            .setContentTitle(title)
            .setContentText(phoneText)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(phonePending)
            .extend(extenderBuilder.build())
            .build()

        return try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    private fun buildSafeCarPendingIntent(
        context: Context,
        requestCode: Int,
        carIntent: Intent,
    ): PendingIntent? {
        return try {
            CarPendingIntent.getCarApp(
                context,
                requestCode,
                carIntent,
                PendingIntent.FLAG_UPDATE_CURRENT,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildSafeNavPendingIntent(
        context: Context,
        requestCode: Int,
        navUriString: String,
        fallbackCarIntent: Intent,
    ): PendingIntent? {
        return try {
            val navIntent = Intent(CarContext.ACTION_NAVIGATE, Uri.parse(navUriString))
            CarPendingIntent.getCarApp(
                context,
                requestCode,
                navIntent,
                PendingIntent.FLAG_UPDATE_CURRENT,
            )
        } catch (_: Exception) {
            // Fallback to launching GigCompanionCarAppService, which invokes CarContext.startCarApp
            buildSafeCarPendingIntent(context, requestCode, fallbackCarIntent)
        }
    }
}

/**
 * Coordinates simultaneous car-speaker TTS + `CarAppExtender` heads-up banner dispatch.
 */
object CarAlertCoordinator {
    fun announceOffer(
        context: Context,
        offer: ActiveOfferSnapshot,
        forceSpeak: Boolean = false,
    ): Pair<Boolean, Boolean> {
        val spokenText = CarTtsFormatter.formatOfferVerdict(offer)
        val spoke = CarTtsManager.speak(context, spokenText, ignoreUserToggle = forceSpeak, isOffer = true)
        val posted = CarNotificationHelper.postOfferBanner(context, offer)
        return spoke to posted
    }

    fun announceDoorstepArrival(
        context: Context,
        pin: DoorstepPinRecord,
        forceSpeak: Boolean = false,
        allowTts: Boolean = true,
        showNotification: Boolean = true,
    ): Pair<Boolean, Boolean> {
        val spokenText = CarTtsFormatter.formatDoorstepArrivalNote(pin)
        val spoke = if ((allowTts || forceSpeak) && spokenText.isNotEmpty()) {
            CarTtsManager.speak(context, spokenText, ignoreUserToggle = forceSpeak)
        } else {
            false
        }
        val posted = showNotification && CarNotificationHelper.postDoorstepBanner(context, pin)
        return spoke to posted
    }
}
