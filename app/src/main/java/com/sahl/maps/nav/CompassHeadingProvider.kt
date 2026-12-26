package com.sahl.maps.nav

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import kotlin.math.abs

/**
 * Circular low-pass filter for compass azimuth angles in [0, 360) degrees.
 * Uses [GeoMath.shortestAngleDelta] so 359 <-> 0 wrap-around never jumps or averages across 180,
 * and applies a small deadband to suppress stationary micro-jitter.
 */
class CircularHeadingFilter(
    private val alpha: Float = 0.18f,
    private val deadbandDeg: Float = 0.75f
) {
    private var currentDeg: Float? = null

    fun reset() {
        currentDeg = null
    }

    fun current(): Float? = currentDeg

    fun update(rawDeg: Float): Float {
        val norm = normalizeDegrees(rawDeg)
        val prev = currentDeg
        if (prev == null) {
            currentDeg = norm
            return norm
        }
        val delta = GeoMath.shortestAngleDelta(prev, norm)
        if (abs(delta) < deadbandDeg) {
            return prev
        }
        val next = normalizeDegrees(prev + alpha * delta)
        currentDeg = next
        return next
    }

    companion object {
        fun normalizeDegrees(deg: Float): Float {
            if (!deg.isFinite()) return 0f
            return ((deg % 360f) + 360f) % 360f
        }
    }
}

/**
 * Hysteresis selector deciding when stationary compass heading vs. GPS course bearing drives the puck:
 * - Engages compass when speed < 3 km/h (or when compass-follow mode is explicitly active)
 * - Hands back cleanly to GPS course bearing once driving (>= 5 km/h) or during route simulation
 */
class BearingSourceSelector {
    private var usingCompass = true

    fun shouldUseCompass(
        speedKmh: Int,
        isSimulating: Boolean,
        compassFollowMode: Boolean = false
    ): Boolean {
        if (isSimulating) {
            usingCompass = false
            return false
        }
        if (speedKmh >= GPS_HANDOFF_MIN_SPEED_KMH) {
            usingCompass = false
        } else if (speedKmh < COMPASS_ENGAGE_MAX_SPEED_KMH || compassFollowMode) {
            usingCompass = true
        }
        return usingCompass
    }

    companion object {
        const val COMPASS_ENGAGE_MAX_SPEED_KMH = 3
        const val GPS_HANDOFF_MIN_SPEED_KMH = 5
    }
}

/**
 * Adjusts a raw portrait azimuth by the current [Surface] rotation so heading stays aligned
 * with the top of the screen in landscape/reverse orientations.
 */
fun adjustForDisplayRotation(azimuthDeg: Float, surfaceRotation: Int): Float {
    val offset = when (surfaceRotation) {
        Surface.ROTATION_90 -> 90f
        Surface.ROTATION_180 -> 180f
        Surface.ROTATION_270 -> 270f
        else -> 0f
    }
    return CircularHeadingFilter.normalizeDegrees(azimuthDeg + offset)
}

/**
 * Lifecycle-safe heading provider backed by [Sensor.TYPE_ROTATION_VECTOR].
 * Gracefully no-ops on devices without a rotation-vector sensor.
 * Call [start] in `onResume()` and strictly [stop] in `onPause()` for zero background drain.
 */
