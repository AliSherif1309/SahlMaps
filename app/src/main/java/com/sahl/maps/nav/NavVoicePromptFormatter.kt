package com.sahl.maps.nav

import android.content.Context
import com.sahl.maps.R
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.TomTomClient
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure bilingual Arabic/English voice guidance text formatting, TTS sanitization,
 * distance rounding, prompt tier selection, and alert priority helpers extracted
 * from [NavigationEngine].
 */
internal object NavVoicePromptFormatter {

    private val RAW_ENUM_INSTRUCTION_REGEX = Regex("""^[A-Z]+_[A-Z0-9_]+$""")
    private val ROUNDABOUT_ABBREV_REGEX = Regex("""\bR\s*/\s*A\b""", RegexOption.IGNORE_CASE)
    private val SPACED_SLASH_REGEX = Regex("""\s+/\s+""")
    private val TIGHT_WORD_SLASH_REGEX = Regex("""(\b\p{L}+)/(\p{L}+\b)""")
    private val AMPERSAND_REGEX = Regex("""\s*&\s*""")
    private val QATAR_RING_ROAD_REGEX = Regex("""\b([A-G])\s*-\s*Ring\b""", RegexOption.IGNORE_CASE)
    private val ST_ABBREV_REGEX = Regex(
        """\bSt\.?(?=$|\s*[,،;:]|\s+(?:to|toward|towards|for|via|then|and|or|north|south|east|west|onto|into|after|before|near|at|in|on)\b|\s+\d)""",
        RegexOption.IGNORE_CASE
    )
    private val DR_ABBREV_REGEX = Regex(
        """\bDr\.?(?=$|\s*[,،;:]|\s+(?:to|toward|towards|for|via|then|and|or|north|south|east|west|onto|into|after|before|near|at|in|on)\b|\s+\d)""",
        RegexOption.IGNORE_CASE
    )
    private val RD_ABBREV_REGEX = Regex("""\bRd\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val AVE_ABBREV_REGEX = Regex("""\bAve\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val BLVD_ABBREV_REGEX = Regex("""\bBlvd\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val EXPY_ABBREV_REGEX = Regex("""\bExpy\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val HWY_ABBREV_REGEX = Regex("""\bHwy\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val PKWY_ABBREV_REGEX = Regex("""\bPkwy\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val JCT_ABBREV_REGEX = Regex("""\bJct\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val EN_CARDINAL_EXIT_REGEX = Regex("""\b(take)\s+exit\s+(\d+)\b""", RegexOption.IGNORE_CASE)
    private val AR_CARDINAL_EXIT_REGEX = Regex("""المخرج\s+(\d+)""")
    private val ROUNDABOUT_TEXT_HINT_REGEX = Regex("""(?i)\broundabout\b|\bR\s*/\s*A\b|دوار""")
    private val SECONDARY_CLAUSE_EN_REGEX = Regex("""(?i)(?<![,،.!?])\s+(?=(?:go through|pass by|destination will be)\b)""")
    private val SECONDARY_CLAUSE_AR_REGEX = Regex("""(?<![,،.!?؟])\s+(?=(?:المرور بـ|ستكون وجهتك))""")
    private val EN_INT_ABBREV_REGEX = Regex("""\bInt\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val EN_FWY_ABBREV_REGEX = Regex("""\bFwy\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val EN_SQ_ABBREV_REGEX = Regex("""\bSq\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val EN_LN_ABBREV_REGEX = Regex("""\bLn\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val EN_TRAILING_CARDINAL_REGEX = Regex("""\b(Road|Street|Ring|Expressway|Boulevard|Avenue|Highway|Freeway)\s+([NSEW])\.?(?=$|[\s,،;:])""", RegexOption.IGNORE_CASE)
    private val AR_ST_ABBREV_REGEX = Regex("""(?<!\p{L})ش\.?(?=\s|$)""")
    private val AR_RD_ABBREV_REGEX = Regex("""(?<!\p{L})ط\.?(?=\s|$)""")
    private val EN_ARRIVE_VERB_REGEX = Regex("""(?i)\b(?:arrive|destination)\b""")
    private val AR_ARRIVE_VERB_REGEX = Regex("""(?:وصلت|ستصل|وجهتك)""")
    private val EN_CONTINUE_START_REGEX = Regex("""(?i)^continue\b""")
    private val AR_CONTINUE_START_REGEX = Regex("""^واصل السير""")

    fun roundVoiceDistance(meters: Int): Int {
        val d = meters.coerceAtLeast(0)
        return when {
            d < 100 -> ((d + 5) / 10) * 10
            d < 1000 -> ((d + 25) / 50) * 50
            else -> ((d + 50) / 100) * 100
        }
    }

    private fun normalizeArabicIndicDigits(text: String): String {
        var changed = false
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                in '\u0660'..'\u0669' -> {
                    sb.append('0' + (ch - '\u0660'))
                    changed = true
                }
                in '\u06F0'..'\u06F9' -> {
                    sb.append('0' + (ch - '\u06F0'))
                    changed = true
                }
                else -> sb.append(ch)
            }
        }
        return if (changed) sb.toString() else text
    }

    private fun arabicRingOrdinal(letter: String): String = when (letter.uppercase(Locale.ROOT)) {
        "A" -> "الدائري الأول"
        "B" -> "الدائري الثاني"
        "C" -> "الدائري الثالث"
        "D" -> "الدائري الرابع"
        "E" -> "الدائري الخامس"
        "F" -> "الدائري السادس"
        "G" -> "الدائري السابع"
        else -> letter
    }

    /**
     * Formats roundabout exits as natural ordinals (`2nd exit` / `المخرج الثاني`).
     */
    fun formatRoundaboutExitOrdinal(exit: Int, isArabic: Boolean): String {
        val n = exit.coerceAtLeast(1)
        if (isArabic) {
            return when (n) {
                1 -> "المخرج الأول"
                2 -> "المخرج الثاني"
                3 -> "المخرج الثالث"
                4 -> "المخرج الرابع"
                5 -> "المخرج الخامس"
                6 -> "المخرج السادس"
                7 -> "المخرج السابع"
                8 -> "المخرج الثامن"
                9 -> "المخرج التاسع"
                10 -> "المخرج العاشر"
                else -> "المخرج رقم $n"
            }
        }
        val mod100 = n % 100
        val suffix = if (mod100 in 11..13) {
            "th"
        } else {
            when (n % 10) {
                1 -> "st"
                2 -> "nd"
                3 -> "rd"
                else -> "th"
            }
        }
        return "${n}${suffix} exit"
    }

    /**
     * Cleans navigation text for bilingual Arabic/English TTS with Qatar/GCC road
     * abbreviation expansion. Auto-detects roundabouts from text when [isRoundabout]
     * is not explicitly supplied.
     */
    fun sanitizeForSpeech(text: String, isArabic: Boolean): String =
        sanitizeForSpeech(
            text = text,
            isArabic = isArabic,
            isRoundabout = ROUNDABOUT_TEXT_HINT_REGEX.containsMatchIn(text)
        )

    fun sanitizeForSpeech(text: String, isArabic: Boolean, isRoundabout: Boolean): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        if (RAW_ENUM_INSTRUCTION_REGEX.matches(trimmed)) {
            return TomTomClient.humanizeManeuver(trimmed, isArabic)
        }
        val sep = if (isArabic) "، " else ", "
        var out = normalizeArabicIndicDigits(trimmed)
        // Turn newlines, middots, and unpunctuated secondary clauses into natural pauses.
        out = out.replace(Regex("""\r?\n+"""), sep)
            .replace("·", sep)
        out = if (isArabic) {
            SECONDARY_CLAUSE_AR_REGEX.replace(out, sep)
        } else {
            SECONDARY_CLAUSE_EN_REGEX.replace(out, sep)
        }
        // Expand R/A before generic slash cleanup.
        out = ROUNDABOUT_ABBREV_REGEX.replace(out, if (isArabic) "دوار" else "Roundabout")
        // Clean dual-name "/" separators without touching km/h or كم/س.
        out = SPACED_SLASH_REGEX.replace(out, sep)
        out = TIGHT_WORD_SLASH_REGEX.replace(out) { m ->
            val left = m.groupValues[1]
            val right = m.groupValues[2]
            if ((left.equals("km", ignoreCase = true) && right.equals("h", ignoreCase = true)) ||
                (left == "كم" && right == "س")
            ) {
                m.value
            } else {
                "$left$sep$right"
            }
        }
        // Expand ampersands to spoken conjunctions.
        out = AMPERSAND_REGEX.replace(out, if (isArabic) " و " else " and ")
        // Branch road abbreviation expansion on language so Arabic TTS never reads English words.
        if (isArabic) {
            out = QATAR_RING_ROAD_REGEX.replace(out) { m -> arabicRingOrdinal(m.groupValues[1]) }
            out = AR_ST_ABBREV_REGEX.replace(out, "شارع")
            out = AR_RD_ABBREV_REGEX.replace(out, "طريق")
            out = ST_ABBREV_REGEX.replace(out, "شارع")
            out = RD_ABBREV_REGEX.replace(out, "طريق")
            out = BLVD_ABBREV_REGEX.replace(out, "بوليفارد")
            out = EXPY_ABBREV_REGEX.replace(out, "الطريق السريع")
            out = HWY_ABBREV_REGEX.replace(out, "الطريق السريع")
            out = EN_FWY_ABBREV_REGEX.replace(out, "الطريق السريع")
            out = EN_INT_ABBREV_REGEX.replace(out, "تقاطع")
            out = JCT_ABBREV_REGEX.replace(out, "تقاطع")
        } else {
            // Pronounce Doha ring roads cleanly ("D-Ring Rd" -> "D Ring Road").
            out = QATAR_RING_ROAD_REGEX.replace(out) { m ->
                "${m.groupValues[1].uppercase(Locale.ROOT)} Ring"
            }
            out = ST_ABBREV_REGEX.replace(out, "Street")
            out = RD_ABBREV_REGEX.replace(out, "Road")
            out = AVE_ABBREV_REGEX.replace(out, "Avenue")
            out = BLVD_ABBREV_REGEX.replace(out, "Boulevard")
            out = EXPY_ABBREV_REGEX.replace(out, "Expressway")
            out = HWY_ABBREV_REGEX.replace(out, "Highway")
            out = EN_FWY_ABBREV_REGEX.replace(out, "Freeway")
            out = PKWY_ABBREV_REGEX.replace(out, "Parkway")
            out = DR_ABBREV_REGEX.replace(out, "Drive")
            out = EN_INT_ABBREV_REGEX.replace(out, "Interchange")
            out = JCT_ABBREV_REGEX.replace(out, "Junction")
            out = EN_SQ_ABBREV_REGEX.replace(out, "Square")
            out = EN_LN_ABBREV_REGEX.replace(out, "Lane")
            out = EN_TRAILING_CARDINAL_REGEX.replace(out) { m ->
                val dir = when (m.groupValues[2].uppercase(Locale.ROOT)) {
                    "N" -> "North"
                    "S" -> "South"
                    "E" -> "East"
                    "W" -> "West"
                    else -> m.groupValues[2]
                }
                "${m.groupValues[1]} $dir"
            }
        }
        // Upgrade cardinal roundabout exits strictly for roundabouts (never highway exits!).
        if (isRoundabout) {
            out = if (isArabic) {
                AR_CARDINAL_EXIT_REGEX.replace(out) { m ->
                    val n = m.groupValues[1].toIntOrNull()
                    if (n != null && n > 0) formatRoundaboutExitOrdinal(n, isArabic = true) else m.value
                }
            } else {
                EN_CARDINAL_EXIT_REGEX.replace(out) { m ->
                    val verb = m.groupValues[1]
                    val n = m.groupValues[2].toIntOrNull()
                    if (n != null && n > 0) "$verb the ${formatRoundaboutExitOrdinal(n, isArabic = false)}" else m.value
                }
            }
        }
        return out
            .replace(Regex("""\s+"""), " ")
            .replace(Regex("""\s*([,،])\s*"""), sep)
            .replace(Regex("""(?:[,،]\s*){2,}"""), sep)
            .trim()
    }

    fun formatSpokenKilometers(roundedMeters: Int, isArabic: Boolean): String {
        val tenths = (roundedMeters.coerceAtLeast(1000) / 100)
        val whole = tenths / 10
        val frac = tenths % 10
        if (isArabic) {
            return when {
                tenths == 10 -> "كيلومتر واحد"
                tenths == 20 -> "كيلومترين"
                frac == 0 && whole in 3..10 -> "$whole كيلومترات"
                frac == 0 -> "$whole كيلومتر"
                else -> "$whole.$frac كيلومتر"
            }
        }
        return when {
            tenths == 10 -> "1 kilometer"
            frac == 0 -> "$whole kilometers"
            else -> "$whole.$frac kilometers"
        }
    }

    fun formatMinutesSaved(minutes: Int, isArabic: Boolean): String {
        val m = minutes.coerceAtLeast(1)
        if (isArabic) {
            return when {
                m == 1 -> "دقيقة واحدة"
                m == 2 -> "دقيقتين"
                m in 3..10 -> "$m دقائق"
                else -> "$m دقيقة"
            }
        }
        return if (m == 1) "1 minute" else "$m minutes"
    }

    fun formatFasterRouteSpoken(minutes: Int, isArabic: Boolean): String {
        val dur = formatMinutesSaved(minutes, isArabic)
        return if (isArabic) {
            "يوجد مسار أسرع يوفّر $dur"
        } else {
            "Faster route found, saving $dur"
        }
    }

    fun formatTurnPrompt(
        tier: Int,
        distanceMeters: Int,
        spokenStep: String,
        isArabic: Boolean
    ): String {
        val step = spokenStep.trim()
        if (step.isEmpty()) return ""
        if (distanceMeters < NavigationEngine.IMMEDIATE_VOICE_DISTANCE_M) {
            return if (isArabic) "الآن، $step" else "Now, $step"
        }
        val rounded = roundVoiceDistance(distanceMeters)
        return when (tier) {
            NavigationEngine.TIER_NOW_M -> step
            NavigationEngine.TIER_150_M, NavigationEngine.TIER_500_M, NavigationEngine.TIER_FAR_M -> {
                if (rounded >= 1000) {
                    val km = formatSpokenKilometers(rounded, isArabic)
                    if (isArabic) "بعد $km، $step" else "In $km, $step"
                } else {
                    if (isArabic) "بعد $rounded متر، $step" else "In $rounded meters, $step"
                }
            }
            NavigationEngine.TIER_INITIAL -> {
                if (rounded >= 1000) {
                    val km = formatSpokenKilometers(rounded, isArabic)
                    val alreadyContinues = if (isArabic) {
                        AR_CONTINUE_START_REGEX.containsMatchIn(step)
                    } else {
                        EN_CONTINUE_START_REGEX.containsMatchIn(step)
                    }
                    if (alreadyContinues) {
                        step
                    } else if (isArabic) {
                        "واصل السير لمسافة $km، ثم $step"
                    } else {
                        "Continue for $km, then $step"
                    }
                } else if (rounded >= 150) {
                    if (isArabic) "بعد $rounded متر، $step" else "In $rounded meters, $step"
                } else {
                    step
                }
            }
            else -> step
        }
    }

    fun turnPromptPriority(tier: Int, distanceMeters: Int): VoiceGuidance.Priority = when {
        tier == NavigationEngine.TIER_NOW_M -> VoiceGuidance.Priority.CRITICAL
        distanceMeters <= NavigationEngine.IMMINENT_TURN_DISTANCE_M || tier == NavigationEngine.TIER_150_M ->
            VoiceGuidance.Priority.HIGH
        else -> VoiceGuidance.Priority.NORMAL
    }

    /**
     * Formats spoken camera alert text including the verified speed limit when known
     * (`"Speed camera ahead, 80"` / `"كاميرا سرعة أمامك، السرعة 80"`), or cleanly
     * without any guessed number when unknown.
     */
    fun formatCameraSpokenAlert(
        context: Context,
        camLabel: String,
        distanceMeters: Int,
        verifiedSpeedLimitKmh: Int?
    ): String {
        return if (verifiedSpeedLimitKmh != null) {
            if (distanceMeters < NavigationEngine.IMMEDIATE_VOICE_DISTANCE_M) {
                context.getString(R.string.camera_ahead_now_with_speed_spoken, camLabel, verifiedSpeedLimitKmh)
            } else {
                context.getString(R.string.camera_ahead_with_speed_spoken, camLabel, verifiedSpeedLimitKmh)
            }
        } else {
            if (distanceMeters < NavigationEngine.IMMEDIATE_VOICE_DISTANCE_M) {
                context.getString(R.string.camera_ahead_now_spoken, camLabel)
            } else {
                val roundedDist = roundVoiceDistance(distanceMeters)
                context.resources.getQuantityString(
                    R.plurals.camera_ahead_spoken,
                    roundedDist,
                    camLabel,
                    roundedDist
                )
            }
        }
    }

    fun cameraAlertPriority(
        isNavigating: Boolean,
        distanceToNextStepMeters: Int?
    ): VoiceGuidance.Priority {
        if (isNavigating && distanceToNextStepMeters != null &&
            distanceToNextStepMeters <= NavigationEngine.IMMINENT_TURN_DISTANCE_M
        ) {
            return VoiceGuidance.Priority.NORMAL
        }
        return VoiceGuidance.Priority.HIGH
    }

    /**
     * Resolves the next voice prompt tier for the active step and marks suppressed tiers
     * so a step starting just outside `tierMid` (e.g. 650m) does not fire back-to-back
     * `TIER_INITIAL` and `TIER_500_M` prompts seconds apart.
     */
    fun selectPromptTier(
        distanceMeters: Int,
        effectiveStepDistMeters: Int,
        isHighway: Boolean,
        isRoundabout: Boolean,
        isArrivalApproach: Boolean,
        spokenTiers: MutableSet<Int>,
        speedKmh: Int = 0
    ): Int? {
        val fastMotorway = isHighway && speedKmh >= 95
        val tierNow = when {
            isArrivalApproach -> NavigationEngine.ARRIVAL_SIDE_CALLOUT_MAX_M
            fastMotorway -> 115
            isHighway -> 85
            else -> 55
        }
        val tierNear = when {
            fastMotorway -> 320
            isHighway || isRoundabout -> 250
            else -> 180
        }
        val tierMid = if (fastMotorway) 700 else if (isHighway) 600 else 500
        val tierFar = if (isHighway) 1500 else 900

        val tier = when {
            effectiveStepDistMeters <= tierNow -> NavigationEngine.TIER_NOW_M
            distanceMeters <= tierNear -> NavigationEngine.TIER_150_M
            distanceMeters <= tierMid -> NavigationEngine.TIER_500_M
            isHighway && distanceMeters <= tierFar -> NavigationEngine.TIER_FAR_M
            spokenTiers.isEmpty() -> NavigationEngine.TIER_INITIAL
            else -> return null
        }
        if (!spokenTiers.add(tier)) return null

        // Trim redundant back-to-back prompts when TIER_INITIAL is already close to the next tier,
        // and mark outer tiers covered whenever a closer tier fires first.
        when (tier) {
            NavigationEngine.TIER_INITIAL -> {
                if (distanceMeters <= tierMid + NavigationEngine.INITIAL_SUPPRESS_MID_MARGIN_M) {
                    spokenTiers.add(NavigationEngine.TIER_500_M)
                }
                if (isHighway && distanceMeters <= tierFar + NavigationEngine.INITIAL_SUPPRESS_FAR_MARGIN_M) {
                    spokenTiers.add(NavigationEngine.TIER_FAR_M)
                }
            }
            NavigationEngine.TIER_FAR_M -> {
                spokenTiers.add(NavigationEngine.TIER_INITIAL)
            }
            NavigationEngine.TIER_500_M -> {
                spokenTiers.add(NavigationEngine.TIER_INITIAL)
                spokenTiers.add(NavigationEngine.TIER_FAR_M)
            }
            NavigationEngine.TIER_150_M -> {
                spokenTiers.add(NavigationEngine.TIER_INITIAL)
                spokenTiers.add(NavigationEngine.TIER_FAR_M)
                spokenTiers.add(NavigationEngine.TIER_500_M)
            }
            NavigationEngine.TIER_NOW_M -> {
                spokenTiers.add(NavigationEngine.TIER_INITIAL)
                spokenTiers.add(NavigationEngine.TIER_FAR_M)
                spokenTiers.add(NavigationEngine.TIER_500_M)
                spokenTiers.add(NavigationEngine.TIER_150_M)
            }
        }
        return tier
    }

    fun formatSpokenStep(step: NavStep, isArabic: Boolean): String {
        val isRoundabout = step.maneuver == ManeuverKind.ROUNDABOUT
        val base = sanitizeForSpeech(step.instruction, isArabic, isRoundabout = isRoundabout)
        val sep = if (isArabic) "، " else ", "
        if (isRoundabout) {
            val exit = step.roundaboutExitNumber
            if (exit != null && exit > 0) {
                val hasExitWord = base.contains("exit", ignoreCase = true) ||
                    base.contains("مخرج")
                if (!hasExitWord) {
                    val ordinal = formatRoundaboutExitOrdinal(exit, isArabic)
                    val suffix = if (isArabic) {
                        "خذ $ordinal"
                    } else if (base.isNotBlank()) {
                        "take the $ordinal"
                    } else {
                        "Take the $ordinal"
                    }
                    return if (base.isNotBlank()) "$base$sep$suffix" else suffix
                }
            }
        }
        if (step.maneuver == ManeuverKind.ARRIVE && base.isNotBlank()) {
            val hasArriveVerb = if (isArabic) {
                AR_ARRIVE_VERB_REGEX.containsMatchIn(base)
            } else {
                EN_ARRIVE_VERB_REGEX.containsMatchIn(base)
            }
            if (!hasArriveVerb) {
                return if (isArabic) "ستصل إلى $base" else "you will arrive at $base"
            }
        }
        if (step.maneuver == ManeuverKind.SLIGHT_RIGHT && base.isBlank()) {
            return if (isArabic) "الزم اليمين" else "Keep right"
        }
        if (step.maneuver == ManeuverKind.SLIGHT_LEFT && base.isBlank()) {
            return if (isArabic) "الزم اليسار" else "Keep left"
        }
        val adjBefore = step.adjacentExitsBefore
        val withAdjacentOrdinal = if (!isRoundabout && adjBefore > 0) {
            val ordinalNum = adjBefore + 1
            val ordinalPhrase = formatRoundaboutExitOrdinal(ordinalNum, isArabic)
            val alreadyHasOrdinal = base.contains(ordinalPhrase, ignoreCase = true) ||
                base.contains("2nd exit", ignoreCase = true) ||
                base.contains("3rd exit", ignoreCase = true) ||
                base.contains("المخرج الثاني") ||
                base.contains("المخرج الثالث")
            if (!alreadyHasOrdinal) {
                val prefix = if (isArabic) "خذ $ordinalPhrase" else "Take the $ordinalPhrase"
                if (base.isNotBlank()) "$prefix$sep$base" else prefix
            } else base
        } else base
        // Weave OSM-enriched or structured highway exit numbers into voice guidance when
        // the provider instruction omitted the exit number.
        val exitNum = HighwayExitHelper.normalizeExitToken(step.exitNumber)
        if (exitNum.isNotEmpty() &&
            !isRoundabout &&
            HighwayExitHelper.extractFromInstruction(withAdjacentOrdinal, step.maneuver).isEmpty() &&
            !withAdjacentOrdinal.contains(exitNum, ignoreCase = true)
        ) {
            val exitPhrase = if (isArabic) "مخرج $exitNum" else "Exit $exitNum"
            return if (withAdjacentOrdinal.isNotBlank()) "$withAdjacentOrdinal$sep$exitPhrase" else exitPhrase
        }
        return withAdjacentOrdinal
    }

    /**
     * Formats compound back-to-back maneuver voice prompts when [nextStep] follows closely
     * after [step] (e.g., `"Take exit 14, then turn left"` / `"اسلك مخرج 14، ثم انعطف يسارًا"`)
     * so drivers have advance warning to pick the right lane before the first turn.
     */
    fun formatCompoundSpokenStep(
        step: NavStep,
        nextStep: NavStep?,
        speedKmh: Int = 0,
        isArabic: Boolean
    ): String {
        val primary = formatSpokenStep(step, isArabic)
        if (primary.isBlank() || nextStep == null) return primary
        if (nextStep.maneuver == ManeuverKind.DEPART || nextStep.maneuver == ManeuverKind.STRAIGHT) {
            return primary
        }
        // Don't duplicate if provider already included a combined "then ..." clause
        if (primary.contains(" then ", ignoreCase = true) || primary.contains(" ثم ")) {
            return primary
        }
        val gapMeters = if (step.routeOffsetMeters >= 0 && nextStep.routeOffsetMeters > step.routeOffsetMeters) {
            nextStep.routeOffsetMeters - step.routeOffsetMeters
        } else {
            GeoMath.distanceMeters(step.point, nextStep.point).roundToInt()
        }
        val isHighwayOrExit = speedKmh >= 75 ||
            step.maneuver == ManeuverKind.EXIT_RIGHT ||
            step.maneuver == ManeuverKind.EXIT_LEFT
        val maxGap = if (isHighwayOrExit) {
            NavigationEngine.COMPOUND_PROMPT_HIGHWAY_MAX_GAP_M
        } else {
            NavigationEngine.COMPOUND_PROMPT_URBAN_MAX_GAP_M
        }
        if (gapMeters !in 1..maxGap) return primary

        val secondary = formatSpokenStep(nextStep, isArabic).trim()
        if (secondary.isBlank()) return primary
        return if (isArabic) {
            "$primary، ثم $secondary"
        } else {
            val lowered = secondary.replaceFirstChar { it.lowercase(Locale.ROOT) }
            "$primary, then $lowered"
        }
    }
}
