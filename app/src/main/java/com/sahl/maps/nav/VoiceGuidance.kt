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
 */
class VoiceGuidance(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val audioManager = runCatching {
        appContext.getSystemService(AudioManager::class.java)
    }.getOrNull()
    private var tts: TextToSpeech? = null
    @Volatile private var ready = false

    private val focusRequest: AudioFocusRequest? = runCatching {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { }
            .build()
    }.getOrNull()

    init {
        tts = runCatching { TextToSpeech(appContext, this) }.getOrNull()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            runCatching {
                configureLocale()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) = Unit
                    override fun onDone(utteranceId: String?) {
                        abandonFocusSafely()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        abandonFocusSafely()
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        abandonFocusSafely()
                    }
                })
                ready = true
            }.onFailure {
                ready = false
            }
        } else {
            ready = false
        }
    }

    private fun abandonFocusSafely() {
        runCatching {
            focusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
        }
    }

    private fun configureLocale() {
        runCatching {
            val locale = Locale.getDefault()
            val target = if (locale.language.equals("ar", ignoreCase = true)) Locale("ar") else Locale.US
            tts?.language = target
        }
    }

    fun speak(text: String) {
        if (!ready || text.isBlank()) return
        runCatching {
            val maxLen = runCatching { TextToSpeech.getMaxSpeechInputLength() }
                .getOrDefault(4000)
                .coerceAtLeast(200)
            val bounded = if (text.length > maxLen) text.take(maxLen) else text
            configureLocale()
            runCatching {
                focusRequest?.let { audioManager?.requestAudioFocus(it) }
            }
            tts?.speak(bounded, TextToSpeech.QUEUE_FLUSH, null, "sahl_nav_${System.currentTimeMillis()}")
        }
    }

    fun shutdown() {
        ready = false
        abandonFocusSafely()
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
    }
}
