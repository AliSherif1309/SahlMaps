package com.sahl.maps.data

import android.app.Application
import android.content.Context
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

/**
 * Pure-JVM unit tests for [CloudSyncEngine] covering LWW merge rules, tombstone deletion
 * propagation, Home/Work preservation, custom camera schema round-trips, and strict filtering
 * ensuring no API keys or secrets are ever serialized.
 */
class CloudSyncEngineTest {

    @Test
    fun firstSignInPreservesLocalHomeWorkFavoritesRecentsAndCamerasWhileMergingCloud() {
        val localHome = PlaceResult(
            id = "place_home_local",
            name = "My Villa",
            address = "Al Waab, Doha",
            point = GeoPoint(25.2601, 51.4812),
            updatedAt = 0L // legacy pre-sync place
        )
        val localWork = PlaceResult(
            id = "place_work_local",
            name = "HMC Hospital",
            address = "Al Rayyan Rd, Doha",
            point = GeoPoint(25.2932, 51.5034),
            updatedAt = 5_000L
        )
        val localFav = PlaceResult(
            id = "fav_souq",
            name = "Souq Waqif",
            address = "Doha",
            point = GeoPoint(25.2870, 51.5330),
            customName = "Evening Souq",
            savedCategory = PlaceCategory.FOOD,
            visitCount = 4,
            updatedAt = 3_000L
        )
        val localRecent = PlaceResult(
            id = "rec_villaggio",
            name = "Villaggio Mall",
            address = "Aspire Zone",
            point = GeoPoint(25.2605, 51.4422),
            visitCount = 2,
            lastVisitedAt = 4_000L,
            updatedAt = 4_000L
        )
        val localCam = CameraPin(
            id = "cam_a1b2c3d4",
            type = CameraType.SEATBELT_PHONE,
            lat = 25.3110,
            lon = 51.5220,
            bearingDeg = 180f,
            isCustom = true,
            label = "100 km/h",
            createdAtMs = 3_500L,
            updatedAtMs = 3_500L,
            speedLimitKmh = 100,
            monitorsBeltPhone = true
        )

        val remoteWork = CloudSyncEngine.RemotePlace(
            id = CloudSyncEngine.DOC_WORK,
            type = CloudSyncEngine.PlaceType.WORK,
            label = "Old Office",
            name = "Old Office",
            address = "West Bay",
            lat = 25.3200,
            lng = 51.5300,
            placeId = "old_work",
            updatedAt = 2_000L, // older than local work (5_000L)
            deleted = false
        )
        val remoteFav = CloudSyncEngine.RemotePlace(
            id = "fav_katara",
            type = CloudSyncEngine.PlaceType.FAVORITE,
            label = "Katara Beach",
            name = "Katara Cultural Village",
            address = "Lusail Rd",
            lat = 25.3600,
            lng = 51.5270,
            placeId = "katara_1",
            visitCount = 7,
            updatedAt = 6_000L,
            deleted = false
        )
        val remoteCam = CloudSyncEngine.RemoteCamera(
            id = "cam_remote99",
            type = CameraType.RED_LIGHT,
            lat = 25.2800,
            lng = 51.5100,
            bearing = 90f,
            speedLimit = 80,
            monitorsBeltPhone = false,
            note = "Corniche Signal",
            updatedAt = 6_500L,
            deleted = false
        )

        val plan = CloudSyncEngine.merge(
            local = CloudSyncEngine.LocalSnapshot(
                home = localHome,
                work = localWork,
                favorites = listOf(localFav),
                recents = listOf(localRecent),
                customCameras = listOf(localCam),
                preferences = CloudSyncEngine.SyncedMapPreferences(
                    darkMapContrast = MapsPrefs.DarkMapContrast.HIGH_CONTRAST,
                    cameraIconScale = 0.85f,
                    searchProvider = MapsPrefs.SearchProvider.TOMTOM_SEARCH,
                    updatedAt = 7_000L
                )
            ),
            remote = CloudSyncEngine.RemoteSnapshot(
                places = listOf(remoteWork, remoteFav),
                cameras = listOf(remoteCam)
            ),
            pushAllLocal = true
        )

        // Zero existing local items lost; Home & newer Work preserved; remote favorite & camera merged in
        assertNotNull(plan.home)
        assertEquals("My Villa", plan.home!!.name)
        assertNotNull(plan.work)
        assertEquals("HMC Hospital", plan.work!!.name)
        assertEquals(2, plan.favorites.size)
        assertTrue(plan.favorites.any { it.name == "Souq Waqif" && it.customName == "Evening Souq" })
        assertTrue(plan.favorites.any { it.name == "Katara Cultural Village" && it.customName == "Katara Beach" })
        assertEquals(1, plan.recents.size)
        assertEquals("Villaggio Mall", plan.recents.first().name)
        assertEquals(2, plan.customCameras.size)
        assertTrue(plan.customCameras.any { it.id == "cam_a1b2c3d4" && it.monitorsBeltPhone && it.speedLimitKmh == 100 })
        assertTrue(plan.customCameras.any { it.id == "cam_remote99" && it.type == CameraType.RED_LIGHT && it.speedLimitKmh == 80 })

        // Local-only & local-winning records queued for push
        val pushedPlaceIds = plan.placesToPush.map { it.first }.toSet()
        assertTrue(CloudSyncEngine.DOC_HOME in pushedPlaceIds)
        assertTrue(CloudSyncEngine.DOC_WORK in pushedPlaceIds)
        assertTrue("fav_souq" in pushedPlaceIds)
        assertEquals(1, plan.recentsToPush.size)
        assertEquals(1, plan.camerasToPush.size)
        assertNotNull(plan.preferencesToPush)
    }

