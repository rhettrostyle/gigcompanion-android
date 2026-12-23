package app.thegigcompanion.capture.overlay

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import app.thegigcompanion.android.R
import app.thegigcompanion.capture.GigPlatform

/**
 * Styling palette for translucent stoplight card wash and border stroke.
 */
data class OverlayTintStyle(
    val fillColorArgb: Int,
    val borderColorArgb: Int,
    val badgeBgColorArgb: Int,
    val badgeTextColorArgb: Int,
    val accentTextColorArgb: Int,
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

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var currentFingerprint: String? = null
    private var currentStableOfferKey: String? = null
    private var currentState: OfferOverlayState? = null
    private var currentPlatform: GigPlatform? = null
    private var currentOnLogAccepted: (() -> Unit)? = null

    private val autoDismissRunnable = Runnable {
        dismissInternal()
    }

    fun resolveTintStyle(tint: OverlayTint): OverlayTintStyle = when (tint) {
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
        val canDraw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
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
    ): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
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

            val density = context.resources.displayMetrics.density
            val topOffsetPx = (44f * density).toInt()
            val params = buildWindowLayoutParams(windowType = windowType, topOffsetPx = topOffsetPx)

            wm.addView(root, params)
            windowManager = wm
            overlayView = root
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
            cardContainer.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor(style.fillColorArgb)
                setStroke((2f * density).toInt().coerceAtLeast(2), style.borderColorArgb)
            }
            badgeView.setTextColor(style.badgeTextColorArgb)
            badgeView.background = GradientDrawable().apply {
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
            cardContainer.setOnClickListener {
                dismissInternal()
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

    private fun dismissInternal() {
        mainHandler.removeCallbacks(autoDismissRunnable)
        val view = overlayView
        val wm = windowManager
        overlayView = null
        windowManager = null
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
