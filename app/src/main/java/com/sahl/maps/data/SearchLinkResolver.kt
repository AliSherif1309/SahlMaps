package com.sahl.maps.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Locale

sealed class LinkResolution {
    data class ExactCoordinate(
        val point: GeoPoint,
        val label: String? = null,
        val sourceUrl: String? = null
    ) : LinkResolution()

    data class FallbackQuery(
        val query: String,
        val sourceUrl: String? = null
    ) : LinkResolution()
}

/**
 * Resolves Google Maps, Apple Maps, short links (maps.app.goo.gl / goo.gl/maps), and `geo:` URIs
 * into exact pinned coordinates or fallback place query text without snapping to nearby POIs.
 */
object SearchLinkResolver {

    private const val TIMEOUT_MS = 5_000
    private const val MAX_HOPS = 5
    private const val MAX_HTML_SCAN_CHARS = 32_768
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val URL_IN_TEXT_REGEX = Regex("""https?://[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
    private val GEO_IN_TEXT_REGEX = Regex("""geo:[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)

    private val BANG_3D4D_REGEX = Regex("""!3d([+-]?\d+(?:\.\d+)?)!4d([+-]?\d+(?:\.\d+)?)""")
    private val AT_COORDS_REGEX = Regex("""@([+-]?\d+(?:\.\d+)?),([+-]?\d+(?:\.\d+)?)""")
    private val QUERY_COORD_REGEX = Regex("""^([+-]?\d+(?:\.\d+)?)\s*,\s*([+-]?\d+(?:\.\d+)?)(?:\s*\((.+)\))?$""")
    private val EMBEDDED_LAT_LON_REGEX = Regex("""(?<![\d.])([+-]?\d{1,2}\.\d{3,})\s*,\s*([+-]?\d{1,3}\.\d{3,})(?![\d.])""")
    private val WAZE_TO_LL_REGEX = Regex("""(?:^|ll\.)([+-]?\d+(?:\.\d+)?)\s*,\s*([+-]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val WAZE_JSON_LATLNG_REGEX = Regex(""""latLng"\s*:\s*\{\s*"lat"\s*:\s*([+-]?\d+(?:\.\d+)?)\s*,\s*"(?:lng|lon)"\s*:\s*([+-]?\d+(?:\.\d+)?)\s*\}""", RegexOption.IGNORE_CASE)
    private val WAZE_HTML_LL_PARAM_REGEX = Regex("""[?&]ll=([+-]?\d+(?:\.\d+)?)(?:%2C|,)([+-]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val PLACE_PATH_REGEX = Regex("""/maps/(?:place|search)/([^/?#]+)""", RegexOption.IGNORE_CASE)

    private val SUPPORTED_HOST_PATTERNS = listOf(
        Regex("""^(?:www\.)?maps\.app\.goo\.gl$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?goo\.gl$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?maps\.google\.[a-z.]+$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?google\.[a-z.]+$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?waze\.com$""", RegexOption.IGNORE_CASE),
        Regex("""^ul\.waze\.com$""", RegexOption.IGNORE_CASE),
        Regex("""^maps\.apple\.com$""", RegexOption.IGNORE_CASE)
    )

    fun looksLikeMapLink(rawText: String): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return false
        if (GEO_IN_TEXT_REGEX.containsMatchIn(trimmed)) return true
        return extractMapUrl(trimmed) != null
    }

    fun extractMapUrl(rawText: String): String? {
        val matches = URL_IN_TEXT_REGEX.findAll(rawText)
        for (m in matches) {
            val candidate = m.value.trimEnd('.', ',', ';', ')', ']', '!')
            if (isSupportedMapUrl(candidate)) return candidate
        }
        return null
    }

    fun isSupportedMapUrl(urlString: String): Boolean {
        val url = runCatching { URL(urlString) }.getOrNull() ?: return false
        val host = url.host?.lowercase(Locale.ROOT) ?: return false
        if (!SUPPORTED_HOST_PATTERNS.any { it.matches(host) }) return false
        if (host == "goo.gl" || host == "www.goo.gl") {
            return url.path.startsWith("/maps", ignoreCase = true)
        }
        if (host.startsWith("google.") || host.startsWith("www.google.")) {
            val path = url.path.lowercase(Locale.ROOT)
            return path.startsWith("/maps") || path == "/" && (url.query?.contains("q=") == true || url.query?.contains("ll=") == true)
        }
        return true
    }

    fun extractFromUrl(urlString: String): LinkResolution? {
        val parsed = runCatching { URL(urlString) }.getOrNull() ?: return null
        val decodedFull = urlDecode(urlString)
        val params = parseQueryParams(parsed.query)

        val labelFromPath = extractPathLabel(parsed.path)
        val labelFromQuery = extractQueryLabel(params)

        // 1. Exact Google Maps pin !3dlat!4dlon takes priority over viewport @lat,lon
        // For /maps/dir/Origin/Dest links with multiple !3d!4d pairs, the destination is the LAST match.
        val bangMatches = BANG_3D4D_REGEX.findAll(decodedFull).toList()
        val chosenBang = if (parsed.path?.contains("/dir/", ignoreCase = true) == true) {
            bangMatches.lastOrNull()
        } else {
            bangMatches.firstOrNull()
        }
        chosenBang?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(
                    point = pt,
                    label = labelFromPath ?: labelFromQuery,
                    sourceUrl = urlString
                )
            }
        }

        // 2. q=lat,lon(Label) or query=lat,lon
        for (key in listOf("q", "query")) {
            val rawVal = params[key] ?: continue
            QUERY_COORD_REGEX.matchEntire(rawVal.trim())?.let { match ->
                validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                    val inlineLabel = match.groupValues[3].trim().takeIf { it.isNotEmpty() }
                    return LinkResolution.ExactCoordinate(
                        point = pt,
                        label = inlineLabel ?: labelFromPath ?: labelFromQuery,
                        sourceUrl = urlString
                    )
                }
            }
        }