    @Test
    fun lwwMergeUsesUpdatedAtForPlacesRecentsCamerasAndPreferences() {
        val localFav = PlaceResult(
            id = "fav_1",
            name = "Old Name",
            address = "Old Addr",
            point = GeoPoint(25.28, 51.53),
            updatedAt = 1_000L
        )
        val remoteFavNewer = CloudSyncEngine.RemotePlace(
            id = "fav_1",
            type = CloudSyncEngine.PlaceType.FAVORITE,
            label = "New Cloud Label",
            name = "New Cloud Name",
            address = "New Cloud Addr",
            lat = 25.281,
            lng = 51.531,
            placeId = "fav_1",
            updatedAt = 2_000L,
            deleted = false
        )
        val localCamNewer = CameraPin(
            id = "cam_1",
            type = CameraType.SPEED,
            lat = 25.30,
            lon = 51.50,
            bearingDeg = 45f,
            isCustom = true,
            label = "120 km/h",
            createdAtMs = 1_000L,
            updatedAtMs = 5_000L,
            speedLimitKmh = 120,
            monitorsBeltPhone = true
        )
        val remoteCamOlder = CloudSyncEngine.RemoteCamera(
            id = "cam_1",
            type = CameraType.SPEED,
            lat = 25.30,
            lng = 51.50,
            bearing = 45f,
            speedLimit = 80,
            monitorsBeltPhone = false,
            note = "80 km/h",
            updatedAt = 3_000L,
            deleted = false
        )

        val localPrefs = CloudSyncEngine.SyncedMapPreferences(
            darkMapContrast = MapsPrefs.DarkMapContrast.DEEP_NIGHT,
            cameraIconScale = 0.75f,
            searchProvider = MapsPrefs.SearchProvider.FREE_OSM,
            updatedAt = 1_500L
        )
        val remotePrefsNewer = CloudSyncEngine.SyncedMapPreferences(
            darkMapContrast = MapsPrefs.DarkMapContrast.HIGH_CONTRAST,
            cameraIconScale = 1.15f,
            searchProvider = MapsPrefs.SearchProvider.ALL_COMBINED,
            updatedAt = 4_500L
        )

        val plan = CloudSyncEngine.merge(
            local = CloudSyncEngine.LocalSnapshot(
                favorites = listOf(localFav),
                customCameras = listOf(localCamNewer),
                preferences = localPrefs
            ),
            remote = CloudSyncEngine.RemoteSnapshot(
                places = listOf(remoteFavNewer),
                cameras = listOf(remoteCamOlder),
                preferences = remotePrefsNewer
            ),
            pushAllLocal = true
        )

        // Remote newer favorite wins
        assertTrue(plan.placesChangedLocally)
        assertEquals("New Cloud Name", plan.favorites.single().name)
        assertEquals("New Cloud Label", plan.favorites.single().customName)

        // Local newer camera wins and pushes
        assertFalse(plan.camerasChangedLocally)
        assertEquals(120, plan.customCameras.single().speedLimitKmh)
        assertEquals(1, plan.camerasToPush.size)
        assertEquals(120, plan.camerasToPush.single().second["speedLimit"])
        assertEquals(true, plan.camerasToPush.single().second["monitorsBeltPhone"])

        // Remote newer preferences win
        assertTrue(plan.preferencesChangedLocally)
        val mergedPrefs = plan.preferences!!
        assertEquals(MapsPrefs.DarkMapContrast.HIGH_CONTRAST, mergedPrefs.darkMapContrast)
        assertEquals(1.15f, mergedPrefs.cameraIconScale, 0.001f)
        assertEquals(MapsPrefs.SearchProvider.ALL_COMBINED, mergedPrefs.searchProvider)
        assertNull(plan.preferencesToPush)
    }

