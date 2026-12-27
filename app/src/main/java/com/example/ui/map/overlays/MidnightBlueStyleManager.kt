package com.example.ui.map.overlays

import android.graphics.Color
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.BackgroundLayer
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.light.Position

/**
 * Restyles the loaded OpenFreeMap Liberty vector style (`https://tiles.openfreemap.org/styles/liberty`)
 * in-place into the Midnight Blue 3D theme without duplicating building layers or inventing heights.
 */
object MidnightBlueStyleManager {
    const val LIBERTY_STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

    // Exact Midnight Blue 3D color palette
    private val BG_NAVY = Color.parseColor("#071426")
    private val CITY_SURFACE = Color.parseColor("#09192E")
    private val LANDUSE_SURFACE = Color.parseColor("#0B1E36")
    private val WATER_COLOR = Color.parseColor("#071F38")
    private val WATERWAY_LINE = Color.parseColor("#0C2B4B")
    private val PARK_GREEN = Color.parseColor("#0B2524")
    private val PARK_OUTLINE = Color.parseColor("#0E302E")
    private val WOOD_GREEN = Color.parseColor("#091E20")
    private val STREET_MINOR = Color.parseColor("#172B45")
    private val STREET_MAJOR = Color.parseColor("#263D59")
    private val STREET_CASING = Color.parseColor("#0E1E33")
    private val RAIL_COLOR = Color.parseColor("#1B3250")
    private val BOUNDARY_COLOR = Color.parseColor("#244266")

    private val BUILDING_BASE = Color.parseColor("#102943") // darker sides & footprint
    private val BUILDING_TOP = Color.parseColor("#193653") // upper body / roof mass
    private val BUILDING_OUTLINE = Color.parseColor("#1F3F60")

    private val LABEL_TEXT = Color.parseColor("#9DB4CF")
    private val LABEL_MAJOR = Color.parseColor("#C6D8EC")
    private val LABEL_HALO = Color.parseColor("#071426")

    private val LIGHT_COLOR = Color.parseColor("#7FA6D1")

    // BL BUS Light Neutral Palette adapted for OpenFreeMap Liberty
    private val L_BG = Color.parseColor("#EEF1F4")
    private val L_CITY_SURFACE = Color.parseColor("#F1F3F5")
    private val L_LANDUSE_SURFACE = Color.parseColor("#E9EDF1")
    private val L_WATER_COLOR = Color.parseColor("#BEE0F5")
    private val L_WATERWAY_LINE = Color.parseColor("#9BCBEA")
    private val L_PARK_GREEN = Color.parseColor("#D9EBD9")
    private val L_PARK_OUTLINE = Color.parseColor("#C1DEC1")
    private val L_WOOD_GREEN = Color.parseColor("#CFE5CF")
    private val L_STREET_MINOR = Color.parseColor("#FFFFFF")
    private val L_STREET_MAJOR = Color.parseColor("#DCE2E8")
    private val L_STREET_CASING = Color.parseColor("#CED6DF")
    private val L_RAIL_COLOR = Color.parseColor("#BCC6D1")
    private val L_BOUNDARY_COLOR = Color.parseColor("#AAB6C2")

    private val L_BUILDING_BASE = Color.parseColor("#E0E5EA")
    private val L_BUILDING_TOP = Color.parseColor("#D2DAE2")
    private val L_BUILDING_OUTLINE = Color.parseColor("#C5CFD9")

    private val L_LABEL_TEXT = Color.parseColor("#546273")
    private val L_LABEL_MAJOR = Color.parseColor("#202B38")
    private val L_LABEL_HALO = Color.parseColor("#FFFFFF")
    private val L_LIGHT_COLOR = Color.parseColor("#FFFFFF")

    fun applyMidnightBlue3D(style: Style): Boolean =
        applyMidnightBlue(style, is3DEnabled = true)

    /**
     * Restyles the existing loaded MapLibre [Style] in-place for either Midnight Blue (dark)
     * or modern Light Neutral (light) without reloading tiles, resetting camera, or touching overlays.
     */
    internal fun shouldSkipOverlayLayer(layerId: String): Boolean =
        layerId.lowercase().startsWith(TransitOverlayManager.LAYER_ID_PREFIX)

