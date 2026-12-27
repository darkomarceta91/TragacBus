package com.example

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.LocationState
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingNavTarget
import com.example.data.remote.BlInfoLiveApi
import com.example.data.remote.BlInfoLiveResponse
import com.example.di.AppContainer
import com.example.service.ArrivalEstimationService
import com.example.service.BlInfoLiveBusService
import com.example.ui.map.CompassMode
import com.example.ui.map.MainMapUiState
import com.example.ui.map.MainMapViewModel
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Verifies:
 * 1. All 6 approved BLinfo live GPS timestamp resolution rules against real Moshi JSON.
 * 2. Conservative urban-speed ETA fallback for fresh bearing-only vehicles (EtaStatus.ESTIMATED),
 *    without overriding confirmed stationary history, and upgrading to LIVE_ETA with moving history.
 * 3. Two-consecutive-fix arrival stability at the first boarding stop in MainMapViewModel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GpsTimestampAndArrivalFlowTest {

    private lateinit var context: Context
    private val nowSec = 1_760_000_000L
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val responseAdapter = moshi.adapter(BlInfoLiveResponse::class.java)

    private lateinit var sampleRoute: BusRoute
    private lateinit var boardingStop: BusStop
    private lateinit var alightingStop: BusStop

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        boardingStop = BusStop("s_board", "Polazna", 44.7820, 17.1900, listOf("13"))
        alightingStop = BusStop("s_alight", "Krajnja", 44.7700, 17.1900, listOf("13"))
        val way = RouteWaySegment(
            segmentId = "w13_ns",
            directionHint = "Obilićevo",
            points = listOf(
                GeoCoord(44.7950, 17.1900),
                GeoCoord(44.7880, 17.1900),
                GeoCoord(44.7820, 17.1900),
                GeoCoord(44.7760, 17.1900),
                GeoCoord(44.7700, 17.1900),
            ),
        )
        sampleRoute = BusRoute(
            code = "13",
            name = "Lazarevo – Obilićevo",
            slug = "linija-13",
            category = "urban",
            colorHex = "#46b683",
            hasGpsCoverage = true,
            stops = listOf(boardingStop, alightingStop),
            ways = listOf(way),
        )
    }

    private fun parseResponse(json: String): BlInfoLiveResponse =
        responseAdapter.fromJson(json)!!

    private fun serviceFor(json: String): BlInfoLiveBusService {
        val parsed = parseResponse(json)
        return BlInfoLiveBusService(
            api = object : BlInfoLiveApi {
                override suspend fun fetchLiveVehicles(): BlInfoLiveResponse = parsed
            },
            nowEpochSecProvider = { nowSec },
        )
    }

    @Test
    fun `01 missing per-vehicle timestamp with fresh root timestamp becomes LIVE`() = runBlocking {
        val freshRoot = nowSec - 12L
        val json = """
            {
              "status": "success",
              "source": "cloudflare_edge_live",
              "timestamp": $freshRoot,
              "vehicles": [
                { "tracker_id": "T1", "line": "13", "slug": "linija-13", "lat": 44.7890, "lon": 17.1900, "bearing": 180 }
              ]
            }
        """.trimIndent()
        val v = serviceFor(json).fetchSnapshot(listOf(sampleRoute)).vehicles.single()
        assertEquals(freshRoot, v.timestampSec)
        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        assertFalse(arrivalService.isVehicleStale(v, nowSec))
    }

    @Test
    fun `02 valid per-vehicle timestamp is preferred over root timestamp`() = runBlocking {
        val rootTs = nowSec - 5L
        val vehicleTs = nowSec - 45L
        val json = """
            {
              "status": "success",
              "timestamp": $rootTs,
              "vehicles": [
                { "tracker_id": "T1", "line": "13", "lat": 44.7890, "lon": 17.1900, "bearing": 180, "timestamp": $vehicleTs }
              ]
            }
        """.trimIndent()
        val v = serviceFor(json).fetchSnapshot(listOf(sampleRoute)).vehicles.single()
        assertEquals(vehicleTs, v.timestampSec)
    }

    @Test
    fun `03 missing both per-vehicle and root timestamps stays STALE`() = runBlocking {
        val json = """
            {
              "status": "success",
              "vehicles": [
                { "tracker_id": "T1", "line": "13", "lat": 44.7890, "lon": 17.1900, "bearing": 180 }
              ]
            }
        """.trimIndent()
        val v = serviceFor(json).fetchSnapshot(listOf(sampleRoute)).vehicles.single()
        assertEquals(0L, v.timestampSec)
        assertTrue(ArrivalEstimationService(nowEpochSecProvider = { nowSec }).isVehicleStale(v, nowSec))
    }

    @Test
    fun `04 stale root timestamp older than 180s leaves missing per-vehicle timestamp STALE`() = runBlocking {
        val staleRoot = nowSec - 181L
        val json = """
            {
              "status": "success",
              "timestamp": $staleRoot,
              "vehicles": [
                { "tracker_id": "T1", "line": "13", "lat": 44.7890, "lon": 17.1900, "bearing": 180 }
              ]
            }
        """.trimIndent()
        val v = serviceFor(json).fetchSnapshot(listOf(sampleRoute)).vehicles.single()
        assertEquals(0L, v.timestampSec)
        assertTrue(ArrivalEstimationService(nowEpochSecProvider = { nowSec }).isVehicleStale(v, nowSec))
    }

    @Test
    fun `05 invalid root timestamp zero or negative leaves missing per-vehicle timestamp STALE`() = runBlocking {
        for (badTs in listOf(0L, -100L)) {
            val json = """
                {
                  "status": "success",
                  "timestamp": $badTs,
                  "vehicles": [
                    { "tracker_id": "T1", "line": "13", "lat": 44.7890, "lon": 17.1900, "bearing": 180 }
                  ]
                }
            """.trimIndent()
            val v = serviceFor(json).fetchSnapshot(listOf(sampleRoute)).vehicles.single()
            assertEquals("Expected 0L for bad rootTs=$badTs", 0L, v.timestampSec)
            assertTrue(ArrivalEstimationService(nowEpochSecProvider = { nowSec }).isVehicleStale(v, nowSec))
        }
    }

    @Test
    fun `06 distinct per-vehicle timestamps are preserved and not overwritten by root timestamp`() = runBlocking {
        val rootTs = nowSec - 2L
        val tsA = nowSec - 25L
        val tsB = nowSec - 95L
        val json = """
            {
              "status": "success",
              "timestamp": $rootTs,
              "vehicles": [
                { "tracker_id": "A", "line": "13", "lat": 44.7890, "lon": 17.1900, "bearing": 180, "timestamp": $tsA },
                { "tracker_id": "B", "line": "13", "lat": 44.7870, "lon": 17.1900, "bearing": 180, "timestamp": $tsB },
                { "tracker_id": "C", "line": "13", "lat": 44.7850, "lon": 17.1900, "bearing": 180 }
              ]
            }
        """.trimIndent()
        val vehicles = serviceFor(json).fetchSnapshot(listOf(sampleRoute)).vehicles.associateBy { it.trackerId }
        assertEquals(tsA, vehicles.getValue("A").timestampSec)
        assertEquals(tsB, vehicles.getValue("B").timestampSec)
        assertEquals(rootTs, vehicles.getValue("C").timestampSec)
    }

    @Test
    fun `07 bearing-only fresh vehicle gets ESTIMATED ETA, upgrades to LIVE_ETA with moving history, and never overrides stationary history`() {
        val service = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        val bearingOnlyBus = BusVehicle(
            trackerId = "B-MOVE",
            line = "13",
            lineId = "13",
            routeName = sampleRoute.name,
            colorHex = sampleRoute.colorHex,
            slug = sampleRoute.slug,
            category = sampleRoute.category,
            lat = 44.7900,
            lon = 17.1900,
            bearing = 180f,
            timestampSec = nowSec - 5L,
            speedKmh = null,
        )

        // Poll #1 (no history, no speedKmh, valid fresh bearing) -> conservative ESTIMATED fallback
        val firstPass = service.estimateArrivalsForStop(boardingStop, listOf(sampleRoute), listOf(bearingOnlyBus), ArrivalSortMode.BY_TIME)
            .firstOrNull { it.trackerId == "B-MOVE" }
        assertNotNull(firstPass)
        assertEquals(EtaSource.LIVE_GPS_ESTIMATE, firstPass!!.source)
        assertEquals(EtaStatus.ESTIMATED, firstPass.etaStatus)
        assertNotNull(firstPass.etaMinutes)

        // Poll #2 (moving south ~7 m/s over 20s -> ~140m = ~0.00126 deg lat) -> upgrades to LIVE_ETA
        service.recordVehicles(listOf(bearingOnlyBus.copy(lat = 44.7913, timestampSec = nowSec - 25L)))
        service.recordVehicles(listOf(bearingOnlyBus.copy(lat = 44.7900, timestampSec = nowSec - 5L)))
        val secondPass = service.estimateArrivalsForStop(boardingStop, listOf(sampleRoute), listOf(bearingOnlyBus), ArrivalSortMode.BY_TIME)
            .firstOrNull { it.trackerId == "B-MOVE" }
        assertNotNull(secondPass)
        assertEquals(EtaStatus.LIVE_ETA, secondPass!!.etaStatus)

        // Separate bus confirmed STATIONARY by history (< 1.2 m/s) -> must NOT get urban-speed fallback ETA
        val stationaryBus = bearingOnlyBus.copy(trackerId = "B-STOP", lat = 44.7880, timestampSec = nowSec - 5L)
        service.recordVehicles(listOf(stationaryBus.copy(timestampSec = nowSec - 35L)))
        service.recordVehicles(listOf(stationaryBus.copy(timestampSec = nowSec - 5L)))
        val stationaryPass = service.estimateArrivalsForStop(boardingStop, listOf(sampleRoute), listOf(stationaryBus), ArrivalSortMode.BY_TIME)
            .firstOrNull { it.trackerId == "B-STOP" }
        assertTrue(
            "Stationary history must not be overridden by fallback speed: $stationaryPass",
            stationaryPass == null || stationaryPass.etaMinutes == null,
        )
    }

    @Test
    fun `08 two consecutive arrival fixes end WALK MODE while single noisy fix or interrupted sequence does not`() {
        val container = AppContainer(context)
        val vm = MainMapViewModel(container)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var current = MainMapUiState()
        val job = scope.launch { vm.uiState.collect { current = it } }

        val locField = container.locationService.javaClass.getDeclaredField("_locationState")
        locField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val locFlow = locField.get(container.locationService) as MutableStateFlow<LocationState>

        try {
            val stopCoord = GeoCoord(boardingStop.lat, boardingStop.lon)
            val startLoc = LocationState(
                hasPermission = true,
                isGpsEnabled = true,
                lat = stopCoord.lat + 0.0020, // ~220 m north of stop
                lon = stopCoord.lon,
                accuracyMeters = 5f,
                timestampMs = nowSec * 1000L,
            )
            val nearStopLoc = startLoc.copy(
                lat = stopCoord.lat + 0.00008, // ~9 m north of stop (< 25 m)
                timestampMs = (nowSec + 5L) * 1000L,
            )
            val farLoc = startLoc.copy(
                lat = stopCoord.lat + 0.0010, // ~110 m north of stop (> 25 m)
                timestampMs = (nowSec + 10L) * 1000L,
            )

            val arrival = StopArrival(
                id = "arr_13",
                lineCode = "13",
                lineColorHex = sampleRoute.colorHex,
                destination = "Obilićevo",
                direction = "Obilićevo",
                etaMinutes = 6,
                scheduledTime = null,
                source = EtaSource.LIVE_GPS_ESTIMATE,
                trackerId = "T1",
                etaStatus = EtaStatus.ESTIMATED,
            )
            val leg = TransitLeg(
                lineCode = "13",
                lineName = sampleRoute.name,
                lineColorHex = sampleRoute.colorHex,
                directionLabel = "Obilićevo",
                boardingStop = boardingStop,
                alightingStop = alightingStop,
                intermediateStops = emptyList(),
                allStopsInOrder = listOf(boardingStop, alightingStop),
                stopsCount = 1,
                rideDistanceMeters = 1350.0,
                rideDurationMinutes = 5,
                routePolyline = sampleRoute.ways.first().points,
                arrival = arrival,
                directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
                selectedVehicleTrackerId = "T1",
            )
            val journey = JourneyOption(
                id = "j_13",
                lineCode = "13",
                lineName = sampleRoute.name,
                lineColorHex = sampleRoute.colorHex,
                directionLabel = "Obilićevo",
                boardingStop = boardingStop,
                alightingStop = alightingStop,
                walkToBoarding = WalkingLeg(
                    from = GeoCoord(startLoc.lat!!, startLoc.lon!!),
                    to = stopCoord,
                    distanceMeters = 220.0,
                    durationMinutes = 3,
                    polyline = listOf(GeoCoord(startLoc.lat, startLoc.lon), stopCoord),
                ),
                walkFromAlighting = WalkingLeg(
                    from = GeoCoord(alightingStop.lat, alightingStop.lon),
                    to = GeoCoord(alightingStop.lat, alightingStop.lon),
                    distanceMeters = 0.0,
                    durationMinutes = 0,
                    polyline = listOf(GeoCoord(alightingStop.lat, alightingStop.lon)),
                ),
                arrival = arrival,
                rideDistanceMeters = 1350.0,
                rideDurationMinutes = 5,
                stopsCount = 1,
                totalDurationMinutes = 14,
                directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
                practicalityScore = 100.0,
                legs = listOf(leg),
            )

            locFlow.value = startLoc
            vm.selectJourneyOption(journey)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("Selecting journey must NOT auto-start WALK MODE", current.activeWalkingNav)

            vm.startWalkingNavigation(WalkingNavTarget.TO_BOARDING_STOP)
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(current.activeWalkingNav)
            assertEquals(CompassMode.NORTH_UP, current.compassMode)
            assertTrue(current.isAutoFollowPaused)
            assertNotNull(current.boundsRequest)
            assertTrue(current.boundsRequest!!.force2D)
            assertTrue(current.boundsRequest!!.isWalkingOverview)
            assertFalse(current.hasArrivedAtBoardingStop)

            // 1st noisy fix inside 25m -> MUST NOT stop WALK MODE yet
            locFlow.value = nearStopLoc
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull("Single fix must not terminate WALK MODE", current.activeWalkingNav)
            assertFalse(current.hasArrivedAtBoardingStop)

            // Interrupted by a fix outside 25m -> resets consecutive counter
            locFlow.value = farLoc
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull(current.activeWalkingNav)
            assertFalse(current.hasArrivedAtBoardingStop)

            // 1st fix after reset (slightly shifted, still inside 25m) -> still active
            locFlow.value = nearStopLoc.copy(
                lat = stopCoord.lat + 0.00007,
                timestampMs = (nowSec + 15L) * 1000L,
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertNotNull("Counter reset means 1st fix after departure stays active", current.activeWalkingNav)
            assertFalse(current.hasArrivedAtBoardingStop)

            // 2nd consecutive fix inside 25m -> ends WALK MODE, clears walk polyline, keeps journey & sets banner flag
            locFlow.value = nearStopLoc.copy(
                lat = stopCoord.lat + 0.00005,
                timestampMs = (nowSec + 20L) * 1000L,
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(current.activeWalkingNav)
            assertNull(current.activeWalkToStopLeg)
            assertEquals(CompassMode.NORTH_UP, current.compassMode)
            assertTrue(current.hasArrivedAtBoardingStop)
            assertEquals(boardingStop.name, current.arrivedStopName)
            assertNotNull("Active journey must stay visible after arrival", current.homePlanner.activeJourney)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `09 T-junction chaining produces forward ETA while gap over 35m is never bridged`() {
        val service = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        // Trunk runs west->east along lat=44.7700; branch starts at its interior midpoint (lon=17.1900) and heads south.
        val trunk = RouteWaySegment(
            segmentId = "trunk",
            directionHint = null,
            points = listOf(
                GeoCoord(44.7700, 17.1850),
                GeoCoord(44.7700, 17.1900), // interior T-junction vertex
                GeoCoord(44.7700, 17.1950),
            ),
        )
        val branch = RouteWaySegment(
            segmentId = "branch",
            directionHint = null,
            points = listOf(
                GeoCoord(44.7700, 17.1900), // touches trunk interior (0 m gap)
                GeoCoord(44.7670, 17.1900),
            ),
        )
        val branchStop = BusStop("S-BRANCH", "Branch Stop", 44.7675, 17.1900, listOf("14"))
        val tJunctionRoute = sampleRoute.copy(
            code = "14",
            name = "T-Junction Route",
            stops = listOf(branchStop),
            ways = listOf(trunk, branch),
        )
        val eastboundBus = BusVehicle(
            trackerId = "T-TJ",
            line = "14",
            lineId = "14",
            routeName = "T-Junction Route",
            slug = "14",
            category = sampleRoute.category,
            colorHex = "#1E88E5",
            lat = 44.7700,
            lon = 17.1865,
            speedKmh = 25,
            bearing = 90f,
            timestampSec = nowSec - 5L,
            directionLabel = "",
        )
        val tJunctionEta = service.estimateArrivalsForStop(
            branchStop,
            listOf(tJunctionRoute),
            listOf(eastboundBus),
            ArrivalSortMode.BY_TIME,
        ).firstOrNull { it.trackerId == "T-TJ" }
        assertNotNull("Bus approaching T-junction must chain onto interior branch", tJunctionEta)
        assertNotNull(tJunctionEta!!.etaMinutes)

        // Same geometry but branch starts 55 m south (> 35 m MAX_CHAIN_GAP_METERS) -> must NOT bridge.
        val gappedBranch = RouteWaySegment(
            segmentId = "branch_gap",
            directionHint = null,
            points = listOf(
                GeoCoord(44.7695, 17.1900), // ~55 m south of trunk
                GeoCoord(44.7670, 17.1900),
            ),
        )
        val gappedRoute = tJunctionRoute.copy(ways = listOf(trunk, gappedBranch))
        val gappedEta = service.estimateArrivalsForStop(
            branchStop,
            listOf(gappedRoute),
            listOf(eastboundBus),
            ArrivalSortMode.BY_TIME,
        ).firstOrNull { it.trackerId == "T-TJ" }
        assertTrue(
            "Gap > 35m must NEVER be bridged: $gappedEta",
            gappedEta == null || gappedEta.etaMinutes == null,
        )
    }

    @Test
    fun `10 closed roundabout loop chains smoothly while sharp U-turn over 135 deg is rejected`() {
        val service = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        // Closed square-ish loop (~60 m radius) with entry from south and exit to north.
        val loop = RouteWaySegment(
            segmentId = "roundabout",
            directionHint = null,
            points = listOf(
                GeoCoord(44.7700, 17.1905), // East (start == end)
                GeoCoord(44.7705, 17.1900), // North
                GeoCoord(44.7700, 17.1895), // West
                GeoCoord(44.7695, 17.1900), // South
                GeoCoord(44.7700, 17.1905), // East (closed)
            ),
        )
        val entry = RouteWaySegment(
            segmentId = "entry",
            directionHint = null,
            points = listOf(
                GeoCoord(44.7660, 17.1900),
                GeoCoord(44.7695, 17.1900), // touches roundabout interior South vertex
            ),
        )
        val exit = RouteWaySegment(
            segmentId = "exit",
            directionHint = null,
            points = listOf(
                GeoCoord(44.7705, 17.1900), // touches roundabout interior North vertex
                GeoCoord(44.7740, 17.1900),
            ),
        )
        val northStop = BusStop("S-NORTH", "North Stop", 44.7730, 17.1900, listOf("13"))
        val rbRoute = sampleRoute.copy(stops = listOf(northStop), ways = listOf(entry, loop, exit))
        val northboundBus = BusVehicle(
            trackerId = "T-RB",
            line = "13",
            lineId = "13",
            routeName = sampleRoute.name,
            slug = "13",
            category = sampleRoute.category,
            colorHex = "#1E88E5",
            lat = 44.7670,
            lon = 17.1900,
            speedKmh = 25,
            bearing = 0f,
            timestampSec = nowSec - 5L,
            directionLabel = "",
        )
        val rbEta = service.estimateArrivalsForStop(
            northStop,
            listOf(rbRoute),
            listOf(northboundBus),
            ArrivalSortMode.BY_TIME,
        ).firstOrNull { it.trackerId == "T-RB" }
        assertNotNull("Bus entering closed roundabout must chain to exit stop", rbEta)
        assertNotNull(rbEta!!.etaMinutes)

        // Sharp U-turn (> 135 deg) onto a parallel opposite-direction way within 12 m must be rejected.
        val outbound = RouteWaySegment(
            segmentId = "out",
            directionHint = null,
            points = listOf(GeoCoord(44.7700, 17.1900), GeoCoord(44.7750, 17.1900)),
        )
        val opposing = RouteWaySegment(
            segmentId = "opp",
            directionHint = null,
            points = listOf(GeoCoord(44.7750, 17.19015), GeoCoord(44.7700, 17.19015)), // ~12 m east, heading south
        )
        val southStop = BusStop("S-SOUTH", "South Stop", 44.7705, 17.19015, listOf("13"))
        val uturnRoute = sampleRoute.copy(stops = listOf(southStop), ways = listOf(outbound, opposing))
        val wrongWayBus = northboundBus.copy(trackerId = "T-UT", lat = 44.7735, lon = 17.1900, bearing = 0f)
        val uturnEta = service.estimateArrivalsForStop(
            southStop,
            listOf(uturnRoute),
            listOf(wrongWayBus),
            ArrivalSortMode.BY_TIME,
        ).firstOrNull { it.trackerId == "T-UT" }
        assertTrue(
            "Sharp 180-deg U-turn onto opposing way must NOT produce direct forward ETA: $uturnEta",
            uturnEta == null || uturnEta.etaMinutes == null || uturnEta.requiresTurnaround,
        )
    }
}
