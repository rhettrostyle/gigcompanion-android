package app.thegigcompanion.android.location

import android.content.Context
import android.content.SharedPreferences
import app.thegigcompanion.capture.ActiveTripStore
import app.thegigcompanion.capture.CancelPay
import app.thegigcompanion.capture.DoorDashCompletionSummary
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.OrderCompletionSummary
import app.thegigcompanion.capture.stackpilot.DriverSharing
import app.thegigcompanion.capture.stackpilot.SharedStoreWaits
import app.thegigcompanion.capture.toOrderCompletionSummary
import app.thegigcompanion.capture.overlay.OfferOverlayMapper
import app.thegigcompanion.capture.parsers.ParserUtils
import java.util.UUID

enum class SimpleVehiclePreset(
    val wireKey: String,
    val displayName: String,
    val mpg: Double,
    val fuelCostPerUnit: Double,
    val irsMileageRate2026H2: Double,
    val targetHourlyUsd: Double,
) {
    GAS_CAR(
        wireKey = "gas_car",
        displayName = "Gas Car",
        mpg = 28.0,
        fuelCostPerUnit = 3.35,
        irsMileageRate2026H2 = 0.76,
        targetHourlyUsd = 22.0,
    ),
    HYBRID(
        wireKey = "hybrid",
        displayName = "Hybrid",
        mpg = 48.0,
        fuelCostPerUnit = 3.35,
        irsMileageRate2026H2 = 0.76,
        targetHourlyUsd = 22.0,
    ),
    EV(
        wireKey = "ev",
        displayName = "EV",
        mpg = 115.0,
        fuelCostPerUnit = 1.40,
        irsMileageRate2026H2 = 0.76,
        targetHourlyUsd = 22.0,
    ),
    SCOOTER(
        wireKey = "scooter",
        displayName = "Scooter",
        mpg = 85.0,
        fuelCostPerUnit = 3.35,
        irsMileageRate2026H2 = 0.76,
        targetHourlyUsd = 20.0,
    );

    companion object {
        fun fromWireKey(raw: String?): SimpleVehiclePreset {
            return entries.firstOrNull { it.wireKey.equals(raw?.trim(), ignoreCase = true) } ?: GAS_CAR
        }
    }
}

data class ActiveOfferSnapshot(
    val title: String,
    val platform: String,
    val payoutUsd: Double,
    val miles: Double,
    val netPerHourUsd: Double,
    val gradeLetter: String,
    val notes: String?,
    val lat: Double?,
    val lng: Double?,
)

data class ShiftSnapshot(
    val isActive: Boolean,
    val shiftId: String?,
    val platform: String,
    val startedAtMs: Long,
    val totalMiles: Double,
    val earningsUsd: Double,
    val netPerHourUsd: Double,
    val acceptedOrders: Int,
    val lastLat: Double?,
    val lastLng: Double?,
    val lastGeohash: String?,
    val lastFixAtMs: Long,
    val fixCount: Int,
    val ttsEnabled: Boolean,
    val advancedDebugMode: Boolean,
    val vehiclePreset: SimpleVehiclePreset,
    val activeOffer: ActiveOfferSnapshot?,
    val cashTipsUsd: Double = 0.0,
    val idleAnchorLat: Double? = null,
    val idleAnchorLng: Double? = null,
    val idleAnchorAtMs: Long = 0L,
    val idleReminderSent: Boolean = false,
    val checkin8hSent: Boolean = false,
    val checkin12hSent: Boolean = false,
    val quickNotesCount: Int = 0,
    val declinedOrders: Int = 0,
    val pinApproachTtsEnabled: Boolean = ShiftStateStore.DEFAULT_PIN_APPROACH_TTS_ENABLED,
    val autoSavePrivatePinOnDropOff: Boolean = ShiftStateStore.DEFAULT_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF,
    val lastFixAccuracyMeters: Float? = null,
)

/**
 * Local persistent store for the active background GPS shift so tracked mileage survives
 * app switching (DoorDash / Uber Eats / Google Maps) and process restarts.
 */
object ShiftStateStore {
    private const val PREFS_NAME = "gc_shift_state_v1"

    private const val KEY_ACTIVE = "is_active"
    private const val KEY_SHIFT_ID = "shift_id"
    private const val KEY_PLATFORM = "platform"
    private const val KEY_STARTED_AT = "started_at_ms"
    private const val KEY_TOTAL_MILES_BITS = "total_miles_bits"
    private const val KEY_EARNINGS_BITS = "earnings_usd_bits"
    private const val KEY_NET_PER_HR_BITS = "net_per_hr_bits"
    private const val KEY_ACCEPTED_ORDERS = "accepted_orders"
    private const val KEY_HAS_LAST_FIX = "has_last_fix"
    private const val KEY_LAST_LAT_BITS = "last_lat_bits"
    private const val KEY_LAST_LNG_BITS = "last_lng_bits"
    private const val KEY_LAST_GEOHASH = "last_geohash"
    private const val KEY_LAST_FIX_AT = "last_fix_at_ms"
    private const val KEY_LAST_FIX_ACCURACY = "last_fix_accuracy_meters"
    const val DEFAULT_ADVANCED_DEBUG_MODE = false
    const val DEFAULT_PROMPT_SHIFT_ON_GIG_APP_OPEN = false
    const val DEFAULT_PIN_APPROACH_TTS_ENABLED = true
    const val DEFAULT_OFFER_TTS_ENABLED = true
    const val DEFAULT_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF = false

    /** Off until the driver opts in: the original consent screen did not cover names or addresses. */
    const val DEFAULT_CAR_CUSTOMER_DETAILS_ENABLED = false

    private const val KEY_FIX_COUNT = "fix_count"
    private const val KEY_TTS_ENABLED = "tts_enabled"
    private const val KEY_PIN_APPROACH_TTS_ENABLED = "pin_approach_tts_enabled"
    private const val KEY_OFFER_TTS_ENABLED = "offer_tts_enabled"
    private const val KEY_RECORDABLE_OFFER_TTS = "recordable_offer_tts_enabled"
    private const val KEY_MAPS_CARD_ENABLED = "maps_card_enabled"
    private const val KEY_STACK_PILOT_ENABLED = "stack_pilot_enabled"
    private const val KEY_STORE_WAIT_SHARING = "store_wait_sharing"
    private const val KEY_DROP_OFF_SPOTS = "drop_off_spots"
    private const val KEY_NOTE_SHARING = "delivery_note_sharing"
    private const val KEY_STORE_WAIT_CONTRIBUTOR = "store_wait_contributor"
    private const val KEY_MAPS_CARD_EXPANDED = "maps_card_expanded"
    private const val KEY_MAPS_CARD_BOTTOM_PX = "maps_card_bottom_px"
    private const val KEY_CAR_CUSTOMER_DETAILS_ENABLED = "car_customer_details_enabled"
    private const val KEY_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF = "auto_save_private_pin_on_drop_off"
    private const val KEY_ADVANCED_DEBUG_MODE = "advanced_debug_mode"
    private const val KEY_PROMPT_SHIFT_ON_GIG_APP_OPEN = "prompt_shift_on_gig_app_open"
    private const val KEY_LAUNCH_PROMPT_COOLDOWN_PREFIX = "gig_launch_prompt_cooldown_"
    private const val KEY_LAUNCH_PROMPT_LAST_POSTED_PREFIX = "gig_launch_prompt_last_posted_"
    private const val KEY_SIMPLE_VEHICLE_PRESET = "simple_vehicle_preset"
    private const val KEY_WEAR_RATE_PER_MILE_BITS = "wear_rate_per_mile_bits"
    private const val KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED = "auto_capture_disclosure_accepted"
    private const val KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED_AT = "auto_capture_disclosure_accepted_at_ms"
    private const val KEY_DISMISSED_PERMISSION_IDS = "dismissed_permission_ids"
    private const val KEY_WELCOME_COMPLETED = "welcome_completed"
    private const val KEY_ANDROID_ONBOARDING_COMPLETED = "android_onboarding_completed_v1"
    private const val KEY_HAS_VISITED_ACCESSIBILITY_FOR_UNLOCK = "has_visited_accessibility_for_unlock_v1"
    private const val KEY_NAVIGATION_MODE = "navigation_mode_v1"
    private const val KEY_BUBBLE_MAPS_TOGGLE_ENABLED = "bubble_maps_toggle_enabled_v1"
    private const val KEY_LOCAL_DISPLAY_NAME = "local_display_name"
    const val DEFAULT_WEAR_RATE_PER_MILE_USD = 0.0
    private const val KEY_HAS_OFFER = "has_active_offer"
    private const val KEY_OFFER_TITLE = "offer_title"
    private const val KEY_OFFER_PLATFORM = "offer_platform"
    private const val KEY_OFFER_PAYOUT_BITS = "offer_payout_bits"
    private const val KEY_OFFER_MILES_BITS = "offer_miles_bits"
    private const val KEY_OFFER_NET_HR_BITS = "offer_net_hr_bits"
    private const val KEY_OFFER_GRADE = "offer_grade"
    private const val KEY_OFFER_NOTES = "offer_notes"
    private const val KEY_OFFER_HAS_COORDS = "offer_has_coords"
    private const val KEY_OFFER_LAT_BITS = "offer_lat_bits"
    private const val KEY_OFFER_LNG_BITS = "offer_lng_bits"
    private const val KEY_CASH_TIPS_BITS = "cash_tips_usd_bits"
    private const val KEY_HAS_IDLE_ANCHOR = "has_idle_anchor"
    private const val KEY_IDLE_ANCHOR_LAT_BITS = "idle_anchor_lat_bits"
    private const val KEY_IDLE_ANCHOR_LNG_BITS = "idle_anchor_lng_bits"
    private const val KEY_IDLE_ANCHOR_AT = "idle_anchor_at_ms"
    private const val KEY_IDLE_REMINDER_SENT = "idle_reminder_sent"
    private const val KEY_CHECKIN_8H_SENT = "checkin_8h_sent"
    private const val KEY_CHECKIN_12H_SENT = "checkin_12h_sent"
    private const val KEY_QUICK_NOTES_COUNT = "quick_notes_count"
    private const val KEY_DECLINED_ORDERS = "declined_orders"
    private const val KEY_LAST_ACCEPTED_OFFER_DEDUPE = "last_accepted_offer_dedupe"
    private const val KEY_LAST_DECLINED_OFFER_DEDUPE = "last_declined_offer_dedupe"
    private const val KEY_SEEN_COMPLETION_KEYS = "seen_completion_keys_v1"
    private const val KEY_OFFER_OVERLAY_Y_PX = "offer_overlay_y_px"
    private const val KEY_FLOATING_BUBBLE_Y_PREFIX = "floating_bubble_y_px_"
    private const val KEY_RECENT_GIG_APPS_CSV = "recent_gig_app_packages_v1"
    const val COMPLETION_DEDUPE_WINDOW_MS = 120_000L

