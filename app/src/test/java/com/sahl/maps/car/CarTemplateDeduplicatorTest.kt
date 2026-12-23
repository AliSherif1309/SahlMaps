package com.sahl.maps.car

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraType
import com.sahl.maps.data.FasterRouteSuggestion
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.HazardKind
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.NavState
import com.sahl.maps.data.PlaceResult
import com.sahl.maps.data.RoadReport
import com.sahl.maps.data.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class CarTemplateDeduplicatorTest {

    @Test
    fun keyFor_ignoresSubBucketGpsJitter() {
        val base = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            currentStepIndex = 2,
            distanceToNextStepMeters = 640,
            remainingDistanceMeters = 4520,
            remainingTimeSeconds = 305
        )
        val jittered = base.copy(
            currentLocation = GeoPoint(25.2855, 51.5312),
            distanceToNextStepMeters = 615, // same 50m bucket (600)
            remainingDistanceMeters = 4580, // same 100m bucket (4500)
            remainingTimeSeconds = 295 // same rounded minute (5 min)
        )
        assertEquals(CarTemplateDeduplicator.keyFor(base), CarTemplateDeduplicator.keyFor(jittered))
    }

    @Test
    fun keyFor_changesOnBucketCrossingStepChangeOrAlert() {
        val base = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            currentStepIndex = 2,
            distanceToNextStepMeters = 520,
            remainingDistanceMeters = 4500,
            remainingTimeSeconds = 300
        )
        val crossedBucket = base.copy(distanceToNextStepMeters = 460)
        assertNotEquals(CarTemplateDeduplicator.keyFor(base), CarTemplateDeduplicator.keyFor(crossedBucket))

        val stepChanged = base.copy(currentStepIndex = 3)
        assertNotEquals(CarTemplateDeduplicator.keyFor(base), CarTemplateDeduplicator.keyFor(stepChanged))

        val withReport = base.copy(
            upcomingReport = RoadReport("r1", HazardKind.POLICE, GeoPoint(25.28, 51.53), 1L, 2L),
            distanceToUpcomingReportMeters = 300
        )
        assertNotEquals(CarTemplateDeduplicator.keyFor(base), CarTemplateDeduplicator.keyFor(withReport))

        val dummyPlan = RoutePlan(
            PlaceResult("d", "D", "", GeoPoint(25.3, 51.5)),
            emptyList(),
            emptyList(),
            emptyList(),
            1000,
            120,
            0
        )
        val withFaster = base.copy(fasterRoute = FasterRouteSuggestion(dummyPlan, 240, "Save 4 min"))
        assertNotEquals(CarTemplateDeduplicator.keyFor(base), CarTemplateDeduplicator.keyFor(withFaster))
    }

    @Test
    fun keyFor_changesWhenCameraDistanceCrossesBucketThresholds() {
        val cam = CameraPin("cam1", CameraType.SPEED, 25.2850, 51.5300, bearingDeg = 0f)
        val base = NavState(
            mode = NavMode.NAVIGATING,
            routeId = 1L,
            currentStepIndex = 0,
            distanceToNextStepMeters = 900,
            remainingDistanceMeters = 4500,
            remainingTimeSeconds = 300,
            upcomingCamera = cam,
            distanceToUpcomingCameraMeters = 400
        )

        val k400 = CarTemplateDeduplicator.keyFor(base)
        val k415SameBucket = CarTemplateDeduplicator.keyFor(base.copy(distanceToUpcomingCameraMeters = 415))
        val k350 = CarTemplateDeduplicator.keyFor(base.copy(distanceToUpcomingCameraMeters = 350))
        val k200 = CarTemplateDeduplicator.keyFor(base.copy(distanceToUpcomingCameraMeters = 200))
        val k180 = CarTemplateDeduplicator.keyFor(base.copy(distanceToUpcomingCameraMeters = 180))
        val k184SameBucket = CarTemplateDeduplicator.keyFor(base.copy(distanceToUpcomingCameraMeters = 184))
        val k190NextStep = CarTemplateDeduplicator.keyFor(base.copy(distanceToUpcomingCameraMeters = 190))

        assertEquals(k400, k415SameBucket)
        assertNotEquals(k400, k350)
        assertNotEquals(k350, k200)
        assertNotEquals(k200, k180)
        assertEquals(k180, k184SameBucket)
        assertNotEquals(k180, k190NextStep)
    }
}
