package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.GeoCoord
import com.example.data.model.RouteWaySegment
import com.example.data.model.TransitLeg
import com.example.service.ArrivalEstimationService
import com.example.service.GeoMath
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.RouteAnalysisService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression tests for the real Bingo Lazarevo -> Stepe Bar, Starčevica transfer case,
 * verifying graph discovery, strict GPS gating (requireActiveBus = true), earlier-arriving
 * transfer-bus handling (timed risk with null totalDurationMinutes), and honest empty diagnostics.
 */
class BingoLazarevoToStepeBarRegressionTest {

    private val bingoLazarevo = GeoCoord(44.80899, 17.20943)
    private val stepeBarStarcevica = GeoCoord(44.7660, 17.2040)

    private data class AssetRoot(val routes: List<AssetRoute>, val stops: List<AssetStop>)
    private data class AssetRoute(
        val code: String,
        val name: String,
        val color: String,
        val slug: String? = null,
        val category: String? = null,
        val hasGpsCoverage: Boolean? = null,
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

    private fun loadRealRoutes(): Pair<List<BusRoute>, List<BusStop>> {
        val file = listOf(
            File("src/main/assets/bl_routes_osm.json"),
            File("app/src/main/assets/bl_routes_osm.json"),
        ).firstOrNull { it.exists() }
            ?: error("Could not locate bl_routes_osm.json from ${File(".").absolutePath}")

        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val root = moshi.adapter(AssetRoot::class.java).fromJson(file.readText())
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
                slug = r.slug ?: "linija-${r.code}",
                category = r.category ?: "urban",
                hasGpsCoverage = r.hasGpsCoverage ?: true,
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
        return routes to stops
    }

    private fun createPlanner(nowSec: Long): JourneyPlannerService {
        val walking = WalkingDirectionsService()
        return JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = ArrivalEstimationService(nowEpochSecProvider = { nowSec }),
            transitGraphService = TransitGraphService(),
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
        )
    }

    /**
     * Places a synthetic probe vehicle strictly along the real oriented OSM way matching [leg]'s
     * boarding->alighting travel direction, upstream of [leg.boardingStop].
     */
    private fun makeVehicleForLeg(
        trackerId: String,
        route: BusRoute,
        leg: TransitLeg,
        nowSec: Long,
        distanceBackMeters: Double,
        ageSec: Long = 10L,
        speedKmh: Int = 25,
        reverseHeading: Boolean = false,
        lateralOffsetMeters: Double = 0.0,
    ): BusVehicle {
        val boardCoord = GeoCoord(leg.boardingStop.lat, leg.boardingStop.lon)
        val legHeading = if (leg.routePolyline.size >= 2) {
            val endIdx = (leg.routePolyline.size - 1).coerceAtMost(3)
            GeoMath.bearingDegrees(leg.routePolyline.first(), leg.routePolyline[endIdx])
        } else {
            GeoMath.bearingDegrees(boardCoord, GeoCoord(leg.alightingStop.lat, leg.alightingStop.lon))
        }

        // Find the real oriented way segment matching boardingStop & leg direction
        var bestCoord: GeoCoord? = null
        var bestHeading = legHeading
        var bestScore = Double.MAX_VALUE
        for (way in route.ways) {
            for (rev in listOf(false, true)) {
                val pts = if (rev) way.points.asReversed() else way.points
                if (pts.size < 2) continue
                val proj = GeoMath.projectOntoPolyline(pts, boardCoord)
                if (proj.crossTrackMeters > 120.0) continue
                val segSampleA = GeoMath.sampleAtDistance(pts, (proj.distanceAlongMeters - 10.0).coerceAtLeast(0.0)).coord
                val segSampleB = GeoMath.sampleAtDistance(pts, (proj.distanceAlongMeters + 35.0).coerceAtMost(proj.totalLengthMeters)).coord
                if (GeoMath.distanceMeters(segSampleA, segSampleB) < 5.0) continue
                val segHeading = GeoMath.bearingDegrees(segSampleA, segSampleB)
                val angleDiff = GeoMath.angleDifferenceDegrees(legHeading, segHeading)
                if (angleDiff > 75f) continue
                if (proj.distanceAlongMeters < 150.0) continue

                val sampleDist = (proj.distanceAlongMeters - distanceBackMeters).coerceAtLeast(20.0)
                val aheadDist = (sampleDist + 35.0).coerceAtMost(proj.totalLengthMeters)
                if (aheadDist - sampleDist < 5.0) continue

                val score = proj.crossTrackMeters + angleDiff * 2.0 -
                    if (proj.distanceAlongMeters >= distanceBackMeters) 50.0 else 0.0
                if (score < bestScore) {
                    bestScore = score
                    val pt = GeoMath.sampleAtDistance(pts, sampleDist).coord
                    val ahead = GeoMath.sampleAtDistance(pts, aheadDist).coord
                    bestCoord = pt
                    bestHeading = GeoMath.bearingDegrees(pt, ahead)
                }
            }
        }

        val base = bestCoord ?: error("Could not place upstream probe vehicle for line ${route.code} at ${leg.boardingStop.name}")
        val placed = if (lateralOffsetMeters > 0.0) {
            GeoCoord(base.lat + lateralOffsetMeters / 111_320.0, base.lon + lateralOffsetMeters / 79_000.0)
        } else {
            base
        }
        val heading = if (reverseHeading) ((bestHeading + 180f) % 360f) else bestHeading

        return BusVehicle(
            trackerId = trackerId,
            line = route.code,
            lineId = route.code,
            routeName = route.name,
            colorHex = route.colorHex,
            slug = route.slug,
            category = route.category,
            lat = placed.lat,
            lon = placed.lon,
            bearing = heading,
            timestampSec = nowSec - ageSec,
            directionLabel = null,
            speedKmh = speedKmh,
        )
    }

