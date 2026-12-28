package app.thegigcompanion.capture.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import app.thegigcompanion.android.R
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.GigPlatform
import kotlin.math.abs

/**
 * Colors for the offer card. The border and badge fade through [gradientArgb] when it is set.
 */
data class OverlayTintStyle(
    val fillColorArgb: Int,
    val borderColorArgb: Int,
    val badgeBgColorArgb: Int,
    val badgeTextColorArgb: Int,
    val accentTextColorArgb: Int,
    val gradientArgb: List<Int>? = null,
    val fillGradientArgb: List<Int> = listOf(fillColorArgb, fillColorArgb),
)

/**
 * Manages the read-only, non-blocking floating Offer Overlay card.
 *
 * Policy & Safety Guarantees:
 * - Strictly gated on `isShiftActive == true`.
 * - Uses `TYPE_ACCESSIBILITY_OVERLAY` when attached to [AccessibilityService], falling back to
 *   `TYPE_APPLICATION_OVERLAY` (`SYSTEM_ALERT_WINDOW`) only when granted.
 * - Uses `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL` so touches outside the card pass straight
 *   through to the underlying gig app (never obstructs Accept/Decline buttons).
 * - Auto-dismisses when the offer leaves the screen, after a 30-45s timeout, or on tap.
 * - Zero automated taps, zero gesture injection.
 */
object FloatingOfferOverlayManager {

    private const val MAX_CARD_WIDTH_DP = 440f

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var currentLayoutParams: WindowManager.LayoutParams? = null
    private var currentFingerprint: String? = null
    private var currentStableOfferKey: String? = null
    private var currentState: OfferOverlayState? = null
    private var currentPlatform: GigPlatform? = null
    private var currentOnLogAccepted: (() -> Unit)? = null

    /**
     * Pure helper resolving the vertical Y-offset (in px from top of screen) for the floating
     * Offer Overlay card.
     *
     * - Defaults to a safe mid-lower zone (~48% of screen height), completely clear of
     *   DoorDash's top-right Decline button (top ~40–130dp) and bottom Accept bar (bottom ~160dp).
     * - Respects a user's saved drag offset from SharedPreferences while clamping it safely
     *   within `[minY, maxY]` so the card never gets lost off-screen or overlaps top Decline.
     */
    fun resolveOverlayYOffsetPx(
        savedYPx: Int?,
        screenHeightPx: Int,
        density: Float,
    ): Int {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safeScreenHeight = screenHeightPx.coerceAtLeast((480f * safeDensity).toInt())
        val minY = (160f * safeDensity).toInt()
        val maxY = (safeScreenHeight - (240f * safeDensity).toInt()).coerceAtLeast(minY)
        val defaultY = (safeScreenHeight * 0.48f).toInt()
        val candidate = savedYPx ?: defaultY
        return candidate.coerceIn(minY, maxY)
    }

    /**
     * Full width on phones. Wider screens (unfolded foldables, tablets) get a centered card, so the
     * rest of the gig app stays visible and tappable.
     */
    fun resolveOverlayWidthPx(screenWidthPx: Int, density: Float): Int {
        val maxWidthPx = (MAX_CARD_WIDTH_DP * density).toInt()
        return if (screenWidthPx > maxWidthPx) maxWidthPx else WindowManager.LayoutParams.MATCH_PARENT
    }

    private val autoDismissRunnable = Runnable {
        dismissInternal()
    }

