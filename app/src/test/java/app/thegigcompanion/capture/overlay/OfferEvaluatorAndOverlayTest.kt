package app.thegigcompanion.capture.overlay

import app.thegigcompanion.android.auto.TierColorKey
import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.capture.CaptureSource
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.OfferEvaluator
import app.thegigcompanion.capture.OfferSnapshot
import app.thegigcompanion.capture.OfferVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OfferEvaluatorAndOverlayTest {

    @Test
    fun mapsStrongBorderlineAndWeakEvaluatorVerdictsDirectlyToOverlayTints() {
        // 1. RAINBOW (Accept / Strong): $18.00 for 4.0 mi, 20 min
        val strongOffer = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = 1_000L,
            payoutUsd = 18.00,
            miles = 4.0,
            estimatedMinutes = 20,
            merchantName = "Outback Steakhouse",
            offerTimeoutSec = 38,
        )
        val strongEval = OfferEvaluator.evaluate(
            offer = strongOffer,
            vehiclePreset = SimpleVehiclePreset.GAS_CAR,
            wearRatePerMileUsd = 0.10,
        )
        assertNotNull(strongEval)
        assertEquals(OfferVerdict.ACCEPT_STRONG, strongEval!!.verdict)
        assertEquals(TierColorKey.RAINBOW, strongEval.tierColorKey)

        val strongOverlay = OfferOverlayMapper.toOverlayState(strongOffer, strongEval)
        assertEquals(OverlayTint.RAINBOW, strongOverlay.tint)
        assertTrue(strongOverlay.verdictBadgeText.startsWith("ACCEPT · "))
        assertEquals("$18.00", strongOverlay.payoutText)
        assertEquals("4.0 mi", strongOverlay.milesText)
        assertEquals("$4.50/mi", strongOverlay.grossPerMileText)
        assertTrue(strongOverlay.netPerMileText.endsWith("/mi"))
        assertTrue(strongOverlay.netPerHourText.endsWith("/hr"))
        assertEquals(38_000L, strongOverlay.autoDismissMs)

        // 2. YELLOW (Borderline / Caution): $9.50 for 5.2 mi, 45 min
        val borderlineOffer = OfferSnapshot(
            platform = GigPlatform.UBER_EATS,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = 2_000L,
            payoutUsd = 9.50,
            miles = 5.2,
            estimatedMinutes = 45,
            merchantName = "Panda Express",
        )
        val borderlineEval = OfferEvaluator.evaluate(
            offer = borderlineOffer,
            vehiclePreset = SimpleVehiclePreset.GAS_CAR,
            wearRatePerMileUsd = 0.10,
        )
        assertNotNull(borderlineEval)
        assertEquals(OfferVerdict.BORDERLINE_CAUTION, borderlineEval!!.verdict)
        assertEquals(TierColorKey.YELLOW, borderlineEval.tierColorKey)

        val borderlineOverlay = OfferOverlayMapper.toOverlayState(borderlineOffer, borderlineEval)
        assertEquals(OverlayTint.YELLOW, borderlineOverlay.tint)
        assertTrue(borderlineOverlay.verdictBadgeText.startsWith("CAUTION · "))
        assertEquals(OfferOverlayMapper.DEFAULT_AUTO_DISMISS_MS, borderlineOverlay.autoDismissMs)

        // The same offer in 32 minutes is a good one: GREEN
        val goodOffer = borderlineOffer.copy(estimatedMinutes = 32)
        val goodEval = OfferEvaluator.evaluate(goodOffer)!!
        assertEquals("B", goodEval.gradeLetter)
        assertEquals(OfferVerdict.ACCEPT_GOOD, goodEval.verdict)
        assertEquals(OverlayTint.GREEN, OfferOverlayMapper.mapTierColorToTint(goodEval.tierColorKey))
        val goodOverlay = OfferOverlayMapper.toOverlayState(goodOffer, goodEval)
        assertEquals(OverlayTint.GREEN, goodOverlay.tint)
        assertEquals("ACCEPT · B", goodOverlay.verdictBadgeText)

        // Good hourly pay, but only $1 a mile: YELLOW unless the driver's minimum is that low
        val farOffer = borderlineOffer.copy(payoutUsd = 10.0, miles = 10.0, estimatedMinutes = 20)
        assertEquals("C", OfferEvaluator.evaluate(farOffer)!!.gradeLetter)
        assertEquals("B", OfferEvaluator.evaluate(farOffer, minDollarsPerMile = 1.0)!!.gradeLetter)

        // 3. RED (Decline / Weak): $3.25 for 8.5 mi, 25 min (sub-IRS)
        val weakOffer = OfferSnapshot(
            platform = GigPlatform.GRUBHUB,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = 3_000L,
            payoutUsd = 3.25,
            miles = 8.5,
            estimatedMinutes = 25,
            merchantName = "Taco Bell",
        )
        val weakEval = OfferEvaluator.evaluate(
            offer = weakOffer,
            vehiclePreset = SimpleVehiclePreset.GAS_CAR,
            wearRatePerMileUsd = 0.10,
        )
        assertNotNull(weakEval)
        assertEquals(OfferVerdict.DECLINE_WEAK, weakEval!!.verdict)
        assertEquals(TierColorKey.RED, weakEval.tierColorKey)
        assertEquals("F", weakEval.gradeLetter)

        val weakOverlay = OfferOverlayMapper.toOverlayState(weakOffer, weakEval)
        assertEquals(OverlayTint.RED, weakOverlay.tint)
        assertTrue(weakOverlay.verdictBadgeText.startsWith("DECLINE · "))
    }

    @Test
    fun exhaustiveVerdictAndTierColorMappingsStayInLockstep() {
        assertEquals(OverlayTint.RAINBOW, OfferOverlayMapper.mapVerdictToTint(OfferVerdict.ACCEPT_STRONG))
        assertEquals(OverlayTint.GREEN, OfferOverlayMapper.mapVerdictToTint(OfferVerdict.ACCEPT_GOOD))
        assertEquals(OverlayTint.YELLOW, OfferOverlayMapper.mapVerdictToTint(OfferVerdict.BORDERLINE_CAUTION))
        assertEquals(OverlayTint.RED, OfferOverlayMapper.mapVerdictToTint(OfferVerdict.DECLINE_WEAK))

        assertEquals(OverlayTint.GREEN, OfferOverlayMapper.mapTierColorToTint(TierColorKey.GREEN))
        assertEquals(OverlayTint.YELLOW, OfferOverlayMapper.mapTierColorToTint(TierColorKey.YELLOW))
        assertEquals(OverlayTint.RED, OfferOverlayMapper.mapTierColorToTint(TierColorKey.RED))

        // Every tint resolves to a distinct visual palette
        val styles = OverlayTint.entries.map { FloatingOfferOverlayManager.resolveTintStyle(it) }
        assertEquals(4, styles.map { it.borderColorArgb }.toSet().size)
        assertEquals(4, styles.map { it.fillColorArgb }.toSet().size)
    }

    @Test
    fun handlesMissingTimeMissingMilesAndWearRateAdjustmentsSafely() {
        // Missing estimatedMinutes -> uses distance-based fallback time
        val noTimeOffer = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.NOTIFICATION,
            capturedAtMs = 4_000L,
            payoutUsd = 14.00,
            miles = 3.5,
            estimatedMinutes = null,
        )
        val lowWearEval = OfferEvaluator.evaluate(noTimeOffer, SimpleVehiclePreset.GAS_CAR, wearRatePerMileUsd = 0.0)
        val highWearEval = OfferEvaluator.evaluate(noTimeOffer, SimpleVehiclePreset.GAS_CAR, wearRatePerMileUsd = 0.25)
        assertNotNull(lowWearEval)
        assertNotNull(highWearEval)
        assertFalse(lowWearEval!!.estimatedMinutesProvided)
        assertTrue(lowWearEval.effectiveMinutes >= 8.0)
        assertTrue(highWearEval!!.netPayUsd < lowWearEval.netPayUsd)
        assertTrue(highWearEval.netPerMileUsd!! < lowWearEval.netPerMileUsd!!)
        assertEquals(OfferOverlayMapper.mapVerdictToTint(highWearEval.verdict), OfferOverlayMapper.mapTierColorToTint(highWearEval.tierColorKey))

        // Missing miles -> grossPerMile/netPerMile null, overlay renders em-dash cleanly
        val noMilesOffer = OfferSnapshot(
            platform = GigPlatform.INSTACART,
            captureSource = CaptureSource.NOTIFICATION,
            capturedAtMs = 5_000L,
            payoutUsd = 16.00,
            miles = null,
            estimatedMinutes = 30,
        )
        val noMilesEval = OfferEvaluator.evaluate(noMilesOffer, SimpleVehiclePreset.HYBRID, wearRatePerMileUsd = 0.10)
        assertNotNull(noMilesEval)
        assertNull(noMilesEval!!.grossPerMileUsd)
        assertNull(noMilesEval.netPerMileUsd)
        val noMilesOverlay = OfferOverlayMapper.toOverlayState(noMilesOffer, noMilesEval)
        assertEquals("— mi", noMilesOverlay.milesText)
        assertEquals("—/mi", noMilesOverlay.grossPerMileText)
        assertEquals("—/mi", noMilesOverlay.netPerMileText)
        assertEquals(OfferOverlayMapper.mapVerdictToTint(noMilesEval.verdict), noMilesOverlay.tint)

        // Missing BOTH miles and time -> safe default fallback minutes (18.0)
        val payoutOnlyOffer = OfferSnapshot(
            platform = GigPlatform.WALMART_SPARK,
            captureSource = CaptureSource.NOTIFICATION,
            capturedAtMs = 6_000L,
            payoutUsd = 12.00,
            miles = null,
            estimatedMinutes = null,
        )
        val payoutOnlyEval = OfferEvaluator.evaluate(payoutOnlyOffer)
        assertNotNull(payoutOnlyEval)
        assertEquals(OfferEvaluator.DEFAULT_FALLBACK_MINUTES, payoutOnlyEval!!.effectiveMinutes, 0.001)
        assertTrue(payoutOnlyEval.netPerHourUsd.isFinite())

        // Missing payout -> returns null
        val noPayoutOffer = payoutOnlyOffer.copy(payoutUsd = null)
        assertNull(OfferEvaluator.evaluate(noPayoutOffer))
    }

    @Test
    fun surfacesMatchedDoorstepPinAndGateCodeNoteInOverlay() {
        val offer = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = 7_000L,
            payoutUsd = 15.00,
            miles = 3.0,
            estimatedMinutes = 18,
            merchantName = "Chipotle",
            dropoffHint = "Oak Creek Apartments Bldg B",
            gateCode = "#4821",
        )
        val savedPins = listOf(
            DoorstepPinRecord(
                id = "pin_1",
                addressKey = "oak creek apartments bldg b",
                label = "Oak Creek Apts",
                notes = "Rear stairs left of leasing office",
                lat = 31.3112,
                lng = -92.4451,
                platform = "DoorDash",
                updatedAt = "2026-12-22T00:00:00Z",
            ),
        )
        val eval = OfferEvaluator.evaluate(offer)!!
        val state = OfferOverlayMapper.toOverlayState(offer, eval, savedPins)
        assertNotNull(state.doorstepNoteText)
        assertTrue(state.doorstepNoteText!!.contains("#4821"))
        assertTrue(state.doorstepNoteText!!.contains("Rear stairs"))
    }

    @Test
    fun playPolicyManifestAndAccessibilityConfigVerifyReadOnlyServices() {
        val projectRoot = resolveAppModuleDir()
        val manifestText = File(projectRoot, "src/main/AndroidManifest.xml").readText()
        val a11yConfigText = File(projectRoot, "src/main/res/xml/accessibility_service_config.xml").readText()
        val stringsText = File(projectRoot, "src/main/res/values/strings.xml").readText()

        // Both services registered in AndroidManifest.xml
        assertTrue(manifestText.contains("app.thegigcompanion.capture.GigScreenReaderService"))
        assertTrue(manifestText.contains("android.permission.BIND_ACCESSIBILITY_SERVICE"))
        assertTrue(manifestText.contains("app.thegigcompanion.capture.GigNotificationListenerService"))
        assertTrue(manifestText.contains("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"))

        // Accessibility config: read-only, zero gestures, isAccessibilityTool unset (false), 5 allowlisted packages
        assertTrue(a11yConfigText.contains("""android:canPerformGestures="false""""))
        assertFalse(a11yConfigText.contains("""isAccessibilityTool="true""""))
        listOf(
            "com.dd.driver",
            "com.ubercab.driver",
            "com.instacart.client.shopper",
            "com.grubhub.driver",
            "com.walmart.sparkdriver",
        ).forEach { pkg ->
            assertTrue("Missing package $pkg in accessibility_service_config.xml", a11yConfigText.contains(pkg))
        }

        // All 5 app names named in accessibility_service_description
        listOf("DoorDash", "Uber Eats", "Instacart", "Grubhub", "Walmart Spark").forEach { appName ->
            assertTrue("Missing $appName in strings.xml accessibility description", stringsText.contains(appName))
        }
    }

    private fun resolveAppModuleDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "src/main/AndroidManifest.xml").exists()) {
            cwd
        } else {
            File(cwd, "app")
        }
    }
}
