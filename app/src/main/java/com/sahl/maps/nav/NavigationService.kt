package com.sahl.maps.nav

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.ui.Formatters
import com.sahl.maps.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class NavigationService : Service(), LocationListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var locationManager: LocationManager? = null
    private var lastGpsFixMs: Long = 0L
    private val gpsThrottle = GpsThrottle()

    private fun canTrackLocation(): Boolean {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return false
        val lm = getSystemService(LocationManager::class.java) ?: return false
        return runCatching {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
    }

    private fun buildErrorNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_small)
            .setColor(EMERALD)
            .setContentTitle(getString(R.string.notif_loc_error_title))
            .setContentText(getString(R.string.notif_loc_error_text))
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        if (!canTrackLocation()) {
            // startForegroundService() requires startForeground(); show a dismissible error
            // notification, then immediately detach it and stop so nothing stays stuck/silent.
            startForeground(NOTIF_ID, buildErrorNotification())
            stopForeground(STOP_FOREGROUND_DETACH)
            stopSelf()
            return
        }
        startForeground(
            NOTIF_ID,
            buildNotification(getString(R.string.notif_nav_title), "", ManeuverKind.STRAIGHT, muted = false)
        )
        startLocationUpdates(gpsThrottle.current)

        val engine = (application as SahlMapsApp).navEngine
        scope.launch {
            engine.state.collectLatest { st ->
                val step = st.currentStep
                val stepText = Formatters.formatStepInstruction(this@NavigationService, step)
                    .ifBlank { getString(R.string.notif_nav_title) }
                val distText = if (st.distanceToNextStepMeters > 0) {
                    "${Formatters.formatDistance(this@NavigationService, st.distanceToNextStepMeters)} · $stepText"
                } else stepText
                val eta = Formatters.formatDuration(this@NavigationService, st.remainingTimeSeconds)
                val sub = st.route?.destination?.name?.let { "$it · $eta" }.orEmpty()
                val nm = getSystemService(NotificationManager::class.java)
                nm.notify(NOTIF_ID, buildNotification(distText, sub, step?.maneuver, muted = st.voiceMuted))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = (application as SahlMapsApp).navEngine
        when (intent?.action) {
            ACTION_STOP, ACTION_END_NAV -> {
                engine.stopNavigation()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                engine.toggleVoiceMute()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        locationManager?.removeUpdates(this)
        scope.cancel()
        super.onDestroy()
    }

    private fun startLocationUpdates(profile: GpsThrottle.Profile) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return

        val lm = getSystemService(LocationManager::class.java) ?: return
        locationManager = lm
        lm.removeUpdates(this)
        // Single clean GPS_PROVIDER source during active navigation (no NETWORK_PROVIDER jumps)
        runCatching {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, profile.minTimeMs, profile.minDistanceM, this
                )
            } else if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, profile.minTimeMs, profile.minDistanceM, this
                )
            }
        }
    }

    override fun onProviderEnabled(provider: String) {
        startLocationUpdates(gpsThrottle.current)
    }

    override fun onProviderDisabled(provider: String) {
        startLocationUpdates(gpsThrottle.current)
    }

    override fun onLocationChanged(location: Location) {
        val now = System.currentTimeMillis()
        val isGps = LocationManager.GPS_PROVIDER == location.provider
        val accuracy = if (location.hasAccuracy()) location.accuracy else 15f

        if (!GpsFilter.shouldAccept(isGps, accuracy, now, lastGpsFixMs)) {
            return
        }
        if (isGps) {
            lastGpsFixMs = now
        }

        // Relax GPS polling when stationary (> 15 s under 5 km/h); restore when moving again.
        val speedKmh = if (location.hasSpeed()) location.speed * 3.6f else 0f
        gpsThrottle.onSpeedSample(speedKmh, now)?.let { startLocationUpdates(it) }

        val engine = (application as SahlMapsApp).navEngine
        engine.onLocationUpdate(
            point = GeoPoint(location.latitude, location.longitude),
            bearingDeg = if (location.hasBearing()) location.bearing else 0f,
            speedMps = if (location.hasSpeed()) location.speed else 0f,
            accuracyMeters = accuracy
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_nav),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(
        title: String,
        text: String,
        maneuver: ManeuverKind?,
        muted: Boolean
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val muteIntent = PendingIntent.getService(
            this, 1,
            Intent(this, NavigationService::class.java).setAction(ACTION_TOGGLE_MUTE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val endIntent = PendingIntent.getService(
            this, 2,
            Intent(this, NavigationService::class.java).setAction(ACTION_END_NAV),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val muteLabel = getString(if (muted) R.string.notif_unmute else R.string.notif_mute)
        val muteIcon = if (muted) R.drawable.ic_voice_off else R.drawable.ic_voice

        val cardViews = RemoteViews(packageName, R.layout.notif_sahl_nav).apply {
            setImageViewResource(R.id.notifManeuverIcon, Formatters.maneuverIconRes(maneuver))
            setTextViewText(R.id.notifTitle, title)
            setTextViewText(R.id.notifSubtitle, text)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_small)
            .setColor(GOLD)
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(cardViews)
            .setCustomBigContentView(cardViews)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(muteIcon, muteLabel, muteIntent)
            .addAction(R.drawable.ic_close, getString(R.string.end_navigation), endIntent)
            .build()
    }

    companion object {
        private const val GOLD = 0xFFF5C84C.toInt()
        private const val EMERALD = 0xFF0B5D4B.toInt()
        private const val CHANNEL_ID = "sahl_maps_nav"
        private const val NOTIF_ID = 4201
        private const val ACTION_STOP = "com.sahl.maps.STOP_NAV"
        private const val ACTION_TOGGLE_MUTE = "com.sahl.maps.TOGGLE_MUTE"
        private const val ACTION_END_NAV = "com.sahl.maps.END_NAV"

        fun start(context: Context) {
            val intent = Intent(context, NavigationService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NavigationService::class.java))
        }
    }
}
