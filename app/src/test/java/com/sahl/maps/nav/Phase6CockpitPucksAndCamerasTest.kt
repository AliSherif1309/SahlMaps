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
        assertEquals(VehiclePuckStyle.GOLD_CHEVRON, VehiclePuckStyle.fromStorage(null))
        assertEquals(VehiclePuckStyle.GOLD_CHEVRON, VehiclePuckStyle.fromStorage("unknown"))
        assertEquals(VehiclePuckStyle.GOLD_CHEVRON, VehiclePuckStyle.fromStorage("gold_chevron"))
        assertEquals(VehiclePuckStyle.EMERALD_ARROW, VehiclePuckStyle.fromStorage("emerald_arrow"))
        assertEquals(VehiclePuckStyle.SUV_3D, VehiclePuckStyle.fromStorage("SUV_3D"))
        assertEquals(VehiclePuckStyle.VIP_4X4, VehiclePuckStyle.fromStorage("vip_4x4"))
        assertEquals(VehiclePuckStyle.GOLD_HYPERCAR, VehiclePuckStyle.fromStorage("GOLD_HYPERCAR"))
        assertEquals(VehiclePuckStyle.STEALTH, VehiclePuckStyle.fromStorage("STEALTH"))
        assertEquals(VehiclePuckStyle.F1_RACER, VehiclePuckStyle.fromStorage("f1_racer"))
        assertEquals(VehiclePuckStyle.CRIMSON_GT, VehiclePuckStyle.fromStorage("CRIMSON_GT"))
        assertEquals(VehiclePuckStyle.STEALTH_JET, VehiclePuckStyle.fromStorage("stealth_jet"))

        // 7 vehicles/craft use viewport pitch alignment, 2 arrows use map pitch alignment
        assertEquals(7, VehiclePuckStyle.entries.count { it.isVehicle })
        assertEquals(2, VehiclePuckStyle.entries.count { !it.isVehicle })
        assertTrue(!VehiclePuckStyle.GOLD_CHEVRON.isVehicle)
        assertTrue(!VehiclePuckStyle.EMERALD_ARROW.isVehicle)
        assertTrue(VehiclePuckStyle.SUV_3D.isVehicle)
        assertTrue(VehiclePuckStyle.VIP_4X4.isVehicle)
        assertTrue(VehiclePuckStyle.GOLD_HYPERCAR.isVehicle)
        assertTrue(VehiclePuckStyle.STEALTH.isVehicle)
        assertTrue(VehiclePuckStyle.F1_RACER.isVehicle)
        assertTrue(VehiclePuckStyle.CRIMSON_GT.isVehicle)
        assertTrue(VehiclePuckStyle.STEALTH_JET.isVehicle)

        assertEquals(NavAvatarStyle.SHARP_GOLD_ARROW, VehiclePuckStyle.GOLD_CHEVRON.toNavAvatarStyle())
        assertEquals(NavAvatarColor.WARM_GOLD, VehiclePuckStyle.GOLD_CHEVRON.toNavAvatarColor())
        assertEquals(NavAvatarStyle.FLOATING_ARROW_3D, VehiclePuckStyle.EMERALD_ARROW.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SUV_4X4, VehiclePuckStyle.SUV_3D.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.PICKUP_4X4, VehiclePuckStyle.VIP_4X4.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SEDAN, VehiclePuckStyle.GOLD_HYPERCAR.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SPORT_COUPE, VehiclePuckStyle.STEALTH.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SPORT_COUPE, VehiclePuckStyle.F1_RACER.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.SEDAN, VehiclePuckStyle.CRIMSON_GT.toNavAvatarStyle())
        assertEquals(NavAvatarStyle.FLOATING_ARROW_3D, VehiclePuckStyle.STEALTH_JET.toNavAvatarStyle())
    }

    @Test
    fun mapsPrefs_vehiclePuckStylePersists() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = MapsPrefs(ctx)
        assertEquals(VehiclePuckStyle.GOLD_CHEVRON, prefs.vehiclePuckStyle)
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
        assertTrue(CameraStore.OVERPASS_USER_AGENT.contains("SahlMaps/1.84"))

        val q = CameraStore.buildOverpassQuery(25.2854, 51.5310, 60_000)
        assertTrue(q.contains("[out:json][timeout:25];"))
        assertTrue(q.contains("node[\"highway\"=\"speed_camera\"]"))
        assertTrue(q.contains("node[\"enforcement\"=\"maxspeed\"]"))
        assertTrue(q.contains("node[\"enforcement\"=\"traffic_signals\"]"))
        assertTrue(q.contains("node[\"man_made\"=\"surveillance\"][\"surveillance:type\"=\"camera\"]"))
        assertTrue(!q.contains("relation["))
        assertTrue(q.contains("out body;"))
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
        assertEquals(CameraType.SPEED, parsedHeader[0].type)
        assertEquals(90f, parsedHeader[0].bearingDeg)
        assertEquals(CameraType.RED_LIGHT, parsedHeader[1].type)
        assertEquals(180f, parsedHeader[1].bearingDeg)

        val lonLatHeaderless = "51.5310,25.2854,seatbelt_phone,D-Ring,270"
        val parsedSwap = CameraStore.parseCamerasCsv(lonLatHeaderless)
        assertEquals(1, parsedSwap.size)
        assertEquals(25.2854, parsedSwap[0].lat, 0.0001)
        assertEquals(51.5310, parsedSwap[0].lon, 0.0001)
        assertEquals(CameraType.SEATBELT_PHONE, parsedSwap[0].type)
        assertEquals(270f, parsedSwap[0].bearingDeg)
    }
}
