package com.sahl.maps.nav

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.GoogleRoutesClient
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.data.TomTomClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class AudioBluetoothVoiceAuditFixTest {

    // ---- Fake VoiceGuidance backends for deterministic tests ----

    private data class SpeakCall(val text: String, val queueMode: Int, val utteranceId: String)
    private data class SilenceCall(val durationMs: Long, val queueMode: Int, val utteranceId: String)

    private class FakeTtsBackend : VoiceGuidance.TtsBackend {
        val speakCalls = mutableListOf<SpeakCall>()
        val silenceCalls = mutableListOf<SilenceCall>()
        val languageAttempts = mutableListOf<Locale>()
        var listener: UtteranceProgressListener? = null
        var engineSpeaking: Boolean = false
        var silenceReturnCode: Int = TextToSpeech.SUCCESS
        var speakReturnCode: Int = TextToSpeech.SUCCESS
        var languageResultProvider: (Locale) -> Int = { TextToSpeech.LANG_AVAILABLE }
        var stopCount: Int = 0
        var shutdownCount: Int = 0

        override fun setAudioAttributes(attrs: AudioAttributes) = Unit

        override fun setLanguage(locale: Locale): Int {
            languageAttempts.add(locale)
            return languageResultProvider(locale)
        }

        override fun setOnUtteranceProgressListener(listener: UtteranceProgressListener) {
            this.listener = listener
        }

        override fun isSpeaking(): Boolean = engineSpeaking

        override fun playSilentUtterance(durationInMs: Long, queueMode: Int, utteranceId: String): Int {
            silenceCalls.add(SilenceCall(durationInMs, queueMode, utteranceId))
            return silenceReturnCode
        }

        override fun speak(text: CharSequence, queueMode: Int, utteranceId: String): Int {
            speakCalls.add(SpeakCall(text.toString(), queueMode, utteranceId))
            return speakReturnCode
        }

        override fun stop(): Int {
            stopCount++
            engineSpeaking = false
            return TextToSpeech.SUCCESS
        }

        override fun shutdown() {
            shutdownCount++
        }

        override fun maxSpeechInputLength(): Int = 4000
    }

    private class FakeAudioFocusBackend : VoiceGuidance.AudioFocusBackend {
        var requestCount = 0
        var abandonCount = 0
        var nextGrantResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var lastListener: AudioManager.OnAudioFocusChangeListener? = null

        override fun requestFocus(listener: AudioManager.OnAudioFocusChangeListener): Int {
            requestCount++
            lastListener = listener
            return nextGrantResult
        }

        override fun abandonFocus() {
            abandonCount++
        }
    }

    private class FakeWatchdogScheduler : VoiceGuidance.WatchdogScheduler {
        data class Entry(val delayMs: Long, val action: Runnable, var cancelled: Boolean = false)

        val entries = mutableListOf<Entry>()

        override fun schedule(delayMs: Long, action: Runnable): Runnable {
            entries.add(Entry(delayMs, action))
            return action
        }

        override fun cancel(token: Runnable) {
            entries.firstOrNull { it.action === token }?.cancelled = true
        }

        fun fireLatestActive() {
            entries.lastOrNull { !it.cancelled }?.action?.run()
        }
    }

    private fun createTestVoice(): Triple<VoiceGuidance, FakeTtsBackend, Pair<FakeAudioFocusBackend, FakeWatchdogScheduler>> {
        val tts = FakeTtsBackend()
        val focus = FakeAudioFocusBackend()
        val watchdog = FakeWatchdogScheduler()
        val vg = VoiceGuidance(tts, focus, watchdog)
        vg.onInit(TextToSpeech.SUCCESS)
        return Triple(vg, tts, focus to watchdog)
    }

    // ---- #1: Car Bluetooth / Android Auto AudioFocus & Ducking Hardening ----

    @Test
    fun idleSpeak_plays200msSilentPreambleBeforeSpeechOverBluetooth() {
        val (vg, tts, fw) = createTestVoice()
        val (focus, _) = fw

        vg.speak("In 500 meters, turn right", isArabic = false, priority = VoiceGuidance.Priority.NORMAL)

        assertEquals(1, focus.requestCount)
        assertEquals(1, tts.silenceCalls.size)
        assertEquals(VoiceGuidance.BT_PREAMBLE_SILENCE_MS, tts.silenceCalls[0].durationMs)
        assertEquals(TextToSpeech.QUEUE_FLUSH, tts.silenceCalls[0].queueMode)
        assertEquals(1, tts.speakCalls.size)
        assertEquals(TextToSpeech.QUEUE_ADD, tts.speakCalls[0].queueMode)
        assertEquals("In 500 meters, turn right", tts.speakCalls[0].text)

        // Finishing the silent preamble must NOT abandon AudioFocus prematurely.
        tts.listener?.onDone(tts.silenceCalls[0].utteranceId)
        assertEquals(0, focus.abandonCount)

        // Finishing the actual speech utterance defers AudioFocus abandon by BT_TAIL_RELEASE_MS (350ms).
        tts.listener?.onDone(tts.speakCalls[0].utteranceId)
        assertEquals(0, focus.abandonCount)
        assertTrue(
            "Expected deferred AudioFocus release scheduled for ${VoiceGuidance.BT_TAIL_RELEASE_MS}ms",
            fw.second.entries.any { !it.cancelled && it.delayMs == VoiceGuidance.BT_TAIL_RELEASE_MS }
        )
        fw.second.fireLatestActive()
        assertEquals(1, focus.abandonCount)
    }

    @Test
    fun preambleFailure_fallsBackToDirectQueueFlushSpeech() {
        val (vg, tts, _) = createTestVoice()
        tts.silenceReturnCode = TextToSpeech.ERROR

        vg.speak("Turn left", isArabic = false)

        assertEquals(1, tts.silenceCalls.size)
        assertEquals(1, tts.speakCalls.size)
        assertEquals(TextToSpeech.QUEUE_FLUSH, tts.speakCalls[0].queueMode)
    }

    @Test
    fun speakReturnError_immediatelyAbandonsAudioFocusAndClearsInFlightState() {
        val (vg, tts, fw) = createTestVoice()
        val (focus, _) = fw
        tts.speakReturnCode = TextToSpeech.ERROR

        vg.speak("Turn right", isArabic = false)

        assertEquals(1, focus.requestCount)
        assertEquals(1, focus.abandonCount)
        assertTrue(tts.stopCount >= 1)

        // Subsequent successful speak requests fresh focus cleanly.
        tts.speakReturnCode = TextToSpeech.SUCCESS
        vg.speak("Turn left", isArabic = false)
        assertEquals(2, focus.requestCount)
    }

    @Test
    fun watchdogTimeout_abandonsFocusWhenTtsDropsCallbacks() {
        val (vg, tts, fw) = createTestVoice()
        val (focus, watchdog) = fw

        vg.speak("In 200 meters, turn right", isArabic = false)
        assertEquals(1, focus.requestCount)
        assertEquals(0, focus.abandonCount)
        assertFalse(watchdog.entries.isEmpty())

        // Simulate TTS never invoking onDone/onError; watchdog fires and releases focus.
        watchdog.fireLatestActive()
        assertEquals(1, focus.abandonCount)
        assertTrue(tts.stopCount >= 1)
    }

    @Test
    fun audioFocusLoss_andTransientLoss_stopSpeechAndAbandonFocus() {
        val (vg, tts, fw) = createTestVoice()
        val (focus, watchdog) = fw

        vg.speak("Turn right onto Salwa Road", isArabic = false)
        focus.lastListener?.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertEquals(1, tts.stopCount)
        assertEquals(1, focus.abandonCount)
        assertTrue(watchdog.entries.last().cancelled)

        vg.speak("Turn left", isArabic = false)
        focus.lastListener?.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(2, tts.stopCount)
        assertEquals(2, focus.abandonCount)
    }

    @Test
    fun pendingUtterance_preservesArabicFlagAcrossOnInit() {
        val tts = FakeTtsBackend()
        val focus = FakeAudioFocusBackend()
        val watchdog = FakeWatchdogScheduler()
        val vg = VoiceGuidance(tts, focus, watchdog)

        vg.speak("بعد 200 متر، انعطف يمينًا", isArabic = true, priority = VoiceGuidance.Priority.HIGH)
        assertTrue(tts.speakCalls.isEmpty())

        vg.onInit(TextToSpeech.SUCCESS)

        assertEquals(1, tts.speakCalls.size)
        assertEquals("بعد 200 متر، انعطف يمينًا", tts.speakCalls[0].text)
        assertTrue(
            "Expected Arabic locale attempt for preserved Arabic pending utterance",
            tts.languageAttempts.any { it.language.equals("ar", ignoreCase = true) }
        )
    }

    @Test
    fun setLanguageFailure_doesNotCacheConfiguredLangTag() {
        val tts = FakeTtsBackend()
        val focus = FakeAudioFocusBackend()
        val watchdog = FakeWatchdogScheduler()
        val vg = VoiceGuidance(tts, focus, watchdog)

        tts.languageResultProvider = { TextToSpeech.LANG_MISSING_DATA }
        vg.onInit(TextToSpeech.SUCCESS)
        tts.languageAttempts.clear()

        vg.speak("بعد 500 متر، انعطف يمينًا", isArabic = true)
        val firstCount = tts.languageAttempts.size
        assertTrue(firstCount >= 3)

        // Because setLanguage failed, a subsequent Arabic call must retry instead of skipping via cache.
        tts.languageResultProvider = { TextToSpeech.LANG_AVAILABLE }
        vg.speak("بعد 200 متر، انعطف يمينًا", isArabic = true)
        assertTrue(tts.languageAttempts.size > firstCount)

        // Once setLanguage succeeded, a third Arabic call hits the cache and makes no new attempts.
        val cachedCount = tts.languageAttempts.size
        vg.speak("انعطف يمينًا", isArabic = true)
        assertEquals(cachedCount, tts.languageAttempts.size)
    }

    @Test
    fun navigationEngine_setVoiceMutedTrue_immediatelyStopsSpeechAndAbandonsFocus() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)
        val (vg, tts, fw) = createTestVoice()
        val (focus, _) = fw

        val navEngine = NavigationEngine(
            appContext = ctx,
            prefs = prefs,
            savedPlaces = SavedPlacesStore(ctx),
            enableVoice = true,
            voiceOverride = vg
        )

        vg.speak("Continue for 2 kilometers", isArabic = false)
        assertEquals(1, focus.requestCount)
        assertEquals(0, focus.abandonCount)

        navEngine.setVoiceMuted(true)
        assertTrue(navEngine.state.value.voiceMuted)
        assertEquals(1, tts.stopCount)
        assertEquals(1, focus.abandonCount)
    }

    // ---- #2: Voice Priority Inversion & Same-Tick Race ----

    @Test
    fun sameTickRace_normalPromptDoesNotCancelJustQueuedHighCameraAlertBeforeEngineIsSpeakingFlips() {
        val (vg, tts, _) = createTestVoice()
        // Simulate real Android TTS delay: engine.isSpeaking() is still FALSE immediately after speak().
        tts.engineSpeaking = false

        vg.speak("Speed Camera ahead in 300 meters", isArabic = false, priority = VoiceGuidance.Priority.HIGH)
        // Same-tick NORMAL incident/turn arrives before engine.isSpeaking() flips true!
        vg.speak("Traffic alert ahead: Congestion", isArabic = false, priority = VoiceGuidance.Priority.NORMAL)

        assertEquals(2, tts.speakCalls.size)
        assertEquals(TextToSpeech.QUEUE_ADD, tts.speakCalls[1].queueMode)
    }

    @Test
    fun equalPriority_queuesWithQueueAdd_whileStrictlyHigherFlushes_andLowIsDropped() {
        val (vg, tts, _) = createTestVoice()
        tts.engineSpeaking = false

        vg.speak("In 500 meters, turn right", isArabic = false, priority = VoiceGuidance.Priority.NORMAL)
        // Equal priority NORMAL queues behind instead of flushing.
        vg.speak("Accident reported 400 meters ahead", isArabic = false, priority = VoiceGuidance.Priority.NORMAL)
        assertEquals(2, tts.speakCalls.size)
        assertEquals(TextToSpeech.QUEUE_ADD, tts.speakCalls[1].queueMode)

        // LOW priority speed limit alert is dropped while NORMAL is active.
        vg.speak("Speed limit 80 kilometers per hour", isArabic = false, priority = VoiceGuidance.Priority.LOW)
        assertEquals(2, tts.speakCalls.size)

        // CRITICAL imminent turn flushes lower active priority immediately.
        vg.speak("Turn right", isArabic = false, priority = VoiceGuidance.Priority.CRITICAL)
        assertEquals(3, tts.speakCalls.size)
        assertEquals(TextToSpeech.QUEUE_FLUSH, tts.speakCalls[2].queueMode)
    }

    @Test
    fun imminentTurnPriority_beatsCameraAlertWithin200Meters() {
        val turnNowPrio = NavigationEngine.turnPromptPriority(NavigationEngine.TIER_NOW_M, 45)
        val turnNearPrio = NavigationEngine.turnPromptPriority(NavigationEngine.TIER_150_M, 180)
        val camNearTurnPrio = NavigationEngine.cameraAlertPriority(isNavigating = true, distanceToNextStepMeters = 180)
        val camFarTurnPrio = NavigationEngine.cameraAlertPriority(isNavigating = true, distanceToNextStepMeters = 600)

        assertEquals(VoiceGuidance.Priority.CRITICAL, turnNowPrio)
        assertEquals(VoiceGuidance.Priority.HIGH, turnNearPrio)
        assertEquals(VoiceGuidance.Priority.NORMAL, camNearTurnPrio)
        assertTrue(turnNearPrio.level > camNearTurnPrio.level)
        assertEquals(VoiceGuidance.Priority.HIGH, camFarTurnPrio)

        // Verify camera alert queues behind an active imminent turn rather than cutting it off.
        val (vg, tts, _) = createTestVoice()
        vg.speak("In 150 meters, turn right", isArabic = false, priority = turnNearPrio)
        vg.speak("Speed Camera ahead in 200 meters", isArabic = false, priority = camNearTurnPrio)

        assertEquals(2, tts.speakCalls.size)
        assertEquals(TextToSpeech.QUEUE_ADD, tts.speakCalls[1].queueMode)
    }

    // ---- #4: Google Routes HTML, TomTom Maneuvers, Qatar Street Sanitizer & AR/EN Grammar ----

    @Test
    fun googleRoutesClient_cleanHtmlInstruction_separatesBlockTagsAndDecodesEntities() {
        val raw = "Turn <b>right</b> onto <b>Salwa Rd</b>" +
            "<div style=\"font-size:0.9em\">Destination will be on the right</div>"
        assertEquals(
            "Turn right onto Salwa Rd, Destination will be on the right",
            GoogleRoutesClient.cleanHtmlInstruction(raw)
        )

        val withBrAndEntities = "Head <b>north</b> on <b>Al Sadd &amp; C-Ring Rd</b><br/>Pass&nbsp;by <b>Souq</b>"
        assertEquals(
            "Head north on Al Sadd & C-Ring Rd, Pass by Souq",
            GoogleRoutesClient.cleanHtmlInstruction(withBrAndEntities)
        )

        val arabicRaw = "اتجه <b>يمينًا</b> نحو <b>طريق سلوى</b><div>ستكون وجهتك على اليمين</div>"
        assertEquals(
            "اتجه يمينًا نحو طريق سلوى، ستكون وجهتك على اليمين",
            GoogleRoutesClient.cleanHtmlInstruction(arabicRaw)
        )
    }

    @Test
    fun tomTomClient_humanizesRawManeuverFallbackWhenMessageIsBlank() {
        val sample = """
            {
              "routes": [
                {
                  "summary": { "lengthInMeters": 1000, "travelTimeInSeconds": 90 },
                  "legs": [{ "points": [
                    { "latitude": 25.2854, "longitude": 51.5310 },
                    { "latitude": 25.2900, "longitude": 51.5350 }
                  ] }],
                  "guidance": {
                    "instructions": [
                      {
                        "routeOffsetInMeters": 200,
                        "point": { "latitude": 25.2870, "longitude": 51.5330 },
                        "maneuver": "TURN_RIGHT",
                        "message": ""
                      },
                      {
                        "routeOffsetInMeters": 600,
                        "point": { "latitude": 25.2890, "longitude": 51.5340 },
                        "maneuver": "MAKE_UTURN"
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val dest = PlaceResult("d", "Doha", "", GeoPoint(25.2900, 51.5350))

        val enPlan = TomTomClient.parseRouteResponse(sample, dest, isArabic = false)
        assertEquals("Turn right", enPlan.steps[0].instruction)
        assertEquals("Make a U-turn", enPlan.steps[1].instruction)
        assertFalse(enPlan.steps[0].instruction.contains("_"))

        val arPlan = TomTomClient.parseRouteResponse(sample, dest, isArabic = true)
        assertEquals("انعطف يمينًا", arPlan.steps[0].instruction)
        assertEquals("استدر للخلف", arPlan.steps[1].instruction)
    }

    @Test
    fun speechSanitizer_expandsQatarAbbreviationsAndDualNamesSafely() {
        assertEquals(
            "Turn right onto Al Corniche Street",
            NavigationEngine.sanitizeForSpeech("Turn right onto Al Corniche St.", isArabic = false)
        )
        assertEquals(
            "Continue onto D Ring Road",
            NavigationEngine.sanitizeForSpeech("Continue onto D-Ring Rd", isArabic = false)
        )
        assertEquals(
            "Merge onto C Ring Road",
            NavigationEngine.sanitizeForSpeech("Merge onto C-Ring Rd.", isArabic = false)
        )
        assertEquals(
            "At Al Sadd Roundabout, take the 2nd exit",
            NavigationEngine.sanitizeForSpeech("At Al Sadd R/A, take exit 2", isArabic = false)
        )
        assertEquals(
            "Turn left onto Salwa Road, D Ring Road",
            NavigationEngine.sanitizeForSpeech("Turn left onto Salwa Rd / D-Ring Rd", isArabic = false)
        )
        assertEquals(
            "Head north on Al Sadd and Corniche Street",
            NavigationEngine.sanitizeForSpeech("Head north on Al Sadd & Corniche St", isArabic = false)
        )
        assertEquals(
            "طريق سلوى و شارع الوعب",
            NavigationEngine.sanitizeForSpeech("طريق سلوى & شارع الوعب", isArabic = true)
        )
        assertEquals(
            "طريق سلوى، شارع الوعب",
            NavigationEngine.sanitizeForSpeech("طريق سلوى / شارع الوعب", isArabic = true)
        )
        // Must not mangle "St. Regis" into "Street Regis".
        assertEquals(
            "Pass by St. Regis Doha",
            NavigationEngine.sanitizeForSpeech("Pass by St. Regis Doha", isArabic = false)
        )
        // Defense-in-depth: raw maneuver token passed into formatSpokenStep is humanized.
        val rawStep = NavStep(GeoPoint(25.28, 51.53), 100, ManeuverKind.TURN_RIGHT, "TURN_RIGHT")
        assertEquals("Turn right", NavigationEngine.formatSpokenStep(rawStep, isArabic = false))
    }

    @Test
    fun spokenDistances_andMinutesPlurals_andRoundaboutOrdinals_areGrammaticalInEnAndAr() {
        // Kilometers: 1.0 -> 1 kilometer / كيلومتر واحد; 2.0 -> 2 kilometers / كيلومترين
        assertEquals("In 1 kilometer, Turn right", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_FAR_M, 1000, "Turn right", isArabic = false))
        assertEquals("بعد كيلومتر واحد، انعطف يمينًا", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_FAR_M, 1000, "انعطف يمينًا", isArabic = true))
        assertEquals("In 2 kilometers, Turn right", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_FAR_M, 2000, "Turn right", isArabic = false))
        assertEquals("بعد كيلومترين، انعطف يمينًا", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_FAR_M, 2000, "انعطف يمينًا", isArabic = true))
        assertEquals("In 1.5 kilometers, Turn right", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_FAR_M, 1500, "Turn right", isArabic = false))
        assertEquals("بعد 1.5 كيلومتر، انعطف يمينًا", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_FAR_M, 1500, "انعطف يمينًا", isArabic = true))

        // < 15m -> "Now" / "الآن" (never "In 0 meters")
        assertEquals("Now, Turn right", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_150_M, 0, "Turn right", isArabic = false))
        assertEquals("Now, Turn right", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_NOW_M, 12, "Turn right", isArabic = false))
        assertEquals("الآن، انعطف يمينًا", NavigationEngine.formatTurnPrompt(NavigationEngine.TIER_NOW_M, 8, "انعطف يمينًا", isArabic = true))

        // Minutes saved pluralization (EN + AR)
        assertEquals("1 minute", NavigationEngine.formatMinutesSaved(1, isArabic = false))
        assertEquals("4 minutes", NavigationEngine.formatMinutesSaved(4, isArabic = false))
        assertEquals("دقيقة واحدة", NavigationEngine.formatMinutesSaved(1, isArabic = true))
        assertEquals("دقيقتين", NavigationEngine.formatMinutesSaved(2, isArabic = true))
        assertEquals("5 دقائق", NavigationEngine.formatMinutesSaved(5, isArabic = true))
        assertEquals("10 دقائق", NavigationEngine.formatMinutesSaved(10, isArabic = true))
        assertEquals("11 دقيقة", NavigationEngine.formatMinutesSaved(11, isArabic = true))
        assertEquals("25 دقيقة", NavigationEngine.formatMinutesSaved(25, isArabic = true))

        // Roundabout ordinal exits (EN + AR)
        assertEquals("1st exit", NavigationEngine.formatRoundaboutExitOrdinal(1, isArabic = false))
        assertEquals("2nd exit", NavigationEngine.formatRoundaboutExitOrdinal(2, isArabic = false))
        assertEquals("3rd exit", NavigationEngine.formatRoundaboutExitOrdinal(3, isArabic = false))
        assertEquals("4th exit", NavigationEngine.formatRoundaboutExitOrdinal(4, isArabic = false))
        assertEquals("11th exit", NavigationEngine.formatRoundaboutExitOrdinal(11, isArabic = false))
        assertEquals("المخرج الأول", NavigationEngine.formatRoundaboutExitOrdinal(1, isArabic = true))
        assertEquals("المخرج الثاني", NavigationEngine.formatRoundaboutExitOrdinal(2, isArabic = true))
        assertEquals("المخرج الثالث", NavigationEngine.formatRoundaboutExitOrdinal(3, isArabic = true))
        assertEquals("المخرج العاشر", NavigationEngine.formatRoundaboutExitOrdinal(10, isArabic = true))
        assertEquals("المخرج رقم 11", NavigationEngine.formatRoundaboutExitOrdinal(11, isArabic = true))
    }

    @Test
    fun selectPromptTier_trimsRedundantInitialAnd500mBackToBackPrompts() {
        // City step starting at 650m: fires TIER_INITIAL, suppresses TIER_500_M at 490m,
        // then fires TIER_150_M at 170m and TIER_NOW_M at 50m.
        val shortStepTiers = mutableSetOf<Int>()
        assertEquals(
            NavigationEngine.TIER_INITIAL,
            NavigationEngine.selectPromptTier(650, 650, isHighway = false, isRoundabout = false, isArrivalApproach = false, spokenTiers = shortStepTiers)
        )
        assertNull(
            "TIER_500_M should be trimmed right after a 650m TIER_INITIAL prompt",
            NavigationEngine.selectPromptTier(490, 490, isHighway = false, isRoundabout = false, isArrivalApproach = false, spokenTiers = shortStepTiers)
        )
        assertEquals(
            NavigationEngine.TIER_150_M,
            NavigationEngine.selectPromptTier(170, 170, isHighway = false, isRoundabout = false, isArrivalApproach = false, spokenTiers = shortStepTiers)
        )
        assertEquals(
            NavigationEngine.TIER_NOW_M,
            NavigationEngine.selectPromptTier(50, 50, isHighway = false, isRoundabout = false, isArrivalApproach = false, spokenTiers = shortStepTiers)
        )

        // Long step starting at 2500m: TIER_500_M is NOT suppressed and fires normally at 490m.
        val longStepTiers = mutableSetOf<Int>()
        assertEquals(
            NavigationEngine.TIER_INITIAL,
            NavigationEngine.selectPromptTier(2500, 2500, isHighway = false, isRoundabout = false, isArrivalApproach = false, spokenTiers = longStepTiers)
        )
        assertEquals(
            NavigationEngine.TIER_500_M,
            NavigationEngine.selectPromptTier(490, 490, isHighway = false, isRoundabout = false, isArrivalApproach = false, spokenTiers = longStepTiers)
        )
    }
}
