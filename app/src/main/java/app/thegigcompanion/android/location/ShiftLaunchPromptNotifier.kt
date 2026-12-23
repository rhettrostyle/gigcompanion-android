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
import app.thegigcompanion.capture.ShiftLaunchPromptDecision

/**
 * Posts the opt-in high-priority notification:
 * `"[App Name] opened — Start GigCompanion shift?"`
 * with 1-tap **Start Shift** (using Android's notification-interaction exemption) and
 * **Not Now** (2-hour per-app cooldown) actions.
 */
object ShiftLaunchPromptNotifier {
    const val CHANNEL_ID = "gc_shift_launch_prompts"
    const val NOTIFICATION_ID = 1103

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.shift_launch_prompt_channel_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.shift_launch_prompt_channel_desc)
            enableVibration(true)
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun postPrompt(context: Context, decision: ShiftLaunchPromptDecision): Boolean {
        val platform = decision.platform ?: return false
        val title = decision.title ?: return false
        val body = decision.body ?: "Tap Start Shift to track mileage and show live offer grades."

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

        // Tapping notification body opens the Shift tab directly
        val openUri = Uri.parse(GigCompanionBridge.PWA_APP_URL)
            .buildUpon()
            .appendQueryParameter("tab", "shift")
            .build()
        val openIntent = Intent(context, TwaLauncherActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            data = openUri
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            context,
            310 + platform.ordinal,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // Action 1: 1-tap "Start Shift" via notification-interaction BroadcastReceiver
        val startIntent = Intent(context, ShiftLaunchPromptReceiver::class.java).apply {
            action = ShiftLaunchPromptReceiver.ACTION_START_SHIFT_FROM_PROMPT
            putExtra(ShiftLaunchPromptReceiver.EXTRA_PLATFORM_NAME, platform.displayName)
            putExtra(ShiftLaunchPromptReceiver.EXTRA_PLATFORM_KEY, platform.wireKey)
        }
        val startPending = PendingIntent.getBroadcast(
            context,
            320 + platform.ordinal,
            startIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        // Action 2: "Not Now" dismisses & sets 2-hour cooldown for this gig app
        val notNowIntent = Intent(context, ShiftLaunchPromptReceiver::class.java).apply {
            action = ShiftLaunchPromptReceiver.ACTION_NOT_NOW_FROM_PROMPT
            putExtra(ShiftLaunchPromptReceiver.EXTRA_PLATFORM_NAME, platform.displayName)
            putExtra(ShiftLaunchPromptReceiver.EXTRA_PLATFORM_KEY, platform.wireKey)
        }
        val notNowPending = PendingIntent.getBroadcast(
            context,
            330 + platform.ordinal,
            notNowIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shift_location)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .addAction(0, "Start Shift", startPending)
            .addAction(0, "Not Now", notNowPending)
            .build()

        manager.notify(NOTIFICATION_ID, notification)
        return true
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_ID)
    }
}
