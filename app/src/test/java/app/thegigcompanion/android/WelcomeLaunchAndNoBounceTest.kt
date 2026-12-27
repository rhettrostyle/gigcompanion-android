package app.thegigcompanion.android

import app.thegigcompanion.android.twa.GigCompanionBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WelcomeLaunchAndNoBounceTest {

    @Test
    fun formatWelcomeGreeting_defaultsToWelcomeAndUsesOptionalLocalName() {
        assertEquals("Welcome", WelcomeLaunchRouter.formatWelcomeGreeting(null))
        assertEquals("Welcome", WelcomeLaunchRouter.formatWelcomeGreeting(""))
        assertEquals("Welcome", WelcomeLaunchRouter.formatWelcomeGreeting("   \n\t  "))
        assertEquals("Welcome, Rhett", WelcomeLaunchRouter.formatWelcomeGreeting("Rhett"))
        assertEquals("Welcome, Rhett D", WelcomeLaunchRouter.formatWelcomeGreeting("  Rhett   D \n"))
        assertNull(WelcomeLaunchRouter.sanitizeLocalDisplayName("   "))

        val longName = "A".repeat(60)
        val sanitized = WelcomeLaunchRouter.sanitizeLocalDisplayName(longName)!!
        assertEquals(WelcomeLaunchRouter.MAX_DISPLAY_NAME_LENGTH, sanitized.length)
        assertEquals("Welcome, $sanitized", WelcomeLaunchRouter.formatWelcomeGreeting(longName))
    }

    @Test
    fun shouldRouteDirectlyToTwa_alwaysShowsSimplifiedWelcomePageOnAppOpenUnlessExplicitlyRequested() {
        // Brand-new driver -> show Minimal Welcome Screen
        assertFalse(WelcomeLaunchRouter.shouldRouteDirectlyToTwa(WelcomeLaunchContext()))

        // Returning users & granted permissions -> still land on Minimal Welcome Screen on app open
        assertFalse(WelcomeLaunchRouter.shouldRouteDirectlyToTwa(WelcomeLaunchContext(welcomeCompleted = true)))
        assertFalse(WelcomeLaunchRouter.shouldRouteDirectlyToTwa(WelcomeLaunchContext(isShiftActive = true)))
        assertFalse(
            WelcomeLaunchRouter.shouldRouteDirectlyToTwa(
                WelcomeLaunchContext(autoCaptureDisclosureAccepted = true),
            ),
        )
        assertFalse(WelcomeLaunchRouter.shouldRouteDirectlyToTwa(WelcomeLaunchContext(locationGranted = true)))
        assertFalse(WelcomeLaunchRouter.shouldRouteDirectlyToTwa(WelcomeLaunchContext(accessibilityEnabled = true)))
        assertFalse(
            WelcomeLaunchRouter.shouldRouteDirectlyToTwa(
                WelcomeLaunchContext(notificationListenerEnabled = true),
            ),
        )

        // Explicit direct-to-TWA request routes directly unless forceStayOnWelcome is also set
        assertTrue(WelcomeLaunchRouter.shouldRouteDirectlyToTwa(WelcomeLaunchContext(explicitDirectToTwa = true)))
        assertFalse(
            WelcomeLaunchRouter.shouldRouteDirectlyToTwa(
                WelcomeLaunchContext(
                    explicitDirectToTwa = true,
                    forceStayOnWelcome = true,
                ),
            ),
        )
    }

    @Test
    fun minimalWelcomeLayout_containsOnlyLogoGreetingStartButtonAndSettingsGear() {
        val moduleDir = resolveAppModuleDir()
        val mainLayout = File(moduleDir, "src/main/res/layout/activity_main.xml").readText()

        // Required minimal Welcome Screen elements
        assertTrue(mainLayout.contains("android:id=\"@+id/rootContentContainer\""))
        assertTrue(mainLayout.contains("android:id=\"@+id/ivWelcomeLogo\""))
        assertTrue(mainLayout.contains("android:id=\"@+id/tvWelcomeGreeting\""))
        assertTrue(mainLayout.contains("android:id=\"@+id/tvNoGigAppLoginBadge\""))
        assertTrue(mainLayout.contains("@string/no_gig_app_login_required"))
        assertTrue(mainLayout.contains("android:id=\"@+id/btnStartDriving\""))
        assertTrue(mainLayout.contains("android:id=\"@+id/btnCompanionSettings\""))
        assertTrue(mainLayout.contains("@string/cta_start_driving"))

        // Cluttered native dashboard controls must be removed from MainActivity layout
        val forbiddenIds = listOf(
            "tvShiftStatus",
            "tvTrackedMiles",
            "btnToggleShift",
            "btnPinThisSpot",
            "btnBridgeSync",
            "btnPresetGas",
            "btnToggleTts",
            "switchPromptOnGigAppOpen",
            "rowPermAccessibility",
        )
        for (id in forbiddenIds) {
            assertFalse("activity_main.xml must not contain cluttered control '$id'", mainLayout.contains(id))
        }
    }

    @Test
    fun companionSettingsLayout_housesAllNativeOnlyControls() {
        val moduleDir = resolveAppModuleDir()
        val settingsLayout = File(moduleDir, "src/main/res/layout/activity_companion_settings.xml").readText()

        val requiredIds = listOf(
            "btnSettingsBack",
            "btnPresetGas",
            "btnPresetHybrid",
            "btnPresetEv",
            "btnPresetScooter",
            "btnToggleTts",
            "switchAdvancedDebug",
            "switchPromptOnGigAppOpen",
            "rowPermLocation",
            "rowPermAccessibility",
            "rowPermNotificationListener",
            "rowPermOverlayFallback",
            "btnRerunInitialSetup",
            "btnRerunNativeSetup",
            "etLocalDisplayName",
            "tvAndroidAutoGmapsTip",
        )
        for (id in requiredIds) {
            assertTrue("activity_companion_settings.xml missing '$id'", settingsLayout.contains(id))
        }
    }

    @Test
    fun manifestAndNotifications_neverBounceToMainActivityDuringShifts() {
        val moduleDir = resolveAppModuleDir()
        val manifest = File(moduleDir, "src/main/AndroidManifest.xml").readText()
        val carNotif = File(moduleDir, "src/main/java/app/thegigcompanion/android/auto/CarNotificationHelper.kt").readText()
        val shiftSvc = File(moduleDir, "src/main/java/app/thegigcompanion/android/location/ShiftLocationService.kt").readText()
        val gradleKts = File(moduleDir, "build.gradle.kts").readText()
        val a11yConfig = File(moduleDir, "src/main/res/xml/accessibility_service_config.xml").readText()

        // TWA Shift tab default URL is root `/`
        assertEquals("https://thegigcompanion.app/", GigCompanionBridge.PWA_APP_URL)
        assertTrue(manifest.contains("""android:value="https://thegigcompanion.app/""""))

        // Dedicated CompanionSettingsActivity & invisible BridgeDispatchActivity registered
        assertTrue(manifest.contains("""android:name=".CompanionSettingsActivity""""))
        assertTrue(manifest.contains("""android:name=".twa.BridgeDispatchActivity""""))
        assertTrue(manifest.contains("""android:theme="@style/Theme.GigCompanion.TranslucentNoDisplay""""))

        // MainActivity block must NOT claim bridge/settings hosts (only MAIN/LAUNCHER)
        val mainBlock = manifest.substringAfter("""android:name=".MainActivity"""").substringBefore("</activity>")
        assertTrue(mainBlock.contains("android.intent.action.MAIN"))
        assertFalse(mainBlock.contains("gc-permissions"))
        assertFalse(mainBlock.contains("gc-rerun-setup"))
        assertFalse(mainBlock.contains("gc-shift-sync"))
        assertFalse(mainBlock.contains("gc-request-gps"))

        // Notification taps must open TwaLauncherActivity directly, never MainActivity
        assertFalse("CarNotificationHelper must not launch MainActivity", carNotif.contains("MainActivity"))
        assertTrue(carNotif.contains("TwaLauncherActivity"))
        assertFalse("ShiftLocationService must not reference MainActivity", shiftSvc.contains("MainActivity"))

        // Version and Play-policy read-only compliance remain untouched
        val versionCodeMatch = Regex("""versionCode\s*=\s*(\d+)""").find(gradleKts)
        assertTrue(
            "Expected versionCode >= 18",
            (versionCodeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0) >= 18,
        )
        assertTrue(gradleKts.contains("""versionName = "1.3.0""""))
        assertTrue(a11yConfig.contains("""android:canPerformGestures="false""""))
        assertFalse(a11yConfig.contains("isAccessibilityTool"))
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
