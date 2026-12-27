package com.sahl.maps.ui

import com.sahl.maps.data.GeoPoint
import com.sahl.maps.data.QatarAddressParser
import com.sahl.maps.data.SearchCoordinateHelper
import com.sahl.maps.data.SearchLinkResolver

/**
 * Pure detector for location-like clipboard text (map links, coordinates,
 * and Qatar Blue Plate addresses) shown as a 1-tap paste pill inside the
 * Search overlay.
 */
object ClipboardLocationDetector {
    const val MAX_LENGTH = 500

    enum class Kind {
        MAP_LINK,
        COORDINATES,
        BLUE_PLATE
    }

    data class Detected(
        val text: String,
        val kind: Kind
    )

    fun detect(raw: String?, bias: GeoPoint? = null): Detected? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return null
        return when {
            SearchLinkResolver.looksLikeMapLink(trimmed) -> Detected(trimmed, Kind.MAP_LINK)
            SearchCoordinateHelper.parseCoordinates(trimmed, bias) != null -> Detected(trimmed, Kind.COORDINATES)
            QatarAddressParser.parse(trimmed) != null -> Detected(trimmed, Kind.BLUE_PLATE)
            else -> null
        }
    }
}
