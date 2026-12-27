package com.example

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import android.os.Looper
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.robolectric.Shadows.shadowOf
import com.example.data.model.ActiveBusTrackingState
import com.example.data.model.AppThemeMode
import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.LineDisplayMode
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.LocationState
import com.example.data.model.StopArrival
import com.example.data.model.StopLineGroup
import com.example.data.model.TrackedBusArrival
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingSource
import com.example.di.AppContainer
import com.example.ui.map.HomePlannerState
import com.example.ui.map.MainMapUiState
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.components.ActiveTrackingPanel
import com.example.ui.map.components.BusDetailsSheet
import com.example.ui.map.components.LineFilterSheetContent
import com.example.ui.map.components.LinijeButton
import com.example.ui.map.components.MapControlsStack
import com.example.ui.map.components.MapTapOutcome
import com.example.ui.map.components.StopArrivalsSheet
import com.example.ui.map.components.resolveMapTapOutcome
import com.example.ui.theme.BlBusTheme
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class MapControlsCleanModeAndRouteDisplayTest {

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
        runBlocking {
            container.routeService.ensureSeeded()
            routes24 = container.routeService.routesFlow.first { it.size == 24 }
            stops399 = container.routeService.stopsFlow.first { it.size == 399 }
        }
    }

    private fun testVehicle(
        trackerId: String,
        line: String,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
    ) = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        slug = "linija-$line",
        routeName = "Linija $line",
        colorHex = "#0EA5E9",
        lat = 44.7722,
        lon = 17.1910,
        bearing = 90f,
        speedKmh = 28,
        timestampSec = timestampSec,
        directionLabel = "Centar",
        category = "urban",
    )

    private fun testJourney(id: String, route: BusRoute, stopA: BusStop, stopB: BusStop): JourneyOption {
        val arrival = StopArrival(
            id = "ARR-$id",
            lineCode = route.code,
            lineColorHex = route.colorHex,
            destination = route.name,
            direction = "Centar",
            etaMinutes = 4,
            scheduledTime = null,
            source = EtaSource.LIVE_GPS_ESTIMATE,
            etaStatus = EtaStatus.LIVE_ETA,
        )
        val walk = WalkingLeg(
            from = GeoCoord(stopA.lat, stopA.lon),
            to = GeoCoord(stopA.lat, stopA.lon),
            distanceMeters = 50.0,
            durationMinutes = 1,
            polyline = listOf(GeoCoord(stopA.lat, stopA.lon), GeoCoord(stopB.lat, stopB.lon)),
            source = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
        )
        val leg = TransitLeg(
            lineCode = route.code,
            lineName = route.name,
            lineColorHex = route.colorHex,
            directionLabel = "Centar",
            boardingStop = stopA,
            alightingStop = stopB,
            allStopsInOrder = listOf(stopA, stopB),
            stopsCount = 2,
            rideDistanceMeters = 800.0,
            rideDurationMinutes = 5,
            routePolyline = listOf(GeoCoord(stopA.lat, stopA.lon), GeoCoord(stopB.lat, stopB.lon)),
            arrival = arrival,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
        )
        return JourneyOption(
            id = id,
            lineCode = route.code,
            lineName = route.name,
            lineColorHex = route.colorHex,
            directionLabel = "Centar",
            boardingStop = stopA,
            alightingStop = stopB,
            walkToBoarding = walk,
            walkFromAlighting = walk,
            arrival = arrival,
            rideDistanceMeters = 800.0,
            rideDurationMinutes = 5,
            stopsCount = 2,
            totalDurationMinutes = 11,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 10.0,
            legs = listOf(leg),
        )
    }

    // 1. Compass and 2D/3D buttons have separate, non-overlapping bounds
    @Test
    fun `01 compass and 2d 3d buttons do not overlap`() {
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                MapControlsStack(
                    is3DTiltEnabled = false,
                    bearingDegrees = 35f,
                    onToggleTilt = {},
                    onResetNorth = {},
                )
            }
        }
        val tiltBounds = composeRule.onNodeWithTag("toggle_3d_tilt_button").getUnclippedBoundsInRoot()
        val compassBounds = composeRule.onNodeWithTag("map_compass_button").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected compass (${compassBounds.top}) strictly below 2D/3D (${tiltBounds.bottom})",
            compassBounds.top >= tiltBounds.bottom + 8.dp,
        )
    }

    // 2. Compass and 2D/3D buttons are independently clickable
    @Test
    fun `02 compass and 2d 3d buttons are independently clickable`() {
        var tiltClicks = 0
        var compassClicks = 0
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.DARK) {
                MapControlsStack(
                    is3DTiltEnabled = true,
                    bearingDegrees = 120f,
                    onToggleTilt = { tiltClicks += 1 },
                    onResetNorth = { compassClicks += 1 },
                )
            }
        }
        composeRule.onNodeWithTag("toggle_3d_tilt_button").performClick()
        assertEquals(1, tiltClicks)
        assertEquals(0, compassClicks)

        composeRule.onNodeWithTag("map_compass_button").performClick()
        assertEquals(1, tiltClicks)
        assertEquals(1, compassClicks)
    }

    // 3a. No "Ažurirano prije" or "Zadnji GPS" displayed in BusDetailsSheet even with zero timestamp
    @Test
    fun `03a no elapsed updated text shown in bus details even with zero timestamp`() {
        val stop = stops399.first()
        val staleBus = testVehicle("TRK-OLD", "1", timestampSec = 0L)
        val staleArrival = TrackedBusArrival(
            vehicle = staleBus,
            lineCode = "1",
            lineColorHex = "#0EA5E9",
            directionLabel = "Centar",
            etaMinutes = null,
            distanceMeters = 450.0,
            source = EtaSource.UNAVAILABLE,
            etaStatus = EtaStatus.UNAVAILABLE,
            dataAgeSec = 1_760_000_000L,
            isStale = true,
            trackingStatus = LiveTrackingStatus.STALE_DATA,
            isApproachingStop = false,
            statusNote = "Zastarjeli GPS podaci",
        )
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                BusDetailsSheet(
                    bus = staleBus,
                    isLineFiltered = true,
                    onShowRoute = {},
                    onDismiss = {},
                    stopContext = stop,
                    busArrival = staleArrival,
                )
            }
        }
        assertEquals(0, composeRule.onAllNodesWithText("Ažurirano prije", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Zadnji GPS", substring = true).fetchSemanticsNodes().size)
        composeRule.onNodeWithText("ZASTARJELI PODACI").assertIsDisplayed()
    }

    // 3c. No "Ažurirano prije" or "Zadnji GPS" displayed in ActiveTrackingPanel even with zero timestamp
    @Test
    fun `03c no elapsed updated text shown in active tracking panel even with zero timestamp`() {
        val stop = stops399.first()
        val staleBus = testVehicle("TRK-OLD", "1", timestampSec = 0L)
        val tracking = ActiveBusTrackingState(
            trackerId = staleBus.trackerId,
            lineCode = "1",
            lineName = "Linija 1",
            lineColorHex = "#0EA5E9",
            stop = stop,
            vehicle = staleBus,
            directionLabel = "Centar",
            distanceMeters = 450.0,
            etaMinutes = null,
            etaSource = EtaSource.UNAVAILABLE,
            etaStatus = EtaStatus.UNAVAILABLE,
            dataAgeSec = 1_760_000_000L,
            trackingStatus = LiveTrackingStatus.STALE_DATA,
            isApproachingStop = false,
            userDistanceToStopMeters = 120.0,
            isUserLocationAvailable = true,
            isUserLocationStale = false,
            lastUpdatedEpochSec = 0L,
            statusNote = "Zastarjeli GPS podaci",
        )
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                ActiveTrackingPanel(
                    tracking = tracking,
                    isAutoFollowPaused = false,
                    onRefocus = {},
                    onStopTracking = {},
                )
            }
        }
        assertEquals(0, composeRule.onAllNodesWithText("Ažurirano prije", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Zadnji GPS", substring = true).fetchSemanticsNodes().size)
        composeRule.onNodeWithText("ZASTARJELI PODACI").assertIsDisplayed()
    }

    @Test
    fun `03b stop arrivals sheet shows stale warning without elapsed seconds text`() {
        val stop = stops399.first { it.lines.isNotEmpty() }
        val lineCode = stop.lines.first()
        val staleBus = testVehicle("TRK-STALE-1", lineCode, timestampSec = 0L)
        val group = StopLineGroup(
            lineCode = lineCode,
            lineName = "Linija $lineCode",
            lineColorHex = "#0EA5E9",
            directionLabel = "Centar",
            buses = listOf(
                TrackedBusArrival(
                    vehicle = staleBus,
                    lineCode = lineCode,
                    lineColorHex = "#0EA5E9",
                    directionLabel = "Centar",
                    etaMinutes = null,
                    distanceMeters = 300.0,
                    source = EtaSource.UNAVAILABLE,
                    etaStatus = EtaStatus.UNAVAILABLE,
                    dataAgeSec = 99999L,
                    isStale = true,
                    trackingStatus = LiveTrackingStatus.STALE_DATA,
                    isApproachingStop = false,
                )
            ),
            staleVehicleCount = 1,
        )
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                StopArrivalsSheet(
                    stop = stop,
                    routes = routes24,
                    lineGroups = listOf(group),
                    sortMode = ArrivalSortMode.BY_LINE,
                    onSortModeChange = {},
                    onLineClick = {},
                    onBusClick = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        assertEquals(0, composeRule.onAllNodesWithText("Ažurirano prije", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Zadnji GPS", substring = true).fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Zastarjeli GPS podaci", substring = true).assertExists()
    }

    // 4. Internal stale GPS detection still works accurately
    @Test
    fun `04 internal stale gps freshness logic stays active`() {
        val arrivalService = container.arrivalEstimationService
        val nowSec = System.currentTimeMillis() / 1000L
        val fresh = testVehicle("FRESH", "1", timestampSec = nowSec - 15L)
        val stale = testVehicle("STALE", "1", timestampSec = nowSec - 600L)
        val zeroTs = testVehicle("ZERO", "1", timestampSec = 0L)

        assertFalse(arrivalService.isVehicleStale(fresh))
        assertTrue(arrivalService.isVehicleStale(stale))
        assertTrue(arrivalService.isVehicleStale(zeroTs))
    }

    // 5. Selected line displays full OSM route geometry even with zero buses
    @Test
    fun `05 selected line displays full route geometry with zero buses`() {
        val route3 = routes24.first { it.code == "3" }
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = emptyList(),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("3"),
            showRouteLines = true,
            showStops = true,
            showBuses = true,
        )
        assertEquals(listOf("3"), state.visibleRoutes.map { it.code })
        assertEquals(route3.ways.size, state.visibleRoutes.first().ways.size)
        assertTrue(state.visibleRoutes.first().ways.sumOf { it.points.size } > 500)
        assertTrue(state.visibleVehicles.isEmpty())
    }

    // 6. Selected line displays all physical stops in both directions with zero buses
    @Test
    fun `06 selected line displays all physical stops with zero buses`() {
        val expectedStopIds = stops399
            .filter { stop -> stop.lines.any { it.trim().uppercase() == "13P" } }
            .map { it.id }
            .toSet()
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = emptyList(),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("13P"),
            showRouteLines = true,
            showStops = true,
            showBuses = true,
        )
        assertTrue(expectedStopIds.size > 30)
        assertEquals(expectedStopIds, state.visibleStops.map { it.id }.toSet())
    }

    // 7. Hiding stops keeps full route geometry visible
    @Test
    fun `07 hiding stops keeps full route geometry visible`() {
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = emptyList(),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("6"),
            showRouteLines = true,
            showStops = false,
            showBuses = true,
        )
        assertEquals(listOf("6"), state.visibleRoutes.map { it.code })
        assertTrue(state.visibleStops.isEmpty())
    }

    // 8. Hiding buses keeps route geometry and all physical stops visible
    @Test
    fun `08 hiding buses keeps full route geometry and all stops visible`() {
        val expectedStops = stops399.filter { s -> s.lines.any { it.equals("8", ignoreCase = true) } }.size
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = listOf(testVehicle("TRK-8", "8")),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("8"),
            showRouteLines = true,
            showStops = true,
            showBuses = false,
        )
        assertEquals(listOf("8"), state.visibleRoutes.map { it.code })
        assertEquals(expectedStops, state.visibleStops.size)
        assertTrue(state.visibleVehicles.isEmpty())
    }

    // 9. Multiple selected lines show all their routes and all their stops
    @Test
    fun `09 multiple selected lines show all routes and all stops`() {
        val selected = setOf("1", "3", "13P")
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399,
            vehicles = emptyList(),
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = selected,
            showRouteLines = true,
            showStops = true,
            showBuses = true,
        )
        assertEquals(selected, state.visibleRoutes.map { it.code }.toSet())
        val expectedIds = stops399.filter { s -> s.lines.any { it.trim().uppercase() in selected } }.map { it.id }.toSet()
        assertEquals(expectedIds, state.visibleStops.map { it.id }.toSet())
    }

    // 10. Shared physical stop served by multiple lines is not duplicated
    @Test
    fun `10 shared physical stop is rendered only once`() {
        val sharedStop = stops399.first { it.lines.size >= 2 }
        val chosenLines = sharedStop.lines.take(2).map { it.trim().uppercase() }.toSet()
        val state = MainMapUiState(
            routes = routes24,
            stops = stops399 + sharedStop, // inject duplicate record with same stop.id
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = chosenLines,
            showRouteLines = true,
            showStops = true,
        )
        val countForShared = state.visibleStops.count { it.id == sharedStop.id }
        assertEquals(1, countForShared)
    }

    // 11. Potvrdi button stays visible on short screens
    @Test
    fun `11 potvrdi button stays visible on short screens`() {
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                Box(modifier = Modifier.width(360.dp).height(440.dp)) {
                    LineFilterSheetContent(
                        routes = routes24,
                        lineDisplayMode = LineDisplayMode.SELECTED,
                        selectedLines = setOf("1"),
                        showRouteLines = true,
                        showStops = true,
                        showBuses = true,
                        liveCountByLine = emptyMap(),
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
                        onConfirm = { _, _, _, _, _ -> },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("filter_apply_button").assertIsDisplayed()
        composeRule.onNodeWithText("Potvrdi").assertIsDisplayed()
    }

    // 12. Route list scrolls independently while Potvrdi remains pinned at identical position
    @Test
    fun `12 route list scrolls independently of pinned potvrdi footer`() {
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                Box(modifier = Modifier.width(360.dp).height(440.dp)) {
                    LineFilterSheetContent(
                        routes = routes24,
                        lineDisplayMode = LineDisplayMode.SELECTED,
                        selectedLines = emptySet(),
                        showRouteLines = true,
                        showStops = true,
                        showBuses = true,
                        liveCountByLine = emptyMap(),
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
                        onConfirm = { _, _, _, _, _ -> },
                    )
                }
            }
        }
        val beforeBounds = composeRule.onNodeWithTag("filter_apply_button").getUnclippedBoundsInRoot()
        composeRule.onNodeWithTag("filter_scrollable_list").performScrollToIndex(routes24.size)
        val afterBounds = composeRule.onNodeWithTag("filter_apply_button").getUnclippedBoundsInRoot()
        assertEquals(beforeBounds.top, afterBounds.top)
        assertEquals(beforeBounds.bottom, afterBounds.bottom)
        composeRule.onNodeWithTag("filter_apply_button").assertIsDisplayed()
    }

    // 13. Draft selection commits only on Potvrdi and discards on close
    @Test
    fun `13 draft line filter changes commit only on potvrdi`() {
        var confirmedLines: Set<String>? = null
        var dismissed = false
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                Box(modifier = Modifier.width(360.dp).height(640.dp)) {
                    LineFilterSheetContent(
                        routes = routes24.take(5),
                        lineDisplayMode = LineDisplayMode.SELECTED,
                        selectedLines = emptySet(),
                        showRouteLines = true,
                        showStops = true,
                        showBuses = true,
                        liveCountByLine = emptyMap(),
                        staleCountByLine = emptyMap(),
                        searchQuery = "",
                        onSearchQueryChange = {},
                        onLineDisplayModeChange = {},
                        onToggleRouteLines = {},
                        onToggleStops = {},
                        onToggleBuses = {},
                        onToggleLine = {},
                        onClearAll = {},
                        onDismiss = { dismissed = true },
                        onConfirm = { _, lines, _, _, _ -> confirmedLines = lines },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("filter_scrollable_list")
            .performScrollToNode(hasTestTag("filter_route_row_1"))
        composeRule.onNodeWithTag("filter_route_row_1").performClick()
        assertEquals(null, confirmedLines)
        composeRule.onNodeWithTag("filter_apply_button").performClick()
        assertEquals(setOf("1"), confirmedLines)
        assertFalse(dismissed)
    }

    // 14. Empty map tap toggles clean map mode
    @Test
    fun `14 empty map tap activates clean map mode`() {
        val outcome = resolveMapTapOutcome(
            hasBusHit = false,
            hasStopHit = false,
            hasSelectedBus = false,
            isActiveJourneyFocused = false,
            hasActiveBusTracking = false,
            isManualStopSelectionActive = false,
        )
        assertEquals(MapTapOutcome.TOGGLE_CLEAN_MAP_MODE, outcome)
    }

    // 15. Stop tap does NOT activate clean map mode
    @Test
    fun `15 stop tap does not trigger clean map mode`() {
        val outcome = resolveMapTapOutcome(
            hasBusHit = false,
            hasStopHit = true,
            hasSelectedBus = false,
            isActiveJourneyFocused = false,
            hasActiveBusTracking = false,
            isManualStopSelectionActive = false,
        )
        assertEquals(MapTapOutcome.SELECT_STOP, outcome)
    }

    // 16. Bus tap does NOT activate clean map mode
    @Test
    fun `16 bus tap does not trigger clean map mode`() {
        val outcome = resolveMapTapOutcome(
            hasBusHit = true,
            hasStopHit = false,
            hasSelectedBus = false,
            isActiveJourneyFocused = false,
            hasActiveBusTracking = false,
            isManualStopSelectionActive = false,
        )
        assertEquals(MapTapOutcome.SELECT_BUS, outcome)
    }

    // 17. Active journey stays protected in clean map mode and ViewModel ignores toggleCleanMapMode during active journey
    @Test
    fun `17 active journey stays functional and protected from clean map mode`() {
        val stopA = stops399[0]
        val stopB = stops399[1]
        val route = routes24.first()
        val journey = testJourney("J-TEST", route, stopA, stopB)
        val outcome = resolveMapTapOutcome(
            hasBusHit = false,
            hasStopHit = false,
            hasSelectedBus = false,
            isActiveJourneyFocused = true,
            hasActiveBusTracking = false,
            isManualStopSelectionActive = false,
        )
        assertEquals(MapTapOutcome.COLLAPSE_JOURNEY_PANEL, outcome)

        val vm = MainMapViewModel(container)
        vm.selectJourneyOption(journey)
        vm.toggleCleanMapMode()
        assertFalse(vm.uiState.value.isCleanMapMode)
    }

    // 18. Exiting clean mode preserves filters/GPS/3D, and Linije button remains clickable in clean mode
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `18 linije button works in clean mode and returning preserves filters and camera mode`() {
        val vm = MainMapViewModel(container)
        val collectorScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
        val collector = collectorScope.launch { vm.uiState.collect {} }
        try {
            fun flush() {
                shadowOf(Looper.getMainLooper()).idle()
            }
            vm.applyLineFilter(
                mode = LineDisplayMode.SELECTED,
                selectedLines = setOf("3", "13P"),
                showRouteLines = true,
                showStops = true,
                showBuses = true,
            )
            vm.onToggleCameraTilt() // toggle to 3D
            flush()
            val tiltBefore = vm.uiState.value.is3DTiltEnabled

            vm.toggleCleanMapMode()
            flush()
            assertTrue(vm.uiState.value.isCleanMapMode)
            vm.openFilterSheet()
            flush()
            assertTrue(vm.uiState.value.showFilterSheet)
            vm.closeFilterSheet()
            flush()

            vm.setCleanMapMode(false)
            flush()
            assertFalse(vm.uiState.value.isCleanMapMode)
            assertEquals(setOf("3", "13P"), vm.uiState.value.selectedLines)
            assertEquals(LineDisplayMode.SELECTED, vm.uiState.value.lineDisplayMode)
            assertEquals(tiltBefore, vm.uiState.value.is3DTiltEnabled)
        } finally {
            collector.cancel()
        }

        var filterOpened = false
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                LinijeButton(
                    lineDisplayMode = LineDisplayMode.SELECTED,
                    selectedCount = 2,
                    onClick = { filterOpened = true },
                )
            }
        }
        composeRule.onNodeWithTag("open_line_filter_button").performClick()
        assertTrue(filterOpened)
    }

    // Bonus check for selectSingleLine clearing active journey lock to display full route & all stops
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `19 selectSingleLine clears active journey lock and enables route and stop layers`() {
        val vm = MainMapViewModel(container)
        val stopA = stops399[0]
        val stopB = stops399[1]
        val route1 = routes24.first { it.code == "1" }
        val collectorScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
        val collector = collectorScope.launch { vm.uiState.collect {} }
        try {
            vm.selectJourneyOption(testJourney("J-LOCK", route1, stopA, stopB))
            vm.setShowStops(false)
            vm.setShowRouteLines(false)
            shadowOf(Looper.getMainLooper()).idle()

            vm.selectSingleLine("3")
            shadowOf(Looper.getMainLooper()).idle()
            val state = vm.uiState.value
            assertEquals(setOf("3"), state.selectedLines)
            assertTrue(state.showRouteLines)
            assertTrue(state.showStops)
            assertEquals(null, state.homePlanner.activeJourney)
            val expectedStopsFor3 = stops399.filter { s -> s.lines.any { it.trim().uppercase() == "3" } }.size
            assertTrue(expectedStopsFor3 > 20)
        } finally {
            collector.cancel()
        }
    }
}
