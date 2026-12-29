package com.sahl.maps.car

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Minimal read-only Instrument Cluster screen for Android Auto (`isCluster = true`).
 *
 * Shows only essential maneuver guidance, destination ETA, or crisp ARRIVED / Free-Drive states
 * without interactive ActionStrips, alert popups, or pan/search controls that violate cluster
 * display guidelines. Refreshes are throttled to at least [REFRESH_THROTTLE_MS] ms.
 */
class CarClusterScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var collectScope: CoroutineScope? = null
    private var lastKey: CarTemplateDeduplicator.Key? = null
    private var lastInvalidateElapsedMs: Long = 0L
    private var pendingInvalidateRunnable: Runnable? = null
    private var pendingKey: CarTemplateDeduplicator.Key? = null

    private fun safeInvalidate() {
        val run = {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                runCatching { invalidate() }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            run()
        } else {
            mainHandler.post(run)
        }
    }

    private fun cancelPendingRefresh() {
        pendingInvalidateRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingInvalidateRunnable = null
        pendingKey = null
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                collectScope?.cancel()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectScope = scope
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        val key = CarTemplateDeduplicator.keyFor(st)
                        if (key == lastKey) return@collectLatest
                        val prevKey = lastKey
                        val nowElapsed = SystemClock.elapsedRealtime()
                        val elapsed = nowElapsed - lastInvalidateElapsedMs
                        val urgent = isUrgentClusterChange(prevKey, key)
                        if (urgent || elapsed >= REFRESH_THROTTLE_MS) {
                            cancelPendingRefresh()
                            lastKey = key
                            lastInvalidateElapsedMs = nowElapsed
                            safeInvalidate()
                        } else {
                            pendingKey = key
                            if (pendingInvalidateRunnable == null) {
                                val delayMs = (REFRESH_THROTTLE_MS - elapsed).coerceIn(50L, REFRESH_THROTTLE_MS)
                                val r = Runnable {
                                    pendingInvalidateRunnable = null
                                    val pKey = pendingKey
                                    pendingKey = null
                                    if (pKey != null) {
                                        lastKey = pKey
                                        lastInvalidateElapsedMs = SystemClock.elapsedRealtime()
                                        safeInvalidate()
                                    }
                                }
                                pendingInvalidateRunnable = r
                                mainHandler.postDelayed(r, delayMs)
                            }
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                cancelPendingRefresh()
                collectScope?.cancel()
                collectScope = null
            }

            override fun onDestroy(owner: LifecycleOwner) {
                cancelPendingRefresh()
                collectScope?.cancel()
                collectScope = null
            }
        })
    }

    override fun onGetTemplate(): Template {
        val st: NavState = app.navEngine.state.value
        val builder = NavigationTemplate.Builder()
            .setBackgroundColor(CarIconCache.EMERALD_BG)
            .setActionStrip(ActionStrip.Builder().addAction(Action.APP_ICON).build())
        when {
            st.mode == NavMode.NAVIGATING && (st.route != null || st.isRerouting || st.isCalculatingRoute) -> {
                val fallbackTitle = st.currentStep?.street?.takeIf { it.isNotBlank() }
                    ?: carContext.getString(R.string.car_navigate_title)
                builder.setNavigationInfo(
                    CarNavigationScreen.buildRoutingInfo(st, fallbackTitle, carContext)
                )
                if (st.route != null) {
                    builder.setDestinationTravelEstimate(CarNavModelMapper.buildDestinationEstimate(st))
                }
            }
            st.mode == NavMode.ARRIVED -> {
                val destName = st.tripSummary?.destinationName?.takeIf { it.isNotBlank() }
                    ?: st.route?.destination?.name?.takeIf { it.isNotBlank() }
                val msg = MessageInfo.Builder(carContext.getString(R.string.car_cluster_arrived))
                    .apply {
                        if (!destName.isNullOrBlank()) setText(destName)
                        setImage(CarIconCache.get(carContext, R.drawable.ic_maneuver_arrive))
                    }
                    .build()
                builder.setNavigationInfo(msg)
            }
            st.mode == NavMode.EXPLORE -> {
                val msg = MessageInfo.Builder(carContext.getString(R.string.car_cluster_free_drive))
                    .setImage(CarIconCache.get(carContext, R.drawable.ic_nav_arrow))
                    .build()
                builder.setNavigationInfo(msg)
            }
        }
        return builder.build()
    }

    companion object {
        internal fun isUrgentClusterChange(
            prevKey: CarTemplateDeduplicator.Key?,
            nextKey: CarTemplateDeduplicator.Key
        ): Boolean = prevKey == null ||
            nextKey.mode != prevKey.mode ||
            nextKey.routeId != prevKey.routeId ||
            nextKey.stepIndex != prevKey.stepIndex ||
            nextKey.isRerouting != prevKey.isRerouting
        private const val REFRESH_THROTTLE_MS = 1_000L
    }
}
