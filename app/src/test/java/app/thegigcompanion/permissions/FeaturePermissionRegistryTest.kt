package app.thegigcompanion.permissions

import app.thegigcompanion.android.twa.GigCompanionBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FeaturePermissionRegistryTest {

    @Test
    fun allDefaultRegisteredPermissionsAppearInBothSettingsAndRerunInitialSetup() {
        val settingsItems = FeaturePermissionRegistry.getSettingsItems()
        val rerunSequence = FeaturePermissionRegistry.buildOnboardingSequence(
            specs = FeaturePermissionRegistry.DEFAULT_SPECS,
            dismissedIds = emptySet(),
            grantedIds = emptySet(),
            isRerun = true,
        )

        val expectedIds = listOf(
            FeaturePermissionRegistry.ID_LOCATION,
            FeaturePermissionRegistry.ID_ACCESSIBILITY,
            FeaturePermissionRegistry.ID_NOTIFICATION_LISTENER,
            FeaturePermissionRegistry.ID_OVERLAY_FALLBACK,
        )

        assertEquals(expectedIds, settingsItems.map { it.id })
        assertEquals(expectedIds, rerunSequence.map { it.id })
    }

    @Test
    fun rerunInitialSetupIgnoresPriorDismissedFlagsAndRePromptsEveryPermission() {
        val allDismissed = FeaturePermissionRegistry.DEFAULT_SPECS.map { it.id }.toSet()

        // Normal (non-rerun) flow respects dismissed flags so drivers are never nagged
        val normalSequence = FeaturePermissionRegistry.buildOnboardingSequence(
            specs = FeaturePermissionRegistry.DEFAULT_SPECS,
            dismissedIds = allDismissed,
            grantedIds = emptySet(),
            isRerun = false,
        )
        assertTrue("Normal flow should skip previously dismissed permissions", normalSequence.isEmpty())

        // Rerun Initial Setup resets dismissed flags and walks through every registered permission
        val (clearedDismissed, session) = FeaturePermissionRegistry.startRerunSetupSessionPure(
            specs = FeaturePermissionRegistry.DEFAULT_SPECS,
            priorDismissedIds = allDismissed,
        )
        assertTrue("Rerun Initial Setup must clear prior dismissed flags", clearedDismissed.isEmpty())
        assertEquals(FeaturePermissionRegistry.DEFAULT_SPECS.size, session.totalSteps)
        assertEquals(
            FeaturePermissionRegistry.DEFAULT_SPECS.map { it.id },
            session.steps.map { it.id },
        )
        assertTrue(session.isRerun)
        assertFalse(session.isComplete)
    }

    @Test
    fun addingMockFuturePermissionSpecAutomaticallyIncludesItInSettingsAndRerunSetup() {
        val mockFutureSpec = FeaturePermissionSpec(
            id = "mock_bluetooth_obd",
            title = "Bluetooth OBD Mileage",
            subtitle = "Optional vehicle odometer dongle reader",
            introHeading = "Auto-read odometer from OBD-II",
            introBody = "Optional helper that reads odometer miles directly from a Bluetooth OBD-II adapter.",
            kind = PermissionKind.RUNTIME,
            requiresProminentDisclosure = false,
            runtimePermissions = listOf("android.permission.BLUETOOTH_CONNECT"),
            isRequiredForCore = false,
            isGranted = { false },
        )
        val extendedRegistry = FeaturePermissionRegistry.DEFAULT_SPECS + mockFutureSpec

        val settingsIds = FeaturePermissionRegistry.getSettingsItems(extendedRegistry).map { it.id }
        val (_, rerunSession) = FeaturePermissionRegistry.startRerunSetupSessionPure(
            specs = extendedRegistry,
            priorDismissedIds = setOf("mock_bluetooth_obd", FeaturePermissionRegistry.ID_ACCESSIBILITY),
        )
        val rerunIds = rerunSession.steps.map { it.id }

        assertTrue("Future spec must appear in Settings", settingsIds.contains("mock_bluetooth_obd"))
        assertTrue("Future spec must appear in Rerun Initial Setup", rerunIds.contains("mock_bluetooth_obd"))
        assertEquals(extendedRegistry.size, settingsIds.size)
        assertEquals(extendedRegistry.size, rerunIds.size)
        assertEquals("mock_bluetooth_obd", settingsIds.last())
        assertEquals("mock_bluetooth_obd", rerunIds.last())
    }

    @Test
    fun specialAutoCapturePermissionsAlwaysRequireProminentDisclosureBeforeSettings() {
        val specialIds = listOf(
            FeaturePermissionRegistry.ID_ACCESSIBILITY,
            FeaturePermissionRegistry.ID_NOTIFICATION_LISTENER,
            FeaturePermissionRegistry.ID_OVERLAY_FALLBACK,
        )
        for (id in specialIds) {
            val spec = FeaturePermissionRegistry.findById(id)!!
            assertTrue("$id must require Prominent Disclosure", spec.requiresProminentDisclosure)
            assertEquals(
                OnboardingStepOutcome.SHOW_PROMINENT_DISCLOSURE,
                FeaturePermissionRegistry.resolveSettingsRowAction(spec, isCurrentlyGranted = false),
            )
            assertEquals(
                OnboardingStepOutcome.OPEN_SETTINGS_DIRECTLY,
                FeaturePermissionRegistry.resolveSettingsRowAction(spec, isCurrentlyGranted = true),
            )
            assertEquals(
                OnboardingStepOutcome.SHOW_PROMINENT_DISCLOSURE,
                FeaturePermissionRegistry.resolveOptInTurnOnAction(spec),
            )
        }

        val locationSpec = FeaturePermissionRegistry.findById(FeaturePermissionRegistry.ID_LOCATION)!!
        assertEquals(
            OnboardingStepOutcome.LAUNCH_RUNTIME_PROMPT,
            FeaturePermissionRegistry.resolveOptInTurnOnAction(locationSpec),
        )

        // Tapping "Not Now" marks dismissal without disabling manual Offer Check or Doorstep Pins
        val (dismissedAfter, manualFlowsEnabled) = FeaturePermissionRegistry.onStepDismissedNotNow(
            spec = FeaturePermissionRegistry.findById(FeaturePermissionRegistry.ID_ACCESSIBILITY)!!,
            currentDismissed = emptySet(),
        )
        assertTrue(dismissedAfter.contains(FeaturePermissionRegistry.ID_ACCESSIBILITY))
        assertTrue(manualFlowsEnabled)
    }

    @Test
    fun bridgeUrisAndManifestRegisterPermissionsAndRerunSetupDeepLinks() {
        assertTrue(GigCompanionBridge.isPermissionsUri("gigcompanion", "gc-permissions"))
        assertTrue(GigCompanionBridge.isRerunSetupUri("gigcompanion", "gc-rerun-setup"))
        assertFalse(GigCompanionBridge.isPermissionsUri("https", "thegigcompanion.app"))

        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.exists() }
        assertTrue("AndroidManifest.xml not found", manifestFile != null)
        val xml = manifestFile!!.readText()
        assertTrue(xml.contains("""android:host="gc-permissions""""))
        assertTrue(xml.contains("""android:host="gc-rerun-setup""""))
    }
}
