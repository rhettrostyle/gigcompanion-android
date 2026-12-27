package app.thegigcompanion.capture

import app.thegigcompanion.android.auto.AutoCompanionHelper
import app.thegigcompanion.android.auto.TierColorKey
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.android.tax.MileageRateConfig

/**
 * Canonical offer verdict emitted by [OfferEvaluator].
 * Downstream surfaces (such as the floating Offer Overlay) map this enum directly without
 * duplicating or hardcoding any $/mi or $/hr thresholds.
 */
enum class OfferVerdict {
    ACCEPT_STRONG,
    ACCEPT_GOOD,
    BORDERLINE_CAUTION,
    DECLINE_WEAK,
}

/**
 * Full evaluated profitability & tier verdict for an incoming [OfferSnapshot].
 */
data class OfferEvaluation(
    val verdict: OfferVerdict,
    val tierColorKey: TierColorKey,
    val gradeLetter: String,
    val payoutUsd: Double,
    val miles: Double?,
    val effectiveMinutes: Double,
    val estimatedMinutesProvided: Boolean,
    val fuelCostUsd: Double,
    val wearCostUsd: Double,
    val netPayUsd: Double,
    val grossPerMileUsd: Double?,
    val netPerMileUsd: Double?,
    val netPerHourUsd: Double,
    val plainVerdictLabel: String,
)

/**
 * Single source of truth for evaluating parsed incoming gig offers on Android.
 *
 * Mirrors the canonical GigCompanion offer math (`worker/offers.ts`) and delegates tier color
 * resolution to [AutoCompanionHelper.resolveTierColorKey] so Android Auto, TTS, and the
 * floating Offer Overlay always agree on the verdict color.
 */
object OfferEvaluator {
    const val DEFAULT_PACE_MULTIPLIER = 0.85
    const val DEFAULT_WEAR_RATE_PER_MILE_USD = 0.0
    const val DEFAULT_MIN_DOLLARS_PER_MILE = 1.50
    const val DEFAULT_MIN_ORDER_PAYOUT = 6.50
    const val DEFAULT_MIN_SHOP_PAYOUT = 12.0
    const val DEFAULT_FALLBACK_MINUTES = StoreTimes.NO_DETAILS_MINUTES

