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
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private var tts: TextToSpeech? = null
    private var ready = false

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setOnAudioFocusChangeListener { }
        .build()

    init {
        tts = TextToSpeech(appContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ready = true
            configureLocale()
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    audioManager?.abandonAudioFocusRequest(focusRequest)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    audioManager?.abandonAudioFocusRequest(focusRequest)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    audioManager?.abandonAudioFocusRequest(focusRequest)
                }
            })
        }
    }

    private fun configureLocale() {
        val locale = Locale.getDefault()
        val target = if (locale.language.equals("ar", ignoreCase = true)) Locale("ar") else Locale.US
        tts?.language = target
    }

    fun speak(text: String) {
        if (!ready || text.isBlank()) return
        configureLocale()
        audioManager?.requestAudioFocus(focusRequest)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sahl_nav_${System.currentTimeMillis()}")
    }

    fun shutdown() {
        audioManager?.abandonAudioFocusRequest(focusRequest)
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }
}
