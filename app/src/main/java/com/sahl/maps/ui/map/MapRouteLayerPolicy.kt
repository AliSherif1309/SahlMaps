package com.sahl.maps.ui.map

import android.graphics.Color
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SahlMapStyles
import com.sahl.maps.data.CongestionLevel
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.TrafficSection
import com.sahl.maps.ui.MapRouteRenderer
import org.maplibre.android.style.expressions.Expression
import java.util.Locale

/**
 * Pure style layer z-order placement planners, traffic gradient expression builders,
 * and icon/puck sizing policy extracted from [MapRouteRenderer].
 */
internal object MapRouteLayerPolicy {

    fun isBaseGeometryOrTrafficLayer(layer: MapRouteRenderer.StyleLayerDescriptor): Boolean {
        val id = layer.id.lowercase(Locale.ROOT)
        if (id == SahlMapStyles.TOMTOM_BUILDING_3D_LAYER_ID) return true
        if (id.startsWith("sahl-")) return false
        if (!layer.isSymbol) return true
        val looksLikeLabel = id.contains("label") ||
            id.contains("shield") ||
            id.contains("poi") ||
            id.contains("place") ||
            id.contains("name") ||
            id.contains("text")
        if (looksLikeLabel) return false
        return id.contains("oneway") ||
            id.contains("arrow") ||
            id.contains("traffic") ||
            id.contains("flow") ||
            id.contains("road") ||
            id.contains("building") ||
            id.contains("bridge") ||
            id.contains("tunnel")
    }

    fun resolveRouteStackAnchor(layers: List<MapRouteRenderer.StyleLayerDescriptor>): String? {
        val lastBaseGeomIdx = layers.indexOfLast { isBaseGeometryOrTrafficLayer(it) }
        val candidatesAfter = layers
            .drop(lastBaseGeomIdx + 1)
            .filter { layer ->
                layer.isSymbol &&
                    !layer.id.startsWith("sahl-") &&
                    !isBaseGeometryOrTrafficLayer(layer)
            }
        if (candidatesAfter.isEmpty()) return null
        val preferred = listOf("poi-landmarks", "highway-shields", "road-labels")
        for (pref in preferred) {
            if (candidatesAfter.any { it.id == pref }) return pref
        }
        return candidatesAfter.first().id
    }

    fun resolveAltRouteLayerPlacement(
        layers: List<MapRouteRenderer.StyleLayerDescriptor>,
        altRouteLayerIds: List<String>,
        routeCasingLayerId: String
    ): MapRouteRenderer.AltRouteLayerPlacement {
        val lastBaseGeomIdx = layers.indexOfLast { isBaseGeometryOrTrafficLayer(it) }
        val activeCasingIdx = layers.indexOfFirst { it.id == routeCasingLayerId }
        val activeBuried = activeCasingIdx in 0..lastBaseGeomIdx
        val altIndices = altRouteLayerIds.map { targetId -> layers.indexOfFirst { it.id == targetId } }
        val allPresent = altIndices.all { it >= 0 }
        val consecutiveOrder = allPresent &&
            (0 until altIndices.lastIndex).all { i -> altIndices[i] + 1 == altIndices[i + 1] }
        val aboveAllBaseGeom = allPresent && altIndices.first() > lastBaseGeomIdx

        val anchor = resolveRouteStackAnchor(layers)
        if (activeBuried) {
            return MapRouteRenderer.AltRouteLayerPlacement(
                alreadyOptimal = false,
                belowLayerId = anchor,
                activeRouteNeedsRelift = true
            )
        }
        val immediatelyBelowActiveCasing = if (activeCasingIdx >= 0) {
            allPresent && altIndices.last() + 1 == activeCasingIdx
        } else {
            true
        }
        val optimal = consecutiveOrder && aboveAllBaseGeom && immediatelyBelowActiveCasing
        val targetBelow = if (activeCasingIdx >= 0) routeCasingLayerId else anchor
        return MapRouteRenderer.AltRouteLayerPlacement(
            alreadyOptimal = optimal,
            belowLayerId = targetBelow,
            activeRouteNeedsRelift = false
        )
    }

