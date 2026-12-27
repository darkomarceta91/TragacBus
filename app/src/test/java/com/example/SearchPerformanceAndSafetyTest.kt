package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class SearchPerformanceAndSafetyTest {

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

    @After
    fun tearDown() {
        TransitPerfLogger.sink = null
    }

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

    private fun createPlanner(
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): Triple<JourneyPlannerService, ArrivalEstimationService, WalkingDirectionsService> {
        val walking = WalkingDirectionsService()
        val arrival = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = arrival,
            transitGraphService = TransitGraphService(),
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
        )
        return Triple(planner, arrival, walking)
    }

    private fun buildSimulatedFleet(
        routes: List<BusRoute>,
        count: Int,
        nowSec: Long,
    ): List<BusVehicle> {
        val vehicles = ArrayList<BusVehicle>(count)
        for (i in 0 until count) {
            val route = routes[i % routes.size]
            val seg = route.ways[i % route.ways.size]
            val pt = seg.points[(i * 3) % seg.points.size]
            vehicles.add(
                BusVehicle(
                    trackerId = "STRESS_${route.code}_$i",
                    line = route.code,
                    lineId = route.code,
                    routeName = route.name,
                    colorHex = route.colorHex,
                    slug = route.slug,
                    category = route.category,
                    lat = pt.lat,
                    lon = pt.lon,
                    bearing = (i * 37f) % 360f,
                    timestampSec = nowSec - (i % 60),
                    speedKmh = 18 + (i % 20),
                )
            )
        }
        return vehicles
    }

    @Test
    fun `repeated searches complete rapidly and emit structured phase logs`() {
        val logs = CopyOnWriteArrayList<String>()
        TransitPerfLogger.sink = { _, msg, _ -> logs.add(msg) }

        val (routes, _) = loadRealDataset()
        val (planner, _, _) = createPlanner()
        val origin = GeoCoord(44.7995, 17.2069) // Lazarevo
        val dest = GeoCoord(44.7568, 17.2039) // Starčevica

        // Warm-up run
        val geomOnly = JourneyPlannerService.PlannerConfig(requireActiveBus = false)
        val firstResults = planner.planJourneys(origin, dest, routes, emptyList(), config = geomOnly)
        assertTrue("Expected at least one route Lazarevo -> Starčevica", firstResults.isNotEmpty())

        val durationsMs = mutableListOf<Double>()
        repeat(6) {
            val t0 = System.nanoTime()
            val res = planner.planJourneys(origin, dest, routes, emptyList(), config = geomOnly)
            val ms = (System.nanoTime() - t0) / 1_000_000.0
            durationsMs.add(ms)
            assertEquals(firstResults.map { it.id }, res.map { it.id })
        }

        val maxMs = durationsMs.maxOrNull() ?: 0.0
        println("PERF repeated_searches(6): avg=${"%.1f".format(durationsMs.average())}ms max=${"%.1f".format(maxMs)}ms")
        assertTrue("Repeated searches should complete safely without stalling, got ${maxMs}ms", maxMs < 10_000.0)
        assertTrue(logs.any { it.contains("SEARCH_START") })
        assertTrue(logs.any { it.contains("GRAPH nodes=") && it.contains("edges=") })
        assertTrue(logs.any { it.contains("BFS_STATS") && it.contains("txCandidates=") })
        assertTrue(logs.any { it.contains("SEARCH_END") && it.contains("lastOk=") })
    }

    @Test
    fun `large GPS fleet stress test with 250 vehicles finishes safely without stalling`() {
        val (routes, _) = loadRealDataset()
        val nowSec = 1_750_000_000L
        val (planner, arrival, _) = createPlanner(nowSec = nowSec)

        // Seed two snapshots so every vehicle uses smoothed history motion
        val fleet1 = buildSimulatedFleet(routes, count = 250, nowSec = nowSec - 10)
        arrival.recordVehicles(fleet1)
        val fleet2 = fleet1.map { it.copy(lat = it.lat + 0.0004, lon = it.lon + 0.0002, timestampSec = nowSec) }
        arrival.recordVehicles(fleet2)

        val origin = GeoCoord(44.7995, 17.2069)
        val dest = GeoCoord(44.7568, 17.2039)

        val startNs = System.nanoTime()
        val results = planner.planJourneys(
            origin,
            dest,
            routes,
            fleet2,
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        println("PERF stress_250_vehicles: elapsed=${"%.1f".format(elapsedMs)}ms results=${results.size}")
        assertTrue("Expected valid options with 250 vehicles", results.isNotEmpty())
        assertTrue("Stress search with 250 vehicles should complete without stalling, got ${elapsedMs}ms", elapsedMs < 15_000.0)
    }

    @Test
    fun `concurrent searches, GPS recording, and corridor updates cause no race or crash`() {
        val (routes, _) = loadRealDataset()
        val nowSec = 1_750_000_000L
        val (planner, arrival, walking) = createPlanner(nowSec = nowSec)
        val fleet = buildSimulatedFleet(routes, count = 80, nowSec = nowSec)

        val pool = Executors.newFixedThreadPool(6)
        val latch = CountDownLatch(12)
        val failure = AtomicReference<Throwable?>(null)
        val completed = AtomicInteger(0)

        val pairs = listOf(
            GeoCoord(44.7995, 17.2069) to GeoCoord(44.7568, 17.2039),
            GeoCoord(44.7568, 17.2039) to GeoCoord(44.7995, 17.2069),
            GeoCoord(44.7722, 17.1910) to GeoCoord(44.7824, 17.2030),
        )

        repeat(4) { worker ->
            pool.execute {
                try {
                    repeat(25) { tick ->
                        val ts = nowSec + tick * 2L
                        val updated = fleet.map {
                            it.copy(
                                lat = it.lat + (tick % 3) * 0.0001,
                                lon = it.lon + (tick % 2) * 0.0001,
                                timestampSec = ts,
                            )
                        }
                        arrival.recordVehicles(updated)
                        if (tick % 5 == 0) {
                            walking.setStreetCorridors(routes.flatMap { it.ways })
                        }
                    }
                    completed.incrementAndGet()
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        }

        repeat(8) { idx ->
            pool.execute {
                try {
                    val (o, d) = pairs[idx % pairs.size]
                    repeat(4) {
                        val res = planner.planJourneys(
                            o,
                            d,
                            routes,
                            fleet,
                            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
                        )
                        assertTrue("Worker $idx returned empty routes unexpectedly", res.isNotEmpty())
                    }
                    completed.incrementAndGet()
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        }

        assertTrue("Concurrent stress test timed out", latch.await(120, TimeUnit.SECONDS))
        pool.shutdownNow()
        val err = failure.get()
        assertTrue("Unexpected concurrency exception: ${err?.stackTraceToString()}", err == null)
        assertEquals(12, completed.get())
    }

    @Test
    fun `cooperative cancellation stops search promptly and returns empty list`() {
        val (routes, _) = loadRealDataset()
        val (planner, _, _) = createPlanner()
        val cancelled = AtomicBoolean(true)

        val t0 = System.nanoTime()
        val res = planner.planJourneys(
            origin = GeoCoord(44.7995, 17.2069),
            destination = GeoCoord(44.7568, 17.2039),
            routes = routes,
            vehicles = emptyList(),
            isCancelled = { cancelled.get() },
        )
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        assertTrue(res.isEmpty())
        assertTrue("Cancelled search should return promptly, took ${elapsedMs}ms", elapsedMs < 1000.0)
    }

    @Test
    fun `unavailable live API logs HTTP failure timing without swallowing exception`() = runBlocking {
        val logs = CopyOnWriteArrayList<String>()
        TransitPerfLogger.sink = { _, msg, _ -> logs.add(msg) }

        val failingApi = object : BlInfoLiveApi {
            override suspend fun fetchLiveVehicles(): BlInfoLiveResponse {
                throw IOException("Network unreachable")
            }
        }
        val service = BlInfoLiveBusService(failingApi)
        var thrown: Throwable? = null
        try {
            service.fetchSnapshot(emptyList())
        } catch (t: Throwable) {
            thrown = t
        }
        assertNotNull(thrown)
        assertTrue(thrown is IOException)
        assertTrue(logs.any { it.contains("HTTP fetchLiveVehicles FAILED") && it.contains("durationMs=") })
    }
}