    @Test
    fun tombstoneDeletionPropagatesBothWaysAndAllowsNewerResurrection() {
        val localHome = PlaceResult(
            id = "h_id",
            name = "Home",
            address = "Doha",
            point = GeoPoint(25.27, 51.51),
            updatedAt = 2_000L
        )
        val localFavToBeDeletedByCloud = PlaceResult(
            id = "fav_del",
            name = "Old Cafe",
            address = "Doha",
            point = GeoPoint(25.28, 51.52),
            updatedAt = 3_000L
        )
        val localRecResurrected = PlaceResult(
            id = "rec_res",
            name = "Lusail Marina",
            address = "Lusail",
            point = GeoPoint(25.40, 51.54),
            lastVisitedAt = 9_000L,
            updatedAt = 9_000L
        )

        val remoteHomeTombstone = CloudSyncEngine.RemotePlace(
            id = CloudSyncEngine.DOC_HOME,
            type = CloudSyncEngine.PlaceType.HOME,
            updatedAt = 6_000L,
            deleted = true
        )
        val remoteFavTombstone = CloudSyncEngine.RemotePlace(
            id = "fav_del",
            type = CloudSyncEngine.PlaceType.FAVORITE,
            updatedAt = 6_000L,
            deleted = true
        )
        val remoteRecentOlderTombstone = CloudSyncEngine.RemoteRecent(
            id = "rec_res",
            updatedAt = 5_000L,
            deleted = true
        )
        val remoteCamOlderActive = CloudSyncEngine.RemoteCamera(
            id = "cam_deleted_locally",
            type = CameraType.SPEED,
            lat = 25.32,
            lng = 51.50,
            updatedAt = 4_000L,
            deleted = false
        )

        val plan = CloudSyncEngine.merge(
            local = CloudSyncEngine.LocalSnapshot(
                home = localHome,
                favorites = listOf(localFavToBeDeletedByCloud),
                recents = listOf(localRecResurrected),
                cameraTombstones = mapOf("cam_deleted_locally" to 8_000L)
            ),
            remote = CloudSyncEngine.RemoteSnapshot(
                places = listOf(remoteHomeTombstone, remoteFavTombstone),
                recents = listOf(remoteRecentOlderTombstone),
                cameras = listOf(remoteCamOlderActive)
            ),
            pushAllLocal = true
        )

        // Remote newer tombstones delete Home and fav_del locally and retain tombstone stamps
        assertNull(plan.home)
        assertEquals(6_000L, plan.placeTombstones[CloudSyncEngine.DOC_HOME])
        assertTrue(plan.favorites.isEmpty())
        assertEquals(6_000L, plan.placeTombstones["fav_del"])

        // Local newer recent resurrects over older cloud tombstone and pushes active doc
        assertEquals(1, plan.recents.size)
        assertEquals("Lusail Marina", plan.recents.single().name)
        assertEquals(1, plan.recentsToPush.size)
        assertEquals(false, plan.recentsToPush.single().second["deleted"])

        // Local newer camera tombstone suppresses older remote camera and pushes tombstone
        assertTrue(plan.customCameras.isEmpty())
        assertEquals(8_000L, plan.cameraTombstones["cam_deleted_locally"])
        assertEquals(1, plan.camerasToPush.size)
        assertEquals("cam_deleted_locally", plan.camerasToPush.single().first)
        assertEquals(true, plan.camerasToPush.single().second["deleted"])
        assertEquals(8_000L, plan.camerasToPush.single().second["updatedAt"])
    }

