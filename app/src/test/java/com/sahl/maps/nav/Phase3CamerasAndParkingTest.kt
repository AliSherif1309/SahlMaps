package com.sahl.maps.nav

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ParkedCar
import com.sahl.maps.data.SavedPlacesStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import android.app.Application
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase3CamerasAndParkingTest {

    private val origin = GeoPoint(25.2854, 51.5310) // Doha center

    @Test
    fun cameraAlert_triggersWithin400mAhead() {
        // ~220m north of origin
        val camAhead = CameraPin(
            id = "cam_ahead",
            type = CameraType.SEATBELT_PHONE,
            lat = 25.2874,
            lon = 51.5310,
            bearingDeg = 0f,
            isCustom = true
        )
        val alert = CameraAlertEngine.findApproachingCamera(
            cameras = listOf(camAhead),
            currentPos = origin,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            cooldownMap = emptyMap(),
            nowMs = 100_000L
        )
        assertNotNull(alert)
        assertEquals("cam_ahead", alert!!.camera.id)
        assertTrue(alert.distanceMeters in 180..260)
    }

    @Test
    fun cameraAlert_ignoresBeyond400m() {
        // ~660m north of origin
        val camFar = CameraPin(
            id = "cam_far",
            type = CameraType.SPEED,
            lat = 25.2914,
            lon = 51.5310,
            bearingDeg = 0f
        )
        val alert = CameraAlertEngine.findApproachingCamera(
            cameras = listOf(camFar),
            currentPos = origin,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            cooldownMap = emptyMap(),
            nowMs = 100_000L
        )
        assertNull(alert)
    }

    @Test
    fun cameraAlert_ignoresBehindAndOppositeDirection() {
        val camBehind = CameraPin(
            id = "cam_behind",
            type = CameraType.SPEED,
            lat = 25.2834, // ~220m south
            lon = 51.5310,
            bearingDeg = 0f
        )
        val camOpposite = CameraPin(
            id = "cam_opp",
            type = CameraType.RED_LIGHT,
            lat = 25.2874, // ~220m north
            lon = 51.5310,
            bearingDeg = 180f // facing southbound
        )
        val alert = CameraAlertEngine.findApproachingCamera(
            cameras = listOf(camBehind, camOpposite),
            currentPos = origin,
            currentBearingDeg = 0f, // heading northbound
            hasReliableBearing = true,
            cooldownMap = emptyMap(),
            nowMs = 100_000L
        )
        assertNull(alert)
    }

    @Test
    fun cameraAlert_enforcesCooldownWindow() {
        val cam = CameraPin(
            id = "cam_cd",
            type = CameraType.SPEED,
            lat = 25.2874,
            lon = 51.5310,
            bearingDeg = 0f
        )
        val lastAlertMs = 100_000L
        // Inside 90s cooldown
        assertNull(
            CameraAlertEngine.findApproachingCamera(
                cameras = listOf(cam),
                currentPos = origin,
                currentBearingDeg = 0f,
                hasReliableBearing = true,
                cooldownMap = mapOf("cam_cd" to lastAlertMs),
                nowMs = lastAlertMs + 45_000L
            )
        )
        // After 90s cooldown expires
        val after = CameraAlertEngine.findApproachingCamera(
            cameras = listOf(cam),
            currentPos = origin,
            currentBearingDeg = 0f,
            hasReliableBearing = true,
            cooldownMap = mapOf("cam_cd" to lastAlertMs),
            nowMs = lastAlertMs + 95_000L
        )
        assertNotNull(after)
    }

    @Test
    fun overpassParser_parsesSpeedAndRedLightAndDirections() {
        val sampleJson = """
            {
              "elements": [
                {
                  "type": "node",
                  "id": 1001,
                  "lat": 25.2900,
                  "lon": 51.5300,
                  "tags": {
                    "highway": "speed_camera",
                    "maxspeed": "100",
                    "direction": "NE"
                  }
                },
                {
                  "type": "node",
                  "id": 1002,
                  "lat": 25.2950,
                  "lon": 51.5350,
                  "tags": {
                    "highway": "speed_camera",
                    "enforcement": "red_light",
                    "direction": "270"
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = CameraStore.parseOverpassCameras(sampleJson)
        assertEquals(2, parsed.size)
        val speedCam = parsed.first { it.type == CameraType.SPEED }
        val redLightCam = parsed.first { it.type == CameraType.RED_LIGHT }
        assertEquals("osm_node_1001", speedCam.id)
        assertEquals(45f, speedCam.bearingDeg)
        assertEquals("100 km/h", speedCam.label)
        assertEquals("osm_node_1002", redLightCam.id)
        assertEquals(270f, redLightCam.bearingDeg)
    }

    @Test
    fun customCameraJson_roundTripPreservesFields() {
        val original = listOf(
            CameraPin(
                id = "cam_1",
                type = CameraType.SEATBELT_PHONE,
                lat = 25.2854,
                lon = 51.5310,
                bearingDeg = 92.5f,
                isCustom = true,
                label = "Corniche",
                createdAtMs = 1_700_000_000_000L
            ),
            CameraPin(
                id = "cam_2",
                type = CameraType.RED_LIGHT,
                lat = 25.3001,
                lon = 51.5202,
                bearingDeg = null,
                isCustom = true,
                label = "West Bay",
                createdAtMs = 1_700_000_005_000L
            )
        )
        val json = CameraStore.exportCustomCamerasJson(original)
        val restored = CameraStore.importCustomCamerasJson(json)
        assertEquals(2, restored.size)
        assertEquals(original[0].id, restored[0].id)
        assertEquals(CameraType.SEATBELT_PHONE, restored[0].type)
        assertEquals(92.5f, restored[0].bearingDeg)
        assertEquals("Corniche", restored[0].label)
        assertEquals(CameraType.RED_LIGHT, restored[1].type)
        assertNull(restored[1].bearingDeg)
    }

    @Test
    fun autoParkingPin_savesAndClearsCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = SavedPlacesStore(ctx)
        store.parkedCar = null
        assertNull(store.parkedCar)

        val pin = ParkedCar(point = GeoPoint(25.2854, 51.5310), savedAtMillis = 12345L, address = "Souq Waqif")
        store.parkedCar = pin
        val loaded = store.parkedCar
        assertNotNull(loaded)
        assertEquals(25.2854, loaded!!.point.lat, 1e-5)
        assertEquals(51.5310, loaded.point.lon, 1e-5)
        assertEquals("Souq Waqif", loaded.address)

        store.parkedCar = null
        assertNull(store.parkedCar)
    }
}
