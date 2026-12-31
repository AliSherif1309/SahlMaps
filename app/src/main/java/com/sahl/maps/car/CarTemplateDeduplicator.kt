package com.sahl.maps.car

import com.sahl.maps.data.HazardKind
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState

/**
 * Deduplicates Android Auto template invalidations and NavigationManager.updateTrip calls
 * so 1 Hz GPS jitter does not spam CarAppService host IPC or cause UI stutter.
 */
object CarTemplateDeduplicator {

    data class Key(
        val mode: NavMode,
        val routeId: Long,
        val stepIndex: Int,
        val stepDistBucket: Int,
        val remDistBucket: Int,
        val remMinBucket: Int,
        val trafficDelayMin: Int,
        val isRerouting: Boolean,
        val voiceMuted: Boolean,
        val showTraffic: Boolean,
        val isSimulating: Boolean,
        val fasterRouteSavedSec: Int?,
        val upcomingReportId: String?,
        val upcomingReportKind: HazardKind?,
        val upcomingReportDistBucket: Int?,
        val upcomingIncidentId: String?,
        val upcomingCameraId: String? = null,
        val upcomingCameraDistBucket: Int? = null,
        val junctionSignVisible: Boolean = false,
        val lanesSignature: String = "",
        val arrivalSideCue: String = "",
        val alternativesCount: Int = 0,
        val currentStepExitKey: String = "",
        val voiceMode: MapsPrefs.VoiceMode = MapsPrefs.VoiceMode.ALL,
        val isCalculatingRoute: Boolean = false,
        val intermediateRoundaboutAhead: Boolean = false
    )

    fun keyFor(st: NavState): Key {
        val stepBucket = bucketDistance(st.distanceToNextStepMeters)
        val remDistBucket = (st.remainingDistanceMeters.coerceAtLeast(0) / 100) * 100
        val remMinBucket = (st.remainingTimeSeconds.coerceAtLeast(0) + 30) / 60
        val delayMin = st.trafficDelaySeconds.coerceAtLeast(0) / 60
        val repDistBucket = st.distanceToUpcomingReportMeters?.let { bucketDistance(it) }
        val camDistBucket = st.distanceToUpcomingCameraMeters?.let { bucketCameraDistance(it) }
        val multiExit = com.sahl.maps.nav.LaneGuidancePolicy.resolveMultiExitGuidance(
            step = st.currentStep,
            nextStep = st.nextStep,
            distanceToStepMeters = st.distanceToNextStepMeters,
            speedKmh = st.speedKmh
        )
        val lanesSig = if (multiExit.lanes.isNotEmpty()) {
            CarLaneGuidanceRenderer.computeLaneSignature(
                lanes = multiExit.lanes,
                maneuver = st.currentStep?.maneuver,
                optimalLaneIndices = multiExit.optimalLaneIndices
            )
        } else {
            ""
        }
        val stepExitKey = buildString {
            append(st.currentStep?.exitNumber.orEmpty())
            append(':')
            append(st.currentStep?.roundaboutExitNumber?.toString().orEmpty())
            append(':')
            append(st.currentStep?.adjacentExitsBefore ?: 0)
            append(',')
            append(st.currentStep?.adjacentExitsAfter ?: 0)
        }

        return Key(
            mode = st.mode,
            routeId = st.routeId,
            stepIndex = st.currentStepIndex,
            stepDistBucket = stepBucket,
            remDistBucket = remDistBucket,
            remMinBucket = remMinBucket,
            trafficDelayMin = delayMin,
            isRerouting = st.isRerouting,
            voiceMuted = st.voiceMuted,
            showTraffic = st.showTraffic,
            isSimulating = st.isSimulating,
            fasterRouteSavedSec = st.fasterRoute?.savedSeconds,
            upcomingReportId = st.upcomingReport?.id,
            upcomingReportKind = st.upcomingReport?.kind,
            upcomingReportDistBucket = repDistBucket,
            upcomingIncidentId = st.upcomingIncident?.id,
            upcomingCameraId = st.upcomingCamera?.id,
            upcomingCameraDistBucket = camDistBucket,
            junctionSignVisible = CarJunctionSignRenderer.shouldShowJunctionSign(st),
            lanesSignature = lanesSig,
            arrivalSideCue = st.arrivalSideCue.orEmpty(),
            alternativesCount = st.alternatives.size,
            currentStepExitKey = stepExitKey,
            voiceMode = st.voiceMode,
            isCalculatingRoute = st.isCalculatingRoute,
            intermediateRoundaboutAhead = st.intermediateRoundaboutAhead
        )
    }

    fun bucketCameraDistance(meters: Int): Int =
        com.sahl.maps.nav.CameraAlertEngine.stepDistanceMeters(meters)

    private fun bucketDistance(meters: Int): Int {
        val m = meters.coerceAtLeast(0)
        return when {
            m >= 1000 -> (m / 100) * 100
            m >= 500 -> (m / 50) * 50
            m >= 100 -> (m / 20) * 20
            else -> (m / 10) * 10
        }
    }
}
