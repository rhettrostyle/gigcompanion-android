package app.thegigcompanion.android.feedback

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

data class FeedbackMetadata(
    val appVersion: String,
    val branch: String,
    val androidVersion: String,
    val deviceModel: String,
    val isShiftActive: Boolean,
    val currentRoute: String,
)

data class FeedbackAttachment(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FeedbackAttachment) return false
        return fileName == other.fileName && mimeType == other.mimeType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = fileName.hashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

sealed class AttachmentReadResult {
    data class Valid(val attachment: FeedbackAttachment) : AttachmentReadResult()
    data class Invalid(val errorMessage: String) : AttachmentReadResult()
}

sealed class FeedbackSubmitResult {
    data class Success(
        val issueNumber: Int?,
        val issueUrl: String?,
    ) : FeedbackSubmitResult()

    data class Error(
        val message: String,
        val httpStatus: Int? = null,
    ) : FeedbackSubmitResult()
}

/**
 * Lightweight, permission-free feedback client targeting `POST https://thegigcompanion.app/api/feedback`
 * with `X-GigCompanion-Client: gigcompanion-android`.
 */
object FeedbackClient {
    const val FEEDBACK_ENDPOINT = "https://thegigcompanion.app/api/feedback"
    const val CLIENT_HEADER_NAME = "X-GigCompanion-Client"
    const val CLIENT_HEADER_VALUE = "gigcompanion-android"
    const val MAX_DESCRIPTION_CHARS = 2000
    const val MAX_SCREENSHOT_BYTES = 5 * 1024 * 1024 // 5 MB

    val ALLOWED_MIME_TYPES: Set<String> = setOf(
        "image/png",
        "image/jpeg",
        "image/webp",
    )

