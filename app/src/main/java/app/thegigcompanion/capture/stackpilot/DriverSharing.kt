package app.thegigcompanion.capture.stackpilot

import app.thegigcompanion.android.BuildConfig
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** How much drivers share. Set by `DRIVER_SHARING_STAGE` in `app/build.gradle.kts`. */
object DriverSharing {
    /** Beta: only the driver's own waits and notes. Nothing is sent or looked up. */
    const val PERSONAL = 1
    /** From the launch event: waits from 3 or more drivers at any time of day, and shared delivery notes. */
    const val SHARED = 2
    /** Once there is enough data: waits for this weekday, around this hour. */
    const val BY_TIME = 3

    val stage: Int get() = BuildConfig.DRIVER_SHARING_STAGE
    val isOn: Boolean get() = stage >= SHARED

    /** [status] is null when there was no answer, such as no signal. */
    data class Reply(val status: Int?, val body: String?)

    fun post(url: String, body: JSONObject): Reply {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 5_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val status = conn.responseCode
            Reply(status, if (status == 200) conn.inputStream.bufferedReader().use { it.readText() } else null)
        } catch (_: java.io.IOException) {
            Reply(null, null)
        } finally {
            conn?.disconnect()
        }
    }
}
