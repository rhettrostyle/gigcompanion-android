package app.thegigcompanion.android.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoMathTest {
    @Test
    fun haversineZeroDistance() {
        val dist = GeoMath.haversineMiles(31.3113, -92.4451, 31.3113, -92.4451)
        assertEquals(0.0, dist, 1e-6)
    }

    @Test
    fun haversineOneDegreeLatApprox69Miles() {
        val dist = GeoMath.haversineMiles(31.0, -92.4, 32.0, -92.4)
        assertTrue("Expected ~69.09 mi, got $dist", dist in 68.5..69.5)
    }

    @Test
    fun geohashPrecisionLength() {
        val hash = GeoMath.encodeGeohash(31.3113, -92.4451, precision = 7)
        assertEquals(7, hash.length)
    }
}
