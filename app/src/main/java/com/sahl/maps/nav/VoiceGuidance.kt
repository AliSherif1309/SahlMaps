package com.sahl.maps.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Bilingual Arabic & English TTS with Android AudioFocus transient ducking
 * (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) so music/Quran audio gently lowers during prompts.
 * Routes audio on USAGE_ASSISTANCE_NAVIGATION_GUIDANCE so Android Auto uses the dedicated
 * navigation voice bus even when the car radio/FM source is active.
 */
class VoiceGuidance(context: Context) : TextToSpeech.OnInitListener {

    enum class Priority(val level: Int) {
        LOW(0),
        NORMAL(1),
        HIGH(2),
        CRITICAL(3)
    }

    private val appContext = context.applicationContext
    private val audioManager = runCatching {
        appContext.getSystemService(AudioManager::class.java)
    }.getOrNull()
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var shutdownCalled = false
    @Volatile private var configuredLangTag: String? = null
    @Volatile private var activeUtteranceId: String? = null
    @Volatile private var activePriority: Priority = Priority.LOW
    @Volatile private var pendingUtterance: Pair<String, Priority>? = null
    private var utteranceSeq = 0L

    private val navAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            runCatching { tts?.stop() }
            activeUtteranceId = null
            activePriority = Priority.LOW
        }
    }

    private val focusRequest: AudioFocusRequest? = runCatching {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(navAudioAttributes)
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
    }.getOrNull()

    init {
        tts = runCatching { TextToSpeech(appContext, this) }.getOrNull()
    }

    override fun onInit(status: Int) {
        if (shutdownCalled) return
        if (status == TextToSpeech.SUCCESS) {
            runCatching {
                tts?.setAudioAttributes(navAudioAttributes)
                configureLocale(isArabic = Locale.getDefault().language.equals("ar", ignoreCase = true))
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit

                    override fun onDone(utteranceId: String?) {
                        onUtteranceEnded(utteranceId)
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        onUtteranceEnded(utteranceId)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        onUtteranceEnded(utteranceId)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        onUtteranceEnded(utteranceId)
                    }
                })
                ready = true
                val pending = pendingUtterance
                pendingUtterance = null
                if (pending != null) {
                    speak(pending.first, priority = pending.second)
                }
            }.onFailure {
                ready = false
            }
        } else {
            ready = false
        }
    }

    private fun onUtteranceEnded(utteranceId: String?) {
        if (utteranceId == null || utteranceId == activeUtteranceId) {
            activeUtteranceId = null
            activePriority = Priority.LOW
            abandonFocusSafely()
        }
    }

    private fun abandonFocusSafely() {
        runCatching {
            focusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
        }
    }

    private fun configureLocale(isArabic: Boolean) {
        val targetTag = if (isArabic) "ar" else "en-US"
        if (configuredLangTag == targetTag) return
        runCatching {
            val engine = tts ?: return@runCatching
            val candidates = if (isArabic) {
                listOf(Locale("ar", "SA"), Locale("ar", "EG"), Locale("ar"))
            } else {
                listOf(Locale.US, Locale.ENGLISH)
            }
            for (loc in candidates) {
                val res = engine.setLanguage(loc)
                if (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED) {
                    configuredLangTag = targetTag
                    return@runCatching
                }
            }
            configuredLangTag = targetTag
        }
    }

    fun speak(
        text: String,
        isArabic: Boolean = Locale.getDefault().language.equals("ar", ignoreCase = true),
        priority: Priority = Priority.NORMAL
    ) {
        if (shutdownCalled || text.isBlank()) return
        if (!ready) {
            pendingUtterance = text to priority
            return
        }
        runCatching {
            val engine = tts ?: return@runCatching
            val maxLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }
                .getOrDefault(4000)
                .coerceAtLeast(200)
            val bounded = if (text.length > maxLen) text.take(maxLen) else text
            val isSpeakingNow = activeUtteranceId != null && runCatching { engine.isSpeaking }.getOrDefault(false)
            val queueMode = if (isSpeakingNow && priority.level < activePriority.level) {
                // Never let a lower-priority alert cut off an active higher-priority turn instruction
                if (priority == Priority.LOW) return@runCatching
                TextToSpeech.QUEUE_ADD
            } else {
                TextToSpeech.QUEUE_FLUSH
            }

            configureLocale(isArabic)
            val req = focusRequest
            val am = audioManager
            if (req != null && am != null) {
                val granted = runCatching { am.requestAudioFocus(req) }
                    .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                if (granted == AudioManager.AUDIOFOCUS_REQUEST_FAILED) {
                    return@runCatching
                }
            }
            val uttId = "sahl_nav_${++utteranceSeq}"
            activeUtteranceId = uttId
            if (queueMode == TextToSpeech.QUEUE_FLUSH || priority.level >= activePriority.level) {
                activePriority = priority
            }
            engine.speak(bounded, queueMode, null, uttId)
        }
    }

    fun shutdown() {
        shutdownCalled = true
        ready = false
        pendingUtterance = null
        activeUtteranceId = null
        activePriority = Priority.LOW
        abandonFocusSafely()
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
    }

    companion object {
        /**
         * Appends a crisp localized arrival side cue ("on your right" / "على يمينك")
         * to an arrival prompt or banner instruction without duplicating an existing cue.
         */
        fun appendArrivalSideCue(basePrompt: String, sideCue: String?, isArabic: Boolean): String {
            val trimmedBase = basePrompt.trim()
            val trimmedCue = sideCue?.trim().orEmpty()
            if (trimmedCue.isEmpty()) return trimmedBase
            if (trimmedBase.isEmpty()) return trimmedCue
            if (trimmedBase.contains(trimmedCue, ignoreCase = true)) return trimmedBase
            val sep = if (isArabic) "، " else ", "
            return "$trimmedBase$sep$trimmedCue"
        }
    }
}
