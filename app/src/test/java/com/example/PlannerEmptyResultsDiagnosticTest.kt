package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.RouteWaySegment
import com.example.data.remote.BlInfoLiveApi
import com.example.data.remote.BlInfoLiveResponse
import com.example.service.ArrivalEstimationService
import com.example.service.BlInfoLiveBusService
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.RouteAnalysisService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.TransitPerfLogger
import com.example.service.WalkingDirectionsService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlannerEmptyResultsDiagnosticTest {

    private val nowSec = 1_798_274_459L
    private val capturedLogs = ArrayList<String>()

    @Before
    fun setUp() {
        capturedLogs.clear()
        TransitPerfLogger.sink = { _, message, _ -> capturedLogs.add(message) }
    }

    @After
    fun tearDown() {
        TransitPerfLogger.sink = null
    }

    private fun makePlanner(
        now: Long = nowSec,
    ): Pair<JourneyPlannerService, ArrivalEstimationService> {
        val walking = WalkingDirectionsService()
        val arrival = ArrivalEstimationService(nowEpochSecProvider = { now })
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = arrival,
            transitGraphService = TransitGraphService(),
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
        )
        return planner to arrival
    }

    private fun makeNorthSouthRoute(
        code: String = "13",
        hasGpsCoverage: Boolean = true,
    ): BusRoute {
        val sN = BusStop("${code}_n", "Sjever $code", 44.7880, 17.18990, listOf(code))
        val sM = BusStop("${code}_m", "Centar $code", 44.7780, 17.18990, listOf(code))
        val sS = BusStop("${code}_s", "Jug $code", 44.7680, 17.18990, listOf(code))
        return BusRoute(
            code = code,
            name = "Sjever – Jug ($code)",
            colorHex = "#1664B9",
            slug = "linija-${code.lowercase()}",
            category = "urban",
            hasGpsCoverage = hasGpsCoverage,
            ways = listOf(
                RouteWaySegment(
                    segmentId = "${code}_w0",
                    directionHint = "Jug",
                    points = listOf(
                        GeoCoord(44.7960, 17.19000),
                        GeoCoord(44.7880, 17.19000),
                        GeoCoord(44.7780, 17.19000),
                        GeoCoord(44.7680, 17.19000),
                    ),
                ),
            ),
            stops = listOf(sN, sM, sS),
        )
    }

    private fun makeEastWestRoute(
        code: String = "14",
        hasGpsCoverage: Boolean = true,
    ): BusRoute {
        val sW = BusStop("${code}_w", "Zapad $code", 44.77790, 17.18990, listOf(code))
        val sE = BusStop("${code}_e", "Istok $code", 44.77790, 17.21200, listOf(code))
        return BusRoute(
            code = code,
            name = "Zapad – Istok ($code)",
            colorHex = "#2EB286",
            slug = "linija-${code.lowercase()}",
            category = "urban",
            hasGpsCoverage = hasGpsCoverage,
            ways = listOf(
                RouteWaySegment(
                    segmentId = "${code}_w0",
                    directionHint = "Istok",
                    points = listOf(
                        GeoCoord(44.77800, 17.12000),
                        GeoCoord(44.77800, 17.18990),
                        GeoCoord(44.77800, 17.21200),
                    ),
                ),
            ),
            stops = listOf(sW, sE),
        )
    }

    private fun makeVehicle(
        trackerId: String,
        line: String,
        lat: Double,
        lon: Double,
        bearing: Float? = 180f,
        timestampSec: Long = nowSec - 10L,
        speedKmh: Int? = 25,
    ): BusVehicle = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        routeName = "Line $line",
        colorHex = "#1664B9",
        slug = "linija-${line.lowercase()}",
        category = "urban",
        lat = lat,
        lon = lon,
        bearing = bearing,
        timestampSec = timestampSec,
        speedKmh = speedKmh,
    )

    private fun assertAllDiagnosticTagsEmitted() {
        val requiredTags = listOf(
            "PLANNER_REQUEST",
            "GPS_ACTIVE_VEHICLES",
            "GRAPH_CANDIDATES",
            "DIRECT_CANDIDATES",
            "MATCHED_ORIGIN_STOPS",
            "MATCHED_DESTINATION_STOPS",
            "TRANSFER_CANDIDATES",
            "REJECTED_NO_GPS",
            "REJECTED_STALE_GPS",
            "REJECTED_WRONG_DIRECTION",
            "REJECTED_OFF_ROUTE",
            "REJECTED_STOP_MATCH",
            "FINAL_RECOMMENDATIONS",
        )
        requiredTags.forEach { tag ->
            assertTrue(
                "Missing diagnostic tag '$tag' in logs: $capturedLogs",
                capturedLogs.any { it.contains(tag) },
            )
        }
    }

    @Test
    fun `01 route exists when matching stops and lines exist`() {
        val (planner, _) = makePlanner()
        val route = makeNorthSouthRoute("13")
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.7680, 17.18975),
            routes = listOf(route),
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue("Graph route should exist with matching stops and line", options.isNotEmpty())
        assertEquals("13", options.first().lineCode)
        assertAllDiagnosticTagsEmitted()
    }

    @Test
    fun `02 direct line accepted with valid active GPS bus`() {
        val (planner, _) = makePlanner()
        val route = makeNorthSouthRoute("13")
        val bus = makeVehicle("LIVE-13", "13", lat = 44.7940, lon = 17.19000, bearing = 180f)
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.7680, 17.18975),
            routes = listOf(route),
            vehicles = listOf(bus),
        )
        assertTrue("Direct line with fresh forward GPS bus must be accepted", options.isNotEmpty())
        assertEquals(0, options.first().transferCount)
        assertEquals(EtaSource.LIVE_GPS_ESTIMATE, options.first().arrival.source)
        assertAllDiagnosticTagsEmitted()
    }

    @Test
    fun `03 single transfer route accepted when both segments have valid active buses`() {
        val (planner, _) = makePlanner()
        val r13 = makeNorthSouthRoute("13")
        val r14 = makeEastWestRoute("14")
        val bus13 = makeVehicle("LIVE-13", "13", lat = 44.7940, lon = 17.19000, bearing = 180f, speedKmh = 25)
        // ~4.7 km west of transfer stop at 20 km/h (~14 min ETA) -> catchable after leg 1 ride + buffer
        val bus14 = makeVehicle("LIVE-14", "14", lat = 44.77800, lon = 17.13000, bearing = 90f, speedKmh = 20)
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.77790, 17.21220),
            routes = listOf(r13, r14),
            vehicles = listOf(bus13, bus14),
        )
        val oneTransfer = options.firstOrNull { it.transferCount == 1 }
        assertTrue("Expected a 1-transfer journey (13 -> 14) with both live buses, got=${options.map { it.lineSequenceLabel }}", oneTransfer != null)
        assertEquals(listOf("13", "14"), oneTransfer!!.legs.map { it.lineCode })
        assertAllDiagnosticTagsEmitted()
    }

    @Test
    fun `04 stale GPS vehicle is rejected and logged under REJECTED_STALE_GPS`() {
        val (planner, _) = makePlanner()
        val route = makeNorthSouthRoute("13")
        val staleBus = makeVehicle("STALE-13", "13", lat = 44.7940, lon = 17.19000, bearing = 180f, timestampSec = nowSec - 600L)
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.7680, 17.18975),
            routes = listOf(route),
            vehicles = listOf(staleBus),
        )
        assertTrue("Stale bus must be rejected", options.isEmpty())
        assertTrue(
            "Expected REJECTED_STALE_GPS with stale_vehicle_age reason: $capturedLogs",
            capturedLogs.any { it.contains("REJECTED_STALE_GPS") && it.contains("stale_vehicle_age") },
        )
    }

    @Test
    fun `05 opposite direction bus is rejected and logged under REJECTED_WRONG_DIRECTION`() {
        val (planner, _) = makePlanner()
        val route = makeNorthSouthRoute("13")
        val oppositeBus = makeVehicle("OPP-13", "13", lat = 44.7940, lon = 17.19000, bearing = 0f)
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.7680, 17.18975),
            routes = listOf(route),
            vehicles = listOf(oppositeBus),
        )
        assertTrue("Opposite-direction bus must be rejected", options.isEmpty())
        assertTrue(
            "Expected REJECTED_WRONG_DIRECTION log: $capturedLogs",
            capturedLogs.any { it.contains("REJECTED_WRONG_DIRECTION") && it.contains("heading_mismatch") },
        )
    }

    @Test
    fun `06 line without GPS coverage is rejected and logged under REJECTED_NO_GPS`() {
        val (planner, _) = makePlanner()
        val noGpsRoute = makeNorthSouthRoute("9C", hasGpsCoverage = false)
        val bus = makeVehicle("LIVE-9C", "9C", lat = 44.7940, lon = 17.19000, bearing = 180f)
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.7680, 17.18975),
            routes = listOf(noGpsRoute),
            vehicles = listOf(bus),
        )
        assertTrue("Line with hasGpsCoverage=false must be rejected when requireActiveBus=true", options.isEmpty())
        assertTrue(
            "Expected REJECTED_NO_GPS with route_has_no_gps_coverage: $capturedLogs",
            capturedLogs.any { it.contains("REJECTED_NO_GPS") && it.contains("route_has_no_gps_coverage:9C") },
        )
    }

    @Test
    fun `07 empty GPS feed returns empty list and logs REJECTED_NO_GPS`() {
        val (planner, _) = makePlanner()
        val route = makeNorthSouthRoute("13")
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.7680, 17.18975),
            routes = listOf(route),
            vehicles = emptyList(),
        )
        assertTrue("Empty GPS feed must return no recommendations", options.isEmpty())
        assertTrue(
            "Expected REJECTED_NO_GPS with no_vehicle_for_line:13: $capturedLogs",
            capturedLogs.any { it.contains("REJECTED_NO_GPS") && it.contains("no_vehicle_for_line:13") },
        )
    }

    @Test
    fun `08 disconnected graph returns empty list and logs MATCHED_DESTINATION_STOPS`() {
        val (planner, _) = makePlanner()
        val route = makeNorthSouthRoute("13")
        val bus = makeVehicle("LIVE-13", "13", lat = 44.7940, lon = 17.19000, bearing = 180f)
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.8300, 17.25000), // far from any stop
            routes = listOf(route),
            vehicles = listOf(bus),
        )
        assertTrue("Disconnected destination must return empty list", options.isEmpty())
        assertTrue(
            "Expected REJECTED_STOP_MATCH log for unreachable destination: $capturedLogs",
            capturedLogs.any { it.contains("REJECTED_STOP_MATCH") },
        )
    }

    @Test
    fun `09 real BLinfo live schema without per-vehicle timestamp uses fresh root timestamp and yields estimated planner candidate`() = runBlocking {
        // Mirrors exact schema returned by https://blinfo.eu/api/live.php:
        // root has `timestamp`, vehicles have `bearing` but NO `timestamp` and NO `speed`.
        val realSchemaJson = """
            {
              "status": "success",
              "source": "cloudflare_edge_live",
              "timestamp": $nowSec,
              "count": 1,
              "active_lines": {"13": 1},
              "vehicles": [
                {
                  "tracker_id": "28992",
                  "line": "13",
                  "line_id": "71",
                  "route_name": "Lazarevo ◄► Obilićevo",
                  "color": "#46b683",
                  "slug": "linija-13",
                  "category": "Gradske linije",
                  "lat": 44.7940,
                  "lon": 17.19000,
                  "bearing": 180
                }
              ]
            }
        """.trimIndent()
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val response = moshi.adapter(BlInfoLiveResponse::class.java).fromJson(realSchemaJson)!!
        val liveService = BlInfoLiveBusService(
            api = object : BlInfoLiveApi {
                override suspend fun fetchLiveVehicles(): BlInfoLiveResponse = response
            },
            nowEpochSecProvider = { nowSec },
        )
        val route = makeNorthSouthRoute("13")
        val snapshot = liveService.fetchSnapshot(listOf(route))

        // Fixed behavior: inherits fresh root timestamp when per-vehicle timestamp is missing.
        assertEquals(1, snapshot.vehicles.size)
        assertEquals(nowSec, snapshot.vehicles.first().timestampSec)
        assertTrue(
            "Expected missingVehicleTs=1 and usedRootTs=1 in GPS_ACTIVE_VEHICLES log: $capturedLogs",
            capturedLogs.any {
                it.contains("GPS_ACTIVE_VEHICLES") &&
                    it.contains("missingVehicleTs=1") &&
                    it.contains("usedRootTs=1") &&
                    it.contains("freshAfterParse=1")
            },
        )

        val (planner, _) = makePlanner()
        val options = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18975),
            destination = GeoCoord(44.7680, 17.18975),
            routes = listOf(route),
            vehicles = snapshot.vehicles,
        )
        assertTrue("Expected valid direct option after root timestamp fix + bearing-only fallback", options.isNotEmpty())
        val first = options.first()
        assertEquals(EtaSource.LIVE_GPS_ESTIMATE, first.arrival.source)
        assertEquals(com.example.data.model.EtaStatus.ESTIMATED, first.arrival.etaStatus)
        assertEquals("28992", first.arrival.trackerId)
    }
}
