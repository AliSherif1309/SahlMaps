package com.sahl.maps.nav

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

class VoiceGuidance(context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var ready = false

    init {
        tts = TextToSpeech(context.applicationContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ready = true
            configureLocale()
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
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sahl_nav_${System.currentTimeMillis()}")
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        ready = false
    }
}