    fun resolveTintStyle(tint: OverlayTint): OverlayTintStyle = when (tint) {
        // Same colors as `.rainbow-fill` and `.rainbow-border` in the web app. White text stays readable at a glance.
        OverlayTint.RAINBOW -> OverlayTintStyle(
            fillColorArgb = 0xFF1C1748.toInt(),
            borderColorArgb = 0xFFD79BFF.toInt(),
            badgeBgColorArgb = 0xFF5FE6FF.toInt(),
            badgeTextColorArgb = 0xFF090D16.toInt(),
            accentTextColorArgb = 0xFFFFFFFF.toInt(),
            gradientArgb = listOf(0xFFFF8FD0, 0xFFFFC9A3, 0xFFE4FF8F, 0xFF6DFFB8, 0xFF5FE6FF, 0xFF8C9BFF, 0xFFD79BFF, 0xFFFF8FD0)
                .map { it.toInt() },
            fillGradientArgb = listOf(0xFF3A1457, 0xFF1C1748, 0xFF0C3350).map { it.toInt() },
        )
        OverlayTint.GREEN -> OverlayTintStyle(
            fillColorArgb = 0xE80C291F.toInt(),
            borderColorArgb = 0xFF10B981.toInt(),
            badgeBgColorArgb = 0xFF10B981.toInt(),
            badgeTextColorArgb = 0xFF090D16.toInt(),
            accentTextColorArgb = 0xFF34D399.toInt(),
        )
        OverlayTint.YELLOW -> OverlayTintStyle(
            fillColorArgb = 0xE82D2109.toInt(),
            borderColorArgb = 0xFFF59E0B.toInt(),
            badgeBgColorArgb = 0xFFF59E0B.toInt(),
            badgeTextColorArgb = 0xFF090D16.toInt(),
            accentTextColorArgb = 0xFFFBBF24.toInt(),
        )
        OverlayTint.RED -> OverlayTintStyle(
            fillColorArgb = 0xE82F1016.toInt(),
            borderColorArgb = 0xFFEF4444.toInt(),
            badgeBgColorArgb = 0xFFEF4444.toInt(),
            badgeTextColorArgb = 0xFFF8FAFC.toInt(),
            accentTextColorArgb = 0xFFF87171.toInt(),
        )
    }

