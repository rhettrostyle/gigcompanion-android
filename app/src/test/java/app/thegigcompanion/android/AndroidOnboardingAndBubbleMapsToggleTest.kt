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
                AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF,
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
                AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF,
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
        assertEquals(3, steps.size)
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
        assertEquals(4, session.totalSteps)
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

        repeat(4) { session = session.advance() }
        assertTrue(session.isComplete)
    }

    @Test
    fun inAppSettingsHandoffUsesSingleTaskNavigationWithoutRawBrowserUrl() {
        assertEquals(
            DashboardHandoffAction.FINISH_TO_EXISTING_TASK,
            AndroidOnboardingFlow.resolveDashboardHandoffAction(launchedFromExistingTwa = true),
        )
        assertEquals(
            DashboardHandoffAction.LAUNCH_MAIN_ACTIVITY_CLEAR_TOP,
            AndroidOnboardingFlow.resolveDashboardHandoffAction(launchedFromExistingTwa = false),
        )
        assertEquals(
            android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or
                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP,
            AndroidOnboardingFlow.DASHBOARD_HANDOFF_INTENT_FLAGS,
        )

        val copy = AndroidOnboardingFlow.copyFor(AndroidOnboardingStep.IN_APP_SETTINGS_HANDOFF)
        assertEquals("Done — Go to Dashboard", copy.primaryCta)
        assertEquals("Review Native Settings", copy.secondaryCta)
    }

    @Test
    fun navigationModeWireParsingRemainsIntactForSettingsAndBridge() {
        assertEquals(NavigationMode.PHONE_ONLY, NavigationMode.fromWireValue(null))
        assertEquals(NavigationMode.PHONE_ONLY, NavigationMode.fromWireValue("phone_only"))
        assertEquals(NavigationMode.ANDROID_AUTO_EXTERNAL_MAPS, NavigationMode.fromWireValue("android_auto"))
    }

    @Test
    fun doubleTapToggleReturnsToGoogleMapsWhenEnabledAndComingFromMaps() {
        var now = 10_000L
        val controller = DoubleTapAppToggleController(clockMs = { now })

        // Driver starts in DoorDash, then switches to Google Maps for navigation
        controller.onForegroundPackageChanged("com.doordash.driverapp", true, now)
        now += 2_000L
        controller.onForegroundPackageChanged(FloatingBubblePositionPolicy.GOOGLE_MAPS_PACKAGE, true, now)
        assertTrue(controller.lastExternalWasGoogleMaps)

        // Double-tap from Google Maps opens GigCompanion
        now += 2_000L
        val openAction = controller.onDoubleTap(
            currentForegroundPackage = FloatingBubblePositionPolicy.GOOGLE_MAPS_PACKAGE,
            preferredPlatformName = "DoorDash",
            nowMs = now,
            googleMapsToggleEnabled = true,
        )
        assertEquals(DoubleTapToggleAction.OpenGigCompanion, openAction)

        // Visual state inside GigCompanion shows Google Maps return badge
        val visual = controller.resolveVisualState(
            currentForegroundPackage = DoubleTapAppToggleController.GIGCOMPANION_PACKAGE,
            preferredPlatformName = "DoorDash",
            nowMs = now + 500L,
            googleMapsToggleEnabled = true,
        )
        assertEquals(FloatingButtonVisualMode.RETURN_TO_GOOGLE_MAPS, visual.mode)
        assertEquals(listOf(FloatingBubblePositionPolicy.GOOGLE_MAPS_PACKAGE), visual.targetGigAppCandidates)

        // Double-tap inside GigCompanion returns straight to Google Maps
        val returnAction = controller.onDoubleTap(
            currentForegroundPackage = DoubleTapAppToggleController.GIGCOMPANION_PACKAGE,
            preferredPlatformName = "DoorDash",
            nowMs = now + 2_000L,
            googleMapsToggleEnabled = true,
        )
        assertTrue(returnAction is DoubleTapToggleAction.OpenGoogleMaps)
    }

    @Test
    fun doubleTapToggleStaysOnGigAppWhenGoogleMapsToggleDisabled() {
        var now = 20_000L
        val controller = DoubleTapAppToggleController(clockMs = { now })

        controller.onForegroundPackageChanged("com.doordash.driverapp", true, now)
        now += 2_000L
        controller.onForegroundPackageChanged(FloatingBubblePositionPolicy.GOOGLE_MAPS_PACKAGE, true, now)
        now += 2_000L
        controller.onDoubleTap(
            currentForegroundPackage = FloatingBubblePositionPolicy.GOOGLE_MAPS_PACKAGE,
            preferredPlatformName = "DoorDash",
            nowMs = now,
            googleMapsToggleEnabled = false,
        )

        val returnAction = controller.onDoubleTap(
            currentForegroundPackage = DoubleTapAppToggleController.GIGCOMPANION_PACKAGE,
            preferredPlatformName = "DoorDash",
            nowMs = now + 2_000L,
            googleMapsToggleEnabled = false,
        )
        assertTrue(returnAction is DoubleTapToggleAction.ReturnToGigApp)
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