    fun applyTheme(style: Style, isDark: Boolean, is3DEnabled: Boolean): Boolean =
        if (isDark) applyMidnightBlue(style, is3DEnabled) else applyLightStyle(style, is3DEnabled)

    fun applyLightStyle(style: Style, is3DEnabled: Boolean): Boolean {
        var styledExisting3DBuildings = false

        style.light?.let { light ->
            light.setAnchor(Property.ANCHOR_MAP)
            light.position = Position(1.25f, 195f, 48f)
            light.setColor(L_LIGHT_COLOR)
            light.intensity = 0.35f
        }

        style.layers.forEach { layer ->
            // Never overwrite BL BUS overlay layers (routes, journey legs, walking paths, gaps, accuracy)
            if (shouldSkipOverlayLayer(layer.id)) return@forEach
            val id = layer.id.lowercase()
            when (layer) {
                is BackgroundLayer -> {
                    layer.setProperties(PropertyFactory.backgroundColor(L_BG))
                }
                is RasterLayer -> {
                    layer.setProperties(
                        PropertyFactory.visibility(Property.NONE),
                        PropertyFactory.rasterOpacity(0f),
                    )
                }
                is FillExtrusionLayer -> {
                    val isBuildingLayer = id.contains("building") ||
                        layer.sourceLayer.equals("building", ignoreCase = true)
                    if (isBuildingLayer) {
                        styledExisting3DBuildings = true
                        layer.minZoom = 14f
                        layer.setProperties(
                            PropertyFactory.visibility(if (is3DEnabled) Property.VISIBLE else Property.NONE),
                            PropertyFactory.fillExtrusionHeight(
                                Expression.coalesce(
                                    Expression.toNumber(Expression.get("render_height")),
                                    Expression.literal(0),
                                )
                            ),
                            PropertyFactory.fillExtrusionBase(
                                Expression.coalesce(
                                    Expression.toNumber(Expression.get("render_min_height")),
                                    Expression.literal(0),
                                )
                            ),
                            PropertyFactory.fillExtrusionColor(
                                Expression.interpolate(
                                    Expression.linear(),
                                    Expression.coalesce(
                                        Expression.toNumber(Expression.get("render_height")),
                                        Expression.literal(0),
                                    ),
                                    Expression.stop(0, Expression.color(L_BUILDING_BASE)),
                                    Expression.stop(12, Expression.color(L_BUILDING_BASE)),
                                    Expression.stop(28, Expression.color(L_BUILDING_TOP)),
                                )
                            ),
                            PropertyFactory.fillExtrusionVerticalGradient(true),
                            PropertyFactory.fillExtrusionOpacity(0.92f),
                        )
                    }
                }
                is FillLayer -> {
                    val srcLayer = layer.sourceLayer.orEmpty().lowercase()
                    when {
                        id == "road_area_pattern" || id == "landcover_wetland" -> {
                            layer.setProperties(PropertyFactory.visibility(Property.NONE))
                        }
                        id.contains("water") || srcLayer == "water" -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(L_WATER_COLOR),
                                PropertyFactory.fillOutlineColor(L_WATER_COLOR),
                            )
                        }
                        id.contains("park") || id.contains("grass") || id.contains("garden") ||
                            id.contains("pitch") || id.contains("cemetery") || id.contains("meadow") ||
                            id.contains("track") -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(L_PARK_GREEN),
                                PropertyFactory.fillOutlineColor(L_PARK_GREEN),
                                PropertyFactory.fillOpacity(0.9f),
                            )
                        }
                        id.contains("wood") || id.contains("forest") || id.contains("scrub") ||
                            id.contains("landcover") -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(L_WOOD_GREEN),
                                PropertyFactory.fillOutlineColor(L_WOOD_GREEN),
                                PropertyFactory.fillOpacity(0.85f),
                            )
                        }
                        id.contains("building") || srcLayer == "building" -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(L_BUILDING_BASE),
                                PropertyFactory.fillOutlineColor(L_BUILDING_OUTLINE),
                                PropertyFactory.fillOpacity(0.9f),
                            )
                        }
                        id.contains("residential") || id.contains("commercial") || id.contains("industrial") ||
                            id.contains("hospital") || id.contains("school") || id.contains("retail") ||
                            srcLayer == "landuse" -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(L_LANDUSE_SURFACE),
                                PropertyFactory.fillOutlineColor(L_LANDUSE_SURFACE),
                                PropertyFactory.fillOpacity(0.75f),
                            )
                        }
                        else -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(L_CITY_SURFACE),
                                PropertyFactory.fillOutlineColor(L_CITY_SURFACE),
                                PropertyFactory.fillOpacity(0.8f),
                            )
                        }
                    }
                }
                is LineLayer -> {
                    val srcLayer = layer.sourceLayer.orEmpty().lowercase()
                    when {
                        id == "park_outline" || srcLayer == "park" -> {
                            layer.setProperties(
                                PropertyFactory.lineColor(L_PARK_OUTLINE),
                                PropertyFactory.lineOpacity(0.65f),
                            )
                        }
                        id.contains("water") || srcLayer == "waterway" -> {
                            layer.setProperties(PropertyFactory.lineColor(L_WATERWAY_LINE))
                        }
                        id.contains("boundary") || srcLayer == "boundary" -> {
                            layer.setProperties(
                                PropertyFactory.lineColor(L_BOUNDARY_COLOR),
                                PropertyFactory.lineOpacity(0.6f),
                            )
                        }
                        id.contains("rail") || id.contains("transit") -> {
                            layer.setProperties(
                                PropertyFactory.lineColor(L_RAIL_COLOR),
                                PropertyFactory.lineOpacity(0.7f),
                            )
                        }
                        id.contains("casing") || id.contains("outline") -> {
                            layer.setProperties(PropertyFactory.lineColor(L_STREET_CASING))
                        }
                        id.contains("motorway") || id.contains("trunk") || id.contains("primary") ||
                            id.contains("secondary") || id.contains("major") || id.contains("highway") -> {
                            layer.setProperties(PropertyFactory.lineColor(L_STREET_MAJOR))
                        }
                        id.contains("road") || id.contains("street") || id.contains("tertiary") ||
                            id.contains("minor") || id.contains("service") || id.contains("residential") ||
                            id.contains("path") || id.contains("foot") || id.contains("track") ||
                            id.contains("bridge") || id.contains("tunnel") || id.contains("link") ||
                            srcLayer == "transportation" -> {
                            layer.setProperties(PropertyFactory.lineColor(L_STREET_MINOR))
                        }
                        id.contains("building") -> {
                            layer.setProperties(PropertyFactory.lineColor(L_BUILDING_OUTLINE))
                        }
                        else -> {
                            layer.setProperties(
                                PropertyFactory.lineColor(L_STREET_MAJOR),
                                PropertyFactory.lineOpacity(0.55f),
                            )
                        }
                    }
                }
                is SymbolLayer -> {
                    val isPlace = id.contains("place") || id.contains("city") || id.contains("town")
                    val isPoi = id.contains("poi") || id.contains("shop") || id.contains("amenity")
                    if (isPoi) {
                        layer.setProperties(PropertyFactory.visibility(Property.NONE))
                    } else {
                        layer.setProperties(
                            PropertyFactory.textColor(if (isPlace) L_LABEL_MAJOR else L_LABEL_TEXT),
                            PropertyFactory.textHaloColor(L_LABEL_HALO),
                            PropertyFactory.textHaloWidth(1.4f),
                            PropertyFactory.iconOpacity(0.55f),
                        )
                    }
                }
            }
        }
        return styledExisting3DBuildings
    }

    fun applyMidnightBlue(style: Style, is3DEnabled: Boolean): Boolean {
        var styledExisting3DBuildings = false

        // Subtle cool moonlight for crisp 3D extrusion shading and side depth
        style.light?.let { light ->
            light.setAnchor(Property.ANCHOR_MAP)
            light.position = Position(1.35f, 210f, 38f)
            light.setColor(LIGHT_COLOR)
            light.intensity = 0.45f
        }

        style.layers.forEach { layer ->
            // Never overwrite BL BUS overlay layers (routes, journey legs, walking paths, gaps, accuracy)
            if (shouldSkipOverlayLayer(layer.id)) return@forEach
            val id = layer.id.lowercase()
            when (layer) {
                is BackgroundLayer -> {
                    layer.setProperties(PropertyFactory.backgroundColor(BG_NAVY))
                }

                is RasterLayer -> {
                    // Hide Liberty's bright daytime natural_earth shaded relief raster at low zooms
                    layer.setProperties(
                        PropertyFactory.visibility(Property.NONE),
                        PropertyFactory.rasterOpacity(0f),
                    )
                }

                is FillExtrusionLayer -> {
                    val isBuildingLayer = id.contains("building") ||
                        layer.sourceLayer.equals("building", ignoreCase = true)
                    if (isBuildingLayer) {
                        styledExisting3DBuildings = true
                        layer.minZoom = 14f
                        layer.setProperties(
                            PropertyFactory.visibility(if (is3DEnabled) Property.VISIBLE else Property.NONE),
                            PropertyFactory.fillExtrusionHeight(
                                Expression.coalesce(
                                    Expression.toNumber(Expression.get("render_height")),
                                    Expression.literal(0),
                                )
                            ),
                            PropertyFactory.fillExtrusionBase(
                                Expression.coalesce(
                                    Expression.toNumber(Expression.get("render_min_height")),
                                    Expression.literal(0),
                                )
                            ),
                            PropertyFactory.fillExtrusionColor(
                                Expression.interpolate(
                                    Expression.linear(),
                                    Expression.coalesce(
                                        Expression.toNumber(Expression.get("render_height")),
                                        Expression.literal(0),
                                    ),
                                    Expression.stop(0, Expression.color(BUILDING_BASE)),
                                    Expression.stop(12, Expression.color(BUILDING_BASE)),
                                    Expression.stop(28, Expression.color(BUILDING_TOP)),
                                )
                            ),
                            PropertyFactory.fillExtrusionVerticalGradient(true),
                            PropertyFactory.fillExtrusionOpacity(0.94f),
                        )
                    }
                }

                is FillLayer -> {
                    val srcLayer = layer.sourceLayer.orEmpty().lowercase()
                    when {
                        // Hide sprite-pattern fill layers whose bright textures override fill-color
                        id == "road_area_pattern" || id == "landcover_wetland" -> {
                            layer.setProperties(PropertyFactory.visibility(Property.NONE))
                        }
                        id.contains("water") || srcLayer == "water" -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(WATER_COLOR),
                                PropertyFactory.fillOutlineColor(WATER_COLOR),
                            )
                        }
                        id.contains("park") || id.contains("grass") || id.contains("garden") ||
                            id.contains("pitch") || id.contains("cemetery") || id.contains("meadow") ||
                            id.contains("track") -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(PARK_GREEN),
                                PropertyFactory.fillOutlineColor(PARK_GREEN),
                                PropertyFactory.fillOpacity(0.85f),
                            )
                        }
                        id.contains("wood") || id.contains("forest") || id.contains("scrub") ||
                            id.contains("landcover") -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(WOOD_GREEN),
                                PropertyFactory.fillOutlineColor(WOOD_GREEN),
                                PropertyFactory.fillOpacity(0.82f),
                            )
                        }
                        id.contains("building") || srcLayer == "building" -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(BUILDING_BASE),
                                PropertyFactory.fillOutlineColor(BUILDING_OUTLINE),
                                PropertyFactory.fillOpacity(0.88f),
                            )
                        }
                        id.contains("residential") || id.contains("commercial") || id.contains("industrial") ||
                            id.contains("hospital") || id.contains("school") || id.contains("retail") ||
                            srcLayer == "landuse" -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(LANDUSE_SURFACE),
                                PropertyFactory.fillOutlineColor(LANDUSE_SURFACE),
                                PropertyFactory.fillOpacity(0.68f),
                            )
                        }
                        else -> {
                            layer.setProperties(
                                PropertyFactory.fillColor(CITY_SURFACE),
                                PropertyFactory.fillOutlineColor(CITY_SURFACE),
                                PropertyFactory.fillOpacity(0.75f),
                            )
                        }
                    }
                }

                is LineLayer -> {
                    val srcLayer = layer.sourceLayer.orEmpty().lowercase()
                    when {
                        id == "park_outline" || srcLayer == "park" -> {
                            layer.setProperties(
                                PropertyFactory.lineColor(PARK_OUTLINE),
                                PropertyFactory.lineOpacity(0.55f),
                            )
                        }
                        id.contains("water") || srcLayer == "waterway" -> {
                            layer.setProperties(PropertyFactory.lineColor(WATERWAY_LINE))
                        }
                        id.contains("boundary") || srcLayer == "boundary" -> {
                            layer.setProperties(
                                PropertyFactory.lineColor(BOUNDARY_COLOR),
                                PropertyFactory.lineOpacity(0.65f),
                            )
                        }
                        id.contains("rail") || id.contains("transit") -> {
                            layer.setProperties(
                                PropertyFactory.lineColor(RAIL_COLOR),
                                PropertyFactory.lineOpacity(0.7f),
                            )
                        }
                        id.contains("casing") || id.contains("outline") -> {
                            layer.setProperties(PropertyFactory.lineColor(STREET_CASING))
                        }
                        id.contains("motorway") || id.contains("trunk") || id.contains("primary") ||
                            id.contains("secondary") || id.contains("major") || id.contains("highway") -> {
                            layer.setProperties(PropertyFactory.lineColor(STREET_MAJOR))
                        }
                        id.contains("road") || id.contains("street") || id.contains("tertiary") ||
                            id.contains("minor") || id.contains("service") || id.contains("residential") ||
                            id.contains("path") || id.contains("foot") || id.contains("track") ||
                            id.contains("bridge") || id.contains("tunnel") || id.contains("link") ||
                            srcLayer == "transportation" -> {
                            layer.setProperties(PropertyFactory.lineColor(STREET_MINOR))
                        }
                        id.contains("building") -> {
                            layer.setProperties(PropertyFactory.lineColor(BUILDING_OUTLINE))
                        }
                        else -> {
                            layer.setProperties(
                                PropertyFactory.lineColor(STREET_MINOR),
                                PropertyFactory.lineOpacity(0.55f),
                            )
                        }
                    }
                }

                is SymbolLayer -> {
                    val isPlace = id.contains("place") || id.contains("city") || id.contains("town")
                    val isPoi = id.contains("poi") || id.contains("shop") || id.contains("amenity")
                    if (isPoi) {
                        // Hide noisy commercial POIs so transit routes, stops & buses stand out
                        layer.setProperties(PropertyFactory.visibility(Property.NONE))
                    } else {
                        layer.setProperties(
                            PropertyFactory.textColor(if (isPlace) LABEL_MAJOR else LABEL_TEXT),
                            PropertyFactory.textHaloColor(LABEL_HALO),
                            PropertyFactory.textHaloWidth(1.2f),
                            PropertyFactory.iconOpacity(0.45f),
                        )
                    }
                }
            }
        }
        return styledExisting3DBuildings
    }

    /**
     * Toggles existing 3D building extrusion layers in-place without reloading the style,
     * preserving all transit routes, stops, buses, walking paths, and user GPS markers.
     */
    fun set3DBuildingsVisible(style: Style, visible: Boolean) {
        val targetVisibility = if (visible) Property.VISIBLE else Property.NONE
        style.layers.forEach { layer ->
            if (layer is FillExtrusionLayer) {
                val id = layer.id.lowercase()
                val isBuildingLayer = id.contains("building") ||
                    layer.sourceLayer.equals("building", ignoreCase = true)
                if (isBuildingLayer) {
                    layer.setProperties(PropertyFactory.visibility(targetVisibility))
                }
            }
        }
    }
}
