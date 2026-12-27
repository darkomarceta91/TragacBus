package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.RouteMatchCandidate
import com.example.data.model.RouteWaySegment
import com.example.service.ArrivalEstimationService
import com.example.service.GeoMath
import com.example.service.JourneyPlannerService
import com.example.service.RouteAnalysisService
import com.example.service.StopDirectionMatchStatus
import com.example.service.StopDirectionResolver
import com.example.service.StopMatchingService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Permanent real-data regression test for:
 *   Bingo (Budžak / Lazarevo) [44.80899, 17.20943] -> Hotel Krajina [44.77387, 17.19965]
 *
 * Ensures:
 * 1. The chosen physical boarding stop serves southbound travel toward the city center
 *    (osm_node_6577695102 Internacional), never the opposite-side northbound stop (osm_node_6577695101).
 * 2. Opposite-side stops cannot win solely due to shorter walking distance (tested for both
 *    Internacional and Kasarna Kozara pairs).
 * 3. Buses traveling in the opposite direction (northbound toward Zalužani) are rejected as
 *    direct approaching vehicles toward Hotel Krajina / Centar.
 * 4. Direction labels match the true travel direction (Line 13A -> "Nova bolnica", not "Zalužani").
 * 5. The proposed itinerary actually reaches Hotel Krajina (osm_node_13449189705) or valid central alighting stop.
 */
class BingoLazarevoToHotelKrajinaRegressionTest {

    // Exact Bingo (Budžak / Lazarevo) coordinates from JourneyPlannerTest.kt
    private val bingoLazarevo = GeoCoord(44.80899, 17.20943)

    // Centroid of the three real OSM "Hotel Krajina" stops in bl_routes_osm.json
    private val hotelKrajina = GeoCoord(44.77387, 17.19965)

    // Physical OSM stop IDs at Internacional (right next to Bingo Lazarevo)
    private val internacionalSouthboundToCenter = "osm_node_6577695102" // West side, RIGHT when heading south
    private val internacionalNorthboundToZaluzani = "osm_node_6577695101" // East side, LEFT when heading south

    // Physical OSM stop IDs at Kasarna Kozara (where wrong-side stop is closer to Bingo!)
    private val kasarnaKozaraSouthboundToCenter = "osm_node_6577695104" // 501 m from Bingo, RIGHT side
    private val kasarnaKozaraNorthboundToZaluzani = "osm_node_700936661" // 432 m from Bingo, LEFT side (closer!)

    private val hotelKrajinaStopId = "osm_node_13449189705"
    private val pozoristeStopId = "osm_node_4876456134"
    private val skupstinaStopId = "osm_node_4352604489"

    private lateinit var routes: List<BusRoute>
    private lateinit var routeMap: Map<String, BusRoute>
    private lateinit var stopsById: Map<String, BusStop>
    private lateinit var stopMatcher: StopMatchingService
    private lateinit var graphService: TransitGraphService
    private lateinit var arrivalService: ArrivalEstimationService
    private lateinit var planner: JourneyPlannerService

    private data class AssetRoot(val routes: List<AssetRoute>, val stops: List<AssetStop>)
    private data class AssetRoute(
        val code: String,
        val name: String,
        val color: String,
        val slug: String? = null,
        val category: String? = null,
        val ways: List<AssetWay> = emptyList(),
    )
    private data class AssetWay(
        val segmentId: String,
        val directionHint: String? = null,
        val points: List<List<Double>> = emptyList(),
    )
    private data class AssetStop(
        val id: String,
        val name: String,
        val lat: Double,
        val lon: Double,
        val lines: List<String> = emptyList(),
        val directionHint: String? = null,
    )

    private fun loadRealRoutes(): List<BusRoute> {
        val candidates = listOf(
            File("src/main/assets/bl_routes_osm.json"),
            File("app/src/main/assets/bl_routes_osm.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate bl_routes_osm.json")
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val root = moshi.adapter(AssetRoot::class.java).fromJson(file.readText())
            ?: error("Failed to parse bl_routes_osm.json")
        val stops = root.stops.map {
            BusStop(it.id, it.name, it.lat, it.lon, it.lines, it.directionHint)
        }
        return root.routes.map { r ->
            BusRoute(
                code = r.code,
                name = r.name,
                colorHex = r.color,
                slug = r.slug ?: "linija-${r.code}",
                category = r.category ?: "urban",
                ways = r.ways.mapNotNull { w ->
                    val coords = w.points.filter { it.size >= 2 }.map { GeoCoord(it[0], it[1]) }
                    if (coords.size >= 2) RouteWaySegment(w.segmentId, w.directionHint, coords) else null
                },
                stops = stops.filter { r.code in it.lines },
            )
        }
    }

    @Before
    fun setUp() {
        StopDirectionResolver.clearDiagnostics()
        routes = loadRealRoutes()
        routeMap = routes.associateBy { it.code }
        stopsById = routes.flatMap { it.stops }.associateBy { it.id }
        stopMatcher = StopMatchingService()
        graphService = TransitGraphService()
        arrivalService = ArrivalEstimationService()
        planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = stopMatcher,
            walkingDirectionsService = WalkingDirectionsService(),
            arrivalEstimationService = arrivalService,
            transitGraphService = graphService,
        )
    }

