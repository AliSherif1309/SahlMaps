package com.sahl.maps

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sahl.maps.car.SahlCarAppService
import com.sahl.maps.ui.MainActivity
import com.sahl.maps.ui.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SahlMapsSmokeInstrumentationTest {

    @Test
    fun appInitializesCoreSingletons() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.sahl.maps", context.packageName)

        val app = context.applicationContext as SahlMapsApp
        assertNotNull("prefs must be initialized", app.prefs)
        assertNotNull("navEngine must be initialized", app.navEngine)
        assertNotNull("savedPlaces must be initialized", app.savedPlaces)
        assertNotNull("cameraStore must be initialized", app.cameraStore)
    }

    @Test
    fun activitiesAndGeoDeepLinkResolve() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager

        val mainResolve = pm.resolveActivity(Intent(context, MainActivity::class.java), 0)
        assertNotNull("MainActivity must resolve", mainResolve)

        val settingsResolve = pm.resolveActivity(Intent(context, SettingsActivity::class.java), 0)
        assertNotNull("SettingsActivity must resolve", settingsResolve)

        val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:25.2854,51.5310?q=Doha"))
            .setPackage(context.packageName)
        val geoResolve = pm.resolveActivity(geoIntent, 0)
        assertNotNull("geo: deep link must resolve inside com.sahl.maps", geoResolve)
        assertEquals(context.packageName, geoResolve?.activityInfo?.packageName)
    }

    @Test
    fun carAppServiceIsDeclaredAndDiscoverable() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager

        val directResolve = pm.resolveService(Intent(context, SahlCarAppService::class.java), 0)
        assertNotNull("SahlCarAppService must be declared", directResolve)

        val carIntent = Intent("androidx.car.app.CarAppService")
            .addCategory("androidx.car.app.category.NAVIGATION")
            .setPackage(context.packageName)
        val carResolve = pm.resolveService(carIntent, 0)
        assertNotNull("SahlCarAppService must be discoverable via CarAppService intent", carResolve)
        assertEquals(SahlCarAppService::class.java.name, carResolve?.serviceInfo?.name)
    }

    @Test
    fun thmanyahBundledAssetsOpenCleanly() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        for (file in listOf("thmanyah/r.bin", "thmanyah/m.bin", "thmanyah/b.bin")) {
            assets.open(file).use { stream ->
                val firstByte = stream.read()
                assertTrue("Asset $file must be non-empty", firstByte >= 0)
            }
        }
    }
}
