package app.thegigcompanion.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureScaffoldTest {

    private class FakeOfferParser(
        override val platform: GigPlatform,
        private val timeoutSec: Int? = null,
    ) : OfferParser {
        override fun parseNotification(payload: NotificationPayload): OfferSnapshot? {
            if (!payload.combinedText().contains("$")) return null
            return OfferSnapshot(
                platform = platform,
                captureSource = CaptureSource.NOTIFICATION,
                capturedAtMs = payload.postedAtMs,
                payoutUsd = 14.50,
                miles = 3.2,
                merchantName = "Chipotle",
                offerTimeoutSec = timeoutSec,
            )
        }

        override fun detectScreenState(context: ScreenReadContext): ScreenState {
            val joined = context.visibleTexts.joinToString(" ").lowercase()
            return when {
                "accept" in joined && "$" in joined -> ScreenState.OFFER_CARD
                "directions" in joined || "arrived at store" in joined -> ScreenState.ACTIVE_TRIP
                "looking for orders" in joined || "finding trips" in joined -> ScreenState.IDLE_WAITING
                else -> ScreenState.OTHER
            }
        }

        override fun parseScreen(context: ScreenReadContext): OfferSnapshot? {
            if (detectScreenState(context) != ScreenState.OFFER_CARD) return null
            return OfferSnapshot(
                platform = platform,
                captureSource = CaptureSource.ACCESSIBILITY_TREE,
                capturedAtMs = context.capturedAtMs,
                payoutUsd = 14.50,
                miles = 3.2,
                merchantName = "Chipotle",
                offerTimeoutSec = timeoutSec,
            )
        }
    }

    @Test
    fun allowlistMatchesAllFiveGigPackagesAndRejectsOthers() {
        assertEquals(5, GigPlatform.entries.size)
        assertEquals(8, GigPlatform.allowedPackages.size)
        assertEquals(GigPlatform.DOORDASH, GigPlatform.fromPackage("com.dd.driver"))
        assertEquals(GigPlatform.DOORDASH, GigPlatform.fromPackage("com.doordash.driverapp"))
        assertEquals(GigPlatform.DOORDASH, GigPlatform.fromPackage("com.dasher.driver"))
        assertEquals(GigPlatform.UBER_EATS, GigPlatform.fromPackage("com.ubercab.driver"))
        assertEquals(GigPlatform.INSTACART, GigPlatform.fromPackage("com.instacart.client.shopper"))
        assertEquals(GigPlatform.INSTACART, GigPlatform.fromPackage("com.instacart.shopper"))
        assertEquals(GigPlatform.GRUBHUB, GigPlatform.fromPackage("com.grubhub.driver"))
        assertEquals(GigPlatform.WALMART_SPARK, GigPlatform.fromPackage("com.walmart.sparkdriver"))

        assertNull(GigPlatform.fromPackage("com.google.android.apps.messaging"))
        assertNull(GigPlatform.fromPackage("com.whatsapp"))
        assertNull(GigPlatform.fromPackage(""))
        assertNull(GigPlatform.fromPackage(null))
        assertFalse(GigPlatform.isAllowed("com.android.chrome"))
        assertTrue(GigPlatform.isAllowed("com.dd.driver"))
    }

    @Test
    fun activeTripTransitionClassifiesPendingOfferAsAccepted() {
        val registry = OfferParserRegistry(listOf(FakeOfferParser(GigPlatform.DOORDASH)))
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 45_000L)

        val offerRead = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.dd.driver",
                capturedAtMs = 1_000L,
                visibleTexts = listOf("Chipotle", "$14.50", "3.2 mi", "Accept"),
            ),
        )
        assertNull(offerRead)
        assertNotNull(tracker.getPendingOffer(GigPlatform.DOORDASH))

        val resolved = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.dd.driver",
                capturedAtMs = 9_500L,
                visibleTexts = listOf("Directions", "Chipotle"),
            ),
        )
        assertNotNull(resolved)
        assertEquals(OfferOutcome.ACCEPTED, resolved!!.outcome)
        assertEquals(8_500L, resolved.elapsedSinceSeenMs)
        assertNull(tracker.getPendingOffer(GigPlatform.DOORDASH))
    }

    @Test
    fun idleWaitingBeforeTimeoutClassifiesOfferAsDeclined() {
        val registry = OfferParserRegistry(listOf(FakeOfferParser(GigPlatform.UBER_EATS)))
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 30_000L)

        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.ubercab.driver",
                capturedAtMs = 10_000L,
                visibleTexts = listOf("$14.50", "Accept"),
            ),
        )

        val resolved = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.ubercab.driver",
                capturedAtMs = 22_000L,
                visibleTexts = listOf("Finding trips"),
            ),
        )
        assertNotNull(resolved)
        assertEquals(OfferOutcome.DECLINED, resolved!!.outcome)
        assertEquals(12_000L, resolved.elapsedSinceSeenMs)
    }

    @Test
    fun idleWaitingAtOrAfterTimeoutClassifiesOfferAsTimedOut() {
        val registry = OfferParserRegistry(
            listOf(FakeOfferParser(GigPlatform.GRUBHUB, timeoutSec = 40)),
        )
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 90_000L)

        // First frame seen at t=1_000ms
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.grubhub.driver",
                capturedAtMs = 1_000L,
                visibleTexts = listOf("$14.50", "Accept"),
            ),
        )
        // Duplicate frame at t=25_000ms must preserve original firstSeenAtMs=1_000ms
        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.grubhub.driver",
                capturedAtMs = 25_000L,
                visibleTexts = listOf("$14.50", "Accept"),
            ),
        )

        val resolved = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.grubhub.driver",
                capturedAtMs = 42_000L,
                visibleTexts = listOf("Looking for orders"),
            ),
        )
        assertNotNull(resolved)
        assertEquals(OfferOutcome.TIMED_OUT, resolved!!.outcome)
        assertEquals(41_000L, resolved.elapsedSinceSeenMs)
    }

    @Test
    fun multiAppPendingOffersStayIsolatedAndNonAllowedPackagesIgnored() {
        val registry = OfferParserRegistry(
            listOf(
                FakeOfferParser(GigPlatform.DOORDASH),
                FakeOfferParser(GigPlatform.WALMART_SPARK),
            ),
        )
        val tracker = OfferStateTracker(registry = registry, defaultTimeoutMs = 45_000L)

        val ignoredNotif = tracker.onNotification(
            NotificationPayload(
                packageName = "com.google.android.apps.messaging",
                postedAtMs = 500L,
                title = "Friend",
                text = "Send $20 later",
            ),
        )
        assertNull(ignoredNotif)

        val ddOffer = tracker.onNotification(
            NotificationPayload(
                packageName = "com.dd.driver",
                postedAtMs = 1_000L,
                title = "New Order",
                text = "$14.50 for 3.2 mi",
            ),
        )
        assertNotNull(ddOffer)

        tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.walmart.sparkdriver",
                capturedAtMs = 2_000L,
                visibleTexts = listOf("$14.50", "Accept"),
            ),
        )

        // Declining Spark must not clear DoorDash pending offer
        val sparkResolved = tracker.onScreenRead(
            ScreenReadContext(
                packageName = "com.walmart.sparkdriver",
                capturedAtMs = 5_000L,
                visibleTexts = listOf("Looking for orders"),
            ),
        )
        assertEquals(OfferOutcome.DECLINED, sparkResolved?.outcome)
        assertNotNull(tracker.getPendingOffer(GigPlatform.DOORDASH))
    }
}
