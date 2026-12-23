package app.thegigcompanion.android.location

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.R
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.android.twa.TwaLauncherActivity

/**
 * Posts high-priority forgotten-shift notifications (idle stationary, 8h check-in, 12h check-in)
 * with a 1-tap "End Shift" action directly in the notification shade.
 */
object ShiftReminderNotifier {
    const val REMINDER_CHANNEL_ID = "gc_shift_reminders"
    const val REMINDER_NOTIFICATION_ID = 1102

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(REMINDER_CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            REMINDER_CHANNEL_ID,
            context.getString(R.string.shift_reminder_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.shift_reminder_channel_desc)
            enableVibration(true)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun postReminder(context: Context, decision: ShiftReminderDecision): Boolean {
        val kind = decision.kind ?: return false
        val message = decision.message ?: return false
        val title = decision.title ?: "Still dashing?"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }

        ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false

        // Tapping notification opens the Shift screen directly (and prompts trim if 12h+)
        val targetAction = if (decision.shouldPromptTrim) "trim_shift" else "end_shift_prompt"
        val openUri = Uri.parse(GigCompanionBridge.PWA_APP_URL)
            .buildUpon()
            .appendQueryParameter("tab", "shift")
            .appendQueryParameter("gc_action", targetAction)
            .build()
        val openIntent = Intent(context, TwaLauncherActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = openUri
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            210 + kind.ordinal,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // 1-tap End Shift directly from the notification shade
        val endIntent = Intent(context, ShiftLocationService::class.java).apply {
            action = ShiftLocationService.ACTION_STOP_SHIFT
        }
        val endPending = PendingIntent.getService(
            context,
            220 + kind.ordinal,
            endIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // Dismiss / Keep Going action resets idle timer cleanly
        val keepIntent = Intent(context, ShiftLocationService::class.java).apply {
            action = ShiftLocationService.ACTION_DISMISS_REMINDER
        }
        val keepPending = PendingIntent.getService(
            context,
            230 + kind.ordinal,
            keepIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, REMINDER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shift_location)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, "End Shift", endPending)
            .addAction(0, "Still Dashing", keepPending)
            .build()

        manager.notify(REMINDER_NOTIFICATION_ID, notification)
        return true
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(REMINDER_NOTIFICATION_ID)
    }
}
