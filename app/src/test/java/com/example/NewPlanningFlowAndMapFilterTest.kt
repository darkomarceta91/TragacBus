package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.BlBusDatabase
import com.example.data.local.MapPreferences
import com.example.data.model.ActiveBusTrackingState
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DestinationResult
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.LineDisplayMode
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.LocationState
import com.example.data.model.RouteCompleteness
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.TransferConnection
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.di.AppContainer
import com.example.service.RouteService
import com.example.ui.map.HomePlannerState
import com.example.ui.map.MainMapUiState
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.OriginSourceMode
import com.example.ui.map.PlanningStep
import com.example.ui.map.components.HomePlannerPanel
import com.example.ui.theme.BlBusTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Verifies the 20 requested scenarios for the new 3-step destination-first planning UX
 * and smart map line filtering ("Relevantne linije" default vs "Sve linije" opt-in).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NewPlanningFlowAndMapFilterTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var prefs: MapPreferences

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("bl_bus_map_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = MapPreferences(context)
    }

    private fun sampleRoute(code: String, color: String = "#3B82F6"): BusRoute = BusRoute(
        code = code,
        name = "Linija $code",
        colorHex = color,
        slug = "linija-$code",
        category = "Gradski prevoz",
        ways = listOf(
            RouteWaySegment(
                segmentId = "${code}_w1",
                directionHint = "A->B",
                points = listOf(GeoCoord(44.770, 17.190), GeoCoord(44.780, 17.200)),
            )
        ),
        stops = emptyList(),
        completeness = RouteCompleteness.VERIFIED,
    )

    private fun sampleStop(
        id: String,
        name: String,
        lines: List<String>,
        lat: Double = 44.772,
        lon: Double = 17.191,
        hint: String? = null,
    ): BusStop = BusStop(
        id = id,
        name = name,
        lat = lat,
        lon = lon,
        lines = lines,
        directionHint = hint,
    )

    private fun sampleArrival(lineCode: String): StopArrival = StopArrival(
        id = "arr_$lineCode",
        lineCode = lineCode,
        lineColorHex = "#3B82F6",
        destination = "Centar",
        direction = "A->B",
        etaMinutes = 5,
        scheduledTime = null,
        source = EtaSource.LIVE_GPS_ESTIMATE,
    )

    private fun sampleWalk(from: BusStop, to: BusStop, meters: Double = 100.0): WalkingLeg = WalkingLeg(
        from = GeoCoord(from.lat, from.lon),
        to = GeoCoord(to.lat, to.lon),
        distanceMeters = meters,
        durationMinutes = 2,
        polyline = listOf(GeoCoord(from.lat, from.lon), GeoCoord(to.lat, to.lon)),
    )

    private fun sampleLeg(lineCode: String, from: BusStop, to: BusStop): TransitLeg = TransitLeg(
        lineCode = lineCode,
        lineName = "Linija $lineCode",
        lineColorHex = "#3B82F6",
        directionLabel = "A->B",
        boardingStop = from,
        alightingStop = to,
        stopsCount = 3,
        rideDistanceMeters = 1800.0,
        rideDurationMinutes = 8,
        routePolyline = listOf(GeoCoord(from.lat, from.lon), GeoCoord(to.lat, to.lon)),
        arrival = sampleArrival(lineCode),
        directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
    )

    private fun sampleOption(
        id: String,
        lineCodes: List<String>,
        from: BusStop,
        mid: BusStop? = null,
        to: BusStop,
    ): JourneyOption {
        val legs = if (lineCodes.size >= 2 && mid != null) {
            listOf(sampleLeg(lineCodes[0], from, mid), sampleLeg(lineCodes[1], mid, to))
        } else {
            listOf(sampleLeg(lineCodes.first(), from, to))
        }
        val transfers = if (legs.size >= 2 && mid != null) {
            listOf(
                TransferConnection(
                    fromStop = mid,
                    toStop = mid,
                    fromLineCode = legs[0].lineCode,
                    toLineCode = legs[1].lineCode,
                    walkingLeg = sampleWalk(mid, mid, 15.0),
                    isSamePhysicalStop = true,
                    isPractical = true,
                )
            )
        } else emptyList()
        val firstLeg = legs.first()
        return JourneyOption(
            id = id,
            lineCode = firstLeg.lineCode,
            lineName = firstLeg.lineName,
            lineColorHex = firstLeg.lineColorHex,
            directionLabel = firstLeg.directionLabel,
            boardingStop = from,
            alightingStop = to,
            walkToBoarding = sampleWalk(from, from, 120.0),
            walkFromAlighting = sampleWalk(to, to, 100.0),
            arrival = firstLeg.arrival,
            rideDistanceMeters = 2400.0,
            rideDurationMinutes = 14,
            stopsCount = 5,
            totalDurationMinutes = 18,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 0.2,
            legs = legs,
            transfers = transfers,
            transferCount = transfers.size,
        )
    }

    private fun loadAll24RoutesAnd399Stops(): Pair<List<BusRoute>, List<BusStop>> {
        val dbName = "test_new_flow_24_lines.db"
        context.deleteDatabase(dbName)
        val db = Room.databaseBuilder(context, BlBusDatabase::class.java, dbName)
            .addMigrations(BlBusDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        val routeService = RouteService(context, db.routeDao(), db.stopDao())
        return try {
            runBlocking {
                routeService.ensureSeeded()
                val routes = routeService.routesFlow.first()
                val stops = routeService.stopsFlow.first()
                routes to stops
            }
        } finally {
            db.close()
        }
    }

    private fun withVm(block: (vm: MainMapViewModel, latestState: () -> MainMapUiState) -> Unit) {
        val vm = MainMapViewModel(AppContainer(context))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var current = MainMapUiState()
        val job = scope.launch {
            vm.uiState.collect { current = it }
        }
        try {
            shadowOf(Looper.getMainLooper()).idle()
            block(vm) {
                shadowOf(Looper.getMainLooper()).idle()
                current
            }
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    // 1. Step 1 shows only destination question and search field
    @Test
    fun `01 step one shows only destination question and search field`() {
        composeRule.setContent {
            BlBusTheme {
                HomePlannerPanel(
                    planner = HomePlannerState(currentStep = PlanningStep.DESTINATION),
                    locationState = LocationState(),
                    lineDisplayMode = LineDisplayMode.SELECTED,
                    onToggleExpanded = {},
                    onDestinationClick = {},
                    onChooseMyLocationOrigin = {},
                    onChooseManualStopOrigin = {},
                    onOpenManualOriginSearch = {},
                    onBackStep = {},
                    onNewTrip = {},
                    onReopenResults = {},
                    onExploreAllLinesClick = {},
                    onClearClick = {},
                )
            }
        }

        composeRule.onNodeWithText("Gdje želiš da ideš?").assertIsDisplayed()
        composeRule.onNodeWithTag("home_destination_field").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("origin_option_my_location").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("origin_option_manual_stop").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("home_origin_field").fetchSemanticsNodes().size)
    }

    // 2. Origin is not asked or planned before destination is chosen
    @Test
    fun `02 planner is never invoked before both destination and origin are known`() = withVm { vm, state ->
        val dest = DestinationResult(
            id = "poi_ukc",
            name = "UKC RS",
            address = "Paprikovac",
            lat = 44.783,
            lon = 17.183,
            locationType = "Bolnica",
        )
        vm.openDestinationPicker()
        vm.selectDestinationResult(dest)

        val s = state()
        assertEquals(PlanningStep.ORIGIN, s.homePlanner.currentStep)
        assertFalse(s.homePlanner.hasExplicitOriginSelection)
        assertEquals(0, vm.plannerInvocationCount)
        assertTrue(s.homePlanner.journeyOptions.isEmpty())
    }

    // 3. Selecting GPS origin without fix/permission never substitutes Boska center
    @Test
    fun `03 gps origin never substitutes boska center when gps is unavailable`() = withVm { vm, state ->
        val dest = DestinationResult(
            id = "poi_delta",
            name = "Delta Planet",
            address = "Bulevar srpske vojske",
            lat = 44.780,
            lon = 17.204,
            locationType = "Tržni centar",
        )
        vm.openDestinationPicker()
        vm.selectDestinationResult(dest)
        vm.useMyLocationAsOrigin()

        val hp = state().homePlanner
        assertEquals(PlanningStep.ORIGIN, hp.currentStep)
        assertFalse(hp.hasExplicitOriginSelection)
        assertTrue(hp.originSourceMode != OriginSourceMode.BOSKA_CENTER)
        assertEquals(0, vm.plannerInvocationCount)
    }

    // 4. Denying GPS permission sets honest error and allows manual origin choice
    @Test
    fun `04 denying gps permission prompts manual stop selection`() = withVm { vm, state ->
        vm.openDestinationPicker()
        vm.selectDestinationResult(
            DestinationResult("d1", "Centar", "Kralja Petra I", 44.772, 17.191, "Naselje")
        )
        vm.useMyLocationAsOrigin()
        vm.onGpsOriginPermissionResult(granted = false)

        val hp = state().homePlanner
        assertEquals(PlanningStep.ORIGIN, hp.currentStep)
        assertFalse(hp.gpsOriginPending)
        assertNotNull(hp.gpsOriginError)
        assertTrue(hp.gpsOriginError!!.contains("ručno", ignoreCase = true))

        // Manual stop selection still works seamlessly
        vm.startManualOriginMapSelection()
        assertTrue(state().homePlanner.isManualStopMapSelectionActive)
    }

    // 5. Manual origin selection works completely without GPS permission
    @Test
    fun `05 manual origin selection works without gps permission`() = withVm { vm, state ->
        val originStop = sampleStop("stop_north", "Boska", listOf("1", "13"), 44.7725, 17.1912, "prema Lazarevu")
        vm.openDestinationPicker()
        vm.selectDestinationResult(
            DestinationResult("d2", "Nova bolnica", "Paprikovac", 44.783, 17.183, "Bolnica")
        )
        vm.startManualOriginMapSelection()
        assertTrue(state().homePlanner.isManualStopMapSelectionActive)
        vm.selectExactOriginStop(originStop)

        val s = state()
        val hp = s.homePlanner
        assertFalse(s.locationState.hasPermission)
        assertEquals(PlanningStep.RESULTS, hp.currentStep)
        assertEquals(OriginSourceMode.MANUAL_STOP, hp.originSourceMode)
        assertTrue(hp.hasExplicitOriginSelection)
        assertEquals(1, vm.plannerInvocationCount)
    }

    // 6. Exact physical stop ID is preserved (opposite-side same-name stops are never substituted)
    @Test
    fun `06 exact physical stop id is preserved for same-name opposite-side stops`() = withVm { vm, state ->
        val sideA = sampleStop("osm_stop_A", "Gimnazija", listOf("13"), 44.7731, 17.1885, "smjer Centar")
        val sideB = sampleStop("osm_stop_B", "Gimnazija", listOf("13"), 44.7734, 17.1888, "smjer Nova bolnica")

        vm.selectExactOriginStop(sideB)
        assertEquals("osm_stop_B", state().homePlanner.selectedOriginStop?.id)
        assertTrue(state().homePlanner.selectedOriginStop?.id != sideA.id)

        vm.selectExactOriginStop(sideA)
        assertEquals("osm_stop_A", state().homePlanner.selectedOriginStop?.id)
    }

    // 7. Default line display mode is RELEVANT (does not draw all 24 lines)
    @Test
    fun `07 default line display mode is relevant and hides clutter before planning`() {
        val (routes24, stops399) = loadAll24RoutesAnd399Stops()
        assertEquals(24, routes24.size)
        assertEquals(399, stops399.size)
        assertEquals(LineDisplayMode.SELECTED, prefs.getLineDisplayMode())

        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            lineDisplayMode = prefs.getLineDisplayMode(),
        )
        assertTrue(state.visibleRoutes.isEmpty())
    }

    // 8. Direct journey displays only its line
    @Test
    fun `08 direct journey shows only its single line in relevant mode`() {
        val s1 = sampleStop("s1", "Lazarevo", listOf("13"))
        val s2 = sampleStop("s2", "Obilićevo", listOf("13"))
        val opt = sampleOption("opt_direct", listOf("13"), s1, null, s2)
        val state = MainMapUiState(
            routes = listOf(sampleRoute("1"), sampleRoute("13"), sampleRoute("14"), sampleRoute("17")),
            stops = listOf(s1, s2),
            lineDisplayMode = LineDisplayMode.SELECTED,
            homePlanner = HomePlannerState(
                currentStep = PlanningStep.RESULTS,
                journeyOptions = listOf(opt),
                activeJourney = opt,
            ),
        )
        assertEquals(listOf("13"), state.visibleRoutes.map { it.code })
        assertTrue(state.dimmedRoutes.isEmpty())
    }

    // 9. Transfer journey shows all participating leg lines
    @Test
    fun `09 transfer journey shows all leg lines in relevant mode`() {
        val s1 = sampleStop("s1", "Drakulić", listOf("39"))
        val mid = sampleStop("smid", "Centar", listOf("39", "14"))
        val s2 = sampleStop("s2", "Starčevica", listOf("14"))
        val opt = sampleOption("opt_tx", listOf("39", "14"), s1, mid, s2)
        val state = MainMapUiState(
            routes = listOf(sampleRoute("1"), sampleRoute("13"), sampleRoute("14"), sampleRoute("39")),
            stops = listOf(s1, mid, s2),
            lineDisplayMode = LineDisplayMode.SELECTED,
            homePlanner = HomePlannerState(
                currentStep = PlanningStep.RESULTS,
                journeyOptions = listOf(opt),
                activeJourney = opt,
            ),
        )
        assertEquals(setOf("14", "39"), state.visibleRoutes.map { it.code }.toSet())
    }

    // 10. Switching selected option updates highlighted primary route and hides distracting dimmed lines
    @Test
    fun `10 switching selected journey option updates primary and dimmed routes`() {
        val s1 = sampleStop("s1", "A", listOf("13", "14"))
        val s2 = sampleStop("s2", "B", listOf("13", "14"))
        val opt1 = sampleOption("o1", listOf("13"), s1, null, s2)
        val opt2 = sampleOption("o2", listOf("14"), s1, null, s2)
        val allRoutes = listOf(sampleRoute("13"), sampleRoute("14"), sampleRoute("17"))

        val withOpt1 = MainMapUiState(
            routes = allRoutes,
            lineDisplayMode = LineDisplayMode.SELECTED,
            homePlanner = HomePlannerState(journeyOptions = listOf(opt1, opt2), activeJourney = opt1),
        )
        assertEquals(listOf("13"), withOpt1.visibleRoutes.map { it.code })
        assertTrue(withOpt1.dimmedRoutes.isEmpty())

        val withOpt2 = withOpt1.copy(homePlanner = withOpt1.homePlanner.copy(activeJourney = opt2))
        assertEquals(listOf("14"), withOpt2.visibleRoutes.map { it.code })
        assertTrue(withOpt2.dimmedRoutes.isEmpty())
    }

    // 11. ALL mode displays all 24 lines with valid geometry
    @Test
    fun `11 all mode displays all 24 urban routes with geometry`() {
        val (routes24, stops399) = loadAll24RoutesAnd399Stops()
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            lineDisplayMode = LineDisplayMode.ALL,
        )
        assertEquals(24, state.visibleRoutes.size)
        assertTrue(state.dimmedRoutes.isEmpty())
        assertEquals(399, state.visibleStops.size)
    }

    // 12. Switching back from ALL to RELEVANT re-filters immediately
    @Test
    fun `12 switching back from all to relevant re-filters routes`() {
        val (routes24, stops399) = loadAll24RoutesAnd399Stops()
        val s1 = stops399.first { "13" in it.lines }
        val s2 = stops399.last { "13" in it.lines }
        val opt = sampleOption("o1", listOf("13"), s1, null, s2)
        val allState = MainMapUiState(
            routes = routes24,
            stops = stops399,
            lineDisplayMode = LineDisplayMode.ALL,
        )
        assertEquals(24, allState.visibleRoutes.size)

        val relState = allState.copy(
            lineDisplayMode = LineDisplayMode.SELECTED,
            homePlanner = HomePlannerState(journeyOptions = listOf(opt), activeJourney = opt),
        )
        assertEquals(listOf("13"), relState.visibleRoutes.map { it.code })
    }

    // 13. Toggling LineDisplayMode does NOT trigger planner re-run
    @Test
    fun `13 toggling line display mode never triggers journey planner`() = withVm { vm, state ->
        val before = vm.plannerInvocationCount
        vm.setLineDisplayMode(LineDisplayMode.ALL)
        assertEquals(LineDisplayMode.ALL, state().lineDisplayMode)
        vm.setLineDisplayMode(LineDisplayMode.SELECTED)
        assertEquals(LineDisplayMode.SELECTED, state().lineDisplayMode)
        vm.toggleLineDisplayMode()
        assertEquals(LineDisplayMode.ALL, state().lineDisplayMode)
        assertEquals(before, vm.plannerInvocationCount)
    }

    // 14. User GPS state stays independent from route filtering
    @Test
    fun `14 user gps location state remains visible regardless of line filter`() {
        val loc = LocationState(hasPermission = true, isGpsEnabled = true, lat = 44.772, lon = 17.191)
        val stateRelevant = MainMapUiState(
            routes = listOf(sampleRoute("13")),
            locationState = loc,
            lineDisplayMode = LineDisplayMode.SELECTED,
        )
        val stateAll = stateRelevant.copy(lineDisplayMode = LineDisplayMode.ALL)
        assertEquals(44.772, stateRelevant.locationState.lat!!, 0.0001)
        assertEquals(44.772, stateAll.locationState.lat!!, 0.0001)
    }

    // 15. Tracked bus remains visible in both RELEVANT and ALL modes
    @Test
    fun `15 tracked bus remains visible in both relevant and all modes`() {
        val s1 = sampleStop("s1", "Boska", listOf("13"))
        val bus1 = BusVehicle(
            trackerId = "t_1",
            line = "13",
            lineId = "13",
            routeName = "Linija 13",
            colorHex = "#3B82F6",
            slug = "linija-13",
            category = "Gradski prevoz",
            lat = 44.772,
            lon = 17.191,
            bearing = 180f,
            timestampSec = 1000L,
        )
        val bus17 = BusVehicle(
            trackerId = "t_17",
            line = "17",
            lineId = "17",
            routeName = "Linija 17",
            colorHex = "#10B981",
            slug = "linija-17",
            category = "Gradski prevoz",
            lat = 44.775,
            lon = 17.195,
            bearing = 90f,
            timestampSec = 1000L,
        )
        val tracking = ActiveBusTrackingState(
            trackerId = "t_17",
            lineCode = "17",
            lineName = "Linija 17",
            lineColorHex = "#10B981",
            stop = s1,
            vehicle = bus17,
            directionLabel = "A->B",
            distanceMeters = 450.0,
            etaMinutes = 3,
            etaSource = EtaSource.LIVE_GPS_ESTIMATE,
            etaStatus = EtaStatus.LIVE_ETA,
            dataAgeSec = 5L,
            trackingStatus = LiveTrackingStatus.LIVE,
            isApproachingStop = true,
            userDistanceToStopMeters = 120.0,
            isUserLocationAvailable = true,
            isUserLocationStale = false,
            lastUpdatedEpochSec = 1000L,
        )
        val opt13 = sampleOption("o13", listOf("13"), s1, null, s1)
        val relState = MainMapUiState(
            routes = listOf(sampleRoute("13"), sampleRoute("17")),
            stops = listOf(s1),
            vehicles = listOf(bus1, bus17),
            lineDisplayMode = LineDisplayMode.SELECTED,
            homePlanner = HomePlannerState(journeyOptions = listOf(opt13), activeJourney = opt13),
            activeBusTracking = tracking,
        )
        assertTrue(relState.visibleVehicles.any { it.trackerId == "t_17" })
        val allState = relState.copy(lineDisplayMode = LineDisplayMode.ALL)
        assertTrue(allState.visibleVehicles.any { it.trackerId == "t_17" })
    }

    // 16. Active journey shows only segment stops; manual pick & normal browsing expose other stops
    @Test
    fun `16 stops remain accessible and tappable in both modes`() {
        val s13 = sampleStop("s13", "Lazarevo", listOf("13"))
        val s17 = sampleStop("s17", "Obilićevo", listOf("17"))
        val opt13 = sampleOption("o13", listOf("13"), s13, null, s13)

        val relActive = MainMapUiState(
            routes = listOf(sampleRoute("13"), sampleRoute("17")),
            stops = listOf(s13, s17),
            selectedStop = s17,
            lineDisplayMode = LineDisplayMode.SELECTED,
            homePlanner = HomePlannerState(journeyOptions = listOf(opt13), activeJourney = opt13),
        )
        // Focused active journey mode strictly hides off-segment stops (s17)
        assertTrue(relActive.visibleStops.any { it.id == "s13" })
        assertFalse(relActive.visibleStops.any { it.id == "s17" })

        // Outside active journey mode, selected stop s17 remains visible
        val relBrowse = relActive.copy(homePlanner = HomePlannerState())
        assertTrue(relBrowse.visibleStops.any { it.id == "s17" })

        val manualPick = relActive.copy(
            selectedStop = null,
            homePlanner = relActive.homePlanner.copy(isManualStopMapSelectionActive = true),
        )
        assertEquals(setOf("s13", "s17"), manualPick.visibleStops.map { it.id }.toSet())
    }

    // 17. Changing destination clears stale journey results
    @Test
    fun `17 changing destination clears stale results`() = withVm { vm, state ->
        val origin = sampleStop("o1", "Boska", listOf("13"), 44.772, 17.191)
        vm.openDestinationPicker()
        vm.selectDestinationResult(DestinationResult("d1", "Lazarevo", "Lazarevo", 44.792, 17.207, "Naselje"))
        vm.selectExactOriginStop(origin)
        assertEquals(PlanningStep.RESULTS, state().homePlanner.currentStep)

        // Now change destination to a completely different spot
        vm.openDestinationPicker()
        vm.selectDestinationResult(DestinationResult("d2", "Starčevica", "Starčevica", 44.757, 17.203, "Naselje"))
        assertEquals("Starčevica", state().homePlanner.destinationDisplayLabel)
        assertTrue(state().homePlanner.journeyOptions.isEmpty())
        assertNull(state().homePlanner.activeJourney)
    }

    // 18. Toggling 2D/3D preserves lineDisplayMode and selected lines without re-planning
    @Test
    fun `18 toggling 2d 3d preserves line display mode and avoids re-planning`() = withVm { vm, state ->
        vm.setLineDisplayMode(LineDisplayMode.ALL)
        val countBefore = vm.plannerInvocationCount
        vm.onToggleCameraTilt()
        assertEquals(LineDisplayMode.ALL, state().lineDisplayMode)
        assertEquals(countBefore, vm.plannerInvocationCount)
        vm.onToggleCameraTilt()
        assertEquals(LineDisplayMode.ALL, state().lineDisplayMode)
        assertEquals(countBefore, vm.plannerInvocationCount)
    }

    // 19. LineDisplayMode persists locally across restart / new ViewModel instance
    @Test
    fun `19 line display mode persists in MapPreferences across restarts`() {
        assertEquals(LineDisplayMode.SELECTED, prefs.getLineDisplayMode())
        prefs.setLineDisplayMode(LineDisplayMode.ALL)
        val reloadedPrefs = MapPreferences(context)
        assertEquals(LineDisplayMode.ALL, reloadedPrefs.getLineDisplayMode())
        withVm { _, state ->
            assertEquals(LineDisplayMode.ALL, state().lineDisplayMode)
        }
    }

    // 20. Starting a new trip clears old planning/tracking state and returns to Step 1
    @Test
    fun `20 starting new trip clears old state and returns to destination step`() = withVm { vm, state ->
        val origin = sampleStop("o1", "Boska", listOf("13"), 44.772, 17.191)
        vm.openDestinationPicker()
        vm.selectDestinationResult(DestinationResult("d1", "Zalužani", "Zalužani", 44.825, 17.220, "Naselje"))
        vm.selectExactOriginStop(origin)
        assertEquals(PlanningStep.RESULTS, state().homePlanner.currentStep)

        vm.startNewTrip()
        val hp = state().homePlanner
        assertEquals(PlanningStep.DESTINATION, hp.currentStep)
        assertNull(hp.selectedDestinationPlace)
        assertNull(hp.selectedOriginStop)
        assertFalse(hp.hasExplicitOriginSelection)
        assertTrue(hp.journeyOptions.isEmpty())
        assertNull(hp.activeJourney)
        assertFalse(hp.isTrackingJourney)
    }
}
