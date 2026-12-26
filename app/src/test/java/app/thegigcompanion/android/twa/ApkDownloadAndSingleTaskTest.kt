package app.thegigcompanion.android.twa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ApkDownloadAndSingleTaskTest {

    @Test
    fun externalDownloadUrlDetectionMatchesDownloadRoutesAndRejectsAppRoutes() {
        assertTrue(GigCompanionBridge.isExternalDownloadUrl("https://thegigcompanion.app/download"))
        assertTrue(GigCompanionBridge.isExternalDownloadUrl("https://thegigcompanion.app/download/"))
        assertTrue(GigCompanionBridge.isExternalDownloadUrl("https://thegigcompanion.app/download/latest.apk"))
        assertTrue(
            GigCompanionBridge.isExternalDownloadUrl(
                "https://thegigcompanion.app/download/latest/GigCompanion-v1.3.0-b22-debug.apk",
            ),
        )
        assertTrue(
            GigCompanionBridge.isExternalDownloadUrl(
                "https://web.thegigcompanion.app/downloads/gigcompanion-v1.1a.apk",
            ),
        )

        // Regular SPA routes stay inside the TWA
        assertFalse(GigCompanionBridge.isExternalDownloadUrl("https://thegigcompanion.app/"))
        assertFalse(GigCompanionBridge.isExternalDownloadUrl("https://thegigcompanion.app/app"))
        assertFalse(GigCompanionBridge.isExternalDownloadUrl("https://thegigcompanion.app/privacy"))
        assertFalse(GigCompanionBridge.isExternalDownloadUrl("https://evil.example.com/download/latest.apk"))
        assertFalse(GigCompanionBridge.isExternalDownloadUrl(null))
        assertFalse(GigCompanionBridge.isExternalDownloadUrl(""))
    }

    @Test
    fun downloadApkCustomSchemeAndSafeUrlResolutionWorkCleanly() {
        assertTrue(GigCompanionBridge.isDownloadApkUri("gigcompanion", "gc-download-apk"))
        assertFalse(GigCompanionBridge.isDownloadApkUri("https", "gc-download-apk"))
        assertFalse(GigCompanionBridge.isDownloadApkUri("gigcompanion", "gc-shift-sync"))

        assertEquals(
            GigCompanionBridge.DEFAULT_DIRECT_APK_URL,
            GigCompanionBridge.resolveSafeDownloadUrl(null),
        )
        assertEquals(
            GigCompanionBridge.DEFAULT_DIRECT_APK_URL,
            GigCompanionBridge.resolveSafeDownloadUrl("https://attacker.example/malware.apk"),
        )
        assertEquals(
            "https://thegigcompanion.app/download/latest/GigCompanion-v1.3.0-b22-debug.apk",
            GigCompanionBridge.resolveSafeDownloadUrl(
                "https://thegigcompanion.app/download/latest/GigCompanion-v1.3.0-b22-debug.apk",
            ),
        )

        assertEquals(
            "GigCompanion-v1.3.0-b22-debug.apk",
            GigCompanionBridge.extractDownloadFilename(
                "https://thegigcompanion.app/download/latest/GigCompanion-v1.3.0-b22-debug.apk",
            ),
        )
        assertEquals(
            "GigCompanion-latest.apk",
            GigCompanionBridge.extractDownloadFilename("https://thegigcompanion.app/download"),
        )
    }

    @Test
    fun manifestEnforcesSingleTaskAndRegistersDownloadDispatcher() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile }
        assertNotNull("Expected AndroidManifest.xml", manifestFile)
        val xml = manifestFile!!.readText()

        val mainActivitySection = xml.substringAfter("android:name=\".MainActivity\"")
            .substringBefore("</activity>")
        assertTrue(
            "MainActivity must use singleTask to prevent duplicate Recents cards",
            mainActivitySection.contains("android:launchMode=\"singleTask\""),
        )

        val twaActivitySection = xml.substringAfter("android:name=\".twa.TwaLauncherActivity\"")
            .substringBefore("</activity>")
        assertTrue(
            "TwaLauncherActivity must use singleTask to prevent duplicate Recents cards",
            twaActivitySection.contains("android:launchMode=\"singleTask\""),
        )

        val bridgeSection = xml.substringAfter("android:name=\".twa.BridgeDispatchActivity\"")
            .substringBefore("</activity>")
        assertTrue(
            "BridgeDispatchActivity must remain excluded from Recents",
            bridgeSection.contains("android:excludeFromRecents=\"true\""),
        )
        assertTrue(
            "BridgeDispatchActivity must register gigcompanion://gc-download-apk",
            bridgeSection.contains("android:host=\"gc-download-apk\""),
        )
    }
}
