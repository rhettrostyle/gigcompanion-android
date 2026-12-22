package app.thegigcompanion.android.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class FeedbackClientTest {

    private val validPng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )

    @Test
    fun validatesDescriptionTrimAndMaxLength() {
        assertNull(FeedbackClient.validateDescription(""))
        assertNull(FeedbackClient.validateDescription("   \n\t "))
        assertNull(FeedbackClient.validateDescription("a".repeat(2001)))
        assertEquals("Good report", FeedbackClient.validateDescription("  Good report  "))
        assertEquals(2000, FeedbackClient.validateDescription("a".repeat(2000))?.length)
    }

    @Test
    fun validatesAttachmentMimeMagicBytesAnd5MbLimit() {
        val ok = FeedbackClient.validateAttachment(validPng, "image/png", "screen.png")
        assertTrue(ok is AttachmentReadResult.Valid)
        val attachment = (ok as AttachmentReadResult.Valid).attachment
        assertEquals("image/png", attachment.mimeType)
        assertEquals("screen.png", attachment.fileName)

        // Spoofed PNG header rejected
        val spoof = FeedbackClient.validateAttachment(
            "<html>not a png</html>".toByteArray(StandardCharsets.UTF_8),
            "image/png",
            "fake.png",
        )
        assertTrue(spoof is AttachmentReadResult.Invalid)

        // Unsupported MIME rejected
        val svg = FeedbackClient.validateAttachment(
            "<svg>hello world 1234</svg>".toByteArray(StandardCharsets.UTF_8),
            "image/svg+xml",
            "vector.svg",
        )
        assertTrue(svg is AttachmentReadResult.Invalid)

        // Oversized (> 5 MB) rejected
        val oversized = ByteArray(FeedbackClient.MAX_SCREENSHOT_BYTES + 1)
        System.arraycopy(validPng, 0, oversized, 0, validPng.size)
        val huge = FeedbackClient.validateAttachment(oversized, "image/png", "huge.png")
        assertTrue(huge is AttachmentReadResult.Invalid)
    }

    @Test
    fun buildsMetadataJsonAndMultipartPayloadCleanly() {
        val meta = FeedbackMetadata(
            appVersion = "1.2.0 (15)",
            branch = "feat/v1.3-auto-capture",
            androidVersion = "15",
            deviceModel = "Google Pixel 9 Pro",
            isShiftActive = true,
            currentRoute = "android/MainActivity",
        )
        val metaJson = FeedbackClient.buildMetadataJson(meta)
        assertTrue(metaJson.contains("\"appVersion\":\"1.2.0 (15)\""))
        assertTrue(metaJson.contains("\"branch\":\"feat/v1.3-auto-capture\""))
        assertTrue(metaJson.contains("\"androidVersion\":\"15\""))
        assertTrue(metaJson.contains("\"deviceModel\":\"Google Pixel 9 Pro\""))
        assertTrue(metaJson.contains("\"isShiftActive\":true"))
        assertTrue(metaJson.contains("\"currentRoute\":\"android/MainActivity\""))

        val body = FeedbackClient.buildMultipartBody(
            boundary = "TestBoundary123",
            description = "DoorDash screen layout issue",
            metadataJson = metaJson,
            attachment = FeedbackAttachment("capture.png", "image/png", validPng),
        )
        val bodyText = String(body, StandardCharsets.ISO_8859_1)
        assertTrue(bodyText.contains("name=\"description\""))
        assertTrue(bodyText.contains("DoorDash screen layout issue"))
        assertTrue(bodyText.contains("name=\"metadata\""))
        assertTrue(bodyText.contains("name=\"screenshot\"; filename=\"capture.png\""))
        assertTrue(bodyText.contains("Content-Type: image/png"))
        assertTrue(bodyText.endsWith("--TestBoundary123--\r\n"))
    }

    @Test
    fun parsesSuccessAndErrorResponses() {
        val success = FeedbackClient.parseServerResponse(
            201,
            """{"ok":true,"issueNumber":77,"issueUrl":"https://github.com/rhettrostyle/gigcompanion-android/issues/77"}""",
        )
        assertTrue(success is FeedbackSubmitResult.Success)
        val ok = success as FeedbackSubmitResult.Success
        assertEquals(77, ok.issueNumber)
        assertEquals("https://github.com/rhettrostyle/gigcompanion-android/issues/77", ok.issueUrl)

        val failed = FeedbackClient.parseServerResponse(
            502,
            """{"ok":false,"error":"Failed to create feedback issue"}""",
        )
        assertTrue(failed is FeedbackSubmitResult.Error)
        val err = failed as FeedbackSubmitResult.Error
        assertEquals(502, err.httpStatus)
        assertNotNull(err.message)
        assertEquals("Failed to create feedback issue", err.message)
    }
}
