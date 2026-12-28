package app.thegigcompanion.capture.overlay

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.thegigcompanion.android.auto.AutoCompanionHelper
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.auto.TripContent
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.SavedGateCodes
import app.thegigcompanion.android.data.SharedNoteCopy
import app.thegigcompanion.android.data.SharedNotes
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.ActiveTripStore
import app.thegigcompanion.capture.GigPlatform
import kotlin.math.abs

/**
 * Info card over Google Maps during a shift: the current stop and notes, or the dash so far.
 * [FloatingQuickMenuManager] drives it from its open-app check, so it shows only over Google Maps and
 * uses the same overlay permission. Main thread only.
 */
object FloatingMapsCardManager {
    private const val TOUCH_SETTLE_MS = 1_000L
    private const val EMERALD = 0xFF10B981.toInt()
    private const val SURFACE = 0xFF131A29.toInt()

    private var windowManager: WindowManager? = null
    private var cardView: FrameLayout? = null
    private var cardParams: WindowManager.LayoutParams? = null
    private var shown: Triple<MapsCardModel, Boolean, Int>? = null
    private var hiddenStopKey: String? = null
    private var lastTouchAtMs = 0L

    /** While a finger is on the card, Android reports GigCompanion as the open app. */
    fun isBeingTouched(): Boolean =
        lastTouchAtMs > 0L && SystemClock.uptimeMillis() - lastTouchAtMs < TOUCH_SETTLE_MS

    fun isHiddenByDriver(): Boolean = hiddenStopKey != null

    /** The next open-app check draws it again. */
    fun unhide() {
        hiddenStopKey = null
    }

    fun update(context: Context, windowType: Int, foregroundPackage: String?) {
        when (MapsCardPolicy.visibilityFor(foregroundPackage)) {
            MapsCardVisibility.HIDE -> dismiss()
            MapsCardVisibility.KEEP -> Unit
            MapsCardVisibility.SHOW -> render(context, windowType)
        }
    }

