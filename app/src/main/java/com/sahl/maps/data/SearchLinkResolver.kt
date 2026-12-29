package com.sahl.maps.data

import com.sahl.maps.nav.GeoMath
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
 * Resolves Google Maps, Waze, Apple Maps, short links (maps.app.goo.gl / goo.gl/maps), and `geo:` URIs
 * into exact pinned coordinates or fallback place query text without snapping to nearby POIs.
 */
object SearchLinkResolver {

    private const val TIMEOUT_MS = 7_000
    private const val MAX_HOPS = 8
    internal const val MAX_HTML_SCAN_CHARS = 262_144
    const val AUTO_ROUTE_FALLBACK_MAX_DIST_M = 50_000.0
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private val URL_IN_TEXT_REGEX = Regex("""https?://[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
    private val GEO_IN_TEXT_REGEX = Regex("""geo:[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
    private val WAZE_URI_REGEX = Regex("""waze://[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)

    private val BANG_3D4D_REGEX = Regex("""!3d([+-]?\d+(?:\.\d+)?)!4d([+-]?\d+(?:\.\d+)?)""")
    private val BANG_2D3D_REGEX = Regex("""(?:!|%21)2d([+-]?\d{1,3}\.\d{3,})(?:!|%21)3d([+-]?\d{1,2}\.\d{3,})""", RegexOption.IGNORE_CASE)
    private val APP_INIT_STATE_COORDS_REGEX = Regex("""APP_INITIALIZATION_STATE\s*=\s*\[\s*\[\s*\[\s*[\d.eE+-]+\s*,\s*([+-]?\d{1,3}\.\d{3,})\s*,\s*([+-]?\d{1,2}\.\d{3,})\s*\]""")
    private val FTID_HEX_REGEX = Regex("""(?:!1s|[?&]ftid=)(0x[0-9a-fA-F]+):(0x[0-9a-fA-F]+)""", RegexOption.IGNORE_CASE)
    private val CID_PARAM_REGEX = Regex("""[?&]cid=(\d{1,20})(?:[&#]|$)""", RegexOption.IGNORE_CASE)
    private val AT_COORDS_REGEX = Regex("""@([+-]?\d+(?:\.\d+)?),([+-]?\d+(?:\.\d+)?)""")
    private val QUERY_COORD_REGEX = Regex("""^([+-]?\d+(?:\.\d+)?)\s*,\s*([+-]?\d+(?:\.\d+)?)(?:\s*\((.+)\))?$""")
    private val EMBEDDED_LAT_LON_REGEX = Regex("""(?<![\d.])([+-]?\d{1,2}\.\d{3,})\s*[,;]\s*([+-]?\d{1,3}\.\d{3,})(?![\d.])""")
    private val WAZE_TO_LL_REGEX = Regex("""(?:^|ll\.)([+-]?\d+(?:\.\d+)?)\s*,\s*([+-]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val WAZE_JSON_LATLNG_REGEX = Regex(""""latLng"\s*:\s*\{\s*"lat"\s*:\s*([+-]?\d+(?:\.\d+)?)\s*,\s*"(?:lng|lon)"\s*:\s*([+-]?\d+(?:\.\d+)?)\s*\}""", RegexOption.IGNORE_CASE)
    private val WAZE_HTML_LL_PARAM_REGEX = Regex("""[?&](?:ll|latlng)=([+-]?\d+(?:\.\d+)?)(?:%2C|,)([+-]?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE)
    private val HTML_CENTER_PARAM_REGEX = Regex("""[?&](?:center|markers)=[^&"'<>\s]*?([+-]?\d{1,2}\.\d{3,})(?:%2C|,)([+-]?\d{1,3}\.\d{3,})""", RegexOption.IGNORE_CASE)
    private val OG_TITLE_REGEX = Regex("""<meta[^>]+(?:property=["']og:title["']|itemprop=["']name["'])[^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val OG_TITLE_CONTENT_FIRST_REGEX = Regex("""<meta[^>]+content=["']([^"']+)["'][^>]+(?:property=["']og:title["']|itemprop=["']name["'])""", RegexOption.IGNORE_CASE)
    private val META_REFRESH_URL_REGEX = Regex("""<meta[^>]+http-equiv=["']refresh["'][^>]+content=["'][^"']*url=([^"'\s>]+)["']""", RegexOption.IGNORE_CASE)
    private val LINK_CANONICAL_REGEX = Regex("""<link[^>]+rel=["']canonical["'][^>]+href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val ALLOWED_GOOGLE_TLDS = """(?:com|com\.qa|com\.sa|com\.eg|com\.kw|com\.bh|com\.om|com\.jo|com\.lb|ae|qa|sa|eg|co\.uk|de|fr|it|es|nl|be|ch|at|ca|com\.au|co\.jp|co\.in|com\.br|com\.tr)"""
    private val CANONICAL_PLACE_REGEX = Regex("""https?://(?:www\.)?google\.$ALLOWED_GOOGLE_TLDS/maps/place/[^"'<>\s]+""", RegexOption.IGNORE_CASE)
    private val CONSENT_HOST_REGEX = Regex("""^consent\.google\.$ALLOWED_GOOGLE_TLDS$""", RegexOption.IGNORE_CASE)
    private val PLACE_PATH_REGEX = Regex("""/maps/(?:place|search)/([^/?#]+)""", RegexOption.IGNORE_CASE)

    private val SUPPORTED_HOST_PATTERNS = listOf(
        Regex("""^(?:www\.)?maps\.app\.goo\.gl$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?app\.goo\.gl$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?share\.google$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?g\.co$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?goo\.gl$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?maps\.google\.$ALLOWED_GOOGLE_TLDS$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?google\.$ALLOWED_GOOGLE_TLDS$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:www\.)?waze\.com$""", RegexOption.IGNORE_CASE),
        Regex("""^ul\.waze\.com$""", RegexOption.IGNORE_CASE),
        Regex("""^maps\.apple\.com$""", RegexOption.IGNORE_CASE)
    )

    fun looksLikeMapLink(rawText: String): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return false
        if (GEO_IN_TEXT_REGEX.containsMatchIn(trimmed)) return true
        if (WAZE_URI_REGEX.containsMatchIn(trimmed)) return true
        return extractMapUrl(trimmed) != null
    }

    fun extractMapUrl(rawText: String): String? {
        val matches = URL_IN_TEXT_REGEX.findAll(rawText)
        for (m in matches) {
            val candidate = m.value.trimEnd('.', ',', ';', ')', ']', '!')
            if (isSupportedMapUrl(candidate)) return candidate
        }
        WAZE_URI_REGEX.find(rawText)?.value?.let { wazeUri ->
            return wazeUri.trimEnd('.', ',', ';', ')', ']', '!')
        }
        return null
    }

    fun isSupportedMapUrl(urlString: String): Boolean {
        if (urlString.startsWith("waze://", ignoreCase = true)) return true
        val url = runCatching { URL(urlString) }.getOrNull() ?: return false
        val host = url.host?.lowercase(Locale.ROOT) ?: return false
        if (!SUPPORTED_HOST_PATTERNS.any { it.matches(host) }) return false
        if (host == "goo.gl" || host == "www.goo.gl") {
            return url.path.startsWith("/maps", ignoreCase = true)
        }
        if (host == "g.co" || host == "www.g.co") {
            val path = url.path.lowercase(Locale.ROOT)
            return path.startsWith("/kgs") || path.startsWith("/maps")
        }
        if (host.startsWith("google.") || host.startsWith("www.google.")) {
            val path = url.path.lowercase(Locale.ROOT)
            val q = url.query?.lowercase(Locale.ROOT).orEmpty()
            return path.startsWith("/maps") ||
                ((path == "/" || path.isEmpty()) &&
                    (q.contains("q=") || q.contains("ll=") || q.contains("cid=") || q.contains("ftid=")))
        }
        return true
    }

    fun extractFromUrl(urlString: String): LinkResolution? {
        val normalizedUrl = if (urlString.startsWith("waze://", ignoreCase = true)) {
            "https://waze.com/ul" + urlString.substring("waze://".length)
        } else {
            urlString
        }
        val parsed = runCatching { URL(normalizedUrl) }.getOrNull() ?: return null
        val decodedFull = urlDecode(normalizedUrl)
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

        // 3. ll=lat,lon or latlng=lat,lon (Google, Apple, Waze)
        for (key in listOf("ll", "latlng")) {
            params[key]?.let { ll ->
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

        // 4c. Google /maps/search/<lat>,<lon> or /maps/place/<lat>,<lon>
        parsed.path?.let { rawPath ->
            PLACE_PATH_REGEX.find(rawPath)?.groupValues?.getOrNull(1)?.let { segment ->
                val decodedSeg = urlDecode(segment).replace('+', ' ').trim()
                QUERY_COORD_REGEX.matchEntire(decodedSeg)?.let { match ->
                    validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                        val inlineLabel = match.groupValues[3].trim().takeIf { it.isNotEmpty() }
                        return LinkResolution.ExactCoordinate(
                            point = pt,
                            label = inlineLabel ?: labelFromQuery,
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
        val sharedTitleHint = cleanSharedTitle(trimmed).takeIf { it.length >= 2 }
        val mapUrl = extractMapUrl(trimmed)
        if (mapUrl != null) {
            val direct = extractFromUrl(mapUrl)
            if (direct is LinkResolution.ExactCoordinate) {
                return if (direct.label.isNullOrBlank() && sharedTitleHint != null) {
                    direct.copy(label = sharedTitleHint)
                } else direct
            }
            // waze:// cannot be HTTP-fetched
            if (mapUrl.startsWith("waze://", ignoreCase = true)) {
                return direct ?: sharedTitleHint?.let {
                    LinkResolution.FallbackQuery(query = it, sourceUrl = mapUrl)
                }
            }

            // Short links or URLs without direct coords: follow redirects on IO
            val follow: suspend (String) -> RedirectOutcome? = redirectFollower ?: { target ->
                withContext(Dispatchers.IO) { followRedirects(target) }
            }
            val outcome = follow(mapUrl)

            if (outcome != null) {
                extractResolutionFromOutcome(outcome, sharedTitleHint)?.let { res ->
                    if (res is LinkResolution.ExactCoordinate) return res
                    // If we only got a FallbackQuery or nothing, try CID fallback below if FTID exists
                    val cidUrl = buildCidFallbackUrl(mapUrl, outcome.finalUrl)
                    if (cidUrl == null) return res
                }
            }

            // If original FTID link yielded no exact coordinates (e.g. consent/empty shell), retry via canonical ?cid=<unsigned64>
            val cidFallbackUrl = buildCidFallbackUrl(mapUrl, outcome?.finalUrl)
            if (cidFallbackUrl != null) {
                val cidOutcome = follow(cidFallbackUrl)
                if (cidOutcome != null) {
                    extractResolutionFromOutcome(cidOutcome, sharedTitleHint)?.let { return it }
                }
            }

            return direct ?: sharedTitleHint?.let {
                LinkResolution.FallbackQuery(query = it, sourceUrl = mapUrl)
            }
        }

        // Check embedded raw lat,lon inside plain shared messages (e.g. WhatsApp text without a map URL)
        val normalizedForEmbed = SearchCoordinateHelper.normalizeDigitsAndSeparators(trimmed)
        EMBEDDED_LAT_LON_REGEX.find(normalizedForEmbed)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                val cleanedLabel = cleanSharedTitle(
                    normalizedForEmbed.replaceRange(match.range, " ")
                ).takeIf { it.length >= 2 }
                return LinkResolution.ExactCoordinate(point = pt, label = cleanedLabel)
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
            if (!isSafeRedirectTarget(currentUrl)) return RedirectOutcome(currentUrl)
            val conn = runCatching {
                (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    connectTimeout = TIMEOUT_MS
                    readTimeout = TIMEOUT_MS
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
                    setRequestProperty("Accept-Language", "en-US,en;q=0.9,ar;q=0.8")
                }
            }.getOrNull() ?: return RedirectOutcome(currentUrl)

            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty()) return RedirectOutcome(currentUrl)
                    val resolvedLocation = runCatching { URL(URL(currentUrl), location).toString() }
                        .getOrDefault(location)
                    // Bypass Google consent wall (consent.google.*/m?continue=https://www.google.com/maps/...)
                    val nextUrl = unwrapConsentRedirect(resolvedLocation) ?: resolvedLocation
                    if (!isSafeRedirectTarget(nextUrl)) return RedirectOutcome(currentUrl)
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

    internal fun unwrapConsentRedirect(urlString: String): String? {
        val parsed = runCatching { URL(urlString) }.getOrNull() ?: return null
        val host = parsed.host?.lowercase(Locale.US).orEmpty()
        if (!CONSENT_HOST_REGEX.matches(host)) return null
        val params = parseQueryParams(parsed.query)
        val target = params["continue"]?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return target.takeIf { isSafeRedirectTarget(it) }
    }

    internal fun isSafeRedirectTarget(url: String): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        val scheme = parsed.protocol?.lowercase(java.util.Locale.US) ?: return false
        if (scheme != "https" && scheme != "http") return false
        val host = parsed.host?.lowercase(java.util.Locale.US).orEmpty()
        if (host.isEmpty()) return false
        return SUPPORTED_HOST_PATTERNS.any { it.matches(host) }
    }

    internal fun extractFromHtmlSnippet(html: String, sourceUrl: String): LinkResolution? {
        val unescaped = html
            .replace("\\u003d", "=")
            .replace("\\u0026", "&")
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .replace("%252C", "%2C", ignoreCase = true)
        val rawMetaTitle = OG_TITLE_REGEX.find(unescaped)?.groupValues?.getOrNull(1)
            ?: OG_TITLE_CONTENT_FIRST_REGEX.find(unescaped)?.groupValues?.getOrNull(1)
        val metaTitle = rawMetaTitle
            ?.let { cleanSharedTitle(it) }
            ?.takeIf { it.length >= 2 && !it.equals("Google Maps", ignoreCase = true) }
        // 0. Meta refresh or canonical link pointing to a Google Maps URL with coords
        val metaUrl = META_REFRESH_URL_REGEX.find(unescaped)?.groupValues?.getOrNull(1)
            ?: LINK_CANONICAL_REGEX.find(unescaped)?.groupValues?.getOrNull(1)
        if (!metaUrl.isNullOrBlank()) {
            val unwrapped = unwrapConsentRedirect(metaUrl) ?: metaUrl
            if (isSupportedMapUrl(unwrapped)) {
                val res = extractFromUrl(unwrapped)
                if (res is LinkResolution.ExactCoordinate) {
                    return res.copy(label = res.label ?: metaTitle, sourceUrl = sourceUrl)
                }
            }
        }
        // 1. Canonical /maps/place/ URL if it carries an exact !3d!4d pin
        CANONICAL_PLACE_REGEX.find(unescaped)?.value?.let { canonical ->
            val res = extractFromUrl(canonical)
            if (res is LinkResolution.ExactCoordinate && BANG_3D4D_REGEX.containsMatchIn(urlDecode(canonical))) {
                return res.copy(label = res.label ?: metaTitle, sourceUrl = sourceUrl)
            }
        }
        // 2. Exact !3d!4d pin anywhere in the 256 KB snippet
        BANG_3D4D_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, label = metaTitle, sourceUrl = sourceUrl)
            }
        }
        // 2b. Google Maps pb= !2d<lon>!3d<lat> (longitude before latitude, raw or %21-encoded)
        BANG_2D3D_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[2], match.groupValues[1])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, label = metaTitle, sourceUrl = sourceUrl)
            }
        }
        // 3. Waze embedded JSON latLng or ll=/latlng= param
        WAZE_JSON_LATLNG_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, label = metaTitle, sourceUrl = sourceUrl)
            }
        }
        WAZE_HTML_LL_PARAM_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, label = metaTitle, sourceUrl = sourceUrl)
            }
        }
        // 4. Static map center= param
        HTML_CENTER_PARAM_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, label = metaTitle, sourceUrl = sourceUrl)
            }
        }
        // 4b. Google Maps desktop SSR window.APP_INITIALIZATION_STATE=[[[scale, lon, lat],...
        APP_INIT_STATE_COORDS_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[2], match.groupValues[1])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, label = metaTitle, sourceUrl = sourceUrl)
            }
        }
        // 5. Coarse viewport @lat,lon only as last resort
        AT_COORDS_REGEX.find(unescaped)?.let { match ->
            validPoint(match.groupValues[1], match.groupValues[2])?.let { pt ->
                return LinkResolution.ExactCoordinate(point = pt, label = metaTitle, sourceUrl = sourceUrl)
            }
        }
        return metaTitle?.let { LinkResolution.FallbackQuery(query = it, sourceUrl = sourceUrl) }
    }

    /**
     * Prevents silent 300+ km jumps on ambiguous FallbackQuery links: only auto-route
     * when the top match has high text match AND is within 50 km of the user's bias point.
     */
    fun shouldAutoRouteFallback(
        query: String,
        candidate: PlaceResult,
        biasPoint: GeoPoint?,
        maxDistanceMeters: Double = AUTO_ROUTE_FALLBACK_MAX_DIST_M
    ): Boolean {
        if (biasPoint != null) {
            val distM = candidate.distanceMeters ?: GeoMath.distanceMeters(biasPoint, candidate.point)
            if (!distM.isFinite() || distM > maxDistanceMeters) return false
        }
        val normQ = SearchCoordinateHelper.normalizePlaceName(query)
        val normName = SearchCoordinateHelper.normalizePlaceName(candidate.name)
        val tokens = normQ.split(' ').filter { it.length >= 2 }
        if (normQ.isEmpty() || normName.isEmpty()) return false
        if (normName == normQ || normName.startsWith(normQ) || normName.contains(normQ)) return true
        return tokens.isNotEmpty() && tokens.all { normName.contains(it) }
    }

    internal fun cleanSharedTitle(rawText: String): String {
        var s = URL_IN_TEXT_REGEX.replace(rawText, " ")
        s = GEO_IN_TEXT_REGEX.replace(s, " ")
        s = WAZE_URI_REGEX.replace(s, " ")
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

    internal fun extractFtid(urlString: String): String? {
        val decoded = urlDecode(urlString)
        val match = FTID_HEX_REGEX.find(decoded) ?: return null
        return "${match.groupValues[1]}:${match.groupValues[2]}"
    }

    internal fun ftidToUnsignedCid(ftid: String): String? {
        val hexPart = ftid.substringAfter(':', "").trim()
            .removePrefix("0x").removePrefix("0X")
            .takeIf { it.isNotEmpty() && it.length <= 16 }
            ?: return null
        return runCatching {
            java.lang.Long.toUnsignedString(java.lang.Long.parseUnsignedLong(hexPart, 16))
        }.getOrNull()
    }

    internal fun extractCid(urlString: String): String? {
        val decoded = urlDecode(urlString)
        CID_PARAM_REGEX.find(decoded)?.groupValues?.getOrNull(1)?.let { return it }
        return extractFtid(decoded)?.let { ftidToUnsignedCid(it) }
    }

    internal fun needsNetworkResolution(urlString: String): Boolean {
        if (urlString.startsWith("waze://", ignoreCase = true)) return false
        if (!isSupportedMapUrl(urlString)) return false
        return extractFromUrl(urlString) !is LinkResolution.ExactCoordinate
    }

    private fun buildCidFallbackUrl(originalUrl: String, finalUrl: String?): String? {
        val originalHasCid = CID_PARAM_REGEX.containsMatchIn(urlDecode(originalUrl))
        val finalHasCid = finalUrl != null && CID_PARAM_REGEX.containsMatchIn(urlDecode(finalUrl))
        if (originalHasCid || finalHasCid) return null
        val ftid = extractFtid(finalUrl ?: originalUrl) ?: extractFtid(originalUrl) ?: return null
        val cid = ftidToUnsignedCid(ftid) ?: return null
        return "https://maps.google.com/?cid=$cid"
    }

    private fun extractResolutionFromOutcome(
        outcome: RedirectOutcome,
        sharedTitleHint: String?
    ): LinkResolution? {
        extractFromUrl(outcome.finalUrl)?.let { res ->
            if (res is LinkResolution.ExactCoordinate) {
                return if (res.label.isNullOrBlank() && sharedTitleHint != null) {
                    res.copy(label = sharedTitleHint)
                } else res
            }
            if (outcome.htmlSnippet != null) {
                extractFromHtmlSnippet(outcome.htmlSnippet, outcome.finalUrl)?.let { htmlRes ->
                    return if (htmlRes is LinkResolution.ExactCoordinate && htmlRes.label.isNullOrBlank() && sharedTitleHint != null) {
                        htmlRes.copy(label = sharedTitleHint)
                    } else htmlRes
                }
            }
            return res
        }
        if (outcome.htmlSnippet != null) {
            extractFromHtmlSnippet(outcome.htmlSnippet, outcome.finalUrl)?.let { htmlRes ->
                return if (htmlRes is LinkResolution.ExactCoordinate && htmlRes.label.isNullOrBlank() && sharedTitleHint != null) {
                    htmlRes.copy(label = sharedTitleHint)
                } else htmlRes
            }
        }
        return null
    }

    private fun extractGeoLabel(geoUri: String): String? {
        val qIdx = geoUri.indexOf('?')
        if (qIdx < 0) return null
        val params = parseQueryParams(geoUri.substring(qIdx + 1))
        val q = params["q"]?.trim() ?: return null
        val parenStart = q.indexOf('(')
        val parenEnd = q.lastIndexOf(')')
        if (parenStart >= 0 && parenEnd > parenStart) {
            return q.substring(parenStart + 1, parenEnd).trim().takeIf { it.isNotEmpty() }
        }
        if (q.isEmpty() || QUERY_COORD_REGEX.matches(q) || SearchCoordinateHelper.parseCoordinates(q) != null) {
            return null
        }
        return q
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
