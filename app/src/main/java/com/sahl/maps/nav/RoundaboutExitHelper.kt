package com.sahl.maps.nav

import com.sahl.maps.data.SearchCoordinateHelper
import java.util.Locale

/**
 * Pure-Kotlin helper for extracting and formatting roundabout exit numbers
 * consistently across routing clients, UI banners, Android Auto, and TTS.
 */
object RoundaboutExitHelper {

    private val EN_DIGIT_EXIT_PATTERNS = listOf(
        Regex("""\b(\d+)(?:st|nd|rd|th)\s+exit\b""", RegexOption.IGNORE_CASE),
        Regex("""\bexit\s+(?:number\s+|no\.?\s*)?(\d+)\b""", RegexOption.IGNORE_CASE)
    )

    private val EN_ORDINAL_WORDS = mapOf(
        "first" to 1,
        "second" to 2,
        "third" to 3,
        "fourth" to 4,
        "fifth" to 5,
        "sixth" to 6,
        "seventh" to 7,
        "eighth" to 8,
        "ninth" to 9,
        "tenth" to 10
    )

    private val EN_WORD_EXIT_REGEX = Regex(
        """\b(${EN_ORDINAL_WORDS.keys.joinToString("|")})\s+exit\b""",
        RegexOption.IGNORE_CASE
    )

    private val AR_DIGIT_EXIT_REGEX = Regex("""المخرج\s*(?:رقم\s*)?(\d+)""")

    private val AR_ORDINALS = listOf(
        1 to "الأول",
        2 to "الثاني",
        3 to "الثالث",
        4 to "الرابع",
        5 to "الخامس",
        6 to "السادس",
        7 to "السابع",
        8 to "الثامن",
        9 to "التاسع",
        10 to "العاشر"
    )

    private val AR_ORDINAL_WORD_REGEX = Regex(
        """المخرج\s+(الأول|الاول|الثاني|الثالث|الرابع|الخامس|السادس|السابع|الثامن|التاسع|العاشر)"""
    )

    private val AR_WORD_TO_NUM = mapOf(
        "الأول" to 1,
        "الاول" to 1,
        "الثاني" to 2,
        "الثالث" to 3,
        "الرابع" to 4,
        "الخامس" to 5,
        "السادس" to 6,
        "السابع" to 7,
        "الثامن" to 8,
        "التاسع" to 9,
        "العاشر" to 10
    )

    /**
     * Extracts a positive roundabout exit number (1..12) from a localized instruction string.
     * Supports English ("2nd exit", "exit 3", "second exit") and Arabic ("المخرج الثاني", "المخرج ٢").
     */
    fun extractExitNumber(instruction: String?): Int? {
        if (instruction.isNullOrBlank()) return null
        val normalized = SearchCoordinateHelper.normalizeDigitsAndSeparators(instruction.trim())

        for (pattern in EN_DIGIT_EXIT_PATTERNS) {
            val match = pattern.find(normalized)
            val num = match?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (num != null && num in 1..12) return num
        }

        EN_WORD_EXIT_REGEX.find(normalized)?.let { match ->
            val word = match.groupValues[1].lowercase(Locale.ROOT)
            EN_ORDINAL_WORDS[word]?.let { return it }
        }

        AR_DIGIT_EXIT_REGEX.find(normalized)?.let { match ->
            val num = match.groupValues[1].toIntOrNull()
            if (num != null && num in 1..12) return num
        }

        AR_ORDINAL_WORD_REGEX.find(normalized)?.let { match ->
            AR_WORD_TO_NUM[match.groupValues[1]]?.let { return it }
        }

        return null
    }

    /**
     * Formats a prominent localized roundabout exit label (e.g., "1st Exit" / "المخرج الأول").
     */
    fun formatExitBadge(exitNumber: Int, isArabic: Boolean): String {
        val n = exitNumber.coerceAtLeast(1)
        return if (isArabic) {
            val ordinal = AR_ORDINALS.firstOrNull { it.first == n }?.second
            if (ordinal != null) "المخرج $ordinal" else "المخرج $n"
        } else {
            "${englishOrdinal(n)} Exit"
        }
    }

    private val INTERMEDIATE_ROUNDABOUT_EN_REGEX = Regex(
        """\bgo\s+through\s+(?:the\s+|\d+\s+)?roundabouts?\b|\bthrough\s+\d+\s+roundabouts?\b""",
        RegexOption.IGNORE_CASE
    )

    private val INTERMEDIATE_ROUNDABOUT_AR_REGEX = Regex(
        """المرور\s+بـ?\s*(?:\d+\s+|الدوار|دوار)"""
    )

    /**
     * Returns true when a step instruction contains a secondary "go through ... roundabout"
     * clause (EN or AR) appended by Google Routes / TomTom.
     */
    fun hasIntermediateRoundaboutClause(instruction: String?): Boolean {
        if (instruction.isNullOrBlank()) return false
        val normalized = SearchCoordinateHelper.normalizeDigitsAndSeparators(instruction)
        return INTERMEDIATE_ROUNDABOUT_EN_REGEX.containsMatchIn(normalized) ||
            INTERMEDIATE_ROUNDABOUT_AR_REGEX.containsMatchIn(normalized)
    }

    /**
     * Returns true while approaching the next step when the *previous* step carried a
     * "go through ... roundabout" clause, the current step doesn't already mention it,
     * and the driver is still more than 45 m away from the next maneuver.
     */
    fun hasIntermediateRoundaboutCue(
        prevStepInstruction: String?,
        currentStepInstruction: String?,
        distanceToNextStepMeters: Int
    ): Boolean {
        if (distanceToNextStepMeters <= 45) return false
        if (hasIntermediateRoundaboutClause(currentStepInstruction)) return false
        return hasIntermediateRoundaboutClause(prevStepInstruction)
    }

    fun englishOrdinal(n: Int): String {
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
        return "$n$suffix"
    }
}
