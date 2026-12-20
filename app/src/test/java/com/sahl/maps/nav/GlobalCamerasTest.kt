package com.sahl.maps.nav

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalCamerasTest {

    @Test
    fun parseOverpass_resolvesEnforcementRelationsWithDeviceNodes() {
        val json = """
            {
              "elements": [
                { "type": "node", "id": 1001, "lat": 25.2800, "lon": 51.5200 },
                { "type": "node", "id": 1002, "lat": 25.2900, "lon": 51.5300 },
                { "type": "node", "id": 1003, "lat": 25.3000, "lon": 51.5400 },
                { "type": "node", "id": 1004, "lat": 25.3100, "lon": 51.5500 },
                {
                  "type": "relation",
                  "id": 9001,
                  "members": [{ "type": "node", "ref": 1001, "role": "device" }],
                  "tags": { "type": "enforcement", "enforcement": "mobile_phone", "direction": "N" }
                },
                {
                  "type": "relation",
                  "id": 9002,
                  "members": [{ "type": "node", "ref": 1002, "role": "device" }],
                  "tags": { "type": "enforcement", "enforcement": "seatbelt" }
                },
                {
                  "type": "relation",
                  "id": 9003,
                  "members": [{ "type": "node", "ref": 1003, "role": "device" }],
                  "tags": { "type": "enforcement", "enforcement": "average_speed", "maxspeed": "100" }
                },
                {
                  "type": "relation",
                  "id": 9004,
                  "members": [{ "type": "node", "ref": 1004, "role": "device" }],
                  "tags": { "type": "enforcement", "enforcement": "traffic_signals", "direction": "180" }
                }
              ]
            }
        """.trimIndent()

        val parsed = CameraStore.parseOverpassCameras(json)
        assertEquals(4, parsed.size)

        val phone = parsed.first { it.id == "osm_relation_9001" }
        assertEquals(CameraType.SEATBELT_PHONE, phone.type)
        assertEquals(25.2800, phone.lat, 0.0001)
        assertEquals(51.5200, phone.lon, 0.0001)
        assertEquals(0f, phone.bearingDeg)

        val seatbelt = parsed.first { it.id == "osm_relation_9002" }
        assertEquals(CameraType.SEATBELT_PHONE, seatbelt.type)
        assertEquals(25.2900, seatbelt.lat, 0.0001)

        val avg = parsed.first { it.id == "osm_relation_9003" }
        assertEquals(CameraType.AVERAGE_SPEED, avg.type)
        assertEquals("100 km/h", avg.label)

        val red = parsed.first { it.id == "osm_relation_9004" }
        assertEquals(CameraType.RED_LIGHT, red.type)
        assertEquals(180f, red.bearingDeg)
    }

    @Test
    fun parseGeoJson_usesLonLatOrderAndDeduplicatesWithin35Meters() {
        val geoJson = """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.5310, 25.2854] },
                  "properties": { "type": "speed", "maxspeed": "80" }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.5311, 25.2855] },
                  "properties": { "type": "speed" }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.5400, 25.2950] },
                  "properties": { "enforcement": "average_speed", "maxspeed": "100", "name": "Corniche Avg" }
                }
              ]
            }
        """.trimIndent()

        val parsed = CameraStore.parseGeoJsonCameras(geoJson)
        assertEquals(2, parsed.size)
        val first = parsed.first { it.type == CameraType.SPEED }
        assertEquals(25.2854, first.lat, 0.0001)
        assertEquals(51.5310, first.lon, 0.0001)
        assertEquals("80 km/h", first.label)

        val avg = parsed.first { it.type == CameraType.AVERAGE_SPEED }
        assertEquals(25.2950, avg.lat, 0.0001)
        assertEquals(51.5400, avg.lon, 0.0001)
    }

    @Test
    fun parseCsvAndDedupe_keepsRicherMetadataWithin35Meters() {
        val csv = """
            latitude,longitude,type,maxspeed,name
            25.2854,51.5310,speed,,
            25.2855,51.5310,speed,120 km/h,Salwa Rd
            25.3000,51.5100,average_speed,100 km/h,Lusail
        """.trimIndent()

        val parsed = CameraStore.parseCamerasCsv(csv)
        assertEquals(2, parsed.size)
        val speed = parsed.first { it.type == CameraType.SPEED }
        assertEquals("120 km/h", speed.label)
        assertTrue(parsed.any { it.type == CameraType.AVERAGE_SPEED })
    }

    @Test
    fun shouldAutoSync_triggersAfter40KmOrSevenDays() {
        val doha = GeoPoint(25.2854, 51.5310)
        val nearby = GeoPoint(25.3500, 51.5310) // ~7 km away
        val alKhor = GeoPoint(25.6804, 51.4969) // ~44 km away
        val t0 = 1_700_000_000_000L

        // Never synced -> true
        assertTrue(CameraStore.shouldAutoSync(0L, null, t0, doha))
        // Nearby within 7 days -> false
        assertFalse(CameraStore.shouldAutoSync(t0, doha, t0 + 2 * 24 * 3600_000L, nearby))
        // > 40 km away even 1 hour later -> true
        assertTrue(CameraStore.shouldAutoSync(t0, doha, t0 + 3600_000L, alKhor))
        // >= 7 days later at same location -> true
        assertTrue(CameraStore.shouldAutoSync(t0, doha, t0 + CameraStore.AUTO_SYNC_INTERVAL_MS, doha))
    }

    @Test
    fun deduplicateCameras_retainsPersonalPinOverOsmWithin35Meters() {
        val osm = CameraPin("osm_1", CameraType.SPEED, 25.2854, 51.5310, isCustom = false, label = "80 km/h")
        val personal = CameraPin("cam_1", CameraType.SPEED, 25.2855, 51.5310, isCustom = true, label = "My Pin")
        val merged = CameraStore.deduplicateCameras(listOf(osm, personal), CameraStore.DEDUPE_DISTANCE_M)
        assertEquals(1, merged.size)
        assertEquals("cam_1", merged.first().id)
        assertTrue(merged.first().isCustom)
    }
}
