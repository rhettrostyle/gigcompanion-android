package app.thegigcompanion.capture

import app.thegigcompanion.android.twa.GigCompanionBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class AutoCaptureDiagnosticsTest {

    @Before
    fun setUp() {
        AutoCaptureDiagnostics.resetForTest()
    }

    @Test
    fun nonAllowlistedPackagesIncrementCounterOnlyAndNeverStorePackageOrContent() {
        AutoCaptureDiagnostics.recordAllowlistedEvent(
            packageName = "com.google.android.apps.messaging",
            source = "notif",
            reason = "OTP 123456 from Bank",
            timestampMs = 1_000L,
        )
        AutoCaptureDiagnostics.recordNonAllowlistedDrop()

        val snap = AutoCaptureDiagnostics.read()
        assertEquals(2, snap.nonAllowlistedDroppedCount)
        assertNull(snap.lastAllowlistedPackage)
        assertNull(snap.lastOutcomeReason)

        val summary = AutoCaptureDiagnostics.formatSummary(snap, isShiftActive = false, nowMs = 5_000L)
        assertFalse(summary.contains("messaging"))
        assertFalse(summary.contains("123456"))
        assertFalse(summary.contains("Bank"))
        assertTrue(summary.contains("Non-allowlisted dropped: 2"))
        assertTrue(summary.contains("ShiftStateStore.isActive=false"))
    }

    @Test
    fun allowlistedEventsRecordBoundStateShiftStateAndParseReasons() {
        AutoCaptureDiagnostics.setAccessibilityBound(true)
        AutoCaptureDiagnostics.setNotificationListenerBound(true)
        AutoCaptureDiagnostics.recordAllowlistedEvent(
            packageName = "com.doordash.driverapp",
            source = "a11y",
            reason = "Ignored: off-duty",
            timestampMs = 10_000L,
        )

        val offDutySummary = AutoCaptureDiagnostics.formatSummary(
            diag = AutoCaptureDiagnostics.read(),
            isShiftActive = false,
            nowMs = 15_000L,
        )
        assertTrue(offDutySummary.contains("A11y=Bound"))
        assertTrue(offDutySummary.contains("Notif=Bound"))
        assertTrue(offDutySummary.contains("ShiftStateStore.isActive=false"))
        assertTrue(offDutySummary.contains("com.doordash.driverapp"))
        assertTrue(offDutySummary.contains("Ignored: off-duty"))

        val parsedOffer = OfferSnapshot(
            platform = GigPlatform.DOORDASH,
            captureSource = CaptureSource.ACCESSIBILITY_TREE,
            capturedAtMs = 20_000L,
            payoutUsd = 7.00,
            miles = 3.5,
        )
        assertEquals("Parsed: $7.00 (3.5 mi)", AutoCaptureDiagnostics.formatOfferParseReason(parsedOffer))

        val missingMiles = parsedOffer.copy(miles = null)
        assertEquals("Parse failed: missing miles ($7.00)", AutoCaptureDiagnostics.formatOfferParseReason(missingMiles))
    }

    @Test
    fun shiftSyncBridgeAndAccessibilityPackageConfigIncludeRealPlayStoreIds() {
        assertTrue(GigCompanionBridge.isShiftSyncUri("gigcompanion", "gc-shift-sync"))
        assertFalse(GigCompanionBridge.isShiftSyncUri("https", "thegigcompanion.app"))

        val cwd = File(System.getProperty("user.dir") ?: ".")
        val moduleDir = if (File(cwd, "src/main/AndroidManifest.xml").exists()) cwd else File(cwd, "app")
        val a11yXml = File(moduleDir, "src/main/res/xml/accessibility_service_config.xml").readText()
        val manifestXml = File(moduleDir, "src/main/AndroidManifest.xml").readText()

        assertTrue(a11yXml.contains("com.doordash.driverapp"))
        assertTrue(a11yXml.contains("com.dd.driver"))
        assertTrue(a11yXml.contains("com.instacart.shopper"))
        assertTrue(a11yXml.contains("com.instacart.client.shopper"))
        assertTrue(a11yXml.contains("com.ubercab.driver"))
        assertTrue(a11yXml.contains("com.grubhub.driver"))
        assertTrue(a11yXml.contains("com.walmart.sparkdriver"))
        assertTrue(a11yXml.contains("""android:canPerformGestures="false""""))
        assertFalse(a11yXml.contains("isAccessibilityTool"))
        assertTrue(manifestXml.contains("""android:host="gc-shift-sync""""))
    }
}
