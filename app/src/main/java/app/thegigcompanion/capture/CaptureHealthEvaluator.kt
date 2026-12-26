package app.thegigcompanion.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore

enum class BrokenHealthGate(val wireKey: String) {
    PRECISE_LOCATION("precise_location"),
    ACCESSIBILITY("accessibility"),
    NOTIFICATION_LISTENER("notification_listener"),
    SHIFT_SYNC("shift_sync"),
}

data class CaptureHealthSnapshot(
    val accessibilityEnabled: Boolean,
    val notificationListenerEnabled: Boolean,
    val preciseLocationGranted: Boolean,
    val backgroundGpsRunning: Boolean,
    val isShiftActive: Boolean,
)

data class HealthWarningPill(
    val gate: BrokenHealthGate,
    val message: String,
    val brokenCount: Int,
)

/**
 * Pure evaluator for the compact "show only when broken" Shift screen health indicator.
 * Returns `null` when all capture & GPS gates are healthy so the UI hides the indicator completely.
 */
object CaptureHealthEvaluator {

    fun evaluate(snapshot: CaptureHealthSnapshot): HealthWarningPill? {
        val broken = mutableListOf<Pair<BrokenHealthGate, String>>()

        if (!snapshot.preciseLocationGranted) {
            broken.add(
                BrokenHealthGate.PRECISE_LOCATION to "GPS blocked: Precise Location is Off · Tap to fix",
            )
        }
        if (!snapshot.accessibilityEnabled) {
            broken.add(
                BrokenHealthGate.ACCESSIBILITY to "Auto-Capture paused: Accessibility is Off · Tap to fix",
            )
        }
        if (!snapshot.notificationListenerEnabled) {
            broken.add(
                BrokenHealthGate.NOTIFICATION_LISTENER to "Auto-Capture paused: Notifications Off · Tap to fix",
            )
        }
        if (snapshot.isShiftActive && snapshot.preciseLocationGranted && !snapshot.backgroundGpsRunning) {
            broken.add(
                BrokenHealthGate.SHIFT_SYNC to "GPS paused: Background Shift GPS Off · Tap to fix",
            )
        }

        val primary = broken.firstOrNull() ?: return null
        return HealthWarningPill(
            gate = primary.first,
            message = primary.second,
            brokenCount = broken.size,
        )
    }

    fun isPreciseLocationGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun captureCurrentHealth(context: Context): CaptureHealthSnapshot {
        val shift = ShiftStateStore.read(context)
        return CaptureHealthSnapshot(
            accessibilityEnabled = AutoCaptureConsentManager.isAccessibilityServiceEnabled(context),
            notificationListenerEnabled = AutoCaptureConsentManager.isNotificationListenerEnabled(context),
            preciseLocationGranted = isPreciseLocationGranted(context),
            backgroundGpsRunning = ShiftLocationService.isTrackingActive && shift.isActive,
            isShiftActive = shift.isActive,
        )
    }
}
