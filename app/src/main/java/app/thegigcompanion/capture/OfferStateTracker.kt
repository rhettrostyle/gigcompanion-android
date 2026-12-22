package app.thegigcompanion.capture

import app.thegigcompanion.capture.parsers.DoorDashCompletionSummaryParser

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
)

/**
 * Tracks per-platform pending offers, active accepted offers, and DoorDash completion
 * reconciliation from subsequent allowlisted screen transitions:
 * - [ScreenState.ACTIVE_TRIP] -> [OfferOutcome.ACCEPTED]
 * - [ScreenState.IDLE_WAITING] before timeout -> [OfferOutcome.DECLINED]
 * - [ScreenState.IDLE_WAITING] at/after timeout -> [OfferOutcome.TIMED_OUT]
 * - DoorDash completion summary while `isShiftActive == true` -> [OfferOutcome.COMPLETED]
 */
class OfferStateTracker(
    private val registry: OfferParserRegistry = OfferParserRegistry(),
    private val defaultTimeoutMs: Long = DEFAULT_OFFER_TIMEOUT_MS,
    private val doorDashCompletionParser: DoorDashCompletionSummaryParser = DoorDashCompletionSummaryParser(),
) {
    private data class PendingEntry(
        val offer: OfferSnapshot,
        val firstSeenAtMs: Long,
        val lastSeenAtMs: Long,
    )

    private data class AcceptedEntry(
        val offer: OfferSnapshot,
        val acceptedAtMs: Long,
    )

    private val pendingByPlatform = LinkedHashMap<GigPlatform, PendingEntry>()
    private val activeAcceptedByPlatform = LinkedHashMap<GigPlatform, AcceptedEntry>()
    private val seenCompletionKeys = LinkedHashSet<String>()
    private val completedLedger = ArrayList<CompletedOrderLedgerEntry>()
    private var activeShiftTotals = ActiveShiftTotals()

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

        // DoorDash order-completion summary is strictly gated behind isShiftActive == true.
        if (isShiftActive && platform == GigPlatform.DOORDASH) {
            val summary = doorDashCompletionParser.parse(context, isShiftActive = true)
            if (summary != null) {
                return reconcileDoorDashCompletion(summary)
            }
        }

        val parser = registry.parserFor(platform) ?: return null
        return when (val state = parser.detectScreenState(context)) {
            ScreenState.OFFER_CARD -> {
                val snapshot = parser.parseScreen(context)
                if (snapshot != null) {
                    recordOffer(snapshot)
                }
                null
            }
            ScreenState.ACTIVE_TRIP -> {
                val activeSnapshot = parser.parseScreen(context)
                val resolved = onStateTransition(platform, state, context.capturedAtMs, activeSnapshot)
                if (resolved == null && activeSnapshot != null) {
                    val existingAccepted = activeAcceptedByPlatform[platform]
                    if (existingAccepted != null) {
                        activeAcceptedByPlatform[platform] = existingAccepted.copy(
                            offer = mergePreservingPreOrderFields(existingAccepted.offer, activeSnapshot),
                        )
                    }
                }
                resolved
            }
            ScreenState.IDLE_WAITING,
            ScreenState.OTHER,
            -> onStateTransition(platform, state, context.capturedAtMs)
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

    fun recordOffer(snapshot: OfferSnapshot) {
        val existing = pendingByPlatform[snapshot.platform]
        val firstSeen = if (existing != null && existing.offer.fingerprint == snapshot.fingerprint) {
            existing.firstSeenAtMs
        } else {
            snapshot.capturedAtMs
        }
        val mergedOffer = if (existing != null && existing.offer.fingerprint == snapshot.fingerprint) {
            snapshot.copy(
                payoutUsd = snapshot.payoutUsd ?: existing.offer.payoutUsd,
                miles = snapshot.miles ?: existing.offer.miles,
                estimatedMinutes = snapshot.estimatedMinutes ?: existing.offer.estimatedMinutes,
                merchantName = snapshot.merchantName ?: existing.offer.merchantName,
                deliveryNotes = snapshot.deliveryNotes ?: existing.offer.deliveryNotes,
                gateCode = snapshot.gateCode ?: existing.offer.gateCode,
                offerType = snapshot.offerType ?: existing.offer.offerType,
                stopCount = snapshot.stopCount ?: existing.offer.stopCount,
                itemCount = snapshot.itemCount ?: existing.offer.itemCount,
                dropoffHint = snapshot.dropoffHint ?: existing.offer.dropoffHint,
                offerTimeoutSec = snapshot.offerTimeoutSec ?: existing.offer.offerTimeoutSec,
            )
        } else {
            snapshot
        }
        pendingByPlatform[snapshot.platform] = PendingEntry(
            offer = mergedOffer,
            firstSeenAtMs = firstSeen,
            lastSeenAtMs = snapshot.capturedAtMs,
        )
    }

    fun onStateTransition(
        platform: GigPlatform,
        state: ScreenState,
        observedAtMs: Long,
        activeTripDetails: OfferSnapshot? = null,
    ): ResolvedOfferEvent? {
        val pending = pendingByPlatform[platform] ?: return null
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
        val resolvedOffer = if (outcome == OfferOutcome.ACCEPTED && activeTripDetails != null) {
            mergePreservingPreOrderFields(pending.offer, activeTripDetails)
        } else {
            pending.offer
        }
        if (outcome == OfferOutcome.ACCEPTED) {
            activeAcceptedByPlatform[platform] = AcceptedEntry(
                offer = resolvedOffer,
                acceptedAtMs = observedAtMs,
            )
        }
        return ResolvedOfferEvent(
            offer = resolvedOffer,
            outcome = outcome,
            resolvedAtMs = observedAtMs,
            elapsedSinceSeenMs = elapsedMs,
        )
    }

    private fun reconcileDoorDashCompletion(summary: DoorDashCompletionSummary): ResolvedOfferEvent? {
        if (summary.dashTotal == null &&
            summary.offerPayout == null &&
            summary.onlineTimeMinutes == null &&
            summary.offersAccepted == null
        ) {
            return null
        }

        val key = summary.dedupeKey
        if (!seenCompletionKeys.add(key)) {
            // Repeated accessibility/UI redraw: do not double-log or double-count shift totals.
            // If the driver expanded the breakdown row after initial draw, enrich nullable fields in-place.
            enrichExistingLedgerBreakdown(key, summary)
            return null
        }

        val accepted = activeAcceptedByPlatform.remove(GigPlatform.DOORDASH)
        val reconciledOffer = if (accepted != null) {
            accepted.offer.copy(
                payoutUsd = summary.offerPayout ?: accepted.offer.payoutUsd,
            )
        } else {
            OfferSnapshot(
                platform = GigPlatform.DOORDASH,
                captureSource = CaptureSource.ACCESSIBILITY_TREE,
                capturedAtMs = summary.capturedAtMs,
                payoutUsd = summary.offerPayout,
            )
        }
        val elapsedMs = accepted?.let { (summary.capturedAtMs - it.acceptedAtMs).coerceAtLeast(0L) } ?: 0L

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

        val ledgerEntry = CompletedOrderLedgerEntry(
            offer = reconciledOffer,
            outcome = OfferOutcome.COMPLETED,
            summary = summary,
            completedAtMs = summary.capturedAtMs,
        )
        completedLedger.add(ledgerEntry)

        return ResolvedOfferEvent(
            offer = reconciledOffer,
            outcome = OfferOutcome.COMPLETED,
            resolvedAtMs = summary.capturedAtMs,
            elapsedSinceSeenMs = elapsedMs,
            completionSummary = summary,
        )
    }

    private fun enrichExistingLedgerBreakdown(
        dedupeKey: String,
        summary: DoorDashCompletionSummary,
    ) {
        val idx = completedLedger.indexOfLast { it.summary.dedupeKey == dedupeKey }
        if (idx < 0) return
        val current = completedLedger[idx]
        val mergedSummary = current.summary.copy(
            basePay = current.summary.basePay ?: summary.basePay,
            customerTip = current.summary.customerTip ?: summary.customerTip,
            offersTotal = current.summary.offersTotal ?: summary.offersTotal,
            isPriorityTier = current.summary.isPriorityTier || summary.isPriorityTier,
        )
        if (mergedSummary != current.summary) {
            completedLedger[idx] = current.copy(summary = mergedSummary)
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
            itemCount = base.itemCount ?: incoming.itemCount,
            isAddOn = base.isAddOn || incoming.isAddOn,
            offerTimeoutSec = base.offerTimeoutSec ?: incoming.offerTimeoutSec,
        )
    }

    fun getPendingOffer(platform: GigPlatform): OfferSnapshot? = pendingByPlatform[platform]?.offer

    fun getActiveAcceptedOffer(platform: GigPlatform): OfferSnapshot? = activeAcceptedByPlatform[platform]?.offer

    fun getCompletedOrderLedger(): List<CompletedOrderLedgerEntry> = completedLedger.toList()

    fun getActiveShiftTotals(): ActiveShiftTotals = activeShiftTotals

    fun resetShift() {
        pendingByPlatform.clear()
        activeAcceptedByPlatform.clear()
        seenCompletionKeys.clear()
        completedLedger.clear()
        activeShiftTotals = ActiveShiftTotals()
    }

    fun clear(platform: GigPlatform? = null) {
        if (platform == null) {
            resetShift()
        } else {
            pendingByPlatform.remove(platform)
            activeAcceptedByPlatform.remove(platform)
        }
    }

    companion object {
        const val DEFAULT_OFFER_TIMEOUT_MS = 45_000L
    }
}
