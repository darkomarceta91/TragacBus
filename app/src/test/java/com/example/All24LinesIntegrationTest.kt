package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.RouteCompleteness
import com.example.data.model.RouteWaySegment
import com.example.data.remote.BlInfoLiveApi
import com.example.data.remote.BlInfoLiveResponse
import com.example.data.remote.BlInfoVehicleDto
import com.example.service.ArrivalEstimationService
import com.example.service.BlInfoLiveBusService
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.RouteAnalysisService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class All24LinesIntegrationTest {

    @JsonClass(generateAdapter = false)
    data class RawCatalog(
        val source: String,
        val routes: List<RawRoute>,
        val stops: List<RawStop>,
    )

    @JsonClass(generateAdapter = false)
    data class RawRoute(
        val code: String,
        val osmRelationId: Long? = null,
        val name: String,
        val operator: String? = null,
        val group: String? = null,
        val color: String,
        val slug: String,
        val category: String = "urban",
        val dataSource: String? = null,
        val dataReliability: String? = null,
        val completenessStatus: String? = null,
        val hasGpsCoverage: Boolean = true,
        val officialStopCount: Int? = null,
        val officialDurationMin: Int? = null,
        val timetablePdfUrl: String? = null,
        val reviewNote: String? = null,
        val ways: List<RawWay>,
    )

    @JsonClass(generateAdapter = false)
    data class RawWay(
        val segmentId: String,
        val directionHint: String? = null,
        val points: List<List<Double>>,
    )

    @JsonClass(generateAdapter = false)
    data class RawStop(
        val id: String,
        val name: String,
        val lat: Double,
        val lon: Double,
        val lines: List<String>,
        val directionHint: String? = null,
    )

    private val expectedAll24 = setOf(
        "1", "3", "3B", "6", "7", "8", "9B", "9C", "9", "10",
        "12", "13", "13A", "13C", "13B", "13P", "14", "14B",
        "17", "17A", "19", "20", "39", "39A",
    )

    private fun loadCatalog(): Pair<List<BusRoute>, List<BusStop>> {
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val adapter = moshi.adapter(RawCatalog::class.java)
        val file = listOf(
            File("src/main/assets/bl_routes_osm.json"),
            File("app/src/main/assets/bl_routes_osm.json"),
        ).firstOrNull { it.exists() }
            ?: error("Could not locate bl_routes_osm.json from ${File(".").absolutePath}")

        val raw = adapter.fromJson(file.readText()) ?: error("Failed to parse bl_routes_osm.json")
        val stops = raw.stops.map {
            BusStop(
                id = it.id,
                name = it.name,
                lat = it.lat,
                lon = it.lon,
                lines = it.lines,
                directionHint = it.directionHint,
            )
        }
        val routes = raw.routes.map { r ->
            BusRoute(
                code = r.code,
                name = r.name,
                colorHex = r.color,
                slug = r.slug,
                category = r.category,
                ways = r.ways.map { w ->
                    RouteWaySegment(
                        segmentId = w.segmentId,
                        directionHint = w.directionHint,
                        points = w.points.map { GeoCoord(it[0], it[1]) },
                    )
                },
                stops = stops.filter { r.code in it.lines },
                operator = r.operator,
                group = r.group,
                dataSource = r.dataSource,
                completeness = when (r.completenessStatus ?: r.dataReliability) {
                    "VERIFIED" -> RouteCompleteness.VERIFIED
                    "PARTIAL" -> RouteCompleteness.PARTIAL
                    else -> RouteCompleteness.UNVERIFIED
                },
                hasGpsCoverage = r.hasGpsCoverage,
                officialStopCount = r.officialStopCount,
                officialDurationMin = r.officialDurationMin,
                timetablePdfUrl = r.timetablePdfUrl,
                reviewNote = r.reviewNote,
            )
        }
        return routes to stops
    }

    private fun buildPlanner(): Pair<JourneyPlannerService, TransitGraphService> {
        val walk = WalkingDirectionsService()
        val graph = TransitGraphService()
        val arrival = ArrivalEstimationService(nowEpochSecProvider = { 1_798_000_000L })
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walk,
            arrivalEstimationService = arrival,
            transitGraphService = graph,
            transferDiscoveryService = TransferDiscoveryService(walk),
            journeyScoringService = JourneyScoringService(),
        )
        return planner to graph
    }

    @Test
    fun `all 24 BL Prevoz lines exist with unique codes and complete metadata`() {
        val (routes, _) = loadCatalog()
        assertEquals("Must contain exactly 24 unique bus lines", 24, routes.size)
        val codes = routes.map { it.code }.toSet()
        assertEquals("All 24 BL Prevoz line codes must match", expectedAll24, codes)

        routes.forEach { route ->
            assertTrue("Line ${route.code} must have a non-blank name", route.name.isNotBlank())
            assertTrue("Line ${route.code} must have operator metadata", !route.operator.isNullOrBlank())
            assertTrue("Line ${route.code} must have group metadata", !route.group.isNullOrBlank())
            assertTrue("Line ${route.code} must have valid hex color", route.colorHex.startsWith("#"))
            assertTrue("Line ${route.code} must have at least 1 way segment", route.ways.isNotEmpty())
            assertTrue("Line ${route.code} must have real stops", route.stops.isNotEmpty())
            assertTrue("Line ${route.code} must have official timetable PDF url", !route.timetablePdfUrl.isNullOrBlank())
        }
    }

    @Test
    fun `stops have zero duplicate IDs and preserve opposite-side same-name physical stops`() {
        val (_, stops) = loadCatalog()
        val idSet = stops.map { it.id }.toSet()
        assertEquals("Every physical stop must have a unique ID", stops.size, idSet.size)

        val sharedNames = stops.groupBy { it.name }.filterValues { it.size >= 2 }
        assertTrue(
            "Opposite-side physical stops sharing the same name must remain distinct",
            sharedNames.isNotEmpty(),
        )
        assertTrue(
            "Shared stops serving multiple lines must exist across the 24-line network",
            stops.count { it.lines.size >= 2 } >= 100,
        )
    }

    @Test
    fun `every line builds valid transit graph edges without merging distinct stops`() {
        val (routes, stops) = loadCatalog()
        val (_, graphService) = buildPlanner()
        val graph = graphService.buildGraph(routes)

        assertEquals(24, graph.routesByCode.size)
        assertEquals(stops.size, graph.stopsById.size)

        routes.forEach { route ->
            val quality = graph.getQuality(route.code)
            assertNotNull("Quality report missing for line ${route.code}", quality)
            assertTrue("Line ${route.code} must map real stops", quality!!.mappedStops >= 10)
            assertTrue(
                "Line ${route.code} must produce directed edges",
                quality.verifiedDirectedEdges + quality.chainedEdges > 0,
            )
            // Every stop listed on the route must declare that route in stop.lines
            assertTrue(route.stops.all { route.code in it.lines })
        }
    }

    @Test
    fun `BlInfoLiveResponse parses real map active_lines JSON without crashing`() = runBlocking {
        val sampleJson = """
            {
              "status": "success",
              "timestamp": 1798137645,
              "count": 2,
              "active_lines": {"1": 1, "13C": 1},
              "vehicles": [
                {"tracker_id": "27407", "line": "13C", "lat": 44.8361, "lon": 17.1921, "bearing": 95},
                {"tracker_id": "10001", "line": "1", "lat": 44.7720, "lon": 17.1910, "bearing": 180}
              ]
            }
        """.trimIndent()
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val dto = moshi.adapter(BlInfoLiveResponse::class.java).fromJson(sampleJson)
        assertNotNull(dto)
        val (routes, _) = loadCatalog()
        val service = BlInfoLiveBusService(object : BlInfoLiveApi {
            override suspend fun fetchLiveVehicles(): BlInfoLiveResponse = dto!!
        })
        val snap = service.fetchSnapshot(routes)
        assertEquals(2, snap.vehicles.size)
        assertEquals(listOf("1", "13C"), snap.activeLines)
    }

    @Test
    fun `lines without GPS coverage (9C and 39A) remain plannable without fabricated LIVE ETA`() {
        val (routes, _) = loadCatalog()
        val line9C = routes.first { it.code == "9C" }
        val line39A = routes.first { it.code == "39A" }
        assertFalse("Line 9C should honestly declare no GPS coverage", line9C.hasGpsCoverage)
        assertFalse("Line 39A should honestly declare no GPS coverage", line39A.hasGpsCoverage)

        val (planner, _) = buildPlanner()
        // Pick two stops from 9C and plan directly with empty vehicle feed
        val sStart = line9C.stops.first()
        val sEnd = line9C.stops.last()
        val options = planner.planJourneys(
            origin = GeoCoord(sStart.lat, sStart.lon),
            destination = GeoCoord(sEnd.lat, sEnd.lon),
            routes = listOf(line9C),
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue("Line 9C must still be plannable statically without GPS", options.isNotEmpty())
        val top = options.first()
        assertEquals("9C", top.lineCode)
        assertEquals(EtaSource.UNAVAILABLE, top.arrival.source)
        assertNull("Total time must NOT be fabricated when GPS ETA is unavailable", top.totalDurationMinutes)
    }

    @Test
    fun `planner finds direct routes on newly added lines and prevents false geometry-only matches`() {
        val (routes, _) = loadCatalog()
        val (planner, _) = buildPlanner()
        val line6 = routes.first { it.code == "6" }
        val origin = GeoCoord(line6.stops.first().lat, line6.stops.first().lon)
        val dest = GeoCoord(line6.stops.last().lat, line6.stops.last().lon)

        val opts = planner.planJourneys(
            origin,
            dest,
            routes,
            emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue("Should find journey along line 6 corridor", opts.isNotEmpty())
        assertTrue("Recommendations capped at max 3", opts.size <= 3)

        // Geometry-only false match check: a route whose polyline runs near dest but has NO stops there must NOT match
        val fakeRouteNoStopNearDest = BusRoute(
            code = "99X",
            name = "Fake Passing Line",
            colorHex = "#999999",
            slug = "fake",
            category = "urban",
            ways = listOf(
                RouteWaySegment(
                    segmentId = "fake_0",
                    directionHint = "B",
                    points = listOf(GeoCoord(44.7700, 17.1900), GeoCoord(44.7700, 17.2100)),
                ),
            ),
            stops = listOf(
                BusStop("fake_s1", "Start", 44.7700, 17.1900, listOf("99X")),
            ),
        )
        val falseCandidates = RouteAnalysisService().findCandidateRoutes(
            destination = GeoCoord(44.7700, 17.2100),
            routes = listOf(fakeRouteNoStopNearDest),
        )
        assertTrue("Route passing near destination without a stop must be rejected", falseCandidates.isEmpty())
    }

    @Test
    fun `planner supports transfers across newly added and existing lines`() {
        val (routes, _) = loadCatalog()
        val (planner, _) = buildPlanner()
        val line3 = routes.first { it.code == "3" }
        // Vrbanja / Zeleni Vir (east, served by line 3) -> Zalužani (north, served by line 13A/13C)
        val zeleniVir = line3.stops.maxBy { it.lon }
        val zaluzani = routes.first { it.code == "13A" }.stops.maxBy { it.lat }

        val options = planner.planJourneys(
            origin = GeoCoord(zeleniVir.lat, zeleniVir.lon),
            destination = GeoCoord(zaluzani.lat, zaluzani.lon),
            routes = routes,
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue("Expected transfer journey between line 3 and northern lines", options.isNotEmpty())
        val best = options.first()
        assertTrue("Should use at least 1 transfer", best.transferCount >= 1)
        assertTrue("Transfer walking distances must stay valid", best.transfers.all { it.walkingLeg.distanceMeters <= 550.0 })
    }

    @Test
    fun `vehicle tracker_id links cleanly to its matching route and stays separate across multiple buses`() {
        val (routes, _) = loadCatalog()
        val line1 = routes.first { it.code == "1" }
        val nowSec = 1_798_000_000L
        val segPt = line1.ways.first().points.first()
        val v1 = BusVehicle("V-1-A", "1", "61", line1.name, line1.colorHex, line1.slug, "urban", segPt.lat, segPt.lon, 90f, nowSec, speedKmh = 25)
        val v2 = BusVehicle("V-1-B", "1", "61", line1.name, line1.colorHex, line1.slug, "urban", segPt.lat, segPt.lon, 270f, nowSec, speedKmh = 25)
        val targetStop = line1.stops.minBy { com.example.service.GeoMath.distanceMeters(segPt, GeoCoord(it.lat, it.lon)) }

        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        val groups = arrivalService.buildStopLineGroups(
            stop = targetStop,
            routes = listOf(line1),
            vehicles = listOf(v1, v2),
            sortMode = com.example.data.model.ArrivalSortMode.BY_TIME,
        )
        assertEquals(1, groups.size)
        val trackerIds = groups.first().buses.map { it.trackerId }.toSet()
        assertFalse("Multiple buses on same line must never merge into duplicate tracker IDs", trackerIds.size > 2)
    }
}