    // Filter out stationary GPS jitter (< ~26 ft) and implausible GPS teleport spikes (> 2 mi / tick)
    private const val MAX_ACCEPTABLE_ACCURACY_METERS = 50f
    private const val MIN_DELTA_MILES = 0.005
    private const val MAX_DELTA_MILES = 2.0

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun read(context: Context): ShiftSnapshot {
        val p = prefs(context)
        val hasFix = p.getBoolean(KEY_HAS_LAST_FIX, false)
        val hasIdleAnchor = p.getBoolean(KEY_HAS_IDLE_ANCHOR, false)
        val hasOffer = p.getBoolean(KEY_HAS_OFFER, false)
        val offer = if (hasOffer) {
            val offerHasCoords = p.getBoolean(KEY_OFFER_HAS_COORDS, false)
            ActiveOfferSnapshot(
                title = p.getString(KEY_OFFER_TITLE, "Active Offer") ?: "Active Offer",
                platform = p.getString(KEY_OFFER_PLATFORM, "DoorDash") ?: "DoorDash",
                payoutUsd = Double.fromBits(p.getLong(KEY_OFFER_PAYOUT_BITS, 0.0.toRawBits())),
                miles = Double.fromBits(p.getLong(KEY_OFFER_MILES_BITS, 0.0.toRawBits())),
                netPerHourUsd = Double.fromBits(p.getLong(KEY_OFFER_NET_HR_BITS, 0.0.toRawBits())),
                gradeLetter = p.getString(KEY_OFFER_GRADE, "A") ?: "A",
                notes = p.getString(KEY_OFFER_NOTES, null),
                lat = if (offerHasCoords) Double.fromBits(p.getLong(KEY_OFFER_LAT_BITS, 0L)) else null,
                lng = if (offerHasCoords) Double.fromBits(p.getLong(KEY_OFFER_LNG_BITS, 0L)) else null,
            )
        } else {
            null
        }
        return ShiftSnapshot(
            isActive = p.getBoolean(KEY_ACTIVE, false),
            shiftId = p.getString(KEY_SHIFT_ID, null),
            platform = p.getString(KEY_PLATFORM, "Multi-App") ?: "Multi-App",
            startedAtMs = p.getLong(KEY_STARTED_AT, 0L),
            totalMiles = Double.fromBits(p.getLong(KEY_TOTAL_MILES_BITS, 0.0.toRawBits())),
            earningsUsd = Double.fromBits(p.getLong(KEY_EARNINGS_BITS, 0.0.toRawBits())),
            netPerHourUsd = Double.fromBits(p.getLong(KEY_NET_PER_HR_BITS, 0.0.toRawBits())),
            acceptedOrders = p.getInt(KEY_ACCEPTED_ORDERS, 0),
            lastLat = if (hasFix) Double.fromBits(p.getLong(KEY_LAST_LAT_BITS, 0L)) else null,
            lastLng = if (hasFix) Double.fromBits(p.getLong(KEY_LAST_LNG_BITS, 0L)) else null,
            lastGeohash = p.getString(KEY_LAST_GEOHASH, null),
            lastFixAtMs = p.getLong(KEY_LAST_FIX_AT, 0L),
            fixCount = p.getInt(KEY_FIX_COUNT, 0),
            ttsEnabled = p.getBoolean(KEY_TTS_ENABLED, true),
            advancedDebugMode = p.getBoolean(KEY_ADVANCED_DEBUG_MODE, DEFAULT_ADVANCED_DEBUG_MODE),
            vehiclePreset = SimpleVehiclePreset.fromWireKey(
                p.getString(KEY_SIMPLE_VEHICLE_PRESET, SimpleVehiclePreset.GAS_CAR.wireKey),
            ),
            activeOffer = offer,
            cashTipsUsd = Double.fromBits(p.getLong(KEY_CASH_TIPS_BITS, 0.0.toRawBits())),
            idleAnchorLat = if (hasIdleAnchor) Double.fromBits(p.getLong(KEY_IDLE_ANCHOR_LAT_BITS, 0L)) else null,
            idleAnchorLng = if (hasIdleAnchor) Double.fromBits(p.getLong(KEY_IDLE_ANCHOR_LNG_BITS, 0L)) else null,
            idleAnchorAtMs = p.getLong(KEY_IDLE_ANCHOR_AT, 0L),
            idleReminderSent = p.getBoolean(KEY_IDLE_REMINDER_SENT, false),
            checkin8hSent = p.getBoolean(KEY_CHECKIN_8H_SENT, false),
            checkin12hSent = p.getBoolean(KEY_CHECKIN_12H_SENT, false),
            quickNotesCount = p.getInt(KEY_QUICK_NOTES_COUNT, 0),
            declinedOrders = p.getInt(KEY_DECLINED_ORDERS, 0),
            pinApproachTtsEnabled = p.getBoolean(
                KEY_PIN_APPROACH_TTS_ENABLED,
                DEFAULT_PIN_APPROACH_TTS_ENABLED,
            ),
            autoSavePrivatePinOnDropOff = p.getBoolean(
                KEY_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF,
                DEFAULT_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF,
            ),
            lastFixAccuracyMeters = if (hasFix && p.contains(KEY_LAST_FIX_ACCURACY)) {
                p.getFloat(KEY_LAST_FIX_ACCURACY, -1f).takeIf { it.isFinite() && it >= 0f }
            } else {
                null
            },
        )
    }

    fun isAdvancedDebugMode(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ADVANCED_DEBUG_MODE, DEFAULT_ADVANCED_DEBUG_MODE)

