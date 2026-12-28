package com.sahl.maps.car

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.sahl.maps.SahlMapsApp
import com.sahl.maps.data.CameraStore
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.RoadReportsStore
import com.sahl.maps.data.SavedPlacesStore
import com.sahl.maps.nav.NavigationEngine
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarDestinationPulseLifecycleTest {

    private lateinit var baseContext: Application
    private lateinit var app: SahlMapsApp
    private val renderers = mutableListOf<CarMapSurfaceRenderer>()

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.CREATED
        }
        override val lifecycle: Lifecycle get() = registry
    }

    @Before
    fun setUp() {
        baseContext = RuntimeEnvironment.getApplication()
        app = createTestSahlMapsApp(baseContext)
    }

    @After
    fun tearDown() {
        renderers.forEach { it.release() }
        renderers.clear()
    }

    private fun createTestSahlMapsApp(ctx: Context): SahlMapsApp {
        val sahlApp = SahlMapsApp()
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(sahlApp, ctx)

        val prefs = MapsPrefs(ctx)
        val savedPlaces = SavedPlacesStore(ctx)
        val roadReports = RoadReportsStore(ctx)
        val cameraStore = CameraStore(ctx)
        val navEngine = NavigationEngine(
            appContext = ctx,
            prefs = prefs,
            savedPlaces = savedPlaces,
            enableVoice = false,
            roadReports = roadReports,
            cameraStore = cameraStore
        )

        fun setField(name: String, value: Any) {
            SahlMapsApp::class.java.getDeclaredField(name).apply {
                isAccessible = true
                set(sahlApp, value)
            }
        }
        setField("prefs", prefs)
        setField("savedPlaces", savedPlaces)
        setField("roadReports", roadReports)
        setField("cameraStore", cameraStore)
        setField("navEngine", navEngine)
        return sahlApp
    }

    private fun createRenderer(): CarMapSurfaceRenderer {
        val owner = TestLifecycleOwner()
        val carContext = CarContext.create(owner.lifecycle)
        ContextWrapper::class.java
            .getDeclaredMethod("attachBaseContext", Context::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, baseContext)
        carContext.updateHandshakeInfo(HandshakeInfo("com.google.android.projection.gearhead", 7))
        return CarMapSurfaceRenderer(carContext, app).also { renderers.add(it) }
    }

    @Test
    fun shouldRunDestinationPulse_requiresBothActiveAndHostVisible() {
        assertFalse(CarMapSurfaceRenderer.shouldRunDestinationPulse(active = false, hostVisible = false))
        assertFalse(CarMapSurfaceRenderer.shouldRunDestinationPulse(active = false, hostVisible = true))
        assertFalse(CarMapSurfaceRenderer.shouldRunDestinationPulse(active = true, hostVisible = false))
        assertTrue(CarMapSurfaceRenderer.shouldRunDestinationPulse(active = true, hostVisible = true))
    }

    @Test
    fun destinationPulse_cancelsOnHostHiddenAndResumesOnHostVisible() {
        val renderer = createRenderer()

        renderer.updateDestinationPulseState(active = true, style = null)
        assertTrue(renderer.isDestinationPulseActive)
        assertTrue(renderer.isDestinationPulseRunning)

        // Switching away from SahlMaps on Android Auto hides the host.
        renderer.setHostVisible(false)
        ShadowLooper.idleMainLooper()
        assertTrue("Logical pulse state must stay active to resume on return", renderer.isDestinationPulseActive)
        assertFalse("Infinite destination pulse animator must stop while host is hidden", renderer.isDestinationPulseRunning)

        // Returning to SahlMaps resumes the pulse cleanly.
        renderer.setHostVisible(true)
        assertTrue(renderer.isDestinationPulseActive)
        assertTrue(renderer.isDestinationPulseRunning)

        // Ending arrival stops both logical state and animator.
        renderer.updateDestinationPulseState(active = false, style = null)
        assertFalse(renderer.isDestinationPulseActive)
        assertFalse(renderer.isDestinationPulseRunning)
    }

    @Test
    fun destinationPulse_doesNotStartWhileHostIsHidden() {
        val renderer = createRenderer()
        renderer.setHostVisible(false)

        renderer.updateDestinationPulseState(active = true, style = null)
        assertTrue(renderer.isDestinationPulseActive)
        assertFalse("Must not start infinite ValueAnimator while host is hidden", renderer.isDestinationPulseRunning)

        // Repeated true updates while hidden must keep animator stopped.
        renderer.updateDestinationPulseState(active = true, style = null)
        assertFalse(renderer.isDestinationPulseRunning)

        // Showing the host starts the deferred pulse immediately.
        renderer.setHostVisible(true)
        assertTrue(renderer.isDestinationPulseRunning)
    }

    @Test
    fun destinationPulse_clearedWhileHiddenDoesNotRestartOnShow() {
        val renderer = createRenderer()

        renderer.updateDestinationPulseState(active = true, style = null)
        assertTrue(renderer.isDestinationPulseRunning)

        renderer.setHostVisible(false)
        assertFalse(renderer.isDestinationPulseRunning)

        // Arrived auto-dismiss or navigation stop occurs while hidden.
        renderer.updateDestinationPulseState(active = false, style = null)
        assertFalse(renderer.isDestinationPulseActive)
        assertFalse(renderer.isDestinationPulseRunning)

        // Returning to AA later must NOT restart the cancelled pulse.
        renderer.setHostVisible(true)
        assertFalse(renderer.isDestinationPulseActive)
        assertFalse(renderer.isDestinationPulseRunning)
    }

    @Test
    fun destinationPulse_handlesRepeatedTransitionsAndReleaseCleanly() {
        val renderer = createRenderer()
        renderer.updateDestinationPulseState(active = true, style = null)

        repeat(4) {
            renderer.setHostVisible(false)
            renderer.setHostVisible(false)
            assertFalse(renderer.isDestinationPulseRunning)
            assertTrue(renderer.isDestinationPulseActive)

            renderer.setHostVisible(true)
            renderer.setHostVisible(true)
            assertTrue(renderer.isDestinationPulseRunning)
            assertTrue(renderer.isDestinationPulseActive)
        }

        renderer.release()
        assertFalse(renderer.isDestinationPulseActive)
        assertFalse(renderer.isDestinationPulseRunning)
    }
}
