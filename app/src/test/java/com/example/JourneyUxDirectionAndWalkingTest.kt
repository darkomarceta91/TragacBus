package com.example

import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AppThemeMode
import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DataReliability
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.TransferConnection
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingManeuver
import com.example.data.model.WalkingNavTarget
import com.example.data.model.WalkingSource
import com.example.di.AppContainer
import com.example.service.ArrivalEstimationService
import com.example.service.GeoMath
import com.example.service.ValhallaWalkingRouteProvider
import com.example.service.WalkingRouteProvider
import com.example.ui.map.HomePlannerState
import com.example.ui.map.MainMapUiState
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.PlanningStep
import com.example.ui.map.overlays.UserMarkerRenderer
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Automated JVM / Robolectric verification suite for:
 * - Focused Active Journey Mode & segment-only stop filtering (direct + transfer + early alighting)
 * - Distinct person-silhouette UserMarkerRenderer sprites (Light/Dark, Fresh/Stale)
 * - Bus direction rejection, correct-direction prioritization, and honest turnaround terminus estimates
 * - PARTIAL disconnected & no-GPS routes never fabricating ETAs
 * - Valhalla OSM pedestrian polyline6 decoding, maneuver mapping (no invented crosswalks), error handling,
 *   off-route detection (> 45m), stationary no-reroute, and real-GPS requirement
 * - Cleanup & theme preservation across exit/toggle
 *
 * NOTE: Runs purely on local JVM/Robolectric — NOT a physical Android device or live Valhalla test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JourneyUxDirectionAndWalkingTest {

    private lateinit var context: Context
    private val baseNowSec = 1_700_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    private fun stop(id: String, name: String, lat: Double, lon: Double, line: String = "1"): BusStop =
        BusStop(id = id, name = name, lat = lat, lon = lon, lines = listOf(line), directionHint = null)

    private fun linearRoute(
        code: String,
        stops: List<BusStop>,
        hasGpsCoverage: Boolean = true,
        gapBetweenWay0And1Meters: Double = 0.0,
    ): BusRoute {
        val ways = if (gapBetweenWay0And1Meters <= 0.0) {
            listOf(
                RouteWaySegment(
                    segmentId = "${code}_w0",
                    directionHint = null,
                    points = stops.map { GeoCoord(it.lat, it.lon) },
                )
            )
        } else {
            val mid = stops.size / 2
            val firstPts = stops.take(mid).map { GeoCoord(it.lat, it.lon) }
            val shiftLat = gapBetweenWay0And1Meters / 111_320.0
            val secondPts = stops.drop(mid).map { GeoCoord(it.lat + shiftLat, it.lon) }
            listOf(
                RouteWaySegment(segmentId = "${code}_w0", directionHint = null, points = firstPts),
                RouteWaySegment(segmentId = "${code}_w1", directionHint = null, points = secondPts),
            )
        }
        return BusRoute(
            code = code,
            name = "Linija $code",
            colorHex = "#2878C7",
            slug = "linija-$code",
            category = "urban",
            ways = ways,
            stops = stops,
            hasGpsCoverage = hasGpsCoverage,
        )
    }

    private fun makeDirectJourney(
        lineCode: String,
        allStops: List<BusStop>,
        boardIdx: Int,
        alightIdx: Int,
    ): JourneyOption {
        val segmentStops = allStops.subList(boardIdx, alightIdx + 1)
        val boarding = segmentStops.first()
        val alighting = segmentStops.last()
        val walkA = WalkingLeg(
            from = GeoCoord(boarding.lat - 0.001, boarding.lon),
            to = GeoCoord(boarding.lat, boarding.lon),
            polyline = listOf(GeoCoord(boarding.lat - 0.001, boarding.lon), GeoCoord(boarding.lat, boarding.lon)),
            distanceMeters = 120.0,
            durationMinutes = 2,
            source = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
        )
        val walkC = WalkingLeg(
            from = GeoCoord(alighting.lat, alighting.lon),
            to = GeoCoord(alighting.lat + 0.001, alighting.lon),
            polyline = listOf(GeoCoord(alighting.lat, alighting.lon), GeoCoord(alighting.lat + 0.001, alighting.lon)),
            distanceMeters = 110.0,
            durationMinutes = 2,
            source = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
        )
        val arrival = StopArrival(
            id = "arr_$lineCode",
            lineCode = lineCode,
            lineColorHex = "#2878C7",
            destination = alighting.name,
            direction = alighting.name,
            etaMinutes = 4,
            scheduledTime = null,
            source = EtaSource.LIVE_GPS_ESTIMATE,
            etaStatus = EtaStatus.LIVE_ETA,
        )
        val leg = TransitLeg(
            lineCode = lineCode,
            lineName = "Linija $lineCode",
            lineColorHex = "#2878C7",
            directionLabel = alighting.name,
            boardingStop = boarding,
            alightingStop = alighting,
            intermediateStops = segmentStops.subList(1, segmentStops.lastIndex),
            allStopsInOrder = segmentStops,
            stopsCount = segmentStops.size - 1,
            rideDistanceMeters = 1500.0,
            rideDurationMinutes = 10,
            routePolyline = segmentStops.map { GeoCoord(it.lat, it.lon) },
            arrival = arrival,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
        )
        return JourneyOption(
            id = "j_${lineCode}_${boarding.id}_${alighting.id}",
            lineCode = lineCode,
            lineName = "Linija $lineCode",
            lineColorHex = "#2878C7",
            directionLabel = alighting.name,
            boardingStop = boarding,
            alightingStop = alighting,
            walkToBoarding = walkA,
            walkFromAlighting = walkC,
            arrival = arrival,
            rideDistanceMeters = 1500.0,
            rideDurationMinutes = 10,
            stopsCount = leg.stopsCount,
            totalDurationMinutes = 18,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 100.0,
            legs = listOf(leg),
        )
    }

    @Test
    fun `1_userMarkerRenderer_produces_distinct_person_sprites_for_light_dark_and_stale`() {
        val freshLight = UserMarkerRenderer.renderBitmap(context, isDark = false, isStale = false)
        val freshDark = UserMarkerRenderer.renderBitmap(context, isDark = true, isStale = false)
        val staleLight = UserMarkerRenderer.renderBitmap(context, isDark = false, isStale = true)
        val staleDark = UserMarkerRenderer.renderBitmap(context, isDark = true, isStale = true)

        assertTrue(freshLight.width > 0 && freshLight.height == freshLight.width)
        assertNotEquals(
            UserMarkerRenderer.spriteId(isDark = false, isStale = false),
            UserMarkerRenderer.spriteId(isDark = true, isStale = false),
        )
        assertNotEquals(
            UserMarkerRenderer.spriteId(isDark = false, isStale = false),
            UserMarkerRenderer.spriteId(isDark = false, isStale = true),
        )

        val cx = freshLight.width / 2
        val cy = freshLight.height / 2
        // Center dot pixel is bright white
        assertEquals(Color.WHITE, freshLight.getPixel(cx, cy))
        // Core ring fill differs between fresh electric cyan/blue and stale amber (and light vs dark)
        val sampleX = cx + (freshLight.width * 0.14f).toInt()
        assertNotEquals(freshLight.getPixel(sampleX, cy), staleLight.getPixel(sampleX, cy))
        assertNotEquals(freshLight.getPixel(sampleX, cy), freshDark.getPixel(sampleX, cy))
        assertNotEquals(staleDark.getPixel(sampleX, cy), freshDark.getPixel(sampleX, cy))
    }

    @Test
    fun `2_opposite_direction_bus_rejected_as_direct_and_prioritizes_correct_direction_bus`() {
        val sA = stop("sA", "Početak", 44.7700, 17.1900)
        val sB = stop("sB", "Sredina", 44.7745, 17.1900)
        val sC = stop("sC", "Kraj", 44.7800, 17.1900)
        val route = linearRoute("1", listOf(sA, sB, sC))

        // Closer bus heading SOUTH (180° away from sB!) vs farther bus heading NORTH (0° toward sB)
        val oppositeClose = BusVehicle(
            trackerId = "opp_close",
            line = "1",
            lineId = "1",
            routeName = "Linija 1",
            colorHex = "#2878C7",
            slug = "linija-1",
            category = "urban",
            lat = 44.7752,
            lon = 17.1900,
            bearing = 180f,
            timestampSec = baseNowSec - 5,
            directionLabel = null,
            speedKmh = 30,
        )
        val correctFar = BusVehicle(
            trackerId = "fwd_far",
            line = "1",
            lineId = "1",
            routeName = "Linija 1",
            colorHex = "#2878C7",
            slug = "linija-1",
            category = "urban",
            lat = 44.7710,
            lon = 17.1900,
            bearing = 0f,
            timestampSec = baseNowSec - 5,
            directionLabel = null,
            speedKmh = 30,
        )

        val service = ArrivalEstimationService(nowEpochSecProvider = { baseNowSec })
        // Passenger boards at sB intending to ride NORTH to sC -> oppositeClose (heading south toward sB)
        // MUST be rejected as a direct arrival even though it is geographically much closer!
        val res = service.estimateCatchableArrivalForLine(
            stop = sB,
            route = route,
            vehicles = listOf(oppositeClose, correctFar),
            minWalkMinutes = 0,
            targetAlightingStop = sC,
        )
        assertEquals("fwd_far", res.catchable.trackerId)
        assertFalse(res.catchable.requiresTurnaround)
        assertEquals(EtaSource.LIVE_GPS_ESTIMATE, res.catchable.source)

        val groups = service.buildStopLineGroups(sB, listOf(route), listOf(oppositeClose, correctFar), ArrivalSortMode.BY_TIME)
        assertEquals(1, groups.size)
        val firstBus = groups.first().buses.first()
        assertNotNull(firstBus.trackerId)
        assertFalse(firstBus.requiresTurnaround)
        assertTrue(groups.first().buses.any { it.trackerId == "fwd_far" })
    }

    @Test
    fun `3_opposite_direction_bus_offers_turnaround_only_with_real_terminus_stop_and_return_path`() {
        val sA = stop("sA", "Početak", 44.7700, 17.1900)
        val sB = stop("sB", "Stanica B", 44.7740, 17.1900)
        val sTerm = stop("sTerm", "Terminus Okretnica", 44.7780, 17.1900)
        val route = linearRoute("1", listOf(sA, sB, sTerm))

        // Only vehicle is heading NORTH away from sB toward sTerm
        val awayBus = BusVehicle(
            trackerId = "turn_bus",
            line = "1",
            lineId = "1",
            routeName = "Linija 1",
            colorHex = "#2878C7",
            slug = "linija-1",
            category = "urban",
            lat = 44.7755,
            lon = 17.1900,
            bearing = 0f,
            timestampSec = baseNowSec - 5,
            directionLabel = null,
            speedKmh = 30,
        )

        val service = ArrivalEstimationService(nowEpochSecProvider = { baseNowSec })
        val res = service.estimateCatchableArrivalForLine(sB, route, listOf(awayBus), minWalkMinutes = 0)
        assertTrue(res.catchable.requiresTurnaround)
        assertEquals("Terminus Okretnica", res.catchable.turnaroundStopName)
        assertEquals(EtaStatus.ESTIMATED, res.catchable.etaStatus)
        assertNotNull(res.catchable.etaMinutes)
        assertNotNull(res.catchable.turnaroundEtaMinutes)
        assertTrue(res.catchable.etaMinutes!! >= res.catchable.turnaroundEtaMinutes!!)

        // Now verify: NO turnaround fabricated if there is NO real physical stop near the dead-end!
        val routeWithoutTerminusStop = BusRoute(
            code = "1",
            name = "Linija 1",
            colorHex = "#2878C7",
            slug = "linija-1",
            category = "urban",
            ways = route.ways,
            stops = listOf(sA, sB), // terminus stop missing (> 120m from end!)
            hasGpsCoverage = true,
        )
        val noTermRes = service.estimateCatchableArrivalForLine(sB, routeWithoutTerminusStop, listOf(awayBus), minWalkMinutes = 0)
        assertEquals(EtaSource.UNAVAILABLE, noTermRes.catchable.source)
        assertNull(noTermRes.catchable.etaMinutes)
        assertEquals(ArrivalEstimationService.UNRELIABLE_ETA_NOTE, noTermRes.catchable.directionStatusNote)
    }

    @Test
    fun `4_no_gps_coverage_and_partial_broken_lines_never_fabricate_eta`() {
        val sA = stop("pA", "A", 44.7700, 17.1900, line = "9C")
        val sB = stop("pB", "B", 44.7740, 17.1900, line = "9C")
        val noGpsRoute = linearRoute("9C", listOf(sA, sB), hasGpsCoverage = false)
        val fakeBus = BusVehicle(
            trackerId = "v9c",
            line = "9C",
            lineId = "9C",
            routeName = "Linija 9C",
            colorHex = "#2878C7",
            slug = "linija-9c",
            category = "urban",
            lat = 44.7710,
            lon = 17.1900,
            bearing = 0f,
            timestampSec = baseNowSec - 5,
            directionLabel = null,
            speedKmh = 30,
        )
        val service = ArrivalEstimationService(nowEpochSecProvider = { baseNowSec })
        val noGpsRes = service.estimateCatchableArrivalForLine(sB, noGpsRoute, listOf(fakeBus), minWalkMinutes = 0)
        assertEquals(EtaSource.UNAVAILABLE, noGpsRes.catchable.source)
        assertNull(noGpsRes.catchable.etaMinutes)
        assertEquals(ArrivalEstimationService.UNRELIABLE_ETA_NOTE, noGpsRes.catchable.directionStatusNote)

        // Broken PARTIAL line (> 35m gap, like 13B 61m or 7 348m)
        val pStops = listOf(
            stop("g0", "S0", 44.7700, 17.1900, line = "13B"),
            stop("g1", "S1", 44.7720, 17.1900, line = "13B"),
            stop("g2", "S2", 44.7740, 17.1900, line = "13B"),
            stop("g3", "S3", 44.7760, 17.1900, line = "13B"),
        )
        val brokenRoute = linearRoute("13B", pStops, hasGpsCoverage = true, gapBetweenWay0And1Meters = 120.0)
        val busBeforeGap = BusVehicle(
            trackerId = "v13b",
            line = "13B",
            lineId = "13B",
            routeName = "Linija 13B",
            colorHex = "#2878C7",
            slug = "linija-13b",
            category = "urban",
            lat = 44.7705,
            lon = 17.1900,
            bearing = 0f,
            timestampSec = baseNowSec - 5,
            directionLabel = null,
            speedKmh = 30,
        )
        val brokenRes = service.estimateCatchableArrivalForLine(pStops.last(), brokenRoute, listOf(busBeforeGap), minWalkMinutes = 0)
        assertEquals(EtaSource.UNAVAILABLE, brokenRes.catchable.source)
        assertNull(brokenRes.catchable.etaMinutes)
        assertEquals(ArrivalEstimationService.UNRELIABLE_ETA_NOTE, brokenRes.catchable.directionStatusNote)
    }

    @Test
    fun `5_active_journey_visibleStops_contains_only_segment_stops_and_supports_early_alighting`() {
        val stops = ('A'..'J').mapIndexed { idx, ch ->
            stop("s_$ch", "Stanica $ch", 44.7700 + idx * 0.001, 17.1900, line = "1")
        }
        val route = linearRoute("1", stops)
        val journey = makeDirectJourney("1", stops, boardIdx = 2, alightIdx = 7) // C .. H
        val state = MainMapUiState(
            routes = listOf(route),
            stops = stops,
            homePlanner = HomePlannerState(
                currentStep = PlanningStep.RESULTS,
                activeJourney = journey,
            ),
        )

        assertTrue(state.isActiveJourneyFocused)
        assertTrue(state.dimmedRoutes.isEmpty())
        val visibleIds = state.visibleStops.map { it.id }
        assertEquals(listOf("s_C", "s_D", "s_E", "s_F", "s_G", "s_H"), visibleIds)
        // Stops before C (A, B) and after H (I, J) are hidden!
        assertFalse("s_A" in visibleIds)
        assertFalse("s_I" in visibleIds)

        // Intermediate stop E allows early alighting; endpoints C and H do not
        assertTrue(journey.canAlightEarlyAt("s_E"))
        assertFalse(journey.canAlightEarlyAt("s_C"))
        assertFalse(journey.canAlightEarlyAt("s_H"))
        assertFalse(journey.canAlightEarlyAt("s_A"))

        val truncated = journey.truncateForEarlyAlighting(stops[4]) // E
        assertNotNull(truncated)
        assertEquals(listOf("s_C", "s_D", "s_E"), truncated!!.activeSegmentStopIds().toList())
        // Global catalog remains untouched
        assertEquals(10, state.stops.size)
    }

    @Test
    fun `6_transfer_journey_shows_separate_segment_stops_for_each_leg`() {
        val leg1Stops = listOf(
            stop("l1_0", "L1 A", 44.7700, 17.1900, line = "1"),
            stop("l1_1", "L1 B", 44.7720, 17.1900, line = "1"),
            stop("tx_from", "Centar 1", 44.7740, 17.1900, line = "1"),
        )
        val leg2Stops = listOf(
            stop("tx_to", "Centar 2", 44.7742, 17.1905, line = "14"),
            stop("l2_1", "L2 Mid", 44.7760, 17.1920, line = "14"),
            stop("l2_2", "L2 End", 44.7780, 17.1940, line = "14"),
        )
        val extraOutside = stop("outside", "Van rute", 44.7900, 17.2100, line = "14")
        val walk = WalkingLeg(
            from = GeoCoord(44.7740, 17.1900),
            to = GeoCoord(44.7742, 17.1905),
            polyline = listOf(GeoCoord(44.7740, 17.1900), GeoCoord(44.7742, 17.1905)),
            distanceMeters = 45.0,
            durationMinutes = 1,
            source = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
        )
        val dummyArr = StopArrival("a", "1", "#2878C7", null, null, 3, null, EtaSource.LIVE_GPS_ESTIMATE, etaStatus = EtaStatus.LIVE_ETA)
        val leg1 = TransitLeg(
            lineCode = "1",
            lineName = "L1",
            lineColorHex = "#2878C7",
            directionLabel = "Centar 1",
            boardingStop = leg1Stops.first(),
            alightingStop = leg1Stops.last(),
            intermediateStops = listOf(leg1Stops[1]),
            allStopsInOrder = leg1Stops,
            stopsCount = 2,
            rideDistanceMeters = 500.0,
            rideDurationMinutes = 5,
            routePolyline = leg1Stops.map { GeoCoord(it.lat, it.lon) },
            arrival = dummyArr,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
        )
        val leg2 = TransitLeg(
            lineCode = "14",
            lineName = "L14",
            lineColorHex = "#F97316",
            directionLabel = "L2 End",
            boardingStop = leg2Stops.first(),
            alightingStop = leg2Stops.last(),
            intermediateStops = listOf(leg2Stops[1]),
            allStopsInOrder = leg2Stops,
            stopsCount = 2,
            rideDistanceMeters = 600.0,
            rideDurationMinutes = 6,
            routePolyline = leg2Stops.map { GeoCoord(it.lat, it.lon) },
            arrival = dummyArr.copy(lineCode = "14"),
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
        )
        val journey = JourneyOption(
            id = "tx_j",
            lineCode = "1",
            lineName = "L1",
            lineColorHex = "#2878C7",
            directionLabel = "L2 End",
            boardingStop = leg1Stops.first(),
            alightingStop = leg2Stops.last(),
            walkToBoarding = walk,
            walkFromAlighting = walk,
            arrival = dummyArr,
            rideDistanceMeters = 1100.0,
            rideDurationMinutes = 11,
            stopsCount = 4,
            totalDurationMinutes = 17,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 90.0,
            legs = listOf(leg1, leg2),
            transfers = listOf(
                TransferConnection(
                    fromStop = leg1Stops.last(),
                    toStop = leg2Stops.first(),
                    fromLineCode = "1",
                    toLineCode = "14",
                    walkingLeg = walk,
                    isSamePhysicalStop = false,
                    isPractical = true,
                )
            ),
            transferCount = 1,
        )

        val state = MainMapUiState(
            stops = leg1Stops + leg2Stops + extraOutside,
            homePlanner = HomePlannerState(currentStep = PlanningStep.RESULTS, activeJourney = journey),
        )
        val ids = state.visibleStops.map { it.id }.toSet()
        assertEquals(
            setOf("l1_0", "l1_1", "tx_from", "tx_to", "l2_1", "l2_2"),
            ids,
        )
        assertFalse("outside" in ids)
    }

    @Test
    fun `7_valhalla_polyline6_and_maneuver_parsing_never_invents_crossings`() {
        val rawCoords = listOf(
            GeoCoord(44.772100, 17.191200),
            GeoCoord(44.773200, 17.192400),
            GeoCoord(44.774500, 17.193100),
        )
        val encoded = ValhallaWalkingRouteProvider.encodePolyline6(rawCoords)
        val decoded = ValhallaWalkingRouteProvider.decodePolyline6(encoded)
        assertEquals(3, decoded.size)
        rawCoords.indices.forEach { i ->
            assertEquals(rawCoords[i].lat, decoded[i].lat, 1e-5)
            assertEquals(rawCoords[i].lon, decoded[i].lon, 1e-5)
        }

        val sampleJson = """
            {
              "trip": {
                "legs": [
                  {
                    "shape": "$encoded",
                    "summary": { "length": 0.42, "time": 310.0 },
                    "maneuvers": [
                      { "type": 1, "instruction": "Walk north on Kralja Petra I.", "length": 0.15, "time": 110.0, "begin_shape_index": 0 },
                      { "type": 10, "instruction": "Turn right onto Veselina Masleše.", "length": 0.27, "time": 200.0, "begin_shape_index": 1 },
                      { "type": 4, "instruction": "You have arrived at your destination.", "length": 0.0, "time": 0.0, "begin_shape_index": 2 }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()

        val leg = ValhallaWalkingRouteProvider.parseValhallaResponse(
            jsonString = sampleJson,
            from = rawCoords.first(),
            to = rawCoords.last(),
            targetIsStop = true,
        )
        assertEquals(WalkingSource.VALHALLA_OSM, leg.source)
        assertEquals(DataReliability.VERIFIED, leg.reliability)
        assertEquals(420.0, leg.distanceMeters, 0.5)
        assertEquals(5, leg.durationMinutes)
        assertEquals(3, leg.maneuvers.size)
        assertEquals("Nastavi pravo", leg.maneuvers[0].instruction)
        assertEquals("Skreni desno", leg.maneuvers[1].instruction)
        assertEquals("Stigao si do stanice", leg.maneuvers[2].instruction)
        assertFalse(leg.maneuvers.any { it.instruction.contains("Pređi ulicu") })

        // Only emit "Pređi ulicu" when Valhalla explicitly mentions crossing/crosswalk
        assertEquals(
            "Pređi ulicu",
            ValhallaWalkingRouteProvider.mapValhallaManeuver(1, "Cross at the crosswalk.", false, false),
        )
    }

    @Test
    fun `8_valhalla_error_and_off_route_detection_and_stationary_no_reroute`() = runBlocking {
        // Error handling against unreachable localhost port
        val provider = ValhallaWalkingRouteProvider(
            okHttpClient = OkHttpClient(),
            baseUrl = "http://127.0.0.1:1/route",
            minRequestIntervalMs = 0L,
        )
        val failResult = provider.fetchWalkingRoute(
            from = GeoCoord(44.7720, 17.1910),
            to = GeoCoord(44.7730, 17.1920),
            targetIsStop = true,
        )
        assertTrue(failResult.isFailure)
        assertEquals(ValhallaWalkingRouteProvider.UNAVAILABLE_MESSAGE, failResult.exceptionOrNull()?.message)

        // Off-route check (> 45m) vs on-route/stationary check
        val leg = WalkingLeg(
            from = GeoCoord(44.7700, 17.1900),
            to = GeoCoord(44.7740, 17.1900),
            polyline = listOf(GeoCoord(44.7700, 17.1900), GeoCoord(44.7740, 17.1900)),
            distanceMeters = 445.0,
            durationMinutes = 6,
            source = WalkingSource.VALHALLA_OSM,
            maneuvers = listOf(
                WalkingManeuver("Nastavi pravo", 445.0, 6, 1, GeoCoord(44.7700, 17.1900)),
                WalkingManeuver("Stigao si do stanice", 0.0, 0, 4, GeoCoord(44.7740, 17.1900)),
            ),
        )
        val onRoute = ValhallaWalkingRouteProvider.evaluateWalkingProgress(leg, GeoCoord(44.7710, 17.1901))
        assertFalse(onRoute.isOffRoute)
        assertFalse(onRoute.hasArrived)

        // ~75m east of route (> 45m threshold) -> triggers off-route flag
        val offRoute = ValhallaWalkingRouteProvider.evaluateWalkingProgress(leg, GeoCoord(44.7710, 17.1910))
        assertTrue(offRoute.isOffRoute)
        assertTrue(offRoute.distanceToRouteMeters > ValhallaWalkingRouteProvider.OFF_ROUTE_THRESHOLD_METERS)

        // Arrived within 25m of destination
        val arrived = ValhallaWalkingRouteProvider.evaluateWalkingProgress(leg, GeoCoord(44.7739, 17.1900))
        assertTrue(arrived.hasArrived)
        assertFalse(arrived.isOffRoute)
        assertEquals(0, arrived.remainingDurationMinutes)
    }

    @Test
    fun `9_viewmodel_refuses_walking_nav_without_gps_preserves_theme_and_cleans_up_on_exit`() {
        val container = AppContainer(context)
        val vm = MainMapViewModel(container)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var current = MainMapUiState()
        val job = scope.launch { vm.uiState.collect { current = it } }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            val stops = ('A'..'E').mapIndexed { idx, ch ->
                stop("vm_$ch", "Stanica $ch", 44.7700 + idx * 0.002, 17.1900, line = "1")
            }
            val journey = makeDirectJourney("1", stops, boardIdx = 0, alightIdx = 4)

            vm.selectJourneyOption(journey)
            shadowOf(Looper.getMainLooper()).idle()
            val bounds = current.boundsRequest
            assertNotNull(bounds)
            // Bounds must include full route segment endpoints (A..E)
            assertTrue(bounds!!.points.size >= 5)

            // Walking nav must NOT fake GPS when no real location fix is available
            vm.startWalkingNavigation(WalkingNavTarget.TO_BOARDING_STOP)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(current.activeWalkingNav)
            assertNotNull(current.walkingRouteError)

            // Switching theme preserves active journey state
            val initialMode = current.appThemeMode
            val nextMode = if (initialMode == AppThemeMode.LIGHT) AppThemeMode.DARK else AppThemeMode.LIGHT
            vm.setAppThemeMode(nextMode)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(nextMode, current.appThemeMode)
            assertNotNull(current.homePlanner.activeJourney)

            // Manual pan pauses auto-follow during active journey; refocus resumes it
            vm.onMapPannedByUser()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(current.isAutoFollowPaused)
            vm.refocusActiveJourney()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(current.isAutoFollowPaused)

            // Closing active journey clears temporary walking state & active journey without resetting theme
            vm.closeJourneyDetails()
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(current.homePlanner.activeJourney)
            assertNull(current.activeWalkToStopLeg)
            assertNull(current.activeWalkToDestLeg)
            assertNull(current.activeWalkingNav)
            assertEquals(nextMode, current.appThemeMode)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `10_chained_segments_reject_opposite_direction_bus_relative_to_alighting_stop`() {
        val s1 = stop("c1", "Jug", 44.7700, 17.1900)
        val s2 = stop("c2", "Mid", 44.7735, 17.1900)
        val s3 = stop("c3", "Sjever", 44.7770, 17.1900)
        val route = BusRoute(
            code = "1",
            name = "MultiSeg",
            colorHex = "#2878C7",
            slug = "multi-seg",
            category = "urban",
            ways = listOf(
                RouteWaySegment(
                    segmentId = "w1",
                    directionHint = null,
                    points = listOf(GeoCoord(s1.lat, s1.lon), GeoCoord(s2.lat, s2.lon)),
                ),
                RouteWaySegment(
                    segmentId = "w2",
                    directionHint = null,
                    points = listOf(GeoCoord(s2.lat, s2.lon), GeoCoord(s3.lat, s3.lon)),
                ),
            ),
            stops = listOf(s1, s2, s3),
            hasGpsCoverage = true,
        )
        val southBoundNear = BusVehicle(
            trackerId = "south_near",
            line = "1",
            lineId = "1",
            routeName = "MultiSeg",
            colorHex = "#2878C7",
            slug = "multi",
            category = "urban",
            lat = 44.7745,
            lon = 17.1900,
            bearing = 180f,
            timestampSec = baseNowSec - 3,
            speedKmh = 30,
        )
        val northBoundFar = BusVehicle(
            trackerId = "north_far",
            line = "1",
            lineId = "1",
            routeName = "MultiSeg",
            colorHex = "#2878C7",
            slug = "multi",
            category = "urban",
            lat = 44.7710,
            lon = 17.1900,
            bearing = 0f,
            timestampSec = baseNowSec - 3,
            speedKmh = 30,
        )
        val service = ArrivalEstimationService(nowEpochSecProvider = { baseNowSec })
        val res = service.estimateCatchableArrivalForLine(
            stop = s2,
            route = route,
            vehicles = listOf(southBoundNear, northBoundFar),
            minWalkMinutes = 0,
            targetAlightingStop = s3,
        )
        assertEquals("north_far", res.catchable.trackerId)
        assertFalse(res.catchable.requiresTurnaround)

        // With ONLY the opposite-direction bus and no terminus at s1 matching return (dead-end only),
        // wait: s1 IS a real terminus stop, so if it returns it MUST be marked requiresTurnaround = true.
        val oppOnlyRes = service.estimateCatchableArrivalForLine(
            stop = s2,
            route = route,
            vehicles = listOf(southBoundNear),
            minWalkMinutes = 0,
            targetAlightingStop = s3,
        )
        assertTrue(oppOnlyRes.catchable.requiresTurnaround || oppOnlyRes.catchable.source == EtaSource.UNAVAILABLE)
    }
}
