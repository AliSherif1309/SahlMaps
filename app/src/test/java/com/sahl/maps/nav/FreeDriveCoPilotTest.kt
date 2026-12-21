package com.sahl.maps.nav

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeDriveCoPilotTest {

    private val origin = GeoPoint(25.2800, 51.5300)

    @Test
    fun coPilotSpeedThreshold_startsAt15Kmh() {
        assertFalse(CameraAlertEngine.isFreeDriveCoPilotSpeed(0))
        assertFalse(CameraAlertEngine.isFreeDriveCoPilotSpeed(14))
        assertTrue(CameraAlertEngine.isFreeDriveCoPilotSpeed(15))
        assertTrue(CameraAlertEngine.isFreeDriveCoPilotSpeed(80))
    }

    @Test
    fun freeDrive_alertsSameDirectionCameraWithin35mLateralCorridor() {
        val ahead = GeoMath.projectPoint(origin, 0.0, 250.0)
        val slightOffset = GeoMath.projectPoint(ahead, 90.0, 12.0)
        val cam = CameraPin("same_dir", CameraType.SPEED, slightOffset.lat, slightOffset.lon, bearingDeg = 5f)

        val alert = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(cam),
            currentPos = origin,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 60f,
            routePoints = null
        )

        assertNotNull(alert)
        assertEquals("same_dir", alert!!.camera.id)
    }

    @Test
    fun freeDrive_suppressesParallelRoadCameraOutside35mCorridor() {
        // 300m north, 55m east -> bearing ~10.4° (inside 40° cone!) but lateral offset is 55m (> 35m)
        val ahead = GeoMath.projectPoint(origin, 0.0, 300.0)
        val parallelPoint = GeoMath.projectPoint(ahead, 90.0, 55.0)
        val parallelCam = CameraPin("parallel", CameraType.SPEED, parallelPoint.lat, parallelPoint.lon, bearingDeg = 0f)

        val alert = CameraAlertEngine.findVisibleApproachingCamera(
            cameras = listOf(parallelCam),
            currentPos = origin,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            speedKmh = 60f,
            routePoints = null
        )

        assertNull(alert)
    }

    @Test
    fun freeDrive_suppressesOppositeAndPerpendicularDirectionCameras() {
        val ahead = GeoMath.projectPoint(origin, 0.0, 220.0)
        val oppositeCam = CameraPin("opp", CameraType.SPEED, ahead.lat, ahead.lon, bearingDeg = 180f)
        val crossCam = CameraPin("cross", CameraType.RED_LIGHT, ahead.lat, ahead.lon, bearingDeg = 90f)

        assertNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(oppositeCam),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 60f,
                routePoints = null
            )
        )
        assertNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(crossCam),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 60f,
                routePoints = null
            )
        )
    }

    @Test
    fun freeDrive_suppressesBehindCameraAndAutoDismissesAfterPassing() {
        val behind = GeoMath.projectPoint(origin, 180.0, 80.0)
        val behindCam = CameraPin("behind", CameraType.SPEED, behind.lat, behind.lon, bearingDeg = 0f)
        assertNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(behindCam),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 60f,
                routePoints = null
            )
        )

        val ahead = GeoMath.projectPoint(origin, 0.0, 35.0)
        val passingCam = CameraPin("pass", CameraType.SPEED, ahead.lat, ahead.lon, bearingDeg = 0f)
        assertNull(
            CameraAlertEngine.findVisibleApproachingCamera(
                cameras = listOf(passingCam),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                speedKmh = 60f,
                routePoints = null,
                activeCameraId = "pass",
                activeCameraMinDistMeters = 15
            )
        )
    }
}
