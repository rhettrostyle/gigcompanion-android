package app.thegigcompanion.android.update

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class BetaReleaseManifest(
    val build: Int,
    val versionName: String,
    val apkUrl: String,
    val releasedAt: String,
    val notes: String,
)

sealed class BetaUpdateStatus {
    data class UpToDate(val currentBuild: Int, val manifest: BetaReleaseManifest) : BetaUpdateStatus()
    data class UpdateAvailable(val currentBuild: Int, val manifest: BetaReleaseManifest) : BetaUpdateStatus()
}

sealed class BetaManifestFetchResult {
    data class Success(val manifest: BetaReleaseManifest) : BetaManifestFetchResult()
    data class Error(val message: String) : BetaManifestFetchResult()
}

sealed class BetaApkDownloadResult {
    data class Success(val apkFile: File) : BetaApkDownloadResult()
    data class Error(val message: String) : BetaApkDownloadResult()
}

/**
 * Beta/sideload-only update checker & APK downloader backed by
 * `https://thegigcompanion.app/api/android/latest-beta`.
 *
 * Strictly gated behind `BuildConfig.ENABLE_BETA_UPDATER` (true only in debug/sideload builds)
 * so Play Store release builds never request `REQUEST_INSTALL_PACKAGES` or self-update.
 */
object BetaUpdateClient {

    const val DEFAULT_MANIFEST_URL = "https://thegigcompanion.app/api/android/latest-beta"
    const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val MAX_APK_BYTES = 120L * 1024L * 1024L

    private val BUILD_INT_REGEX = Regex(""""build"\s*:\s*(\d+)""")

    /**
     * Pure-Kotlin JSON parser for the lightweight 5-field manifest so local JVM unit tests
     * run cleanly without Android `org.json` stubs.
     */
    fun parseManifestJson(rawJson: String): BetaReleaseManifest? {
        val text = rawJson.trim()
        if (text.isEmpty() || !text.startsWith("{")) return null

        val build = BUILD_INT_REGEX.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: return null
        if (build <= 0) return null

        val apkUrl = extractJsonStringField(text, "apkUrl")?.trim().orEmpty()
        if (apkUrl.isEmpty() || (!apkUrl.startsWith("https://") && !apkUrl.startsWith("http://"))) {
            return null
        }

        val versionName = extractJsonStringField(text, "versionName")?.trim().orEmpty()
            .ifEmpty { "Build $build" }
        val releasedAt = extractJsonStringField(text, "releasedAt")?.trim().orEmpty()
        val notes = extractJsonStringField(text, "notes")?.trim().orEmpty()

        return BetaReleaseManifest(
            build = build,
            versionName = versionName,
            apkUrl = apkUrl,
            releasedAt = releasedAt,
            notes = notes,
        )
    }

    internal fun extractJsonStringField(json: String, key: String): String? {
        val keyRegex = Regex(""""${Regex.escape(key)}"\s*:\s*"""")
        val match = keyRegex.find(json) ?: return null
        val sb = StringBuilder()
        var idx = match.range.last + 1
        while (idx < json.length) {
            val ch = json[idx]
            if (ch == '"') {
                return sb.toString()
            }
            if (ch == '\\' && idx + 1 < json.length) {
                idx += 1
                when (val esc = json[idx]) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (idx + 4 < json.length) {
                            val hex = json.substring(idx + 1, idx + 5)
                            val code = hex.toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                idx += 4
                            }
                        }
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(ch)
            }
            idx += 1
        }
        return null
    }

    fun evaluateUpdateStatus(
        manifest: BetaReleaseManifest,
        currentVersionCode: Int,
    ): BetaUpdateStatus {
        return if (manifest.build > currentVersionCode) {
            BetaUpdateStatus.UpdateAvailable(currentVersionCode, manifest)
        } else {
            BetaUpdateStatus.UpToDate(currentVersionCode, manifest)
        }
    }

