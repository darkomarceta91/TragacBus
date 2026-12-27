package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.RouteWaySegment
import com.example.service.ArrivalEstimationService
import com.example.service.JourneyPlannerService
import com.example.service.RouteAnalysisService
import com.example.service.StopMatchingService
import com.example.service.WalkingDirectionsService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class JourneyPlannerTest {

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
            ?: error("Could not locate bl_routes_osm.json from ${File(".").absolutePath}")

        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val adapter = moshi.adapter(AssetRoot::class.java)
        val root = adapter.fromJson(file.readText()) ?: error("Failed to parse bl_routes_osm.json")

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

        return root.routes.map { r ->
            BusRoute(
                code = r.code,
                name = r.name,
                colorHex = r.color,
                slug = r.slug ?: "linija-${r.code}",
                category = r.category ?: "urban",
                ways = r.ways.mapNotNull { w ->
                    val coords = w.points.filter { it.size >= 2 }.map { GeoCoord(it[0], it[1]) }
                    if (coords.size >= 2) {
                        RouteWaySegment(
                            segmentId = w.segmentId,
                            directionHint = w.directionHint,
                            points = coords,
                        )
                    } else null
                },
                stops = stops.filter { r.code in it.lines },
            )
        }
    }

    @Test
    fun plansDirectRoutesForRealBanjaLukaDestinations() {
        val routes = loadRealRoutes()
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = WalkingDirectionsService(),
            arrivalEstimationService = ArrivalEstimationService(),
        )

        val boska = GeoCoord(44.76929, 17.18956)
        val destinations = listOf(
            "Bingo (Budžak)" to GeoCoord(44.80899, 17.20943),
            "Delta Planet" to GeoCoord(44.77998, 17.20748),
            "UKC RS" to GeoCoord(44.78358, 17.17848),
            "Gimnazija BL" to GeoCoord(44.77000, 17.18344),
            "Lazarevo" to GeoCoord(44.80447, 17.20816),
            "Obilićevo" to GeoCoord(44.76195, 17.19099),
            "Borik" to GeoCoord(44.77065, 17.20298),
        )

        destinations.forEach { (name, coord) ->
            val options = planner.planDirectJourneys(
                origin = boska,
                destination = coord,
                routes = routes,
                vehicles = emptyList(),
                requireActiveBus = false,
            )
            assertTrue("Expected at least 1 direct route for $name", options.isNotEmpty())
            assertTrue("First option should be recommended for $name", options.first().isRecommended)
            options.forEach { opt ->
                assertFalse(
                    "Boarding and alighting must differ for $name line ${opt.lineCode}",
                    opt.boardingStop.id == opt.alightingStop.id,
                )
                assertEquals(EtaSource.UNAVAILABLE, opt.arrival.source)
                assertNull(opt.arrival.etaMinutes)
            }
            val top = options.first()
            println(
                "DEST=$name | TOP=${top.lineCode} | ${top.boardingStop.name} (${top.walkToBoarding.distanceMeters.toInt()}m) -> ${top.alightingStop.name} (${top.walkFromAlighting.distanceMeters.toInt()}m) | stops=${top.stopsCount} | conf=${top.directionConfidence} | alts=${options.drop(1).map { it.lineCode }}"
            )
        }
    }

    @Test
    fun picksFirstCatchableBusAfterWalkTime() {
        val route = BusRoute(
            code = "13",
            name = "Lazarevo – Obilićevo",
            colorHex = "#1664B9",
            slug = "linija-13",
            category = "urban",
            ways = listOf(
                com.example.data.model.RouteWaySegment(
                    segmentId = "s0",
                    directionHint = "Centar",
                    points = listOf(
                        GeoCoord(44.7900, 17.1900),
                        GeoCoord(44.7800, 17.1900),
                        GeoCoord(44.7700, 17.1900),
                    ),
                )
            ),
            stops = emptyList(),
        )
        val stop = BusStop(
            id = "test_stop",
            name = "Test Stanica",
            lat = 44.7700,
            lon = 17.1900,
            lines = listOf("13"),
        )
        // Bus A is ~1 min away (too soon if walking takes 4 min); Bus B is ~5 min away (catchable!)
        val nowSec = System.currentTimeMillis() / 1000L
        val busTooSoon = com.example.data.model.BusVehicle(
            trackerId = "BUS-SOON",
            line = "13",
            lineId = "13",
            routeName = route.name,
            colorHex = route.colorHex,
            slug = route.slug,
            category = route.category,
            lat = 44.7740,
            lon = 17.1900,
            bearing = 180f,
            timestampSec = nowSec,
            speedKmh = 27,
        )
        val busCatchable = busTooSoon.copy(
            trackerId = "BUS-NEXT",
            lat = 44.7900,
            lon = 17.1900,
        )

        val est = ArrivalEstimationService()
        val result = est.estimateCatchableArrivalForLine(
            stop = stop,
            route = route,
            vehicles = listOf(busTooSoon, busCatchable),
            minWalkMinutes = 4,
        )
        assertEquals(EtaSource.LIVE_GPS_ESTIMATE, result.catchable.source)
        assertEquals("BUS-NEXT", result.catchable.trackerId)
        assertTrue("Missed earlier ETA should be recorded (<4 min)", (result.missedEarlierEtaMinutes ?: 99) < 4)
        assertTrue("Catchable ETA should be >= 4 min", (result.catchable.etaMinutes ?: -1) >= 4)
        println("CATCH_TEST | missed=${result.missedEarlierEtaMinutes}m | next=${result.catchable.etaMinutes}m (${result.arrivalClockTime})")
    }

    @Test
    fun reportsLiveMockEtasForRealRoutes() {
        val routes = loadRealRoutes()
        val mockService = com.example.service.MockLiveBusService()
        val vehicles = kotlinx.coroutines.runBlocking { mockService.fetchSnapshot(routes).vehicles }
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = WalkingDirectionsService(),
            arrivalEstimationService = ArrivalEstimationService(),
        )
        val boska = GeoCoord(44.76929, 17.18956)
        val destinations = listOf(
            "Bingo (Budžak)" to GeoCoord(44.80899, 17.20943),
            "Delta Planet" to GeoCoord(44.77998, 17.20748),
            "UKC RS" to GeoCoord(44.78358, 17.17848),
            "Gimnazija BL" to GeoCoord(44.77000, 17.18344),
            "Lazarevo" to GeoCoord(44.80447, 17.20816),
            "Obilićevo" to GeoCoord(44.76195, 17.19099),
            "Borik" to GeoCoord(44.77065, 17.20298),
        )
        var liveCount = 0
        destinations.forEach { (name, coord) ->
            val options = planner.planDirectJourneys(boska, coord, routes, vehicles, requireActiveBus = false)
            val withEta = options.filter { it.arrival.source == EtaSource.LIVE_GPS_ESTIMATE }
            val withMissed = options.filter { it.earliestMissedEtaMinutes != null }
            liveCount += withEta.size + withMissed.size
            println("LIVE_DEST=$name | withEta=${withEta.map { "${it.lineCode}:${it.arrival.etaMinutes}m" }} | missed=${withMissed.map { "${it.lineCode}:${it.earliestMissedEtaMinutes}m(walk=${it.walkToBoarding.durationMinutes}m)" }} | totalOpts=${options.size}")
        }
        assertTrue("Expected multiple destinations to receive live GPS telemetry (catchable or missed-on-foot)", liveCount > 0)
    }
}
