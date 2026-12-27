package com.example

import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.LocationState
import com.example.data.model.RouteWaySegment
import com.example.data.model.TrackingPhase
import com.example.service.ArrivalEstimationService
import com.example.service.GeoMath
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.JourneyTrackingService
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
 * Verifies interactive stop inspection, strict stop↔line association, multi-bus per-trackerId
 * tracking, staleness/missing-vehicle honesty, user GPS freshness, and preservation of the
 * existing multi-line journey planner (with walking navigation wording removed).
 */
class LiveTrackingAndInteractiveStopsTest {

    private val fixedNowSec = 1_750_000_000L
    private val fixedNowMs = fixedNowSec * 1000L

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

    /** Straight ~2 km northbound corridor for deterministic unit tests. */
    private fun syntheticCorridor(): Triple<BusRoute, BusStop, List<GeoCoord>> {
        val points = listOf(
            GeoCoord(44.7600, 17.1900),
            GeoCoord(44.7650, 17.1900),
            GeoCoord(44.7700, 17.1900),
            GeoCoord(44.7750, 17.1900),
            GeoCoord(44.7800, 17.1900),
        )
        val targetStop = BusStop(
            id = "stop_center_nb",
            name = "Centar Test NB",
            lat = 44.7750,
            lon = 17.1900,
            lines = listOf("14"),
            directionHint = "Sjever",
        )
        val route = BusRoute(
            code = "14",
            name = "Starčevica - Centar",
            colorHex = "#1E88E5",
            slug = "linija-14",
            category = "urban",
            ways = listOf(RouteWaySegment("seg_nb_1", "Sjever", points)),
            stops = listOf(targetStop),
        )
        return Triple(route, targetStop, points)
    }