    @Test
    fun preferencesSyncStrictlyFiltersOutAllApiKeysAndSecrets() {
        val synced = CloudSyncEngine.SyncedMapPreferences(
            darkMapContrast = MapsPrefs.DarkMapContrast.HIGH_CONTRAST,
            cameraIconScale = 0.90f,
            searchProvider = MapsPrefs.SearchProvider.TOMTOM_SEARCH,
            updatedAt = 12_345L
        )
        val serialized = CloudSyncEngine.preferencesToFirestoreMap(synced)

        // Expected non-sensitive keys are present
        assertEquals("HIGH_CONTRAST", serialized["darkMapContrast"])
        assertEquals(0.90, serialized["cameraIconScale"] as Double, 0.001)
        assertEquals("TOMTOM_SEARCH", serialized["searchProvider"])
        assertEquals(12_345L, serialized["updatedAt"])

        // Zero sensitive keys exist in serialized map
        val forbiddenKeys = listOf(
            "tomtomApiKey", "customTomtomApiKey", "tomtom_api_key",
            "googlePlacesApiKey", "google_places_api_key",
            "apiKey", "api_key", "secret", "token", "password"
        )
        for (badKey in forbiddenKeys) {
            assertFalse("Must never serialize $badKey", serialized.containsKey(badKey))
        }
        assertTrue(serialized.keys.all { it in CloudSyncEngine.SYNCABLE_PREF_KEYS })

        // Filter strips injected secrets while preserving allowed map preferences
        val tainted = mapOf<String, Any?>(
            "darkMapContrast" to "DEEP_NIGHT",
            "cameraIconScale" to 1.05,
            "searchProvider" to "FREE_OSM",
            "tomtomApiKey" to "LIVE_TOMTOM_SECRET_123",
            "tomtom_api_key" to "LIVE_TOMTOM_SECRET_123",
            "googlePlacesApiKey" to "AIzaSyFAKE_SECRET_KEY",
            "google_places_api_key" to "AIzaSyFAKE_SECRET_KEY",
            "authToken" to "bearer_xyz",
            "unknownRandomKey" to "ignored",
            "updatedAt" to 99_999L
        )
        val filtered = CloudSyncEngine.filterNonSensitivePreferenceMap(tainted)
        assertEquals(setOf("darkMapContrast", "cameraIconScale", "searchProvider", "updatedAt"), filtered.keys)
        assertFalse(filtered.values.any { it.toString().contains("SECRET") })

        val parsed = CloudSyncEngine.parseRemotePreferences(tainted)
        assertNotNull(parsed)
        assertEquals(MapsPrefs.DarkMapContrast.DEEP_NIGHT, parsed!!.darkMapContrast)
        assertEquals(1.05f, parsed.cameraIconScale, 0.001f)
        assertEquals(MapsPrefs.SearchProvider.FREE_OSM, parsed.searchProvider)
        assertEquals(99_999L, parsed.updatedAt)
    }

