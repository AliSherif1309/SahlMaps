package com.sahl.maps.nav

/**
 * Free-drive camera-follow policy for Android Auto & Phone:
 * - Speed-adaptive zoom + mild 3D tilt (heading-up when cruising)
 * - Manual pan pauses follow and auto-resumes after [AUTO_RECENTER_MS] (~10s)
 */
object FreeDriveCameraPolicy {

    const val AUTO_RECENTER_MS = 10_000L

    data class CameraProfile(
        val zoom: Double,
        val tilt: Double
    )

    fun cameraForSpeed(speedKmh: Float): CameraProfile {
        val s = (speedKmh.takeIf { it.isFinite() && it >= 0f } ?: 0f).coerceIn(0f, 140f).toDouble()
        val zoom: Double
        val tilt: Double
        when {
            s <= 20.0 -> {
                val t = s / 20.0
                zoom = 16.5 - 0.3 * t
                tilt = 32.0 + 2.0 * t
            }
            s <= 60.0 -> {
                val t = (s - 20.0) / 40.0
                zoom = 16.2 - 0.8 * t
                tilt = 34.0 + 5.0 * t
            }
            else -> {
                val t = ((s - 60.0) / 80.0).coerceIn(0.0, 1.0)
                zoom = 15.4 - 1.0 * t
                tilt = 39.0 + 4.0 * t
            }
        }
        return CameraProfile(zoom = zoom, tilt = tilt)
    }

    class FollowController(
        private val autoRecenterDelayMs: Long = AUTO_RECENTER_MS
    ) {
        var isFollowing: Boolean = true
            private set

        private var lastManualInteractionMs: Long = 0L

        fun onManualPan(nowMs: Long) {
            isFollowing = false
            lastManualInteractionMs = nowMs
        }

        fun onRecenter() {
            isFollowing = true
            lastManualInteractionMs = 0L
        }

        /**
         * Returns true if follow was paused by manual pan and the auto-recenter timer has elapsed.
         * When returning true, transitions [isFollowing] back to true.
         */
        fun checkAutoRecenter(nowMs: Long): Boolean {
            if (isFollowing) return false
            if (lastManualInteractionMs <= 0L) return false
            if ((nowMs - lastManualInteractionMs) >= autoRecenterDelayMs) {
                isFollowing = true
                lastManualInteractionMs = 0L
                return true
            }
            return false
        }
    }
}
