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
        assertEquals(9, VehiclePuckStyle.entries.size)
        assertEquals(VehiclePuckStyle.OEM_WHITE_ARROW, VehiclePuckStyle.fromStorage(null))
        assertEquals(VehiclePuckStyle.OEM_WHITE_ARROW, VehiclePuckStyle.fromStorage("unknown"))

        // Safe migration: previously saved removed car IDs fall back to OEM_WHITE_ARROW
        for (removed in listOf("SUV_3D", "VIP_4X4", "GOLD_HYPERCAR", "STEALTH", "F1_RACER", "CRIMSON_GT", "STEALTH_JET")) {
            assertEquals(VehiclePuckStyle.OEM_WHITE_ARROW, VehiclePuckStyle.fromStorage(removed))
        }

        // Round-trip all 9 pro arrows
        assertEquals(VehiclePuckStyle.OEM_WHITE_ARROW, VehiclePuckStyle.fromStorage("oem_white_arrow"))
        assertEquals(VehiclePuckStyle.CERAMIC_BLUE_PUCK, VehiclePuckStyle.fromStorage("CERAMIC_BLUE_PUCK"))
        assertEquals(VehiclePuckStyle.COMPASS_DISC_ARROW, VehiclePuckStyle.fromStorage("compass_disc_arrow"))
        assertEquals(VehiclePuckStyle.GOLD_CHEVRON, VehiclePuckStyle.fromStorage("gold_chevron"))
        assertEquals(VehiclePuckStyle.EMERALD_ARROW, VehiclePuckStyle.fromStorage("emerald_arrow"))
        assertEquals(VehiclePuckStyle.CARBON_GOLD_ARROW, VehiclePuckStyle.fromStorage("carbon_gold_arrow"))
        assertEquals(VehiclePuckStyle.GOLD_IVORY_CHEVRON, VehiclePuckStyle.fromStorage("GOLD_IVORY_CHEVRON"))
        assertEquals(VehiclePuckStyle.CRIMSON_TITANIUM_ARROW, VehiclePuckStyle.fromStorage("crimson_titanium_arrow"))
        assertEquals(VehiclePuckStyle.APEX_ORANGE_ARROW, VehiclePuckStyle.fromStorage("apex_orange_arrow"))

        // All 9 pro arrows lie flat on the map plane (map pitch alignment)
        assertEquals(0, VehiclePuckStyle.entries.count { it.isVehicle })
        assertEquals(9, VehiclePuckStyle.entries.count { !it.isVehicle })

        assertEquals(NavAvatarStyle.SUV_4X4, VehiclePuckStyle.OEM_WHITE_ARROW.toNavAvatarStyle())
        assertEquals(NavAvatarColor.PEARL_WHITE, VehiclePuckStyle.OEM_WHITE_ARROW.toNavAvatarColor())
        assertEquals(NavAvatarStyle.SEDAN, VehiclePuckStyle.CERAMIC_BLUE_PUCK.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.CLASSIC_RING, VehiclePuckStyle.COMPASS_DISC_ARROW.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SHARP_GOLD_ARROW, VehiclePuckStyle.GOLD_CHEVRON.toNavAvatarStyle())
        assertEquals(NavAvatarColor.WARM_GOLD, VehiclePuckStyle.GOLD_CHEVRON.toNavAvatarColor())
        assertEquals(NavAvatarStyle.FLOATING_ARROW_3D, VehiclePuckStyle.EMERALD_ARROW.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.PICKUP_4X4, VehiclePuckStyle.CARBON_GOLD_ARROW.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SHARP_GOLD_ARROW, VehiclePuckStyle.GOLD_IVORY_CHEVRON.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SEDAN, VehiclePuckStyle.CRIMSON_TITANIUM_ARROW.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SPORT_COUPE, VehiclePuckStyle.APEX_ORANGE_ARROW.toNavAvatarStyle())
    }

    @Test
    fun mapsPrefs_vehiclePuckStylePersists() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)
        assertEquals(VehiclePuckStyle.OEM_WHITE_ARROW, prefs.vehiclePuckStyle)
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
