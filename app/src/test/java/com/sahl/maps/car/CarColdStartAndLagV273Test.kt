package com.sahl.maps.car

import android.app.Application
import android.location.Location
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.info.CarHardwareLocation
import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.NavMode
import com.sahl.maps.data.ParkedCar
import com.sahl.maps.data.PlaceResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CarColdStartAndLagV273Test {

    @Test
    fun extractCarHardwareLocation_returnsLocationOnSuccess() {
        val loc = Location("car_gps").apply {
            latitude = 25.2854
            longitude = 51.5310
            speed = 18.5f
            bearing = 90f
            accuracy = 4.0f
        }
        val carLoc = CarHardwareLocation(
            CarValue(loc, 123456L, CarValue.STATUS_SUCCESS)
        )
        assertSame(loc, SahlCarSession.extractCarHardwareLocation(carLoc))
    }

    @Test
    fun extractCarHardwareLocation_returnsNullOnNonSuccessOrNull() {
        val loc = Location("car_gps").apply {
            latitude = 25.2854
            longitude = 51.5310
        }
        val unimplemented = CarHardwareLocation(CarValue(null, 0L, CarValue.STATUS_UNIMPLEMENTED))
        val unknown = CarHardwareLocation(CarValue(null, 0L, CarValue.STATUS_UNKNOWN))
        val unavailable = CarHardwareLocation(
            CarValue(loc, 123456L, CarValue.STATUS_UNAVAILABLE)
        )
        assertNull(SahlCarSession.extractCarHardwareLocation(null))
        assertNull(SahlCarSession.extractCarHardwareLocation(unimplemented))
        assertNull(SahlCarSession.extractCarHardwareLocation(unknown))
        assertNull(SahlCarSession.extractCarHardwareLocation(unavailable))
    }

    @Test
    fun isUsableBackupCarLocation_rejectsInvalidCoordinates() {
        val now = 50_000_000_000L
        assertFalse(SahlCarSession.isUsableBackupCarLocation(null, now))
        assertFalse(SahlCarSession.isUsableBackupCarLocation(
            Location("car_gps").apply { latitude = Double.NaN; longitude = 51.5 }, now
        ))
        assertFalse(SahlCarSession.isUsableBackupCarLocation(
            Location("car_gps").apply { latitude = 91.0; longitude = 51.5 }, now
        ))
        assertFalse(SahlCarSession.isUsableBackupCarLocation(
            Location("car_gps").apply { latitude = 25.2; longitude = 181.0 }, now
        ))
    }

    @Test
    fun isUsableBackupCarLocation_rejectsStaleFutureAndInvalidAccuracy() {
        val now = 50_000_000_000L
        val fresh = Location("car_gps").apply {
            latitude = 25.2854
            longitude = 51.5310
            elapsedRealtimeNanos = now - 2_000_000_000L
            accuracy = 5f
        }
        assertTrue(SahlCarSession.isUsableBackupCarLocation(fresh, now))
        assertFalse(SahlCarSession.isUsableBackupCarLocation(
            Location(fresh).apply { elapsedRealtimeNanos = now - 20_000_000_000L }, now
        ))
        assertFalse(SahlCarSession.isUsableBackupCarLocation(
            Location(fresh).apply { elapsedRealtimeNanos = now + 1_000_000L }, now
        ))
        assertFalse(SahlCarSession.isUsableBackupCarLocation(
            Location(fresh).apply { accuracy = -1f }, now
        ))
    }

    @Test
    fun isUsableBackupCarLocation_allowsMissingTimestampAndMissingAccuracy() {
        val loc = Location("car_gps").apply {
            latitude = 25.2854
            longitude = 51.5310
        }
        assertTrue(SahlCarSession.isUsableBackupCarLocation(loc, 50_000_000_000L))
    }

    @Test
    fun nextBackupGpsRetryDelayMs_retriesFastThenSettles() {
        assertEquals(1_500L, SahlCarSession.nextBackupGpsRetryDelayMs(0))
        assertEquals(4_000L, SahlCarSession.nextBackupGpsRetryDelayMs(1))
        assertEquals(8_000L, SahlCarSession.nextBackupGpsRetryDelayMs(2))
        assertEquals(8_000L, SahlCarSession.nextBackupGpsRetryDelayMs(5))
    }

    @Test
    fun overlayDirtyKeys_stableWhenUnchangedAndInvalidateOnChange() {
        val sig1 = CarMapSurfaceRenderer.buildSignalsKey(showSignals = true, routeId = 42L, signalCount = 7)
        val sig1Again = CarMapSurfaceRenderer.buildSignalsKey(showSignals = true, routeId = 42L, signalCount = 7)
        val sigRouteChanged = CarMapSurfaceRenderer.buildSignalsKey(showSignals = true, routeId = 43L, signalCount = 7)
        val sigHidden = CarMapSurfaceRenderer.buildSignalsKey(showSignals = false, routeId = 42L, signalCount = 7)
        assertEquals(sig1, sig1Again)
        assertNotEquals(sig1, sigRouteChanged)
        assertNotEquals(sig1, sigHidden)

        val bump1 = CarMapSurfaceRenderer.buildBumpsKey(enabled = true, routeId = 42L, routeBumpCount = 3, savedBumpCount = 12)
        val bump1Again = CarMapSurfaceRenderer.buildBumpsKey(enabled = true, routeId = 42L, routeBumpCount = 3, savedBumpCount = 12)
        val bumpSavedChanged = CarMapSurfaceRenderer.buildBumpsKey(enabled = true, routeId = 42L, routeBumpCount = 3, savedBumpCount = 13)
        val bumpDisabled = CarMapSurfaceRenderer.buildBumpsKey(enabled = false, routeId = 42L, routeBumpCount = 3, savedBumpCount = 12)
        assertEquals(bump1, bump1Again)
        assertNotEquals(bump1, bumpSavedChanged)
        assertNotEquals(bump1, bumpDisabled)

        val home = PlaceResult(id = "home", name = "Home", address = "A", point = GeoPoint(25.28, 51.52))
        val work = PlaceResult(id = "work", name = "Work", address = "B", point = GeoPoint(25.32, 51.53))
        val parked1 = ParkedCar(point = GeoPoint(25.30, 51.51), savedAtMillis = 1000L)
        val parked2 = ParkedCar(point = GeoPoint(25.31, 51.51), savedAtMillis = 2000L)
        val pin1 = CarMapSurfaceRenderer.buildSavedPinsKey(home, work, parked1)
        val pin1Again = CarMapSurfaceRenderer.buildSavedPinsKey(home, work, parked1)
        val pinMoved = CarMapSurfaceRenderer.buildSavedPinsKey(home, work, parked2)
        assertEquals(pin1, pin1Again)
        assertNotEquals(pin1, pinMoved)

        val order1 = CarMapSurfaceRenderer.buildOrderSig(styleLoadGen = 1, routeId = 42L, altCount = 2, mode = NavMode.NAVIGATING)
        val order1Again = CarMapSurfaceRenderer.buildOrderSig(styleLoadGen = 1, routeId = 42L, altCount = 2, mode = NavMode.NAVIGATING)
        val orderNewStyle = CarMapSurfaceRenderer.buildOrderSig(styleLoadGen = 2, routeId = 42L, altCount = 2, mode = NavMode.NAVIGATING)
        val orderNewAlt = CarMapSurfaceRenderer.buildOrderSig(styleLoadGen = 1, routeId = 42L, altCount = 3, mode = NavMode.NAVIGATING)
        assertEquals(order1, order1Again)
        assertNotEquals(order1, orderNewStyle)
        assertNotEquals(order1, orderNewAlt)
    }
}
