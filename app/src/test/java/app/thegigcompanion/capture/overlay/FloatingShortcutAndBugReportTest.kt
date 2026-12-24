package app.thegigcompanion.capture.overlay

import app.thegigcompanion.android.feedback.FeedbackClient
import app.thegigcompanion.android.feedback.FeedbackMetadata
import app.thegigcompanion.android.feedback.FeedbackOfflineQueue
import app.thegigcompanion.android.feedback.QueuedFeedbackReport
import app.thegigcompanion.android.location.ShiftServiceStartGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FloatingShortcutAndBugReportTest {

    @Test
    fun gestureController_separatesSingleTapDoubleTapAndDragCleanly() {
        var scheduledAction: (() -> Unit)? = null
        var cancelCount = 0
        var singleTaps = 0
        var doubleTaps = 0

        val controller = FloatingButtonGestureController(
            doubleTapWindowMs = 280L,
            scheduleDelayed = { _, action -> scheduledAction = action },
            cancelScheduled = {
                if (scheduledAction != null) {
                    cancelCount++
                    scheduledAction = null
                }
            },
            onSingleTap = { singleTaps++ },
            onDoubleTap = { doubleTaps++ },
        )

        // 1. Clean single tap -> waits 280ms, then fires onSingleTap
        controller.onDown(100f, 200f)
        assertEquals(FloatingButtonGestureOutcome.NONE, controller.onMove(102f, 203f, 20f))
        assertEquals(FloatingButtonGestureOutcome.PENDING_SINGLE_TAP, controller.onUp(1_000L))
        assertTrue(controller.hasPendingSingleTap())
        assertEquals(0, singleTaps)
        scheduledAction?.invoke()
        assertEquals(1, singleTaps)
        assertEquals(0, doubleTaps)
        assertFalse(controller.hasPendingSingleTap())

        // 2. Double tap within 280ms -> cancels pending single tap and fires onDoubleTap immediately
        controller.onDown(100f, 200f)
        assertEquals(FloatingButtonGestureOutcome.PENDING_SINGLE_TAP, controller.onUp(2_000L))
        controller.onDown(101f, 201f)
        assertEquals(FloatingButtonGestureOutcome.DOUBLE_TAP, controller.onUp(2_180L))
        assertEquals(1, singleTaps)
        assertEquals(1, doubleTaps)
        assertFalse(controller.hasPendingSingleTap())
        assertTrue("Pending single-tap timer must be cancelled on double tap", cancelCount >= 1)

        // 3. Drag right after a first tap -> cancels pending tap timer and fires neither tap
        controller.onDown(100f, 200f)
        assertEquals(FloatingButtonGestureOutcome.PENDING_SINGLE_TAP, controller.onUp(3_000L))
        assertTrue(controller.hasPendingSingleTap())
        controller.onDown(100f, 200f)
        assertEquals(FloatingButtonGestureOutcome.DRAGGING, controller.onMove(160f, 280f, 20f))
        assertFalse("Drag must cancel pending tap timer immediately", controller.hasPendingSingleTap())
        assertEquals(FloatingButtonGestureOutcome.DRAG_ENDED, controller.onUp(3_120L))
        assertEquals(1, singleTaps)
        assertEquals(1, doubleTaps)
    }

    @Test
    fun overlayFocusPolicy_clearsNotFocusableForKeyboardAndRestoresOnClose() {
        val openFlags = OverlayFocusPolicy.resolveInlineModalFlags(focusable = true)
        assertTrue("Inline modal must be focusable for soft keyboard", OverlayFocusPolicy.isFocusable(openFlags))
        assertEquals(0, openFlags and OverlayFocusPolicy.FLAG_NOT_FOCUSABLE)

        val closedFlags = OverlayFocusPolicy.resolveInlineModalFlags(focusable = false)
        assertFalse("Closed overlay must restore FLAG_NOT_FOCUSABLE", OverlayFocusPolicy.isFocusable(closedFlags))
        assertTrue((closedFlags and OverlayFocusPolicy.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((closedFlags and OverlayFocusPolicy.FLAG_NOT_TOUCH_MODAL) != 0)
    }

    @Test
    fun bugReportSanitizer_stripsPiiWhilePreservingOfferParsingDetails() {
        val raw = "Customer: Jane Doe · 1420 Jackson St Apt 4B, Alexandria, LA 71301 · (318) 555-0199 · jane@example.com · $14.50 (4.2 mi) Chick-fil-A"
        val cleaned = OverlayBugReportHelper.sanitizePiiText(raw)

        assertFalse(cleaned.contains("Jane Doe"))
        assertFalse(cleaned.contains("1420 Jackson St"))
        assertFalse(cleaned.contains("555-0199"))
        assertFalse(cleaned.contains("jane@example.com"))
        assertTrue(cleaned.contains("[REDACTED_NAME]"))
        assertTrue(cleaned.contains("[REDACTED_ADDRESS]"))
        assertTrue(cleaned.contains("[REDACTED_PHONE]"))
        assertTrue(cleaned.contains("[REDACTED_EMAIL]"))
        assertTrue("Offer payout & miles must stay intact for debugging", cleaned.contains("$14.50 (4.2 mi) Chick-fil-A"))
    }

    @Test
    fun combinedBugReportDescription_includesRequiredMetadataAndFitsFeedbackLimit() {
        val nodes = (0..80).map { i ->
            CapturedNodeEntry(
                depth = i % 6,
                className = "android.widget.TextView",
                viewId = "com.dd.driver:id/offer_line_$i",
                text = if (i == 0) "$11.75 (3.4 mi) · Drop-off for John Smith at 405 Main St" else "Node row $i detail text",
                contentDescription = null,
            )
        }
        val dump = OverlayBugReportHelper.formatSanitizedNodeTree(nodes, maxChars = 900)
        assertFalse(dump.contains("John Smith"))
        assertFalse(dump.contains("405 Main St"))
        assertTrue(dump.contains("$11.75 (3.4 mi)"))

        val meta = OverlayBugReportMetadata(
            appVersion = "1.3.0",
            buildNumber = 17,
            foregroundPackage = "com.doordash.driverapp",
            foregroundPlatformName = "DoorDash",
            androidVersion = "15",
            apiLevel = 35,
            deviceModel = "Google Pixel 8",
            screenWidthPx = 1080,
            screenHeightPx = 2400,
            timestampIsoUtc = "2026-12-23T22:20:00Z",
            lastParserState = "DoorDash:OFFER_CARD · Parsed: $11.75 (3.4 mi)",
            screenshotCaptured = true,
        )
        val combined = OverlayBugReportHelper.buildCombinedDescription(
            userNote = "Missed stacked 2nd stop miles on DoorDash",
            metadata = meta,
            sanitizedNodeDump = dump,
        )

        assertTrue(combined.length <= FeedbackClient.MAX_DESCRIPTION_CHARS)
        assertTrue(combined.contains("Missed stacked 2nd stop miles on DoorDash"))
        assertTrue(combined.contains("v1.3.0 (Build 17)"))
        assertTrue(combined.contains("com.doordash.driverapp (DoorDash)"))
        assertTrue(combined.contains("1080x2400"))
        assertTrue(combined.contains("2026-12-23T22:20:00Z"))
        assertTrue(combined.contains("DoorDash:OFFER_CARD"))
        assertTrue(combined.contains("Screenshot: attached"))
        assertTrue(combined.contains("[Sanitized Node Tree]"))
    }

    @Test
    fun offlineFeedbackQueue_serializesAndDeserializesCleanly() {
        val sample = listOf(
            QueuedFeedbackReport(
                id = "fbq_abc123",
                description = "Parser missed tip on Instacart",
                metadata = FeedbackMetadata(
                    appVersion = "1.3.0 (17)",
                    branch = "feat/v1.3-auto-capture",
                    androidVersion = "15",
                    deviceModel = "Pixel 8",
                    isShiftActive = true,
                    currentRoute = "android/FloatingOverlay/com.instacart.shopper",
                ),
                attachmentFileName = "overlay-bug-1.jpg",
                attachmentMimeType = "image/jpeg",
                attachmentPath = "/data/user/0/app.thegigcompanion.android/files/gc_feedback_queue/fbq_abc123.jpg",
                createdAtMs = 1_766_500_000_000L,
            ),
        )
        val json = FeedbackOfflineQueue.serializeList(sample)
        val restored = FeedbackOfflineQueue.deserializeList(json)

        assertEquals(1, restored.size)
        assertEquals(sample[0].id, restored[0].id)
        assertEquals(sample[0].description, restored[0].description)
        assertEquals(sample[0].metadata, restored[0].metadata)
        assertEquals(sample[0].attachmentFileName, restored[0].attachmentFileName)
        assertEquals(sample[0].attachmentMimeType, restored[0].attachmentMimeType)
        assertEquals(sample[0].attachmentPath, restored[0].attachmentPath)
    }

    @Test
    fun sourceGuards_verifyDoubleTapFlagsOverlayHideBeforeCaptureAndPolicyCompliance() {
        val moduleDir = resolveAppModuleDir()
        val quickMenuSrc = File(
            moduleDir,
            "src/main/java/app/thegigcompanion/capture/overlay/FloatingQuickMenuManager.kt",
        ).readText()
        val a11ySvcSrc = File(
            moduleDir,
            "src/main/java/app/thegigcompanion/capture/GigScreenReaderService.kt",
        ).readText()
        val a11yConfigXml = File(moduleDir, "src/main/res/xml/accessibility_service_config.xml").readText()
        val gradleKts = File(moduleDir, "build.gradle.kts").readText()

        // Double-tap brings MainActivity to foreground with exact required flags
        assertTrue(quickMenuSrc.contains("Intent.FLAG_ACTIVITY_NEW_TASK"))
        assertTrue(quickMenuSrc.contains("Intent.FLAG_ACTIVITY_SINGLE_TOP"))
        assertTrue(quickMenuSrc.contains("Intent.FLAG_ACTIVITY_REORDER_TO_FRONT"))

        // Overlay hides itself & offer overlay before screenshot capture and restores after
        assertTrue(quickMenuSrc.contains("iconView?.visibility = View.INVISIBLE"))
        assertTrue(quickMenuSrc.contains("FloatingOfferOverlayManager.setTemporarilyHidden(true)"))
        assertTrue(quickMenuSrc.contains("FloatingOfferOverlayManager.setTemporarilyHidden(false)"))
        assertTrue(quickMenuSrc.contains("Choreographer.getInstance().postFrameCallback"))

        // API 30+ AccessibilityService.takeScreenshot with graceful fallback
        assertTrue(a11ySvcSrc.contains("takeScreenshot("))
        assertTrue(a11ySvcSrc.contains("Build.VERSION_CODES.R"))

        // Play Policy & version lock unchanged
        assertTrue(a11yConfigXml.contains("""android:canPerformGestures="false""""))
        assertFalse(a11yConfigXml.contains("isAccessibilityTool"))
        assertTrue(gradleKts.contains("versionCode = 17"))
        assertTrue(gradleKts.contains("""versionName = "1.3.0""""))
    }

    @Test
    fun overlayShareHelper_usesCoarseZoneSlugAndZeroPiiInviteMessage() {
        // 7-char geohash truncates strictly to coarse 4-char cell
        assertEquals("9vkn", OverlayShareHelper.resolveCoarseZoneSlug("9vkn42p"))
        assertEquals("central-la", OverlayShareHelper.resolveCoarseZoneSlug("Central LA!"))
        assertEquals("local-zone", OverlayShareHelper.resolveCoarseZoneSlug(""))
        assertEquals("local-zone", OverlayShareHelper.resolveCoarseZoneSlug(null))

        val msg = OverlayShareHelper.buildZoneUnlockShareMessage("9vkn42p")
        assertTrue(msg.contains("zero login required"))
        assertTrue(msg.contains("hit 5/5 drivers"))
        assertTrue(msg.endsWith("https://thegigcompanion.app?ref=9vkn"))
    }

    @Test
    fun floatingQuickMenuCleanup_removesStandaloneNotesAndWiresPinNoteAndShare() {
        val moduleDir = resolveAppModuleDir()
        val quickMenuSrc = File(
            moduleDir,
            "src/main/java/app/thegigcompanion/capture/overlay/FloatingQuickMenuManager.kt",
        ).readText()

        // Standalone Quick Note button removed from overlay menu
        assertFalse(
            "Standalone Quick Note button must be removed from expanded overlay",
            quickMenuSrc.contains("""buildActionButton(context, "Quick Note""""),
        )
        // Pin button drops pin and opens inline focusable Pin Note modal attached to savedPin.id
        assertTrue(quickMenuSrc.contains("""buildActionButton(context, "Pin""""))
        assertTrue(quickMenuSrc.contains("handlePinThisSpotWithInlineNote"))
        assertTrue(quickMenuSrc.contains("showInlinePinNoteModal"))
        assertTrue(quickMenuSrc.contains("DoorstepPinStore.updatePin("))
        // Share button opens inline share tray with native Android share sheet + Shift Brag Card
        assertTrue(quickMenuSrc.contains("""buildActionButton(context, "Share""""))
        assertTrue(quickMenuSrc.contains("OverlayShareHelper.buildShareTextIntent"))
        // Single unified modal dismissal prevents overlapping focus states
        assertTrue(quickMenuSrc.contains("dismissInlineModalInternal()"))
    }

    @Test
    fun doubleTapToggle_outsideGigCompanionSavesLastGigAppAndOpensGigCompanion() {
        val toggle = DoubleTapAppToggleController()

        // Driver is actively in DoorDash Dasher
        toggle.onForegroundPackageChanged("com.dd.driver")
        assertEquals("com.dd.driver", toggle.lastGigAppPackage)
        assertFalse(toggle.isGigCompanionInForeground("com.dd.driver"))

        // Double-tap while in Dasher saves package and opens GigCompanion
        val firstAction = toggle.onDoubleTap("com.dd.driver")
        assertEquals(DoubleTapToggleAction.OpenGigCompanion, firstAction)
        assertEquals("com.dd.driver", toggle.lastGigAppPackage)
        assertTrue(toggle.isGigCompanionSessionForeground)

        // Switching to Uber Driver updates lastGigAppPackage and double-tap opens GigCompanion again
        val secondAction = toggle.onDoubleTap("com.ubercab.driver")
        assertEquals(DoubleTapToggleAction.OpenGigCompanion, secondAction)
        assertEquals("com.ubercab.driver", toggle.lastGigAppPackage)

        // Double-tap from non-gig app (e.g., Google Maps) opens GigCompanion without clobbering lastGigAppPackage
        toggle.onForegroundPackageChanged("com.google.android.apps.maps")
        assertFalse(toggle.isGigCompanionInForeground("com.google.android.apps.maps"))
        val mapsAction = toggle.onDoubleTap("com.google.android.apps.maps")
        assertEquals(DoubleTapToggleAction.OpenGigCompanion, mapsAction)
        assertEquals("com.ubercab.driver", toggle.lastGigAppPackage)
    }

    @Test
    fun doubleTapToggle_insideGigCompanionReturnsToLastGigAppOrFallsBackGracefully() {
        val toggle = DoubleTapAppToggleController()

        // 1. Inside GigCompanion with no prior gig app observed -> falls back to Dasher candidates
        val fallbackAction = toggle.onDoubleTap("app.thegigcompanion.android")
        assertTrue(fallbackAction is DoubleTapToggleAction.ReturnToGigApp)
        assertEquals(
            listOf("com.dd.driver", "com.doordash.driverapp"),
            (fallbackAction as DoubleTapToggleAction.ReturnToGigApp).targetPackages,
        )

        // 2. If fallback launch fails (no gig app installed), caller restores foreground state cleanly
        toggle.onGigCompanionForegrounded()
        assertTrue(toggle.isGigCompanionInForeground("app.thegigcompanion.android"))

        // 3. Driver uses Instacart Shopper -> double-tap opens GigCompanion -> double-tap inside TWA (Chrome host) returns to Instacart
        assertEquals(
            DoubleTapToggleAction.OpenGigCompanion,
            toggle.onDoubleTap("com.instacart.shopper"),
        )
        assertEquals("com.instacart.shopper", toggle.lastGigAppPackage)
        assertTrue(
            "TWA hosted inside Chrome right after opening GigCompanion must count as GigCompanion foreground",
            toggle.isGigCompanionInForeground("com.android.chrome"),
        )
        val returnFromTwa = toggle.onDoubleTap("com.android.chrome")
        assertEquals(
            DoubleTapToggleAction.ReturnToGigApp(listOf("com.instacart.shopper")),
            returnFromTwa,
        )
        assertFalse(toggle.isGigCompanionSessionForeground)

        // 4. Chrome opened independently (not from GigCompanion) must open GigCompanion instead of toggling away
        assertFalse(toggle.isGigCompanionInForeground("com.android.chrome"))
        assertEquals(
            DoubleTapToggleAction.OpenGigCompanion,
            toggle.onDoubleTap("com.android.chrome"),
        )

        // 5. Native GigCompanion screen (MainActivity / CompanionSettingsActivity) toggles back to Spark
        toggle.onGigAppLaunched("com.walmart.sparkdriver")
        assertEquals("com.walmart.sparkdriver", toggle.lastGigAppPackage)
        val returnToSpark = toggle.onDoubleTap("app.thegigcompanion.android")
        assertEquals(
            DoubleTapToggleAction.ReturnToGigApp(listOf("com.walmart.sparkdriver")),
            returnToSpark,
        )
    }

    @Test
    fun sourceGuards_verifyDoubleTapToggleReturnIntentAndFallbackToast() {
        val moduleDir = resolveAppModuleDir()
        val quickMenuSrc = File(
            moduleDir,
            "src/main/java/app/thegigcompanion/capture/overlay/FloatingQuickMenuManager.kt",
        ).readText()
        val a11ySvcSrc = File(
            moduleDir,
            "src/main/java/app/thegigcompanion/capture/GigScreenReaderService.kt",
        ).readText()

        assertTrue(quickMenuSrc.contains("handleDoubleTapToggle"))
        assertTrue(quickMenuSrc.contains("buildReturnToGigAppIntent"))
        assertTrue(quickMenuSrc.contains("getLaunchIntentForPackage"))
        assertTrue(quickMenuSrc.contains("Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED"))
        assertTrue(quickMenuSrc.contains("DoubleTapAppToggleController.NO_PREVIOUS_GIG_APP_TOAST"))
        assertEquals("No previous gig app found", DoubleTapAppToggleController.NO_PREVIOUS_GIG_APP_TOAST)
        assertTrue(a11ySvcSrc.contains("FloatingQuickMenuManager.onForegroundPackageChanged(pkg)"))
        assertTrue(a11ySvcSrc.contains("fun getCurrentForegroundPackage(): String?"))
    }

    @Test
    fun manifestQueries_declaresSupportedGigAppsWithoutQueryAllPackages() {
        val moduleDir = resolveAppModuleDir()
        val manifestXml = File(moduleDir, "src/main/AndroidManifest.xml").readText()

        assertTrue("Manifest must include <queries> block for Android 11+ package visibility", manifestXml.contains("<queries>"))
        assertTrue(manifestXml.contains("""<package android:name="com.dd.driver" />"""))
        assertTrue(manifestXml.contains("""<package android:name="com.doordash.driverapp" />"""))
        assertTrue(manifestXml.contains("""<package android:name="com.ubercab.driver" />"""))
        assertTrue(manifestXml.contains("""<package android:name="com.instacart.shopper" />"""))
        assertTrue(manifestXml.contains("""<package android:name="com.walmart.sparkdriver" />"""))
        // TWA provider discovery on Android 11+ requires CustomTabsService + http/https VIEW intents
        assertTrue(manifestXml.contains("""<action android:name="android.support.customtabs.action.CustomTabsService" />"""))
        assertTrue(manifestXml.contains("""<data android:scheme="http" />"""))
        assertTrue(manifestXml.contains("""<data android:scheme="https" />"""))
        assertFalse(
            "Manifest must never request QUERY_ALL_PACKAGES",
            manifestXml.contains("android.permission.QUERY_ALL_PACKAGES"),
        )
    }

    @Test
    fun startDrivingAndFgsGuards_preventFreshInstallCrashWithoutPermissions() {
        // Android 14+ FOREGROUND_SERVICE_LOCATION must never start when both fine & coarse are denied
        assertFalse(
            ShiftServiceStartGuard.canStartLocationForegroundService(
                hasFineLocation = false,
                hasCoarseLocation = false,
            ),
        )
        assertTrue(
            ShiftServiceStartGuard.canStartLocationForegroundService(
                hasFineLocation = true,
                hasCoarseLocation = false,
            ),
        )
        assertTrue(
            ShiftServiceStartGuard.canStartLocationForegroundService(
                hasFineLocation = false,
                hasCoarseLocation = true,
            ),
        )
        assertEquals(0, ShiftServiceStartGuard.resolveForegroundServiceType(28))

        val moduleDir = resolveAppModuleDir()
        val bridgeSrc = File(moduleDir, "src/main/java/app/thegigcompanion/android/twa/GigCompanionBridge.kt").readText()
        val twaSrc = File(moduleDir, "src/main/java/app/thegigcompanion/android/twa/TwaLauncherActivity.kt").readText()
        val mainSrc = File(moduleDir, "src/main/java/app/thegigcompanion/android/MainActivity.kt").readText()
        val svcSrc = File(moduleDir, "src/main/java/app/thegigcompanion/android/location/ShiftLocationService.kt").readText()

        assertTrue("openTwa must set FLAG_ACTIVITY_NEW_TASK so LauncherActivity never double-restarts on fresh install", bridgeSrc.contains("addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)"))
        assertTrue("TwaLauncherActivity must guard launchTwa() against missing Custom Tabs providers", twaSrc.contains("override fun launchTwa()"))
        assertTrue("MainActivity must guard openTwa() before finish()", mainSrc.contains("Unable to launch browser cockpit"))
        assertTrue("ShiftLocationService must check ShiftServiceStartGuard before startForeground", svcSrc.contains("ShiftServiceStartGuard.canStartLocationForegroundService"))
    }

    @Test
    fun floatingButtonVisualState_switchesToDynamicGigAppIconInsideGigCompanionWithFallback() {
        val toggle = DoubleTapAppToggleController()

        // Outside GigCompanion (e.g., Dasher foreground) -> standard GigCompanion icon
        toggle.onForegroundPackageChanged("com.dd.driver")
        val inDasher = toggle.resolveVisualState("com.dd.driver")
        assertEquals(FloatingButtonVisualMode.GIGCOMPANION_DEFAULT, inDasher.mode)
        assertTrue(inDasher.targetGigAppCandidates.isEmpty())
        assertEquals("GigCompanion quick actions", inDasher.contentDescription)

        // Inside GigCompanion after coming from Dasher -> return-to-gig-app icon targeting com.dd.driver
        toggle.onGigCompanionForegrounded()
        val inAppWithSaved = toggle.resolveVisualState("app.thegigcompanion.android")
        assertEquals(FloatingButtonVisualMode.RETURN_TO_GIG_APP, inAppWithSaved.mode)
        assertEquals(listOf("com.dd.driver"), inAppWithSaved.targetGigAppCandidates)
        assertEquals("Double-tap to return to previous gig app", inAppWithSaved.contentDescription)

        // Inside GigCompanion with no saved gig app -> defaults to com.dd.driver (+ Play ID fallback)
        toggle.reset()
        toggle.onGigCompanionForegrounded()
        val inAppDefault = toggle.resolveVisualState("app.thegigcompanion.android")
        assertEquals(FloatingButtonVisualMode.RETURN_TO_GIG_APP, inAppDefault.mode)
        assertEquals(listOf("com.dd.driver", "com.doordash.driverapp"), inAppDefault.targetGigAppCandidates)

        val moduleDir = resolveAppModuleDir()
        val quickMenuSrc = File(moduleDir, "src/main/java/app/thegigcompanion/capture/overlay/FloatingQuickMenuManager.kt").readText()
        val fallbackDrawable = File(moduleDir, "src/main/res/drawable/ic_return_gig_app.xml")

        assertTrue("FloatingQuickMenuManager must load gig app icon dynamically at runtime", quickMenuSrc.contains("getApplicationIcon(pkg)"))
        assertTrue("FloatingQuickMenuManager must cache loaded Drawables in memory", quickMenuSrc.contains("appIconCache"))
        assertTrue("Bundled generic fallback vector drawable must exist", fallbackDrawable.exists())
        assertTrue("Fallback vector must be referenced when getApplicationIcon fails", quickMenuSrc.contains("R.drawable.ic_return_gig_app"))
    }

    @Test
    fun overlayBridgeSignal_emitsRealGcOverlayActiveFlagForActiveAndInactiveStates() {
        val activeSnap = app.thegigcompanion.android.location.ShiftSnapshot(
            isActive = true,
            shiftId = "shift_ov_1",
            startedAtMs = 1_766_500_000_000L,
            platform = "DoorDash",
            totalMiles = 5.2,
            earningsUsd = 24.5,
            netPerHourUsd = 31.0,
            acceptedOrders = 2,
            lastLat = null,
            lastLng = null,
            lastGeohash = null,
            lastFixAtMs = 0L,
            fixCount = 0,
            activeOffer = null,
            ttsEnabled = true,
            advancedDebugMode = false,
            vehiclePreset = app.thegigcompanion.android.location.SimpleVehiclePreset.GAS_CAR,
        )
        val fragVisible = app.thegigcompanion.android.twa.GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = activeSnap,
            backgroundGpsRunning = true,
            syncedAtMs = 1_766_503_600_000L,
            overlayActive = true,
        )
        assertTrue("Expected gc_overlay_active=1 when overlay is attached", fragVisible.contains("gc_overlay_active=1"))

        val fragHidden = app.thegigcompanion.android.twa.GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = activeSnap,
            backgroundGpsRunning = true,
            syncedAtMs = 1_766_503_600_000L,
            overlayActive = false,
        )
        assertTrue("Expected gc_overlay_active=0 when overlay is not attached", fragHidden.contains("gc_overlay_active=0"))

        val fragPausedGps = app.thegigcompanion.android.twa.GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = activeSnap,
            backgroundGpsRunning = false,
            syncedAtMs = 1_766_503_600_000L,
            overlayActive = true,
        )
        assertTrue(
            "Expected gc_overlay_active=1 whenever overlay is visibly attached even if GPS is paused",
            fragPausedGps.contains("gc_overlay_active=1"),
        )
        assertTrue(fragPausedGps.contains("gc_bg_gps=0"))

        val fragOffDutyOverlayStillAttached = app.thegigcompanion.android.twa.GigCompanionBridge.buildNativeShiftFragmentString(
            snapshot = activeSnap.copy(isActive = false),
            backgroundGpsRunning = false,
            syncedAtMs = 1_766_503_600_000L,
            overlayActive = true,
        )
        assertTrue(
            "Expected gc_overlay_active=1 strictly reflecting FloatingQuickMenuManager.isShowing()",
            fragOffDutyOverlayStillAttached.contains("gc_overlay_active=1"),
        )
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
