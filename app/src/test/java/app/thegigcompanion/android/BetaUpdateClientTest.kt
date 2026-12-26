package app.thegigcompanion.android

import app.thegigcompanion.android.update.BetaUpdateClient
import app.thegigcompanion.android.update.BetaUpdateStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BetaUpdateClientTest {

    @Test
    fun parseManifestJson_parsesExactLatestBetaPayload() {
        val json = """
            {
              "build": 20,
              "versionName": "1.3.0-beta.20",
              "apkUrl": "https://thegigcompanion.app/download",
              "releasedAt": "2026-12-26T06:00:00.000Z",
              "notes": "In-app Beta Update button, Bonus/Adjustment field, Pin-Approach overlay + TTS"
            }
        """.trimIndent()

        val parsed = BetaUpdateClient.parseManifestJson(json)
        assertNotNull(parsed)
        assertEquals(20, parsed!!.build)
        assertEquals("1.3.0-beta.20", parsed.versionName)
        assertEquals("https://thegigcompanion.app/download", parsed.apkUrl)
        assertEquals("2026-12-26T06:00:00.000Z", parsed.releasedAt)
        assertEquals("In-app Beta Update button, Bonus/Adjustment field, Pin-Approach overlay + TTS", parsed.notes)
    }

    @Test
    fun parseManifestJson_rejectsInvalidOrMissingFields() {
        assertNull(BetaUpdateClient.parseManifestJson(""))
        assertNull(BetaUpdateClient.parseManifestJson("<html>not json</html>"))
        assertNull(BetaUpdateClient.parseManifestJson("""{"build": 0, "apkUrl": "https://thegigcompanion.app/download"}"""))
        assertNull(BetaUpdateClient.parseManifestJson("""{"build": 20, "apkUrl": "javascript:alert(1)"}"""))
    }

    @Test
    fun evaluateUpdateStatus_comparesBuildAgainstVersionCode() {
        val manifest = BetaUpdateClient.parseManifestJson(
            """
            {
              "build": 20,
              "versionName": "1.3.0-beta.20",
              "apkUrl": "https://thegigcompanion.app/download",
              "releasedAt": "2026-12-26T06:00:00.000Z",
              "notes": "Beta update notes"
            }
            """.trimIndent(),
        )!!

        val newer = BetaUpdateClient.evaluateUpdateStatus(manifest, currentVersionCode = 19)
        assertTrue(newer is BetaUpdateStatus.UpdateAvailable)
        assertEquals(20, (newer as BetaUpdateStatus.UpdateAvailable).manifest.build)

        val same = BetaUpdateClient.evaluateUpdateStatus(manifest, currentVersionCode = 20)
        assertTrue(same is BetaUpdateStatus.UpToDate)
        assertEquals(20, (same as BetaUpdateStatus.UpToDate).currentBuild)

        val ahead = BetaUpdateClient.evaluateUpdateStatus(manifest, currentVersionCode = 21)
        assertTrue(ahead is BetaUpdateStatus.UpToDate)
    }

    @Test
    fun resolveDirectApkDownloadUrl_mapsDownloadPageToDirectApkStream() {
        assertEquals(
            "https://thegigcompanion.app/download/latest.apk",
            BetaUpdateClient.resolveDirectApkDownloadUrl("https://thegigcompanion.app/download"),
        )
        assertEquals(
            "https://thegigcompanion.app/download/latest/GigCompanion-v1.3.0-b20-debug.apk",
            BetaUpdateClient.resolveDirectApkDownloadUrl(
                "https://thegigcompanion.app/download/latest/GigCompanion-v1.3.0-b20-debug.apk",
            ),
        )
    }

    @Test
    fun isValidApkMagicBytes_acceptsZipHeaderAndRejectsHtml() {
        val validApk = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        val htmlBytes = "<!doctype html>".toByteArray()
        assertTrue(BetaUpdateClient.isValidApkMagicBytes(validApk))
        assertFalse(BetaUpdateClient.isValidApkMagicBytes(htmlBytes))
        assertFalse(BetaUpdateClient.isValidApkMagicBytes(byteArrayOf(0x50, 0x4B)))
    }
}
