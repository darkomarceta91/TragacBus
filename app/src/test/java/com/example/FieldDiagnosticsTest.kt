package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MapPreferences
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.GeoCoord
import com.example.data.model.RouteWaySegment
import com.example.service.ArrivalEstimationService
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.RouteAnalysisService
import com.example.service.RouteDiagnosticsService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.VehicleDirectionStatus
import com.example.service.WalkingDirectionsService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FieldDiagnosticsTest {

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

    private fun loadRealDataset(): Pair<List<BusRoute>, List<BusStop>> {
        val assetFile = listOf(
            File("src/main/assets/bl_routes_osm.json"),
            File("app/src/main/assets/bl_routes_osm.json"),
        ).first { it.exists() }
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val root = moshi.adapter(AssetRoot::class.java).fromJson(assetFile.readText())
            ?: error("Failed to parse bl_routes_osm.json")
        val stops = root.stops.map {
            BusStop(
                id = it.id,
                name = it.name,
                lat = it.lat,
                lon = it.lon,
                lines = it.lines,
                directionHint = it.directionHint,
            )
        }
        val routes = root.routes.map { r ->
            BusRoute(
                code = r.code,
                name = r.name,
                colorHex = r.color,
                slug = r.slug ?: r.code,
                category = r.category ?: "urban",
                ways = r.ways.map { w ->
                    RouteWaySegment(
                        segmentId = w.segmentId,
                        directionHint = w.directionHint,
                        points = w.points.map { GeoCoord(it[0], it[1]) },
                    )
                },
                stops = stops.filter { r.code in it.lines },
            )
        }
        return routes to stops
    }

    @Test
    fun `debug mode defaults to false and persists changes`() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = MapPreferences(ctx)
        prefs.setDebugModeEnabled(false)
        assertFalse(prefs.isDebugModeEnabled())
        prefs.setDebugModeEnabled(true)
        assertTrue(MapPreferences(ctx).isDebugModeEnabled())
        prefs.setDebugModeEnabled(false)
    }

    @Test
    fun `route 13B gap inspector reports 2 disconnected components and preserves original coords`() {
        val (routes, stops) = loadRealDataset()
        val diag = RouteDiagnosticsService()
        val gap = diag.inspectRouteGap("13B", routes, stops)
        assertNotNull("Route 13B must report a real gap", gap)
        gap!!
        assertEquals(2, gap.componentCount)
        assertEquals(61.4, gap.gapMeters, 1.5)
        assertEquals("13B_osm_8", gap.fromSegmentId)
        assertEquals("13B_osm_10", gap.toSegmentId)
        assertTrue(
            "Nearby lines 13/14/17 should be detected in corridor",
            gap.nearbyRouteCodes.containsAll(listOf("13", "14", "17")),
        )
        assertEquals(14, gap.componentStopCounts[0])
        assertEquals(22, gap.componentStopCounts[1])

        // Confirm original route geometry was NOT modified or bridged
        val orig13B = routes.first { it.code == "13B" }
        assertEquals(20, orig13B.ways.size)
        val graph = TransitGraphService().buildGraph(routes)
        val q = graph.getQuality("13B")!!
        assertEquals(2, q.connectedComponents)
        assertFalse(q.isOrderComplete)
    }

    @Test
    fun `vehicle diagnostics accurately flags mapped, off-route, stale, and unmapped lines`() {
        val nowSec = 1_700_000_000L
        val route = BusRoute(
            code = "14",
            name = "A – B",
            colorHex = "#10B981",
            slug = "14",
            category = "urban",
            ways = listOf(
                RouteWaySegment("w1", "N", listOf(GeoCoord(44.7700, 17.1800), GeoCoord(44.7750, 17.1800)))
            ),
            stops = emptyList(),
        )
        val vGood = BusVehicle(
            trackerId = "V1", line = "14", lineId = "14", routeName = "A – B",
            colorHex = "#10B981", slug = "14", category = "urban",
            lat = 44.7720, lon = 17.1800, bearing = 0f, timestampSec = nowSec - 15,
        )
        val vOff = BusVehicle(
            trackerId = "V2", line = "14", lineId = "14", routeName = "A – B",
            colorHex = "#10B981", slug = "14", category = "urban",
            lat = 44.7720, lon = 17.1950, bearing = 0f, timestampSec = nowSec - 15,
        )
        val vStale = BusVehicle(
            trackerId = "V3", line = "14", lineId = "14", routeName = "A – B",
            colorHex = "#10B981", slug = "14", category = "urban",
            lat = 44.7720, lon = 17.1800, bearing = 180f, timestampSec = nowSec - 400,
        )
        val vUnmapped = BusVehicle(
            trackerId = "V4", line = "3", lineId = "3", routeName = "Vrbanja",
            colorHex = "#3B0274", slug = "3", category = "urban",
            lat = 44.7660, lon = 17.1870, bearing = 110f, timestampSec = nowSec - 10,
        )

        val diag = RouteDiagnosticsService(nowEpochSecProvider = { nowSec })
            .inspectVehicles(listOf(vGood, vOff, vStale, vUnmapped), listOf(route))
            .associateBy { it.vehicle.trackerId }

        assertEquals(VehicleDirectionStatus.OK, diag["V1"]!!.directionStatus)
        assertTrue(diag["V1"]!!.isMappedToRoute)
        assertFalse(diag["V1"]!!.isStale)

        assertEquals(VehicleDirectionStatus.OFF_ROUTE, diag["V2"]!!.directionStatus)
        assertFalse(diag["V2"]!!.isMappedToRoute)

        assertTrue(diag["V3"]!!.isStale)
        assertEquals(VehicleDirectionStatus.OK, diag["V3"]!!.directionStatus)

        assertEquals(VehicleDirectionStatus.UNMAPPED_LINE, diag["V4"]!!.directionStatus)
        assertFalse(diag["V4"]!!.isLineInOsm)
    }

    @Test
    fun `all 5 field test scenarios return valid planned routes`() {
        val (routes, _) = loadRealDataset()
        val scenarios = RouteDiagnosticsService().buildFieldTestScenarios()
        assertEquals(5, scenarios.size)
        val walking = WalkingDirectionsService()
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = ArrivalEstimationService(),
            transitGraphService = TransitGraphService(),
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
        )
        scenarios.forEach { sc ->
            val opts = planner.planJourneys(
                sc.originCoord,
                sc.destinationCoord,
                routes,
                emptyList(),
                config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
            )
            assertTrue("Scenario ${sc.title} should yield at least one planned route", opts.isNotEmpty())
            assertTrue(
                "Without GPS, totalDurationMinutes must remain null for ${sc.title}",
                opts.all { it.totalDurationMinutes == null },
            )
            println("FIELD_SCENARIO ${sc.title}: count=${opts.size} top=${opts.first().lineSequenceLabel} tx=${opts.first().transferCount}")
        }
    }
}
