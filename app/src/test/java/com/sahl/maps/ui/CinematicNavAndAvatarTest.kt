package com.sahl.maps.ui

import android.app.Application
import android.graphics.Bitmap
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CinematicNavAndAvatarTest {

    @Test
    fun fractionalRouteTrimSplitsAtExactInterpolatedPoint() {
        val p0 = GeoPoint(24.7100, 46.6700)
        val p1 = GeoPoint(24.7120, 46.6700)
        val p2 = GeoPoint(24.7120, 46.6720)
        val route = listOf(p0, p1, p2)

        // Exact midpoint on segment 0 (p0 -> p1)
        val mid = GeoPoint(24.7110, 46.6700)
        val slice = MapRouteRenderer.sliceRouteAtPoint(route, mid, hintSegmentIndex = 0)
        assertNotNull(slice)
        slice!!

        assertEquals(0, slice.segmentIndex)
        assertEquals(mid.lat, slice.splitPoint.lat, 1e-6)
        assertEquals(mid.lon, slice.splitPoint.lon, 1e-6)

        // Active ribbon starts cleanly at exact interpolated splitPoint
        assertEquals(slice.splitPoint.lat, slice.ahead.first().lat, 1e-6)
        assertEquals(slice.splitPoint.lon, slice.ahead.first().lon, 1e-6)
        assertEquals(3, slice.ahead.size)
        assertEquals(p1, slice.ahead[1])
        assertEquals(p2, slice.ahead[2])

        // Traversed ends at exact splitPoint
        assertEquals(2, slice.traversed.size)
        assertEquals(p0, slice.traversed[0])
        assertEquals(slice.splitPoint.lat, slice.traversed.last().lat, 1e-6)
        assertEquals(slice.splitPoint.lon, slice.traversed.last().lon, 1e-6)

        // Traffic section slicing: passed section dropped, straddling section starts at splitPoint
        assertNull(MapRouteRenderer.sliceTrafficSegment(route, 0, 0, slice.segmentIndex, slice.splitPoint))
        val straddle = MapRouteRenderer.sliceTrafficSegment(route, 0, 2, slice.segmentIndex, slice.splitPoint)
        assertNotNull(straddle)
        assertEquals(slice.splitPoint, straddle!!.first())
        assertEquals(p2, straddle.last())
    }

    @Test
    fun smoothRouteCornersPreservesEndpointsAndMapping() {
        val route = listOf(
            GeoPoint(24.7100, 46.6700),
            GeoPoint(24.7110, 46.6700),
            GeoPoint(24.7110, 46.6710)
        )
        val smoothed = MapRouteRenderer.smoothRouteCorners(route)
        assertEquals(route.first(), smoothed.points.first())
        assertEquals(route.last(), smoothed.points.last())
        assertTrue(smoothed.points.size >= route.size)
        assertEquals(route.size, smoothed.originalToSmoothedIndex.size)
        assertEquals(0, smoothed.originalToSmoothedIndex.first())
        assertEquals(smoothed.points.lastIndex, smoothed.originalToSmoothedIndex.last())
    }

    @Test
    fun predictiveBearingAnticipatesTurnAndSmoothsAcross359To0() {
        // Northbound for ~100m then 90-degree East turn
        val p0 = GeoPoint(24.71000, 46.67000)
        val p1 = GeoPoint(24.71090, 46.67000)
        val p2 = GeoPoint(24.71090, 46.67100)
        val route = listOf(p0, p1, p2)

        // ~15m before the 90-degree turn: 32m look-ahead should already bend noticeably East (> 15 deg)
        val nearTurn = GeoPoint(24.71076, 46.67000)
        val predBearing = MapRouteRenderer.computePredictiveBearing(
            currentPos = nearTurn,
            fallbackBearing = 0f,
            routePoints = route,
            hintSegmentIndex = 0,
            lookAheadMeters = 32.0
        )
        assertTrue("Expected predictive bearing > 15 deg, was $predBearing", predBearing in 15f..89f)

        // 359 <-> 0 circular smoothing must take the 2-degree short arc, never jumping via 180
        val crossUp = MapRouteRenderer.smoothBearingCircular(359f, 1f, dtSec = 0.016f, tauSec = 0.25f)
        assertTrue("Expected 359->1 short arc, got $crossUp", crossUp >= 359f || crossUp <= 1.1f)

        val crossDown = MapRouteRenderer.smoothBearingCircular(1f, 359f, dtSec = 0.016f, tauSec = 0.25f)
        assertTrue("Expected 1->359 short arc, got $crossDown", crossDown <= 1f || crossDown >= 358.9f)

        // Speed-adaptive pitch stays smoothly in 52..60 deg
        for (spd in listOf(0f, 30f, 60f, 100f, 160f)) {
            val (zoom, pitch) = MapRouteRenderer.navAdaptiveCamera(spd)
            assertTrue("Zoom $zoom out of bounds for speed $spd", zoom in 15.5..18.0)
            assertTrue("Pitch $pitch out of 52..60 for speed $spd", pitch in 52.0..60.0)
        }
    }

    @Test
    fun navAvatarRendererProduces256pxLuxuryBitmapsForAll7x5Combinations() {
        assertEquals(256, NavAvatarRenderer.BITMAP_SIZE)
        val expectedUniqueSprites = NavAvatarStyle.entries.map { it.drawableRes3d }.toSet().size
        val rendered = HashSet<Bitmap>()

        for (style in NavAvatarStyle.entries) {
            for (color in NavAvatarColor.entries) {
                val bmp = NavAvatarRenderer.renderPuckBitmap(style, color)
                assertFalse(bmp.isRecycled)
                assertEquals(256, bmp.width)
                assertEquals(256, bmp.height)
                assertEquals(Bitmap.Config.ARGB_8888, bmp.config)
                rendered.add(bmp)

                val preview = NavAvatarRenderer.renderPreviewBitmap(style, color, 160)
                assertFalse(preview.isRecycled)
                assertEquals(160, preview.width)
                assertEquals(160, preview.height)
            }
        }
        assertEquals(expectedUniqueSprites, rendered.size)

        // Also verify with Application context initialized (6-pack 256x256 studio PNG decode)
        NavAvatarRenderer.init(RuntimeEnvironment.getApplication())
        val renderedWithCtx = HashSet<Bitmap>()
        for (style in NavAvatarStyle.entries) {
            for (color in NavAvatarColor.entries) {
                val bmp = NavAvatarRenderer.renderPuckBitmap(style, color)
                assertFalse(bmp.isRecycled)
                assertEquals(256, bmp.width)
                assertEquals(256, bmp.height)
                assertEquals(Bitmap.Config.ARGB_8888, bmp.config)
                renderedWithCtx.add(bmp)
            }
        }
        assertEquals(expectedUniqueSprites, renderedWithCtx.size)
    }

    @Test
    fun smoothScalar_convergesMonotonicallyAndHandlesNaN() {
        var v = 10.0
        val target = 50.0
        for (i in 0 until 20) {
            val next = MapRouteRenderer.smoothScalar(v, target, dtSec = 0.016f, tauSec = 0.14f)
            assertTrue("Expected $next in ($v, $target]", next > v && next <= target)
            v = next
        }
        assertEquals(target, MapRouteRenderer.smoothScalar(Double.NaN, target, 0.016f, 0.14f), 1e-6)
        assertEquals(20.0, MapRouteRenderer.smoothScalar(10.0, 20.0, 1.0f, 0.01f), 1e-6)
    }

    @Test
    fun advanceAlongPolyline_followsCornerWithoutCutting() {
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoPoint(25.2810, 51.5300) // ~111m north
        val p2 = GeoPoint(25.2810, 51.5310) // ~100m east
        val route = listOf(p0, p1, p2)

        val res = MapRouteRenderer.advanceAlongPolyline(route, p0, distanceMeters = 140.0, hintSegmentIndex = 0)
        assertNotNull(res)
        val (pt, segIdx) = res!!
        assertEquals(1, segIdx)
        assertEquals(p1.lat, pt.lat, 1e-5)
        assertTrue("Expected point east of corner, lon=${pt.lon}", pt.lon > p1.lon)
    }

    @Test
    fun maneuverAwareCamera_zoomsInAndPitchesDownNearTurn() {
        val (farZoom, farPitch) = MapRouteRenderer.navAdaptiveCamera(60f, 500, ManeuverKind.TURN_RIGHT)
        val (nearZoom, nearPitch) = MapRouteRenderer.navAdaptiveCamera(60f, 40, ManeuverKind.TURN_RIGHT)
        val (straightZoom, straightPitch) = MapRouteRenderer.navAdaptiveCamera(60f, 40, ManeuverKind.STRAIGHT)

        assertTrue("Expected nearZoom ($nearZoom) > farZoom ($farZoom)", nearZoom > farZoom + 0.5)
        assertTrue("Expected nearPitch ($nearPitch) < farPitch ($farPitch)", nearPitch < farPitch - 3.0)
        assertEquals(farZoom, straightZoom, 1e-6)
        assertEquals(farPitch, straightPitch, 1e-6)
    }

    @Test
    fun computeTurnArrowGeometry_buildsBentStemAndExitBearing() {
        val p0 = GeoPoint(25.2800, 51.5300)
        val p1 = GeoPoint(25.2805, 51.5300) // ~55m north
        val p2 = GeoPoint(25.2805, 51.5306) // ~60m east
        val geom = MapRouteRenderer.computeTurnArrowGeometry(listOf(p0, p1, p2), p1, hintSegmentIndex = 0)
        assertNotNull(geom)
        geom!!
        assertTrue(geom.stemPoints.size >= 3)
        assertEquals(p1.lat, geom.tipPoint.lat, 1e-4)
        assertTrue("Expected east exit bearing near 90 deg, was ${geom.exitBearing}", geom.exitBearing in 80f..100f)
    }

    @Test
    fun pickEtaPillAnchor_prefersDivergingSegmentOnAlternativeRoute() {
        val routeA = (0..10).map { i -> GeoPoint(25.2800 + i * 0.001, 51.5300) }
        val routeB = (0..10).map { i ->
            val lonOffset = if (i in 4..6) 0.004 else 0.0
            GeoPoint(25.2800 + i * 0.001, 51.5300 + lonOffset)
        }
        val anchor = MapRouteRenderer.pickEtaPillAnchor(routeB, listOf(routeA))
        assertNotNull(anchor)
        assertTrue("Expected anchor on diverged branch, lon=${anchor!!.lon}", anchor.lon > 51.5320)
    }
}
