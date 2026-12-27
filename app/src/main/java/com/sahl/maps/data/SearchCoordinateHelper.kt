package com.sahl.maps.data

import com.sahl.maps.nav.GeoMath
import java.util.Locale
import kotlin.math.floor
import kotlin.math.pow

/**
 * Parses decimal, DMS/DDM, `geo:` URI, and Open Location Code (Plus Code) geographic coordinates
 * (including Arabic/Persian digits, Arabic decimal/comma separators, optional signs, and BiDi marks),
 * normalizes Arabic text for search/dedup, builds exact pinned-location PlaceResult entries without
 * snapping, and deduplicates repeated nearby search results.
 */
object SearchCoordinateHelper {

    const val EXACT_COORD_ID_PREFIX = "exact_coord:"
    const val EXACT_COORD_CATEGORY = "exact_coordinates"
    const val DEFAULT_DEDUP_RADIUS_METERS = 100.0

    private const val OLC_ALPHABET = "23456789CFGHJMPQRVWX"
    private const val OLC_PADDING_CHAR = '0'
    private const val OLC_SEPARATOR = '+'
    private val OLC_PAIR_RESOLUTIONS = doubleArrayOf(20.0, 1.0, 0.05, 0.0025, 0.000125)

    private val COORD_PATTERN = Regex(
        """^([+-]?\d+(?:\.\d+)?)\s*([,;]\s*|\s+)([+-]?\d+(?:\.\d+)?)$"""
    )
    private val LABELED_COORD_PREFIX = Regex(
        """^(?:lat(?:itude)?|loc(?:ation)?|coords?|pin|gps|إحداثيات|الاحداثيات|الموقع|موقع)\s*[:=\-]\s*""",
        RegexOption.IGNORE_CASE
    )
    private val LABELED_LON_TOKEN = Regex(
        """[,;\s]+(?:lon(?:gitude)?|lng)\s*[:=\-]\s*""",
        RegexOption.IGNORE_CASE
    )
    private val EMBEDDED_DECIMAL_PAIR = Regex(
        """(?<![\d.])([+-]?\d{1,2}\.\d{3,})\s*[,;]\s*([+-]?\d{1,3}\.\d{3,})(?![\d.])"""
    )
    private val DMS_COMPONENT_PATTERN = Regex(
        """([NSEW]|شمال|جنوب|شرق|غرب|[شجقغ])?\s*(\d{1,3}(?:\.\d+)?)\s*[°º]\s*(?:(\d{1,2}(?:\.\d+)?)\s*['′’]?\s*(?:(\d{1,2}(?:\.\d+)?)\s*(?:"|″|”|'')?)?)?\s*([NSEW]|شمال|جنوب|شرق|غرب|[شجقغ])?""",
        RegexOption.IGNORE_CASE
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

    fun containsArabic(text: String): Boolean =
        text.any { ch -> ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' || ch in '\u08A0'..'\u08FF' }

    fun normalizeArabic(text: String): String {
        val noDiacritics = ARABIC_DIACRITICS.replace(text, "")
        val sb = StringBuilder(noDiacritics.length)
        for (ch in noDiacritics) {
            when (ch) {
                'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                'ة' -> sb.append('ه')
                'ى' -> sb.append('ي')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun parseCoordinates(raw: String, referencePoint: GeoPoint? = null): GeoPoint? {
        return parseDecimalCoordinates(raw)
            ?: parseGeoUri(raw)
            ?: parseDms(raw)
            ?: parsePlusCode(raw, referencePoint)
    }

    private fun parseDecimalCoordinates(raw: String): GeoPoint? {
        var cleaned = normalizeDigitsAndSeparators(raw).trim()
        if (cleaned.isEmpty()) return null
        // Never treat a URL or geo: URI as bare decimal coordinates
        if (cleaned.contains("://") || cleaned.startsWith("geo:", ignoreCase = true)) return null
        if (cleaned.startsWith("(") && cleaned.endsWith(")") && cleaned.length >= 2) {
            cleaned = cleaned.substring(1, cleaned.length - 1).trim()
        }
        cleaned = cleaned
            .replace(LABELED_COORD_PREFIX, "")
            .replace(LABELED_LON_TOKEN, ", ")
            .trim()
        val match = COORD_PATTERN.matchEntire(cleaned)
        if (match != null) {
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
        // Fallback: multi-line or labeled pasted text containing an explicit high-precision lat,lon pair
        // (e.g. "Pinned Location\n25.285447, 51.531040" or "25.2854, 51.5310 Doha")
        val embedded = EMBEDDED_DECIMAL_PAIR.find(cleaned) ?: return null
        val lat = embedded.groupValues[1].toDoubleOrNull() ?: return null
        val lon = embedded.groupValues[2].toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }

    fun parseGeoUri(raw: String): GeoPoint? {
        val cleaned = normalizeDigitsAndSeparators(raw).trim()
        if (!cleaned.startsWith("geo:", ignoreCase = true)) return null
        val body = cleaned.substring(4)
        val qIdx = body.indexOf('?')
        val coordPart = (if (qIdx >= 0) body.substring(0, qIdx) else body).trim()
        val queryPart = if (qIdx >= 0) body.substring(qIdx + 1) else ""

        val parts = coordPart.split(',')
        if (parts.size >= 2) {
            val lat = parts[0].trim().toDoubleOrNull()
            val lon = parts[1].trim().toDoubleOrNull()
            if (lat != null && lon != null && lat.isFinite() && lon.isFinite() &&
                lat in -90.0..90.0 && lon in -180.0..180.0 &&
                !(lat == 0.0 && lon == 0.0)
            ) {
                return GeoPoint(lat, lon)
            }
        }

        // Check geo:0,0?q=lat,lon(Label)
        if (queryPart.isNotBlank()) {
            for (param in queryPart.split('&')) {
                val eq = param.indexOf('=')
                if (eq <= 0) continue
                val key = param.substring(0, eq).trim().lowercase(Locale.ROOT)
                if (key == "q") {
                    val value = param.substring(eq + 1).trim()
                    val decoded = runCatching { java.net.URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
                    val parenIdx = decoded.indexOf('(')
                    val coordCandidate = if (parenIdx > 0) decoded.substring(0, parenIdx).trim() else decoded
                    parseDecimalCoordinates(coordCandidate)?.let { return it }
                }
            }
        }
        return null
    }

    fun parseDms(raw: String): GeoPoint? {
        val cleaned = normalizeDigitsAndSeparators(raw).trim()
        if (!cleaned.contains('°') && !cleaned.contains('º')) return null

        val matches = DMS_COMPONENT_PATTERN.findAll(cleaned).toList()
        if (matches.size != 2) return null
        val between = cleaned.substring(matches[0].range.last + 1, matches[1].range.first).trim()
        val before = cleaned.substring(0, matches[0].range.first).trim()
        val after = cleaned.substring(matches[1].range.last + 1).trim()
        if (before.isNotEmpty() || after.isNotEmpty()) return null
        if (between.isNotEmpty() && between != "," && between != ";") return null

        val first = parseDmsMatch(matches[0]) ?: return null
        val second = parseDmsMatch(matches[1]) ?: return null

        val (lat, lon) = when {
            first.isLat && !second.isLat -> first.value to second.value
            !first.isLat && second.isLat -> second.value to first.value
            else -> return null
        }
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }

    private data class DmsComponent(val value: Double, val isLat: Boolean)

    private fun normalizeCompassDirection(raw: String): String = when (raw.trim().uppercase(Locale.ROOT)) {
        "N", "ش", "شمال" -> "N"
        "S", "ج", "جنوب" -> "S"
        "E", "ق", "شرق" -> "E"
        "W", "غ", "غرب" -> "W"
        else -> ""
    }

    private fun parseDmsMatch(match: MatchResult): DmsComponent? {
        val prefixDir = normalizeCompassDirection(match.groupValues[1])
        val degStr = match.groupValues[2]
        val minStr = match.groupValues[3]
        val secStr = match.groupValues[4]
        val suffixDir = normalizeCompassDirection(match.groupValues[5])

        val dir = when {
            prefixDir.isNotEmpty() && suffixDir.isNotEmpty() && prefixDir != suffixDir -> return null
            prefixDir.isNotEmpty() -> prefixDir
            suffixDir.isNotEmpty() -> suffixDir
            else -> return null
        }

        val deg = degStr.toDoubleOrNull() ?: return null
        val min = if (minStr.isEmpty()) 0.0 else (minStr.toDoubleOrNull() ?: return null)
        val sec = if (secStr.isEmpty()) 0.0 else (secStr.toDoubleOrNull() ?: return null)
        if (!deg.isFinite() || !min.isFinite() || !sec.isFinite()) return null
        if (min >= 60.0 || sec >= 60.0) return null
        if (minStr.isNotEmpty() && deg != floor(deg)) return null
        if (secStr.isNotEmpty() && min != floor(min)) return null

        val absVal = deg + min / 60.0 + sec / 3600.0
        val signed = if (dir == "S" || dir == "W") -absVal else absVal
        val isLat = dir == "N" || dir == "S"
        return DmsComponent(signed, isLat)
    }

    fun parsePlusCode(raw: String, referencePoint: GeoPoint? = null): GeoPoint? {
        val trimmed = normalizeDigitsAndSeparators(raw).trim()
        if (trimmed.isEmpty()) return null
        // Google Maps often copies Plus Codes with a trailing city/locality name (e.g. "7HQH7GPJ+5C Doha" or "7GPJ+5C الدوحة")
        val firstToken = trimmed.split(Regex("""[\s,،]+"""), limit = 2).firstOrNull()?.trim().orEmpty()
        val cleaned = firstToken.uppercase(Locale.ROOT)
        if (cleaned.isEmpty()) return null
        val plusIdx = cleaned.indexOf(OLC_SEPARATOR)
        if (plusIdx < 0 || cleaned.indexOf(OLC_SEPARATOR, plusIdx + 1) >= 0) return null
        if (plusIdx > 8 || plusIdx % 2 != 0 || plusIdx < 2) return null
        // Require at least 4 chars before '+' when trailing locality text is present so ordinary text like "2+2 rooms" never matches
        val hasTrailingLocality = firstToken.length < trimmed.length
        if (hasTrailingLocality && plusIdx < 4) return null

        val afterPlus = cleaned.substring(plusIdx + 1)
        if (afterPlus.length == 1 || afterPlus.length > 5) return null

        val beforePlus = cleaned.substring(0, plusIdx)
        val hasPadding = beforePlus.contains(OLC_PADDING_CHAR)
        if (hasPadding) {
            if (plusIdx != 8 || afterPlus.isNotEmpty()) return null
            val firstPad = beforePlus.indexOf(OLC_PADDING_CHAR)
            if (firstPad < 2 || firstPad % 2 != 0) return null
            for (i in firstPad until beforePlus.length) {
                if (beforePlus[i] != OLC_PADDING_CHAR) return null
            }
            for (i in 0 until firstPad) {
                if (OLC_ALPHABET.indexOf(beforePlus[i]) < 0) return null
            }
        } else {
            if (!beforePlus.all { OLC_ALPHABET.indexOf(it) >= 0 }) return null
        }
        if (!afterPlus.all { OLC_ALPHABET.indexOf(it) >= 0 }) return null

        return if (plusIdx == 8) {
            decodeFullPlusCode(cleaned)
        } else {
            val ref = referencePoint ?: return null
            recoverAndDecodeShortPlusCode(cleaned, plusIdx, ref)
        }
    }

    private fun decodeFullPlusCode(code: String): GeoPoint? {
        val clean = code.replace("+", "")
        if (clean.length < 2) return null

        val firstLat = OLC_ALPHABET.indexOf(clean[0])
        val firstLon = OLC_ALPHABET.indexOf(clean[1])
        if (firstLat < 0 || firstLon < 0) return null
        if (firstLat * 20.0 >= 180.0 || firstLon * 20.0 >= 360.0) return null

        var lat = 0.0
        var lon = 0.0
        var latRes = 400.0
        var lonRes = 400.0

        val pairDigits = minOf(clean.length, 10)
        var i = 0
        while (i + 1 < pairDigits) {
            if (clean[i] == OLC_PADDING_CHAR) break
            val latDigit = OLC_ALPHABET.indexOf(clean[i])
            val lonDigit = OLC_ALPHABET.indexOf(clean[i + 1])
            if (latDigit < 0 || lonDigit < 0) return null
            val stepRes = OLC_PAIR_RESOLUTIONS[i / 2]
            lat += latDigit * stepRes
            lon += lonDigit * stepRes
            latRes = stepRes
            lonRes = stepRes
            i += 2
        }

        for (j in 10 until clean.length) {
            val digit = OLC_ALPHABET.indexOf(clean[j])
            if (digit < 0) return null
            val row = digit / 4
            val col = digit % 4
            latRes /= 5.0
            lonRes /= 4.0
            lat += row * latRes
            lon += col * lonRes
        }

        val centerLat = ((lat - 90.0) + latRes / 2.0).coerceIn(-90.0, 90.0)
        var centerLon = (lon - 180.0) + lonRes / 2.0
        while (centerLon > 180.0) centerLon -= 360.0
        while (centerLon < -180.0) centerLon += 360.0
        return GeoPoint(centerLat, centerLon)
    }

    private fun recoverAndDecodeShortPlusCode(
        shortCode: String,
        plusIdx: Int,
        referencePoint: GeoPoint
    ): GeoPoint? {
        val paddingLength = 8 - plusIdx
        val refPrefix = encodeOlcPrefix(referencePoint.lat, referencePoint.lon, paddingLength)
        val fullCode = refPrefix + shortCode
        val decoded = decodeFullPlusCode(fullCode) ?: return null

        val resolution = 20.0.pow(2.0 - paddingLength / 2.0)
        var lat = decoded.lat
        var lon = decoded.lon

        val latDiff = lat - referencePoint.lat
        if (latDiff > resolution / 2.0 && lat - resolution >= -90.0) {
            lat -= resolution
        } else if (latDiff < -resolution / 2.0 && lat + resolution <= 90.0) {
            lat += resolution
        }

        val lonDiff = lon - referencePoint.lon
        if (lonDiff > resolution / 2.0) {
            lon -= resolution
        } else if (lonDiff < -resolution / 2.0) {
            lon += resolution
        }
        while (lon > 180.0) lon -= 360.0
        while (lon < -180.0) lon += 360.0

        return GeoPoint(lat.coerceIn(-90.0, 90.0), lon)
    }

    private fun encodeOlcPrefix(latitude: Double, longitude: Double, length: Int): String {
        var lat = (latitude.coerceIn(-90.0, 90.0) + 90.0)
        if (lat >= 180.0) lat = 180.0 - 1e-9
        var lon = longitude + 180.0
        while (lon < 0.0) lon += 360.0
        while (lon >= 360.0) lon -= 360.0

        val sb = StringBuilder(length)
        var pair = 0
        while (sb.length < length) {
            val res = OLC_PAIR_RESOLUTIONS[pair]
            val latIdx = floor(lat / res).toInt().coerceIn(0, 19)
            val lonIdx = floor(lon / res).toInt().coerceIn(0, 19)
            sb.append(OLC_ALPHABET[latIdx])
            sb.append(OLC_ALPHABET[lonIdx])
            lat -= latIdx * res
            lon -= lonIdx * res
            pair++
        }
        return sb.toString()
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

    private fun isPinnedPlace(place: PlaceResult): Boolean =
        isExactCoordPlace(place) || QatarInwaniClient.isBluePlatePlace(place)

    fun normalizePlaceName(name: String): String {
        val digitsNorm = normalizeDigitsAndSeparators(name)
        val arabicNorm = normalizeArabic(digitsNorm)
        return MULTI_SPACE.replace(arabicNorm.trim(), " ").lowercase(Locale.ROOT)
    }

    fun sanitizeSubtitle(place: PlaceResult): PlaceResult {
        if (place.address.isBlank()) return place
        return if (normalizePlaceName(place.address) == normalizePlaceName(place.name)) {
            place.copy(address = "")
        } else {
            place
        }
    }

    fun deduplicatePlaces(
        places: List<PlaceResult>,
        radiusMeters: Double = DEFAULT_DEDUP_RADIUS_METERS
    ): List<PlaceResult> {
        if (places.size <= 1) return places.map { if (isPinnedPlace(it)) it else sanitizeSubtitle(it) }
        val kept = ArrayList<PlaceResult>(places.size)
        val keptNormalizedNames = ArrayList<String>(places.size)
        val keptIds = HashSet<String>(places.size)

        for (rawCandidate in places) {
            if (isPinnedPlace(rawCandidate)) {
                if (rawCandidate.id.isBlank() || keptIds.add(rawCandidate.id)) {
                    kept.add(rawCandidate)
                    keptNormalizedNames.add(normalizePlaceName(rawCandidate.name))
                }
                continue
            }
            val candidate = sanitizeSubtitle(rawCandidate)
            if (candidate.id.isNotBlank() && candidate.id in keptIds) continue

            val normName = normalizePlaceName(candidate.name)
            var dupIndex = -1
            if (normName.isNotEmpty()) {
                for (i in kept.indices) {
                    if (!isPinnedPlace(kept[i]) &&
                        !kept[i].needsCoordinatesLookup &&
                        !candidate.needsCoordinatesLookup &&
                        keptNormalizedNames[i] == normName &&
                        GeoMath.distanceMeters(kept[i].point, candidate.point) <= radiusMeters
                    ) {
                        dupIndex = i
                        break
                    }
                }
            }
            if (dupIndex >= 0) {
                val existing = kept[dupIndex]
                val betterAddress = if (candidate.address.length > existing.address.length) {
                    candidate.address
                } else {
                    existing.address
                }
                val betterCategory = existing.category ?: candidate.category
                val betterPhone = existing.phone ?: candidate.phone
                val betterWebsite = existing.website ?: candidate.website
                val betterHours = if (existing.openingHours.isNotEmpty()) existing.openingHours else candidate.openingHours
                val betterBrand = existing.brand ?: candidate.brand
                if (
                    betterAddress != existing.address ||
                    betterCategory != existing.category ||
                    betterPhone != existing.phone ||
                    betterWebsite != existing.website ||
                    betterHours != existing.openingHours ||
                    betterBrand != existing.brand
                ) {
                    kept[dupIndex] = existing.copy(
                        address = betterAddress,
                        category = betterCategory,
                        phone = betterPhone,
                        website = betterWebsite,
                        openingHours = betterHours,
                        brand = betterBrand
                    )
                }
            } else {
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

    private val COMMON_AR_LATIN_ALIASES: Map<String, List<String>> = mapOf(
        "مشيرب" to listOf("msheireb", "mshereb", "musheireb", "mushaireb"),
        "سوق" to listOf("souq", "suq", "souk"),
        "كورنيش" to listOf("corniche", "kornish", "cornish"),
        "لوسيل" to listOf("lusail", "losail"),
        "الدوحة" to listOf("doha", "addoha"),
        "دوحة" to listOf("doha"),
        "الوكرة" to listOf("wakrah", "wakram", "alwakrah", "wakra"),
        "وكرة" to listOf("wakrah", "wakra"),
        "اللؤلؤة" to listOf("pearl", "alluluah", "lulu"),
        "كتارا" to listOf("katara"),
        "الريان" to listOf("rayyan", "alrayyan"),
        "الخور" to listOf("khor", "alkhor"),
        "مطار" to listOf("airport", "hamad"),
        "مستشفى" to listOf("hospital"),
        "مسجد" to listOf("mosque", "masjid"),
        "جامع" to listOf("mosque", "jami"),
        "مول" to listOf("mall"),
        "فندق" to listOf("hotel"),
        "جامعة" to listOf("university"),
        "مدرسة" to listOf("school"),
        "محطة" to listOf("station", "petrol", "fuel"),
        "وقود" to listOf("fuel", "petrol", "woqod"),
        "صيدلية" to listOf("pharmacy"),
        "مقهى" to listOf("cafe", "coffee"),
        "مطعم" to listOf("restaurant")
    )

    /**
     * Transliterates Arabic text into a normalized lowercase Latin representation
     * so cross-script queries like "mshereb" <-> "مشيرب" or "souq" <-> "سوق" match reliably.
     */
    fun transliterateArabicToLatin(input: String): String {
        val norm = normalizeArabic(normalizeDigitsAndSeparators(input)).trim()
        if (norm.isEmpty()) return ""
        val sb = StringBuilder(norm.length * 2)
        for (ch in norm) {
            when (ch) {
                'ا' -> sb.append('a')
                'ب' -> sb.append('b')
                'ت' -> sb.append('t')
                'ث' -> sb.append("th")
                'ج' -> sb.append('j')
                'ح' -> sb.append('h')
                'خ' -> sb.append("kh")
                'د' -> sb.append('d')
                'ذ' -> sb.append("dh")
                'ر' -> sb.append('r')
                'ز' -> sb.append('z')
                'س' -> sb.append('s')
                'ش' -> sb.append("sh")
                'ص' -> sb.append('s')
                'ض' -> sb.append('d')
                'ط' -> sb.append('t')
                'ظ' -> sb.append('z')
                'ع' -> sb.append('a')
                'غ' -> sb.append("gh")
                'ف' -> sb.append('f')
                'ق' -> sb.append('q')
                'ك' -> sb.append('k')
                'ل' -> sb.append('l')
                'م' -> sb.append('m')
                'ن' -> sb.append('n')
                'ه' -> sb.append('h')
                'و' -> sb.append('w')
                'ي' -> sb.append('y')
                'ؤ' -> sb.append('w')
                'ئ' -> sb.append('y')
                'ء' -> Unit
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return MULTI_SPACE.replace(sb.toString().trim(), " ")
    }

    private fun consonantSkeleton(latin: String): String {
        val sb = StringBuilder(latin.length)
        var prev = '\u0000'
        for (ch in latin.lowercase(Locale.ROOT)) {
            if (ch == 'a' || ch == 'e' || ch == 'i' || ch == 'o' || ch == 'u' || ch == 'y' || ch == 'w' || ch == 'h' || ch == ' ' || ch == '-' || ch == '_') {
                if (sb.isEmpty() && (ch == 'y' || ch == 'w' || ch == 'h')) {
                    sb.append(ch)
                    prev = ch
                }
                continue
            }
            val folded = when (ch) {
                'k', 'c' -> 'q'
                'p' -> 'b'
                else -> ch
            }
            if (folded != prev) {
                sb.append(folded)
                prev = folded
            }
        }
        return sb.toString()
    }

    private fun stripArabicArticle(token: String): String =
        if (token.startsWith("ال") && token.length > 3) token.substring(2) else token

    private fun boundedLevenshtein(a: String, b: String, maxDistance: Int): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > maxDistance) return maxDistance + 1
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                val v = minOf(
                    cur[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxDistance) return maxDistance + 1
            System.arraycopy(cur, 0, prev, 0, prev.size)
        }
        return prev[b.length]
    }

    /**
     * Computes a fuzzy relevance score (0 = no match, higher = better match, up to 100)
     * supporting exact/prefix matches, Arabic<->English transliteration aliases, consonant
     * skeleton matching, and bounded Levenshtein typo tolerance (1-2 chars).
     */
    fun fuzzyScore(query: String, target: String): Int {
        val normQ = normalizePlaceName(query)
        val normT = normalizePlaceName(target)
        if (normQ.isEmpty() || normT.isEmpty()) return 0
        if (normT == normQ) return 100
        if (normT.startsWith(normQ)) return 92
        if (normT.contains(normQ)) return 82

        val qTokens = normQ.split(' ').filter { it.length >= 2 }
        val tTokens = normT.split(' ').filter { it.isNotEmpty() }
        if (qTokens.isEmpty() || tTokens.isEmpty()) return 0

        var matchedScore = 0
        for (qt in qTokens) {
            val bestToken = tTokens.maxOfOrNull { tt -> scoreTokenPair(qt, tt) } ?: 0
            if (bestToken == 0) return 0
            matchedScore += bestToken
        }
        return (matchedScore / qTokens.size).coerceIn(0, 99)
    }

    private fun scoreTokenPair(qt: String, tt: String): Int {
        if (tt == qt) return 96
        if (tt.startsWith(qt)) return 88
        if (tt.contains(qt) && qt.length >= 3) return 76

        // Known Arabic <-> English alias matching in both directions
        val qtNoAl = stripArabicArticle(qt)
        val ttNoAl = stripArabicArticle(tt)
        val qtAliases = COMMON_AR_LATIN_ALIASES[qt] ?: COMMON_AR_LATIN_ALIASES[qtNoAl]
        if (qtAliases != null && qtAliases.any { tt == it || tt.startsWith(it) || it.startsWith(tt) }) {
            return 84
        }
        val ttAliases = COMMON_AR_LATIN_ALIASES[tt] ?: COMMON_AR_LATIN_ALIASES[ttNoAl]
        if (ttAliases != null && ttAliases.any { qt == it || qt.startsWith(it) || it.startsWith(qt) || boundedLevenshtein(qt, it, 1) <= 1 }) {
            return 84
        }

        // Cross-script transliteration comparison
        val qLatin = if (containsArabic(qt)) transliterateArabicToLatin(qtNoAl) else qt.lowercase(Locale.ROOT)
        val tLatin = if (containsArabic(tt)) transliterateArabicToLatin(ttNoAl) else tt.lowercase(Locale.ROOT)
        if (qLatin.isNotEmpty() && tLatin.isNotEmpty()) {
            if (tLatin == qLatin) return 82
            if (tLatin.startsWith(qLatin) && qLatin.length >= 3) return 75
            val qSkel = consonantSkeleton(qLatin)
            val tSkel = consonantSkeleton(tLatin)
            if (qSkel.length >= 3 && tSkel.length >= 3) {
                if (qSkel == tSkel) return 74
                if (tSkel.startsWith(qSkel)) return 66
                if (boundedLevenshtein(qSkel, tSkel, 1) <= 1) return 58
            }
            val maxEdits = if (minOf(qLatin.length, tLatin.length) >= 5) 2 else 1
            if (minOf(qLatin.length, tLatin.length) >= 3) {
                val dist = boundedLevenshtein(qLatin, tLatin, maxEdits)
                if (dist == 1) return 68
                if (dist == 2) return 56
            }
        }
        return 0
    }
}
