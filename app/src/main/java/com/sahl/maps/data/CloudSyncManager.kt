package com.sahl.maps.data

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.firestoreSettings
import com.google.firebase.firestore.persistentCacheSettings
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional, offline-first Firebase Auth (Google Sign-In via AndroidX Credential Manager) +
 * real-time bidirectional Cloud Firestore sync manager for SahlMaps.
 *
 * - Keeps SahlMaps 100% usable offline when signed out.
 * - Handles missing/unconfigured `google-services.json` or offline state gracefully without crashing.
 * - Uses Firestore persistent cache (`CACHE_SIZE_UNLIMITED`).
 * - On first sign-in / manual sync: merges local stores with Firestore via [CloudSyncEngine]
 *   (Last-Write-Wins on `updatedAt`, tombstone deletion propagation, zero data loss).
 * - While signed in and foregrounded: subscribes to real-time snapshot listeners on
 *   `users/{uid}/places`, `users/{uid}/recents`, `users/{uid}/cameras`, and
 *   `users/{uid}/preferences/map`, and pushes debounced local mutations immediately.
 */
class CloudSyncManager private constructor(private val app: Application) {

    companion object {
        private const val TAG = "SahlMapsCloudSync"
        private const val PREFS = "sahl_maps_cloud_sync"
        private const val KEY_LAST_SYNC_AT = "last_sync_at"
        private const val PUSH_DEBOUNCE_MS = 200L
        private const val BACKGROUND_DETACH_MS = 5_000L
        private const val MAX_BATCH_OPS = 450

        @Volatile private var instance: CloudSyncManager? = null

        fun get(context: Context): CloudSyncManager {
            val appCtx = (context.applicationContext ?: context) as Application
            instance?.let { if (it.app === appCtx) return it }
            return synchronized(this) {
                instance?.takeIf { it.app === appCtx } ?: CloudSyncManager(appCtx).also { instance = it }
            }
        }

        fun install(application: Application) {
            if (Build.FINGERPRINT == "robolectric") return
            runCatching { get(application).ensureLifecycleRegistered(application) }
                .onFailure { Log.w(TAG, "Could not install cloud sync lifecycle", it) }
        }
    }

    data class AccountInfo(
        val uid: String,
        val displayName: String,
        val email: String,
    )

    enum class SyncState {
        SIGNED_OUT,
        SYNCING,
        SYNCED,
        OFFLINE,
        ERROR,
    }

