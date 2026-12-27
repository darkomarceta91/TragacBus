package com.example.ui.map.overlays

import android.content.Context
import android.graphics.Color
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.GeoCoord
import com.example.data.model.LocationState
import com.example.data.model.WalkingLeg
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.cos
import kotlin.math.sin

/**
 * Manages all BL BUS GeoJSON sources and layers stacked cleanly ABOVE the 3D building layer.
 * Layer order (bottom -> top):
 * 1. Route way segments (separate LineStrings — never merged)
 * 2. User GPS accuracy polygon + border
 * 3. Bus stops (subtle light blue circles; selected stop highlighted)
 * 4. User GPS location blue dot + halo
 * 5. Bus bearing arrows (map-aligned so GPS heading stays accurate during map rotation)
 * 6. Live bus pills (viewport-aligned so line codes stay crisp & upright at 45° tilt)
 */
object TransitOverlayManager {
    const val LAYER_ID_PREFIX = "blbus_"

    const val ROUTES_SOURCE_ID = "blbus_routes_source"
    const val ROUTES_CASING_LAYER_ID = "blbus_routes_casing_layer"
    const val ROUTES_LINE_LAYER_ID = "blbus_routes_line_layer"

    const val ACCURACY_SOURCE_ID = "blbus_accuracy_source"
    const val ACCURACY_FILL_LAYER_ID = "blbus_accuracy_fill_layer"
    const val ACCURACY_LINE_LAYER_ID = "blbus_accuracy_line_layer"

    const val STOPS_SOURCE_ID = "blbus_stops_source"
    const val STOPS_HALO_LAYER_ID = "blbus_stops_halo_layer"
    const val STOPS_LAYER_ID = "blbus_stops_layer"

    const val USER_LOC_SOURCE_ID = "blbus_user_loc_source"
    const val USER_LOC_HALO_LAYER_ID = "blbus_user_loc_halo_layer"
    const val USER_LOC_DOT_LAYER_ID = "blbus_user_loc_dot_layer"

    const val BUS_ARROWS_SOURCE_ID = "blbus_bus_arrows_source"
    const val BUS_ARROWS_LAYER_ID = "blbus_bus_arrows_layer"

    const val BUSES_SOURCE_ID = "blbus_buses_source"
    const val BUSES_LAYER_ID = "blbus_buses_layer"

    const val WALK_PATHS_SOURCE_ID = "blbus_walk_paths_source"
    const val WALK_PATHS_CASING_LAYER_ID = "blbus_walk_paths_casing_layer"
    const val WALK_PATHS_LAYER_ID = "blbus_walk_paths_layer"
    const val WALK_DEST_SOURCE_ID = "blbus_walk_dest_source"
    const val WALK_DEST_CASING_LAYER_ID = "blbus_walk_dest_casing_layer"
    const val WALK_DEST_LAYER_ID = "blbus_walk_dest_layer"
    const val TRANSFER_WALK_SOURCE_ID = "blbus_transfer_walk_source"
    const val TRANSFER_WALK_CASING_LAYER_ID = "blbus_transfer_walk_casing_layer"
    const val TRANSFER_WALK_LAYER_ID = "blbus_transfer_walk_layer"

    const val JOURNEY_LEGS_SOURCE_ID = "blbus_journey_legs_source"
    const val JOURNEY_APPROACH_CASING_LAYER_ID = "blbus_journey_approach_casing_layer"
    const val JOURNEY_APPROACH_LINE_LAYER_ID = "blbus_journey_approach_line_layer"
    const val JOURNEY_LEGS_CASING_LAYER_ID = "blbus_journey_legs_casing_layer"
    const val JOURNEY_LEGS_LINE_LAYER_ID = "blbus_journey_legs_line_layer"
    const val JOURNEY_LEGS_DASH_LAYER_ID = "blbus_journey_legs_dash_layer"

    const val DEST_PIN_SOURCE_ID = "blbus_dest_pin_source"
    const val DEST_PIN_HALO_LAYER_ID = "blbus_dest_pin_halo_layer"
    const val DEST_PIN_DOT_LAYER_ID = "blbus_dest_pin_dot_layer"

    const val DEBUG_GAP_SOURCE_ID = "blbus_debug_gap_source"
    const val DEBUG_GAP_COMP_LAYER_ID = "blbus_debug_gap_comp_layer"
    const val DEBUG_GAP_BRIDGE_LAYER_ID = "blbus_debug_gap_bridge_layer"
    const val DEBUG_GAP_POINTS_LAYER_ID = "blbus_debug_gap_points_layer"

    const val PROP_TRACKER_ID = "tracker_id"
    const val PROP_STOP_ID = "stop_id"
    const val PROP_SPRITE_ID = "sprite_id"
    const val PROP_LINE_COLOR = "line_color"
    const val PROP_LINE_CODE = "line_code"
    const val PROP_SEGMENT_ID = "segment_id"
    const val PROP_DIRECTION_HINT = "direction_hint"
    const val PROP_SELECTED = "selected"
    const val PROP_FILTERED = "filtered"
    const val PROP_BEARING = "bearing"
    const val PROP_LEG_INDEX = "leg_index"
    const val PROP_STOP_ROLE = "stop_role" // 0=normal, 1=selected/board/alight, 2=transfer, 3=tracked target stop, 4=alternative boarding stop
    const val PROP_USER_STALE = "user_stale" // 0=fresh GPS, 1=stale GPS
    const val PROP_DEBUG_KIND = "debug_kind" // comp_0, comp_1, gap_line, gap_pt
    const val PROP_ROUTE_DIMMED = "route_dimmed" // 0=primary/relevant, 1=secondary dimmed option
    const val PROP_ROUTE_PART = "route_part"     // "approach_route" or "journey_route"
    const val ROUTE_PART_APPROACH = "approach_route"
    const val ROUTE_PART_JOURNEY = "journey_route"

    const val APPROACH_LINE_OPACITY_DARK = 0.26f
    const val APPROACH_LINE_OPACITY_LIGHT = 0.28f
    const val JOURNEY_LINE_OPACITY = 1.0f

    /** Internal read-only diagnostic snapshot for the last GeoJSON pushed to [ROUTES_SOURCE_ID]. */
    data class RouteRenderDiagnostic(
        val lineCode: String,
        val segmentCount: Int,
        val featureCount: Int,
        val coordinateCount: Int,
        val directionCount: Int,
        val isValid: Boolean,
        val completeness: com.example.data.model.RouteCompleteness,
    )

