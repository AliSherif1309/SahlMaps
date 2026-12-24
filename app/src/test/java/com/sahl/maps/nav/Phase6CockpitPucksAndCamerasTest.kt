package com.sahl.maps.nav

import android.app.Application
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavAvatarColor
import com.sahl.maps.data.NavAvatarStyle
import com.sahl.maps.data.VehiclePuckStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Phase6CockpitPucksAndCamerasTest {

    @Test
    fun vehiclePuckStyle_fromStorageAndMapping() {
        assertEquals(12, VehiclePuckStyle.entries.size)
        assertEquals(6, VehiclePuckStyle.arrows.size)
        assertEquals(6, VehiclePuckStyle.vehicles.size)
        assertEquals(VehiclePuckStyle.PEARL_WHITE, VehiclePuckStyle.fromStorage(null))
        assertEquals(VehiclePuckStyle.PEARL_WHITE, VehiclePuckStyle.fromStorage("unknown"))

        // Safe migration: previously saved legacy arrow and car IDs fall back cleanly to PEARL_WHITE
        for (removed in listOf(
            "OEM_WHITE_ARROW", "CERAMIC_BLUE_PUCK", "COMPASS_DISC_ARROW",
            "GOLD_CHEVRON", "EMERALD_ARROW", "CARBON_GOLD_ARROW",
            "GOLD_IVORY_CHEVRON", "CRIMSON_TITANIUM_ARROW", "APEX_ORANGE_ARROW",
            "SUV_3D", "VIP_4X4", "GOLD_HYPERCAR", "STEALTH", "F1_RACER", "CRIMSON_GT", "STEALTH_JET"
        )) {
            assertEquals(VehiclePuckStyle.PEARL_WHITE, VehiclePuckStyle.fromStorage(removed))
        }

        // Round-trip all 6 curated arrows + 6 OEM 3D vehicles (by enum name and storageId)
        for (style in VehiclePuckStyle.entries) {
            assertEquals(style, VehiclePuckStyle.fromStorage(style.name))
            assertEquals(style, VehiclePuckStyle.fromStorage(style.storageId))
            assertEquals(style, VehiclePuckStyle.fromStorage(style.name.lowercase()))
        }

        assertEquals(6, VehiclePuckStyle.entries.count { it.isVehicle })
        assertEquals(6, VehiclePuckStyle.entries.count { !it.isVehicle })

        assertEquals(NavAvatarStyle.FLOATING_ARROW_3D, VehiclePuckStyle.PEARL_WHITE.toNavAvatarStyle())
        assertEquals(NavAvatarColor.PEARL_WHITE, VehiclePuckStyle.PEARL_WHITE.toNavAvatarColor())
        assertEquals(NavAvatarStyle.SHARP_GOLD_ARROW, VehiclePuckStyle.SAHL_GOLD.toNavAvatarStyle())
        assertEquals(NavAvatarColor.WARM_GOLD, VehiclePuckStyle.SAHL_GOLD.toNavAvatarColor())
        assertEquals(NavAvatarStyle.CLASSIC_RING, VehiclePuckStyle.GLACIER_BLUE.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SUV_4X4, VehiclePuckStyle.CAR_WHITE_4X4.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SEDAN, VehiclePuckStyle.CAR_PEARL_SEDAN.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SPORT_COUPE, VehiclePuckStyle.CAR_APEX_GT.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.PICKUP_4X4, VehiclePuckStyle.CAR_DESERT_GOLD.toNavAvatarStyle())
    }

    @Test
    fun mapsPrefs_vehiclePuckStylePersists() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)
        assertEquals(VehiclePuckStyle.PEARL_WHITE, prefs.vehiclePuckStyle)
        for (style in VehiclePuckStyle.entries) {
            prefs.vehiclePuckStyle = style
            assertEquals(style, MapsPrefs(ctx).vehiclePuckStyle)
        }
    }

    @Test
    fun overpassQuery_usesLightweightBboxAndMirrors() {
        assertEquals(3, CameraStore.OVERPASS_MIRRORS.size)
        assertTrue(CameraStore.OVERPASS_MIRRORS.any { it.contains("overpass-api.de") })
        assertTrue(CameraStore.OVERPASS_MIRRORS.any { it.contains("overpass.kumi.systems") })
        assertTrue(CameraStore.OVERPASS_MIRRORS.any { it.contains("maps.mail.ru") })
        assertTrue(CameraStore.OVERPASS_USER_AGENT.contains("SahlMaps/1.95"))

        val q = CameraStore.buildOverpassQuery(25.2854, 51.5310, 60_000)
        assertTrue(q.contains("[out:json][timeout:30];"))
        assertTrue(q.contains("node[\"highway\"=\"speed_camera\"]"))
        assertTrue(q.contains("average_speed"))
        assertTrue(q.contains("mobile_phone"))
        assertTrue(q.contains("seatbelt"))
        assertTrue(q.contains("relation[\"type\"=\"enforcement\"]"))
        assertTrue(q.contains("out body;>;out skel qt;"))
    }

    @Test
    fun parseOverpassCameras_parsesNodesRelationsAndDeduplicates() {
        val json = """
            {
              "elements": [
                {
                  "type": "node",
                  "id": 101,
                  "lat": 25.28540,
                  "lon": 51.53100,
                  "tags": { "highway": "speed_camera", "maxspeed": "100", "direction": "N" }
                },
                {
                  "type": "node",
                  "id": 102,
                  "lat": 25.28542,
                  "lon": 51.53101,
                  "tags": { "man_made": "surveillance", "surveillance:type": "camera" }
                },
                {
                  "type": "relation",
                  "id": 201,
                  "center": { "lat": 25.31000, "lon": 51.52000 },
                  "tags": { "enforcement": "traffic_signals", "direction": "90" }
                }
              ]
            }
        """.trimIndent()
        val parsed = CameraStore.parseOverpassCameras(json)
        assertEquals(2, parsed.size)
        assertTrue(parsed.any { it.type == CameraType.SPEED && it.label == "100 km/h" && it.bearingDeg == 0f })
        assertTrue(parsed.any { it.type == CameraType.RED_LIGHT && it.bearingDeg == 90f })
    }

    @Test
    fun parseCamerasCsv_supportsHeadersAndHeaderlessLonLatSwap() {
        val withHeader = """
            # Doha cameras
            lat,lon,type,speed,bearing
            25.2854,51.5310,speed,80 km/h,E
            25.3000,51.5100,red_light,Corniche,180
            bad,row
        """.trimIndent()
        val parsedHeader = CameraStore.parseCamerasCsv(withHeader)
        assertEquals(2, parsedHeader.size)
        val speedCam = parsedHeader.first { it.type == CameraType.SPEED }
        val redLightCam = parsedHeader.first { it.type == CameraType.RED_LIGHT }
        assertEquals(90f, speedCam.bearingDeg)
        assertEquals(180f, redLightCam.bearingDeg)

        val lonLatHeaderless = "51.5310,25.2854,seatbelt_phone,D-Ring,270"
        val parsedSwap = CameraStore.parseCamerasCsv(lonLatHeaderless)
        assertEquals(1, parsedSwap.size)
        assertEquals(25.2854, parsedSwap[0].lat, 0.0001)
        assertEquals(51.5310, parsedSwap[0].lon, 0.0001)
        assertEquals(CameraType.SEATBELT_PHONE, parsedSwap[0].type)
        assertEquals(270f, parsedSwap[0].bearingDeg)
    }
}
