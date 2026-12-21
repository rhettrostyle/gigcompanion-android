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
        // Keep v1.3 accessibility service unregistered in manifest on this branch
        assertFalse(xml.contains("GigScreenReaderService"))
    }

    @Test
    fun accessibilityConfig_keepsCanPerformGesturesFalse() {
        val configFile = listOf(
            File("src/main/res/xml/accessibility_service_config.xml"),
            File("app/src/main/res/xml/accessibility_service_config.xml"),
        ).firstOrNull { it.exists() }
        assertTrue("accessibility_service_config.xml not found", configFile != null)
        val xml = configFile!!.readText()

        assertTrue(xml.contains("android:canPerformGestures=\"false\""))
        assertFalse(xml.contains("isAccessibilityTool"))
    }
}
