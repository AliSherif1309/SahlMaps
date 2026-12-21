package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint

/**
 * Deduplicates road-closed, traffic jam, incident, and road-report alerts so the SAME
 * incident never repeatedly pops up or interrupts turn-by-turn cards during a trip or
 * within a 15-minute cooldown window.
 *
 * Matches by incident ID AND by proximity (~150m radius) + type so API ID refreshes
 * near grid boundaries never re-trigger the same warning.
 */
class IncidentAlertDeduplicator(
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val dedupRadiusMeters: Double = DEDUP_RADIUS_METERS
) {
    private data class RecordedAlert(
        val idKey: String?,
        val prefix: String,
        val kind: String,
        val point: GeoPoint?,
        val routeId: Long,
        val expiresAtMs: Long
    )

    private var activeRouteId: Long = Long.MIN_VALUE
    private val tripRecords = mutableListOf<RecordedAlert>()
    private val cooldownRecords = mutableListOf<RecordedAlert>()

    @Synchronized
    fun shouldShowIncident(
        id: String,
        lat: Double,
        lon: Double,
        kind: String,
        routeId: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = checkAndRecord(
        prefix = "inc",
        idKey = id.trim().takeIf { it.isNotEmpty() }?.let { "inc:id:$it" },
        kind = kind.uppercase(),
        point = if (lat.isFinite() && lon.isFinite()) GeoPoint(lat, lon) else null,
        routeId = routeId,
        nowMs = nowMs
    )

    @Synchronized
    fun shouldShowReport(
        id: String,
        lat: Double,
        lon: Double,
        kind: String,
        routeId: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = checkAndRecord(
        prefix = "rep",
        idKey = id.trim().takeIf { it.isNotEmpty() }?.let { "rep:id:$it" },
        kind = kind.uppercase(),
        point = if (lat.isFinite() && lon.isFinite()) GeoPoint(lat, lon) else null,
        routeId = routeId,
        nowMs = nowMs
    )

    @Synchronized
    fun shouldShowJam(
        routeId: Long,
        startPointIndex: Int,
        lat: Double = Double.NaN,
        lon: Double = Double.NaN,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = checkAndRecord(
        prefix = "jam",
        idKey = "jam:seg:$routeId:$startPointIndex",
        kind = "JAM",
        point = if (lat.isFinite() && lon.isFinite()) GeoPoint(lat, lon) else null,
        routeId = routeId,
        nowMs = nowMs
    )

    @Synchronized
    fun resetTrip() {
        activeRouteId = Long.MIN_VALUE
        tripRecords.clear()
    }

    @Synchronized
    fun clearAll() {
        activeRouteId = Long.MIN_VALUE
        tripRecords.clear()
        cooldownRecords.clear()
    }

    private fun checkAndRecord(
        prefix: String,
        idKey: String?,
        kind: String,
        point: GeoPoint?,
        routeId: Long,
        nowMs: Long
    ): Boolean {
        if (idKey == null && point == null) return false
        if (routeId != activeRouteId) {
            activeRouteId = routeId
            tripRecords.clear()
        }
        cooldownRecords.removeAll { nowMs >= it.expiresAtMs }

        if (tripRecords.any { matches(it, prefix, idKey, kind, point) }) return false
        if (cooldownRecords.any { matches(it, prefix, idKey, kind, point) }) return false

        val rec = RecordedAlert(
            idKey = idKey,
            prefix = prefix,
            kind = kind,
            point = point,
            routeId = routeId,
            expiresAtMs = nowMs + cooldownMs
        )
        tripRecords.add(rec)
        cooldownRecords.add(rec)
        return true
    }

    private fun matches(
        rec: RecordedAlert,
        prefix: String,
        idKey: String?,
        kind: String,
        point: GeoPoint?
    ): Boolean {
        if (rec.prefix != prefix) return false
        if (idKey != null && rec.idKey != null && rec.idKey == idKey) return true
        if (point != null && rec.point != null && rec.kind == kind) {
            if (GeoMath.distanceMeters(rec.point, point) <= dedupRadiusMeters) return true
        }
        return false
    }

    companion object {
        const val BANNER_AUTO_DISMISS_MS = 5_500L
        const val DEFAULT_COOLDOWN_MS = 15L * 60L * 1_000L
        const val DEDUP_RADIUS_METERS = 150.0
    }
}
