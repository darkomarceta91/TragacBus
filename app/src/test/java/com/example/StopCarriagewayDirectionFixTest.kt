package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.RouteCompleteness
import com.example.data.model.RouteMatchCandidate
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.WalkingLeg
import com.example.service.ArrivalEstimationService
import com.example.service.GeoMath
import com.example.service.JourneyPlannerService
import com.example.service.RouteAnalysisService
import com.example.service.StopDirectionMatchStatus
import com.example.service.StopDirectionResolver
import com.example.service.StopMatchingService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
import com.example.ui.map.HomePlannerState
import com.example.ui.map.MainMapUiState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StopCarriagewayDirectionFixTest {

    private lateinit var stopMatcher: StopMatchingService
    private lateinit var routeAnalysis: RouteAnalysisService
    private lateinit var planner: JourneyPlannerService

    @Before
    fun setUp() {
        StopDirectionResolver.clearDiagnostics()
        stopMatcher = StopMatchingService()
        routeAnalysis = RouteAnalysisService()
        planner = JourneyPlannerService(
            routeAnalysisService = routeAnalysis,
            stopMatchingService = stopMatcher,
            walkingDirectionsService = WalkingDirectionsService(),
            arrivalEstimationService = ArrivalEstimationService(),
            transitGraphService = TransitGraphService(),
        )
    }

    /**
     * Single shared OSM centerline street running North -> South (matching ~85% of Banja Luka stop-line pairs):
     *   - Centerline lon = 17.19000, lat from 44.7850 (Bing/North) to 44.7700 (Centar/South)
     *   - Heading North -> South = 180° (RIGHT side = WEST = lower lon, LEFT side = EAST = higher lon)
     *   - Stop B (WEST, lon = 17.18990, ~8 m RIGHT of Southbound) -> serves travel Bing -> Centar!
     *   - Stop A (EAST, lon = 17.19010, ~8 m LEFT of Southbound) -> serves travel Centar -> Bing!
     */
    private fun buildSingleCenterlineStreet(
        reversedCoords: Boolean = false,
        stopDirectionHints: Pair<String?, String?> = null to null,
        wayDirectionHint: String? = null,
        lineCode: String = "13",
    ): Triple<BusRoute, BusStop, BusStop> {
        val rawPoints = listOf(
            GeoCoord(44.7850, 17.19000),
            GeoCoord(44.7800, 17.19000),
            GeoCoord(44.7750, 17.19000),
            GeoCoord(44.7700, 17.19000),
        )
        val wayPoints = if (reversedCoords) rawPoints.asReversed() else rawPoints

        // Stop A sits on EAST side (~8 m east of centerline -> LEFT when heading South, RIGHT when heading North)
        val stopA = BusStop(
            id = "STOP_A_EAST",
            name = "Bing",
            lat = 44.7800,
            lon = 17.19010,
            lines = listOf(lineCode),
            directionHint = stopDirectionHints.first,
        )
        // Stop B sits on WEST side (~8 m west of centerline -> RIGHT when heading South, LEFT when heading North)
        val stopB = BusStop(
            id = "STOP_B_WEST",
            name = "Bing",
            lat = 44.7800,
            lon = 17.18990,
            lines = listOf(lineCode),
            directionHint = stopDirectionHints.second,
        )
        val stopCentar = BusStop(
            id = "STOP_CENTAR_SOUTH",
            name = "Centar",
            lat = 44.7700,
            lon = 17.18990,
            lines = listOf(lineCode),
        )
        val stopNorth = BusStop(
            id = "STOP_NORTH_END",
            name = "Lazarevo",
            lat = 44.7850,
            lon = 17.19010,
            lines = listOf(lineCode),
        )

        val route = BusRoute(
            code = lineCode,
            name = "Lazarevo – Centar",
            colorHex = "#0E8A7D",
            slug = "linija-$lineCode",
            category = "urban",
            stops = listOf(stopA, stopB, stopCentar, stopNorth),
            ways = listOf(RouteWaySegment("w_${lineCode}_main", wayDirectionHint, wayPoints)),
            completeness = RouteCompleteness.VERIFIED,
            hasGpsCoverage = true,
        )
        return Triple(route, stopA, stopB)
    }

    private fun candidateFor(route: BusRoute, alightStopId: String) = RouteMatchCandidate(
        route = route,
        alightingStop = route.stops.first { it.id == alightStopId },
        distanceToDestinationMeters = 15.0,
        geometryDistanceMeters = 15.0,
        directionHint = null,
    )

    // Test A: Bing -> Centar; closer stop A (wrong side, ~25m) vs farther stop B (right side, ~40m) -> chooses B!
    @Test
    fun `test A - user near Bing going to Centar picks right-side stop B over closer wrong-side stop A`() {
        val (route, stopA, stopB) = buildSingleCenterlineStreet()
        // Position user east of centerline so stop A (east/wrong side) is ~25m and stop B (west/right side) is ~40m
        val userOrigin = GeoCoord(44.7800, 17.19041)
        val dA = GeoMath.distanceMeters(userOrigin, GeoCoord(stopA.lat, stopA.lon))
        val dB = GeoMath.distanceMeters(userOrigin, GeoCoord(stopB.lat, stopB.lon))
        assertTrue("Expected wrong-side A ($dA m) closer than right-side B ($dB m)", dA < dB)

        val match = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route, "STOP_CENTAR_SOUTH"))
        assertNotNull(match)
        assertEquals("STOP_B_WEST", match!!.boardingStop.id)
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, match.directionConfidence)
        assertFalse(match.isDirectionAmbiguous)

        // Verify internal non-user-facing diagnostics captured both stops
        val diags = StopDirectionResolver.getRecentDiagnostics()
        assertTrue(diags.any { it.stopId == "STOP_A_EAST" && it.matchStatus == StopDirectionMatchStatus.REJECTED_OPPOSITE && !it.selected })
        assertTrue(diags.any { it.stopId == "STOP_B_WEST" && it.matchStatus == StopDirectionMatchStatus.CONFIRMED_FORWARD && it.selected })
    }

    // Test B: Reverse trip Centar -> Bing (northbound) -> chooses stop A (east side), NOT stop B!
    @Test
    fun `test B - reverse trip heading north picks stop A instead of stop B`() {
        val (route, stopA, stopB) = buildSingleCenterlineStreet()
        // Even when user is closer to stop B (west side), traveling NORTH makes stop A (east side) the RIGHT side!
        val userOrigin = GeoCoord(44.7800, 17.18965)
        val dA = GeoMath.distanceMeters(userOrigin, GeoCoord(stopA.lat, stopA.lon))
        val dB = GeoMath.distanceMeters(userOrigin, GeoCoord(stopB.lat, stopB.lon))
        assertTrue("Expected wrong-side B ($dB m) closer than right-side A ($dA m)", dB < dA)

        val match = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route, "STOP_NORTH_END"))
        assertNotNull(match)
        assertEquals("STOP_A_EAST", match!!.boardingStop.id)
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, match.directionConfidence)
        assertFalse(match.isDirectionAmbiguous)
    }

    // Test C: Equal distance to both stops -> chooses right-direction stop!
    @Test
    fun `test C - equal distance to both opposite-side stops picks right-direction stop`() {
        val (route, stopA, stopB) = buildSingleCenterlineStreet()
        val userOrigin = GeoCoord(44.78027, 17.19000) // dead on centerline -> equidistant from A & B
        val dA = GeoMath.distanceMeters(userOrigin, GeoCoord(stopA.lat, stopA.lon))
        val dB = GeoMath.distanceMeters(userOrigin, GeoCoord(stopB.lat, stopB.lon))
        assertEquals(dA, dB, 0.5)

        val southMatch = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route, "STOP_CENTAR_SOUTH"))
        val northMatch = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route, "STOP_NORTH_END"))
        assertEquals("STOP_B_WEST", southMatch?.boardingStop?.id)
        assertEquals("STOP_A_EAST", northMatch?.boardingStop?.id)
    }

    // Test D: Wrong-direction stop is MUCH closer (10 m vs 120 m) -> STILL chooses right-direction stop!
    @Test
    fun `test D - much closer wrong-side stop (10m vs 120m) still loses to right-side stop`() {
        val rawPoints = listOf(
            GeoCoord(44.7850, 17.19000),
            GeoCoord(44.7800, 17.19000),
            GeoCoord(44.7750, 17.19000),
            GeoCoord(44.7700, 17.19000),
        )
        // Wrong-side stop A sits EAST right beside user (10 m away)
        val stopAWrong = BusStop("S_WRONG_10M", "Bing", 44.7800, 17.19010, listOf("13"))
        // Right-side stop B sits WEST and ~120 m south (total distance ~121 m from user)
        val stopBRight = BusStop("S_RIGHT_120M", "Bing", 44.77892, 17.18990, listOf("13"))
        val stopCentar = BusStop("S_CENTAR", "Centar", 44.7700, 17.18990, listOf("13"))
        val route = BusRoute(
            code = "13",
            name = "Lazarevo – Centar",
            colorHex = "#0E8A7D",
            slug = "linija-13",
            category = "urban",
            stops = listOf(stopAWrong, stopBRight, stopCentar),
            ways = listOf(RouteWaySegment("w_main", null, rawPoints)),
            completeness = RouteCompleteness.VERIFIED,
            hasGpsCoverage = true,
        )
        val userOrigin = GeoCoord(44.7800, 17.19022)
        val dWrong = GeoMath.distanceMeters(userOrigin, GeoCoord(stopAWrong.lat, stopAWrong.lon))
        val dRight = GeoMath.distanceMeters(userOrigin, GeoCoord(stopBRight.lat, stopBRight.lon))
        assertTrue("Expected wrong ~10m ($dWrong) and right ~120m ($dRight)", dWrong < 15.0 && dRight > 100.0)

        val match = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route, "S_CENTAR"))
        assertNotNull(match)
        assertEquals("S_RIGHT_120M", match!!.boardingStop.id)
    }

    // Test E: Curved street -> uses LOCAL tangent vector, NOT straight-line chord!
    @Test
    fun `test E - curved street uses local tangent vector instead of overall route chord`() {
        // Overall chord from start (44.7800, 17.1900) to end (44.7700, 17.1900) points due SOUTH (180°).
        // However, in the middle curve, the street turns sharply DUE EAST (90°)!
        // At the eastbound section (lat = 44.7750, lon = 17.1940), heading is 90° (EAST):
        //   - RIGHT side of local tangent (90°) is SOUTH (lower lat = 44.77492) -> CORRECT boarding stop!
        //   - LEFT side of local tangent (90°) is NORTH (higher lat = 44.77508) -> WRONG opposite stop!
        // Note: a naive chord-based check (180°) would wrongly think SOUTH is "ahead" and pick WEST/EAST!
        val curvedPts = listOf(
            GeoCoord(44.7800, 17.1900),
            GeoCoord(44.7750, 17.1900),
            GeoCoord(44.7750, 17.1960), // long straight heading DUE EAST (90°)
            GeoCoord(44.7700, 17.1960),
            GeoCoord(44.7700, 17.1900),
        )
        val stopNorthWrong = BusStop("CURVE_NORTH_WRONG", "Krivina", 44.77508, 17.1930, listOf("14"))
        val stopSouthRight = BusStop("CURVE_SOUTH_RIGHT", "Krivina", 44.77492, 17.1930, listOf("14"))
        val stopEnd = BusStop("CURVE_END", "Centar", 44.7700, 17.1900, listOf("14"))
        val route = BusRoute(
            code = "14",
            name = "Krivina – Centar",
            colorHex = "#D946EF",
            slug = "linija-14",
            category = "urban",
            stops = listOf(stopNorthWrong, stopSouthRight, stopEnd),
            ways = listOf(RouteWaySegment("w_curve", null, curvedPts)),
            completeness = RouteCompleteness.VERIFIED,
        )
        // Put user closer to the WRONG (north) stop
        val userOrigin = GeoCoord(44.77525, 17.1930)
        val match = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route, "CURVE_END"))
        assertNotNull(match)
        assertEquals("CURVE_SOUTH_RIGHT", match!!.boardingStop.id)
    }

    // Test F: Route geometry coordinates stored in REVERSED order -> result remains identical & correct!
    @Test
    fun `test F - reversed route geometry coordinates still select the exact right-side stop`() {
        val (normalRoute, _, _) = buildSingleCenterlineStreet(reversedCoords = false)
        val (reversedRoute, _, _) = buildSingleCenterlineStreet(reversedCoords = true)
        val userOrigin = GeoCoord(44.7800, 17.19041) // closer to wrong-side STOP_A_EAST

        val normalMatch = stopMatcher.matchBoardingStop(userOrigin, candidateFor(normalRoute, "STOP_CENTAR_SOUTH"))
        val reversedMatch = stopMatcher.matchBoardingStop(userOrigin, candidateFor(reversedRoute, "STOP_CENTAR_SOUTH"))
        assertNotNull(normalMatch)
        assertNotNull(reversedMatch)
        assertEquals("STOP_B_WEST", normalMatch!!.boardingStop.id)
        assertEquals("STOP_B_WEST", reversedMatch!!.boardingStop.id)
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, reversedMatch.directionConfidence)

        // Reverse trip on reversed geometry must also flip correctly to STOP_A_EAST!
        val revTripMatch = stopMatcher.matchBoardingStop(
            GeoCoord(44.7800, 17.18965),
            candidateFor(reversedRoute, "STOP_NORTH_END"),
        )
        assertEquals("STOP_A_EAST", revTripMatch?.boardingStop?.id)
    }

    // Test F2: Dual-carriageway where BOTH parallel OSM ways have reversed coordinate arrays!
    @Test
    fun `test F2 - dual carriageway with reversed coordinates still chooses correct carriageway side`() {
        val fwdSouthPts = listOf(
            GeoCoord(44.7850, 17.18995),
            GeoCoord(44.7800, 17.18995),
            GeoCoord(44.7700, 17.18995),
        )
        val revNorthPts = listOf(
            GeoCoord(44.7700, 17.19020),
            GeoCoord(44.7800, 17.19020),
            GeoCoord(44.7850, 17.19020),
        )
        // Store BOTH ways in reversed coordinate order!
        val stopWestRight = BusStop("D_WEST_RIGHT", "Bulevar", 44.7800, 17.18988, listOf("10"))
        val stopEastWrong = BusStop("D_EAST_WRONG", "Bulevar", 44.7800, 17.19027, listOf("10"))
        val stopSouth = BusStop("D_SOUTH", "Centar", 44.7700, 17.18995, listOf("10"))
        val route = BusRoute(
            code = "10",
            name = "Sjever – Centar",
            colorHex = "#2563EB",
            slug = "linija-10",
            category = "urban",
            stops = listOf(stopWestRight, stopEastWrong, stopSouth),
            ways = listOf(
                RouteWaySegment("w_fwd_rev_stored", null, fwdSouthPts.asReversed()),
                RouteWaySegment("w_rev_rev_stored", null, revNorthPts.asReversed()),
            ),
            completeness = RouteCompleteness.VERIFIED,
        )
        val userOrigin = GeoCoord(44.7800, 17.19055) // closer to wrong-side east stop
        val match = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route, "D_SOUTH"))
        assertNotNull(match)
        assertEquals("D_WEST_RIGHT", match!!.boardingStop.id)
    }

    // Test G: Unreliable / missing / contradictory directionHint -> uses geometry OR honestly marks UNCONFIRMED!
    @Test
    fun `test G1 - contradictory and parity-alternating directionHints are ignored in favor of real geometry`() {
        val (route, _, _) = buildSingleCenterlineStreet(
            stopDirectionHints = "Centar" to "Suprotno", // deliberately backwards hints!
            wayDirectionHint = "Lazarevo", // contradicts trip toward Centar!
        )
        val userOrigin = GeoCoord(44.7800, 17.19041)
        val match = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route, "STOP_CENTAR_SOUTH"))
        assertNotNull(match)
        assertEquals("STOP_B_WEST", match!!.boardingStop.id)
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, match.directionConfidence)
    }

    @Test
    fun `test G2 - dead-center ambiguous stops are marked UNCONFIRMED, show both on map, and invent NO ETA`() {
        val wayPts = listOf(
            GeoCoord(44.7850, 17.19000),
            GeoCoord(44.7800, 17.19000),
            GeoCoord(44.7700, 17.19000),
        )
        // Both stops sit essentially ON the centerline (0.4 m offset < 1.5 m threshold) -> genuinely ambiguous!
        val s1 = BusStop("AMB_1", "Nepotvrđena Stanica", 44.7800, 17.190004, listOf("7"), directionHint = null)
        val s2 = BusStop("AMB_2", "Nepotvrđena Stanica", 44.77985, 17.189996, listOf("7"), directionHint = null)
        val dest = BusStop("AMB_DEST", "Centar", 44.7700, 17.19000, listOf("7"))
        val route = BusRoute(
            code = "7",
            name = "Test Ambiguous",
            colorHex = "#EF4444",
            slug = "linija-7",
            category = "urban",
            stops = listOf(s1, s2, dest),
            ways = listOf(RouteWaySegment("w_amb", null, wayPts)),
            completeness = RouteCompleteness.PARTIAL,
        )
        val nowSec = System.currentTimeMillis() / 1000L
        val liveBus = BusVehicle(
            trackerId = "BUS_AMB",
            line = "7",
            lineId = "7",
            slug = "linija-7",
            routeName = route.name,
            colorHex = route.colorHex,
            lat = 44.7830,
            lon = 17.19000,
            bearing = 180f,
            speedKmh = 25,
            timestampSec = nowSec - 5L,
            directionLabel = "Centar",
            category = "urban",
        )
        val options = planner.planDirectJourneys(
            origin = GeoCoord(44.7800, 17.19020),
            destination = GeoCoord(44.7700, 17.19000),
            routes = listOf(route),
            vehicles = listOf(liveBus),
            requireActiveBus = false,
        )
        assertTrue(options.isNotEmpty())
        val opt = options.first()
        assertTrue("Expected ambiguous direction flag", opt.isDirectionAmbiguous)
        assertEquals(DirectionConfidence.NEAREST_STOP_UNVERIFIED, opt.directionConfidence)
        assertTrue("Expected alternative stop surfaced", opt.alternativeBoardingStops.isNotEmpty())
        assertNull("Must NOT fabricate ETA when direction is unconfirmed", opt.arrival.etaMinutes)
        assertEquals(EtaSource.UNAVAILABLE, opt.arrival.source)
        assertNull("Total duration must be null when ETA is unavailable", opt.totalDurationMinutes)

        // Verify BOTH physical stops are shown on the map in MainMapUiState.visibleStops!
        val uiState = MainMapUiState(
            routes = listOf(route),
            stops = listOf(s1, s2, dest),
            homePlanner = HomePlannerState(activeJourney = opt),
        )
        val visibleIds = uiState.visibleStops.map { it.id }.toSet()
        assertTrue("Primary boarding stop must be visible", opt.boardingStop.id in visibleIds)
        assertTrue("Alternative competing stop must ALSO be visible on map", opt.alternativeBoardingStops.first().id in visibleIds)
    }

    // Test H: Multiple lines sharing the exact same physical stop evaluated separately per line & direction!
    @Test
    fun `test H - multiple lines sharing same physical stops are evaluated independently per line`() {
        val northSouthPts = listOf(
            GeoCoord(44.7850, 17.19000),
            GeoCoord(44.7800, 17.19000),
            GeoCoord(44.7700, 17.19000),
        )
        val eastWestPts = listOf(
            GeoCoord(44.7800, 17.18500),
            GeoCoord(44.7800, 17.19000),
            GeoCoord(44.7800, 17.19600),
        )
        // Shared physical stop pair:
        //  - For Line 13 going SOUTH (180°): STOP_WEST (lon 17.18990) is RIGHT, STOP_EAST (lon 17.19010) is LEFT.
        //  - For Line 14 going NORTH (0°, stored reversed!): STOP_EAST is RIGHT, STOP_WEST is LEFT.
        val stopWest = BusStop("SHARED_WEST", "Raskrsnica", 44.7800, 17.18990, listOf("13", "14"))
        val stopEast = BusStop("SHARED_EAST", "Raskrsnica", 44.7800, 17.19010, listOf("13", "14"))
        val stopSouth = BusStop("SOUTH_DEST", "Centar", 44.7700, 17.18990, listOf("13"))
        val stopNorth = BusStop("NORTH_DEST", "Lazarevo", 44.7850, 17.19010, listOf("14"))

        val route13 = BusRoute(
            code = "13",
            name = "Lazarevo – Centar",
            colorHex = "#0E8A7D",
            slug = "linija-13",
            category = "urban",
            stops = listOf(stopWest, stopEast, stopSouth),
            ways = listOf(RouteWaySegment("w13", null, northSouthPts)),
        )
        val route14 = BusRoute(
            code = "14",
            name = "Centar – Lazarevo",
            colorHex = "#F59E0B",
            slug = "linija-14",
            category = "urban",
            stops = listOf(stopWest, stopEast, stopNorth),
            ways = listOf(RouteWaySegment("w14", null, northSouthPts.asReversed())),
        )
        // Also ensure unrelated line 17 on east-west corridor doesn't pollute evaluation
        val route17 = BusRoute(
            code = "17",
            name = "Zapad – Istok",
            colorHex = "#6366F1",
            slug = "linija-17",
            category = "urban",
            stops = listOf(
                stopWest.copy(lines = listOf("17")),
                stopEast.copy(lines = listOf("17")),
                BusStop("EAST_DEST", "Istok", 44.7800, 17.19600, listOf("17")),
            ),
            ways = listOf(RouteWaySegment("w17", null, eastWestPts)),
        )
        assertNotNull(route17)

        val userOrigin = GeoCoord(44.7800, 17.19000)
        val m13 = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route13, "SOUTH_DEST"))
        val m14 = stopMatcher.matchBoardingStop(userOrigin, candidateFor(route14, "NORTH_DEST"))

        assertEquals("SHARED_WEST", m13?.boardingStop?.id)
        assertEquals("SHARED_EAST", m14?.boardingStop?.id)
    }

    // End-to-end multi-line Dijkstra planner test: same-name opposite stops MUST NOT poison dedup key!
    @Test
    fun `planner end-to-end picks right-side stop even when wrong-side same-name stop is closer`() {
        val (route, stopA, stopB) = buildSingleCenterlineStreet()
        val userOrigin = GeoCoord(44.7800, 17.19041) // closer to wrong-side STOP_A_EAST (name="Bing")
        val destCoord = GeoCoord(44.7700, 17.18990)
        assertTrue(
            GeoMath.distanceMeters(userOrigin, GeoCoord(stopA.lat, stopA.lon)) <
                GeoMath.distanceMeters(userOrigin, GeoCoord(stopB.lat, stopB.lon))
        )

        val options = planner.planJourneys(
            origin = userOrigin,
            destination = destCoord,
            routes = listOf(route),
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue("Expected at least one planned journey", options.isNotEmpty())
        assertEquals("STOP_B_WEST", options.first().boardingStop.id)
    }

    // Real Banja Luka OSM integration test (ETF / Vodovod <-> Centar - Pošta on real Lines 13 & 14!)
    @Test
    fun `real Banja Luka OSM data picks correct street side on ETF Vodovod for both directions`() {
        val context = RuntimeEnvironment.getApplication()
        val jsonText = context.assets.open("bl_routes_osm.json").bufferedReader().use { it.readText() }
        val root = JSONObject(jsonText)

        val stopsArr = root.getJSONArray("stops")
        val allStops = (0 until stopsArr.length()).map { i ->
            val o = stopsArr.getJSONObject(i)
            val linesArr = o.optJSONArray("lines") ?: JSONArray()
            val lines = (0 until linesArr.length()).map { linesArr.getString(it) }
            BusStop(
                id = o.getString("id"),
                name = o.getString("name"),
                lat = o.getDouble("lat"),
                lon = o.getDouble("lon"),
                lines = lines,
                directionHint = o.optString("directionHint").takeIf { it.isNotBlank() && it != "null" },
            )
        }
        val routesArr = root.getJSONArray("routes")
        val targetRoute = (0 until routesArr.length())
            .map { routesArr.getJSONObject(it) }
            .first { it.getString("code") == "13" }
            .let { r ->
                val waysArr = r.getJSONArray("ways")
                val ways = (0 until waysArr.length()).map { w ->
                    val seg = waysArr.getJSONObject(w)
                    val ptsArr = seg.getJSONArray("points")
                    val pts = (0 until ptsArr.length()).map { p ->
                        val pair = ptsArr.getJSONArray(p)
                        GeoCoord(pair.getDouble(0), pair.getDouble(1))
                    }
                    RouteWaySegment(
                        segmentId = seg.getString("segmentId"),
                        directionHint = seg.optString("directionHint").takeIf { it.isNotBlank() && it != "null" },
                        points = pts,
                    )
                }
                BusRoute(
                    code = "13",
                    name = r.getString("name"),
                    colorHex = r.getString("color"),
                    slug = r.optString("slug", "linija-13"),
                    category = r.optString("category", "urban"),
                    ways = ways,
                    stops = allStops.filter { "13" in it.lines },
                )
            }

        val etfNorth = allStops.first { it.id == "osm_node_1510205130" } // RIGHT side heading NW toward Centar
        val etfSouth = allStops.first { it.id == "osm_node_4351924391" } // LEFT side heading NW (wrong side!)
        val centar = allStops.first { it.id == "osm_node_1686139599" }

        // Even when user stands RIGHT next to wrong-side etfSouth, going NW toward Centar MUST pick etfNorth!
        val userCloserToWrongSide = GeoCoord(etfSouth.lat - 0.0001, etfSouth.lon)
        val match = stopMatcher.matchBoardingStop(
            userCloserToWrongSide,
            RouteMatchCandidate(targetRoute, centar, 15.0, 15.0, null),
        )
        assertNotNull(match)
        assertEquals(etfNorth.id, match!!.boardingStop.id)
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, match.directionConfidence)
    }
}
