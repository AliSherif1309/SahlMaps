package com.sahl.maps.nav

import android.app.Application
import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.ui.CameraIconRenderer
import com.sahl.maps.ui.MapRouteRenderer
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpeedCamerasV224Test {

    // -------------------------------------------------------------------------
    // 1. 30m Spatial Deduplication
    // -------------------------------------------------------------------------

    @Test
    fun spatialDedupe30m_mergesWithin30mAndKeepsBeyond30m() {
        assertEquals(30.0, CameraStore.DEDUPE_DISTANCE_M, 0.001)
        val base = GeoPoint(25.28540, 51.53100)
        val within20m = GeoMath.projectPoint(base, 0.0, 20.0)
        val beyond60m = GeoMath.projectPoint(base, 0.0, 60.0) // 60m from base, 40m from within20m (> 30m)

        val bare = CameraPin("scw_1", CameraType.SPEED, base.lat, base.lon, bearingDeg = null, isCustom = false, label = "")
        val rich = CameraPin("MCI-QA-1", CameraType.SPEED, within20m.lat, within20m.lon, bearingDeg = 90f, isCustom = false, label = "80 km/h")
        val far = CameraPin("MCI-QA-2", CameraType.RED_LIGHT, beyond60m.lat, beyond60m.lon, bearingDeg = 180f, isCustom = false, label = "60 km/h")

        val merged = CameraStore.deduplicateCameras(listOf(bare, rich, far), 30.0)
        assertEquals(2, merged.size)
        val keptNear = merged.first { it.id == "MCI-QA-1" }
        assertEquals("80 km/h", keptNear.label)
        assertEquals(90f, keptNear.bearingDeg)
        assertTrue(merged.any { it.id == "MCI-QA-2" && it.type == CameraType.RED_LIGHT })
    }

    @Test
    fun spatialDedupe30m_preservesOppositeCarriagewayDirections() {
        val base = GeoPoint(25.3000, 51.5200)
        val nearby = GeoMath.projectPoint(base, 90.0, 12.0)
        val northbound = CameraPin("nb", CameraType.SPEED, base.lat, base.lon, bearingDeg = 0f, label = "100 km/h")
        val southbound = CameraPin("sb", CameraType.SPEED, nearby.lat, nearby.lon, bearingDeg = 180f, label = "100 km/h")

        val merged = CameraStore.deduplicateCameras(listOf(northbound, southbound), 30.0)
        assertEquals(2, merged.size)
    }

    @Test
    fun spatialDedupe30m_enrichesMissingSpeedAndBearingFromDuplicate() {
        val base = GeoPoint(25.2700, 51.5100)
        val near = GeoMath.projectPoint(base, 45.0, 10.0)
        val customWithoutMeta = CameraPin("cam_user", CameraType.SPEED, base.lat, base.lon, bearingDeg = null, isCustom = true, label = "")
        val builtInWithMeta = CameraPin("MCI-QA-9", CameraType.SPEED, near.lat, near.lon, bearingDeg = 270f, isCustom = false, label = "120 km/h")

        val merged = CameraStore.deduplicateCameras(listOf(builtInWithMeta, customWithoutMeta), 30.0)
        assertEquals(1, merged.size)
        assertEquals("cam_user", merged.first().id)
        assertTrue(merged.first().isCustom)
        assertEquals("120 km/h", merged.first().label)
        assertEquals(270f, merged.first().bearingDeg)
    }

    // -------------------------------------------------------------------------
    // 2. Multi-Format Importer (MapAtlas GeoJSON/CSV, SpeedCams GPX/CSV/KML, iGO .txt)
    // -------------------------------------------------------------------------

    @Test
    fun multiFormatImporter_parsesMapAtlasGeoJsonAndCsv() {
        val mapAtlasGeoJson = """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.52708, 25.23642] },
                  "properties": { "ref": "MCI-QA-0CFJFVC", "class": "spot", "limitKph": 80, "facingDeg": 248 }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.54283, 24.99347] },
                  "properties": { "ref": "MCI-QA-SIG1", "class": "signal", "limitKph": 60, "facingDeg": 117 }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [47.97740, 29.37590] },
                  "properties": { "ref": "MCI-KW-CORR1", "class": "corridor", "limitKph": 120 }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [51.60000, 25.30000] },
                  "properties": { "ref": "MCI-QA-INACTIVE", "class": "spot", "limitKph": 80, "reportedInactive": true }
                }
              ]
            }
        """.trimIndent()

        val (geoFmt, geoPins) = CameraStore.parseAnyCameraFile(mapAtlasGeoJson, "QA.geojson")
        assertEquals("GeoJSON", geoFmt)
        assertEquals(3, geoPins.size)
        val spot = geoPins.first { it.id.contains("0CFJFVC") }
        assertEquals(CameraType.SPEED, spot.type)
        assertEquals("80 km/h", spot.label)
        assertEquals(248f, spot.bearingDeg)
        val sig = geoPins.first { it.id.contains("SIG1") }
        assertEquals(CameraType.RED_LIGHT, sig.type)
        assertEquals("60 km/h", sig.label)
        val corr = geoPins.first { it.id.contains("CORR1") }
        assertEquals(CameraType.AVERAGE_SPEED, corr.type)
        assertEquals("120 km/h", corr.label)

        val mapAtlasCsv = """
            ref,longitude,latitude,class,limit_kph
            MCI-AE-1,55.2708,25.2048,spot,100
            MCI-AE-2,55.2900,25.2200,signal,60
            MCI-JO-3,35.9106,31.9539,corridor,90
        """.trimIndent()
        val (csvFmt, csvPins) = CameraStore.parseAnyCameraFile(mapAtlasCsv, "mapatlas-camera-index-AE.csv")
        assertEquals("CSV", csvFmt)
        assertEquals(3, csvPins.size)
        assertEquals(25.2048, csvPins.first { it.type == CameraType.SPEED }.lat, 0.0001)
        assertEquals(55.2708, csvPins.first { it.type == CameraType.SPEED }.lon, 0.0001)
        assertEquals("100 km/h", csvPins.first { it.type == CameraType.SPEED }.label)
        assertEquals(CameraType.RED_LIGHT, csvPins.first { it.id.contains("MCI-AE-2") }.type)
        assertEquals(CameraType.AVERAGE_SPEED, csvPins.first { it.id.contains("MCI-JO-3") }.type)
    }

    @Test
    fun multiFormatImporter_parsesSpeedCamsGpxCsvAndKml() {
        val speedCamsCsv = """
            id,latitude,longitude,name,type,maxspeed,unit,country_code,source
            315990320,29.9127504,31.2983441,Speed camera 60 km/h,fixed,60,kmh,EG,"© OpenStreetMap contributors, via speedcams.world"
            573794417,30.0631073,31.1016916,Red light camera,red_light,50,kmh,EG,speedcams.world
        """.trimIndent()
        val (csvFmt, csvPins) = CameraStore.parseAnyCameraFile(speedCamsCsv, "eg-all.csv")
        assertEquals("CSV", csvFmt)
        assertEquals(2, csvPins.size)
        assertEquals("60 km/h", csvPins.first { it.type == CameraType.SPEED }.label)
        assertEquals("50 km/h", csvPins.first { it.type == CameraType.RED_LIGHT }.label)

        val speedCamsGpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="speedcams.world" xmlns:scw="https://speedcams.world/ns/1">
              <wpt lat="25.1108505" lon="51.5840076">
                <name>Speed camera 100 km/h</name>
                <extensions><scw:camera id="123405011" type="fixed" maxspeed="100" unit="kmh" country_code="QA" /></extensions>
              </wpt>
              <wpt lat="25.2900000" lon="51.5300000">
                <name>Average speed zone</name>
                <extensions><scw:camera id="123405099" type="average" maxspeed="80" unit="kmh" country_code="QA" /></extensions>
              </wpt>
            </gpx>
        """.trimIndent()
        val (gpxFmt, gpxPins) = CameraStore.parseAnyCameraFile(speedCamsGpx, "qa-all.gpx")
        assertEquals("GPX", gpxFmt)
        assertEquals(2, gpxPins.size)
        val gpxFixed = gpxPins.first { it.id == "imp_gpx_123405011" }
        assertEquals(CameraType.SPEED, gpxFixed.type)
        assertEquals("100 km/h", gpxFixed.label)
        val gpxAvg = gpxPins.first { it.id == "imp_gpx_123405099" }
        assertEquals(CameraType.AVERAGE_SPEED, gpxAvg.type)
        assertEquals("80 km/h", gpxAvg.label)

        val speedCamsKml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2" xmlns:scw="https://speedcams.world/ns/1">
              <Document>
                <Placemark>
                  <name>Speed camera</name>
                  <ExtendedData><scw:camera id="9901" type="red_light" maxspeed="70" unit="kmh" country_code="SA" /></ExtendedData>
                  <Point><coordinates>46.6753,24.7136,0</coordinates></Point>
                </Placemark>
              </Document>
            </kml>
        """.trimIndent()
        val (kmlFmt, kmlPins) = CameraStore.parseAnyCameraFile(speedCamsKml, "sa-all.kml")
        assertEquals("KML", kmlFmt)
        assertEquals(1, kmlPins.size)
        assertEquals(24.7136, kmlPins.first().lat, 0.0001)
        assertEquals(46.6753, kmlPins.first().lon, 0.0001)
        assertEquals(CameraType.RED_LIGHT, kmlPins.first().type)
        assertEquals("70 km/h", kmlPins.first().label)
    }

    @Test
    fun multiFormatImporter_parsesIgoSpeedCamTxt() {
        val igoTxt = """
            X,Y,TYPE,SPEED,DIRTYPE,DIRECTION
            51.5310,25.2854,1,100,1,90
            51.5450,25.2950,3,60,0,0
            51.5600,25.3100,4,120,2,180
        """.trimIndent()
        val (fmt, pins) = CameraStore.parseAnyCameraFile(igoTxt, "speedcam_qatar.txt")
        assertEquals("iGO SpeedCam", fmt)
        assertEquals(3, pins.size)

        val fixed = pins.first { it.type == CameraType.SPEED }
        assertEquals(25.2854, fixed.lat, 0.0001)
        assertEquals(51.5310, fixed.lon, 0.0001)
        assertEquals("100 km/h", fixed.label)
        assertEquals(90f, fixed.bearingDeg)

        val red = pins.first { it.type == CameraType.RED_LIGHT }
        assertEquals("60 km/h", red.label)
        assertNull(red.bearingDeg) // DIRTYPE=0 -> all directions

        val avg = pins.first { it.type == CameraType.AVERAGE_SPEED }
        assertEquals("120 km/h", avg.label)
        assertNull(avg.bearingDeg) // DIRTYPE=2 -> bidirectional
    }

    @Test
    fun customImporter_neverSilentlyFailsAndNeverOverwritesExistingImports() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = CameraStore(ctx)

        // Malformed / empty content must return failure, never silent success(0)
        assertTrue(store.importCustomFileDetailed("   ").isFailure)
        assertTrue(store.importCustomFileDetailed("not,a,camera,file").isFailure)

        // Import batch 1 (iGO)
        val batch1 = """
            X,Y,TYPE,SPEED,DIRTYPE,DIRECTION
            51.4000,25.2000,1,80,1,45
        """.trimIndent()
        val rep1 = store.importCustomFileDetailed(batch1, "batch1.txt").getOrThrow()
        assertEquals("iGO SpeedCam", rep1.format)
        assertEquals(1, rep1.parsedCount)
        assertEquals(1, rep1.addedCount)

        // Import batch 2 (GPX) -> must preserve batch 1 and add batch 2
        val batch2 = """
            <gpx version="1.1"><wpt lat="25.2500" lon="51.4500"><name>Red Light</name><type>red_light</type></wpt></gpx>
        """.trimIndent()
        val rep2 = store.importCustomFileDetailed(batch2, "batch2.gpx").getOrThrow()
        assertEquals("GPX", rep2.format)
        assertEquals(1, rep2.addedCount)

        // Reload from disk -> both imports must still exist
        val stats = store.reload()
        assertTrue(stats.importedCount >= 2)
        assertTrue(store.getCustomCameras().any { it.lat in 25.199..25.201 && it.type == CameraType.SPEED })
        assertTrue(store.getCustomCameras().any { it.lat in 25.249..25.251 && it.type == CameraType.RED_LIGHT })
    }

    @Test
    fun bundledRegionalDatabase_loadsAllRegionalCamerasWithHighCoverage() {
        val ctx = RuntimeEnvironment.getApplication()
        val store = CameraStore(ctx)
        val bundled = store.getBundledCameras()
        assertTrue("Expected >5,000 bundled regional cameras, got ${bundled.size}", bundled.size > 5_000)
        assertTrue(bundled.any { it.type == CameraType.SPEED })
        assertTrue(bundled.any { it.type == CameraType.RED_LIGHT })
        assertTrue(bundled.any { it.type == CameraType.AVERAGE_SPEED })
        assertTrue(bundled.any { it.id.startsWith("MCI-QA-") })
        assertTrue(bundled.any { it.id.startsWith("scw_") })
    }

    // -------------------------------------------------------------------------
    // 3. Camera Layer Z-Order Helper & Crisp Vector Icons
    // -------------------------------------------------------------------------

    @Test
    fun cameraLayerZOrder_placesCamerasAboveAllBaseAndTrafficLayersBelowPuck() {
        assertTrue(MapRouteRenderer.CAMERA_ICON_ALLOW_OVERLAP)
        assertTrue(MapRouteRenderer.CAMERA_ICON_IGNORE_PLACEMENT)

        // Case A: Camera layer missing on TomTom + traffic style with navigation puck at top
        val styleWithoutCam = listOf(
            "background", "roads", "tomtom-traffic-flow", "road-labels",
            MapRouteRenderer.LYR_INCIDENTS,
            MapRouteRenderer.LYR_USER_HALO,
            MapRouteRenderer.LYR_USER_CONE,
            MapRouteRenderer.LYR_USER_CHEVRON
        )
        val planA = MapRouteRenderer.resolveCameraLayerPlacement(styleWithoutCam)
        assertFalse(planA.alreadyOptimal)
        assertEquals(MapRouteRenderer.LYR_USER_HALO, planA.belowLayerId)

        // Case B: Camera layer buried below TomTom traffic & labels -> must be moved up
        val styleBuried = listOf(
            "background",
            MapRouteRenderer.LYR_CAMERAS,
            "roads",
            "tomtom-traffic-flow",
            "road-labels",
            MapRouteRenderer.LYR_USER_CHEVRON
        )
        val planB = MapRouteRenderer.resolveCameraLayerPlacement(styleBuried)
        assertFalse(planB.alreadyOptimal)
        assertEquals(MapRouteRenderer.LYR_USER_CHEVRON, planB.belowLayerId)

        // Case C: Camera layer already right below puck layers -> optimal
        val styleOptimal = listOf(
            "background", "roads", "tomtom-traffic-flow", "road-labels",
            MapRouteRenderer.LYR_CAMERAS,
            MapRouteRenderer.LYR_USER_HALO,
            MapRouteRenderer.LYR_USER_CONE,
            MapRouteRenderer.LYR_USER_CHEVRON
        )
        val planC = MapRouteRenderer.resolveCameraLayerPlacement(styleOptimal)
        assertTrue(planC.alreadyOptimal)
        assertEquals(MapRouteRenderer.LYR_USER_HALO, planC.belowLayerId)

        // Case D: Camera layer mistakenly above puck -> moved back below puck
        val styleAbovePuck = listOf(
            "background", "roads",
            MapRouteRenderer.LYR_USER_CHEVRON,
            MapRouteRenderer.LYR_CAMERAS
        )
        val planD = MapRouteRenderer.resolveCameraLayerPlacement(styleAbovePuck)
        assertFalse(planD.alreadyOptimal)
        assertEquals(MapRouteRenderer.LYR_USER_CHEVRON, planD.belowLayerId)

        // Case E: No puck layer yet -> camera layer placed at very top (belowLayerId == null)
        val styleNoPuck = listOf("background", "roads", "road-labels")
        val planE = MapRouteRenderer.resolveCameraLayerPlacement(styleNoPuck)
        assertFalse(planE.alreadyOptimal)
        assertNull(planE.belowLayerId)
    }

    @Test
    fun cameraIconRenderer_generatesCrispBitmapsAndSpeedBadges() {
        assertEquals(80, CameraIconRenderer.extractSpeedLimitKmh("80 km/h"))
        assertEquals(120, CameraIconRenderer.extractSpeedLimitKmh("Speed camera 120 km/h"))
        assertNull(CameraIconRenderer.extractSpeedLimitKmh("Speed camera"))

        val speedCam = CameraPin("c1", CameraType.SPEED, 25.2, 51.5, label = "100 km/h")
        val avgCam = CameraPin("c2", CameraType.AVERAGE_SPEED, 25.2, 51.5, label = "80 km/h")
        val redCam = CameraPin("c3", CameraType.RED_LIGHT, 25.2, 51.5, label = "60 km/h")

        assertEquals("sahl-cam-speed_100", CameraIconRenderer.iconIdFor(speedCam))
        assertEquals("sahl-cam-average_80", CameraIconRenderer.iconIdFor(avgCam))
        assertEquals(CameraIconRenderer.IMG_CAM_REDLIGHT, CameraIconRenderer.iconIdFor(redCam))

        for (type in CameraType.entries) {
            val bmp = CameraIconRenderer.renderCameraIcon(type, speedLimitKmh = if (type == CameraType.SPEED) 100 else null)
            assertNotNull(bmp)
            assertTrue(bmp.width >= 96 && bmp.height >= 96)
        }
    }
}
