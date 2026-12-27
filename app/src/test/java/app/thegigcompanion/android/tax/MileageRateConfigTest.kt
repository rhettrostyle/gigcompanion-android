package app.thegigcompanion.android.tax

import app.thegigcompanion.capture.CaptureSource
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OfferEvaluator
import app.thegigcompanion.capture.OfferSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class MileageRateConfigTest {

    private fun rateOn(year: Int, month: Int, day: Int) =
        MileageRateConfig.periodFor(LocalDate.of(year, month, day))

    @Test
    fun usRates_splitAtMidYear2026() {
        assertEquals(0.725, rateOn(2026, 1, 1).ratePerMile, 0.0)
        assertEquals(0.725, rateOn(2026, 6, 30).ratePerMile, 0.0)
        assertEquals(0.76, rateOn(2026, 7, 1).ratePerMile, 0.0)
        assertEquals(0.76, rateOn(2026, 12, 31).ratePerMile, 0.0)
    }

    @Test
    fun rateLabel_keepsHalfCents() {
        assertEquals("$0.725/mi", rateOn(2026, 1, 1).rateLabel)
        assertEquals("$0.76/mi", rateOn(2026, 12, 31).rateLabel)
    }

    @Test
    fun everyPeriod_isFiledUnderTheTaxYearItStartsIn() {
        for (years in MileageRateConfig.RATES_BY_COUNTRY.values) {
            for ((year, periods) in years) {
                for (period in periods) {
                    assertEquals(year, period.taxYear)
                    assertEquals(year, period.startDate.year)
                }
            }
        }
    }

    @Test
    fun yearWithoutPublishedRate_keepsLatestRateAndItsOwnYear() {
        val latest = MileageRateConfig.RATES_BY_COUNTRY.getValue("US").values.flatten().maxBy { it.startDate }
        assertEquals(latest, rateOn(latest.taxYear + 1, 1, 1))
    }

    @Test
    fun unknownCountry_isRejectedInsteadOfUsingUsRates() {
        assertThrows(IllegalArgumentException::class.java) {
            MileageRateConfig.periodFor(LocalDate.of(2026, 12, 31), "CA")
        }
    }

    @Test
    fun offerEvaluator_gradesFailBelowTheConfiguredRate() {
        fun gradeAt(payout: Double) = OfferEvaluator.evaluate(
            offer = OfferSnapshot(
                platform = GigPlatform.DOORDASH,
                captureSource = CaptureSource.ACCESSIBILITY_TREE,
                capturedAtMs = 0L,
                payoutUsd = payout,
                miles = 10.0,
                estimatedMinutes = 10,
            ),
            irsRatePerMileUsd = rateOn(2026, 12, 31).ratePerMile,
        )!!.gradeLetter
        assertEquals("F", gradeAt(7.50))
        assertNotEquals("F", gradeAt(7.60))
    }
}
