package app.thegigcompanion.android.location

import app.thegigcompanion.android.twa.GigCompanionBridge
import app.thegigcompanion.capture.GigPlatform
import app.thegigcompanion.capture.overlay.MultiAppLauncher
import app.thegigcompanion.capture.overlay.QuickActionMenuModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ShiftSyncRemindersAndMenuTest {

    private fun sampleSnapshot(
        isActive: Boolean = true,
        shiftId: String? = "shift_native_abc123",
        startedAtMs: Long = 1_766_000_000_000L,
        totalMiles: Double = 14.25,
        earningsUsd: Double = 52.00,
        netPerHourUsd: Double = 26.0,
        acceptedOrders: Int = 3,
    ): ShiftSnapshot = ShiftSnapshot(
        isActive = isActive,
        shiftId = shiftId,
        platform = "DoorDash",
        startedAtMs = startedAtMs,
        totalMiles = totalMiles,
        earningsUsd = earningsUsd,
        netPerHourUsd = netPerHourUsd,
        acceptedOrders = acceptedOrders,
        lastLat = 31.3112,
        lastLng = -92.4451,
        lastGeohash = "9vqu123",
        lastFixAtMs = startedAtMs + 60_000L,
        fixCount = 12,
        ttsEnabled = true,
        advancedDebugMode = false,
        vehiclePreset = SimpleVehiclePreset.GAS_CAR,
        activeOffer = null,
    )

    @Test
    fun bridgeNativeShiftFragment_serializesAuthoritativeStateAndPendingActions() {
        val snap = sampleSnapshot()
        val fragment = GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = snap,
            backgroundGpsRunning = true,
            syncedAtMs = 1_766_003_600_000L,
            quickAction = "snap_receipt",
            pendingCashTips = listOf(
                PendingCashTipAction("cash_1", snap.shiftId, 5.0, "DoorDash", 1_766_003_500_000L),
            ),
            pendingQuickNotes = listOf(
                PendingQuickNoteAction("note_1", snap.shiftId, "Gate #4821", "Oak Creek", "DoorDash", 31.3112, -92.4451, 1_766_003_550_000L),
            ),
        )

        assertTrue(fragment.contains("gc_shift_active=1"))
        assertTrue(fragment.contains("gc_shift_id=shift_native_abc123"))
        assertTrue(fragment.contains("gc_shift_start=1766000000000"))
        assertTrue(fragment.contains("gc_bg_gps=1"))
        assertTrue(fragment.contains("gc_shift_miles=14.25"))
        assertTrue(fragment.contains("gc_quick_action=snap_receipt"))
        assertTrue(fragment.contains("gc_pending_tips="))
        assertTrue(fragment.contains("gc_pending_notes="))
        assertTrue(fragment.contains("gc_src=native_twa"))

        val jsCall = GigCompanionBridge.buildShiftStateSyncJsCall(snap, backgroundGpsRunning = true)
        assertTrue(jsCall.contains("window.gigCompanionBridge?.syncNativeShiftState("))
        assertTrue(jsCall.contains("\"isShiftActive\":true"))
        assertTrue(jsCall.contains("\"activeShiftId\":\"shift_native_abc123\""))
        assertTrue(jsCall.contains("\"backgroundGpsRunning\":true"))
    }

    @Test
    fun bridgeNativeShiftFragment_clearsBackgroundGpsWhenOffDuty() {
        val snap = sampleSnapshot(isActive = false)
        val fragment = GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = snap,
            backgroundGpsRunning = true,
            syncedAtMs = 1_766_003_600_000L,
        )
        assertTrue(fragment.contains("gc_shift_active=0"))
        assertTrue(fragment.contains("gc_bg_gps=0"))
    }

    @Test
    fun reminderEvaluator_firesIdleReminderWhenStationary50MinWithZeroOffers() {
        val startMs = 1_766_000_000_000L
        val nowMs = startMs + 50L * 60_000L

        val decision = ShiftReminderEvaluator.evaluate(
            ShiftReminderInput(
                isActive = true,
                startedAtMs = startMs,
                nowMs = nowMs,
                offersLoggedCount = 0,
                idleAnchorLat = 31.3112,
                idleAnchorLng = -92.4451,
                idleAnchorAtMs = startMs,
                lastLat = 31.3113, // ~0.007 mi (< 0.1 mi)
                lastLng = -92.4451,
                idleReminderSent = false,
                checkin8hSent = false,
                checkin12hSent = false,
            ),
        )

        assertEquals(ShiftReminderKind.IDLE_STATIONARY, decision.kind)
        assertNotNull(decision.message)
        assertTrue(decision.message!!.contains("Still dashing?"))
        assertTrue(decision.message!!.contains("50m"))
        assertTrue(decision.message!!.contains("tap to end"))
        assertFalse(decision.shouldPromptTrim)
    }

    @Test
    fun reminderEvaluator_suppressesIdleWhenMovedOverPointOneMileOrOfferLogged() {
        val startMs = 1_766_000_000_000L
        val nowMs = startMs + 55L * 60_000L

        // Moved ~0.35 mi (>= 0.1 mi)
        val movedDecision = ShiftReminderEvaluator.evaluate(
            ShiftReminderInput(
                isActive = true,
                startedAtMs = startMs,
                nowMs = nowMs,
                offersLoggedCount = 0,
                idleAnchorLat = 31.3112,
                idleAnchorLng = -92.4451,
                idleAnchorAtMs = startMs,
                lastLat = 31.3162,
                lastLng = -92.4451,
                idleReminderSent = false,
                checkin8hSent = false,
                checkin12hSent = false,
            ),
        )
        assertNull(movedDecision.kind)

        // Stationary but 1 offer already logged
        val offerLoggedDecision = ShiftReminderEvaluator.evaluate(
            ShiftReminderInput(
                isActive = true,
                startedAtMs = startMs,
                nowMs = nowMs,
                offersLoggedCount = 1,
                idleAnchorLat = 31.3112,
                idleAnchorLng = -92.4451,
                idleAnchorAtMs = startMs,
                lastLat = 31.3112,
                lastLng = -92.4451,
                idleReminderSent = false,
                checkin8hSent = false,
                checkin12hSent = false,
            ),
        )
        assertNull(offerLoggedDecision.kind)
    }

    @Test
    fun reminderEvaluator_fires8hAnd12hDurationCheckIns() {
        val startMs = 1_766_000_000_000L

        val at8h = ShiftReminderEvaluator.evaluate(
            ShiftReminderInput(
                isActive = true,
                startedAtMs = startMs,
                nowMs = startMs + 8L * 3_600_000L + 5L * 60_000L,
                offersLoggedCount = 12,
                idleAnchorLat = 31.3112,
                idleAnchorLng = -92.4451,
                idleAnchorAtMs = startMs + 7L * 3_600_000L,
                lastLat = 31.3500,
                lastLng = -92.4500,
                idleReminderSent = false,
                checkin8hSent = false,
                checkin12hSent = false,
            ),
        )
        assertEquals(ShiftReminderKind.DURATION_8H, at8h.kind)
        assertFalse(at8h.shouldPromptTrim)
        assertTrue(at8h.message!!.contains("8h 5m"))

        val at12h = ShiftReminderEvaluator.evaluate(
            ShiftReminderInput(
                isActive = true,
                startedAtMs = startMs,
                nowMs = startMs + 12L * 3_600_000L + 15L * 60_000L,
                offersLoggedCount = 12,
                idleAnchorLat = 31.3112,
                idleAnchorLng = -92.4451,
                idleAnchorAtMs = startMs + 11L * 3_600_000L,
                lastLat = 31.3500,
                lastLng = -92.4500,
                idleReminderSent = true,
                checkin8hSent = true,
                checkin12hSent = false,
            ),
        )
        assertEquals(ShiftReminderKind.DURATION_12H, at12h.kind)
        assertTrue(at12h.shouldPromptTrim)
        assertTrue(at12h.message!!.contains("12h 15m"))
        assertTrue(at12h.message!!.contains("trim end time"))
    }

    @Test
    fun quickActionMenuModelAndMultiAppLauncher_formatStatusAndResolveAllFiveApps() {
        val startMs = 1_766_000_000_000L
        val snap = sampleSnapshot(startedAtMs = startMs, totalMiles = 22.4, earningsUsd = 78.0, netPerHourUsd = 26.0)
        val pill = QuickActionMenuModel.buildStatusPill(snap, nowMs = startMs + (3 * 3600 + 5 * 60 + 9) * 1000L)
        assertEquals("03:05:09", pill.timerText)
        assertEquals("$26/hr", pill.hourlyText)
        assertEquals("22.4 mi", pill.milesText)
        assertFalse(pill.isOver12Hours)

        val over12Pill = QuickActionMenuModel.buildStatusPill(snap, nowMs = startMs + 13L * 3_600_000L)
        assertTrue(over12Pill.isOver12Hours)

        assertEquals(5, MultiAppLauncher.DEFAULT_OPTIONS.size)
        assertEquals(
            "com.doordash.driverapp",
            MultiAppLauncher.resolveInstalledPackage(
                GigPlatform.DOORDASH,
                setOf("com.doordash.driverapp", "com.dd.driver"),
            ),
        )
        assertEquals(
            "com.dd.driver",
            MultiAppLauncher.resolveInstalledPackage(GigPlatform.DOORDASH, setOf("com.dd.driver")),
        )
        assertEquals(
            "com.walmart.sparkdriver",
            MultiAppLauncher.resolveInstalledPackage(
                GigPlatform.WALMART_SPARK,
                setOf("com.walmart.sparkdriver"),
            ),
        )
        assertEquals(
            "com.instacart.shopper",
            MultiAppLauncher.resolveInstalledPackage(
                GigPlatform.INSTACART,
                setOf("com.instacart.shopper"),
            ),
        )
        assertNull(MultiAppLauncher.resolveInstalledPackage(GigPlatform.GRUBHUB, emptySet()))
    }

    @Test
    fun manifestQueriesAndReadOnlyPolicyRemainIntact() {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val moduleDir = if (File(cwd, "src/main/AndroidManifest.xml").exists()) cwd else File(cwd, "app")
        val manifestXml = File(moduleDir, "src/main/AndroidManifest.xml").readText()
        val a11yXml = File(moduleDir, "src/main/res/xml/accessibility_service_config.xml").readText()

        assertTrue(manifestXml.contains("<queries>"))
        assertTrue(manifestXml.contains("com.doordash.driverapp"))
        assertTrue(manifestXml.contains("com.ubercab.driver"))
        assertTrue(manifestXml.contains("com.walmart.sparkdriver"))
        assertTrue(manifestXml.contains("com.instacart.shopper"))
        assertTrue(manifestXml.contains("com.grubhub.driver"))
        assertTrue(manifestXml.contains("QuickActionDialogActivity"))
        assertTrue(a11yXml.contains("""android:canPerformGestures="false""""))
        assertFalse(a11yXml.contains("""isAccessibilityTool="true""""))
    }
}
