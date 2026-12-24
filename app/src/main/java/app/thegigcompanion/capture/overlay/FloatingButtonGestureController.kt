package app.thegigcompanion.capture.overlay

import app.thegigcompanion.capture.GigPlatform
import kotlin.math.abs

/**
 * Outcome of double-tapping the floating shortcut button:
 * - [OpenGigCompanion]: bring `MainActivity` to the foreground when outside GigCompanion.
 * - [ReturnToGigApp]: launch the previously active gig app (or DoorDash fallback) when inside GigCompanion.
 */
sealed class DoubleTapToggleAction {
    data object OpenGigCompanion : DoubleTapToggleAction()
    data class ReturnToGigApp(val targetPackages: List<String>) : DoubleTapToggleAction()
}

enum class FloatingButtonVisualMode {
    GIGCOMPANION_DEFAULT,
    RETURN_TO_GIG_APP,
}

data class FloatingButtonVisualState(
    val mode: FloatingButtonVisualMode,
    val targetGigAppCandidates: List<String>,
    val contentDescription: String,
)

/**
 * Pure, unit-testable smart toggle state machine for double-tapping the floating shortcut button
 * between the active gig app (e.g., DoorDash Dasher) and GigCompanion.
 *
 * - Tracks [lastGigAppPackage] whenever a non-GigCompanion known gig app is observed in the foreground.
 * - Tracks whether GigCompanion (including its full-screen Trusted Web Activity browser host)
 *   is currently in the foreground so double-tapping from inside the TWA toggles straight back
 *   to the previous gig app.
 */
class DoubleTapAppToggleController(
    private val gigCompanionPackage: String = GIGCOMPANION_PACKAGE,
    private val isKnownGigApp: (String?) -> Boolean = { GigPlatform.isAllowed(it) },
) {
    @Volatile
    var lastGigAppPackage: String? = null
        private set

    @Volatile
    var isGigCompanionSessionForeground: Boolean = false
        private set

    fun onForegroundPackageChanged(packageName: String?) {
        val normalized = packageName?.trim()?.ifEmpty { null } ?: return
        if (normalized == gigCompanionPackage) {
            isGigCompanionSessionForeground = true
            return
        }
        if (isKnownGigApp(normalized)) {
            lastGigAppPackage = normalized
            isGigCompanionSessionForeground = false
            return
        }
        if (!isTwaHostBrowserPackage(normalized)) {
            isGigCompanionSessionForeground = false
        }
    }

    fun onGigCompanionForegrounded() {
        isGigCompanionSessionForeground = true
    }

    fun onGigAppLaunched(packageName: String?) {
        val normalized = packageName?.trim()?.ifEmpty { null }
        if (normalized != null && normalized != gigCompanionPackage && isKnownGigApp(normalized)) {
            lastGigAppPackage = normalized
        }
        isGigCompanionSessionForeground = false
    }

    fun isGigCompanionInForeground(currentForegroundPackage: String?): Boolean {
        val normalized = currentForegroundPackage?.trim()?.ifEmpty { null }
        if (normalized != null) {
            if (normalized == gigCompanionPackage) return true
            if (isKnownGigApp(normalized)) return false
            if (isTwaHostBrowserPackage(normalized)) return isGigCompanionSessionForeground
            return false
        }
        return isGigCompanionSessionForeground
    }

    fun resolveReturnTargetPackages(): List<String> {
        val saved = lastGigAppPackage
        return if (saved != null) {
            listOf(saved)
        } else {
            listOf(DEFAULT_FALLBACK_GIG_APP_PACKAGE, DOORDASH_PLAY_PACKAGE)
        }
    }

    fun resolveVisualState(currentForegroundPackage: String? = null): FloatingButtonVisualState {
        return if (isGigCompanionInForeground(currentForegroundPackage)) {
            FloatingButtonVisualState(
                mode = FloatingButtonVisualMode.RETURN_TO_GIG_APP,
                targetGigAppCandidates = resolveReturnTargetPackages(),
                contentDescription = CD_RETURN_TO_GIG_APP,
            )
        } else {
            FloatingButtonVisualState(
                mode = FloatingButtonVisualMode.GIGCOMPANION_DEFAULT,
                targetGigAppCandidates = emptyList(),
                contentDescription = CD_GIGCOMPANION_QUICK_ACTIONS,
            )
        }
    }

    fun onDoubleTap(currentForegroundPackage: String?): DoubleTapToggleAction {
        val normalized = currentForegroundPackage?.trim()?.ifEmpty { null }
        if (isGigCompanionInForeground(normalized)) {
            isGigCompanionSessionForeground = false
            return DoubleTapToggleAction.ReturnToGigApp(resolveReturnTargetPackages())
        }

        if (normalized != null && normalized != gigCompanionPackage && isKnownGigApp(normalized)) {
            lastGigAppPackage = normalized
        }
        isGigCompanionSessionForeground = true
        return DoubleTapToggleAction.OpenGigCompanion
    }

    fun reset() {
        lastGigAppPackage = null
        isGigCompanionSessionForeground = false
    }

    companion object {
        const val GIGCOMPANION_PACKAGE = "app.thegigcompanion.android"
        const val DEFAULT_FALLBACK_GIG_APP_PACKAGE = "com.dd.driver"
        const val DOORDASH_PLAY_PACKAGE = "com.doordash.driverapp"
        const val NO_PREVIOUS_GIG_APP_TOAST = "No previous gig app found"
        const val CD_GIGCOMPANION_QUICK_ACTIONS = "GigCompanion quick actions"
        const val CD_RETURN_TO_GIG_APP = "Double-tap to return to previous gig app"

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
