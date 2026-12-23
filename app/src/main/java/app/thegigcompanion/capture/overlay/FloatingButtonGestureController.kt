package app.thegigcompanion.capture.overlay

import kotlin.math.abs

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
