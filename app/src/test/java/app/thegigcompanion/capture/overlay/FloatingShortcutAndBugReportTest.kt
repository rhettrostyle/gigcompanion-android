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
    fun quickMenu_neverCoversTheButton_onAnyScreenSizeOrButtonHeight() {
        val density = 2f
        val buttonSize = 104
        for (widthDp in listOf(320, 360, 412, 445)) {
            for (buttonY in listOf(72, 700, 1100, 1700)) {
                val screenWidth = (widthDp * density).toInt()
                val menu = FloatingBubblePositionPolicy.resolveMenuPlacement(
                    buttonXPx = 0, buttonYPx = buttonY, buttonSizePx = buttonSize,
                    screenWidthPx = screenWidth, screenHeightPx = 1950, density = density,
                )
                assertTrue(menu.xFromRightPx >= buttonSize)
                assertTrue(menu.xFromRightPx + menu.widthPx <= screenWidth)
                assertTrue(menu.widthPx >= 240 * density)
            }
        }
    }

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
        val versionCodeMatch = Regex("""versionCode\s*=\s*(\d+)""").find(gradleKts)
        assertTrue(
            "Expected versionCode >= 18",
            (versionCodeMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0) >= 18,
        )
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
        assertTrue(msg.contains("no gig-app login required"))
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
        var fakeNow = 10_000L
        val toggle = DoubleTapAppToggleController(clockMs = { fakeNow })

        // 1. Inside GigCompanion with no prior gig app observed -> falls back to Dasher + remaining supported gig apps
        val fallbackAction = toggle.onDoubleTap("app.thegigcompanion.android")
        assertTrue(fallbackAction is DoubleTapToggleAction.ReturnToGigApp)
        val fallbackTargets = (fallbackAction as DoubleTapToggleAction.ReturnToGigApp).targetPackages
        assertEquals(
            listOf("com.dd.driver", "com.doordash.driverapp", "com.dasher.driver"),
            fallbackTargets.take(3),
        )
        assertTrue(fallbackTargets.contains("com.ubercab.driver"))
        assertTrue(fallbackTargets.contains("com.instacart.shopper"))
        assertTrue(fallbackTargets.contains("com.walmart.sparkdriver"))
        assertTrue(fallbackTargets.contains("com.grubhub.driver"))

        // 2. If fallback launch fails (no gig app installed), caller restores foreground state cleanly
        fakeNow += 2_000L
        toggle.onGigCompanionForegrounded()
        assertTrue(toggle.isGigCompanionInForeground("app.thegigcompanion.android"))

        // 3. Driver uses Instacart Shopper -> double-tap opens GigCompanion -> double-tap inside TWA (Chrome host) returns to Instacart first
        fakeNow += 2_000L
        assertEquals(
            DoubleTapToggleAction.OpenGigCompanion,
            toggle.onDoubleTap("com.instacart.shopper"),
        )
        assertEquals("com.instacart.shopper", toggle.lastGigAppPackage)
        assertTrue(
            "TWA hosted inside Chrome right after opening GigCompanion must count as GigCompanion foreground",
            toggle.isGigCompanionInForeground("com.android.chrome"),
        )
        fakeNow += 2_000L
        val returnFromTwa = toggle.onDoubleTap("com.android.chrome")
        assertTrue(returnFromTwa is DoubleTapToggleAction.ReturnToGigApp)
        assertEquals("com.instacart.shopper", (returnFromTwa as DoubleTapToggleAction.ReturnToGigApp).targetPackages.first())
        assertFalse(toggle.isGigCompanionSessionForeground)

        // 4. Chrome opened independently (not from GigCompanion) must open GigCompanion instead of toggling away
        fakeNow += 2_000L
        assertFalse(toggle.isGigCompanionInForeground("com.android.chrome"))
        assertEquals(
            DoubleTapToggleAction.OpenGigCompanion,
            toggle.onDoubleTap("com.android.chrome"),
        )

        // 5. Native GigCompanion screen (MainActivity / CompanionSettingsActivity) toggles back to Spark first
        fakeNow += 2_000L
        toggle.onGigAppLaunched("com.walmart.sparkdriver")
        assertEquals("com.walmart.sparkdriver", toggle.lastGigAppPackage)
        fakeNow += 2_000L
        val returnToSpark = toggle.onDoubleTap("app.thegigcompanion.android")
        assertTrue(returnToSpark is DoubleTapToggleAction.ReturnToGigApp)
        assertEquals("com.walmart.sparkdriver", (returnToSpark as DoubleTapToggleAction.ReturnToGigApp).targetPackages.first())
    }

    @Test
    fun doubleTapToggle_rapidSwitchingAndTrailingContentEventsNeverStallToggle() {
        var fakeNow = 50_000L
        val toggle = DoubleTapAppToggleController(clockMs = { fakeNow })

        // Driver is in DoorDash (com.dasher.driver)
        toggle.onForegroundPackageChanged("com.dasher.driver", isWindowStateChanged = true)
        assertEquals("com.dasher.driver", toggle.lastGigAppPackage)

        // Double-tap #1 -> OpenGigCompanion
        assertEquals(DoubleTapToggleAction.OpenGigCompanion, toggle.onDoubleTap("com.dasher.driver"))
        assertTrue(toggle.isGigCompanionSessionForeground)

        // Trailing TYPE_WINDOW_CONTENT_CHANGED burst from exiting Dasher 150ms later must NOT clobber foreground state
        fakeNow += 150L
        toggle.onForegroundPackageChanged("com.dasher.driver", isWindowStateChanged = false)
        assertTrue(
            "Trailing content event from exiting gig app must not clear GigCompanion foreground state",
            toggle.isGigCompanionSessionForeground,
        )
        assertTrue(toggle.isGigCompanionInForeground("com.android.chrome"))

        // Rapid double-tap #2 at +250ms while rootInActiveWindow still briefly reports com.dasher.driver -> returns to Dasher cleanly
        fakeNow += 250L
        val rapidReturn = toggle.onDoubleTap("com.dasher.driver")
        assertTrue("Rapid second double-tap must toggle back to Dasher instead of no-opping", rapidReturn is DoubleTapToggleAction.ReturnToGigApp)
        assertEquals("com.dasher.driver", (rapidReturn as DoubleTapToggleAction.ReturnToGigApp).targetPackages.first())
        assertFalse(toggle.isGigCompanionSessionForeground)

        // Rapid double-tap #3 at +200ms while rootInActiveWindow hasn't changed yet -> switches cleanly back to GigCompanion
        fakeNow += 200L
        assertEquals(DoubleTapToggleAction.OpenGigCompanion, toggle.onDoubleTap("com.dasher.driver"))
        assertTrue(toggle.isGigCompanionSessionForeground)

        // Hydrated MRU order works after fresh restart when no gig app was seen yet in this process
        val fresh = DoubleTapAppToggleController(clockMs = { fakeNow })
        fresh.hydrateRecentGigApps(listOf("com.ubercab.driver", "com.dd.driver"))
        fresh.onGigCompanionForegrounded()
        val hydratedReturn = fresh.onDoubleTap("com.android.chrome") as DoubleTapToggleAction.ReturnToGigApp
        assertEquals("com.ubercab.driver", hydratedReturn.targetPackages[0])
        assertEquals("com.dd.driver", hydratedReturn.targetPackages[1])
    }

    @Test
    fun floatingBubblePositionPolicy_defaultsToRightEdge43PercentAndIsolatesPerAppKeys() {
        // Default initial Y on a 2400px-tall screen @ 3.0 density = 43% = 1032px
        val defaultY = FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
            savedYPx = null,
            screenHeightPx = 2400,
            density = 3.0f,
        )
        assertEquals((2400 * 0.43f).toInt(), defaultY)
        assertEquals(0, FloatingBubblePositionPolicy.RIGHT_EDGE_X_PX)

        // Clamps extreme values safely inside screen bounds
        val clampedTop = FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
            savedYPx = 0,
            screenHeightPx = 2400,
            density = 3.0f,
        )
        assertEquals((36f * 3.0f).toInt(), clampedTop)
        val clampedBottom = FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
            savedYPx = 9999,
            screenHeightPx = 2400,
            density = 3.0f,
        )
        assertTrue(clampedBottom < 2400)
        assertTrue(clampedBottom > defaultY)

        // Per-app preference keys stay distinct across Uber Eats, Instacart, Dasher, and Google Maps
        val dasherKey = app.thegigcompanion.android.location.ShiftStateStore.floatingBubbleYPrefKey("com.dd.driver")
        val dasherPlayKey = app.thegigcompanion.android.location.ShiftStateStore.floatingBubbleYPrefKey("com.doordash.driverapp")
        val mapsKey = app.thegigcompanion.android.location.ShiftStateStore.floatingBubbleYPrefKey("com.google.android.apps.maps")
        val uberKey = app.thegigcompanion.android.location.ShiftStateStore.floatingBubbleYPrefKey("com.ubercab.driver")
        val instacartKey = app.thegigcompanion.android.location.ShiftStateStore.floatingBubbleYPrefKey("com.instacart.shopper")
        assertTrue(dasherKey != uberKey)
        assertTrue(dasherPlayKey != mapsKey)
        assertTrue(mapsKey != uberKey)
        assertTrue(uberKey != instacartKey)
        assertTrue(dasherKey != instacartKey)

        // TWA browser host maps to GigCompanion's position key when GigCompanion is foregrounded
        val toggle = DoubleTapAppToggleController()
        toggle.onGigCompanionForegrounded()
        assertEquals("app.thegigcompanion.android", toggle.resolveEffectivePositionPackage("com.android.chrome"))
        toggle.onForegroundPackageChanged("com.ubercab.driver", isWindowStateChanged = true)
        assertEquals("com.ubercab.driver", toggle.resolveEffectivePositionPackage("com.ubercab.driver"))
        toggle.onForegroundPackageChanged("com.google.android.apps.maps", isWindowStateChanged = true)
        assertEquals("com.google.android.apps.maps", toggle.resolveEffectivePositionPackage("com.google.android.apps.maps"))
    }

    @Test
    fun floatingBubblePositionPolicy_defaultsTo52PercentForDoorDashAndGoogleMapsOnly() {
        val screenHeightPx = 2400
        val density = 3.0f
        val expectedMapOverlayY = (screenHeightPx * 0.52f).toInt()
        val expectedStandardY = (screenHeightPx * 0.43f).toInt()

        // DoorDash Dasher (all supported package IDs) & standalone Google Maps default cleanly below compass/layers (52%)
        val lowerOffsetPackages = listOf(
            "com.doordash.driverapp",
            "com.dd.driver",
            "com.dasher.driver",
            "com.google.android.apps.maps",
            " COM.DOORDASH.DRIVERAPP ",
            "COM.GOOGLE.ANDROID.APPS.MAPS",
        )
        for (pkg in lowerOffsetPackages) {
            assertEquals(
                "Expected 0.52f default Y ratio for $pkg",
                0.52f,
                FloatingBubblePositionPolicy.resolveDefaultYRatio(pkg),
                0.0001f,
            )
            assertEquals(
                "Expected 52% default Y px for $pkg",
                expectedMapOverlayY,
                FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
                    savedYPx = null,
                    screenHeightPx = screenHeightPx,
                    density = density,
                    packageName = pkg,
                ),
            )
        }

        // Other gig apps & GigCompanion remain at existing 43% default to avoid crowding lower offer sheets
        val standardOffsetPackages = listOf(
            "com.ubercab.driver",
            "com.instacart.shopper",
            "com.instacart.client.shopper",
            "com.grubhub.driver",
            "com.walmart.sparkdriver",
            "app.thegigcompanion.android",
            null,
        )
        for (pkg in standardOffsetPackages) {
            assertEquals(
                "Expected 0.43f default Y ratio for $pkg",
                0.43f,
                FloatingBubblePositionPolicy.resolveDefaultYRatio(pkg),
                0.0001f,
            )
            assertEquals(
                "Expected 43% default Y px for $pkg",
                expectedStandardY,
                FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
                    savedYPx = null,
                    screenHeightPx = screenHeightPx,
                    density = density,
                    packageName = pkg,
                ),
            )
        }

        // Explicit user-dragged saved Y still overrides per-package default while staying clamped
        val customSavedY = 780
        assertEquals(
            customSavedY,
            FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
                savedYPx = customSavedY,
                screenHeightPx = screenHeightPx,
                density = density,
                packageName = "com.doordash.driverapp",
            ),
        )
        assertEquals(
            customSavedY,
            FloatingBubblePositionPolicy.resolveBubbleYOffsetPx(
                savedYPx = customSavedY,
                screenHeightPx = screenHeightPx,
                density = density,
                packageName = "com.google.android.apps.maps",
            ),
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
        val stringsXml = File(moduleDir, "src/main/res/values/strings.xml").readText()

        assertTrue(quickMenuSrc.contains("handleDoubleTapToggle"))
        assertTrue(quickMenuSrc.contains("buildReturnToGigAppIntent"))
        assertTrue(quickMenuSrc.contains("getLaunchIntentForPackage"))
        assertTrue(quickMenuSrc.contains("Intent.FLAG_ACTIVITY_NEW_TASK"))
        assertTrue(quickMenuSrc.contains("Intent.FLAG_ACTIVITY_REORDER_TO_FRONT"))
        assertTrue(quickMenuSrc.contains("DoubleTapAppToggleController.NO_PREVIOUS_GIG_APP_TOAST"))
        assertTrue(quickMenuSrc.contains("FloatingBubblePositionPolicy.RIGHT_EDGE_X_PX"))
        assertTrue(quickMenuSrc.contains("packageName = positionPkg"))
        assertTrue(quickMenuSrc.contains("ShiftStateStore.setFloatingBubbleYOffsetPx"))
        assertTrue(quickMenuSrc.contains("ShiftStateStore.getFloatingBubbleYOffsetPx"))
        assertEquals("No previous gig app found", DoubleTapAppToggleController.NO_PREVIOUS_GIG_APP_TOAST)
        assertTrue(a11ySvcSrc.contains("FloatingQuickMenuManager.onForegroundPackageChanged"))
        assertTrue(a11ySvcSrc.contains("fun getCurrentForegroundPackage(): String?"))
        assertTrue(stringsXml.contains("android_auto_gmaps_tip"))
        assertTrue(stringsXml.contains("Mapping Service"))
    }

    @Test
    fun manifestQueries_declaresSupportedGigAppsWithoutQueryAllPackages() {
        val moduleDir = resolveAppModuleDir()
        val manifestXml = File(moduleDir, "src/main/AndroidManifest.xml").readText()

        assertTrue("Manifest must include <queries> block for Android 11+ package visibility", manifestXml.contains("<queries>"))
        assertTrue(manifestXml.contains("""<package android:name="com.dd.driver" />"""))
        assertTrue(manifestXml.contains("""<package android:name="com.doordash.driverapp" />"""))
        assertTrue(manifestXml.contains("""<package android:name="com.dasher.driver" />"""))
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

        // Inside GigCompanion after coming from Dasher -> return-to-gig-app icon targeting com.dd.driver first
        toggle.onGigCompanionForegrounded()
        val inAppWithSaved = toggle.resolveVisualState("app.thegigcompanion.android")
        assertEquals(FloatingButtonVisualMode.RETURN_TO_GIG_APP, inAppWithSaved.mode)
        assertEquals("com.dd.driver", inAppWithSaved.targetGigAppCandidates.first())
        assertEquals("Double-tap to return to previous gig app", inAppWithSaved.contentDescription)

        // Inside GigCompanion with no saved gig app -> defaults to com.dd.driver (+ Play/alias IDs + fallback apps)
        toggle.reset()
        toggle.onGigCompanionForegrounded()
        val inAppDefault = toggle.resolveVisualState("app.thegigcompanion.android")
        assertEquals(FloatingButtonVisualMode.RETURN_TO_GIG_APP, inAppDefault.mode)
        assertEquals(
            listOf("com.dd.driver", "com.doordash.driverapp", "com.dasher.driver"),
            inAppDefault.targetGigAppCandidates.take(3),
        )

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
