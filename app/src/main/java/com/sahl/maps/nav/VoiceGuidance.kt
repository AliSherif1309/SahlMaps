package com.sahl.maps.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Bilingual Arabic & English TTS with Android AudioFocus transient ducking
 * (AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) so music/Quran audio gently lowers during prompts.
 * Routes audio on USAGE_ASSISTANCE_NAVIGATION_GUIDANCE so Android Auto uses the dedicated
 * navigation voice bus even when the car radio/FM source is active.
 */
class VoiceGuidance : TextToSpeech.OnInitListener {

    enum class Priority(val level: Int) {
        LOW(0),
        NORMAL(1),
        HIGH(2),
        CRITICAL(3)
    }

    internal interface TtsBackend {
        fun setAudioAttributes(attrs: AudioAttributes)
        fun setLanguage(locale: Locale): Int
        fun setOnUtteranceProgressListener(listener: UtteranceProgressListener)
        fun isSpeaking(): Boolean
        fun playSilentUtterance(durationInMs: Long, queueMode: Int, utteranceId: String): Int
        fun speak(text: CharSequence, queueMode: Int, utteranceId: String): Int
        fun stop(): Int
        fun shutdown()
        fun maxSpeechInputLength(): Int
    }

    internal interface AudioFocusBackend {
        fun requestFocus(listener: AudioManager.OnAudioFocusChangeListener): Int
        fun abandonFocus()
    }

    internal interface WatchdogScheduler {
        fun schedule(delayMs: Long, action: Runnable): Runnable
        fun cancel(token: Runnable)
    }

    private data class PendingUtterance(
        val text: String,
        val isArabic: Boolean,
        val priority: Priority
    )