    @Volatile
    var lastRouteDiagnostics: Map<String, RouteRenderDiagnostic> = emptyMap()
        private set

    @Volatile
    var lastUploadedRouteFeatureCount: Int = 0
        private set

    @Volatile
    var lastUploadedRouteCoordCount: Int = 0
        private set

    /**
     * Adjusts overlay casings, stop borders, and halos in-place when switching between
     * Light and Dark themes without removing layers, reloading sources, or losing markers.
     * Also explicitly preserves route color expressions and visibility on route line layers.
     */
    fun applyTheme(style: Style, isDark: Boolean) {
        val routeCasing = if (isDark) Color.parseColor("#040B16") else Color.parseColor("#1E293B")
        val routeCasingOpacity = if (isDark) 0.90f else 0.58f
        val journeyCasing = if (isDark) Color.parseColor("#040B16") else Color.parseColor("#0F172A")
        val normalStopColor = if (isDark) Color.parseColor("#7CC4FA") else Color.parseColor("#2878C7")
        val normalStopStroke = if (isDark) Color.parseColor("#071426") else Color.WHITE
        val walkCasing = if (isDark) Color.parseColor("#071426") else Color.parseColor("#FFFFFF")
        val walkBoardColor = if (isDark) Color.parseColor("#5EEAD4") else Color.parseColor("#0D9488")
        val walkDestColor = if (isDark) Color.parseColor("#34D399") else Color.parseColor("#059669")

        (style.getLayer(ROUTES_CASING_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.lineColor(routeCasing),
            PropertyFactory.lineWidth(
                Expression.match(
                    Expression.get(PROP_ROUTE_DIMMED),
                    Expression.literal(1), Expression.literal(5.0f),
                    Expression.literal(7.8f),
                )
            ),
            PropertyFactory.lineOpacity(
                Expression.match(
                    Expression.get(PROP_ROUTE_DIMMED),
                    Expression.literal(1), Expression.literal(0.28f),
                    Expression.literal(routeCasingOpacity),
                )
            ),
        )
        (style.getLayer(ROUTES_LINE_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.lineColor(Expression.get(PROP_LINE_COLOR)),
            PropertyFactory.lineWidth(
                Expression.match(
                    Expression.get(PROP_ROUTE_DIMMED),
                    Expression.literal(1), Expression.literal(2.8f),
                    Expression.literal(4.6f),
                )
            ),
            PropertyFactory.lineOpacity(
                Expression.match(
                    Expression.get(PROP_ROUTE_DIMMED),
                    Expression.literal(1), Expression.literal(0.35f),
                    Expression.literal(0.98f),
                )
            ),
        )
        val approachCasingOpacity = if (isDark) 0.12f else 0.08f
        val approachLineOpacity = if (isDark) APPROACH_LINE_OPACITY_DARK else APPROACH_LINE_OPACITY_LIGHT
        val activeJourneyCasing = if (isDark) Color.parseColor("#FFFFFF") else Color.parseColor("#0F172A")
        (style.getLayer(JOURNEY_APPROACH_CASING_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.lineColor(journeyCasing),
            PropertyFactory.lineWidth(4.6f),
            PropertyFactory.lineOpacity(approachCasingOpacity),
        )
        (style.getLayer(JOURNEY_APPROACH_LINE_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.lineColor(Expression.get(PROP_LINE_COLOR)),
            PropertyFactory.lineWidth(2.9f),
            PropertyFactory.lineOpacity(approachLineOpacity),
        )
        (style.getLayer(JOURNEY_LEGS_CASING_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.lineColor(activeJourneyCasing),
            PropertyFactory.lineWidth(14.0f),
            PropertyFactory.lineOpacity(0.92f),
        )
        (style.getLayer(JOURNEY_LEGS_LINE_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.visibility(Property.VISIBLE),
            PropertyFactory.lineColor(Expression.get(PROP_LINE_COLOR)),
            PropertyFactory.lineWidth(8.6f),
            PropertyFactory.lineOpacity(JOURNEY_LINE_OPACITY),
        )
        (style.getLayer(WALK_PATHS_CASING_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.lineColor(walkCasing),
        )
        (style.getLayer(WALK_PATHS_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.lineColor(walkBoardColor),
        )
        (style.getLayer(WALK_DEST_CASING_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.lineColor(walkCasing),
        )
        (style.getLayer(WALK_DEST_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.lineColor(walkDestColor),
        )
        (style.getLayer(TRANSFER_WALK_CASING_LAYER_ID) as? LineLayer)?.setProperties(
            PropertyFactory.lineColor(walkCasing),
        )
        (style.getLayer(STOPS_LAYER_ID) as? CircleLayer)?.setProperties(
            PropertyFactory.circleColor(
                Expression.match(
                    Expression.get(PROP_STOP_ROLE),
                    Expression.literal(4), Expression.color(Color.parseColor("#14B8A6")),
                    Expression.literal(3), Expression.color(Color.parseColor("#0EA5E9")),
                    Expression.literal(2), Expression.color(Color.parseColor("#D99022")),
                    Expression.literal(1), Expression.color(Color.parseColor("#2878C7")),
                    Expression.color(normalStopColor),
                )
            ),
            PropertyFactory.circleStrokeColor(
                Expression.match(
                    Expression.get(PROP_STOP_ROLE),
                    Expression.literal(4), Expression.color(Color.WHITE),
                    Expression.literal(3), Expression.color(Color.WHITE),
                    Expression.literal(2), Expression.color(Color.WHITE),
                    Expression.literal(1), Expression.color(Color.WHITE),
                    Expression.color(normalStopStroke),
                )
            ),
        )
    }

    fun ensureLayers(context: Context, style: Style) {
        if (style.getSource(ROUTES_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(ROUTES_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                LineLayer(ROUTES_CASING_LAYER_ID, ROUTES_SOURCE_ID).withProperties(
                    PropertyFactory.visibility(Property.VISIBLE),
                    PropertyFactory.lineColor(Color.parseColor("#040B16")),
                    PropertyFactory.lineWidth(
                        Expression.match(
                            Expression.get(PROP_ROUTE_DIMMED),
                            Expression.literal(1), Expression.literal(5.0f),
                            Expression.literal(7.8f),
                        )
                    ),
                    PropertyFactory.lineOpacity(
                        Expression.match(
                            Expression.get(PROP_ROUTE_DIMMED),
                            Expression.literal(1), Expression.literal(0.28f),
                            Expression.literal(0.85f),
                        )
                    ),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addLayer(
                LineLayer(ROUTES_LINE_LAYER_ID, ROUTES_SOURCE_ID).withProperties(
                    PropertyFactory.visibility(Property.VISIBLE),
                    PropertyFactory.lineColor(Expression.get(PROP_LINE_COLOR)),
                    PropertyFactory.lineWidth(
                        Expression.match(
                            Expression.get(PROP_ROUTE_DIMMED),
                            Expression.literal(1), Expression.literal(2.8f),
                            Expression.literal(4.6f),
                        )
                    ),
                    PropertyFactory.lineOpacity(
                        Expression.match(
                            Expression.get(PROP_ROUTE_DIMMED),
                            Expression.literal(1), Expression.literal(0.35f),
                            Expression.literal(0.98f),
                        )
                    ),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
        }

        if (style.getSource(JOURNEY_LEGS_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(JOURNEY_LEGS_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            // Subtle, thin background geometry for the rest of the route outside the planned ride
            style.addLayer(
                LineLayer(JOURNEY_APPROACH_CASING_LAYER_ID, JOURNEY_LEGS_SOURCE_ID)
                    .withFilter(Expression.eq(Expression.get(PROP_ROUTE_PART), Expression.literal(ROUTE_PART_APPROACH)))
                    .withProperties(
                        PropertyFactory.visibility(Property.VISIBLE),
                        PropertyFactory.lineColor(Color.parseColor("#040B16")),
                        PropertyFactory.lineWidth(4.6f),
                        PropertyFactory.lineOpacity(0.12f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
            )
            style.addLayer(
                LineLayer(JOURNEY_APPROACH_LINE_LAYER_ID, JOURNEY_LEGS_SOURCE_ID)
                    .withFilter(Expression.eq(Expression.get(PROP_ROUTE_PART), Expression.literal(ROUTE_PART_APPROACH)))
                    .withProperties(
                        PropertyFactory.visibility(Property.VISIBLE),
                        PropertyFactory.lineColor(Expression.get(PROP_LINE_COLOR)),
                        PropertyFactory.lineWidth(2.9f),
                        PropertyFactory.lineOpacity(APPROACH_LINE_OPACITY_DARK),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
            )
            // Bold, high-contrast planned ride segment (boarding stop -> alighting stop)
            style.addLayer(
                LineLayer(JOURNEY_LEGS_CASING_LAYER_ID, JOURNEY_LEGS_SOURCE_ID)
                    .withFilter(Expression.neq(Expression.get(PROP_ROUTE_PART), Expression.literal(ROUTE_PART_APPROACH)))
                    .withProperties(
                        PropertyFactory.visibility(Property.VISIBLE),
                        PropertyFactory.lineColor(Color.parseColor("#FFFFFF")),
                        PropertyFactory.lineWidth(14.0f),
                        PropertyFactory.lineOpacity(0.92f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
            )
            // Leg 0 rendered solid; secondary transfer legs get a distinct bright overlay dash
            style.addLayer(
                LineLayer(JOURNEY_LEGS_LINE_LAYER_ID, JOURNEY_LEGS_SOURCE_ID)
                    .withFilter(Expression.neq(Expression.get(PROP_ROUTE_PART), Expression.literal(ROUTE_PART_APPROACH)))
                    .withProperties(
                        PropertyFactory.visibility(Property.VISIBLE),
                        PropertyFactory.lineColor(Expression.get(PROP_LINE_COLOR)),
                        PropertyFactory.lineWidth(8.6f),
                        PropertyFactory.lineOpacity(JOURNEY_LINE_OPACITY),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
            )
            style.addLayer(
                LineLayer(JOURNEY_LEGS_DASH_LAYER_ID, JOURNEY_LEGS_SOURCE_ID)
                    .withFilter(
                        Expression.all(
                            Expression.neq(Expression.get(PROP_ROUTE_PART), Expression.literal(ROUTE_PART_APPROACH)),
                            Expression.gt(Expression.get(PROP_LEG_INDEX), Expression.literal(0)),
                        )
                    )
                    .withProperties(
                        PropertyFactory.lineColor(Color.parseColor("#FFFFFF")),
                        PropertyFactory.lineWidth(2.2f),
                        PropertyFactory.lineDasharray(arrayOf(2.2f, 2.4f)),
                        PropertyFactory.lineOpacity(0.72f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
            )
        }

        if (style.getSource(WALK_PATHS_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(WALK_PATHS_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                LineLayer(WALK_PATHS_CASING_LAYER_ID, WALK_PATHS_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor(Color.parseColor("#FFFFFF")),
                    PropertyFactory.lineWidth(6.8f),
                    PropertyFactory.lineOpacity(0.85f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addLayer(
                LineLayer(WALK_PATHS_LAYER_ID, WALK_PATHS_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor(Color.parseColor("#0D9488")),
                    PropertyFactory.lineWidth(4.2f),
                    PropertyFactory.lineDasharray(arrayOf(1.6f, 1.6f)),
                    PropertyFactory.lineOpacity(0.98f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
        }

        if (style.getSource(WALK_DEST_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(WALK_DEST_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                LineLayer(WALK_DEST_CASING_LAYER_ID, WALK_DEST_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor(Color.parseColor("#FFFFFF")),
                    PropertyFactory.lineWidth(6.8f),
                    PropertyFactory.lineOpacity(0.85f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addLayer(
                LineLayer(WALK_DEST_LAYER_ID, WALK_DEST_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor(Color.parseColor("#059669")),
                    PropertyFactory.lineWidth(4.2f),
                    PropertyFactory.lineDasharray(arrayOf(1.4f, 1.6f)),
                    PropertyFactory.lineOpacity(0.98f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
        }

        if (style.getSource(TRANSFER_WALK_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(TRANSFER_WALK_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                LineLayer(TRANSFER_WALK_CASING_LAYER_ID, TRANSFER_WALK_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor(Color.parseColor("#FFFFFF")),
                    PropertyFactory.lineWidth(6.8f),
                    PropertyFactory.lineOpacity(0.85f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
            style.addLayer(
                LineLayer(TRANSFER_WALK_LAYER_ID, TRANSFER_WALK_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor(Color.parseColor("#F59E0B")),
                    PropertyFactory.lineWidth(4.2f),
                    PropertyFactory.lineDasharray(arrayOf(1.2f, 1.5f)),
                    PropertyFactory.lineOpacity(0.98f),
                    PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                )
            )
        }

        if (style.getSource(ACCURACY_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(ACCURACY_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                FillLayer(ACCURACY_FILL_LAYER_ID, ACCURACY_SOURCE_ID).withProperties(
                    PropertyFactory.fillColor(
                        Expression.match(
                            Expression.get(PROP_USER_STALE),
                            Expression.literal(1), Expression.color(Color.parseColor("#FBBF24")),
                            Expression.color(Color.parseColor("#4AA3FF")),
                        )
                    ),
                    PropertyFactory.fillOpacity(
                        Expression.match(
                            Expression.get(PROP_USER_STALE),
                            Expression.literal(1), Expression.literal(0.11f),
                            Expression.literal(0.18f),
                        )
                    ),
                )
            )
            style.addLayer(
                LineLayer(ACCURACY_LINE_LAYER_ID, ACCURACY_SOURCE_ID).withProperties(
                    PropertyFactory.lineColor(
                        Expression.match(
                            Expression.get(PROP_USER_STALE),
                            Expression.literal(1), Expression.color(Color.parseColor("#FBBF24")),
                            Expression.color(Color.parseColor("#6CB8FF")),
                        )
                    ),
                    PropertyFactory.lineWidth(1.5f),
                    PropertyFactory.lineOpacity(0.62f),
                )
            )
        }

        if (style.getSource(STOPS_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(STOPS_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                CircleLayer(STOPS_HALO_LAYER_ID, STOPS_SOURCE_ID).withProperties(
                    PropertyFactory.circleRadius(
                        Expression.match(
                            Expression.get(PROP_STOP_ROLE),
                            Expression.literal(4), Expression.literal(15f),
                            Expression.literal(3), Expression.literal(20f),
                            Expression.literal(2), Expression.literal(16f),
                            Expression.literal(1), Expression.literal(14f),
                            Expression.literal(0f),
                        )
                    ),
                    PropertyFactory.circleColor(
                        Expression.match(
                            Expression.get(PROP_STOP_ROLE),
                            Expression.literal(4), Expression.color(Color.parseColor("#2DD4BF")),
                            Expression.literal(3), Expression.color(Color.parseColor("#38BDF8")),
                            Expression.literal(2), Expression.color(Color.parseColor("#FBBF24")),
                            Expression.color(Color.parseColor("#4AA3FF")),
                        )
                    ),
                    PropertyFactory.circleOpacity(
                        Expression.match(
                            Expression.get(PROP_STOP_ROLE),
                            Expression.literal(4), Expression.literal(0.32f),
                            Expression.literal(3), Expression.literal(0.46f),
                            Expression.literal(0.38f),
                        )
                    ),
                    PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                )
            )
            style.addLayer(
                CircleLayer(STOPS_LAYER_ID, STOPS_SOURCE_ID).withProperties(
                    PropertyFactory.circleRadius(
                        Expression.match(
                            Expression.get(PROP_STOP_ROLE),
                            Expression.literal(4), Expression.literal(8.2f),
                            Expression.literal(3), Expression.literal(10.8f),
                            Expression.literal(2), Expression.literal(9.2f),
                            Expression.literal(1), Expression.literal(8.5f),
                            Expression.match(
                                Expression.get(PROP_FILTERED),
                                Expression.literal(1), Expression.literal(6.4f),
                                Expression.literal(5.4f),
                            ),
                        )
                    ),
                    PropertyFactory.circleColor(
                        Expression.match(
                            Expression.get(PROP_STOP_ROLE),
                            Expression.literal(4), Expression.color(Color.parseColor("#14B8A6")),
                            Expression.literal(3), Expression.color(Color.parseColor("#0EA5E9")),
                            Expression.literal(2), Expression.color(Color.parseColor("#F59E0B")),
                            Expression.literal(1), Expression.color(Color.parseColor("#4AA3FF")),
                            Expression.color(Color.parseColor("#7CC4FA")),
                        )
                    ),
                    PropertyFactory.circleStrokeWidth(
                        Expression.match(
                            Expression.get(PROP_STOP_ROLE),
                            Expression.literal(4), Expression.literal(2.4f),
                            Expression.literal(3), Expression.literal(3.4f),
                            Expression.literal(2), Expression.literal(2.8f),
                            Expression.literal(1), Expression.literal(2.6f),
                            Expression.literal(1.7f),
                        )
                    ),
                    PropertyFactory.circleStrokeColor(
                        Expression.match(
                            Expression.get(PROP_STOP_ROLE),
                            Expression.literal(3), Expression.color(Color.WHITE),
                            Expression.literal(2), Expression.color(Color.WHITE),
                            Expression.literal(1), Expression.color(Color.WHITE),
                            Expression.color(Color.parseColor("#071426")),
                        )
                    ),
                    PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                )
            )
        }

        if (style.getSource(USER_LOC_SOURCE_ID) == null) {
            listOf(
                false to false,
                false to true,
                true to false,
                true to true,
            ).forEach { (isDark, isStale) ->
                val id = UserMarkerRenderer.spriteId(isDark, isStale)
                if (style.getImage(id) == null) {
                    style.addImage(id, UserMarkerRenderer.renderBitmap(context, isDark, isStale))
                }
            }
            style.addSource(GeoJsonSource(USER_LOC_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                SymbolLayer(USER_LOC_DOT_LAYER_ID, USER_LOC_SOURCE_ID).withProperties(
                    PropertyFactory.iconImage(Expression.get(PROP_SPRITE_ID)),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconSize(1.0f),
                )
            )
        }

        if (style.getSource(BUS_ARROWS_SOURCE_ID) == null) {
            if (style.getImage(BusMarkerRenderer.ARROW_SPRITE_ID) == null) {
                style.addImage(BusMarkerRenderer.ARROW_SPRITE_ID, BusMarkerRenderer.renderArrowBitmap(context))
            }
            style.addSource(GeoJsonSource(BUS_ARROWS_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                SymbolLayer(BUS_ARROWS_LAYER_ID, BUS_ARROWS_SOURCE_ID).withProperties(
                    PropertyFactory.iconImage(BusMarkerRenderer.ARROW_SPRITE_ID),
                    PropertyFactory.iconRotate(Expression.get(PROP_BEARING)),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                )
            )
        }

        if (style.getSource(BUSES_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(BUSES_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                SymbolLayer(BUSES_LAYER_ID, BUSES_SOURCE_ID).withProperties(
                    PropertyFactory.iconImage(Expression.get(PROP_SPRITE_ID)),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                    PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_VIEWPORT),
                    PropertyFactory.iconSize(1.0f),
                )
            )
        }

        if (style.getSource(DEST_PIN_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(DEST_PIN_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                CircleLayer(DEST_PIN_HALO_LAYER_ID, DEST_PIN_SOURCE_ID).withProperties(
                    PropertyFactory.circleRadius(16f),
                    PropertyFactory.circleColor(Color.parseColor("#34D399")),
                    PropertyFactory.circleOpacity(0.28f),
                    PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                )
            )
            style.addLayer(
                CircleLayer(DEST_PIN_DOT_LAYER_ID, DEST_PIN_SOURCE_ID).withProperties(
                    PropertyFactory.circleRadius(7.8f),
                    PropertyFactory.circleColor(Color.parseColor("#10B981")),
                    PropertyFactory.circleStrokeWidth(2.6f),
                    PropertyFactory.circleStrokeColor(Color.WHITE),
                    PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                )
            )
        }

        if (style.getSource(DEBUG_GAP_SOURCE_ID) == null) {
            style.addSource(GeoJsonSource(DEBUG_GAP_SOURCE_ID, FeatureCollection.fromFeatures(emptyArray())))
            style.addLayer(
                LineLayer(DEBUG_GAP_COMP_LAYER_ID, DEBUG_GAP_SOURCE_ID)
                    .withFilter(
                        Expression.any(
                            Expression.eq(Expression.get(PROP_DEBUG_KIND), Expression.literal("comp_0")),
                            Expression.eq(Expression.get(PROP_DEBUG_KIND), Expression.literal("comp_1")),
                        )
                    )
                    .withProperties(
                        PropertyFactory.lineColor(
                            Expression.match(
                                Expression.get(PROP_DEBUG_KIND),
                                Expression.literal("comp_0"), Expression.color(Color.parseColor("#38BDF8")),
                                Expression.color(Color.parseColor("#FB923C")),
                            )
                        ),
                        PropertyFactory.lineWidth(5.0f),
                        PropertyFactory.lineOpacity(0.9f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
            )
            style.addLayer(
                LineLayer(DEBUG_GAP_BRIDGE_LAYER_ID, DEBUG_GAP_SOURCE_ID)
                    .withFilter(Expression.eq(Expression.get(PROP_DEBUG_KIND), Expression.literal("gap_line")))
                    .withProperties(
                        PropertyFactory.lineColor(Color.parseColor("#EF4444")),
                        PropertyFactory.lineWidth(4.5f),
                        PropertyFactory.lineDasharray(arrayOf(1.5f, 1.5f)),
                        PropertyFactory.lineOpacity(1.0f),
                    )
            )
            style.addLayer(
                CircleLayer(DEBUG_GAP_POINTS_LAYER_ID, DEBUG_GAP_SOURCE_ID)
                    .withFilter(Expression.eq(Expression.get(PROP_DEBUG_KIND), Expression.literal("gap_pt")))
                    .withProperties(
                        PropertyFactory.circleRadius(8.0f),
                        PropertyFactory.circleColor(Color.parseColor("#EF4444")),
                        PropertyFactory.circleStrokeWidth(2.4f),
                        PropertyFactory.circleStrokeColor(Color.WHITE),
                        PropertyFactory.circlePitchAlignment(Property.CIRCLE_PITCH_ALIGNMENT_VIEWPORT),
                    )
            )
        }
    }

    private fun isValidRouteCoord(coord: GeoCoord): Boolean =
        coord.lat.isFinite() &&
            coord.lon.isFinite() &&
            coord.lat in 44.50..45.10 &&
            coord.lon in 16.80..17.60

    private fun normalizeColorHex(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.matches(Regex("^#[0-9A-Fa-f]{6}$")) || trimmed.matches(Regex("^#[0-9A-Fa-f]{8}$"))) {
            trimmed
        } else {
            "#2563EB"
        }
    }

    /**
     * Pure GeoJSON builder converting real OSM route way segments into MapLibre Features
     * with strict `[longitude, latitude]` coordinate order, stable feature IDs, and
     * preserved per-direction geometry. Supports both `LineString` (single segment) and
     * `MultiLineString` (multiple segments belonging to the same direction/variant).
     */
    fun buildRoutesFeatureCollection(
        routes: List<BusRoute>,
        dimmedRoutes: List<BusRoute> = emptyList(),
        useMultiLineStringPerDirection: Boolean = false,
    ): FeatureCollection {
        val features = mutableListOf<Feature>()

        fun appendRoute(route: BusRoute, dimmedFlag: Int) {
            val normCode = route.code.trim().uppercase()
            val safeColor = normalizeColorHex(route.colorHex)
            val validSegments = route.ways.mapNotNull { segment ->
                val coords = segment.points
                    .filter(::isValidRouteCoord)
                    .map { Point.fromLngLat(it.lon, it.lat) }
                if (coords.size >= 2) segment to coords else null
            }
            if (validSegments.isEmpty()) return

            if (useMultiLineStringPerDirection) {
                val groupedByDir = validSegments.groupBy { it.first.directionHint?.trim().orEmpty() }
                groupedByDir.entries.forEachIndexed { dirIdx, (dirHint, segList) ->
                    val geom = if (segList.size == 1) {
                        LineString.fromLngLats(segList[0].second)
                    } else {
                        MultiLineString.fromLngLats(segList.map { it.second })
                    }
                    val fid = "route_${normCode}_dir_${dirIdx}_$dimmedFlag"
                    features.add(
                        Feature.fromGeometry(geom, null, fid).apply {
                            addStringProperty(PROP_LINE_CODE, normCode)
                            addStringProperty(PROP_LINE_COLOR, safeColor)
                            addStringProperty(PROP_DIRECTION_HINT, dirHint)
                            addNumberProperty(PROP_ROUTE_DIMMED, dimmedFlag)
                        }
                    )
                }
            } else {
                validSegments.forEachIndexed { segIdx, (segment, coords) ->
                    val fid = "route_${normCode}_${segment.segmentId}_${segIdx}_$dimmedFlag"
                    features.add(
                        Feature.fromGeometry(LineString.fromLngLats(coords), null, fid).apply {
                            addStringProperty(PROP_LINE_CODE, normCode)
                            addStringProperty(PROP_LINE_COLOR, safeColor)
                            addStringProperty(PROP_SEGMENT_ID, segment.segmentId)
                            addStringProperty(PROP_DIRECTION_HINT, segment.directionHint?.trim().orEmpty())
                            addNumberProperty(PROP_ROUTE_DIMMED, dimmedFlag)
                        }
                    )
                }
            }
        }

        // Draw secondary/dimmed routes first so highlighted primary routes always sit cleanly on top
        dimmedRoutes.forEach { appendRoute(it, dimmedFlag = 1) }
        routes.forEach { appendRoute(it, dimmedFlag = 0) }
        return FeatureCollection.fromFeatures(features)
    }

    /** Computes internal read-only render diagnostics from a built GeoJSON [FeatureCollection]. */
    fun inspectRoutesGeoJson(
        routes: List<BusRoute>,
        collection: FeatureCollection,
    ): Map<String, RouteRenderDiagnostic> {
        val featuresByCode = collection.features().orEmpty()
            .filter { (it.getNumberProperty(PROP_ROUTE_DIMMED)?.toInt() ?: 0) == 0 }
            .groupBy { it.getStringProperty(PROP_LINE_CODE)?.trim()?.uppercase().orEmpty() }

        return routes.associate { route ->
            val normCode = route.code.trim().uppercase()
            val feats = featuresByCode[normCode].orEmpty()
            val coordCount = feats.sumOf { feat ->
                when (val g = feat.geometry()) {
                    is LineString -> g.coordinates().size
                    is MultiLineString -> g.coordinates().sumOf { it.size }
                    else -> 0
                }
            }
            val dirs = feats.mapNotNull {
                it.getStringProperty(PROP_DIRECTION_HINT)?.takeIf(String::isNotBlank)
            }.toSet()
            normCode to RouteRenderDiagnostic(
                lineCode = normCode,
                segmentCount = route.ways.count { it.points.size >= 2 },
                featureCount = feats.size,
                coordinateCount = coordCount,
                directionCount = dirs.size,
                isValid = feats.isNotEmpty() && coordCount >= 2,
                completeness = route.completeness,
            )
        }
    }

    fun updateRoutes(
        style: Style,
        routes: List<BusRoute>,
        dimmedRoutes: List<BusRoute> = emptyList(),
    ) {
        val source = style.getSourceAs<GeoJsonSource>(ROUTES_SOURCE_ID) ?: return
        val fc = buildRoutesFeatureCollection(routes, dimmedRoutes)
        val diag = inspectRoutesGeoJson(routes, fc)
        lastRouteDiagnostics = diag
        lastUploadedRouteFeatureCount = fc.features()?.size ?: 0
        lastUploadedRouteCoordCount = diag.values.sumOf { it.coordinateCount }
        source.setGeoJson(fc)
    }

    private val distinctLegFallbackColors = listOf("#38BDF8", "#F97316", "#A78BFA")

    /**
     * Pure GeoJSON builder converting split journey legs into `approach_route` (discreet, transparent)
     * and `journey_route` (full-intensity main segment) features sharing the exact same `line_color`.
     */
    fun buildSplitJourneyFeatureCollection(
        splits: List<com.example.service.SplitJourneyRoute>,
    ): FeatureCollection {
        val features = mutableListOf<Feature>()
        val usedColors = mutableSetOf<String>()

        splits.forEach { split ->
            val baseColor = normalizeColorHex(split.lineColorHex)
            val displayColor = if (usedColors.add(baseColor.uppercase())) {
                baseColor
            } else {
                distinctLegFallbackColors[split.legIndex % distinctLegFallbackColors.size]
            }
            val normCode = split.lineCode.trim().uppercase()

            split.approachPolylines.forEachIndexed { segIdx, poly ->
                val coords = poly.filter(::isValidRouteCoord).map { Point.fromLngLat(it.lon, it.lat) }
                if (coords.size >= 2) {
                    features.add(
                        Feature.fromGeometry(
                            LineString.fromLngLats(coords),
                            null,
                            "approach_${normCode}_${split.legIndex}_$segIdx",
                        ).apply {
                            addStringProperty(PROP_ROUTE_PART, ROUTE_PART_APPROACH)
                            addStringProperty(PROP_LINE_CODE, normCode)
                            addStringProperty(PROP_LINE_COLOR, displayColor)
                            addNumberProperty(PROP_LEG_INDEX, split.legIndex)
                        }
                    )
                }
            }

            split.restOfRoutePolylines.forEachIndexed { segIdx, poly ->
                val coords = poly.filter(::isValidRouteCoord).map { Point.fromLngLat(it.lon, it.lat) }
                if (coords.size >= 2) {
                    features.add(
                        Feature.fromGeometry(
                            LineString.fromLngLats(coords),
                            null,
                            "rest_${normCode}_${split.legIndex}_$segIdx",
                        ).apply {
                            addStringProperty(PROP_ROUTE_PART, ROUTE_PART_APPROACH)
                            addStringProperty(PROP_LINE_CODE, normCode)
                            addStringProperty(PROP_LINE_COLOR, displayColor)
                            addNumberProperty(PROP_LEG_INDEX, split.legIndex)
                        }
                    )
                }
            }

            split.journeyPolylines.forEachIndexed { segIdx, poly ->
                val coords = poly.filter(::isValidRouteCoord).map { Point.fromLngLat(it.lon, it.lat) }
                if (coords.size >= 2) {
                    features.add(
                        Feature.fromGeometry(
                            LineString.fromLngLats(coords),
                            null,
                            "journey_${normCode}_${split.legIndex}_$segIdx",
                        ).apply {
                            addStringProperty(PROP_ROUTE_PART, ROUTE_PART_JOURNEY)
                            addStringProperty(PROP_LINE_CODE, normCode)
                            addStringProperty(PROP_LINE_COLOR, displayColor)
                            addNumberProperty(PROP_LEG_INDEX, split.legIndex)
                        }
                    )
                }
            }
        }
        return FeatureCollection.fromFeatures(features)
    }

    fun updateJourneyLegsSplit(
        style: Style,
        splits: List<com.example.service.SplitJourneyRoute>,
    ) {
        val source = style.getSourceAs<GeoJsonSource>(JOURNEY_LEGS_SOURCE_ID) ?: return
        source.setGeoJson(buildSplitJourneyFeatureCollection(splits))
    }

    fun updateJourneyLegs(style: Style, legs: List<com.example.data.model.TransitLeg>) {
        val source = style.getSourceAs<GeoJsonSource>(JOURNEY_LEGS_SOURCE_ID) ?: return
        val features = mutableListOf<Feature>()
        val usedColors = mutableSetOf<String>()
        legs.forEachIndexed { idx, leg ->
            if (leg.routePolyline.size >= 2) {
                val baseColor = leg.lineColorHex.uppercase()
                val displayColor = if (usedColors.add(baseColor)) {
                    leg.lineColorHex
                } else {
                    distinctLegFallbackColors[idx % distinctLegFallbackColors.size]
                }
                val coords = leg.routePolyline.map { Point.fromLngLat(it.lon, it.lat) }
                features.add(
                    Feature.fromGeometry(
                        LineString.fromLngLats(coords),
                        null,
                        "journey_${leg.lineCode.trim().uppercase()}_${idx}_0",
                    ).apply {
                        addStringProperty(PROP_ROUTE_PART, ROUTE_PART_JOURNEY)
                        addStringProperty(PROP_LINE_CODE, leg.lineCode.trim().uppercase())
                        addStringProperty(PROP_LINE_COLOR, displayColor)
                        addNumberProperty(PROP_LEG_INDEX, idx)
                    }
                )
            }
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    /**
     * Draws ONLY the remaining route polyline between an actively tracked bus and its target stop.
     * Reuses [JOURNEY_LEGS_SOURCE_ID] with `journey_route` styling (zero duplicate layers).
     * Passing an empty polyline cleanly removes the segment (e.g. on arrival, off-route, or X reset).
     */
    fun updateTrackedRemainingSegment(
        style: Style,
        lineCode: String?,
        lineColorHex: String?,
        polyline: List<GeoCoord>,
    ) {
        val source = style.getSourceAs<GeoJsonSource>(JOURNEY_LEGS_SOURCE_ID) ?: return
        val coords = polyline.filter(::isValidRouteCoord).map { Point.fromLngLat(it.lon, it.lat) }
        if (lineCode.isNullOrBlank() || coords.size < 2) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            return
        }
        val normCode = lineCode.trim().uppercase()
        val safeColor = normalizeColorHex(lineColorHex ?: "#2563EB")
        val feat = Feature.fromGeometry(
            LineString.fromLngLats(coords),
            null,
            "tracked_remaining_$normCode",
        ).apply {
            addStringProperty(PROP_ROUTE_PART, ROUTE_PART_JOURNEY)
            addStringProperty(PROP_LINE_CODE, normCode)
            addStringProperty(PROP_LINE_COLOR, safeColor)
            addNumberProperty(PROP_LEG_INDEX, 0)
        }
        source.setGeoJson(FeatureCollection.fromFeatures(listOf(feat)))
    }

    fun updateStops(
        style: Style,
        stops: List<BusStop>,
        selectedStopId: String?,
        isFiltered: Boolean,
        highlightedStopIds: Set<String> = emptySet(),
        transferStopIds: Set<String> = emptySet(),
        trackedStopId: String? = null,
        alternativeStopIds: Set<String> = emptySet(),
    ) {
        val source = style.getSourceAs<GeoJsonSource>(STOPS_SOURCE_ID) ?: return
        val features = stops.map { stop ->
            val role = when {
                stop.id == trackedStopId -> 3
                stop.id in transferStopIds -> 2
                stop.id == selectedStopId || stop.id in highlightedStopIds -> 1
                stop.id in alternativeStopIds -> 4
                else -> 0
            }
            Feature.fromGeometry(Point.fromLngLat(stop.lon, stop.lat)).apply {
                addStringProperty(PROP_STOP_ID, stop.id)
                addNumberProperty(PROP_SELECTED, if (role > 0) 1 else 0)
                addNumberProperty(PROP_STOP_ROLE, role)
                addNumberProperty(PROP_FILTERED, if (isFiltered) 1 else 0)
            }
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    fun updateWalkingPaths(style: Style, legs: List<WalkingLeg>) {
        val source = style.getSourceAs<GeoJsonSource>(WALK_PATHS_SOURCE_ID) ?: return
        val features = legs.mapNotNull { leg ->
            if (leg.polyline.size < 2) return@mapNotNull null
            val coords = leg.polyline.map { Point.fromLngLat(it.lon, it.lat) }
            Feature.fromGeometry(LineString.fromLngLats(coords))
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    fun updateWalkToDestPaths(style: Style, legs: List<WalkingLeg>) {
        val source = style.getSourceAs<GeoJsonSource>(WALK_DEST_SOURCE_ID) ?: return
        val features = legs.mapNotNull { leg ->
            if (leg.polyline.size < 2) return@mapNotNull null
            val coords = leg.polyline.map { Point.fromLngLat(it.lon, it.lat) }
            Feature.fromGeometry(LineString.fromLngLats(coords))
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    fun updateTransferWalkPaths(style: Style, legs: List<WalkingLeg>) {
        val source = style.getSourceAs<GeoJsonSource>(TRANSFER_WALK_SOURCE_ID) ?: return
        val features = legs.mapNotNull { leg ->
            if (leg.polyline.size < 2) return@mapNotNull null
            val coords = leg.polyline.map { Point.fromLngLat(it.lon, it.lat) }
            Feature.fromGeometry(LineString.fromLngLats(coords))
        }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    fun updateDestinationMarker(style: Style, destination: GeoCoord?) {
        val source = style.getSourceAs<GeoJsonSource>(DEST_PIN_SOURCE_ID) ?: return
        if (destination == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            return
        }
        source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(destination.lon, destination.lat)))
    }

    /**
     * Visualizes disconnected route components (e.g. Route 13B) and their exact break
     * in DEBUG mode only, without modifying or bridging the transit graph.
     */
    fun updateDebugRouteGap(
        style: Style,
        gap: com.example.service.RouteGapDiagnostic?,
        visible: Boolean,
    ) {
        val source = style.getSourceAs<GeoJsonSource>(DEBUG_GAP_SOURCE_ID) ?: return
        if (!visible || gap == null) {
            source.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            return
        }
        val features = mutableListOf<Feature>()
        gap.componentSegments.forEachIndexed { compIdx, segs ->
            val kind = if (compIdx == 0) "comp_0" else "comp_1"
            segs.forEach { seg ->
                if (seg.points.size >= 2) {
                    val coords = seg.points.map { Point.fromLngLat(it.lon, it.lat) }
                    features.add(
                        Feature.fromGeometry(LineString.fromLngLats(coords)).apply {
                            addStringProperty(PROP_DEBUG_KIND, kind)
                        }
                    )
                }
            }
        }
        features.add(
            Feature.fromGeometry(
                LineString.fromLngLats(
                    listOf(
                        Point.fromLngLat(gap.fromCoord.lon, gap.fromCoord.lat),
                        Point.fromLngLat(gap.toCoord.lon, gap.toCoord.lat),
                    )
                )
            ).apply {
                addStringProperty(PROP_DEBUG_KIND, "gap_line")
            }
        )
        features.add(
            Feature.fromGeometry(Point.fromLngLat(gap.fromCoord.lon, gap.fromCoord.lat)).apply {
                addStringProperty(PROP_DEBUG_KIND, "gap_pt")
            }
        )
        features.add(
            Feature.fromGeometry(Point.fromLngLat(gap.toCoord.lon, gap.toCoord.lat)).apply {
                addStringProperty(PROP_DEBUG_KIND, "gap_pt")
            }
        )
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    fun updateUserLocation(
        context: Context? = null,
        style: Style,
        locationState: LocationState,
        isStale: Boolean = false,
        isDark: Boolean = false,
    ) {
        val locSource = style.getSourceAs<GeoJsonSource>(USER_LOC_SOURCE_ID) ?: return
        val accSource = style.getSourceAs<GeoJsonSource>(ACCURACY_SOURCE_ID) ?: return
        val lat = locationState.lat
        val lon = locationState.lon
        if (!locationState.hasPermission || !locationState.isGpsEnabled || lat == null || lon == null) {
            locSource.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            accSource.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            return
        }

        val spriteId = UserMarkerRenderer.spriteId(isDark, isStale)
        if (context != null && style.getImage(spriteId) == null) {
            style.addImage(spriteId, UserMarkerRenderer.renderBitmap(context, isDark, isStale))
        }
        val staleFlag = if (isStale) 1 else 0
        locSource.setGeoJson(
            Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply {
                addNumberProperty(PROP_USER_STALE, staleFlag)
                addStringProperty(PROP_SPRITE_ID, spriteId)
            }
        )
        val radiusMeters = (locationState.accuracyMeters ?: 28f).coerceIn(10f, 250f).toDouble()
        accSource.setGeoJson(
            Feature.fromGeometry(buildCirclePolygon(lat, lon, radiusMeters)).apply {
                addNumberProperty(PROP_USER_STALE, staleFlag)
            }
        )
    }

    fun updateBuses(
        context: Context,
        style: Style,
        vehicles: List<BusVehicle>,
        selectedTrackerId: String?,
        trackedTrackerId: String? = null,
        staleTrackerIds: Set<String> = emptySet(),
    ) {
        val busSource = style.getSourceAs<GeoJsonSource>(BUSES_SOURCE_ID) ?: return
        val arrowSource = style.getSourceAs<GeoJsonSource>(BUS_ARROWS_SOURCE_ID)

        val busFeatures = mutableListOf<Feature>()
        val arrowFeatures = mutableListOf<Feature>()

        // Deduplicate strictly by trackerId and render tracked/selected buses last so they sit visually on top
        val orderedVehicles = vehicles
            .filter { com.example.service.BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon) }
            .distinctBy { it.trackerId }
            .sortedBy {
                when (it.trackerId) {
                    trackedTrackerId -> 2
                    selectedTrackerId -> 1
                    else -> 0
                }
            }

        orderedVehicles.forEach { bus ->
            val isTracked = bus.trackerId == trackedTrackerId
            val isSelected = bus.trackerId == selectedTrackerId
            val isStale = bus.trackerId in staleTrackerIds
            val id = BusMarkerRenderer.spriteId(bus.line, bus.colorHex, isSelected, isTracked, isStale)
            if (style.getImage(id) == null) {
                style.addImage(
                    id,
                    BusMarkerRenderer.renderBitmap(
                        context = context,
                        lineCode = bus.line,
                        colorHex = bus.colorHex,
                        isSelected = isSelected,
                        isTracked = isTracked,
                        isStale = isStale,
                    ),
                )
            }
            val point = Point.fromLngLat(bus.lon, bus.lat)
            busFeatures.add(
                Feature.fromGeometry(point, null, "bus_${bus.trackerId}").apply {
                    addStringProperty(PROP_TRACKER_ID, bus.trackerId)
                    addStringProperty(PROP_SPRITE_ID, id)
                }
            )
            bus.bearing?.takeIf { it.isFinite() }?.let { heading ->
                arrowFeatures.add(
                    Feature.fromGeometry(point, null, "arrow_${bus.trackerId}").apply {
                        addStringProperty(PROP_TRACKER_ID, bus.trackerId)
                        addNumberProperty(PROP_BEARING, heading)
                    }
                )
            }
        }

        busSource.setGeoJson(FeatureCollection.fromFeatures(busFeatures))
        arrowSource?.setGeoJson(FeatureCollection.fromFeatures(arrowFeatures))
    }

    /**
     * Pure testable builder for bus GeoJSON features ensuring zero duplicates per `trackerId`
     * and stable feature IDs so GPS refreshes update positions cleanly in-place.
     */
    fun buildBusFeaturesForTest(
        vehicles: List<BusVehicle>,
        trackedTrackerId: String? = null,
        selectedTrackerId: String? = null,
    ): FeatureCollection {
        val ordered = vehicles
            .filter { com.example.service.BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon) }
            .distinctBy { it.trackerId }
            .sortedBy {
                when (it.trackerId) {
                    trackedTrackerId -> 2
                    selectedTrackerId -> 1
                    else -> 0
                }
            }
        val feats = ordered.map { bus ->
            Feature.fromGeometry(Point.fromLngLat(bus.lon, bus.lat), null, "bus_${bus.trackerId}").apply {
                addStringProperty(PROP_TRACKER_ID, bus.trackerId)
                addStringProperty(PROP_LINE_CODE, bus.line.trim().uppercase())
                addNumberProperty(PROP_SELECTED, if (bus.trackerId == trackedTrackerId || bus.trackerId == selectedTrackerId) 1 else 0)
            }
        }
        return FeatureCollection.fromFeatures(feats)
    }

    private fun buildCirclePolygon(lat: Double, lon: Double, radiusMeters: Double, steps: Int = 48): Polygon {
        val metersPerDegLat = 111320.0
        val metersPerDegLon = 111320.0 * cos(Math.toRadians(lat))
        val ring = mutableListOf<Point>()
        for (i in 0..steps) {
            val angle = 2.0 * Math.PI * (i % steps) / steps
            val dLat = (sin(angle) * radiusMeters) / metersPerDegLat
            val dLon = (cos(angle) * radiusMeters) / metersPerDegLon
            ring.add(Point.fromLngLat(lon + dLon, lat + dLat))
        }
        return Polygon.fromLngLats(listOf(ring))
    }
}
