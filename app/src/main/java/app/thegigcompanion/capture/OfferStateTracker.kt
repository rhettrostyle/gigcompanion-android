package app.thegigcompanion.capture

import app.thegigcompanion.capture.parsers.DoorDashCompletionSummaryParser
import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.ParserUtils
import app.thegigcompanion.capture.stackpilot.ArrivalTrack
import app.thegigcompanion.capture.stackpilot.MeasuredPickup
import java.util.Locale

/**
 * Registry mapping each allowlisted [GigPlatform] to its modular [OfferParser].
 */
class OfferParserRegistry(parsers: List<OfferParser> = emptyList()) {
    private val byPlatform = LinkedHashMap<GigPlatform, OfferParser>()

    init {
        parsers.forEach { register(it) }
    }

    fun register(parser: OfferParser) {
        byPlatform[parser.platform] = parser
    }

    fun parserFor(platform: GigPlatform): OfferParser? = byPlatform[platform]

    fun parserForPackage(packageName: String?): OfferParser? {
        val platform = GigPlatform.fromPackage(packageName) ?: return null
        return byPlatform[platform]
    }

    fun registeredPlatforms(): Set<GigPlatform> = byPlatform.keys.toSet()
}

/**
 * Emitted when a previously seen pending offer resolves to a terminal [OfferOutcome],
 * or when a completed DoorDash order summary reconciles the latest accepted DoorDash offer.
 */
data class ResolvedOfferEvent(
    val offer: OfferSnapshot,
    val outcome: OfferOutcome,
    val resolvedAtMs: Long,
    val elapsedSinceSeenMs: Long,
    val completionSummary: DoorDashCompletionSummary? = null,
    val orderCompletion: OrderCompletionSummary? = null,
    val actualMinutes: Int? = null,
    val estimatedMinutes: Int? = null,
    val storeDwellSec: Int? = null,
    val unassignPenalized: Boolean? = null,
    val cancelPay: CancelPay? = null,
    /** True when [cancelPay] was shown after the order was already removed. */
    val isLateCancelPay: Boolean = false,
    /** Offers logged as accepted that this pay screen finishes, as they were accepted. Null when none were tracked. */
    val closedOffers: List<OfferSnapshot>? = null,
)

/** What the app still pays for a canceled order. [estimated] when the screen gave no dollar amount. */
data class CancelPay(val amountUsd: Double, val estimated: Boolean)

/**
 * Tracks per-platform pending offers, active accepted offers, and order-completion
 * reconciliation across all 5 allowlisted platforms from subsequent screen transitions:
 * - [ScreenState.ACTIVE_TRIP] -> [OfferOutcome.ACCEPTED]
 * - [ScreenState.IDLE_WAITING] before timeout -> [OfferOutcome.DECLINED]
 * - [ScreenState.IDLE_WAITING] at/after timeout -> [OfferOutcome.TIMED_OUT]
 * - Order-completion summary while `isShiftActive == true` -> [OfferOutcome.COMPLETED]
 */
