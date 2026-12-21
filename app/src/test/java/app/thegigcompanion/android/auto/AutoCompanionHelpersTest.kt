package app.thegigcompanion.android.auto

import app.thegigcompanion.android.data.DoorstepPinRecord
import app.thegigcompanion.android.data.DoorstepPinStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoCompanionHelpersTest {

    @Test
    fun buildGoogleNavigationUriString_formatsExactDrivingDeepLink() {
        val uri = AutoCompanionHelper.buildGoogleNavigationUriString(31.311294, -92.445137)
        assertEquals("google.navigation:q=31.311294,-92.445137&mode=d", uri)
    }

    @Test
    fun buildGoogleNavigationUriString_returnsNullForMissingOrInvalidCoords() {
        assertNull(AutoCompanionHelper.buildGoogleNavigationUriString(null, -92.44))
        assertNull(AutoCompanionHelper.buildGoogleNavigationUriString(31.31, null))
        assertNull(AutoCompanionHelper.buildGoogleNavigationUriString(Double.NaN, -92.44))
        assertNull(AutoCompanionHelper.buildGoogleNavigationUriString(95.0, -92.44))
        assertNull(AutoCompanionHelper.buildGoogleNavigationUriString(31.31, -181.0))
    }

    @Test
    fun resolveTierColorKey_mapsGradesAndHourlyFallback() {
        assertEquals(TierColorKey.GREEN, AutoCompanionHelper.resolveTierColorKey("S", 35.0))
        assertEquals(TierColorKey.GREEN, AutoCompanionHelper.resolveTierColorKey("A", 24.0))
        assertEquals(TierColorKey.YELLOW, AutoCompanionHelper.resolveTierColorKey("B", 18.0))
        assertEquals(TierColorKey.YELLOW, AutoCompanionHelper.resolveTierColorKey("C", 16.0))
        assertEquals(TierColorKey.RED, AutoCompanionHelper.resolveTierColorKey("D", 11.0))
        assertEquals(TierColorKey.RED, AutoCompanionHelper.resolveTierColorKey("F", 6.0))
        assertEquals(TierColorKey.GREEN, AutoCompanionHelper.resolveTierColorKey(null, 28.0))
        assertEquals(TierColorKey.RED, AutoCompanionHelper.resolveTierColorKey(null, 10.0))
    }

    @Test
    fun resolvePinColorKey_highlightsGateAndAccessCautionPinsInYellow() {
        val gatePin = DoorstepPinRecord(
            id = "pin_1",
            addressKey = "1420 jackson st apt 204",
            label = "Bldg C",
            notes = "Gate #4421 · 3rd floor stairs",
            lat = 31.311,
            lng = -92.445,
            platform = "DoorDash",
            updatedAt = "",
        )
        val cleanPin = DoorstepPinRecord(
            id = "pin_2",
            addressKey = "202 main st",
            label = "Front porch",
            notes = "Easy driveway drop",
            lat = 31.312,
            lng = -92.446,
            platform = "Uber Eats",
            updatedAt = "",
        )
        assertEquals(TierColorKey.YELLOW, AutoCompanionHelper.resolvePinColorKey(gatePin))
        assertEquals(TierColorKey.GREEN, AutoCompanionHelper.resolvePinColorKey(cleanPin))
    }

    @Test
    fun sanitizeMarkerLabel_enforcesCarAppThreeCharLimit() {
        assertEquals("GO", AutoCompanionHelper.sanitizeMarkerLabel("go"))
        assertEquals("P12", AutoCompanionHelper.sanitizeMarkerLabel("p12345"))
        assertEquals("P", AutoCompanionHelper.sanitizeMarkerLabel("   "))
    }

    @Test
    fun truncateForCar_collapsesNewlinesAndCapsLength() {
        val res = AutoCompanionHelper.truncateForCar("Gate #4421\nBldg C rear entrance\tPark near stairs", 24)
        assertFalse(res.contains("\n"))
        assertTrue(res.length <= 24)
        assertTrue(res.endsWith("…"))
    }

    @Test
    fun doorstepPinStore_normalizesAddressesConsistentlyWithWorker() {
        assertEquals(
            "123 oak st apt 4b",
            DoorstepPinStore.normalizeAddressKey("123 Oak St. #4B"),
        )
        assertEquals(
            "123 oak st apt 4b",
            DoorstepPinStore.normalizeAddressKey("123 Oak St, Apt 4B"),
        )
    }

    @Test
    fun doorstepPinStore_validatesCoordinates() {
        assertTrue(DoorstepPinStore.isValidCoordinate(31.311294, -92.445137))
        assertFalse(DoorstepPinStore.isValidCoordinate(91.0, 0.0))
        assertFalse(DoorstepPinStore.isValidCoordinate(0.0, 181.0))
        assertFalse(DoorstepPinStore.isValidCoordinate(Double.POSITIVE_INFINITY, 0.0))
    }

    @Test
    fun formatCarPinTitle_replacesRawCoordinateStringsWithCleanReadableLabel() {
        val rawCoordPin = DoorstepPinRecord(
            id = "pin_raw",
            addressKey = "pinned spot 31 2968 -92 4866",
            label = null,
            notes = null,
            lat = 31.2968,
            lng = -92.4866,
            platform = "DoorDash",
            updatedAt = "",
        )
        assertTrue(AutoCompanionHelper.isRawCoordinateLabel(rawCoordPin.addressKey))
        assertEquals(
            "Doorstep Pin · 2.6 mi",
            AutoCompanionHelper.formatCarPinTitle(rawCoordPin, distMiles = 2.61),
        )
        assertEquals(
            "Doorstep Pin",
            AutoCompanionHelper.formatCarPinTitle(rawCoordPin, distMiles = null),
        )

        val rawWithNote = rawCoordPin.copy(notes = "Gate #4421 rear porch")
        assertEquals(
            "Gate #4421 rear porch",
            AutoCompanionHelper.formatCarPinTitle(rawWithNote, distMiles = 2.61),
        )

        val labeledPin = rawCoordPin.copy(label = "Bldg C Rear Gate")
        assertEquals(
            "Bldg C Rear Gate",
            AutoCompanionHelper.formatCarPinTitle(labeledPin, distMiles = 2.61),
        )

        val namedAddressPin = rawCoordPin.copy(addressKey = "1420 jackson st apt 204")
        assertFalse(AutoCompanionHelper.isRawCoordinateLabel(namedAddressPin.addressKey))
        assertEquals(
            "1420 jackson st apt 204",
            AutoCompanionHelper.formatCarPinTitle(namedAddressPin, distMiles = 1.2),
        )
    }

    @Test
    fun driverCompanionScreen_usesListTemplateWithAtMostOneCustomTitledActionInActionStrip() {
        val screenFile = listOf(
            java.io.File("src/main/java/app/thegigcompanion/android/auto/DriverCompanionScreen.kt"),
            java.io.File("app/src/main/java/app/thegigcompanion/android/auto/DriverCompanionScreen.kt"),
        ).firstOrNull { it.exists() }
        assertTrue("DriverCompanionScreen.kt not found", screenFile != null)
        val src = screenFile!!.readText()
        assertTrue(src.contains("ListTemplate.Builder()"))
        assertFalse(src.contains("PlaceListMapTemplate"))
        assertTrue(src.contains("launchCarNavigation"))

        // Extract ActionStrip block and enforce Car App Library <= 1 custom-titled action rule
        val stripStart = src.indexOf("val actionStrip = ActionStrip.Builder()")
        val stripEnd = src.indexOf("return ListTemplate.Builder()", stripStart)
        assertTrue("ActionStrip block not found", stripStart >= 0 && stripEnd > stripStart)
        val stripBlock = src.substring(stripStart, stripEnd)
        val customTitleCount = Regex("\\.setTitle\\(").findAll(stripBlock).count()
        assertTrue(
            "ListTemplate ActionStrip must have <= 1 custom-titled action, found $customTitleCount",
            customTitleCount <= 1,
        )
        assertTrue(stripBlock.contains("setTitle(\"Pins\")"))
        assertTrue(stripBlock.contains(".setIcon(refreshIcon)"))
    }
}