    private fun makeVehicle(
        trackerId: String,
        line: String,
        lat: Double,
        lon: Double,
        bearing: Float?,
        speedKmh: Int?,
        timestampSec: Long = fixedNowSec - 10L,
        directionLabel: String? = "Sjever",
    ) = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        routeName = "Test $line",
        colorHex = "#1E88E5",
        slug = "linija-$line",
        category = "urban",
        lat = lat,
        lon = lon,
        bearing = bearing,
        timestampSec = timestampSec,
        directionLabel = directionLabel,
        speedKmh = speedKmh,
    )

    @Test
    fun `1 stop click returns all genuinely connected lines from real dataset`() {
        val routes = loadRealRoutes()
        val allStops = routes.flatMap { it.stops }.distinctBy { it.id }
        val multiLineStop = allStops.firstOrNull { it.lines.size >= 2 && it.name.contains("Pošta", ignoreCase = true) }
            ?: allStops.first { it.lines.size >= 2 }

        val service = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val groups = service.buildStopLineGroups(
            stop = multiLineStop,
            routes = routes,
            vehicles = emptyList(),
            sortMode = ArrivalSortMode.BY_LINE,
        )

        val expectedLines = multiLineStop.lines.distinct().filter { code ->
            routes.any { r -> r.code == code && r.stops.any { s -> s.id == multiLineStop.id && code in s.lines } }
        }.sorted()

        assertTrue("Expected a multi-line stop with >= 2 connected lines", expectedLines.size >= 2)
        assertEquals(expectedLines, groups.map { it.lineCode })
    }

    @Test
    fun `2 route whose geometry passes right over stop without serving it is excluded`() {
        val (route14, stop14, pts) = syntheticCorridor()
        // Route 99 shares the EXACT same geometry over stop14, but does NOT serve stop14.
        val passingRoute99 = BusRoute(
            code = "99",
            name = "Express Passing",
            colorHex = "#EF4444",
            slug = "linija-99",
            category = "urban",
            ways = listOf(RouteWaySegment("seg_99", "Sjever", pts)),
            stops = emptyList(),
        )
        // Even if someone mistakenly listed "99" in stop.lines, route99.stops lacks stop14 -> still excluded!
        val stopWithExtraTag = stop14.copy(lines = listOf("14", "99"))
        val bus99 = makeVehicle("trk_99_1", "99", lat = 44.7700, lon = 17.1900, bearing = 0f, speedKmh = 30)

        val service = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val groupsClean = service.buildStopLineGroups(
            stop = stop14,
            routes = listOf(route14, passingRoute99),
            vehicles = listOf(bus99),
            sortMode = ArrivalSortMode.BY_LINE,
        )
        assertEquals(listOf("14"), groupsClean.map { it.lineCode })

        val groupsStrict = service.buildStopLineGroups(
            stop = stopWithExtraTag,
            routes = listOf(route14, passingRoute99),
            vehicles = listOf(bus99),
            sortMode = ArrivalSortMode.BY_LINE,
        )
        assertEquals(listOf("14"), groupsStrict.map { it.lineCode })
    }

    @Test
    fun `3 multiple buses on same line appear as separate entries by trackerId`() {
        val (route14, stop14, _) = syntheticCorridor()
        val busCloser = makeVehicle("trk_14_A", "14", lat = 44.7720, lon = 17.1900, bearing = 0f, speedKmh = 30)
        val busFarther = makeVehicle("trk_14_B", "14", lat = 44.7620, lon = 17.1900, bearing = 0f, speedKmh = 30)

        val service = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val groups = service.buildStopLineGroups(
            stop = stop14,
            routes = listOf(route14),
            vehicles = listOf(busFarther, busCloser),
            sortMode = ArrivalSortMode.BY_TIME,
        )

        assertEquals(1, groups.size)
        val buses = groups.first().buses
        assertEquals(2, buses.size)
        assertEquals("trk_14_A", buses[0].trackerId)
        assertEquals("trk_14_B", buses[1].trackerId)
        assertNotNull(buses[0].etaMinutes)
        assertNotNull(buses[1].etaMinutes)
        assertTrue(buses[0].etaMinutes!! < buses[1].etaMinutes!!)
        assertTrue(buses[0].distanceMeters!! < buses[1].distanceMeters!!)
    }

    @Test
    fun `4 bus driving in opposite direction is excluded without fake ETA`() {
        val (route14, stop14, _) = syntheticCorridor()
        val headingNorth = GeoMath.bearingDegrees(GeoCoord(44.7700, 17.1900), GeoCoord(44.7750, 17.1900))
        val headingSouth = (headingNorth + 180f) % 360f

        val approaching = makeVehicle("trk_nb", "14", lat = 44.7700, lon = 17.1900, bearing = headingNorth, speedKmh = 28)
        val opposite = makeVehicle("trk_sb", "14", lat = 44.7746, lon = 17.1900, bearing = headingSouth, speedKmh = 28, directionLabel = "Jug")

        val service = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val groups = service.buildStopLineGroups(
            stop = stop14,
            routes = listOf(route14),
            vehicles = listOf(approaching, opposite),
            sortMode = ArrivalSortMode.BY_TIME,
        )

        assertEquals(1, groups.size)
        assertEquals(listOf("trk_nb"), groups.first().buses.map { it.trackerId })

        val evalOpposite = service.evaluateSingleVehicleForStop(
            trackerId = "trk_sb",
            lineCode = "14",
            stop = stop14,
            route = route14,
            vehicles = listOf(approaching, opposite),
            nowSec = fixedNowSec,
        )
        assertNotNull(evalOpposite)
        assertNull("Opposite-direction bus must not receive a fabricated ETA", evalOpposite!!.etaMinutes)
    }

    @Test
    fun `5 ETA is bound strictly to concrete trackerId and concrete stop`() {
        val (route14, _, pts) = syntheticCorridor()
        val stopNear = BusStop("stop_near", "Near", 44.7700, 17.1900, listOf("14"), "Sjever")
        val stopFar = BusStop("stop_far", "Far", 44.7790, 17.1900, listOf("14"), "Sjever")
        val r = route14.copy(ways = listOf(RouteWaySegment("s1", "Sjever", pts)), stops = listOf(stopNear, stopFar))
        val bus1 = makeVehicle("trk_1", "14", lat = 44.7670, lon = 17.1900, bearing = 0f, speedKmh = 25)
        val bus2 = makeVehicle("trk_2", "14", lat = 44.7605, lon = 17.1900, bearing = 0f, speedKmh = 25)

        val service = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val b1Near = service.evaluateSingleVehicleForStop("trk_1", "14", stopNear, r, listOf(bus1, bus2), fixedNowSec)!!
        val b1Far = service.evaluateSingleVehicleForStop("trk_1", "14", stopFar, r, listOf(bus1, bus2), fixedNowSec)!!
        val b2Near = service.evaluateSingleVehicleForStop("trk_2", "14", stopNear, r, listOf(bus1, bus2), fixedNowSec)!!

        assertEquals("trk_1", b1Near.trackerId)
        assertEquals("trk_2", b2Near.trackerId)
        assertTrue(b1Near.distanceMeters!! < b1Far.distanceMeters!!)
        assertTrue(b1Near.etaMinutes!! < b1Far.etaMinutes!!)
        assertTrue(b1Near.etaMinutes!! < b2Near.etaMinutes!!)
    }

    @Test
    fun `6 stale GPS vehicle is marked STALE_DATA with null ETA`() {
        val (route14, stop14, _) = syntheticCorridor()
        val staleBus = makeVehicle(
            trackerId = "trk_stale",
            line = "14",
            lat = 44.7730,
            lon = 17.1900,
            bearing = 0f,
            speedKmh = 30,
            timestampSec = fixedNowSec - 260L, // > 180s stale threshold
        )
        val service = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })

        val eval = service.evaluateSingleVehicleForStop("trk_stale", "14", stop14, route14, listOf(staleBus), fixedNowSec)
        assertNotNull(eval)
        assertTrue(eval!!.isStale)
        assertEquals(LiveTrackingStatus.STALE_DATA, eval.trackingStatus)
        assertEquals(EtaSource.UNAVAILABLE, eval.source)
        assertEquals(EtaStatus.UNAVAILABLE, eval.etaStatus)
        assertNull("Stale bus must never show a live ETA", eval.etaMinutes)
        assertFalse(eval.isApproachingStop)

        val groups = service.buildStopLineGroups(stop14, listOf(route14), listOf(staleBus), ArrivalSortMode.BY_TIME)
        assertEquals(1, groups.first().staleVehicleCount)
        assertEquals(LiveTrackingStatus.STALE_DATA, groups.first().buses.first().trackingStatus)
        assertNull(groups.first().bestEtaMinutes)
    }

    @Test
    fun `7 tracked vehicle disappearing from feed reports VEHICLE_UNAVAILABLE without substitution`() {
        val (route14, stop14, _) = syntheticCorridor()
        val replacementBus = makeVehicle("trk_other", "14", lat = 44.7735, lon = 17.1900, bearing = 0f, speedKmh = 30)
        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val trackingService = JourneyTrackingService()

        // Missing directly from ArrivalEstimationService
        assertNull(
            arrivalService.evaluateSingleVehicleForStop(
                trackerId = "trk_gone",
                lineCode = "14",
                stop = stop14,
                route = route14,
                vehicles = listOf(replacementBus),
                nowSec = fixedNowSec,
            )
        )

        // JourneyTrackingService must NOT substitute trk_other for trk_gone
        val loc = LocationState(
            hasPermission = true,
            isGpsEnabled = true,
            lat = 44.7748,
            lon = 17.1900,
            timestampMs = fixedNowMs - 5_000L,
        )
        val state = trackingService.buildActiveBusTrackingState(
            trackerId = "trk_gone",
            lineCode = "14",
            stop = stop14,
            route = route14,
            vehicles = listOf(replacementBus),
            locationState = loc,
            arrivalEstimationService = arrivalService,
            nowSec = fixedNowSec,
            nowMs = fixedNowMs,
        )
        assertEquals(LiveTrackingStatus.VEHICLE_UNAVAILABLE, state.trackingStatus)
        assertEquals("trk_gone", state.trackerId)
        assertNull(state.vehicle)
        assertNull(state.etaMinutes)
        assertNull(state.distanceMeters)
        assertFalse(state.isApproachingStop)
        assertTrue(state.isUserLocationAvailable)
        assertFalse(state.isUserLocationStale)
    }

    @Test
    fun `8 tracking concrete bus relative to stop flags approaching state and user distance`() {
        val (route14, stop14, _) = syntheticCorridor()
        // Place bus ~165 m south of stop14 (<= APPROACHING_STOP_METERS = 250 m)
        val closeBus = makeVehicle("trk_close", "14", lat = 44.7735, lon = 17.1900, bearing = 0f, speedKmh = 25)
        val userLoc = LocationState(
            hasPermission = true,
            isGpsEnabled = true,
            lat = 44.7759,
            lon = 17.1900,
            accuracyMeters = 8f,
            timestampMs = fixedNowMs - 4_000L,
        )
        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val trackingService = JourneyTrackingService()

        val state = trackingService.buildActiveBusTrackingState(
            trackerId = "trk_close",
            lineCode = "14",
            stop = stop14,
            route = route14,
            vehicles = listOf(closeBus),
            locationState = userLoc,
            arrivalEstimationService = arrivalService,
            nowSec = fixedNowSec,
            nowMs = fixedNowMs,
            isFromJourney = false,
        )

        assertEquals(LiveTrackingStatus.LIVE, state.trackingStatus)
        assertEquals("trk_close", state.trackerId)
        assertTrue("Bus within 250m should be flagged approaching", state.isApproachingStop)
        assertNotNull(state.distanceMeters)
        assertTrue(state.distanceMeters!! <= ArrivalEstimationService.APPROACHING_STOP_METERS)
        assertNotNull(state.etaMinutes)
        assertNotNull(state.dataAgeSec)
        assertEquals(10L, state.dataAgeSec)
        assertTrue(state.isUserLocationAvailable)
        assertFalse(state.isUserLocationStale)
        assertNotNull(state.userDistanceToStopMeters)
        assertTrue(state.userDistanceToStopMeters!! in 80.0..120.0)
    }

    @Test
    fun `9 user GPS freshness detects fresh stale missing-timestamp and denied states`() {
        val trackingService = JourneyTrackingService()

        val fresh = LocationState(hasPermission = true, isGpsEnabled = true, lat = 44.77, lon = 17.19, timestampMs = fixedNowMs - 15_000L)
        val stale = LocationState(hasPermission = true, isGpsEnabled = true, lat = 44.77, lon = 17.19, timestampMs = fixedNowMs - 75_000L)
        val zeroTs = LocationState(hasPermission = true, isGpsEnabled = true, lat = 44.77, lon = 17.19, timestampMs = 0L)
        val denied = LocationState(hasPermission = false, isGpsEnabled = true, lat = 44.77, lon = 17.19, timestampMs = fixedNowMs)
        val gpsOff = LocationState(hasPermission = true, isGpsEnabled = false, lat = 44.77, lon = 17.19, timestampMs = fixedNowMs)

        assertTrue(trackingService.isUserLocationFresh(fresh, fixedNowMs))
        assertFalse(trackingService.isUserLocationFresh(stale, fixedNowMs))
        assertFalse(trackingService.isUserLocationFresh(zeroTs, fixedNowMs))
        assertFalse(trackingService.isUserLocationFresh(denied, fixedNowMs))
        assertFalse(trackingService.isUserLocationFresh(gpsOff, fixedNowMs))

        val (route14, stop14, _) = syntheticCorridor()
        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { fixedNowSec })
        val staleState = trackingService.buildActiveBusTrackingState(
            trackerId = null,
            lineCode = "14",
            stop = stop14,
            route = route14,
            vehicles = emptyList(),
            locationState = stale,
            arrivalEstimationService = arrivalService,
            nowSec = fixedNowSec,
            nowMs = fixedNowMs,
        )
        assertTrue(staleState.isUserLocationAvailable)
        assertTrue(staleState.isUserLocationStale)

        val deniedState = trackingService.buildActiveBusTrackingState(
            trackerId = null,
            lineCode = "14",
            stop = stop14,
            route = route14,
            vehicles = emptyList(),
            locationState = denied,
            arrivalEstimationService = arrivalService,
            nowSec = fixedNowSec,
            nowMs = fixedNowMs,
        )
        assertFalse(deniedState.isUserLocationAvailable)
    }

    @Test
    fun `10 existing journey planner and transfers are preserved without walking instructions`() {
        val routes = loadRealRoutes()
        val walking = WalkingDirectionsService()
        val graph = TransitGraphService()
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = ArrivalEstimationService(),
            transitGraphService = graph,
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
        )
        val lazarevo = GeoCoord(44.80447, 17.20816)
        val starcevica = GeoCoord(44.76064, 17.20002)

        val options = planner.planJourneys(
            lazarevo,
            starcevica,
            routes,
            emptyList(),
            config = JourneyPlannerService.PlannerConfig(requireActiveBus = false),
        )
        assertTrue("Lazarevo -> Starčevica should still return options", options.isNotEmpty())
        val top = options.first()
        assertEquals(1, top.transferCount)
        assertTrue("Final leg must serve Starčevica (14/14B/17A)", top.legs.last().lineCode in setOf("14", "14B", "17A"))

        val tracker = JourneyTrackingService()
        val startState = tracker.evaluateTracking(top, lazarevo, starcevica)
        assertTrue(
            "Initial phase must be WALK_TO_FIRST_STOP or WAIT_AT_STOP, got ${startState.phase}",
            startState.phase == TrackingPhase.WALK_TO_FIRST_STOP || startState.phase == TrackingPhase.WAIT_AT_STOP,
        )
        assertFalse("Status text must not contain walking directions", startState.statusMessage.contains("prošetaj", ignoreCase = true))

        val txFrom = top.transfers.first().fromStop
        val txState = tracker.evaluateTracking(top, GeoCoord(txFrom.lat, txFrom.lon), starcevica)
        assertTrue(txState.phase == TrackingPhase.WALK_TO_TRANSFER || txState.phase == TrackingPhase.WAIT_AT_TRANSFER)
        assertFalse("Transfer status must not contain walking directions", txState.statusMessage.contains("prošetaj", ignoreCase = true))

        val destState = tracker.evaluateTracking(top, starcevica, starcevica)
        assertEquals(TrackingPhase.ARRIVED, destState.phase)
    }
}
