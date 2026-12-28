package app.thegigcompanion.capture.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import app.thegigcompanion.android.data.GateCheckCopy
import app.thegigcompanion.android.data.NearbyGateCode
import app.thegigcompanion.android.data.SharedNote
import app.thegigcompanion.android.data.SharedNoteCopy
import app.thegigcompanion.android.location.PinApproachAlert
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.stackpilot.SharedStoreCopy
import app.thegigcompanion.capture.stackpilot.StackPilotCopy

/**
 * Compact, non-blocking floating overlay card shown over DoorDash / Google Maps when the driver
 * approaches a saved Doorstep Pin during an active shift.
 *
 * - Positioned cleanly in the upper-top banner zone (`Gravity.TOP | Gravity.CENTER_HORIZONTAL`),
 *   keeping DoorDash/Google Maps right-edge controls (35%–48%) and bottom offer sheets unobstructed.
 * - Uses `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL` (click-through outside card, tap card to dismiss).
 * - Reuses `TYPE_ACCESSIBILITY_OVERLAY` (or `SYSTEM_ALERT_WINDOW` fallback) — zero extra permissions.
 * - Auto-dismisses cleanly after [AUTO_DISMISS_MS] (10 seconds), or [GATE_CHECK_DISMISS_MS] for the
 *   gate check, which the driver reads while stopped at a keypad.
 */
object FloatingPinApproachOverlayManager {

    const val AUTO_DISMISS_MS = 10_000L
    const val GATE_CHECK_DISMISS_MS = 30_000L
    const val SHARED_NOTE_DISMISS_MS = 15_000L
    const val TOP_OFFSET_DP = 84f
    const val MAX_CARD_WIDTH_DP = 336f

    private const val TEXT_PRIMARY = 0xFFF8FAFC.toInt()
    private const val TEXT_ACCENT = 0xFF6EE7B7.toInt()
    private const val TEXT_MUTED = 0xFF94A3B8.toInt()

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private var windowManager: WindowManager? = null
    private var bannerView: View? = null

    private val autoDismissRunnable = Runnable {
        dismissInternal()
    }

    /**
     * Pure helper resolving the upper-top Y offset so the approach card stays below the status bar
     * and above DoorDash/Google Maps' right-edge compass/layers cluster (~35%–48% from top).
     */
    fun resolveTopOffsetPx(screenHeightPx: Int, density: Float): Int {
        val safeDensity = if (density.isFinite() && density > 0f) density else 1f
        val safeHeight = screenHeightPx.coerceAtLeast((480f * safeDensity).toInt())
        val minTop = (56f * safeDensity).toInt()
        val maxTop = (safeHeight * 0.22f).toInt().coerceAtLeast(minTop)
        return (TOP_OFFSET_DP * safeDensity).toInt().coerceIn(minTop, maxTop)
    }

    fun show(
        context: Context,
        alert: PinApproachAlert,
        isShiftActive: Boolean = ShiftStateStore.read(context).isActive,
        ttsWillSpeak: Boolean = false,
    ): Boolean {
        if (!isShiftActive) {
            dismiss()
            return false
        }
        return showCard(context, AUTO_DISMISS_MS) { host, density ->
            buildApproachBannerView(host, alert, ttsWillSpeak, density)
        }
    }

    /** The driver's own saved gate codes near a stop whose order shows none. */
    fun showGateCheck(context: Context, codes: List<NearbyGateCode>): Boolean =
        showCard(context, GATE_CHECK_DISMISS_MS) { host, density ->
            buildLinesView(host, GateCheckCopy.BADGE, density) { addLine ->
                addLine(GateCheckCopy.TITLE, 15f, TEXT_PRIMARY)
                codes.forEach { addLine(GateCheckCopy.line(it), 18f, TEXT_ACCENT) }
                addLine(GateCheckCopy.NONE_ON_ORDER, 12f, TEXT_MUTED)
            }
        }

    /** A stop order suggestion, or the reminder to open the task menu. */
    fun showStackPilot(context: Context, title: String, details: List<String>, dismissAfterMs: Long): Boolean =
        showCard(context, dismissAfterMs) { host, density ->
            buildLinesView(host, StackPilotCopy.BADGE, density) { addLine ->
                addLine(title, 15f, TEXT_PRIMARY)
                details.forEach { addLine(it, 13f, TEXT_ACCENT) }
            }
        }

    /** The store the driver just reached is usually slow at this time. */
    fun showBusyStore(context: Context, text: String, dismissAfterMs: Long): Boolean =
        showCard(context, dismissAfterMs) { host, density ->
            buildLinesView(host, SharedStoreCopy.BADGE, density) { addLine -> addLine(text, 15f, TEXT_PRIMARY) }
        }

    /** What other drivers shared about the address the driver is delivering to. */
    fun showSharedNotes(context: Context, notes: List<SharedNote>): Boolean =
        showCard(context, SHARED_NOTE_DISMISS_MS) { host, density ->
            buildLinesView(host, SharedNoteCopy.BADGE, density) { addLine ->
                notes.take(2).forEach { addLine(SharedNoteCopy.line(it), 15f, TEXT_PRIMARY) }
            }
        }

    fun isShowing(): Boolean = bannerView != null

    private fun showCard(context: Context, dismissAfterMs: Long, build: (Context, Float) -> View): Boolean {
        val (hostContext, windowType) =
            FloatingQuickMenuManager.resolveHostContextAndWindowType(context) ?: return false

        if (Looper.myLooper() == Looper.getMainLooper()) {
            showInternal(hostContext, windowType, dismissAfterMs, build)
        } else {
            mainHandler.post {
                showInternal(hostContext, windowType, dismissAfterMs, build)
            }
        }
        return true
    }

