package app.thegigcompanion.capture

import app.thegigcompanion.android.location.GeoMath

/**
 * Anonymized commercial pin categories (B2B-safe, zero PII).
 */
enum class PinType(val wireKey: String) {
    ENTRANCE("entrance"),
    LOADING_DOCK("loading_dock"),
    PARKING("parking"),
    LOCKER("locker"),
}

/**
 * Origin of a commercial pin coordinate.
 */
enum class PinSource(val wireKey: String) {
    DEVICE_GPS("device_gps"),
    MANUAL_DRAG("manual_drag"),
}

/**
 * Hard separation of driver photo storage buckets.
 * Neither bucket is ever included in commercial/B2B pin exports.
 */
enum class PhotoStorageBucket {
    /** Driver Protector / Dispute Shield: local encrypted or private device storage only. */
    PRIVATE_DISPUTE_VAULT,

    /** Optional entrance/dock photo: separate R2 `pin_photos` bucket (EXIF stripped, face/plate blur, takedown). */
    R2_ENTRANCE_PIN_PHOTOS,
}

/**
 * Fresh device GPS reading captured at shutter time or delivery completion.
 */
data class DeviceGpsFix(
    val lat: Double,
    val lng: Double,
    val accuracyMeters: Double,
    val speedMph: Double = 0.0,
    val capturedAtMs: Long,
)

/**
 * Pure anonymized commercial pin candidate — contains ZERO customer names,
 * ZERO photo bytes, ZERO gate codes, and ZERO raw screen text.
 */
data class AnonymizedPinCandidate(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double,
    val pinType: PinType,
    val source: PinSource,
    val capturedAtMs: Long,
)

/**
 * Result of a driver-initiated in-app shutter capture (Pin-on-Shutter).
 */
data class ShutterCaptureResult(
    val pinCandidate: AnonymizedPinCandidate?,
    val pinAccepted: Boolean,
    val rejectionReason: String?,
    val photoBucket: PhotoStorageBucket,
    val photoExcludedFromCommercialExport: Boolean = true,
    val requiresExifStripAndPiiBlur: Boolean,
)

/**
 * Coordinates clean, zero-scraping Pin-on-Shutter and spatial dedupe checks.
 *
 * Policy:
 * - Never intercepts or scrapes camera frames or drop-off photos from gig apps
 *   (DoorDash, Uber Eats, Instacart, Grubhub, Walmart Spark).
 * - Only accepts fresh `device_gps` fixes when `accuracyMeters <= 25.0` and `speedMph < 15.0`.
 * - Merges/verifies existing pins within 10–15m of the same [PinType] instead of duplicating.
 */
object PinCaptureCoordinator {
    const val MAX_ACCURACY_METERS = 25.0
    const val MAX_SHUTTER_SPEED_MPH = 15.0
    const val CLUSTER_RADIUS_METERS = 15.0
    private const val METERS_PER_MILE = 1609.344

    fun isValidCoordinate(lat: Double, lng: Double): Boolean =
        lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0

    fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        return GeoMath.haversineMiles(lat1, lng1, lat2, lng2) * METERS_PER_MILE
    }

    /**
     * Evaluates a driver-initiated in-app photo shutter event (Driver Protector or Entrance Photo).
     * Separates the photo storage boundary from the anonymized GPS coordinate candidate.
     */
    fun evaluateShutterCapture(
        fix: DeviceGpsFix?,
        pinType: PinType = PinType.ENTRANCE,
        photoBucket: PhotoStorageBucket = PhotoStorageBucket.PRIVATE_DISPUTE_VAULT,
    ): ShutterCaptureResult {
        val requiresBlurAndStrip = photoBucket == PhotoStorageBucket.R2_ENTRANCE_PIN_PHOTOS

        if (fix == null || !isValidCoordinate(fix.lat, fix.lng)) {
            return ShutterCaptureResult(
                pinCandidate = null,
                pinAccepted = false,
                rejectionReason = "invalid_coordinates",
                photoBucket = photoBucket,
                photoExcludedFromCommercialExport = true,
                requiresExifStripAndPiiBlur = requiresBlurAndStrip,
            )
        }
        if (!fix.accuracyMeters.isFinite() || fix.accuracyMeters < 0.0 || fix.accuracyMeters > MAX_ACCURACY_METERS) {
            return ShutterCaptureResult(
                pinCandidate = null,
                pinAccepted = false,
                rejectionReason = "accuracy_exceeds_25m",
                photoBucket = photoBucket,
                photoExcludedFromCommercialExport = true,
                requiresExifStripAndPiiBlur = requiresBlurAndStrip,
            )
        }
        if (!fix.speedMph.isFinite() || fix.speedMph >= MAX_SHUTTER_SPEED_MPH) {
            return ShutterCaptureResult(
                pinCandidate = null,
                pinAccepted = false,
                rejectionReason = "speed_exceeds_15mph",
                photoBucket = photoBucket,
                photoExcludedFromCommercialExport = true,
                requiresExifStripAndPiiBlur = requiresBlurAndStrip,
            )
        }

        val candidate = AnonymizedPinCandidate(
            latitude = fix.lat,
            longitude = fix.lng,
            accuracyMeters = fix.accuracyMeters,
            pinType = pinType,
            source = PinSource.DEVICE_GPS,
            capturedAtMs = fix.capturedAtMs,
        )

        return ShutterCaptureResult(
            pinCandidate = candidate,
            pinAccepted = true,
            rejectionReason = null,
            photoBucket = photoBucket,
            photoExcludedFromCommercialExport = true,
            requiresExifStripAndPiiBlur = requiresBlurAndStrip,
        )
    }

    /**
     * Returns true when [candidate] lands within 15m of an existing pin with the same [PinType],
     * indicating a confidence verification/centroid merge rather than a duplicate pin insert.
     */
    fun shouldMergeIntoExistingPin(
        existingLat: Double,
        existingLng: Double,
        existingPinType: PinType,
        candidate: AnonymizedPinCandidate,
    ): Boolean {
        if (existingPinType != candidate.pinType) return false
        if (!isValidCoordinate(existingLat, existingLng)) return false
        return distanceMeters(existingLat, existingLng, candidate.latitude, candidate.longitude) <=
            CLUSTER_RADIUS_METERS
    }
}