    @Test
    fun `graph discovers 13C to 12 via Skupstina to real Starcevica stop`() {
        val nowSec = 1_760_000_000L
        val (routes, _) = loadRealRoutes()
        val planner = createPlanner(nowSec)

        val graphOpts = planner.planJourneys(
            origin = bingoLazarevo,
            destination = stepeBarStarcevica,
            routes = routes,
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(
                requireActiveBus = false,
                maxResults = 15,
            ),
        )

        assertTrue("Graph must discover transfer options", graphOpts.isNotEmpty())
        val opt13CTo12 = graphOpts.firstOrNull { opt ->
            opt.legs.size == 2 &&
                opt.legs[0].lineCode.equals("13C", ignoreCase = true) &&
                opt.legs[1].lineCode.equals("12", ignoreCase = true)
        }
        assertNotNull("Expected 13C -> 12 transfer path in graph", opt13CTo12)
        assertEquals("osm_node_4352604489", opt13CTo12!!.legs[0].alightingStop.id)
        assertEquals("osm_node_3595959381", opt13CTo12.legs[1].alightingStop.id)
    }

    @Test
    fun `no live vehicles returns empty options with honest transfer diagnostic`() {
        val nowSec = 1_760_000_000L
        val (routes, _) = loadRealRoutes()
        val planner = createPlanner(nowSec)

        val result = planner.planJourneysWithDiagnostics(
            origin = bingoLazarevo,
            destination = stepeBarStarcevica,
            routes = routes,
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = true),
        )

