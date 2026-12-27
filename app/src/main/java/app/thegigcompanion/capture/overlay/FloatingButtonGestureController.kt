package app.thegigcompanion.capture.overlay

import app.thegigcompanion.capture.GigPlatform
import java.util.Locale
import kotlin.math.abs

/**
 * The app a double-tap opens next. The order is gig app -> Google Maps (when switched on) ->
 * GigCompanion -> gig app. Any other app goes to GigCompanion.
 */
sealed class DoubleTapToggleAction {
    data object OpenGigCompanion : DoubleTapToggleAction()
    data class ReturnToGigApp(val targetPackages: List<String>) : DoubleTapToggleAction()
    data class OpenGoogleMaps(
        val packageName: String = FloatingBubblePositionPolicy.GOOGLE_MAPS_PACKAGE,
    ) : DoubleTapToggleAction()
}

enum class FloatingButtonVisualMode {
    GIGCOMPANION_DEFAULT,
    RETURN_TO_GIG_APP,
    OPEN_GOOGLE_MAPS,
}

data class FloatingButtonVisualState(
    val mode: FloatingButtonVisualMode,
    val targetGigAppCandidates: List<String>,
    val contentDescription: String,
)

private enum class ToggleDirection {
    OPEN_GOOGLE_MAPS,
    OPEN_GIG_COMPANION,
    RETURN_TO_GIG_APP,
}

/**
 * Pure, unit-testable layout policy for the floating shortcut bubble:
 * - Anchored to the **right edge** (`Gravity.TOP or Gravity.END`, `x = 0`).
 * - Defaults to ~52% of screen height (`0.52f * screenHeight`) in DoorDash Dasher
 *   (`com.doordash.driverapp`, `com.dd.driver`, `com.dasher.driver`) and standalone Google Maps
 *   (`com.google.android.apps.maps`) so it sits cleanly below the upper-right compass and
 *   map-layers controls (~35%–48% from top).
 * - Defaults to ~43% of screen height (`0.43f * screenHeight`) on other gig apps (Uber Driver /
 *   Uber Eats, Instacart Shopper, Grubhub, Walmart Spark) and GigCompanion so it stays clear
 *   of lower offer sheets.
 * - Persists dragged Y-offsets per foreground app package without shifting other apps.
 */
object FloatingBubblePositionPolicy {
    const val DEFAULT_Y_RATIO = 0.43f
    const val MAP_OVERLAY_DEFAULT_Y_RATIO = 0.52f
    const val RIGHT_EDGE_X_PX = 0
    const val BUBBLE_SIZE_DP = 52f
    const val MIN_TOP_MARGIN_DP = 36f
    const val MIN_BOTTOM_MARGIN_DP = 72f
    const val DEFAULT_PACKAGE_KEY = "default"
    const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"

    val PER_PACKAGE_DEFAULT_Y_RATIOS: Map<String, Float> = mapOf(
        DoubleTapAppToggleController.DOORDASH_PLAY_PACKAGE to MAP_OVERLAY_DEFAULT_Y_RATIO,
        DoubleTapAppToggleController.DEFAULT_FALLBACK_GIG_APP_PACKAGE to MAP_OVERLAY_DEFAULT_Y_RATIO,
        DoubleTapAppToggleController.DOORDASH_DASHER_ALIAS_PACKAGE to MAP_OVERLAY_DEFAULT_Y_RATIO,
        GOOGLE_MAPS_PACKAGE to MAP_OVERLAY_DEFAULT_Y_RATIO,
    )

    fun normalizePositionPackageKey(packageName: String?): String {
        val cleaned = packageName?.trim()?.lowercase(Locale.US)?.ifEmpty { null }
            ?: return DEFAULT_PACKAGE_KEY
        val sanitized = cleaned.replace(Regex("[^a-z0-9._-]"), "_")
        return sanitized.ifEmpty { DEFAULT_PACKAGE_KEY }
    }

    fun resolveDefaultYRatio(packageName: String?): Float {
        val normalized = normalizePositionPackageKey(packageName)
        return PER_PACKAGE_DEFAULT_Y_RATIOS[normalized] ?: DEFAULT_Y_RATIO
    }

