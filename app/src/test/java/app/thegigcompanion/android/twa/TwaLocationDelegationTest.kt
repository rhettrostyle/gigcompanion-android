package app.thegigcompanion.android.twa

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TwaLocationDelegationTest {

    @Test
    fun shouldFastPathPermissionCheck_returnsTrueOnlyWhenPermissionAlreadyGranted() {
        assertTrue(
            GigCompanionLocationCommandHandler.shouldFastPathPermissionCheck(
                commandName = GigCompanionLocationCommandHandler.CHECK_LOCATION_PERMISSION_COMMAND,
                hasCallback = true,
                permissionGranted = true,
            ),
        )
        assertFalse(
            GigCompanionLocationCommandHandler.shouldFastPathPermissionCheck(
                commandName = GigCompanionLocationCommandHandler.CHECK_LOCATION_PERMISSION_COMMAND,
                hasCallback = true,
                permissionGranted = false,
            ),
        )
        assertFalse(
            GigCompanionLocationCommandHandler.shouldFastPathPermissionCheck(
                commandName = GigCompanionLocationCommandHandler.CHECK_LOCATION_PERMISSION_COMMAND,
                hasCallback = false,
                permissionGranted = true,
            ),
        )
        assertFalse(
            GigCompanionLocationCommandHandler.shouldFastPathPermissionCheck(
                commandName = GigCompanionLocationCommandHandler.START_LOCATION_COMMAND,
                hasCallback = true,
                permissionGranted = true,
            ),
        )
        assertFalse(
            GigCompanionLocationCommandHandler.shouldFastPathPermissionCheck(
                commandName = GigCompanionLocationCommandHandler.STOP_LOCATION_COMMAND,
                hasCallback = true,
                permissionGranted = true,
            ),
        )
    }

    @Test
    fun delegationServiceClass_extendsAndroidBrowserHelperDelegationService() {
        val superName = GigCompanionDelegationService::class.java.superclass?.name
        assertTrue(
            "Expected DelegationService superclass, got $superName",
            superName == "com.google.androidbrowserhelper.trusted.DelegationService",
        )
    }

    @Test
    fun androidManifest_declaresLocationPermissionsAndTwaDelegationServiceWithoutAccessibilityRegistration() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.exists() }
        assertTrue("AndroidManifest.xml not found", manifestFile != null)
        val xml = manifestFile!!.readText()

        assertTrue(xml.contains("android.permission.ACCESS_FINE_LOCATION"))
        assertTrue(xml.contains("android.permission.ACCESS_COARSE_LOCATION"))
        assertTrue(xml.contains("android:name=\".twa.GigCompanionDelegationService\""))
        assertTrue(xml.contains("android.support.customtabs.trusted.TRUSTED_WEB_ACTIVITY_SERVICE"))
        assertTrue(xml.contains("com.google.androidbrowserhelper.locationdelegation.PermissionRequestActivity"))
        assertTrue(xml.contains("android.support.customtabs.trusted.ADDITIONAL_TRUSTED_ORIGINS"))
        assertTrue(xml.contains("android:scheme=\"gigcompanion\""))
        assertTrue(xml.contains("android:host=\"gc-request-gps\""))
        // Keep v1.3 accessibility service unregistered in manifest on this branch
        assertFalse(xml.contains("GigScreenReaderService"))
    }

    @Test
    fun bridgeNativeGpsFragment_formatsCoordinatesAndAccuracyCleanly() {
        val fragment = GigCompanionBridge.buildNativeGpsFragmentString(
            lat = 31.311294,
            lng = -92.445137,
            accuracyMeters = 12.4f,
            timestampMs = 1766000000000L,
        )
        assertTrue(fragment.contains("gc_lat=31.311294"))
        assertTrue(fragment.contains("gc_lng=-92.445137"))
        assertTrue(fragment.contains("gc_acc=12"))
        assertTrue(fragment.contains("gc_ts=1766000000000"))
        assertTrue(fragment.contains("gc_src=native_twa"))
    }

    @Test
    fun bridgeGpsRequestUri_andSafeReturnUrl_enforceTrustedOriginsOnly() {
        assertTrue(GigCompanionBridge.isGpsRequestUri("gigcompanion", "gc-request-gps"))
        assertFalse(GigCompanionBridge.isGpsRequestUri("https", "thegigcompanion.app"))

        assertTrue(
            GigCompanionBridge.resolveSafeReturnUrl("https://thegigcompanion.app/app?tab=shift")
                .startsWith("https://thegigcompanion.app/app"),
        )
        assertTrue(
            GigCompanionBridge.resolveSafeReturnUrl("https://evil.example.com/phish") ==
                GigCompanionBridge.PWA_APP_URL,
        )
        assertTrue(
            GigCompanionBridge.resolveSafeReturnUrl(null) == GigCompanionBridge.PWA_APP_URL,
        )
    }

    @Test
    fun mainActivityLayout_definesRootContentContainerForStatusBarInsets() {
        val layoutFile = listOf(
            File("src/main/res/layout/activity_main.xml"),
            File("app/src/main/res/layout/activity_main.xml"),
        ).firstOrNull { it.exists() }
        assertTrue("activity_main.xml not found", layoutFile != null)
        val xml = layoutFile!!.readText()
        assertTrue(xml.contains("android:id=\"@+id/rootContentContainer\""))
        assertTrue(xml.contains("android:clipToPadding=\"false\""))
    }

    @Test
    fun accessibilityConfig_keepsCanPerformGesturesFalseWhenPresent() {
        val configFile = listOf(
            File("src/main/res/xml/accessibility_service_config.xml"),
            File("app/src/main/res/xml/accessibility_service_config.xml"),
        ).firstOrNull { it.exists() }
        // Accessibility scaffolding stays staged on feat/v1.3-auto-capture; verify guard if present.
        if (configFile != null) {
            val xml = configFile.readText()
            assertTrue(xml.contains("android:canPerformGestures=\"false\""))
            assertFalse(xml.contains("isAccessibilityTool"))
        }
    }
}
