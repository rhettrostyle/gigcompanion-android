package app.thegigcompanion.capture.overlay

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.InputType
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.thegigcompanion.android.BuildConfig
import app.thegigcompanion.android.MainActivity
import app.thegigcompanion.android.R
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.android.data.SharedNoteCopy
import app.thegigcompanion.android.data.SharedNotes
import app.thegigcompanion.android.feedback.FeedbackAttachment
import app.thegigcompanion.android.feedback.FeedbackClient
import app.thegigcompanion.android.feedback.FeedbackMetadata
import app.thegigcompanion.android.feedback.FeedbackOfflineQueue
import app.thegigcompanion.android.feedback.FeedbackSubmitResult
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.capture.ActiveTripStore
import app.thegigcompanion.capture.AutoCaptureDiagnostics
import app.thegigcompanion.capture.DropOffPinDraft
import app.thegigcompanion.capture.GigScreenReaderService
import app.thegigcompanion.capture.OverlayScreenBugCapture
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Floating GigCompanion icon with a compact expandable quick-action popover menu.
 *
 * - Single tap on shortcut icon: expand/collapse quick-action overlay.
 * - Double tap on shortcut icon (~280 ms window): bring GigCompanion (`MainActivity`) to foreground.
 * - Drag: repositions shortcut icon smoothly and cancels any pending tap timer immediately.
 * - Compact **Report Bug** action: hides overlays for 1 frame, captures API 30+ screenshot +
 *   PII-sanitized accessibility tree + metadata, opens a focusable inline note modal (restoring
 *   non-focusable flags on dismiss/submit), and submits via [FeedbackClient] (or queues offline).
 *
 * Strictly gated on `isShiftActive == true`, read-only (zero gestures or auto-tapping).
 */
object FloatingQuickMenuManager {

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val bugReportExecutor = Executors.newSingleThreadExecutor()

    private var windowManager: WindowManager? = null
    private var activeContext: Context? = null
    private var activeWindowType: Int? = null

    private var iconView: View? = null
    private var iconImageView: ImageView? = null
    private var iconParams: WindowManager.LayoutParams? = null
    private var scrimView: View? = null
    private var menuView: View? = null
    private var inlineModalView: View? = null
    private var inlineModalInput: EditText? = null
    private var statusTimerTextView: TextView? = null
    private var statusHourlyTextView: TextView? = null
    private var cashTipTrayView: View? = null
    private var shareTrayView: View? = null
    private var isMenuExpanded = false
    private var isCapturingBugReport = false
    private var isDraggingBubble = false

    private var gestureController: FloatingButtonGestureController? = null
    private var pendingSingleTapRunnable: Runnable? = null
    private var lastOverlaySyncToTwaAtMs: Long = 0L
    private val doubleTapToggleController = DoubleTapAppToggleController()
    private val appIconCache = ConcurrentHashMap<String, Drawable>()
    private var lastWatchedForegroundPkg: String? = null
    private var lastRenderedVisual: FloatingButtonVisualState? = null

    val lastGigAppPackage: String?
        get() = doubleTapToggleController.lastGigAppPackage

    fun isGigCompanionForegrounded(): Boolean =
        doubleTapToggleController.isGigCompanionSessionForeground

    fun onForegroundPackageChanged(
        packageName: String?,
        isWindowStateChanged: Boolean = true,
        context: Context? = null,
    ) {
        doubleTapToggleController.onForegroundPackageChanged(packageName, isWindowStateChanged)
        if (!packageName.isNullOrBlank() && app.thegigcompanion.capture.GigPlatform.isAllowed(packageName)) {
            (context ?: activeContext)?.let { ctx ->
                ShiftStateStore.recordRecentGigAppPackage(ctx, packageName)
            }
        }
        refreshFloatingButtonIcon()
    }

    fun markGigCompanionForegrounded() {
        doubleTapToggleController.onGigCompanionForegrounded()
        refreshFloatingButtonIcon()
    }

    fun onGigAppLaunched(packageName: String?, context: Context? = null) {
        doubleTapToggleController.onGigAppLaunched(packageName)
        if (!packageName.isNullOrBlank() && app.thegigcompanion.capture.GigPlatform.isAllowed(packageName)) {
            (context ?: activeContext)?.let { ctx ->
                ShiftStateStore.recordRecentGigAppPackage(ctx, packageName)
            }
        }
        refreshFloatingButtonIcon()
    }

    fun onGoogleMapsLaunched() {
        doubleTapToggleController.onGoogleMapsLaunched()
        refreshFloatingButtonIcon()
    }

    /**
     * Dynamically fetches and caches the installed launcher icon for the target gig app via
     * `packageManager.getApplicationIcon(pkg)` using the manifest `<queries>` allowlist.
     * Returns `null` cleanly on `NameNotFoundException` or any lookup error so callers render
     * the bundled generic return-bag vector fallback instead.
     */
    fun resolveDynamicGigAppIcon(
        context: Context,
        candidatePackages: List<String>,
    ): Drawable? {
        val pm = context.packageManager
        for (pkg in candidatePackages) {
            appIconCache[pkg]?.let { return it }
            val loaded = try {
                pm.getApplicationIcon(pkg)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            } catch (_: Exception) {
                null
            }
            if (loaded != null) {
                appIconCache[pkg] = loaded
                return loaded
            }
        }
        return null
    }

    /** Google Maps joins the double-tap order only when switched on and installed. */
    private fun isGoogleMapsInCycle(context: Context): Boolean =
        ShiftStateStore.isBubbleMapsToggleEnabled(context) &&
            context.packageManager.getLaunchIntentForPackage(MultiAppLauncher.GOOGLE_MAPS_PACKAGE) != null

    private fun resolveButtonVisual(context: Context, liveForegroundPkg: String?): FloatingButtonVisualState =
        doubleTapToggleController.resolveVisualState(
            currentForegroundPackage = liveForegroundPkg,
            preferredPlatformName = ShiftStateStore.read(context).platform,
            googleMapsToggleEnabled = isGoogleMapsInCycle(context),
        )

    /**
     * Keeps the icon matched to the open app. The screen reader only gets events from gig apps, so
     * opening Google Maps, GigCompanion, or the home screen by hand would otherwise leave an old
     * icon. Reads only the name of the open app, never its content.
     */
    private val foregroundWatchRunnable = object : Runnable {
        override fun run() {
            if (iconView == null) return
            mainHandler.postDelayed(this, FOREGROUND_WATCH_INTERVAL_MS)
            val ctx = activeContext ?: return
            // Our own menu or note box can look like the open app
            if (isMenuExpanded || inlineModalView != null || isCapturingBugReport || isDraggingBubble) return
            if (FloatingMapsCardManager.isBeingTouched()) return
            if (ctx.getSystemService(PowerManager::class.java)?.isInteractive == false) return
            val live = GigScreenReaderService.getActiveInstance()?.getCurrentForegroundPackage()
            activeWindowType?.let { FloatingMapsCardManager.update(ctx, it, live) }
            val isTracked = live == DoubleTapAppToggleController.GIGCOMPANION_PACKAGE ||
                live == MultiAppLauncher.GOOGLE_MAPS_PACKAGE ||
                app.thegigcompanion.capture.GigPlatform.isAllowed(live)
            if (isTracked && live != lastWatchedForegroundPkg && !doubleTapToggleController.isSwitchSettling()) {
                doubleTapToggleController.onForegroundPackageChanged(live)
                lastWatchedForegroundPkg = live
                refreshFloatingButtonIconInternal()
                return
            }
            if (!isTracked) lastWatchedForegroundPkg = live
            if (resolveButtonVisual(ctx, live) != lastRenderedVisual) refreshFloatingButtonIconInternal()
        }
    }