    fun validateDescription(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.length > MAX_DESCRIPTION_CHARS) return null
        return trimmed
    }

    fun detectMimeTypeFromBytes(bytes: ByteArray): String? {
        if (bytes.size < 12) return null
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        val b4 = bytes[4].toInt() and 0xFF
        val b5 = bytes[5].toInt() and 0xFF
        val b6 = bytes[6].toInt() and 0xFF
        val b7 = bytes[7].toInt() and 0xFF

        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 &&
            b4 == 0x0D && b5 == 0x0A && b6 == 0x1A && b7 == 0x0A
        ) {
            return "image/png"
        }

        // JPEG: FF D8 FF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
            return "image/jpeg"
        }

        // WebP: RIFF....WEBP
        val b8 = bytes[8].toInt() and 0xFF
        val b9 = bytes[9].toInt() and 0xFF
        val b10 = bytes[10].toInt() and 0xFF
        val b11 = bytes[11].toInt() and 0xFF
        if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            b8 == 0x57 && b9 == 0x45 && b10 == 0x42 && b11 == 0x50
        ) {
            return "image/webp"
        }

        return null
    }

    fun validateAttachment(
        bytes: ByteArray,
        declaredMimeType: String?,
        fileName: String?,
    ): AttachmentReadResult {
        if (bytes.isEmpty()) {
            return AttachmentReadResult.Invalid("Selected screenshot file is empty.")
        }
        if (bytes.size > MAX_SCREENSHOT_BYTES) {
            return AttachmentReadResult.Invalid("Screenshot exceeds the 5 MB limit. Pick a smaller image.")
        }
        val sniffedMime = detectMimeTypeFromBytes(bytes)
        val normalizedDeclared = declaredMimeType?.trim()?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() }
        val resolvedMime = when {
            sniffedMime != null && (normalizedDeclared == null || normalizedDeclared == sniffedMime) -> sniffedMime
            sniffedMime != null && normalizedDeclared == "image/jpg" && sniffedMime == "image/jpeg" -> "image/jpeg"
            else -> null
        }
        if (resolvedMime == null || resolvedMime !in ALLOWED_MIME_TYPES) {
            return AttachmentReadResult.Invalid("Please select a PNG, JPEG, or WebP screenshot.")
        }

        val fallbackExt = when (resolvedMime) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
        val cleanName = fileName
            ?.trim()
            ?.replace(Regex("""[^\w.\-]"""), "_")
            ?.take(80)
            ?.ifEmpty { null }
            ?: "screenshot.$fallbackExt"

        return AttachmentReadResult.Valid(
            FeedbackAttachment(
                fileName = cleanName,
                mimeType = resolvedMime,
                bytes = bytes,
            ),
        )
    }

    /**
     * Reads a photo chosen via the native Android Photo Picker (`PickVisualMedia`) using only
     * the one-time URI grant — zero storage permissions required.
     */
    fun readAttachmentFromUri(context: Context, uri: Uri): AttachmentReadResult {
        return try {
            val resolver = context.contentResolver
            val declaredMime = resolver.getType(uri)
            val fileName = resolveDisplayName(context, uri)

            val input = resolver.openInputStream(uri)
                ?: return AttachmentReadResult.Invalid("Could not read selected image.")
            val buffer = ByteArrayOutputStream()
            input.use { stream ->
                val chunk = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(chunk)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_SCREENSHOT_BYTES) {
                        return AttachmentReadResult.Invalid("Screenshot exceeds the 5 MB limit. Pick a smaller image.")
                    }
                    buffer.write(chunk, 0, read)
                }
            }
            validateAttachment(buffer.toByteArray(), declaredMime, fileName)
        } catch (_: Exception) {
            AttachmentReadResult.Invalid("Unable to open the selected image.")
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun escapeJsonString(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    fun buildMetadataJson(metadata: FeedbackMetadata): String {
        return buildString {
            append('{')
            append("\"appVersion\":\"").append(escapeJsonString(metadata.appVersion)).append("\",")
            append("\"branch\":\"").append(escapeJsonString(metadata.branch)).append("\",")
            append("\"androidVersion\":\"").append(escapeJsonString(metadata.androidVersion)).append("\",")
            append("\"deviceModel\":\"").append(escapeJsonString(metadata.deviceModel)).append("\",")
            append("\"isShiftActive\":").append(metadata.isShiftActive).append(',')
            append("\"currentRoute\":\"").append(escapeJsonString(metadata.currentRoute)).append('"')
            append('}')
        }
    }

    fun buildMultipartBody(
        boundary: String,
        description: String,
        metadataJson: String,
        attachment: FeedbackAttachment?,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        val crlf = "\r\n"

        fun writeTextPart(name: String, value: String) {
            dos.writeBytes("--$boundary$crlf")
            dos.writeBytes("Content-Disposition: form-data; name=\"$name\"$crlf")
            dos.writeBytes("Content-Type: text/plain; charset=utf-8$crlf$crlf")
            dos.write(value.toByteArray(StandardCharsets.UTF_8))
            dos.writeBytes(crlf)
        }

        writeTextPart("description", description)
        writeTextPart("metadata", metadataJson)

        if (attachment != null) {
            val safeName = attachment.fileName.replace("\"", "_")
            dos.writeBytes("--$boundary$crlf")
            dos.writeBytes("Content-Disposition: form-data; name=\"screenshot\"; filename=\"$safeName\"$crlf")
            dos.writeBytes("Content-Type: ${attachment.mimeType}$crlf$crlf")
            dos.write(attachment.bytes)
            dos.writeBytes(crlf)
        }

        dos.writeBytes("--$boundary--$crlf")
        dos.flush()
        return out.toByteArray()
    }

    private val JSON_OK_TRUE_REGEX = Regex(""""ok"\s*:\s*true\b""")
    private val JSON_ISSUE_NUM_REGEX = Regex(""""issueNumber"\s*:\s*(\d+)""")
    private val JSON_ISSUE_URL_REGEX = Regex(""""issueUrl"\s*:\s*"((?:[^"\\]|\\.)*)"""")
    private val JSON_ERROR_REGEX = Regex(""""error"\s*:\s*"((?:[^"\\]|\\.)*)"""")

    private fun unescapeJsonString(raw: String): String =
        raw.replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace("\\/", "/")
            .replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t")

    fun parseServerResponse(httpStatus: Int, responseBody: String): FeedbackSubmitResult {
        val isOk = JSON_OK_TRUE_REGEX.containsMatchIn(responseBody)
        if (httpStatus in 200..299 && isOk) {
            val issueNum = JSON_ISSUE_NUM_REGEX.find(responseBody)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull()
                ?.takeIf { it > 0 }
            val issueUrl = JSON_ISSUE_URL_REGEX.find(responseBody)
                ?.groupValues
                ?.getOrNull(1)
                ?.let { unescapeJsonString(it).trim() }
                ?.ifEmpty { null }
            return FeedbackSubmitResult.Success(issueNumber = issueNum, issueUrl = issueUrl)
        }

        val serverError = JSON_ERROR_REGEX.find(responseBody)
            ?.groupValues
            ?.getOrNull(1)
            ?.let { unescapeJsonString(it).trim() }
            ?.ifEmpty { null }
        val message = serverError ?: when (httpStatus) {
            429 -> "Too many feedback reports sent recently. Please wait a minute and try again."
            413 -> "Screenshot exceeds the 5 MB size limit."
            else -> "Could not send feedback right now (HTTP $httpStatus)."
        }
        return FeedbackSubmitResult.Error(message = message, httpStatus = httpStatus)
    }

    fun submitFeedback(
        description: String,
        metadata: FeedbackMetadata,
        attachment: FeedbackAttachment?,
        endpointUrl: String = FEEDBACK_ENDPOINT,
    ): FeedbackSubmitResult {
        val cleanDesc = validateDescription(description)
            ?: return FeedbackSubmitResult.Error("Please enter a description (1 to $MAX_DESCRIPTION_CHARS characters).")

        val boundary = "----GigCompanionFeedback${UUID.randomUUID().toString().replace("-", "")}"
        val metadataJson = buildMetadataJson(metadata)
        val bodyBytes = buildMultipartBody(boundary, cleanDesc, metadataJson, attachment)

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty(CLIENT_HEADER_NAME, CLIENT_HEADER_VALUE)
                setRequestProperty("Accept", "application/json")
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            conn.outputStream.use { it.write(bodyBytes) }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val bodyText = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            parseServerResponse(status, bodyText)
        } catch (_: Exception) {
            FeedbackSubmitResult.Error("Network error while sending feedback. Check your connection and try again.")
        } finally {
            conn?.disconnect()
        }
    }
}