    fun resolveRouteTrafficLayerPlacement(
        layerIds: List<String>,
        clearLayerId: String,
        modLayerId: String,
        slowLayerId: String,
        heavyLayerId: String,
        turnAndPuckLayerIds: List<String>,
        aboveTrafficAnchorIds: List<String>
    ): MapRouteRenderer.RouteTrafficLayerPlacement {
        val clearIdx = layerIds.indexOf(clearLayerId)
        val modIdx = layerIds.indexOf(modLayerId)
        val slowIdx = layerIds.indexOf(slowLayerId)
        val heavyIdx = layerIds.indexOf(heavyLayerId)
        val firstTurnOrPuckIdx = turnAndPuckLayerIds
            .map { layerIds.indexOf(it) }
            .filter { it >= 0 }
            .minOrNull() ?: Int.MAX_VALUE
        val firstTurnOrPuckId = if (firstTurnOrPuckIdx < layerIds.size) layerIds[firstTurnOrPuckIdx] else null

        if (clearIdx >= 0 && clearIdx > firstTurnOrPuckIdx) {
            return MapRouteRenderer.RouteTrafficLayerPlacement(
                alreadyOptimal = false,
                belowLayerId = firstTurnOrPuckId,
                aboveLayerId = null,
                activeRouteNeedsReorder = true
            )
        }

        val allPresent = modIdx >= 0 && slowIdx >= 0 && heavyIdx >= 0
        val strictlyAboveClear = clearIdx >= 0 && modIdx > clearIdx
        val ascendingSeverity = allPresent && modIdx < slowIdx && slowIdx < heavyIdx
        val strictlyBelowTurnAndPuck = allPresent && heavyIdx < firstTurnOrPuckIdx

        val anchorAboveClear = if (clearIdx >= 0) {
            aboveTrafficAnchorIds
                .map { id -> id to layerIds.indexOf(id) }
                .filter { (_, idx) -> idx > clearIdx }
                .minByOrNull { (_, idx) -> idx }
                ?.first
        } else {
            firstTurnOrPuckId
        }
        val anchorIdx = anchorAboveClear?.let { layerIds.indexOf(it) } ?: Int.MAX_VALUE
        val belowAnchor = allPresent && heavyIdx < anchorIdx

        val optimal = allPresent && strictlyAboveClear && ascendingSeverity && strictlyBelowTurnAndPuck && belowAnchor
        return MapRouteRenderer.RouteTrafficLayerPlacement(
            alreadyOptimal = optimal,
            belowLayerId = anchorAboveClear,
            aboveLayerId = if (clearIdx >= 0) clearLayerId else null,
            activeRouteNeedsReorder = false
        )
    }

    fun resolveCameraLayerPlacement(
        layerIds: List<String>,
        camerasLayerId: String,
        puckLayerIds: List<String>
    ): MapRouteRenderer.CameraLayerPlacement {
        val puckAnchor = layerIds.firstOrNull { it in puckLayerIds }
        val camIdx = layerIds.indexOf(camerasLayerId)
        if (camIdx < 0) {
            return MapRouteRenderer.CameraLayerPlacement(alreadyOptimal = false, belowLayerId = puckAnchor)
        }
        if (puckAnchor == null) {
            return MapRouteRenderer.CameraLayerPlacement(alreadyOptimal = (camIdx == layerIds.lastIndex), belowLayerId = null)
        }
        val puckIdx = layerIds.indexOf(puckAnchor)
        val hasNonPuckAbove = ((camIdx + 1) until layerIds.size).any { idx ->
            layerIds[idx] !in puckLayerIds
        }
        val optimal = !hasNonPuckAbove && camIdx < puckIdx
        return MapRouteRenderer.CameraLayerPlacement(alreadyOptimal = optimal, belowLayerId = puckAnchor)
    }

