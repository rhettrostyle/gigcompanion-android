package app.thegigcompanion.android.location

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.R
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.capture.PassiveDropOffPinEvaluator
import app.thegigcompanion.capture.overlay.QuickActionDialogActivity

/**
 * Non-intrusive feedback helper for **Optional Passive Auto-Save Private Pin on Drop-Off**.
 *
 * Never displays a blocking dialog or modal on drop-off. Instead:
 * 1. Posts a silent, auto-cancel notification ("Private pin auto-saved" / "Tap to add gate code
 *    or drop-off note") that opens [QuickActionDialogActivity] in [QuickActionDialogActivity.MODE_EDIT_PIN]
 *    only if the driver explicitly taps it.
 * 2. Displays a lightweight non-blocking Toast (`PassiveDropOffPinEvaluator.AUTO_SAVED_FEEDBACK_MESSAGE`).
 */
object AutoSavedPinNotifier {
    const val CHANNEL_ID = "gc_auto_saved_pins"
    const val NOTIFICATION_ID = 1105

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Pure helper returning `(title, body)` for the non-intrusive auto-saved pin notification.
     */
    fun buildNotificationText(pin: DoorstepPinRecord): Pair<String, String> {
        val title = "Private pin auto-saved"
        val cleanLabel = pin.label?.trim()?.takeIf { it.isNotEmpty() }
        val body = if (cleanLabel != null) {
            "$cleanLabel — tap to add gate code/note"
        } else {
            "Tap to add gate code or drop-off note"
        }
        return title to body
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.auto_pin_channel_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.auto_pin_channel_desc)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * Shows lightweight non-blocking feedback when a private drop-off pin is auto-saved.
     * Returns true if the tappable notification was also posted.
     */
    fun notifyAutoSavedPin(context: Context, pin: DoorstepPinRecord): Boolean {
        val appContext = context.applicationContext
        val showToast = {
            try {
                Toast.makeText(
                    appContext,
                    PassiveDropOffPinEvaluator.AUTO_SAVED_FEEDBACK_MESSAGE,
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (_: Exception) {
                // Ignore non-UI context toast failures
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showToast()
        } else {
            mainHandler.post(showToast)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        ensureChannel(appContext)
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return false

        val editIntent = Intent(appContext, QuickActionDialogActivity::class.java).apply {
            putExtra(QuickActionDialogActivity.EXTRA_MODE, QuickActionDialogActivity.MODE_EDIT_PIN)
            putExtra(QuickActionDialogActivity.EXTRA_PIN_ID, pin.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        }
        val editPending = PendingIntent.getActivity(
            appContext,
            410 + (pin.id.hashCode() and 0xFF),
            editIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val (title, body) = buildNotificationText(pin)
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shift_location)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(editPending)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
        return true
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_ID)
    }
}
