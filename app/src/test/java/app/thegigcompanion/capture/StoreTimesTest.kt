package app.thegigcompanion.capture

import app.thegigcompanion.android.location.OfferGradingStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The numbers here are repeated in `web/e2e/offer-time.spec.ts` in the web repository. Keep them equal. */
class StoreTimesTest {
    private fun trip(store: String, miles: Double, minutes: Int, items: Int? = null, atMin: Long = 0L) =
        TripSample(store, miles, minutes, items, atMin * 60_000L)

    private fun time(
        store: String? = "Wingstop", miles: Double? = 4.0, items: Int? = null, app: Int? = null,
        pace: Double = 0.85, sec: Double = 45.0, trips: List<TripSample> = emptyList(),
    ) = StoreTimes.resolve(store, miles, items, app, pace, sec, trips)

    private val wingstop = listOf(trip("wingstop", 2.0, 20), trip("wingstop", 6.0, 32), trip("wingstop", 3.0, 21))
    private val kroger = listOf(trip("kroger", 2.0, 33, 20), trip("kroger", 4.0, 45, 30))

    @Test
    fun sharedCases() {
        assertEquals(13.6, time().minutes, 0.001)
        assertEquals(16.0, time(pace = 1.0).minutes, 0.001)
        assertEquals(17.0, time(app = 20).minutes, 0.001)
        assertEquals(18.0, time(miles = null).minutes, 0.001)
        // Same store: a longer trip takes longer, and the usual wait is the same.
        assertEquals(24.3, time(trips = wingstop).minutes, 0.001)
        assertEquals(37.0, time(miles = 10.0, trips = wingstop).minutes, 0.001)
        assertEquals(24.3, time(store = "Wingstop #123", app = 20, trips = wingstop).minutes, 0.001)
        assertEquals(14, time(trips = wingstop).storeWaitMinutes)
        // Another store, once there are enough runs.
        assertEquals(13.6, time(store = "Subway", trips = wingstop).minutes, 0.001)
        assertEquals(24.3, time(store = "Subway", trips = wingstop + wingstop).minutes, 0.001)
        // Shopping.
        assertEquals(42.2, time(store = "Kroger", items = 20).minutes, 0.001)
        assertEquals(35.3, time(store = "Kroger", items = 20, trips = kroger).minutes, 0.001)
    }

    @Test
    fun ordersWorkedTogetherAreNotUsed() {
        val stacked = listOf(trip("a", 2.0, 30, atMin = 100), trip("b", 2.0, 30, atMin = 110), trip("c", 2.0, 20, atMin = 140))
        assertEquals(listOf("c"), StoreTimes.withoutOverlaps(stacked).map { it.store })
    }

    @Test
    fun itemCountOnARestaurantOrderIsNotShopping() {
        fun offer(type: String) = OfferSnapshot(
            platform = GigPlatform.DOORDASH, captureSource = CaptureSource.ACCESSIBILITY_TREE, capturedAtMs = 1L,
            payoutUsd = 15.0, miles = 3.0, merchantName = "Kroger", itemCount = 20, offerType = type,
        )
        assertNull(StoreTimes.shopItems(offer("Delivery")))
        assertEquals(20, StoreTimes.shopItems(offer("Shop & Deliver")))
        val pickup = OfferEvaluator.evaluate(offer("Delivery"))!!
        val shop = OfferEvaluator.evaluate(offer("Shop & Deliver"))!!
        assertTrue(shop.netPerHourUsd < pickup.netPerHourUsd / 2)
    }

    @Test
    fun paceAndGasChangeTheCard() {
        val offer = OfferSnapshot(
            platform = GigPlatform.DOORDASH, captureSource = CaptureSource.ACCESSIBILITY_TREE, capturedAtMs = 1L,
            payoutUsd = 10.0, miles = 4.0, merchantName = "Wingstop",
        )
        val eval = OfferEvaluator.evaluate(offer, paceMultiplier = 1.0, mpg = 27.0, fuelPrice = 3.0)!!
        assertEquals(35.85, eval.netPerHourUsd, 0.001)
    }

    @Test
    fun savedTripsAndWebSettingsAreChecked() {
        val trips = kroger + wingstop
        assertEquals(trips, OfferGradingStore.parseTrips(OfferGradingStore.serializeTrips(trips)))
        assertTrue(OfferGradingStore.parseTrips("not json").isEmpty())
        assertEquals(0.75, OfferGradingStore.parseSetting("pace", "0.75")!!, 0.001)
        listOf("9", "NaN", "x", null).forEach { assertNull(OfferGradingStore.parseSetting("pace", it)) }
        assertNull(OfferGradingStore.parseSetting("other", "1"))
    }
}