    @Test
    fun bingoLazarevoToHotelKrajinaSelectsCenterboundStopAndReachesDestination() {
        val options = planner.planJourneys(
            bingoLazarevo,
            hotelKrajina,
            routes,
            emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue("Expected non-empty route options for Bingo Lazarevo -> Hotel Krajina", options.isNotEmpty())

        val validCentralAlightingIds = setOf(hotelKrajinaStopId, pozoristeStopId, skupstinaStopId)
        val top = options.first()

        // 1. Recommended option must board at the verified southbound (toward center) physical stop
        assertEquals(
            "Top option must board at southbound Internacional ($internacionalSouthboundToCenter), not northbound ($internacionalNorthboundToZaluzani)",
            internacionalSouthboundToCenter,
            top.boardingStop.id,
        )
        assertNotEquals(
            "Opposite-direction stop ($internacionalNorthboundToZaluzani) must never be selected",
            internacionalNorthboundToZaluzani,
            top.boardingStop.id,
        )
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, top.directionConfidence)
        assertFalse("Top option direction must not be ambiguous", top.isDirectionAmbiguous)

        // 2. Every returned option must board on the right-hand southbound carriageway (never northbound twin)
        options.forEach { opt ->
            assertNotEquals(
                "No option may board at northbound Internacional ($internacionalNorthboundToZaluzani)",
                internacionalNorthboundToZaluzani,
                opt.boardingStop.id,
            )
            assertNotEquals(
                "No option may board at northbound Kasarna Kozara ($kasarnaKozaraNorthboundToZaluzani)",
                kasarnaKozaraNorthboundToZaluzani,
                opt.boardingStop.id,
            )
            assertEquals(DirectionConfidence.SEGMENT_VERIFIED, opt.directionConfidence)
            assertTrue(
                "Option ${opt.lineSequenceLabel} must end at Hotel Krajina or valid central alighting stop, got ${opt.alightingStop.id}",
                opt.alightingStop.id in validCentralAlightingIds,
            )
            if (opt.lineCode == "13A") {
                assertFalse(
                    "Line 13A southbound toward center must NOT be labeled Zalužani (got ${opt.directionLabel})",
                    opt.directionLabel.orEmpty().contains("zaluž", ignoreCase = true) ||
                        opt.directionLabel.orEmpty().contains("zaluz", ignoreCase = true),
                )
            }
        }

        // 3. Planner must include a verified option ending right at Hotel Krajina stop
        val toHotelKrajina = options.firstOrNull { it.alightingStop.id == hotelKrajinaStopId }
        assertNotNull("Expected an option terminating directly at Hotel Krajina ($hotelKrajinaStopId)", toHotelKrajina)
        assertEquals(internacionalSouthboundToCenter, toHotelKrajina!!.boardingStop.id)
        assertTrue(
            "Final walk to Hotel Krajina should be short (< 120 m), got ${toHotelKrajina.walkFromAlighting.distanceMeters.toInt()} m",
            toHotelKrajina.walkFromAlighting.distanceMeters < 120.0,
        )

        // 4. Verify stop order runs Lazarevo -> Lesnina/Poljoprivredna -> Mljekara -> Centar/Hotel Krajina
        val stopsInTop = top.legs.first().allStopsInOrder
        assertTrue("Top leg must contain ordered stops from boarding to alighting", stopsInTop.size >= 3)
        assertEquals(internacionalSouthboundToCenter, stopsInTop.first().id)
        assertTrue(
            "Stops must progress southward (decreasing latitude from Internacional toward center)",
            stopsInTop.first().lat > stopsInTop.last().lat,
        )
    }

