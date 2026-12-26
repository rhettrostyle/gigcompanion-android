package app.thegigcompanion.android.auto

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.thegigcompanion.android.data.PinContentFilter
import app.thegigcompanion.android.location.ShiftStateStore
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Hands-free car-speaker Text-to-Speech engine with navigation guidance audio attributes
 * and transient ducking audio focus (`AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`).
 *
 * Automatically ducks music/podcasts while speaking offer verdicts or arrival gate notes,
 * then releases audio focus cleanly via [UtteranceProgressListener] when finished.
 */
object CarTtsManager {

    private val lock = Any()
    private var appContext: Context? = null
    private var tts: TextToSpeech? = null
    private var isInitialized = false
    private var isInitializing = false
    private var activeFocusRequest: AudioFocusRequest? = null
    private val pendingQueue = ArrayDeque<Pair<String, Int>>()
    private val activeUtterances = AtomicInteger(0)

    private val guidanceAudioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (isInitialized || isInitializing) return
            val ctx = context.applicationContext
            appContext = ctx
            isInitializing = true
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
                pendingQueue.addLast(cleanText to queueMode)
                if (!isInitializing) {
                    init(context)
                }
                return true
            }
            return speakNowLocked(cleanText, queueMode)
        }
    }

    fun stop() {
        synchronized(lock) {
            pendingQueue.clear()
            activeUtterances.set(0)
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
            activeUtterances.set(0)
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
            val (nextText, mode) = pendingQueue.removeFirst()
            speakNowLocked(nextText, mode)
        }
    }

    private fun speakNowLocked(text: String, queueMode: Int): Boolean {
        val engine = tts ?: return false
        requestDuckingAudioFocusLocked()
        if (queueMode == TextToSpeech.QUEUE_FLUSH) {
            activeUtterances.set(0)
        }
        val utteranceId = "gc_tts_${UUID.randomUUID().toString().take(8)}"
        activeUtterances.incrementAndGet()
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        val result = try {
            engine.speak(text, queueMode, params, utteranceId)
        } catch (_: Exception) {
            TextToSpeech.ERROR
        }
        if (result != TextToSpeech.SUCCESS) {
            decrementAndReleaseFocusIfIdleLocked()
            return false
        }
        return true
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

    private fun decrementAndReleaseFocusIfIdleLocked() {
        val remaining = activeUtterances.decrementAndGet()
        if (remaining <= 0) {
            activeUtterances.set(0)
            abandonAudioFocusLocked()
        }
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            // Audio focus already requested before speak()
        }

        override fun onDone(utteranceId: String?) {
            synchronized(lock) {
                decrementAndReleaseFocusIfIdleLocked()
            }
        }

        @Deprecated("Deprecated in Android SDK, retained for compatibility")
        override fun onError(utteranceId: String?) {
            synchronized(lock) {
                decrementAndReleaseFocusIfIdleLocked()
            }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            synchronized(lock) {
                decrementAndReleaseFocusIfIdleLocked()
            }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            synchronized(lock) {
                decrementAndReleaseFocusIfIdleLocked()
            }
        }
    }
}
