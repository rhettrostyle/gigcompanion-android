package app.thegigcompanion.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AutoCaptureDisclosureAndPermissionsTest {

    @Test
    fun tappingNotNowDoesNotRecordConsentAndLeavesManualFlowsEnabled() {
        val result = AutoCaptureConsentManager.onDisclosureDeclined()
        assertFalse(result.consentRecorded)
        assertFalse(result.shouldOpenSettings)
        assertNull(result.settingsAction)
        assertTrue(result.manualFlowsRemainEnabled)
    }

    @Test
    fun acceptingDisclosureEnablesExactSettingsIntentPathForEachPermission() {
        val a11y = AutoCaptureConsentManager.onDisclosureAccepted(AutoCapturePermissionType.ACCESSIBILITY)
        assertTrue(a11y.consentRecorded)
        assertTrue(a11y.shouldOpenSettings)
        assertEquals(AutoCaptureConsentManager.ACTION_ACCESSIBILITY_SETTINGS, a11y.settingsAction)
        assertTrue(a11y.manualFlowsRemainEnabled)

        val notif = AutoCaptureConsentManager.onDisclosureAccepted(AutoCapturePermissionType.NOTIFICATION_LISTENER)
        assertTrue(notif.consentRecorded)
        assertTrue(notif.shouldOpenSettings)
        assertEquals(AutoCaptureConsentManager.ACTION_NOTIFICATION_LISTENER_SETTINGS, notif.settingsAction)

        val overlay = AutoCaptureConsentManager.onDisclosureAccepted(AutoCapturePermissionType.OVERLAY_FALLBACK)
        assertTrue(overlay.consentRecorded)
        assertTrue(overlay.shouldOpenSettings)
        assertEquals(AutoCaptureConsentManager.ACTION_MANAGE_OVERLAY_PERMISSION, overlay.settingsAction)
    }

    @Test
    fun offToggleRequiresProminentDisclosureFirstAndOnToggleOpensSettingsDirectly() {
        assertEquals(
            PermissionTapAction.SHOW_PROMINENT_DISCLOSURE,
            AutoCaptureConsentManager.resolveToggleTapAction(isCurrentlyEnabled = false),
        )
        assertEquals(
            PermissionTapAction.OPEN_SETTINGS_DIRECTLY,
            AutoCaptureConsentManager.resolveToggleTapAction(isCurrentlyEnabled = true),
        )
    }

    @Test
    fun parsesColonSeparatedEnabledServiceSettingsAccurately() {
        val pkg = "app.thegigcompanion.android"
        val a11yClass = GigScreenReaderService::class.java.name
        val notifClass = GigNotificationListenerService::class.java.name

        assertFalse(AutoCaptureConsentManager.isComponentEnabledInColonSeparatedList(null, pkg, a11yClass))
        assertFalse(AutoCaptureConsentManager.isComponentEnabledInColonSeparatedList("", pkg, a11yClass))
        assertFalse(
            AutoCaptureConsentManager.isComponentEnabledInColonSeparatedList(
                "com.other.app/com.other.Service",
                pkg,
                a11yClass,
            ),
        )

        assertTrue(
            AutoCaptureConsentManager.isComponentEnabledInColonSeparatedList(
                "com.other.app/.OtherService:$pkg/$a11yClass",
                pkg,
                a11yClass,
            ),
        )
        assertTrue(
            AutoCaptureConsentManager.isComponentEnabledInColonSeparatedList(
                "$pkg/$notifClass",
                pkg,
                notifClass,
            ),
        )
        assertTrue(
            AutoCaptureConsentManager.isComponentEnabledInColonSeparatedList(
                "$pkg/.GigScreenReaderService",
                pkg,
                a11yClass,
            ),
        )
    }

    @Test
    fun disclosureStringsLayoutAndAccessibilityConfigSatisfyPlayPolicy() {
        val moduleDir = resolveAppModuleDir()
        val stringsXml = File(moduleDir, "src/main/res/values/strings.xml").readText()
        val disclosureLayoutXml = File(moduleDir, "src/main/res/layout/dialog_prominent_disclosure.xml").readText()
        val settingsLayoutXml = File(moduleDir, "src/main/res/layout/activity_companion_settings.xml").readText()
        val a11yConfigXml = File(moduleDir, "src/main/res/xml/accessibility_service_config.xml").readText()

        // Prominent Disclosure names all 5 apps explicitly
        val supportedApps = listOf("DoorDash", "Uber Eats", "Instacart", "Grubhub", "Walmart Spark")
        val disclosureSupportedLine = stringsXml.lines()
            .firstOrNull { it.contains("name=\"disclosure_supported_apps\"") }
            .orEmpty()
        val disclosureWhatReadLine = stringsXml.lines()
            .firstOrNull { it.contains("name=\"disclosure_what_is_read_body\"") }
            .orEmpty()
        val a11yDescLine = stringsXml.lines()
            .firstOrNull { it.contains("name=\"accessibility_service_description\"") }
            .orEmpty()

        for (appName in supportedApps) {
            assertTrue("Missing $appName in disclosure_supported_apps", disclosureSupportedLine.contains(appName))
            assertTrue("Missing $appName in disclosure_what_is_read_body", disclosureWhatReadLine.contains(appName))
            assertTrue("Missing $appName in accessibility_service_description", a11yDescLine.contains(appName))
        }

        // Plain-language Play Policy guarantees
        assertTrue(stringsXml.contains("Zero automated taps, swipes, or gestures"))
        assertTrue(stringsXml.contains("Zero off-duty screen reading"))
        assertTrue(stringsXml.contains("SMS, OTP codes, banking"))
        // Both the setup disclosure and the one-time notice say what leaves the phone, that it may be licensed, and how to stop it
        for (name in listOf("disclosure_data_handling_body", "drop_off_spots_notice_body")) {
            val text = stringsXml.lines().firstOrNull { it.contains("name=\"$name\"") }.orEmpty()
            listOf("exact spot", "to our servers", "one-way code of the address", "may license the spots", "are never sent", "ettings").forEach {
                assertTrue("$name must say: $it", text.contains(it))
            }
        }
        assertTrue(stringsXml.contains(">Not Now<"))
        assertTrue(stringsXml.contains(">I Agree &amp; Open Settings<"))

        // Dialog buttons & CompanionSettingsActivity permission rows exist
        assertTrue(disclosureLayoutXml.contains("btnDisclosureAgree"))
        assertTrue(disclosureLayoutXml.contains("btnDisclosureNotNow"))
        assertTrue(settingsLayoutXml.contains("rowPermAccessibility"))
        assertTrue(settingsLayoutXml.contains("rowPermNotificationListener"))
        assertTrue(settingsLayoutXml.contains("rowPermOverlayFallback"))

        // Accessibility XML remains strictly read-only
        assertTrue(a11yConfigXml.contains("""android:canPerformGestures="false""""))
        assertFalse(a11yConfigXml.contains("isAccessibilityTool"))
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
