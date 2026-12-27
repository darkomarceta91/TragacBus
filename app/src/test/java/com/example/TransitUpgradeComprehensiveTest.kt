package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ActiveBusTrackingState
import com.example.data.model.AppThemeMode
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
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.StopLineGroup
import com.example.data.model.TrackedBusArrival
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingSource
import com.example.di.AppContainer
import com.example.service.ArrivalEstimationService
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.RouteAnalysisService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
import com.example.ui.map.CompassMode
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.components.ActiveTrackingPanel
import com.example.ui.map.components.BusDetailsSheet
import com.example.ui.map.components.JourneyDetailsPanel
import com.example.ui.map.components.JourneyResultsSheet
import com.example.ui.map.components.MapCompassButton
import com.example.ui.map.components.StopArrivalsSheet
import com.example.ui.theme.BlBusTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w320dp-h640dp-mdpi")
class TransitUpgradeComprehensiveTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val nowSec = 1_750_000_000L

    private fun makePlanner(
        now: Long = nowSec,
    ): Pair<JourneyPlannerService, ArrivalEstimationService> {
        val walking = WalkingDirectionsService()
        val arrival = ArrivalEstimationService(nowEpochSecProvider = { now })
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = arrival,
            transitGraphService = TransitGraphService(),
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
        )
        return planner to arrival
    }

    private fun makeNorthSouthRoute(
        code: String = "13",
        hasGpsCoverage: Boolean = true,
        northStopId: String = "${code}_n",
        midStopId: String = "${code}_m",
        southStopId: String = "${code}_s",
    ): BusRoute {
        val sN = BusStop(northStopId, "Sjever $code", 44.7880, 17.18990, listOf(code))
        val sM = BusStop(midStopId, "Centar $code", 44.7780, 17.18990, listOf(code))
        val sS = BusStop(southStopId, "Jug $code", 44.7680, 17.18990, listOf(code))
        return BusRoute(
            code = code,
            name = "Sjever – Jug ($code)",
            colorHex = "#1664B9",
            slug = "line-$code",
            category = "urban",
            hasGpsCoverage = hasGpsCoverage,
            ways = listOf(
                RouteWaySegment(
                    segmentId = "${code}_w0",
                    directionHint = "Jug",
                    points = listOf(
                        GeoCoord(44.7960, 17.19000),
                        GeoCoord(44.7880, 17.19000),
                        GeoCoord(44.7780, 17.19000),
                        GeoCoord(44.7680, 17.19000),
                    ),
                ),
            ),
            stops = listOf(sN, sM, sS),
        )
    }

    private fun makeVehicle(
        trackerId: String = "V-13-1",
        line: String = "13",
        lat: Double = 44.7940,
        lon: Double = 17.19000,
        bearing: Float? = 180f,
        timestampSec: Long = nowSec - 10L,
        speedKmh: Int? = 25,
    ): BusVehicle = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        routeName = "Sjever – Jug ($line)",
        colorHex = "#1664B9",
        slug = "line-$line",
        category = "urban",
        lat = lat,
        lon = lon,
        bearing = bearing,
        timestampSec = timestampSec,
        speedKmh = speedKmh,
    )

    private fun sampleJourneyOption(
        arrivalSource: EtaSource = EtaSource.LIVE_GPS_ESTIMATE,
        etaMinutes: Int? = 4,
        trackerId: String? = "V-13-1",
        walkSource: WalkingSource = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
    ): JourneyOption {
        val board = BusStop("stop_board_13", "Internacional", 44.7880, 17.18990, listOf("13"))
        val alight = BusStop("stop_alight_13", "Hotel Krajina", 44.7680, 17.18990, listOf("13"))
        val arr = StopArrival(
            id = "arr_13",
            lineCode = "13",
            lineColorHex = "#1664B9",
            destination = "Hotel Krajina",
            direction = "Centar",
            etaMinutes = etaMinutes,
            scheduledTime = null,
            source = arrivalSource,
            trackerId = trackerId,
        )
        val walkTo = WalkingLeg(
            from = GeoCoord(44.7885, 17.18990),
            to = GeoCoord(board.lat, board.lon),
            polyline = listOf(GeoCoord(44.7885, 17.18990), GeoCoord(board.lat, board.lon)),
            distanceMeters = 120.0,
            durationMinutes = 2,
            source = walkSource,
        )
        val walkFrom = WalkingLeg(
            from = GeoCoord(alight.lat, alight.lon),
            to = GeoCoord(44.7675, 17.18990),
            polyline = listOf(GeoCoord(alight.lat, alight.lon), GeoCoord(44.7675, 17.18990)),
            distanceMeters = 80.0,
            durationMinutes = 1,
            source = walkSource,
        )
        val leg = TransitLeg(
            lineCode = "13",
            lineName = "Sjever – Jug",
            lineColorHex = "#1664B9",
            directionLabel = "Centar",
            boardingStop = board,
            alightingStop = alight,
            allStopsInOrder = listOf(board, alight),
            stopsCount = 1,
            rideDistanceMeters = 2200.0,
            rideDurationMinutes = 6,
            routePolyline = listOf(GeoCoord(board.lat, board.lon), GeoCoord(alight.lat, alight.lon)),
            arrival = arr,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
        )
        return JourneyOption(
            id = "opt_13",
            lineCode = "13",
            lineName = "Sjever – Jug",
            lineColorHex = "#1664B9",
            directionLabel = "Centar",
            boardingStop = board,
            alightingStop = alight,
            walkToBoarding = walkTo,
            walkFromAlighting = walkFrom,
            arrival = arr,
            rideDistanceMeters = 2200.0,
            rideDurationMinutes = 6,
            stopsCount = 1,
            totalDurationMinutes = if (etaMinutes != null) 9 else null,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 10.0,
            isRecommended = true,
            legs = listOf(leg),
        )
    }

    // ==================== 1. STRICT ACTIVE-BUS PLANNER RULE ====================

    @Test
    fun `production default strictly requires active bus - rejects empty feed`() {
        val (planner, _) = makePlanner()
        val route = makeNorthSouthRoute("13")
        val opts = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18990),
            destination = GeoCoord(44.7680, 17.18990),
            routes = listOf(route),
            vehicles = emptyList(),
        )
        assertTrue("Production planner must return empty when no vehicles are active", opts.isEmpty())
    }

    @Test
    fun `production default rejects route without GPS coverage even if vehicle passed`() {
        val (planner, _) = makePlanner()
        val routeNoGps = makeNorthSouthRoute("9C", hasGpsCoverage = false)
        val fakeBus = makeVehicle(trackerId = "V-9C-1", line = "9C")
        val opts = planner.planJourneys(
            origin = GeoCoord(44.7880, 17.18990),
            destination = GeoCoord(44.7680, 17.18990),
            routes = listOf(routeNoGps),
            vehicles = listOf(fakeBus),
        )
        assertTrue("Route with hasGpsCoverage=false must be strictly rejected", opts.isEmpty())
    }

    @Test
    fun `production default rejects stale vehicle blank trackerId invalid coords and opposite direction`() {
        val (planner, _) = makePlanner()
        val route = makeNorthSouthRoute("13")
        val origin = GeoCoord(44.7880, 17.18990)
        val dest = GeoCoord(44.7680, 17.18990)

        val staleBus = makeVehicle(trackerId = "STALE-1", timestampSec = nowSec - 600L)
        assertTrue("Stale bus must be rejected", planner.planJourneys(origin, dest, listOf(route), listOf(staleBus)).isEmpty())

        val blankIdBus = makeVehicle(trackerId = "   ")
        assertTrue("Blank trackerId must be rejected", planner.planJourneys(origin, dest, listOf(route), listOf(blankIdBus)).isEmpty())

        val outsideBlBus = makeVehicle(trackerId = "OOB-1", lat = 45.8150, lon = 15.9819)
        assertTrue("Out-of-city coordinates must be rejected", planner.planJourneys(origin, dest, listOf(route), listOf(outsideBlBus)).isEmpty())

        val oppositeBus = makeVehicle(trackerId = "OPP-1", lat = 44.7700, lon = 17.19000, bearing = 0f)
        assertTrue("Opposite-direction bus must be rejected", planner.planJourneys(origin, dest, listOf(route), listOf(oppositeBus)).isEmpty())

        val freshForwardBus = makeVehicle(trackerId = "LIVE-OK", lat = 44.7940, lon = 17.19000, bearing = 180f, timestampSec = nowSec - 5L)
        val accepted = planner.planJourneys(origin, dest, listOf(route), listOf(freshForwardBus))
        assertTrue("Fresh forward active bus must be accepted", accepted.isNotEmpty())
        assertEquals("LIVE-OK", accepted.first().arrival.trackerId)
        assertEquals(EtaSource.LIVE_GPS_ESTIMATE, accepted.first().arrival.source)
    }

    @Test
    fun `transfer journey rejected when second leg has no active bus and accepted when both legs live`() {
        val hub = BusStop("hub_shared", "Centar Hub", 44.7700, 17.19000, listOf("A", "B"))
        val aStart = BusStop("a_start", "Start A", 44.7860, 17.19000, listOf("A"))
        val bEnd = BusStop("b_end", "End B", 44.7700, 17.20600, listOf("B"))

        val routeA = BusRoute(
            code = "A", name = "Start A – Hub", colorHex = "#1664B9", slug = "a", category = "urban",
            hasGpsCoverage = true,
            ways = listOf(RouteWaySegment("wa", "Hub", listOf(GeoCoord(44.7940, 17.19010), GeoCoord(44.7860, 17.19010), GeoCoord(44.7700, 17.19010)))),
            stops = listOf(aStart, hub),
        )
        val routeB = BusRoute(
            code = "B", name = "Hub – End B", colorHex = "#10B981", slug = "b", category = "urban",
            hasGpsCoverage = true,
            ways = listOf(RouteWaySegment("wb", "End B", listOf(GeoCoord(44.7700, 17.12000), GeoCoord(44.7700, 17.19000), GeoCoord(44.7700, 17.20600)))),
            stops = listOf(hub, bEnd),
        )
        val busA = makeVehicle(trackerId = "BUS-A", line = "A", lat = 44.7920, lon = 17.19010, bearing = 180f, speedKmh = 25)
        // ~4.7 km west of Hub at 20 km/h (~14 min ETA) — genuinely catchable after busA ride (~6 min) + transfer buffer (2 min)!
        val busB = makeVehicle(trackerId = "BUS-B", line = "B", lat = 44.7700, lon = 17.13000, bearing = 90f, speedKmh = 20)
        val (planner, _) = makePlanner()
        val origin = GeoCoord(aStart.lat, aStart.lon)
        val dest = GeoCoord(bEnd.lat, bEnd.lon)

        val onlyLeg1Live = planner.planJourneys(origin, dest, listOf(routeA, routeB), listOf(busA))
        assertTrue("Transfer journey must be rejected when leg 2 has no active bus", onlyLeg1Live.isEmpty())

        val bothLegsLive = planner.planJourneys(origin, dest, listOf(routeA, routeB), listOf(busA, busB))
        assertTrue("Transfer journey must be accepted when EVERY leg has a fresh forward active bus", bothLegsLive.isNotEmpty())
        assertTrue(bothLegsLive.first().legs.all { it.arrival.source == EtaSource.LIVE_GPS_ESTIMATE && !it.arrival.trackerId.isNullOrBlank() })
    }

    // ==================== 2. VIEWMODEL COMPASS, PAN, RESET & PREF PRESERVATION ====================

    @Test
    fun `viewModel compass toggle manual pan sensor unavailable and full X reset preserve user preferences`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val container = AppContainer(app)
        // Save global line preferences before starting a trip
        container.mapPreferences.setSelectedLines(setOf("13", "14"))
        container.mapPreferences.setLineDisplayMode(LineDisplayMode.SELECTED)

        val vm = MainMapViewModel(container)
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        var current = vm.uiState.value
        val job = scope.launch { vm.uiState.collect { current = it } }
        fun awaitState(description: String, predicate: (com.example.ui.map.MainMapUiState) -> Boolean) {
            val deadlineNs = System.nanoTime() + 2_000_000_000L
            while (!predicate(current) && System.nanoTime() < deadlineNs) {
                shadowOf(Looper.getMainLooper()).idle()
                if (!predicate(current)) {
                    Thread.yield()
                }
            }
            assertTrue(description, predicate(current))
        }
        try {
            awaitState("Initial compassMode must be NORTH_UP") { it.compassMode == CompassMode.NORTH_UP }

            // Toggle compass NORTH_UP -> FOLLOW_HEADING -> NORTH_UP
            vm.toggleCompassMode()
            awaitState("toggleCompassMode must switch to FOLLOW_HEADING and unpause auto-follow") {
                it.compassMode == CompassMode.FOLLOW_HEADING && !it.isAutoFollowPaused
            }

            // Manual pan pauses auto-follow WITHOUT changing compassMode
            vm.onMapPannedByUser()
            awaitState("onMapPannedByUser must pause auto-follow while preserving FOLLOW_HEADING") {
                it.isAutoFollowPaused && it.compassMode == CompassMode.FOLLOW_HEADING
            }

            // Report orientation sensor unavailable gracefully
            vm.setHeadingSensorAvailable(false)
            awaitState("setHeadingSensorAvailable(false) must be reflected in uiState") {
                !it.compassSensorAvailable
            }

            // Select journey & collapse panel
            val option = sampleJourneyOption()
            vm.selectJourneyOption(option)
            vm.setJourneyPanelCollapsed(true)
            awaitState("Selected journey must be active and panel collapsed") {
                it.homePlanner.activeJourney != null && it.isJourneyPanelCollapsed
            }

            // Full X reset clears ALL concrete trip state & compass follow, preserves global line preferences
            vm.closeJourneyDetails()
            awaitState("closeJourneyDetails must reset trip state and preserve global line preferences") {
                it.homePlanner.activeJourney == null &&
                    it.homePlanner.journeyOptions.isEmpty() &&
                    it.homePlanner.selectedDestinationPlace == null &&
                    it.homePlanner.selectedDestinationStop == null &&
                    it.homePlanner.selectedOriginStop == null &&
                    it.activeWalkingNav == null &&
                    !it.isJourneyPanelCollapsed &&
                    it.compassMode == CompassMode.NORTH_UP &&
                    it.selectedLines == setOf("13", "14") &&
                    it.lineDisplayMode == LineDisplayMode.SELECTED
            }
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    // ==================== 3. COMPOSE UI: SINGLE CTA, COLLAPSIBLE TAB, COMPASS, STOP SHEET ====================

    @Test
    fun `journeyDetailsPanel shows single primary CTA Vodi me do stanice and toggles collapsed tab in light and dark themes`() {
        val option = sampleJourneyOption()
        val themeState = androidx.compose.runtime.mutableStateOf(AppThemeMode.LIGHT)
        val collapsedState = androidx.compose.runtime.mutableStateOf(false)
        var startedNav = false
        var closed = false

        composeRule.setContent {
            BlBusTheme(themeMode = themeState.value) {
                Box(modifier = Modifier.width(320.dp)) {
                    JourneyDetailsPanel(
                        option = option,
                        destinationName = "Hotel Krajina",
                        isTracking = false,
                        isCollapsed = collapsedState.value,
                        onToggleCollapsed = { collapsedState.value = !collapsedState.value },
                        onBackToResults = {},
                        onToggleTracking = {},
                        onStartWalkingNav = { startedNav = true },
                        onClose = { closed = true },
                    )
                }
            }
        }

        listOf(AppThemeMode.LIGHT, AppThemeMode.DARK).forEach { mode ->
            composeRule.runOnIdle {
                themeState.value = mode
                collapsedState.value = false
                startedNav = false
                closed = false
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("walk_to_stop_nav_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            assertTrue("Clicking Vodi me do stanice must trigger walking navigation", startedNav)

            assertTrue(
                "Legacy walk_to_dest_nav_button must be removed",
                composeRule.onAllNodesWithTag("walk_to_dest_nav_button").fetchSemanticsNodes().isEmpty(),
            )
            assertTrue(
                "Legacy journey_track_toggle_button must be removed",
                composeRule.onAllNodesWithTag("journey_track_toggle_button").fetchSemanticsNodes().isEmpty(),
            )
            composeRule.onNodeWithText("Vodi me do stanice").assertIsDisplayed()

            composeRule.onNodeWithTag("journey_collapse_button").performClick()
            composeRule.waitForIdle()
            assertTrue(collapsedState.value)
            composeRule.onNodeWithTag("journey_collapsed_tab").assertIsDisplayed()
            composeRule.onNodeWithTag("journey_expand_button").performClick()
            composeRule.waitForIdle()
            assertFalse(collapsedState.value)

            composeRule.runOnIdle { collapsedState.value = true }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("journey_collapsed_close_button").performClick()
            assertTrue(closed)
        }
    }

    @Test
    fun `compassButton displays distinct content descriptions for FOLLOW_HEADING and NORTH_UP`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val modeState = androidx.compose.runtime.mutableStateOf(CompassMode.FOLLOW_HEADING)
        val themeState = androidx.compose.runtime.mutableStateOf(AppThemeMode.DARK)

        composeRule.setContent {
            BlBusTheme(themeMode = themeState.value) {
                MapCompassButton(
                    bearingDegrees = if (modeState.value == CompassMode.FOLLOW_HEADING) 45f else 0f,
                    compassMode = modeState.value,
                    onClick = {},
                )
            }
        }
        composeRule.onNode(
            hasContentDescription(context.getString(R.string.cd_compass_follow_heading))
        ).assertIsDisplayed()

        composeRule.runOnIdle {
            modeState.value = CompassMode.NORTH_UP
            themeState.value = AppThemeMode.LIGHT
        }
        composeRule.waitForIdle()
        composeRule.onNode(
            hasContentDescription(context.getString(R.string.cd_compass_north_up))
        ).assertIsDisplayed()
    }

    @Test
    fun `journeyResultsSheet empty state displays exact active bus message in light and dark themes`() {
        val themeState = androidx.compose.runtime.mutableStateOf(AppThemeMode.LIGHT)
        composeRule.setContent {
            BlBusTheme(themeMode = themeState.value) {
                JourneyResultsSheet(
                    destinationName = "Hotel Krajina",
                    options = emptyList(),
                    onSelectOption = {},
                    onDismiss = {},
                )
            }
        }
        listOf(AppThemeMode.LIGHT, AppThemeMode.DARK).forEach { mode ->
            composeRule.runOnIdle { themeState.value = mode }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Trenutno nema aktivnih autobusa za ovo putovanje.")
                .assertIsDisplayed()
        }
    }

    @Test
    fun `stopArrivalsSheet renders only stop lines hides raw stop id and shows no active bus copy`() {
        val physicalStop = BusStop("RAW_INTERNAL_ID_999", "Internacional", 44.7880, 17.18990, listOf("13C", "13"))
        val routes = listOf(makeNorthSouthRoute("13C"), makeNorthSouthRoute("13"))
        val liveBus = makeVehicle(trackerId = "BUS-LIVE-1", line = "13")
        val groups = listOf(
            StopLineGroup(
                lineCode = "13C",
                lineName = "Zalužani – Centar",
                lineColorHex = "#10B981",
                directionLabel = "Centar",
                buses = emptyList(),
            ),
            StopLineGroup(
                lineCode = "13",
                lineName = "Lazarevo – Obilićevo",
                lineColorHex = "#1664B9",
                directionLabel = "Centar",
                buses = listOf(
                    TrackedBusArrival(
                        vehicle = liveBus,
                        trackerId = "BUS-LIVE-1",
                        lineCode = "13",
                        lineColorHex = "#1664B9",
                        directionLabel = "Centar",
                        etaMinutes = 3,
                        distanceMeters = 620.0,
                        source = EtaSource.LIVE_GPS_ESTIMATE,
                        etaStatus = EtaStatus.LIVE_ETA,
                        dataAgeSec = 12L,
                        isStale = false,
                        trackingStatus = LiveTrackingStatus.LIVE,
                        isApproachingStop = false,
                    ),
                ),
            ),
        )
        var clickedLine: String? = null
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.DARK) {
                StopArrivalsSheet(
                    stop = physicalStop,
                    routes = routes,
                    lineGroups = groups,
                    sortMode = com.example.data.model.ArrivalSortMode.BY_TIME,
                    onSortModeChange = {},
                    onLineClick = { clickedLine = it },
                    onBusClick = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("Internacional").assertIsDisplayed()
        composeRule.onNodeWithTag("stop_arrivals_sheet").performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Trenutno nema potvrđenog polaska prema ovoj stanici.").assertExists()
        assertTrue(
            "Raw stop.id must not be visible in normal StopArrivalsSheet UI",
            composeRule.onAllNodesWithTextContains("RAW_INTERNAL_ID_999").isEmpty(),
        )
        composeRule.onNodeWithTag("stop_line_badge_13").performClick()
        assertEquals("13", clickedLine)
    }

    @Test
    fun `narrow screen busDetails and activeTrackingPanel render cleanly in light and dark themes`() {
        val bus = makeVehicle(trackerId = "LONG-TRACKER-ID-12345")
        val stop = BusStop("s1", "Internacional", 44.7880, 17.18990, listOf("13"))
        val themeState = androidx.compose.runtime.mutableStateOf(AppThemeMode.LIGHT)
        val showTracking = androidx.compose.runtime.mutableStateOf(false)

        composeRule.setContent {
            BlBusTheme(themeMode = themeState.value) {
                Box(modifier = Modifier.width(320.dp)) {
                    if (!showTracking.value) {
                        BusDetailsSheet(
                            bus = bus,
                            isLineFiltered = false,
                            onShowRoute = {},
                            onDismiss = {},
                            stopContext = stop,
                            onTrackBusAtStop = { _, _ -> },
                        )
                    } else {
                        ActiveTrackingPanel(
                            tracking = ActiveBusTrackingState(
                                trackerId = "BUS-13-9",
                                lineCode = "13",
                                lineName = "Lazarevo – Obilićevo – Centar",
                                lineColorHex = "#1664B9",
                                stop = stop,
                                vehicle = bus,
                                directionLabel = "Centar",
                                distanceMeters = 850.0,
                                etaMinutes = 4,
                                etaSource = EtaSource.LIVE_GPS_ESTIMATE,
                                etaStatus = EtaStatus.LIVE_ETA,
                                dataAgeSec = 10L,
                                trackingStatus = LiveTrackingStatus.LIVE,
                                isApproachingStop = false,
                                userDistanceToStopMeters = 140.0,
                                isUserLocationAvailable = true,
                                isUserLocationStale = false,
                                lastUpdatedEpochSec = nowSec - 10L,
                            ),
                            isAutoFollowPaused = false,
                            onRefocus = {},
                            onStopTracking = {},
                        )
                    }
                }
            }
        }

        listOf(AppThemeMode.LIGHT, AppThemeMode.DARK).forEach { mode ->
            composeRule.runOnIdle {
                themeState.value = mode
                showTracking.value = false
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("bus_show_route_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag("bus_track_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)

            composeRule.runOnIdle { showTracking.value = true }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("tracking_stop_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextContains(
        substring: String,
    ) = onAllNodes(androidx.compose.ui.test.hasText(substring, substring = true)).fetchSemanticsNodes()
}
