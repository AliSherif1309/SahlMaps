package com.sahl.maps.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * Imports Google Maps Takeout saved lists from `.zip`, `Saved Places.json`, and `Takeout/Saved` CSV files.
 *
 * Highlights:
 * - Direct in-memory `.zip` scanning for `Saved Places.json` and `Takeout/Saved` CSV files
 * - Strict Google Maps URL filter (`google.com/maps`, `maps.google.com`, `maps.app.goo.gl`)
 * - Full RFC-4180 multiline quoted CSV parser with BiDi control character stripping
 * - Smart display naming (uses `Note` when `Title` is a Plus Code, DMS, or raw coordinates)
 * - Direct coordinate extraction (`/maps/search/<lat>,<lng>`, `@<lat>,<lng>`, `!3d<lat>!4d<lng>`, `q=<lat>,<lng>`)
 * - Rate-limited async Hex-CID resolution via [SearchLinkResolver] and Google Places Text Search
 * - Auto-assigns CSV list names as Favorite `favoriteCategory` (mapping generic names to `""`)
 * - Non-destructive deduplication where existing Favorites, Home, and Work always win
 */
object GoogleTakeoutImporter {

    private const val MAX_ZIP_ENTRY_BYTES = 20 * 1024 * 1024
    private const val DEFAULT_RATE_LIMIT_MS = 150L

    private val BIDI_AND_BOM_REGEX = Regex("""[\uFEFF\u200E\u200F\u061C\u202A-\u202E\u2066-\u2069]""")
    private val MULTI_WHITESPACE_REGEX = Regex("""\s+""")