class OfferStateTracker(
    private val registry: OfferParserRegistry = OfferParserRegistry(),
    private val defaultTimeoutMs: Long = DEFAULT_OFFER_TIMEOUT_MS,
    private val doorDashCompletionParser: DoorDashCompletionSummaryParser = DoorDashCompletionSummaryParser(),
    private val completionRegistry: OrderCompletionParserRegistry = OrderCompletionParserRegistry.defaultRegistry(doorDashCompletionParser),
) {
    private data class PendingEntry(
        val offer: OfferSnapshot,
        val firstSeenAtMs: Long,
        val lastSeenAtMs: Long,
    )

    private data class AcceptedEntry(
        val offer: OfferSnapshot,
        val acceptedAtMs: Long,
        val arrivedAtStoreAtMs: Long? = null,
        val pickupConfirmedAtMs: Long? = null,
        /** The arrive button was on screen. It shows before the driver gets there, so it is never a time. */
        val storeScreenSeen: Boolean = false,
        val deliveryCompletedCueAtMs: Long? = null,
        val worryFreeUnassignSeen: Boolean = false,
        val unassignConfirmScreenAtMs: Long? = null,
        val unassignTargetFingerprint: String? = null,
        val awaitingTripScreen: Boolean = false,
    )

    private data class RemovedEntry(val event: ResolvedOfferEvent, val lastSeenAtMs: Long)

    /** An order finished without its pay screen. That screen may still show up later. */
    private data class ClosedWithoutPayScreen(val dedupeKey: String, val payoutUsd: Double, val atMs: Long)

    private data class CompletedMatch(val entry: AcceptedEntry, val closedOffers: List<OfferSnapshot>)

    private data class RecordedCompletionWindow(
        val dedupeKey: String,
        val platform: GigPlatform,
        val payoutUsd: Double?,
        val dashTotalUsd: Double?,
        val offersAccepted: Int?,
        val capturedAtMs: Long,
    )

    private val pendingByPlatform = LinkedHashMap<GigPlatform, PendingEntry>()
    private val recentlyClearedPendingByPlatform = LinkedHashMap<GigPlatform, PendingEntry>()
    private val activeAcceptedByPlatform = LinkedHashMap<GigPlatform, AcceptedEntry>()

    /** Orders accepted before an added order, oldest first. The newest order is in [activeAcceptedByPlatform]. */
    private val earlierAcceptedByPlatform = LinkedHashMap<GigPlatform, List<AcceptedEntry>>()
    private val lastUnassignMessageAtMs = LinkedHashMap<GigPlatform, Long>()
    private val lastRemovedByPlatform = LinkedHashMap<GigPlatform, RemovedEntry>()
    private val seenCompletionKeys = LinkedHashSet<String>()
    private val closedWithoutPayScreen = ArrayList<ClosedWithoutPayScreen>()
    private val recentCompletionWindows = ArrayList<RecordedCompletionWindow>()
    private val completedLedger = ArrayList<CompletedOrderLedgerEntry>()
    private val orderCompletionLedger = ArrayList<OrderCompletionLedgerEntry>()
    private var activeShiftTotals = ActiveShiftTotals()

    /** Where the driver is by GPS. More exact than on-screen wording, which differs by app. */
    var currentStay: () -> ArrivalTrack.Stay? = { null }

    @Volatile
    var onOrderCompletionEnriched: ((dedupeKey: String, summary: OrderCompletionSummary) -> Unit)? = null

    fun onNotification(payload: NotificationPayload): OfferSnapshot? {
        val parser = registry.parserForPackage(payload.packageName) ?: return null
        val snapshot = parser.parseNotification(payload) ?: return null
        recordOffer(snapshot)
        return snapshot
    }

    fun onScreenRead(
        context: ScreenReadContext,
        isShiftActive: Boolean = false,
    ): ResolvedOfferEvent? {
        val platform = GigPlatform.fromPackage(context.packageName) ?: return null

        // Order-completion summary capture is strictly gated behind isShiftActive == true.
        if (isShiftActive) {
            if (platform == GigPlatform.DOORDASH) {
                val summary = doorDashCompletionParser.parse(context, isShiftActive = true)
                if (summary != null) {
                    return reconcileDoorDashCompletion(summary)
                }
            } else {
                val summary = completionRegistry.parse(context, isShiftActive = true)
                if (summary != null) {
                    return reconcileOrderCompletion(summary)
                }
            }
        }

        // Track explicit unassign, store arrival, pickup confirmation, and drop-off cues
        // on active accepted trips BEFORE idle reconciliation so unassigned orders are never
        // mis-reconciled as completed trips.
        if (isShiftActive) {
            val activeAccepted = activeAcceptedByPlatform[platform]
            if (activeAccepted != null) {
                val worryFreeSeen = activeAccepted.worryFreeUnassignSeen || hasWorryFreeUnassignCue(context)
                // Orders canceled by the customer, store, or app never affect Completion Rate.
                val canceled = hasCancellationConfirmation(context)
                val unassignMessageShown = canceled || hasUnassignConfirmation(context)
                if (unassignMessageShown && !isRepeatedUnassignMessage(platform, context.capturedAtMs)) {
                    lastUnassignMessageAtMs[platform] = context.capturedAtMs
                    return resolveUnassigned(
                        platform = platform,
                        accepted = activeAccepted,
                        atMs = context.capturedAtMs,
                        penalized = !canceled && !worryFreeSeen,
                        context = context,
                    )
                }

                var updatedAccepted = activeAccepted
                if (hasUnassignConfirmScreen(context)) {
                    updatedAccepted = updatedAccepted.copy(
                        unassignConfirmScreenAtMs = context.capturedAtMs,
                        unassignTargetFingerprint = findNamedStackedOrder(platform, context),
                    )
                }
                if (worryFreeSeen && !unassignMessageShown && !updatedAccepted.worryFreeUnassignSeen) {
                    updatedAccepted = updatedAccepted.copy(worryFreeUnassignSeen = true)
                }
                if (!updatedAccepted.storeScreenSeen && hasArrivalCue(context)) {
                    updatedAccepted = updatedAccepted.copy(storeScreenSeen = true)
                }
                if (hasDropOffCompletionCue(context)) {
                    updatedAccepted = updatedAccepted.copy(deliveryCompletedCueAtMs = context.capturedAtMs)
                }
                if (updatedAccepted !== activeAccepted) {
                    activeAcceptedByPlatform[platform] = updatedAccepted
                }
            }
        }

        if (isShiftActive) {
            resolveLateCancelPay(platform, context)?.let { return it }
        }

        val parser = registry.parserFor(platform) ?: return null
        return when (val state = parser.detectScreenState(context)) {
            ScreenState.OFFER_CARD -> {
                val snapshot = parser.parseScreen(context)
                if (snapshot != null) {
                    val replacedOffer = recordOfferAndReturnReplaced(snapshot)
                    if (replacedOffer != null) {
                        val elapsedMs = (context.capturedAtMs - replacedOffer.firstSeenAtMs).coerceAtLeast(0L)
                        return ResolvedOfferEvent(
                            offer = replacedOffer.offer,
                            outcome = OfferOutcome.DECLINED,
                            resolvedAtMs = context.capturedAtMs,
                            elapsedSinceSeenMs = elapsedMs,
                        )
                    }
                }
                null
            }
            ScreenState.ACTIVE_TRIP -> {
                val activeSnapshot = parser.parseScreen(context)
                val resolved = if (isAddOnUndecided(platform, context)) {
                    null
                } else {
                    onStateTransition(platform, state, context.capturedAtMs, activeSnapshot)
                }
                val existingAccepted = activeAcceptedByPlatform[platform]
                if (existingAccepted != null) {
                    var nextAccepted = if (resolved == null && activeSnapshot != null) {
                        existingAccepted.copy(
                            offer = mergePreservingPreOrderFields(existingAccepted.offer, activeSnapshot),
                        )
                    } else {
                        existingAccepted
                    }
                    if (isShiftActive && !nextAccepted.storeScreenSeen && hasArrivalCue(context)) {
                        nextAccepted = nextAccepted.copy(storeScreenSeen = true)
                    }
                    // Back on the trip after opening the unassign screen: the driver kept the order.
                    if (nextAccepted.unassignConfirmScreenAtMs != null && !hasUnassignConfirmScreen(context)) {
                        nextAccepted = nextAccepted.copy(
                            unassignConfirmScreenAtMs = null,
                            unassignTargetFingerprint = null,
                        )
                    }
                    if (nextAccepted.awaitingTripScreen &&
                        !hasUnassignConfirmation(context) && !hasCancellationConfirmation(context)
                    ) {
                        nextAccepted = nextAccepted.copy(awaitingTripScreen = false)
                    }
                    if (nextAccepted !== existingAccepted) {
                        activeAcceptedByPlatform[platform] = nextAccepted
                    }
                }
                resolved
            }
            ScreenState.IDLE_WAITING -> {
                val pendingResolved = onStateTransition(platform, state, context.capturedAtMs)
                if (platform == GigPlatform.DOORDASH && DoorDashParser.isDeclineConfirmation(context)) {
                    // Turned down for good, and it says nothing about the order already in progress.
                    recentlyClearedPendingByPlatform.remove(platform)
                    pendingResolved
                } else if (pendingResolved != null) {
                    pendingResolved
                } else if (isShiftActive && activeAcceptedByPlatform[platform]?.awaitingTripScreen == true) {
                    // The rest of the stack never came back on screen, so do not log it as a paid delivery.
                    activeAcceptedByPlatform.remove(platform)
                    earlierAcceptedByPlatform.remove(platform)
                    null
                } else if (isShiftActive) {
                    maybeResolveUnassignReturnedToIdle(platform, context.capturedAtMs)
                        ?: maybeReconcileActiveTripReturnedToIdle(platform, context.capturedAtMs)
                } else {
                    null
                }
            }
            ScreenState.OTHER -> onStateTransition(platform, state, context.capturedAtMs)
        }
    }

    /**
     * Processes a DoorDash order-completion summary screen while `isShiftActive == true`.
     * Returns the newly logged [CompletedOrderLedgerEntry], or `null` if gated off, unmatched,
     * or deduplicated as a repeated UI redraw.
     */
    fun onDoorDashCompletion(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): CompletedOrderLedgerEntry? {
        val summary = doorDashCompletionParser.parse(context, isShiftActive = isShiftActive) ?: return null
        val resolved = reconcileDoorDashCompletion(summary) ?: return null
        return completedLedger.lastOrNull { it.completedAtMs == resolved.resolvedAtMs }
    }

    /**
     * Processes an order-completion summary screen for ANY supported platform while
     * `isShiftActive == true`. Returns the newly logged [OrderCompletionLedgerEntry],
     * or `null` if gated off, unmatched, or deduplicated as a repeated UI redraw.
     */
    fun onOrderCompletion(
        context: ScreenReadContext,
        isShiftActive: Boolean,
    ): OrderCompletionLedgerEntry? {
        val platform = GigPlatform.fromPackage(context.packageName) ?: return null
        if (!isShiftActive) return null
        if (platform == GigPlatform.DOORDASH) {
            val dd = doorDashCompletionParser.parse(context, isShiftActive = true) ?: return null
            val resolved = reconcileDoorDashCompletion(dd) ?: return null
            return orderCompletionLedger.lastOrNull { it.completedAtMs == resolved.resolvedAtMs }
        }
        val summary = completionRegistry.parse(context, isShiftActive = true) ?: return null
        val resolved = reconcileOrderCompletion(summary) ?: return null
        return orderCompletionLedger.lastOrNull { it.completedAtMs == resolved.resolvedAtMs }
    }

    fun recordOffer(snapshot: OfferSnapshot) {
        recordOfferAndReturnReplaced(snapshot)
    }

    /**
     * Records [snapshot] as the current pending offer for its platform.
     * If a genuinely different complete offer replaces an existing valid pending offer,
     * returns the replaced [PendingEntry] so callers can log the previous offer as `declined`.
     */
    private fun recordOfferAndReturnReplaced(snapshot: OfferSnapshot): PendingEntry? {
        val existing = pendingByPlatform[snapshot.platform]
        if (existing != null) {
            val sameOrPartial = isSameOrPartialPendingOffer(existing.offer, snapshot)
            if (sameOrPartial) {
                val mergedOffer = mergeOfferEnrichingMissingFields(existing.offer, snapshot)
                pendingByPlatform[snapshot.platform] = PendingEntry(
                    offer = mergedOffer,
                    firstSeenAtMs = existing.firstSeenAtMs,
                    lastSeenAtMs = snapshot.capturedAtMs,
                )
                return null
            }
            // Guard: never let an incomplete/partial redraw (missing payout) clobber a valid pending offer
            if (existing.offer.payoutUsd != null && snapshot.payoutUsd == null) {
                pendingByPlatform[snapshot.platform] = existing.copy(
                    offer = mergeOfferEnrichingMissingFields(existing.offer, snapshot),
                    lastSeenAtMs = snapshot.capturedAtMs,
                )
                return null
            }
        }

        recentlyClearedPendingByPlatform.remove(snapshot.platform)
        pendingByPlatform[snapshot.platform] = PendingEntry(
            offer = snapshot,
            firstSeenAtMs = snapshot.capturedAtMs,
            lastSeenAtMs = snapshot.capturedAtMs,
        )
        // Only emit the replaced offer as declined if it had a real payout
        return existing?.takeIf { it.offer.payoutUsd != null }
    }

    /**
     * Returns true when [incoming] represents the same pending offer or a partial redraw
     * (e.g., countdown tick or missing merchant/miles on a re-render) of [existing].
     */
    private fun isSameOrPartialPendingOffer(
        existing: OfferSnapshot,
        incoming: OfferSnapshot,
    ): Boolean {
        if (existing.platform != incoming.platform) return false
        if (existing.fingerprint == incoming.fingerprint) return true

        val existingPay = existing.payoutUsd
        val incomingPay = incoming.payoutUsd
        val existingMiles = existing.miles
        val incomingMiles = incoming.miles

        // Same payout and either matching miles or one side missing miles (partial redraw)
        if (existingPay != null && incomingPay != null &&
            kotlin.math.abs(existingPay - incomingPay) < 0.01
        ) {
            if (existingMiles == null || incomingMiles == null ||
                kotlin.math.abs(existingMiles - incomingMiles) < 0.15
            ) {
                return true
            }
        }

        // Incoming partial redraw missing payout, but same merchant or same miles within active card
        if (existingPay != null && incomingPay == null) {
            val sameMerchant = !existing.merchantName.isNullOrBlank() &&
                existing.merchantName.equals(incoming.merchantName, ignoreCase = true)
            val sameMiles = existingMiles != null && incomingMiles != null &&
                kotlin.math.abs(existingMiles - incomingMiles) < 0.15
            if (sameMerchant || sameMiles) return true
        }

        return false
    }

    /**
     * Merges [incoming] into [existing] while strictly preserving already-populated fields
     * on [existing] so partial screen reads can never erase valid payout/miles/time/merchant.
     */
    private fun mergeOfferEnrichingMissingFields(
        existing: OfferSnapshot,
        incoming: OfferSnapshot,
    ): OfferSnapshot {
        val mergedPayout = existing.payoutUsd ?: incoming.payoutUsd
        val mergedMiles = existing.miles ?: incoming.miles
        val mergedMerchant = existing.merchantName ?: incoming.merchantName
        return existing.copy(
            capturedAtMs = maxOf(existing.capturedAtMs, incoming.capturedAtMs),
            payoutUsd = mergedPayout,
            miles = mergedMiles,
            estimatedMinutes = existing.estimatedMinutes ?: incoming.estimatedMinutes,
            merchantName = mergedMerchant,
            deliveryNotes = existing.deliveryNotes ?: incoming.deliveryNotes,
            gateCode = existing.gateCode ?: incoming.gateCode,
            offerType = existing.offerType ?: incoming.offerType,
            stopCount = existing.stopCount ?: incoming.stopCount,
            orderCount = existing.orderCount ?: incoming.orderCount,
            itemCount = existing.itemCount ?: incoming.itemCount,
            dropoffHint = existing.dropoffHint ?: incoming.dropoffHint,
            isAddOn = existing.isAddOn || incoming.isAddOn,
            offerTimeoutSec = existing.offerTimeoutSec ?: incoming.offerTimeoutSec,
            fingerprint = OfferSnapshot.buildFingerprint(
                platform = existing.platform,
                payoutUsd = mergedPayout,
                miles = mergedMiles,
                merchantName = mergedMerchant,
            ),
        )
    }

    /**
     * Explicitly marks the current pending offer for [platform] (or [fallbackOffer]) as Accepted
     * — e.g., when the driver taps "Log Accepted" directly on the overlay card.
     */
    fun markOfferAcceptedManually(
        platform: GigPlatform,
        observedAtMs: Long,
        fallbackOffer: OfferSnapshot? = null,
    ): ResolvedOfferEvent? {
        val pending = pendingByPlatform.remove(platform)
            ?: recentlyClearedPendingByPlatform.remove(platform)
        val offer = pending?.offer ?: fallbackOffer ?: return null
        val elapsedMs = pending?.let { (observedAtMs - it.firstSeenAtMs).coerceAtLeast(0L) } ?: 0L
        startAccepted(AcceptedEntry(offer = offer, acceptedAtMs = observedAtMs))
        return ResolvedOfferEvent(
            offer = offer,
            outcome = OfferOutcome.ACCEPTED,
            resolvedAtMs = observedAtMs,
            elapsedSinceSeenMs = elapsedMs,
        )
    }

    fun onStateTransition(
        platform: GigPlatform,
        state: ScreenState,
        observedAtMs: Long,
        activeTripDetails: OfferSnapshot? = null,
    ): ResolvedOfferEvent? {
        val pending = pendingByPlatform[platform]
            ?: if (state == ScreenState.ACTIVE_TRIP) {
                recentlyClearedPendingByPlatform[platform]?.takeIf {
                    (observedAtMs - it.lastSeenAtMs) <= RECENT_PENDING_RECOVERY_MS
                }
            } else {
                null
            }
            ?: return null
        val elapsedMs = (observedAtMs - pending.firstSeenAtMs).coerceAtLeast(0L)

        val outcome = when (state) {
            ScreenState.ACTIVE_TRIP -> OfferOutcome.ACCEPTED
            ScreenState.IDLE_WAITING -> {
                val effectiveTimeoutMs = pending.offer.offerTimeoutSec
                    ?.takeIf { it > 0 }
                    ?.let { it * 1_000L }
                    ?: defaultTimeoutMs
                if (elapsedMs >= effectiveTimeoutMs) {
                    OfferOutcome.TIMED_OUT
                } else {
                    OfferOutcome.DECLINED
                }
            }
            ScreenState.OFFER_CARD,
            ScreenState.OTHER,
            -> return null
        }

        pendingByPlatform.remove(platform)
        if (outcome == OfferOutcome.ACCEPTED) {
            recentlyClearedPendingByPlatform.remove(platform)
        } else {
            // Keep briefly so if DoorDash flashed an idle map frame right before active-trip loaded,
            // we can still recover and log the accepted offer cleanly.
            recentlyClearedPendingByPlatform[platform] = pending.copy(lastSeenAtMs = observedAtMs)
        }
        val resolvedOffer = if (outcome == OfferOutcome.ACCEPTED && activeTripDetails != null) {
            mergePreservingPreOrderFields(pending.offer, activeTripDetails)
        } else {
            pending.offer
        }
        if (outcome == OfferOutcome.ACCEPTED) {
            startAccepted(AcceptedEntry(offer = resolvedOffer, acceptedAtMs = observedAtMs))
        }
        return ResolvedOfferEvent(
            offer = resolvedOffer,
            outcome = outcome,
            resolvedAtMs = observedAtMs,
            elapsedSinceSeenMs = elapsedMs,
        )
    }

    private fun reconcileDoorDashCompletion(shown: DoorDashCompletionSummary): ResolvedOfferEvent? {
        if (shown.dashTotal == null &&
            shown.offerPayout == null &&
            shown.onlineTimeMinutes == null &&
            shown.offersAccepted == null
        ) {
            return null
        }

        if (isCanceledOrderSummary(shown)) return null

        // Without this order's own pay, use the accepted offer. The dash total covers every order.
        val openOrders = openAccepted(GigPlatform.DOORDASH)
        val summary = if (shown.offerPayout != null) {
            shown
        } else {
            shown.copy(offerPayout = openOrders.singleOrNull()?.offer?.payoutUsd)
        }
        val key = summary.dedupeKey
        val matchingWindow = findDuplicateCompletionWindow(
            platform = GigPlatform.DOORDASH,
            payoutUsd = shown.offerPayout,
            dashTotalUsd = shown.dashTotal,
            offersAccepted = shown.offersAccepted,
            capturedAtMs = shown.capturedAtMs,
        )
        if (matchingWindow == null && summary.offerPayout == null) return null
        val isNewScreen = matchingWindow == null || closedWithoutPayScreen.any { it.dedupeKey == matchingWindow.dedupeKey }
        if (isNewScreen && !seenCompletionKeys.contains(key) && isPayForClosedOrder(summary)) return null
        if (!seenCompletionKeys.add(key) || matchingWindow != null) {
            // Repeated accessibility/UI redraw (including when DoorDash onlineTimeMinutes ticks):
            // do not double-log or double-count shift totals; enrich nullable breakdown fields in-place.
            val targetKey = matchingWindow?.dedupeKey ?: key
            enrichExistingLedgerBreakdown(targetKey, shown, matchingWindow)
            return null
        }
        recentCompletionWindows.add(
            RecordedCompletionWindow(
                dedupeKey = key,
                platform = GigPlatform.DOORDASH,
                payoutUsd = shown.offerPayout,
                dashTotalUsd = summary.dashTotal,
                offersAccepted = summary.offersAccepted,
                capturedAtMs = summary.capturedAtMs,
            ),
        )

        val match = takeCompleted(GigPlatform.DOORDASH, summary.offerPayout)
        val accepted = match?.entry
        val reconciledOffer = if (accepted != null) {
            accepted.offer.copy(
                payoutUsd = summary.offerPayout ?: accepted.offer.payoutUsd,
                merchantName = ParserUtils.sanitizeMerchantName(accepted.offer.merchantName),
            )
        } else {
            OfferSnapshot(
                platform = GigPlatform.DOORDASH,
                captureSource = CaptureSource.ACCESSIBILITY_TREE,
                capturedAtMs = summary.capturedAtMs,
                payoutUsd = summary.offerPayout,
            )
        }
        val completedTimestampMs = accepted?.deliveryCompletedCueAtMs
            ?.takeIf { it > accepted.acceptedAtMs && it <= summary.capturedAtMs }
            ?: summary.capturedAtMs
        val elapsedMs = accepted?.let { (completedTimestampMs - it.acceptedAtMs).coerceAtLeast(0L) } ?: 0L
        val actualMinutes = ParserUtils.computeActualMinutes(accepted?.acceptedAtMs, completedTimestampMs)
        val estimatedMinutes = reconciledOffer.estimatedMinutes?.takeIf { it > 0 }
        val storeDwellSec = computeStoreDwellSec(
            arrivedAtMs = accepted?.arrivedAtStoreAtMs,
            endAtMs = accepted?.pickupConfirmedAtMs,
        )

        val nextEarnings = when {
            summary.dashTotal != null -> maxOf(activeShiftTotals.earningsUsd, summary.dashTotal)
            summary.offerPayout != null -> activeShiftTotals.earningsUsd + summary.offerPayout
            else -> activeShiftTotals.earningsUsd
        }
        val nextOnlineMinutes = summary.onlineTimeMinutes
            ?.let { maxOf(activeShiftTotals.onlineTimeMinutes, it) }
            ?: activeShiftTotals.onlineTimeMinutes
        val nextOffersAccepted = summary.offersAccepted
            ?.let { maxOf(activeShiftTotals.offersAccepted, it) }
            ?: (activeShiftTotals.offersAccepted + 1)
        val nextOffersTotal = summary.offersTotal
            ?.let { maxOf(activeShiftTotals.offersTotal, it) }
            ?: maxOf(activeShiftTotals.offersTotal, nextOffersAccepted)

        activeShiftTotals = ActiveShiftTotals(
            earningsUsd = nextEarnings,
            onlineTimeMinutes = nextOnlineMinutes,
            offersAccepted = nextOffersAccepted,
            offersTotal = nextOffersTotal,
            completedOrders = activeShiftTotals.completedOrders + 1,
        )

        val normalizedSummary = summary.toOrderCompletionSummary().copy(
            distanceMiles = reconciledOffer.miles,
            actualMinutes = actualMinutes,
            estimatedMinutes = estimatedMinutes,
            merchantName = reconciledOffer.merchantName,
            storeDwellSec = storeDwellSec,
        )
        val ledgerEntry = CompletedOrderLedgerEntry(
            offer = reconciledOffer,
            outcome = OfferOutcome.COMPLETED,
            summary = summary,
            completedAtMs = summary.capturedAtMs,
        )
        completedLedger.add(ledgerEntry)
        orderCompletionLedger.add(
            OrderCompletionLedgerEntry(
                offer = reconciledOffer,
                outcome = OfferOutcome.COMPLETED,
                summary = normalizedSummary,
                completedAtMs = summary.capturedAtMs,
            ),
        )

        return ResolvedOfferEvent(
            offer = reconciledOffer,
            outcome = OfferOutcome.COMPLETED,
            resolvedAtMs = summary.capturedAtMs,
            elapsedSinceSeenMs = elapsedMs,
            completionSummary = summary,
            orderCompletion = normalizedSummary,
            actualMinutes = actualMinutes,
            estimatedMinutes = estimatedMinutes,
            storeDwellSec = storeDwellSec,
            closedOffers = match?.closedOffers,
        )
    }

    private fun reconcileOrderCompletion(summary: OrderCompletionSummary): ResolvedOfferEvent? {
        if (summary.payoutUsd == null && summary.basePayUsd == null && summary.tipUsd == null) {
            return null
        }

        val key = summary.dedupeKey
        val matchingWindow = findDuplicateCompletionWindow(
            platform = summary.gigPlatform,
            payoutUsd = summary.payoutUsd ?: summary.basePayUsd?.let { it + (summary.tipUsd ?: 0.0) },
            dashTotalUsd = summary.shiftTotalUsd,
            offersAccepted = null,
            capturedAtMs = summary.capturedAtMs,
        )
        if (!seenCompletionKeys.add(key) || matchingWindow != null) {
            val targetKey = matchingWindow?.dedupeKey ?: key
            enrichExistingOrderCompletionBreakdown(targetKey, summary)
            return null
        }
        recentCompletionWindows.add(
            RecordedCompletionWindow(
                dedupeKey = key,
                platform = summary.gigPlatform,
                payoutUsd = summary.payoutUsd ?: summary.basePayUsd?.let { it + (summary.tipUsd ?: 0.0) },
                dashTotalUsd = summary.shiftTotalUsd,
                offersAccepted = null,
                capturedAtMs = summary.capturedAtMs,
            ),
        )

        val match = takeCompleted(summary.gigPlatform, summary.payoutUsd)
        val accepted = match?.entry
        val reconciledOffer = if (accepted != null) {
            accepted.offer.copy(
                payoutUsd = summary.payoutUsd ?: accepted.offer.payoutUsd,
                miles = accepted.offer.miles ?: summary.distanceMiles,
                estimatedMinutes = accepted.offer.estimatedMinutes ?: summary.durationMinutes,
                merchantName = ParserUtils.sanitizeMerchantName(accepted.offer.merchantName ?: summary.merchantName),
                stopCount = maxOf(accepted.offer.stopCount ?: 1, summary.orderCount),
            )
        } else {
            OfferSnapshot(
                platform = summary.gigPlatform,
                captureSource = CaptureSource.ACCESSIBILITY_TREE,
                capturedAtMs = summary.capturedAtMs,
                payoutUsd = summary.payoutUsd,
                miles = summary.distanceMiles,
                estimatedMinutes = summary.durationMinutes,
                merchantName = ParserUtils.sanitizeMerchantName(summary.merchantName),
                stopCount = summary.orderCount.takeIf { it > 1 },
            )
        }
        val completedTimestampMs = accepted?.deliveryCompletedCueAtMs
            ?.takeIf { it > accepted.acceptedAtMs && it <= summary.capturedAtMs }
            ?: summary.capturedAtMs
        val elapsedMs = accepted?.let { (completedTimestampMs - it.acceptedAtMs).coerceAtLeast(0L) } ?: 0L
        val actualMinutes = summary.actualMinutes
            ?: ParserUtils.computeActualMinutes(accepted?.acceptedAtMs, completedTimestampMs)
        val estimatedMinutes = summary.estimatedMinutes ?: reconciledOffer.estimatedMinutes?.takeIf { it > 0 }
        val storeDwellSec = summary.storeDwellSec
            ?: computeStoreDwellSec(
                arrivedAtMs = accepted?.arrivedAtStoreAtMs,
                endAtMs = accepted?.pickupConfirmedAtMs,
            )
        val enrichedSummary = summary.copy(
            distanceMiles = summary.distanceMiles ?: reconciledOffer.miles,
            actualMinutes = actualMinutes,
            estimatedMinutes = estimatedMinutes,
            merchantName = reconciledOffer.merchantName,
            storeDwellSec = storeDwellSec,
        )
        val safeOrders = summary.orderCount.coerceAtLeast(1)

        val nextEarnings = when {
            summary.payoutUsd != null -> activeShiftTotals.earningsUsd + summary.payoutUsd
            summary.basePayUsd != null -> activeShiftTotals.earningsUsd + summary.basePayUsd + (summary.tipUsd ?: 0.0)
            else -> activeShiftTotals.earningsUsd
        }
        val nextOnlineMinutes = if (summary.durationMinutes != null) {
            activeShiftTotals.onlineTimeMinutes + summary.durationMinutes
        } else if (actualMinutes != null) {
            activeShiftTotals.onlineTimeMinutes + actualMinutes
        } else {
            activeShiftTotals.onlineTimeMinutes
        }
        val nextOffersAccepted = activeShiftTotals.offersAccepted + safeOrders
        val nextOffersTotal = maxOf(activeShiftTotals.offersTotal, nextOffersAccepted)

        activeShiftTotals = ActiveShiftTotals(
            earningsUsd = kotlin.math.round(nextEarnings * 100.0) / 100.0,
            onlineTimeMinutes = nextOnlineMinutes,
            offersAccepted = nextOffersAccepted,
            offersTotal = nextOffersTotal,
            completedOrders = activeShiftTotals.completedOrders + safeOrders,
        )

        orderCompletionLedger.add(
            OrderCompletionLedgerEntry(
                offer = reconciledOffer,
                outcome = OfferOutcome.COMPLETED,
                summary = enrichedSummary,
                completedAtMs = summary.capturedAtMs,
            ),
        )

        return ResolvedOfferEvent(
            offer = reconciledOffer,
            outcome = OfferOutcome.COMPLETED,
            resolvedAtMs = summary.capturedAtMs,
            elapsedSinceSeenMs = elapsedMs,
            orderCompletion = enrichedSummary,
            actualMinutes = actualMinutes,
            estimatedMinutes = estimatedMinutes,
            storeDwellSec = storeDwellSec,
            closedOffers = match?.closedOffers,
        )
    }

    private fun enrichExistingOrderCompletionBreakdown(
        dedupeKey: String,
        summary: OrderCompletionSummary,
    ) {
        val idx = orderCompletionLedger.indexOfLast { it.summary.dedupeKey == dedupeKey }
        if (idx < 0) return
        val current = orderCompletionLedger[idx]
        val mergedSummary = current.summary.copy(
            basePayUsd = current.summary.basePayUsd ?: summary.basePayUsd,
            tipUsd = current.summary.tipUsd ?: summary.tipUsd,
            distanceMiles = current.summary.distanceMiles ?: summary.distanceMiles,
            durationMinutes = current.summary.durationMinutes ?: summary.durationMinutes,
        )
        if (mergedSummary != current.summary) {
            orderCompletionLedger[idx] = current.copy(summary = mergedSummary)
            onOrderCompletionEnriched?.invoke(dedupeKey, mergedSummary)
        }
    }

    private fun enrichExistingLedgerBreakdown(
        dedupeKey: String,
        summary: DoorDashCompletionSummary,
        window: RecordedCompletionWindow?,
    ) {
        val idx = completedLedger.indexOfLast {
            it.summary.dedupeKey == dedupeKey || (window != null && it.completedAtMs == window.capturedAtMs)
        }
        if (idx < 0) return
        val current = completedLedger[idx]
        // The first look had no pay, so the accepted amount stood in for it.
        val loadedPay = summary.offerPayout?.takeIf { window != null && window.payoutUsd == null }
        if (loadedPay != null) {
            recentCompletionWindows[recentCompletionWindows.indexOf(window)] = window!!.copy(payoutUsd = loadedPay)
        }
        val mergedSummary = current.summary.copy(
            offerPayout = loadedPay ?: current.summary.offerPayout,
            basePay = current.summary.basePay ?: summary.basePay,
            customerTip = current.summary.customerTip ?: summary.customerTip,
            offersTotal = current.summary.offersTotal ?: summary.offersTotal,
            isPriorityTier = current.summary.isPriorityTier || summary.isPriorityTier,
        )
        if (mergedSummary != current.summary) {
            completedLedger[idx] = current.copy(summary = mergedSummary)
            val normalizedMerged = mergedSummary.toOrderCompletionSummary()
            val ordIdx = orderCompletionLedger.indexOfLast {
                it.summary.gigPlatform == GigPlatform.DOORDASH &&
                    it.completedAtMs == current.completedAtMs
            }
            if (ordIdx >= 0) {
                orderCompletionLedger[ordIdx] = orderCompletionLedger[ordIdx].copy(
                    summary = normalizedMerged,
                )
            }
            onOrderCompletionEnriched?.invoke(dedupeKey, normalizedMerged)
        }
    }

    /**
     * Merges post-accept active-trip details (such as drop-off notes or gate codes) into an
     * existing pre-order [OfferSnapshot] without ever overwriting non-null pre-order fields
     * (miles, payout, merchant, gate code, etc.) with nulls.
     */
    private fun mergePreservingPreOrderFields(
        base: OfferSnapshot,
        incoming: OfferSnapshot,
    ): OfferSnapshot {
        return base.copy(
            payoutUsd = base.payoutUsd ?: incoming.payoutUsd,
            miles = base.miles ?: incoming.miles,
            estimatedMinutes = base.estimatedMinutes ?: incoming.estimatedMinutes,
            merchantName = base.merchantName ?: incoming.merchantName,
            dropoffHint = base.dropoffHint ?: incoming.dropoffHint,
            deliveryNotes = incoming.deliveryNotes ?: base.deliveryNotes,
            gateCode = incoming.gateCode ?: base.gateCode,
            offerType = base.offerType ?: incoming.offerType,
            stopCount = base.stopCount ?: incoming.stopCount,
            orderCount = base.orderCount ?: incoming.orderCount,
            itemCount = base.itemCount ?: incoming.itemCount,
            isAddOn = base.isAddOn || incoming.isAddOn,
            offerTimeoutSec = base.offerTimeoutSec ?: incoming.offerTimeoutSec,
        )
    }

    fun getPendingOffer(platform: GigPlatform): OfferSnapshot? = pendingByPlatform[platform]?.offer

    /** The driver tapped a button such as "Arrived at store". The first tap starts the wait. */
    fun recordArrival(platform: GigPlatform, storeName: String?, atMs: Long) =
        updateAccepted(platform, ordersFrom(platform, storeName)) {
            if (it.arrivedAtStoreAtMs == null && it.pickupConfirmedAtMs == null) it.copy(arrivedAtStoreAtMs = atMs) else it
        }

    /**
     * The driver is done at a store: they tapped a button such as "Confirm pickup", or the drop-off came
     * up. Times every open order from there, from the arrival tap or else from GPS. Returns null when
     * the wait could not be measured.
     */
    fun recordPickup(platform: GigPlatform, storeName: String?, atMs: Long): MeasuredPickup? {
        val stay = currentStay()
        val timed = ordersFrom(platform, storeName)
            // Opening the pickup screen again later, such as at the customer's door, is not a new pickup
            .filter { it.pickupConfirmedAtMs == null || (stay != null && stay.sinceMs <= it.pickupConfirmedAtMs) }
            .mapNotNull { entry ->
                val since = entry.arrivedAtStoreAtMs?.takeIf { atMs - it in 0..ArrivalTrack.MAX_WAIT_MS }
                    ?: stay?.waitStart(entry.acceptedAtMs, atMs)
                since?.let { entry to it }
            }
        if (timed.isEmpty()) return null
        timed.forEach { (entry, since) ->
            updateAccepted(platform, listOf(entry)) { it.copy(arrivedAtStoreAtMs = since, pickupConfirmedAtMs = atMs) }
        }
        // The longest wait of this visit is the store's own
        val (entry, since) = timed.minBy { it.second }
        return MeasuredPickup(entry.offer, ((atMs - since) / 1_000L).toInt(), stay)
    }

    /** Open orders from [storeName]. With an unknown store, only a single open order is certain. */
    private fun ordersFrom(platform: GigPlatform, storeName: String?): List<AcceptedEntry> {
        val open = openAccepted(platform)
        val key = StoreTimes.normalize(storeName)
        return open.filter { key.isNotEmpty() && StoreTimes.normalize(it.offer.merchantName) == key }
            .ifEmpty { open.takeIf { it.size == 1 }.orEmpty() }
    }

    private fun updateAccepted(platform: GigPlatform, targets: List<AcceptedEntry>, change: (AcceptedEntry) -> AcceptedEntry) {
        fun apply(entry: AcceptedEntry) = if (targets.any { it === entry }) change(entry) else entry
        activeAcceptedByPlatform[platform]?.let { activeAcceptedByPlatform[platform] = apply(it) }
        earlierAcceptedByPlatform[platform]?.let { earlierAcceptedByPlatform[platform] = it.map(::apply) }
    }

    /** Every order in progress on [platform], oldest first. */
    fun getActiveAcceptedOffers(platform: GigPlatform): List<OfferSnapshot> =
        (earlierAcceptedByPlatform[platform].orEmpty() + listOfNotNull(activeAcceptedByPlatform[platform]))
            .map { it.offer }

    fun getActiveAcceptedOffer(platform: GigPlatform): OfferSnapshot? = activeAcceptedByPlatform[platform]?.offer

    fun getCompletedOrderLedger(): List<CompletedOrderLedgerEntry> = completedLedger.toList()

    fun getOrderCompletionLedger(): List<OrderCompletionLedgerEntry> = orderCompletionLedger.toList()

    fun getCompletionRegistry(): OrderCompletionParserRegistry = completionRegistry

    fun getActiveShiftTotals(): ActiveShiftTotals = activeShiftTotals

    private fun findDuplicateCompletionWindow(
        platform: GigPlatform,
        payoutUsd: Double?,
        dashTotalUsd: Double?,
        offersAccepted: Int?,
        capturedAtMs: Long,
    ): RecordedCompletionWindow? {
        for (i in recentCompletionWindows.indices.reversed()) {
            val prev = recentCompletionWindows[i]
            if (prev.platform != platform) continue
            val deltaMs = kotlin.math.abs(capturedAtMs - prev.capturedAtMs)

            // DoorDash completion screen often ticks onlineTimeMinutes (e.g. 18 min -> 19 min)
            // while showing the exact same dashTotal, offersAccepted, and offerPayout.
            if (platform == GigPlatform.DOORDASH &&
                prev.dashTotalUsd != null && dashTotalUsd != null &&
                kotlin.math.abs(prev.dashTotalUsd - dashTotalUsd) < 0.01 &&
                prev.offersAccepted != null && offersAccepted != null &&
                prev.offersAccepted == offersAccepted
            ) {
                val sameOfferPay = prev.payoutUsd == null || payoutUsd == null ||
                    kotlin.math.abs(prev.payoutUsd - payoutUsd) < 0.01
                if (sameOfferPay) return prev
            }

            // Same platform + same payout within the completion dedupe window -> repeated redraw.
            if (deltaMs <= COMPLETION_DEDUPE_WINDOW_MS &&
                prev.payoutUsd != null && payoutUsd != null &&
                kotlin.math.abs(prev.payoutUsd - payoutUsd) < 0.01
            ) {
                return prev
            }
        }
        return null
    }

    fun resetShift() {
        pendingByPlatform.clear()
        recentlyClearedPendingByPlatform.clear()
        activeAcceptedByPlatform.clear()
        earlierAcceptedByPlatform.clear()
        lastUnassignMessageAtMs.clear()
        lastRemovedByPlatform.clear()
        seenCompletionKeys.clear()
        closedWithoutPayScreen.clear()
        recentCompletionWindows.clear()
        completedLedger.clear()
        orderCompletionLedger.clear()
        activeShiftTotals = ActiveShiftTotals()
    }

    fun clear(platform: GigPlatform? = null) {
        if (platform == null) {
            resetShift()
        } else {
            pendingByPlatform.remove(platform)
            recentlyClearedPendingByPlatform.remove(platform)
            activeAcceptedByPlatform.remove(platform)
            earlierAcceptedByPlatform.remove(platform)
            lastUnassignMessageAtMs.remove(platform)
            lastRemovedByPlatform.remove(platform)
            if (platform == GigPlatform.DOORDASH) closedWithoutPayScreen.clear()
        }
    }

    /** An added order joins the current trip, so the order accepted before it stays tracked. */
    private fun startAccepted(entry: AcceptedEntry) {
        val platform = entry.offer.platform
        val current = activeAcceptedByPlatform[platform]
        val isRepeat = current?.offer?.fingerprint == entry.offer.fingerprint
        if (current == null || (!entry.offer.isAddOn && !isRepeat)) {
            earlierAcceptedByPlatform.remove(platform)
        } else if (!isRepeat) {
            earlierAcceptedByPlatform[platform] = earlierAcceptedByPlatform[platform].orEmpty() + current
        }
        activeAcceptedByPlatform[platform] = entry
    }

    /**
     * Removes [target] and keeps the rest of the stack. The remaining order must show up on a trip
     * screen again before a return to the searching screen can count it as delivered.
     */
    private fun removeFromStack(platform: GigPlatform, target: AcceptedEntry) {
        val remaining = (earlierAcceptedByPlatform[platform].orEmpty() + listOfNotNull(activeAcceptedByPlatform[platform]))
            .filter { it !== target }
        activeAcceptedByPlatform.remove(platform)
        earlierAcceptedByPlatform.remove(platform)
        if (remaining.isEmpty()) return
        activeAcceptedByPlatform[platform] = remaining.last().copy(
            worryFreeUnassignSeen = false,
            unassignConfirmScreenAtMs = null,
            unassignTargetFingerprint = null,
            awaitingTripScreen = true,
        )
        if (remaining.size > 1) earlierAcceptedByPlatform[platform] = remaining.dropLast(1)
    }

    private fun openAccepted(platform: GigPlatform): List<AcceptedEntry> =
        earlierAcceptedByPlatform[platform].orEmpty() + listOfNotNull(activeAcceptedByPlatform[platform])

    private fun ordersIn(offer: OfferSnapshot): Int =
        (if (offer.platform == GigPlatform.DOORDASH) offer.orderCount else offer.stopCount)?.coerceAtLeast(1) ?: 1

    private fun samePay(a: Double?, b: Double?): Boolean =
        a != null && b != null && kotlin.math.abs(a - b) < 0.01

    /**
     * An offer shown during a trip leads back to the trip screen whether it was taken or not. It counts
     * as accepted only once the trip shows its store. Until then a later screen decides: its pay
     * screen, the next offer, or the searching screen.
     */
    private fun isAddOnUndecided(platform: GigPlatform, context: ScreenReadContext): Boolean {
        val open = openAccepted(platform)
        if (open.isEmpty()) return false
        val offer = pendingByPlatform[platform]?.offer
            ?: recentlyClearedPendingByPlatform[platform]?.offer
            ?: return false
        if (open.any { it.offer.fingerprint == offer.fingerprint }) {
            // The order in progress was drawn as an offer once more.
            pendingByPlatform.remove(platform)
            recentlyClearedPendingByPlatform.remove(platform)
            return true
        }
        val store = storeKey(offer.merchantName) ?: return true
        if (open.any { storeKey(it.offer.merchantName) == store }) return true
        return ParserUtils.collectLines(context).none { storeKey(it)?.contains(store) == true }
    }

    private fun storeKey(name: String?): String? =
        name?.lowercase(Locale.US)?.filter { it.isLetterOrDigit() }?.takeIf { it.length >= 2 }

    /**
     * Picks the order a completion screen belongs to: the one with the same pay, all of them when the
     * pay is their sum, otherwise the oldest one that a larger tip explains. The rest stay open.
     */
    private fun takeCompleted(platform: GigPlatform, payoutUsd: Double?): CompletedMatch? {
        val open = openAccepted(platform)
        open.lastOrNull { samePay(it.offer.payoutUsd, payoutUsd) }?.let {
            removeFromStack(platform, it)
            return CompletedMatch(it, listOf(it.offer))
        }
        // An add-on that was still undecided: being paid for it settles that it was accepted.
        pendingByPlatform[platform]?.takeIf { samePay(it.offer.payoutUsd, payoutUsd) }?.let {
            pendingByPlatform.remove(platform)
            return CompletedMatch(AcceptedEntry(offer = it.offer, acceptedAtMs = it.firstSeenAtMs), emptyList())
        }
        val newest = open.lastOrNull() ?: return null
        if (open.size == 1 || payoutUsd == null || samePay(open.sumOf { it.offer.payoutUsd ?: 0.0 }, payoutUsd)) {
            activeAcceptedByPlatform.remove(platform)
            earlierAcceptedByPlatform.remove(platform)
            val miles = open.mapNotNull { it.offer.miles }.takeIf { it.size == open.size }?.sum()
            return CompletedMatch(
                entry = newest.copy(offer = newest.offer.copy(miles = miles ?: newest.offer.miles)),
                closedOffers = open.map { it.offer },
            )
        }
        val paid = open.firstOrNull { (it.offer.payoutUsd ?: 0.0) <= payoutUsd } ?: newest
        removeFromStack(platform, paid)
        return CompletedMatch(paid, listOf(paid.offer))
    }

    /**
     * True when [summary] is the late pay screen of an order that was already logged without one. Its
     * pay replaces the logged pay, so the order is never counted twice.
     */
    private fun isPayForClosedOrder(summary: DoorDashCompletionSummary): Boolean {
        val platform = GigPlatform.DOORDASH
        val pay = summary.offerPayout ?: return false
        val candidates = closedWithoutPayScreen.filter {
            summary.capturedAtMs - it.atMs in 0L..LATE_PAY_SCREEN_WINDOW_MS && it.payoutUsd <= pay + 0.01
        }
        if (candidates.isEmpty()) return false

        // DoorDash's own total settles it when it matches what we logged, with or without a new order.
        val logged = orderCompletionLedger.filter { it.summary.gigPlatform == platform }.sumOf { it.summary.payoutUsd ?: 0.0 }
        if (samePay(summary.dashTotal, logged + pay)) return false
        val closed = candidates.firstOrNull { samePay(summary.dashTotal, logged - it.payoutUsd + pay) }
            ?: candidates.firstOrNull { samePay(it.payoutUsd, pay) }
                ?.takeUnless { openAccepted(platform).any { open -> samePay(open.offer.payoutUsd, pay) } }
            ?: candidates.last().takeIf {
                // A bigger tip than offered. Only when no order in progress could explain the pay, and
                // counting it as a new order would go over DoorDash's total.
                openAccepted(platform).isEmpty() &&
                    !samePay(pendingByPlatform[platform]?.offer?.payoutUsd, pay) &&
                    (summary.dashTotal == null || summary.dashTotal < logged + pay)
            }
            ?: return false

        closedWithoutPayScreen.remove(closed)
        seenCompletionKeys.add(summary.dedupeKey)
        recentCompletionWindows.add(
            RecordedCompletionWindow(
                dedupeKey = closed.dedupeKey,
                platform = platform,
                payoutUsd = pay,
                dashTotalUsd = summary.dashTotal,
                offersAccepted = summary.offersAccepted,
                capturedAtMs = summary.capturedAtMs,
            ),
        )
        activeShiftTotals = activeShiftTotals.copy(
            earningsUsd = activeShiftTotals.earningsUsd + pay - closed.payoutUsd,
        )
        val idx = orderCompletionLedger.indexOfLast { it.summary.dedupeKey == closed.dedupeKey }
        if (idx >= 0) {
            val entry = orderCompletionLedger[idx]
            val paid = entry.summary.copy(
                payoutUsd = pay,
                basePayUsd = summary.basePay ?: entry.summary.basePayUsd,
                tipUsd = summary.customerTip ?: entry.summary.tipUsd,
            )
            orderCompletionLedger[idx] = entry.copy(summary = paid)
            onOrderCompletionEnriched?.invoke(closed.dedupeKey, paid)
        }
        return true
    }

    /** The stacked order whose store is named on the confirm screen, when exactly one matches. */
    private fun findNamedStackedOrder(platform: GigPlatform, context: ScreenReadContext): String? {
        val lines = ParserUtils.collectLines(context)
        val stack = earlierAcceptedByPlatform[platform].orEmpty() + listOfNotNull(activeAcceptedByPlatform[platform])
        return stack.singleOrNull { entry ->
            val store = entry.offer.merchantName
            store != null && lines.any { it.equals(store, ignoreCase = true) }
        }?.offer?.fingerprint
    }

    /** The same message stays up across redraws; it must not unassign the next order in the stack. */
    private fun isRepeatedUnassignMessage(platform: GigPlatform, atMs: Long): Boolean {
        val lastAtMs = lastUnassignMessageAtMs[platform] ?: return false
        if (atMs - lastAtMs !in 0L..UNASSIGN_MESSAGE_REPEAT_MS) return false
        lastUnassignMessageAtMs[platform] = atMs
        return true
    }

    private fun hasDropOffCompletionCue(context: ScreenReadContext): Boolean {
        val joined = ParserUtils.collectLines(context).joinToString(" ").lowercase(Locale.US)
        if (joined.isEmpty()) return false
        return DROP_OFF_COMPLETION_CUES.any { cue -> joined.contains(cue) }
    }

    private fun hasArrivalCue(context: ScreenReadContext): Boolean {
        val joined = ParserUtils.collectLines(context).joinToString(" ").lowercase(Locale.US)
        if (joined.isEmpty()) return false
        return ARRIVAL_CUES.any { cue -> joined.contains(cue) }
    }

    private fun resolveUnassigned(
        platform: GigPlatform,
        accepted: AcceptedEntry,
        atMs: Long,
        penalized: Boolean,
        context: ScreenReadContext? = null,
    ): ResolvedOfferEvent {
        val target = accepted.unassignTargetFingerprint?.let { key ->
            earlierAcceptedByPlatform[platform].orEmpty().lastOrNull { it.offer.fingerprint == key }
        } ?: accepted
        removeFromStack(platform, target)
        val event = unassignedEvent(target, atMs, penalized)
            .copy(cancelPay = context?.let { readCancelPay(platform, it, target.offer) })
        lastRemovedByPlatform[platform] = RemovedEntry(event, atMs)
        return event
    }

    /**
     * Reads DoorDash's half pay message. Uses the dollar amount when shown. Otherwise estimates half
     * the offer, except for multi-order offers, where one order's share is unknown.
     */
    private fun readCancelPay(platform: GigPlatform, context: ScreenReadContext, offer: OfferSnapshot): CancelPay? {
        if (platform != GigPlatform.DOORDASH) return null
        val lines = ParserUtils.collectLines(context)
        val idx = lines.indexOfFirst { HALF_PAY_REGEX.matches(it.trim()) }
        if (idx < 0) return null
        val shown = HALF_PAY_REGEX.matchEntire(lines[idx].trim())?.groupValues?.get(1)?.toDoubleOrNull()
            ?: lines.getOrNull(idx + 1)?.let { AMOUNT_ONLY_REGEX.matchEntire(it.trim()) }
                ?.groupValues?.get(1)?.toDoubleOrNull()
        if (shown != null && shown > 0.0) return CancelPay(shown, estimated = false)
        val payout = offer.payoutUsd?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        if ((offer.orderCount ?: 1) >= 2) return null
        return CancelPay(Math.round(payout * 50.0) / 100.0, estimated = true)
    }

    /** Half pay shown on a later screen than the cancellation, or an exact amount replacing an estimate. */
    private fun resolveLateCancelPay(platform: GigPlatform, context: ScreenReadContext): ResolvedOfferEvent? {
        val removed = lastRemovedByPlatform[platform] ?: return null
        if (context.capturedAtMs - removed.lastSeenAtMs !in 0L..CANCEL_PAY_WINDOW_MS) return null
        val pay = readCancelPay(platform, context, removed.event.offer) ?: return null
        val known = removed.event.cancelPay
        val event = if (known == null || (known.estimated && !pay.estimated)) {
            removed.event.copy(cancelPay = pay, isLateCancelPay = true)
        } else {
            null
        }
        lastRemovedByPlatform[platform] = RemovedEntry(event ?: removed.event, context.capturedAtMs)
        return event
    }

    /** DoorDash may show the usual pay summary for a canceled order; its half pay is already logged. */
    private fun isCanceledOrderSummary(summary: DoorDashCompletionSummary): Boolean {
        val platform = GigPlatform.DOORDASH
        val removed = lastRemovedByPlatform[platform] ?: return false
        val paid = removed.event.cancelPay?.amountUsd ?: return false
        val shown = summary.offerPayout ?: return false
        if (summary.capturedAtMs - removed.lastSeenAtMs !in 0L..CANCEL_PAY_WINDOW_MS) return false
        if (kotlin.math.abs(paid - shown) >= 0.01) return false
        val openOrders = earlierAcceptedByPlatform[platform].orEmpty() + listOfNotNull(activeAcceptedByPlatform[platform])
        if (openOrders.any { it.offer.payoutUsd?.let { pay -> kotlin.math.abs(pay - shown) < 0.01 } == true }) return false
        lastRemovedByPlatform[platform] = removed.copy(lastSeenAtMs = summary.capturedAtMs)
        return true
    }

    private fun unassignedEvent(accepted: AcceptedEntry, atMs: Long, penalized: Boolean): ResolvedOfferEvent {
        return ResolvedOfferEvent(
            offer = accepted.offer.copy(
                merchantName = ParserUtils.sanitizeMerchantName(accepted.offer.merchantName),
            ),
            outcome = OfferOutcome.UNASSIGNED,
            resolvedAtMs = atMs,
            elapsedSinceSeenMs = (atMs - accepted.acceptedAtMs).coerceAtLeast(0L),
            storeDwellSec = computeStoreDwellSec(
                arrivedAtMs = accepted.arrivedAtStoreAtMs
                    ?: currentStay()?.takeIf { accepted.storeScreenSeen }?.waitStart(accepted.acceptedAtMs, atMs),
                endAtMs = accepted.pickupConfirmedAtMs ?: atMs,
            ),
            unassignPenalized = penalized,
        )
    }

    /**
     * Landing on the searching screen right after "Confirm your unassign" means the unassign went
     * through, even if its confirmation message was missed. Without this, the order would be
     * logged as a paid delivery.
     */
    private fun maybeResolveUnassignReturnedToIdle(
        platform: GigPlatform,
        idleObservedAtMs: Long,
    ): ResolvedOfferEvent? {
        val accepted = activeAcceptedByPlatform[platform] ?: return null
        val confirmScreenAtMs = accepted.unassignConfirmScreenAtMs ?: return null
        if (accepted.deliveryCompletedCueAtMs != null) return null
        if (idleObservedAtMs - confirmScreenAtMs !in 0L..UNASSIGN_TO_IDLE_WINDOW_MS) return null
        return resolveUnassigned(
            platform = platform,
            accepted = accepted,
            atMs = idleObservedAtMs,
            penalized = !accepted.worryFreeUnassignSeen,
        )
    }

    private fun hasUnassignConfirmScreen(context: ScreenReadContext): Boolean =
        ParserUtils.collectLines(context).any {
            it.replace('\u2019', '\'').lowercase(Locale.US) in UNASSIGN_CONFIRM_SCREEN_LINES
        }

    /** True only when a line states that the order was, or is being, canceled. */
    private fun hasCancellationConfirmation(context: ScreenReadContext): Boolean =
        ParserUtils.collectLines(context).any { CANCELLATION_CONFIRMATION_REGEX.matches(it) }

    /**
     * True only when a line states that the order was already unassigned. Help menus,
     * buttons, and "are you sure" prompts that merely offer to unassign do not count.
     */
    private fun hasUnassignConfirmation(context: ScreenReadContext): Boolean =
        ParserUtils.collectLines(context).any { line ->
            UNASSIGN_CONFIRMATION_REGEXES.any { it.matches(line) }
        }

    /** Only decides penalized vs. worry-free once an unassign is confirmed; never triggers one. */
    private fun hasWorryFreeUnassignCue(context: ScreenReadContext): Boolean {
        val joined = ParserUtils.collectLines(context).joinToString(" ").lowercase(Locale.US)
        return WORRY_FREE_CUE_REGEX.containsMatchIn(joined)
    }

    private fun computeStoreDwellSec(arrivedAtMs: Long?, endAtMs: Long?): Int? {
        if (arrivedAtMs == null || endAtMs == null || endAtMs < arrivedAtMs) return null
        return ((endAtMs - arrivedAtMs) / 1_000L).toInt().coerceIn(0, MAX_STORE_DWELL_SEC)
    }

    /**
     * When a driver finishes a drop-off and returns directly to the idle searching screen
     * (skipping or missing the gig app's completion summary modal), finalize the open accepted
     * order with its realized [actualMinutes] so drive-thru/wait drag is captured accurately.
     */
    private fun maybeReconcileActiveTripReturnedToIdle(
        platform: GigPlatform,
        idleObservedAtMs: Long,
    ): ResolvedOfferEvent? {
        val accepted = activeAcceptedByPlatform[platform] ?: return null
        val payout = accepted.offer.payoutUsd?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val completedTimestampMs = accepted.deliveryCompletedCueAtMs
            ?.takeIf { it > accepted.acceptedAtMs && it <= idleObservedAtMs }
            ?: idleObservedAtMs
        val elapsedMs = (completedTimestampMs - accepted.acceptedAtMs).coerceAtLeast(0L)
        if (accepted.deliveryCompletedCueAtMs == null && elapsedMs < MIN_IDLE_COMPLETION_ELAPSED_MS) {
            return null
        }

        val actualMinutes = ParserUtils.computeActualMinutes(accepted.acceptedAtMs, completedTimestampMs)
            ?: return null
        val estimatedMinutes = accepted.offer.estimatedMinutes?.takeIf { it > 0 }
        val cleanMerchant = ParserUtils.sanitizeMerchantName(accepted.offer.merchantName)
        val storeDwellSec = computeStoreDwellSec(
            arrivedAtMs = accepted.arrivedAtStoreAtMs,
            endAtMs = accepted.pickupConfirmedAtMs,
        )
        val syntheticSummary = OrderCompletionSummary(
            platform = platform.displayName,
            gigPlatform = platform,
            capturedAtMs = completedTimestampMs,
            payoutUsd = payout,
            distanceMiles = accepted.offer.miles,
            durationMinutes = actualMinutes,
            orderCount = ordersIn(accepted.offer),
            actualMinutes = actualMinutes,
            estimatedMinutes = estimatedMinutes,
            merchantName = cleanMerchant,
            storeDwellSec = storeDwellSec,
        )
        return reconcileOrderCompletion(syntheticSummary)?.also {
            if (platform == GigPlatform.DOORDASH) {
                closedWithoutPayScreen += ClosedWithoutPayScreen(syntheticSummary.dedupeKey, payout, completedTimestampMs)
            }
        }
    }

    companion object {
        const val DEFAULT_OFFER_TIMEOUT_MS = 45_000L
        const val RECENT_PENDING_RECOVERY_MS = 10_000L
        const val COMPLETION_DEDUPE_WINDOW_MS = 120_000L
        const val MIN_IDLE_COMPLETION_ELAPSED_MS = 120_000L
        const val MAX_STORE_DWELL_SEC = 7_200
        const val UNASSIGN_TO_IDLE_WINDOW_MS = 60_000L
        const val UNASSIGN_MESSAGE_REPEAT_MS = 15_000L
        const val LATE_PAY_SCREEN_WINDOW_MS = 3 * 3_600_000L
        const val CANCEL_PAY_WINDOW_MS = 120_000L

        // Whole line only, so help text such as "You may receive half pay if..." never counts.
        private val HALF_PAY_REGEX = Regex(
            "(?:you(?:['\u2019]ll| will)(?: still)? (?:receive|get|earn) )?half pay(?: for this (?:order|delivery))?" +
                "(?:(?:,? which is|:)? \\$(\\d{1,3}(?:\\.\\d{2})?))?[.!]?",
            RegexOption.IGNORE_CASE,
        )
        private val AMOUNT_ONLY_REGEX = Regex("\\$(\\d{1,3}\\.\\d{2})")

        // Last screen before an unassign goes through: DoorDash (two versions), then Grubhub.
        private val UNASSIGN_CONFIRM_SCREEN_LINES = setOf(
            "confirm your unassign",
            "unassign order",
            "why can't you deliver this order?",
        )

        // DoorDash renders "Worry-free" with different dash characters across screens.
        private val WORRY_FREE_CUE_REGEX = Regex(
            "worry[-\u2010-\u2015\\s]free unassign|" +
                "(?:completion rate|ratings),? (?:will not|won['\u2019]t) be (?:affected|impacted)",
            RegexOption.IGNORE_CASE,
        )

        private val ARRIVAL_CUES = listOf(
            "arrived at store",
            "arrived at restaurant",
            "arrived at pickup",
        )

        // Matched against a whole line, so "Order canceled by store?" or "If your order was
        // canceled..." help copy never counts as a confirmation.
        private val CANCELLATION_CONFIRMATION_REGEX = Regex(
            "(?:(?:your|this|the) )?(?:order|delivery|batch)(?: has been| was| is being| is)?(?: successfully)? " +
                "cancell?ed(?: successfully)?(?: due to [^?]+)?(?:[.!].*)?",
            RegexOption.IGNORE_CASE,
        )

        private val UNASSIGN_CONFIRMATION_REGEXES = listOf(
            Regex(
                "(?:(?:your|this|the) )?(?:order|delivery)(?: has been| was| is)?(?: successfully)? " +
                    "unassigned(?: successfully)?(?:[.!].*)?",
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                "(?:you(?:['\u2019]ve| have| were| are)(?: been)? )?(?:successfully )?unassigned" +
                    "(?: from (?:this|the|your) (?:order|delivery))?(?: to keep you safe [^?]+)?(?:[.!].*)?",
                RegexOption.IGNORE_CASE,
            ),
        )

        private val DROP_OFF_COMPLETION_CUES = listOf(
            "handed order to customer",
            "handed to customer",
            "handed it to customer",
            "drop-off photo",
            "take a drop-off photo",
            "take a photo",
            "submit photo",
            "photo submitted",
            "confirm drop-off",
            "confirm delivery",
            "complete delivery",
            "mark as delivered",
            "drop-off complete",
            "delivery complete",
        )
    }
}
