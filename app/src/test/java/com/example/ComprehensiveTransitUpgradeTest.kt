package com.example

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DataReliability
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyCategoryBadge
import com.example.data.model.JourneyOption
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingSource
import com.example.service.ArrivalEstimationService
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.JourneyTrackingService
import com.example.service.RouteAnalysisService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class ComprehensiveTransitUpgradeTest {

    private val fixedNowSec = 1_760_000_000L

    private fun makePlanner(
        nowSec: Long = fixedNowSec,
    ): Triple<JourneyPlannerService, TransitGraphService, ArrivalEstimationService> {
        val walking = WalkingDirectionsService()
        val graph = TransitGraphService()
        val transfers = TransferDiscoveryService(walking)
        val scoring = JourneyScoringService()
        val arrival = ArrivalEstimationService(
            staleThresholdSeconds = 180L,
            nowEpochSecProvider = { nowSec },
        )
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = stopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = arrival,
            transitGraphService = graph,
            transferDiscoveryService = transfers,
            journeyScoringService = scoring,
        )
        return Triple(planner, graph, arrival)
    }

    private fun stopMatchingService() = StopMatchingService()

    private fun makeVehicle(
        id: String,
        line: String,
        lat: Double,
        lon: Double,
        bearing: Float,
        speedKmh: Int = 27,
        timestampSec: Long = fixedNowSec,
    ) = BusVehicle(
        trackerId = id,
        line = line,
        lineId = line,
        routeName = "Line $line",
        colorHex = "#1664B9",
        slug = "l-$line",
        category = "urban",
        lat = lat,
        lon = lon,
        bearing = bearing,
        timestampSec = timestampSec,
        speedKmh = speedKmh,
    )

    // ==================== A. GRAPH & DIRECTIONS ====================

    @Test
    fun `A1 reversed OSM segment order still builds continuous corridor`() {
        val stops = listOf(
            BusStop("s1", "Start", 44.7700, 17.1800, listOf("10")),
            BusStop("s2", "Mid", 44.7750, 17.1800, listOf("10")),
            BusStop("s3", "End", 44.7800, 17.1800, listOf("10")),
        )
        val route = BusRoute(
            code = "10",
            name = "Start – End",
            colorHex = "#1664B9",
            slug = "10",
            category = "urban",
            // Way segments intentionally reversed AND out of order
            ways = listOf(
                RouteWaySegment("w2", "End", listOf(GeoCoord(44.7800, 17.1800), GeoCoord(44.7750, 17.1800))),
                RouteWaySegment("w1", "Start", listOf(GeoCoord(44.7750, 17.1800), GeoCoord(44.7700, 17.1800))),
            ),
            stops = stops,
        )
        val graph = TransitGraphService().buildGraph(listOf(route))
        val q = graph.getQuality("10")!!
        assertEquals(1, q.connectedComponents)
        assertEquals(3, q.mappedStops)
        assertTrue(graph.getOutgoing("s1").any { it.toStopId == "s2" })
        assertTrue(graph.getOutgoing("s2").any { it.toStopId == "s3" })
        assertTrue(graph.getOutgoing("s3").any { it.toStopId == "s2" })
    }

    @Test
    fun `A2 disconnected segments over 28m stay separate and marked ambiguous`() {
        val stops = listOf(
            BusStop("s1", "A", 44.7700, 17.1800, listOf("99")),
            BusStop("s2", "B", 44.7740, 17.1800, listOf("99")),
            BusStop("s3", "C", 44.7746, 17.1800, listOf("99")), // ~67m north gap!
            BusStop("s4", "D", 44.7790, 17.1800, listOf("99")),
        )
        val route = BusRoute(
            code = "99",
            name = "A – D",
            colorHex = "#1664B9",
            slug = "99",
            category = "urban",
            ways = listOf(
                RouteWaySegment("w1", "D", listOf(GeoCoord(44.7700, 17.1800), GeoCoord(44.7740, 17.1800))),
                RouteWaySegment("w2", "A", listOf(GeoCoord(44.7746, 17.1800), GeoCoord(44.7790, 17.1800))),
            ),
            stops = stops,
        )
        val graph = TransitGraphService().buildGraph(listOf(route))
        val q = graph.getQuality("99")!!
        assertEquals("Gap ~67m must NOT be silently bridged", 2, q.connectedComponents)
        assertEquals(DataReliability.AMBIGUOUS, q.reliability)
        assertTrue(q.largestGapMeters >= 55.0)
        assertFalse("s2 must NOT have a fabricated edge to s3", graph.getOutgoing("s2").any { it.toStopId == "s3" })
    }

    @Test
    fun `A3 two nearby segments ~42m apart do NOT falsely merge`() {
        val stops = listOf(
            BusStop("s1", "West 1", 44.7700, 17.1800, listOf("50")),
            BusStop("s2", "West 2", 44.7750, 17.1800, listOf("50")),
            BusStop("s3", "East 1", 44.7700, 17.18053, listOf("50")), // ~42m east parallel street
            BusStop("s4", "East 2", 44.7750, 17.18053, listOf("50")),
        )
        val route = BusRoute(
            code = "50",
            name = "West – East",
            colorHex = "#1664B9",
            slug = "50",
            category = "urban",
            ways = listOf(
                RouteWaySegment("w_west", "N", listOf(GeoCoord(44.7700, 17.1800), GeoCoord(44.7750, 17.1800))),
                RouteWaySegment("w_east", "S", listOf(GeoCoord(44.7700, 17.18053), GeoCoord(44.7750, 17.18053))),
            ),
            stops = stops,
        )
        val graph = TransitGraphService().buildGraph(listOf(route))
        assertEquals(2, graph.getQuality("50")!!.connectedComponents)
        assertFalse(graph.getOutgoing("s1").any { it.toStopId == "s3" })
    }

    @Test
    fun `A4 same-name opposite-side stops preserve separate physical identities`() {
        val sNorth = BusStop("id_north", "Centar", 44.7700, 17.1800, listOf("13"))
        val sSouth = BusStop("id_south", "Centar", 44.77015, 17.18020, listOf("13")) // ~23m apart across street
        val route = BusRoute(
            code = "13",
            name = "Test",
            colorHex = "#1664B9",
            slug = "13",
            category = "urban",
            ways = listOf(
                RouteWaySegment("w1", "A", listOf(GeoCoord(44.7690, 17.1800), GeoCoord(44.7720, 17.1800))),
            ),
            stops = listOf(sNorth, sSouth),
        )
        val graph = TransitGraphService().buildGraph(listOf(route))
        assertTrue(graph.stopsById.containsKey("id_north"))
        assertTrue(graph.stopsById.containsKey("id_south"))
        assertEquals(2, graph.stopsById.size)
    }

    @Test
    fun `A5 parity-alternating directionHint is flagged unreliable and INFERRED`() {
        val ways = listOf(
            RouteWaySegment("w0", "Dir A", listOf(GeoCoord(44.770, 17.180), GeoCoord(44.772, 17.180))),
            RouteWaySegment("w1", "Dir B", listOf(GeoCoord(44.772, 17.180), GeoCoord(44.774, 17.180))),
            RouteWaySegment("w2", "Dir A", listOf(GeoCoord(44.774, 17.180), GeoCoord(44.776, 17.180))),
            RouteWaySegment("w3", "Dir B", listOf(GeoCoord(44.776, 17.180), GeoCoord(44.778, 17.180))),
        )
        val stops = listOf(
            BusStop("s0", "A", 44.770, 17.180, listOf("13")),
            BusStop("s1", "B", 44.778, 17.180, listOf("13")),
        )
        val route = BusRoute("13", "A – B", "#1664B9", "13", "urban", ways, stops)
        val q = TransitGraphService().buildGraph(listOf(route)).getQuality("13")!!
        assertFalse(q.isDirectionReliable)
        assertEquals(DataReliability.INFERRED, q.reliability)
        assertEquals(4, q.unreliableSegments.size)
    }

    @Test
    fun `A6 stop far from route geometry over 45m is reported unmapped`() {
        val sGood = BusStop("sg", "OnRoute", 44.7700, 17.1800, listOf("12"))
        val sGood2 = BusStop("sg2", "OnRoute2", 44.7750, 17.1800, listOf("12"))
        val sOrphan = BusStop("so", "FarAway", 44.7720, 17.1815, listOf("12")) // ~118m east!
        val route = BusRoute(
            code = "12",
            name = "OnRoute – OnRoute2",
            colorHex = "#1664B9",
            slug = "12",
            category = "urban",
            ways = listOf(RouteWaySegment("w1", "N", listOf(GeoCoord(44.7700, 17.1800), GeoCoord(44.7750, 17.1800)))),
            stops = listOf(sGood, sGood2, sOrphan),
        )
        val q = TransitGraphService().buildGraph(listOf(route)).getQuality("12")!!
        assertEquals(2, q.mappedStops)
        assertEquals(listOf("so"), q.unmappedStopIds)
        assertEquals(DataReliability.AMBIGUOUS, q.reliability)
    }

    // ==================== B. TRANSFERS ====================

    @Test
    fun `B1 same physical stop reports 0m and same-stop label`() {
        val s0 = BusStop("a0", "Start", 44.7700, 17.1600, listOf("A"))
        val hub = BusStop("hub_same", "Trg", 44.7700, 17.1900, listOf("A", "B"))
        val end = BusStop("b1", "End", 44.7850, 17.1900, listOf("B"))
        val routes = listOf(
            BusRoute("A", "Start – Trg", "#1664B9", "a", "urban",
                listOf(RouteWaySegment("wa", "Trg", listOf(GeoCoord(44.7700, 17.1600), GeoCoord(44.7700, 17.1900)))),
                listOf(s0, hub)),
            BusRoute("B", "Trg – End", "#10B981", "b", "urban",
                listOf(RouteWaySegment("wb", "End", listOf(GeoCoord(44.7700, 17.1900), GeoCoord(44.7850, 17.1900)))),
                listOf(hub, end)),
        )
        val walking = WalkingDirectionsService()
        val graph = TransitGraphService().buildGraph(routes)
        val txs = TransferDiscoveryService(walking).findTransfersFromStop(
            hub, "A", graph.allStops, GeoCoord(44.7850, 17.1900), graph
        )
        assertEquals(1, txs.size)
        assertTrue(txs[0].isSamePhysicalStop)
        assertEquals(0.0, txs[0].walkingLeg.distanceMeters, 0.01)
        assertEquals("Presjedanje na istoj stanici", txs[0].reasonNote)
    }

    @Test
    fun `B2 two distinct stops with identical name are NOT treated as same physical stop`() {
        val s0 = BusStop("a0", "Start", 44.7700, 17.1600, listOf("A"))
        val sA = BusStop("hub_id_1", "Pošta", 44.7700, 17.1900, listOf("A"))
        val sB = BusStop("hub_id_2", "Pošta", 44.77015, 17.19015, listOf("B")) // ~20m apart, different ID!
        val end = BusStop("b1", "End", 44.7850, 17.19015, listOf("B"))
        val routes = listOf(
            BusRoute("A", "Start – Pošta", "#1664B9", "a", "urban",
                listOf(RouteWaySegment("wa", "Pošta", listOf(GeoCoord(44.7700, 17.1600), GeoCoord(44.7700, 17.1900)))),
                listOf(s0, sA)),
            BusRoute("B", "Pošta – End", "#10B981", "b", "urban",
                listOf(RouteWaySegment("wb", "End", listOf(GeoCoord(44.77015, 17.19015), GeoCoord(44.7850, 17.19015)))),
                listOf(sB, end)),
        )
        val walking = WalkingDirectionsService()
        val graph = TransitGraphService().buildGraph(routes)
        val txs = TransferDiscoveryService(walking).findTransfersFromStop(
            sA, "A", graph.allStops, GeoCoord(44.7850, 17.19015), graph
        )
        assertEquals(1, txs.size)
        assertFalse("Different stop IDs ~20m apart MUST NOT be auto-merged as same platform", txs[0].isSamePhysicalStop)
        assertTrue(txs[0].walkingLeg.distanceMeters > 15.0)
    }

    @Test
    fun `B3 transfer distances 100m, 300m, 550m and blocked pair behave strictly`() {
        val s0 = BusStop("a0", "Start", 44.7700, 17.1600, listOf("A"))
        val sA = BusStop("a1", "Hub A", 44.7700, 17.1900, listOf("A"))
        val s100 = BusStop("b100", "B100", 44.77072, 17.1900, listOf("B100")) // ~80m straight (~98m detour)
        val s100End = BusStop("b100e", "E100", 44.7850, 17.1900, listOf("B100"))
        val s300 = BusStop("b300", "B300", 44.7722, 17.1900, listOf("B300")) // ~245m straight (~299m detour)
        val s300End = BusStop("b300e", "E300", 44.7850, 17.1900, listOf("B300"))
        val s550 = BusStop("b550", "B550", 44.7740, 17.1900, listOf("B550")) // ~445m straight (~543m detour)
        val s550End = BusStop("b550e", "E550", 44.7850, 17.1900, listOf("B550"))
        val routes = listOf(
            BusRoute("A", "S – H", "#111111", "a", "urban",
                listOf(RouteWaySegment("wa", "H", listOf(GeoCoord(44.7700, 17.1600), GeoCoord(44.7700, 17.1900)))),
                listOf(s0, sA)),
            BusRoute("B100", "B100 – E", "#222222", "b1", "urban",
                listOf(RouteWaySegment("wb1", "E", listOf(GeoCoord(44.77072, 17.1900), GeoCoord(44.7850, 17.1900)))),
                listOf(s100, s100End)),
            BusRoute("B300", "B300 – E", "#333333", "b3", "urban",
                listOf(RouteWaySegment("wb3", "E", listOf(GeoCoord(44.7722, 17.1900), GeoCoord(44.7850, 17.1900)))),
                listOf(s300, s300End)),
            BusRoute("B550", "B550 – E", "#444444", "b5", "urban",
                listOf(RouteWaySegment("wb5", "E", listOf(GeoCoord(44.7740, 17.1900), GeoCoord(44.7850, 17.1900)))),
                listOf(s550, s550End)),
        )
        val walking = WalkingDirectionsService()
        val graph = TransitGraphService().buildGraph(routes)
        val svc = TransferDiscoveryService(walking)
        val dest = GeoCoord(44.7850, 17.1900)

        val under300 = svc.findTransfersFromStop(sA, "A", graph.allStops, dest, graph, maxWalkMeters = 300.0)
        assertTrue(under300.any { it.toLineCode == "B100" })
        assertTrue(under300.any { it.toLineCode == "B300" })
        assertFalse(under300.any { it.toLineCode == "B550" })

        val under600 = svc.findTransfersFromStop(sA, "A", graph.allStops, dest, graph, maxWalkMeters = 600.0)
        val tx550 = under600.first { it.toLineCode == "B550" }
        assertTrue(tx550.exceedsDefaultThreshold)

        // Blocked unwalkable connection must be rejected
        val blocked = svc.findTransfersFromStop(
            sA, "A", graph.allStops, dest, graph, maxWalkMeters = 300.0,
            blockedStopPairs = setOf("a1" to "b100"),
        )
        assertFalse(blocked.any { it.toLineCode == "B100" })
    }

    @Test
    fun `B4 uncatchable timed transfer marks risk and leaves totalDurationMinutes null`() {
        val s0 = BusStop("a0", "Start", 44.7700, 17.1600, listOf("A"))
        val hub = BusStop("hub", "Hub", 44.7700, 17.1900, listOf("A", "B"))
        val end = BusStop("b1", "End", 44.7850, 17.1900, listOf("B"))
        val routes = listOf(
            BusRoute("A", "Start – Hub", "#1664B9", "a", "urban",
                listOf(RouteWaySegment("wa", "Hub", listOf(GeoCoord(44.7700, 17.1600), GeoCoord(44.7700, 17.1900)))),
                listOf(s0, hub)),
            BusRoute("B", "Hub – End", "#10B981", "b", "urban",
                listOf(RouteWaySegment("wb", "End", listOf(GeoCoord(44.7700, 17.1900), GeoCoord(44.7850, 17.1900)))),
                listOf(hub, end)),
        )
        // Bus A is 2 min away from Start (~2.4km ride ~7m -> reaches Hub at ~9m + 2m buffer = 11m)
        val busA = makeVehicle("A-1", "A", lat = 44.7700, lon = 17.1480, bearing = 90f, speedKmh = 27)
        // Bus B reaches Hub in only 4 min (before passenger arrives at ~11m!) with NO later bus
        val busBTooEarly = makeVehicle("B-1", "B", lat = 44.7530, lon = 17.1900, bearing = 0f, speedKmh = 27)
        val routesWithLongB = routes.map {
            when (it.code) {
                "A" -> it.copy(ways = listOf(RouteWaySegment("wa", "Hub", listOf(GeoCoord(44.7700, 17.1450), GeoCoord(44.7700, 17.1900)))))
                "B" -> it.copy(ways = listOf(RouteWaySegment("wb", "End", listOf(GeoCoord(44.7500, 17.1900), GeoCoord(44.7850, 17.1900)))))
                else -> it
            }
        }
        val (planner, _, _) = makePlanner()
        val opts = planner.planJourneys(
            origin = GeoCoord(44.7700, 17.1600),
            destination = GeoCoord(44.7850, 17.1900),
            routes = routesWithLongB,
            vehicles = listOf(busA, busBTooEarly),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue(opts.isNotEmpty())
        val tx = opts.first().transfers.first()
        assertEquals("Should flag uncatchable timed transfer as false", false, tx.isTimedCatchable)
        assertTrue(opts.first().hasTimedTransferRisk)
        assertNull("Total duration must stay null when transfer cannot be reliably caught", opts.first().totalDurationMinutes)
    }

    // ==================== C. MULTIPLE LIVE VEHICLES ====================

    @Test
    fun `C1 three buses same direction picks earliest catchable and exposes next alternative`() {
        val route = BusRoute(
            code = "13",
            name = "Start – End",
            colorHex = "#1664B9",
            slug = "13",
            category = "urban",
            ways = listOf(RouteWaySegment("w", "End", listOf(GeoCoord(44.7900, 17.1900), GeoCoord(44.7600, 17.1900)))),
            stops = emptyList(),
        )
        val stop = BusStop("st", "Target", 44.7600, 17.1900, listOf("13"))
        val bus1 = makeVehicle("B1", "13", 44.7630, 17.1900, bearing = 180f, speedKmh = 27) // ~1 min (missed if walk=3)
        val bus2 = makeVehicle("B2", "13", 44.7750, 17.1900, bearing = 180f, speedKmh = 27) // ~4 min (catchable!)
        val bus3 = makeVehicle("B3", "13", 44.7870, 17.1900, bearing = 180f, speedKmh = 27) // ~7 min (next alt!)

        val est = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val res = est.estimateCatchableArrivalForLine(stop, route, listOf(bus1, bus2, bus3), minWalkMinutes = 3)
        assertEquals("B2", res.catchable.trackerId)
        assertEquals(EtaStatus.LIVE_ETA, res.catchable.etaStatus)
        assertEquals("B3", res.catchable.nextAlternativeTrackerId)
        assertNotNull(res.catchable.nextAlternativeEtaMinutes)
        assertNotNull(res.missedEarlierEtaMinutes)
    }

    @Test
    fun `C2 closest bus going WRONG direction is rejected even within 50m`() {
        val route = BusRoute(
            code = "13",
            name = "North – South",
            colorHex = "#1664B9",
            slug = "13",
            category = "urban",
            ways = listOf(RouteWaySegment("w", "South", listOf(GeoCoord(44.7900, 17.1900), GeoCoord(44.7600, 17.1900)))),
            stops = emptyList(),
        )
        val stop = BusStop("st", "Target", 44.7700, 17.1900, listOf("13"))
        // Wrong-way bus is only 40m north but driving NORTH (bearing 0°) away from stop? Wait: heading south is 180°
        val wrongDirClose = makeVehicle("WRONG", "13", 44.77035, 17.1900, bearing = 0f, speedKmh = 27)
        val rightDirFarther = makeVehicle("RIGHT", "13", 44.7800, 17.1900, bearing = 180f, speedKmh = 27)

        val est = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val res = est.estimateCatchableArrivalForLine(stop, route, listOf(wrongDirClose, rightDirFarther), minWalkMinutes = 0)
        assertEquals("Must select farther approaching bus, NOT close opposite-direction bus", "RIGHT", res.catchable.trackerId)
    }

    @Test
    fun `C3 faster distant bus arrives earlier than slower closer bus`() {
        val route = BusRoute(
            code = "14",
            name = "N – S",
            colorHex = "#10B981",
            slug = "14",
            category = "urban",
            ways = listOf(RouteWaySegment("w", "S", listOf(GeoCoord(44.7900, 17.1900), GeoCoord(44.7600, 17.1900)))),
            stops = emptyList(),
        )
        val stop = BusStop("st", "Target", 44.7600, 17.1900, listOf("14"))
        val slowClose = makeVehicle("SLOW", "14", 44.7680, 17.1900, bearing = 180f, speedKmh = 8)   // ~890m @ 2.2m/s = ~7m
        val fastFar = makeVehicle("FAST", "14", 44.7740, 17.1900, bearing = 180f, speedKmh = 45)    // ~1550m @ 12.5m/s = ~2m

        val est = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val res = est.estimateCatchableArrivalForLine(stop, route, listOf(slowClose, fastFar), minWalkMinutes = 0)
        assertEquals("FAST", res.catchable.trackerId)
        assertEquals("SLOW", res.catchable.nextAlternativeTrackerId)
    }

    @Test
    fun `C4 stale GPS vehicle is never returned as LIVE_ETA`() {
        val route = BusRoute(
            code = "17",
            name = "N – S",
            colorHex = "#F59E0B",
            slug = "17",
            category = "urban",
            ways = listOf(RouteWaySegment("w", "S", listOf(GeoCoord(44.7900, 17.1900), GeoCoord(44.7600, 17.1900)))),
            stops = emptyList(),
        )
        val stop = BusStop("st", "Target", 44.7600, 17.1900, listOf("17"))
        val staleBus = makeVehicle("STALE", "17", 44.7650, 17.1900, bearing = 180f, speedKmh = 27, timestampSec = fixedNowSec - 600L)

        val est = ArrivalEstimationService(staleThresholdSeconds = 180L, nowEpochSecProvider = { fixedNowSec })
        val res = est.estimateCatchableArrivalForLine(stop, route, listOf(staleBus), minWalkMinutes = 0)
        assertEquals(EtaStatus.UNAVAILABLE, res.catchable.etaStatus)
        assertTrue(res.catchable.isStale)
        assertEquals(1, res.staleVehicleCount)
    }

    @Test
    fun `C5 tracking detects when tracked vehicle disappears from GPS feed`() {
        val stopA = BusStop("a", "Start", 44.7700, 17.1800, listOf("13"))
        val stopB = BusStop("b", "End", 44.7800, 17.1800, listOf("13"))
        val walk = WalkingLeg(GeoCoord(44.77, 17.18), GeoCoord(44.77, 17.18), 20.0, 1, emptyList(), WalkingSource.ROUTE_CORRIDOR_ESTIMATE)
        val opt = JourneyOption(
            id = "j1",
            lineCode = "13",
            lineName = "Start – End",
            lineColorHex = "#1664B9",
            directionLabel = "End",
            boardingStop = stopA,
            alightingStop = stopB,
            walkToBoarding = walk,
            walkFromAlighting = walk,
            arrival = StopArrival("arr", "13", "#1664B9", "End", "End", 3, null, EtaSource.LIVE_GPS_ESTIMATE, trackerId = "LOST-BUS"),
            rideDistanceMeters = 1000.0,
            rideDurationMinutes = 3,
            stopsCount = 1,
            totalDurationMinutes = 7,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 500.0,
            selectedTrackerIds = listOf("LOST-BUS"),
        )
        val st = JourneyTrackingService().evaluateTracking(
            journey = opt,
            userLocation = GeoCoord(44.7700, 17.1800),
            destinationCoord = GeoCoord(44.7800, 17.1800),
            activeVehicles = emptyList(),
        )
        assertTrue(st.trackedVehicleGone)
        assertTrue(st.statusMessage.contains("LOST-BUS"))
    }

    // ==================== D. RANKING ====================

    private fun syntheticOption(
        id: String,
        lines: String,
        transfers: Int,
        walkMeters: Double,
        totalMin: Int?,
        score: Double,
        reliability: DataReliability = DataReliability.INFERRED,
    ): JourneyOption {
        val sA = BusStop("sa_$id", "A", 44.77, 17.18, listOf(lines))
        val sB = BusStop("sb_$id", "B", 44.78, 17.18, listOf(lines))
        val w = WalkingLeg(GeoCoord(44.77, 17.18), GeoCoord(44.77, 17.18), walkMeters / 2, 2, emptyList(), WalkingSource.ROUTE_CORRIDOR_ESTIMATE)
        return JourneyOption(
            id = id,
            lineCode = lines,
            lineName = lines,
            lineColorHex = "#1664B9",
            directionLabel = "B",
            boardingStop = sA,
            alightingStop = sB,
            walkToBoarding = w,
            walkFromAlighting = w,
            arrival = StopArrival("a_$id", lines, "#1664B9", "B", "B", totalMin?.minus(4), null, if (totalMin != null) EtaSource.LIVE_GPS_ESTIMATE else EtaSource.UNAVAILABLE),
            rideDistanceMeters = 1000.0,
            rideDurationMinutes = 3,
            stopsCount = 2,
            totalDurationMinutes = totalMin,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = score,
            transferCount = transfers,
            totalWalkDistanceMeters = walkMeters,
            totalWalkDurationMinutes = (walkMeters / 78.0).roundToInt(),
            reliability = reliability,
        )
    }

    @Test
    fun `D1 separate badges for fastest vs least walking vs fewest transfers`() {
        val fastWithWalk = syntheticOption("fast", "13", transfers = 0, walkMeters = 450.0, totalMin = 10, score = 1100.0)
        val slowLessWalk = syntheticOption("less_walk", "14", transfers = 0, walkMeters = 120.0, totalMin = 18, score = 1050.0)
        val transferFaster = syntheticOption("tx_fast", "13A", transfers = 1, walkMeters = 200.0, totalMin = 8, score = 1200.0)

        val ranked = JourneyScoringService().selectBestDistinctOptions(listOf(fastWithWalk, slowLessWalk, transferFaster))
        assertTrue(ranked.first { it.id == "tx_fast" }.categoryBadges.contains(JourneyCategoryBadge.FASTEST))
        assertTrue(ranked.first { it.id == "less_walk" }.categoryBadges.contains(JourneyCategoryBadge.LEAST_WALKING))
        assertTrue(ranked.first { it.id == "less_walk" }.categoryBadges.contains(JourneyCategoryBadge.FEWEST_TRANSFERS))
        assertFalse("Fast transfer route must NOT falsely get FEWEST_TRANSFERS",
            ranked.first { it.id == "tx_fast" }.categoryBadges.contains(JourneyCategoryBadge.FEWEST_TRANSFERS))
    }

    @Test
    fun `D2 unknown total duration awards NO FASTEST badge`() {
        val opt1 = syntheticOption("u1", "13", 0, 200.0, totalMin = null, score = 900.0)
        val opt2 = syntheticOption("u2", "14", 1, 150.0, totalMin = null, score = 1100.0)
        val ranked = JourneyScoringService().selectBestDistinctOptions(listOf(opt1, opt2))
        assertTrue("No option may claim FASTEST when totalDurationMinutes is null",
            ranked.none { JourneyCategoryBadge.FASTEST in it.categoryBadges })
    }

    @Test
    fun `D3 exact ties share category badges`() {
        val opt1 = syntheticOption("t1", "13", 0, 200.0, totalMin = 12, score = 1000.0)
        val opt2 = syntheticOption("t2", "14", 0, 200.0, totalMin = 12, score = 1000.0)
        val ranked = JourneyScoringService().selectBestDistinctOptions(listOf(opt1, opt2))
        assertEquals(2, ranked.size)
        assertTrue(ranked.all { JourneyCategoryBadge.FASTEST in it.categoryBadges })
        assertTrue(ranked.all { JourneyCategoryBadge.LEAST_WALKING in it.categoryBadges })
        assertTrue(ranked.all { JourneyCategoryBadge.FEWEST_TRANSFERS in it.categoryBadges })
    }

    @Test
    fun `D4 invalid route cannot beat valid route even with lower raw cost`() {
        val invalid = syntheticOption("bad", "99", 0, 50.0, totalMin = 5, score = 100.0, reliability = DataReliability.INVALID)
        val valid = syntheticOption("good", "14", 0, 300.0, totalMin = 14, score = 1200.0, reliability = DataReliability.VERIFIED)
        val ranked = JourneyScoringService().selectBestDistinctOptions(listOf(invalid, valid))
        assertEquals("good", ranked.first().id)
        assertFalse(ranked.any { it.id == "bad" })
    }
}
