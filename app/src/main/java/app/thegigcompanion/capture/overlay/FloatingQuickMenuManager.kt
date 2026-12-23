package app.thegigcompanion.capture.overlay

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.thegigcompanion.android.R
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.twa.GigCompanionBridge
import java.util.Locale
import kotlin.math.abs

/**
 * Floating GigCompanion icon with a compact expandable quick-action popover menu.
 *
 * Strictly gated on `isShiftActive == true`, read-only (zero gestures or auto-tapping),
 * and collapses cleanly back to the icon on any tap outside the menu.
 */
object FloatingQuickMenuManager {

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private var windowManager: WindowManager? = null
    private var activeContext: Context? = null
    private var activeWindowType: Int? = null

    private var iconView: View? = null
    private var iconParams: WindowManager.LayoutParams? = null
    private var scrimView: View? = null
    private var menuView: View? = null
    private var statusTimerTextView: TextView? = null
    private var statusHourlyTextView: TextView? = null
    private var cashTipTrayView: View? = null
    private var isMenuExpanded = false

    private val liveStatusTickRunnable = object : Runnable {
        override fun run() {
            if (!isMenuExpanded) return
            val ctx = activeContext ?: return
            val snapshot = ShiftStateStore.read(ctx)
            if (!snapshot.isActive) {
                dismissInternal()
                return
            }
            updateStatusPillViews(snapshot)
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    fun isShowing(): Boolean = iconView != null

    fun show(context: Context, isShiftActive: Boolean = ShiftStateStore.read(context).isActive): Boolean {
        if (!isShiftActive) {
            dismiss()
            return false
        }
        val windowType = FloatingOfferOverlayManager.resolveWindowType(context) ?: return false
        mainHandler.post {
            showIconInternal(context, windowType)
        }
        return true
    }

    fun dismiss() {
        mainHandler.post {
            dismissInternal()
        }
    }

    fun collapseMenu() {
        mainHandler.post {
            collapseMenuInternal()
        }
    }

    private fun showIconInternal(context: Context, windowType: Int) {
        if (iconView != null) {
            if (isMenuExpanded) {
                updateStatusPillViews(ShiftStateStore.read(context))
            }
            return
        }
        try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            val density = context.resources.displayMetrics.density
            val sizePx = (52f * density).toInt()

            val bubble = buildFloatingIconBubble(context, density)
            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = (12f * density).toInt()
                y = (180f * density).toInt()
            }

            attachDragAndTapHandler(bubble, params, wm, density)
            wm.addView(bubble, params)

            windowManager = wm
            activeContext = context
            activeWindowType = windowType
            iconView = bubble
            iconParams = params
        } catch (_: Exception) {
            dismissInternal()
        }
    }