    fun refreshFloatingButtonIcon() {
        if (iconView == null) return
        mainHandler.post {
            refreshFloatingButtonIconInternal()
        }
    }

    private fun refreshFloatingButtonIconInternal() {
        val ctx = activeContext ?: return
        val container = iconView ?: return
        val img = iconImageView ?: return
        val density = ctx.resources.displayMetrics.density
        doubleTapToggleController.hydrateRecentGigApps(ShiftStateStore.getRecentGigAppPackages(ctx))
        val liveForegroundPkg = GigScreenReaderService.getActiveInstance()?.getCurrentForegroundPackage()
        val visual = resolveButtonVisual(ctx, liveForegroundPkg)
        lastRenderedVisual = visual

        container.contentDescription = visual.contentDescription

        if (visual.mode == FloatingButtonVisualMode.RETURN_TO_GIG_APP ||
            visual.mode == FloatingButtonVisualMode.OPEN_GOOGLE_MAPS
        ) {
            val dynamicIcon = resolveDynamicGigAppIcon(ctx, visual.targetGigAppCandidates)
            if (dynamicIcon != null) {
                img.setPadding(0, 0, 0, 0)
                img.scaleType = ImageView.ScaleType.CENTER_CROP
                img.setImageDrawable(dynamicIcon)
            } else {
                val pad = (8f * density).toInt()
                img.setPadding(pad, pad, pad, pad)
                img.scaleType = ImageView.ScaleType.FIT_CENTER
                img.setImageResource(R.drawable.ic_return_gig_app)
            }
            val ringColor = if (visual.mode == FloatingButtonVisualMode.OPEN_GOOGLE_MAPS) {
                0xFF34D399.toInt()
            } else {
                0xFF38BDF8.toInt()
            }
            container.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2090D16.toInt())
                setStroke((2f * density).toInt().coerceAtLeast(2), ringColor)
            }
        } else {
            val pad = (6f * density).toInt()
            img.setPadding(pad, pad, pad, pad)
            img.scaleType = ImageView.ScaleType.CENTER_CROP
            img.setImageResource(R.mipmap.ic_launcher_round)
            container.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xF2090D16.toInt())
                setStroke((2f * density).toInt().coerceAtLeast(2), 0xFF10B981.toInt())
            }
        }

        applyPerAppBubblePositionInternal(ctx, liveForegroundPkg)
    }

    private fun applyPerAppBubblePositionInternal(
        context: Context,
        liveForegroundPkg: String?,
    ) {
        if (isDraggingBubble) return
        val wm = windowManager ?: return
        val view = iconView ?: return
        val params = iconParams ?: return
        val dm = context.resources.displayMetrics
        val positionPkg = doubleTapToggleController.resolveEffectivePositionPackage(liveForegroundPkg)
        val savedY = ShiftStateStore.getFloatingBubbleYOffsetPx(context, positionPkg)
        val targetY = FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
            savedYPx = savedY,
            screenHeightPx = dm.heightPixels,
            density = dm.density,
            bubbleSizePx = params.height,
            packageName = positionPkg,
        )
        val targetX = FloatingBubblePositionPolicy.RIGHT_EDGE_X_PX
        if (params.x != targetX || params.y != targetY) {
            params.x = targetX
            params.y = targetY
            try {
                wm.updateViewLayout(view, params)
            } catch (_: Exception) {
                // Ignore detached view
            }
        }
    }

    private fun resolveInlineModalWidthPx(screenWidthPx: Int, density: Float): Int =
        (screenWidthPx * 0.90f).toInt().coerceAtMost((360f * density).toInt())

    /**
     * Puts the button back in place after folding, unfolding, or rotating. An open menu closes; an
     * open note box only resizes, so typed text is kept. Main thread only.
     */
    fun onScreenChanged() {
        val ctx = activeContext ?: return
        val params = iconParams ?: return
        val dm = ctx.applicationContext.resources.displayMetrics
        collapseMenuInternal()
        gestureController?.onCancel()
        isDraggingBubble = false
        val sizePx = (FloatingBubblePositionPolicy.BUBBLE_SIZE_DP * dm.density).toInt()
        params.width = sizePx
        params.height = sizePx
        // The size may change even when the position does not
        try {
            iconView?.let { windowManager?.updateViewLayout(it, params) }
        } catch (_: Exception) {
            // Ignore detached view
        }
        applyPerAppBubblePositionInternal(
            ctx.applicationContext,
            GigScreenReaderService.getActiveInstance()?.getCurrentForegroundPackage(),
        )
        val modal = inlineModalView ?: return
        val modalParams = modal.layoutParams as? WindowManager.LayoutParams ?: return
        modalParams.width = resolveInlineModalWidthPx(dm.widthPixels, dm.density)
        try {
            windowManager?.updateViewLayout(modal, modalParams)
        } catch (_: Exception) {
            // Ignore detached view
        }
    }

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

    fun isShowing(): Boolean = iconView != null && iconView?.visibility == View.VISIBLE

    /**
     * Resolves the best available host context and overlay window type:
     * 1. Explicit [AccessibilityService] caller -> `TYPE_ACCESSIBILITY_OVERLAY`.
     * 2. Granted `SYSTEM_ALERT_WINDOW` (`Settings.canDrawOverlays`) -> `TYPE_APPLICATION_OVERLAY`.
     * 3. Active bound [GigScreenReaderService] fallback -> `TYPE_ACCESSIBILITY_OVERLAY`.
     * 4. Otherwise `null` (fails silently with zero crash; web bubble remains visible).
     */
    fun resolveHostContextAndWindowType(context: Context): Pair<Context, Int>? {
        val directType = FloatingOfferOverlayManager.resolveWindowType(context)
        if (directType != null) {
            val hostCtx = if (directType == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) {
                context.applicationContext
            } else {
                context
            }
            return hostCtx to directType
        }
        val activeA11y = GigScreenReaderService.getActiveInstance()
        if (activeA11y != null) {
            return activeA11y to WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        return null
    }

    fun show(
        context: Context,
        isShiftActive: Boolean = ShiftStateStore.read(context).isActive,
        syncToTwaIfForeground: Boolean = false,
    ): Boolean {
        if (!isShiftActive) {
            dismiss()
            return false
        }
        val (hostContext, windowType) = resolveHostContextAndWindowType(context) ?: return false
        if (Looper.myLooper() == Looper.getMainLooper()) {
            showIconInternal(hostContext, windowType)
            val nowShowing = isShowing()
            if (syncToTwaIfForeground && nowShowing && isGigCompanionForegrounded()) {
                syncOverlayStateToTwa(context)
            }
            return nowShowing
        }
        mainHandler.post {
            showIconInternal(hostContext, windowType)
            if (syncToTwaIfForeground && isShowing() && isGigCompanionForegrounded()) {
                syncOverlayStateToTwa(context)
            }
        }
        return true
    }

    /**
     * Pushes a lightweight `gc-shift-sync?state=query` refresh through [BridgeDispatchActivity]
     * strictly while GigCompanion is already in the foreground (throttled to prevent loops) so
     * an already-open Chrome TWA tab immediately receives `gc_overlay_active=1` via `hashchange`
     * without ever stealing focus from a gig app like DoorDash.
     */
    fun syncOverlayStateToTwa(context: Context, force: Boolean = false) {
        val nowMs = System.currentTimeMillis()
        if (!force && (nowMs - lastOverlaySyncToTwaAtMs) < OVERLAY_SYNC_COOLDOWN_MS) {
            return
        }
        lastOverlaySyncToTwaAtMs = nowMs
        try {
            val uri = Uri.parse(
                "${GigCompanionBridge.CUSTOM_SCHEME}://${GigCompanionBridge.SHIFT_SYNC_HOST}" +
                    "?state=query&return_url=${Uri.encode(GigCompanionBridge.PWA_APP_URL)}",
            )
            val intent = Intent(
                Intent.ACTION_VIEW,
                uri,
                context.applicationContext,
                app.thegigcompanion.android.twa.BridgeDispatchActivity::class.java,
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.applicationContext.startActivity(intent)
        } catch (_: Exception) {
            // Non-fatal; next TWA visibilitychange / resume sync will still pick up gc_overlay_active
        }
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

    /**
     * Builds the foreground launch intent used when double-tapping the floating shortcut button
     * from outside GigCompanion.
     */
    fun buildOpenGigCompanionIntent(context: Context): Intent {
        return Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_DIRECT_TO_TWA, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
        }
    }

    /**
     * Resolves the first launchable gig app package & intent from [targetPackages] using
     * `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_REORDER_TO_FRONT` so switching back brings
     * the existing gig app task straight to the front without resetting it.
     */
    fun resolveReturnToGigAppTarget(
        context: Context,
        targetPackages: List<String>,
    ): Pair<String, Intent>? {
        val pm = context.packageManager
        for (pkg in targetPackages) {
            val launchIntent = pm.getLaunchIntentForPackage(pkg) ?: continue
            launchIntent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
            return pkg to launchIntent
        }
        return null
    }

    /**
     * Resolves the launch intent for returning to the previously active gig app (or most
     * recently used / enabled gig app fallback) when double-tapping from inside GigCompanion.
     */
    fun buildReturnToGigAppIntent(
        context: Context,
        targetPackages: List<String>,
    ): Intent? = resolveReturnToGigAppTarget(context, targetPackages)?.second

    private fun handleDoubleTapToggle(context: Context) {
        collapseMenuInternal()
        dismissInlineModalInternal()

        doubleTapToggleController.hydrateRecentGigApps(ShiftStateStore.getRecentGigAppPackages(context))
        val preferredPlatform = ShiftStateStore.read(context).platform
        val liveForegroundPkg = GigScreenReaderService.getActiveInstance()?.getCurrentForegroundPackage()
        when (
            val action = doubleTapToggleController.onDoubleTap(
                currentForegroundPackage = liveForegroundPkg,
                preferredPlatformName = preferredPlatform,
                googleMapsToggleEnabled = isGoogleMapsInCycle(context),
            )
        ) {
            is DoubleTapToggleAction.OpenGigCompanion -> {
                if (!liveForegroundPkg.isNullOrBlank() &&
                    app.thegigcompanion.capture.GigPlatform.isAllowed(liveForegroundPkg)
                ) {
                    ShiftStateStore.recordRecentGigAppPackage(context, liveForegroundPkg)
                }
                refreshFloatingButtonIconInternal()
                try {
                    context.startActivity(buildOpenGigCompanionIntent(context))
                } catch (_: Exception) {
                    Toast.makeText(context, "Unable to open GigCompanion", Toast.LENGTH_SHORT).show()
                }
            }
            is DoubleTapToggleAction.OpenGoogleMaps -> {
                val launched = MultiAppLauncher.launchGoogleMaps(context)
                if (!launched) {
                    // Still in the gig app
                    doubleTapToggleController.onForegroundPackageChanged(doubleTapToggleController.lastGigAppPackage)
                    refreshFloatingButtonIconInternal()
                    Toast.makeText(
                        context,
                        DoubleTapAppToggleController.NO_GOOGLE_MAPS_TOAST,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            is DoubleTapToggleAction.ReturnToGigApp -> {
                val resolved = resolveReturnToGigAppTarget(context, action.targetPackages)
                if (resolved == null) {
                    doubleTapToggleController.onGigCompanionForegrounded()
                    refreshFloatingButtonIconInternal()
                    Toast.makeText(
                        context,
                        DoubleTapAppToggleController.NO_PREVIOUS_GIG_APP_TOAST,
                        Toast.LENGTH_SHORT,
                    ).show()
                    return
                }
                val (matchedPkg, launchIntent) = resolved
                try {
                    context.startActivity(launchIntent)
                    ShiftStateStore.recordRecentGigAppPackage(context, matchedPkg)
                    doubleTapToggleController.onGigAppLaunched(matchedPkg)
                    refreshFloatingButtonIconInternal()
                } catch (_: Exception) {
                    doubleTapToggleController.onGigCompanionForegrounded()
                    refreshFloatingButtonIconInternal()
                    Toast.makeText(
                        context,
                        DoubleTapAppToggleController.NO_PREVIOUS_GIG_APP_TOAST,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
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
            val dm = context.resources.displayMetrics
            val density = dm.density
            val sizePx = (FloatingBubblePositionPolicy.BUBBLE_SIZE_DP * density).toInt()

            doubleTapToggleController.hydrateRecentGigApps(ShiftStateStore.getRecentGigAppPackages(context))
            val liveForegroundPkg = GigScreenReaderService.getActiveInstance()?.getCurrentForegroundPackage()
            val positionPkg = doubleTapToggleController.resolveEffectivePositionPackage(liveForegroundPkg)
            val savedY = ShiftStateStore.getFloatingBubbleYOffsetPx(context, positionPkg)
            val initialY = FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
                savedYPx = savedY,
                screenHeightPx = dm.heightPixels,
                density = density,
                bubbleSizePx = sizePx,
                packageName = positionPkg,
            )

            val bubble = buildFloatingIconBubble(context, density)
            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                windowType,
                OverlayFocusPolicy.NON_FOCUSABLE_OVERLAY_FLAGS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = FloatingBubblePositionPolicy.RIGHT_EDGE_X_PX
                y = initialY
            }

            attachDragAndTapHandler(context, bubble, params, wm, density)
            OverlayScreenWatcher.ensureWatching(context)
            wm.addView(bubble, params)

            windowManager = wm
            activeContext = context
            activeWindowType = windowType
            iconView = bubble
            iconParams = params
            refreshFloatingButtonIconInternal()
            mainHandler.removeCallbacks(foregroundWatchRunnable)
            mainHandler.postDelayed(foregroundWatchRunnable, FOREGROUND_WATCH_INTERVAL_MS)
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
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        iconImageView = iconImg
        val insetPx = (5f * density).toInt()
        container.addView(
            iconImg,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply {
                setMargins(insetPx, insetPx, insetPx, insetPx)
            },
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
        context: Context,
        view: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager,
        density: Float,
    ) {
        var downRawX = 0f
        var downRawY = 0f
        var initialX = 0
        var initialY = 0
        val touchSlopPx = 10f * density

        val controller = FloatingButtonGestureController(
            doubleTapWindowMs = FloatingButtonGestureController.DEFAULT_DOUBLE_TAP_WINDOW_MS,
            scheduleDelayed = { delayMs, action ->
                pendingSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable {
                    pendingSingleTapRunnable = null
                    action()
                }
                pendingSingleTapRunnable = r
                mainHandler.postDelayed(r, delayMs)
            },
            cancelScheduled = {
                pendingSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
                pendingSingleTapRunnable = null
            },
            onSingleTap = {
                if (!isCapturingBugReport && inlineModalView == null) {
                    toggleMenuInternal()
                }
            },
            onDoubleTap = {
                handleDoubleTapToggle(context)
            },
        )
        gestureController = controller

        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    initialX = params.x
                    initialY = params.y
                    controller.onDown(event.rawX, event.rawY)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val outcome = controller.onMove(event.rawX, event.rawY, touchSlopPx)
                    if (outcome == FloatingButtonGestureOutcome.DRAGGING) {
                        if (isMenuExpanded) collapseMenuInternal()
                        isDraggingBubble = true
                        val dm = context.resources.displayMetrics
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        // Gravity.END means x is offset from right edge
                        params.x = (initialX - dx.toInt()).coerceAtLeast(0)
                        params.y = FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
                            savedYPx = initialY + dy.toInt(),
                            screenHeightPx = dm.heightPixels,
                            density = density,
                            bubbleSizePx = params.height,
                        )
                        try {
                            wm.updateViewLayout(view, params)
                        } catch (_: Exception) {
                            // Ignore detached view
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val outcome = controller.onUp(event.eventTime)
                    if (outcome == FloatingButtonGestureOutcome.DRAG_ENDED) {
                        isDraggingBubble = false
                        val dm = context.resources.displayMetrics
                        params.x = FloatingBubblePositionPolicy.RIGHT_EDGE_X_PX
                        params.y = FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
                            savedYPx = params.y,
                            screenHeightPx = dm.heightPixels,
                            density = density,
                            bubbleSizePx = params.height,
                        )
                        try {
                            wm.updateViewLayout(view, params)
                        } catch (_: Exception) {
                            // Ignore detached view
                        }
                        val liveFg = GigScreenReaderService.getActiveInstance()?.getCurrentForegroundPackage()
                        val positionPkg = doubleTapToggleController.resolveEffectivePositionPackage(liveFg)
                        ShiftStateStore.setFloatingBubbleYOffsetPx(context, positionPkg, params.y)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    isDraggingBubble = false
                    controller.onCancel()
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
        dismissInlineModalInternal()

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
            raiseButtonAboveScrim(wm)

            val menuCard = buildPopoverMenuCard(ctx, snapshot, density)
            val dm = ctx.resources.displayMetrics
            val buttonParams = iconParams
            val placement = FloatingBubblePositionPolicy.resolveMenuPlacement(
                buttonXPx = buttonParams?.x ?: FloatingBubblePositionPolicy.RIGHT_EDGE_X_PX,
                buttonYPx = buttonParams?.y ?: FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
                    savedYPx = null,
                    screenHeightPx = dm.heightPixels,
                    density = density,
                ),
                buttonSizePx = buttonParams?.width ?: (FloatingBubblePositionPolicy.BUBBLE_SIZE_DP * density).toInt(),
                screenWidthPx = dm.widthPixels,
                screenHeightPx = dm.heightPixels,
                density = density,
            )
            val menuParams = WindowManager.LayoutParams(
                placement.widthPx,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.END
                x = placement.xFromRightPx
                y = placement.yPx
            }
            menuCard.setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE) {
                    // The button closes the menu itself; closing here first would make it reopen.
                    if (!isTouchOnButton(event)) collapseMenuInternal()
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

    /** Keeps the button visible and tappable while the menu is open. */
    private fun raiseButtonAboveScrim(wm: WindowManager) {
        val button = iconView ?: return
        val params = iconParams ?: return
        wm.removeViewImmediate(button)
        wm.addView(button, params)
    }

    private fun isTouchOnButton(event: MotionEvent): Boolean {
        val button = iconView ?: return false
        val origin = IntArray(2).also { button.getLocationOnScreen(it) }
        return event.rawX >= origin[0] && event.rawX <= origin[0] + button.width &&
            event.rawY >= origin[1] && event.rawY <= origin[1] + button.height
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

        // 2. Primary Shortcut Action Grid (2 columns — Pin, Share, Snap Receipt, + Cash Tip)
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8f * density).toInt() }
        }
        row1.addView(
            buildActionButton(context, "Pin", 0xFF10B981.toInt(), density, marginEndDp = 6) {
                handlePinThisSpotWithInlineNote(context)
            },
        )
        row1.addView(
            buildActionButton(context, "Share", 0xFF38BDF8.toInt(), density, marginEndDp = 0) {
                toggleShareTray()
            },
        )
        root.addView(row1)

        // Expandable Inline Share Tray (30-Mile Zone Unlock X/5 native share sheet + Shift Brag Card)
        val shareTray = buildShareTray(context, density).apply {
            visibility = View.GONE
        }
        shareTrayView = shareTray
        root.addView(shareTray)

        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6f * density).toInt() }
        }
        row2.addView(
            buildActionButton(context, "Snap Receipt", 0xFFA78BFA.toInt(), density, marginEndDp = 6) {
                collapseMenuInternal()
                GigCompanionBridge.openTwa(
                    context = context,
                    uri = Uri.parse("${GigCompanionBridge.PWA_APP_URL}?tab=tax"),
                    quickAction = "snap_receipt",
                )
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

        // Compact Report Bug + Pause/Resume GPS + End Shift Row
        val utilityRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (8f * density).toInt() }
        }

        val reportBugBtn = TextView(context).apply {
            text = "Report Bug"
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFFDE68A.toInt())
            minHeight = (44f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0x28F59E0B)
                setStroke((1f * density).toInt().coerceAtLeast(1), 0x88F59E0B.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginEnd = (5f * density).toInt() }
            setOnClickListener {
                startOverlayBugReportCapture(context)
            }
        }
        utilityRow.addView(reportBugBtn)

        val gpsRunning = ShiftLocationService.isTrackingActive
        val pauseResumeBtn = TextView(context).apply {
            text = if (gpsRunning) "Pause GPS" else "Resume GPS"
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(if (gpsRunning) 0xFF93C5FD.toInt() else 0xFF6EE7B7.toInt())
            minHeight = (44f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(if (gpsRunning) 0x263B82F6 else 0x2610B981)
                setStroke((1f * density).toInt().coerceAtLeast(1), if (gpsRunning) 0x883B82F6.toInt() else 0x8810B981.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginEnd = (5f * density).toInt() }
            setOnClickListener {
                if (ShiftLocationService.isTrackingActive) {
                    ShiftLocationService.pauseGps(context)
                    Toast.makeText(context, "Shift GPS paused", Toast.LENGTH_SHORT).show()
                } else {
                    val started = ShiftLocationService.start(context, snapshot.platform)
                    Toast.makeText(
                        context,
                        if (started) "Shift GPS resumed" else "Grant Location permission to resume GPS",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                collapseMenuInternal()
                if (isGigCompanionForegrounded()) {
                    syncOverlayStateToTwa(context, force = true)
                }
            }
        }
        utilityRow.addView(pauseResumeBtn)

        val endBtn = TextView(context).apply {
            text = "End Shift"
            textSize = 11f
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
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setOnClickListener {
                val shouldSync = isGigCompanionForegrounded()
                ShiftLocationService.stop(context)
                Toast.makeText(context, "Shift ended", Toast.LENGTH_SHORT).show()
                dismissInternal()
                if (shouldSync) {
                    syncOverlayStateToTwa(context, force = true)
                }
            }
        }
        utilityRow.addView(endBtn)
        root.addView(utilityRow)

        if (FloatingMapsCardManager.isHiddenByDriver()) {
            val showCardRow = LinearLayout(context).apply { setPadding(0, (8f * density).toInt(), 0, 0) }
            showCardRow.addView(
                buildActionButton(context, MapsCardCopy.SHOW_CARD, 0xFF10B981.toInt(), density, marginEndDp = 0) {
                    FloatingMapsCardManager.unhide()
                    collapseMenuInternal()
                },
            )
            root.addView(showCardRow)
        }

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
        if (ShiftStateStore.isBubbleMapsToggleEnabled(context)) {
            appRowBottom.addView(buildGoogleMapsJumpChip(context, density))
        }
        root.addView(appRowTop)
        root.addView(appRowBottom)

        return root
    }

    /**
     * Step 1 & 2 of Overlay "Report Bug":
     * 1. Hides the quick menu, floating icon, and active offer overlay for one rendered frame
     *    so the underlying gig app offer screen is 100% visible in the screenshot.
     * 2. Captures screenshot (API 30+ `AccessibilityService.takeScreenshot()` with graceful
     *    no-image fallback), PII-sanitized `AccessibilityNodeInfo` tree dump, and metadata.
     * 3. Restores overlays and opens the focusable inline note modal.
     */
    private fun startOverlayBugReportCapture(context: Context) {
        if (isCapturingBugReport) return
        isCapturingBugReport = true

        // Hide every GigCompanion overlay window before capturing screenshot
        collapseMenuInternal()
        dismissInlineModalInternal()
        iconView?.visibility = View.INVISIBLE
        FloatingOfferOverlayManager.setTemporarilyHidden(true)
        FloatingPinApproachOverlayManager.setTemporarilyHidden(true)
        FloatingMapsCardManager.setTemporarilyHidden(true)

        val runCaptureAfterFrame = Runnable {
            val service = GigScreenReaderService.getActiveInstance()
            if (service != null) {
                service.captureUserInitiatedBugSnapshot { capture ->
                    mainHandler.post {
                        restoreOverlaysAfterCapture()
                        showInlineBugReportModal(context, capture)
                    }
                }
            } else {
                val diag = AutoCaptureDiagnostics.read()
                val fallbackCapture = OverlayScreenBugCapture(
                    foregroundPackage = diag.lastAllowlistedPackage ?: "unknown",
                    sanitizedNodeDump = "(AccessibilityService not active)",
                    lastParserState = buildString {
                        GigScreenReaderService.getLastObservedScreenState()?.let { append(it) }
                        diag.lastOutcomeReason?.takeIf { it.isNotBlank() }?.let {
                            if (isNotEmpty()) append(" · ")
                            append(it)
                        }
                        if (isEmpty()) append("none")
                    },
                    screenshot = null,
                )
                mainHandler.post {
                    restoreOverlaysAfterCapture()
                    showInlineBugReportModal(context, fallbackCapture)
                }
            }
        }

        // Wait one Choreographer frame + short compositor settle so overlays are absent from frame buffer
        try {
            Choreographer.getInstance().postFrameCallback {
                mainHandler.postDelayed(runCaptureAfterFrame, SCREENSHOT_FRAME_SETTLE_MS)
            }
        } catch (_: Exception) {
            mainHandler.postDelayed(runCaptureAfterFrame, SCREENSHOT_FRAME_SETTLE_MS)
        }
    }

    private fun restoreOverlaysAfterCapture() {
        isCapturingBugReport = false
        iconView?.visibility = View.VISIBLE
        FloatingOfferOverlayManager.setTemporarilyHidden(false)
        FloatingPinApproachOverlayManager.setTemporarilyHidden(false)
        FloatingMapsCardManager.setTemporarilyHidden(false)
    }

    /**
     * Step 3 of Overlay "Report Bug":
     * Displays a lightweight focusable inline modal right on the overlay (`FLAG_NOT_FOCUSABLE`
     * cleared so the soft keyboard opens cleanly), and restores non-focusable flags on close.
     */
    private fun showInlineBugReportModal(
        context: Context,
        capture: OverlayScreenBugCapture,
    ) {
        val wm = windowManager ?: return
        val windowType = activeWindowType ?: return
        dismissInlineModalInternal()

        val density = context.resources.displayMetrics.density
        val capturedAtMs = System.currentTimeMillis()
        val overlayMetadata = buildOverlayBugMetadata(context, capture, capturedAtMs)

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16f * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(0xFA090D16.toInt())
                setStroke((1.5f * density).toInt().coerceAtLeast(2), 0xFFF59E0B.toInt())
            }
            elevation = 16f * density
        }

        val titleTv = TextView(context).apply {
            text = "Report Bug"
            textSize = 16f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFF8FAFC.toInt())
        }
        card.addView(titleTv)

        val appBadge = overlayMetadata.foregroundPlatformName
            ?: overlayMetadata.foregroundPackage.ifBlank { "Active screen" }
        val shotBadge = if (capture.screenshot != null) "Screenshot + tree captured" else "Tree captured (no screenshot)"
        val subtitleTv = TextView(context).apply {
            text = "$appBadge · $shotBadge"
            textSize = 11f
            setTextColor(if (capture.screenshot != null) 0xFF34D399.toInt() else 0xFFFBBF24.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (3f * density).toInt() }
        }
        card.addView(subtitleTv)

        val noteInput = EditText(context).apply {
            hint = "What went wrong? (e.g., wrong payout, missed miles...)"
            setTextColor(0xFFF8FAFC.toInt())
            setHintTextColor(0xFF94A3B8.toInt())
            textSize = 14f
            minLines = 3
            maxLines = 5
            gravity = Gravity.TOP or Gravity.START
            isFocusable = true
            isFocusableInTouchMode = true
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            val hPad = (12f * density).toInt()
            val vPad = (10f * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF131A29.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0xFF243049.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10f * density).toInt() }
        }
        inlineModalInput = noteInput
        card.addView(noteInput)

        val errorTv = TextView(context).apply {
            textSize = 11f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFFDA4AF.toInt())
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6f * density).toInt() }
        }
        card.addView(errorTv)

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12f * density).toInt() }
        }

        val cancelBtn = TextView(context).apply {
            text = "Cancel"
            textSize = 14f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFCBD5E1.toInt())
            minHeight = (48f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF1E293B.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0xFF334155.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginEnd = (8f * density).toInt() }
            setOnClickListener {
                dismissInlineModalInternal()
                collapseMenuInternal()
            }
        }
        buttonRow.addView(cancelBtn)

        val submitBtn = TextView(context).apply {
            text = "Submit"
            textSize = 14f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF090D16.toInt())
            minHeight = (48f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF10B981.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setOnClickListener {
                val note = noteInput.text?.toString()
                dismissInlineModalInternal()
                collapseMenuInternal()
                submitOverlayBugReport(
                    context = context,
                    userNote = note,
                    overlayMetadata = overlayMetadata,
                    sanitizedNodeDump = capture.sanitizedNodeDump,
                    screenshot = capture.screenshot,
                )
            }
        }
        buttonRow.addView(submitBtn)
        card.addView(buttonRow)

        val widthPx = resolveInlineModalWidthPx(context.resources.displayMetrics.widthPixels, density)
        val modalParams = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            OverlayFocusPolicy.resolveInlineModalFlags(focusable = true),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
            dimAmount = 0.55f
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        card.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                dismissInlineModalInternal()
                collapseMenuInternal()
                true
            } else {
                false
            }
        }

        try {
            wm.addView(card, modalParams)
            inlineModalView = card
            noteInput.post {
                noteInput.requestFocus()
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(noteInput, InputMethodManager.SHOW_IMPLICIT)
            }
        } catch (_: Exception) {
            dismissInlineModalInternal()
            Toast.makeText(context, "Unable to open bug report box", Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildOverlayBugMetadata(
        context: Context,
        capture: OverlayScreenBugCapture,
        capturedAtMs: Long,
    ): OverlayBugReportMetadata {
        val dm = context.resources.displayMetrics
        val deviceModel = listOf(Build.MANUFACTURER.orEmpty().trim(), Build.MODEL.orEmpty().trim())
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .ifEmpty { "Android Device" }
        return OverlayBugReportMetadata(
            appVersion = BuildConfig.VERSION_NAME,
            buildNumber = BuildConfig.VERSION_CODE,
            foregroundPackage = capture.foregroundPackage,
            foregroundPlatformName = OverlayBugReportHelper.resolvePlatformDisplayName(capture.foregroundPackage),
            androidVersion = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
            apiLevel = Build.VERSION.SDK_INT,
            deviceModel = deviceModel,
            screenWidthPx = dm.widthPixels,
            screenHeightPx = dm.heightPixels,
            timestampIsoUtc = OverlayBugReportHelper.formatUtcTimestamp(capturedAtMs),
            lastParserState = capture.lastParserState,
            screenshotCaptured = capture.screenshot != null,
        )
    }

    private fun submitOverlayBugReport(
        context: Context,
        userNote: String?,
        overlayMetadata: OverlayBugReportMetadata,
        sanitizedNodeDump: String,
        screenshot: FeedbackAttachment?,
    ) {
        val appCtx = context.applicationContext
        val snapshot = ShiftStateStore.read(appCtx)
        val combinedDescription = OverlayBugReportHelper.buildCombinedDescription(
            userNote = userNote,
            metadata = overlayMetadata,
            sanitizedNodeDump = sanitizedNodeDump,
        )
        val feedbackMeta = FeedbackMetadata(
            appVersion = "${overlayMetadata.appVersion} (${overlayMetadata.buildNumber})",
            branch = "feat/v1.3-auto-capture",
            androidVersion = overlayMetadata.androidVersion,
            deviceModel = overlayMetadata.deviceModel,
            isShiftActive = snapshot.isActive,
            currentRoute = "android/FloatingOverlay/${overlayMetadata.foregroundPackage.take(48)}",
        )

        Toast.makeText(appCtx, "Sending bug report...", Toast.LENGTH_SHORT).show()

        bugReportExecutor.execute {
            // Drain any previously queued offline reports first
            FeedbackOfflineQueue.flushPending(appCtx)

            val result = FeedbackClient.submitFeedback(
                description = combinedDescription,
                metadata = feedbackMeta,
                attachment = screenshot,
            )
            when (result) {
                is FeedbackSubmitResult.Success -> {
                    val suffix = result.issueNumber?.let { " (#$it)" } ?: ""
                    mainHandler.post {
                        Toast.makeText(appCtx, "Bug report sent$suffix", Toast.LENGTH_SHORT).show()
                    }
                }
                is FeedbackSubmitResult.Error -> {
                    val status = result.httpStatus
                    val shouldQueueOffline = status == null || status >= 500 || status == 429
                    if (shouldQueueOffline) {
                        FeedbackOfflineQueue.enqueue(
                            context = appCtx,
                            description = combinedDescription,
                            metadata = feedbackMeta,
                            attachment = screenshot,
                        )
                        mainHandler.post {
                            Toast.makeText(
                                appCtx,
                                "Offline — bug report saved locally and queued",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    } else {
                        mainHandler.post {
                            Toast.makeText(appCtx, result.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private fun dismissInlineModalInternal() {
        val ctx = activeContext
        val input = inlineModalInput
        if (ctx != null && input != null) {
            try {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.hideSoftInputFromWindow(input.windowToken, 0)
            } catch (_: Exception) {
                // Ignore
            }
        }
        inlineModalInput = null

        val wm = windowManager
        val modal = inlineModalView
        inlineModalView = null
        if (wm != null && modal != null) {
            try {
                wm.removeViewImmediate(modal)
            } catch (_: Exception) {
                // Already detached
            }
        }

        // Explicitly restore non-focusable flags on the floating icon so keyboard/back focus returns cleanly
        val icon = iconView
        val params = iconParams
        if (wm != null && icon != null && params != null) {
            params.flags = OverlayFocusPolicy.resolveInlineModalFlags(focusable = false)
            try {
                wm.updateViewLayout(icon, params)
            } catch (_: Exception) {
                // Ignore detached view
            }
        }
    }

    /**
     * Inline focusable Notes modal popped immediately after dropping a Doorstep Pin so drivers
     * can attach a gate code or drop-off note to that exact pin (`FLAG_NOT_FOCUSABLE` cleared
     * while open, restored cleanly on Save / Skip / Cancel).
     */
    private fun showInlinePinNoteModal(
        context: Context,
        savedPin: DoorstepPinRecord,
    ) {
        val wm = windowManager ?: return
        val windowType = activeWindowType ?: return
        dismissInlineModalInternal()
        val canShare = SharedNotes.isEnabled(context)

        val density = context.resources.displayMetrics.density
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16f * density).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 18f * density
                setColor(0xFA090D16.toInt())
                setStroke((1.5f * density).toInt().coerceAtLeast(2), 0xFF10B981.toInt())
            }
            elevation = 16f * density
        }

        val titleTv = TextView(context).apply {
            text = "Spot Pinned · Add Note?"
            textSize = 16f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFF8FAFC.toInt())
        }
        card.addView(titleTv)

        val subtitleTv = TextView(context).apply {
            text = "Optional delivery tip and private gate code / note."
            textSize = 11f
            setTextColor(0xFF94A3B8.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (3f * density).toInt() }
        }
        card.addView(subtitleTv)

        val sharedLabelTv = TextView(context).apply {
            text = if (canShare) SharedNoteCopy.SECTION else SharedNoteCopy.SECTION_OFF
            textSize = 10f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFFDE68A.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10f * density).toInt() }
        }
        card.addView(sharedLabelTv)
        val tagChips = if (canShare) NoteTagChips(context, savedPin.tags).also { card.addView(it) } else null

        val sharedTipInput = EditText(context).apply {
            hint = "Parking, entrance, or building hint (e.g., Rear stairs)"
            setText((savedPin.sharedTip ?: savedPin.notes).orEmpty())
            setTextColor(0xFFF8FAFC.toInt())
            setHintTextColor(0xFF94A3B8.toInt())
            textSize = 13f
            minLines = 1
            maxLines = 2
            gravity = Gravity.TOP or Gravity.START
            isFocusable = true
            isFocusableInTouchMode = true
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            val hPad = (12f * density).toInt()
            val vPad = (9f * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF131A29.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0xFF243049.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (4f * density).toInt() }
        }
        card.addView(sharedTipInput)

        val nudgeTv = TextView(context).apply {
            text = if (canShare) SharedNoteCopy.SECTION_HINT else PinContentFilter.SHARED_TIP_HELPER_NUDGE
            textSize = 10f
            setTextColor(0xFF94A3B8.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (3f * density).toInt() }
        }
        card.addView(nudgeTv)

        val privateLabelTv = TextView(context).apply {
            text = "PRIVATE GATE CODE / NOTE (ONLY YOU)"
            textSize = 10f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF6EE7B7.toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (10f * density).toInt() }
        }
        card.addView(privateLabelTv)

        val noteInput = EditText(context).apply {
            hint = "Gate code, unit note, personal reminder (never shared)"
            setText(savedPin.privateNote.orEmpty())
            setTextColor(0xFFF8FAFC.toInt())
            setHintTextColor(0xFF94A3B8.toInt())
            textSize = 13f
            minLines = 1
            maxLines = 3
            gravity = Gravity.TOP or Gravity.START
            isFocusable = true
            isFocusableInTouchMode = true
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            val hPad = (12f * density).toInt()
            val vPad = (9f * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF131A29.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0xFF10B981.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (4f * density).toInt() }
        }
        inlineModalInput = noteInput
        card.addView(noteInput)
        if (tagChips != null && !savedPin.privateNote.isNullOrBlank()) {
            card.addView(fillFromPrivateNoteButton(context, noteInput, sharedTipInput, tagChips))
        }

        val errorTv = TextView(context).apply {
            textSize = 11f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFFDA4AF.toInt())
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6f * density).toInt() }
        }
        card.addView(errorTv)

        val buttonRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (12f * density).toInt() }
        }

        val skipBtn = TextView(context).apply {
            text = "Skip"
            textSize = 14f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFCBD5E1.toInt())
            minHeight = (48f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF1E293B.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0xFF334155.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginEnd = (8f * density).toInt() }
            setOnClickListener {
                dismissInlineModalInternal()
                collapseMenuInternal()
            }
        }
        buttonRow.addView(skipBtn)

        val saveBtn = TextView(context).apply {
            text = "Save Pin"
            textSize = 14f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF090D16.toInt())
            minHeight = (48f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 12f * density
                setColor(0xFF10B981.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setOnClickListener {
                if (canShare && movePrivateParts(sharedTipInput, noteInput)) return@setOnClickListener
                val sharedTipText = sharedTipInput.text?.toString()?.trim().orEmpty()
                val privateText = noteInput.text?.toString()?.trim().orEmpty()

                val privateValidation = PinContentFilter.validate(privateText)
                if (!privateValidation.allowed) {
                    errorTv.text = privateValidation.errorMessage ?: PinContentFilter.REJECTION_MESSAGE
                    errorTv.visibility = View.VISIBLE
                    Toast.makeText(
                        context,
                        privateValidation.errorMessage ?: PinContentFilter.REJECTION_MESSAGE,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setOnClickListener
                }
                val sharedValidation = PinContentFilter.validateSharedTip(sharedTipText)
                if (!sharedValidation.allowed) {
                    errorTv.text =
                        sharedValidation.errorMessage ?: PinContentFilter.SHARED_TIP_SENSITIVE_MESSAGE
                    errorTv.visibility = View.VISIBLE
                    Toast.makeText(
                        context,
                        sharedValidation.errorMessage ?: PinContentFilter.SHARED_TIP_SENSITIVE_MESSAGE,
                        Toast.LENGTH_LONG,
                    ).show()
                    return@setOnClickListener
                }
                val shareProblem = if (canShare) SharedNotes.problemWith(sharedTipText) else null
                if (shareProblem != null) {
                    errorTv.text = shareProblem
                    errorTv.visibility = View.VISIBLE
                    return@setOnClickListener
                }
                errorTv.visibility = View.GONE
                val hadShared = !(savedPin.sharedTip ?: savedPin.notes).isNullOrBlank()
                val tagsChanged = tagChips != null && tagChips.selected() != savedPin.tags
                if (sharedTipText.isNotEmpty() || privateText.isNotEmpty() || hadShared || tagsChanged) {
                    val updated = DoorstepPinStore.updatePin(
                        context = context,
                        id = savedPin.id,
                        sharedTip = sharedTipText,
                        privateNote = privateText.ifBlank { null },
                        tags = tagChips?.selected(),
                    )
                    val shareResult = updated?.let { SharedNotes.publish(context, it) }
                    val combinedQuickNote = listOfNotNull(
                        sharedTipText.ifBlank { null },
                        privateText.ifBlank { null },
                    ).joinToString(" · ")
                    if (combinedQuickNote.isNotEmpty()) {
                        ShiftStateStore.recordQuickNote(
                            context = context,
                            noteText = combinedQuickNote,
                            addressOrDrop = savedPin.addressKey,
                            platform = savedPin.platform,
                            lat = savedPin.lat,
                            lng = savedPin.lng,
                        )
                    }
                    Toast.makeText(context, shareResult ?: "Pin saved", Toast.LENGTH_LONG).show()
                }
                dismissInlineModalInternal()
                collapseMenuInternal()
            }
        }
        buttonRow.addView(saveBtn)
        card.addView(buttonRow)

        val widthPx = resolveInlineModalWidthPx(context.resources.displayMetrics.widthPixels, density)
        val modalParams = WindowManager.LayoutParams(
            widthPx,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            OverlayFocusPolicy.resolveInlineModalFlags(focusable = true),
            PixelFormat.TRANSLUCENT,
        ).apply {
            // With the warning buttons the card is taller, so it starts high enough to clear the keyboard
            gravity = if (canShare) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER
            if (canShare) y = (40f * density).toInt()
            dimAmount = 0.50f
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
        }

        card.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_OUTSIDE) {
                dismissInlineModalInternal()
                collapseMenuInternal()
                true
            } else {
                false
            }
        }

        try {
            wm.addView(card, modalParams)
            inlineModalView = card
            noteInput.post {
                noteInput.requestFocus()
                noteInput.setSelection(noteInput.text?.length ?: 0)
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(noteInput, InputMethodManager.SHOW_IMPLICIT)
            }
        } catch (_: Exception) {
            dismissInlineModalInternal()
        }
    }

    private fun buildShareTray(context: Context, density: Float): View {
        val tray = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = (6f * density).toInt() }
        }

        val zoneInviteBtn = TextView(context).apply {
            text = "Invite Zone (X/5)"
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF34D399.toInt())
            minHeight = (44f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0x2210B981)
                setStroke((1f * density).toInt().coerceAtLeast(1), 0x8810B981.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginEnd = (6f * density).toInt() }
            setOnClickListener {
                launchNativeZoneUnlockShare(context)
            }
        }
        tray.addView(zoneInviteBtn)

        val bragCardBtn = TextView(context).apply {
            text = "Shift Brag Card"
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF7DD3FC.toInt())
            minHeight = (44f * density).toInt()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0x2238BDF8)
                setStroke((1f * density).toInt().coerceAtLeast(1), 0x8838BDF8.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                0,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            )
            setOnClickListener {
                collapseMenuInternal()
                GigCompanionBridge.openTwa(
                    context = context,
                    uri = Uri.parse("${GigCompanionBridge.PWA_APP_URL}?tab=perks"),
                    quickAction = "share_zone",
                )
            }
        }
        tray.addView(bragCardBtn)
        return tray
    }

    private fun toggleShareTray() {
        val tray = shareTrayView ?: return
        val nextVisible = tray.visibility != View.VISIBLE
        tray.visibility = if (nextVisible) View.VISIBLE else View.GONE
        if (nextVisible) {
            cashTipTrayView?.visibility = View.GONE
        }
    }

    private fun launchNativeZoneUnlockShare(context: Context) {
        collapseMenuInternal()
        val snapshot = ShiftStateStore.read(context)
        val zoneSlug = OverlayShareHelper.resolveCoarseZoneSlug(snapshot.lastGeohash)
        val shareText = OverlayShareHelper.buildZoneUnlockShareMessage(zoneSlug)
        try {
            context.startActivity(OverlayShareHelper.buildShareTextIntent(shareText))
        } catch (_: Exception) {
            Toast.makeText(context, "Unable to open share sheet", Toast.LENGTH_SHORT).show()
        }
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

    private fun buildGoogleMapsJumpChip(
        context: Context,
        density: Float,
    ): View {
        return TextView(context).apply {
            text = "Maps"
            textSize = 11f
            gravity = Gravity.CENTER
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF6EE7B7.toInt())
            minHeight = (40f * density).toInt()
            setPadding((6f * density).toInt(), (4f * density).toInt(), (6f * density).toInt(), (4f * density).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(0xFF131A29.toInt())
                setStroke((1f * density).toInt().coerceAtLeast(1), 0xFF34D399.toInt())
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
                val launched = MultiAppLauncher.launchGoogleMaps(context)
                if (!launched) {
                    Toast.makeText(
                        context,
                        DoubleTapAppToggleController.NO_GOOGLE_MAPS_TOAST,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    private fun toggleCashTipTray() {
        val tray = cashTipTrayView ?: return
        val nextVisible = tray.visibility != View.VISIBLE
        tray.visibility = if (nextVisible) View.VISIBLE else View.GONE
        if (nextVisible) {
            shareTrayView?.visibility = View.GONE
        }
    }

    /** Same as Pin in the quick menu. Main thread only. */
    fun pinThisSpot(context: Context) = handlePinThisSpotWithInlineNote(context)

    private fun handlePinThisSpotWithInlineNote(context: Context) {
        collapseMenuInternal()
        val snapshot = ShiftStateStore.read(context)
        val hasRecentFix = snapshot.lastLat != null &&
            snapshot.lastLng != null &&
            (System.currentTimeMillis() - snapshot.lastFixAtMs) <= 120_000L &&
            DoorstepPinStore.isValidCoordinate(snapshot.lastLat, snapshot.lastLng)

        if (hasRecentFix) {
            val trip = ActiveTripStore.currentDropOff()
            val savedPin = DoorstepPinStore.upsertPin(
                context = context,
                addressKey = trip?.addressKey,
                lat = snapshot.lastLat!!,
                lng = snapshot.lastLng!!,
                platform = snapshot.platform,
                privateNote = trip?.let(DropOffPinDraft::noteFor),
            )
            Toast.makeText(context, "Spot pinned!", Toast.LENGTH_SHORT).show()
            showInlinePinNoteModal(context, savedPin)
            return
        }

        NativeLocationHelper.fetchFreshOrCachedFix(context) { fix ->
            if (fix != null && DoorstepPinStore.isValidCoordinate(fix.lat, fix.lng)) {
                val trip = ActiveTripStore.currentDropOff()
                val savedPin = DoorstepPinStore.upsertPin(
                    context = context,
                    addressKey = trip?.addressKey,
                    lat = fix.lat,
                    lng = fix.lng,
                    platform = snapshot.platform,
                    privateNote = trip?.let(DropOffPinDraft::noteFor),
                )
                Toast.makeText(context, "Spot pinned!", Toast.LENGTH_SHORT).show()
                mainHandler.post {
                    showInlinePinNoteModal(context, savedPin)
                }
            } else {
                Toast.makeText(context, "GPS unavailable right now", Toast.LENGTH_SHORT).show()
            }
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
        shareTrayView = null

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
        FloatingMapsCardManager.dismiss()
        FloatingMapsCardManager.unhide()
        mainHandler.removeCallbacks(foregroundWatchRunnable)
        lastWatchedForegroundPkg = null
        lastRenderedVisual = null
        isCapturingBugReport = false
        isDraggingBubble = false
        FloatingOfferOverlayManager.setTemporarilyHidden(false)
        gestureController?.reset()
        gestureController = null
        pendingSingleTapRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingSingleTapRunnable = null
        dismissInlineModalInternal()
        collapseMenuInternal()
        val wm = windowManager
        val icon = iconView
        iconView = null
        iconImageView = null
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

    private const val FOREGROUND_WATCH_INTERVAL_MS = 750L
    private const val SCREENSHOT_FRAME_SETTLE_MS = 60L
    private const val OVERLAY_SYNC_COOLDOWN_MS = 2_000L
}
