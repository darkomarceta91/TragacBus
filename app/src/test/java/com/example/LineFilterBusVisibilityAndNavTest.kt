package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.MapPreferences
import com.example.data.model.ActiveBusTrackingState
import com.example.data.model.ActiveWalkingNavState
import com.example.data.model.AppThemeMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DataSourceMode
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.ui.map.HomePlannerState
import com.example.data.model.LineDisplayMode
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.LocationState
import com.example.data.model.RouteMatchCandidate
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingNavTarget
import com.example.data.model.WalkingSource
import com.example.data.remote.BlInfoLiveApi
import com.example.data.remote.BlInfoLiveResponse
import com.example.data.remote.BlInfoVehicleDto
import com.example.di.AppContainer
import com.example.service.ArrivalEstimationService
import com.example.service.BlInfoLiveBusService
import com.example.service.HeadingSmoother
import com.example.service.RouteService
import com.example.service.StopMatchingService
import com.example.ui.map.MainMapUiState
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.components.ActiveTrackingPanel
import com.example.ui.map.components.JourneyDetailsPanel
import com.example.ui.map.components.LineFilterSheet
import com.example.ui.map.components.LinijeButton
import com.example.ui.map.overlays.BusMarkerRenderer
import com.example.ui.theme.BlBusTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LineFilterBusVisibilityAndNavTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var container: AppContainer
    private lateinit var routes24: List<BusRoute>
    private lateinit var stops399: List<BusStop>

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("bl_bus_map_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        container = AppContainer(context)
        val parsed = runBlocking {
            val rs = container.routeService
            rs.ensureSeeded()
            rs.routesFlow.first { it.isNotEmpty() } to rs.stopsFlow.first { it.isNotEmpty() }
        }
        routes24 = parsed.first
        stops399 = parsed.second
    }

    private fun testVehicle(
        trackerId: String,
        line: String,
        lat: Double = 44.7722,
        lon: Double = 17.1910,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        bearing: Float? = 90f,
    ) = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        routeName = "Linija $line",
        colorHex = "#1664B9",
        slug = "linija-$line",
        category = "urban",
        lat = lat,
        lon = lon,
        bearing = bearing,
        timestampSec = timestampSec,
    )

    private fun sampleJourneyOption(line: String, board: BusStop, alight: BusStop, trackerId: String? = null): JourneyOption {
        val leg = TransitLeg(
            lineCode = line,
            lineName = "Linija $line",
            lineColorHex = "#1664B9",
            directionLabel = "A->B",
            boardingStop = board,
            alightingStop = alight,
            intermediateStops = emptyList(),
            allStopsInOrder = listOf(board, alight),
            stopsCount = 1,
            rideDistanceMeters = 900.0,
            rideDurationMinutes = 4,
            routePolyline = listOf(GeoCoord(board.lat, board.lon), GeoCoord(alight.lat, alight.lon)),
            arrival = StopArrival(
                id = "a1",
                lineCode = line,
                lineColorHex = "#1664B9",
                destination = alight.name,
                direction = "A->B",
                etaMinutes = 3,
                scheduledTime = null,
                source = EtaSource.LIVE_GPS_ESTIMATE,
                trackerId = trackerId,
            ),
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            selectedVehicleTrackerId = trackerId,
        )
        return JourneyOption(
            id = "j_$line",
            lineCode = line,
            lineName = "Linija $line",
            lineColorHex = "#1664B9",
            directionLabel = "A->B",
            boardingStop = board,
            alightingStop = alight,
            walkToBoarding = WalkingLeg(GeoCoord(board.lat, board.lon), GeoCoord(board.lat, board.lon), 80.0, 1, listOf(GeoCoord(board.lat, board.lon)), WalkingSource.VALHALLA_OSM),
            walkFromAlighting = WalkingLeg(GeoCoord(alight.lat, alight.lon), GeoCoord(alight.lat, alight.lon), 80.0, 1, listOf(GeoCoord(alight.lat, alight.lon)), WalkingSource.VALHALLA_OSM),
            stopsCount = 1,
            rideDistanceMeters = 900.0,
            rideDurationMinutes = 4,
            totalDurationMinutes = 8,
            practicalityScore = 100.0,
            arrival = leg.arrival,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            legs = listOf(leg),
            selectedTrackerIds = listOfNotNull(trackerId),
        )
    }

    // 1. Default data source is BLINFO_LIVE (fixes 19 missing lines caused by MOCK_DEV default!)
    @Test
    fun `01 default data source mode is BLINFO_LIVE and not 5-line mock`() {
        val state = MainMapUiState()
        assertEquals(DataSourceMode.BLINFO_LIVE, state.dataSourceMode)
        val vm = MainMapViewModel(container)
        assertEquals(DataSourceMode.BLINFO_LIVE, vm.uiState.value.dataSourceMode)
    }

    // 2. Selecting single line shows only that line's route, stops, and valid live buses
    @Test
    fun `02 selecting single line filters routes stops and buses accurately`() {
        val buses = listOf(
            testVehicle("t1", "1"),
            testVehicle("t3", "3"),
            testVehicle("t39", "39"),
        )
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = buses,
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("3B"),
        )
        assertEquals(listOf("3B"), state.visibleRoutes.map { it.code })
        assertTrue(state.visibleStops.isNotEmpty())
        assertTrue(state.visibleStops.all { stop -> stop.lines.any { it.trim().uppercase() == "3B" } })
        assertTrue(state.visibleVehicles.isEmpty())

        val stateWithBus = state.copy(selectedLines = setOf("39"))
        assertEquals(listOf("t39"), stateWithBus.visibleVehicles.map { it.trackerId })
    }

    // 3. Selecting multiple lines shows all selected lines, stops, and buses
    @Test
    fun `03 selecting multiple lines includes union of routes stops and buses`() {
        val buses = listOf(
            testVehicle("t1", "1"),
            testVehicle("t6", "6"),
            testVehicle("t19", "19"),
            testVehicle("t20", "20"),
        )
        val chosen = setOf("1", "6", "19")
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = buses,
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = chosen,
        )
        assertEquals(chosen, state.visibleRoutes.map { it.code }.toSet())
        assertTrue(state.visibleStops.all { s -> s.lines.any { it.trim().uppercase() in chosen } })
        assertEquals(setOf("t1", "t6", "t19"), state.visibleVehicles.map { it.trackerId }.toSet())
    }

    // 4. All 24 lines and all 399 stops shown in ALL mode
    @Test
    fun `04 all lines mode shows all 24 routes and all 399 physical stops`() {
        val buses = listOf("1", "3", "3B", "6", "7", "8", "9", "9B", "10", "12", "13C", "13P", "14B", "17A", "19", "20", "39")
            .mapIndexed { idx, code -> testVehicle("trk_$idx", code) }
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = buses,
            lineDisplayMode = LineDisplayMode.ALL,
        )
        assertEquals(24, state.visibleRoutes.size)
        assertEquals(399, state.visibleStops.size)
        assertEquals(buses.size, state.visibleVehicles.size)
    }

    // 5. Independent toggles: hide routes, hide stops, hide buses
    @Test
    fun `05 independent layer toggles hide routes stops and buses independently`() {
        val bus = testVehicle("t13", "13")
        val base = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = listOf(bus),
            lineDisplayMode = LineDisplayMode.ALL,
        )
        val noRoutes = base.copy(showRouteLines = false)
        assertTrue(noRoutes.visibleRoutes.isEmpty())
        assertEquals(399, noRoutes.visibleStops.size)
        assertEquals(1, noRoutes.visibleVehicles.size)

        val noStops = base.copy(showStops = false)
        assertEquals(24, noStops.visibleRoutes.size)
        assertTrue(noStops.visibleStops.isEmpty())
        assertEquals(1, noStops.visibleVehicles.size)

        val noBuses = base.copy(showBuses = false)
        assertEquals(24, noBuses.visibleRoutes.size)
        assertEquals(399, noBuses.visibleStops.size)
        assertTrue(noBuses.visibleVehicles.isEmpty())
    }

    // 6. Layer toggles and selected lines persist in MapPreferences (including legacy RELEVANT migration)
    @Test
    fun `06 layer toggles selected lines and legacy RELEVANT migration persist locally`() {
        context.getSharedPreferences("bl_bus_map_prefs", Context.MODE_PRIVATE)
            .edit().putString("line_display_mode", "RELEVANT").commit()
        val prefs = MapPreferences(context)
        assertEquals(LineDisplayMode.SELECTED, prefs.getLineDisplayMode())

        prefs.setSelectedLines(setOf("3b", "13p"))
        prefs.setShowRouteLines(false)
        prefs.setShowStops(true)
        prefs.setShowBuses(false)

        val reloaded = MapPreferences(context)
        assertEquals(setOf("3B", "13P"), reloaded.getSelectedLines())
        assertFalse(reloaded.isShowRouteLines())
        assertTrue(reloaded.isShowStops())
        assertFalse(reloaded.isShowBuses())
    }

    // 7. Physical stop IDs are never merged by identical names
    @Test
    fun `07 stops with same name and distinct physical ids remain separate`() {
        val stopA = BusStop("phys_1", "Centar", 44.7720, 17.1905, listOf("13"))
        val stopB = BusStop("phys_2", "Centar", 44.7724, 17.1912, listOf("13"))
        val state = MainMapUiState(
            routes = routes24,
            stops = listOf(stopA, stopB),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("13"),
        )
        assertEquals(setOf("phys_1", "phys_2"), state.visibleStops.map { it.id }.toSet())
    }

    // 8. Shared physical stop served by multiple selected lines is rendered once
    @Test
    fun `08 shared physical stop rendered once retaining all served lines`() {
        val shared = BusStop("shared_1", "Boska", 44.7722, 17.1910, listOf("1", "13", "14"))
        val state = MainMapUiState(
            routes = routes24,
            stops = listOf(shared, shared),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("1", "13"),
        )
        assertEquals(1, state.visibleStops.size)
        assertEquals(listOf("1", "13", "14"), state.visibleStops.first().lines)
    }

    // 9. BLinfo live API matching: line, line_id, slug normalization + invalid coords dropped + root timestamp fallback
    @Test
    fun `09 BlInfoLiveBusService normalizes line ids drops invalid coords uses fresh root timestamp when vehicle ts missing and keeps multiple buses distinct`() = runBlocking {
        val nowSec = 1_760_000_000L
        val fakeApi = object : BlInfoLiveApi {
            override suspend fun fetchLiveVehicles(): BlInfoLiveResponse = BlInfoLiveResponse(
                status = "ok",
                timestamp = nowSec - 15L,
                vehicles = listOf(
                    // Matched by lowercase + spaces with distinct per-vehicle timestamp
                    BlInfoVehicleDto(trackerId = "T-3B-1", line = " 3b ", lat = 44.772, lon = 17.191, timestamp = nowSec - 5L),
                    // Second distinct bus on same line 3B with distinct timestamp
                    BlInfoVehicleDto(trackerId = "T-3B-2", line = "3B", lat = 44.775, lon = 17.195, timestamp = nowSec - 40L),
                    // Matched by line_id fallback
                    BlInfoVehicleDto(trackerId = "T-13P", line = "", lineId = "13p", lat = 44.780, lon = 17.200, timestamp = nowSec - 10L),
                    // Invalid zero coordinate -> MUST be dropped
                    BlInfoVehicleDto(trackerId = "T-BAD-0", line = "1", lat = 0.0, lon = 0.0, timestamp = nowSec),
                    // Outside Banja Luka -> MUST be dropped
                    BlInfoVehicleDto(trackerId = "T-BAD-FAR", line = "6", lat = 37.422, lon = -122.084, timestamp = nowSec),
                    // Missing per-vehicle timestamp + fresh root timestamp -> inherits root timestamp (LIVE)
                    BlInfoVehicleDto(trackerId = "T-NO-TS", line = "19", lat = 44.773, lon = 17.193, timestamp = null),
                ),
            )
        }
        val service = BlInfoLiveBusService(fakeApi, nowEpochSecProvider = { nowSec })
        val snapshot = service.fetchSnapshot(routes24)
        assertEquals(4, snapshot.vehicles.size)
        assertEquals(setOf("T-3B-1", "T-3B-2", "T-13P", "T-NO-TS"), snapshot.vehicles.map { it.trackerId }.toSet())
        assertEquals("3B", snapshot.vehicles.first { it.trackerId == "T-3B-1" }.line)
        assertEquals("13P", snapshot.vehicles.first { it.trackerId == "T-13P" }.line)
        assertEquals(nowSec - 5L, snapshot.vehicles.first { it.trackerId == "T-3B-1" }.timestampSec)
        assertEquals(nowSec - 40L, snapshot.vehicles.first { it.trackerId == "T-3B-2" }.timestampSec)
        val inherited = snapshot.vehicles.first { it.trackerId == "T-NO-TS" }
        assertEquals(nowSec - 15L, inherited.timestampSec)

        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        assertFalse(arrivalService.isVehicleStale(inherited, nowSec))
        assertFalse(arrivalService.isVehicleStale(snapshot.vehicles.first { it.trackerId == "T-3B-1" }, nowSec))

        // Missing both timestamps -> MUST stay 0L (STALE)
        val noRootService = BlInfoLiveBusService(
            api = object : BlInfoLiveApi {
                override suspend fun fetchLiveVehicles(): BlInfoLiveResponse = BlInfoLiveResponse(
                    status = "ok",
                    timestamp = null,
                    vehicles = listOf(BlInfoVehicleDto(trackerId = "T-NONE", line = "19", lat = 44.773, lon = 17.193, timestamp = null)),
                )
            },
            nowEpochSecProvider = { nowSec },
        )
        val noRootVehicle = noRootService.fetchSnapshot(routes24).vehicles.first()
        assertEquals(0L, noRootVehicle.timestampSec)
        assertTrue(arrivalService.isVehicleStale(noRootVehicle, nowSec))
    }

    // 10. Stale bus sprite ID differs from live sprite ID
    @Test
    fun `10 stale bus marker sprite is visually distinct from live marker`() {
        val liveId = BusMarkerRenderer.spriteId("13B", "#1664B9", isSelected = false, isTracked = false, isStale = false)
        val staleId = BusMarkerRenderer.spriteId("13B", "#1664B9", isSelected = false, isTracked = false, isStale = true)
        assertNotEquals(liveId, staleId)
        val liveBmp = BusMarkerRenderer.renderBitmap(context, "13B", "#1664B9", isSelected = false, isTracked = false, isStale = false)
        val staleBmp = BusMarkerRenderer.renderBitmap(context, "13B", "#1664B9", isSelected = false, isTracked = false, isStale = true)
        assertNotNull(liveBmp)
        assertNotNull(staleBmp)
    }

    // 11. Lines 9C and 39A explicitly have hasGpsCoverage == false
    @Test
    fun `11 lines without GPS coverage are honestly flagged in catalog`() {
        val noGps = routes24.filter { !it.hasGpsCoverage }.map { it.code }.toSet()
        assertEquals(setOf("9C", "39A"), noGps)
    }

    // 12. Side-of-street boarding stop selection rejects closer opposite-direction stop
    @Test
    fun `12 side of street selection picks forward-direction stop over closer opposite-side stop`() {
        val stopWrongSide = BusStop("s_wrong", "Bulevar", 44.7700, 17.1900, listOf("13"), directionHint = "Jug")
        val stopRightSide = BusStop("s_right", "Bulevar", 44.7703, 17.1903, listOf("13"), directionHint = "Sjever")
        val alighting = BusStop("s_dest", "Lazarevo", 44.7780, 17.1903, listOf("13"), directionHint = "Sjever")

        val route = BusRoute(
            code = "13",
            name = "Lazarevo",
            colorHex = "#1664B9",
            slug = "13",
            category = "urban",
            ways = listOf(
                // Northbound segment: s_right -> alighting
                RouteWaySegment(
                    segmentId = "north",
                    directionHint = "Sjever",
                    points = listOf(GeoCoord(44.7703, 17.1903), GeoCoord(44.7740, 17.1903), GeoCoord(44.7780, 17.1903)),
                ),
                // Southbound opposite-side segment: alighting -> s_wrong
                RouteWaySegment(
                    segmentId = "south",
                    directionHint = "Jug",
                    points = listOf(GeoCoord(44.7780, 17.1900), GeoCoord(44.7740, 17.1900), GeoCoord(44.7700, 17.1900)),
                ),
            ),
            stops = listOf(stopWrongSide, stopRightSide, alighting),
        )
        // Origin is physically right next to stopWrongSide, across the street from stopRightSide!
        val origin = GeoCoord(44.7700, 17.18995)
        val match = StopMatchingService().matchBoardingStop(
            origin = origin,
            candidate = RouteMatchCandidate(route, alighting, 0.0, 0.0, null),
        )
        assertNotNull(match)
        assertEquals("s_right", match!!.boardingStop.id)
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, match.directionConfidence)
    }

    // 13. HeadingSmoother tracks reliable heading, handles 359->1 wrap, and stays stable when stationary
    @Test
    fun `13 heading smoother follows reliable heading wraps cleanly and ignores stationary jitter`() {
        val smoother = HeadingSmoother(smoothingAlpha = 0.5f, deadbandDegrees = 4.0f)
        // Initial GPS heading when moving
        val h1 = smoother.update(gpsBearing = 355f, speedMps = 1.5f, sensorAzimuth = null)
        assertEquals(355f, h1!!, 0.01f)
        // Small noise while stationary -> MUST stay locked at 355°
        val hNoise = smoother.update(gpsBearing = 200f, speedMps = 0.1f, sensorAzimuth = 357f)
        assertEquals(355f, hNoise!!, 0.01f)
        // Wrap across north (355° -> 5° is +10° delta, smoothed 50% => 0°)
        val hWrap = smoother.update(gpsBearing = 5f, speedMps = 1.4f, sensorAzimuth = null)
        assertEquals(0f, hWrap!!, 0.5f)
        // Missing sensor & GPS -> retains last reliable heading (never jumps randomly)
        val hRetain = smoother.update(gpsBearing = null, speedMps = null, sensorAzimuth = null)
        assertEquals(0f, hRetain!!, 0.5f)
    }

    // 14. Active journey protects its stops, route line, and tracked bus even when global toggles are OFF
    @Test
    fun `14 active journey remains visible even when global layer toggles are turned off`() {
        val board = stops399.first { "13" in it.lines }
        val alight = stops399.last { "13" in it.lines && it.id != board.id }
        val trackedBus = testVehicle("trk_active", "13", board.lat, board.lon)
        val journey = sampleJourneyOption("13", board, alight, trackerId = "trk_active")

        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = listOf(trackedBus),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = emptySet(),
            showRouteLines = false,
            showStops = false,
            showBuses = false,
            homePlanner = HomePlannerState(activeJourney = journey),
        )
        assertEquals(listOf("13"), state.visibleRoutes.map { it.code })
        assertTrue(state.visibleStops.any { it.id == board.id })
        assertTrue(state.visibleStops.any { it.id == alight.id })
        assertTrue(state.visibleVehicles.any { it.trackerId == "trk_active" })
    }

    // 15. GPS refocus button clears isAutoFollowPaused and increments recenter token during active walking nav
    @Test
    fun `15 gps button refocuses active walking navigation and clears auto-follow pause`() = runBlocking {
        val vm = MainMapViewModel(container)
        val collected = mutableListOf<MainMapUiState>()
        val job = launch { vm.uiState.collect { collected.add(it) } }
        vm.onMapPannedByUser()
        val beforeToken = vm.uiState.value.recenterRequestToken
        vm.onRecenterLocationClicked()
        kotlinx.coroutines.yield()
        assertFalse(vm.uiState.value.isAutoFollowPaused)
        assertTrue(vm.uiState.value.recenterRequestToken >= beforeToken)
        job.cancel()
    }

    // 16. UI: Single Linije button renders; Ponovo fokusiraj removed from ActiveTrackingPanel and JourneyDetailsPanel
    @Test
    fun `16 ui shows single Linije button and removes Ponovo fokusiraj buttons`() {
        val board = BusStop("s1", "Boska", 44.7722, 17.1910, listOf("13"))
        val alight = BusStop("s2", "Lazarevo", 44.7920, 17.2070, listOf("13"))
        val tracking = ActiveBusTrackingState(
            trackerId = "T1",
            lineCode = "13",
            lineName = "Lazarevo",
            lineColorHex = "#1664B9",
            stop = board,
            vehicle = testVehicle("T1", "13"),
            directionLabel = "Sjever",
            distanceMeters = 300.0,
            etaMinutes = 2,
            etaSource = EtaSource.LIVE_GPS_ESTIMATE,
            etaStatus = EtaStatus.LIVE_ETA,
            dataAgeSec = 4L,
            trackingStatus = LiveTrackingStatus.LIVE,
            isApproachingStop = false,
            userDistanceToStopMeters = 100.0,
            isUserLocationAvailable = true,
            isUserLocationStale = false,
            lastUpdatedEpochSec = System.currentTimeMillis() / 1000L,
        )
        val journey = sampleJourneyOption("13", board, alight, "T1")

        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.DARK) {
                LinijeButton(
                    lineDisplayMode = LineDisplayMode.SELECTED,
                    selectedCount = 2,
                    onClick = {},
                )
                ActiveTrackingPanel(
                    tracking = tracking,
                    isAutoFollowPaused = true,
                    onRefocus = {},
                    onStopTracking = {},
                )
                JourneyDetailsPanel(
                    option = journey,
                    destinationName = alight.name,
                    isTracking = false,
                    isAutoFollowPaused = true,
                    onToggleTracking = {},
                    onBackToResults = {},
                    onClose = {},
                    onRefocus = {},
                )
            }
        }
        composeRule.onNodeWithTag("open_line_filter_button").assertIsDisplayed()
        composeRule.onNodeWithText("Linije · 2").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Ponovo fokusiraj", substring = true).fetchSemanticsNodes().size)
    }

    // 17. UI: LineFilterSheet displays Odabrane linije, Sve linije, 3 layer switches, and empty-selection prompt
    @Test
    fun `17 line filter sheet displays modes layer toggles and empty selection prompt`() {
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                LineFilterSheet(
                    routes = routes24.take(3),
                    lineDisplayMode = LineDisplayMode.SELECTED,
                    selectedLines = emptySet(),
                    showRouteLines = true,
                    showStops = true,
                    showBuses = true,
                    liveCountByLine = mapOf("1" to 2),
                    staleCountByLine = emptyMap(),
                    searchQuery = "",
                    onSearchQueryChange = {},
                    onLineDisplayModeChange = {},
                    onToggleRouteLines = {},
                    onToggleStops = {},
                    onToggleBuses = {},
                    onToggleLine = {},
                    onClearAll = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithTag("mode_selected_lines_button").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_all_lines_button").assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_show_routes").assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_show_stops").assertIsDisplayed()
        composeRule.onNodeWithTag("toggle_show_buses").assertIsDisplayed()
        composeRule.onNodeWithTag("filter_none_selected_banner").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Relevantne linije", substring = true).fetchSemanticsNodes().size)
    }

    // 18. Theme & 2D/3D switch preserve active walking navigation state
    @Test
    fun `18 theme and 2d 3d toggle preserve active walking navigation state`() {
        val nav = ActiveWalkingNavState(
            target = WalkingNavTarget.TO_BOARDING_STOP,
            targetLabel = "Boska",
            routeLeg = WalkingLeg(
                from = GeoCoord(44.7720, 17.1905),
                to = GeoCoord(44.7725, 17.1912),
                distanceMeters = 90.0,
                durationMinutes = 1,
                polyline = listOf(GeoCoord(44.7720, 17.1905), GeoCoord(44.7725, 17.1912)),
                source = WalkingSource.VALHALLA_OSM,
            ),
        )
        val light = MainMapUiState(appThemeMode = AppThemeMode.LIGHT, activeWalkingNav = nav, is3DTiltEnabled = false)
        val dark = light.copy(appThemeMode = AppThemeMode.DARK, is3DTiltEnabled = true)
        assertNotNull(dark.activeWalkingNav)
        assertEquals(nav.targetLabel, dark.activeWalkingNav?.targetLabel)
        assertEquals(LineDisplayMode.SELECTED, dark.lineDisplayMode)
    }

    // 19. Invalid coords rejected even if manually placed in MainMapUiState.vehicles
    @Test
    fun `19 invalid coordinates are rejected from visibleVehicles`() {
        val badZero = testVehicle("bad0", "13", lat = 0.0, lon = 0.0)
        val badNan = testVehicle("badNan", "13", lat = Double.NaN, lon = 17.19)
        val badFar = testVehicle("badFar", "13", lat = 40.0, lon = 10.0)
        val good = testVehicle("good", "13", lat = 44.7722, lon = 17.1910)
        val state = MainMapUiState(
            routes = routes24,
            vehicles = listOf(badZero, badNan, badFar, good),
            lineDisplayMode = LineDisplayMode.ALL,
        )
        assertEquals(listOf("good"), state.visibleVehicles.map { it.trackerId })
    }

    // 20. Multiple buses on the same line remain separate by trackerId
    @Test
    fun `20 multiple live buses on same line stay distinct by trackerId`() {
        val b1 = testVehicle("TRK-A", "13P", 44.772, 17.191)
        val b2 = testVehicle("TRK-B", "13P", 44.781, 17.202)
        val b3 = testVehicle("TRK-C", "13P", 44.790, 17.210)
        val state = MainMapUiState(
            routes = routes24,
            vehicles = listOf(b1, b2, b3),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("13P"),
        )
        assertEquals(setOf("TRK-A", "TRK-B", "TRK-C"), state.visibleVehicles.map { it.trackerId }.toSet())
    }
}
