package app.thegigcompanion.capture

import app.thegigcompanion.android.auto.AutoCompanionHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinCaptureAndCompletionTest {

    @Test
    fun pinOnShutterAcceptsHighAccuracyLowSpeedAndWardsOffPhotosFromCommercialExport() {
        val goodFix = DeviceGpsFix(
            lat = 31.311294,
            lng = -92.445137,
            accuracyMeters = 12.0,
            speedMph = 2.5,
            capturedAtMs = 10_000L,
        )

        val disputeResult = PinCaptureCoordinator.evaluateShutterCapture(
            fix = goodFix,
            pinType = PinType.ENTRANCE,
            photoBucket = PhotoStorageBucket.PRIVATE_DISPUTE_VAULT,
        )
        assertTrue(disputeResult.pinAccepted)
        assertNotNull(disputeResult.pinCandidate)
        assertEquals(PinSource.DEVICE_GPS, disputeResult.pinCandidate!!.source)
        assertEquals(PinType.ENTRANCE, disputeResult.pinCandidate!!.pinType)
        assertTrue(disputeResult.photoExcludedFromCommercialExport)
        assertFalse(disputeResult.requiresExifStripAndPiiBlur)

        val r2Result = PinCaptureCoordinator.evaluateShutterCapture(
            fix = goodFix,
            pinType = PinType.LOADING_DOCK,
            photoBucket = PhotoStorageBucket.R2_ENTRANCE_PIN_PHOTOS,
        )
        assertTrue(r2Result.pinAccepted)
        assertEquals(PinType.LOADING_DOCK, r2Result.pinCandidate!!.pinType)
        assertTrue(r2Result.photoExcludedFromCommercialExport)
        assertTrue(r2Result.requiresExifStripAndPiiBlur)
    }

    @Test
    fun pinOnShutterRejectsLowAccuracyOrMovingFixes() {
        val lowAccFix = DeviceGpsFix(
            lat = 31.311294,
            lng = -92.445137,
            accuracyMeters = 32.0,
            speedMph = 1.0,
            capturedAtMs = 10_000L,
        )
        val lowAccRes = PinCaptureCoordinator.evaluateShutterCapture(lowAccFix)
        assertFalse(lowAccRes.pinAccepted)
        assertNull(lowAccRes.pinCandidate)
        assertEquals("accuracy_exceeds_25m", lowAccRes.rejectionReason)

        val fastFix = DeviceGpsFix(
            lat = 31.311294,
            lng = -92.445137,
            accuracyMeters = 8.0,
            speedMph = 22.0,
            capturedAtMs = 10_000L,
        )
        val fastRes = PinCaptureCoordinator.evaluateShutterCapture(fastFix)
        assertFalse(fastRes.pinAccepted)
        assertNull(fastRes.pinCandidate)
        assertEquals("speed_exceeds_15mph", fastRes.rejectionReason)
    }

    @Test
    fun spatialClusterCheckMergesWithin15mSameTypeOnly() {
        val candidate = AnonymizedPinCandidate(
            latitude = 31.311350,
            longitude = -92.445137,
            accuracyMeters = 10.0,
            pinType = PinType.ENTRANCE,
            source = PinSource.DEVICE_GPS,
            capturedAtMs = 1_000L,
        )
        // ~6.2m north of 31.311294 -> merges for same PinType
        assertTrue(
            PinCaptureCoordinator.shouldMergeIntoExistingPin(
                existingLat = 31.311294,
                existingLng = -92.445137,
                existingPinType = PinType.ENTRANCE,
                candidate = candidate,
            ),
        )
        // Different PinType -> does not merge
        assertFalse(
            PinCaptureCoordinator.shouldMergeIntoExistingPin(
                existingLat = 31.311294,
                existingLng = -92.445137,
                existingPinType = PinType.PARKING,
                candidate = candidate,
            ),
        )
        // ~111m north -> outside 15m cluster radius
        assertFalse(
            PinCaptureCoordinator.shouldMergeIntoExistingPin(
                existingLat = 31.312350,
                existingLng = -92.445137,
                existingPinType = PinType.ENTRANCE,
                candidate = candidate,
            ),
        )
    }

    @Test
    fun silentCompletionTriggerRequiresActiveShiftAndDetectsCueOrActiveToIdleTransition() {
        val trigger = CompletionGpsTrigger(cooldownMs = 30_000L)

        val photoStepCtx = ScreenReadContext(
            packageName = "com.dd.driver",
            capturedAtMs = 10_000L,
            visibleTexts = listOf("Complete Delivery Steps", "Take a photo"),
        )
        // Off-shift: strictly blocked
        assertNull(trigger.shouldRequestCompletionGps(photoStepCtx, isShiftActive = false))

        // On-shift: fires once, then cooldown suppresses duplicate frames
        assertEquals(
            GigPlatform.DOORDASH,
            trigger.shouldRequestCompletionGps(photoStepCtx, isShiftActive = true),
        )
        assertNull(
            trigger.shouldRequestCompletionGps(
                photoStepCtx.copy(capturedAtMs = 15_000L),
                isShiftActive = true,
            ),
        )

        // Active -> Idle transition on Spark triggers completion GPS after cooldown
        val sparkActive = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 50_000L,
            visibleTexts = listOf("Start Trip", "Walmart #539"),
        )
        assertNull(trigger.shouldRequestCompletionGps(sparkActive, isShiftActive = true))
        val sparkIdle = ScreenReadContext(
            packageName = "com.walmart.sparkdriver",
            capturedAtMs = 60_000L,
            visibleTexts = listOf("Spark Now", "Searching for offers"),
        )
        assertEquals(
            GigPlatform.WALMART_SPARK,
            trigger.shouldRequestCompletionGps(sparkIdle, isShiftActive = true),
        )

        // Completion candidate enforces <= 25m accuracy
        assertNotNull(
            trigger.buildCompletionPinCandidate(
                DeviceGpsFix(31.311294, -92.445137, accuracyMeters = 18.0, capturedAtMs = 60_500L),
            ),
        )
        assertNull(
            trigger.buildCompletionPinCandidate(
                DeviceGpsFix(31.311294, -92.445137, accuracyMeters = 30.0, capturedAtMs = 60_500L),
            ),
        )
    }

    @Test
    fun googleMapsFallbackGeoUriMatchesRequiredFormat() {
        assertEquals(
            "geo:31.311294,-92.445137?q=31.311294,-92.445137",
            AutoCompanionHelper.buildGeoFallbackUriString(31.311294, -92.445137),
        )
    }
}
