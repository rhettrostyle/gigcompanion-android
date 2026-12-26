package app.thegigcompanion.android.feedback

import android.content.Context
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

data class QueuedFeedbackReport(
    val id: String,
    val description: String,
    val metadata: FeedbackMetadata,
    val attachmentFileName: String?,
    val attachmentMimeType: String?,
    val attachmentPath: String?,
    val createdAtMs: Long,
)

/**
 * Local offline queue for overlay & in-app bug reports when the device has no signal.
 *
 * Uses private app `filesDir` + SharedPreferences (zero storage permissions required), capped
 * to [MAX_QUEUED_REPORTS] entries so storage stays tiny.
 */
object FeedbackOfflineQueue {
    private const val PREFS_NAME = "gc_feedback_offline_queue_v1"
    private const val KEY_QUEUE_JSON = "queued_reports_json"
    private const val QUEUE_DIR_NAME = "gc_feedback_queue"
    const val MAX_QUEUED_REPORTS = 8

    @Synchronized
    fun enqueue(
        context: Context,
        description: String,
        metadata: FeedbackMetadata,
        attachment: FeedbackAttachment?,
        nowMs: Long = System.currentTimeMillis(),
    ): QueuedFeedbackReport {
        val appCtx = context.applicationContext
        val id = "fbq_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        var savedPath: String? = null
        if (attachment != null && attachment.bytes.isNotEmpty()) {
            try {
                val dir = File(appCtx.filesDir, QUEUE_DIR_NAME).apply { mkdirs() }
                val ext = when (attachment.mimeType) {
                    "image/png" -> "png"
                    "image/webp" -> "webp"
                    else -> "jpg"
                }
                val file = File(dir, "$id.$ext")
                file.writeBytes(attachment.bytes)
                savedPath = file.absolutePath
            } catch (_: Exception) {
                savedPath = null
            }
        }

        val item = QueuedFeedbackReport(
            id = id,
            description = description,
            metadata = metadata,
            attachmentFileName = if (savedPath != null) attachment?.fileName else null,
            attachmentMimeType = if (savedPath != null) attachment?.mimeType else null,
            attachmentPath = savedPath,
            createdAtMs = nowMs,
        )

        val current = readAll(appCtx).toMutableList()
        current.add(item)
        while (current.size > MAX_QUEUED_REPORTS) {
            val evicted = current.removeAt(0)
            deleteAttachmentFile(evicted.attachmentPath)
        }
        persistAll(appCtx, current)
        return item
    }

    @Synchronized
    fun readAll(context: Context): List<QueuedFeedbackReport> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_QUEUE_JSON, null)
            .orEmpty()
        if (raw.isBlank()) return emptyList()
        return deserializeList(raw)
    }

    @Synchronized
    fun removeById(context: Context, id: String) {
        val appCtx = context.applicationContext
        val current = readAll(appCtx)
        val remaining = mutableListOf<QueuedFeedbackReport>()
        for (entry in current) {
            if (entry.id == id) {
                deleteAttachmentFile(entry.attachmentPath)
            } else {
                remaining.add(entry)
            }
        }
        persistAll(appCtx, remaining)
    }

    /**
     * Attempts to upload all queued offline reports in FIFO order. Stops early on network errors
     * (preserving unsent items) and removes items once uploaded or permanently rejected (`4xx`).
     */
    fun flushPending(
        context: Context,
        submitter: (String, FeedbackMetadata, FeedbackAttachment?) -> FeedbackSubmitResult =
            { desc, meta, att -> FeedbackClient.submitFeedback(desc, meta, att) },
    ): Int {
        val appCtx = context.applicationContext
        val pending = readAll(appCtx)
        var sentCount = 0
        for (entry in pending) {
            val attachment = loadAttachment(entry)
            val result = submitter(entry.description, entry.metadata, attachment)
            when (result) {
                is FeedbackSubmitResult.Success -> {
                    removeById(appCtx, entry.id)
                    sentCount++
                }
                is FeedbackSubmitResult.Error -> {
                    val status = result.httpStatus
                    if (status != null && status in 400..499 && status != 429) {
                        // Drop malformed permanent 4xx errors so they don't block the queue forever
                        removeById(appCtx, entry.id)
                    } else {
                        // Network error, 429 rate-limit, or 5xx -> stop and retry later
                        break
                    }
                }
            }
        }
        return sentCount
    }

    private fun loadAttachment(entry: QueuedFeedbackReport): FeedbackAttachment? {
        val path = entry.attachmentPath ?: return null
        val mime = entry.attachmentMimeType ?: return null
        val name = entry.attachmentFileName ?: "screenshot.jpg"
        return try {
            val file = File(path)
            if (!file.exists()) return null
            val bytes = file.readBytes()
            if (bytes.isEmpty()) return null
            FeedbackAttachment(fileName = name, mimeType = mime, bytes = bytes)
        } catch (_: Exception) {
            null
        }
    }

    private fun deleteAttachmentFile(path: String?) {
        if (path.isNullOrBlank()) return
        try {
            File(path).delete()
        } catch (_: Exception) {
            // Ignore
        }
    }

    private fun persistAll(context: Context, items: List<QueuedFeedbackReport>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUEUE_JSON, serializeList(items))
            .apply()
    }

    internal fun serializeList(items: List<QueuedFeedbackReport>): String {
        return items.joinToString("\n") { item ->
            listOf(
                enc(item.id),
                enc(item.description),
                enc(item.metadata.appVersion),
                enc(item.metadata.branch),
                enc(item.metadata.androidVersion),
                enc(item.metadata.deviceModel),
                if (item.metadata.isShiftActive) "1" else "0",
                enc(item.metadata.currentRoute),
                item.createdAtMs.toString(),
                enc(item.attachmentFileName.orEmpty()),
                enc(item.attachmentMimeType.orEmpty()),
                enc(item.attachmentPath.orEmpty()),
            ).joinToString("|")
        }
    }

    internal fun deserializeList(raw: String): List<QueuedFeedbackReport> {
        if (raw.isBlank()) return emptyList()
        val result = ArrayList<QueuedFeedbackReport>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.split('|')
            if (parts.size < 12) continue
            val id = dec(parts[0]).trim()
            val desc = dec(parts[1]).trim()
            if (id.isEmpty() || desc.isEmpty()) continue
            result.add(
                QueuedFeedbackReport(
                    id = id,
                    description = desc,
                    metadata = FeedbackMetadata(
                        appVersion = dec(parts[2]).ifBlank { "1.3.0 (17)" },
                        branch = dec(parts[3]).ifBlank { "feat/v1.3-auto-capture" },
                        androidVersion = dec(parts[4]).ifBlank { "unknown" },
                        deviceModel = dec(parts[5]).ifBlank { "Android Device" },
                        isShiftActive = parts[6] == "1",
                        currentRoute = dec(parts[7]).ifBlank { "android/FloatingOverlay" },
                    ),
                    createdAtMs = parts[8].toLongOrNull() ?: 0L,
                    attachmentFileName = dec(parts[9]).ifBlank { null },
                    attachmentMimeType = dec(parts[10]).ifBlank { null },
                    attachmentPath = dec(parts[11]).ifBlank { null },
                ),
            )
        }
        return result
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun dec(value: String): String =
        try {
            URLDecoder.decode(value, "UTF-8")
        } catch (_: Exception) {
            ""
        }
}
