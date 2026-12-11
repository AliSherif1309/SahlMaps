package com.sahl.maps.ui

import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.RoutePlan
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

/**
 * Shared MapLibre overlay renderer for both Phone and Android Auto:
 * - Warm Gold route casing (#D4A359)
 * - Live traffic-colored route segments (emerald green / amber / red)
 * - Destination gold marker + user location emerald/gold puck
 */
object MapRouteRenderer {

    private const val SRC_ROUTE_BASE = "sahl-route-base-src"
    private const val SRC_ROUTE_TRAFFIC_MOD = "sahl-route-mod-src"
    private const val SRC_ROUTE_TRAFFIC_HEAVY = "sahl-route-heavy-src"
    private const val SRC_USER = "sahl-user-src"
    private const val SRC_DEST = "sahl-dest-src"

    private const val LYR_ROUTE_CASING = "sahl-route-casing"
    private const val LYR_ROUTE_CLEAR = "sahl-route-clear"
    private const val LYR_ROUTE_MOD = "sahl-route-mod"
    private const val LYR_ROUTE_HEAVY = "sahl-route-heavy"
    private const val LYR_DEST_RING = "sahl-dest-ring"
    private const val LYR_DEST_DOT = "sahl-dest-dot"
    private const val LYR_USER_HALO = "sahl-user-halo"
    private const val LYR_USER_DOT = "sahl-user-dot"

    fun ensureLayers(style: Style) {
        if (style.getSource(SRC_ROUTE_BASE) != null) return

        style.addSource(GeoJsonSource(SRC_ROUTE_BASE))
        style.addSource(GeoJsonSource(SRC_ROUTE_TRAFFIC_MOD))
        style.addSource(GeoJsonSource(SRC_ROUTE_TRAFFIC_HEAVY))
        style.addSource(GeoJsonSource(SRC_DEST))
        style.addSource(GeoJsonSource(SRC_USER))

        style.addLayer(
            LineLayer(LYR_ROUTE_CASING, SRC_ROUTE_BASE).withProperties(
                lineColor("#D4A359"),
                lineWidth(11f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
        style.addLayer(
            LineLayer(LYR_ROUTE_CLEAR, SRC_ROUTE_BASE).withProperties(
                lineColor("#10B981"),
                lineWidth(6.5f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
        style.addLayer(
            LineLayer(LYR_ROUTE_MOD, SRC_ROUTE_TRAFFIC_MOD).withProperties(
                lineColor("#F59E0B"),
                lineWidth(6.5f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND)
            )
        )
        style.addLayer(
            LineLayer(LYR_ROUTE_HEAVY, SRC_ROUTE_TRAFFIC_HEAVY).withProperties(
                lineColor("#EF4444"),
                lineWidth(6.5f),
                lineCap(Property.LINE_CAP_ROUND),
                lineJoin(Property.LINE_JOIN_ROUND)
            )
        )

        // Destination gold pin
        style.addLayer(
            CircleLayer(LYR_DEST_RING, SRC_DEST).withProperties(
                circleRadius(10f),
                circleColor("#D4A359"),
                circleStrokeColor("#0E4D3B"),
                circleStrokeWidth(2.5f)
            )
        )
        style.addLayer(
            CircleLayer(LYR_DEST_DOT, SRC_DEST).withProperties(
                circleRadius(3.5f),
                circleColor("#0E4D3B")
            )
        )

        // User location emerald & gold puck
        style.addLayer(
            CircleLayer(LYR_USER_HALO, SRC_USER).withProperties(
                circleRadius(16f),
                circleColor("#0D9488"),
                circleOpacity(0.24f)
            )
        )
        style.addLayer(
            CircleLayer(LYR_USER_DOT, SRC_USER).withProperties(
                circleRadius(8.5f),
                circleColor("#0E4D3B"),
                circleStrokeColor("#D4A359"),
                circleStrokeWidth(2.5f)
            )
        )
    }

    fun updateUserLocation(style: Style, point: GeoPoint) {
        ensureLayers(style)
        val src = style.getSourceAs<GeoJsonSource>(SRC_USER) ?: return
        src.setGeoJson(Feature.fromGeometry(Point.fromLngLat(point.lon, point.lat)))
    }

    fun updateRoute(style: Style, route: RoutePlan?) {
        ensureLayers(style)
        val baseSrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_BASE) ?: return
        val modSrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_MOD) ?: return
        val heavySrc = style.getSourceAs<GeoJsonSource>(SRC_ROUTE_TRAFFIC_HEAVY) ?: return
        val destSrc = style.getSourceAs<GeoJsonSource>(SRC_DEST) ?: return

        if (route == null || route.points.size < 2) {
            baseSrc.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            modSrc.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            heavySrc.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            destSrc.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
            return
        }

        val allPts = route.points.map { Point.fromLngLat(it.lon, it.lat) }
        baseSrc.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(allPts)))

        val modFeatures = mutableListOf<Feature>()
        val heavyFeatures = mutableListOf<Feature>()
        for (sec in route.trafficSections) {
            val start = sec.startPointIndex.coerceIn(0, allPts.lastIndex)
            val end = sec.endPointIndex.coerceIn(start, allPts.lastIndex)
            if (end - start < 1) continue
            val seg = Feature.fromGeometry(LineString.fromLngLats(allPts.subList(start, end + 1)))
            when (sec.level) {
                CongestionLevel.MODERATE -> modFeatures.add(seg)
                CongestionLevel.HEAVY -> heavyFeatures.add(seg)
                CongestionLevel.CLEAR -> Unit
            }
        }
        modSrc.setGeoJson(FeatureCollection.fromFeatures(modFeatures))
        heavySrc.setGeoJson(FeatureCollection.fromFeatures(heavyFeatures))
        destSrc.setGeoJson(
            Feature.fromGeometry(
                Point.fromLngLat(route.destination.point.lon, route.destination.point.lat)
            )
        )
    }
}
