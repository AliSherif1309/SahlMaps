package com.sahl.maps.data

import com.sahl.maps.nav.GeoMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

data class QatarBluePlateRecord(
    val zone: Int,
    val street: Int,
    val building: Int?,
    val buildingSuffix: String?,
    val qarsCode: String?,
    val point: GeoPoint,
    val isStreetMidpoint: Boolean = false
) {
    val buildingDisplay: String?
        get() = building?.let { b ->
            if (!buildingSuffix.isNullOrBlank()) "$b$buildingSuffix" else "$b"
        }
}

/**
 * Official Qatar CGIS Inwani (QARS WGS84) ArcGIS REST client with strict timeouts
 * and silent fallback on network/parse failures.
 */
object QatarInwaniClient {

    const val BLUE_PLATE_ID_PREFIX = "qatar_inwani:"
    const val BLUE_PLATE_CATEGORY = "qatar_blue_plate"
    const val CGIS_QUERY_ENDPOINT =
        "https://services.gisqatar.org.qa/server/rest/services/Vector/QARS_wgs84/MapServer/0/query"

    private const val TIMEOUT_MS = 4_000
    private const val OUT_FIELDS = "ZONE_NO,STREET_NO,BUILDING_NO,BUILDING_NO_SUFFIX,QARS"
    private const val USER_AGENT = "SahlMaps/1.84 (Android)"

    private const val QATAR_MIN_LAT = 24.4
    private const val QATAR_MAX_LAT = 26.3
    private const val QATAR_MIN_LON = 50.7
    private const val QATAR_MAX_LON = 51.7

    fun isInsideQatar(lat: Double, lon: Double): Boolean =
        lat in QATAR_MIN_LAT..QATAR_MAX_LAT && lon in QATAR_MIN_LON..QATAR_MAX_LON

    fun isBluePlatePlace(place: PlaceResult): Boolean =
        place.category == BLUE_PLATE_CATEGORY || place.id.startsWith(BLUE_PLATE_ID_PREFIX)

    fun buildWhereClause(query: QatarBluePlateQuery): String {
        val zone = query.zone
        val street = query.street
        val building = query.building
        return if (building != null) {
            "ZONE_NO=$zone AND STREET_NO=$street AND BUILDING_NO=$building"
        } else {
            "ZONE_NO=$zone AND STREET_NO=$street"
        }
    }

    fun buildLookupUrl(query: QatarBluePlateQuery): String {
        val whereEncoded = URLEncoder.encode(buildWhereClause(query), "UTF-8")
        val count = if (query.building != null) 10 else 25
        return "$CGIS_QUERY_ENDPOINT" +
            "?where=$whereEncoded" +
            "&outFields=$OUT_FIELDS" +
            "&returnGeometry=true" +
            "&outSR=4326" +
            "&resultRecordCount=$count" +
            "&f=json"
    }

    fun buildReverseLookupUrl(lat: Double, lon: Double): String {
        val geomEncoded = URLEncoder.encode(String.format(Locale.US, "%.6f,%.6f", lon, lat), "UTF-8")
        return "$CGIS_QUERY_ENDPOINT" +
            "?geometry=$geomEncoded" +
            "&geometryType=esriGeometryPoint" +
            "&inSR=4326" +
            "&spatialRel=esriSpatialRelIntersects" +
            "&distance=35" +
            "&units=esriSRUnit_Meter" +
            "&outFields=$OUT_FIELDS" +
            "&returnGeometry=true" +
            "&outSR=4326" +
            "&resultRecordCount=10" +
            "&f=json"
    }

    suspend fun lookup(query: QatarBluePlateQuery): QatarBluePlateRecord? = withContext(Dispatchers.IO) {
        runCatching {
            val json = httpGet(buildLookupUrl(query))
            parseFeaturesResponse(json, query)
        }.getOrNull()
    }

    suspend fun reverseLookup(lat: Double, lon: Double): QatarBluePlateRecord? = withContext(Dispatchers.IO) {
        if (!isInsideQatar(lat, lon)) return@withContext null
        runCatching {
            val json = httpGet(buildReverseLookupUrl(lat, lon))
            parseFeaturesResponse(json, query = null, nearPoint = GeoPoint(lat, lon))
        }.getOrNull()
    }