    @Test
    fun incrementalSnapshotMergePreservesUntouchedLocalRecords() {
        val localHome = PlaceResult("h", "Home", "Al Sadd", GeoPoint(25.27, 51.50), updatedAt = 1_000L)
        val localFav1 = PlaceResult("f1", "Place One", "Doha", GeoPoint(25.28, 51.51), updatedAt = 1_000L)
        val remoteFav2 = CloudSyncEngine.RemotePlace(
            id = "f2",
            type = CloudSyncEngine.PlaceType.FAVORITE,
            label = "Place Two",
            name = "Place Two",
            address = "Lusail",
            lat = 25.41,
            lng = 51.52,
            placeId = "f2",
            updatedAt = 2_000L,
            deleted = false
        )

        val plan = CloudSyncEngine.merge(
            local = CloudSyncEngine.LocalSnapshot(
                home = localHome,
                favorites = listOf(localFav1)
            ),
            remote = CloudSyncEngine.RemoteSnapshot(places = listOf(remoteFav2)),
            pushAllLocal = false
        )

        assertNotNull(plan.home)
        assertEquals("Home", plan.home!!.name)
        assertEquals(2, plan.favorites.size)
        assertFalse(plan.hasRemotePushes)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CloudSyncStoreIntegrationTest {

    @Test
    fun apiKeyChangesDoNotTriggerSyncAndSignOutNeverWipesOfflineData() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("sahl_maps_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        val prefs = MapsPrefs(ctx)
        val places = SavedPlacesStore(ctx)

        var prefSyncTriggers = 0
        prefs.onSyncablePrefChanged = { prefSyncTriggers++ }

        // Private API key edits must NEVER mark preferences dirty or trigger cloud sync
        prefs.tomtomApiKey = "PRIVATE_TOMTOM_KEY"
        prefs.googlePlacesApiKey = "PRIVATE_GOOGLE_KEY"
        assertEquals(0, prefSyncTriggers)
        assertEquals(0L, prefs.preferencesUpdatedAt)

        // Non-sensitive UI pref edit triggers sync and updates timestamp
        prefs.darkMapContrast = MapsPrefs.DarkMapContrast.HIGH_CONTRAST
        assertEquals(1, prefSyncTriggers)
        assertTrue(prefs.preferencesUpdatedAt > 0L)

        // Applying synced prefs updates UI settings without wiping private API keys or echo-triggering
        prefs.applySyncedPreferences(
            CloudSyncEngine.SyncedMapPreferences(
                darkMapContrast = MapsPrefs.DarkMapContrast.DEEP_NIGHT,
                cameraIconScale = 1.10f,
                searchProvider = MapsPrefs.SearchProvider.FREE_OSM,
                updatedAt = 123_456L
            )
        )
        assertEquals(1, prefSyncTriggers) // no echo trigger
        assertEquals("PRIVATE_TOMTOM_KEY", prefs.customTomtomApiKey)
        assertEquals("PRIVATE_GOOGLE_KEY", prefs.googlePlacesApiKey)
        assertEquals(MapsPrefs.DarkMapContrast.DEEP_NIGHT, prefs.darkMapContrast)
        assertEquals(1.10f, prefs.cameraIconScale, 0.001f)
        assertEquals(MapsPrefs.SearchProvider.FREE_OSM, prefs.searchProvider)

        // Local Home, Work, Favorite survive signOut untouched
        places.home = PlaceResult("h1", "My Home", "Doha", GeoPoint(25.27, 51.50))
        places.work = PlaceResult("w1", "My Work", "West Bay", GeoPoint(25.32, 51.53))
        places.saveOrUpdateFavorite(PlaceResult("f1", "Souq Waqif", "Doha", GeoPoint(25.287, 51.533)))

        val syncMgr = CloudSyncManager.get(ctx)
        assertFalse(syncMgr.isSignedIn)
        syncMgr.signOut()
        assertEquals(CloudSyncManager.SyncState.SIGNED_OUT, syncMgr.syncState)
        assertNotNull(places.home)
        assertNotNull(places.work)
        assertEquals(1, places.getFavorites().size)
    }

    @Test
    fun savedPlacesStoreRecordsTombstonesOnDeleteAndDoesNotEchoOnApplySyncedState() {
        val ctx: Context = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("sahl_maps_places", Context.MODE_PRIVATE).edit().clear().commit()
        val places = SavedPlacesStore(ctx)

        var mutations = 0
        places.onLocalMutation = { mutations++ }

        val fav = PlaceResult("fav_tomb", "Katara", "Doha", GeoPoint(25.36, 51.52))
        places.saveOrUpdateFavorite(fav)
        assertEquals(1, mutations)
        assertTrue(places.getPlaceTombstones().isEmpty())

        places.removeFavorite(fav)
        assertEquals(2, mutations)
        assertTrue(places.getPlaceTombstones().containsKey("fav_tomb"))

        // applySyncedState bumps placesRevision for UI/AA without echoing onLocalMutation
        val revBefore = places.placesRevision.value
        places.applySyncedState(
            home = PlaceResult("h", "Cloud Home", "Al Sadd", GeoPoint(25.27, 51.50), updatedAt = 5_000L),
            work = null,
            favorites = emptyList(),
            recents = emptyList(),
            placeTombstones = places.getPlaceTombstones(),
            recentTombstones = emptyMap()
        )
        assertEquals(2, mutations) // no echo
        assertEquals(revBefore + 1L, places.placesRevision.value)
        assertEquals("Cloud Home", places.home?.name)
    }
}
