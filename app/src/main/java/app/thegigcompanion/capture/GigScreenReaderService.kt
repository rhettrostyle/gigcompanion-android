package app.thegigcompanion.capture

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.location.ShiftLaunchPromptNotifier
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.overlay.FloatingOfferOverlayManager
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import app.thegigcompanion.capture.overlay.OfferOverlayMapper
import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.GrubhubParser
import app.thegigcompanion.capture.parsers.InstacartParser
import app.thegigcompanion.capture.parsers.SparkParser
import app.thegigcompanion.capture.parsers.UberEatsParser
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.util.Locale

/**
 * Pure, testable controller for v1.3 Silent GPS-on-Completion capture.
 *
 * Strictly gated by `isShiftActive == true`. Detects delivery-completion screen cues or
 * `ACTIVE_TRIP -> IDLE_WAITING` transitions on allowlisted gig apps to request one fresh
 * `device_gps` fix (`accuracyMeters <= 25.0`) with ZERO photo scraping and ZERO raw screen
 * text stored.
 */
class CompletionGpsTrigger(
    private val registry: OfferParserRegistry = OfferParserRegistry(
        listOf(
            DoorDashParser(),
            UberEatsParser(),
            InstacartParser(),
            GrubhubParser(),
            SparkParser(),
        ),
    ),
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
) {
    private val lastStateByPlatform = LinkedHashMap<GigPlatform, ScreenState>()
    private val lastTriggerAtMsByPlatform = LinkedHashMap<GigPlatform, Long>()

    /**
     * Returns the triggering [GigPlatform] when a delivery-completion transition occurs
     * while `isShiftActive == true`, or `null` otherwise.
     */
    fun shouldRequestCompletionGps(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): GigPlatform? {
        if (!isShiftActive) return null
        val platform = GigPlatform.fromPackage(context.packageName) ?: return null

        val parser = registry.parserFor(platform)
        val currentState = parser?.detectScreenState(context) ?: ScreenState.OTHER
        val previousState = lastStateByPlatform[platform]
        lastStateByPlatform[platform] = currentState

        val joinedLower = buildString {
            context.windowTitle?.let { append(it).append(' ') }
            context.visibleTexts.forEach { append(it).append(' ') }
            context.viewIdToText.values.forEach { append(it).append(' ') }
        }.lowercase(Locale.US)

        val matchedCompletionCue = COMPLETION_CUES.any { cue -> joinedLower.contains(cue) }
        val transitionedActiveToIdle =
            previousState == ScreenState.ACTIVE_TRIP && currentState == ScreenState.IDLE_WAITING

        if (!matchedCompletionCue && !transitionedActiveToIdle) {
            return null
        }

        val lastTriggerMs = lastTriggerAtMsByPlatform[platform]
        if (lastTriggerMs != null && (context.capturedAtMs - lastTriggerMs) < cooldownMs) {
            return null
        }

        lastTriggerAtMsByPlatform[platform] = context.capturedAtMs
        return platform
    }

    /**
     * Converts a fresh `device_gps` fix captured on delivery completion into an anonymized
     * pin candidate if and only if `accuracyMeters <= 25.0` and coordinates are valid.
     * Stores ZERO photo and ZERO raw screen text.
     */
    fun buildCompletionPinCandidate(fix: DeviceGpsFix?): AnonymizedPinCandidate? {
        if (fix == null || !PinCaptureCoordinator.isValidCoordinate(fix.lat, fix.lng)) {
            return null
        }
        if (!fix.accuracyMeters.isFinite() ||
            fix.accuracyMeters < 0.0 ||
            fix.accuracyMeters > PinCaptureCoordinator.MAX_ACCURACY_METERS
        ) {
            return null
        }
        return AnonymizedPinCandidate(
            latitude = fix.lat,
            longitude = fix.lng,
            accuracyMeters = fix.accuracyMeters,
            pinType = PinType.ENTRANCE,
            source = PinSource.DEVICE_GPS,
            capturedAtMs = fix.capturedAtMs,
        )
    }

    fun reset() {
        lastStateByPlatform.clear()
        lastTriggerAtMsByPlatform.clear()
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 30_000L

        private val COMPLETION_CUES = listOf(
            "take a photo",
            "complete delivery steps",
            "confirm delivery",
            "complete delivery",
            "mark as delivered",
            "drop-off complete",
            "delivery complete",
        )
    }
}

