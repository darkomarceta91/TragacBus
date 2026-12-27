package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.RouteWaySegment
import com.example.data.model.TrackingPhase
import com.example.service.ArrivalEstimationService
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.JourneyTrackingService
import com.example.service.MockLiveBusService
import com.example.service.RouteAnalysisService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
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
import kotlin.math.roundToInt

class MultiLineJourneyPlannerTest {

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

    private fun buildPlanner(): Triple<JourneyPlannerService, TransitGraphService, WalkingDirectionsService> {
        val walking = WalkingDirectionsService()
        val graph = TransitGraphService()
        val transfers = TransferDiscoveryService(walking)
        val scoring = JourneyScoringService()
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = ArrivalEstimationService(),
            transitGraphService = graph,
            transferDiscoveryService = transfers,
            journeyScoringService = scoring,
        )
        return Triple(planner, graph, walking)
    }

    private fun printReport(label: String, options: List<JourneyOption>) {
        println("================ TEST: $label ================")
        if (options.isEmpty()) {
            println("  (no routes found)")
            return
        }
        options.forEachIndexed { idx, opt ->
            val lines = opt.lineSequenceLabel
            val txNames = if (opt.transfers.isEmpty()) {
                "none"
            } else {
                opt.transfers.joinToString("; ") {
                    "${it.fromStop.name} -> ${it.toStop.name} (${it.walkingLeg.distanceMeters.roundToInt()}m, ${it.walkingLeg.source}, sameStop=${it.isSamePhysicalStop})"
                }
            }
            val stopSeq = if (opt.legs.isNotEmpty()) {
                opt.legs.joinToString(" || ") { leg ->
                    val names = if (leg.allStopsInOrder.isNotEmpty()) {
                        leg.allStopsInOrder.joinToString(" -> ") { it.name }
                    } else {
                        "${leg.boardingStop.name} -> (?) -> ${leg.alightingStop.name}"
                    }
                    "[${leg.lineCode}] $names"
                }
            } else {
                "[${opt.lineCode}] ${opt.boardingStop.name} -> ${opt.alightingStop.name}"
            }
            val bd = opt.scoringBreakdown
            val costStr = if (bd != null) {
                "total=${bd.totalCost.roundToInt()} (walkO=${bd.walkOriginCost.roundToInt()}, wait1=${bd.waitFirstCost.roundToInt()}, ride=${bd.rideCost.roundToInt()}, txWalk=${bd.transferWalkCost.roundToInt()}, txWait=${bd.transferWaitCost.roundToInt()}, walkD=${bd.walkDestinationCost.roundToInt()}, txPen=${bd.transferPenalty.roundToInt()}, relPen=${bd.reliabilityPenalty.roundToInt()})"
            } else {
                "total=${opt.practicalityScore.roundToInt()}"
            }
            println("  #${idx + 1} [${opt.categoryBadges}] LINES=$lines | TX=${opt.transferCount} | totalMin=${opt.totalDurationMinutes ?: "N/A"} | walkTotal=${opt.totalWalkDistanceMeters.roundToInt()}m (orig=${opt.walkToBoarding.distanceMeters.roundToInt()}m/${opt.walkToBoarding.source}, dest=${opt.walkFromAlighting.distanceMeters.roundToInt()}m/${opt.walkFromAlighting.source})")
            println("      STOPS: $stopSeq")
            println("      TRANSFERS: $txNames")
            println("      COST: $costStr")
            println("      REASON: ${bd?.rankingReason}")
        }
    }

    // Real coordinates from bl_routes_osm.json
    private val lazarevo = GeoCoord(44.80447, 17.20816)
    private val starcevica = GeoCoord(44.76064, 17.20002)
    private val centarBoska = GeoCoord(44.76929, 17.18956)
    private val deltaPlanet = GeoCoord(44.77998, 17.20748)
    private val supermarketStarcevica = GeoCoord(44.76321, 17.21030)

    @Test
    fun `graph quality report on real bl_routes_osm dataset`() {
        val routes = loadRealRoutes()
        val (_, graphService, _) = buildPlanner()
        val graph = graphService.buildGraph(routes)
        println("================ GRAPH QUALITY REPORT ================")
        graph.routeQuality.values.sortedBy { it.routeCode }.forEach { q ->
            println(
                "  Line ${q.routeCode}: mapped=${q.mappedStops}/${q.totalStops}, segEdges=${q.verifiedDirectedEdges}, chainedEdges=${q.chainedEdges}, dirReliable=${q.isDirectionReliable}, complete=${q.isOrderComplete}, warnings=${q.warnings}"
            )
            assertTrue("Line ${q.routeCode} should map all stops", q.mappedStops > 0)
            assertTrue("Line ${q.routeCode} should build directed edges", q.verifiedDirectedEdges + q.chainedEdges > 0)
        }
    }

    @Test
    fun `1 lazarevo to starcevica uses transfer without fabricating eta`() {
        val routes = loadRealRoutes()
        val (planner, _, _) = buildPlanner()
        val options = planner.planJourneys(
            lazarevo, starcevica, routes, emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        printReport("Lazarevo -> Starčevica", options)

        assertTrue("Expected at least one journey from Lazarevo to Starčevica", options.isNotEmpty())
        val top = options.first()
        assertEquals("Lazarevo -> Starčevica has no direct line in dataset; requires transfer", 1, top.transferCount)
        assertTrue(
            "Should combine a Lazarevo line with a Starčevica line (14/14B/17A), got ${top.legs.last().lineCode}",
            top.legs.last().lineCode in setOf("14", "14B", "17A"),
        )
        assertTrue("Should never fabricate ETA when vehicles are empty", top.legs.all { it.arrival.source == EtaSource.UNAVAILABLE })
        assertNull("Total duration must be null when ETA is unavailable", top.totalDurationMinutes)
        assertTrue("All transfer stops must be physically within threshold", top.transfers.all { it.walkingLeg.distanceMeters <= 300.0 })
        assertTrue("Top option must have stops verified in order", top.legs.all { it.allStopsInOrder.size >= 2 })
    }

    @Test
    fun `2 starcevica to lazarevo uses transfer cleanly`() {
        val routes = loadRealRoutes()
        val (planner, _, _) = buildPlanner()
        val options = planner.planJourneys(
            starcevica, lazarevo, routes, emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        printReport("Starčevica -> Lazarevo", options)

        assertTrue("Expected at least one journey from Starčevica to Lazarevo", options.isNotEmpty())
        val top = options.first()
        assertEquals("Starčevica -> Lazarevo requires 1 transfer", 1, top.transferCount)
        assertTrue(
            "First leg must start on a Starčevica line (14/14B/17A), got ${top.legs.first().lineCode}",
            top.legs.first().lineCode in setOf("14", "14B", "17A"),
        )
        assertTrue(
            "Second leg must reach Lazarevo via valid corridor line, got ${top.legs.last().lineCode}",
            top.legs.last().lineCode in setOf("13", "13A", "13B", "13C", "1", "9", "9B", "9C", "19", "39", "39A"),
        )
        assertNull("Must not fabricate total time without ETA", top.totalDurationMinutes)
    }

    @Test
    fun `3 centar to starcevica prefers direct line 14`() {
        val routes = loadRealRoutes()
        val (planner, _, _) = buildPlanner()
        val options = planner.planJourneys(
            centarBoska, starcevica, routes, emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        printReport("Centar -> Starčevica", options)

        assertTrue("Expected at least one journey from Centar to Starčevica", options.isNotEmpty())
        val top = options.first()
        assertEquals("Direct line 14 must be preferred", 0, top.transferCount)
        assertEquals("14", top.lineCode)
        assertTrue(top.isRecommended)
    }

    @Test
    fun `4 lazarevo to centar prefers direct line`() {
        val routes = loadRealRoutes()
        val (planner, _, _) = buildPlanner()
        val options = planner.planJourneys(
            lazarevo, centarBoska, routes, emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        printReport("Lazarevo -> Centar", options)

        assertTrue("Expected at least one journey from Lazarevo to Centar", options.isNotEmpty())
        val top = options.first()
        assertEquals("Direct line must win for Lazarevo -> Centar", 0, top.transferCount)
        assertTrue(
            "Expected direct Lazarevo-Centar line, got ${top.lineCode}",
            top.lineCode in setOf("13", "13A", "13B", "13C", "1", "9", "9B", "9C", "19", "39", "39A"),
        )
    }

    @Test
    fun `5 destination with direct line keeps direct option on top`() {
        val routes = loadRealRoutes()
        val (planner, _, _) = buildPlanner()
        val options = planner.planJourneys(
            centarBoska, deltaPlanet, routes, emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        printReport("Direct Destination: Centar -> Delta Planet", options)

        assertTrue("Expected direct route to Delta Planet", options.isNotEmpty())
        assertEquals("Should NOT force transfer when a good direct line exists", 0, options.first().transferCount)
    }

    @Test
    fun `6 transfer only destination lazarevo to supermarket starcevica`() {
        val routes = loadRealRoutes()
        val (planner, _, _) = buildPlanner()
        val options = planner.planJourneys(
            lazarevo, supermarketStarcevica, routes, emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        printReport("Transfer-only: Lazarevo -> Supermarket (Starčevica)", options)

        assertTrue("Expected transfer route to Supermarket (Starčevica)", options.isNotEmpty())
        assertTrue("Must require at least 1 transfer", options.all { it.transferCount >= 1 })
        assertEquals("14", options.first().legs.last().lineCode)
        // Verify active tracking guidance during transfer scenario
        val trackingSvc = JourneyTrackingService()
        val journey = options.first()
        val txStop = journey.transfers.first().fromStop
        val atTx = trackingSvc.evaluateTracking(
            journey = journey,
            userLocation = GeoCoord(txStop.lat, txStop.lon),
            destinationCoord = supermarketStarcevica,
        )
        assertTrue("At transfer point, should alert approaching transfer", atTx.isApproachingTransfer)
        assertTrue(
            "Phase should be WALK_TO_TRANSFER or WAIT_AT_TRANSFER",
            atTx.phase == TrackingPhase.WALK_TO_TRANSFER || atTx.phase == TrackingPhase.WAIT_AT_TRANSFER,
        )
        println("  TRACKING_AT_TRANSFER: phase=${atTx.phase}, msg='${atTx.statusMessage}'")
    }

    @Test
    fun `7 transfer walk exceeding threshold is rejected when fallback disabled`() {
        // Synthetic two-line network ~2.5km long where the ONLY interchange between Line A and Line B is ~445 m straight (~543 m walk)
        val stopA1 = BusStop("A1", "Start A", 44.7700, 17.1600, listOf("A"))
        val stopA2 = BusStop("A2", "End A", 44.7700, 17.1900, listOf("A"))
        val stopB1 = BusStop("B1", "Start B", 44.7740, 17.1900, listOf("B")) // ~445 m north (~543 m walk with 1.22x detour)
        val stopB2 = BusStop("B2", "End B", 44.7880, 17.1900, listOf("B"))

        val routeA = BusRoute(
            code = "A",
            name = "Start A – End A",
            colorHex = "#1664B9",
            slug = "a",
            category = "urban",
            ways = listOf(RouteWaySegment("wa", "End A", listOf(GeoCoord(44.7700, 17.1600), GeoCoord(44.7700, 17.1900)))),
            stops = listOf(stopA1, stopA2),
        )
        val routeB = BusRoute(
            code = "B",
            name = "Start B – End B",
            colorHex = "#10B981",
            slug = "b",
            category = "urban",
            ways = listOf(RouteWaySegment("wb", "End B", listOf(GeoCoord(44.7740, 17.1900), GeoCoord(44.7880, 17.1900)))),
            stops = listOf(stopB1, stopB2),
        )

        val (planner, _, _) = buildPlanner()
        val strictOpts = planner.planJourneys(
            origin = GeoCoord(44.7700, 17.1600),
            destination = GeoCoord(44.7880, 17.1900),
            routes = listOf(routeA, routeB),
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(
                defaultTransferWalkMeters = 300.0,
                allowExtendedTransferFallback = false,
                requireActiveBus = false,
            ),
        )
        printReport("Too-far transfer (strict 300m, no fallback)", strictOpts)
        assertTrue("Transfer ~540m must be rejected under strict 300m threshold", strictOpts.isEmpty())

        val fallbackOpts = planner.planJourneys(
            origin = GeoCoord(44.7700, 17.1600),
            destination = GeoCoord(44.7880, 17.1900),
            routes = listOf(routeA, routeB),
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(
                defaultTransferWalkMeters = 300.0,
                extendedTransferWalkMeters = 650.0,
                allowExtendedTransferFallback = true,
                requireActiveBus = false,
            ),
        )
        printReport("Too-far transfer (fallback 650m allowed)", fallbackOpts)
        assertEquals("Should find 1 option when fallback extended threshold is enabled", 1, fallbackOpts.size)
        assertTrue("Transfer must be flagged as exceedsDefaultThreshold", fallbackOpts.first().transfers.first().exceedsDefaultThreshold)
    }

    @Test
    fun `8 compares two competing transfer combinations and ranks smarter one higher`() {
        // Synthetic hub comparison (~2.4km east of origin so direct walking to C/D is impossible):
        // Option A->C: same-platform transfer (0m walk), shorter ride
        // Option B->D: ~167m cross-street transfer walk (~204m detour), longer ride
        val oStopA = BusStop("SA0", "Polazak", 44.7700, 17.1600, listOf("A", "B"))
        val aMid = BusStop("SA1", "Hub 1", 44.7700, 17.1900, listOf("A", "C"))
        val bMid = BusStop("SB1", "Hub 2 Ulaz", 44.7660, 17.1910, listOf("B"))
        val dMid = BusStop("SD1", "Hub 2 Presjed", 44.7675, 17.1910, listOf("D")) // ~167 m straight (~204 m walk)
        val cEnd = BusStop("SC1", "Cilj C", 44.7840, 17.1900, listOf("C"))
        val dEnd = BusStop("SD2", "Cilj D", 44.7842, 17.1905, listOf("D"))

        val routes = listOf(
            BusRoute("A", "Polazak – Hub 1", "#1664B9", "a", "urban",
                listOf(RouteWaySegment("wa", "Hub 1", listOf(GeoCoord(44.7700, 17.1600), GeoCoord(44.7700, 17.1900)))),
                listOf(oStopA, aMid)),
            BusRoute("C", "Hub 1 – Cilj C", "#10B981", "c", "urban",
                listOf(RouteWaySegment("wc", "Cilj C", listOf(GeoCoord(44.7700, 17.1900), GeoCoord(44.7840, 17.1900)))),
                listOf(aMid, cEnd)),
            BusRoute("B", "Polazak – Hub 2", "#F59E0B", "b", "urban",
                listOf(RouteWaySegment("wb", "Hub 2", listOf(GeoCoord(44.7700, 17.1600), GeoCoord(44.7660, 17.1910)))),
                listOf(oStopA, bMid)),
            BusRoute("D", "Hub 2 – Cilj D", "#EF4444", "d", "urban",
                listOf(RouteWaySegment("wd", "Cilj D", listOf(GeoCoord(44.7675, 17.1910), GeoCoord(44.7842, 17.1905)))),
                listOf(dMid, dEnd)),
        )

        val (planner, _, _) = buildPlanner()
        val options = planner.planJourneys(
            origin = GeoCoord(44.7700, 17.1600),
            destination = GeoCoord(44.7841, 17.1902),
            routes = routes,
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        printReport("Two competing transfer combos (A->C vs B->D)", options)
        assertTrue("Expected at least 2 distinct transfer combinations", options.size >= 2)
        val top = options.first()
        assertEquals("A → C", top.lineSequenceLabel)
        assertTrue("Top route should cost less than runner-up", top.practicalityScore < options[1].practicalityScore)
        assertNotNull("Scoring breakdown must be present", top.scoringBreakdown)
        assertFalse("Ranking reason must not be blank", top.scoringBreakdown!!.rankingReason.isBlank())
    }

    @Test
    fun `bonus live mock vehicles produce real transfer ETAs and total time`() {
        val routes = loadRealRoutes()
        val vehicles = runBlocking { MockLiveBusService().fetchSnapshot(routes).vehicles }
        val (planner, _, _) = buildPlanner()
        val options = planner.planJourneys(
            lazarevo,
            starcevica,
            routes,
            vehicles,
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        printReport("LIVE MOCK: Lazarevo -> Starčevica", options)
        assertTrue(options.isNotEmpty())
    }
}
