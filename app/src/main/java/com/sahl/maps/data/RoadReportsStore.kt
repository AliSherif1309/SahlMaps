package com.sahl.maps.data

import android.content.Context
import android.content.SharedPreferences
import com.sahl.maps.nav.GeoMath
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Persists Waze-style crowd-sourced road reports with automatic TTL expiration,
 * nearby deduplication, and user confirmations/dismissals.
 */
class RoadReportsStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("sahl_maps_reports", Context.MODE_PRIVATE)

    fun getActiveReports(nowMs: Long = System.currentTimeMillis()): List<RoadReport> {
        val raw = prefs.getString(KEY_REPORTS, null) ?: return emptyList()
        val parsed = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    parseReport(arr.getJSONObject(i))?.let { add(it) }
                }
            }
        }.getOrDefault(emptyList())

        val active = parsed.filter { it.expiresAtMillis > nowMs }
        if (active.size != parsed.size) {
            writeReports(active)
        }
        return active
    }

    fun addReport(
        kind: HazardKind,
        point: GeoPoint,
        roadName: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): RoadReport {
        val active = getActiveReports(nowMs).toMutableList()
        val ttlMs = defaultTtlMs(kind)

        val nearbyIdx = active.indexOfFirst {
            it.kind == kind && GeoMath.distanceMeters(it.point, point) <= DEDUP_RADIUS_METERS
        }
        val saved = if (nearbyIdx >= 0) {
            val existing = active[nearbyIdx]
            existing.copy(
                expiresAtMillis = maxOf(existing.expiresAtMillis, nowMs + ttlMs),
                confirmations = existing.confirmations + 1,
                roadName = existing.roadName.ifBlank { roadName }
            ).also { active[nearbyIdx] = it }
        } else {
            RoadReport(
                id = "rep_${UUID.randomUUID().toString().take(8)}",
                kind = kind,
                point = point,
                createdAtMillis = nowMs,
                expiresAtMillis = nowMs + ttlMs,
                confirmations = 1,
                roadName = roadName
            ).also { active.add(0, it) }
        }

        writeReports(active.take(MAX_REPORTS))
        return saved
    }

    fun confirmReport(id: String, nowMs: Long = System.currentTimeMillis()): List<RoadReport> {
        val active = getActiveReports(nowMs).map { rep ->
            if (rep.id == id) {
                rep.copy(
                    confirmations = rep.confirmations + 1,
                    expiresAtMillis = maxOf(rep.expiresAtMillis, nowMs) + CONFIRM_EXTENSION_MS
                )
            } else rep
        }
        writeReports(active)
        return active
    }

    fun dismissReport(id: String): List<RoadReport> {
        val active = getActiveReports().filterNot { it.id == id }
        writeReports(active)
        return active
    }

    private fun writeReports(list: List<RoadReport>) {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        prefs.edit().putString(KEY_REPORTS, arr.toString()).apply()
    }

    private fun toJson(r: RoadReport): JSONObject = JSONObject().apply {
        put("id", r.id)
        put("kind", r.kind.name)
        put("lat", r.point.lat)
        put("lon", r.point.lon)
        put("created", r.createdAtMillis)
        put("expires", r.expiresAtMillis)
        put("confirmations", r.confirmations)
        if (r.roadName.isNotBlank()) put("road", r.roadName)
    }

    private fun parseReport(obj: JSONObject): RoadReport? {
        val id = obj.optString("id").ifBlank { return null }
        val kind = runCatching { HazardKind.valueOf(obj.optString("kind")) }.getOrNull() ?: return null
        val lat = obj.optDouble("lat", Double.NaN)
        val lon = obj.optDouble("lon", Double.NaN)
        if (lat.isNaN() || lon.isNaN()) return null
        val created = obj.optLong("created", 0L)
        val expires = obj.optLong("expires", 0L)
        if (created <= 0L || expires <= 0L) return null
        return RoadReport(
            id = id,
            kind = kind,
            point = GeoPoint(lat, lon),
            createdAtMillis = created,
            expiresAtMillis = expires,
            confirmations = obj.optInt("confirmations", 1).coerceAtLeast(1),
            roadName = obj.optString("road", "")
        )
    }

    companion object {
        private const val KEY_REPORTS = "reports"
        private const val MAX_REPORTS = 40
        private const val DEDUP_RADIUS_METERS = 150.0
        private const val CONFIRM_EXTENSION_MS = 20 * 60_000L

        fun defaultTtlMs(kind: HazardKind): Long = when (kind) {
            HazardKind.SPEED_CAMERA -> 24 * 60 * 60_000L
            HazardKind.ACCIDENT, HazardKind.ROADWORK -> 60 * 60_000L
            HazardKind.POLICE, HazardKind.TRAFFIC_JAM, HazardKind.HAZARD -> 45 * 60_000L
        }
    }
}
