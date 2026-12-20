package app.thegigcompanion.capture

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
 * Emitted when a previously seen pending offer resolves to a terminal [OfferOutcome].
 */
data class ResolvedOfferEvent(
    val offer: OfferSnapshot,
    val outcome: OfferOutcome,
    val resolvedAtMs: Long,
    val elapsedSinceSeenMs: Long,
)

/**
 * Tracks per-platform pending offers and classifies terminal outcomes from subsequent
 * allowlisted screen transitions:
 * - [ScreenState.ACTIVE_TRIP] -> [OfferOutcome.ACCEPTED]
 * - [ScreenState.IDLE_WAITING] before timeout -> [OfferOutcome.DECLINED]
 * - [ScreenState.IDLE_WAITING] at/after timeout -> [OfferOutcome.TIMED_OUT]
 */
class OfferStateTracker(
    private val registry: OfferParserRegistry = OfferParserRegistry(),
    private val defaultTimeoutMs: Long = DEFAULT_OFFER_TIMEOUT_MS,
) {
    private data class PendingEntry(
        val offer: OfferSnapshot,
        val firstSeenAtMs: Long,
        val lastSeenAtMs: Long,
    )

    private val pendingByPlatform = LinkedHashMap<GigPlatform, PendingEntry>()

    fun onNotification(payload: NotificationPayload): OfferSnapshot? {
        val parser = registry.parserForPackage(payload.packageName) ?: return null
        val snapshot = parser.parseNotification(payload) ?: return null
        recordOffer(snapshot)
        return snapshot
    }

    fun onScreenRead(context: ScreenReadContext): ResolvedOfferEvent? {
        val platform = GigPlatform.fromPackage(context.packageName) ?: return null
        val parser = registry.parserFor(platform) ?: return null
        return when (val state = parser.detectScreenState(context)) {
            ScreenState.OFFER_CARD -> {
                val snapshot = parser.parseScreen(context)
                if (snapshot != null) {
                    recordOffer(snapshot)
                }
                null
            }
            ScreenState.ACTIVE_TRIP,
            ScreenState.IDLE_WAITING,
            ScreenState.OTHER,
            -> onStateTransition(platform, state, context.capturedAtMs)
        }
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
                deliveryNotes = snapshot.deliveryNotes ?: existing.offer.deliveryNotes,
                gateCode = snapshot.gateCode ?: existing.offer.gateCode,
                offerType = snapshot.offerType ?: existing.offer.offerType,
                stopCount = snapshot.stopCount ?: existing.offer.stopCount,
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
        return ResolvedOfferEvent(
            offer = pending.offer,
            outcome = outcome,
            resolvedAtMs = observedAtMs,
            elapsedSinceSeenMs = elapsedMs,
        )
    }

    fun getPendingOffer(platform: GigPlatform): OfferSnapshot? = pendingByPlatform[platform]?.offer

    fun clear(platform: GigPlatform? = null) {
        if (platform == null) {
            pendingByPlatform.clear()
        } else {
            pendingByPlatform.remove(platform)
        }
    }

    companion object {
        const val DEFAULT_OFFER_TIMEOUT_MS = 45_000L
    }
}
