package com.sahl.maps.car

import android.graphics.Color
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.*
import androidx.car.app.navigation.model.*
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.sahl.maps.R
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.TimeZone

/**
 * Primary Android Auto screen using NavigationTemplate:
 * - Deep Emerald maneuver banner with live turn-by-turn steps
 * - Live traffic-aware ETA with color-coded remaining time
 * - Car-safe ActionStrip (max 4 actions): Search / Voice, Traffic, Recenter, Mosque / End
 */
class CarNavigationScreen(
    carContext: CarContext,
    private val app: SahlMapsApp,
    private val mapRenderer: CarMapSurfaceRenderer
) : Screen(carContext) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var currentState: NavState = app.navEngine.state.value

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                scope.launch {
                    app.navEngine.state.collectLatest { st ->
                        currentState = st
                        invalidate()
                    }
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                scope.cancel()
            }
        })
    }

    override fun onGetTemplate(): Template {
        val st = currentState
        val emeraldBg = CarColor.createCustom(Color.parseColor("#0E4D3B"), Color.parseColor("#0E4D3B"))

        val actionStripBuilder = ActionStrip.Builder()

        if (st.mode == NavMode.NAVIGATING) {
            val voiceIconRes = if (st.voiceMuted) R.drawable.ic_voice_off else R.drawable.ic_voice
            actionStripBuilder.addAction(
                Action.Builder()
                    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, voiceIconRes)).build())
                    .setOnClickListener {
                        app.navEngine.toggleVoiceMute()
                        invalidate()
                    }
                    .build()
            )
        } else {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_search_action))
                    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_search)).build())
                    .setOnClickListener {
                        screenManager.push(CarSearchScreen(carContext, app))
                    }
                    .build()
            )
        }

        // Traffic toggle
        actionStripBuilder.addAction(
            Action.Builder()
                .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_traffic)).build())
                .setOnClickListener {
                    val on = app.navEngine.toggleTraffic()
                    mapRenderer.refreshStyle()
                    CarToast.makeText(
                        carContext,
                        if (on) R.string.traffic_on else R.string.traffic_off,
                        CarToast.LENGTH_SHORT
                    ).show()
                }
                .build()
        )

        // 3rd action: Add Stop along route while navigating, or Recenter in Explore/Preview
        if (st.mode == NavMode.NAVIGATING) {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_add_stop)).build())
                    .setOnClickListener {
                        screenManager.push(CarSearchScreen(carContext, app, initialCategory = "mosque", asWaypoint = true))
                    }
                    .build()
            )
        } else {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_recenter)).build())
                    .setOnClickListener { mapRenderer.recenter() }
                    .build()
            )
        }

        // 4th action: End navigation OR Start preview OR Nearest Mosque
        when (st.mode) {
            NavMode.NAVIGATING, NavMode.ARRIVED -> {
                actionStripBuilder.addAction(
                    Action.Builder()
                        .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_close)).build())
                        .setOnClickListener { app.navEngine.stopNavigation() }
                        .build()
                )
            }
            NavMode.PREVIEW -> {
                actionStripBuilder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.start_navigation))
                        .setOnClickListener { app.navEngine.startNavigation() }
                        .build()
                )
            }
            NavMode.EXPLORE -> {
                actionStripBuilder.addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_mosque_action))
                        .setOnClickListener {
                            screenManager.push(CarSearchScreen(carContext, app, initialCategory = "mosque"))
                        }
                        .build()
                )
            }
        }

        val mapActionStrip = ActionStrip.Builder()
            .addAction(Action.PAN)
            .addAction(
                Action.Builder()
                    .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_recenter)).build())
                    .setOnClickListener { mapRenderer.recenter() }
                    .build()
            )
            .build()

        val builder = NavigationTemplate.Builder()
            .setBackgroundColor(emeraldBg)
            .setActionStrip(actionStripBuilder.build())
            .setMapActionStrip(mapActionStrip)

        if (st.mode == NavMode.NAVIGATING || st.mode == NavMode.PREVIEW) {
            builder.setNavigationInfo(buildRoutingInfo(st))
            builder.setDestinationTravelEstimate(buildTravelEstimate(st))
        }

        return builder.build()
    }

    private fun buildManeuver(kind: ManeuverKind?, exitNum: Int?): Maneuver {
        val type = toCarManeuverType(kind)
        val mb = Maneuver.Builder(type)
        if (kind == ManeuverKind.ROUNDABOUT && exitNum != null && exitNum > 0) {
            mb.setRoundaboutExitNumber(exitNum)
        }
        return mb.build()
    }

    private fun buildRoutingInfo(st: NavState): RoutingInfo {
        if (st.isRerouting) {
            return RoutingInfo.Builder().setLoading(true).build()
        }
        val step = st.currentStep
        val maneuver = buildManeuver(step?.maneuver, step?.roundaboutExitNumber)
        val carStep = Step.Builder(step?.instruction ?: carContext.getString(R.string.car_navigate_title))
            .setManeuver(maneuver)
            .apply {
                if (!step?.street.isNullOrBlank()) setRoad(step!!.street)
            }
            .build()

        val dist = toCarDistance(st.distanceToNextStepMeters)
        val infoBuilder = RoutingInfo.Builder()
            .setCurrentStep(carStep, dist)

        st.nextStep?.let { next ->
            val nextManeuver = buildManeuver(next.maneuver, next.roundaboutExitNumber)
            val nextCarStep = Step.Builder(next.instruction)
                .setManeuver(nextManeuver)
                .build()
            infoBuilder.setNextStep(nextCarStep)
        }
        return infoBuilder.build()
    }

    private fun buildTravelEstimate(st: NavState): TravelEstimate {
        val etaMs = System.currentTimeMillis() + st.remainingTimeSeconds.coerceAtLeast(0) * 1000L
        val tz = TimeZone.getDefault()
        val arrival = DateTimeWithZone.create(
            etaMs,
            tz.getOffset(etaMs) / 1000,
            tz.getDisplayName(false, TimeZone.SHORT)
        )
        val trafficColor = when {
            st.trafficDelaySeconds >= 300 -> CarColor.RED
            st.trafficDelaySeconds >= 120 -> CarColor.YELLOW
            else -> CarColor.GREEN
        }
        return TravelEstimate.Builder(toCarDistance(st.remainingDistanceMeters), arrival)
            .setRemainingTimeSeconds(st.remainingTimeSeconds.toLong().coerceAtLeast(0L))
            .setRemainingTimeColor(trafficColor)
            .build()
    }

    private fun toCarDistance(meters: Int): Distance {
        val m = meters.coerceAtLeast(0)
        return if (m < 1000) {
            Distance.create(m.toDouble(), Distance.UNIT_METERS)
        } else {
            Distance.create(m / 1000.0, Distance.UNIT_KILOMETERS_P1)
        }
    }

    private fun toCarManeuverType(kind: ManeuverKind?): Int = when (kind) {
        ManeuverKind.TURN_LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
        ManeuverKind.TURN_RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
        ManeuverKind.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
        ManeuverKind.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
        ManeuverKind.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
        ManeuverKind.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
        ManeuverKind.UTURN -> Maneuver.TYPE_U_TURN_LEFT
        ManeuverKind.ROUNDABOUT -> Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        ManeuverKind.EXIT_RIGHT -> Maneuver.TYPE_OFF_RAMP_SLIGHT_RIGHT
        ManeuverKind.EXIT_LEFT -> Maneuver.TYPE_OFF_RAMP_SLIGHT_LEFT
        ManeuverKind.ARRIVE -> Maneuver.TYPE_DESTINATION
        ManeuverKind.DEPART -> Maneuver.TYPE_DEPART
        else -> Maneuver.TYPE_STRAIGHT
    }
}