    fun setTemporarilyHidden(hidden: Boolean) {
        cardView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    fun dismiss() {
        val view = cardView
        val wm = windowManager
        cardView = null
        cardParams = null
        windowManager = null
        shown = null
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Exception) {
                // Already detached
            }
        }
    }

    private fun render(context: Context, windowType: Int) {
        val snapshot = ShiftStateStore.read(context)
        if (!snapshot.isActive || !ShiftStateStore.isMapsCardEnabled(context)) {
            hiddenStopKey = null
            dismiss()
            return
        }
        val trip = ActiveTripStore.current()
        val pins = if (trip == null) emptyList() else DoorstepPinStore.readSavedPins(context)
        val model = MapsCardContent.build(
            snapshot = snapshot,
            trip = trip,
            pin = TripContent.matchingPin(trip, pins),
            lastGigApp = ShiftStateStore.getRecentGigAppPackages(context)
                .firstNotNullOfOrNull { GigPlatform.fromPackage(it) },
            nowMs = System.currentTimeMillis(),
            nearbyGateCodes = SavedGateCodes.near(trip, pins, snapshot.lastLat, snapshot.lastLng),
            sharedNotes = SharedNotes.forTrip(context, trip, snapshot.lastLat, snapshot.lastLng, System.currentTimeMillis()),
        )
        if (model.stopKey == hiddenStopKey) {
            dismiss()
            return
        }
        hiddenStopKey = null

        val dm = context.resources.displayMetrics
        val expanded = ShiftStateStore.isMapsCardExpanded(context)
        val next = Triple(model, expanded, dm.widthPixels)
        if (next == shown && cardView != null) return
        try {
            val content = buildContent(context, windowType, model, expanded, dm.density)
            val width = MapsCardPolicy.widthPx(dm.widthPixels, dm.density)
            content.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val bottom = MapsCardPolicy.bottomPx(
                ShiftStateStore.getMapsCardBottomPx(context),
                content.measuredHeight,
                dm.heightPixels,
                dm.density,
            )
            val existing = cardView
            if (existing != null) {
                existing.removeAllViews()
                existing.addView(content)
                val params = cardParams ?: return
                params.width = width
                params.y = bottom
                windowManager?.updateViewLayout(existing, params)
            } else {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
                val card = TouchTrackingFrame(context).apply { addView(content) }
                val params = WindowManager.LayoutParams(
                    width,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    windowType,
                    OverlayFocusPolicy.NON_FOCUSABLE_OVERLAY_FLAGS,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.START
                    x = MapsCardPolicy.edgePx(dm.density)
                    y = bottom
                }
                wm.addView(card, params)
                windowManager = wm
                cardView = card
                cardParams = params
            }
            shown = next
        } catch (_: Exception) {
            dismiss()
        }
    }

    private fun buildContent(
        context: Context,
        windowType: Int,
        model: MapsCardModel,
        expanded: Boolean,
        density: Float,
    ): View {
        fun dp(value: Float) = (value * density).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(4f), dp(12f), dp(if (expanded) 12f else 6f))
            background = GradientDrawable().apply {
                cornerRadius = 16f * density
                setColor(0xF5090D16.toInt())
                setStroke(dp(1.5f).coerceAtLeast(2), EMERALD)
            }
        }

        fun addLine(value: String?, size: Float, color: Int, bold: Boolean, lines: Int, parent: LinearLayout = root) {
            if (value.isNullOrBlank()) return
            parent.addView(
                TextView(context).apply {
                    text = value
                    textSize = size
                    setTextColor(color)
                    if (bold) setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                    maxLines = lines
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2f), 0, dp(2f))
                },
            )
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48f)
        }
        val headerText = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        addLine(model.title, 15f, 0xFFF8FAFC.toInt(), bold = true, lines = if (expanded) 2 else 1, parent = headerText)
        addLine(model.summary, 13f, 0xFF34D399.toInt(), bold = true, lines = if (expanded) 2 else 1, parent = headerText)
        header.addView(headerText)
        header.addView(
            TextView(context).apply {
                text = if (expanded) "▾" else "▴"
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(0xFF94A3B8.toInt())
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                minWidth = dp(32f)
            },
        )
        header.contentDescription =
            "${model.title}. ${model.summary}. " + if (expanded) MapsCardCopy.LESS else MapsCardCopy.MORE
        header.setOnClickListener {
            ShiftStateStore.setMapsCardExpanded(context, !expanded)
            render(context, windowType)
        }
        attachDrag(context, header, density)
        root.addView(header)
        val sharedNotes = model.sharedNotes.takeIf { it.isNotEmpty() }?.let { SharedNoteCopy.summary(it) }
        if (!expanded) {
            // The gate code is what drivers need at the door, so it never takes a tap to see.
            addLine(model.notes, 12.5f, 0xFFFDE68A.toInt(), bold = false, lines = 1)
            addLine(sharedNotes, 12.5f, 0xFFFDE68A.toInt(), bold = true, lines = 2)
            addLine(model.gateCheck, 12.5f, 0xFF6EE7B7.toInt(), bold = true, lines = 2)
            return root
        }

        addLine(model.notes, 13f, 0xFFFDE68A.toInt(), bold = true, lines = 4)
        addLine(sharedNotes, 13f, 0xFFFDE68A.toInt(), bold = true, lines = 4)
        addLine(model.gateCheck, 13f, 0xFF6EE7B7.toInt(), bold = true, lines = 4)
        addLine(model.pinNote, 13f, 0xFF6EE7B7.toInt(), bold = false, lines = 3)
        addLine(model.dash, 13f, 0xFFCBD5E1.toInt(), bold = false, lines = 1)

        val buttons = buildList {
            model.spokenNotes?.let { notes ->
                add(MapsCardCopy.READ_NOTES to {
                    if (!CarTtsManager.speak(context, notes, ignoreUserToggle = true)) {
                        toast(context, MapsCardCopy.CANNOT_READ_TOAST)
                    }
                })
            }
            model.gateCode?.let { code -> add(MapsCardCopy.COPY_GATE_CODE to { copyGateCode(context, code) }) }
            model.sharedNotes.firstOrNull()?.let { note ->
                add(SharedNoteCopy.GO_TO_SPOT to {
                    AutoCompanionHelper.launchPhoneGoogleMapsNavigation(context, note.lat, note.lng)
                    Unit
                })
                add(SharedNoteCopy.REPORT to {
                    SharedNotes.report(context, model.sharedNotes)
                    toast(context, SharedNoteCopy.REPORTED)
                    render(context, windowType)
                })
            }
            add(MapsCardCopy.PIN_SPOT to { FloatingQuickMenuManager.pinThisSpot(context) })
            model.backTo?.let { app ->
                add(MapsCardCopy.backTo(app.displayName) to {
                    if (!MultiAppLauncher.launchApp(context, app)) {
                        toast(context, MapsCardCopy.appMissing(app.displayName))
                    }
                })
            }
            add(MapsCardCopy.HIDE to {
                hiddenStopKey = model.stopKey
                dismiss()
                toast(context, MapsCardCopy.HIDDEN_TOAST)
            })
        }
        buttons.chunked(2).forEach { pair ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6f), 0, 0)
            }
            pair.forEachIndexed { index, (label, action) ->
                row.addView(
                    TextView(context).apply {
                        text = label
                        textSize = 12f
                        gravity = Gravity.CENTER
                        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                        setTextColor(0xFFF8FAFC.toInt())
                        minHeight = dp(48f)
                        setPadding(dp(6f), dp(4f), dp(6f), dp(4f))
                        background = GradientDrawable().apply {
                            cornerRadius = 12f * density
                            setColor(SURFACE)
                            setStroke(dp(1f).coerceAtLeast(1), if (label == MapsCardCopy.HIDE) 0xFF475569.toInt() else EMERALD)
                        }
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                            .apply { if (index > 0) marginStart = dp(6f) }
                        setOnClickListener { action() }
                    },
                )
            }
            root.addView(row)
        }
        return root
    }

    /** Drag the top of the card up or down; a tap still opens and closes it. */
    @SuppressLint("ClickableViewAccessibility") // Taps go through performClick
    private fun attachDrag(context: Context, header: View, density: Float) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downY = 0f
        var startBottom = 0
        var dragging = false
        header.setOnTouchListener { view, event ->
            val card = cardView
            val params = cardParams
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    startBottom = params?.y ?: 0
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = downY - event.rawY
                    if (abs(moved) > slop) dragging = true
                    if (dragging && card != null && params != null) {
                        params.y = MapsCardPolicy.bottomPx(
                            startBottom + moved.toInt(),
                            card.height,
                            context.resources.displayMetrics.heightPixels,
                            density,
                        )
                        try {
                            windowManager?.updateViewLayout(card, params)
                        } catch (_: Exception) {
                            // Detached while dragging
                        }
                    }
                }
                MotionEvent.ACTION_UP ->
                    if (!dragging) view.performClick() else params?.let { ShiftStateStore.setMapsCardBottomPx(context, it.y) }
            }
            true
        }
    }

    private fun copyGateCode(context: Context, code: String) {
        val clip = ClipData.newPlainText("Gate code", code).apply {
            // Keeps the code out of Android's clipboard preview
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
        }
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
        toast(context, MapsCardCopy.COPIED_TOAST)
    }

    private fun toast(context: Context, message: String) =
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    private class TouchTrackingFrame(context: Context) : FrameLayout(context) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            lastTouchAtMs = SystemClock.uptimeMillis()
            return super.dispatchTouchEvent(event)
        }
    }
}