    fun dismiss() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissInternal()
        } else {
            mainHandler.post { dismissInternal() }
        }
    }

    fun setTemporarilyHidden(hidden: Boolean) {
        val apply = {
            bannerView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            apply()
        } else {
            mainHandler.post(apply)
        }
    }

    private fun showInternal(
        context: Context,
        windowType: Int,
        dismissAfterMs: Long,
        build: (Context, Float) -> View,
    ) {
        dismissInternal()
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            val dm = context.resources.displayMetrics
            val density = dm.density

            val card = build(context, density)
            val widthPx = resolveCardWidthPx(dm.widthPixels, density)

            val params = WindowManager.LayoutParams(
                widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                OverlayFocusPolicy.NON_FOCUSABLE_OVERLAY_FLAGS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = resolveTopOffsetPx(dm.heightPixels, density)
            }

            OverlayScreenWatcher.ensureWatching(context)
            wm.addView(card, params)
            windowManager = wm
            bannerView = card
            mainHandler.removeCallbacks(autoDismissRunnable)
            mainHandler.postDelayed(autoDismissRunnable, dismissAfterMs)
        } catch (_: Exception) {
            dismissInternal()
        }
    }

    private fun resolveCardWidthPx(screenWidthPx: Int, density: Float): Int =
        (screenWidthPx * 0.84f).toInt().coerceAtMost((MAX_CARD_WIDTH_DP * density).toInt())

    /** Refits the visible card after folding, unfolding, or rotating. Main thread only. */
    fun onScreenChanged(context: Context) {
        val view = bannerView ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        val dm = context.resources.displayMetrics
        params.width = resolveCardWidthPx(dm.widthPixels, dm.density)
        params.y = resolveTopOffsetPx(dm.heightPixels, dm.density)
        try {
            windowManager?.updateViewLayout(view, params)
        } catch (_: Exception) {
            // View already detached
        }
    }

    private fun buildLinesView(
        context: Context,
        badge: String,
        density: Float,
        fill: (addLine: (String, Float, Int) -> Unit) -> Unit,
    ): View {
        fun dp(value: Float) = (value * density).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(11f), dp(14f), dp(11f))
            background = GradientDrawable().apply {
                cornerRadius = 16f * density
                setColor(0xF5090D16.toInt())
                setStroke(dp(2f).coerceAtLeast(2), 0xFF10B981.toInt())
            }
            elevation = 12f * density
            setOnClickListener { dismissInternal() }
        }
        fun addLine(value: String, size: Float, color: Int) = root.addView(
            TextView(context).apply {
                text = value
                textSize = size
                if (color != TEXT_MUTED) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(color)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2f), 0, dp(2f))
            },
        )
        addLine("$badge · Tap to dismiss", 10f, 0xFF34D399.toInt())
        fill(::addLine)
        return root
    }

    private fun buildApproachBannerView(
        context: Context,
        alert: PinApproachAlert,
        ttsWillSpeak: Boolean,
        density: Float,
    ): View {
        val padH = (14f * density).toInt()
        val padV = (11f * density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor(0xF5090D16.toInt())
                setStroke((2f * density).toInt().coerceAtLeast(2), 0xFF10B981.toInt())
            }
            elevation = 12f * density
            setOnClickListener { dismissInternal() }
        }

        // Top row: PIN AHEAD badge + distance pill + dismiss hint
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val badgeTv = TextView(context).apply {
            text = if (ttsWillSpeak) "PIN AHEAD · VOICE" else "PIN AHEAD"
            textSize = 10f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF090D16.toInt())
            setPadding((7f * density).toInt(), (2f * density).toInt(), (7f * density).toInt(), (2f * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 6f * density
                setColor(0xFF10B981.toInt())
            }
        }
        headerRow.addView(badgeTv)

        val distTv = TextView(context).apply {
            text = alert.distanceLabel
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF34D399.toInt())
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginStart = (8f * density).toInt() }
        }
        headerRow.addView(distTv)

        val closeHintTv = TextView(context).apply {
            text = "Tap to dismiss"
            textSize = 10f
            setTextColor(0xFF94A3B8.toInt())
        }
        headerRow.addView(closeHintTv)
        root.addView(headerRow)

        val titleTv = TextView(context).apply {
            text = alert.safeTitle
            textSize = 14f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFF8FAFC.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (5f * density).toInt() }
        }
        root.addView(titleTv)

        if (!alert.safePrivateNote.isNullOrBlank()) {
            val privateTv = TextView(context).apply {
                text = "Private: ${alert.safePrivateNote}"
                textSize = 13f
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(0xFF6EE7B7.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (4f * density).toInt() }
            }
            root.addView(privateTv)
        }

        if (!alert.safeSharedTip.isNullOrBlank()) {
            val sharedTv = TextView(context).apply {
                text = "Tip: ${alert.safeSharedTip}"
                textSize = 12.5f
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(0xFFFDE68A.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (3f * density).toInt() }
            }
            root.addView(sharedTv)
        } else if (alert.safePrivateNote.isNullOrBlank() && !alert.safeNote.isNullOrBlank()) {
            val noteTv = TextView(context).apply {
                text = alert.safeNote
                textSize = 13f
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(0xFFFDE68A.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (3f * density).toInt() }
            }
            root.addView(noteTv)
        }

        return root
    }

    private fun dismissInternal() {
        mainHandler.removeCallbacks(autoDismissRunnable)
        val view = bannerView
        val wm = windowManager
        bannerView = null
        windowManager = null
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Exception) {
                // Already detached
            }
        }
    }
}
