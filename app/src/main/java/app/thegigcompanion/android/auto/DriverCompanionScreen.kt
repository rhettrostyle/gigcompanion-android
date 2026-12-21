package app.thegigcompanion.android.auto

import android.content.SharedPreferences
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.thegigcompanion.android.R
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ActiveOfferSnapshot
import app.thegigcompanion.android.location.GeoMath
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.ShiftStateStore
import java.util.Locale

/**
 * Android Auto `POI` companion screen rendered as a map-free [ListTemplate] so there is
 * no duplicate map alongside Google Maps in Coolwalk split-screen mode.
 *
 * Displays (strictly <= 6 rows per Car App Library constraints):
 * 1. **Active Shift Summary Row** — live status, tracked miles, earnings, personal net $/hr
 *    (tapping opens [ShiftDetailScreen]).
 * 2. **Current Offer Row** — color-coded tier/status badge (Green S/A, Yellow B/C, Red D/F)
 *    with payout, miles, net $/hr, and 1-tap native Google Maps navigation handoff.
 * 3. **Saved Doorstep Pins** — synced from [DoorstepPinStore] with clean at-a-glance labels
 *    (replacing raw coordinate keys with `Doorstep Pin · X.X mi` or the pin's note/name)
 *    and 1-tap `google.navigation:q=lat,lng&mode=d` handoff.
 */
class DriverCompanionScreen(carContext: CarContext) : Screen(carContext) {

