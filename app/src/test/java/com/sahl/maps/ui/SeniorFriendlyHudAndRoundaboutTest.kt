package com.sahl.maps.ui

import android.app.Application
import com.sahl.maps.R
import com.sahl.maps.data.ManeuverKind
import com.sahl.maps.nav.RoundaboutExitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SeniorFriendlyHudAndRoundaboutTest {

    @Test
    fun maneuverIconRes_returnsDynamicRoundaboutExitIcons() {
        assertEquals(R.drawable.ic_maneuver_roundabout_exit_1, Formatters.maneuverIconRes(ManeuverKind.ROUNDABOUT, 1))
        assertEquals(R.drawable.ic_maneuver_roundabout_exit_2, Formatters.maneuverIconRes(ManeuverKind.ROUNDABOUT, 2))
        assertEquals(R.drawable.ic_maneuver_roundabout_exit_3, Formatters.maneuverIconRes(ManeuverKind.ROUNDABOUT, 3))
        assertEquals(R.drawable.ic_maneuver_roundabout_exit_4, Formatters.maneuverIconRes(ManeuverKind.ROUNDABOUT, 4))
        assertEquals(R.drawable.ic_maneuver_roundabout, Formatters.maneuverIconRes(ManeuverKind.ROUNDABOUT, 5))
        assertEquals(R.drawable.ic_maneuver_roundabout, Formatters.maneuverIconRes(ManeuverKind.ROUNDABOUT, null))
        assertEquals(R.drawable.ic_maneuver_roundabout, Formatters.maneuverIconRes(ManeuverKind.ROUNDABOUT))
        assertEquals(R.drawable.ic_maneuver_right, Formatters.maneuverIconRes(ManeuverKind.TURN_RIGHT, 2))
    }

    @Test
    fun hasIntermediateRoundaboutCue_detectsEnAndArRespecting45mThreshold() {
        assertTrue(
            RoundaboutExitHelper.hasIntermediateRoundaboutCue(
                prevStepInstruction = "Turn left onto Al Mansour St, Go through 1 roundabout",
                currentStepInstruction = "Turn right onto D Ring Service Rd",
                distanceToNextStepMeters = 170
            )
        )
        assertFalse(
            RoundaboutExitHelper.hasIntermediateRoundaboutCue(
                prevStepInstruction = "Turn left onto Al Mansour St, Go through 1 roundabout",
                currentStepInstruction = "Turn right onto D Ring Service Rd",
                distanceToNextStepMeters = 45
            )
        )
        assertTrue(
            RoundaboutExitHelper.hasIntermediateRoundaboutCue(
                prevStepInstruction = "انعطف يسارًا نحو شارع المنصور، المرور بـ الدوار الأول",
                currentStepInstruction = "انعطف يمينًا نحو طريق الخدمة",
                distanceToNextStepMeters = 120
            )
        )
        assertFalse(
            RoundaboutExitHelper.hasIntermediateRoundaboutCue(
                prevStepInstruction = "انعطف يسارًا نحو شارع المنصور، المرور بـ الدوار الأول",
                currentStepInstruction = "انعطف يمينًا نحو طريق الخدمة",
                distanceToNextStepMeters = 30
            )
        )
        assertFalse(
            RoundaboutExitHelper.hasIntermediateRoundaboutCue(
                prevStepInstruction = "Turn left onto Al Mansour St, Go through 1 roundabout",
                currentStepInstruction = "Continue straight, Go through 1 roundabout",
                distanceToNextStepMeters = 150
            )
        )
    }

    @Test
    fun normalizeInstructionText_replacesEnglishCommaBeforeSecondaryClause() {
        assertEquals(
            "Turn left onto Al Mansour St · Go through 1 roundabout",
            Formatters.normalizeInstructionText("Turn left onto Al Mansour St, Go through 1 roundabout")
        )
        assertEquals(
            "Continue straight · Pass by Souq Waqif",
            Formatters.normalizeInstructionText("Continue straight, Pass by Souq Waqif")
        )
        assertEquals(
            "Continue straight · Destination will be on the right",
            Formatters.normalizeInstructionText("Continue straight, Destination will be on the right")
        )
        // Preserve existing Arabic comma regression behavior
        assertEquals(
            "واصل السير، ستكون وجهتك على اليمين",
            Formatters.normalizeInstructionText("واصل السير، ستكون وجهتك على اليمين")
        )
    }

    @Test
    fun seniorHudLayouts_meetTypographyTouchTargetAndElementCountConstraints() {
        val navInclude = resolveLayoutFile("include_nav_top_group.xml")
        val activityMain = resolveLayoutFile("activity_main.xml")

        val navDoc = parseXml(navInclude)
        val navElements = navDoc.getElementsByTagName("*")
        assertTrue(
            "include_nav_top_group.xml must stay <= 80 elements (actual=${navElements.length})",
            navElements.length <= 80
        )

        val tvTurnInstruction = findElementById(navDoc, "tvTurnInstruction")
        assertNotNull(tvTurnInstruction)
        assertEquals("20sp", tvTurnInstruction!!.getAttribute("android:textSize"))

        val tvThenInstruction = findElementById(navDoc, "tvThenInstruction")
        assertNotNull(tvThenInstruction)
        assertEquals("15sp", tvThenInstruction!!.getAttribute("android:textSize"))

        val ivThenIcon = findElementById(navDoc, "ivThenManeuverIcon")
        assertNotNull(ivThenIcon)
        assertEquals("18dp", ivThenIcon!!.getAttribute("android:layout_width"))
        assertEquals("18dp", ivThenIcon.getAttribute("android:layout_height"))

        for (btnId in listOf(
            "btnReportNotThere",
            "btnReportStillThere",
            "btnFasterRouteKeep",
            "btnFasterRouteSwitch"
        )) {
            val btn = findElementById(navDoc, btnId)
            assertNotNull("$btnId must exist", btn)
            assertEquals("$btnId must be 48dp height", "48dp", btn!!.getAttribute("android:layout_height"))
        }

        val repeatBtn = findElementById(navDoc, "btnRepeatManeuverVoice")
        assertNotNull("btnRepeatManeuverVoice must exist", repeatBtn)
        assertEquals("@string/repeat_voice_desc", repeatBtn!!.getAttribute("android:contentDescription"))

        assertNotNull(findElementById(navDoc, "tvIntermediateRoundaboutPill"))
        assertNotNull(findElementById(navDoc, "tvArrivalSideBannerPill"))

        val mainDoc = parseXml(activityMain)
        val speedLimit = findElementById(mainDoc, "tvSpeedLimit")
        assertNotNull(speedLimit)
        assertEquals("52dp", speedLimit!!.getAttribute("android:layout_width"))
        assertEquals("52dp", speedLimit.getAttribute("android:layout_height"))
        assertEquals("17sp", speedLimit.getAttribute("android:textSize"))
        assertEquals("18sp", speedLimit.getAttribute("app:autoSizeMaxTextSize"))
        assertEquals("13sp", speedLimit.getAttribute("app:autoSizeMinTextSize"))
    }

    private fun resolveLayoutFile(name: String): File {
        val candidates = listOf(
            File("src/main/res/layout/$name"),
            File("app/src/main/res/layout/$name")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate layout file: $name")
    }

    private fun parseXml(file: File) =
        DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
        }.newDocumentBuilder().parse(file)

    private fun findElementById(doc: org.w3c.dom.Document, id: String): org.w3c.dom.Element? {
        val nodes = doc.getElementsByTagName("*")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? org.w3c.dom.Element ?: continue
            if (el.getAttribute("android:id") == "@+id/$id") return el
        }
        return null
    }
}
