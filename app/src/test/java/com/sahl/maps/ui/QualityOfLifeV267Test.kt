package com.sahl.maps.ui

import com.sahl.maps.data.MapsPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityOfLifeV267Test {

    @Test
    fun clipboardDetector_recognizesMapLinks() {
        val detected = ClipboardLocationDetector.detect("https://maps.app.goo.gl/abc123XYZ")
        assertNotNull(detected)
        assertEquals(ClipboardLocationDetector.Kind.MAP_LINK, detected?.kind)
        assertEquals("https://maps.app.goo.gl/abc123XYZ", detected?.text)
    }

    @Test
    fun clipboardDetector_recognizesCoordinates() {
        val detected = ClipboardLocationDetector.detect("  25.2854, 51.5310  ")
        assertNotNull(detected)
        assertEquals(ClipboardLocationDetector.Kind.COORDINATES, detected?.kind)
        assertEquals("25.2854, 51.5310", detected?.text)
    }

    @Test
    fun clipboardDetector_recognizesQatarBluePlate() {
        val detected = ClipboardLocationDetector.detect("Zone 66 Street 920 Building 12")
        assertNotNull(detected)
        assertEquals(ClipboardLocationDetector.Kind.BLUE_PLATE, detected?.kind)
    }

    @Test
    fun clipboardDetector_rejectsBlankPlainAndOversizedText() {
        assertNull(ClipboardLocationDetector.detect(null))
        assertNull(ClipboardLocationDetector.detect("   "))
        assertNull(ClipboardLocationDetector.detect("hello world shopping list"))
        val oversized = "https://maps.google.com/?q=" + "1".repeat(ClipboardLocationDetector.MAX_LENGTH)
        assertNull(ClipboardLocationDetector.detect(oversized))
    }

    @Test
    fun doubleBackGuard_blocksFirstAllowsRapidSecondAndResetsAfterWindow() {
        val guard = DoubleBackGuard(windowMs = 2200L)

        // First press blocks and arms window
        assertFalse(guard.allowExit(nowMs = 1000L))
        // Rapid second press within window allows exit and clears state
        assertTrue(guard.allowExit(nowMs = 2500L))
        // Next press starts a fresh window
        assertFalse(guard.allowExit(nowMs = 2600L))
        // After window expires, press blocks again and re-arms
        assertFalse(guard.allowExit(nowMs = 5000L))
        // Second press right at boundary allows exit
        assertTrue(guard.allowExit(nowMs = 7200L))
    }

    @Test
    fun nextMapThemeMode_cyclesAutoDayNightAuto() {
        assertEquals(MapsPrefs.MapThemeMode.DAY, nextMapThemeMode(MapsPrefs.MapThemeMode.AUTO))
        assertEquals(MapsPrefs.MapThemeMode.NIGHT, nextMapThemeMode(MapsPrefs.MapThemeMode.DAY))
        assertEquals(MapsPrefs.MapThemeMode.AUTO, nextMapThemeMode(MapsPrefs.MapThemeMode.NIGHT))
    }
}
