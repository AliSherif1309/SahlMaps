package com.sahl.maps.car

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.ui.Formatters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Driving-safe upcoming turn-by-turn steps list for Android Auto.
 * Stays live while driving with throttled template refreshes (~1500 ms).
 */
class CarTurnsListScreen(
    carContext: CarContext,
    private val app: SahlMapsApp
) : Screen(carContext) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var collectScope: CoroutineScope? = null
    private var lastSig: String = ""
    private var lastInvalidateMs: Long = 0L
    private var pendingInvalidateRunnable: Runnable? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                collectScope?.cancel()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
                collectScope = scope
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        val distBucket = st.distanceToNextStepMeters / 50
                        val sig = "${st.routeId}|${st.currentStepIndex}|$distBucket|${st.mode}"
                        if (sig == lastSig) return@collectLatest
                        val now = SystemClock.elapsedRealtime()
                        val elapsed = now - lastInvalidateMs
                        val urgent = lastSig.isEmpty() || !sig.startsWith("${st.routeId}|${st.currentStepIndex}|")
                        lastSig = sig
                        if (urgent || elapsed >= REFRESH_THROTTLE_MS) {
                            cancelPendingRefresh()
                            lastInvalidateMs = now
                            CarPlaceRowFormatter.safeInvalidate(this@CarTurnsListScreen)
                        } else if (pendingInvalidateRunnable == null) {
                            val r = Runnable {
                                pendingInvalidateRunnable = null
                                lastInvalidateMs = SystemClock.elapsedRealtime()
                                CarPlaceRowFormatter.safeInvalidate(this@CarTurnsListScreen)
                            }
                            pendingInvalidateRunnable = r
                            mainHandler.postDelayed(r, (REFRESH_THROTTLE_MS - elapsed).coerceIn(50L, REFRESH_THROTTLE_MS))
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

    private fun cancelPendingRefresh() {
        pendingInvalidateRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingInvalidateRunnable = null
    }

    companion object {
        private const val REFRESH_THROTTLE_MS = 1_500L
    }

    override fun onGetTemplate(): Template {
        val st = app.navEngine.state.value
        val route = st.route
        val maxItems = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6).coerceIn(1, 6)

        val listBuilder = ItemList.Builder()
            .setNoItemsMessage(carContext.getString(R.string.car_no_turns))

        val steps = route?.steps.orEmpty()
        val startIdx = st.currentStepIndex.coerceIn(0, steps.size)
        val remainingSteps = if (startIdx < steps.size) steps.subList(startIdx, steps.size) else emptyList()
        val baseOffset = steps.getOrNull(startIdx)?.routeOffsetMeters ?: 0

        remainingSteps.take(maxItems).forEachIndexed { idx, step ->
            val title = Formatters.formatStepInstruction(carContext, step)
                .ifBlank { carContext.getString(R.string.car_navigate_title) }
            val distM = if (idx == 0) {
                st.distanceToNextStepMeters
            } else {
                (step.routeOffsetMeters - baseOffset + st.distanceToNextStepMeters).coerceAtLeast(0)
            }
            val sub = SpannableStringBuilder(" ")
            sub.setSpan(
                DistanceSpan.create(CarNavModelMapper.toCarDistance(distM)),
                0,
                1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            if (step.street.isNotBlank()) {
                sub.append(" · ").append(step.street)
            }
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(title)
                    .addText(sub)
                    .setImage(CarIconCache.get(carContext, Formatters.maneuverIconRes(step.maneuver)))
                    .build()
            )
        }

        return ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.turns_list_action))
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}
