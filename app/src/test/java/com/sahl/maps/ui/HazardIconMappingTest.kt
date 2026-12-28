package com.sahl.maps.ui

import com.sahl.maps.R
import com.sahl.maps.data.HazardKind
import org.junit.Assert.assertEquals
import org.junit.Test

class HazardIconMappingTest {

    @Test
    fun mapsEveryHazardKindToItsExistingIcon() {
        assertEquals(R.drawable.ic_warning, Formatters.hazardIconRes(HazardKind.ACCIDENT))
        assertEquals(R.drawable.ic_traffic, Formatters.hazardIconRes(HazardKind.TRAFFIC_JAM))
        assertEquals(R.drawable.ic_police, Formatters.hazardIconRes(HazardKind.POLICE))
        assertEquals(R.drawable.ic_speed_camera, Formatters.hazardIconRes(HazardKind.SPEED_CAMERA))
        assertEquals(R.drawable.ic_report, Formatters.hazardIconRes(HazardKind.HAZARD))
        assertEquals(R.drawable.ic_roadwork, Formatters.hazardIconRes(HazardKind.ROADWORK))
    }
}