/**
 * Read-only v1.3 AccessibilityService for DoorDash, Uber Eats, Instacart, Grubhub, and Walmart Spark.
 *
 * Strictly read-only (Play Policy compliant):
 * - `canPerformGestures="false"`, `isAccessibilityTool` unset (false).
 * - Zero gesture injection, zero auto-tapping.
 * - Zero camera frame or drop-off photo scraping from gig apps.
 * - Zero raw screen text logging or persistence.
 * - Floating Offer Overlay and Silent GPS-on-completion are gated strictly on
 *   `ShiftStateStore.read(this).isActive == true`.
 */
class GigScreenReaderService : AccessibilityService() {

    private val parserRegistry = OfferParserRegistry(
        listOf(
            DoorDashParser(),
            UberEatsParser(),
            InstacartParser(),
            GrubhubParser(),
            SparkParser(),
        ),
    )
    private val offerStateTracker = OfferStateTracker(registry = parserRegistry)
    private val completionGpsTrigger = CompletionGpsTrigger(registry = parserRegistry)
    private val contentDebouncer = AccessibilityEventDebouncer(
        debounceWindowMs = AccessibilityEventDebouncer.DEFAULT_DEBOUNCE_MS,
    )
    private var lastActiveShiftId: String? = null

    @Volatile
    var onAnonymizedCompletionPin: ((GigPlatform, AnonymizedPinCandidate) -> Unit)? = null

    @Volatile
    var onDoorDashCompletionReconciled: ((ResolvedOfferEvent) -> Unit)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        AutoCaptureDiagnostics.setAccessibilityBound(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        val platform = GigPlatform.fromPackage(pkg)
        if (platform == null) {
            AutoCaptureDiagnostics.recordNonAllowlistedDrop()
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                FloatingOfferOverlayManager.dismiss()
            }
            return
        }