class CompassHeadingProvider(
    context: Context,
    private val onHeading: (Float) -> Unit
) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val rotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val filter = CircularHeadingFilter()

    private val rotMatrix = FloatArray(9)
    private val uprightMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientation = FloatArray(3)

    private var registered = false
    private var hostStarted = false
    private var drivingPaused = false
    private var lastEmitMs = 0L
    private var lastEmittedDeg = Float.NaN
    @Volatile private var declinationDeg = 0f
    @Volatile private var sensorUnreliable = false

    val isSensorRegistered: Boolean
        get() = registered

    fun updateLocation(lat: Double, lon: Double, altitudeM: Double = 0.0) {
        if (!lat.isFinite() || !lon.isFinite()) return
        runCatching {
            val field = GeomagneticField(
                lat.toFloat(),
                lon.toFloat(),
                altitudeM.toFloat(),
                System.currentTimeMillis()
            )
            declinationDeg = field.declination
        }
    }

    /**
     * Auto-disables compass/rotation-vector sensor listeners while driving (`speedMps >= 1.5f`)
     * to save battery and rely purely on GNSS bearing. Automatically re-registers when stopped
     * only if the host Activity is still active (`onResume`).
     */
    fun updateSpeedMps(speedMps: Float) {
        val shouldPause = speedMps.isFinite() && speedMps >= DRIVING_PAUSE_SPEED_MPS
        if (shouldPause == drivingPaused) return
        drivingPaused = shouldPause
        if (shouldPause) {
            unregisterInternal(resetFilter = false)
        } else if (hostStarted) {
            registerInternal()
        }
    }

    val isAvailable: Boolean
        get() = sensorManager != null && rotationSensor != null

    fun start() {
        hostStarted = true
        if (!drivingPaused) {
            registerInternal()
        }
    }

    private val displayManager = runCatching {
        appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    }.getOrNull()
    private val windowManager = runCatching {
        appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    }.getOrNull()

    fun stop() {
        hostStarted = false
        drivingPaused = false
        sensorUnreliable = false
        unregisterInternal(resetFilter = true)
    }

    private fun registerInternal() {
        val sm = sensorManager ?: return
        val sensor = rotationSensor ?: return
        if (registered) return
        registered = runCatching {
            sm.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        }.getOrDefault(false)
    }

    private fun unregisterInternal(resetFilter: Boolean) {
        if (registered) {
            runCatching { sensorManager?.unregisterListener(this) }
            registered = false
        }
        if (resetFilter) {
            filter.reset()
            lastEmitMs = 0L
            lastEmittedDeg = Float.NaN
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        if (sensorUnreliable) return
        val values = event.values ?: return
        if (values.size < 3) return
        runCatching {
            SensorManager.getRotationMatrixFromVector(rotMatrix, values)

            // Detect upright car-mount orientation (pitch > 45 deg) to prevent gimbal lock
            SensorManager.getOrientation(rotMatrix, orientation)
            val pitchDeg = Math.toDegrees(orientation[1].toDouble())
            val baseMatrix = if (abs(pitchDeg) > 45.0) {
                SensorManager.remapCoordinateSystem(
                    rotMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, uprightMatrix
                )
                uprightMatrix
            } else {
                rotMatrix
            }

            val rotation = currentDisplayRotation()
            val matrixToUse = when (rotation) {
                Surface.ROTATION_90 -> {
                    SensorManager.remapCoordinateSystem(
                        baseMatrix, SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X, remappedMatrix
                    )
                    remappedMatrix
                }
                Surface.ROTATION_180 -> {
                    SensorManager.remapCoordinateSystem(
                        baseMatrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y, remappedMatrix
                    )
                    remappedMatrix
                }
                Surface.ROTATION_270 -> {
                    SensorManager.remapCoordinateSystem(
                        baseMatrix, SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X, remappedMatrix
                    )
                    remappedMatrix
                }
                else -> baseMatrix
            }

            SensorManager.getOrientation(matrixToUse, orientation)
            val rawDeg = Math.toDegrees(orientation[0].toDouble()).toFloat() + declinationDeg
            val smoothed = filter.update(rawDeg)

            val now = System.currentTimeMillis()
            if (now - lastEmitMs < MIN_EMIT_INTERVAL_MS) return@runCatching
            if (!lastEmittedDeg.isNaN() && abs(GeoMath.shortestAngleDelta(lastEmittedDeg, smoothed)) < 0.75f) {
                return@runCatching
            }
            lastEmitMs = now
            lastEmittedDeg = smoothed
            onHeading(smoothed)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        sensorUnreliable = (accuracy == SensorManager.SENSOR_STATUS_UNRELIABLE)
    }

    private fun currentDisplayRotation(): Int {
        val dmRot = runCatching { displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation }.getOrNull()
        if (dmRot != null) return dmRot
        @Suppress("DEPRECATION")
        return runCatching {
            windowManager?.defaultDisplay?.rotation
        }.getOrNull() ?: Surface.ROTATION_0
    }

    companion object {
        const val DRIVING_PAUSE_SPEED_MPS = 1.5f
        private const val MIN_EMIT_INTERVAL_MS = 50L
    }
}
