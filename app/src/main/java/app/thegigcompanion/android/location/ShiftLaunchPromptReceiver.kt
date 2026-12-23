package app.thegigcompanion.android.location

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import app.thegigcompanion.capture.ShiftLaunchPromptEvaluator

/**
 * Handles the 1-tap notification actions from [ShiftLaunchPromptNotifier]:
 * - [ACTION_START_SHIFT_FROM_PROMPT]: sets `isShiftActive = true` in [ShiftStateStore] and
 *   starts [ShiftLocationService] cleanly using Android's notification-interaction FGS exemption.
 * - [ACTION_NOT_NOW_FROM_PROMPT]: dismisses the notification and applies a 2-hour cooldown
 *   for that specific gig app so it does not nag.
 */
class ShiftLaunchPromptReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val platformName = intent.getStringExtra(EXTRA_PLATFORM_NAME)
            ?.trim()
            ?.ifBlank { null }
            ?: "Multi-App"
        val platformKey = intent.getStringExtra(EXTRA_PLATFORM_KEY)
            ?.trim()
            ?.ifBlank { null }

        ShiftLaunchPromptNotifier.cancel(context)

        when (action) {
            ACTION_START_SHIFT_FROM_PROMPT -> {
                if (platformKey != null) {
                    ShiftStateStore.clearGigAppLaunchPromptCooldown(context, platformKey)
                }
                ShiftStateStore.startShift(context, platformName)
                val hasLocation = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED
                if (hasLocation) {
                    try {
                        ShiftLocationService.start(context, platformName)
                    } catch (_: Exception) {
                        // ShiftStateStore.isActive is already synced cleanly even if OS blocks FGS start
                    }
                }
                Toast.makeText(context, "GigCompanion shift started ($platformName)", Toast.LENGTH_SHORT).show()
            }
            ACTION_NOT_NOW_FROM_PROMPT -> {
                if (platformKey != null) {
                    val cooldownUntil = ShiftLaunchPromptEvaluator.computeNotNowCooldownUntilMs(
                        System.currentTimeMillis(),
                    )
                    ShiftStateStore.setGigAppLaunchPromptCooldownUntilMs(
                        context = context,
                        platformWireKey = platformKey,
                        untilMs = cooldownUntil,
                    )
                }
            }
        }
    }

    companion object {
        const val ACTION_START_SHIFT_FROM_PROMPT = "app.thegigcompanion.android.action.START_SHIFT_FROM_PROMPT"
        const val ACTION_NOT_NOW_FROM_PROMPT = "app.thegigcompanion.android.action.NOT_NOW_FROM_PROMPT"
        const val EXTRA_PLATFORM_NAME = "extra_platform_name"
        const val EXTRA_PLATFORM_KEY = "extra_platform_key"
    }
}