        val shiftSnapshot = ShiftStateStore.read(this)
        if (!shiftSnapshot.isActive) {
            FloatingOfferOverlayManager.dismiss()
            FloatingQuickMenuManager.dismiss()
            // Opt-in off-duty gig-app launch prompt: strictly TYPE_WINDOW_STATE_CHANGED only;
            // NEVER reads rootInActiveWindow / offer content and NEVER silently starts ShiftLocationService.
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                maybePromptShiftOnGigAppOpen(pkg, platform)
            }
            AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", "Ignored: off-duty")
            return
        }
        if (!FloatingQuickMenuManager.isShowing()) {
            FloatingQuickMenuManager.show(this, isShiftActive = true)
        }
        if (shiftSnapshot.shiftId != lastActiveShiftId) {
            offerStateTracker.resetShift()
            contentDebouncer.reset()
            lastActiveShiftId = shiftSnapshot.shiftId
        }

        val nowMs = System.currentTimeMillis()
        val isContentBurst = event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        if (!contentDebouncer.shouldProcess(pkg, isContentBurst, nowMs)) {
            return
        }

        val root = rootInActiveWindow
        if (root == null) {
            AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", "Ignored: null active window")
            return
        }
        val visibleTexts = ArrayList<String>(64)
        val viewIdToText = LinkedHashMap<String, String>(40)
        collectVisibleTexts(root, visibleTexts, viewIdToText, depth = 0)

        val screenContext = ScreenReadContext(
            packageName = pkg,
            capturedAtMs = nowMs,
            windowTitle = event.className?.toString(),
            visibleTexts = visibleTexts,
            viewIdToText = viewIdToText,
            sourceEventType = event.eventType,
        )

        // Track read-only offer state transitions & gated DoorDash completion summaries in-memory
        val resolvedEvent = offerStateTracker.onScreenRead(
            context = screenContext,
            isShiftActive = shiftSnapshot.isActive,
        )
        if (resolvedEvent?.outcome == OfferOutcome.ACCEPTED) {
            ShiftStateStore.recordAcceptedOffer(
                context = this,
                offer = resolvedEvent.offer,
                acceptedAtMs = resolvedEvent.resolvedAtMs,
            )
            FloatingOfferOverlayManager.dismissIfPlatform(platform)
            val payoutStr = resolvedEvent.offer.payoutUsd
                ?.let { String.format(Locale.US, "$%.2f", it) }
                ?: "offer"
            AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", "Accepted logged: $payoutStr")
        } else if (resolvedEvent?.outcome == OfferOutcome.DECLINED ||
            resolvedEvent?.outcome == OfferOutcome.TIMED_OUT
        ) {
            ShiftStateStore.recordDeclinedOffer(
                context = this,
                offer = resolvedEvent.offer,
                declinedAtMs = resolvedEvent.resolvedAtMs,
            )
            val payoutStr = resolvedEvent.offer.payoutUsd
                ?.let { String.format(Locale.US, "$%.2f", it) }
                ?: "offer"
            AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", "Declined logged: $payoutStr")
        }
        if (resolvedEvent?.outcome == OfferOutcome.COMPLETED &&
            resolvedEvent.completionSummary != null
        ) {
            ShiftStateStore.recordDoorDashCompletion(
                context = this,
                summary = resolvedEvent.completionSummary,
            )
            val totalStr = resolvedEvent.completionSummary.offerPayout
                ?.let { String.format(Locale.US, "$%.2f", it) }
                ?: "summary"
            AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", "Completion: $totalStr")
            onDoorDashCompletionReconciled?.invoke(resolvedEvent)
        }

        // Drive non-blocking floating Offer Overlay strictly while shift is active
        val parser = parserRegistry.parserFor(platform)
        val detectedState = parser?.detectScreenState(screenContext) ?: ScreenState.OTHER
        if (detectedState == ScreenState.OFFER_CARD) {
            val activeOffer = offerStateTracker.getPendingOffer(platform)
            if (activeOffer == null) {
                AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", "Parse failed: no offer snapshot")
            } else {
                val evaluation = OfferEvaluator.evaluate(
                    offer = activeOffer,
                    vehiclePreset = shiftSnapshot.vehiclePreset,
                    wearRatePerMileUsd = ShiftStateStore.getWearRatePerMileUsd(this),
                )
                val parseReason = AutoCaptureDiagnostics.formatOfferParseReason(activeOffer)
                if (evaluation != null) {
                    val overlayState = OfferOverlayMapper.toOverlayState(
                        offer = activeOffer,
                        evaluation = evaluation,
                        savedPins = DoorstepPinStore.readSavedPins(this),
                    )
                    val shown = FloatingOfferOverlayManager.show(
                        context = this,
                        platform = platform,
                        state = overlayState,
                        isShiftActive = shiftSnapshot.isActive,
                        onLogAccepted = {
                            val acceptedNowMs = System.currentTimeMillis()
                            val manualResolved = offerStateTracker.markOfferAcceptedManually(
                                platform = platform,
                                observedAtMs = acceptedNowMs,
                                fallbackOffer = activeOffer,
                            )
                            val offerToLog = manualResolved?.offer ?: activeOffer
                            ShiftStateStore.recordAcceptedOffer(
                                context = this@GigScreenReaderService,
                                offer = offerToLog,
                                acceptedAtMs = acceptedNowMs,
                            )
                            Toast.makeText(
                                this@GigScreenReaderService,
                                "Accepted offer logged to shift",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                    )
                    AutoCaptureDiagnostics.recordAllowlistedEvent(
                        pkg,
                        "a11y",
                        if (shown) parseReason else "$parseReason · Overlay blocked",
                    )
                } else {
                    AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", parseReason)
                }
            }
        } else if (detectedState == ScreenState.ACTIVE_TRIP || detectedState == ScreenState.IDLE_WAITING) {
            // Dismiss only on explicit transition off the offer card (never on transient OTHER redraws)
            FloatingOfferOverlayManager.dismissIfPlatform(platform)
            if (resolvedEvent?.outcome != OfferOutcome.COMPLETED &&
                resolvedEvent?.outcome != OfferOutcome.ACCEPTED &&
                resolvedEvent?.outcome != OfferOutcome.DECLINED &&
                resolvedEvent?.outcome != OfferOutcome.TIMED_OUT
            ) {
                AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", "State: ${detectedState.name}")
            }
        }

        // Silent GPS-on-completion (strictly gated by active shift; zero photo, zero raw text stored)
        val completedPlatform = completionGpsTrigger.shouldRequestCompletionGps(
            context = screenContext,
            isShiftActive = shiftSnapshot.isActive,
        )
        if (completedPlatform != null) {
            requestSingleFreshCompletionFix(completedPlatform)
        }
    }

    override fun onInterrupt() {
        FloatingOfferOverlayManager.dismiss()
        FloatingQuickMenuManager.dismiss()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AutoCaptureDiagnostics.setAccessibilityBound(false)
        FloatingOfferOverlayManager.dismiss()
        FloatingQuickMenuManager.dismiss()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AutoCaptureDiagnostics.setAccessibilityBound(false)
        FloatingOfferOverlayManager.dismiss()
        FloatingQuickMenuManager.dismiss()
        super.onDestroy()
    }

    private fun maybePromptShiftOnGigAppOpen(packageName: String, platform: GigPlatform) {
        val nowMs = System.currentTimeMillis()
        val decision = ShiftLaunchPromptEvaluator.evaluate(
            ShiftLaunchPromptInput(
                packageName = packageName,
                isWindowStateChanged = true,
                isShiftActive = false,
                isOptInEnabled = ShiftStateStore.isPromptShiftOnGigAppOpenEnabled(this),
                nowMs = nowMs,
                cooldownUntilMs = ShiftStateStore.getGigAppLaunchPromptCooldownUntilMs(
                    this,
                    platform.wireKey,
                ),
                lastPostedAtMs = ShiftStateStore.getGigAppLaunchPromptLastPostedAtMs(
                    this,
                    platform.wireKey,
                ),
            ),
        )
        if (!decision.shouldPrompt) return
        if (ShiftLaunchPromptNotifier.postPrompt(this, decision)) {
            ShiftStateStore.setGigAppLaunchPromptLastPostedAtMs(this, platform.wireKey, nowMs)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestSingleFreshCompletionFix(platform: GigPlatform) {
        try {
            val client = LocationServices.getFusedLocationProviderClient(this)
            val cts = CancellationTokenSource()
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                .addOnSuccessListener { loc ->
                    if (loc == null) return@addOnSuccessListener
                    val speedMph = if (loc.hasSpeed()) loc.speed * 2.236936 else 0.0
                    val fix = DeviceGpsFix(
                        lat = loc.latitude,
                        lng = loc.longitude,
                        accuracyMeters = loc.accuracy.toDouble(),
                        speedMph = speedMph,
                        capturedAtMs = System.currentTimeMillis(),
                    )
                    val candidate = completionGpsTrigger.buildCompletionPinCandidate(fix)
                    if (candidate != null) {
                        onAnonymizedCompletionPin?.invoke(platform, candidate)
                    }
                }
        } catch (_: SecurityException) {
            // Permission not granted — silently ignore.
        }
    }

    private fun collectVisibleTexts(
        node: AccessibilityNodeInfo?,
        texts: MutableList<String>,
        viewIdToText: MutableMap<String, String>,
        depth: Int,
    ) {
        if (node == null || depth > 24 || texts.size >= 140) return
        val label = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val value = label.ifEmpty { desc }
        if (value.isNotEmpty()) {
            texts.add(value)
            val viewId = node.viewIdResourceName
            if (!viewId.isNullOrBlank() && !viewIdToText.containsKey(viewId)) {
                viewIdToText[viewId] = value
            }
        }
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            collectVisibleTexts(child, texts, viewIdToText, depth + 1)
        }
    }
}
