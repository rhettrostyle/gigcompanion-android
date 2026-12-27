package app.thegigcompanion.capture

import java.util.Locale

/** One finished order: its total time, and items for a shopping order. */
data class TripSample(
    val store: String,
    val miles: Double,
    val minutes: Int,
    val items: Int? = null,
    val completedAtMs: Long = 0L,
)

enum class OfferTimeSource { SHOP_LEARNED, SHOP_DEFAULT, STORE_LEARNED, AVERAGE_LEARNED, APP_ESTIMATE, DISTANCE, NO_DETAILS }

data class OfferTime(
    val minutes: Double,
    val source: OfferTimeSource,
    val runs: Int = 0,
    /** The driver's usual wait at this store. */
    val storeWaitMinutes: Int? = null,
)

data class StoreTier(val itemsPerHour: Double, val bufferMinutes: Double, val heavy: Boolean, private val names: Regex) {
    fun matches(store: String) = names.containsMatchIn(store)
}

/**
 * How long an offer will take. `worker/storeTimes.ts` in the web repository uses the same rules and
 * the same test cases, so both apps show the same $/hr. Change them together.
 */
object StoreTimes {
    private const val MINUTES_PER_MILE = 2.5
    /** Usual time not spent driving: waiting at the store plus the hand-off. */
    private const val DEFAULT_STOP_MINUTES = 6.0
    private const val HANDOFF_MINUTES = 2.0
    private const val MIN_STORE_RUNS = 2
    private const val MIN_ANY_STORE_SHOPS = 3
    private const val MIN_ANY_STORE_RUNS = 5
    const val NO_DETAILS_MINUTES = 18.0
    const val DEFAULT_SECONDS_PER_ITEM = 45.0

    private fun tier(perHour: Double, buffer: Double, heavy: Boolean, names: String) =
        StoreTier(perHour, buffer, heavy, Regex(names, RegexOption.IGNORE_CASE))

    private val STANDARD = tier(
        45.0, 7.0, false,
        """kroger|walmart|target|publix|safeway|albertsons|h-?e-?b|meijer|super\s*1|brookshire|rouses""",
    )
    private val TIERS = listOf(
        tier(20.0, 12.0, true, """restaurant\s*depot|chef['’]?s?\s*store|ulta|sephora"""),
        tier(25.0, 10.0, true, """costco|sam['’]?s\s*club|lowe['’]?s|home\s*depot|tractor\s*supply|bj['’]?s"""),
        tier(35.0, 4.0, false, """\bcvs\b|walgreens|dollar\s*general|family\s*dollar|dollar\s*tree|rite\s*aid"""),
        tier(65.0, 5.0, false, """\baldi\b|lidl|trader\s*joe"""),
        STANDARD,
    )

    fun matchedTier(store: String?): StoreTier? = store?.let { name -> TIERS.firstOrNull { it.matches(name) } }

    private fun tierFor(store: String?): StoreTier = matchedTier(store) ?: STANDARD

    fun normalize(store: String?): String = store.orEmpty().lowercase(Locale.US)
        .replace(Regex("""#\s*\d+|store\s*#?\s*\d+"""), "")
        .replace(Regex("""[^a-z0-9\s]"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()

    /** Items to shop for, or null for a normal pickup, which can also show an item count. */
    fun shopItems(offer: OfferSnapshot): Int? = offer.itemCount?.takeIf {
        it > 0 && (offer.platform == GigPlatform.INSTACART || offer.offerType?.contains("shop", ignoreCase = true) == true)
    }

    /** Orders worked at the same time share minutes, so neither shows how long one order takes. */
    fun withoutOverlaps(samples: List<TripSample>): List<TripSample> = samples.filter { a ->
        samples.none { b ->
            a !== b && a.completedAtMs - a.minutes * 60_000L < b.completedAtMs - OVERLAP_SLACK_MS &&
                b.completedAtMs - b.minutes * 60_000L < a.completedAtMs - OVERLAP_SLACK_MS
        }
    }

    fun resolve(
        store: String?,
        miles: Double?,
        shopItems: Int?,
        appMinutes: Int?,
        pace: Double,
        secondsPerItem: Double = DEFAULT_SECONDS_PER_ITEM,
        samples: List<TripSample> = emptyList(),
    ): OfferTime {
        val key = normalize(store)
        val offerMiles = miles ?: 0.0
        fun drive(mi: Double) = mi * MINUTES_PER_MILE * pace
        val usable = samples.filter { it.miles > 0.0 && it.minutes in 3..180 }

        if (shopItems != null && shopItems > 0) {
            val shops = usable.filter { (it.items ?: 0) > 0 }.map {
                val shopping = it.minutes - maxOf(6.0, drive(it.miles)) - tierFor(it.store).bufferMinutes
                it.store to (shopping * 60.0 / it.items!!).coerceIn(10.0, 300.0)
            }
            val here = shops.filter { key.isNotEmpty() && it.first == key }
            val learned = when {
                here.size >= MIN_STORE_RUNS -> here
                shops.size >= MIN_ANY_STORE_SHOPS -> shops
                else -> emptyList()
            }
            val tier = tierFor(store)
            val perItem = round1(
                if (learned.isNotEmpty()) median(learned.map { it.second })
                else maxOf(3600.0 / tier.itemsPerHour, secondsPerItem),
            )
            val minutes = round1(maxOf(6.0, drive(offerMiles))) + tier.bufferMinutes + round1(shopItems * perItem / 60.0)
            val source = if (learned.isNotEmpty()) OfferTimeSource.SHOP_LEARNED else OfferTimeSource.SHOP_DEFAULT
            return OfferTime(round1(minutes), source, learned.size)
        }

        val stops = usable.filter { (it.items ?: 0) == 0 }
            .map { it.store to (it.minutes - drive(it.miles)).coerceIn(HANDOFF_MINUTES, 90.0) }
        val here = stops.filter { key.isNotEmpty() && it.first == key }
        if (offerMiles > 0.0 && here.size >= MIN_STORE_RUNS) {
            val stop = median(here.map { it.second })
            return OfferTime(
                minutes = round1(maxOf(5.0, drive(offerMiles) + stop)),
                source = OfferTimeSource.STORE_LEARNED,
                runs = here.size,
                storeWaitMinutes = Math.round(stop - HANDOFF_MINUTES).toInt(),
            )
        }
        if (appMinutes != null && appMinutes > 0) {
            return OfferTime(round1(maxOf(5.0, appMinutes * pace)), OfferTimeSource.APP_ESTIMATE)
        }
        if (offerMiles <= 0.0) return OfferTime(NO_DETAILS_MINUTES, OfferTimeSource.NO_DETAILS)
        if (stops.size >= MIN_ANY_STORE_RUNS) {
            val minutes = maxOf(5.0, drive(offerMiles) + median(stops.map { it.second }))
            return OfferTime(round1(minutes), OfferTimeSource.AVERAGE_LEARNED, stops.size)
        }
        val minutes = maxOf(8.0, (offerMiles * MINUTES_PER_MILE + DEFAULT_STOP_MINUTES) * pace)
        return OfferTime(round1(minutes), OfferTimeSource.DISTANCE)
    }

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0

    private const val OVERLAP_SLACK_MS = 90_000L
}