    data class CameraLayerCollisionPolicy(
        val allowOverlap: Boolean,
        val ignorePlacement: Boolean,
        val iconPaddingDp: Float
    )

    /**
     * Collision policy for camera symbol layers:
     * - Overview/explore camera layer (`isAlertedActive = false`) declutters stacked pins cleanly.
     * - Alerted/approaching active safety cameras (`isAlertedActive = true`) are never hidden.
     */
    fun cameraCollisionPolicy(isAlertedActive: Boolean): CameraLayerCollisionPolicy =
        if (isAlertedActive) {
            CameraLayerCollisionPolicy(allowOverlap = true, ignorePlacement = true, iconPaddingDp = 0f)
        } else {
            CameraLayerCollisionPolicy(allowOverlap = false, ignorePlacement = false, iconPaddingDp = 4f)
        }

    fun cameraIconZoomStops(
        baseStops: List<Pair<Int, Float>>,
        scale: Float
    ): List<Pair<Int, Float>> {
        val clamped = MapsPrefs.clampCameraIconScale(scale)
        return baseStops.map { (zoom, baseSize) -> zoom to (baseSize * clamped) }
    }

    fun mapTrafficSectionsToSmoothed(
        rawSections: List<TrafficSection>,
        origToSmoothed: IntArray,
        smoothedSize: Int
    ): List<MapRouteRenderer.RouteTrafficSpan> {
        if (rawSections.isEmpty() || origToSmoothed.isEmpty() || smoothedSize < 2) return emptyList()
        val maxOrigIdx = origToSmoothed.lastIndex
        val maxSmoothIdx = smoothedSize - 1
        return rawSections.mapNotNull { sec ->
            if (sec.level == CongestionLevel.CLEAR) return@mapNotNull null
            val sRaw = sec.startPointIndex.coerceIn(0, maxOrigIdx)
            val eRaw = sec.endPointIndex.coerceIn(sRaw, maxOrigIdx)
            val sSmooth = origToSmoothed[sRaw].coerceIn(0, maxSmoothIdx)
            val eSmooth = origToSmoothed[eRaw].coerceIn(sSmooth, maxSmoothIdx)
            if (eSmooth - sSmooth < 1) null else MapRouteRenderer.RouteTrafficSpan(sSmooth, eSmooth, sec.level)
        }
    }

    fun buildTrimmedTrafficBands(
        smoothedPoints: List<GeoPoint>,
        trafficSections: List<MapRouteRenderer.RouteTrafficSpan>,
        splitSegmentIndex: Int,
        splitPoint: GeoPoint?
    ): MapRouteRenderer.TrimmedTrafficBands {
        if (smoothedPoints.size < 2 || trafficSections.isEmpty()) {
            return MapRouteRenderer.TrimmedTrafficBands(emptyList(), emptyList(), emptyList(), "")
        }
        val maxIdx = smoothedPoints.lastIndex
        val clampedSplit = splitSegmentIndex.coerceIn(0, maxIdx)
        val modList = ArrayList<List<GeoPoint>>(trafficSections.size)
        val slowList = ArrayList<List<GeoPoint>>(trafficSections.size)
        val heavyList = ArrayList<List<GeoPoint>>(trafficSections.size)
        val sigBuilder = StringBuilder()

        for (sec in trafficSections) {
            val segGeo = if (splitPoint != null) {
                MapRouteGeometryMath.sliceTrafficSegment(smoothedPoints, sec.startIdx, sec.endIdx, clampedSplit, splitPoint)
            } else {
                val start = sec.startIdx.coerceIn(clampedSplit, maxIdx)
                val end = sec.endIdx.coerceIn(start, maxIdx)
                if (end - start >= 1) smoothedPoints.subList(start, end + 1) else null
            }
            if (segGeo != null && segGeo.size >= 2) {
                val activeStart = if (sec.startIdx <= clampedSplit) clampedSplit else sec.startIdx
                sigBuilder.append(sec.level.ordinal).append(':').append(activeStart).append('-').append(sec.endIdx).append(';')
                when (sec.level) {
                    CongestionLevel.MODERATE -> modList.add(segGeo)
                    CongestionLevel.SLOW -> slowList.add(segGeo)
                    CongestionLevel.HEAVY -> heavyList.add(segGeo)
                    CongestionLevel.CLEAR -> Unit
                }
            }
        }
        return MapRouteRenderer.TrimmedTrafficBands(
            moderate = modList,
            slow = slowList,
            heavy = heavyList,
            signature = sigBuilder.toString()
        )
    }

