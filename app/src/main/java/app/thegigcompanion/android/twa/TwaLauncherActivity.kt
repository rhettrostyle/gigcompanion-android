package app.thegigcompanion.android.twa

import android.net.Uri
import app.thegigcompanion.android.auto.CarAlertCoordinator
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import com.google.androidbrowserhelper.trusted.LauncherActivity

/**
 * Full-screen Trusted Web Activity (TWA) host wrapping `https://thegigcompanion.app/app`.
 *
 * Once `/.well-known/assetlinks.json` contains this APK's SHA-256 signing certificate
 * fingerprint, Chrome launches GigCompanion full-screen with no browser URL bar and
 * delegates `navigator.geolocation` through [GigCompanionDelegationService] across
 * both `https://thegigcompanion.app` and `@array/additional_trusted_origins`.
 */
class TwaLauncherActivity : LauncherActivity() {
    override fun getLaunchingUrl(): Uri {
        val incoming = intent?.data
        if (incoming != null && incoming.scheme == "https") {
            val host = incoming.host?.lowercase()
            if (host == "thegigcompanion.app" || host == "web.thegigcompanion.app") {
                ingestBridgeQueryParams(incoming)
                return incoming
            }
        }
        return Uri.parse(GigCompanionBridge.PWA_APP_URL)
    }

    private fun ingestBridgeQueryParams(uri: Uri) {
        val pinAddr = uri.getQueryParameter("sync_pin_addr")?.trim().orEmpty()
        val pinLat = uri.getQueryParameter("sync_pin_lat")?.toDoubleOrNull()
        val pinLng = uri.getQueryParameter("sync_pin_lng")?.toDoubleOrNull()
        if (pinAddr.isNotEmpty() && pinLat != null && pinLng != null &&
            DoorstepPinStore.isValidCoordinate(pinLat, pinLng)
        ) {
            val savedPin = DoorstepPinStore.upsertPin(
                context = this,
                addressKey = pinAddr,
                lat = pinLat,
                lng = pinLng,
                label = uri.getQueryParameter("sync_pin_label"),
                notes = uri.getQueryParameter("sync_pin_notes"),
                platform = uri.getQueryParameter("sync_pin_platform"),
            )
            if (uri.getQueryParameter("announce_pin") == "1") {
                CarAlertCoordinator.announceDoorstepArrival(this, savedPin)
            }
        }

        val offerTitle = uri.getQueryParameter("sync_offer_title")?.trim().orEmpty()
        val offerPayout = uri.getQueryParameter("sync_offer_payout")?.toDoubleOrNull()
        val offerMiles = uri.getQueryParameter("sync_offer_miles")?.toDoubleOrNull()
        val offerNetHr = uri.getQueryParameter("sync_offer_net_hr")?.toDoubleOrNull()
        if (offerTitle.isNotEmpty() && offerPayout != null && offerMiles != null && offerNetHr != null) {
            val offer = ActiveOfferSnapshot(
                title = offerTitle,
                platform = uri.getQueryParameter("sync_offer_platform")?.trim().orEmpty().ifEmpty { "DoorDash" },
                payoutUsd = offerPayout,
                miles = offerMiles,
                netPerHourUsd = offerNetHr,
                gradeLetter = uri.getQueryParameter("sync_offer_grade")?.trim().orEmpty().ifEmpty { "A" },
                notes = uri.getQueryParameter("sync_offer_notes"),
                lat = uri.getQueryParameter("sync_offer_lat")?.toDoubleOrNull(),
                lng = uri.getQueryParameter("sync_offer_lng")?.toDoubleOrNull(),
            )
            ShiftStateStore.setActiveOffer(this, offer)
            CarAlertCoordinator.announceOffer(this, offer)
        }

        val earnings = uri.getQueryParameter("sync_earnings")?.toDoubleOrNull()
        val netHr = uri.getQueryParameter("sync_net_hr")?.toDoubleOrNull()
        val orders = uri.getQueryParameter("sync_orders")?.toIntOrNull() ?: 0
        if (earnings != null || netHr != null) {
            ShiftStateStore.updateCockpitMetrics(
                context = this,
                earningsUsd = earnings ?: 0.0,
                netPerHourUsd = netHr ?: 0.0,
                acceptedOrders = orders,
            )
        }
    }
}