        assertTrue("requireActiveBus=true must never return options without live buses", result.options.isEmpty())
        val diag = result.diagnostic
        assertNotNull("Empty live result must provide structured diagnostic", diag)
        assertTrue("Diagnostic must report graph-discovered transfer candidates", diag!!.graphCandidatesCount >= 1)
        assertNotNull("Diagnostic must include suggested transfer stop name", diag.sampleTransferStopName)
        assertTrue("Diagnostic must list missing active-bus lines", diag.missingBusLineCodes.isNotEmpty())
    }

    @Test
    fun `both legs with fresh right-direction GPS accepts 13C to 12 with timed transfer risk when leg 2 arrives earlier`() {
        val nowSec = 1_760_000_000L
        val (routes, _) = loadRealRoutes()
        val routeByCode = routes.associateBy { it.code.trim().uppercase() }
        val planner = createPlanner(nowSec)

        val opt13CTo12 = planner.planJourneys(
            origin = bingoLazarevo,
            destination = stepeBarStarcevica,
            routes = routes,
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false, maxResults = 15),
        ).first {
            it.legs.size == 2 &&
                it.legs[0].lineCode.equals("13C", ignoreCase = true) &&
                it.legs[1].lineCode.equals("12", ignoreCase = true)
        }

        val bus13C = makeVehicleForLeg(
            trackerId = "probe_13c_ok",
            route = routeByCode.getValue("13C"),
            leg = opt13CTo12.legs[0],
            nowSec = nowSec,
            distanceBackMeters = 1200.0,
            speedKmh = 25,
        )
        // Short urban line 12 approaching Skupština in ~2 min (before passenger arrives on 13C!)
        val bus12Early = makeVehicleForLeg(
            trackerId = "probe_12_early",
            route = routeByCode.getValue("12"),
            leg = opt13CTo12.legs[1],
            nowSec = nowSec,
            distanceBackMeters = 700.0,
            speedKmh = 25,
        )

        val result = planner.planJourneysWithDiagnostics(
            origin = bingoLazarevo,
            destination = stepeBarStarcevica,
            routes = routes,
            vehicles = listOf(bus13C, bus12Early),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = true),
        )

        val matched = result.options.firstOrNull {
            it.legs.size == 2 &&
                it.legs[0].lineCode.equals("13C", ignoreCase = true) &&
                it.legs[1].lineCode.equals("12", ignoreCase = true)
        }
        assertNotNull("Expected 13C -> 12 to be offered when both legs have valid active GPS", matched)
        assertEquals("probe_13c_ok", matched!!.legs[0].selectedVehicleTrackerId)
        assertEquals("probe_12_early", matched.legs[1].selectedVehicleTrackerId)
        assertTrue("Earlier leg-2 bus must flag timed transfer risk", matched.hasTimedTransferRisk)
        assertEquals("Earlier leg-2 bus must not be marked timed-catchable", false, matched.transfers.first().isTimedCatchable)
        assertNull("Total duration must stay null when transfer timing is at risk", matched.totalDurationMinutes)
    }

    @Test
    fun `missing leg 1 or missing leg 2 strictly rejects transfer and reports diagnostic`() {
        val nowSec = 1_760_000_000L
        val (routes, _) = loadRealRoutes()
        val routeByCode = routes.associateBy { it.code.trim().uppercase() }
        val planner = createPlanner(nowSec)

        val opt13CTo12 = planner.planJourneys(
            origin = bingoLazarevo,
            destination = stepeBarStarcevica,
            routes = routes,
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false, maxResults = 15),
        ).first {
            it.legs.size == 2 &&
                it.legs[0].lineCode.equals("13C", ignoreCase = true) &&
                it.legs[1].lineCode.equals("12", ignoreCase = true)
        }

        val bus13C = makeVehicleForLeg("probe_13c", routeByCode.getValue("13C"), opt13CTo12.legs[0], nowSec, 1200.0)
        val bus12 = makeVehicleForLeg("probe_12", routeByCode.getValue("12"), opt13CTo12.legs[1], nowSec, 700.0)

        val onlyLeg1 = planner.planJourneysWithDiagnostics(
            bingoLazarevo, stepeBarStarcevica, routes, listOf(bus13C),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = true),
        )
        assertTrue("Only leg 1 active must not produce transfer route", onlyLeg1.options.isEmpty())
        assertTrue(onlyLeg1.diagnostic != null && onlyLeg1.diagnostic.graphCandidatesCount >= 1)

        val onlyLeg2 = planner.planJourneysWithDiagnostics(
            bingoLazarevo, stepeBarStarcevica, routes, listOf(bus12),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = true),
        )
        assertTrue("Only leg 2 active must not produce transfer route", onlyLeg2.options.isEmpty())
        assertTrue(onlyLeg2.diagnostic != null && onlyLeg2.diagnostic.graphCandidatesCount >= 1)
    }

    @Test
    fun `stale opposite direction and off route buses are strictly rejected`() {
        val nowSec = 1_760_000_000L
        val (routes, _) = loadRealRoutes()
        val routeByCode = routes.associateBy { it.code.trim().uppercase() }
        val planner = createPlanner(nowSec)

        val opt13CTo12 = planner.planJourneys(
            origin = bingoLazarevo,
            destination = stepeBarStarcevica,
            routes = routes,
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false, maxResults = 15),
        ).first {
            it.legs.size == 2 &&
                it.legs[0].lineCode.equals("13C", ignoreCase = true) &&
                it.legs[1].lineCode.equals("12", ignoreCase = true)
        }

        val bus13COk = makeVehicleForLeg("probe_13c_ok", routeByCode.getValue("13C"), opt13CTo12.legs[0], nowSec, 1200.0)
        val bus13COpp = makeVehicleForLeg("probe_13c_opp", routeByCode.getValue("13C"), opt13CTo12.legs[0], nowSec, 1200.0, reverseHeading = true)
        val bus12Ok = makeVehicleForLeg("probe_12_ok", routeByCode.getValue("12"), opt13CTo12.legs[1], nowSec, 700.0)
        val bus12Stale = makeVehicleForLeg("probe_12_stale", routeByCode.getValue("12"), opt13CTo12.legs[1], nowSec, 700.0, ageSec = 600L)
        val bus12Off = makeVehicleForLeg("probe_12_off", routeByCode.getValue("12"), opt13CTo12.legs[1], nowSec, 700.0, lateralOffsetMeters = 550.0)

        val staleOpts = planner.planJourneys(bingoLazarevo, stepeBarStarcevica, routes, listOf(bus13COk, bus12Stale))
        assertTrue("Stale leg-2 bus must be rejected, got ${staleOpts.map { it.lineSequenceLabel }}", staleOpts.isEmpty())

        val opp13COpts = planner.planJourneys(bingoLazarevo, stepeBarStarcevica, routes, listOf(bus13COpp, bus12Ok))
        assertTrue(
            "Opposite-direction leg-1 (13C) bus must be rejected, got ${opp13COpts.map { it.lineSequenceLabel }}",
            opp13COpts.isEmpty(),
        )

        val offOpts = planner.planJourneys(bingoLazarevo, stepeBarStarcevica, routes, listOf(bus13COk, bus12Off))
        assertTrue("OFF_ROUTE leg-2 bus must be rejected, got ${offOpts.map { it.lineSequenceLabel }}", offOpts.isEmpty())

        // On line 12 north of Skupština (12_osm_9), heading away (+180°) enters the real Nova Varoš loop
        // (12_osm_8 -> 12_osm_7 -> 12_osm_6 -> 12_osm_9 reversed), so if accepted its ETA must be strictly
        // longer than the direct southbound approach.
        val bus12Loop = makeVehicleForLeg("probe_12_loop", routeByCode.getValue("12"), opt13CTo12.legs[1], nowSec, 700.0, reverseHeading = true)
        val directOpts = planner.planJourneys(bingoLazarevo, stepeBarStarcevica, routes, listOf(bus13COk, bus12Ok))
        val loopOpts = planner.planJourneys(bingoLazarevo, stepeBarStarcevica, routes, listOf(bus13COk, bus12Loop))
        val directEta = directOpts.first { it.legs.size == 2 && it.legs[0].lineCode == "13C" && it.legs[1].lineCode == "12" }.legs[1].arrival.etaMinutes!!
        val loopEta = loopOpts.firstOrNull { it.legs.size == 2 && it.legs[0].lineCode == "13C" && it.legs[1].lineCode == "12" }?.legs?.get(1)?.arrival?.etaMinutes
        if (loopEta != null) {
            assertTrue("Loop ETA ($loopEta min) must exceed direct ETA ($directEta min)", loopEta > directEta)
        }
    }
}
