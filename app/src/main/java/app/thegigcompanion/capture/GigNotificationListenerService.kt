package app.thegigcompanion.capture

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.overlay.FloatingOfferOverlayManager
import app.thegigcompanion.capture.overlay.OfferOverlayMapper
import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.GrubhubParser
import app.thegigcompanion.capture.parsers.InstacartParser
import app.thegigcompanion.capture.parsers.SparkParser
import app.thegigcompanion.capture.parsers.UberEatsParser

/**
 * Read-only NotificationListenerService for allowlisted gig driver apps
 * (DoorDash, Uber Eats, Instacart, Grubhub, Walmart Spark).
 *
 * Strictly gated behind `ShiftStateStore.read(this).isActive == true`.
 * Processes notification text strictly in-memory, feeds parsed offers into [OfferEvaluator],
 * and drives the non-blocking [FloatingOfferOverlayManager] without storing raw text or
 * performing any automated clicks/gestures.
 */
class GigNotificationListenerService : NotificationListenerService() {

    private val parserRegistry = OfferParserRegistry(
        listOf(
            DoorDashParser(),
            UberEatsParser(),
            InstacartParser(),
            GrubhubParser(),
            SparkParser(),
        ),
    )

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val platform = GigPlatform.fromPackage(pkg) ?: return

        val shiftSnapshot = ShiftStateStore.read(this)
        if (!shiftSnapshot.isActive) {
            FloatingOfferOverlayManager.dismiss()
            return
        }

        val extras = sbn.notification?.extras ?: return
        val payload = NotificationPayload(
            packageName = pkg,
            postedAtMs = sbn.postTime,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            channelId = sbn.notification?.channelId,
        )

        val parser = parserRegistry.parserFor(platform) ?: return
        val offer = parser.parseNotification(payload) ?: return
        val evaluation = OfferEvaluator.evaluate(
            offer = offer,
            vehiclePreset = shiftSnapshot.vehiclePreset,
            wearRatePerMileUsd = ShiftStateStore.getWearRatePerMileUsd(this),
        ) ?: return

        val overlayState = OfferOverlayMapper.toOverlayState(
            offer = offer,
            evaluation = evaluation,
            savedPins = DoorstepPinStore.readSavedPins(this),
        )
        FloatingOfferOverlayManager.show(
            context = this,
            platform = platform,
            state = overlayState,
            isShiftActive = shiftSnapshot.isActive,
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        val platform = GigPlatform.fromPackage(pkg) ?: return
        FloatingOfferOverlayManager.dismissIfPlatform(platform)
    }

    override fun onListenerDisconnected() {
        FloatingOfferOverlayManager.dismiss()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        FloatingOfferOverlayManager.dismiss()
        super.onDestroy()
    }
}