    fun buildTrafficGradientSpans(
        cumulativeDistances: DoubleArray,
        trafficSections: List<MapRouteRenderer.RouteTrafficSpan>,
        baseStartAlongM: Double
    ): List<MapRouteRenderer.TrafficGradientSpan> {
        if (cumulativeDistances.size < 2 || trafficSections.isEmpty()) return emptyList()
        val totalLen = cumulativeDistances.last()
        val remainingLen = (totalLen - baseStartAlongM).coerceAtLeast(1.0)
        val maxIdx = cumulativeDistances.lastIndex
        val out = ArrayList<MapRouteRenderer.TrafficGradientSpan>(trafficSections.size)
        for (sec in trafficSections) {
            if (sec.level == CongestionLevel.CLEAR) continue
            val sDist = cumulativeDistances[sec.startIdx.coerceIn(0, maxIdx)]
            val eDist = cumulativeDistances[sec.endIdx.coerceIn(0, maxIdx)]
            if (eDist <= baseStartAlongM) continue
            val sFrac = ((sDist - baseStartAlongM) / remainingLen).coerceIn(0.0, 1.0)
            val eFrac = ((eDist - baseStartAlongM) / remainingLen).coerceIn(sFrac, 1.0)
            if (eFrac - sFrac >= 0.0002) {
                out.add(MapRouteRenderer.TrafficGradientSpan(sFrac, eFrac, sec.level))
            }
        }
        return out
    }

    fun computePassedRouteGradientStops(
        puckAlongM: Double,
        trimmedBaseAlongM: Double,
        currentLineLengthM: Double,
        behindFeatherMeters: Double
    ): MapRouteRenderer.PassedRouteGradientStops {
        val safeLen = currentLineLengthM.coerceAtLeast(1.0)
        val puckFrac = ((puckAlongM - trimmedBaseAlongM) / safeLen).coerceIn(0.0, 0.9998)
        val featherFrac = (behindFeatherMeters.coerceAtLeast(0.0) / safeLen).coerceIn(1e-6, 0.0005)
        if (puckFrac <= featherFrac) {
            return MapRouteRenderer.PassedRouteGradientStops(puckFrac, 0.0, 0.0)
        }
        return MapRouteRenderer.PassedRouteGradientStops(
            puckFrac = puckFrac,
            transparentEndFrac = (puckFrac - featherFrac).coerceAtLeast(0.0),
            solidStartFrac = puckFrac
        )
    }