    @Test
    fun stopDirectionResolverDistinguishesOppositeSidesForBoth13CAndReversed13A() {
        val boardSouth = stopsById.getValue(internacionalSouthboundToCenter)
        val boardNorth = stopsById.getValue(internacionalNorthboundToZaluzani)
        val alightSkupstina = stopsById.getValue(skupstinaStopId)
        val alightPozoriste = stopsById.getValue(pozoristeStopId)

        // Line 13C (stored north -> south)
        val route13C = routeMap.getValue("13C")
        val eval13CSouth = StopDirectionResolver.evaluateStopForDestination(route13C, boardSouth, alightSkupstina)
        val eval13CNorth = StopDirectionResolver.evaluateStopForDestination(route13C, boardNorth, alightSkupstina)
        assertEquals(StopDirectionMatchStatus.CONFIRMED_FORWARD, eval13CSouth.status)
        assertTrue((eval13CSouth.travelRelativeRightOffsetMeters ?: -1.0) > 1.5)
        assertEquals(StopDirectionMatchStatus.REJECTED_OPPOSITE, eval13CNorth.status)
        assertTrue((eval13CNorth.travelRelativeRightOffsetMeters ?: 1.0) < -1.5)

        // Line 13A (stored south -> north — REVERSED relative to southbound travel!)
        val route13A = routeMap.getValue("13A")
        val eval13ASouth = StopDirectionResolver.evaluateStopForDestination(route13A, boardSouth, alightPozoriste)
        val eval13ANorth = StopDirectionResolver.evaluateStopForDestination(route13A, boardNorth, alightPozoriste)
        assertEquals(StopDirectionMatchStatus.CONFIRMED_FORWARD, eval13ASouth.status)
        assertTrue((eval13ASouth.travelRelativeRightOffsetMeters ?: -1.0) > 1.5)
        assertEquals(StopDirectionMatchStatus.REJECTED_OPPOSITE, eval13ANorth.status)
        assertTrue((eval13ANorth.travelRelativeRightOffsetMeters ?: 1.0) < -1.5)
    }

    @Test
    fun closerOppositeSideStopNeverWinsForInternacionalOrKasarnaKozara() {
        // Case A: User stands literally 10 m from the WRONG northbound Internacional stop (6577695101),
        // while the RIGHT southbound stop (6577695102) is ~130 m away!
        val rightNextToWrongInternacional = GeoCoord(44.81000, 17.21152)
        val wrongStop = stopsById.getValue(internacionalNorthboundToZaluzani)
        val rightStop = stopsById.getValue(internacionalSouthboundToCenter)
        val dWrong = GeoMath.distanceMeters(rightNextToWrongInternacional, GeoCoord(wrongStop.lat, wrongStop.lon))
        val dRight = GeoMath.distanceMeters(rightNextToWrongInternacional, GeoCoord(rightStop.lat, rightStop.lon))
        assertTrue("Setup check: wrong stop ($dWrong m) must be closer than right stop ($dRight m)", dWrong < dRight)

        val optionsNearWrong = planner.planJourneys(
            rightNextToWrongInternacional,
            hotelKrajina,
            routes,
            emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue("Expected options even when standing next to wrong-side stop", optionsNearWrong.isNotEmpty())
        assertEquals(
            "Planner must cross to southbound Internacional ($internacionalSouthboundToCenter) despite shorter walk to northbound stop",
            internacionalSouthboundToCenter,
            optionsNearWrong.first().boardingStop.id,
        )
        assertTrue(
            "No returned option may board at the closer wrong-side stop",
            optionsNearWrong.none { it.boardingStop.id == internacionalNorthboundToZaluzani },
        )

        // Case B: Kasarna Kozara — from Bingo, wrong-side 700936661 (432 m) is CLOSER than right-side 6577695104 (501 m)!
        val route13C = routeMap.getValue("13C")
        val kasarnaOnlyRoute = route13C.copy(
            stops = route13C.stops.filter { it.id != internacionalSouthboundToCenter && it.id != internacionalNorthboundToZaluzani }
        )
        val alightSkupstina = stopsById.getValue(skupstinaStopId)
        val match = stopMatcher.matchBoardingStop(
            origin = bingoLazarevo,
            candidate = RouteMatchCandidate(
                route = kasarnaOnlyRoute,
                alightingStop = alightSkupstina,
                distanceToDestinationMeters = GeoMath.distanceMeters(hotelKrajina, GeoCoord(alightSkupstina.lat, alightSkupstina.lon)),
                geometryDistanceMeters = 10.0,
                directionHint = "Centar",
            ),
        )
        assertNotNull("Expected Kasarna Kozara southbound match", match)
        assertEquals(
            "Right-side Kasarna Kozara ($kasarnaKozaraSouthboundToCenter, 501m) must beat closer wrong-side ($kasarnaKozaraNorthboundToZaluzani, 432m)",
            kasarnaKozaraSouthboundToCenter,
            match!!.boardingStop.id,
        )
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, match.directionConfidence)
    }