    fun resolveBubbleYOffsetPx(
        savedYPx: Int?,
        screenHeightPx: Int,
        density: Float,
        bubbleSizePx: Int = (BUBBLE_SIZE_DP * if (density.isFinite() && density > 0f) density else 1f).toInt(),
        packageName: String? = null,
    ): Int {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safeScreenHeight = screenHeightPx.coerceAtLeast((480f * safeDensity).toInt())
        val safeBubbleSize = bubbleSizePx.coerceAtLeast((40f * safeDensity).toInt())
        val minY = (MIN_TOP_MARGIN_DP * safeDensity).toInt()
        val maxY = (safeScreenHeight - safeBubbleSize - (MIN_BOTTOM_MARGIN_DP * safeDensity).toInt())
            .coerceAtLeast(minY)
        val defaultY = (safeScreenHeight * resolveDefaultYRatio(packageName)).toInt()
        val candidate = savedYPx ?: defaultY
        return candidate.coerceIn(minY, maxY)
    }

    /**
     * Places the menu beside the button, never over it: the strip of screen the button slides along
     * stays clear at any height. The menu narrows on small phones instead of overlapping.
     */
    fun resolveMenuPlacement(
        buttonXPx: Int,
        buttonYPx: Int,
        buttonSizePx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        density: Float,
    ): MenuPlacement {
        val gap = (MENU_GAP_DP * density).toInt()
        val x = buttonXPx + buttonSizePx + gap
        return MenuPlacement(
            xFromRightPx = x,
            yPx = buttonYPx.coerceAtMost((screenHeightPx * MENU_MAX_Y_RATIO).toInt()),
            widthPx = (MENU_WIDTH_DP * density).toInt().coerceAtMost(screenWidthPx - x - gap),
        )
    }

    data class MenuPlacement(val xFromRightPx: Int, val yPx: Int, val widthPx: Int)

    private const val MENU_WIDTH_DP = 288f
    private const val MENU_GAP_DP = 8f
    private const val MENU_MAX_Y_RATIO = 0.42f
}

/**
 * Pure, unit-testable smart toggle state machine for double-tapping the floating shortcut button
 * between the active gig app (e.g., DoorDash Dasher, Uber Eats, Instacart) and GigCompanion.
 *
 * - Tracks an MRU list of observed/launched gig apps (`lastGigAppPackage` at head).
 * - Tracks whether GigCompanion (including its full-screen Trusted Web Activity browser host)
 *   is currently in the foreground so tapping from inside GigCompanion reliably returns to the
 *   last active gig app.
 * - Guards against trailing `TYPE_WINDOW_CONTENT_CHANGED` events from an exiting gig app and
 *   against rapid back-and-forth toggling while an Android activity transition is still in flight
 *   so the toggle never gets stuck or no-ops.
 */
