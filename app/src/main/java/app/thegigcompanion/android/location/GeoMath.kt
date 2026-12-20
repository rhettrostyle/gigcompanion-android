package app.thegigcompanion.android.location

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure geographic distance and geohash utilities used by [ShiftLocationService].
 */
object GeoMath {
    private const val EARTH_RADIUS_MILES = 3958.7613
    private const val BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz"

    /**
     * Computes great-circle distance in statute miles between two WGS84 coordinates.
     */
    fun haversineMiles(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double,
    ): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)

        val sinLat = sin(dLat / 2.0)
        val sinLon = sin(dLon / 2.0)
        val a = sinLat * sinLat + cos(rLat1) * cos(rLat2) * sinLon * sinLon
        val c = 2.0 * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
        return EARTH_RADIUS_MILES * c
    }

    /**
     * Encodes coordinates into a privacy-safe geohash (no street address or PII).
     */
    fun encodeGeohash(lat: Double, lon: Double, precision: Int = 7): String {
        var latMin = -90.0
        var latMax = 90.0
        var lonMin = -180.0
        var lonMax = 180.0
        var isEven = true
        var bit = 0
        var ch = 0
        val out = StringBuilder(precision)

        while (out.length < precision) {
            if (isEven) {
                val mid = (lonMin + lonMax) / 2.0
                if (lon >= mid) {
                    ch = ch or (1 shl (4 - bit))
                    lonMin = mid
                } else {
                    lonMax = mid
                }
            } else {
                val mid = (latMin + latMax) / 2.0
                if (lat >= mid) {
                    ch = ch or (1 shl (4 - bit))
                    latMin = mid
                } else {
                    latMax = mid
                }
            }
            isEven = !isEven
            if (bit < 4) {
                bit++
            } else {
                out.append(BASE32[ch])
                bit = 0
                ch = 0
            }
        }
        return out.toString()
    }
}