        // 3. ll=lat,lon
        params["ll"]?.let { ll ->
            QUERY_COORD_REGEX.matchEntire(ll.trim())?.let { match ->
                validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                    return LinkResolution.ExactCoordinate(
                        point = pt,
                        label = labelFromQuery ?: labelFromPath,
                        sourceUrl = urlString
                    )
                }
            }
        }

        // 4. destination=lat,lon or daddr=lat,lon
        for (key in listOf("destination", "daddr")) {
            val rawVal = params[key] ?: continue
            QUERY_COORD_REGEX.matchEntire(rawVal.trim())?.let { match ->
                validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                    return LinkResolution.ExactCoordinate(
                        point = pt,
                        label = labelFromPath ?: labelFromQuery,
                        sourceUrl = urlString
                    )
                }
            }
        }

        // 4b. Waze to=ll.<lat>,<lon>
        params["to"]?.let { toVal ->
            val cleaned = toVal.trim()
            if (cleaned.startsWith("ll.", ignoreCase = true)) {
                WAZE_TO_LL_REGEX.find(cleaned)?.let { match ->
                    validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                        return LinkResolution.ExactCoordinate(
                            point = pt,
                            label = labelFromQuery ?: labelFromPath,
                            sourceUrl = urlString
                        )
                    }
                }
            }
        }

        // 5. Google viewport @lat,lon ONLY if no exact pin/param exists
        AT_COORDS_REGEX.find(decodedFull)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(
                    point = pt,
                    label = labelFromPath ?: labelFromQuery,
                    sourceUrl = urlString
                )
            }
        }

        // Fallback query text
        val fallback = labelFromPath
            ?: params["q"]?.takeIf { it.isNotBlank() }
            ?: params["query"]?.takeIf { it.isNotBlank() }
            ?: params["destination"]?.takeIf { it.isNotBlank() }
            ?: params["daddr"]?.takeIf { it.isNotBlank() }
            ?: params["address"]?.takeIf { it.isNotBlank() }

        return fallback?.trim()?.takeIf { it.isNotEmpty() }?.let {
            val cleaned = cleanSharedTitle(it)
            if (cleaned.isNotEmpty()) LinkResolution.FallbackQuery(query = cleaned, sourceUrl = urlString) else null
        }
    }

    suspend fun resolve(
        rawText: String,
        referencePoint: GeoPoint? = null,
        redirectFollower: (suspend (String) -> RedirectOutcome?)? = null
    ): LinkResolution? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null

        // Check embedded geo: URI offline
        GEO_IN_TEXT_REGEX.find(trimmed)?.value?.let { geoUri ->
            SearchCoordinateHelper.parseGeoUri(geoUri)?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, label = extractGeoLabel(geoUri), sourceUrl = geoUri)
            }
            extractGeoQueryText(geoUri)?.let { q ->
                return LinkResolution.FallbackQuery(query = q, sourceUrl = geoUri)
            }
        }

        // Check direct coordinates (decimal / DMS / Plus Code)
        SearchCoordinateHelper.parseCoordinates(trimmed, referencePoint)?.let { pt ->
            return LinkResolution.ExactCoordinate(point = pt)
        }

        // Parse structured map URLs BEFORE raw EMBEDDED_LAT_LON_REGEX so Google Maps URLs containing
        // both @viewportLat,viewportLon and !3dpinLat!4dpinLon ALWAYS return the exact pin!
        val mapUrl = extractMapUrl(trimmed)
        if (mapUrl != null) {
            val direct = extractFromUrl(mapUrl)
            if (direct is LinkResolution.ExactCoordinate) return direct

            // Short links or URLs without direct coords: follow redirects on IO
            val outcome = if (redirectFollower != null) {
                redirectFollower(mapUrl)
            } else {
                withContext(Dispatchers.IO) { followRedirects(mapUrl) }
            }

            if (outcome != null) {
                extractFromUrl(outcome.finalUrl)?.let { res ->
                    if (res is LinkResolution.ExactCoordinate) return res
                    if (outcome.htmlSnippet != null) {
                        extractFromHtmlSnippet(outcome.htmlSnippet, outcome.finalUrl)?.let { return it }
                    }
                    return res
                }
                if (outcome.htmlSnippet != null) {
                    extractFromHtmlSnippet(outcome.htmlSnippet, outcome.finalUrl)?.let { return it }
                }
            }

            return direct ?: cleanSharedTitle(trimmed).takeIf { it.length >= 2 }?.let {
                LinkResolution.FallbackQuery(query = it, sourceUrl = mapUrl)
            }
        }

        // Check embedded raw lat,lon inside plain shared messages (e.g. WhatsApp text without a map URL)
        EMBEDDED_LAT_LON_REGEX.find(trimmed)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt)
            }
        }
        return null
    }

    data class RedirectOutcome(
        val finalUrl: String,
        val htmlSnippet: String? = null
    )

    private fun followRedirects(startUrl: String): RedirectOutcome? {
        var currentUrl = startUrl
        for (hop in 0 until MAX_HOPS) {
            val conn = runCatching {
                (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
                }
            }.getOrNull() ?: return RedirectOutcome(currentUrl)

            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty()) return RedirectOutcome(currentUrl)
                    val nextUrl = runCatching { URL(URL(currentUrl), location).toString() }
                        .getOrDefault(location)
                    currentUrl = nextUrl
                    if (extractFromUrl(currentUrl) is LinkResolution.ExactCoordinate) {
                        return RedirectOutcome(currentUrl)
                    }
                    continue
                }
                if (code in 200..299) {
                    val snippet = runCatching {
                        conn.inputStream.use { stream ->
                            val reader = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
                            val buf = CharArray(4096)
                            val sb = StringBuilder()
                            while (sb.length < MAX_HTML_SCAN_CHARS) {
                                val toRead = minOf(buf.size, MAX_HTML_SCAN_CHARS - sb.length)
                                val n = reader.read(buf, 0, toRead)
                                if (n <= 0) break
                                sb.append(buf, 0, n)
                            }
                            sb.toString().takeIf { it.isNotEmpty() }
                        }
                    }.getOrNull()
                    return RedirectOutcome(currentUrl, snippet)
                }
                return RedirectOutcome(currentUrl)
            } catch (_: Exception) {
                return RedirectOutcome(currentUrl)
            } finally {
                conn.disconnect()
            }
        }
        return RedirectOutcome(currentUrl)
    }

    internal fun extractFromHtmlSnippet(html: String, sourceUrl: String): LinkResolution? {
        val unescaped = html.replace("\\u003d", "=").replace("\\u0026", "&").replace("\\/", "/")
        BANG_3D4D_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, sourceUrl = sourceUrl)
            }
        }
        WAZE_JSON_LATLNG_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, sourceUrl = sourceUrl)
            }
        }
        WAZE_HTML_LL_PARAM_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, sourceUrl = sourceUrl)
            }
        }
        AT_COORDS_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, sourceUrl = sourceUrl)
            }
        }
        return null
    }

    internal fun cleanSharedTitle(rawText: String): String {
        var s = URL_IN_TEXT_REGEX.replace(rawText, " ")
        s = GEO_IN_TEXT_REGEX.replace(s, " ")
        s = s.replace(
            Regex("""(?i)\b(use waze to drive to|drive to|shared via|check out|sent from my .*|dropped pin|open in waze|open in google maps)\b[:\s-]*"""),
            " "
        )
        // Strip Arabic Waze/Google share boilerplate
        s = s.replace(
            Regex("""(استخدم\s+waze\s+للقيادة\s+إلى|استخدم\s+ويز\s+للقيادة\s+إلى|دبوس\s+تم\s+إسقاطه|تمت\s+المشاركة\s+عبر|افتح\s+في\s+خرائط\s+جوجل)[:\s-]*""", RegexOption.IGNORE_CASE),
            " "
        )
        s = s.replace(Regex("""[|\u2022\r\n\t]+"""), " ")
            .replace(Regex("""\s{2,}"""), " ")
            .trim(' ', '-', ',', ';', ':', '.', '!', '?')
        return s.trim()
    }

    private fun extractPathLabel(path: String?): String? {
        if (path.isNullOrBlank()) return null
        val match = PLACE_PATH_REGEX.find(path) ?: return null
        val raw = urlDecode(match.groupValues[1]).replace('+', ' ').trim()
        if (raw.isEmpty() || SearchCoordinateHelper.parseCoordinates(raw) != null) return null
        return raw
    }

    private fun extractQueryLabel(params: Map<String, String>): String? {
        val candidate = params["q"] ?: params["address"] ?: return null
        val trimmed = candidate.trim()
        if (trimmed.isEmpty()) return null
        if (QUERY_COORD_REGEX.matches(trimmed) || SearchCoordinateHelper.parseCoordinates(trimmed) != null) {
            return null
        }
        return trimmed
    }

    private fun extractGeoLabel(geoUri: String): String? {
        val qIdx = geoUri.indexOf('?')
        if (qIdx < 0) return null
        val params = parseQueryParams(geoUri.substring(qIdx + 1))
        val q = params["q"] ?: return null
        val parenStart = q.indexOf('(')
        val parenEnd = q.lastIndexOf(')')
        if (parenStart >= 0 && parenEnd > parenStart) {
            return q.substring(parenStart + 1, parenEnd).trim().takeIf { it.isNotEmpty() }
        }
        return null
    }

    private fun extractGeoQueryText(geoUri: String): String? {
        val qIdx = geoUri.indexOf('?')
        if (qIdx < 0) return null
        val params = parseQueryParams(geoUri.substring(qIdx + 1))
        val q = params["q"]?.trim() ?: return null
        return q.takeIf { it.isNotEmpty() && SearchCoordinateHelper.parseCoordinates(it) == null }
    }

    private fun parseQueryParams(query: String?): Map<String, String> {
        if (query.isNullOrBlank()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = urlDecode(pair.substring(0, eq)).lowercase(Locale.ROOT)
            val v = urlDecode(pair.substring(eq + 1))
            map[k] = v
        }
        return map
    }

    private fun validPoint(latStr: String, lonStr: String): GeoPoint? {
        val lat = latStr.toDoubleOrNull() ?: return null
        val lon = lonStr.toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        return GeoPoint(lat, lon)
    }

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