    /**
     * Maps the manifest's `apkUrl` (typically `https://thegigcompanion.app/download`) to the
     * Worker's direct binary stream (`https://thegigcompanion.app/download/latest.apk`) unless
     * `apkUrl` already points directly to an `.apk` resource.
     */
    fun resolveDirectApkDownloadUrl(apkUrl: String): String {
        val trimmed = apkUrl.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return trimmed
        }
        val path = uri.path.orEmpty()
        if (path.lowercase().endsWith(".apk")) {
            return trimmed
        }
        val base = buildString {
            append(uri.scheme ?: "https")
            append("://")
            append(uri.authority ?: "thegigcompanion.app")
        }
        return "$base/download/latest.apk"
    }

    /**
     * Validates standard ZIP/APK magic bytes (`PK\x03\x04`) so HTML error pages are never handed
     * to the Android package installer.
     */
    fun isValidApkMagicBytes(header: ByteArray, length: Int = header.size): Boolean {
        if (length < 4 || header.size < 4) return false
        return header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
    }

    fun fetchLatestManifest(endpointUrl: String = DEFAULT_MANIFEST_URL): BetaManifestFetchResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = CONNECT_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-GigCompanion-Client", "android-beta-updater")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return BetaManifestFetchResult.Error("Update server returned HTTP $code.")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val manifest = parseManifestJson(body)
                ?: return BetaManifestFetchResult.Error("Could not read update manifest.")
            BetaManifestFetchResult.Success(manifest)
        } catch (_: Exception) {
            BetaManifestFetchResult.Error("Could not reach update server. Check connection and try again.")
        } finally {
            conn?.disconnect()
        }
    }

    fun downloadApkToCache(
        context: Context,
        manifest: BetaReleaseManifest,
        onProgress: (percent: Int) -> Unit = {},
    ): BetaApkDownloadResult {
        val downloadUrl = resolveDirectApkDownloadUrl(manifest.apkUrl)
        val updatesDir = File(context.cacheDir, "beta_updates").apply { mkdirs() }
        // Clean stale cached APKs so app cache stays tiny
        updatesDir.listFiles()?.forEach { existing ->
            if (existing.isFile && existing.name.endsWith(".apk")) {
                existing.delete()
            }
        }
        val targetFile = File(updatesDir, "GigCompanion-b${manifest.build}.apk")
        var conn: HttpURLConnection? = null

        return try {
            conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", APK_MIME_TYPE)
                setRequestProperty("X-GigCompanion-Client", "android-beta-updater")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                return BetaApkDownloadResult.Error("Download failed (HTTP $code).")
            }

            val contentLength = conn.contentLengthLong
            var totalBytes = 0L
            var lastReportedPct = -1
            val magicBuf = ByteArray(4)
            var magicRead = 0

            BufferedInputStream(conn.inputStream).use { input ->
                FileOutputStream(targetFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        if (magicRead < 4) {
                            val toCopy = minOf(4 - magicRead, read)
                            System.arraycopy(buffer, 0, magicBuf, magicRead, toCopy)
                            magicRead += toCopy
                        }
                        totalBytes += read
                        if (totalBytes > MAX_APK_BYTES) {
                            targetFile.delete()
                            return BetaApkDownloadResult.Error("APK exceeded size limit.")
                        }
                        output.write(buffer, 0, read)
                        if (contentLength > 0) {
                            val pct = ((totalBytes * 100L) / contentLength).toInt().coerceIn(0, 100)
                            if (pct != lastReportedPct && (pct == 100 || pct - lastReportedPct >= 5)) {
                                lastReportedPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (totalBytes <= 0L || !isValidApkMagicBytes(magicBuf, magicRead)) {
                targetFile.delete()
                return BetaApkDownloadResult.Error("Downloaded file was not a valid APK.")
            }

            onProgress(100)
            BetaApkDownloadResult.Success(targetFile)
        } catch (_: Exception) {
            targetFile.delete()
            BetaApkDownloadResult.Error("Could not download Build ${manifest.build}. Try opening /download in browser.")
        } finally {
            conn?.disconnect()
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val authority = "${context.packageName}.betaupdate.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