    /**
     * Resolves the safest window type:
     * 1. `TYPE_ACCESSIBILITY_OVERLAY` when invoked from an active [AccessibilityService].
     * 2. `TYPE_APPLICATION_OVERLAY` fallback when `SYSTEM_ALERT_WINDOW` is granted.
     * 3. `null` if neither is permitted (fails silently without throwing).
     */
    fun resolveWindowType(context: Context): Int? {
        if (context is AccessibilityService) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        val canDraw = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Settings.canDrawOverlays(context)
            } else {
                true
            }
        } catch (_: Exception) {
            false
        }
        return if (canDraw) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            null
        }
    }

    fun buildWindowLayoutParams(
        windowType: Int,
        topOffsetPx: Int,
        widthPx: Int = WindowManager.LayoutParams.MATCH_PARENT,
    ): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = topOffsetPx
        }
    }

    fun show(
        context: Context,
        platform: GigPlatform,
        state: OfferOverlayState,
        isShiftActive: Boolean,
        onLogAccepted: (() -> Unit)? = null,
    ): Boolean {
        if (!isShiftActive) {
            dismiss()
            return false
        }
        val windowType = resolveWindowType(context) ?: return false

        mainHandler.post {
            showInternal(context, windowType, platform, state, onLogAccepted)
        }
        return true
    }

    fun dismiss() {
        mainHandler.post {
            dismissInternal()
        }
    }

    fun dismissIfPlatform(platform: GigPlatform) {
        mainHandler.post {
            if (currentPlatform == platform) {
                dismissInternal()
            }
        }
    }

    private fun showInternal(
        context: Context,
        windowType: Int,
        platform: GigPlatform,
        state: OfferOverlayState,
        onLogAccepted: (() -> Unit)?,
    ) {
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            val existing = overlayView
            val updateAction = OfferOverlayMapper.resolveUpdateAction(
                currentlyVisible = existing != null,
                currentState = currentState,
                incomingState = state,
            )

            when (updateAction) {
                OverlayUpdateAction.NO_OP_KEEP_VISIBLE -> {
                    // Same offer already displayed with identical populated fields:
                    // never remove/re-add view or re-allocate drawables (eliminates countdown flash).
                    if (onLogAccepted != null) {
                        currentOnLogAccepted = onLogAccepted
                    }
                    return
                }
                OverlayUpdateAction.UPDATE_IN_PLACE -> {
                    if (existing != null) {
                        currentOnLogAccepted = onLogAccepted ?: currentOnLogAccepted
                        bindOverlayView(context, existing, state, isInitialBind = false)
                        currentFingerprint = state.fingerprint
                        currentStableOfferKey = state.stableOfferKey
                        currentState = state
                        return
                    }
                }
                OverlayUpdateAction.ADD_NEW -> {
                    // Genuine new offer key or no overlay attached yet
                }
            }

            dismissInternal()

            val inflater = LayoutInflater.from(context)
            val root = inflater.inflate(R.layout.overlay_offer_card, null)
            currentOnLogAccepted = onLogAccepted
            bindOverlayView(context, root, state, isInitialBind = true)

            val dm = context.resources.displayMetrics
            val savedYPx = ShiftStateStore.getOfferOverlayYOffsetPx(context)
            val topOffsetPx = resolveOverlayYOffsetPx(
                savedYPx = savedYPx,
                screenHeightPx = dm.heightPixels,
                density = dm.density,
            )
            val params = buildWindowLayoutParams(
                windowType = windowType,
                topOffsetPx = topOffsetPx,
                widthPx = resolveOverlayWidthPx(dm.widthPixels, dm.density),
            )

            OverlayScreenWatcher.ensureWatching(context)
            wm.addView(root, params)
            windowManager = wm
            overlayView = root
            currentLayoutParams = params
            currentFingerprint = state.fingerprint
            currentStableOfferKey = state.stableOfferKey
            currentState = state
            currentPlatform = platform
            rescheduleAutoDismiss(state.autoDismissMs)
        } catch (_: Exception) {
            // Never crash accessibility or notification services if window token/permission is unavailable.
            dismissInternal()
        }
    }

    private fun gradientBackground(colors: List<Int>, radiusPx: Float) =
        GradientDrawable(GradientDrawable.Orientation.TL_BR, colors.toIntArray()).apply {
            cornerRadius = radiusPx
        }

    private fun bindOverlayView(
        context: Context,
        root: View,
        state: OfferOverlayState,
        isInitialBind: Boolean = true,
    ) {
        val style = resolveTintStyle(state.tint)
        val density = context.resources.displayMetrics.density

        val cardContainer = root.findViewById<View>(R.id.overlayCardContainer)
        val badgeView = root.findViewById<TextView>(R.id.tvOverlayVerdictBadge)
        val platformMerchantView = root.findViewById<TextView>(R.id.tvOverlayPlatformMerchant)
        val payoutMilesView = root.findViewById<TextView>(R.id.tvOverlayPayoutMiles)
        val netPerHourView = root.findViewById<TextView>(R.id.tvOverlayNetPerHour)
        val perMileView = root.findViewById<TextView>(R.id.tvOverlayPerMileMetrics)
        val noteView = root.findViewById<TextView>(R.id.tvOverlayDoorstepNote)
        val logAcceptedBtn = root.findViewById<TextView?>(R.id.btnOverlayLogAccepted)

        if (isInitialBind || currentState?.tint != state.tint) {
            cardContainer.background = if (style.gradientArgb != null) {
                val border = (3f * density).toInt().coerceAtLeast(2)
                val fill = gradientBackground(style.fillGradientArgb, 13f * density)
                LayerDrawable(arrayOf(gradientBackground(style.gradientArgb, 16f * density), fill)).apply {
                    setLayerInset(1, border, border, border, border)
                }
            } else {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 16f * density
                    setColor(style.fillColorArgb)
                    setStroke((2f * density).toInt().coerceAtLeast(2), style.borderColorArgb)
                }
            }
            badgeView.setTextColor(style.badgeTextColorArgb)
            badgeView.background = style.gradientArgb?.let { gradientBackground(it, 8f * density) }
                ?: GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 8f * density
                    setColor(style.badgeBgColorArgb)
                }
            netPerHourView.setTextColor(style.accentTextColorArgb)
            logAcceptedBtn?.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0xFF10B981.toInt())
            }
        }

        if (isInitialBind) {
            val touchSlopPx = (10f * density).coerceAtLeast(10f)
            var downRawY = 0f
            var startParamY = 0
            var isDragging = false

            cardContainer.setOnTouchListener { _, event ->
                val params = currentLayoutParams
                val wm = windowManager
                val attachedRoot = overlayView
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawY = event.rawY
                        startParamY = params?.y ?: 0
                        isDragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dy = event.rawY - downRawY
                        if (!isDragging && abs(dy) >= touchSlopPx) {
                            isDragging = true
                        }
                        if (isDragging && params != null && wm != null && attachedRoot != null) {
                            val clampedY = resolveOverlayYOffsetPx(
                                savedYPx = startParamY + dy.toInt(),
                                screenHeightPx = context.resources.displayMetrics.heightPixels,
                                density = density,
                            )
                            if (clampedY != params.y) {
                                params.y = clampedY
                                try {
                                    wm.updateViewLayout(attachedRoot, params)
                                } catch (_: Exception) {
                                    // View may have detached mid-drag
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (isDragging) {
                            if (params != null) {
                                ShiftStateStore.setOfferOverlayYOffsetPx(context, params.y)
                            }
                            currentState?.let { rescheduleAutoDismiss(it.autoDismissMs) }
                        } else {
                            dismissInternal()
                        }
                        isDragging = false
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        isDragging = false
                        true
                    }
                    else -> false
                }
            }
            logAcceptedBtn?.setOnClickListener {
                val cb = currentOnLogAccepted
                dismissInternal()
                cb?.invoke()
            }
        }
        logAcceptedBtn?.visibility = if (currentOnLogAccepted != null) View.VISIBLE else View.GONE

        badgeView.text = state.verdictBadgeText
        platformMerchantView.text = if (!state.merchantText.isNullOrBlank()) {
            "${state.platformName} · ${state.merchantText}"
        } else {
            state.platformName
        }
        payoutMilesView.text = "${state.payoutText} · ${state.milesText}"
        netPerHourView.text = "${state.netPerHourText} net"
        perMileView.text = "Gross ${state.grossPerMileText} · Net ${state.netPerMileText}"

        if (!state.doorstepNoteText.isNullOrBlank()) {
            noteView.text = state.doorstepNoteText
            noteView.visibility = View.VISIBLE
        } else {
            noteView.visibility = View.GONE
        }
    }

    private fun rescheduleAutoDismiss(timeoutMs: Long) {
        mainHandler.removeCallbacks(autoDismissRunnable)
        mainHandler.postDelayed(autoDismissRunnable, timeoutMs)
    }

    /**
     * Temporarily hides or restores the active offer overlay window without dismissing its state,
     * used for one frame during user-initiated "Report Bug" screenshot capture so the underlying
     * gig app offer screen is completely visible.
     */
    fun setTemporarilyHidden(hidden: Boolean) {
        val applyVisibility = {
            overlayView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyVisibility()
        } else {
            mainHandler.post(applyVisibility)
        }
    }

    /** Refits the visible card after folding, unfolding, or rotating. Main thread only. */
    fun onScreenChanged(context: Context) {
        val view = overlayView ?: return
        val params = currentLayoutParams ?: return
        val dm = context.resources.displayMetrics
        params.width = resolveOverlayWidthPx(dm.widthPixels, dm.density)
        params.y = resolveOverlayYOffsetPx(
            savedYPx = ShiftStateStore.getOfferOverlayYOffsetPx(context),
            screenHeightPx = dm.heightPixels,
            density = dm.density,
        )
        try {
            windowManager?.updateViewLayout(view, params)
        } catch (_: Exception) {
            // View already detached
        }
    }

    private fun dismissInternal() {
        mainHandler.removeCallbacks(autoDismissRunnable)
        val view = overlayView
        val wm = windowManager
        overlayView = null
        windowManager = null
        currentLayoutParams = null
        currentFingerprint = null
        currentStableOfferKey = null
        currentState = null
        currentPlatform = null
        currentOnLogAccepted = null
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Exception) {
                // View already detached
            }
        }
    }
}
