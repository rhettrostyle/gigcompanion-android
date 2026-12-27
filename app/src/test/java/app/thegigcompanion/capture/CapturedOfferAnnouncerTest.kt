package app.thegigcompanion.capture

import app.thegigcompanion.android.auto.CarTtsFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CapturedOfferAnnouncerTest {

    private fun offer(
        payout: Double? = 8.5,
        miles: Double? = 4.6,
        platform: GigPlatform = GigPlatform.DOORDASH,
        source: CaptureSource = CaptureSource.ACCESSIBILITY_TREE,
    ) = OfferSnapshot(
        platform = platform,
        captureSource = source,
        capturedAtMs = 0L,
        payoutUsd = payout,
        miles = miles,
        merchantName = "Panera Bread",
    )

    @Test
    fun sameOfferIsSpokenOnceAcrossRedrawsLateFieldsAndBothCaptureSources() {
        val deduper = OfferSpeechDeduper(quietMs = 1_000L)
        assertTrue(deduper.shouldAnnounce(offer(miles = null, source = CaptureSource.NOTIFICATION), 0L))
        assertFalse(deduper.shouldAnnounce(offer(), 900L))
        // Still on screen past the quiet window: each sighting keeps it quiet
        assertFalse(deduper.shouldAnnounce(offer(), 1_800L))
        // Gone long enough, so the same pay is a new offer
        assertTrue(deduper.shouldAnnounce(offer(), 2_800L))
    }

    @Test
    fun differentPayOrAppIsSpokenAndSwitchingAppsDoesNotRepeat() {
        val deduper = OfferSpeechDeduper(quietMs = 1_000L)
        assertTrue(deduper.shouldAnnounce(offer(), 0L))
        assertTrue(deduper.shouldAnnounce(offer(payout = 12.0), 10L))
        assertTrue(deduper.shouldAnnounce(offer(platform = GigPlatform.UBER_EATS), 20L))
        assertFalse(deduper.shouldAnnounce(offer(), 30L))
        assertFalse(deduper.shouldAnnounce(offer(payout = null), 40L))
    }

    @Test
    fun spokenTextCoversPayMilesAndGrade() {
        assertEquals(
            "DoorDash, $8.50 for 4.6 miles. A-Tier offer, $24 per hour net.",
            CarTtsFormatter.formatCapturedOffer("DoorDash", 8.5, 4.6, 24.2, "A"),
        )
        // Missing miles and an offer that loses money are never read as zero or a negative rate
        assertEquals(
            "Uber Eats, $3.00. Low value offer.",
            CarTtsFormatter.formatCapturedOffer("Uber Eats", 3.0, null, -2.0, "F"),
        )
    }

    @Test
    fun bothCaptureServicesAnnounceOffers() {
        for (service in listOf("GigScreenReaderService", "GigNotificationListenerService")) {
            val path = "src/main/java/app/thegigcompanion/capture/$service.kt"
            val source = listOf(File(path), File("app", path)).first { it.exists() }.readText()
            assertTrue(service, source.contains("CapturedOfferAnnouncer.announce("))
        }
    }
}
