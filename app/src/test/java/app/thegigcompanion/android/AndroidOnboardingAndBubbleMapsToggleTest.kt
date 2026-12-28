package app.thegigcompanion.android

import app.thegigcompanion.android.location.ShiftSnapshot
import app.thegigcompanion.android.location.SimpleVehiclePreset
import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.capture.overlay.DoubleTapAppToggleController
import app.thegigcompanion.capture.overlay.DoubleTapToggleAction
import app.thegigcompanion.capture.overlay.FloatingBubblePositionPolicy
import app.thegigcompanion.capture.overlay.FloatingButtonVisualMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AndroidOnboardingAndBubbleMapsToggleTest {

    @Test
    fun sideloadedAndroid13PlusIncludesAllFourOsStepsStartingWithRestrictedSettings() {
        val steps = AndroidOnboardingFlow.resolveSteps(
            sdkInt = 33,
            isSideloadedBuild = true,
        )
        assertEquals(
            listOf(
                AndroidOnboardingStep.RESTRICTED_SETTINGS,
                AndroidOnboardingStep.OVERLAY_AND_ACCESSIBILITY,
                AndroidOnboardingStep.LOCATION_AND_BATTERY,
            ),
            steps,
        )
    }

    @Test
    fun playStoreBuildOnAndroid13PlusSkipsRestrictedSettings() {
        val steps = AndroidOnboardingFlow.resolveSteps(
            sdkInt = 35,
            isSideloadedBuild = false,
        )
        assertEquals(
            listOf(
                AndroidOnboardingStep.OVERLAY_AND_ACCESSIBILITY,
                AndroidOnboardingStep.LOCATION_AND_BATTERY,
            ),
            steps,
        )
        assertFalse(AndroidOnboardingStep.RESTRICTED_SETTINGS in steps)
    }

    @Test
    fun sideloadedAndroid12SkipsRestrictedSettings() {
        val steps = AndroidOnboardingFlow.resolveSteps(
            sdkInt = 32,
            isSideloadedBuild = true,
        )
        assertEquals(2, steps.size)
        assertEquals(AndroidOnboardingStep.OVERLAY_AND_ACCESSIBILITY, steps.first())
    }

    @Test
    fun sideloadedDistributionDetectsPlayStoreVsBetaSideload() {
        assertTrue(
            AndroidOnboardingFlow.isSideloadedDistribution(
                enableBetaUpdater = true,
                installerPackageName = "com.android.vending",
            ),
        )
        assertFalse(
            AndroidOnboardingFlow.isSideloadedDistribution(
                enableBetaUpdater = false,
                installerPackageName = "com.android.vending",
            ),
        )
        assertTrue(
            AndroidOnboardingFlow.isSideloadedDistribution(
                enableBetaUpdater = false,
                installerPackageName = "com.google.android.packageinstaller",
            ),
        )
    }

    @Test
    fun restrictedSettingsButtonOneStateTransitionAndResumeAutoAdvanceWork() {
        var session = AndroidOnboardingFlow.createSession(
            sdkInt = 34,
            isSideloadedBuild = true,
        )
        assertEquals(3, session.totalSteps)
        assertEquals(AndroidOnboardingStep.RESTRICTED_SETTINGS, session.currentStep)
        assertFalse(session.hasVisitedAccessibilityForUnlock)

        // Initial state before tapping Button 1
        assertEquals(
            RestrictedSettingsResumeAction.SHOW_INITIAL_STATE,
            AndroidOnboardingFlow.resolveRestrictedSettingsResumeAction(
                isAccessibilityEnabled = false,
                hasVisitedAccessibilityForUnlock = session.hasVisitedAccessibilityForUnlock,
            ),
        )

        // After tapping Button 1 ("Open Accessibility (to unlock)") and returning without enabling
        session = session.markVisitedAccessibilityForUnlock()
        assertTrue(session.hasVisitedAccessibilityForUnlock)
        assertEquals(
            RestrictedSettingsResumeAction.HIGHLIGHT_APP_INFO_BUTTON,
            AndroidOnboardingFlow.resolveRestrictedSettingsResumeAction(
                isAccessibilityEnabled = false,
                hasVisitedAccessibilityForUnlock = session.hasVisitedAccessibilityForUnlock,
            ),
        )

        // When Accessibility is enabled on onResume(), auto-advance past RESTRICTED_SETTINGS
        assertEquals(
            RestrictedSettingsResumeAction.AUTO_ADVANCE,
            AndroidOnboardingFlow.resolveRestrictedSettingsResumeAction(
                isAccessibilityEnabled = true,
                hasVisitedAccessibilityForUnlock = session.hasVisitedAccessibilityForUnlock,
            ),
        )
        assertEquals(
            RestrictedSettingsResumeAction.AUTO_ADVANCE,
            AndroidOnboardingFlow.resolveRestrictedSettingsResumeAction(
                isAccessibilityEnabled = true,
                hasVisitedAccessibilityForUnlock = false,
            ),
        )

        val guidance = AndroidOnboardingFlow.restrictedSettingsGuidance
        assertEquals("Open Accessibility (to unlock)", guidance.button1Label)
        assertEquals("Open App Info → Allow restricted settings", guidance.button2Label)
        assertEquals("Skip / I don't see the 3 dots", guidance.skipLinkLabel)

        repeat(3) { session = session.advance() }
        assertTrue(session.isComplete)
    }

    @Test
    fun finishingOnboardingUsesSingleTaskNavigationWithoutRawBrowserUrl() {
        assertEquals(
            DashboardHandoffAction.FINISH_TO_EXISTING_TASK,
            AndroidOnboardingFlow.resolveDashboardHandoffAction(launchedFromWelcome = false, hasReturnUrl = true),
        )
        assertEquals(
            DashboardHandoffAction.LAUNCH_MAIN_ACTIVITY_CLEAR_TOP,
            AndroidOnboardingFlow.resolveDashboardHandoffAction(launchedFromWelcome = true, hasReturnUrl = false),
        )
        assertEquals(
            DashboardHandoffAction.LAUNCH_MAIN_ACTIVITY_CLEAR_TOP,
            AndroidOnboardingFlow.resolveDashboardHandoffAction(launchedFromWelcome = true, hasReturnUrl = true),
        )
        assertEquals(
            DashboardHandoffAction.STAY_IN_SETTINGS,
            AndroidOnboardingFlow.resolveDashboardHandoffAction(launchedFromWelcome = false, hasReturnUrl = false),
        )
        assertEquals(
            android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP,
            AndroidOnboardingFlow.DASHBOARD_HANDOFF_INTENT_FLAGS,
        )
    }

    @Test
    fun navigationModeWireParsingRemainsIntactForSettingsAndBridge() {
        assertEquals(NavigationMode.PHONE_ONLY, NavigationMode.fromWireValue(null))
        assertEquals(NavigationMode.PHONE_ONLY, NavigationMode.fromWireValue("phone_only"))
        assertEquals(NavigationMode.ANDROID_AUTO_EXTERNAL_MAPS, NavigationMode.fromWireValue("android_auto"))
    }

    private val gig = "com.doordash.driverapp"
    private val maps = FloatingBubblePositionPolicy.GOOGLE_MAPS_PACKAGE
    private val companion = DoubleTapAppToggleController.GIGCOMPANION_PACKAGE

    /** Checks that the icon shows the same app the double-tap then opens. */
    private fun tapAndCheckIcon(
        controller: DoubleTapAppToggleController,
        live: String?,
        mapsOn: Boolean,
        nowMs: Long,
    ): FloatingButtonVisualMode {
        val icon = controller.resolveVisualState(live, "DoorDash", nowMs, mapsOn)
        val opened = when (val action = controller.onDoubleTap(live, "DoorDash", nowMs, mapsOn)) {
            is DoubleTapToggleAction.OpenGigCompanion -> FloatingButtonVisualMode.GIGCOMPANION_DEFAULT
            is DoubleTapToggleAction.OpenGoogleMaps -> {
                controller.onGoogleMapsLaunched(nowMs)
                FloatingButtonVisualMode.OPEN_GOOGLE_MAPS
            }
            is DoubleTapToggleAction.ReturnToGigApp -> {
                assertEquals(gig, action.targetPackages.first())
                controller.onGigAppLaunched(action.targetPackages.first(), nowMs)
                FloatingButtonVisualMode.RETURN_TO_GIG_APP
            }
        }
        assertEquals("icon must match the app that opens", opened, icon.mode)
        return opened
    }

    @Test
    fun doubleTapCyclesGigAppMapsAndGigCompanionWithMatchingIcon() {
        // live == null covers drivers without the Screen Reader
        for (packages in listOf(listOf(gig, maps, companion), listOf(gig, maps, "com.android.chrome"), listOf(null, null, null))) {
            var now = 10_000L
            val controller = DoubleTapAppToggleController(clockMs = { now })
            controller.onForegroundPackageChanged(gig, true, now)
            repeat(2) {
                now += 5_000L
                assertEquals(FloatingButtonVisualMode.OPEN_GOOGLE_MAPS, tapAndCheckIcon(controller, packages[0], true, now))
                now += 5_000L
                assertEquals(FloatingButtonVisualMode.GIGCOMPANION_DEFAULT, tapAndCheckIcon(controller, packages[1], true, now))
                now += 5_000L
                assertEquals(FloatingButtonVisualMode.RETURN_TO_GIG_APP, tapAndCheckIcon(controller, packages[2], true, now))
            }
        }
    }

    @Test
    fun doubleTapSkipsMapsWhenSwitchedOff() {
        var now = 20_000L
        val controller = DoubleTapAppToggleController(clockMs = { now })
        controller.onForegroundPackageChanged(gig, true, now)
        now += 5_000L
        assertEquals(FloatingButtonVisualMode.GIGCOMPANION_DEFAULT, tapAndCheckIcon(controller, gig, false, now))
        now += 5_000L
        assertEquals(FloatingButtonVisualMode.RETURN_TO_GIG_APP, tapAndCheckIcon(controller, companion, false, now))
        // Opened by hand, Maps still leads to GigCompanion
        now += 5_000L
        assertEquals(FloatingButtonVisualMode.GIGCOMPANION_DEFAULT, tapAndCheckIcon(controller, maps, false, now))
    }

    @Test
    fun iconFollowsAppsOpenedByHand() {
        var now = 30_000L
        val controller = DoubleTapAppToggleController(clockMs = { now })
        val expected = listOf(
            gig to FloatingButtonVisualMode.OPEN_GOOGLE_MAPS,
            maps to FloatingButtonVisualMode.GIGCOMPANION_DEFAULT,
            companion to FloatingButtonVisualMode.RETURN_TO_GIG_APP,
            maps to FloatingButtonVisualMode.GIGCOMPANION_DEFAULT,
            gig to FloatingButtonVisualMode.OPEN_GOOGLE_MAPS,
        )
        for ((pkg, mode) in expected) {
            now += 5_000L
            controller.onForegroundPackageChanged(pkg, true, now)
            assertEquals(pkg, mode, controller.resolveVisualState(pkg, null, now, true).mode)
        }
    }

    @Test
    fun iconIsRightWhileAndroidStillReportsThePreviousApp() {
        var now = 40_000L
        val controller = DoubleTapAppToggleController(clockMs = { now })
        controller.onForegroundPackageChanged(gig, true, now)
        now += 5_000L
        assertEquals(FloatingButtonVisualMode.OPEN_GOOGLE_MAPS, tapAndCheckIcon(controller, gig, true, now))
        // Maps is opening: the gig app is still reported and sends a last content change
        now += 200L
        assertTrue(controller.isSwitchSettling(now))
        controller.onForegroundPackageChanged(gig, false, now)
        assertEquals(FloatingButtonVisualMode.GIGCOMPANION_DEFAULT, tapAndCheckIcon(controller, gig, true, now))
        now += 5_000L
        assertFalse(controller.isSwitchSettling(now))
    }

    @Test
    fun floatingButtonWatchesTheOpenAppWhileShowing() {
        val path = "src/main/java/app/thegigcompanion/capture/overlay/FloatingQuickMenuManager.kt"
        val source = listOf(File(path), File("app", path)).first { it.exists() }.readText()
        assertTrue(source.contains("mainHandler.postDelayed(foregroundWatchRunnable"))
        assertTrue(source.contains("mainHandler.removeCallbacks(foregroundWatchRunnable)"))
    }

    @Test
    fun bridgeEncodesNavigationModeAndBubbleMapsToggleInFragment() {
        assertTrue(GigCompanionBridge.isNavSettingsUri("gigcompanion", "gc-nav-settings"))
        assertFalse(GigCompanionBridge.isNavSettingsUri("https", "gc-nav-settings"))

        val snapshot = ShiftSnapshot(
            isActive = true,
            shiftId = "shift_nav_1",
            platform = "DoorDash",
            startedAtMs = 1_700_000_000_000L,
            totalMiles = 4.2,
            earningsUsd = 28.5,
            netPerHourUsd = 24.0,
            acceptedOrders = 2,
            lastLat = null,
            lastLng = null,
            lastGeohash = null,
            lastFixAtMs = 0L,
            fixCount = 0,
            ttsEnabled = true,
            advancedDebugMode = false,
            vehiclePreset = SimpleVehiclePreset.GAS_CAR,
            activeOffer = null,
        )

        val fragment = GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = snapshot,
            backgroundGpsRunning = true,
            syncedAtMs = 1_700_000_050_000L,
            navigationMode = NavigationMode.ANDROID_AUTO_EXTERNAL_MAPS,
            bubbleMapsToggleEnabled = true,
        )
        assertTrue(fragment.contains("gc_nav_mode=android_auto"))
        assertTrue(fragment.contains("gc_bubble_maps_toggle=1"))
    }
}
