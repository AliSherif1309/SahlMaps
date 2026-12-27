package com.sahl.maps.nav

import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavStep
import com.sahl.maps.data.SearchCoordinateHelper
import java.util.Locale

/**
 * Pure-Kotlin helper for extracting and formatting highway exit numbers consistently
 * across Google Routes API v2, TomTom Routing API, Phone HUD badges, and Android Auto cues.
 */
object HighwayExitHelper {

    private val EN_EXIT_CLAUSE_REGEX = Regex(
        """\b(?:(?:keep\s+(?:right|left)\s+(?:at|for|onto|to\s+take)|take|follow|use|at|for|onto|via|towards?)\s+)?(?:off[- ]?ramp\s+(?:to\s+)?)?exit\s*(?::\s*)?(?:no\.?\s*|number\s+|#\s*)?(\d{1,4}(?:\s*-\s*[A-Za-z]{1,2}|[A-Za-z]{1,2}|\s+[A-Za-z](?=\b))?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val AR_EXIT_CLAUSE_REGEX = Regex(
        """(?:اسلك\s+|خذ\s+|اتجه\s+(?:إلى|الى|نحو)\s+|الزم\s+(?:اليمين|اليسار)\s+(?:عند|باتجاه|نحو|إلى|الى)\s+)?(?:ال)?مخرج\s*(?::\s*)?(?:رقم\s*(?::\s*)?)?(\d{1,4}(?:(?:\s*-\s*[A-Za-z]{1,2}|[A-Za-z]{1,2})|(?:\s*-?\s*[أبجد](?=\s|$|[,،·\-])))?)"""
    )

    private val CLEAN_EXIT_TOKEN_REGEX = Regex(
        """^(\d{1,4}(?:-[A-Za-z]{1,2}|[A-Za-z]{1,2})?)$"""
    )

    private val LEADING_EXIT_PREFIX_REGEX = Regex(
        """^(?:exit\s*(?:no\.?|number|#|:)?\s*|(?:ال)?مخرج\s*(?:رقم\s*)?(?::\s*)?|#\s*)""",
        RegexOption.IGNORE_CASE
    )

    private val ARABIC_CHAR_REGEX = Regex("""[\u0600-\u06FF]""")

    private val EN_SIGNPOST_SPLIT_REGEX = Regex(
        """\b(?:towards?|onto)\s+(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val AR_SIGNPOST_SPLIT_REGEX = Regex(
        """(?:باتجاه|نحو|إلى|الى|على)\s+(.+)$"""
    )

    private val TRAILING_CLAUSE_SPLIT_REGEX = Regex(
        """(?:\s*[,،]\s*(?:destination\b|keep\b|then\b|merge\b|continue\b|stay\b|الوجهة|الزم|ثم|استمر|ابقَ|ابق)\b.*)$""",
        RegexOption.IGNORE_CASE
    )

    private val LEADING_SIGNPOST_EXIT_REGEX = Regex(
        """^(?:(?:take\s+)?exit\s+(?:no\.?\s*|number\s+|#\s*)?\d{1,4}(?:-[A-Za-z]{1,2}|[A-Za-z]{1,2})?|(?:اسلك\s+|خذ\s+)?(?:ال)?مخرج\s*(?:رقم\s*)?\d{1,4}(?:-[A-Za-z]{1,2}|[A-Za-z]{1,2})?)[\s:\-·–—/]+""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Normalizes an explicit exit token (e.g. `" 14b "`, `"Exit 14A"`, `"١٤"`, `"29 B"`) into a clean
     * canonical badge token (`"14B"`, `"14A"`, `"14"`, `"29B"`), or `""` if invalid.
     */
    fun normalizeExitToken(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val digitsNormalized = normalizeArabicIndicDigits(
            SearchCoordinateHelper.normalizeDigitsAndSeparators(raw.trim())
        )
        val stripped = digitsNormalized.replace(LEADING_EXIT_PREFIX_REGEX, "").trim()
        val compact = stripped
            .replace(Regex("""\s+"""), "")
            .replace('أ', 'A')
            .replace('ب', 'B')
            .replace('ج', 'C')
            .replace('د', 'D')
        val match = CLEAN_EXIT_TOKEN_REGEX.matchEntire(compact) ?: return ""
        return match.groupValues[1].uppercase(Locale.ROOT)
    }

    /**
     * Guarantees Western ASCII digits for both Arabic-Indic (`٠-٩`) and Extended Arabic-Indic (`۰-۹`).
     */
    internal fun normalizeArabicIndicDigits(input: String): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Extracts a highway exit number from a localized instruction string (EN & AR).
     * Supports Western digits `0-9`, Arabic-Indic digits `٠-٩`, and lettered exits like `14`, `29B`.
     * Never matches roundabout exits (`ROUNDABOUT` maneuvers or instructions mentioning roundabout/الدوار).
     */
    fun extractFromInstruction(
        instruction: String?,
        maneuver: ManeuverKind? = null
    ): String {
        if (maneuver == ManeuverKind.ROUNDABOUT) return ""
        if (instruction.isNullOrBlank()) return ""
        val normalized = normalizeArabicIndicDigits(
            SearchCoordinateHelper.normalizeDigitsAndSeparators(instruction.trim())
        )
        if (normalized.contains("roundabout", ignoreCase = true) || normalized.contains("الدوار") || normalized.contains("دوار")) {
            return ""
        }
        EN_EXIT_CLAUSE_REGEX.find(normalized)?.let { m ->
            val token = normalizeExitToken(m.groupValues[1])
            if (token.isNotEmpty()) return token
        }
        AR_EXIT_CLAUSE_REGEX.find(normalized)?.let { m ->
            val token = normalizeExitToken(m.groupValues[1])
            if (token.isNotEmpty()) return token
        }
        return ""
    }

    /**
     * Resolves a highway exit number from structured routing fields (TomTom `exitNumber`,
     * `signpostText`, `roadNumbers`) with fallback to localized instruction parsing (Google & TomTom).
     */
    fun resolveExitNumber(
        explicitExitNumber: String? = null,
        signpostText: String? = null,
        instruction: String? = null,
        roadNumbers: List<String> = emptyList(),
        maneuver: ManeuverKind? = null
    ): String {
        if (maneuver == ManeuverKind.ROUNDABOUT) return ""

        val explicit = normalizeExitToken(explicitExitNumber)
        if (explicit.isNotEmpty()) return explicit

        val fromSignpost = extractFromInstruction(signpostText, maneuver)
        if (fromSignpost.isNotEmpty()) return fromSignpost

        for (roadNum in roadNumbers) {
            val fromRoad = extractFromInstruction(roadNum, maneuver)
            if (fromRoad.isNotEmpty()) return fromRoad
        }

        return extractFromInstruction(instruction, maneuver)
    }

    fun resolveStepExitNumber(step: NavStep?): String {
        if (step == null) return ""
        return resolveExitNumber(
            explicitExitNumber = step.exitNumber,
            signpostText = step.signpostText,
            instruction = step.instruction,
            roadNumbers = step.roadNumbers,
            maneuver = step.maneuver
        )
    }

    /**
     * Cleans raw signpost text (removing redundant leading `"Exit 14"` / `"مخرج 14"` tokens
     * and trailing navigation clauses like `"Destination will be on the right"`).
     */
    fun cleanSignpostText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        var text = SearchCoordinateHelper.normalizeDigitsAndSeparators(raw.trim())
        text = text.replace(LEADING_SIGNPOST_EXIT_REGEX, "").trim()
        text = text.replace(TRAILING_CLAUSE_SPLIT_REGEX, "").trim()
        text = text.replace(Regex("""\s+"""), " ")
            .trimStart(',', '،', '·', '-', ':', '/', ' ')
            .trimEnd(',', '،', '·', '-', ':', '.', ' ')
        // Avoid returning a bare exit number as a signpost
        if (CLEAN_EXIT_TOKEN_REGEX.matches(text)) return ""
        return text
    }

    /**
     * Extracts the road / destination signpost text from a localized instruction string (EN & AR),
     * matching everything after `toward` / `towards` / `onto` (EN) or `نحو` / `باتجاه` / `إلى` / `على` (AR).
     */
    fun extractSignpostFromInstruction(
        instruction: String?,
        maneuver: ManeuverKind? = null
    ): String {
        if (maneuver == ManeuverKind.ROUNDABOUT) return ""
        if (instruction.isNullOrBlank()) return ""
        val trimmed = instruction.trim()
        if (trimmed.contains("roundabout", ignoreCase = true) || trimmed.contains("الدوار") || trimmed.contains("دوار")) {
            return ""
        }
        EN_SIGNPOST_SPLIT_REGEX.find(trimmed)?.let { m ->
            val cleaned = cleanSignpostText(m.groupValues[1])
            if (cleaned.isNotEmpty()) return cleaned
        }
        AR_SIGNPOST_SPLIT_REGEX.find(trimmed)?.let { m ->
            val cleaned = cleanSignpostText(m.groupValues[1])
            if (cleaned.isNotEmpty()) return cleaned
        }
        return ""
    }

    /**
     * Resolves the best exit destination / signpost / road label from TomTom structured fields
     * (`signpostText`, `street`, `roadNumbers`) and Google/TomTom instruction clauses.
     */
    fun resolveExitSignpost(
        explicitSignpostText: String? = null,
        street: String? = null,
        roadNumbers: List<String> = emptyList(),
        instruction: String? = null,
        maneuver: ManeuverKind? = null
    ): String {
        if (maneuver == ManeuverKind.ROUNDABOUT) return ""

        val explicit = cleanSignpostText(explicitSignpostText)
        if (explicit.isNotEmpty()) return explicit

        val fromInstruction = extractSignpostFromInstruction(instruction, maneuver)
        if (fromInstruction.isNotEmpty()) return fromInstruction

        val cleanStreet = cleanSignpostText(street)
        if (cleanStreet.isNotEmpty()) return cleanStreet

        val usableRoads = roadNumbers
            .map { cleanSignpostText(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (usableRoads.isNotEmpty()) {
            return usableRoads.joinToString(" / ")
        }

        return ""
    }

    fun resolveStepExitSignpost(step: NavStep?): String {
        if (step == null) return ""
        return resolveExitSignpost(
            explicitSignpostText = step.signpostText,
            street = step.street,
            roadNumbers = step.roadNumbers,
            instruction = step.instruction,
            maneuver = step.maneuver
        )
    }

    /**
     * High-contrast Phone HUD & Android Auto shield badge text (`EXIT 14` / `مخرج 14`).
     */
    fun formatPhoneBadge(exitNumber: String?, isArabic: Boolean): String? {
        val token = normalizeExitToken(exitNumber)
        if (token.isEmpty()) return null
        return if (isArabic) "مخرج $token" else "EXIT $token"
    }

    fun formatPhoneBadge(step: NavStep?, isArabic: Boolean): String? {
        val token = resolveStepExitNumber(step)
        return formatPhoneBadge(token, isArabic)
    }

    /**
     * Compact highway road shield token (e.g. `E11`, `M25`, `Route 55`) for steps without an
     * explicit numbered exit so highway ramps, merges, and forks still display a crisp road shield.
     */
    fun formatRoadShield(step: NavStep?): String? {
        if (step == null || step.maneuver == ManeuverKind.ROUNDABOUT) return null
        val candidate = step.roadNumbers
            .asSequence()
            .map { cleanSignpostText(it) }
            .firstOrNull { it.isNotEmpty() && it.length <= 12 }
        return candidate?.uppercase(Locale.ROOT)
    }

    /**
     * Plain-text fallback for Android Auto `Step.Builder.setCue(...)` combining the exit badge
     * and road/destination signpost (e.g., `EXIT 14 · Al Wakrah / Mesaimeer`).
     */
    fun formatExitCueFallback(step: NavStep?, isArabic: Boolean): String? {
        val badge = formatPhoneBadge(step, isArabic) ?: return null
        val signpost = resolveStepExitSignpost(step)
        return if (signpost.isNotEmpty()) "$badge · $signpost" else badge
    }

    /**
     * Native Android Auto `Step.Builder.setCue(...)` exit label (`Exit 14` / `مخرج 14`).
     */
    fun formatCarCue(exitNumber: String?, isArabic: Boolean): String? {
        val token = normalizeExitToken(exitNumber)
        if (token.isEmpty()) return null
        return if (isArabic) "مخرج $token" else "Exit $token"
    }

    fun formatCarCue(step: NavStep?, isArabic: Boolean): String? {
        val token = resolveStepExitNumber(step)
        return formatCarCue(token, isArabic)
    }

    internal fun inferArabicFromStep(step: NavStep?): Boolean {
        if (step == null) return Locale.getDefault().language.equals("ar", ignoreCase = true)
        return ARABIC_CHAR_REGEX.containsMatchIn(step.instruction) ||
            ARABIC_CHAR_REGEX.containsMatchIn(step.signpostText) ||
            Locale.getDefault().language.equals("ar", ignoreCase = true)
    }
}
