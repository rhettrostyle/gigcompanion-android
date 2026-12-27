package app.thegigcompanion.capture

import android.content.Context
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import app.thegigcompanion.android.auto.CarTtsFormatter
import app.thegigcompanion.android.auto.CarTtsManager
import app.thegigcompanion.android.location.ShiftStateStore

/**
 * Remembers recently spoken offers so countdown redraws, a second capture source (screen plus
 * notification), or switching between two gig apps never repeat the same offer.
 *
 * Keyed by app + payout because miles and minutes can fill in a moment after the first read.
 */
class OfferSpeechDeduper(private val quietMs: Long = DEFAULT_QUIET_MS) {
    private val lastSeenAtMs = mutableMapOf<String, Long>()

    @Synchronized
    fun shouldAnnounce(offer: OfferSnapshot, nowMs: Long): Boolean {
        val payout = offer.payoutUsd ?: return false
        lastSeenAtMs.values.removeAll { nowMs - it >= quietMs }
        // Refresh on every sighting: an offer stays quiet for as long as it is on screen
        return lastSeenAtMs.put("${offer.platform.wireKey}|$payout", nowMs) == null
    }

    companion object {
        const val DEFAULT_QUIET_MS = 45_000L
    }
}

/** Reads each newly captured offer aloud once. Speaks pay, miles, and grade only, never customer details. */
object CapturedOfferAnnouncer {
    private val deduper = OfferSpeechDeduper()

    fun announce(
        context: Context,
        offer: OfferSnapshot,
        evaluation: OfferEvaluation,
        isShiftActive: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!isShiftActive) return false
        if (!deduper.shouldAnnounce(offer, nowMs)) return false
        if (!ShiftStateStore.isOfferTtsEnabled(context)) return false
        if (isOnPhoneCall(context)) return false
        return CarTtsManager.speak(
            context = context,
            text = CarTtsFormatter.formatCapturedOffer(
                platformName = offer.platform.displayName,
                payoutUsd = evaluation.payoutUsd,
                miles = evaluation.miles,
                netPerHourUsd = evaluation.netPerHourUsd,
                gradeLetter = evaluation.gradeLetter,
            ),
            // Wait for a gate code or pin note that is already being read
            queueMode = TextToSpeech.QUEUE_ADD,
            isOffer = true,
        )
    }

    private fun isOnPhoneCall(context: Context): Boolean {
        val audio = context.getSystemService(AudioManager::class.java) ?: return false
        return audio.mode != AudioManager.MODE_NORMAL
    }
}
