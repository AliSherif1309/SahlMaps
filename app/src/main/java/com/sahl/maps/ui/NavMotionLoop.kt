package com.sahl.maps.ui

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.data.VehicleTurntableCatalog
import com.sahl.maps.nav.FreeDriveCameraPolicy
import com.sahl.maps.nav.GeoMath

/**
 * VSync-locked Choreographer loop driving continuous velocity-integrated along-route spline glide
 * (on the same 2-pass Chaikin-smoothed polyline rendered on the map), exponential 1 Hz GPS error
 * convergence (`tau = 0.40s`), continuous C1 tangent bearing, GPU route-trim progress, cinematic
 * camera swoops, unified Android Auto free-drive follow, and true 0 FPS stationary sleep.
 */
class ChoreographerNavLoop(
    minFrameIntervalMs: Long = NavFrameThrottlePolicy.PHONE_MIN_FRAME_INTERVAL_MS,
    private val cameraTargetProvider: com.sahl.maps.nav.NavCameraTargetProvider? = null,
    private val enableScreenOffFallback: Boolean = false,
    private val onFrame: (FrameState) -> Unit
) : Choreographer.FrameCallback {

    @Volatile
    private var baseMinFrameIntervalMs: Long = minFrameIntervalMs.coerceAtLeast(NavFrameThrottlePolicy.PHONE_ACTIVE_MOTION_INTERVAL_MS)

    val currentBaseMinFrameIntervalMs: Long
        get() = baseMinFrameIntervalMs

    fun setBaseMinFrameIntervalMs(intervalMs: Long) {
        baseMinFrameIntervalMs = intervalMs.coerceAtLeast(NavFrameThrottlePolicy.PHONE_ACTIVE_MOTION_INTERVAL_MS)
    }

    internal interface FrameScheduler {
        fun postFrameCallback(callback: Choreographer.FrameCallback)
        fun postFrameCallbackDelayed(callback: Choreographer.FrameCallback, delayMs: Long) {
            postFrameCallback(callback)
        }
        fun removeFrameCallback(callback: Choreographer.FrameCallback)
    }

    private object DefaultChoreographerScheduler : FrameScheduler {
        override fun postFrameCallback(callback: Choreographer.FrameCallback) {
            Choreographer.getInstance().postFrameCallback(callback)
        }

        override fun postFrameCallbackDelayed(callback: Choreographer.FrameCallback, delayMs: Long) {
            Choreographer.getInstance().postFrameCallbackDelayed(callback, delayMs)
        }

        override fun removeFrameCallback(callback: Choreographer.FrameCallback) {
            Choreographer.getInstance().removeFrameCallback(callback)
        }
    }

    @Volatile
    internal var frameScheduler: FrameScheduler = DefaultChoreographerScheduler

    @Volatile
    private var hostActive: Boolean = true

    val isHostActive: Boolean
        get() = hostActive

    val isRunning: Boolean
        get() = running

    fun setHostActive(active: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            hostActive = active
            if (!active) {
                mainHandler.post { cancel() }
            }
            return
        }
        hostActive = active
        if (!active) {
            cancel()
        }
    }

    data class FrameState(
        val puckPoint: GeoPoint,
        val puckBearing: Float,
        val puckAccuracy: Float,
        val cameraTarget: GeoPoint,
        val cameraBearing: Float,
        val cameraZoom: Double,
        val cameraPitch: Double,
        val isActiveNav: Boolean,
        val hintSegmentIndex: Int,
        val haloPulseScale: Float = 1f,
        val alongRouteMeters: Double = Double.NaN,
        val isFreeDriveFollow: Boolean = false,
        val relativeYawDeg: Float = 0f
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private var running = false
    private var lastFrameNanos = 0L
    private var lastDispatchedFrameNanos = 0L
    private val screenOffFallbackRunnable = Runnable {
        if (enableScreenOffFallback && running && hostActive) {
            frameScheduler.removeFrameCallback(this)
            doFrame(System.nanoTime())
        }
    }
    private var lastDispatchedPoint: GeoPoint? = null
    private var lastDispatchedBearing = Float.NaN

    private var targetPoint: GeoPoint? = null
    private var targetBearing = 0f
    private var targetAccuracy = 15f

    private var hasArcGlide = false
    private var currentAlongM = Double.NaN
    private var anchorFixAlongM = Double.NaN
    private var anchorFixMonoNanos = UNINITIALIZED_NANOS
    private var anchorFixRealtimeNanos = UNINITIALIZED_NANOS
    private var fixStartMonoNanos = UNINITIALIZED_NANOS
    private var fixStartRealtimeNanos = UNINITIALIZED_NANOS

    private var currentPuckPoint: GeoPoint? = null
    private var currentPuckBearing = 0f
    private var lastMovingHeadingDeg = Float.NaN
    private var currentPuckAccuracy = 15f

    private var speedKmh = 0f
    private var smoothedSpeedMps = 0f
    private var isStationarySleep = true
    private var lastFixSpeedMps = 0f
    private var prevFixSpeedMps: Float? = null
    private var routePoints: List<GeoPoint> = emptyList()
    private var cachedSmoothedPoints: List<GeoPoint> = emptyList()
    private var cachedOrigToSmoothed: IntArray = IntArray(0)
    private var cachedGeom: com.sahl.maps.nav.PrecomputedRouteGeometry? = null
    private var cachedRouteRef: List<GeoPoint>? = null
    private var cachedRouteGeomSig: String? = null
    private var wasSnappedOnRoute: Boolean = false
    private var hintSegmentIndex = 0
    private var isActiveNav = false
    private var isFreeDriveFollow = false
    private var distanceToNextStepMeters = Int.MAX_VALUE
    private var upcomingManeuver: ManeuverKind? = null

    private var cameraInitialized = false
    private var cameraBearing = 0f
    private var cameraZoom = 17.6
    private var cameraPitch = 52.0
    private var cameraTargetLat = Double.NaN
    private var cameraTargetLon = Double.NaN
    private var smoothedLookAheadM = 0.0

    private var swoopFromPose: MapRouteRenderer.CameraPose? = null
    private var swoopStartMonoNanos = UNINITIALIZED_NANOS
    private var swoopStartRealtimeNanos = UNINITIALIZED_NANOS
    private var swoopDurationNanos = MapRouteRenderer.DEFAULT_SWOOP_DURATION_MS * 1_000_000L
    private var turnBoostUntilMonoNanos = UNINITIALIZED_NANOS
    private var turnBoostUntilRealtimeNanos = UNINITIALIZED_NANOS
    private var lastMotionBearingDeltaDeg = 0f
    private var lastMotionDtSec = 1f / 60f

    internal val isSwoopActive: Boolean
        get() = swoopFromPose != null

    internal val isLoopRunning: Boolean
        get() = running

    internal val hasActiveTarget: Boolean
        get() = currentPuckPoint != null && targetPoint != null

    fun cancelCameraSwoop() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { cancelCameraSwoop() }
            return
        }
        swoopFromPose = null
        swoopStartMonoNanos = UNINITIALIZED_NANOS
        swoopStartRealtimeNanos = UNINITIALIZED_NANOS
    }

    private fun mappedSmoothedHint(rawHint: Int): Int {
        val geom = cachedGeom ?: return rawHint.coerceAtLeast(0)
        val maxSeg = (geom.points.size - 2).coerceAtLeast(0)
        if (cachedOrigToSmoothed.isEmpty()) return rawHint.coerceIn(0, maxSeg)
        val clampedRaw = rawHint.coerceIn(0, cachedOrigToSmoothed.lastIndex)
        return cachedOrigToSmoothed[clampedRaw].coerceIn(0, maxSeg)
    }

    fun onLocationFix(
        target: GeoPoint,
        targetBearing: Float,
        targetAccuracy: Float = 15f,
        speedKmh: Float = 0f,
        routePoints: List<GeoPoint>? = null,
        hintSegmentIndex: Int = 0,
        isActiveNav: Boolean = false,
        distanceToNextStepMeters: Int = Int.MAX_VALUE,
        upcomingManeuver: ManeuverKind? = null,
        speedMps: Float = -1f,
        fixElapsedNanos: Long = 0L,
        isFreeDriveFollow: Boolean = false
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                onLocationFix(
                    target,
                    targetBearing,
                    targetAccuracy,
                    speedKmh,
                    routePoints,
                    hintSegmentIndex,
                    isActiveNav,
                    distanceToNextStepMeters,
                    upcomingManeuver,
                    speedMps,
                    fixElapsedNanos,
                    isFreeDriveFollow
                )
            }
            return
        }
        if (!target.lat.isFinite() || !target.lon.isFinite()) return
        if (!hostActive) return

        val safeBearing = if (targetBearing.isFinite()) ((targetBearing % 360f) + 360f) % 360f else currentPuckBearing
        val safeAcc = if (targetAccuracy.isFinite()) targetAccuracy else currentPuckAccuracy
        val safeSpeedKmh = if (speedKmh.isFinite()) speedKmh.coerceAtLeast(0f) else 0f
        if (safeSpeedKmh >= 3f && targetBearing.isFinite()) {
            lastMovingHeadingDeg = safeBearing
        }
        val incomingSpeedMps = if (speedMps.isFinite() && speedMps >= 0f) {
            speedMps
        } else {
            safeSpeedKmh / 3.6f
        }

        val prevIsActiveNav = this.isActiveNav
        val prevIsFreeDrive = this.isFreeDriveFollow
        this.speedKmh = maxOf(safeSpeedKmh, incomingSpeedMps * 3.6f)
        val incomingRoute = routePoints.orEmpty()
        if (incomingRoute !== cachedRouteRef) {
            val newGeomSig = routeGeometrySignature(incomingRoute)
            cachedRouteRef = incomingRoute
            if (incomingRoute.size >= 2 && newGeomSig == cachedRouteGeomSig && cachedGeom != null) {
                // Background traffic/faster-route refresh on the same active polyline:
                // preserve cachedGeom and active spline glide with zero visual jump!
            } else {
                cachedRouteGeomSig = newGeomSig
                if (incomingRoute.size >= 2) {
                    val smoothed = MapRouteRenderer.smoothRouteCorners(incomingRoute)
                    cachedSmoothedPoints = smoothed.points
                    cachedOrigToSmoothed = smoothed.originalToSmoothedIndex
                    cachedGeom = GeoMath.precomputeRoute(smoothed.points)
                } else {
                    cachedSmoothedPoints = emptyList()
                    cachedOrigToSmoothed = IntArray(0)
                    cachedGeom = null
                }
                hasArcGlide = false
                currentAlongM = Double.NaN
                anchorFixAlongM = Double.NaN
            }
        }
        this.routePoints = incomingRoute
        this.hintSegmentIndex = hintSegmentIndex
        this.isActiveNav = isActiveNav
        this.isFreeDriveFollow = isFreeDriveFollow && !isActiveNav
        this.distanceToNextStepMeters = distanceToNextStepMeters
        this.upcomingManeuver = upcomingManeuver
        if (!isActiveNav) {
            wasSnappedOnRoute = false
            hasArcGlide = false
            currentAlongM = Double.NaN
            anchorFixAlongM = Double.NaN
        }

        // Preserve current velocity-integrated glide when a background state refresh
        // (e.g. checkFasterRouteIfDue / traffic / alert update) re-emits the exact same target fix.
        if (currentPuckPoint != null && isDuplicateFixTarget(
                currentTarget = targetPoint,
                incomingTarget = target,
                currentTargetBearing = this.targetBearing,
                incomingBearing = safeBearing,
                wasActiveNav = prevIsActiveNav,
                incomingActiveNav = isActiveNav
            ) && prevIsFreeDrive == this.isFreeDriveFollow
        ) {
            return
        }

        val nowRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        val nowMonoNanos = System.nanoTime()
        val fixAgeNs = if (fixElapsedNanos > 0L) {
            val ageNs = nowRealtimeNanos - fixElapsedNanos
            if (ageNs in 0L..MAX_FIX_AGE_COMP_NS) ageNs else 0L
        } else {
            0L
        }

        prevFixSpeedMps = if (currentPuckPoint != null) lastFixSpeedMps else null
        lastFixSpeedMps = incomingSpeedMps
        smoothedSpeedMps = when {
            incomingSpeedMps < NavFrameThrottlePolicy.STATIONARY_ENTER_SPEED_MPS -> incomingSpeedMps
            currentPuckPoint == null || isStationarySleep -> incomingSpeedMps
            else -> smoothedSpeedMps * 0.45f + incomingSpeedMps * 0.55f
        }
        isStationarySleep = NavFrameThrottlePolicy.isStationaryWithHysteresis(smoothedSpeedMps, isStationarySleep)

        val prev = currentPuckPoint
        if (prev == null) {
            val geom = cachedGeom
            var initPt = target
            var initBearing = safeBearing
            if (isActiveNav && geom != null && cachedSmoothedPoints.size >= 2) {
                val initSnap = GeoMath.snapToPolylineBearingAware(
                    point = target,
                    geom = geom,
                    hintSegmentIndex = mappedSmoothedHint(hintSegmentIndex),
                    bearingDeg = safeBearing,
                    hasValidBearing = this.speedKmh >= 3f
                )
                val aligned = GeoMath.isSnapAligned(
                    snap = initSnap,
                    polyline = cachedSmoothedPoints,
                    actualBearingDeg = safeBearing,
                    hasValidBearing = this.speedKmh >= 3f,
                    wasSnapped = true
                )
                if (aligned) {
                    wasSnappedOnRoute = true
                    hasArcGlide = true
                    currentAlongM = initSnap.distanceAlongRouteMeters
                    anchorFixAlongM = initSnap.distanceAlongRouteMeters
                    initPt = initSnap.snappedPoint
                    MapRouteRenderer.sampleSplineTangentBearing(geom, currentAlongM)?.let { initBearing = it }
                }
            }

            currentPuckPoint = initPt
            currentPuckBearing = initBearing
            currentPuckAccuracy = safeAcc
            targetPoint = target
            this.targetBearing = safeBearing
            this.targetAccuracy = safeAcc
            anchorFixMonoNanos = nowMonoNanos - fixAgeNs
            anchorFixRealtimeNanos = nowRealtimeNanos - fixAgeNs
            fixStartMonoNanos = nowMonoNanos
            fixStartRealtimeNanos = nowRealtimeNanos

            val (z, p) = if (this.isFreeDriveFollow) {
                val prof = FreeDriveCameraPolicy.cameraForSpeed(this.speedKmh)
                prof.zoom to prof.tilt
            } else {
                MapRouteRenderer.navAdaptiveCamera(this.speedKmh)
            }
            cameraBearing = initBearing
            cameraZoom = z
            cameraPitch = p
            cameraInitialized = true

            val lookAheadM = if (isActiveNav) (18.0 + this.speedKmh * 0.35).coerceIn(18.0, 56.0) else 0.0
            smoothedLookAheadM = lookAheadM
            val camTarget = if (lookAheadM > 0.0) {
                GeoMath.projectPoint(initPt, initBearing.toDouble(), lookAheadM)
            } else initPt
            cameraTargetLat = camTarget.lat
            cameraTargetLon = camTarget.lon
            val initialPose = swoopFromPose?.let { from ->
                val elapsedNs = computeClockSafeElapsedNanos(
                    frameTimeNanos = nowMonoNanos,
                    nowMonoNanos = nowMonoNanos,
                    nowRealtimeNanos = nowRealtimeNanos,
                    startMonoNanos = swoopStartMonoNanos,
                    startRealtimeNanos = swoopStartRealtimeNanos
                )
                val t = (elapsedNs.toDouble() / swoopDurationNanos.toDouble()).coerceIn(0.0, 1.0)
                MapRouteRenderer.interpolateCameraSwoop(
                    from = from,
                    to = MapRouteRenderer.CameraPose(camTarget, cameraBearing, cameraZoom, cameraPitch),
                    progress = t
                )
            }
            lastDispatchedPoint = initPt
            lastDispatchedBearing = initBearing
            val resolvedCamBearing = initialPose?.bearing ?: cameraBearing
            onFrame(
                FrameState(
                    puckPoint = initPt,
                    puckBearing = initBearing,
                    puckAccuracy = safeAcc,
                    cameraTarget = initialPose?.target ?: camTarget,
                    cameraBearing = resolvedCamBearing,
                    cameraZoom = initialPose?.zoom ?: cameraZoom,
                    cameraPitch = initialPose?.pitch ?: cameraPitch,
                    isActiveNav = isActiveNav,
                    hintSegmentIndex = hintSegmentIndex,
                    alongRouteMeters = if (hasArcGlide) currentAlongM else Double.NaN,
                    isFreeDriveFollow = this.isFreeDriveFollow,
                    relativeYawDeg = VehicleTurntableCatalog.computeRelativeYawDeg(resolvedCamBearing, initBearing)
                )
            )
            val movingNow = !isStationarySleep
            if (movingNow || swoopFromPose != null) startLoopIfNeeded()
            return
        }

        val bearingDelta = GeoMath.shortestAngleDelta(currentPuckBearing, safeBearing)
        if (kotlin.math.abs(bearingDelta) >= NavFrameThrottlePolicy.TURN_BOOST_BEARING_DELTA_DEG) {
            val holdNs = NavFrameThrottlePolicy.TURN_BOOST_HOLDOVER_MS * 1_000_000L
            turnBoostUntilMonoNanos = nowMonoNanos + holdNs
            turnBoostUntilRealtimeNanos = nowRealtimeNanos + holdNs
            lastMotionBearingDeltaDeg = bearingDelta
        }

        targetPoint = target
        this.targetBearing = safeBearing
        this.targetAccuracy = safeAcc
        anchorFixMonoNanos = nowMonoNanos - fixAgeNs
        anchorFixRealtimeNanos = nowRealtimeNanos - fixAgeNs
        fixStartMonoNanos = nowMonoNanos
        fixStartRealtimeNanos = nowRealtimeNanos

        // Snap incoming GPS anchor onto the SAME smoothed polyline used for rendering.
        val geom = cachedGeom
        val inRoundaboutApproach = upcomingManeuver == ManeuverKind.ROUNDABOUT && distanceToNextStepMeters in 0..65
        val inUTurnApproach = upcomingManeuver == ManeuverKind.UTURN && distanceToNextStepMeters in 0..70
        val useHeldUTurnHeading = inUTurnApproach && wasSnappedOnRoute && this.speedKmh < 3f && lastMovingHeadingDeg.isFinite()
        val snapBearingDeg = if (useHeldUTurnHeading) lastMovingHeadingDeg else safeBearing
        val hasValidBrng = this.speedKmh >= 3f || useHeldUTurnHeading
        val maxForwardWindow = when {
            inUTurnApproach -> 55.0
            inRoundaboutApproach -> 70.0
            else -> 260.0
        }
        if (isActiveNav && geom != null && cachedSmoothedPoints.size >= 2) {
            val mappedHint = mappedSmoothedHint(hintSegmentIndex)
            val targetSnap = GeoMath.snapToPolylineBearingAware(
                point = target,
                geom = geom,
                hintSegmentIndex = mappedHint,
                bearingDeg = snapBearingDeg,
                hasValidBearing = hasValidBrng,
                maxForwardWindowMeters = maxForwardWindow
            )
            val targetAligned = (inRoundaboutApproach && targetSnap.distanceOffRouteMeters <= 50.0) ||
                GeoMath.isSnapAligned(
                    snap = targetSnap,
                    polyline = cachedSmoothedPoints,
                    actualBearingDeg = snapBearingDeg,
                    hasValidBearing = hasValidBrng,
                    wasSnapped = wasSnappedOnRoute
                )
            wasSnappedOnRoute = targetAligned
            if (targetAligned) {
                if (!hasArcGlide || !currentAlongM.isFinite()) {
                    val prevSnap = GeoMath.snapToPolylineBearingAware(
                        point = prev,
                        geom = geom,
                        hintSegmentIndex = mappedHint,
                        bearingDeg = currentPuckBearing,
                        hasValidBearing = hasValidBrng,
                        maxForwardWindowMeters = maxForwardWindow
                    )
                    currentAlongM = prevSnap.distanceAlongRouteMeters
                }
                anchorFixAlongM = targetSnap.distanceAlongRouteMeters
                hasArcGlide = true
            } else {
                hasArcGlide = false
                currentAlongM = Double.NaN
                anchorFixAlongM = Double.NaN
            }
        } else {
            hasArcGlide = false
            currentAlongM = Double.NaN
            anchorFixAlongM = Double.NaN
        }

        if (!cameraInitialized) {
            val (z, p) = if (this.isFreeDriveFollow) {
                val prof = FreeDriveCameraPolicy.cameraForSpeed(this.speedKmh)
                prof.zoom to prof.tilt
            } else {
                MapRouteRenderer.navAdaptiveCamera(this.speedKmh)
            }
            cameraBearing = safeBearing
            cameraZoom = z
            cameraPitch = p
            cameraInitialized = true
        }
        if (enableScreenOffFallback && running && lastDispatchedFrameNanos > 0L) {
            val elapsedSinceLastMs = (nowMonoNanos - lastDispatchedFrameNanos) / 1_000_000L
            if (elapsedSinceLastMs > 300L) {
                mainHandler.removeCallbacks(screenOffFallbackRunnable)
                frameScheduler.removeFrameCallback(this)
                doFrame(nowMonoNanos)
                return
            }
        }
        startLoopIfNeeded()
    }

    /**
     * Begins a cinematic cubic ease-out camera swoop from the live map camera pose into the
     * active driving camera target (tracking any moving vehicle seamlessly during the swoop).
     *
     * Records BOTH `CLOCK_MONOTONIC` (`System.nanoTime()`) and `CLOCK_BOOTTIME`
     * (`SystemClock.elapsedRealtimeNanos()`) start anchors so `doFrame(frameTimeNanos)` never
     * freezes at `t = 0.0` on Android devices whose deep-sleep offset separates those clocks.
     * When [resetLiveCameraTarget] is true (e.g. Recenter / Start Navigation), snaps internal
     * target zoom/pitch/bearing immediately to the crisp driving pose so the swoop lands
     * directly on the vehicle without trailing lag.
     */
    fun startCameraSwoopFrom(
        currentTarget: GeoPoint,
        currentBearing: Float,
        currentZoom: Double,
        currentPitch: Double,
        durationMs: Long = MapRouteRenderer.DEFAULT_SWOOP_DURATION_MS,
        resetLiveCameraTarget: Boolean = false
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post {
                startCameraSwoopFrom(
                    currentTarget,
                    currentBearing,
                    currentZoom,
                    currentPitch,
                    durationMs,
                    resetLiveCameraTarget
                )
            }
            return
        }
        if (!currentTarget.lat.isFinite() || !currentTarget.lon.isFinite() ||
            !currentBearing.isFinite() || !currentZoom.isFinite() || !currentPitch.isFinite()
        ) return

        val normBearing = ((currentBearing % 360f) + 360f) % 360f
        swoopFromPose = MapRouteRenderer.CameraPose(
            target = currentTarget,
            bearing = normBearing,
            zoom = currentZoom,
            pitch = currentPitch
        )
        swoopStartMonoNanos = System.nanoTime()
        swoopStartRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        swoopDurationNanos = durationMs.coerceIn(200L, 1500L) * 1_000_000L

        if (resetLiveCameraTarget) {
            val desiredBearing = if (currentPuckBearing.isFinite()) currentPuckBearing else targetBearing
            if (desiredBearing.isFinite()) {
                cameraBearing = ((desiredBearing % 360f) + 360f) % 360f
            }
            if (isActiveNav) {
                val provided = cameraTargetProvider?.target(
                    speedKmh = speedKmh,
                    distanceToNextStepMeters = distanceToNextStepMeters,
                    upcomingManeuver = upcomingManeuver
                )
                val (targetZ, targetP) = if (provided != null) {
                    provided.zoom to provided.pitch
                } else {
                    MapRouteRenderer.navAdaptiveCamera(
                        speedKmh = speedKmh,
                        distanceToNextStepMeters = distanceToNextStepMeters,
                        upcomingManeuver = upcomingManeuver
                    )
                }
                cameraZoom = targetZ
                cameraPitch = targetP
                smoothedLookAheadM = provided?.lookAheadMeters
                    ?: (18.0 + speedKmh * 0.35).coerceIn(18.0, 56.0)
            } else if (isFreeDriveFollow) {
                val prof = FreeDriveCameraPolicy.cameraForSpeed(speedKmh)
                cameraZoom = prof.zoom
                cameraPitch = prof.tilt
                smoothedLookAheadM = 0.0
            }
        }
        cameraInitialized = true
        // Reset last dispatched timestamp so frame 1 of the swoop renders immediately, even when
        // waking from 0 FPS stationary sleep.
        lastDispatchedFrameNanos = 0L
        lastFrameNanos = 0L
        if (hostActive) {
            startLoopIfNeeded()
        }
    }

    fun updateBearingImmediate(bearing: Float) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { updateBearingImmediate(bearing) }
            return
        }
        if (!bearing.isFinite()) return
        if (!hostActive) return
        if (isActiveNav && wasSnappedOnRoute) return
        val pt = currentPuckPoint ?: return
        if (running) return
        val norm = ((bearing % 360f) + 360f) % 360f
        if (kotlin.math.abs(GeoMath.shortestAngleDelta(currentPuckBearing, norm)) < 0.5f) return
        currentPuckBearing = norm
        targetBearing = norm
        lastDispatchedBearing = norm
        val camTarget = if (isActiveNav && smoothedLookAheadM > 0.0) {
            GeoMath.projectPoint(pt, cameraBearing.toDouble(), smoothedLookAheadM)
        } else {
            pt
        }
        onFrame(
            FrameState(
                puckPoint = pt,
                puckBearing = norm,
                puckAccuracy = currentPuckAccuracy,
                cameraTarget = camTarget,
                cameraBearing = cameraBearing,
                cameraZoom = cameraZoom,
                cameraPitch = cameraPitch,
                isActiveNav = isActiveNav,
                hintSegmentIndex = hintSegmentIndex,
                alongRouteMeters = if (hasArcGlide) currentAlongM else Double.NaN,
                isFreeDriveFollow = isFreeDriveFollow,
                relativeYawDeg = VehicleTurntableCatalog.computeRelativeYawDeg(cameraBearing, norm)
            )
        )
    }

    fun snapCameraTo(point: GeoPoint, bearing: Float, zoom: Double, pitch: Double) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { snapCameraTo(point, bearing, zoom, pitch) }
            return
        }
        if (!hostActive) return
        swoopFromPose = null
        if (bearing.isFinite()) cameraBearing = ((bearing % 360f) + 360f) % 360f
        if (zoom.isFinite()) cameraZoom = zoom
        if (pitch.isFinite()) cameraPitch = pitch
        cameraInitialized = true
        val puckPt = currentPuckPoint ?: point
        val lookAheadM = if (isActiveNav) (18.0 + speedKmh * 0.35).coerceIn(18.0, 56.0) else 0.0
        smoothedLookAheadM = lookAheadM
        val camTarget = if (lookAheadM > 0.0) {
            GeoMath.projectPoint(puckPt, cameraBearing.toDouble(), lookAheadM)
        } else puckPt
        cameraTargetLat = camTarget.lat
        cameraTargetLon = camTarget.lon
        onFrame(
            FrameState(
                puckPoint = puckPt,
                puckBearing = currentPuckBearing,
                puckAccuracy = currentPuckAccuracy,
                cameraTarget = camTarget,
                cameraBearing = cameraBearing,
                cameraZoom = cameraZoom,
                cameraPitch = cameraPitch,
                isActiveNav = isActiveNav,
                hintSegmentIndex = hintSegmentIndex,
                alongRouteMeters = if (hasArcGlide) currentAlongM else Double.NaN,
                isFreeDriveFollow = isFreeDriveFollow,
                relativeYawDeg = VehicleTurntableCatalog.computeRelativeYawDeg(cameraBearing, currentPuckBearing)
            )
        )
    }

    private fun scheduleNextFrame(effectiveIntervalMs: Long, delayMs: Long = 0L) {
        if (delayMs >= 8L) {
            frameScheduler.postFrameCallbackDelayed(this, delayMs)
        } else {
            frameScheduler.postFrameCallback(this)
        }
        if (enableScreenOffFallback && running && hostActive) {
            mainHandler.removeCallbacks(screenOffFallbackRunnable)
            val fallbackDelayMs = (effectiveIntervalMs + 80L).coerceIn(96L, 220L)
            mainHandler.postDelayed(screenOffFallbackRunnable, fallbackDelayMs)
        }
    }

    private fun startLoopIfNeeded() {
        if (!hostActive || running) return
        running = true
        lastFrameNanos = 0L
        scheduleNextFrame(baseMinFrameIntervalMs)
    }

    override fun doFrame(frameTimeNanos: Long) {
        mainHandler.removeCallbacks(screenOffFallbackRunnable)
        if (!running || !hostActive) {
            running = false
            return
        }

        val nowMonoNanos = System.nanoTime()
        val nowRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        val useRealtimeDomain = isFrameTimeInRealtimeDomain(frameTimeNanos, nowMonoNanos, nowRealtimeNanos)
        val activeTurnBoostUntil = if (useRealtimeDomain) turnBoostUntilRealtimeNanos else turnBoostUntilMonoNanos
        val activeFixStartNanos = if (useRealtimeDomain) fixStartRealtimeNanos else fixStartMonoNanos
        val activeAnchorFixNanos = if (useRealtimeDomain) anchorFixRealtimeNanos else anchorFixMonoNanos

        val swoopFrom = swoopFromPose
        val swoopActive = swoopFrom != null
        val inTurnBoostWindow = activeTurnBoostUntil != UNINITIALIZED_NANOS &&
            frameTimeNanos <= activeTurnBoostUntil &&
            (activeTurnBoostUntil - frameTimeNanos) <= NavFrameThrottlePolicy.TURN_BOOST_HOLDOVER_MS * 2_000_000L
        val effectiveIntervalMs = NavFrameThrottlePolicy.effectiveMinFrameIntervalMs(
            baseMinIntervalMs = baseMinFrameIntervalMs,
            isSwooping = swoopActive || inTurnBoostWindow,
            bearingDeltaDeg = lastMotionBearingDeltaDeg,
            dtSec = lastMotionDtSec,
            distanceToNextStepMeters = if (isActiveNav) distanceToNextStepMeters else Int.MAX_VALUE
        )

        // VSync-aligned nanosecond frame pacing: 60 FPS on Phone, 30/60 FPS VSync-locked on AA.
        if (lastDispatchedFrameNanos > 0L) {
            val elapsedSinceDispatchNs = frameTimeNanos - lastDispatchedFrameNanos
            if (!NavFrameThrottlePolicy.shouldDispatchFrameNanos(elapsedSinceDispatchNs, effectiveIntervalMs)) {
                val remainingMs = if (effectiveIntervalMs >= 30L) {
                    (effectiveIntervalMs - elapsedSinceDispatchNs / 1_000_000L - 8L).coerceAtLeast(0L)
                } else 0L
                scheduleNextFrame(effectiveIntervalMs, remainingMs)
                return
            }
        }

        // Strict frameTimeNanos delta (never mixes CLOCK_BOOTTIME and CLOCK_MONOTONIC).
        val dtSec = when {
            lastFrameNanos > 0L && frameTimeNanos > lastFrameNanos ->
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0).coerceIn(0.001, 0.1).toFloat()
            activeFixStartNanos != UNINITIALIZED_NANOS && frameTimeNanos > activeFixStartNanos ->
                ((frameTimeNanos - activeFixStartNanos) / 1_000_000_000.0).coerceIn(0.001, 0.1).toFloat()
            else -> (effectiveIntervalMs / 1000f).coerceIn(0.008f, 0.05f)
        }
        lastFrameNanos = frameTimeNanos

        val tp = targetPoint
        val curPt = currentPuckPoint
        if (tp == null || curPt == null) {
            running = false
            return
        }

        isStationarySleep = NavFrameThrottlePolicy.isStationaryWithHysteresis(smoothedSpeedMps, isStationarySleep)
        val isMoving = !isStationarySleep
        val elapsedSinceFixSec = if (activeAnchorFixNanos != UNINITIALIZED_NANOS && frameTimeNanos >= activeAnchorFixNanos) {
            ((frameTimeNanos - activeAnchorFixNanos) / 1_000_000_000.0).coerceIn(0.0, MAX_PREDICTION_HORIZON_SEC)
        } else 0.0

        val brakingFactor = computeBrakingFactor(lastFixSpeedMps, prevFixSpeedMps)
        val effectiveVelMps = if (isMoving) smoothedSpeedMps.toDouble() * brakingFactor else 0.0
        val maxLeadBeforeTurnM = computeTurnOvershootCeilingMeters(
            isActiveNav = isActiveNav,
            upcomingManeuver = upcomingManeuver,
            distanceToNextStepMeters = distanceToNextStepMeters
        )
        val allowedLeadM = minOf(
            (effectiveVelMps * elapsedSinceFixSec).coerceIn(0.0, MAX_PREDICTION_LEAD_M),
            maxLeadBeforeTurnM
        )
        val convAlpha = 1.0 - kotlin.math.exp(-dtSec.toDouble() / ERROR_CONVERGENCE_TAU_SEC)

        var splineTangentBearing: Float? = null
        val geom = cachedGeom
        val puckPt: GeoPoint
        val positionSettled: Boolean

        if (isActiveNav && hasArcGlide && geom != null && cachedSmoothedPoints.size >= 2 &&
            currentAlongM.isFinite() && anchorFixAlongM.isFinite()
        ) {
            val totalLen = geom.totalLengthMeters
            val splineAllowedLeadM = computeSplineAllowedLeadMeters(
                isActiveNav = isActiveNav,
                hasArcGlide = true,
                upcomingManeuver = upcomingManeuver,
                distanceToNextStepMeters = distanceToNextStepMeters,
                effectiveVelMps = effectiveVelMps,
                elapsedSinceFixSec = elapsedSinceFixSec
            )
            val splineCeilingM = if (splineAllowedLeadM > maxLeadBeforeTurnM) {
                MAX_PREDICTION_LEAD_M
            } else {
                minOf(MAX_PREDICTION_LEAD_M, maxLeadBeforeTurnM)
            }
            val predictedTargetAlongM = (anchorFixAlongM + splineAllowedLeadM).coerceIn(0.0, totalLen)
            val maxCeilingAlongM = minOf(totalLen, anchorFixAlongM + splineCeilingM)
            val posErrorM = predictedTargetAlongM - currentAlongM

            currentAlongM = when {
                !isMoving -> {
                    val diff = anchorFixAlongM - currentAlongM
                    if (kotlin.math.abs(diff) <= SETTLED_POSITION_EPSILON_M) anchorFixAlongM
                    else currentAlongM + diff * convAlpha
                }
                kotlin.math.abs(posErrorM) > HARD_TELEPORT_SNAP_M -> predictedTargetAlongM
                posErrorM < 0.0 && posErrorM > -BACKWARD_CRAWL_HOLD_M -> {
                    // Slightly ahead of the arriving 1 Hz fix: ease forward proportionally
                    // (0.72..0.96) so GPS catch-up feels linear with zero accordion brake-pulse.
                    val easeFactor = computeOvershootEaseFactor(posErrorM)
                    (currentAlongM + effectiveVelMps * dtSec * easeFactor).coerceAtMost(maxCeilingAlongM)
                }
                else -> {
                    val velStep = if (currentAlongM < maxCeilingAlongM) effectiveVelMps * dtSec else 0.0
                    val afterVel = currentAlongM + velStep
                    val residualErr = predictedTargetAlongM - afterVel
                    (afterVel + residualErr * convAlpha).coerceIn(0.0, maxCeilingAlongM)
                }
            }

            val sampled = GeoMath.pointAtDistanceAlongRoute(geom, currentAlongM)
            if (sampled != null) {
                puckPt = sampled.first
                splineTangentBearing = MapRouteRenderer.sampleSplineTangentBearing(geom, currentAlongM)
                    ?: geom.segmentBearings.getOrNull(sampled.second)?.takeIf { it.isFinite() }
            } else {
                puckPt = tp
            }
            positionSettled = !isMoving && kotlin.math.abs(anchorFixAlongM - currentAlongM) <= SETTLED_POSITION_EPSILON_M
        } else {
            val predictedTarget = if (isMoving && allowedLeadM > 0.0) {
                GeoMath.projectPoint(tp, targetBearing.toDouble(), allowedLeadM)
            } else {
                tp
            }
            val distToTarget = GeoMath.distanceMeters(curPt, predictedTarget)
            var nextPt = when {
                distToTarget > HARD_TELEPORT_SNAP_M -> predictedTarget
                !isMoving && distToTarget <= SETTLED_POSITION_EPSILON_M -> tp
                isMoving -> {
                    val stepped = GeoMath.projectPoint(curPt, targetBearing.toDouble(), effectiveVelMps * dtSec)
                    GeoPoint(
                        lat = stepped.lat + (predictedTarget.lat - stepped.lat) * convAlpha,
                        lon = stepped.lon + (predictedTarget.lon - stepped.lon) * convAlpha
                    )
                }
                else -> GeoPoint(
                    lat = curPt.lat + (tp.lat - curPt.lat) * convAlpha,
                    lon = curPt.lon + (tp.lon - curPt.lon) * convAlpha
                )
            }
            if (isActiveNav && geom != null && cachedSmoothedPoints.size >= 2) {
                val snap = GeoMath.snapToPolylineBearingAware(
                    point = nextPt,
                    geom = geom,
                    hintSegmentIndex = mappedSmoothedHint(hintSegmentIndex),
                    bearingDeg = targetBearing,
                    hasValidBearing = speedKmh >= 3f
                )
                if (GeoMath.isSnapAligned(
                        snap = snap,
                        polyline = cachedSmoothedPoints,
                        actualBearingDeg = targetBearing,
                        hasValidBearing = speedKmh >= 3f,
                        wasSnapped = wasSnappedOnRoute
                    )
                ) {
                    wasSnappedOnRoute = true
                    hasArcGlide = true
                    currentAlongM = snap.distanceAlongRouteMeters
                    anchorFixAlongM = snap.distanceAlongRouteMeters
                    nextPt = snap.snappedPoint
                    splineTangentBearing = MapRouteRenderer.sampleSplineTangentBearing(geom, currentAlongM)
                } else {
                    wasSnappedOnRoute = false
                }
            }
            puckPt = nextPt
            positionSettled = !isMoving && GeoMath.distanceMeters(puckPt, tp) <= SETTLED_POSITION_EPSILON_M
        }

        val targetPuckB = MapRouteRenderer.resolveNavigationPuckBearing(
            rawBearing = targetBearing,
            snappedSegmentBearing = splineTangentBearing,
            isActiveNav = isActiveNav
        )
        val puckB = if (currentPuckBearing.isFinite()) {
            val rawDiff = kotlin.math.abs(GeoMath.shortestAngleDelta(currentPuckBearing, targetPuckB))
            // Responsive vehicle steering (tau = 0.08s in active nav / U-turns) decoupled from the
            // trailing chase camera (tau = 0.38s) so 3D turn-in yaw separation opens organically.
            val tau = when {
                isActiveNav || rawDiff > 120f -> MapRouteRenderer.VEHICLE_3D_BEARING_SMOOTH_TAU_SEC
                else -> MapRouteRenderer.PUCK_BEARING_SMOOTH_TAU_SEC
            }
            MapRouteRenderer.smoothPuckBearing(currentPuckBearing, targetPuckB, dtSec, tauSec = tau)
        } else {
            targetPuckB
        }
        val puckAcc = currentPuckAccuracy + (targetAccuracy - currentPuckAccuracy) * convAlpha.toFloat()

        // Track heading angular delta for adaptive AA turn FPS boost.
        val frameHeadingDelta = GeoMath.shortestAngleDelta(currentPuckBearing, puckB)
        lastMotionBearingDeltaDeg = frameHeadingDelta
        lastMotionDtSec = dtSec
        if (kotlin.math.abs(frameHeadingDelta) / dtSec >= NavFrameThrottlePolicy.TURN_BOOST_BEARING_RATE_DEG_PER_SEC ||
            kotlin.math.abs(GeoMath.shortestAngleDelta(puckB, targetPuckB)) >= NavFrameThrottlePolicy.TURN_BOOST_BEARING_DELTA_DEG
        ) {
            val holdNs = NavFrameThrottlePolicy.TURN_BOOST_HOLDOVER_MS * 1_000_000L
            if (useRealtimeDomain) {
                turnBoostUntilRealtimeNanos = frameTimeNanos + holdNs
            } else {
                turnBoostUntilMonoNanos = frameTimeNanos + holdNs
            }
        }

        // True 0 FPS stationary sleep when stopped, settled, and not swooping.
        val interpFrac = if (positionSettled) 1f else 0f
        val prevPt = lastDispatchedPoint
        val prevB = lastDispatchedBearing
        if (!swoopActive && !isMoving && positionSettled && prevPt != null && prevB.isFinite()) {
            val movedM = GeoMath.distanceMeters(prevPt, puckPt)
            val headingDelta = kotlin.math.abs(GeoMath.shortestAngleDelta(prevB, puckB))
            val puckBearingDone = kotlin.math.abs(GeoMath.shortestAngleDelta(puckB, targetPuckB)) < 0.5f
            if (puckBearingDone && NavFrameThrottlePolicy.shouldSkipStationaryRedraw(speedKmh, interpFrac, movedM, headingDelta)) {
                running = false
                return
            }
        }

        currentPuckPoint = puckPt
        currentPuckBearing = puckB
        currentPuckAccuracy = puckAcc
        lastDispatchedFrameNanos = frameTimeNanos
        lastDispatchedPoint = puckPt
        lastDispatchedBearing = puckB

        val desiredCamTarget = if (isActiveNav) {
            val useRoutePredictiveBearing = wasSnappedOnRoute && hasArcGlide
            val targetCamBearing = resolveTargetCameraBearing(
                useRoutePredictiveBearing = useRoutePredictiveBearing,
                puckBearing = puckB,
                puckPoint = puckPt,
                routePoints = if (cachedSmoothedPoints.size >= 2) cachedSmoothedPoints else routePoints,
                hintSegmentIndex = mappedSmoothedHint(hintSegmentIndex),
                speedKmh = speedKmh,
                distanceToNextStepMeters = distanceToNextStepMeters,
                hasSplineTangent = splineTangentBearing != null,
                upcomingManeuver = upcomingManeuver
            )
            val prevCamBearing = cameraBearing
            cameraBearing = MapRouteRenderer.smoothBearingCircular(
                currentDeg = cameraBearing,
                targetDeg = targetCamBearing,
                dtSec = dtSec,
                tauSec = MapRouteRenderer.CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC
            )
            val camTurnDelta = kotlin.math.abs(GeoMath.shortestAngleDelta(prevCamBearing, cameraBearing))
            if (camTurnDelta / dtSec >= NavFrameThrottlePolicy.TURN_BOOST_BEARING_RATE_DEG_PER_SEC) {
                val holdNs = NavFrameThrottlePolicy.TURN_BOOST_HOLDOVER_MS * 1_000_000L
                if (useRealtimeDomain) {
                    turnBoostUntilRealtimeNanos = frameTimeNanos + holdNs
                } else {
                    turnBoostUntilMonoNanos = frameTimeNanos + holdNs
                }
            }

            val providedTarget = cameraTargetProvider?.target(
                speedKmh = speedKmh,
                distanceToNextStepMeters = distanceToNextStepMeters,
                upcomingManeuver = upcomingManeuver
            )
            val (targetZ, targetP) = if (providedTarget != null) {
                providedTarget.zoom to providedTarget.pitch
            } else {
                MapRouteRenderer.navAdaptiveCamera(
                    speedKmh = speedKmh,
                    distanceToNextStepMeters = distanceToNextStepMeters,
                    upcomingManeuver = upcomingManeuver
                )
            }
            val pitchTau = providedTarget?.pitchTauSec?.coerceAtLeast(0.05) ?: 0.55
            val camAlpha = 1.0 - kotlin.math.exp(-dtSec.toDouble() / pitchTau)
            cameraZoom = MapRouteRenderer.smoothZoomWithHysteresis(
                currentZoom = cameraZoom,
                targetZoom = targetZ,
                dtSec = dtSec,
                deadband = providedTarget?.zoomDeadband ?: MapRouteRenderer.AUTO_ZOOM_DEADBAND,
                tauSec = providedTarget?.zoomTauSec ?: 0.65
            )
            cameraPitch += (targetP - cameraPitch) * camAlpha

            val isTurnApproach = upcomingManeuver != null &&
                upcomingManeuver != ManeuverKind.STRAIGHT &&
                upcomingManeuver != ManeuverKind.DEPART &&
                distanceToNextStepMeters in 1..260
            val turnTighten = if (isTurnApproach) {
                (1.0 - distanceToNextStepMeters / 260.0).coerceIn(0.0, 1.0) * 0.35
            } else 0.0
            val targetLookAheadM = providedTarget?.lookAheadMeters
                ?: (((18.0 + speedKmh * 0.35).coerceIn(18.0, 56.0)) * (1.0 - turnTighten))
            smoothedLookAheadM = if (smoothedLookAheadM > 0.0) {
                MapRouteRenderer.smoothScalar(smoothedLookAheadM, targetLookAheadM, dtSec, tauSec = 0.45f)
            } else targetLookAheadM

            // Smooth camera target with fast exponential damping (tau = 0.14s) so on/off-route
            // snap transitions never produce a sudden lateral camera pop.
            val projectedTarget = GeoMath.projectPoint(puckPt, cameraBearing.toDouble(), smoothedLookAheadM)
            val dampedTarget = if (cameraTargetLat.isFinite() && cameraTargetLon.isFinite()) {
                val prevCamPt = GeoPoint(cameraTargetLat, cameraTargetLon)
                val jumpM = GeoMath.distanceMeters(prevCamPt, projectedTarget)
                if (jumpM > CAMERA_TARGET_TELEPORT_M) {
                    projectedTarget
                } else {
                    val camPosAlpha = 1.0 - kotlin.math.exp(-dtSec.toDouble() / CAMERA_TARGET_SMOOTH_TAU_SEC)
                    GeoPoint(
                        lat = cameraTargetLat + (projectedTarget.lat - cameraTargetLat) * camPosAlpha,
                        lon = cameraTargetLon + (projectedTarget.lon - cameraTargetLon) * camPosAlpha
                    )
                }
            } else {
                projectedTarget
            }
            cameraTargetLat = dampedTarget.lat
            cameraTargetLon = dampedTarget.lon
            dampedTarget
        } else if (isFreeDriveFollow) {
            // Unified smooth Android Auto free-drive camera following inside ChoreographerNavLoop
            // (eliminates competing animateCamera(450) calls on every 1 Hz fix).
            val profile = FreeDriveCameraPolicy.cameraForSpeed(speedKmh)
            cameraBearing = MapRouteRenderer.smoothBearingCircular(
                currentDeg = cameraBearing,
                targetDeg = puckB,
                dtSec = dtSec,
                tauSec = MapRouteRenderer.CAMERA_CHASE_BEARING_SMOOTH_TAU_SEC
            )
            cameraZoom = MapRouteRenderer.smoothZoomWithHysteresis(
                currentZoom = cameraZoom,
                targetZoom = profile.zoom,
                dtSec = dtSec,
                deadband = MapRouteRenderer.AUTO_ZOOM_DEADBAND,
                tauSec = 0.75
            )
            cameraPitch = MapRouteRenderer.smoothScalar(cameraPitch, profile.tilt, dtSec, tauSec = 0.60f)
            cameraTargetLat = puckPt.lat
            cameraTargetLon = puckPt.lon
            puckPt
        } else {
            puckPt
        }

        // Apply active cinematic camera swoop (e.g. Preview -> Navigating or Recenter) while
        // continuously tracking the live moving driving pose, timed strictly via frameTimeNanos.
        val outTarget: GeoPoint
        val outBearing: Float
        val outZoom: Double
        val outPitch: Double
        var stillSwooping = false
        if (swoopFrom != null && (isActiveNav || isFreeDriveFollow)) {
            val activeSwoopStart = if (useRealtimeDomain) swoopStartRealtimeNanos else swoopStartMonoNanos
            // Guard against synthetic test clocks or any unexpected clock skew: re-latch to frameTimeNanos
            // if the start anchor is in the future or unreasonably far (> 60s) from frameTimeNanos.
            val skewNs = if (activeSwoopStart == UNINITIALIZED_NANOS) Long.MAX_VALUE
            else kotlin.math.abs(frameTimeNanos - activeSwoopStart)
            val resolvedSwoopStart = if (activeSwoopStart == UNINITIALIZED_NANOS ||
                frameTimeNanos < activeSwoopStart ||
                skewNs > CLOCK_DOMAIN_MAX_SKEW_NS
            ) {
                if (useRealtimeDomain) swoopStartRealtimeNanos = frameTimeNanos
                else swoopStartMonoNanos = frameTimeNanos
                frameTimeNanos
            } else {
                activeSwoopStart
            }
            val swoopElapsedNs = (frameTimeNanos - resolvedSwoopStart).coerceAtLeast(0L)
            val swoopT = (swoopElapsedNs.toDouble() / swoopDurationNanos.toDouble()).coerceIn(0.0, 1.0)
            val livePose = MapRouteRenderer.CameraPose(
                target = desiredCamTarget,
                bearing = cameraBearing,
                zoom = cameraZoom,
                pitch = cameraPitch
            )
            val blended = MapRouteRenderer.interpolateCameraSwoop(swoopFrom, livePose, swoopT)
            outTarget = blended.target
            outBearing = blended.bearing
            outZoom = blended.zoom
            outPitch = blended.pitch
            if (swoopT >= 1.0) {
                swoopFromPose = null
                swoopStartMonoNanos = UNINITIALIZED_NANOS
                swoopStartRealtimeNanos = UNINITIALIZED_NANOS
                cameraTargetLat = livePose.target.lat
                cameraTargetLon = livePose.target.lon
            } else {
                stillSwooping = true
            }
        } else {
            if (!isActiveNav && !isFreeDriveFollow) {
                swoopFromPose = null
                swoopStartMonoNanos = UNINITIALIZED_NANOS
                swoopStartRealtimeNanos = UNINITIALIZED_NANOS
            }
            outTarget = desiredCamTarget
            outBearing = cameraBearing
            outZoom = cameraZoom
            outPitch = cameraPitch
        }

        // Keep halo steady during active driving to avoid pointless per-frame GeoJSON churn
        // (map GPU wakes only for real puck/camera motion).
        val pulseScale = if (isActiveNav || isMoving) 1f else {
            1f + 0.06f * kotlin.math.sin((frameTimeNanos / 1_000_000_000.0) * 2.4).toFloat()
        }
        val relYawDeg = VehicleTurntableCatalog.computeRelativeYawDeg(outBearing, puckB)

        onFrame(
            FrameState(
                puckPoint = puckPt,
                puckBearing = puckB,
                puckAccuracy = puckAcc,
                cameraTarget = outTarget,
                cameraBearing = outBearing,
                cameraZoom = outZoom,
                cameraPitch = outPitch,
                isActiveNav = isActiveNav,
                hintSegmentIndex = hintSegmentIndex,
                haloPulseScale = pulseScale,
                alongRouteMeters = if (hasArcGlide) currentAlongM else Double.NaN,
                isFreeDriveFollow = isFreeDriveFollow,
                relativeYawDeg = relYawDeg
            )
        )

        // True 0 FPS stationary idle when stopped & settled (zero red-light GPU/battery drain).
        val puckBearingSettled = kotlin.math.abs(GeoMath.shortestAngleDelta(puckB, targetPuckB)) < 0.5f
        val camBearingSettled = (!isFreeDriveFollow && !isActiveNav) ||
            kotlin.math.abs(GeoMath.shortestAngleDelta(cameraBearing, puckB)) < 0.5f
        val keepRunning = !positionSettled ||
            stillSwooping ||
            isMoving ||
            !puckBearingSettled ||
            !camBearingSettled
        if (keepRunning && hostActive) {
            val delayMs = if (effectiveIntervalMs >= 30L) (effectiveIntervalMs - 8L).coerceAtLeast(0L) else 0L
            scheduleNextFrame(effectiveIntervalMs, delayMs)
        } else {
            running = false
            mainHandler.removeCallbacks(screenOffFallbackRunnable)
        }
    }

    fun cancel() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { cancel() }
            return
        }
        running = false
        lastFrameNanos = 0L
        lastDispatchedFrameNanos = 0L
        lastDispatchedPoint = null
        lastDispatchedBearing = Float.NaN
        hasArcGlide = false
        currentAlongM = Double.NaN
        anchorFixAlongM = Double.NaN
        anchorFixMonoNanos = UNINITIALIZED_NANOS
        anchorFixRealtimeNanos = UNINITIALIZED_NANOS
        fixStartMonoNanos = UNINITIALIZED_NANOS
        fixStartRealtimeNanos = UNINITIALIZED_NANOS
        wasSnappedOnRoute = false
        swoopFromPose = null
        swoopStartMonoNanos = UNINITIALIZED_NANOS
        swoopStartRealtimeNanos = UNINITIALIZED_NANOS
        turnBoostUntilMonoNanos = UNINITIALIZED_NANOS
        turnBoostUntilRealtimeNanos = UNINITIALIZED_NANOS
        lastMotionBearingDeltaDeg = 0f
        cameraTargetLat = Double.NaN
        cameraTargetLon = Double.NaN
        smoothedLookAheadM = 0.0
        mainHandler.removeCallbacks(screenOffFallbackRunnable)
        frameScheduler.removeFrameCallback(this)
    }

    internal companion object {
        internal const val UNINITIALIZED_NANOS = Long.MIN_VALUE
        internal const val CLOCK_DOMAIN_MAX_SKEW_NS = 60_000_000_000L
        internal const val ERROR_CONVERGENCE_TAU_SEC = 0.40

        /**
         * Detects whether [frameTimeNanos] matches `CLOCK_BOOTTIME` (`elapsedRealtimeNanos`) or
         * `CLOCK_MONOTONIC` (`System.nanoTime()`). On real Android devices `Choreographer` passes
         * `CLOCK_MONOTONIC`, which lags `CLOCK_BOOTTIME` by total deep-sleep duration (often hours).
         * Returning the closest domain prevents cross-clock negative deltas from freezing swoops.
         */
        internal fun isFrameTimeInRealtimeDomain(
            frameTimeNanos: Long,
            nowMonoNanos: Long,
            nowRealtimeNanos: Long
        ): Boolean {
            val monoDiff = kotlin.math.abs(frameTimeNanos - nowMonoNanos)
            val realDiff = kotlin.math.abs(frameTimeNanos - nowRealtimeNanos)
            return realDiff < monoDiff
        }

        internal fun computeClockSafeElapsedNanos(
            frameTimeNanos: Long,
            nowMonoNanos: Long,
            nowRealtimeNanos: Long,
            startMonoNanos: Long,
            startRealtimeNanos: Long
        ): Long {
            val useRealtime = isFrameTimeInRealtimeDomain(frameTimeNanos, nowMonoNanos, nowRealtimeNanos)
            val startNs = if (useRealtime) startRealtimeNanos else startMonoNanos
            if (startNs == UNINITIALIZED_NANOS) return 0L
            return (frameTimeNanos - startNs).coerceAtLeast(0L)
        }
        internal const val MAX_PREDICTION_HORIZON_SEC = 1.25
        internal const val MAX_PREDICTION_LEAD_M = 30.0
        internal const val TURN_OVERSHOOT_STOP_MARGIN_M = 15.0
        internal const val SETTLED_POSITION_EPSILON_M = 0.25
        internal const val HARD_TELEPORT_SNAP_M = 120.0
        internal const val BACKWARD_CRAWL_HOLD_M = 10.0
        internal const val MAX_FIX_AGE_COMP_NS = 600_000_000L
        internal const val CAMERA_TARGET_SMOOTH_TAU_SEC = 0.09
        internal const val CAMERA_TARGET_TELEPORT_M = 40.0
        internal const val LOW_SPEED_CRAWL_MPS = 0.4f

        internal fun computeOvershootEaseFactor(posErrorM: Double): Double {
            if (!posErrorM.isFinite() || posErrorM >= 0.0) return 1.0
            val overshootFrac = (-posErrorM / BACKWARD_CRAWL_HOLD_M).coerceIn(0.0, 1.0)
            // Floor 0.72 (up from 0.55) keeps 1 Hz GPS catch-up linear without brake-pulsing.
            return (0.96 - overshootFrac * 0.24).coerceIn(0.72, 0.96)
        }

        internal fun computeBrakingFactor(currentSpeedMps: Float, prevSpeedMps: Float?): Double {
            if (prevSpeedMps == null || !prevSpeedMps.isFinite() || !currentSpeedMps.isFinite()) return 1.0
            val deltaV = currentSpeedMps - prevSpeedMps
            if (deltaV >= -1.0f) return 1.0
            val decel = (-deltaV - 1.0f).toDouble()
            return (1.0 - decel / 3.0).coerceIn(0.0, 1.0)
        }

        internal fun computeTurnOvershootCeilingMeters(
            isActiveNav: Boolean,
            upcomingManeuver: ManeuverKind?,
            distanceToNextStepMeters: Int
        ): Double {
            if (!isActiveNav) return Double.POSITIVE_INFINITY
            if ((upcomingManeuver == ManeuverKind.ROUNDABOUT && distanceToNextStepMeters in 0..65) ||
                (upcomingManeuver == ManeuverKind.UTURN && distanceToNextStepMeters in 0..70)
            ) {
                // Tightly bound velocity extrapolation inside/entering roundabouts and U-turn pockets
                // so the puck glides monotonically instead of projecting onto the opposite leg.
                return minOf(4.0, (distanceToNextStepMeters.toDouble() - 6.0).coerceAtLeast(0.0))
            }
            val isTurn = upcomingManeuver != null &&
                upcomingManeuver != ManeuverKind.STRAIGHT &&
                upcomingManeuver != ManeuverKind.DEPART
            if (!isTurn || distanceToNextStepMeters !in 1 until Int.MAX_VALUE) {
                return Double.POSITIVE_INFINITY
            }
            return (distanceToNextStepMeters.toDouble() - TURN_OVERSHOOT_STOP_MARGIN_M).coerceAtLeast(0.0)
        }

        /**
         * For on-route spline arc glide (`isActiveNav && hasArcGlide`), keeps tight roundabout
         * and U-turn ceilings intact while preventing normal LEFT/RIGHT turns inside the 15m
         * pre-turn zone from stalling at `0m` — the vehicle is already snapped onto the smoothed
         * Chaikin corner polyline and glides smoothly around it.
         */
        internal fun computeSplineAllowedLeadMeters(
            isActiveNav: Boolean,
            hasArcGlide: Boolean,
            upcomingManeuver: ManeuverKind?,
            distanceToNextStepMeters: Int,
            effectiveVelMps: Double,
            elapsedSinceFixSec: Double
        ): Double {
            val baseLeadM = (effectiveVelMps * elapsedSinceFixSec).coerceIn(0.0, MAX_PREDICTION_LEAD_M)
            val ceilingM = computeTurnOvershootCeilingMeters(
                isActiveNav = isActiveNav,
                upcomingManeuver = upcomingManeuver,
                distanceToNextStepMeters = distanceToNextStepMeters
            )
            if (!isActiveNav || !hasArcGlide) return minOf(baseLeadM, ceilingM)
            if (upcomingManeuver == ManeuverKind.ROUNDABOUT && distanceToNextStepMeters in 0..65) {
                // Keep a smooth >= 4.0m bounded arc-glide floor along the curved roundabout spline
                // so the vehicle never stalls at 0m when entering the circle.
                return minOf(baseLeadM, maxOf(ceilingM, 4.0))
            }
            if (upcomingManeuver == ManeuverKind.UTURN && distanceToNextStepMeters in 0..70) {
                return minOf(baseLeadM, ceilingM)
            }
            val isNormalTurn = upcomingManeuver != null &&
                upcomingManeuver != ManeuverKind.STRAIGHT &&
                upcomingManeuver != ManeuverKind.DEPART
            return if (isNormalTurn && distanceToNextStepMeters in 0..TURN_OVERSHOOT_STOP_MARGIN_M.toInt()) {
                baseLeadM
            } else {
                minOf(baseLeadM, ceilingM)
            }
        }

        internal fun routeGeometrySignature(points: List<GeoPoint>): String {
            if (points.isEmpty()) return ""
            val n = points.size
            val indices = intArrayOf(0, n / 4, n / 2, (3 * n) / 4, n - 1)
            val sb = StringBuilder(64).append(n)
            for (idx in indices) {
                val p = points[idx.coerceIn(0, n - 1)]
                sb.append('|')
                    .append((p.lat * 1e6).toLong())
                    .append(',')
                    .append((p.lon * 1e6).toLong())
            }
            return sb.toString()
        }

        internal fun computeStabilizedCameraBearing(
            currentPos: GeoPoint,
            puckBearing: Float,
            routePoints: List<GeoPoint>?,
            hintSegmentIndex: Int,
            lookAheadChordMeters: Double = 58.0,
            lookBackChordMeters: Double = 25.0
        ): Float = com.sahl.maps.ui.map.MapRouteGeometryMath.computeStabilizedCameraBearing(
            currentPos = currentPos,
            puckBearing = puckBearing,
            routePoints = routePoints,
            hintSegmentIndex = hintSegmentIndex,
            lookAheadChordMeters = lookAheadChordMeters,
            lookBackChordMeters = lookBackChordMeters
        )

        internal fun resolveTargetCameraBearing(
            useRoutePredictiveBearing: Boolean,
            puckBearing: Float,
            puckPoint: GeoPoint,
            routePoints: List<GeoPoint>?,
            hintSegmentIndex: Int,
            speedKmh: Float,
            distanceToNextStepMeters: Int,
            hasSplineTangent: Boolean,
            upcomingManeuver: ManeuverKind? = null
        ): Float {
            if (!useRoutePredictiveBearing || routePoints == null || routePoints.size < 2) {
                return puckBearing
            }
            if (upcomingManeuver == ManeuverKind.ROUNDABOUT && distanceToNextStepMeters in 0..80) {
                return computeStabilizedCameraBearing(
                    currentPos = puckPoint,
                    puckBearing = puckBearing,
                    routePoints = routePoints,
                    hintSegmentIndex = hintSegmentIndex
                )
            }
            if (distanceToNextStepMeters in 1..80) {
                return puckBearing
            }
            val predLookAhead = (14.0 + speedKmh * 0.12).coerceIn(14.0, 26.0)
            val predBearing = MapRouteRenderer.computePredictiveBearing(
                currentPos = puckPoint,
                fallbackBearing = puckBearing,
                routePoints = routePoints,
                hintSegmentIndex = hintSegmentIndex,
                lookAheadMeters = predLookAhead,
                distanceToNextStepMeters = distanceToNextStepMeters
            )
            return if (hasSplineTangent) {
                val blended = MapRouteRenderer.blendCurveCameraBearing(
                    puckBearing = puckBearing,
                    predictiveBearing = predBearing,
                    distanceToNextStepMeters = distanceToNextStepMeters,
                    blendWeight = MapRouteRenderer.CAMERA_CHASE_CURVE_BLEND_WEIGHT
                )
                // Also damp transient small-roundabout whiplash on intermediate straight-through
                // roundabouts along the smoothed spline when upcomingManeuver is > 80 m away.
                computeStabilizedCameraBearing(
                    currentPos = puckPoint,
                    puckBearing = blended,
                    routePoints = routePoints,
                    hintSegmentIndex = hintSegmentIndex
                )
            } else {
                // Smoothstep-taper fallback predictive bearing blend weight to 0 over 140m -> 80m
                // (capped at 0.30f) instead of a binary cliff at 80m.
                val taperT = if (distanceToNextStepMeters in 80..140) {
                    val u = ((distanceToNextStepMeters - 80) / 60.0).coerceIn(0.0, 1.0)
                    (u * u * (3.0 - 2.0 * u)).toFloat()
                } else {
                    1f
                }
                val fallbackWeight = 0.30f * taperT
                MapRouteRenderer.blendCurveCameraBearing(
                    puckBearing = puckBearing,
                    predictiveBearing = predBearing,
                    distanceToNextStepMeters = distanceToNextStepMeters,
                    blendWeight = fallbackWeight
                )
            }
        }

        internal fun isDuplicateFixTarget(
            currentTarget: GeoPoint?,
            incomingTarget: GeoPoint,
            currentTargetBearing: Float,
            incomingBearing: Float,
            wasActiveNav: Boolean,
            incomingActiveNav: Boolean
        ): Boolean {
            if (currentTarget == null || wasActiveNav != incomingActiveNav) return false
            if (GeoMath.distanceMeters(currentTarget, incomingTarget) >= 0.05) return false
            if (!currentTargetBearing.isFinite() || !incomingBearing.isFinite()) return false
            return kotlin.math.abs(GeoMath.shortestAngleDelta(currentTargetBearing, incomingBearing)) < 0.5f
        }
    }
}