    private val stateLock = Any()
    private val navAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            handleAudioFocusLoss()
        }
    }

    private val focusBackend: AudioFocusBackend?
    private val watchdogScheduler: WatchdogScheduler
    private var tts: TtsBackend? = null

    private var ready = false
    private var shutdownCalled = false
    private var configuredLangTag: String? = null
    private var activeUtteranceId: String? = null
    private var activePriority: Priority = Priority.LOW
    private val inFlightQueue = ArrayDeque<Pair<String, Priority>>()
    private var isSpeakingInFlight = false
    private var hasAudioFocus = false
    private var pendingUtterance: PendingUtterance? = null
    private var utteranceSeq = 0L
    private var watchdogToken: Runnable? = null
    private var focusReleaseToken: Runnable? = null
    private var lastQueuedText: String? = null
    private var lastQueuedAtMs: Long = 0L

    constructor(context: Context) {
        val appContext = context.applicationContext
        val audioManager = runCatching {
            appContext.getSystemService(AudioManager::class.java)
        }.getOrNull()
        focusBackend = audioManager?.let { AndroidAudioFocusBackend(it, navAudioAttributes) }
        watchdogScheduler = MainHandlerWatchdogScheduler()
        tts = runCatching {
            AndroidTtsBackend(TextToSpeech(appContext, this))
        }.getOrNull()
    }

    internal constructor(
        ttsBackend: TtsBackend?,
        audioFocusBackend: AudioFocusBackend?,
        watchdogScheduler: WatchdogScheduler
    ) {
        this.focusBackend = audioFocusBackend
        this.watchdogScheduler = watchdogScheduler
        this.tts = ttsBackend
    }

    override fun onInit(status: Int) {
        val pendingToSpeak: PendingUtterance? = synchronized(stateLock) {
            if (shutdownCalled) return
            if (status != TextToSpeech.SUCCESS) {
                ready = false
                return
            }
            val engine = tts
            if (engine == null) {
                ready = false
                return
            }
            val initOk = runCatching {
                engine.setAudioAttributes(navAudioAttributes)
                configureLocaleLocked(engine, isArabic = Locale.getDefault().language.equals("ar", ignoreCase = true))
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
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
            }.isSuccess
            if (!initOk) {
                ready = false
                return
            }
            ready = true
            val pending = pendingUtterance
            pendingUtterance = null
            pending
        }
        if (pendingToSpeak != null) {
            speak(
                text = pendingToSpeak.text,
                isArabic = pendingToSpeak.isArabic,
                priority = pendingToSpeak.priority
            )
        }
    }

    fun isReady(): Boolean = synchronized(stateLock) {
        ready && !shutdownCalled && tts != null
    }

    private fun handleAudioFocusLoss() {
        synchronized(stateLock) {
            cancelWatchdogLocked()
            cancelFocusReleaseLocked()
            pendingUtterance = null
            inFlightQueue.clear()
            activeUtteranceId = null
            activePriority = Priority.LOW
            isSpeakingInFlight = false
            runCatching { tts?.stop() }
            abandonFocusSafelyLocked(force = true)
        }
    }

    internal fun onUtteranceEnded(utteranceId: String?) {
        synchronized(stateLock) {
            if (inFlightQueue.isEmpty() && activeUtteranceId == null) return
            if (utteranceId == null) {
                inFlightQueue.clear()
            } else {
                val idx = inFlightQueue.indexOfFirst { it.first == utteranceId }
                if (idx >= 0) {
                    inFlightQueue.removeAt(idx)
                } else if (utteranceId != activeUtteranceId) {
                    return
                }
            }
            if (inFlightQueue.isEmpty()) {
                activeUtteranceId = null
                activePriority = Priority.LOW
                isSpeakingInFlight = false
                cancelWatchdogLocked()
                scheduleFocusReleaseLocked()
            } else {
                activeUtteranceId = inFlightQueue.last().first
                activePriority = inFlightQueue.maxOf { it.second }
                isSpeakingInFlight = true
            }
        }
    }

    private fun cancelFocusReleaseLocked() {
        val token = focusReleaseToken ?: return
        focusReleaseToken = null
        runCatching { watchdogScheduler.cancel(token) }
    }

    private fun scheduleFocusReleaseLocked() {
        cancelFocusReleaseLocked()
        if (!hasAudioFocus) return
        val action = Runnable {
            synchronized(stateLock) {
                focusReleaseToken = null
                if (inFlightQueue.isEmpty() && !isSpeakingInFlight) {
                    abandonFocusSafelyLocked()
                }
            }
        }
        focusReleaseToken = runCatching {
            watchdogScheduler.schedule(BT_TAIL_RELEASE_MS, action)
        }.getOrNull()
        if (focusReleaseToken == null) {
            abandonFocusSafelyLocked()
        }
    }

    private fun abandonFocusSafelyLocked(force: Boolean = false) {
        if (!hasAudioFocus && !force) return
        hasAudioFocus = false
        runCatching {
            focusBackend?.abandonFocus()
        }
    }

    private fun cancelWatchdogLocked() {
        val token = watchdogToken ?: return
        watchdogToken = null
        runCatching { watchdogScheduler.cancel(token) }
    }

    private fun scheduleWatchdogLocked(uttId: String, textLength: Int, extraDelayMs: Long = 0L) {
        cancelWatchdogLocked()
        val delayMs = computeWatchdogTimeoutMs(textLength, extraDelayMs)
        val action = Runnable {
            synchronized(stateLock) {
                if (activeUtteranceId == uttId) {
                    inFlightQueue.clear()
                    activeUtteranceId = null
                    activePriority = Priority.LOW
                    isSpeakingInFlight = false
                    watchdogToken = null
                    cancelFocusReleaseLocked()
                    runCatching { tts?.stop() }
                    abandonFocusSafelyLocked(force = true)
                }
            }
        }
        watchdogToken = runCatching { watchdogScheduler.schedule(delayMs, action) }.getOrNull()
    }

    private fun configureLocaleLocked(engine: TtsBackend, isArabic: Boolean) {
        val targetTag = if (isArabic) "ar" else "en-US"
        if (configuredLangTag == targetTag) return
        val candidates = if (isArabic) {
            listOf(Locale("ar", "SA"), Locale("ar", "EG"), Locale("ar"))
        } else {
            listOf(Locale.US, Locale.ENGLISH)
        }
        for (loc in candidates) {
            val res = runCatching { engine.setLanguage(loc) }
                .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (res >= TextToSpeech.LANG_AVAILABLE &&
                res != TextToSpeech.LANG_MISSING_DATA &&
                res != TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                configuredLangTag = targetTag
                return
            }
        }
        // Only cache configuredLangTag when setLanguage actually succeeds.
        configuredLangTag = null
    }

    fun speak(
        text: String,
        isArabic: Boolean = Locale.getDefault().language.equals("ar", ignoreCase = true),
        priority: Priority = Priority.NORMAL
    ) {
        if (text.isBlank()) return
        synchronized(stateLock) {
            if (shutdownCalled) return
            if (!ready) {
                val existing = pendingUtterance
                if (existing == null || priority.level >= existing.priority.level) {
                    pendingUtterance = PendingUtterance(text, isArabic, priority)
                }
                return
            }
            val engine = tts ?: return
            val maxLen = runCatching { engine.maxSpeechInputLength() }
                .getOrDefault(4000)
                .coerceAtLeast(200)
            val bounded = if (text.length > maxLen) text.take(maxLen) else text

            val nowMs = System.nanoTime() / 1_000_000L
            val normalizedText = text.trim()
            if (normalizedText == lastQueuedText && (nowMs - lastQueuedAtMs) in 0L..DUPLICATE_SUPPRESS_WINDOW_MS) {
                return
            }

            val engineSpeaking = runCatching { engine.isSpeaking() }.getOrDefault(false)
            val isSpeakingNow = isSpeakingInFlight || (activeUtteranceId != null && engineSpeaking)

            val queueMode = if (isSpeakingNow) {
                if (priority == Priority.LOW && activePriority.level > Priority.LOW.level) {
                    return
                }
                if (priority.level <= activePriority.level) {
                    // Cap queued NORMAL extras behind active speech so alerts never pile up.
                    if (priority == Priority.NORMAL) {
                        val queuedNormalCount = inFlightQueue.count { it.second == Priority.NORMAL }
                        if (queuedNormalCount >= MAX_QUEUED_NORMAL_EXTRAS) return
                    }
                    // Never flush equal- or higher-priority active/in-flight alerts; queue cleanly.
                    TextToSpeech.QUEUE_ADD
                } else {
                    TextToSpeech.QUEUE_FLUSH
                }
            } else {
                TextToSpeech.QUEUE_FLUSH
            }

            cancelFocusReleaseLocked()
            val requestedFreshFocus = !hasAudioFocus
            val fb = focusBackend
            if (fb != null && requestedFreshFocus) {
                val granted = runCatching { fb.requestFocus(focusChangeListener) }
                    .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                if (granted == AudioManager.AUDIOFOCUS_REQUEST_FAILED ||
                    granted == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
                ) {
                    return
                }
                hasAudioFocus = true
            }

            configureLocaleLocked(engine, isArabic)

            val seq = ++utteranceSeq
            val uttId = "sahl_nav_$seq"
            val speakResult = runCatching {
                if (queueMode == TextToSpeech.QUEUE_FLUSH && !isSpeakingNow) {
                    // Short silent preamble lets Bluetooth HFP/A2DP and Android Auto duck media
                    // smoothly before the first syllable ("In..." / "بعد...") is spoken.
                    val preambleId = "sahl_preamble_$seq"
                    val preambleResult = runCatching {
                        engine.playSilentUtterance(
                            BT_PREAMBLE_SILENCE_MS,
                            TextToSpeech.QUEUE_FLUSH,
                            preambleId
                        )
                    }.getOrDefault(TextToSpeech.ERROR)
                    val speakQueueMode = if (preambleResult == TextToSpeech.SUCCESS) {
                        TextToSpeech.QUEUE_ADD
                    } else {
                        TextToSpeech.QUEUE_FLUSH
                    }
                    engine.speak(bounded, speakQueueMode, uttId)
                } else {
                    engine.speak(bounded, queueMode, uttId)
                }
            }.getOrDefault(TextToSpeech.ERROR)

            if (speakResult == TextToSpeech.SUCCESS) {
                if (queueMode == TextToSpeech.QUEUE_FLUSH) {
                    inFlightQueue.clear()
                }
                inFlightQueue.addLast(uttId to priority)
                activeUtteranceId = uttId
                isSpeakingInFlight = true
                activePriority = inFlightQueue.maxOf { it.second }
                lastQueuedText = normalizedText
                lastQueuedAtMs = nowMs
                val extraDelay = if (queueMode == TextToSpeech.QUEUE_ADD) WATCHDOG_QUEUE_EXTRA_MS + (bounded.length * 60L) else 0L
                scheduleWatchdogLocked(uttId, bounded.length, extraDelay)
            } else {
                // Failed to queue speech: cancel any silent preamble and release AudioFocus
                // unless an earlier utterance is still active on a failed QUEUE_ADD.
                if (queueMode == TextToSpeech.QUEUE_FLUSH || !isSpeakingNow) {
                    inFlightQueue.clear()
                    activeUtteranceId = null
                    activePriority = Priority.LOW
                    isSpeakingInFlight = false
                    cancelWatchdogLocked()
                    cancelFocusReleaseLocked()
                    runCatching { engine.stop() }
                    abandonFocusSafelyLocked(force = true)
                }
            }
        }
    }

    /**
     * Immediately halts any active or queued speech and releases AudioFocus so media/Quran
     * resumes right away (e.g. when the user taps Mute).
     */
    fun stop() {
        synchronized(stateLock) {
            cancelWatchdogLocked()
            cancelFocusReleaseLocked()
            pendingUtterance = null
            inFlightQueue.clear()
            activeUtteranceId = null
            activePriority = Priority.LOW
            isSpeakingInFlight = false
            lastQueuedText = null
            runCatching { tts?.stop() }
            abandonFocusSafelyLocked(force = true)
        }
    }

    fun shutdown() {
        synchronized(stateLock) {
            shutdownCalled = true
            ready = false
            cancelWatchdogLocked()
            cancelFocusReleaseLocked()
            pendingUtterance = null
            inFlightQueue.clear()
            activeUtteranceId = null
            activePriority = Priority.LOW
            isSpeakingInFlight = false
            lastQueuedText = null
            abandonFocusSafelyLocked(force = true)
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
        }
    }

    private class AndroidTtsBackend(private val engine: TextToSpeech) : TtsBackend {
        override fun setAudioAttributes(attrs: AudioAttributes) {
            engine.setAudioAttributes(attrs)
        }

        override fun setLanguage(locale: Locale): Int = engine.setLanguage(locale)

        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener) {
            engine.setOnUtteranceProgressListener(listener)
        }

        override fun isSpeaking(): Boolean = engine.isSpeaking

        override fun playSilentUtterance(durationInMs: Long, queueMode: Int, utteranceId: String): Int =
            engine.playSilentUtterance(durationInMs, queueMode, utteranceId)

        override fun speak(text: CharSequence, queueMode: Int, utteranceId: String): Int =
            engine.speak(text, queueMode, null, utteranceId)

        override fun stop(): Int = engine.stop()

        override fun shutdown() = engine.shutdown()

        override fun maxSpeechInputLength(): Int = TextToSpeech.getMaxSpeechInputLength()
    }

    private class AndroidAudioFocusBackend(
        private val audioManager: AudioManager,
        private val audioAttributes: AudioAttributes
    ) : AudioFocusBackend {
        private var currentRequest: AudioFocusRequest? = null

        override fun requestFocus(listener: AudioManager.OnAudioFocusChangeListener): Int {
            val req = currentRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(audioAttributes)
                .setOnAudioFocusChangeListener(listener)
                .build()
                .also { currentRequest = it }
            return audioManager.requestAudioFocus(req)
        }

        override fun abandonFocus() {
            currentRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        }
    }

    private class MainHandlerWatchdogScheduler : WatchdogScheduler {
        private val handler = Handler(Looper.getMainLooper())

        override fun schedule(delayMs: Long, action: Runnable): Runnable {
            handler.postDelayed(action, delayMs)
            return action
        }

        override fun cancel(token: Runnable) {
            handler.removeCallbacks(token)
        }
    }

    companion object {
        const val BT_PREAMBLE_SILENCE_MS = 200L
        const val BT_TAIL_RELEASE_MS = 350L
        const val DUPLICATE_SUPPRESS_WINDOW_MS = 2_500L
        const val MAX_QUEUED_NORMAL_EXTRAS = 2
        const val WATCHDOG_MIN_MS = 10_000L
        const val WATCHDOG_MAX_MS = 25_000L
        const val WATCHDOG_BASE_MS = 8_000L
        const val WATCHDOG_PER_CHAR_MS = 90L
        const val WATCHDOG_QUEUE_EXTRA_MS = 6_000L

        private val EN_SIDE_CUE_REGEX = Regex("""(?i)\bon\s+(?:the|your)\s+(?:right|left)\b""")
        private val AR_SIDE_CUE_REGEX = Regex("""على\s+(?:اليمين|يمينك|اليسار|يسارك)""")

        internal fun computeWatchdogTimeoutMs(textLength: Int, extraDelayMs: Long = 0L): Long {
            val raw = WATCHDOG_BASE_MS + textLength.coerceAtLeast(0) * WATCHDOG_PER_CHAR_MS + extraDelayMs.coerceAtLeast(0L)
            return raw.coerceIn(WATCHDOG_MIN_MS, WATCHDOG_MAX_MS)
        }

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
            if (EN_SIDE_CUE_REGEX.containsMatchIn(trimmedBase) || AR_SIDE_CUE_REGEX.containsMatchIn(trimmedBase)) {
                return trimmedBase
            }
            val sep = if (isArabic) "، " else ", "
            return "$trimmedBase$sep$trimmedCue"
        }
    }
}