    fun buildRouteGradientExpression(
        progressFrac: Double,
        trafficSpans: List<MapRouteRenderer.TrafficGradientSpan>,
        clearColorHex: String,
        isDark: Boolean,
        routeLengthMeters: Double
    ): Expression {
        val p = progressFrac.coerceIn(0.0, 0.9998)
        val featherFrac = if (routeLengthMeters.isFinite() && routeLengthMeters > 1.0) {
            (MapRouteRenderer.ROUTE_BEHIND_PUCK_ANCHOR_M / routeLengthMeters).coerceIn(1e-6, 0.0005)
        } else {
            0.00005
        }
        val (modHex, slowHex, heavyHex) = MapRouteRenderer.routeTrafficColors(isDark)
        val stops = ArrayList<Pair<Double, Expression>>()
        val transparent = Expression.rgba(0, 0, 0, 0.0)
        fun colorExpr(hex: String): Expression {
            val c = Color.parseColor(hex)
            return Expression.rgba(Color.red(c), Color.green(c), Color.blue(c), 1.0)
        }
        fun colorForLevel(level: CongestionLevel): Expression = when (level) {
            CongestionLevel.MODERATE -> colorExpr(modHex)
            CongestionLevel.SLOW -> colorExpr(slowHex)
            CongestionLevel.HEAVY -> colorExpr(heavyHex)
            CongestionLevel.CLEAR -> colorExpr(clearColorHex)
        }
        fun addStop(pos: Double, expr: Expression) {
            val clamped = pos.coerceIn(0.0, 1.0)
            val last = stops.lastOrNull()?.first ?: -1.0
            val safe = if (clamped <= last) (last + 0.000001).coerceAtMost(1.0) else clamped
            if (safe > last) stops.add(safe to expr)
        }

        val clearExpr = colorExpr(clearColorHex)
        val sortedSpans = trafficSpans
            .filter { it.level != CongestionLevel.CLEAR && it.endFrac > p + 0.0001 }
            .sortedBy { it.startFrac }

        val activeAtP = sortedSpans.firstOrNull { it.startFrac <= p + 0.0001 && it.endFrac > p + 0.0001 }
        val startExpr = activeAtP?.let { colorForLevel(it.level) } ?: clearExpr

        val hasTransparentPrefix = p > maxOf(0.0001, featherFrac)
        if (hasTransparentPrefix) {
            addStop(0.0, transparent)
            addStop((p - featherFrac).coerceAtLeast(0.000001), transparent)
            addStop(p, startExpr)
        } else {
            addStop(0.0, startExpr)
        }

        var cursor = if (hasTransparentPrefix) p else 0.0
        for (span in sortedSpans) {
            val s = maxOf(span.startFrac, cursor)
            val e = span.endFrac.coerceIn(s, 1.0)
            if (e - s < 0.0002) continue
            val cExpr = colorForLevel(span.level)
            if (s > cursor + 0.00015) {
                addStop((s - 0.00005).coerceAtLeast(cursor + 0.00001), clearExpr)
            }
            addStop(s, cExpr)
            addStop(e, cExpr)
            cursor = e
            if (e < 0.9997) {
                addStop((e + 0.0001).coerceAtMost(1.0), clearExpr)
            }
        }
        if (stops.size < 2 || stops.last().first < 1.0) {
            addStop(1.0, clearExpr)
        }
        val exprStops = stops.map { (pos, col) -> Expression.stop(pos, col) }.toTypedArray()
        return Expression.interpolate(Expression.linear(), Expression.lineProgress(), *exprStops)
    }

    fun buildSolidTrimGradientExpression(
        progressFrac: Double,
        colorHex: String,
        alpha: Double,
        routeLengthMeters: Double
    ): Expression {
        val p = progressFrac.coerceIn(0.0, 0.9998)
        val featherFrac = if (routeLengthMeters.isFinite() && routeLengthMeters > 1.0) {
            (MapRouteRenderer.ROUTE_BEHIND_PUCK_ANCHOR_M / routeLengthMeters).coerceIn(1e-6, 0.0005)
        } else {
            0.00005
        }
        val c = Color.parseColor(colorHex)
        val solid = Expression.rgba(Color.red(c), Color.green(c), Color.blue(c), alpha.coerceIn(0.0, 1.0))
        val transparent = Expression.rgba(0, 0, 0, 0.0)
        return if (p > maxOf(0.0001, featherFrac)) {
            val pre = (p - featherFrac).coerceAtLeast(0.000001)
            Expression.interpolate(
                Expression.linear(),
                Expression.lineProgress(),
                Expression.stop(0.0, transparent),
                Expression.stop(pre, transparent),
                Expression.stop(p, solid),
                Expression.stop(1.0, solid)
            )
        } else {
            Expression.interpolate(
                Expression.linear(),
                Expression.lineProgress(),
                Expression.stop(0.0, solid),
                Expression.stop(1.0, solid)
            )
        }
    }
}