    private val stateListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        invalidate()
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                ShiftStateStore.registerListener(carContext, stateListener)
                DoorstepPinStore.registerListener(carContext, stateListener)
                invalidate()
            }

            override fun onStop(owner: LifecycleOwner) {
                ShiftStateStore.unregisterListener(carContext, stateListener)
                DoorstepPinStore.unregisterListener(carContext, stateListener)
            }
        })
    }

    override fun onGetTemplate(): Template {
        val snapshot = ShiftStateStore.read(carContext)
        val anchorLat = snapshot.lastLat ?: AutoCompanionHelper.DEFAULT_ANCHOR_LAT
        val anchorLng = snapshot.lastLng ?: AutoCompanionHelper.DEFAULT_ANCHOR_LNG
        val maxRows = AutoCompanionHelper.resolveListLimit(carContext)

        val itemListBuilder = ItemList.Builder()
        var rowCount = 0

        // Row 1: Active Shift Summary (status, live miles, earnings, net $/hr)
        itemListBuilder.addItem(buildShiftSummaryRow(snapshot))
        rowCount += 1

        // Row 2: Current Offer (synced from cockpit, or clearly labeled preview)
        if (rowCount < maxRows) {
            val offer = snapshot.activeOffer ?: buildSampleOfferPreview(anchorLat, anchorLng)
            val isSampleOffer = snapshot.activeOffer == null
            itemListBuilder.addItem(
                buildOfferRow(
                    offer = offer,
                    isSample = isSampleOffer,
                    advancedDebug = snapshot.advancedDebugMode,
                    anchorLat = anchorLat,
                    anchorLng = anchorLng,
                ),
            )
            rowCount += 1
        }

        // Remaining Rows (respecting head-unit ConstraintManager <= 6 row limit): Saved Doorstep Pins
        val displayPins = DoorstepPinStore.readDisplayPins(carContext, anchorLat, anchorLng)
        val remainingSlots = (maxRows - rowCount).coerceAtLeast(0)
        displayPins.take(remainingSlots).forEach { pin ->
            itemListBuilder.addItem(buildDoorstepPinRow(pin, anchorLat, anchorLng))
        }

        // Car App Library ListTemplate ActionStrip allows at most 1 custom-titled action:
        // keep "Pins" as the single text action and render Refresh as an icon-only Action.
        val refreshIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_refresh),
        ).build()

        val actionStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle("Pins")
                    .setOnClickListener {
                        screenManager.push(DoorstepPinListScreen(carContext))
                    }
                    .build(),
            )
            .addAction(
                Action.Builder()
                    .setIcon(refreshIcon)
                    .setOnClickListener { invalidate() }
                    .build(),
            )
            .build()

        return ListTemplate.Builder()
            .setTitle("GigCompanion")
            .setHeaderAction(Action.APP_ICON)
            .setSingleList(itemListBuilder.build())
            .setActionStrip(actionStrip)
            .build()
    }

    private fun buildShiftSummaryRow(snapshot: ShiftSnapshot): Row {
        val hasEarnings = snapshot.earningsUsd > 0.0 || snapshot.netPerHourUsd > 0.0
        val title = when {
            snapshot.isActive && hasEarnings -> String.format(
                Locale.US,
                "Shift Active · $%.2f ($%.0f/hr)",
                snapshot.earningsUsd,
                snapshot.netPerHourUsd,
            )
            snapshot.isActive -> String.format(
                Locale.US,
                "Shift Active · %.1f mi",
                snapshot.totalMiles,
            )
            hasEarnings -> String.format(
                Locale.US,
                "Ready · $%.2f ($%.0f/hr)",
                snapshot.earningsUsd,
                snapshot.netPerHourUsd,
            )
            else -> "Ready to Drive · Tap for Shift"
        }

        val statusBadge = if (snapshot.isActive) "LIVE" else "READY"
        val statusColor = if (snapshot.isActive) CarColor.GREEN else CarColor.BLUE
        val detailSuffix = if (snapshot.advancedDebugMode) {
            if (snapshot.isActive) {
                val geoPart = snapshot.lastGeohash?.let { " · $it" } ?: ""
                "${snapshot.platform} · ${snapshot.fixCount} GPS$geoPart"
            } else {
                "${snapshot.platform} · ${snapshot.fixCount} GPS · Debug"
            }
        } else {
            if (snapshot.isActive) {
                "Tracking tax miles · ${snapshot.vehiclePreset.displayName}"
            } else {
                "${snapshot.vehiclePreset.displayName} · \$0.76/mi IRS"
            }
        }

        return Row.Builder()
            .setTitle(AutoCompanionHelper.truncateForCar(title, 40))
            .addText(
                AutoCompanionHelper.buildDistanceLine(
                    miles = snapshot.totalMiles,
                    badgeText = statusBadge,
                    badgeColor = statusColor,
                    suffix = AutoCompanionHelper.truncateForCar(detailSuffix, 36),
                ),
            )
            .setBrowsable(true)
            .setOnClickListener {
                screenManager.push(ShiftDetailScreen(carContext))
            }
            .build()
    }

    private fun buildOfferRow(
        offer: ActiveOfferSnapshot,
        isSample: Boolean,
        advancedDebug: Boolean,
        anchorLat: Double,
        anchorLng: Double,
    ): Row {
        val tierKey = AutoCompanionHelper.resolveTierColorKey(offer.gradeLetter, offer.netPerHourUsd)
        val tierColor = AutoCompanionHelper.toCarColor(tierKey)
        val pinLat = offer.lat ?: (anchorLat + 0.008)
        val pinLng = offer.lng ?: (anchorLng + 0.006)

        val tierTag = if (advancedDebug) {
            when (tierKey) {
                TierColorKey.GREEN -> "${offer.gradeLetter}-Tier"
                TierColorKey.YELLOW -> "${offer.gradeLetter} · Caution"
                TierColorKey.RED -> "${offer.gradeLetter} · Low"
            }
        } else {
            when (tierKey) {
                TierColorKey.GREEN -> "Take It"
                TierColorKey.YELLOW -> "Borderline"
                TierColorKey.RED -> "Pass"
            }
        }
        val title = if (advancedDebug) {
            val titlePrefix = if (isSample) "Offer Preview" else offer.title
            String.format(
                Locale.US,
                "%s · $%.2f ($%.0f/hr)",
                AutoCompanionHelper.truncateForCar(titlePrefix, 20),
                offer.payoutUsd,
                offer.netPerHourUsd,
            )
        } else {
            AutoCompanionHelper.formatPlainOfferVerdict(offer.gradeLetter, offer.netPerHourUsd)
        }
        val noteSuffix = if (advancedDebug) {
            offer.notes?.takeIf { it.isNotBlank() } ?: "${offer.platform} · Tap to Nav"
        } else {
            String.format(Locale.US, "$%.2f · Tap for Google Maps", offer.payoutUsd)
        }

        return Row.Builder()
            .setTitle(AutoCompanionHelper.truncateForCar(title, 40))
            .addText(
                AutoCompanionHelper.buildDistanceLine(
                    miles = offer.miles,
                    badgeText = tierTag,
                    badgeColor = tierColor,
                    suffix = AutoCompanionHelper.truncateForCar(noteSuffix, 34),
                ),
            )
            .setOnClickListener {
                AutoCompanionHelper.launchCarNavigation(
                    carContext = carContext,
                    destinationLabel = offer.title,
                    lat = offer.lat ?: if (isSample) pinLat else null,
                    lng = offer.lng ?: if (isSample) pinLng else null,
                )
            }
            .build()
    }

    private fun buildDoorstepPinRow(
        pin: DoorstepPinRecord,
        anchorLat: Double,
        anchorLng: Double,
    ): Row {
        val colorKey = AutoCompanionHelper.resolvePinColorKey(pin)
        val badgeColor = AutoCompanionHelper.toCarColor(colorKey)
        val distMiles = GeoMath.haversineMiles(anchorLat, anchorLng, pin.lat, pin.lng)
        val title = AutoCompanionHelper.formatCarPinTitle(pin, distMiles = distMiles, maxChars = 38)
        val badgeText = if (colorKey == TierColorKey.YELLOW) "Gate/Note" else "Exact Pin"
        val titleHasDistance = title.startsWith("Doorstep Pin · ")
        val noteAlreadyInTitle = !pin.notes.isNullOrBlank() && title == AutoCompanionHelper.truncateForCar(pin.notes, 38)

        val subtitle = if (titleHasDistance) {
            val suffix = pin.platform?.takeIf { it.isNotBlank() }
                ?.let { "$it · Tap for Maps" }
                ?: "Tap for Google Maps"
            AutoCompanionHelper.buildColoredStatusLine(
                badgeText = badgeText,
                badgeColor = badgeColor,
                suffix = AutoCompanionHelper.truncateForCar(suffix, 32),
            )
        } else {
            val suffixText = when {
                !noteAlreadyInTitle && !pin.notes.isNullOrBlank() -> pin.notes
                !pin.platform.isNullOrBlank() -> "${pin.platform} · Tap for Maps"
                else -> "Tap for Google Maps"
            }
            AutoCompanionHelper.buildDistanceLine(
                miles = distMiles,
                badgeText = badgeText,
                badgeColor = badgeColor,
                suffix = AutoCompanionHelper.truncateForCar(suffixText, 32),
            )
        }

        return Row.Builder()
            .setTitle(title)
            .addText(subtitle)
            .setOnClickListener {
                AutoCompanionHelper.launchCarNavigation(
                    carContext = carContext,
                    destinationLabel = title,
                    lat = pin.lat,
                    lng = pin.lng,
                )
            }
            .build()
    }

    private fun buildSampleOfferPreview(anchorLat: Double, anchorLng: Double): ActiveOfferSnapshot {
        return ActiveOfferSnapshot(
            title = "Dining Corridor",
            platform = "DoorDash",
            payoutUsd = 19.50,
            miles = 3.8,
            netPerHourUsd = 34.0,
            gradeLetter = "S",
            notes = "DoorDash · Tap for Maps [Sample]",
            lat = anchorLat + 0.008,
            lng = anchorLng + 0.006,
        )
    }
}
