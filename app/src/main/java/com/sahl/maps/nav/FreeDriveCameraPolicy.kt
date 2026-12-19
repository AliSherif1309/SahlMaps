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
        val safeSpeed = speedKmh.takeIf { it.isFinite() && it >= 0f } ?: 0f
        return when {
            safeSpeed < 20f -> CameraProfile(zoom = 16.4, tilt = 32.0)
            safeSpeed < 55f -> CameraProfile(zoom = 15.8, tilt = 36.0)
            safeSpeed < 90f -> CameraProfile(zoom = 15.2, tilt = 40.0)
            else -> CameraProfile(zoom = 14.5, tilt = 42.0)
        }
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
