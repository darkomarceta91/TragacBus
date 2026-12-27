package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.LineDisplayMode
import com.example.data.model.RouteCompleteness
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingSource
import com.example.di.AppContainer
import com.example.ui.map.HomePlannerState
import com.example.ui.map.MainMapUiState
import com.example.ui.map.overlays.MidnightBlueStyleManager
import com.example.ui.map.overlays.TransitOverlayManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RouteGeometryRenderingDiagnosticsTest {

    private lateinit var context: Context
    private lateinit var routes24: List<BusRoute>
    private lateinit var stops399: List<BusStop>

    private val expectedAll24Codes = setOf(
        "1", "3", "3B", "6", "7", "8", "9", "9B", "9C", "10", "12",
        "13", "13A", "13B", "13C", "13P", "14", "14B", "17", "17A",
        "19", "20", "39", "39A",
    )
    private val expectedPartialCodes = setOf("7", "8", "9B", "13B", "13P", "19", "20")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("bl_bus_map_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val container = AppContainer(context)
        runBlocking {
            container.routeService.ensureSeeded()
            routes24 = container.routeService.routesFlow.first { it.size == 24 }
            stops399 = container.routeService.stopsFlow.first { it.size == 399 }
        }
    }

    private fun testVehicle(trackerId: String, line: String): BusVehicle = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        slug = "linija-$line",
        routeName = "Linija $line",
        colorHex = "#0EA5E9",
        lat = 44.7722,
        lon = 17.1910,
        bearing = 90f,
        speedKmh = 26,
        timestampSec = System.currentTimeMillis() / 1000L,
        directionLabel = "Centar",
        category = "urban",
    )

    private fun testJourney(route: BusRoute, stopA: BusStop, stopB: BusStop): JourneyOption {
        val arrival = StopArrival(
            id = "ARR-${route.code}",
            lineCode = route.code,
            lineColorHex = route.colorHex,
            destination = route.name,
            direction = "Centar",
            etaMinutes = 4,
            scheduledTime = null,
            source = EtaSource.LIVE_GPS_ESTIMATE,
            etaStatus = EtaStatus.LIVE_ETA,
        )
        val walk = WalkingLeg(
            from = GeoCoord(stopA.lat, stopA.lon),
            to = GeoCoord(stopB.lat, stopB.lon),
            distanceMeters = 50.0,
            durationMinutes = 1,
            polyline = listOf(GeoCoord(stopA.lat, stopA.lon), GeoCoord(stopB.lat, stopB.lon)),
            source = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
        )
        val leg = TransitLeg(
            lineCode = route.code,
            lineName = route.name,
            lineColorHex = route.colorHex,
            directionLabel = "Centar",
            boardingStop = stopA,
            alightingStop = stopB,
            allStopsInOrder = listOf(stopA, stopB),
            stopsCount = 2,
            rideDistanceMeters = 800.0,
            rideDurationMinutes = 5,
            routePolyline = listOf(GeoCoord(stopA.lat, stopA.lon), GeoCoord(stopB.lat, stopB.lon)),
            arrival = arrival,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
        )
        return JourneyOption(
            id = "J-${route.code}",
            lineCode = route.code,
            lineName = route.name,
            lineColorHex = route.colorHex,
            directionLabel = "Centar",
            boardingStop = stopA,
            alightingStop = stopB,
            walkToBoarding = walk,
            walkFromAlighting = walk,
            arrival = arrival,
            rideDistanceMeters = 800.0,
            rideDurationMinutes = 5,
            stopsCount = 2,
            totalDurationMinutes = 11,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 10.0,
            legs = listOf(leg),
        )
    }

    private fun extractAllPoints(collection: org.maplibre.geojson.FeatureCollection): List<Point> =
        collection.features().orEmpty().flatMap { feat ->
            when (val g = feat.geometry()) {
                is LineString -> g.coordinates()
                is MultiLineString -> g.coordinates().flatten()
                else -> emptyList()
            }
        }

    @Test
    fun `01 all 24 lines load from assets with valid GeoJSON geometry and exact completeness`() {
        val loadedCodes = routes24.map { it.code.trim().uppercase() }.toSet()
        assertEquals(expectedAll24Codes, loadedCodes)
        assertEquals(399, stops399.size)

        val fc = TransitOverlayManager.buildRoutesFeatureCollection(routes24)
        val diag = TransitOverlayManager.inspectRoutesGeoJson(routes24, fc)

        assertEquals(24, diag.size)
        diag.forEach { (code, d) ->
            assertTrue("Line $code must have valid geometry", d.isValid)
            assertTrue("Line $code must emit at least 1 feature", d.featureCount > 0)
            assertTrue("Line $code must have >= 2 coordinates", d.coordinateCount >= 2)
        }

        val partialCodes = diag.values.filter { it.completeness == RouteCompleteness.PARTIAL }.map { it.lineCode }.toSet()
        val verifiedCodes = diag.values.filter { it.completeness == RouteCompleteness.VERIFIED }.map { it.lineCode }.toSet()
        val unverifiedCodes = diag.values.filter { it.completeness == RouteCompleteness.UNVERIFIED }.map { it.lineCode }.toSet()

        assertEquals(expectedPartialCodes, partialCodes)
        assertEquals(17, verifiedCodes.size)
        assertTrue(unverifiedCodes.isEmpty())
        assertEquals("Line 13B should honestly keep 1 direction only", 1, diag["13B"]?.directionCount)
    }

    @Test
    fun `02 every GeoJSON coordinate across all 24 lines uses strict lon lat order`() {
        val fc = TransitOverlayManager.buildRoutesFeatureCollection(routes24)
        val features = fc.features().orEmpty()
        assertTrue(features.isNotEmpty())

        val points = extractAllPoints(fc)
        assertTrue("Expected > 15,000 total route vertices across 24 lines", points.size > 15_000)

        points.forEach { p ->
            assertTrue("lon=${p.longitude()} out of Banja Luka range", p.longitude() in 16.80..17.60)
            assertTrue("lat=${p.latitude()} out of Banja Luka range", p.latitude() in 44.50..45.10)
        }
    }

    @Test
    fun `03 LineString and MultiLineString modes preserve segments directions stable IDs and colors`() {
        val fcLineString = TransitOverlayManager.buildRoutesFeatureCollection(
            routes = routes24,
            useMultiLineStringPerDirection = false,
        )
        val fcMulti = TransitOverlayManager.buildRoutesFeatureCollection(
            routes = routes24,
            useMultiLineStringPerDirection = true,
        )

        val lineFeatures = fcLineString.features().orEmpty()
        val multiFeatures = fcMulti.features().orEmpty()

        // Stable unique feature IDs in both modes
        assertEquals(lineFeatures.size, lineFeatures.mapNotNull { it.id() }.toSet().size)
        assertEquals(multiFeatures.size, multiFeatures.mapNotNull { it.id() }.toSet().size)

        // Exact same total coordinate count preserved across both representations
        val lsCoords = extractAllPoints(fcLineString).size
        val mlCoords = extractAllPoints(fcMulti).size
        assertEquals(lsCoords, mlCoords)

        // MultiLineString mode actually emits MultiLineString geometries for multi-segment directions
        assertTrue(multiFeatures.any { it.geometry() is MultiLineString })

        // Every feature carries normalized line_code and valid #RRGGBB/#RRGGBBAA color
        val hexRegex = Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")
        (lineFeatures + multiFeatures).forEach { feat ->
            val code = feat.getStringProperty(TransitOverlayManager.PROP_LINE_CODE)
            val color = feat.getStringProperty(TransitOverlayManager.PROP_LINE_COLOR)
            assertNotNull(code)
            assertEquals(code!!.trim().uppercase(), code)
            assertNotNull(color)
            assertTrue("Invalid hex color $color on $code", color!!.matches(hexRegex))
            assertTrue(feat.hasProperty(TransitOverlayManager.PROP_DIRECTION_HINT))
        }

        // Direction counts preserved per line between both modes
        val diagLs = TransitOverlayManager.inspectRoutesGeoJson(routes24, fcLineString)
        val diagMl = TransitOverlayManager.inspectRoutesGeoJson(routes24, fcMulti)
        expectedAll24Codes.forEach { code ->
            assertEquals("Direction mismatch on $code", diagLs[code]?.directionCount, diagMl[code]?.directionCount)
            assertEquals("Coord mismatch on $code", diagLs[code]?.coordinateCount, diagMl[code]?.coordinateCount)
        }
    }

    @Test
    fun `04 line 13A produces complete trajectory even with zero live vehicles`() {
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = emptyList(),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("13A"),
            showRouteLines = true,
            showStops = true,
            showBuses = true,
        )

        val visible = state.visibleRoutes
        assertEquals(listOf("13A"), visible.map { it.code })
        assertTrue(state.visibleVehicles.isEmpty())

        val fc = TransitOverlayManager.buildRoutesFeatureCollection(visible)
        val diag = TransitOverlayManager.inspectRoutesGeoJson(visible, fc)["13A"]
        assertNotNull(diag)
        assertTrue(diag!!.isValid)
        assertEquals(23, diag.segmentCount)
        assertEquals(23, diag.featureCount)
        assertEquals(1001, diag.coordinateCount)
        assertEquals(2, diag.directionCount)
    }

    @Test
    fun `05 lines 3 6 and 14B selected together render all three with distinct colors`() {
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = emptyList(),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("3", "6", "14B"),
            showRouteLines = true,
        )

        val visible = state.visibleRoutes
        assertEquals(setOf("3", "6", "14B"), visible.map { it.code }.toSet())

        val fc = TransitOverlayManager.buildRoutesFeatureCollection(visible)
        val colorsByLine = fc.features().orEmpty()
            .groupBy { it.getStringProperty(TransitOverlayManager.PROP_LINE_CODE) }
            .mapValues { (_, feats) ->
                feats.mapNotNull { it.getStringProperty(TransitOverlayManager.PROP_LINE_COLOR)?.uppercase() }.toSet()
            }

        assertEquals(setOf("3", "6", "14B"), colorsByLine.keys)
        colorsByLine.values.forEach { assertEquals(1, it.size) }
        val distinctColors = colorsByLine.values.flatten().toSet()
        assertEquals("Lines 3, 6, 14B must have 3 distinct colors", 3, distinctColors.size)
    }

    @Test
    fun `06 three layer independence truth table works for all six combinations`() {
        val baseStops = stops399
        val sampleVehicles = listOf(
            testVehicle("trk-13a-1", "13A"),
            testVehicle("trk-3-1", "3"),
        )
        val expectedStopCount = baseStops.distinctBy { it.id }.count { stop ->
            stop.lines.any { it.trim().uppercase() == "13A" }
        }
        assertTrue(expectedStopCount > 0)

        data class LayerCase(
            val label: String,
            val showRoutes: Boolean,
            val showStops: Boolean,
            val showBuses: Boolean,
            val expectRoutes: Boolean,
            val expectStops: Boolean,
            val expectBuses: Boolean,
        )

        val cases = listOf(
            LayerCase("ON/ON/ON", showRoutes = true, showStops = true, showBuses = true, expectRoutes = true, expectStops = true, expectBuses = true),
            LayerCase("ON/OFF/OFF", showRoutes = true, showStops = false, showBuses = false, expectRoutes = true, expectStops = false, expectBuses = false),
            LayerCase("ON/ON/OFF", showRoutes = true, showStops = true, showBuses = false, expectRoutes = true, expectStops = true, expectBuses = false),
            LayerCase("OFF/ON/ON", showRoutes = false, showStops = true, showBuses = true, expectRoutes = false, expectStops = true, expectBuses = true),
            LayerCase("OFF/OFF/ON", showRoutes = false, showStops = false, showBuses = true, expectRoutes = false, expectStops = false, expectBuses = true),
            LayerCase("OFF/OFF/OFF", showRoutes = false, showStops = false, showBuses = false, expectRoutes = false, expectStops = false, expectBuses = false),
        )

        cases.forEach { c ->
            val st = MainMapUiState(
                routes = routes24,
                stops = baseStops,
                vehicles = sampleVehicles,
                lineDisplayMode = LineDisplayMode.SELECTED,
                selectedLines = setOf("13A"),
                showRouteLines = c.showRoutes,
                showStops = c.showStops,
                showBuses = c.showBuses,
            )
            assertEquals("${c.label} routes", if (c.expectRoutes) 1 else 0, st.visibleRoutes.size)
            assertEquals("${c.label} stops", if (c.expectStops) expectedStopCount else 0, st.visibleStops.size)
            assertEquals("${c.label} buses", if (c.expectBuses) 1 else 0, st.visibleVehicles.size)

            val fc = TransitOverlayManager.buildRoutesFeatureCollection(st.visibleRoutes)
            if (c.expectRoutes) {
                assertTrue("${c.label} GeoJSON must contain features", fc.features().orEmpty().isNotEmpty())
            } else {
                assertTrue("${c.label} GeoJSON must be empty", fc.features().orEmpty().isEmpty())
            }
        }
    }

    @Test
    fun `07 active journey keeps route geometry visible even when global showRouteLines is off`() {
        val route13A = routes24.first { it.code == "13A" }
        val lineStops = stops399.filter { stop -> stop.lines.any { it.trim().uppercase() == "13A" } }
        val journey = testJourney(route13A, lineStops.first(), lineStops.last())

        val st = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = emptyList(),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = emptySet(),
            showRouteLines = false,
            homePlanner = HomePlannerState(activeJourney = journey),
        )

        assertEquals(listOf("13A"), st.visibleRoutes.map { it.code })
        val fc = TransitOverlayManager.buildRoutesFeatureCollection(st.visibleRoutes)
        assertTrue(fc.features().orEmpty().isNotEmpty())
    }

    @Test
    fun `08 switching selected lines preserves complete geometry without dropping coords`() {
        val fullFc = TransitOverlayManager.buildRoutesFeatureCollection(routes24)
        val baselineDiag = TransitOverlayManager.inspectRoutesGeoJson(routes24, fullFc)

        val selections = listOf(
            setOf("13A"),
            setOf("3", "6", "14B"),
            setOf("7", "8", "13B"),
            setOf("1"),
            expectedAll24Codes,
        )

        selections.forEach { sel ->
            val st = MainMapUiState(
                routes = routes24,
                stops = stops399,
                lineDisplayMode = LineDisplayMode.SELECTED,
                selectedLines = sel,
                showRouteLines = true,
            )
            val fc = TransitOverlayManager.buildRoutesFeatureCollection(st.visibleRoutes)
            val diag = TransitOverlayManager.inspectRoutesGeoJson(st.visibleRoutes, fc)
            assertEquals(sel, diag.keys)
            sel.forEach { code ->
                assertEquals("Coords changed for $code under selection $sel", baselineDiag[code]?.coordinateCount, diag[code]?.coordinateCount)
                assertEquals("Features changed for $code under selection $sel", baselineDiag[code]?.featureCount, diag[code]?.featureCount)
            }
        }
    }

    @Test
    fun `09 MidnightBlueStyleManager skips all blbus overlay layers and still styles base layers`() {
        val protectedLayers = listOf(
            TransitOverlayManager.ROUTES_CASING_LAYER_ID,
            TransitOverlayManager.ROUTES_LINE_LAYER_ID,
            TransitOverlayManager.JOURNEY_LEGS_CASING_LAYER_ID,
            TransitOverlayManager.JOURNEY_LEGS_LINE_LAYER_ID,
            TransitOverlayManager.JOURNEY_LEGS_DASH_LAYER_ID,
            TransitOverlayManager.WALK_PATHS_CASING_LAYER_ID,
            TransitOverlayManager.WALK_PATHS_LAYER_ID,
            TransitOverlayManager.WALK_DEST_CASING_LAYER_ID,
            TransitOverlayManager.WALK_DEST_LAYER_ID,
            TransitOverlayManager.TRANSFER_WALK_CASING_LAYER_ID,
            TransitOverlayManager.TRANSFER_WALK_LAYER_ID,
            TransitOverlayManager.ACCURACY_FILL_LAYER_ID,
            TransitOverlayManager.ACCURACY_LINE_LAYER_ID,
            TransitOverlayManager.DEBUG_GAP_COMP_LAYER_ID,
            TransitOverlayManager.DEBUG_GAP_BRIDGE_LAYER_ID,
            TransitOverlayManager.STOPS_LAYER_ID,
            TransitOverlayManager.BUSES_LAYER_ID,
            TransitOverlayManager.BUS_ARROWS_LAYER_ID,
            "BLBUS_ROUTES_LINE_LAYER",
        )
        protectedLayers.forEach { id ->
            assertTrue("Expected overlay layer $id to be skipped by theme manager", MidnightBlueStyleManager.shouldSkipOverlayLayer(id))
        }

        val baseLayers = listOf(
            "background",
            "road_primary",
            "road_motorway_casing",
            "building",
            "building-3d",
            "water",
            "park_outline",
            "place_city",
        )
        baseLayers.forEach { id ->
            assertFalse("Expected base Liberty layer $id to be themed", MidnightBlueStyleManager.shouldSkipOverlayLayer(id))
        }
    }

    @Test
    fun `10 builder filters invalid coordinates safely without fabricating straight lines`() {
        val emptyRoute = BusRoute(
            code = "99X",
            name = "Empty",
            colorHex = "not-a-color",
            slug = "empty-99x",
            category = "urban",
            stops = emptyList(),
            ways = listOf(
                RouteWaySegment(
                    segmentId = "bad_seg",
                    directionHint = null,
                    points = listOf(GeoCoord(Double.NaN, 17.19), GeoCoord(10.0, 10.0)),
                )
            ),
            completeness = RouteCompleteness.UNVERIFIED,
        )
        val fc = TransitOverlayManager.buildRoutesFeatureCollection(listOf(emptyRoute))
        assertTrue(fc.features().orEmpty().isEmpty())
        val diag = TransitOverlayManager.inspectRoutesGeoJson(listOf(emptyRoute), fc)["99X"]
        assertNotNull(diag)
        assertFalse(diag!!.isValid)
        assertEquals(0, diag.featureCount)
        assertEquals(0, diag.coordinateCount)
    }
}