    // Open Location Code (Plus Code) full or short token, optionally followed by a locality (e.g. "7GP4+C9" or "7GP4+C9 Doha")
    private val PLUS_CODE_TITLE_REGEX = Regex(
        """^[23456789CFGHJMPQRVWX]{2,8}\+[23456789CFGHJMPQRVWX]{2,5}(?:[\s,].*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val BANG_3D4D_REGEX = Regex("""!3d([+-]?\d+(?:\.\d+)?)!4d([+-]?\d+(?:\.\d+)?)""")
    private val MAPS_SEARCH_OR_PLACE_COORD_REGEX = Regex(
        """/maps/(?:search|place)/([+-]?\d+(?:\.\d+)?)(?:%2C|,)(?:\s|%20|\+)*([+-]?\d+(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val AT_COORDS_REGEX = Regex("""@([+-]?\d+(?:\.\d+)?),([+-]?\d+(?:\.\d+)?)""")
    private val QUERY_COORD_REGEX = Regex(
        """[?&](?:q|query|ll)=([+-]?\d+(?:\.\d+)?)(?:%2C|,)(?:\s|%20|\+)*([+-]?\d+(?:\.\d+)?)""",
        RegexOption.IGNORE_CASE
    )
    private val HEX_CID_REGEX = Regex("""!1s(0x[0-9a-fA-F]+:0x[0-9a-fA-F]+)""")
    private val NUMERIC_CID_REGEX = Regex("""[?&]cid=(\d+)""", RegexOption.IGNORE_CASE)
    private val PLACE_PATH_NAME_REGEX = Regex("""/maps/place/([^/?#]+)""", RegexOption.IGNORE_CASE)
    private val SPLIT_URL_LAT_TAIL_REGEX = Regex(
        """(?:/maps/(?:search|place)/|@|[?&](?:q|query|ll)=)[+-]?\d+(?:\.\d+)?$""",
        RegexOption.IGNORE_CASE
    )
    private val SPLIT_URL_LON_HEAD_REGEX = Regex("""^[+-]?\d+(?:\.\d+)?(?:[/,?&#].*)?$""")

    private val GENERIC_LIST_NAMES = setOf(
        "favourite places",
        "favorite places",
        "saved places",
        "default list"
    )

    data class ParsedCandidate(
        val name: String,
        val address: String = "",
        val point: GeoPoint? = null,
        val url: String? = null,
        val cid: String? = null,
        val favoriteCategory: String = "",
        val note: String? = null,
        val rawTitle: String = name
    )

    data class ParsedBatch(
        val candidates: List<ParsedCandidate>,
        val skippedNonMapsRows: Int
    )

    data class TakeoutImportReport(
        val importedCount: Int,
        val skippedDuplicates: Int,
        val unresolvedCount: Int,
        val skippedNonMapsRows: Int,
        val categoriesImported: Set<String>
    )

    // ------------------------------------------------------------------ Sanitization & classification

    fun stripInvisibleAndNormalize(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val noBidi = BIDI_AND_BOM_REGEX.replace(raw, "")
        return MULTI_WHITESPACE_REGEX.replace(noBidi.trim(), " ").trim()
    }

    fun isGoogleMapsUrl(rawUrl: String?): Boolean {
        val cleaned = stripInvisibleAndNormalize(rawUrl)
        if (cleaned.isEmpty()) return false
        val lower = cleaned.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        return lower.contains("google.com/maps") ||
            lower.contains("maps.google.com") ||
            lower.contains("maps.app.goo.gl")
    }

    fun categoryFromCsvFilename(fileName: String?): String {
        val base = fileName
            ?.replace('\\', '/')
            ?.substringAfterLast('/')
            ?.let { name ->
                when {
                    name.endsWith(".csv", ignoreCase = true) -> name.dropLast(4)
                    name.endsWith(".json", ignoreCase = true) -> name.dropLast(5)
                    else -> name
                }
            }
            ?.let { stripInvisibleAndNormalize(it) }
            .orEmpty()
        if (base.isEmpty()) return ""
        return if (base.lowercase(Locale.ROOT) in GENERIC_LIST_NAMES) "" else base
    }

    fun isPlusCodeOrDmsTitle(rawTitle: String): Boolean {
        val cleaned = stripInvisibleAndNormalize(rawTitle)
        if (cleaned.isEmpty()) return false
        if (SearchCoordinateHelper.parseDms(cleaned) != null) return true
        if (PLUS_CODE_TITLE_REGEX.matches(cleaned)) return true
        val firstToken = cleaned.substringBefore(' ').substringBefore(',')
        if (firstToken.contains('+') &&
            SearchCoordinateHelper.parsePlusCode(firstToken, GeoPoint(0.0, 0.0)) != null
        ) {
            return true
        }
        if (SearchCoordinateHelper.parseCoordinates(cleaned) != null) return true
        return false
    }

    fun resolveDisplayName(
        rawTitle: String,
        rawNote: String,
        urlFallbackLabel: String? = null
    ): String {
        val cleanTitle = stripInvisibleAndNormalize(rawTitle)
        val cleanNote = stripInvisibleAndNormalize(rawNote)
        val cleanUrlLabel = stripInvisibleAndNormalize(urlFallbackLabel)
        if (cleanTitle.isEmpty()) {
            return cleanNote.ifBlank { cleanUrlLabel }
        }
        if (isPlusCodeOrDmsTitle(cleanTitle) && cleanNote.isNotEmpty()) {
            return cleanNote
        }
        return cleanTitle
    }

    fun extractPlaceCid(url: String?): String? {
        if (url.isNullOrBlank()) return null
        HEX_CID_REGEX.find(url)?.groupValues?.getOrNull(1)?.let { return it.lowercase(Locale.ROOT) }
        NUMERIC_CID_REGEX.find(url)?.groupValues?.getOrNull(1)?.let { return "cid_$it" }
        return null
    }

    fun extractUrlPlaceLabel(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val rawPath = runCatching { URL(url).path }.getOrNull() ?: url
        val encoded = PLACE_PATH_NAME_REGEX.find(rawPath)?.groupValues?.getOrNull(1) ?: return null
        val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded)
        val cleaned = stripInvisibleAndNormalize(decoded.replace('+', ' '))
        if (cleaned.isEmpty() || isPlusCodeOrDmsTitle(cleaned)) return null
        return cleaned
    }

    fun extractCoordinatesFromMapsUrl(url: String?): GeoPoint? {
        if (url.isNullOrBlank()) return null
        val decoded = runCatching { URLDecoder.decode(url, "UTF-8") }.getOrDefault(url)

        // 1. Exact pin !3d<lat>!4d<lng>
        BANG_3D4D_REGEX.find(decoded)?.let { m ->
            validPoint(m.groupValues[1], m.groupValues[2])?.let { return it }
        }
        // 2. /maps/search/<lat>,<lng> or /maps/place/<lat>,<lng>
        MAPS_SEARCH_OR_PLACE_COORD_REGEX.find(url)?.let { m ->
            validPoint(m.groupValues[1], m.groupValues[2])?.let { return it }
        }
        MAPS_SEARCH_OR_PLACE_COORD_REGEX.find(decoded)?.let { m ->
            validPoint(m.groupValues[1], m.groupValues[2])?.let { return it }
        }
        // 3. q=<lat>,<lng> / query=<lat>,<lng> / ll=<lat>,<lng>
        QUERY_COORD_REGEX.find(url)?.let { m ->
            validPoint(m.groupValues[1], m.groupValues[2])?.let { return it }
        }
        QUERY_COORD_REGEX.find(decoded)?.let { m ->
            validPoint(m.groupValues[1], m.groupValues[2])?.let { return it }
        }
        // 4. Viewport @<lat>,<lng>
        AT_COORDS_REGEX.find(decoded)?.let { m ->
            validPoint(m.groupValues[1], m.groupValues[2])?.let { return it }
        }
        // 5. Fallback to SearchLinkResolver direct extraction
        val resolved = SearchLinkResolver.extractFromUrl(url)
        if (resolved is LinkResolution.ExactCoordinate && isValidPoint(resolved.point)) {
            return resolved.point
        }
        return null
    }

    // ------------------------------------------------------------------ RFC-4180 CSV parser

    /**
     * Strict RFC-4180 CSV parser supporting multiline quoted fields, escaped `""`,
     * CR/LF/CRLF line endings, UTF-8 BOM, and BiDi stripping.
     */
    fun parseRfc4180Csv(rawText: String): List<List<String>> {
        val text = if (rawText.startsWith("\uFEFF")) rawText.substring(1) else rawText
        val rows = ArrayList<List<String>>()
        val currentRow = ArrayList<String>()
        val field = StringBuilder()
        var inQuotes = false
        var fieldStarted = false
        var i = 0
        val n = text.length

        while (i < n) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < n && text[i + 1] == '"') {
                        field.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                        i++
                        continue
                    }
                } else {
                    field.append(ch)
                    i++
                    continue
                }
            } else {
                when (ch) {
                    '"' -> {
                        if (!fieldStarted && field.isEmpty()) {
                            inQuotes = true
                            fieldStarted = true
                        } else {
                            field.append('"')
                        }
                        i++
                    }
                    ',' -> {
                        currentRow.add(stripInvisibleAndNormalize(field.toString()))
                        field.setLength(0)
                        fieldStarted = false
                        i++
                    }
                    '\r' -> {
                        currentRow.add(stripInvisibleAndNormalize(field.toString()))
                        field.setLength(0)
                        fieldStarted = false
                        if (currentRow.any { it.isNotEmpty() }) {
                            rows.add(ArrayList(currentRow))
                        }
                        currentRow.clear()
                        i += if (i + 1 < n && text[i + 1] == '\n') 2 else 1
                    }
                    '\n' -> {
                        currentRow.add(stripInvisibleAndNormalize(field.toString()))
                        field.setLength(0)
                        fieldStarted = false
                        if (currentRow.any { it.isNotEmpty() }) {
                            rows.add(ArrayList(currentRow))
                        }
                        currentRow.clear()
                        i++
                    }
                    else -> {
                        field.append(ch)
                        if (!ch.isWhitespace()) fieldStarted = true
                        i++
                    }
                }
            }
        }

        if (field.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(stripInvisibleAndNormalize(field.toString()))
            if (currentRow.any { it.isNotEmpty() }) {
                rows.add(currentRow)
            }
        }
        return rows
    }

    fun parseCsvList(csvText: String, fileName: String?): ParsedBatch {
        val rows = parseRfc4180Csv(csvText)
        if (rows.isEmpty()) return ParsedBatch(emptyList(), 0)

        // Locate header row (Title, Note, URL, ...)
        var headerIdx = -1
        var titleCol = -1
        var noteCol = -1
        var urlCol = -1
        var commentCol = -1

        for (rIdx in 0 until minOf(rows.size, 5)) {
            val cols = rows[rIdx].map { it.lowercase(Locale.ROOT) }
            val uIdx = cols.indexOfFirst { it == "url" || it == "google maps url" || it == "link" }
            val tIdx = cols.indexOfFirst { it == "title" || it == "name" }
            if (uIdx >= 0 && tIdx >= 0) {
                headerIdx = rIdx
                titleCol = tIdx
                urlCol = uIdx
                noteCol = cols.indexOfFirst { it == "note" }
                commentCol = cols.indexOfFirst { it == "comment" }
                break
            }
        }
        if (headerIdx < 0) return ParsedBatch(emptyList(), 0)

        val category = categoryFromCsvFilename(fileName)
        val candidates = ArrayList<ParsedCandidate>()
        var skippedNonMaps = 0

        for (rIdx in (headerIdx + 1) until rows.size) {
            val row = rows[rIdx]
            if (row.all { it.isEmpty() }) continue

            var rawUrl = row.getOrNull(urlCol).orEmpty()
            // Rejoin unquoted Google Maps URLs split at the lat,lng comma (e.g. /maps/search/25.2912,51.5223)
            var extraUrlSplits = 0
            if (isGoogleMapsUrl(rawUrl) &&
                extractCoordinatesFromMapsUrl(rawUrl) == null &&
                SPLIT_URL_LAT_TAIL_REGEX.containsMatchIn(rawUrl)
            ) {
                val nextCell = row.getOrNull(urlCol + 1).orEmpty()
                if (SPLIT_URL_LON_HEAD_REGEX.matches(nextCell)) {
                    rawUrl = "$rawUrl,$nextCell"
                    extraUrlSplits = 1
                }
            }
            if (!isGoogleMapsUrl(rawUrl)) {
                if (rawUrl.isNotEmpty()) skippedNonMaps++
                continue
            }

            val rawTitle = row.getOrNull(titleCol).orEmpty()
            val notePart = row.getOrNull(noteCol).orEmpty()
            val effectiveCommentCol = if (commentCol > urlCol) commentCol + extraUrlSplits else commentCol
            val commentPart = if (effectiveCommentCol >= 0) row.getOrNull(effectiveCommentCol).orEmpty() else ""
            val combinedNote = notePart.ifBlank { commentPart }

            val urlLabel = extractUrlPlaceLabel(rawUrl)
            val displayName = resolveDisplayName(rawTitle, combinedNote, urlLabel)
            if (displayName.isBlank()) continue

            // Extract direct coordinates from URL or from DMS / full Plus Code in title
            val directPoint = extractCoordinatesFromMapsUrl(rawUrl)
                ?: SearchCoordinateHelper.parseDms(rawTitle)
                ?: SearchCoordinateHelper.parseCoordinates(rawTitle)
            val cid = extractPlaceCid(rawUrl)
            val keptNote = combinedNote.takeIf { it.isNotBlank() && !it.equals(displayName, ignoreCase = true) }

            candidates.add(
                ParsedCandidate(
                    name = displayName,
                    address = "",
                    point = directPoint,
                    url = rawUrl,
                    cid = cid,
                    favoriteCategory = category,
                    note = keptNote,
                    rawTitle = rawTitle.ifBlank { displayName }
                )
            )
        }
        return ParsedBatch(candidates, skippedNonMaps)
    }

    // ------------------------------------------------------------------ Saved Places.json parser

    fun parseSavedPlacesJson(jsonText: String): List<ParsedCandidate> {
        val cleaned = jsonText.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (cleaned.isEmpty()) return emptyList()
        val root = runCatching { JSONObject(cleaned) }.getOrNull() ?: return emptyList()
        val features = root.optJSONArray("features")
            ?: root.optJSONArray("Features")
            ?: return emptyList()

        return buildList {
            for (i in 0 until features.length()) {
                val feat = features.optJSONObject(i) ?: continue
                val props = feat.optJSONObject("properties")
                    ?: feat.optJSONObject("Properties")
                    ?: JSONObject()
                val locObj = props.optJSONObject("location")
                    ?: props.optJSONObject("Location")

                val rawUrl = firstNonBlank(
                    props.optString("google_maps_url"),
                    props.optString("Google Maps URL"),
                    props.optString("url"),
                    props.optString("URL")
                )
                if (rawUrl.isNotEmpty() && !isGoogleMapsUrl(rawUrl)) continue

                val rawName = firstNonBlank(
                    locObj?.optString("name"),
                    locObj?.optString("Business Name"),
                    locObj?.optString("Name"),
                    props.optString("Title"),
                    props.optString("title"),
                    props.optString("name"),
                    props.optString("Name")
                )
                val rawAddress = firstNonBlank(
                    locObj?.optString("address"),
                    locObj?.optString("Address"),
                    props.optString("address"),
                    props.optString("Address")
                )
                val rawNote = firstNonBlank(
                    props.optString("Comment"),
                    props.optString("comment"),
                    props.optString("Note"),
                    props.optString("note")
                )

                val point = extractGeoJsonPoint(feat, locObj, rawUrl)
                val urlLabel = extractUrlPlaceLabel(rawUrl)
                val displayName = resolveDisplayName(
                    rawTitle = rawName.ifBlank { rawAddress },
                    rawNote = rawNote,
                    urlFallbackLabel = urlLabel
                )
                if (displayName.isBlank()) continue

                val cleanAddress = stripInvisibleAndNormalize(rawAddress)
                val keptNote = stripInvisibleAndNormalize(rawNote)
                    .takeIf { it.isNotEmpty() && !it.equals(displayName, ignoreCase = true) }

                add(
                    ParsedCandidate(
                        name = displayName,
                        address = cleanAddress,
                        point = point,
                        url = rawUrl.takeIf { it.isNotEmpty() },
                        cid = extractPlaceCid(rawUrl),
                        favoriteCategory = "",
                        note = keptNote,
                        rawTitle = rawName.ifBlank { displayName }
                    )
                )
            }
        }
    }

    private fun extractGeoJsonPoint(
        feat: JSONObject,
        locObj: JSONObject?,
        rawUrl: String
    ): GeoPoint? {
        // 1. GeoJSON geometry.coordinates = [lng, lat] -> swap to (lat, lng)
        val geom = feat.optJSONObject("geometry") ?: feat.optJSONObject("Geometry")
        val coords: JSONArray? = geom?.optJSONArray("coordinates") ?: geom?.optJSONArray("Coordinates")
        if (coords != null && coords.length() >= 2) {
            val lng = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            val pt = GeoPoint(lat, lng)
            if (isValidPoint(pt)) return pt
        }
        // 2. Location["Geo Coordinates"].Latitude / Longitude (legacy capitalized schema)
        val geoCoords = locObj?.optJSONObject("Geo Coordinates")
            ?: locObj?.optJSONObject("geo_coordinates")
        if (geoCoords != null) {
            val lat = geoCoords.optString("Latitude").ifBlank { geoCoords.optString("latitude") }.toDoubleOrNull()
            val lng = geoCoords.optString("Longitude").ifBlank { geoCoords.optString("longitude") }.toDoubleOrNull()
            if (lat != null && lng != null) {
                val pt = GeoPoint(lat, lng)
                if (isValidPoint(pt)) return pt
            }
        }
        // 3. Fallback to Google Maps URL coordinates
        return extractCoordinatesFromMapsUrl(rawUrl)
    }

    // ------------------------------------------------------------------ Unified .zip / .json / .csv entry point

    fun parseTakeoutBytes(bytes: ByteArray, fileName: String?): ParsedBatch {
        if (bytes.isEmpty()) return ParsedBatch(emptyList(), 0)
        val isZip = isZipPayload(bytes, fileName)
        if (isZip) {
            return parseTakeoutZip(bytes)
        }
        val text = bytes.toString(Charsets.UTF_8)
        val trimmed = text.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val looksJson = fileName?.endsWith(".json", ignoreCase = true) == true || trimmed.startsWith("{")
        if (looksJson) {
            return ParsedBatch(parseSavedPlacesJson(text), skippedNonMapsRows = 0)
        }
        return parseCsvList(text, fileName)
    }

    private fun isZipPayload(bytes: ByteArray, fileName: String?): Boolean {
        if (bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte())
        ) {
            return true
        }
        return fileName?.endsWith(".zip", ignoreCase = true) == true
    }

    private fun parseTakeoutZip(zipBytes: ByteArray): ParsedBatch {
        val jsonCandidates = ArrayList<ParsedCandidate>()
        val namedCsvCandidates = ArrayList<ParsedCandidate>()
        val genericCsvCandidates = ArrayList<ParsedCandidate>()
        var skippedNonMaps = 0

        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val normalizedPath = entry.name.replace('\\', '/')
                if (!entry.isDirectory && !normalizedPath.contains("__MACOSX/")) {
                    val lowerPath = normalizedPath.lowercase(Locale.ROOT)
                    val baseName = lowerPath.substringAfterLast('/')
                    when {
                        baseName == "saved places.json" -> {
                            val text = readZipEntryBounded(zis).toString(Charsets.UTF_8)
                            jsonCandidates.addAll(parseSavedPlacesJson(text))
                        }
                        lowerPath.endsWith(".csv") && shouldScanCsvEntry(lowerPath) -> {
                            val text = readZipEntryBounded(zis).toString(Charsets.UTF_8)
                            val batch = parseCsvList(text, normalizedPath)
                            skippedNonMaps += batch.skippedNonMapsRows
                            val cat = categoryFromCsvFilename(normalizedPath)
                            if (cat.isNotEmpty()) {
                                namedCsvCandidates.addAll(batch.candidates)
                            } else {
                                genericCsvCandidates.addAll(batch.candidates)
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        // Cross-enrich CSV candidates with offline coordinates/addresses already present in Saved Places.json
        val jsonByCid = HashMap<String, ParsedCandidate>()
        val jsonByNormName = HashMap<String, ParsedCandidate>()
        for (jc in jsonCandidates) {
            if (jc.point == null) continue
            jc.cid?.let { jsonByCid.putIfAbsent(it, jc) }
            val norm = SearchCoordinateHelper.normalizePlaceName(jc.name)
            if (norm.isNotEmpty()) jsonByNormName.putIfAbsent(norm, jc)
        }

        fun enrichFromJson(c: ParsedCandidate): ParsedCandidate {
            if (c.point != null && c.address.isNotBlank()) return c
            val match = (c.cid?.let { jsonByCid[it] })
                ?: jsonByNormName[SearchCoordinateHelper.normalizePlaceName(c.name)]
                ?: return c
            return c.copy(
                point = c.point ?: match.point,
                address = c.address.ifBlank { match.address }
            )
        }

        // Named CSV lists come first so custom categories (Work, Qatar Government, Services...) win over generic ""
        val combined = ArrayList<ParsedCandidate>(
            namedCsvCandidates.size + genericCsvCandidates.size + jsonCandidates.size
        )
        namedCsvCandidates.forEach { combined.add(enrichFromJson(it)) }
        genericCsvCandidates.forEach { combined.add(enrichFromJson(it)) }
        combined.addAll(jsonCandidates)

        return ParsedBatch(combined, skippedNonMaps)
    }

    private fun shouldScanCsvEntry(lowerPath: String): Boolean {
        // Scan all Takeout/Saved/*.csv, Saved/*.csv, or root-level *.csv inside a Takeout zip
        return lowerPath.contains("/saved/") ||
            lowerPath.startsWith("saved/") ||
            !lowerPath.contains('/')
    }

    private fun readZipEntryBounded(zis: ZipInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = zis.read(buf)
            if (read <= 0) break
            val allowed = minOf(read, MAX_ZIP_ENTRY_BYTES - total)
            if (allowed > 0) {
                out.write(buf, 0, allowed)
                total += allowed
            }
            if (total >= MAX_ZIP_ENTRY_BYTES) break
        }
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ Async resolution + store merge

    suspend fun importFromBytes(
        bytes: ByteArray,
        fileName: String?,
        savedPlacesStore: SavedPlacesStore,
        biasPoint: GeoPoint? = null,
        linkResolver: suspend (url: String) -> LinkResolution? = { url ->
            SearchLinkResolver.resolve(url, biasPoint)
        },
        placeTextSearcher: (suspend (query: String, bias: GeoPoint?) -> PlaceResult?)? = null,
        rateLimitDelayMs: Long = DEFAULT_RATE_LIMIT_MS,
        onProgress: ((resolvedIndex: Int, totalToResolve: Int) -> Unit)? = null
    ): TakeoutImportReport = withContext(Dispatchers.IO) {
        val batch = parseTakeoutBytes(bytes, fileName)
        if (batch.candidates.isEmpty()) {
            return@withContext TakeoutImportReport(
                importedCount = 0,
                skippedDuplicates = 0,
                unresolvedCount = 0,
                skippedNonMapsRows = batch.skippedNonMapsRows,
                categoriesImported = emptySet()
            )
        }

        // Skip unlocated candidates whose CID already exists in Home, Work, Favorites, or an already-ready batch entry
        // so re-imports never waste network / Places API quota or miscount existing CIDs as unresolved.
        val existingIds = HashSet<String>().apply {
            savedPlacesStore.home?.id?.takeIf { it.isNotBlank() }?.let { add(it.lowercase(Locale.ROOT)) }
            savedPlacesStore.work?.id?.takeIf { it.isNotBlank() }?.let { add(it.lowercase(Locale.ROOT)) }
            savedPlacesStore.getFavorites().forEach { fav ->
                if (fav.id.isNotBlank()) add(fav.id.lowercase(Locale.ROOT))
            }
        }

        val ready = ArrayList<ParsedCandidate>(batch.candidates.size)
        val pendingResolve = ArrayList<ParsedCandidate>()
        var preSkippedDuplicates = 0
        val seenBatchCids = HashSet<String>()

        for (c in batch.candidates) {
            val cidId = c.cid?.takeIf { it.isNotBlank() }?.let { "gmaps_cid:$it".lowercase(Locale.ROOT) }
            if (c.point != null && isValidPoint(c.point)) {
                ready.add(c)
                if (cidId != null) seenBatchCids.add(cidId)
            } else if (cidId != null && (cidId in existingIds || cidId in seenBatchCids)) {
                preSkippedDuplicates++
            } else {
                pendingResolve.add(c)
                if (cidId != null) seenBatchCids.add(cidId)
            }
        }

        var unresolvedCount = 0
        val totalToResolve = pendingResolve.size

        for ((idx, item) in pendingResolve.withIndex()) {
            coroutineContext.ensureActive()
            onProgress?.invoke(idx + 1, totalToResolve)
            if (idx > 0 && rateLimitDelayMs > 0L) {
                delay(rateLimitDelayMs)
            }
            val resolved = resolveUnlocatedCandidate(item, biasPoint, linkResolver, placeTextSearcher)
            if (resolved != null && resolved.point != null && isValidPoint(resolved.point)) {
                ready.add(resolved)
            } else {
                unresolvedCount++
            }
        }

        val placesToMerge = ready.mapNotNull { candidate ->
            val pt = candidate.point ?: return@mapNotNull null
            if (!isValidPoint(pt)) return@mapNotNull null
            toPlaceResult(candidate, pt)
        }

        val mergeResult = savedPlacesStore.addImportedFavorites(placesToMerge)
        TakeoutImportReport(
            importedCount = mergeResult.importedCount,
            skippedDuplicates = mergeResult.skippedDuplicates + preSkippedDuplicates,
            unresolvedCount = unresolvedCount,
            skippedNonMapsRows = batch.skippedNonMapsRows,
            categoriesImported = mergeResult.categoriesImported
        )
    }

    /**
     * Convenience wrapper for Android callers (SettingsActivity) wired to Google Places Text Search
     * and FederatedSearchEngine fallback.
     */
    suspend fun importFromBytesWithAndroidResolvers(
        context: Context,
        bytes: ByteArray,
        fileName: String?,
        savedPlacesStore: SavedPlacesStore,
        prefs: MapsPrefs,
        biasPoint: GeoPoint?,
        onProgress: ((resolvedIndex: Int, totalToResolve: Int) -> Unit)? = null
    ): TakeoutImportReport {
        val appContext = context.applicationContext
        val googleKey = prefs.googlePlacesApiKey.trim()
        val tomtomKey = prefs.tomtomApiKey.trim()
        val federated = FederatedSearchEngine.create(appContext, TomTomClient(), savedPlacesStore)

        val textSearcher: suspend (String, GeoPoint?) -> PlaceResult? = { query, near ->
            val lang = FederatedSearchEngine.scriptLanguage(query)
            val googleHit = if (googleKey.isNotBlank()) {
                runCatching {
                    FederatedSearchEngine.searchGooglePlacesText(appContext, query, near, lang, googleKey)
                        .firstOrNull()
                }.getOrNull()
            } else {
                null
            }
            googleHit ?: runCatching {
                val ctx = SearchContext(
                    userLocation = near,
                    mapCenter = null,
                    tomtomApiKey = tomtomKey,
                    googlePlacesApiKey = "",
                    isOnline = true,
                    isArabicUi = SearchCoordinateHelper.containsArabic(query),
                    isTypeahead = false
                )
                federated.search(query, ctx).results.firstOrNull()
            }.getOrNull()
        }

        return importFromBytes(
            bytes = bytes,
            fileName = fileName,
            savedPlacesStore = savedPlacesStore,
            biasPoint = biasPoint,
            placeTextSearcher = textSearcher,
            onProgress = onProgress
        )
    }

    private suspend fun resolveUnlocatedCandidate(
        candidate: ParsedCandidate,
        biasPoint: GeoPoint?,
        linkResolver: suspend (String) -> LinkResolution?,
        placeTextSearcher: (suspend (String, GeoPoint?) -> PlaceResult?)?
    ): ParsedCandidate? {
        var fallbackQuery: String? = null
        val url = candidate.url
        if (!url.isNullOrBlank()) {
            when (val res = runCatching { linkResolver(url) }.getOrNull()) {
                is LinkResolution.ExactCoordinate -> {
                    if (isValidPoint(res.point)) {
                        return candidate.copy(point = res.point)
                    }
                }
                is LinkResolution.FallbackQuery -> {
                    fallbackQuery = res.query
                }
                null -> Unit
            }
        }

        if (placeTextSearcher != null) {
            val searchQuery = listOfNotNull(
                fallbackQuery?.takeIf { it.isNotBlank() },
                extractUrlPlaceLabel(url)?.takeIf { it.isNotBlank() },
                candidate.name.takeIf { it.isNotBlank() && !isPlusCodeOrDmsTitle(it) },
                candidate.rawTitle.takeIf { it.isNotBlank() }
            ).firstOrNull()
            if (!searchQuery.isNullOrBlank()) {
                val hit = runCatching { placeTextSearcher(searchQuery, biasPoint) }.getOrNull()
                if (hit != null && isValidPoint(hit.point)) {
                    return candidate.copy(
                        point = hit.point,
                        address = candidate.address.ifBlank { hit.address }
                    )
                }
            }
        }
        return null
    }

    private fun toPlaceResult(candidate: ParsedCandidate, point: GeoPoint): PlaceResult {
        val placeId = when {
            !candidate.cid.isNullOrBlank() -> "gmaps_cid:${candidate.cid}"
            else -> "takeout:${"%.5f".format(Locale.US, point.lat)},${"%.5f".format(Locale.US, point.lon)}:${
                SearchCoordinateHelper.normalizePlaceName(candidate.name).hashCode().toUInt().toString(16)
            }"
        }
        val mappedIconCategory = inferBuiltInCategory(candidate.favoriteCategory)
        return PlaceResult(
            id = placeId,
            name = candidate.name,
            address = candidate.address,
            point = point,
            savedCategory = mappedIconCategory,
            favoriteCategory = candidate.favoriteCategory.trim(),
            note = candidate.note
        )
    }

    private fun inferBuiltInCategory(customCategory: String): PlaceCategory =
        when (customCategory.trim().lowercase(Locale.ROOT)) {
            "work", "العمل" -> PlaceCategory.WORK
            "food", "restaurants", "cafes", "مطاعم", "طعام" -> PlaceCategory.FOOD
            "family", "personal", "العائلة", "شخصي" -> PlaceCategory.FAMILY
            "travel", "السفر" -> PlaceCategory.TRAVEL
            "services", "الخدمات" -> PlaceCategory.SERVICES
            else -> PlaceCategory.FAVORITES
        }

    private fun firstNonBlank(vararg values: String?): String {
        for (v in values) {
            val clean = stripInvisibleAndNormalize(v)
            if (clean.isNotEmpty()) return clean
        }
        return ""
    }

    private fun validPoint(latStr: String, lonStr: String): GeoPoint? {
        val lat = latStr.toDoubleOrNull() ?: return null
        val lon = lonStr.toDoubleOrNull() ?: return null
        val pt = GeoPoint(lat, lon)
        return if (isValidPoint(pt)) pt else null
    }

    private fun isValidPoint(point: GeoPoint): Boolean =
        point.lat.isFinite() &&
            point.lon.isFinite() &&
            point.lat in -90.0..90.0 &&
            point.lon in -180.0..180.0 &&
            !(point.lat == 0.0 && point.lon == 0.0)
}
