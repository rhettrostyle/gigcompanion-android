package app.thegigcompanion.android

import app.thegigcompanion.android.twa.GigCompanionBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NativeSetupFlowTest {

    @Test
    fun walksEveryStepInOrderAndBack() {
        var session = NativeSetupSession()
        val seen = mutableListOf(session.currentStep)
        while (!session.isLast) {
            session = session.next()
            seen.add(session.currentStep)
        }
        assertEquals(NativeSetupStep.entries.toList(), seen)
        assertEquals(session.totalSteps, session.stepNumber)
        assertEquals(session, session.next())

        while (!session.isFirst) session = session.back()
        assertEquals(NativeSetupStep.AUTO_CAPTURE, session.currentStep)
        assertEquals(session, session.back())
    }

    @Test
    fun finishReturnsToWaitingWebWalkthroughOrOpensIt() {
        assertEquals(
            NativeSetupFinishAction.RETURN_TO_WEB_WALKTHROUGH,
            NativeSetupSession(startedFromWeb = true).next().finishAction,
        )
        assertEquals(NativeSetupFinishAction.OPEN_WEB_WALKTHROUGH, NativeSetupSession().finishAction)
        assertEquals(
            GigCompanionBridge.PWA_NATIVE_SETUP_URL,
            GigCompanionBridge.resolveSafeReturnUrl(GigCompanionBridge.PWA_NATIVE_SETUP_URL),
        )
    }

    @Test
    fun rerunButtonsHaveDistinctLabels() {
        val strings = moduleFile("src/main/res/values/strings.xml").readText()
        assertTrue(strings.contains(""">Rerun phone setup<"""))
        assertTrue(strings.contains(""">Rerun native setup<"""))
    }

    @Test
    fun androidAutoStepWarnsBetaInstallsWithoutSendingThemToUnknownSources() {
        assertTrue(NativeSetupStep.MAPS_AND_AUTO in NativeSetupStep.entries)
        val strings = moduleFile("src/main/res/values/strings.xml").readText()
        assertTrue(strings.contains("native_setup_maps_beta"))
        // Google: the "Unknown sources" option does not apply to Car App Library apps
        assertFalse(strings.contains("Unknown sources", ignoreCase = true))
    }

    @Test
    fun startingNativeSetupNeverClearsSavedState() {
        val activity = moduleFile(
            "src/main/java/app/thegigcompanion/android/CompanionSettingsActivity.kt",
        ).readText()
        val start = activity.substringAfter("private fun startNativeSetup(")
            .substringBefore("private fun showNativeSetupStep(")
        assertTrue(start.contains("showNativeSetupStep("))
        assertFalse(start.contains("ShiftStateStore."))
    }

    private fun moduleFile(path: String): File =
        listOf(File(path), File("app", path)).first { it.exists() }
}
