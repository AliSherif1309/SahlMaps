package com.sahl.maps.nav

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.PlaceResult

/**
 * Pure minimal-detour scoring for the one-tap "Mosque on route" Prayer-Aware ETA action.
 * Picks the mosque sitting closest to the remaining route corridor ahead, gently favoring
 * mosques reached sooner when lateral detours are comparable.
 */
object MosqueOnRoutePolicy {

    const val DEFAULT_MAX_DETOUR_METERS = 2500.0
    const val ALONG_ROUTE_WEIGHT = 0.05

    data class ScoredMosque(
        val place: PlaceResult,
        val detourMeters: Double,
        val alongRouteMeters: Double,
        val score: Double
    )

    fun scoreMosque(
        place: PlaceResult,
        remainingRoute: List<GeoPoint>
    ): ScoredMosque? {
        if (remainingRoute.size < 2) return null
        if (!place.point.lat.isFinite() || !place.point.lon.isFinite()) return null
        val snap = GeoMath.snapToPolyline(place.point, remainingRoute)
        val detour = snap.distanceOffRouteMeters
        val along = snap.distanceAlongRouteMeters
        if (!detour.isFinite() || !along.isFinite()) return null
        val score = detour + (along.coerceAtLeast(0.0) * ALONG_ROUTE_WEIGHT)
        return ScoredMosque(
            place = place,
            detourMeters = detour,
            alongRouteMeters = along,
            score = score
        )
    }

    fun pickBestMosque(
        candidates: List<PlaceResult>,
        remainingRoute: List<GeoPoint>,
        maxDetourMeters: Double = DEFAULT_MAX_DETOUR_METERS
    ): ScoredMosque? {
        if (candidates.isEmpty() || remainingRoute.size < 2) return null
        var best: ScoredMosque? = null
        for (candidate in candidates) {
            val scored = scoreMosque(candidate, remainingRoute) ?: continue
            if (scored.detourMeters > maxDetourMeters) continue
            if (best == null || scored.score < best.score) {
                best = scored
            }
        }
        return best
    }
}
