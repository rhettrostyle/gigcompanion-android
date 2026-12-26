package app.thegigcompanion.capture

import app.thegigcompanion.android.location.ShiftStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShiftLaunchPromptEvaluatorTest {

    @Test
    fun allowlistMatching_matchesAll5GigAppsAndIgnoresNonAllowlistedPackages() {
        val allowed = listOf(
            "com.dd.driver" to "DoorDash",
            "com.doordash.driverapp" to "DoorDash",
            "com.ubercab.driver" to "Uber Eats",
            "com.walmart.sparkdriver" to "Walmart Spark",
            "com.instacart.client.shopper" to "Instacart",
            "com.instacart.shopper" to "Instacart",
            "com.grubhub.driver" to "Grubhub",
        )
        val nowMs = 1_766_000_000_000L

        for ((pkg, expectedName) in allowed) {
            val decision = ShiftLaunchPromptEvaluator.evaluate(
                ShiftLaunchPromptInput(
                    packageName = pkg,
                    isWindowStateChanged = true,
                    isShiftActive = false,
                    isOptInEnabled = true,
                    nowMs = nowMs,
                ),
            )
            assertTrue("Expected prompt for allowlisted package $pkg", decision.shouldPrompt)
            assertEquals(expectedName, decision.platform?.displayName)
            assertEquals("$expectedName opened — Start GigCompanion shift?", decision.title)
        }

        val blocked = listOf(
            "com.google.android.apps.maps",
            "com.whatsapp",
            "com.android.settings",
            "com.chase.sig.android",
            "",
            null,
        )
        for (pkg in blocked) {
            val decision = ShiftLaunchPromptEvaluator.evaluate(
                ShiftLaunchPromptInput(
                    packageName = pkg,
                    isWindowStateChanged = true,
                    isShiftActive = false,
                    isOptInEnabled = true,
                    nowMs = nowMs,
                ),
            )
            assertFalse("Non-allowlisted package $pkg must never trigger prompt", decision.shouldPrompt)
            assertNull(decision.platform)
        }
    }

    @Test
    fun gates_enforceDefaultOffOptInOffDutyAndWindowStateChangedOnly() {
        assertFalse(
            "Opt-in setting must default to OFF",
            ShiftStateStore.DEFAULT_PROMPT_SHIFT_ON_GIG_APP_OPEN,
        )

        val nowMs = 1_766_000_000_000L

        // Opt-in OFF -> never prompts
        val optInOff = ShiftLaunchPromptEvaluator.evaluate(
            ShiftLaunchPromptInput(
                packageName = "com.dd.driver",
                isWindowStateChanged = true,
                isShiftActive = false,
                isOptInEnabled = false,
                nowMs = nowMs,
            ),
        )
        assertFalse(optInOff.shouldPrompt)

        // Shift already active -> never prompts
        val alreadyActive = ShiftLaunchPromptEvaluator.evaluate(
            ShiftLaunchPromptInput(
                packageName = "com.dd.driver",
                isWindowStateChanged = true,
                isShiftActive = true,
                isOptInEnabled = true,
                nowMs = nowMs,
            ),
        )
        assertFalse(alreadyActive.shouldPrompt)

        // Content change event (not TYPE_WINDOW_STATE_CHANGED) -> never prompts
        val contentEvent = ShiftLaunchPromptEvaluator.evaluate(
            ShiftLaunchPromptInput(
                packageName = "com.dd.driver",
                isWindowStateChanged = false,
                isShiftActive = false,
                isOptInEnabled = true,
                nowMs = nowMs,
            ),
        )
        assertFalse(contentEvent.shouldPrompt)
    }

    @Test
    fun cooldown_enforcesTwoHourNotNowCooldownAndShortRepostDedupe() {
        val t0 = 1_766_000_000_000L
        val cooldownUntil = ShiftLaunchPromptEvaluator.computeNotNowCooldownUntilMs(t0)
        assertEquals(t0 + 2L * 60L * 60L * 1000L, cooldownUntil)

        // 1 second before 2-hour cooldown expires -> suppressed
        val stillCooling = ShiftLaunchPromptEvaluator.evaluate(
            ShiftLaunchPromptInput(
                packageName = "com.dd.driver",
                isWindowStateChanged = true,
                isShiftActive = false,
                isOptInEnabled = true,
                nowMs = cooldownUntil - 1_000L,
                cooldownUntilMs = cooldownUntil,
            ),
        )
        assertFalse("Prompt must be suppressed during 2-hour Not Now cooldown", stillCooling.shouldPrompt)

        // Exactly at 2-hour expiry -> allowed again
        val afterCooldown = ShiftLaunchPromptEvaluator.evaluate(
            ShiftLaunchPromptInput(
                packageName = "com.dd.driver",
                isWindowStateChanged = true,
                isShiftActive = false,
                isOptInEnabled = true,
                nowMs = cooldownUntil,
                cooldownUntilMs = cooldownUntil,
            ),
        )
        assertTrue("Prompt should resume once 2-hour cooldown expires", afterCooldown.shouldPrompt)

        // Short 60s re-post dedupe prevents rapid activity bounce spam
        val rapidBounce = ShiftLaunchPromptEvaluator.evaluate(
            ShiftLaunchPromptInput(
                packageName = "com.ubercab.driver",
                isWindowStateChanged = true,
                isShiftActive = false,
                isOptInEnabled = true,
                nowMs = t0 + 15_000L,
                lastPostedAtMs = t0,
            ),
        )
        assertFalse("Rapid activity switch within 60s should not re-post", rapidBounce.shouldPrompt)

        val afterDedupe = ShiftLaunchPromptEvaluator.evaluate(
            ShiftLaunchPromptInput(
                packageName = "com.ubercab.driver",
                isWindowStateChanged = true,
                isShiftActive = false,
                isOptInEnabled = true,
                nowMs = t0 + ShiftLaunchPromptEvaluator.POST_DEDUPE_WINDOW_MS,
                lastPostedAtMs = t0,
            ),
        )
        assertTrue(afterDedupe.shouldPrompt)
    }
}