    private data class SyncedStamp(val updatedAt: Long, val deleted: Boolean)

    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sahl-maps-cloud-io").apply { isDaemon = true }
    }
    private val credentialExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "sahl-maps-cloud-auth").apply { isDaemon = true }
    }

    private val stateListeners = CopyOnWriteArraySet<() -> Unit>()
    private val dataListeners = CopyOnWriteArraySet<() -> Unit>()

    private val lifecycleInstalled = AtomicBoolean(false)
    private val networkRegistered = AtomicBoolean(false)
    private val firestoreConfigured = AtomicBoolean(false)
    private val listenersAttached = AtomicBoolean(false)
    private val fullSyncInFlight = AtomicBoolean(false)

    private var startedActivities = 0
    private var attachedUid: String? = null
    private var placesReg: ListenerRegistration? = null
    private var recentsReg: ListenerRegistration? = null
    private var camerasReg: ListenerRegistration? = null
    private var preferencesReg: ListenerRegistration? = null

    private val pushedPlaces = ConcurrentHashMap<String, SyncedStamp>()
    private val pushedRecents = ConcurrentHashMap<String, SyncedStamp>()
    private val pushedCameras = ConcurrentHashMap<String, SyncedStamp>()
    @Volatile private var pushedPrefsUpdatedAt = 0L
    @Volatile private var initialSyncComplete = false

    @Volatile var syncState: SyncState = SyncState.SIGNED_OUT
        private set
    @Volatile var lastError: String? = null
        private set

    val lastSyncAt: Long
        get() = prefs.getLong(KEY_LAST_SYNC_AT, 0L)

    private val pushRunnable = Runnable { pushLocalChangesNow() }
    private val detachRunnable = Runnable {
        if (startedActivities <= 0) stopRealtimeSync()
    }

    private fun storesOrNull(): Triple<SavedPlacesStore, CameraStore, MapsPrefs>? {
        val mapsApp = app as? SahlMapsApp ?: return null
        return runCatching {
            Triple(mapsApp.savedPlaces, mapsApp.cameraStore, mapsApp.prefs)
        }.getOrNull()
    }

    private fun firebaseAuthOrNull(): FirebaseAuth? = runCatching {
        if (Build.FINGERPRINT == "robolectric") return null
        if (FirebaseApp.getApps(app).isEmpty()) {
            FirebaseApp.initializeApp(app) ?: return null
        }
        FirebaseAuth.getInstance()
    }.getOrNull()

    private fun firestoreOrNull(): FirebaseFirestore? = runCatching {
        if (Build.FINGERPRINT == "robolectric") return null
        if (FirebaseApp.getApps(app).isEmpty()) {
            FirebaseApp.initializeApp(app) ?: return null
        }
        val db = FirebaseFirestore.getInstance()
        if (firestoreConfigured.compareAndSet(false, true)) {
            runCatching {
                db.firestoreSettings = firestoreSettings {
                    setLocalCacheSettings(
                        persistentCacheSettings {
                            setSizeBytes(FirebaseFirestoreSettings.CACHE_SIZE_UNLIMITED)
                        }
                    )
                }
            }.onFailure { Log.d(TAG, "Firestore settings already initialized: ${it.message}") }
        }
        db
    }.getOrNull()

    val currentAccount: AccountInfo?
        get() {
            val user = firebaseAuthOrNull()?.currentUser ?: return null
            val email = user.email.orEmpty()
            val name = user.displayName?.takeIf { it.isNotBlank() } ?: email.substringBefore('@')
            return AccountInfo(user.uid, name, email)
        }

    internal val retainedContext: Context
        get() = app

    val isSignedIn: Boolean
        get() = currentAccount != null

    fun addStateListener(listener: () -> Unit) {
        stateListeners.add(listener)
    }

    fun removeStateListener(listener: () -> Unit) {
        stateListeners.remove(listener)
    }

    fun addDataListener(listener: () -> Unit) {
        dataListeners.add(listener)
    }

    fun removeDataListener(listener: () -> Unit) {
        dataListeners.remove(listener)
    }

    private fun notifyStateChanged() {
        main.post {
            stateListeners.forEach { runCatching { it() } }
        }
    }

    private fun notifyDataChanged() {
        main.post {
            dataListeners.forEach { runCatching { it() } }
        }
    }

    private fun updateState(state: SyncState, error: String? = null) {
        val changed = syncState != state || lastError != error
        syncState = state
        lastError = error
        if (changed) notifyStateChanged()
    }

    fun isOnline(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    // ------------------------------------------------------------------ Lifecycle & connectivity

    private fun ensureLifecycleRegistered(application: Application) {
        if (!lifecycleInstalled.compareAndSet(false, true)) return
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                main.removeCallbacks(detachRunnable)
                if (startedActivities == 1) onForeground()
            }

            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) {
                    main.removeCallbacks(detachRunnable)
                    main.postDelayed(detachRunnable, BACKGROUND_DETACH_MS)
                }
            }

            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        registerNetworkCallback()
    }

    private fun registerNetworkCallback() {
        if (Build.FINGERPRINT == "robolectric") return
        if (!networkRegistered.compareAndSet(false, true)) return
        runCatching {
            val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!isSignedIn) return
                    if (syncState == SyncState.OFFLINE) {
                        updateState(SyncState.SYNCING)
                    }
                    if (startedActivities > 0) {
                        main.post {
                            startRealtimeSync()
                            syncNow()
                        }
                    }
                }

                override fun onLost(network: Network) {
                    if (!isSignedIn) return
                    if (!isOnline()) updateState(SyncState.OFFLINE)
                }
            })
        }.onFailure { Log.w(TAG, "Network callback registration failed", it) }
    }

    fun onForeground() {
        val account = currentAccount
        if (account == null) {
            updateState(SyncState.SIGNED_OUT)
            return
        }
        if (!isOnline()) {
            updateState(SyncState.OFFLINE)
        }
        startRealtimeSync()
        if (!initialSyncComplete) {
            syncNow()
        } else {
            onLocalWrite()
        }
    }

    // ------------------------------------------------------------------ Google Sign-In & Sign-Out

    fun signInWithGoogle(activity: Activity, onComplete: (ok: Boolean, errorMessage: String?) -> Unit) {
        val auth = firebaseAuthOrNull()
        if (auth == null) {
            main.post { onComplete(false, activity.getString(R.string.cloud_sync_unavailable)) }
            return
        }
        // default_web_client_id is generated only when optional google-services.json is present.
        @SuppressLint("DiscouragedApi")
        val webClientIdRes = activity.resources.getIdentifier("default_web_client_id", "string", activity.packageName)
        val webClientId = if (webClientIdRes != 0) activity.getString(webClientIdRes) else ""
        if (webClientId.isBlank()) {
            main.post { onComplete(false, activity.getString(R.string.cloud_sync_unavailable)) }
            return
        }

        val credentialManager = CredentialManager.create(activity)
        val signInOption = GetSignInWithGoogleOption.Builder(webClientId).build()
        val primaryRequest = GetCredentialRequest.Builder()
            .addCredentialOption(signInOption)
            .build()

        requestCredential(activity, credentialManager, primaryRequest, allowFallback = true, webClientId = webClientId) { idToken, error ->
            if (idToken == null) {
                main.post { onComplete(false, error) }
                return@requestCredential
            }
            val firebaseCredential = GoogleAuthProvider.getCredential(idToken, null)
            auth.signInWithCredential(firebaseCredential)
                .addOnSuccessListener {
                    ensureLifecycleRegistered(app)
                    resetSyncTracking()
                    updateState(if (isOnline()) SyncState.SYNCING else SyncState.OFFLINE)
                    startRealtimeSync()
                    syncNow { _, _ -> }
                    main.post { onComplete(true, null) }
                }
                .addOnFailureListener { ex ->
                    Log.w(TAG, "Firebase auth signInWithCredential failed", ex)
                    main.post { onComplete(false, ex.localizedMessage ?: activity.getString(R.string.cloud_sync_auth_failed)) }
                }
        }
    }

    private fun requestCredential(
        activity: Activity,
        credentialManager: CredentialManager,
        request: GetCredentialRequest,
        allowFallback: Boolean,
        webClientId: String,
        callback: (idToken: String?, errorMessage: String?) -> Unit,
    ) {
        credentialManager.getCredentialAsync(
            activity,
            request,
            null,
            credentialExecutor,
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) {
                    val credential = result.credential
                    if (credential is CustomCredential &&
                        credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
                    ) {
                        val token = runCatching { GoogleIdTokenCredential.createFrom(credential.data).idToken }.getOrNull()
                        if (!token.isNullOrBlank()) {
                            callback(token, null)
                            return
                        }
                    }
                    callback(null, activity.getString(R.string.cloud_sync_auth_failed))
                }

                override fun onError(e: GetCredentialException) {
                    if (e is GetCredentialCancellationException) {
                        callback(null, null)
                        return
                    }
                    if (allowFallback && e is NoCredentialException) {
                        val fallbackOption = GetGoogleIdOption.Builder()
                            .setFilterByAuthorizedAccounts(false)
                            .setServerClientId(webClientId)
                            .setAutoSelectEnabled(false)
                            .build()
                        val fallbackRequest = GetCredentialRequest.Builder()
                            .addCredentialOption(fallbackOption)
                            .build()
                        requestCredential(activity, credentialManager, fallbackRequest, false, webClientId, callback)
                        return
                    }
                    Log.w(TAG, "Credential Manager sign-in failed", e)
                    callback(null, e.localizedMessage ?: activity.getString(R.string.cloud_sync_auth_failed))
                }
            },
        )
    }

    /**
     * Signs out from Firebase Auth and clears Credential Manager state.
     * Never wipes local offline places, recents, custom cameras, or preferences.
     */
    fun signOut(onDone: () -> Unit = {}) {
        main.removeCallbacks(pushRunnable)
        main.removeCallbacks(detachRunnable)
        stopRealtimeSync()
        resetSyncTracking()
        runCatching { firebaseAuthOrNull()?.signOut() }
        runCatching {
            CredentialManager.create(app).clearCredentialStateAsync(
                ClearCredentialStateRequest(),
                null,
                credentialExecutor,
                object : CredentialManagerCallback<Void?, ClearCredentialException> {
                    override fun onResult(result: Void?) {}
                    override fun onError(e: ClearCredentialException) {
                        Log.d(TAG, "Clear credential state ignored: ${e.message}")
                    }
                },
            )
        }
        prefs.edit().remove(KEY_LAST_SYNC_AT).apply()
        updateState(SyncState.SIGNED_OUT, null)
        main.post { onDone() }
    }

    private fun resetSyncTracking() {
        pushedPlaces.clear()
        pushedRecents.clear()
        pushedCameras.clear()
        pushedPrefsUpdatedAt = 0L
        initialSyncComplete = false
    }

    // ------------------------------------------------------------------ Real-time listeners

    fun startRealtimeSync() {
        val account = currentAccount ?: return
        val fs = firestoreOrNull() ?: return
        if (listenersAttached.get() && attachedUid == account.uid) return
        stopRealtimeSync()
        attachedUid = account.uid
        listenersAttached.set(true)

        val userDoc = fs.collection(CloudSyncEngine.COLLECTION_USERS).document(account.uid)
        placesReg = userDoc.collection(CloudSyncEngine.COLLECTION_PLACES)
            .addSnapshotListener { snap, err -> handleCollectionSnapshot(CloudSyncEngine.COLLECTION_PLACES, snap, err) }
        recentsReg = userDoc.collection(CloudSyncEngine.COLLECTION_RECENTS)
            .addSnapshotListener { snap, err -> handleCollectionSnapshot(CloudSyncEngine.COLLECTION_RECENTS, snap, err) }
        camerasReg = userDoc.collection(CloudSyncEngine.COLLECTION_CAMERAS)
            .addSnapshotListener { snap, err -> handleCollectionSnapshot(CloudSyncEngine.COLLECTION_CAMERAS, snap, err) }
        preferencesReg = userDoc.collection(CloudSyncEngine.COLLECTION_PREFERENCES)
            .document(CloudSyncEngine.DOC_MAP_PREFERENCES)
            .addSnapshotListener { snap, err -> handlePreferencesSnapshot(snap, err) }
    }

    fun stopRealtimeSync() {
        placesReg?.remove(); placesReg = null
        recentsReg?.remove(); recentsReg = null
        camerasReg?.remove(); camerasReg = null
        preferencesReg?.remove(); preferencesReg = null
        attachedUid = null
        listenersAttached.set(false)
    }

    private fun handleCollectionSnapshot(collection: String, snapshot: QuerySnapshot?, error: FirebaseFirestoreException?) {
        if (!isSignedIn) return
        if (error != null) {
            Log.w(TAG, "Snapshot listener error ($collection)", error)
            if (error.code == FirebaseFirestoreException.Code.UNAVAILABLE || !isOnline()) {
                updateState(SyncState.OFFLINE)
            } else {
                updateState(SyncState.ERROR, error.localizedMessage)
            }
            return
        }
        if (snapshot == null) return

        val fromCache = snapshot.metadata.isFromCache
        val changes = snapshot.documentChanges
        if (changes.isEmpty()) {
            if (!fromCache) markSynced() else if (!isOnline()) updateState(SyncState.OFFLINE)
            return
        }

        val remotePlaces = mutableListOf<CloudSyncEngine.RemotePlace>()
        val remoteRecents = mutableListOf<CloudSyncEngine.RemoteRecent>()
        val remoteCameras = mutableListOf<CloudSyncEngine.RemoteCamera>()
        val now = System.currentTimeMillis()

        for (change in changes) {
            val doc = change.document
            val docId = doc.id
            if (change.type == DocumentChange.Type.REMOVED) {
                if (fromCache) continue
                when (collection) {
                    CloudSyncEngine.COLLECTION_PLACES -> {
                        val type = when {
                            docId.equals(CloudSyncEngine.DOC_HOME, ignoreCase = true) -> CloudSyncEngine.PlaceType.HOME
                            docId.equals(CloudSyncEngine.DOC_WORK, ignoreCase = true) -> CloudSyncEngine.PlaceType.WORK
                            else -> CloudSyncEngine.PlaceType.FAVORITE
                        }
                        remotePlaces.add(CloudSyncEngine.RemotePlace(id = docId, type = type, updatedAt = now, deleted = true))
                    }
                    CloudSyncEngine.COLLECTION_RECENTS -> remoteRecents.add(
                        CloudSyncEngine.RemoteRecent(id = docId, updatedAt = now, deleted = true)
                    )
                    CloudSyncEngine.COLLECTION_CAMERAS -> remoteCameras.add(
                        CloudSyncEngine.RemoteCamera(id = docId, updatedAt = now, deleted = true)
                    )
                }
                continue
            }
            val normalized = normalizeFirestoreMap(doc.data)
            when (collection) {
                CloudSyncEngine.COLLECTION_PLACES -> CloudSyncEngine.parseRemotePlace(docId, normalized)?.let { remotePlaces.add(it) }
                CloudSyncEngine.COLLECTION_RECENTS -> CloudSyncEngine.parseRemoteRecent(docId, normalized)?.let { remoteRecents.add(it) }
                CloudSyncEngine.COLLECTION_CAMERAS -> CloudSyncEngine.parseRemoteCamera(docId, normalized)?.let { remoteCameras.add(it) }
            }
        }

        if (remotePlaces.isEmpty() && remoteRecents.isEmpty() && remoteCameras.isEmpty()) {
            if (!fromCache) markSynced() else if (!isOnline()) updateState(SyncState.OFFLINE)
            return
        }

        ioExecutor.execute {
            val stores = storesOrNull() ?: return@execute
            val (savedPlaces, cameraStore, mapsPrefs) = stores
            val local = readLocalSnapshot(savedPlaces, cameraStore, mapsPrefs)
            val plan = CloudSyncEngine.merge(
                local = local,
                remote = CloudSyncEngine.RemoteSnapshot(
                    places = remotePlaces,
                    recents = remoteRecents,
                    cameras = remoteCameras,
                ),
                pushAllLocal = false,
            )
            applyPlanLocally(plan, savedPlaces, cameraStore, mapsPrefs)
            recordAllCurrentStamps(savedPlaces, cameraStore, mapsPrefs)
            main.post {
                if (!fromCache) markSynced() else if (!isOnline()) updateState(SyncState.OFFLINE)
                if (plan.hasLocalChanges) notifyDataChanged()
            }
        }
    }

    private fun handlePreferencesSnapshot(snapshot: DocumentSnapshot?, error: FirebaseFirestoreException?) {
        if (!isSignedIn) return
        if (error != null) {
            Log.w(TAG, "Preferences snapshot listener error", error)
            if (error.code == FirebaseFirestoreException.Code.UNAVAILABLE || !isOnline()) {
                updateState(SyncState.OFFLINE)
            } else {
                updateState(SyncState.ERROR, error.localizedMessage)
            }
            return
        }
        if (snapshot == null || !snapshot.exists()) return
        val fromCache = snapshot.metadata.isFromCache
        val rawData = snapshot.data ?: return
        val normalized = normalizeFirestoreMap(rawData)

        ioExecutor.execute {
            val stores = storesOrNull() ?: return@execute
            val (savedPlaces, cameraStore, mapsPrefs) = stores
            val localPrefs = mapsPrefs.readSyncedPreferences()
            val remotePrefs = CloudSyncEngine.parseRemotePreferences(normalized, base = localPrefs) ?: return@execute
            val plan = CloudSyncEngine.merge(
                local = CloudSyncEngine.LocalSnapshot(preferences = localPrefs),
                remote = CloudSyncEngine.RemoteSnapshot(preferences = remotePrefs),
                pushAllLocal = false,
            )
            if (plan.preferencesChangedLocally && plan.preferences != null) {
                mapsPrefs.applySyncedPreferences(plan.preferences)
                pushedPrefsUpdatedAt = plan.preferences.updatedAt
            }
            main.post {
                if (!fromCache) markSynced() else if (!isOnline()) updateState(SyncState.OFFLINE)
                if (plan.preferencesChangedLocally) notifyDataChanged()
            }
        }
    }

    // ------------------------------------------------------------------ Full sync & debounced push

    fun syncNow(onDone: (changed: Boolean, ok: Boolean) -> Unit = { _, _ -> }) {
        val account = currentAccount
        val fs = firestoreOrNull()
        if (account == null || fs == null) {
            updateState(SyncState.SIGNED_OUT)
            main.post { onDone(false, false) }
            return
        }
        if (!isOnline()) {
            updateState(SyncState.OFFLINE)
            onLocalWrite()
            main.post { onDone(false, false) }
            return
        }
        if (!fullSyncInFlight.compareAndSet(false, true)) {
            main.post { onDone(false, true) }
            return
        }
        updateState(SyncState.SYNCING)
        val userDoc = fs.collection(CloudSyncEngine.COLLECTION_USERS).document(account.uid)
        val placesFuture = userDoc.collection(CloudSyncEngine.COLLECTION_PLACES).get()
        val recentsFuture = userDoc.collection(CloudSyncEngine.COLLECTION_RECENTS).get()
        val camerasFuture = userDoc.collection(CloudSyncEngine.COLLECTION_CAMERAS).get()
        val prefsFuture = userDoc.collection(CloudSyncEngine.COLLECTION_PREFERENCES)
            .document(CloudSyncEngine.DOC_MAP_PREFERENCES)
            .get()

        Tasks.whenAllComplete(placesFuture, recentsFuture, camerasFuture, prefsFuture)
            .addOnCompleteListener {
                if (!isSignedIn || currentAccount?.uid != account.uid) {
                    fullSyncInFlight.set(false)
                    main.post { onDone(false, false) }
                    return@addOnCompleteListener
                }
                if (!placesFuture.isSuccessful || !recentsFuture.isSuccessful ||
                    !camerasFuture.isSuccessful || !prefsFuture.isSuccessful
                ) {
                    fullSyncInFlight.set(false)
                    val err = placesFuture.exception ?: recentsFuture.exception
                        ?: camerasFuture.exception ?: prefsFuture.exception
                    Log.w(TAG, "Full sync read failed", err)
                    if (!isOnline() || (err as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.UNAVAILABLE) {
                        updateState(SyncState.OFFLINE)
                    } else {
                        updateState(SyncState.ERROR, err?.localizedMessage)
                    }
                    main.post { onDone(false, false) }
                    return@addOnCompleteListener
                }

                val placesSnap = placesFuture.result
                val recentsSnap = recentsFuture.result
                val camerasSnap = camerasFuture.result
                val prefsSnap = prefsFuture.result
                val allFromCache = placesSnap.metadata.isFromCache &&
                    recentsSnap.metadata.isFromCache &&
                    camerasSnap.metadata.isFromCache &&
                    prefsSnap.metadata.isFromCache

                val remotePlaces = placesSnap.documents.mapNotNull { doc ->
                    CloudSyncEngine.parseRemotePlace(doc.id, normalizeFirestoreMap(doc.data.orEmpty()))
                }
                val remoteRecents = recentsSnap.documents.mapNotNull { doc ->
                    CloudSyncEngine.parseRemoteRecent(doc.id, normalizeFirestoreMap(doc.data.orEmpty()))
                }
                val remoteCameras = camerasSnap.documents.mapNotNull { doc ->
                    CloudSyncEngine.parseRemoteCamera(doc.id, normalizeFirestoreMap(doc.data.orEmpty()))
                }
                val prefsRaw = prefsSnap.takeIf { it.exists() }?.data?.let { normalizeFirestoreMap(it) }

                ioExecutor.execute {
                    val stores = storesOrNull()
                    if (stores == null) {
                        fullSyncInFlight.set(false)
                        main.post { onDone(false, false) }
                        return@execute
                    }
                    val (savedPlaces, cameraStore, mapsPrefs) = stores
                    val local = readLocalSnapshot(savedPlaces, cameraStore, mapsPrefs)
                    val remotePrefs = prefsRaw?.let {
                        CloudSyncEngine.parseRemotePreferences(
                            it,
                            base = local.preferences ?: CloudSyncEngine.SyncedMapPreferences(),
                        )
                    }
                    val plan = CloudSyncEngine.merge(
                        local = local,
                        remote = CloudSyncEngine.RemoteSnapshot(
                            places = remotePlaces,
                            recents = remoteRecents,
                            cameras = remoteCameras,
                            preferences = remotePrefs,
                        ),
                        pushAllLocal = true,
                    )
                    applyPlanLocally(plan, savedPlaces, cameraStore, mapsPrefs)
                    recordAllCurrentStamps(savedPlaces, cameraStore, mapsPrefs)

                    main.post {
                        initialSyncComplete = true
                        if (plan.hasLocalChanges) notifyDataChanged()
                        if (!plan.hasRemotePushes) {
                            fullSyncInFlight.set(false)
                            if (allFromCache && !isOnline()) updateState(SyncState.OFFLINE) else markSynced()
                            onDone(plan.hasLocalChanges, true)
                        } else {
                            commitPushes(
                                fs = fs,
                                uid = account.uid,
                                places = plan.placesToPush,
                                recents = plan.recentsToPush,
                                cameras = plan.camerasToPush,
                                preferences = plan.preferencesToPush,
                            ) { pushOk, errMsg ->
                                fullSyncInFlight.set(false)
                                if (pushOk) {
                                    if (allFromCache && !isOnline()) updateState(SyncState.OFFLINE) else markSynced()
                                } else if (!isOnline()) {
                                    updateState(SyncState.OFFLINE)
                                } else {
                                    updateState(SyncState.ERROR, errMsg)
                                }
                                onDone(plan.hasLocalChanges, pushOk)
                            }
                        }
                    }
                }
            }
    }

    /** Called by local stores after any local create/edit/delete mutation. Debounces pushes. */
    fun onLocalWrite() {
        if (!isSignedIn) return
        main.removeCallbacks(pushRunnable)
        main.postDelayed(pushRunnable, PUSH_DEBOUNCE_MS)
    }

    private fun pushLocalChangesNow() {
        val account = currentAccount ?: return
        val fs = firestoreOrNull() ?: return
        if (!initialSyncComplete) {
            if (isOnline()) syncNow()
            return
        }
        ioExecutor.execute {
            val stores = storesOrNull() ?: return@execute
            val (savedPlaces, cameraStore, mapsPrefs) = stores
            val placesToPush = mutableListOf<Pair<String, Map<String, Any?>>>()
            val recentsToPush = mutableListOf<Pair<String, Map<String, Any?>>>()
            val camerasToPush = mutableListOf<Pair<String, Map<String, Any?>>>()
            val pendingPlaceStamps = HashMap<String, SyncedStamp>()
            val pendingRecentStamps = HashMap<String, SyncedStamp>()
            val pendingCameraStamps = HashMap<String, SyncedStamp>()

            val placeTombstones = savedPlaces.getPlaceTombstones()
            val activePlaceDocs = LinkedHashMap<String, Pair<CloudSyncEngine.PlaceType, PlaceResult>>()
            savedPlaces.home?.let { activePlaceDocs[CloudSyncEngine.DOC_HOME] = CloudSyncEngine.PlaceType.HOME to it }
            savedPlaces.work?.let { activePlaceDocs[CloudSyncEngine.DOC_WORK] = CloudSyncEngine.PlaceType.WORK to it }
            savedPlaces.getFavorites().forEach { fav ->
                activePlaceDocs[CloudSyncEngine.favoriteDocId(fav)] = CloudSyncEngine.PlaceType.FAVORITE to fav
            }

            for ((docId, pair) in activePlaceDocs) {
                val (type, place) = pair
                val stamp = SyncedStamp(CloudSyncEngine.effectivePlaceUpdatedAt(place).coerceAtLeast(1L), false)
                if (pushedPlaces[docId] != stamp) {
                    placesToPush.add(docId to CloudSyncEngine.placeToFirestoreMap(docId, type, place))
                    pendingPlaceStamps[docId] = stamp
                }
            }
            for ((docId, deletedAt) in placeTombstones) {
                if (activePlaceDocs.containsKey(docId)) continue
                val stamp = SyncedStamp(deletedAt, true)
                val prev = pushedPlaces[docId]
                if (prev != null && prev != stamp) {
                    val type = when (docId) {
                        CloudSyncEngine.DOC_HOME -> CloudSyncEngine.PlaceType.HOME
                        CloudSyncEngine.DOC_WORK -> CloudSyncEngine.PlaceType.WORK
                        else -> CloudSyncEngine.PlaceType.FAVORITE
                    }
                    placesToPush.add(docId to CloudSyncEngine.placeTombstoneToFirestoreMap(docId, type, deletedAt))
                    pendingPlaceStamps[docId] = stamp
                }
            }

            val recentTombstones = savedPlaces.getRecentTombstones()
            val activeRecentDocs = LinkedHashMap<String, PlaceResult>()
            savedPlaces.getRecents().forEach { rec ->
                if (rec.id != "parked_car") activeRecentDocs[CloudSyncEngine.recentDocId(rec)] = rec
            }
            for ((docId, rec) in activeRecentDocs) {
                val stamp = SyncedStamp(CloudSyncEngine.effectivePlaceUpdatedAt(rec).coerceAtLeast(1L), false)
                if (pushedRecents[docId] != stamp) {
                    recentsToPush.add(docId to CloudSyncEngine.recentToFirestoreMap(docId, rec))
                    pendingRecentStamps[docId] = stamp
                }
            }
            for ((docId, deletedAt) in recentTombstones) {
                if (activeRecentDocs.containsKey(docId)) continue
                val stamp = SyncedStamp(deletedAt, true)
                val prev = pushedRecents[docId]
                if (prev != null && prev != stamp) {
                    recentsToPush.add(docId to CloudSyncEngine.recentTombstoneToFirestoreMap(docId, deletedAt))
                    pendingRecentStamps[docId] = stamp
                }
            }

            val cameraTombstones = cameraStore.getCameraTombstones()
            val activeCamDocs = LinkedHashMap<String, CameraPin>()
            cameraStore.getCustomCameras().forEach { cam ->
                // Exclude bulk imported camera packs (imp_*) from Firestore to avoid quota exhaustion.
                if (!cam.id.startsWith("imp_")) {
                    activeCamDocs[CloudSyncEngine.cameraDocId(cam)] = cam
                }
            }
            for ((docId, cam) in activeCamDocs) {
                val stamp = SyncedStamp(CloudSyncEngine.effectiveCameraUpdatedAt(cam).coerceAtLeast(1L), false)
                if (pushedCameras[docId] != stamp) {
                    camerasToPush.add(docId to CloudSyncEngine.cameraToFirestoreMap(docId, cam))
                    pendingCameraStamps[docId] = stamp
                }
            }
            for ((docId, deletedAt) in cameraTombstones) {
                if (activeCamDocs.containsKey(docId)) continue
                val stamp = SyncedStamp(deletedAt, true)
                val prev = pushedCameras[docId]
                if (prev != null && prev != stamp) {
                    camerasToPush.add(docId to CloudSyncEngine.cameraTombstoneToFirestoreMap(docId, deletedAt))
                    pendingCameraStamps[docId] = stamp
                }
            }

            val localPrefs = mapsPrefs.readSyncedPreferences()
            val pendingPrefsUpdatedAt: Long? =
                if (localPrefs.updatedAt > 0L && localPrefs.updatedAt != pushedPrefsUpdatedAt) localPrefs.updatedAt else null
            val prefsToPush = pendingPrefsUpdatedAt?.let {
                CloudSyncEngine.preferencesToFirestoreMap(localPrefs)
            }

            if (placesToPush.isEmpty() && recentsToPush.isEmpty() &&
                camerasToPush.isEmpty() && prefsToPush == null
            ) {
                return@execute
            }
            main.post {
                if (isOnline()) updateState(SyncState.SYNCING) else updateState(SyncState.OFFLINE)
                commitPushes(
                    fs = fs,
                    uid = account.uid,
                    places = placesToPush,
                    recents = recentsToPush,
                    cameras = camerasToPush,
                    preferences = prefsToPush,
                ) { ok, err ->
                    if (ok) {
                        // Advance synced stamps ONLY after Firestore commits the batch.
                        pushedPlaces.putAll(pendingPlaceStamps)
                        pushedRecents.putAll(pendingRecentStamps)
                        pushedCameras.putAll(pendingCameraStamps)
                        if (pendingPrefsUpdatedAt != null && pendingPrefsUpdatedAt > pushedPrefsUpdatedAt) {
                            pushedPrefsUpdatedAt = pendingPrefsUpdatedAt
                        }
                        if (isOnline()) markSynced() else updateState(SyncState.OFFLINE)
                    } else if (!isOnline()) {
                        updateState(SyncState.OFFLINE)
                    } else {
                        updateState(SyncState.ERROR, err)
                    }
                }
            }
        }
    }

    private fun readLocalSnapshot(
        savedPlaces: SavedPlacesStore,
        cameraStore: CameraStore,
        mapsPrefs: MapsPrefs,
    ): CloudSyncEngine.LocalSnapshot = CloudSyncEngine.LocalSnapshot(
        home = savedPlaces.home,
        work = savedPlaces.work,
        favorites = savedPlaces.getFavorites(),
        recents = savedPlaces.getRecents(),
        placeTombstones = savedPlaces.getPlaceTombstones(),
        recentTombstones = savedPlaces.getRecentTombstones(),
        customCameras = cameraStore.getCustomCameras(),
        cameraTombstones = cameraStore.getCameraTombstones(),
        preferences = mapsPrefs.readSyncedPreferences(),
    )

    private fun applyPlanLocally(
        plan: CloudSyncEngine.MergePlan,
        savedPlaces: SavedPlacesStore,
        cameraStore: CameraStore,
        mapsPrefs: MapsPrefs,
    ) {
        if (plan.placesChangedLocally) {
            savedPlaces.applySyncedState(
                home = plan.home,
                work = plan.work,
                favorites = plan.favorites,
                recents = plan.recents,
                placeTombstones = plan.placeTombstones,
                recentTombstones = plan.recentTombstones,
            )
        }
        if (plan.camerasChangedLocally) {
            cameraStore.applySyncedCustomCameras(
                cameras = plan.customCameras,
                tombstones = plan.cameraTombstones,
            )
        }
        if (plan.preferencesChangedLocally && plan.preferences != null) {
            mapsPrefs.applySyncedPreferences(plan.preferences)
        }
    }

    private fun recordAllCurrentStamps(
        savedPlaces: SavedPlacesStore,
        cameraStore: CameraStore,
        mapsPrefs: MapsPrefs,
    ) {
        savedPlaces.home?.let {
            pushedPlaces[CloudSyncEngine.DOC_HOME] = SyncedStamp(CloudSyncEngine.effectivePlaceUpdatedAt(it).coerceAtLeast(1L), false)
        }
        savedPlaces.work?.let {
            pushedPlaces[CloudSyncEngine.DOC_WORK] = SyncedStamp(CloudSyncEngine.effectivePlaceUpdatedAt(it).coerceAtLeast(1L), false)
        }
        savedPlaces.getFavorites().forEach { fav ->
            pushedPlaces[CloudSyncEngine.favoriteDocId(fav)] = SyncedStamp(CloudSyncEngine.effectivePlaceUpdatedAt(fav).coerceAtLeast(1L), false)
        }
        savedPlaces.getPlaceTombstones().forEach { (id, ts) ->
            pushedPlaces.putIfAbsent(id, SyncedStamp(ts, true))
        }
        savedPlaces.getRecents().forEach { rec ->
            if (rec.id != "parked_car") {
                pushedRecents[CloudSyncEngine.recentDocId(rec)] = SyncedStamp(CloudSyncEngine.effectivePlaceUpdatedAt(rec).coerceAtLeast(1L), false)
            }
        }
        savedPlaces.getRecentTombstones().forEach { (id, ts) ->
            pushedRecents.putIfAbsent(id, SyncedStamp(ts, true))
        }
        cameraStore.getCustomCameras().forEach { cam ->
            pushedCameras[CloudSyncEngine.cameraDocId(cam)] = SyncedStamp(CloudSyncEngine.effectiveCameraUpdatedAt(cam).coerceAtLeast(1L), false)
        }
        cameraStore.getCameraTombstones().forEach { (id, ts) ->
            pushedCameras.putIfAbsent(id, SyncedStamp(ts, true))
        }
        pushedPrefsUpdatedAt = mapsPrefs.preferencesUpdatedAt
    }

    private fun commitPushes(
        fs: FirebaseFirestore,
        uid: String,
        places: List<Pair<String, Map<String, Any?>>>,
        recents: List<Pair<String, Map<String, Any?>>>,
        cameras: List<Pair<String, Map<String, Any?>>>,
        preferences: Map<String, Any?>?,
        done: (ok: Boolean, errorMessage: String?) -> Unit,
    ) {
        val userDoc = fs.collection(CloudSyncEngine.COLLECTION_USERS).document(uid)
        val ops = buildList {
            places.forEach { (id, map) -> add(userDoc.collection(CloudSyncEngine.COLLECTION_PLACES).document(id) to map) }
            recents.forEach { (id, map) -> add(userDoc.collection(CloudSyncEngine.COLLECTION_RECENTS).document(id) to map) }
            cameras.forEach { (id, map) -> add(userDoc.collection(CloudSyncEngine.COLLECTION_CAMERAS).document(id) to map) }
            if (preferences != null) {
                add(
                    userDoc.collection(CloudSyncEngine.COLLECTION_PREFERENCES)
                        .document(CloudSyncEngine.DOC_MAP_PREFERENCES) to preferences
                )
            }
        }
        if (ops.isEmpty()) {
            done(true, null)
            return
        }
        val chunks = ops.chunked(MAX_BATCH_OPS)
        val futures = chunks.map { chunk ->
            val batch = fs.batch()
            for ((ref, data) in chunk) {
                batch.set(ref, data, SetOptions.merge())
            }
            batch.commit()
        }
        Tasks.whenAllComplete(futures).addOnCompleteListener {
            val firstError = futures.firstOrNull { !it.isSuccessful }?.exception
            if (firstError == null) {
                done(true, null)
            } else {
                Log.w(TAG, "Batch push failed", firstError)
                done(false, firstError.localizedMessage)
            }
        }
    }

    private fun markSynced() {
        prefs.edit().putLong(KEY_LAST_SYNC_AT, System.currentTimeMillis()).apply()
        updateState(SyncState.SYNCED, null)
    }

    private fun normalizeFirestoreMap(raw: Map<String, Any?>): Map<String, Any?> {
        if (raw.isEmpty()) return raw
        val out = HashMap<String, Any?>(raw.size)
        for ((k, v) in raw) {
            out[k] = when (v) {
                is Timestamp -> v.toDate().time
                else -> v
            }
        }
        return out
    }
}