    @Synchronized
    fun setAdvancedDebugMode(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_ADVANCED_DEBUG_MODE, enabled)
            .apply()
        return enabled
    }

    @Synchronized
    fun toggleAdvancedDebugMode(context: Context): Boolean =
        setAdvancedDebugMode(context, !isAdvancedDebugMode(context))

    fun isPromptShiftOnGigAppOpenEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PROMPT_SHIFT_ON_GIG_APP_OPEN, DEFAULT_PROMPT_SHIFT_ON_GIG_APP_OPEN)

    @Synchronized
    fun setPromptShiftOnGigAppOpenEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_PROMPT_SHIFT_ON_GIG_APP_OPEN, enabled)
            .apply()
        return enabled
    }

    fun isAutoSavePrivatePinOnDropOffEnabled(context: Context): Boolean =
        prefs(context).getBoolean(
            KEY_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF,
            DEFAULT_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF,
        )

    @Synchronized
    fun setAutoSavePrivatePinOnDropOffEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_AUTO_SAVE_PRIVATE_PIN_ON_DROP_OFF, enabled)
            .apply()
        return enabled
    }

    fun getGigAppLaunchPromptCooldownUntilMs(context: Context, platformWireKey: String): Long =
        prefs(context).getLong("$KEY_LAUNCH_PROMPT_COOLDOWN_PREFIX$platformWireKey", 0L)

    @Synchronized
    fun setGigAppLaunchPromptCooldownUntilMs(
        context: Context,
        platformWireKey: String,
        untilMs: Long,
    ) {
        prefs(context).edit()
            .putLong("$KEY_LAUNCH_PROMPT_COOLDOWN_PREFIX$platformWireKey", untilMs)
            .apply()
    }

    @Synchronized
    fun clearGigAppLaunchPromptCooldown(context: Context, platformWireKey: String) {
        prefs(context).edit()
            .remove("$KEY_LAUNCH_PROMPT_COOLDOWN_PREFIX$platformWireKey")
            .remove("$KEY_LAUNCH_PROMPT_LAST_POSTED_PREFIX$platformWireKey")
            .apply()
    }

    fun getGigAppLaunchPromptLastPostedAtMs(context: Context, platformWireKey: String): Long =
        prefs(context).getLong("$KEY_LAUNCH_PROMPT_LAST_POSTED_PREFIX$platformWireKey", 0L)

    @Synchronized
    fun setGigAppLaunchPromptLastPostedAtMs(
        context: Context,
        platformWireKey: String,
        postedAtMs: Long,
    ) {
        prefs(context).edit()
            .putLong("$KEY_LAUNCH_PROMPT_LAST_POSTED_PREFIX$platformWireKey", postedAtMs)
            .apply()
    }

    fun getVehiclePreset(context: Context): SimpleVehiclePreset =
        SimpleVehiclePreset.fromWireKey(
            prefs(context).getString(KEY_SIMPLE_VEHICLE_PRESET, SimpleVehiclePreset.GAS_CAR.wireKey),
        )

    @Synchronized
    fun setVehiclePreset(context: Context, preset: SimpleVehiclePreset): SimpleVehiclePreset {
        prefs(context).edit()
            .putString(KEY_SIMPLE_VEHICLE_PRESET, preset.wireKey)
            .apply()
        OfferGradingStore.onVehiclePickedOnPhone(context)
        return preset
    }

    fun getWearRatePerMileUsd(context: Context): Double {
        val raw = Double.fromBits(
            prefs(context).getLong(
                KEY_WEAR_RATE_PER_MILE_BITS,
                DEFAULT_WEAR_RATE_PER_MILE_USD.toRawBits(),
            ),
        )
        return if (raw.isFinite() && raw in 0.0..2.0) raw else DEFAULT_WEAR_RATE_PER_MILE_USD
    }

    @Synchronized
    fun setWearRatePerMileUsd(context: Context, rateUsd: Double): Double {
        val safe = if (rateUsd.isFinite()) rateUsd.coerceIn(0.0, 2.0) else DEFAULT_WEAR_RATE_PER_MILE_USD
        prefs(context).edit()
            .putLong(KEY_WEAR_RATE_PER_MILE_BITS, safe.toRawBits())
            .apply()
        return safe
    }

    fun isAutoCaptureDisclosureAccepted(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED, false)

    fun getAutoCaptureDisclosureAcceptedAtMs(context: Context): Long =
        prefs(context).getLong(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED_AT, 0L)

    @Synchronized
    fun recordAutoCaptureDisclosureAccepted(
        context: Context,
        acceptedAtMs: Long = System.currentTimeMillis(),
    ): Boolean {
        // The disclosure covers drop-off spots. A driver who turned them off keeps them off.
        if (dropOffSpotsChoice(context) == null) setDropOffSpotsChoice(context, true)
        prefs(context).edit()
            .putBoolean(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED, true)
            .putLong(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED_AT, acceptedAtMs)
            .apply()
        return true
    }

    @Synchronized
    fun clearAutoCaptureDisclosureAccepted(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED, false)
            .remove(KEY_AUTO_CAPTURE_DISCLOSURE_ACCEPTED_AT)
            .apply()
    }

    fun getDismissedPermissionIds(context: Context): Set<String> {
        val raw = prefs(context).getStringSet(KEY_DISMISSED_PERMISSION_IDS, emptySet())
        return raw?.toSet() ?: emptySet()
    }

    @Synchronized
    fun markPermissionDismissed(context: Context, permissionId: String): Set<String> {
        val next = getDismissedPermissionIds(context) + permissionId
        prefs(context).edit()
            .putStringSet(KEY_DISMISSED_PERMISSION_IDS, next)
            .apply()
        return next
    }

    @Synchronized
    fun clearDismissedPermissionIds(context: Context) {
        prefs(context).edit()
            .remove(KEY_DISMISSED_PERMISSION_IDS)
            .apply()
    }

    fun isWelcomeCompleted(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WELCOME_COMPLETED, false)

    @Synchronized
    fun setWelcomeCompleted(context: Context, completed: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_WELCOME_COMPLETED, completed)
            .apply()
        return completed
    }

    fun isAndroidOnboardingCompleted(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ANDROID_ONBOARDING_COMPLETED, false)

    @Synchronized
    fun setAndroidOnboardingCompleted(context: Context, completed: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_ANDROID_ONBOARDING_COMPLETED, completed)
            .apply()
        return completed
    }

    fun hasVisitedAccessibilityForUnlock(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HAS_VISITED_ACCESSIBILITY_FOR_UNLOCK, false)

    @Synchronized
    fun setHasVisitedAccessibilityForUnlock(context: Context, visited: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_HAS_VISITED_ACCESSIBILITY_FOR_UNLOCK, visited)
            .apply()
        return visited
    }

    fun getNavigationMode(context: Context): app.thegigcompanion.android.NavigationMode {
        val raw = prefs(context).getString(
            KEY_NAVIGATION_MODE,
            app.thegigcompanion.android.NavigationMode.PHONE_ONLY.wireValue,
        )
        return app.thegigcompanion.android.NavigationMode.fromWireValue(raw)
    }

    @Synchronized
    fun setNavigationMode(
        context: Context,
        mode: app.thegigcompanion.android.NavigationMode,
    ): app.thegigcompanion.android.NavigationMode {
        prefs(context).edit()
            .putString(KEY_NAVIGATION_MODE, mode.wireValue)
            .apply()
        return mode
    }

    fun isBubbleMapsToggleEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BUBBLE_MAPS_TOGGLE_ENABLED, false)

    @Synchronized
    fun setBubbleMapsToggleEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_BUBBLE_MAPS_TOGGLE_ENABLED, enabled)
            .apply()
        return enabled
    }

    fun getLocalDisplayName(context: Context): String? {
        val raw = prefs(context).getString(KEY_LOCAL_DISPLAY_NAME, null)
        return app.thegigcompanion.android.WelcomeLaunchRouter.sanitizeLocalDisplayName(raw)
    }

    @Synchronized
    fun setLocalDisplayName(context: Context, name: String?): String? {
        val cleaned = app.thegigcompanion.android.WelcomeLaunchRouter.sanitizeLocalDisplayName(name)
        val editor = prefs(context).edit()
        if (cleaned == null) {
            editor.remove(KEY_LOCAL_DISPLAY_NAME)
        } else {
            editor.putString(KEY_LOCAL_DISPLAY_NAME, cleaned)
        }
        editor.apply()
        return cleaned
    }

    fun isTtsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TTS_ENABLED, true)

    @Synchronized
    fun setTtsEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_TTS_ENABLED, enabled)
            .apply()
        return enabled
    }

    @Synchronized
    fun toggleTtsEnabled(context: Context): Boolean {
        val next = !isTtsEnabled(context)
        return setTtsEnabled(context, next)
    }

    /** Lets screen recorders capture offer speech. Off by default: navigation audio suits driving best. */
    fun isRecordableOfferTtsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_RECORDABLE_OFFER_TTS, false)

    fun setRecordableOfferTtsEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_RECORDABLE_OFFER_TTS, enabled).apply()

    fun isOfferTtsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OFFER_TTS_ENABLED, DEFAULT_OFFER_TTS_ENABLED)

    @Synchronized
    fun setOfferTtsEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_OFFER_TTS_ENABLED, enabled)
            .apply()
        return enabled
    }

    fun isMapsCardEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_MAPS_CARD_ENABLED, true)

    fun setMapsCardEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_MAPS_CARD_ENABLED, enabled).apply()

    fun isStackPilotEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_STACK_PILOT_ENABLED, true)

    fun setStackPilotEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_STACK_PILOT_ENABLED, enabled).apply()

    /** Off means this phone neither sends store waits nor gets other drivers' waits. */
    fun isStoreWaitSharingEnabled(context: Context): Boolean =
        DriverSharing.isOn && prefs(context).getBoolean(KEY_STORE_WAIT_SHARING, true)

    /** Whether drop-off spots go to our database. Null until the driver has agreed or declined. */
    fun dropOffSpotsChoice(context: Context): Boolean? =
        prefs(context).run { if (contains(KEY_DROP_OFF_SPOTS)) getBoolean(KEY_DROP_OFF_SPOTS, false) else null }

    fun setDropOffSpotsChoice(context: Context, on: Boolean) =
        prefs(context).edit().putBoolean(KEY_DROP_OFF_SPOTS, on).apply()

    /** Off means this phone neither shares delivery notes nor gets other drivers' notes. */
    fun isNoteSharingEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_NOTE_SHARING, true)

    fun setNoteSharingEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_NOTE_SHARING, enabled).apply()

    /** Turning it off also forgets the random id, so later waits cannot be tied to earlier ones. */
    fun setStoreWaitSharingEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean(KEY_STORE_WAIT_SHARING, enabled)
            .apply { if (!enabled) remove(KEY_STORE_WAIT_CONTRIBUTOR) }
            .apply()

    /** Random, and never sent with an account. It only stops one driver from counting as several. */
    @Synchronized
    fun storeWaitContributorId(context: Context): String =
        prefs(context).getString(KEY_STORE_WAIT_CONTRIBUTOR, null) ?: SharedStoreWaits.randomId().also {
            prefs(context).edit().putString(KEY_STORE_WAIT_CONTRIBUTOR, it).apply()
        }

    fun isMapsCardExpanded(context: Context): Boolean = prefs(context).getBoolean(KEY_MAPS_CARD_EXPANDED, false)

    fun setMapsCardExpanded(context: Context, expanded: Boolean) =
        prefs(context).edit().putBoolean(KEY_MAPS_CARD_EXPANDED, expanded).apply()

    /** Where the driver dragged the card, or null for the default spot. */
    fun getMapsCardBottomPx(context: Context): Int? =
        prefs(context).getInt(KEY_MAPS_CARD_BOTTOM_PX, -1).takeIf { it >= 0 }

    fun setMapsCardBottomPx(context: Context, bottomPx: Int) =
        prefs(context).edit().putInt(KEY_MAPS_CARD_BOTTOM_PX, bottomPx).apply()

    fun isCarCustomerDetailsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CAR_CUSTOMER_DETAILS_ENABLED, DEFAULT_CAR_CUSTOMER_DETAILS_ENABLED)

    @Synchronized
    fun setCarCustomerDetailsEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_CAR_CUSTOMER_DETAILS_ENABLED, enabled)
            .apply()
        // Forget anything already read; the next gig app screen fills it in again.
        ActiveTripStore.clear()
        return enabled
    }

    fun isPinApproachTtsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PIN_APPROACH_TTS_ENABLED, DEFAULT_PIN_APPROACH_TTS_ENABLED)

    @Synchronized
    fun setPinApproachTtsEnabled(context: Context, enabled: Boolean): Boolean {
        prefs(context).edit()
            .putBoolean(KEY_PIN_APPROACH_TTS_ENABLED, enabled)
            .apply()
        return enabled
    }

    fun getOfferOverlayYOffsetPx(context: Context): Int? {
        val p = prefs(context)
        if (!p.contains(KEY_OFFER_OVERLAY_Y_PX)) return null
        return p.getInt(KEY_OFFER_OVERLAY_Y_PX, -1).takeIf { it >= 0 }
    }

    @Synchronized
    fun setOfferOverlayYOffsetPx(context: Context, yPx: Int): Int {
        val safe = yPx.coerceAtLeast(0)
        prefs(context).edit()
            .putInt(KEY_OFFER_OVERLAY_Y_PX, safe)
            .apply()
        return safe
    }

    /**
     * Pure SharedPreferences key builder for per-app floating shortcut bubble Y-offsets.
     */
    fun floatingBubbleYPrefKey(packageName: String?): String {
        val normalized = app.thegigcompanion.capture.overlay.FloatingBubblePositionPolicy
            .normalizePositionPackageKey(packageName)
        return "$KEY_FLOATING_BUBBLE_Y_PREFIX$normalized"
    }

    fun getFloatingBubbleYOffsetPx(context: Context, packageName: String?): Int? {
        val key = floatingBubbleYPrefKey(packageName)
        val p = prefs(context)
        if (!p.contains(key)) return null
        return p.getInt(key, -1).takeIf { it >= 0 }
    }

    @Synchronized
    fun setFloatingBubbleYOffsetPx(context: Context, packageName: String?, yPx: Int): Int {
        val safe = yPx.coerceAtLeast(0)
        prefs(context).edit()
            .putInt(floatingBubbleYPrefKey(packageName), safe)
            .apply()
        return safe
    }

    fun getRecentGigAppPackages(context: Context): List<String> {
        val raw = prefs(context).getString(KEY_RECENT_GIG_APPS_CSV, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    @Synchronized
    fun recordRecentGigAppPackage(context: Context, packageName: String?): List<String> {
        val normalized = packageName?.trim()?.ifEmpty { null } ?: return getRecentGigAppPackages(context)
        val updated = buildList {
            add(normalized)
            for (existing in getRecentGigAppPackages(context)) {
                if (existing != normalized && size < 8) {
                    add(existing)
                }
            }
        }
        prefs(context).edit()
            .putString(KEY_RECENT_GIG_APPS_CSV, updated.joinToString(","))
            .apply()
        return updated
    }

    /**
     * Pure single-active-shift reconciler: given a list of persisted shift snapshots (e.g., if
     * a race ever left 2 active rows in storage), collapses them so strictly AT MOST ONE shift
     * remains active, preserving the canonical active shift ID and highest miles/earnings/orders.
     */
    fun enforceSingleActiveShift(shifts: List<ShiftSnapshot>): List<ShiftSnapshot> {
        val activeIndices = shifts.indices.filter { shifts[it].isActive }
        if (activeIndices.size <= 1) return shifts

        // Keep the earliest active shift with a non-blank shiftId (or first active row) as canonical
        val primaryIdx = activeIndices.firstOrNull { !shifts[it].shiftId.isNullOrBlank() } ?: activeIndices.first()
        var merged = shifts[primaryIdx]
        for (idx in activeIndices) {
            if (idx == primaryIdx) continue
            val dup = shifts[idx]
            merged = merged.copy(
                shiftId = merged.shiftId?.ifBlank { null } ?: dup.shiftId,
                startedAtMs = when {
                    merged.startedAtMs > 0L && dup.startedAtMs > 0L -> minOf(merged.startedAtMs, dup.startedAtMs)
                    merged.startedAtMs > 0L -> merged.startedAtMs
                    else -> dup.startedAtMs
                },
                totalMiles = maxOf(merged.totalMiles, dup.totalMiles),
                earningsUsd = maxOf(merged.earningsUsd, dup.earningsUsd),
                netPerHourUsd = maxOf(merged.netPerHourUsd, dup.netPerHourUsd),
                acceptedOrders = maxOf(merged.acceptedOrders, dup.acceptedOrders),
                declinedOrders = maxOf(merged.declinedOrders, dup.declinedOrders),
                cashTipsUsd = maxOf(merged.cashTipsUsd, dup.cashTipsUsd),
            )
        }

        return shifts.mapIndexedNotNull { idx, item ->
            when {
                idx == primaryIdx -> merged
                item.isActive -> null // Remove duplicate active shift row
                else -> item
            }
        }
    }

    /**
     * Pure start-shift guard: if a shift is already active, reuses it (never creating a second
     * active shift or wiping its totals); otherwise starts a clean single active shift.
     */
    fun startOrReuseActiveShift(
        current: ShiftSnapshot,
        platform: String = "Multi-App",
        nowMs: Long = System.currentTimeMillis(),
        newShiftIdProvider: () -> String = { "shift_${UUID.randomUUID().toString().replace("-", "").take(12)}" },
    ): ShiftSnapshot {
        if (current.isActive) {
            val repairedId = current.shiftId?.trim()?.ifBlank { null } ?: newShiftIdProvider()
            return if (repairedId != current.shiftId) current.copy(shiftId = repairedId) else current
        }
        return current.copy(
            isActive = true,
            shiftId = newShiftIdProvider(),
            platform = platform.ifBlank { "Multi-App" }.take(64),
            startedAtMs = nowMs,
            totalMiles = 0.0,
            earningsUsd = 0.0,
            netPerHourUsd = 0.0,
            cashTipsUsd = 0.0,
            acceptedOrders = 0,
            declinedOrders = 0,
            quickNotesCount = 0,
            fixCount = 0,
            lastLat = null,
            lastLng = null,
            lastGeohash = null,
            lastFixAtMs = 0L,
            idleAnchorLat = null,
            idleAnchorLng = null,
            idleAnchorAtMs = nowMs,
            idleReminderSent = false,
            checkin8hSent = false,
            checkin12hSent = false,
        )
    }

    /**
     * Builds a stable completion fingerprint combining `(platform, payout, window)` (and for
     * DoorDash, `(dashTotal, offersAccepted, offerPayout)` excluding ticking `onlineTimeMinutes`)
     * so repeated Accessibility captures of the same screen never double-count pay or orders.
     */
    fun buildCompletionFingerprint(
        platform: String,
        payoutUsd: Double?,
        capturedAtMs: Long,
        dashTotalUsd: Double? = null,
        offersAccepted: Int? = null,
        windowMs: Long = COMPLETION_DEDUPE_WINDOW_MS,
    ): String {
        val normPlatform = platform.trim().lowercase(java.util.Locale.US).ifEmpty { "unknown" }
        val payCents = payoutUsd?.takeIf { it.isFinite() && it >= 0.0 }?.let { kotlin.math.round(it * 100.0).toLong() } ?: -1L
        if (normPlatform == "doordash" && dashTotalUsd != null && offersAccepted != null) {
            val dashCents = kotlin.math.round(dashTotalUsd.coerceAtLeast(0.0) * 100.0).toLong()
            return "fp|doordash|dash=$dashCents|acc=$offersAccepted|pay=$payCents"
        }
        val bucket = if (windowMs > 0L) capturedAtMs / windowMs else 0L
        return "fp|$normPlatform|pay=$payCents|win=$bucket"
    }

    /**
     * Pure deduplicated completion check against a set of previously recorded fingerprints/keys.
     * Also checks the adjacent previous time bucket to protect against window-boundary splits.
     */
    fun isDuplicateCompletionFingerprint(
        seenFingerprints: Set<String>,
        dedupeKey: String,
        platform: String,
        payoutUsd: Double?,
        capturedAtMs: Long,
        dashTotalUsd: Double? = null,
        offersAccepted: Int? = null,
        windowMs: Long = COMPLETION_DEDUPE_WINDOW_MS,
    ): Boolean {
        if (dedupeKey.isNotBlank() && seenFingerprints.contains(dedupeKey)) return true
        val primaryFp = buildCompletionFingerprint(
            platform = platform,
            payoutUsd = payoutUsd,
            capturedAtMs = capturedAtMs,
            dashTotalUsd = dashTotalUsd,
            offersAccepted = offersAccepted,
            windowMs = windowMs,
        )
        if (seenFingerprints.contains(primaryFp)) return true
        // Also check previous bucket if timestamp is near the start of a bucket
        if (windowMs > 0L && capturedAtMs >= windowMs) {
            val prevBucketFp = buildCompletionFingerprint(
                platform = platform,
                payoutUsd = payoutUsd,
                capturedAtMs = capturedAtMs - windowMs,
                dashTotalUsd = dashTotalUsd,
                offersAccepted = offersAccepted,
                windowMs = windowMs,
            )
            if (seenFingerprints.contains(prevBucketFp)) return true
        }
        return false
    }

    @Synchronized
    fun startShift(
        context: Context,
        platform: String = "Multi-App",
        nowMs: Long = System.currentTimeMillis(),
    ): ShiftSnapshot {
        val current = read(context)
        if (current.isActive) {
            val repairedId = current.shiftId?.trim()?.ifBlank { null }
                ?: "shift_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            if (repairedId != current.shiftId) {
                prefs(context).edit().putString(KEY_SHIFT_ID, repairedId).apply()
            }
            ShiftPendingActionsStore.pruneStaleShiftItems(context, repairedId)
            return read(context)
        }

        val newShiftId = "shift_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        ShiftPendingActionsStore.clearShiftOffers(context)
        ShiftPendingActionsStore.clearCompletedOrders(context)
        prefs(context).edit()
            .putBoolean(KEY_ACTIVE, true)
            .putBoolean(KEY_WELCOME_COMPLETED, true)
            .putString(KEY_SHIFT_ID, newShiftId)
            .putString(KEY_PLATFORM, platform.ifBlank { "Multi-App" }.take(64))
            .putLong(KEY_STARTED_AT, nowMs)
            .putLong(KEY_TOTAL_MILES_BITS, 0.0.toRawBits())
            .putLong(KEY_EARNINGS_BITS, 0.0.toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, 0.0.toRawBits())
            .putLong(KEY_CASH_TIPS_BITS, 0.0.toRawBits())
            .putInt(KEY_ACCEPTED_ORDERS, 0)
            .putInt(KEY_DECLINED_ORDERS, 0)
            .putInt(KEY_QUICK_NOTES_COUNT, 0)
            .putBoolean(KEY_HAS_LAST_FIX, false)
            .remove(KEY_LAST_GEOHASH)
            .remove(KEY_LAST_FIX_ACCURACY)
            .putLong(KEY_LAST_FIX_AT, 0L)
            .putInt(KEY_FIX_COUNT, 0)
            .putBoolean(KEY_HAS_IDLE_ANCHOR, false)
            .putLong(KEY_IDLE_ANCHOR_AT, nowMs)
            .putBoolean(KEY_IDLE_REMINDER_SENT, false)
            .putBoolean(KEY_CHECKIN_8H_SENT, false)
            .putBoolean(KEY_CHECKIN_12H_SENT, false)
            .remove(KEY_LAST_ACCEPTED_OFFER_DEDUPE)
            .remove(KEY_LAST_DECLINED_OFFER_DEDUPE)
            .remove(KEY_SEEN_COMPLETION_KEYS)
            .apply()
        return read(context)
    }

    @Synchronized
    fun updateActiveShiftStartTime(context: Context, startedAtMs: Long): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive || startedAtMs <= 0L) return current
        prefs(context).edit()
            .putLong(KEY_STARTED_AT, startedAtMs)
            .apply()
        return read(context)
    }

    /**
     * Pure shift-snapshot update when committing an accepted offer (used by both live
     * [recordAcceptedOffer] and JVM unit tests).
     */
    fun applyAcceptedOfferToSnapshot(
        current: ShiftSnapshot,
        offer: OfferSnapshot,
        acceptedAtMs: Long,
    ): ShiftSnapshot {
        if (!current.isActive) return current
        val payout = offer.payoutUsd?.takeIf { it.isFinite() && it > 0.0 } ?: return current
        val nextEarnings = current.earningsUsd + payout
        val nextAcceptedOrders = current.acceptedOrders + 1
        val elapsedHours = if (current.startedAtMs > 0L) {
            ((acceptedAtMs - current.startedAtMs).coerceAtLeast(300_000L)).toDouble() / 3_600_000.0
        } else {
            1.0
        }
        return current.copy(
            earningsUsd = nextEarnings,
            netPerHourUsd = nextEarnings / elapsedHours,
            acceptedOrders = nextAcceptedOrders,
            idleAnchorAtMs = acceptedAtMs,
            idleReminderSent = false,
        )
    }

    /**
     * Pure shift-snapshot update when logging a declined / timed-out offer:
     * tracks `declinedOrders` strictly WITHOUT inflating `earningsUsd` or `acceptedOrders`.
     */
    fun applyDeclinedOfferToSnapshot(
        current: ShiftSnapshot,
        offer: OfferSnapshot,
        declinedAtMs: Long,
    ): ShiftSnapshot {
        if (!current.isActive) return current
        if (offer.payoutUsd == null || !offer.payoutUsd.isFinite() || offer.payoutUsd <= 0.0) {
            return current
        }
        return current.copy(
            declinedOrders = current.declinedOrders + 1,
            idleAnchorAtMs = declinedAtMs,
            idleReminderSent = false,
        )
    }

    /**
     * Immediately persists an accepted offer under the active shift record (`activeShiftId`),
     * updates live Shift Earnings / accepted order count, and records it in the active shift's
     * offer ledger so it appears immediately on TWA resume without double-logging duplicate redraws.
     */
    @Synchronized
    fun recordAcceptedOffer(
        context: Context,
        offer: OfferSnapshot,
        acceptedAtMs: Long = System.currentTimeMillis(),
    ): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current
        val payout = offer.payoutUsd?.takeIf { it.isFinite() && it > 0.0 } ?: return current

        val stableKey = OfferOverlayMapper.buildStableOfferKey(offer)
        val dedupeToken = "${current.shiftId.orEmpty()}|$stableKey"
        val lastToken = prefs(context).getString(KEY_LAST_ACCEPTED_OFFER_DEDUPE, null)
        if (lastToken == dedupeToken) {
            return current
        }

        val updated = applyAcceptedOfferToSnapshot(current, offer, acceptedAtMs)
        prefs(context).edit()
            .putLong(KEY_EARNINGS_BITS, updated.earningsUsd.toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, updated.netPerHourUsd.toRawBits())
            .putInt(KEY_ACCEPTED_ORDERS, updated.acceptedOrders)
            .putLong(KEY_IDLE_ANCHOR_AT, acceptedAtMs)
            .putBoolean(KEY_IDLE_REMINDER_SENT, false)
            .putString(KEY_LAST_ACCEPTED_OFFER_DEDUPE, dedupeToken)
            .apply()

        val offerId = "ord_nat_${(current.shiftId ?: "s").takeLast(6)}_${stableKey.hashCode().toUInt().toString(36)}"
        ShiftPendingActionsStore.upsertShiftOffer(
            context = context,
            item = PendingAcceptedOfferAction(
                id = offerId,
                shiftId = current.shiftId,
                platform = offer.platform.displayName,
                payoutUsd = payout,
                miles = offer.miles?.takeIf { it.isFinite() && it >= 0.0 },
                estimatedMinutes = offer.estimatedMinutes?.takeIf { it > 0 },
                merchantName = ParserUtils.sanitizeMerchantName(offer.merchantName)?.take(64),
                acceptedAtMs = acceptedAtMs,
                status = "accepted",
                stableKey = stableKey,
            ),
        )
        return read(context)
    }

    /**
     * Logs a declined or timed-out offer in the active shift's offer history/analytics strictly
     * WITHOUT adding it to Shift Earnings or accepted order count.
     */
    @Synchronized
    fun recordDeclinedOffer(
        context: Context,
        offer: OfferSnapshot,
        declinedAtMs: Long = System.currentTimeMillis(),
    ): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current
        val payout = offer.payoutUsd?.takeIf { it.isFinite() && it > 0.0 } ?: return current

        val stableKey = OfferOverlayMapper.buildStableOfferKey(offer)
        val dedupeToken = "${current.shiftId.orEmpty()}|$stableKey"
        val lastDeclined = prefs(context).getString(KEY_LAST_DECLINED_OFFER_DEDUPE, null)
        val lastAccepted = prefs(context).getString(KEY_LAST_ACCEPTED_OFFER_DEDUPE, null)
        if (lastDeclined == dedupeToken || lastAccepted == dedupeToken) {
            return current
        }

        val updated = applyDeclinedOfferToSnapshot(current, offer, declinedAtMs)
        prefs(context).edit()
            .putInt(KEY_DECLINED_ORDERS, updated.declinedOrders)
            .putLong(KEY_IDLE_ANCHOR_AT, declinedAtMs)
            .putBoolean(KEY_IDLE_REMINDER_SENT, false)
            .putString(KEY_LAST_DECLINED_OFFER_DEDUPE, dedupeToken)
            .apply()

        val offerId = "ord_nat_${(current.shiftId ?: "s").takeLast(6)}_${stableKey.hashCode().toUInt().toString(36)}"
        ShiftPendingActionsStore.upsertShiftOffer(
            context = context,
            item = PendingAcceptedOfferAction(
                id = offerId,
                shiftId = current.shiftId,
                platform = offer.platform.displayName,
                payoutUsd = payout,
                miles = offer.miles?.takeIf { it.isFinite() && it >= 0.0 },
                estimatedMinutes = offer.estimatedMinutes?.takeIf { it > 0 },
                merchantName = ParserUtils.sanitizeMerchantName(offer.merchantName)?.take(64),
                acceptedAtMs = declinedAtMs,
                status = "declined",
                stableKey = stableKey,
            ),
        )
        return read(context)
    }

    /**
     * Logs an unassigned accepted order in the active shift's offer ledger with optional
     * [storeDwellSec] (time spent waiting at the store before unassigning) and reverses
     * any tentative accepted-offer earnings/count increment for that order.
     */
    @Synchronized
    fun recordUnassignedOffer(
        context: Context,
        offer: OfferSnapshot,
        unassignedAtMs: Long = System.currentTimeMillis(),
        penalized: Boolean = true,
        storeDwellSec: Int? = null,
        cancelPay: CancelPay? = null,
    ): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current

        val payout = offer.payoutUsd?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val consumedAccepted = ShiftPendingActionsStore.consumeMatchingAcceptedOffer(
            context = context,
            shiftId = current.shiftId,
            platform = offer.platform.displayName,
            payoutUsd = payout.takeIf { it > 0.0 },
        )
        if (consumedAccepted != null || cancelPay != null) {
            val adjustedEarnings =
                (current.earningsUsd - (consumedAccepted?.payoutUsd ?: 0.0)).coerceAtLeast(0.0) +
                    (cancelPay?.amountUsd ?: 0.0)
            val adjustedAccepted = (current.acceptedOrders - (if (consumedAccepted != null) 1 else 0)).coerceAtLeast(0)
            val elapsedHours = ((unassignedAtMs - current.startedAtMs).coerceAtLeast(60_000L)) / 3_600_000.0
            val adjustedNetHr = if (elapsedHours > 0.0 && adjustedEarnings > 0.0) {
                adjustedEarnings / elapsedHours
            } else {
                0.0
            }
            prefs(context).edit()
                .putLong(KEY_EARNINGS_BITS, adjustedEarnings.toRawBits())
                .putLong(KEY_NET_PER_HR_BITS, adjustedNetHr.toRawBits())
                .putInt(KEY_ACCEPTED_ORDERS, adjustedAccepted)
                .putLong(KEY_IDLE_ANCHOR_AT, unassignedAtMs)
                .putBoolean(KEY_IDLE_REMINDER_SENT, false)
                .apply()
        }

        ShiftPendingActionsStore.upsertShiftOffer(
            context = context,
            item = buildUnassignedOfferAction(
                offer = offer,
                shiftId = current.shiftId,
                unassignedAtMs = unassignedAtMs,
                penalized = penalized,
                storeDwellSec = storeDwellSec,
                consumedAccepted = consumedAccepted,
                cancelPay = cancelPay,
            ),
        )
        return read(context)
    }

    /** Adds half pay that DoorDash showed after the canceled order was already logged. */
    @Synchronized
    fun recordLateCancelPay(context: Context, offer: OfferSnapshot, cancelPay: CancelPay): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current
        val stableKey = OfferOverlayMapper.buildStableOfferKey(offer)
        val logged = ShiftPendingActionsStore.readShiftOffersForShift(context, current.shiftId)
            .lastOrNull { it.stableKey == stableKey && it.status.startsWith("unassigned") }
            ?: return current
        val change = cancelPay.amountUsd - (logged.cancelPayUsd ?: 0.0)
        val earnings = (current.earningsUsd + change).coerceAtLeast(0.0)
        val hours = (System.currentTimeMillis() - current.startedAtMs).coerceAtLeast(60_000L) / 3_600_000.0
        prefs(context).edit()
            .putLong(KEY_EARNINGS_BITS, earnings.toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, (earnings / hours).toRawBits())
            .apply()
        ShiftPendingActionsStore.upsertShiftOffer(
            context,
            logged.copy(cancelPayUsd = cancelPay.amountUsd, cancelPayEstimated = cancelPay.estimated),
        )
        return read(context)
    }

    /**
     * Ledger entry the web cockpit uses to update Completion Rate: `unassigned` lowers it,
     * `unassigned_worry_free` never does.
     */
    internal fun buildUnassignedOfferAction(
        offer: OfferSnapshot,
        shiftId: String?,
        unassignedAtMs: Long,
        penalized: Boolean,
        storeDwellSec: Int?,
        consumedAccepted: PendingAcceptedOfferAction? = null,
        cancelPay: CancelPay? = null,
    ): PendingAcceptedOfferAction {
        val stableKey = OfferOverlayMapper.buildStableOfferKey(offer)
        return PendingAcceptedOfferAction(
            id = consumedAccepted?.id
                ?: "ord_nat_${(shiftId ?: "s").takeLast(6)}_${stableKey.hashCode().toUInt().toString(36)}",
            shiftId = shiftId,
            platform = offer.platform.displayName,
            payoutUsd = offer.payoutUsd?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            miles = offer.miles?.takeIf { it.isFinite() && it >= 0.0 } ?: consumedAccepted?.miles,
            estimatedMinutes = offer.estimatedMinutes?.takeIf { it > 0 } ?: consumedAccepted?.estimatedMinutes,
            merchantName = ParserUtils.sanitizeMerchantName(
                offer.merchantName ?: consumedAccepted?.merchantName,
            )?.take(64),
            acceptedAtMs = unassignedAtMs,
            status = if (penalized) "unassigned" else "unassigned_worry_free",
            stableKey = stableKey,
            storeDwellSec = storeDwellSec?.coerceIn(0, 7_200),
            cancelPayUsd = cancelPay?.amountUsd,
            cancelPayEstimated = cancelPay?.estimated == true,
        )
    }

    fun computeLiveHourlyRate(snapshot: ShiftSnapshot, nowMs: Long = System.currentTimeMillis()): Double {
        if (snapshot.netPerHourUsd.isFinite() && snapshot.netPerHourUsd > 0.0) {
            return snapshot.netPerHourUsd
        }
        if (!snapshot.isActive || snapshot.startedAtMs <= 0L || snapshot.earningsUsd <= 0.0) {
            return 0.0
        }
        val elapsedHours = ((nowMs - snapshot.startedAtMs).coerceAtLeast(300_000L)).toDouble() / 3_600_000.0
        return snapshot.earningsUsd / elapsedHours
    }

    @Synchronized
    fun recordCashTip(
        context: Context,
        amountUsd: Double,
        platform: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ShiftSnapshot {
        val safeAmount = if (amountUsd.isFinite()) amountUsd.coerceAtLeast(0.0) else 0.0
        if (safeAmount <= 0.0) return read(context)

        val current = read(context)
        val resolvedPlatform = platform?.trim()?.ifBlank { null } ?: current.platform
        val nextEarnings = current.earningsUsd + safeAmount
        val nextCashTips = current.cashTipsUsd + safeAmount
        val elapsedHours = if (current.startedAtMs > 0L) {
            ((nowMs - current.startedAtMs).coerceAtLeast(300_000L)).toDouble() / 3_600_000.0
        } else {
            1.0
        }
        val nextHourly = nextEarnings / elapsedHours

        prefs(context).edit()
            .putLong(KEY_EARNINGS_BITS, nextEarnings.toRawBits())
            .putLong(KEY_CASH_TIPS_BITS, nextCashTips.toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, nextHourly.toRawBits())
            .putLong(KEY_IDLE_ANCHOR_AT, nowMs)
            .putBoolean(KEY_IDLE_REMINDER_SENT, false)
            .apply()

        ShiftPendingActionsStore.enqueueCashTip(
            context = context,
            item = PendingCashTipAction(
                id = "cash_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                shiftId = current.shiftId,
                amountUsd = safeAmount,
                platform = resolvedPlatform,
                recordedAtMs = nowMs,
            ),
        )
        return read(context)
    }

    @Synchronized
    fun recordQuickNote(
        context: Context,
        noteText: String,
        addressOrDrop: String? = null,
        platform: String? = null,
        lat: Double? = null,
        lng: Double? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ShiftSnapshot {
        val cleanText = noteText.trim().take(240)
        if (cleanText.isEmpty()) return read(context)
        val current = read(context)
        val resolvedPlatform = platform?.trim()?.ifBlank { null } ?: current.platform
        val resolvedLat = lat ?: current.lastLat
        val resolvedLng = lng ?: current.lastLng

        prefs(context).edit()
            .putInt(KEY_QUICK_NOTES_COUNT, current.quickNotesCount + 1)
            .putLong(KEY_IDLE_ANCHOR_AT, nowMs)
            .putBoolean(KEY_IDLE_REMINDER_SENT, false)
            .apply()

        ShiftPendingActionsStore.enqueueQuickNote(
            context = context,
            item = PendingQuickNoteAction(
                id = "note_${UUID.randomUUID().toString().replace("-", "").take(10)}",
                shiftId = current.shiftId,
                text = cleanText,
                addressOrDrop = addressOrDrop?.trim()?.ifBlank { null } ?: current.activeOffer?.title,
                platform = resolvedPlatform,
                lat = resolvedLat,
                lng = resolvedLng,
                recordedAtMs = nowMs,
            ),
        )
        return read(context)
    }

    @Synchronized
    fun markReminderSent(context: Context, kind: ShiftReminderKind) {
        val editor = prefs(context).edit()
        when (kind) {
            ShiftReminderKind.IDLE_STATIONARY -> editor.putBoolean(KEY_IDLE_REMINDER_SENT, true)
            ShiftReminderKind.DURATION_8H -> editor.putBoolean(KEY_CHECKIN_8H_SENT, true)
            ShiftReminderKind.DURATION_12H -> editor.putBoolean(KEY_CHECKIN_12H_SENT, true)
        }
        editor.apply()
    }

    @Synchronized
    fun resetIdleTimer(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val current = read(context)
        val editor = prefs(context).edit()
            .putLong(KEY_IDLE_ANCHOR_AT, nowMs)
            .putBoolean(KEY_IDLE_REMINDER_SENT, false)
        if (current.lastLat != null && current.lastLng != null) {
            editor
                .putBoolean(KEY_HAS_IDLE_ANCHOR, true)
                .putLong(KEY_IDLE_ANCHOR_LAT_BITS, current.lastLat.toRawBits())
                .putLong(KEY_IDLE_ANCHOR_LNG_BITS, current.lastLng.toRawBits())
        }
        editor.apply()
    }

    @Synchronized
    fun updateCockpitMetrics(
        context: Context,
        earningsUsd: Double,
        netPerHourUsd: Double,
        acceptedOrders: Int = 0,
    ): ShiftSnapshot {
        prefs(context).edit()
            .putLong(KEY_EARNINGS_BITS, earningsUsd.coerceAtLeast(0.0).toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, netPerHourUsd.toRawBits())
            .putInt(KEY_ACCEPTED_ORDERS, acceptedOrders.coerceAtLeast(0))
            .apply()
        return read(context)
    }

    /**
     * Pure shift-total reconciliation for a read-only [DoorDashCompletionSummary].
     * Strictly gated behind `current.isActive == true` and never overwrites pre-order
     * offer miles or delivery/gate-code notes with nulls.
     */
    fun applyDoorDashCompletionSummary(
        current: ShiftSnapshot,
        summary: DoorDashCompletionSummary,
        orderCount: Int = 1,
    ): ShiftSnapshot {
        if (!current.isActive) return current

        // Other apps count too, so the dash total is only a minimum.
        val updatedEarnings = maxOf(
            current.earningsUsd + (summary.offerPayout ?: 0.0).coerceAtLeast(0.0),
            summary.dashTotal ?: 0.0,
        )
        val updatedAcceptedOrders = summary.offersAccepted
            ?.let { maxOf(current.acceptedOrders + orderCount, it) }
            ?: (current.acceptedOrders + orderCount)
        val updatedNetPerHour = if (
            summary.onlineTimeMinutes != null &&
            summary.onlineTimeMinutes > 0 &&
            updatedEarnings > 0.0
        ) {
            updatedEarnings / (summary.onlineTimeMinutes.toDouble() / 60.0)
        } else {
            current.netPerHourUsd
        }
        val updatedActiveOffer = current.activeOffer?.let { active ->
            if (active.platform.equals("DoorDash", ignoreCase = true) && summary.offerPayout != null) {
                active.copy(payoutUsd = summary.offerPayout.coerceAtLeast(0.0))
            } else {
                active
            }
        }

        return current.copy(
            earningsUsd = updatedEarnings,
            netPerHourUsd = updatedNetPerHour,
            acceptedOrders = updatedAcceptedOrders,
            activeOffer = updatedActiveOffer,
        )
    }

    @Synchronized
    fun recordDoorDashCompletion(
        context: Context,
        summary: DoorDashCompletionSummary,
        actualMinutes: Int? = null,
        estimatedMinutes: Int? = null,
        merchantName: String? = null,
        storeDwellSec: Int? = null,
        reconciledMiles: Double? = null,
        closedOffers: List<OfferSnapshot>? = null,
        shopItems: Int? = null,
    ): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current

        val p = prefs(context)
        val seenKeys = (p.getStringSet(KEY_SEEN_COMPLETION_KEYS, emptySet()) ?: emptySet()).toMutableSet()
        val normalized = summary.toOrderCompletionSummary()
        val bridgedTotal = normalized.payoutUsd
        val isDuplicate = isDuplicateCompletionFingerprint(
            seenFingerprints = seenKeys,
            dedupeKey = summary.dedupeKey,
            platform = normalized.platform,
            payoutUsd = bridgedTotal,
            capturedAtMs = summary.capturedAtMs,
            dashTotalUsd = summary.dashTotal,
            offersAccepted = summary.offersAccepted,
        )
        if (isDuplicate) {
            // Repeated capture on the same DoorDash completion screen: enrich nullable breakdown
            // in-place without double-counting earnings or order count.
            upsertCompletedOrderBreakdown(context, summary.dedupeKey, normalized, summary.capturedAtMs)
            return current
        }

        // Consume any previously logged pending accepted offer for this DoorDash delivery so
        // the same order is never counted twice on Android or bridged twice to the TWA cockpit.
        val consumedOffers = ShiftPendingActionsStore.consumeFinishedOffers(
            context = context,
            shiftId = current.shiftId,
            platform = normalized.platform,
            payoutUsd = bridgedTotal,
            closedPayouts = closedOffers?.mapNotNull { it.payoutUsd },
        )
        val consumedAccepted = consumedOffers.lastOrNull()
        val adjustedCurrent = current.copy(
            earningsUsd = (current.earningsUsd - consumedOffers.sumOf { it.payoutUsd }).coerceAtLeast(0.0),
            acceptedOrders = (current.acceptedOrders - consumedOffers.size).coerceAtLeast(0),
        )

        val updated = applyDoorDashCompletionSummary(adjustedCurrent, summary, consumedOffers.size.coerceAtLeast(1))
        val fp = buildCompletionFingerprint(
            platform = normalized.platform,
            payoutUsd = bridgedTotal,
            capturedAtMs = summary.capturedAtMs,
            dashTotalUsd = summary.dashTotal,
            offersAccepted = summary.offersAccepted,
        )
        seenKeys.add(summary.dedupeKey)
        seenKeys.add(fp)

        val editor = p.edit()
            .putLong(KEY_EARNINGS_BITS, updated.earningsUsd.coerceAtLeast(0.0).toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, updated.netPerHourUsd.toRawBits())
            .putInt(KEY_ACCEPTED_ORDERS, updated.acceptedOrders.coerceAtLeast(0))
            .putStringSet(KEY_SEEN_COMPLETION_KEYS, seenKeys)
        if (updated.activeOffer != null && updated.activeOffer.payoutUsd != current.activeOffer?.payoutUsd) {
            editor.putLong(KEY_OFFER_PAYOUT_BITS, updated.activeOffer.payoutUsd.toRawBits())
        }
        editor.apply()
        if (bridgedTotal != null && bridgedTotal > 0.0) {
            val resolvedActualMinutes = actualMinutes?.takeIf { it > 0 }
                ?: ParserUtils.computeActualMinutes(consumedAccepted?.acceptedAtMs, summary.capturedAtMs)
            val resolvedEstimatedMinutes = estimatedMinutes?.takeIf { it > 0 }
                ?: consumedAccepted?.estimatedMinutes
            val resolvedMerchant = ParserUtils.sanitizeMerchantName(
                merchantName ?: consumedAccepted?.merchantName,
            )
            val resolvedStoreDwellSec = storeDwellSec?.coerceIn(0, 7_200)
                ?: consumedAccepted?.storeDwellSec?.coerceIn(0, 7_200)
            ShiftPendingActionsStore.upsertCompletedOrder(
                context = context,
                item = BridgedOrderCompletionAction(
                    dedupeKey = summary.dedupeKey,
                    shiftId = current.shiftId,
                    platform = normalized.platform,
                    totalPay = bridgedTotal,
                    basePay = normalized.basePayUsd,
                    tip = normalized.tipUsd,
                    distanceMiles = reconciledMiles
                        ?: consumedAccepted?.miles
                        ?: current.activeOffer
                            ?.takeIf { it.platform.equals("DoorDash", ignoreCase = true) && it.miles > 0.0 }
                            ?.miles,
                    orderCount = maxOf(normalized.orderCount, consumedOffers.size),
                    offerIds = consumedOffers.map { it.id },
                    completedAt = summary.capturedAtMs,
                    updatedAt = summary.capturedAtMs,
                    actualMinutes = resolvedActualMinutes,
                    estimatedMinutes = resolvedEstimatedMinutes,
                    merchantName = resolvedMerchant,
                    storeDwellSec = resolvedStoreDwellSec,
                    itemCount = shopItems,
                ).also {
                    OfferGradingStore.recordTrip(
                        context, resolvedMerchant, it.distanceMiles, resolvedActualMinutes, shopItems, it.orderCount, it.completedAt,
                    )
                },
            )
        }
        return read(context)
    }

    /**
     * Pure helper reconciling a normalized multi-platform [OrderCompletionSummary]
     * (Uber Eats, Instacart, Walmart Spark, Grubhub) into [ShiftSnapshot] while strictly
     * gated on `current.isActive == true`.
     */
    fun applyOrderCompletionSummary(
        current: ShiftSnapshot,
        summary: OrderCompletionSummary,
    ): ShiftSnapshot {
        if (!current.isActive) return current
        val payout = summary.payoutUsd?.coerceAtLeast(0.0) ?: 0.0
        val updatedEarnings = kotlin.math.round((current.earningsUsd + payout) * 100.0) / 100.0
        val safeOrders = summary.orderCount.coerceAtLeast(1)
        val updatedAcceptedOrders = current.acceptedOrders + safeOrders
        val elapsedHours = ((summary.capturedAtMs - current.startedAtMs).coerceAtLeast(60_000L)) / 3_600_000.0
        val updatedNetPerHour = if (elapsedHours > 0.0 && updatedEarnings > 0.0) {
            updatedEarnings / elapsedHours
        } else {
            current.netPerHourUsd
        }
        val updatedActiveOffer = current.activeOffer?.let { active ->
            if (active.platform.equals(summary.platform, ignoreCase = true) && summary.payoutUsd != null) {
                active.copy(payoutUsd = summary.payoutUsd.coerceAtLeast(0.0))
            } else {
                active
            }
        }
        return current.copy(
            earningsUsd = updatedEarnings,
            netPerHourUsd = updatedNetPerHour,
            acceptedOrders = updatedAcceptedOrders,
            activeOffer = updatedActiveOffer,
        )
    }

    @Synchronized
    fun recordOrderCompletion(
        context: Context,
        summary: OrderCompletionSummary,
        reconciledMiles: Double? = null,
        actualMinutes: Int? = null,
        estimatedMinutes: Int? = null,
        merchantName: String? = null,
        storeDwellSec: Int? = null,
        closedOffers: List<OfferSnapshot>? = null,
        shopItems: Int? = null,
    ): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current

        val p = prefs(context)
        val seenKeys = (p.getStringSet(KEY_SEEN_COMPLETION_KEYS, emptySet()) ?: emptySet()).toMutableSet()
        val bridgedTotal = summary.payoutUsd
            ?: summary.basePayUsd?.let { it + (summary.tipUsd ?: 0.0) }
        val isDuplicate = isDuplicateCompletionFingerprint(
            seenFingerprints = seenKeys,
            dedupeKey = summary.dedupeKey,
            platform = summary.platform,
            payoutUsd = bridgedTotal,
            capturedAtMs = summary.capturedAtMs,
            dashTotalUsd = summary.shiftTotalUsd,
        )
        if (isDuplicate) {
            upsertCompletedOrderBreakdown(context, summary.dedupeKey, summary, summary.capturedAtMs)
            return current
        }

        val consumedOffers = ShiftPendingActionsStore.consumeFinishedOffers(
            context = context,
            shiftId = current.shiftId,
            platform = summary.platform,
            payoutUsd = bridgedTotal,
            closedPayouts = closedOffers?.mapNotNull { it.payoutUsd },
        )
        val consumedAccepted = consumedOffers.lastOrNull()
        val adjustedCurrent = current.copy(
            earningsUsd = (current.earningsUsd - consumedOffers.sumOf { it.payoutUsd }).coerceAtLeast(0.0),
            acceptedOrders = (current.acceptedOrders - consumedOffers.size).coerceAtLeast(0),
        )

        val updated = applyOrderCompletionSummary(adjustedCurrent, summary)
        val fp = buildCompletionFingerprint(
            platform = summary.platform,
            payoutUsd = bridgedTotal,
            capturedAtMs = summary.capturedAtMs,
            dashTotalUsd = summary.shiftTotalUsd,
        )
        seenKeys.add(summary.dedupeKey)
        seenKeys.add(fp)

        val editor = p.edit()
            .putLong(KEY_EARNINGS_BITS, updated.earningsUsd.coerceAtLeast(0.0).toRawBits())
            .putLong(KEY_NET_PER_HR_BITS, updated.netPerHourUsd.toRawBits())
            .putInt(KEY_ACCEPTED_ORDERS, updated.acceptedOrders.coerceAtLeast(0))
            .putStringSet(KEY_SEEN_COMPLETION_KEYS, seenKeys)
        if (updated.activeOffer != null && updated.activeOffer.payoutUsd != current.activeOffer?.payoutUsd) {
            editor.putLong(KEY_OFFER_PAYOUT_BITS, updated.activeOffer.payoutUsd.toRawBits())
        }
        editor.apply()
        if (bridgedTotal != null && bridgedTotal > 0.0) {
            val resolvedActualMinutes = actualMinutes?.takeIf { it > 0 }
                ?: summary.actualMinutes?.takeIf { it > 0 }
                ?: ParserUtils.computeActualMinutes(consumedAccepted?.acceptedAtMs, summary.capturedAtMs)
            val resolvedEstimatedMinutes = estimatedMinutes?.takeIf { it > 0 }
                ?: summary.estimatedMinutes?.takeIf { it > 0 }
                ?: consumedAccepted?.estimatedMinutes
            val resolvedMerchant = ParserUtils.sanitizeMerchantName(
                merchantName ?: summary.merchantName ?: consumedAccepted?.merchantName,
            )
            val resolvedStoreDwellSec = storeDwellSec?.coerceIn(0, 7_200)
                ?: summary.storeDwellSec?.coerceIn(0, 7_200)
                ?: consumedAccepted?.storeDwellSec?.coerceIn(0, 7_200)
            ShiftPendingActionsStore.upsertCompletedOrder(
                context = context,
                item = BridgedOrderCompletionAction(
                    dedupeKey = summary.dedupeKey,
                    shiftId = current.shiftId,
                    platform = summary.platform,
                    totalPay = bridgedTotal,
                    basePay = summary.basePayUsd,
                    tip = summary.tipUsd,
                    distanceMiles = summary.distanceMiles ?: reconciledMiles ?: consumedAccepted?.miles,
                    orderCount = summary.orderCount,
                    offerIds = consumedOffers.map { it.id },
                    completedAt = summary.capturedAtMs,
                    updatedAt = summary.capturedAtMs,
                    actualMinutes = resolvedActualMinutes,
                    estimatedMinutes = resolvedEstimatedMinutes,
                    merchantName = resolvedMerchant,
                    storeDwellSec = resolvedStoreDwellSec,
                    itemCount = shopItems,
                ).also {
                    OfferGradingStore.recordTrip(
                        context, resolvedMerchant, it.distanceMiles, resolvedActualMinutes, shopItems, it.orderCount, it.completedAt,
                    )
                },
            )
        }
        return read(context)
    }

    /**
     * Enriches an already-bridged order completion in place (e.g., when the driver expands
     * base/tip breakdown on a repeated redraw) without double-counting native shift totals.
     */
    @Synchronized
    fun upsertCompletedOrderBreakdown(
        context: Context,
        dedupeKey: String,
        summary: OrderCompletionSummary,
        updatedAtMs: Long = System.currentTimeMillis(),
    ) {
        val current = read(context)
        if (!current.isActive) return
        val bridgedTotal = summary.payoutUsd
            ?: summary.basePayUsd?.let { it + (summary.tipUsd ?: 0.0) }
            ?: return
        if (bridgedTotal <= 0.0) return
        // Only updates an order already in the log. Adding one here would count the same delivery twice.
        val logged = ShiftPendingActionsStore.readCompletedOrdersForShift(context, current.shiftId)
            .firstOrNull { it.dedupeKey == dedupeKey } ?: return
        val change = bridgedTotal - logged.totalPay
        if (kotlin.math.abs(change) >= 0.01) {
            val earnings = (current.earningsUsd + change).coerceAtLeast(0.0)
            val hours = (updatedAtMs - current.startedAtMs).coerceAtLeast(300_000L) / 3_600_000.0
            prefs(context).edit()
                .putLong(KEY_EARNINGS_BITS, earnings.toRawBits())
                .putLong(KEY_NET_PER_HR_BITS, (earnings / hours).toRawBits())
                .apply()
        }
        ShiftPendingActionsStore.upsertCompletedOrder(
            context = context,
            item = BridgedOrderCompletionAction(
                dedupeKey = dedupeKey,
                shiftId = current.shiftId,
                platform = summary.platform,
                totalPay = bridgedTotal,
                basePay = summary.basePayUsd,
                tip = summary.tipUsd,
                distanceMiles = summary.distanceMiles,
                orderCount = summary.orderCount,
                completedAt = summary.capturedAtMs,
                updatedAt = maxOf(summary.capturedAtMs, updatedAtMs),
                actualMinutes = summary.actualMinutes,
                estimatedMinutes = summary.estimatedMinutes,
                merchantName = ParserUtils.sanitizeMerchantName(summary.merchantName),
                storeDwellSec = summary.storeDwellSec?.coerceIn(0, 7_200),
            ),
        )
    }

    @Synchronized
    fun setActiveOffer(context: Context, offer: ActiveOfferSnapshot?): ShiftSnapshot {
        val editor = prefs(context).edit()
        if (offer == null) {
            editor.putBoolean(KEY_HAS_OFFER, false)
        } else {
            editor
                .putBoolean(KEY_HAS_OFFER, true)
                .putString(KEY_OFFER_TITLE, offer.title.take(80))
                .putString(KEY_OFFER_PLATFORM, offer.platform.take(64))
                .putLong(KEY_OFFER_PAYOUT_BITS, offer.payoutUsd.toRawBits())
                .putLong(KEY_OFFER_MILES_BITS, offer.miles.toRawBits())
                .putLong(KEY_OFFER_NET_HR_BITS, offer.netPerHourUsd.toRawBits())
                .putString(KEY_OFFER_GRADE, offer.gradeLetter.take(2))
                .putString(KEY_OFFER_NOTES, offer.notes?.take(240))
            if (offer.lat != null && offer.lng != null) {
                editor
                    .putBoolean(KEY_OFFER_HAS_COORDS, true)
                    .putLong(KEY_OFFER_LAT_BITS, offer.lat.toRawBits())
                    .putLong(KEY_OFFER_LNG_BITS, offer.lng.toRawBits())
            } else {
                editor.putBoolean(KEY_OFFER_HAS_COORDS, false)
            }
        }
        editor.apply()
        return read(context)
    }

    @Synchronized
    fun recordFix(
        context: Context,
        lat: Double,
        lng: Double,
        accuracyMeters: Float,
    ): ShiftSnapshot {
        val current = read(context)
        if (!current.isActive) return current
        if (accuracyMeters > MAX_ACCEPTABLE_ACCURACY_METERS) return current

        var updatedMiles = current.totalMiles
        if (current.lastLat != null && current.lastLng != null) {
            val delta = GeoMath.haversineMiles(current.lastLat, current.lastLng, lat, lng)
            if (delta in MIN_DELTA_MILES..MAX_DELTA_MILES) {
                updatedMiles += delta
            }
        }

        val geohash = GeoMath.encodeGeohash(lat, lng, precision = 7)
        val nowMs = System.currentTimeMillis()
        val editor = prefs(context).edit()
            .putLong(KEY_TOTAL_MILES_BITS, updatedMiles.toRawBits())
            .putBoolean(KEY_HAS_LAST_FIX, true)
            .putLong(KEY_LAST_LAT_BITS, lat.toRawBits())
            .putLong(KEY_LAST_LNG_BITS, lng.toRawBits())
            .putString(KEY_LAST_GEOHASH, geohash)
            .putLong(KEY_LAST_FIX_AT, nowMs)
            .putInt(KEY_FIX_COUNT, current.fixCount + 1)
        if (accuracyMeters.isFinite() && accuracyMeters >= 0f) {
            editor.putFloat(KEY_LAST_FIX_ACCURACY, accuracyMeters)
        }

        if (current.idleAnchorLat == null || current.idleAnchorLng == null) {
            editor
                .putBoolean(KEY_HAS_IDLE_ANCHOR, true)
                .putLong(KEY_IDLE_ANCHOR_LAT_BITS, lat.toRawBits())
                .putLong(KEY_IDLE_ANCHOR_LNG_BITS, lng.toRawBits())
                .putLong(KEY_IDLE_ANCHOR_AT, if (current.idleAnchorAtMs > 0L) current.idleAnchorAtMs else nowMs)
        } else {
            val distFromAnchor = GeoMath.haversineMiles(
                current.idleAnchorLat,
                current.idleAnchorLng,
                lat,
                lng,
            )
            if (distFromAnchor >= ShiftReminderEvaluator.IDLE_DISTANCE_THRESHOLD_MILES) {
                editor
                    .putBoolean(KEY_HAS_IDLE_ANCHOR, true)
                    .putLong(KEY_IDLE_ANCHOR_LAT_BITS, lat.toRawBits())
                    .putLong(KEY_IDLE_ANCHOR_LNG_BITS, lng.toRawBits())
                    .putLong(KEY_IDLE_ANCHOR_AT, nowMs)
                    .putBoolean(KEY_IDLE_REMINDER_SENT, false)
            }
        }
        editor.apply()
        return read(context)
    }

    @Synchronized
    fun stopShift(context: Context): ShiftSnapshot {
        prefs(context).edit()
            .putBoolean(KEY_ACTIVE, false)
            .apply()
        ActiveTripStore.clear()
        return read(context)
    }

    fun registerListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }
}
