package app.thegigcompanion.capture

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import app.thegigcompanion.android.auto.TripContent
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import app.thegigcompanion.android.feedback.FeedbackAttachment
import app.thegigcompanion.android.location.AutoSavedPinNotifier
import app.thegigcompanion.android.location.NativeLocationHelper
import app.thegigcompanion.android.location.ShiftLaunchPromptNotifier
import app.thegigcompanion.android.location.ShiftLocationService
import app.thegigcompanion.android.location.ShiftStateStore
import app.thegigcompanion.capture.overlay.CapturedNodeEntry
import app.thegigcompanion.capture.overlay.FloatingOfferOverlayManager
import app.thegigcompanion.capture.overlay.FloatingPinApproachOverlayManager
import app.thegigcompanion.capture.overlay.FloatingQuickMenuManager
import app.thegigcompanion.capture.overlay.OfferOverlayMapper
import app.thegigcompanion.capture.overlay.OverlayBugReportHelper
import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.GrubhubParser
import app.thegigcompanion.capture.parsers.InstacartParser
import app.thegigcompanion.capture.parsers.SparkParser
import app.thegigcompanion.capture.parsers.UberEatsParser
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.Locale

data class OverlayScreenBugCapture(
    val foregroundPackage: String,
    val sanitizedNodeDump: String,
    val lastParserState: String,
    val screenshot: FeedbackAttachment?,
)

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
            "handed order to customer",
            "submit photo",
            "photo submitted",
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
    private val autoPinLock = Any()
    private val lastAutoPinAttemptAtMsByPlatform = LinkedHashMap<GigPlatform, Long>()

    @Volatile
    var onAnonymizedCompletionPin: ((GigPlatform, AnonymizedPinCandidate) -> Unit)? = null

    @Volatile
    var onPassivePrivatePinAutoSaved: ((DoorstepPinRecord) -> Unit)? = null

    @Volatile
    var onDoorDashCompletionReconciled: ((ResolvedOfferEvent) -> Unit)? = null

    @Volatile
    var onOrderCompletionReconciled: ((ResolvedOfferEvent) -> Unit)? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeServiceRef = WeakReference(this)
        AutoCaptureDiagnostics.setAccessibilityBound(true)
        offerStateTracker.onOrderCompletionEnriched = { dedupeKey, enrichedSummary ->
            ShiftStateStore.upsertCompletedOrderBreakdown(
                context = this,
                dedupeKey = dedupeKey,
                summary = enrichedSummary,
            )
            if (FloatingQuickMenuManager.isGigCompanionForegrounded()) {
                FloatingQuickMenuManager.syncOverlayStateToTwa(this, force = true)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
        val isWindowTransition = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED
        val activeWindowPkg = getCurrentForegroundPackage()
        if (isWindowTransition || (pkg != null && (activeWindowPkg == null || activeWindowPkg == pkg))) {
            val foregroundPkg = activeWindowPkg ?: pkg
            if (!foregroundPkg.isNullOrBlank()) {
                FloatingQuickMenuManager.onForegroundPackageChanged(
                    packageName = foregroundPkg,
                    isWindowStateChanged = isWindowTransition,
                    context = this,
                )
            }
        }
        if (pkg == null) return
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
            FloatingPinApproachOverlayManager.dismiss()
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
            ActiveTripStore.clear()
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
        } else if (resolvedEvent?.outcome == OfferOutcome.UNASSIGNED) {
            val penalized = resolvedEvent.unassignPenalized ?: true
            val cancelPay = resolvedEvent.cancelPay
            if (cancelPay != null && resolvedEvent.isLateCancelPay) {
                ShiftStateStore.recordLateCancelPay(this, resolvedEvent.offer, cancelPay)
            } else {
                ShiftStateStore.recordUnassignedOffer(
                    context = this,
                    offer = resolvedEvent.offer,
                    unassignedAtMs = resolvedEvent.resolvedAtMs,
                    penalized = penalized,
                    storeDwellSec = resolvedEvent.storeDwellSec,
                    cancelPay = cancelPay,
                )
            }
            if (FloatingQuickMenuManager.isGigCompanionForegrounded()) {
                FloatingQuickMenuManager.syncOverlayStateToTwa(this, force = true)
            }
            val label = if (penalized) "Unassigned logged" else "Unassign or cancellation logged (no CR impact)"
            AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", label)
        }
        var handledCompletionAutoPin = false
        if (resolvedEvent?.outcome == OfferOutcome.COMPLETED &&
            resolvedEvent.completionSummary != null
        ) {
            ShiftStateStore.recordDoorDashCompletion(
                context = this,
                summary = resolvedEvent.completionSummary,
                actualMinutes = resolvedEvent.actualMinutes,
                estimatedMinutes = resolvedEvent.estimatedMinutes,
                merchantName = resolvedEvent.offer.merchantName,
                storeDwellSec = resolvedEvent.storeDwellSec,
            )
            if (FloatingQuickMenuManager.isGigCompanionForegrounded()) {
                FloatingQuickMenuManager.syncOverlayStateToTwa(this, force = true)
            }
            val totalStr = resolvedEvent.completionSummary.offerPayout
                ?.let { String.format(Locale.US, "$%.2f", it) }
                ?: "summary"
            AutoCaptureDiagnostics.recordAllowlistedEvent(pkg, "a11y", "Completion: $totalStr")
            onDoorDashCompletionReconciled?.invoke(resolvedEvent)
            onOrderCompletionReconciled?.invoke(resolvedEvent)
            triggerPassivePrivatePinAutoSave(
                platform = platform,
                pkg = pkg,
                merchantName = resolvedEvent.offer.merchantName,
                dropoffHint = resolvedEvent.offer.dropoffHint,
            )
            handledCompletionAutoPin = true
        } else if (resolvedEvent?.outcome == OfferOutcome.COMPLETED &&
            resolvedEvent.orderCompletion != null
        ) {
            ShiftStateStore.recordOrderCompletion(
                context = this,
                summary = resolvedEvent.orderCompletion,
                reconciledMiles = resolvedEvent.offer.miles,
                actualMinutes = resolvedEvent.actualMinutes,
                estimatedMinutes = resolvedEvent.estimatedMinutes,
                merchantName = resolvedEvent.offer.merchantName,
                storeDwellSec = resolvedEvent.storeDwellSec,
            )
            if (FloatingQuickMenuManager.isGigCompanionForegrounded()) {
                FloatingQuickMenuManager.syncOverlayStateToTwa(this, force = true)
            }
            val totalStr = resolvedEvent.orderCompletion.payoutUsd
                ?.let { String.format(Locale.US, "$%.2f", it) }
                ?: "summary"
            AutoCaptureDiagnostics.recordAllowlistedEvent(
                pkg,
                "a11y",
                "Completion (${resolvedEvent.orderCompletion.platform}): $totalStr",
            )
            onOrderCompletionReconciled?.invoke(resolvedEvent)
            triggerPassivePrivatePinAutoSave(
                platform = platform,
                pkg = pkg,
                merchantName = resolvedEvent.offer.merchantName,
                dropoffHint = resolvedEvent.offer.dropoffHint,
            )
            handledCompletionAutoPin = true
        }

        // Drive non-blocking floating Offer Overlay strictly while shift is active
        val parser = parserRegistry.parserFor(platform)
        val detectedState = parser?.detectScreenState(screenContext) ?: ScreenState.OTHER
        lastObservedScreenState = "${platform.displayName}:${detectedState.name}"
        updateActiveTrip(platform, screenContext, detectedState, resolvedEvent?.outcome)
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
                    CapturedOfferAnnouncer.announce(
                        context = this,
                        offer = activeOffer,
                        evaluation = evaluation,
                        isShiftActive = shiftSnapshot.isActive,
                    )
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
                resolvedEvent?.outcome != OfferOutcome.TIMED_OUT &&
                resolvedEvent?.outcome != OfferOutcome.UNASSIGNED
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
            val activeOffer = offerStateTracker.getActiveAcceptedOffer(completedPlatform)
            requestSingleFreshCompletionFix(
                platform = completedPlatform,
                pkg = pkg,
                allowPassiveAutoSave = !handledCompletionAutoPin,
                merchantName = activeOffer?.merchantName,
                dropoffHint = activeOffer?.dropoffHint,
            )
        }
    }

    /** Keeps the car screen's current stop up to date. In memory only; see [ActiveTripStore]. */
    private fun updateActiveTrip(
        platform: GigPlatform,
        screenContext: ScreenReadContext,
        state: ScreenState,
        outcome: OfferOutcome?,
    ) {
        if (outcome == OfferOutcome.COMPLETED || outcome == OfferOutcome.UNASSIGNED ||
            state == ScreenState.IDLE_WAITING
        ) {
            ActiveTripStore.clear(platform)
        } else if (state == ScreenState.ACTIVE_TRIP) {
            val accepted = offerStateTracker.getActiveAcceptedOffers(platform)
            TripScreenParser.parse(
                context = screenContext,
                platform = platform,
                acceptedStoreNames = accepted.map { it.merchantName },
                includeCustomerDetails = ShiftStateStore.isCarCustomerDetailsEnabled(this),
                findSavedPinId = { TripContent.pinAtAddress(it, DoorstepPinStore.readSavedPins(this))?.id },
            )?.let { trip ->
                // Leave pay out unless every order's pay is known, so the total is never short.
                val pays = accepted.mapNotNull { it.payoutUsd }
                ActiveTripStore.update(
                    trip.copy(
                        payUsd = pays.sum().takeIf { pays.isNotEmpty() && pays.size == accepted.size },
                        orderCount = accepted.size.coerceAtLeast(1),
                    ),
                )
            }
        }
    }

    override fun onInterrupt() {
        FloatingOfferOverlayManager.dismiss()
        FloatingPinApproachOverlayManager.dismiss()
        FloatingQuickMenuManager.dismiss()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeServiceRef?.get() === this) {
            activeServiceRef = null
        }
        AutoCaptureDiagnostics.setAccessibilityBound(false)
        FloatingOfferOverlayManager.dismiss()
        FloatingPinApproachOverlayManager.dismiss()
        FloatingQuickMenuManager.dismiss()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeServiceRef?.get() === this) {
            activeServiceRef = null
        }
        AutoCaptureDiagnostics.setAccessibilityBound(false)
        FloatingOfferOverlayManager.dismiss()
        FloatingPinApproachOverlayManager.dismiss()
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
    private fun requestSingleFreshCompletionFix(
        platform: GigPlatform,
        pkg: String,
        allowPassiveAutoSave: Boolean = true,
        merchantName: String? = null,
        dropoffHint: String? = null,
    ) {
        val shouldTryPassivePin = allowPassiveAutoSave &&
            ShiftStateStore.isAutoSavePrivatePinOnDropOffEnabled(this) &&
            claimPassiveAutoPinAttempt(platform)
        try {
            val client = LocationServices.getFusedLocationProviderClient(this)
            val cts = CancellationTokenSource()
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                .addOnSuccessListener { loc ->
                    val fix = if (loc != null) {
                        val speedMph = if (loc.hasSpeed()) loc.speed * 2.236936 else 0.0
                        DeviceGpsFix(
                            lat = loc.latitude,
                            lng = loc.longitude,
                            accuracyMeters = loc.accuracy.toDouble(),
                            speedMph = speedMph,
                            capturedAtMs = System.currentTimeMillis(),
                        )
                    } else {
                        null
                    }
                    if (fix != null) {
                        val candidate = completionGpsTrigger.buildCompletionPinCandidate(fix)
                        if (candidate != null) {
                            onAnonymizedCompletionPin?.invoke(platform, candidate)
                        }
                    }
                    if (shouldTryPassivePin) {
                        evaluateAndSavePassivePrivatePin(
                            platform = platform,
                            pkg = pkg,
                            fix = fix ?: readCachedAccurateShiftFix(),
                            merchantName = merchantName,
                            dropoffHint = dropoffHint,
                        )
                    }
                }
                .addOnFailureListener {
                    if (shouldTryPassivePin) {
                        evaluateAndSavePassivePrivatePin(
                            platform = platform,
                            pkg = pkg,
                            fix = readCachedAccurateShiftFix(),
                            merchantName = merchantName,
                            dropoffHint = dropoffHint,
                        )
                    }
                }
        } catch (_: SecurityException) {
            // Permission not granted — silently ignore.
        }
    }

    @SuppressLint("MissingPermission")
    private fun triggerPassivePrivatePinAutoSave(
        platform: GigPlatform,
        pkg: String,
        merchantName: String?,
        dropoffHint: String?,
    ) {
        if (!ShiftStateStore.isAutoSavePrivatePinOnDropOffEnabled(this)) return
        if (!claimPassiveAutoPinAttempt(platform)) return

        try {
            val client = LocationServices.getFusedLocationProviderClient(this)
            val cts = CancellationTokenSource()
            client.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                .addOnSuccessListener { loc ->
                    val fix = if (loc != null) {
                        val speedMph = if (loc.hasSpeed()) loc.speed * 2.236936 else 0.0
                        DeviceGpsFix(
                            lat = loc.latitude,
                            lng = loc.longitude,
                            accuracyMeters = loc.accuracy.toDouble(),
                            speedMph = speedMph,
                            capturedAtMs = System.currentTimeMillis(),
                        )
                    } else {
                        readCachedAccurateShiftFix()
                    }
                    evaluateAndSavePassivePrivatePin(
                        platform = platform,
                        pkg = pkg,
                        fix = fix,
                        merchantName = merchantName,
                        dropoffHint = dropoffHint,
                    )
                }
                .addOnFailureListener {
                    evaluateAndSavePassivePrivatePin(
                        platform = platform,
                        pkg = pkg,
                        fix = readCachedAccurateShiftFix(),
                        merchantName = merchantName,
                        dropoffHint = dropoffHint,
                    )
                }
        } catch (_: SecurityException) {
            // Permission not granted — silently ignore.
        }
    }

    private fun claimPassiveAutoPinAttempt(platform: GigPlatform): Boolean {
        val nowMs = System.currentTimeMillis()
        synchronized(autoPinLock) {
            val lastMs = lastAutoPinAttemptAtMsByPlatform[platform]
            if (lastMs != null && (nowMs - lastMs) < PASSIVE_AUTO_PIN_THROTTLE_MS) {
                return false
            }
            lastAutoPinAttemptAtMsByPlatform[platform] = nowMs
            return true
        }
    }

    private fun readCachedAccurateShiftFix(): DeviceGpsFix? {
        val cached = NativeLocationHelper.readCachedShiftFix(
            context = this,
            maxAgeMs = PassiveDropOffPinEvaluator.MAX_CACHED_FIX_AGE_MS,
        ) ?: return null
        val acc = cached.accuracyMeters?.toDouble() ?: return null
        return DeviceGpsFix(
            lat = cached.lat,
            lng = cached.lng,
            accuracyMeters = acc,
            capturedAtMs = cached.timestampMs,
        )
    }

    private fun evaluateAndSavePassivePrivatePin(
        platform: GigPlatform,
        pkg: String,
        fix: DeviceGpsFix?,
        merchantName: String?,
        dropoffHint: String?,
    ) {
        synchronized(autoPinLock) {
            val snap = ShiftStateStore.read(this)
            val decision = PassiveDropOffPinEvaluator.evaluate(
                PassiveDropOffPinInput(
                    isAutoSaveEnabled = snap.autoSavePrivatePinOnDropOff,
                    isShiftActive = snap.isActive,
                    fix = fix,
                    existingPins = DoorstepPinStore.readSavedPins(this),
                    platform = platform.displayName,
                    merchantName = merchantName,
                    dropoffHint = dropoffHint,
                ),
            )
            when (decision) {
                is PassiveDropOffPinDecision.SavePrivatePin -> {
                    val savedPin = DoorstepPinStore.upsertPin(
                        context = this,
                        addressKey = decision.addressKey,
                        lat = decision.lat,
                        lng = decision.lng,
                        label = decision.label,
                        notes = null,
                        platform = decision.platform,
                        sharedTip = null,
                        privateNote = null,
                        privateOnly = true,
                    )
                    ShiftLocationService.suppressApproachForRecentlySavedPin(savedPin.id)
                    AutoCaptureDiagnostics.recordAllowlistedEvent(
                        pkg,
                        "pin",
                        "Auto-saved private pin (${decision.accuracyMeters.toInt()}m)",
                    )
                    AutoSavedPinNotifier.notifyAutoSavedPin(this, savedPin)
                    onPassivePrivatePinAutoSaved?.invoke(savedPin)
                }
                is PassiveDropOffPinDecision.Skip -> {
                    if (snap.autoSavePrivatePinOnDropOff &&
                        decision.reason != PassiveDropOffPinEvaluator.REASON_TOGGLE_OFF
                    ) {
                        AutoCaptureDiagnostics.recordAllowlistedEvent(
                            pkg,
                            "pin",
                            "Auto-pin skipped: ${decision.reason}",
                        )
                    }
                }
            }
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

    /**
     * Read-only lookup of the currently active window's package name (if available).
     * Used strictly by the floating shortcut double-tap toggle to know whether GigCompanion
     * or a gig app is currently in the foreground.
     */
    fun getCurrentForegroundPackage(): String? {
        return try {
            rootInActiveWindow?.packageName?.toString()?.trim()?.ifEmpty { null }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * User-initiated read-only bug capture invoked strictly when the driver taps "Report Bug"
     * in the floating shortcut overlay (after overlays are hidden for one frame):
     * - Grabs a PII-sanitized `AccessibilityNodeInfo` tree dump of the active screen.
     * - Captures a compressed screenshot via `AccessibilityService.takeScreenshot()` on API 30+,
     *   falling back gracefully to `screenshot = null` if unsupported or denied.
     */
    fun captureUserInitiatedBugSnapshot(
        onComplete: (OverlayScreenBugCapture) -> Unit,
    ) {
        val root = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        val diag = AutoCaptureDiagnostics.read()
        val fgPkg = root?.packageName?.toString()?.trim()?.ifEmpty { null }
            ?: diag.lastAllowlistedPackage
            ?: "unknown"

        val capturedNodes = ArrayList<CapturedNodeEntry>(96)
        if (root != null) {
            collectCapturedNodes(root, capturedNodes, depth = 0)
        }
        val sanitizedDump = OverlayBugReportHelper.formatSanitizedNodeTree(capturedNodes)
        val parserSummary = buildString {
            lastObservedScreenState?.let { append(it) }
            val outcome = diag.lastOutcomeReason?.takeIf { it.isNotBlank() }
            if (outcome != null) {
                if (isNotEmpty()) append(" · ")
                append(outcome)
            }
            if (isEmpty()) append("none")
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onComplete(
                OverlayScreenBugCapture(
                    foregroundPackage = fgPkg,
                    sanitizedNodeDump = sanitizedDump,
                    lastParserState = parserSummary,
                    screenshot = null,
                ),
            )
            return
        }

        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshotResult: ScreenshotResult) {
                        val attachment = encodeScreenshotToJpegAttachment(screenshotResult)
                        onComplete(
                            OverlayScreenBugCapture(
                                foregroundPackage = fgPkg,
                                sanitizedNodeDump = sanitizedDump,
                                lastParserState = parserSummary,
                                screenshot = attachment,
                            ),
                        )
                    }

                    override fun onFailure(errorCode: Int) {
                        onComplete(
                            OverlayScreenBugCapture(
                                foregroundPackage = fgPkg,
                                sanitizedNodeDump = sanitizedDump,
                                lastParserState = parserSummary,
                                screenshot = null,
                            ),
                        )
                    }
                },
            )
        } catch (_: Exception) {
            onComplete(
                OverlayScreenBugCapture(
                    foregroundPackage = fgPkg,
                    sanitizedNodeDump = sanitizedDump,
                    lastParserState = parserSummary,
                    screenshot = null,
                ),
            )
        }
    }

    private fun collectCapturedNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<CapturedNodeEntry>,
        depth: Int,
    ) {
        if (node == null || depth > 20 || out.size >= 120) return
        out.add(
            CapturedNodeEntry(
                depth = depth,
                className = node.className?.toString(),
                viewId = node.viewIdResourceName,
                text = node.text?.toString(),
                contentDescription = node.contentDescription?.toString(),
            ),
        )
        val childCount = node.childCount
        for (i in 0 until childCount) {
            val child = node.getChild(i) ?: continue
            collectCapturedNodes(child, out, depth + 1)
        }
    }

    @SuppressLint("NewApi")
    private fun encodeScreenshotToJpegAttachment(result: ScreenshotResult): FeedbackAttachment? {
        val hwBuffer = result.hardwareBuffer
        var wrapped: Bitmap? = null
        var swBitmap: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            wrapped = Bitmap.wrapHardwareBuffer(hwBuffer, result.colorSpace) ?: return null
            swBitmap = wrapped.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            val targetBitmap = if (swBitmap.width > 1080) {
                val ratio = 1080f / swBitmap.width.toFloat()
                val targetHeight = (swBitmap.height * ratio).toInt().coerceAtLeast(1)
                scaled = Bitmap.createScaledBitmap(swBitmap, 1080, targetHeight, true)
                scaled
            } else {
                swBitmap
            }
            val baos = ByteArrayOutputStream()
            val ok = targetBitmap.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            val bytes = baos.toByteArray()
            if (!ok || bytes.isEmpty()) return null
            FeedbackAttachment(
                fileName = "overlay-bug-${System.currentTimeMillis()}.jpg",
                mimeType = "image/jpeg",
                bytes = bytes,
            )
        } catch (_: Exception) {
            null
        } finally {
            try {
                hwBuffer.close()
            } catch (_: Exception) {
                // Ignore
            }
            if (scaled != null && scaled !== swBitmap) scaled.recycle()
            swBitmap?.recycle()
            wrapped?.recycle()
        }
    }

    companion object {
        private const val PASSIVE_AUTO_PIN_THROTTLE_MS = 5_000L

        @Volatile
        private var activeServiceRef: WeakReference<GigScreenReaderService>? = null

        @Volatile
        private var lastObservedScreenState: String? = null

        fun getActiveInstance(): GigScreenReaderService? = activeServiceRef?.get()

        fun getLastObservedScreenState(): String? = lastObservedScreenState
    }
}
