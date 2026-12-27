package app.thegigcompanion.android.twa

/** What to do when Chrome has not taken over from the blank launcher screen in time. */
enum class TwaLaunchRecovery {
    /** Start again with a clean launcher and a new Chrome connection. */
    RETRY,

    /** Skip the full-screen handshake and open the page in a normal Chrome tab. */
    BROWSER_TAB;

    companion object {
        const val LAUNCH_TIMEOUT_MS = 4_000L

        fun afterTimeout(attempt: Int): TwaLaunchRecovery = if (attempt < 1) RETRY else BROWSER_TAB
    }
}
