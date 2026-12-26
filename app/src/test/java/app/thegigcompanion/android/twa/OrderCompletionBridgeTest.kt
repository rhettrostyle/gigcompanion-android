package app.thegigcompanion.android.twa

import app.thegigcompanion.android.location.BridgedOrderCompletionAction
import app.thegigcompanion.android.location.ShiftPendingActionsStore
import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OfferOutcome
import app.thegigcompanion.capture.OfferParserRegistry
import app.thegigcompanion.capture.OfferStateTracker
import app.thegigcompanion.capture.OrderCompletionParserRegistry
import app.thegigcompanion.capture.OrderCompletionSummary
import app.thegigcompanion.capture.ScreenReadContext
import app.thegigcompanion.capture.parsers.DoorDashParser
import app.thegigcompanion.capture.parsers.GrubhubParser
import app.thegigcompanion.capture.parsers.InstacartParser
import app.thegigcompanion.capture.parsers.SparkParser
import app.thegigcompanion.capture.parsers.UberEatsParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class OrderCompletionBridgeTest {

    private fun sampleActiveShift(shiftId: String = "shift_bridge_01") = ShiftSnapshot(
        isActive = true,
        shiftId = shiftId,
        platform = "Multi-App",
        startedAtMs = 1_700_000_000_000L,
        totalMiles = 14.2,
        earningsUsd = 48.50,
        netPerHourUsd = 29.10,
        acceptedOrders = 3,
        lastLat = 31.3112,
        lastLng = -92.4451,
        lastGeohash = "9vpe123",
        lastFixAtMs = 1_700_003_600_000L,
        fixCount = 12,
        ttsEnabled = true,
        advancedDebugMode = false,
        vehiclePreset = SimpleVehiclePreset.GAS_CAR,
        activeOffer = null,
    )

    @Test
    fun serializesCompletedOrdersPayloadWithExactCompactShapeAcrossAllFivePlatforms() {
        val entries = listOf(
            BridgedOrderCompletionAction(
                dedupeKey = "dd_completion|7.00|13|1|7.00",
                shiftId = "shift_bridge_01",
                platform = "DoorDash",
                totalPay = 7.00,
                basePay = 2.00,
                tip = 5.00,
                distanceMiles = 2.8,
                orderCount = 1,
                completedAt = 1_700_000_600_000L,
                updatedAt = 1_700_000_605_000L,
            ),
            BridgedOrderCompletionAction(
                dedupeKey = "uber_eats_completion|14.75|4.3|24|1|na",
                shiftId = "shift_bridge_01",
                platform = "Uber Eats",
                totalPay = 14.75,
                basePay = null,
                tip = null,
                distanceMiles = 4.3,
                orderCount = 1,
                completedAt = 1_700_001_200_000L,
                updatedAt = 1_700_001_200_000L,
            ),
            BridgedOrderCompletionAction(
                dedupeKey = "instacart_completion|31.40|6.2|48|2|na",
                shiftId = "shift_bridge_01",
                platform = "Instacart",
                totalPay = 31.40,
                basePay = 11.40,
                tip = 20.00,
                distanceMiles = 6.2,
                orderCount = 2,
                completedAt = 1_700_002_000_000L,
                updatedAt = 1_700_002_000_000L,
            ),
            BridgedOrderCompletionAction(
                dedupeKey = "walmart_spark_completion|24.00|na|31|3|na",
                shiftId = "shift_bridge_01",
                platform = "Walmart Spark",
                totalPay = 24.00,
                basePay = 14.00,
                tip = 10.00,
                distanceMiles = null,
                orderCount = 3,
                completedAt = 1_700_002_600_000L,
                updatedAt = 1_700_002_600_000L,
            ),
            BridgedOrderCompletionAction(
                dedupeKey = "grubhub_completion|15.60|3.7|21|1|na",
                shiftId = "shift_bridge_01",
                platform = "Grubhub",
                totalPay = 15.60,
                basePay = 5.60,
                tip = 10.00,
                distanceMiles = 3.7,
                orderCount = 1,
                completedAt = 1_700_003_200_000L,
                updatedAt = 1_700_003_200_000L,
            ),
        )

        val fragment = GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = sampleActiveShift(),
            backgroundGpsRunning = true,
            syncedAtMs = 1_700_003_600_000L,
            overlayActive = true,
            pendingCompletedOrders = entries,
        )

        assertTrue(fragment.contains("${GigCompanionBridge.FRAGMENT_COMPLETED_ORDERS_KEY}="))
        val encoded = fragment
            .split('&')
            .first { it.startsWith("${GigCompanionBridge.FRAGMENT_COMPLETED_ORDERS_KEY}=") }
            .substringAfter('=')
        val decodedJson = URLDecoder.decode(encoded, "UTF-8")

        // Verify all required keys and platform strings appear cleanly
        for (platform in listOf("DoorDash", "Uber Eats", "Instacart", "Walmart Spark", "Grubhub")) {
            assertTrue("Expected $platform in payload", decodedJson.contains("\"$platform\""))
        }
        assertTrue(decodedJson.contains("\"dedupeKey\":\"dd_completion|7.00|13|1|7.00\""))
        assertTrue(decodedJson.contains("\"orderCount\":3"))
        assertTrue(decodedJson.contains("\"updatedAt\":1700000605000"))

        // Strip managed keys cleans stale gc_completed_orders cleanly on next sync
        val stripped = GigCompanionBridge.stripManagedShiftFragmentParams(fragment)
        assertFalse(stripped.contains(GigCompanionBridge.FRAGMENT_COMPLETED_ORDERS_KEY))
    }

    @Test
    fun mergeCompletedOrderListDeduplicatesByDedupeKeyAndEnrichesBreakdownInPlace() {
        val initial = BridgedOrderCompletionAction(
            dedupeKey = "uber_eats_completion|14.50|3.2|20|1|na",
            shiftId = "shift_bridge_01",
            platform = "Uber Eats",
            totalPay = 14.50,
            basePay = null,
            tip = null,
            distanceMiles = 3.2,
            orderCount = 1,
            completedAt = 60_000L,
            updatedAt = 60_000L,
        )

        // First arrival appends
        val afterFirst = ShiftPendingActionsStore.mergeCompletedOrderList(emptyList(), initial)
        assertEquals(1, afterFirst.size)
        assertNull(afterFirst[0].basePay)
        assertNull(afterFirst[0].tip)

        // Delayed breakdown enrichment with same dedupeKey overwrites in place and advances updatedAt
        val enrichedIncoming = initial.copy(
            basePay = 4.50,
            tip = 10.00,
            updatedAt = 62_500L,
        )
        val afterEnrich = ShiftPendingActionsStore.mergeCompletedOrderList(afterFirst, enrichedIncoming)
        assertEquals(1, afterEnrich.size)
        assertEquals(14.50, afterEnrich[0].totalPay, 0.001)
        assertEquals(4.50, afterEnrich[0].basePay!!, 0.001)
        assertEquals(10.00, afterEnrich[0].tip!!, 0.001)
        assertEquals(60_000L, afterEnrich[0].completedAt)
        assertEquals(62_500L, afterEnrich[0].updatedAt)

        // Subsequent distinct delivery appends cleanly as #2 (replay-on-resume preserves full list)
        val second = BridgedOrderCompletionAction(
            dedupeKey = "grubhub_completion|18.25|4.1|22|2|na",
            shiftId = "shift_bridge_01",
            platform = "Grubhub",
            totalPay = 18.25,
            basePay = 6.25,
            tip = 12.00,
            distanceMiles = 4.1,
            orderCount = 2,
            completedAt = 120_000L,
            updatedAt = 120_000L,
        )
        val afterSecond = ShiftPendingActionsStore.mergeCompletedOrderList(afterEnrich, second)
        assertEquals(2, afterSecond.size)
        assertEquals("Uber Eats", afterSecond[0].platform)
        assertEquals("Grubhub", afterSecond[1].platform)
        assertEquals(2, afterSecond[1].orderCount)
    }

    @Test
    fun offerStateTrackerEmitsEnrichmentCallbackWithStableDedupeKeyOnExpandedRedraw() {
        val tracker = OfferStateTracker(
            registry = OfferParserRegistry(
                listOf(
                    DoorDashParser(),
                    UberEatsParser(),
                    InstacartParser(),
                    SparkParser(),
                    GrubhubParser(),
                ),
            ),
            completionRegistry = OrderCompletionParserRegistry.defaultRegistry(),
        )
        val enrichedCallbacks = mutableListOf<Pair<String, OrderCompletionSummary>>()
        tracker.onOrderCompletionEnriched = { key, summary ->
            enrichedCallbacks.add(key to summary)
        }

        val initialCtx = ScreenReadContext(
            packageName = "com.ubercab.driver",
            capturedAtMs = 60_000L,
            visibleTexts = listOf(
                "Delivery Completed",
                "Your earnings",
                "$14.50",
                "3.2 mi",
                "20 min",
            ),
        )
        val firstEvent = tracker.onScreenRead(initialCtx, isShiftActive = true)
        assertNotNull(firstEvent)
        assertEquals(OfferOutcome.COMPLETED, firstEvent!!.outcome)
        val stableKey = firstEvent.orderCompletion!!.dedupeKey
        assertTrue(enrichedCallbacks.isEmpty())

        // Expanded redraw with Base fare + Customer tip fires enrichment callback with identical dedupeKey
        val expandedCtx = initialCtx.copy(
            capturedAtMs = 61_500L,
            visibleTexts = initialCtx.visibleTexts + listOf("Base fare", "$4.50", "Customer tip", "$10.00"),
        )
        assertNull(tracker.onScreenRead(expandedCtx, isShiftActive = true))
        assertEquals(1, enrichedCallbacks.size)
        assertEquals(stableKey, enrichedCallbacks[0].first)
        assertEquals(4.50, enrichedCallbacks[0].second.basePayUsd!!, 0.001)
        assertEquals(10.00, enrichedCallbacks[0].second.tipUsd!!, 0.001)
    }

    @Test
    fun tracksActualElapsedDurationFromAcceptToDropOffAndSanitizesAndroidClassMerchantNames() {
        val tracker = OfferStateTracker(
            registry = OfferParserRegistry(listOf(DoorDashParser())),
            completionRegistry = OrderCompletionParserRegistry.defaultRegistry(),
        )
        val acceptStartMs = 1_700_000_000_000L

        // 1. Offer screen arrives with raw Android windowTitle ("android.view.View") and optimistic 15 min est
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = acceptStartMs - 5_000L,
                windowTitle = "android.view.View",
                visibleTexts = listOf(
                    "android.widget.FrameLayout",
                    "$12.00",
                    "3.4 mi",
                    "15 min",
                    "Accept",
                    "Decline",
                ),
            ),
            isShiftActive = true,
        )
        val pending = tracker.getPendingOffer(GigPlatform.DOORDASH)
        assertNotNull(pending)
        assertNull("Raw Android class name must NEVER become merchantName", pending!!.merchantName)
        assertEquals(15, pending.estimatedMinutes)

        // 2. Driver accepts offer -> ACTIVE_TRIP at t = 0
        val accepted = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = acceptStartMs,
                windowTitle = "com.doordash.driverapp.MainActivity",
                visibleTexts = listOf("Head to store", "Directions", "Pick up by 6:20 PM"),
            ),
            isShiftActive = true,
        )
        assertNotNull(accepted)
        assertEquals(OfferOutcome.ACCEPTED, accepted!!.outcome)

        // 3. Drive-thru wait: 31 minutes later driver hands order to customer
        val dropOffMs = acceptStartMs + 31 * 60_000L
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = dropOffMs,
                windowTitle = "android.view.View",
                visibleTexts = listOf("Handed order to customer", "Complete delivery"),
            ),
            isShiftActive = true,
        )

        // 4. Returns directly to idle searching screen 15s later (even if DoorDash summary modal skipped)
        val completed = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.doordash.driverapp",
                capturedAtMs = dropOffMs + 15_000L,
                windowTitle = "android.view.View",
                visibleTexts = listOf("Looking for offers", "Dash Along the Way"),
            ),
            isShiftActive = true,
        )
        assertNotNull("Expected COMPLETED event on return to idle after drop-off", completed)
        assertEquals(OfferOutcome.COMPLETED, completed!!.outcome)
        assertEquals(31, completed.actualMinutes)
        assertEquals(15, completed.estimatedMinutes)
        assertEquals(31, completed.orderCompletion!!.actualMinutes)
        assertEquals(15, completed.orderCompletion!!.estimatedMinutes)
        assertNull(completed.orderCompletion!!.merchantName)

        // 5. Verify bridged payload serializes actualMinutes & estimatedMinutes cleanly
        val bridged = BridgedOrderCompletionAction(
            dedupeKey = completed.orderCompletion!!.dedupeKey,
            shiftId = "shift_bridge_01",
            platform = "DoorDash",
            totalPay = 12.0,
            distanceMiles = 3.4,
            orderCount = 1,
            completedAt = dropOffMs,
            updatedAt = dropOffMs,
            actualMinutes = completed.actualMinutes,
            estimatedMinutes = completed.estimatedMinutes,
            merchantName = null,
        )
        val payloadJson = GigCompanionBridge.serializeCompletedOrdersPayload(listOf(bridged))
        assertTrue(payloadJson.contains("\"actualMinutes\":31"))
        assertTrue(payloadJson.contains("\"estimatedMinutes\":15"))
        assertFalse(payloadJson.contains("android.view.View"))
    }
}