class DoubleTapAppToggleController(
    private val gigCompanionPackage: String = GIGCOMPANION_PACKAGE,
    private val isKnownGigApp: (String?) -> Boolean = { GigPlatform.isAllowed(it) },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val recentGigApps = ArrayDeque<String>()

    @Volatile
    var lastGigAppPackage: String? = null
        private set

    @Volatile
    var currentForegroundPackage: String? = null
        private set

    @Volatile
    var isGigCompanionSessionForeground: Boolean = false
        private set

    @Volatile
    private var lastToggleTarget: ToggleDirection? = null

    @Volatile
    private var lastToggleAtMs: Long = 0L

    @Volatile
    private var lastTransitionToGigCompanionAtMs: Long = 0L

    @Volatile
    private var preToggleForegroundPackage: String? = null

    @Synchronized
    fun getRecentGigAppPackages(): List<String> = recentGigApps.toList()

    @Synchronized
    fun hydrateRecentGigApps(packages: List<String>) {
        if (recentGigApps.isNotEmpty() || lastGigAppPackage != null) return
        for (raw in packages) {
            val normalized = raw.trim().ifEmpty { null } ?: continue
            if (normalized != gigCompanionPackage && isKnownGigApp(normalized) && normalized !in recentGigApps) {
                recentGigApps.addLast(normalized)
            }
        }
        if (lastGigAppPackage == null && recentGigApps.isNotEmpty()) {
            lastGigAppPackage = recentGigApps.first()
        }
    }

    @Synchronized
    private fun recordGigAppMru(pkg: String) {
        recentGigApps.remove(pkg)
        recentGigApps.addFirst(pkg)
        while (recentGigApps.size > MAX_MRU_APPS) {
            recentGigApps.removeLast()
        }
        lastGigAppPackage = pkg
    }

    @Synchronized
    fun onForegroundPackageChanged(
        packageName: String?,
        isWindowStateChanged: Boolean = true,
        nowMs: Long = clockMs(),
    ) {
        val normalized = packageName?.trim()?.ifEmpty { null } ?: return
        if (normalized == gigCompanionPackage) {
            val withinReturnGrace = !isWindowStateChanged &&
                lastToggleTarget == ToggleDirection.RETURN_TO_GIG_APP &&
                (nowMs - lastToggleAtMs) in 0L until TRANSITION_GRACE_MS
            if (withinReturnGrace) return
            isGigCompanionSessionForeground = true
            currentForegroundPackage = gigCompanionPackage
            if (lastToggleTarget == ToggleDirection.OPEN_GIG_COMPANION) {
                lastToggleTarget = null
            }
            return
        }
        if (isKnownGigApp(normalized)) {
            val withinOpenGigCompanionGrace = !isWindowStateChanged &&
                isGigCompanionSessionForeground &&
                (nowMs - lastTransitionToGigCompanionAtMs) in 0L until TRANSITION_GRACE_MS
            if (withinOpenGigCompanionGrace) {
                // Trailing content-change burst from exiting gig app while GigCompanion is coming up:
                // remember the gig app if none recorded yet, but never clobber foreground state.
                if (lastGigAppPackage == null) {
                    recordGigAppMru(normalized)
                }
                return
            }
            recordGigAppMru(normalized)
            // Trailing content change from the gig app while Google Maps is coming up
            val withinOpenMapsGrace = !isWindowStateChanged &&
                lastToggleTarget == ToggleDirection.OPEN_GOOGLE_MAPS &&
                (nowMs - lastToggleAtMs) in 0L until TRANSITION_GRACE_MS
            if (withinOpenMapsGrace) return
            isGigCompanionSessionForeground = false
            currentForegroundPackage = normalized
            if (lastToggleTarget == ToggleDirection.RETURN_TO_GIG_APP && isWindowStateChanged) {
                lastToggleTarget = null
            }
            return
        }
        if (isTwaHostBrowserPackage(normalized)) {
            currentForegroundPackage = if (isGigCompanionSessionForeground) {
                gigCompanionPackage
            } else {
                normalized
            }
            if (isGigCompanionSessionForeground && lastToggleTarget == ToggleDirection.OPEN_GIG_COMPANION) {
                lastToggleTarget = null
            }
            return
        }
        if (isWindowStateChanged || !isGigCompanionSessionForeground) {
            isGigCompanionSessionForeground = false
            currentForegroundPackage = normalized
        }
    }

    @Synchronized
    fun onGigCompanionForegrounded(nowMs: Long = clockMs()) {
        isGigCompanionSessionForeground = true
        currentForegroundPackage = gigCompanionPackage
        lastTransitionToGigCompanionAtMs = nowMs
        if (lastToggleTarget == ToggleDirection.OPEN_GIG_COMPANION) {
            lastToggleTarget = null
        }
    }

    @Synchronized
    fun onGigAppLaunched(packageName: String?, nowMs: Long = clockMs()) {
        val normalized = packageName?.trim()?.ifEmpty { null }
        if (normalized != null && normalized != gigCompanionPackage && isKnownGigApp(normalized)) {
            recordGigAppMru(normalized)
            currentForegroundPackage = normalized
        }
        isGigCompanionSessionForeground = false
        lastToggleTarget = ToggleDirection.RETURN_TO_GIG_APP
        lastToggleAtMs = nowMs
    }

    @Synchronized
    fun onGoogleMapsLaunched(nowMs: Long = clockMs()) {
        currentForegroundPackage = FloatingBubblePositionPolicy.GOOGLE_MAPS_PACKAGE
        isGigCompanionSessionForeground = false
        lastToggleTarget = ToggleDirection.OPEN_GOOGLE_MAPS
        lastToggleAtMs = nowMs
    }

    @Synchronized
    fun isGigCompanionInForeground(
        currentForegroundPackage: String?,
        nowMs: Long = clockMs(),
    ): Boolean {
        val normalized = currentForegroundPackage?.trim()?.ifEmpty { null }
        val inRapidTransition = lastToggleTarget != null &&
            (nowMs - lastToggleAtMs) in 0L until RAPID_TOGGLE_GRACE_MS
        if (inRapidTransition && normalized != null && normalized == preToggleForegroundPackage) {
            return isGigCompanionSessionForeground
        }
        if (normalized != null) {
            if (normalized == gigCompanionPackage) return true
            if (isKnownGigApp(normalized)) return false
            if (isTwaHostBrowserPackage(normalized)) return isGigCompanionSessionForeground
            return false
        }
        return isGigCompanionSessionForeground
    }

    /**
     * Resolves the effective foreground package key used to store/restore the floating bubble's
     * per-app Y-position (collapsing TWA browser hosts into [gigCompanionPackage] while inside
     * GigCompanion).
     */
    @Synchronized
    fun resolveEffectivePositionPackage(
        liveForegroundPackage: String? = null,
        nowMs: Long = clockMs(),
    ): String {
        if (isGigCompanionInForeground(liveForegroundPackage, nowMs)) {
            return gigCompanionPackage
        }
        val normalizedLive = liveForegroundPackage?.trim()?.ifEmpty { null }
        if (normalizedLive != null) return normalizedLive
        val tracked = currentForegroundPackage?.trim()?.ifEmpty { null }
        if (tracked != null) return tracked
        return lastGigAppPackage ?: FloatingBubblePositionPolicy.DEFAULT_PACKAGE_KEY
    }

    /**
     * Returns priority-ordered candidate gig app packages to launch when switching away from
     * GigCompanion:
     * 1. [lastGigAppPackage] (plus any alias packages of the same platform)
     * 2. Other most-recently-used gig apps in MRU order
     * 3. Candidate packages for [preferredPlatformName] (e.g., active shift platform)
     * 4. All remaining supported gig apps (`DoorDash`, `Uber Eats`, `Spark`, `Instacart`, `Grubhub`)
     */
    @Synchronized
    fun resolveReturnTargetPackages(preferredPlatformName: String? = null): List<String> {
        val ordered = LinkedHashSet<String>()
        val saved = lastGigAppPackage
        if (saved != null) {
            ordered.add(saved)
            GigPlatform.fromPackage(saved)?.let { platform ->
                MultiAppLauncher.candidatePackagesFor(platform).forEach { ordered.add(it) }
            }
        }
        for (recent in recentGigApps) {
            ordered.add(recent)
            GigPlatform.fromPackage(recent)?.let { platform ->
                MultiAppLauncher.candidatePackagesFor(platform).forEach { ordered.add(it) }
            }
        }
        GigPlatform.fromDisplayNameOrWireKey(preferredPlatformName)?.let { platform ->
            MultiAppLauncher.candidatePackagesFor(platform).forEach { ordered.add(it) }
        }
        // Always include DoorDash variants first in default fallback, followed by remaining supported apps
        ordered.add(DEFAULT_FALLBACK_GIG_APP_PACKAGE)
        ordered.add(DOORDASH_PLAY_PACKAGE)
        ordered.add(DOORDASH_DASHER_ALIAS_PACKAGE)
        MultiAppLauncher.ALL_FALLBACK_PACKAGES.forEach { ordered.add(it) }
        return ordered.toList()
    }

    /** True while an app switch is settling and Android may still report the previous app. */
    @Synchronized
    fun isSwitchSettling(nowMs: Long = clockMs()): Boolean =
        (nowMs - maxOf(lastToggleAtMs, lastTransitionToGigCompanionAtMs)) in 0L until TRANSITION_GRACE_MS

    /**
     * The one rule for where a double-tap goes. The icon and the double-tap both use it, so the
     * icon always shows the app that opens next.
     */
    @Synchronized
    fun resolveNextAction(
        currentForegroundPackage: String?,
        preferredPlatformName: String? = null,
        nowMs: Long = clockMs(),
        googleMapsToggleEnabled: Boolean = false,
    ): DoubleTapToggleAction {
        val live = currentForegroundPackage?.trim()?.ifEmpty { null }
        if (isGigCompanionInForeground(live, nowMs)) {
            return DoubleTapToggleAction.ReturnToGigApp(resolveReturnTargetPackages(preferredPlatformName))
        }
        val liveIsStale = live != null &&
            live == preToggleForegroundPackage &&
            lastToggleTarget != null &&
            (nowMs - lastToggleAtMs) in 0L until RAPID_TOGGLE_GRACE_MS
        val foreground = if (live == null || liveIsStale) this.currentForegroundPackage else live
        return if (googleMapsToggleEnabled && isKnownGigApp(foreground)) {
            DoubleTapToggleAction.OpenGoogleMaps()
        } else {
            DoubleTapToggleAction.OpenGigCompanion
        }
    }

    @Synchronized
    fun resolveVisualState(
        currentForegroundPackage: String? = null,
        preferredPlatformName: String? = null,
        nowMs: Long = clockMs(),
        googleMapsToggleEnabled: Boolean = false,
    ): FloatingButtonVisualState = when (
        val next = resolveNextAction(
            currentForegroundPackage,
            preferredPlatformName,
            nowMs,
            googleMapsToggleEnabled,
        )
    ) {
        is DoubleTapToggleAction.ReturnToGigApp -> FloatingButtonVisualState(
            mode = FloatingButtonVisualMode.RETURN_TO_GIG_APP,
            targetGigAppCandidates = next.targetPackages,
            contentDescription = CD_RETURN_TO_GIG_APP,
        )
        is DoubleTapToggleAction.OpenGoogleMaps -> FloatingButtonVisualState(
            mode = FloatingButtonVisualMode.OPEN_GOOGLE_MAPS,
            targetGigAppCandidates = listOf(next.packageName),
            contentDescription = CD_OPEN_GOOGLE_MAPS,
        )
        is DoubleTapToggleAction.OpenGigCompanion -> FloatingButtonVisualState(
            mode = FloatingButtonVisualMode.GIGCOMPANION_DEFAULT,
            targetGigAppCandidates = emptyList(),
            contentDescription = CD_GIGCOMPANION_QUICK_ACTIONS,
        )
    }

    @Synchronized
    fun onDoubleTap(
        currentForegroundPackage: String?,
        preferredPlatformName: String? = null,
        nowMs: Long = clockMs(),
        googleMapsToggleEnabled: Boolean = false,
    ): DoubleTapToggleAction {
        val live = currentForegroundPackage?.trim()?.ifEmpty { null }
        val action = resolveNextAction(live, preferredPlatformName, nowMs, googleMapsToggleEnabled)
        when (action) {
            is DoubleTapToggleAction.ReturnToGigApp -> {
                isGigCompanionSessionForeground = false
                lastToggleTarget = ToggleDirection.RETURN_TO_GIG_APP
            }
            is DoubleTapToggleAction.OpenGoogleMaps -> {
                if (live != null && isKnownGigApp(live)) recordGigAppMru(live)
                this.currentForegroundPackage = action.packageName
                lastToggleTarget = ToggleDirection.OPEN_GOOGLE_MAPS
            }
            is DoubleTapToggleAction.OpenGigCompanion -> {
                if (live != null && isKnownGigApp(live)) recordGigAppMru(live)
                isGigCompanionSessionForeground = true
                this.currentForegroundPackage = gigCompanionPackage
                lastToggleTarget = ToggleDirection.OPEN_GIG_COMPANION
                lastTransitionToGigCompanionAtMs = nowMs
            }
        }
        preToggleForegroundPackage = live
        lastToggleAtMs = nowMs
        return action
    }

    @Synchronized
    fun reset() {
        recentGigApps.clear()
        lastGigAppPackage = null
        currentForegroundPackage = null
        isGigCompanionSessionForeground = false
        lastToggleTarget = null
        lastToggleAtMs = 0L
        lastTransitionToGigCompanionAtMs = 0L
        preToggleForegroundPackage = null
    }

    companion object {
        const val GIGCOMPANION_PACKAGE = "app.thegigcompanion.android"
        const val DEFAULT_FALLBACK_GIG_APP_PACKAGE = "com.dd.driver"
        const val DOORDASH_PLAY_PACKAGE = "com.doordash.driverapp"
        const val DOORDASH_DASHER_ALIAS_PACKAGE = "com.dasher.driver"
        const val NO_PREVIOUS_GIG_APP_TOAST = "No previous gig app found"
        const val NO_GOOGLE_MAPS_TOAST = "Google Maps not found on this device"
        const val CD_GIGCOMPANION_QUICK_ACTIONS = "GigCompanion quick actions"
        const val CD_RETURN_TO_GIG_APP = "Double-tap to return to previous gig app"
        const val CD_OPEN_GOOGLE_MAPS = "Double-tap to open Google Maps"
        const val TRANSITION_GRACE_MS = 1_500L
        const val RAPID_TOGGLE_GRACE_MS = 1_200L
        private const val MAX_MRU_APPS = 8

        private val TWA_BROWSER_PACKAGES = setOf(
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
            "com.sec.android.app.sbrowser",
            "org.mozilla.firefox",
            "com.microsoft.emmx",
            "com.brave.browser",
            "com.opera.browser",
        )

        fun isTwaHostBrowserPackage(packageName: String?): Boolean {
            if (packageName.isNullOrBlank()) return false
            return packageName.trim() in TWA_BROWSER_PACKAGES
        }
    }
}