    @Test
    fun northboundOppositeDirectionBusIsRejectedAsDirectApproachingVehicle() {
        val route13C = routeMap.getValue("13C")
        val boardStop = stopsById.getValue(internacionalSouthboundToCenter)
        val alightStop = stopsById.getValue(skupstinaStopId)
        val nowSec = System.currentTimeMillis() / 1000L

        // Bus driving NORTHBOUND (~17 deg, AWAY from center toward Zalužani), right next to Internacional!
        val wrongDirBus = BusVehicle(
            trackerId = "BL-13C-NORTH-WRONG",
            line = "13C",
            lineId = "13C",
            routeName = route13C.name,
            colorHex = route13C.colorHex,
            slug = route13C.slug,
            category = route13C.category,
            lat = 44.8085,
            lon = 17.2108,
            bearing = 17f,
            timestampSec = nowSec,
            speedKmh = 28,
        )

        // Bus driving SOUTHBOUND (~197 deg, TOWARD center), slightly north of Internacional!
        val rightDirBus = wrongDirBus.copy(
            trackerId = "BL-13C-SOUTH-RIGHT",
            lat = 44.8137,
            lon = 17.2128,
            bearing = 197f,
        )

        // Test 1: Only the WRONG northbound bus is active -> must NOT be accepted as direct approaching LIVE_GPS_ESTIMATE
        val wrongOnly = arrivalService.estimateCatchableArrivalForLine(
            stop = boardStop,
            route = route13C,
            vehicles = listOf(wrongDirBus),
            minWalkMinutes = 0,
            targetAlightingStop = alightStop,
        )
        assertNotEquals(
            "Northbound bus driving away from center must not be returned as BL-13C-NORTH-WRONG direct ETA",
            "BL-13C-NORTH-WRONG",
            wrongOnly.catchable.takeIf { !it.requiresTurnaround && it.source == EtaSource.LIVE_GPS_ESTIMATE }?.trackerId,
        )
        assertNull(
            "No direct approaching candidate should accept the opposite-direction northbound bus",
            wrongOnly.allApproachingCandidates.firstOrNull { it.trackerId == "BL-13C-NORTH-WRONG" && !it.requiresTurnaround },
        )

        // Test 2: Both buses active -> ONLY the southbound centerbound bus is selected
        val both = arrivalService.estimateCatchableArrivalForLine(
            stop = boardStop,
            route = route13C,
            vehicles = listOf(wrongDirBus, rightDirBus),
            minWalkMinutes = 0,
            targetAlightingStop = alightStop,
        )
        assertEquals(EtaSource.LIVE_GPS_ESTIMATE, both.catchable.source)
        assertEquals("BL-13C-SOUTH-RIGHT", both.catchable.trackerId)
        assertFalse(both.catchable.requiresTurnaround)
    }

    @Test
    fun line13ADirectionLabelMatchesNovaBolnicaNotZaluzaniWhenHeadingSouth() {
        val graph = graphService.buildOrGetGraph(routes)
        val outFromInternacional = graph.getOutgoing(internacionalSouthboundToCenter)
            .filter { it.routeCode == "13A" }
            .filter { (graph.stopsById[it.toStopId]?.lat ?: 99.0) < stopsById.getValue(internacionalSouthboundToCenter).lat }

        assertTrue("Expected southbound 13A edges from Internacional", outFromInternacional.isNotEmpty())
        outFromInternacional.forEach { edge ->
            assertFalse(
                "Southbound 13A edge toward ${graph.stopsById[edge.toStopId]?.name} must not have directionLabel 'Zalužani', got '${edge.directionLabel}'",
                edge.directionLabel.orEmpty().contains("zaluž", ignoreCase = true) ||
                    edge.directionLabel.orEmpty().contains("zaluz", ignoreCase = true),
            )
            assertTrue(
                "Southbound 13A edge should point toward Nova bolnica, got '${edge.directionLabel}'",
                edge.directionLabel.orEmpty().contains("nova bolnica", ignoreCase = true),
            )
        }
    }
}
