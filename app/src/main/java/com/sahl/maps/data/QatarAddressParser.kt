package com.sahl.maps.data

import java.util.Locale

data class QatarBluePlateQuery(
    val zone: Int,
    val street: Int,
    val building: Int? = null,
    val buildingSuffix: String? = null
) {
    val buildingDisplay: String?
        get() = building?.let { b ->
            if (!buildingSuffix.isNullOrBlank()) "$b$buildingSuffix" else "$b"
        }

    fun toFallbackSearchQuery(): String = if (building != null) {
        "Building $buildingDisplay, Street $street, Zone $zone, Qatar"
    } else {
        "Street $street, Zone $zone, Qatar"
    }
}

/**
 * Parses Qatar Blue Plate (Inwani / عنواني) addresses in Arabic, English, and compact shorthand
 * formats while rejecting coordinates, phone numbers, and plain place names.
 */
object QatarAddressParser {

    private val LABELED_TOKEN_REGEX = Regex(
        """(?:^|(?<=[\s,;:/\-|]))(?:ال)?(building|bldg|bld|villa|street|zone|str|zn|st|z|s|b|منطقه|شارع|مبني|عماره|فيلا|م|ش|ب)(?:\s*[:\-#.]\s*|\s+(?:رقم|no\.?)\s*|\s*)(\d{1,4})([A-Za-zأ-ي])?(?!\d)(?=$|[\s,;:/\-|])""",
        RegexOption.IGNORE_CASE
    )

    private val SHORTHAND_REGEX = Regex(
        """^(\d{1,2})(?:\s*[/,\-·|]\s*|\s+)(\d{1,3})(?:\s*[/,\-·|]\s*|\s+)(\d{1,3})([A-Za-zأ-ي])?$"""
    )

    private val SEPARATORS_AND_SPACE = Regex("""[\s,;:/\-·.|#]+""")

    private val ALLOWED_FILLER_WORDS = setOf(
        "qatar", "doha", "inwani", "blue", "plate", "no",
        "قطر", "الدوحه", "دوحه", "عنواني", "رقم"
    )

    private enum class FieldKind { ZONE, STREET, BUILDING }

    fun parse(raw: String): QatarBluePlateQuery? {
        val normalized = SearchCoordinateHelper.normalizeDigitsAndSeparators(raw).trim()
        if (normalized.isEmpty()) return null
        if (normalized.contains("://") ||
            normalized.startsWith("geo:", ignoreCase = true) ||
            normalized.contains('+')
        ) {
            return null
        }
        if (SearchCoordinateHelper.parseCoordinates(raw) != null) return null

        return parseLabeled(normalized) ?: parseShorthand(normalized)
    }

    private fun parseLabeled(normalized: String): QatarBluePlateQuery? {
        val text = SearchCoordinateHelper.normalizeArabic(normalized)
        val matches = LABELED_TOKEN_REGEX.findAll(text).toList()
        if (matches.size < 2) return null

        var zone: Int? = null
        var street: Int? = null
        var building: Int? = null
        var buildingSuffix: String? = null

        val consumedRanges = ArrayList<IntRange>(matches.size)
        for (match in matches) {
            val label = match.groupValues[1].lowercase(Locale.ROOT)
            val numStr = match.groupValues[2]
            val suffix = match.groupValues[3].uppercase(Locale.ROOT).takeIf { it.isNotEmpty() }
            val value = numStr.toIntOrNull() ?: return null

            val kind = classifyLabel(label) ?: return null
            when (kind) {
                FieldKind.ZONE -> {
                    if (zone != null || suffix != null || value !in 1..99) return null
                    zone = value
                }
                FieldKind.STREET -> {
                    if (street != null || suffix != null || value !in 1..9999) return null
                    street = value
                }
                FieldKind.BUILDING -> {
                    if (building != null || value !in 1..9999) return null
                    building = value
                    buildingSuffix = suffix
                }
            }
            consumedRanges.add(match.range)
        }

        if (zone == null || street == null) return null

        // Verify no stray words or numbers remain outside matched tokens and allowed fillers.
        val leftover = buildString(text.length) {
            var cursor = 0
            for (r in consumedRanges) {
                if (r.first > cursor) append(text, cursor, r.first)
                append(' ')
                cursor = r.last + 1
            }
            if (cursor < text.length) append(text, cursor, text.length)
        }
        val leftoverTokens = SEPARATORS_AND_SPACE.split(leftover.trim())
            .filter { it.isNotEmpty() }
        for (tok in leftoverTokens) {
            if (tok.lowercase(Locale.ROOT) !in ALLOWED_FILLER_WORDS) {
                return null
            }
        }

        return QatarBluePlateQuery(
            zone = zone,
            street = street,
            building = building,
            buildingSuffix = buildingSuffix
        )
    }

    private fun parseShorthand(normalized: String): QatarBluePlateQuery? {
        val match = SHORTHAND_REGEX.matchEntire(normalized) ?: return null
        val zoneStr = match.groupValues[1]
        if (zoneStr.startsWith('0')) return null

        val zone = zoneStr.toIntOrNull() ?: return null
        val street = match.groupValues[2].toIntOrNull() ?: return null
        val building = match.groupValues[3].toIntOrNull() ?: return null
        val suffix = match.groupValues[4].uppercase(Locale.ROOT).takeIf { it.isNotEmpty() }

        if (zone !in 1..99 || street !in 1..9999 || building !in 1..9999) return null

        return QatarBluePlateQuery(
            zone = zone,
            street = street,
            building = building,
            buildingSuffix = suffix
        )
    }

    private fun classifyLabel(label: String): FieldKind? = when (label) {
        "zone", "zn", "z", "منطقه", "م" -> FieldKind.ZONE
        "street", "str", "st", "s", "شارع", "ش" -> FieldKind.STREET
        "building", "bldg", "bld", "villa", "b", "مبني", "عماره", "فيلا", "ب" -> FieldKind.BUILDING
        else -> null
    }
}
