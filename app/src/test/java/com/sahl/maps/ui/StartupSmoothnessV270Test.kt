package com.sahl.maps.ui

import com.sahl.maps.data.CameraPin
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.CameraType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class StartupSmoothnessV270Test {

    @Test
    fun `CameraStore constructor does not warm cameras synchronously and async warm populates cache`() = runTest {
        val ctx = RuntimeEnvironment.getApplication()
        val store = CameraStore(ctx)

        assertNull("CameraStore must start cold with zero constructor disk I/O", store.getAllCamerasIfWarm())

        val loaded = store.getAllCamerasAsync()
        assertNotNull("getAllCamerasIfWarm must return cached list after async load", store.getAllCamerasIfWarm())
        assertEquals(loaded.size, store.getAllCamerasIfWarm()?.size)
    }

    @Test
    fun `prepareCamerasForDisplay produces deterministic signatures and valid feature icon specs`() {
        val cameras = listOf(
            CameraPin(id = "c1", type = CameraType.SPEED, lat = 25.2854, lon = 51.5310, label = "80 km/h"),
            CameraPin(id = "c2", type = CameraType.RED_LIGHT, lat = 25.2950, lon = 51.5410, label = ""),
            CameraPin(id = "c3", type = CameraType.SPEED, lat = 25.3050, lon = 51.5510, label = "80 km/h")
        )

        val p1 = MapRouteRenderer.prepareCamerasForDisplay(cameras)
        val p2 = MapRouteRenderer.prepareCamerasForDisplay(cameras)
        val pChanged = MapRouteRenderer.prepareCamerasForDisplay(cameras.dropLast(1))

        assertEquals(p1.signature, p2.signature)
        assertNotEquals(p1.signature, pChanged.signature)
        assertEquals(3, p1.features.features()?.size)
        assertTrue("Distinct icon specs should deduplicate repeated speed icons", p1.iconSpecs.size == 2)
        assertTrue(p1.features.features()!!.all { it.getStringProperty("icon").isNotBlank() && it.getStringProperty("id").isNotBlank() })
    }
}
