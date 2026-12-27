package app.thegigcompanion.android.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.android.location.ShiftStateStore
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Hands-free car-speaker Text-to-Speech engine with navigation guidance audio attributes
 * and transient ducking audio focus (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`).
 *
 * Automatically ducks music/podcasts while speaking offer verdicts or arrival gate notes,
 * then releases audio focus cleanly via [UtteranceProgressListener] when finished.
 *
 * Android never lets screen recorders capture navigation guidance. When the driver turns on recordable
 * offers, offer speech (pay, miles, grade) goes to a short-lived cache file that this app plays as
 * media. Notes and gate codes never take that path, so they are never written to a file.
 */
object CarTtsManager {

    private val lock = Any()
    private var appContext: Context? = null
    private var tts: TextToSpeech? = null
    private var isInitialized = false
    private var isInitializing = false
    private var activeFocusRequest: AudioFocusRequest? = null
    private val pendingQueue = ArrayDeque<PendingSpeech>()
    private val activeUtterances = mutableSetOf<String>()

    private data class PendingSpeech(val text: String, val queueMode: Int, val isOffer: Boolean)

    private class OfferClip(val text: String, val file: File, var isReady: Boolean = false)

    private val offerClips = LinkedHashMap<String, OfferClip>()
    private var clipPlayer: MediaPlayer? = null

    private val guidanceAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    private val recordableAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (isInitialized || isInitializing) return
            val ctx = context.applicationContext
            appContext = ctx
            isInitializing = true
            // Left over only if the app was closed in the middle of an offer
            ctx.cacheDir?.listFiles { file -> file.name.startsWith(CLIP_PREFIX) }?.forEach { it.delete() }
            tts = TextToSpeech(ctx) { status ->
                synchronized(lock) {
                    isInitializing = false
                    if (status == TextToSpeech.SUCCESS) {
                        val engine = tts
                        engine?.language = Locale.US
                        engine?.setAudioAttributes(guidanceAudioAttributes)
                        engine?.setOnUtteranceProgressListener(progressListener)
                        isInitialized = true
                        flushPendingLocked()
                    } else {
                        isInitialized = false
                        pendingQueue.clear()
                        abandonAudioFocusLocked()
                    }
                }
            }
        }
    }

    /**
     * Speaks [text] aloud over the navigation guidance channel when `tts_enabled` is true.
     * Pass [ignoreUserToggle] = true only if explicitly forcing a manual audio check.
     */
    fun speak(
        context: Context,
        text: String,
        queueMode: Int = TextToSpeech.QUEUE_FLUSH,
        ignoreUserToggle: Boolean = false,
        isOffer: Boolean = false,
    ): Boolean {
        val cleanText = CarTtsFormatter.cleanSpokenText(text)
        if (cleanText.isEmpty()) return false
        if (PinContentFilter.containsProfanityOrAbuse(cleanText)) return false
        if (!CarTtsFormatter.shouldSpeak(ShiftStateStore.isTtsEnabled(context), ignoreUserToggle)) {
            return false
        }

        synchronized(lock) {
            appContext = context.applicationContext
            if (!isInitialized) {
                if (queueMode == TextToSpeech.QUEUE_FLUSH) {
                    pendingQueue.clear()
                }
                pendingQueue.addLast(PendingSpeech(cleanText, queueMode, isOffer))
                if (!isInitializing) {
                    init(context)
                }
                return true
            }
            return speakNowLocked(cleanText, queueMode, isOffer)
        }
    }

    fun stop() {
        synchronized(lock) {
            pendingQueue.clear()
            activeUtterances.clear()
            dropOfferClipsLocked()
            try {
                tts?.stop()
            } catch (_: Exception) {
                // Ignore engine stop errors
            }
            abandonAudioFocusLocked()
        }
    }

    fun shutdown() {
        synchronized(lock) {
            pendingQueue.clear()
            activeUtterances.clear()
            dropOfferClipsLocked()
            try {
                tts?.stop()
                tts?.shutdown()
            } catch (_: Exception) {
                // Ignore engine shutdown errors
            }
            tts = null
            isInitialized = false
            isInitializing = false
            abandonAudioFocusLocked()
        }
    }

    private fun flushPendingLocked() {
        while (pendingQueue.isNotEmpty()) {
            val next = pendingQueue.removeFirst()
            speakNowLocked(next.text, next.queueMode, next.isOffer)
        }
    }

    private fun speakNowLocked(text: String, queueMode: Int, isOffer: Boolean): Boolean {
        val engine = tts ?: return false
        if (queueMode == TextToSpeech.QUEUE_FLUSH) {
            activeUtterances.clear()
            dropOfferClipsLocked()
        }
        if (isOffer && startOfferClipLocked(engine, text, queueMode)) return true

        requestDuckingAudioFocusLocked()
        val utteranceId = "gc_tts_${UUID.randomUUID().toString().take(8)}"
        activeUtterances.add(utteranceId)
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        val result = try {
            engine.speak(text, queueMode, params, utteranceId)
        } catch (_: Exception) {
            TextToSpeech.ERROR
        }
        if (result != TextToSpeech.SUCCESS) {
            finishUtteranceLocked(utteranceId)
            return false
        }
        return true
    }

    /** False means the caller should speak the offer the normal way. */
    private fun startOfferClipLocked(engine: TextToSpeech, text: String, queueMode: Int): Boolean {
        val ctx = appContext ?: return false
        if (!ShiftStateStore.isRecordableOfferTtsEnabled(ctx)) return false
        val id = "$CLIP_PREFIX${UUID.randomUUID().toString().take(8)}"
        val file = File(ctx.cacheDir, "$id.wav")
        offerClips[id] = OfferClip(text, file)
        val started = try {
            if (queueMode == TextToSpeech.QUEUE_FLUSH) engine.stop()
            engine.synthesizeToFile(text, Bundle(), file, id) == TextToSpeech.SUCCESS
        } catch (_: Exception) {
            false
        }
        if (!started) removeClipLocked(id)
        return started
    }

    /** Plays the next finished clip once nothing else is being said. */
    private fun playNextClipLocked() {
        if (clipPlayer != null || activeUtterances.isNotEmpty()) return
        val (id, clip) = offerClips.entries.firstOrNull { it.value.isReady } ?: return
        requestDuckingAudioFocusLocked()
        val player = MediaPlayer()
        clipPlayer = player
        try {
            player.setAudioAttributes(recordableAudioAttributes)
            player.setDataSource(clip.file.path)
            player.setOnCompletionListener { onClipEnded(id, failed = false) }
            player.setOnErrorListener { _, _, _ ->
                onClipEnded(id, failed = true)
                true
            }
            player.prepare()
            player.start()
        } catch (_: Exception) {
            onClipEnded(id, failed = true)
        }
    }

    /** A clip that cannot play is spoken the normal way, so the driver never misses an offer. */
    private fun onClipEnded(id: String, failed: Boolean) {
        synchronized(lock) {
            val clip = offerClips[id] ?: return
            if (clip.isReady) releaseClipPlayerLocked()
            removeClipLocked(id)
            if (failed) speakNowLocked(clip.text, TextToSpeech.QUEUE_ADD, isOffer = false)
            continueOrReleaseFocusLocked()
        }
    }

    private fun removeClipLocked(id: String) {
        offerClips.remove(id)?.file?.delete()
    }

    private fun releaseClipPlayerLocked() {
        val player = clipPlayer ?: return
        clipPlayer = null
        try {
            player.release()
        } catch (_: Exception) {
            // Already released
        }
    }

    private fun dropOfferClipsLocked() {
        releaseClipPlayerLocked()
        offerClips.keys.toList().forEach { removeClipLocked(it) }
    }

    private fun requestDuckingAudioFocusLocked() {
        val ctx = appContext ?: return
        val audioManager = ctx.getSystemService(AudioManager::class.java) ?: return
        val request = activeFocusRequest ?: AudioFocusRequest.Builder(
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
        )
            .setAudioAttributes(guidanceAudioAttributes)
            .setWillPauseWhenDucked(false)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { /* Transient navigation guidance */ }
            .build()
            .also { activeFocusRequest = it }

        try {
            audioManager.requestAudioFocus(request)
        } catch (_: Exception) {
            // Best-effort focus request
        }
    }

    private fun abandonAudioFocusLocked() {
        val ctx = appContext ?: return
        val request = activeFocusRequest ?: return
        val audioManager = ctx.getSystemService(AudioManager::class.java) ?: return
        try {
            audioManager.abandonAudioFocusRequest(request)
        } catch (_: Exception) {
            // Ignore audio focus release errors
        }
    }

    private fun finishUtteranceLocked(utteranceId: String?) {
        if (activeUtterances.remove(utteranceId)) continueOrReleaseFocusLocked()
    }

    private fun continueOrReleaseFocusLocked() {
        playNextClipLocked()
        if (activeUtterances.isEmpty() && clipPlayer == null) abandonAudioFocusLocked()
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            // Audio focus already requested before speak()
        }

        override fun onDone(utteranceId: String?) {
            synchronized(lock) {
                val clip = offerClips[utteranceId]
                if (clip != null) {
                    clip.isReady = true
                    playNextClipLocked()
                } else {
                    finishUtteranceLocked(utteranceId)
                }
            }
        }

        @Deprecated("Deprecated in Android SDK, retained for compatibility")
        override fun onError(utteranceId: String?) = onFailed(utteranceId)

        override fun onError(utteranceId: String?, errorCode: Int) = onFailed(utteranceId)

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            synchronized(lock) {
                if (utteranceId != null) removeClipLocked(utteranceId)
                finishUtteranceLocked(utteranceId)
            }
        }

        private fun onFailed(utteranceId: String?) {
            synchronized(lock) {
                if (utteranceId in offerClips) {
                    onClipEnded(utteranceId.orEmpty(), failed = true)
                } else {
                    finishUtteranceLocked(utteranceId)
                }
            }
        }
    }

    private const val CLIP_PREFIX = "gc_offer_clip_"
}
