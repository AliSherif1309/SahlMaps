package com.sahl.maps

import android.app.Application
import android.os.StrictMode
import com.aly.typography.ArabicFonts
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CloudSyncManager
import com.sahl.maps.data.CrashLogStore
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.MosqueNotesStore
import com.sahl.maps.data.PlaceDetailsRepository
import com.sahl.maps.data.PrefsPlaceDetailsCache
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.SavedBumpsStore
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.nav.GentleRemembrancePolicy
import com.sahl.maps.nav.NavigationEngine
import com.sahl.maps.ui.NavAvatarRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.maplibre.android.MapLibre

class SahlMapsApp : Application() {

    private val appIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var prefs: MapsPrefs
        private set

    lateinit var savedPlaces: SavedPlacesStore
        private set

    lateinit var roadReports: RoadReportsStore
        private set

    lateinit var cameraStore: CameraStore
        private set

    lateinit var savedBumps: SavedBumpsStore
        private set

    lateinit var mosqueNotes: MosqueNotesStore
        private set

    lateinit var placeDetailsRepository: PlaceDetailsRepository
        private set

    lateinit var navEngine: NavigationEngine
        private set

    /** Shared across Phone and Android Auto so the dhikr cooldown cannot double-fire. */
    val gentleRemembrancePolicy = GentleRemembrancePolicy()

    val cloudSync: CloudSyncManager
        get() = CloudSyncManager.get(this)

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectAll()
                    .penaltyLog()
                    .build()
            )
        }
        CrashLogStore.install(this)
        ArabicFonts.install(this)
        MapLibre.getInstance(this)
        NavAvatarRenderer.init(this)
        prefs = MapsPrefs(this)
        savedPlaces = SavedPlacesStore(this)
        roadReports = RoadReportsStore(this)
        cameraStore = CameraStore(this)
        prefs.warmUpSecurePrefsAsync(appIoScope)
        cameraStore.warmUpAsync(appIoScope)
        savedBumps = SavedBumpsStore(this)
        mosqueNotes = MosqueNotesStore(this)
        val certSha1 = com.sahl.maps.data.FederatedSearchEngine.readSigningCertSha1(this, packageName)
        com.sahl.maps.data.GoogleRoutesClient.configureAndroidIdentity(packageName, certSha1)
        placeDetailsRepository = PlaceDetailsRepository(
            cache = PrefsPlaceDetailsCache(this),
            androidPackageName = packageName,
            androidCertSha1 = certSha1
        )
        CloudSyncManager.install(this)
        val syncManager = CloudSyncManager.get(this)
        savedPlaces.onLocalMutation = { syncManager.onLocalWrite() }
        cameraStore.onLocalMutation = { syncManager.onLocalWrite() }
        prefs.onSyncablePrefChanged = { syncManager.onLocalWrite() }
        navEngine = NavigationEngine(
            this,
            prefs,
            savedPlaces,
            roadReports = roadReports,
            cameraStore = cameraStore
        ).also {
            it.savedBumpsStore = savedBumps
        }
    }
}
