package app.thegigcompanion.android.tax

import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/** One published standard mileage rate, in effect from [startDate] until the next period starts. */
data class MileageRatePeriod(
    val taxYear: Int,
    val startDate: LocalDate,
    val ratePerMile: Double,
) {
    /** `$0.76/mi`, or `$0.725/mi` when the rate has a half cent. */
    val rateLabel: String
        get() {
            val thousandths = (ratePerMile * 1000).roundToInt()
            val pattern = if (thousandths % 10 == 0) "$%.2f/mi" else "$%.3f/mi"
            return String.format(Locale.US, pattern, ratePerMile)
        }
}

/**
 * Single source of truth for standard business mileage rates, keyed by `country_code`, then tax year.
 * Web mirror: `gigcompanion` `web/src/config/irsMileageRates.ts`.
 *
 * Add published rates only. A date after the last published period keeps using that period, and
 * [MileageRatePeriod.taxYear] still names the year the rate was published for.
 */
object MileageRateConfig {
    const val DEFAULT_COUNTRY_CODE = "US"

    // TODO(IRS 2027): No 2027 rate was found as of Dec 27, 2026. Add a 2027 entry once the IRS notice is out.
    val RATES_BY_COUNTRY: Map<String, Map<Int, List<MileageRatePeriod>>> = mapOf(
        "US" to mapOf(
            // IRS Notice 2026-10, business rate revised mid-year in Internal Revenue Bulletin 2026-29.
            2026 to listOf(
                MileageRatePeriod(2026, LocalDate.of(2026, 1, 1), 0.725),
                MileageRatePeriod(2026, LocalDate.of(2026, 7, 1), 0.76),
            ),
        ),
    )

    /** Rate in effect on [date]. Dates before the first configured period use that first period. */
    fun periodFor(
        date: LocalDate = LocalDate.now(),
        countryCode: String = DEFAULT_COUNTRY_CODE,
    ): MileageRatePeriod {
        val periods = requireNotNull(RATES_BY_COUNTRY[countryCode]) {
            "No mileage rates configured for $countryCode"
        }.values.flatten().sortedBy { it.startDate }
        return periods.lastOrNull { !it.startDate.isAfter(date) } ?: periods.first()
    }
}