    fun evaluate(
        offer: OfferSnapshot,
        vehiclePreset: SimpleVehiclePreset = SimpleVehiclePreset.GAS_CAR,
        wearRatePerMileUsd: Double = DEFAULT_WEAR_RATE_PER_MILE_USD,
        paceMultiplier: Double = DEFAULT_PACE_MULTIPLIER,
        minDollarsPerMile: Double = DEFAULT_MIN_DOLLARS_PER_MILE,
        minOrderPayout: Double = DEFAULT_MIN_ORDER_PAYOUT,
        secondsPerItem: Double = StoreTimes.DEFAULT_SECONDS_PER_ITEM,
        mpg: Double = vehiclePreset.mpg,
        fuelPrice: Double = vehiclePreset.fuelCostPerUnit,
        samples: List<TripSample> = emptyList(),
        irsRatePerMileUsd: Double = MileageRateConfig.periodFor().ratePerMile,
    ): OfferEvaluation? {
        val payout = offer.payoutUsd?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val miles = offer.miles?.takeIf { it.isFinite() && it > 0.0 }
        val safePace = paceMultiplier.takeIf { it.isFinite() && it in 0.5..1.5 } ?: DEFAULT_PACE_MULTIPLIER
        val safeWearRate = wearRatePerMileUsd.takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(2.0)
            ?: DEFAULT_WEAR_RATE_PER_MILE_USD
        val safeMpg = mpg.coerceIn(8.0, 150.0)
        val safeFuelPrice = fuelPrice.coerceIn(0.5, 15.0)
        val safeMinDpm = minDollarsPerMile.takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_MIN_DOLLARS_PER_MILE
        val safeMinPayout = minOrderPayout.takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_MIN_ORDER_PAYOUT

        val providedMinutes = offer.estimatedMinutes?.takeIf { it > 0 }
        val shopItems = StoreTimes.shopItems(offer)
        val time = StoreTimes.resolve(
            store = offer.merchantName,
            miles = miles,
            shopItems = shopItems,
            appMinutes = providedMinutes,
            pace = safePace,
            secondsPerItem = secondsPerItem,
            samples = samples,
        )
        // Heavy or large orders take longer to load and carry, as in Offer Check.
        val heavyLoad = StoreTimes.matchedTier(offer.merchantName)?.heavy == true || (shopItems ?: 0) >= 25
        val effectiveMinutes = round1(time.minutes + if (heavyLoad) 3.0 else 0.0)

        val fuelCost = if (miles != null) round2((miles / safeMpg) * safeFuelPrice) else 0.0
        val wearCost = if (miles != null) round2(miles * safeWearRate) else 0.0
        val netPay = round2(payout - fuelCost - wearCost)
        val grossPerMile = miles?.let { round2(payout / it) }
        val netPerMile = miles?.let { round2(netPay / it) }
        val netPerHour = round2((netPay * 60.0) / effectiveMinutes)

        val subIrs = grossPerMile != null && grossPerMile < irsRatePerMileUsd
        val subMinDpm = grossPerMile != null && grossPerMile < minOf(1.0, safeMinDpm * 0.7)
        val subMinPayout = payout < minOf(4.5, safeMinPayout * 0.75)

        val belowShopFloor = shopItems != null && payout < DEFAULT_MIN_SHOP_PAYOUT

        val strongHourlyTarget = maxOf(24.0, vehiclePreset.targetHourlyUsd)

        val (verdict, gradeLetter) = when {
            subIrs || netPay <= 0.0 || belowShopFloor || (subMinDpm && netPerHour < 15.0) || netPerHour < 11.0 -> {
                val grade = if (subIrs || netPay <= 0.0) "F" else "D"
                OfferVerdict.DECLINE_WEAK to grade
            }
            ((grossPerMile == null || grossPerMile >= maxOf(1.8, safeMinDpm)) &&
                netPerHour >= strongHourlyTarget &&
                !subMinPayout) ||
                (payout >= 20.0 && (netPerMile == null || netPerMile >= 1.25) && netPerHour >= 20.0) -> {
                val grade = if (netPerHour >= 30.0 && (grossPerMile == null || grossPerMile >= 2.5)) {
                    "S"
                } else {
                    "A"
                }
                OfferVerdict.ACCEPT_STRONG to grade
            }
            else -> {
                val meetsMinDpm = grossPerMile == null || grossPerMile >= safeMinDpm
                if (netPerHour >= 17.5 && meetsMinDpm) OfferVerdict.ACCEPT_GOOD to "B" else OfferVerdict.BORDERLINE_CAUTION to "C"
            }
        }

        val tierColorKey = AutoCompanionHelper.resolveTierColorKey(gradeLetter, netPerHour)
        val plainVerdict = AutoCompanionHelper.formatPlainOfferVerdict(gradeLetter, netPerHour)

        return OfferEvaluation(
            verdict = verdict,
            tierColorKey = tierColorKey,
            gradeLetter = gradeLetter,
            payoutUsd = round2(payout),
            miles = miles?.let { round2(it) },
            effectiveMinutes = effectiveMinutes,
            estimatedMinutesProvided = providedMinutes != null,
            fuelCostUsd = fuelCost,
            wearCostUsd = wearCost,
            netPayUsd = netPay,
            grossPerMileUsd = grossPerMile,
            netPerMileUsd = netPerMile,
            netPerHourUsd = netPerHour,
            plainVerdictLabel = plainVerdict,
        )
    }

    private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0

    private fun round2(v: Double): Double = Math.round(v * 100.0) / 100.0
}
