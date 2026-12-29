package com.sahl.maps.ui.map

import android.graphics.Color
import com.sahl.maps.data.MapsPrefs
import com.sahl.maps.data.SahlMapStyles
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.backgroundColor
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionBase
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionColor
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionHeight
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionVerticalGradient
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textHaloBlur
import org.maplibre.android.style.layers.PropertyFactory.textHaloColor
import org.maplibre.android.style.layers.PropertyFactory.textHaloWidth
import org.maplibre.android.style.layers.SymbolLayer
import java.util.Locale

/**
 * Live MapLibre vector style palette override pass (Day Qatar Desert, Night presets,
 * TomTom label language remapping, and optional 3D building extrusions) extracted
 * from [com.sahl.maps.ui.MapRouteRenderer].
 */
internal object MapRoutePaletteStyler {

    fun applyLiveMapPaletteNow(
        style: Style,
        isDark: Boolean,
        darkContrast: MapsPrefs.DarkMapContrast,
        isCarSurface: Boolean,
        addTomTom3dBuildings: Boolean,
        labelLanguage: MapsPrefs.LabelLanguage,
        extrusionAnchorCandidates: List<String>,
        resolveFallbackAnchor: (Style) -> String?,
        onAfterPalette: (Style) -> Unit
    ) {
        val palette = SahlMapStyles.paletteFor(isDark, darkContrast)
        val layersSnapshot = runCatching { style.layers.toList() }.getOrElse { return }
        var hasExisting3dBuildings = false
        var buildingSourceId: String? = null
        var buildingSourceLayer: String? = null

        for (layer in layersSnapshot) {
            runCatching {
                when (layer) {
                    is BackgroundLayer -> {
                        val role = SahlMapStyles.classifyTomTomLayer(layer.id, "background")
                        if (role == SahlMapStyles.TomTomLayerRole.BACKGROUND) {
                            layer.setProperties(backgroundColor(palette.background))
                        }
                    }
                    is SymbolLayer -> {
                        val hasText = runCatching {
                            val tf = layer.textField
                            tf.isValue || tf.isExpression
                        }.getOrDefault(false)
                        val role = SahlMapStyles.classifyTomTomLayer(
                            layerId = layer.id,
                            layerType = "symbol",
                            sourceLayer = runCatching { layer.sourceLayer }.getOrNull(),
                            hasTextField = hasText
                        )
                        if (role == SahlMapStyles.TomTomLayerRole.TEXT_SYMBOL) {
                            val isPlaceOrLandmark = layer.id == "place-labels" || layer.id == "poi-landmarks"
                            val haloW = if (isCarSurface) maxOf(palette.textHaloWidth, 2.2f) else maxOf(palette.textHaloWidth, 2.0f)
                            layer.setProperties(
                                textColor(if (isPlaceOrLandmark) palette.placeColor else palette.textColor),
                                textHaloColor(palette.textHaloColor),
                                textHaloWidth(haloW),
                                textHaloBlur(0.4f)
                            )
                            if (labelLanguage != MapsPrefs.LabelLanguage.AUTO) {
                                val lowerId = layer.id.lowercase(Locale.ROOT)
                                val isShieldOrIcon = lowerId.contains("shield") || lowerId.contains("exit") ||
                                    lowerId.contains("num") || lowerId.contains("ref")
                                if (!isShieldOrIcon) {
                                    val langExpr = when (labelLanguage) {
                                        MapsPrefs.LabelLanguage.ARABIC -> Expression.coalesce(
                                            Expression.get("name_ar"),
                                            Expression.get("name:ar"),
                                            Expression.get("name"),
                                            Expression.get("name_en"),
                                            Expression.get("name:en")
                                        )
                                        MapsPrefs.LabelLanguage.ENGLISH -> Expression.coalesce(
                                            Expression.get("name_en"),
                                            Expression.get("name:en"),
                                            Expression.get("name:latin"),
                                            Expression.get("name")
                                        )
                                        MapsPrefs.LabelLanguage.BILINGUAL -> Expression.format(
                                            Expression.formatEntry(
                                                Expression.coalesce(
                                                    Expression.get("name_ar"),
                                                    Expression.get("name:ar"),
                                                    Expression.get("name")
                                                )
                                            ),
                                            Expression.formatEntry(Expression.literal("\n")),
                                            Expression.formatEntry(
                                                Expression.coalesce(
                                                    Expression.get("name_en"),
                                                    Expression.get("name:en"),
                                                    Expression.get("name:latin"),
                                                    Expression.literal("")
                                                )
                                            )
                                        )
                                        else -> null
                                    }
                                    if (langExpr != null) {
                                        layer.setProperties(textField(langExpr))
                                    }
                                }
                            }
                        }
                    }
                    is FillExtrusionLayer -> {
                        val role = SahlMapStyles.classifyTomTomLayer(
                            layerId = layer.id,
                            layerType = "fill-extrusion",
                            sourceLayer = runCatching { layer.sourceLayer }.getOrNull()
                        )
                        if (role == SahlMapStyles.TomTomLayerRole.BUILDING_FOOTPRINT) {
                            hasExisting3dBuildings = true
                            layer.setProperties(
                                fillExtrusionColor(
                                    Expression.interpolate(
                                        Expression.linear(),
                                        Expression.coalesce(
                                            Expression.get("render_height"),
                                            Expression.get("height"),
                                            Expression.literal(12.0)
                                        ),
                                        Expression.stop(0.0, Expression.color(Color.parseColor(palette.building))),
                                        Expression.stop(40.0, Expression.color(Color.parseColor(palette.buildingMid))),
                                        Expression.stop(150.0, Expression.color(Color.parseColor(palette.buildingHigh)))
                                    )
                                ),
                                fillExtrusionOpacity(
                                    Expression.interpolate(
                                        Expression.linear(),
                                        Expression.zoom(),
                                        Expression.stop(14.0, 0.0),
                                        Expression.stop(15.2, if (isDark) 0.54 else 0.50),
                                        Expression.stop(17.5, if (isDark) 0.54 else 0.50),
                                        Expression.stop(19.0, if (isDark) 0.36 else 0.34)
                                    )
                                ),
                                fillExtrusionVerticalGradient(true)
                            )
                        }
                    }
                    is FillLayer -> {
                        val srcLayer = runCatching { layer.sourceLayer }.getOrNull()
                        val role = SahlMapStyles.classifyTomTomLayer(
                            layerId = layer.id,
                            layerType = "fill",
                            sourceLayer = srcLayer
                        )
                        when (role) {
                            SahlMapStyles.TomTomLayerRole.WATER_FILL ->
                                layer.setProperties(fillColor(palette.water))
                            SahlMapStyles.TomTomLayerRole.PARK_FILL ->
                                layer.setProperties(fillColor(palette.park))
                            SahlMapStyles.TomTomLayerRole.PARK_DEEP_FILL ->
                                layer.setProperties(fillColor(palette.parkDeep))
                            SahlMapStyles.TomTomLayerRole.SAND_FILL ->
                                layer.setProperties(fillColor(palette.landSand))
                            SahlMapStyles.TomTomLayerRole.LAND_FILL -> {
                                val landColor = when (layer.id) {
                                    "landuse-commercial" -> palette.landSand
                                    "landuse-civic", "aeroway-area" -> palette.landCivic
                                    else -> palette.land
                                }
                                layer.setProperties(fillColor(landColor))
                            }
                            SahlMapStyles.TomTomLayerRole.BUILDING_FOOTPRINT -> {
                                if (buildingSourceId == null && !srcLayer.isNullOrBlank()) {
                                    val srcId = runCatching { layer.sourceId }.getOrNull()
                                    if (!srcId.isNullOrBlank()) {
                                        buildingSourceId = srcId
                                        buildingSourceLayer = srcLayer
                                    }
                                }
                                layer.setProperties(fillColor(palette.building))
                            }
                            else -> Unit
                        }
                    }
                    is LineLayer -> {
                        val srcLayer = runCatching { layer.sourceLayer }.getOrNull()
                        val role = SahlMapStyles.classifyTomTomLayer(
                            layerId = layer.id,
                            layerType = "line",
                            sourceLayer = srcLayer
                        )
                        val lowerId = layer.id.lowercase(Locale.ROOT)
                        when (role) {
                            SahlMapStyles.TomTomLayerRole.ROAD_MOTORWAY_LINE ->
                                layer.setProperties(lineColor(palette.roadMotorway))
                            SahlMapStyles.TomTomLayerRole.ROAD_MAJOR_LINE -> {
                                val isSecondary = lowerId.contains("secondary")
                                layer.setProperties(lineColor(if (isSecondary) palette.roadSecondary else palette.roadPrimary))
                            }
                            SahlMapStyles.TomTomLayerRole.ROAD_MINOR_LINE -> {
                                val isService = lowerId.contains("service")
                                layer.setProperties(lineColor(if (isService) palette.roadService else palette.roadMinor))
                            }
                            SahlMapStyles.TomTomLayerRole.ROAD_CASING_LINE -> {
                                val isMotorwayCasing = lowerId.contains("motorway") ||
                                    lowerId.contains("highway") ||
                                    lowerId.contains("trunk")
                                layer.setProperties(lineColor(if (isMotorwayCasing) palette.roadMotorwayCasing else palette.roadCasing))
                            }
                            else -> Unit
                        }
                    }
                }
            }
        }

        if (addTomTom3dBuildings &&
            !hasExisting3dBuildings &&
            !buildingSourceId.isNullOrBlank() &&
            !buildingSourceLayer.isNullOrBlank() &&
            style.getLayer(SahlMapStyles.TOMTOM_BUILDING_3D_LAYER_ID) == null
        ) {
            runCatching {
                val extrusion = FillExtrusionLayer(
                    SahlMapStyles.TOMTOM_BUILDING_3D_LAYER_ID,
                    buildingSourceId!!
                ).apply {
                    sourceLayer = buildingSourceLayer!!
                    minZoom = 14.0f
                    setProperties(
                        fillExtrusionColor(
                            Expression.interpolate(
                                Expression.linear(),
                                Expression.coalesce(
                                    Expression.get("render_height"),
                                    Expression.get("height"),
                                    Expression.literal(12.0)
                                ),
                                Expression.stop(0.0, Expression.color(Color.parseColor(palette.building))),
                                Expression.stop(40.0, Expression.color(Color.parseColor(palette.buildingMid))),
                                Expression.stop(150.0, Expression.color(Color.parseColor(palette.buildingHigh)))
                            )
                        ),
                        fillExtrusionHeight(
                            Expression.min(
                                Expression.literal(125.0),
                                Expression.product(
                                    Expression.literal(0.65),
                                    Expression.coalesce(
                                        Expression.get("height"),
                                        Expression.get("render_height"),
                                        Expression.literal(12.0)
                                    )
                                )
                            )
                        ),
                        fillExtrusionBase(
                            Expression.coalesce(
                                Expression.get("min_height"),
                                Expression.get("render_min_height"),
                                Expression.literal(0.0)
                            )
                        ),
                        fillExtrusionOpacity(
                            Expression.interpolate(
                                Expression.linear(),
                                Expression.zoom(),
                                Expression.stop(14.0, 0.0),
                                Expression.stop(15.2, if (isDark) 0.48 else 0.44),
                                Expression.stop(18.5, if (isDark) 0.32 else 0.28)
                            )
                        ),
                        fillExtrusionVerticalGradient(true)
                    )
                }
                val anchor = extrusionAnchorCandidates.firstOrNull { style.getLayer(it) != null }
                    ?: resolveFallbackAnchor(style)
                if (anchor != null && style.getLayer(anchor) != null) {
                    style.addLayerBelow(extrusion, anchor)
                } else {
                    style.addLayer(extrusion)
                }
            }
        }
        onAfterPalette(style)
    }
}