    fun parseFeaturesResponse(
        json: String,
        query: QatarBluePlateQuery? = null,
        nearPoint: GeoPoint? = null
    ): QatarBluePlateRecord? {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return null
        if (root.has("error")) return null
        val features = root.optJSONArray("features") ?: return null
        if (features.length() == 0) return null

        val parsed = ArrayList<QatarBluePlateRecord>(features.length())
        for (i in 0 until features.length()) {
            val feat = features.optJSONObject(i) ?: continue
            val attrs = feat.optJSONObject("attributes") ?: continue
            val geom = feat.optJSONObject("geometry") ?: continue
            val lon = geom.optDouble("x", Double.NaN)
            val lat = geom.optDouble("y", Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) continue

            val zone = attrs.optInt("ZONE_NO", -1).takeIf { it > 0 } ?: query?.zone ?: continue
            val street = attrs.optInt("STREET_NO", -1).takeIf { it > 0 } ?: query?.street ?: continue
            val building = if (attrs.isNull("BUILDING_NO")) {
                null
            } else {
                attrs.optInt("BUILDING_NO", -1).takeIf { it > 0 }
            }
            val suffix = attrs.optString("BUILDING_NO_SUFFIX")
                .trim()
                .takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
                ?.uppercase(Locale.ROOT)
            val qars = attrs.optString("QARS")
                .trim()
                .takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

            parsed.add(
                QatarBluePlateRecord(
                    zone = zone,
                    street = street,
                    building = building,
                    buildingSuffix = suffix,
                    qarsCode = qars,
                    point = GeoPoint(lat, lon),
                    isStreetMidpoint = false
                )
            )
        }
        if (parsed.isEmpty()) return null

        if (query != null && query.building == null) {
            val avgLat = parsed.sumOf { it.point.lat } / parsed.size
            val avgLon = parsed.sumOf { it.point.lon } / parsed.size
            return QatarBluePlateRecord(
                zone = query.zone,
                street = query.street,
                building = null,
                buildingSuffix = null,
                qarsCode = null,
                point = GeoPoint(avgLat, avgLon),
                isStreetMidpoint = true
            )
        }

        val wantedSuffix = query?.buildingSuffix?.trim()?.takeIf { it.isNotEmpty() }
        if (wantedSuffix != null) {
            parsed.firstOrNull {
                it.buildingSuffix.equals(wantedSuffix, ignoreCase = true)
            }?.let { return it }
        }
        if (nearPoint != null) {
            return parsed.minByOrNull { GeoMath.distanceMeters(nearPoint, it.point) }
        }
        return parsed.first()
    }

    fun formatCompactLabel(record: QatarBluePlateRecord, isArabic: Boolean): String {
        val bldg = record.buildingDisplay
        return if (isArabic) {
            if (bldg != null) {
                "مبنى $bldg · شارع ${record.street} · منطقة ${record.zone}"
            } else {
                "شارع ${record.street} · منطقة ${record.zone}"
            }
        } else {
            if (bldg != null) {
                "Building $bldg · Street ${record.street} · Zone ${record.zone}"
            } else {
                "Street ${record.street} · Zone ${record.zone}"
            }
        }
    }

    fun formatBluePlatePlace(record: QatarBluePlateRecord, isArabic: Boolean): PlaceResult {
        val title = formatCompactLabel(record, isArabic)
        val subtitle = if (isArabic) {
            "عنواني · اللوحة الزرقاء"
        } else {
            "Qatar Blue Plate (Inwani)"
        }
        val id = "$BLUE_PLATE_ID_PREFIX${record.zone}:${record.street}:${record.building ?: 0}${record.buildingSuffix.orEmpty()}"
        return PlaceResult(
            id = id,
            name = title,
            address = subtitle,
            point = record.point,
            category = BLUE_PLATE_CATEGORY
        )
    }

    private suspend fun httpGet(urlString: String): String {
        val res = SahlHttpClient.request(
            url = urlString,
            method = "GET",
            headers = mapOf(
                "Accept" to "application/json",
                "User-Agent" to USER_AGENT
            ),
            connectTimeoutMs = TIMEOUT_MS,
            readTimeoutMs = TIMEOUT_MS,
            maxRetries = 1
        )
        if (res.code !in 200..299) {
            throw IllegalStateException("CGIS HTTP ${res.code}")
        }
        return res.body
    }
}
