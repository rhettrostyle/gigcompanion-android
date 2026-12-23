package app.thegigcompanion.capture

/**
 * Pure debouncer for rapid `TYPE_WINDOW_CONTENT_CHANGED` / `TYPE_VIEW_TEXT_CHANGED`
 * accessibility bursts (such as DoorDash's 1-second offer countdown ticks) while letting
 * structural window transitions (`TYPE_WINDOW_STATE_CHANGED`, `TYPE_WINDOWS_CHANGED`) pass
 * immediately so screen switches stay responsive.
 */
class AccessibilityEventDebouncer(
    private val debounceWindowMs: Long = DEFAULT_DEBOUNCE_MS,
) {
    private val lastProcessedContentAtByPackage = LinkedHashMap<String, Long>()

    /**
     * Returns `true` if the event should be processed now, or `false` if it should be dropped
     * as a rapid duplicate content-change tick within [debounceWindowMs].
     */
    fun shouldProcess(
        packageName: String,
        isContentChangeBurstEvent: Boolean,
        nowMs: Long,
    ): Boolean {
        if (!isContentChangeBurstEvent) {
            lastProcessedContentAtByPackage[packageName] = nowMs
            return true
        }
        val last = lastProcessedContentAtByPackage[packageName]
        if (last != null && (nowMs - last) < debounceWindowMs) {
            return false
        }
        lastProcessedContentAtByPackage[packageName] = nowMs
        return true
    }

    fun reset() {
        lastProcessedContentAtByPackage.clear()
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 300L
    }
}