    private fun buildFloatingIconBubble(context: Context, density: Float): View {
        val container = FrameLayout(context).apply {
            contentDescription = "GigCompanion quick actions"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2090D16.toInt())
                setStroke((2f * density).toInt().coerceAtLeast(2), 0xFF10B981.toInt())
            }
            elevation = 8f * density
        }

        val iconImg = ImageView(context).apply {
            setImageResource(R.mipmap.ic_launcher_round)
            scaleType = ImageView.ScaleType.CENTER_CROP
            val pad = (6f * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        container.addView(
            iconImg,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        val liveDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF10B981.toInt())
                setStroke((1.5f * density).toInt().coerceAtLeast(1), 0xFF090D16.toInt())
            }
        }
        val dotSize = (11f * density).toInt()
        container.addView(
            liveDot,
            FrameLayout.LayoutParams(dotSize, dotSize, Gravity.TOP or Gravity.END).apply {
                topMargin = (3f * density).toInt()
                marginEnd = (3f * density).toInt()
            },
        )
        return container
    }

    private fun attachDragAndTapHandler(
        view: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager,
        density: Float,
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var initialX = 0
        var initialY = 0
        var moved = false
        val touchSlopPx = 10f * density

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    initialX = params.x
                    initialY = params.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > touchSlopPx || abs(dy) > touchSlopPx) {
                        moved = true
                        // Gravity.END means x is offset from right edge
                        params.x = (initialX - dx.toInt()).coerceAtLeast(0)
                        params.y = (initialY + dy.toInt()).coerceAtLeast((36f * density).toInt())
                        try {
                            wm.updateViewLayout(view, params)
                        } catch (_: Exception) {
                            // Ignore detached view
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        toggleMenuInternal()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun toggleMenuInternal() {
        if (isMenuExpanded) {
            collapseMenuInternal()
        } else {
            expandMenuInternal()
        }
    }

    private fun expandMenuInternal() {
        val ctx = activeContext ?: return
        val wm = windowManager ?: return
        val windowType = activeWindowType ?: return
        val snapshot = ShiftStateStore.read(ctx)
        if (!snapshot.isActive) {
            dismissInternal()
            return
        }

        collapseMenuInternal()

        try {
            val density = ctx.resources.displayMetrics.density

            // Full-screen transparent tap-outside scrim that collapses back to icon
            val scrim = View(ctx).apply {
                setBackgroundColor(0x33000000)
                setOnClickListener { collapseMenuInternal() }
            }
            val scrimParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            )
            wm.addView(scrim, scrimParams)
            scrimView = scrim

            val menuCard = buildPopoverMenuCard(ctx, snapshot, density)
            val widthPx = (288f * density).toInt()
            val menuParams = WindowManager.LayoutParams(
                widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = (12f * density).toInt()
                val iconY = iconParams?.y ?: (180f * density).toInt()
                y = (iconY + (58f * density).toInt()).coerceAtMost(
                    (ctx.resources.displayMetrics.heightPixels * 0.42f).toInt(),
                )
            }
            menuCard.setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    collapseMenuInternal()
                    true
                } else {
                    false
                }
            }

            wm.addView(menuCard, menuParams)
            menuView = menuCard
            isMenuExpanded = true
            updateStatusPillViews(snapshot)
            mainHandler.removeCallbacks(liveStatusTickRunnable)
            mainHandler.postDelayed(liveStatusTickRunnable, 1_000L)
        } catch (_: Exception) {
            collapseMenuInternal()
        }
    }

    private fun buildPopoverMenuCard(
        context: Context,
        snapshot: app.thegigcompanion.android.location.ShiftSnapshot,
        density: Float,
    ): View {
        val pad = (12f * density).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(0xF5090D16.toInt())
                setStroke((1.5f * density).toInt().coerceAtLeast(2), 0xFF243049.toInt())
            }
            elevation = 12f * density
        }

        // 1. Live Status Pill (Shift Timer + $/hr + Miles)
        val statusPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10f * density).toInt(), (8f * density).toInt(), (10f * density).toInt(), (8f * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF131A29.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0x5510B981)
            }
        }

        val timerTv = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF34D399.toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val hourlyTv = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFFF8FAFC.toInt())
        }
        statusTimerTextView = timerTv
        statusHourlyTextView = hourlyTv
        statusPill.addView(timerTv)
        statusPill.addView(hourlyTv)
        root.addView(statusPill)

        // 2. Primary Shortcut Action Grid (2 columns)
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8f * density).toInt() }
        }
        row1.addView(
            buildActionButton(context, "Pin Spot", 0xFF10B981.toInt(), density, marginEndDp = 6) {
                handlePinThisSpot(context)
            },
        )
        row1.addView(
            buildActionButton(context, "Snap Receipt", 0xFF38BDF8.toInt(), density, marginEndDp = 0) {
                collapseMenuInternal()
                GigCompanionBridge.openTwa(
                    context = context,
                    uri = Uri.parse("${GigCompanionBridge.PWA_APP_URL}?tab=tax"),
                    quickAction = "snap_receipt",
                )
            },
        )
        root.addView(row1)

        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6f * density).toInt() }
        }
        row2.addView(
            buildActionButton(context, "Quick Note", 0xFFA78BFA.toInt(), density, marginEndDp = 6) {
                collapseMenuInternal()
                launchQuickDialog(context, QuickActionDialogActivity.MODE_QUICK_NOTE)
            },
        )
        row2.addView(
            buildActionButton(context, "+ Cash Tip", 0xFFF59E0B.toInt(), density, marginEndDp = 0) {
                toggleCashTipTray()
            },
        )
        root.addView(row2)

        // Expandable Inline Cash Tip Quick Tray (+$2 / +$5 / +$10 / +$20 / Custom)
        val tipTray = buildCashTipTray(context, density).apply {
            visibility = View.GONE
        }
        cashTipTrayView = tipTray
        root.addView(tipTray)

        // End / Pause Shift CTA
        val endBtn = TextView(context).apply {
            text = "End / Pause Shift"
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFFCA5A5.toInt())
            minHeight = (44f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0x33EF4444)
                setStroke((1f * density).toInt().coerceAtLeast(1), 0x88EF4444.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8f * density).toInt() }
            setOnClickListener {
                ShiftLocationService.stop(context)
                Toast.makeText(context, "Shift ended", Toast.LENGTH_SHORT).show()
                dismissInternal()
            }
        }
        root.addView(endBtn)

        // 3. Multi-App Jump Strip (Read-Only App Switching)
        val jumpHeader = TextView(context).apply {
            text = "SWITCH APP"
            textSize = 10f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF94A3B8.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = (10f * density).toInt()
                bottomMargin = (4f * density).toInt()
            }
        }
        root.addView(jumpHeader)

        val appRowTop = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val appRowBottom = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (5f * density).toInt() }
        }

        MultiAppLauncher.DEFAULT_OPTIONS.forEachIndexed { idx, opt ->
            val chip = buildAppJumpChip(context, opt, density)
            if (idx < 3) {
                appRowTop.addView(chip)
            } else {
                appRowBottom.addView(chip)
            }
        }
        root.addView(appRowTop)
        root.addView(appRowBottom)

        return root
    }

    private fun buildActionButton(
        context: Context,
        label: String,
        accentArgb: Int,
        density: Float,
        marginEndDp: Int,
        onClick: () -> Unit,
    ): View {
        return TextView(context).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFF8FAFC.toInt())
            minHeight = (48f * density).toInt()
            setPadding((8f * density).toInt(), (6f * density).toInt(), (8f * density).toInt(), (6f * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF131A29.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), accentArgb)
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply {
                marginEnd = (marginEndDp * density).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildCashTipTray(context: Context, density: Float): View {
        val tray = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6f * density).toInt() }
        }
        for (amt in QuickActionMenuModel.QUICK_CASH_TIP_AMOUNTS) {
            val chip = TextView(context).apply {
                text = QuickActionMenuModel.formatCashTipChip(amt)
                textSize = 11f
                gravity = Gravity.CENTER
                typeface = Typeface.MONOSPACE
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFFFBBF24.toInt())
                minHeight = (40f * density).toInt()
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 10f * density
                    setColor(0x22F59E0B)
                    setStroke((1f * density).toInt().coerceAtLeast(1), 0x88F59E0B.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { marginEnd = (4f * density).toInt() }
                setOnClickListener {
                    val updated = ShiftStateStore.recordCashTip(context, amt)
                    updateStatusPillViews(updated)
                    Toast.makeText(
                        context,
                        String.format(Locale.US, "Added +$%.2f cash tip", amt),
                        Toast.LENGTH_SHORT,
                    ).show()
                    collapseMenuInternal()
                }
            }
            tray.addView(chip)
        }
        val customChip = TextView(context).apply {
            text = "Other"
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFF8FAFC.toInt())
            minHeight = (40f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0xFF1E293B.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0xFF334155.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setOnClickListener {
                collapseMenuInternal()
                launchQuickDialog(context, QuickActionDialogActivity.MODE_CASH_TIP)
            }
        }
        tray.addView(customChip)
        return tray
    }

    private fun buildAppJumpChip(
        context: Context,
        option: MultiAppJumpOption,
        density: Float,
    ): View {
        return TextView(context).apply {
            text = option.shortLabel
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFE2E8F0.toInt())
            minHeight = (40f * density).toInt()
            setPadding((6f * density).toInt(), (4f * density).toInt(), (6f * density).toInt(), (4f * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0xFF131A29.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), option.accentColorArgb)
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply {
                marginEnd = (4f * density).toInt()
            }
            setOnClickListener {
                collapseMenuInternal()
                val launched = MultiAppLauncher.launchApp(context, option.platform)
                if (!launched) {
                    Toast.makeText(
                        context,
                        "${option.platform.displayName} is not installed",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun toggleCashTipTray() {
        val tray = cashTipTrayView ?: return
        tray.visibility = if (tray.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun handlePinThisSpot(context: Context) {
        val snapshot = ShiftStateStore.read(context)
        val hasRecentFix = snapshot.lastLat != null &&
            snapshot.lastLng != null &&
            (System.currentTimeMillis() - snapshot.lastFixAtMs) <= 120_000L &&
            DoorstepPinStore.isValidCoordinate(snapshot.lastLat, snapshot.lastLng)

        if (hasRecentFix) {
            DoorstepPinStore.upsertPin(
                context = context,
                lat = snapshot.lastLat!!,
                lng = snapshot.lastLng!!,
                platform = snapshot.platform,
            )
            Toast.makeText(context, "Spot pinned!", Toast.LENGTH_SHORT).show()
            collapseMenuInternal()
            return
        }

        NativeLocationHelper.fetchFreshOrCachedFix(context) { fix ->
            if (fix != null && DoorstepPinStore.isValidCoordinate(fix.lat, fix.lng)) {
                DoorstepPinStore.upsertPin(
                    context = context,
                    lat = fix.lat,
                    lng = fix.lng,
                    platform = snapshot.platform,
                )
                Toast.makeText(context, "Spot pinned!", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "GPS unavailable right now", Toast.LENGTH_SHORT).show()
            }
            collapseMenuInternal()
        }
    }

    private fun launchQuickDialog(context: Context, mode: String) {
        val intent = Intent(context, QuickActionDialogActivity::class.java).apply {
            putExtra(QuickActionDialogActivity.EXTRA_MODE, mode)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(context, "Unable to open quick input", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateStatusPillViews(snapshot: app.thegigcompanion.android.location.ShiftSnapshot) {
        val model = QuickActionMenuModel.buildStatusPill(snapshot)
        statusTimerTextView?.text = "● ${model.timerText}"
        statusHourlyTextView?.text = "${model.hourlyText} · ${model.milesText}"
    }

    private fun collapseMenuInternal() {
        mainHandler.removeCallbacks(liveStatusTickRunnable)
        isMenuExpanded = false
        statusTimerTextView = null
        statusHourlyTextView = null
        cashTipTrayView = null

        val wm = windowManager
        val menu = menuView
        val scrim = scrimView
        menuView = null
        scrimView = null

        if (wm != null) {
            if (menu != null) {
                try {
                    wm.removeViewImmediate(menu)
                } catch (_: Exception) {
                    // Already detached
                }
            }
            if (scrim != null) {
                try {
                    wm.removeViewImmediate(scrim)
                } catch (_: Exception) {
                    // Already detached
                }
            }
        }
    }

    private fun dismissInternal() {
        collapseMenuInternal()
        val wm = windowManager
        val icon = iconView
        iconView = null
        iconParams = null
        windowManager = null
        activeContext = null
        activeWindowType = null
        if (wm != null && icon != null) {
            try {
                wm.removeViewImmediate(icon)
            } catch (_: Exception) {
                // Already detached
            }
        }
    }
}
