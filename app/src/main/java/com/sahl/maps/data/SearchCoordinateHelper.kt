package com.sahl.maps.data

import com.sahl.maps.nav.GeoMath
import java.util.Locale

/**
 * Parses decimal geographic coordinates (including Arabic/Persian digits, Arabic decimal/comma
 * separators, optional signs, and BiDi marks), builds exact pinned-location PlaceResult entries
 * without snapping, and deduplicates repeated nearby search results.
 */
object SearchCoordinateHelper {

    const val EXACT_COORD_ID_PREFIX = "exact_coord:"
    const val EXACT_COORD_CATEGORY = "exact_coordinates"
    const val DEFAULT_DEDUP_RADIUS_METERS = 100.0

    private val COORD_PATTERN = Regex(
        """^([+-]?\d+(?:\.\d+)?)\s*([,;]\s*|\s+)([+-]?\d+(?:\.\d+)?)$"""
    )
    private val BIDI_CONTROLS = Regex("""[\u200E\u200F\u061C\u202A-\u202E\u2066-\u2069]""")
    private val ARABIC_DIACRITICS = Regex("""[\u064B-\u065F\u0670\u0640]""")
    private val MULTI_SPACE = Regex("""\s+""")

    fun normalizeDigitsAndSeparators(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - 0x0660)).toChar())
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - 0x06F0)).toChar())
                '\u066B' -> sb.append('.') // Arabic decimal separator
                '\u060C' -> sb.append(',') // Arabic comma
                '\u2212', '\u2013' -> sb.append('-') // Unicode minus / en-dash
                else -> sb.append(ch)
            }
        }
        return BIDI_CONTROLS.replace(sb.toString(), "")
    }

    fun parseCoordinates(raw: String): GeoPoint? {
        var cleaned = normalizeDigitsAndSeparators(raw).trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.startsWith("(") && cleaned.endsWith(")") && cleaned.length >= 2) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        val match = COORD_PATTERN.matchEntire(cleaned) ?: return null
        val latStr = match.groupValues[1]
        val sep = match.groupValues[2]
        val lonStr = match.groupValues[3]

        // Reject bare unsigned integer pairs separated only by spaces (e.g., "20 80").
        val hasCommaOrSemicolon = sep.contains(',') || sep.contains(';')
        val hasDecimal = latStr.contains('.') || lonStr.contains('.')
        val hasSign = latStr.startsWith('+') || latStr.startsWith('-') ||
            lonStr.startsWith('+') || lonStr.startsWith('-')
        if (!hasCommaOrSemicolon && !hasDecimal && !hasSign) return null

        val lat = latStr.toDoubleOrNull() ?: return null
        val lon = lonStr.toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }

    fun formatCoordinates(point: GeoPoint): String =
        String.format(Locale.US, "%.6f, %.6f", point.lat, point.lon)

    fun buildExactCoordPlace(
        point: GeoPoint,
        title: String,
        enrichedArea: String? = null
    ): PlaceResult {
        val coordsText = formatCoordinates(point)
        val area = enrichedArea?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals(coordsText, ignoreCase = true) }
        val subtitle = if (area != null) "$coordsText · $area" else coordsText
        val id = "$EXACT_COORD_ID_PREFIX${String.format(Locale.US, "%.6f,%.6f", point.lat, point.lon)}"
        return PlaceResult(
            id = id,
            name = title,
            address = subtitle,
            point = point,
            category = EXACT_COORD_CATEGORY
        )
    }

    fun isExactCoordPlace(place: PlaceResult): Boolean =
        place.category == EXACT_COORD_CATEGORY || place.id.startsWith(EXACT_COORD_ID_PREFIX)

    fun normalizePlaceName(name: String): String {
        val digitsNorm = normalizeDigitsAndSeparators(name)
        val noDiacritics = ARABIC_DIACRITICS.replace(digitsNorm, "")
        return MULTI_SPACE.replace(noDiacritics.trim(), " ").lowercase(Locale.ROOT)
    }

    fun deduplicatePlaces(
        places: List<PlaceResult>,
        radiusMeters: Double = DEFAULT_DEDUP_RADIUS_METERS
    ): List<PlaceResult> {
        if (places.size <= 1) return places
        val kept = ArrayList<PlaceResult>(places.size)
        val keptNormalizedNames = ArrayList<String>(places.size)
        val keptIds = HashSet<String>(places.size)

        for (candidate in places) {
            if (isExactCoordPlace(candidate)) {
                if (candidate.id.isBlank() || keptIds.add(candidate.id)) {
                    kept.add(candidate)
                    keptNormalizedNames.add(normalizePlaceName(candidate.name))
                }
                continue
            }
            if (candidate.id.isNotBlank() && candidate.id in keptIds) continue

            val normName = normalizePlaceName(candidate.name)
            var isDup = false
            if (normName.isNotEmpty()) {
                for (i in kept.indices) {
                    if (!isExactCoordPlace(kept[i]) &&
                        keptNormalizedNames[i] == normName &&
                        GeoMath.distanceMeters(kept[i].point, candidate.point) <= radiusMeters
                    ) {
                        isDup = true
                        break
                    }
                }
            }
            if (!isDup) {
                kept.add(candidate)
                keptNormalizedNames.add(normName)
                if (candidate.id.isNotBlank()) keptIds.add(candidate.id)
            }
        }
        return kept
    }

    fun mergeWithExactCoordinate(
        exactPlace: PlaceResult?,
        remoteResults: List<PlaceResult>,
        dedupRadiusMeters: Double = DEFAULT_DEDUP_RADIUS_METERS
    ): List<PlaceResult> {
        val dedupedRemote = deduplicatePlaces(remoteResults, dedupRadiusMeters)
        if (exactPlace == null) return dedupedRemote
        return buildList(1 + dedupedRemote.size) {
            add(exactPlace)
            dedupedRemote.forEach { place ->
                if (place.id != exactPlace.id) add(place)
            }
        }
    }
}