/**
 * Pure gesture outcome returned synchronously by [FloatingButtonGestureController].
 */
enum class FloatingButtonGestureOutcome {
    NONE,
    DRAGGING,
    DRAG_ENDED,
    PENDING_SINGLE_TAP,
    DOUBLE_TAP,
}

/**
 * Pure, unit-testable touch gesture state machine separating:
 * - **Single tap** (fires after [doubleTapWindowMs] if no second tap or drag intervenes)
 * - **Double tap** (fires immediately when a second clean tap completes within [doubleTapWindowMs])
 * - **Drag** (exceeding [touchSlopPx] cancels any pending tap timer immediately and suppresses tap)
 */
class FloatingButtonGestureController(
    val doubleTapWindowMs: Long = DEFAULT_DOUBLE_TAP_WINDOW_MS,
    private val scheduleDelayed: (delayMs: Long, action: () -> Unit) -> Unit,
    private val cancelScheduled: () -> Unit,
    private val onSingleTap: () -> Unit,
    private val onDoubleTap: () -> Unit,
) {
    private var downRawX = 0f
    private var downRawY = 0f
    private var moved = false
    private var pendingFirstTapAtMs: Long? = null
    private var pendingToken = 0L

    fun onDown(rawX: Float, rawY: Float) {
        downRawX = rawX
        downRawY = rawY
        moved = false
    }

    fun onMove(rawX: Float, rawY: Float, touchSlopPx: Float): FloatingButtonGestureOutcome {
        val dx = rawX - downRawX
        val dy = rawY - downRawY
        if (!moved && (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
            moved = true
            // Dragging must cancel any pending tap timer immediately so drag never fires tap/double-tap
            clearPendingTap()
        }
        return if (moved) FloatingButtonGestureOutcome.DRAGGING else FloatingButtonGestureOutcome.NONE
    }

    fun onUp(nowMs: Long): FloatingButtonGestureOutcome {
        if (moved) {
            moved = false
            return FloatingButtonGestureOutcome.DRAG_ENDED
        }

        val firstTapMs = pendingFirstTapAtMs
        if (firstTapMs != null && (nowMs - firstTapMs) in 0..doubleTapWindowMs) {
            clearPendingTap()
            onDoubleTap()
            return FloatingButtonGestureOutcome.DOUBLE_TAP
        }

        clearPendingTap()
        pendingFirstTapAtMs = nowMs
        val token = ++pendingToken
        scheduleDelayed(doubleTapWindowMs) {
            if (pendingToken == token && pendingFirstTapAtMs != null) {
                pendingFirstTapAtMs = null
                onSingleTap()
            }
        }
        return FloatingButtonGestureOutcome.PENDING_SINGLE_TAP
    }

    fun onCancel() {
        moved = false
        clearPendingTap()
    }

    fun reset() {
        moved = false
        clearPendingTap()
    }

    fun hasPendingSingleTap(): Boolean = pendingFirstTapAtMs != null

    private fun clearPendingTap() {
        pendingFirstTapAtMs = null
        pendingToken++
        cancelScheduled()
    }

    companion object {
        const val DEFAULT_DOUBLE_TAP_WINDOW_MS = 280L
    }
}

/**
 * Pure WindowManager flag helper ensuring overlay focus flags are cleanly cleared while the
 * inline bug-report modal is open (so the soft keyboard works) and restored on dismiss/submit.
 */
object OverlayFocusPolicy {
    // Raw Android WindowManager.LayoutParams bit constants (pure JVM unit-testable)
    const val FLAG_NOT_FOCUSABLE = 0x00000008
    const val FLAG_NOT_TOUCH_MODAL = 0x00000020
    const val FLAG_WATCH_OUTSIDE_TOUCH = 0x00040000
    const val FLAG_DIM_BEHIND = 0x00000002

    const val NON_FOCUSABLE_OVERLAY_FLAGS = FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL

    /**
     * Returns WindowManager flags for the inline note dialog:
     * - `focusable = true` -> clears `FLAG_NOT_FOCUSABLE` so `EditText` & soft keyboard work cleanly.
     * - `focusable = false` -> restores `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL`.
     */
    fun resolveInlineModalFlags(focusable: Boolean): Int {
        return if (focusable) {
            (FLAG_DIM_BEHIND or FLAG_WATCH_OUTSIDE_TOUCH) and FLAG_NOT_FOCUSABLE.inv()
        } else {
            NON_FOCUSABLE_OVERLAY_FLAGS
        }
    }

    fun isFocusable(flags: Int): Boolean = (flags and FLAG_NOT_FOCUSABLE) == 0
}
