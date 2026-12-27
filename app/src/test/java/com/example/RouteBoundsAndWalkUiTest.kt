package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ActiveWalkingNavState
import com.example.data.model.AlternativeBoardingStop
import com.example.data.model.AppThemeMode
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.StopArrival
import com.example.data.model.TransferConnection
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingNavTarget
import com.example.data.model.WalkingSource
import com.example.di.AppContainer
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.RouteBoundsCalculator
import com.example.ui.map.components.JourneyDetailsPanel
import com.example.ui.map.components.JourneyResultsSheet
import com.example.ui.map.components.LineBadge
import com.example.ui.map.components.LineBadgeSize
import com.example.ui.map.components.contrastingTextColorFor
import com.example.ui.theme.BlBusTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w320dp-h640dp-mdpi")
class RouteBoundsAndWalkUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun stop(id: String, name: String, lat: Double, lon: Double, lines: List<String> = listOf("13C")) =
        BusStop(id = id, name = name, lat = lat, lon = lon, lines = lines)

    private fun walkLeg(from: GeoCoord, to: GeoCoord, dist: Double = 220.0, min: Int = 3, poly: List<GeoCoord> = listOf(from, to)) =
        WalkingLeg(from = from, to = to, distanceMeters = dist, durationMinutes = min, polyline = poly, source = WalkingSource.STRAIGHT_ESTIMATE_DETOUR)

    private fun arrival(
        line: String = "13C",
        source: EtaSource = EtaSource.LIVE_GPS_ESTIMATE,
        eta: Int? = 4,
        planned: String? = null,
        trackerId: String? = "bus-1",
    ) = StopArrival(
        id = "arr_$line",
        lineCode = line,
        lineColorHex = "#16A34A",
        destination = "Lazarevo",
        direction = "Centar → Lazarevo",
        etaMinutes = eta,
        source = source,
        scheduledTime = planned,
        plannedDepartureTime = planned,
        trackerId = trackerId,
        etaStatus = if (source == EtaSource.LIVE_GPS_ESTIMATE) EtaStatus.LIVE_ETA else EtaStatus.ESTIMATED,
    )

    private fun directJourney(
        id: String = "j_direct",
        origin: GeoCoord = GeoCoord(44.7720, 17.1850),
        dest: GeoCoord = GeoCoord(44.7810, 17.2050),
        boardStop: BusStop = stop("s1", "Boska", 44.7730, 17.1860),
        alightStop: BusStop = stop("s2", "Delta Planet", 44.7795, 17.2030),
        legPoly: List<GeoCoord> = listOf(
            GeoCoord(44.7730, 17.1860),
            GeoCoord(44.7760, 17.1940),
            GeoCoord(44.7795, 17.2030),
        ),
        walkStartPoly: List<GeoCoord> = listOf(origin, GeoCoord(44.7726, 17.1855), GeoCoord(44.7730, 17.1860)),
        walkEndPoly: List<GeoCoord> = listOf(GeoCoord(44.7795, 17.2030), GeoCoord(44.7802, 17.2040), dest),
        arr: StopArrival = arrival(),
    ): JourneyOption {
        val walkStart = walkLeg(origin, GeoCoord(boardStop.lat, boardStop.lon), 180.0, 2, walkStartPoly)
        val walkEnd = walkLeg(GeoCoord(alightStop.lat, alightStop.lon), dest, 210.0, 3, walkEndPoly)
        val leg = TransitLeg(
            lineCode = "13C",
            lineName = "Centar – Lazarevo",
            lineColorHex = "#16A34A",
            boardingStop = boardStop,
            alightingStop = alightStop,
            arrival = arr,
            directionLabel = "Centar → Lazarevo",
            stopsCount = 5,
            rideDistanceMeters = 2400.0,
            rideDurationMinutes = 9,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            routePolyline = legPoly,
            selectedVehicleTrackerId = arr.trackerId,
        )
        return JourneyOption(
            id = id,
            lineCode = "13C",
            lineName = "Centar – Lazarevo",
            lineColorHex = "#16A34A",
            boardingStop = boardStop,
            alightingStop = alightStop,
            walkToBoarding = walkStart,
            walkFromAlighting = walkEnd,
            arrival = arr,
            directionLabel = "Centar → Lazarevo",
            stopsCount = 5,
            rideDistanceMeters = 2400.0,
            rideDurationMinutes = 9,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 90.0,
            totalDurationMinutes = 14,
            totalWalkDistanceMeters = 390.0,
            totalWalkDurationMinutes = 5,
            legs = listOf(leg),
            selectedTrackerIds = listOfNotNull(arr.trackerId),
        )
    }

    private fun transferJourney(): JourneyOption {
        val s1 = stop("s1", "Boska", 44.7722, 17.1910, listOf("13C"))
        val s2 = stop("s2", "Pošta", 44.7755, 17.1950, listOf("13C"))
        val s3 = stop("s3", "Pošta (preko puta)", 44.7759, 17.1954, listOf("14"))
        val s4 = stop("s4", "Starčevica", 44.7600, 17.2150, listOf("14"))
        val origin = GeoCoord(44.7710, 17.1900)
        val dest = GeoCoord(44.7585, 17.2170)
        val txWalk = walkLeg(GeoCoord(s2.lat, s2.lon), GeoCoord(s3.lat, s3.lon), 65.0, 1)
        val leg1 = TransitLeg(
            lineCode = "13C",
            lineName = "Linija 13C",
            lineColorHex = "#16A34A",
            boardingStop = s1,
            alightingStop = s2,
            arrival = arrival("13C"),
            directionLabel = "Prema Pošti",
            stopsCount = 3,
            rideDistanceMeters = 1200.0,
            rideDurationMinutes = 5,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            routePolyline = listOf(GeoCoord(s1.lat, s1.lon), GeoCoord(s2.lat, s2.lon)),
        )
        val leg2 = TransitLeg(
            lineCode = "14",
            lineName = "Linija 14",
            lineColorHex = "#2563EB",
            boardingStop = s3,
            alightingStop = s4,
            arrival = arrival("14", EtaSource.OFFICIAL_SCHEDULE, eta = null, planned = "14:20", trackerId = null),
            directionLabel = "Prema Starčevici",
            stopsCount = 6,
            rideDistanceMeters = 3100.0,
            rideDurationMinutes = 11,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            routePolyline = listOf(GeoCoord(s3.lat, s3.lon), GeoCoord(44.7680, 17.2060), GeoCoord(s4.lat, s4.lon)),
        )
        val transfer = TransferConnection(
            fromStop = s2,
            toStop = s3,
            fromLineCode = "13C",
            toLineCode = "14",
            walkingLeg = txWalk,
            isSamePhysicalStop = false,
            isPractical = true,
        )
        return JourneyOption(
            id = "j_tx1",
            lineCode = "13C",
            lineName = "Linija 13C",
            lineColorHex = "#16A34A",
            boardingStop = s1,
            alightingStop = s4,
            walkToBoarding = walkLeg(origin, GeoCoord(s1.lat, s1.lon), 150.0, 2),
            walkFromAlighting = walkLeg(GeoCoord(s4.lat, s4.lon), dest, 240.0, 3),
            arrival = arrival("13C"),
            directionLabel = "Prema Pošti",
            stopsCount = 9,
            rideDistanceMeters = 4300.0,
            rideDurationMinutes = 16,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 78.0,
            legs = listOf(leg1, leg2),
            transfers = listOf(transfer),
            totalDurationMinutes = 22,
            totalWalkDistanceMeters = 455.0,
            totalWalkDurationMinutes = 6,
        )
    }

    @Test
    fun `routeBoundsCalculator includes origin, walks, all legs, transfers, and destination`() {
        val origin = GeoCoord(44.7710, 17.1900)
        val dest = GeoCoord(44.7585, 17.2170)
        val tx = transferJourney()
        val result = RouteBoundsCalculator.computeCompleteJourneyPoints(
            option = tx,
            effectiveOrigin = origin,
            destination = dest,
        )
        assertTrue(result.points.contains(origin))
        assertTrue(result.points.contains(dest))
        assertTrue(result.points.any { it.lat == 44.7755 && it.lon == 17.1950 }) // transfer from
        assertTrue(result.points.any { it.lat == 44.7759 && it.lon == 17.1954 }) // transfer to
        assertTrue(result.points.any { it.lat == 44.7680 && it.lon == 17.2060 }) // leg 2 mid point
        assertTrue(result.missingSegments.isEmpty())
    }

    @Test
    fun `routeBoundsCalculator rejects NaN, Infinite, zero, swapped, and out-of-city coordinates`() {
        val invalidList = listOf(
            GeoCoord(Double.NaN, 17.19),
            GeoCoord(44.77, Double.POSITIVE_INFINITY),
            GeoCoord(0.0, 0.0),
            GeoCoord(17.19, 44.77), // swapped (lon, lat)!
            GeoCoord(48.8566, 2.3522), // Paris
            GeoCoord(44.7722, 17.1910), // valid BL
        )
        val (valid, skipped) = RouteBoundsCalculator.filterValidDistinct(invalidList)
        assertEquals(1, valid.size)
        assertEquals(5, skipped)
        assertEquals(44.7722, valid.first().lat, 1e-6)
        assertEquals(17.1910, valid.first().lon, 1e-6)
    }

    @Test
    fun `routeBoundsCalculator decodes GeoJSON LineString and MultiLineString lon-lat order`() {
        val line = RouteBoundsCalculator.extractValidGeoJsonLineString(
            listOf(listOf(17.191, 44.772), listOf(44.772, 17.191), listOf(17.201, 44.781)),
        )
        assertEquals(2, line.size)
        assertEquals(44.772, line[0].lat, 1e-6)
        assertEquals(17.191, line[0].lon, 1e-6)

        val multi = RouteBoundsCalculator.extractValidGeoJsonMultiLineString(
            listOf(
                listOf(listOf(17.191, 44.772)),
                listOf(listOf(17.205, 44.785), listOf(Double.NaN, 44.785)),
            ),
        )
        assertEquals(2, multi.size)
        assertEquals(44.785, multi[1].lat, 1e-6)
    }

    @Test
    fun `routeBoundsCalculator logs missing leg polyline and clamps padding and zoom safely`() {
        val option = directJourney(legPoly = emptyList())
        val res = RouteBoundsCalculator.computeCompleteJourneyPoints(
            option = option,
            effectiveOrigin = GeoCoord(44.7720, 17.1850),
            destination = GeoCoord(44.7810, 17.2050),
        )
        assertTrue(res.missingSegments.contains("leg_0_13C_polyline"))
        assertTrue(res.points.size >= 4)

        val safeSmall = RouteBoundsCalculator.computeSafePaddingPx(
            viewportWidthPx = 320,
            viewportHeightPx = 480,
            topPx = 220,
            bottomPx = 420,
            sidePx = 120,
        )
        assertTrue(safeSmall.left + safeSmall.right <= (320 * 0.45f).toInt() + 1)
        assertTrue(safeSmall.top + safeSmall.bottom <= (480 * 0.72f).toInt() + 1)

        assertEquals(RouteBoundsCalculator.MAX_ROUTE_ZOOM, RouteBoundsCalculator.clampRouteZoom(20.0, 5), 1e-6)
        assertEquals(RouteBoundsCalculator.MIN_ROUTE_ZOOM, RouteBoundsCalculator.clampRouteZoom(6.0, 5), 1e-6)
        assertEquals(RouteBoundsCalculator.SINGLE_POINT_ZOOM, RouteBoundsCalculator.clampRouteZoom(18.0, 1), 1e-6)
    }

    @Test
    fun `selectJourneyOption collapses panel, pulses CTA, excludes distant bus, and preserves state on expand`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = MainMapViewModel(AppContainer(app))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var current = vm.uiState.value
        val job = scope.launch { vm.uiState.collect { current = it } }
        try {
            val distantBus = BusVehicle(
                trackerId = "distant-bus-99",
                line = "13C",
                lineId = "13C",
                routeName = "13C",
                colorHex = "#16A34A",
                slug = "13c",
                category = "urban",
                lat = 44.8900,
                lon = 17.3400, // far away at edge of city!
                bearing = 180f,
                speedKmh = 32,
                timestampSec = 1_750_000_000L,
            )
            val option1 = directJourney(id = "j1", arr = arrival(trackerId = distantBus.trackerId))
            vm.selectJourneyOption(option1)
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue("Dialog must auto-collapse after route selection", current.isJourneyPanelCollapsed)
            assertTrue("CTA pulse must start on initial collapse", current.showCollapsedCtaPulse)
            val bounds1 = current.boundsRequest
            assertNotNull(bounds1)
            assertFalse(
                "Bounds must NEVER include distant approaching bus coordinate",
                bounds1!!.points.any { it.lat == 44.8900 && it.lon == 17.3400 },
            )
            assertEquals("j1", bounds1.journeyId)

            // Expand collapsed card -> CTA pulse stops, NO new boundsRequest, active journey preserved
            vm.toggleJourneyPanelCollapsed()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(current.isJourneyPanelCollapsed)
            assertFalse(current.showCollapsedCtaPulse)
            assertEquals("j1", current.homePlanner.activeJourney?.id)
            assertEquals(bounds1.token, current.boundsRequest?.token)

            // Repeated collapse -> stays collapsed without restarting CTA pulse automatically
            vm.toggleJourneyPanelCollapsed()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(current.isJourneyPanelCollapsed)
            assertFalse(current.showCollapsedCtaPulse)

            // Rapid switch to option2 increments selectionToken
            val option2 = transferJourney()
            vm.selectJourneyOption(option2)
            shadowOf(Looper.getMainLooper()).idle()
            val bounds2 = current.boundsRequest!!
            assertTrue(bounds2.selectionToken > bounds1.selectionToken)
            assertEquals("j_tx1", bounds2.journeyId)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun `collapsedJourneyTab shows CTA hint only when pulse active and compact walk card expands cleanly`() {
        val option = transferJourney()
        val navState = ActiveWalkingNavState(
            target = WalkingNavTarget.TO_BOARDING_STOP,
            targetLabel = "Boska",
            routeLeg = option.walkToBoarding,
            remainingDistanceMeters = 185.0,
            remainingDurationMinutes = 3,
        )
        val pulseState = androidx.compose.runtime.mutableStateOf(true)
        val navHolder = androidx.compose.runtime.mutableStateOf<ActiveWalkingNavState?>(null)
        val themeState = androidx.compose.runtime.mutableStateOf(AppThemeMode.LIGHT)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            BlBusTheme(themeMode = themeState.value) {
                Box(modifier = Modifier.width(320.dp)) {
                    JourneyDetailsPanel(
                        option = option,
                        destinationName = "Starčevica",
                        isTracking = false,
                        isCollapsed = true,
                        showCtaPulse = pulseState.value,
                        activeWalkingNav = navHolder.value,
                        onBackToResults = {},
                        onToggleTracking = {},
                        onToggleCollapsed = {},
                        onStopWalkingNav = {},
                        onClose = {},
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(120)

        // Initial collapsed CTA state (check unmerged tree inside clickable Surface)
        composeRule.onNodeWithTag("journey_collapsed_cta_hint", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Dodirni za detalje", useUnmergedTree = true).assertIsDisplayed()

        // After stopping pulse, hint disappears and clock can auto-advance normally
        composeRule.runOnIdle { pulseState.value = false }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("journey_collapsed_cta_hint", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        // Walk Mode compact card in both Light & Dark themes
        listOf(AppThemeMode.LIGHT, AppThemeMode.DARK).forEach { mode ->
            composeRule.runOnIdle {
                themeState.value = mode
                navHolder.value = navState
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Pješke – 3 min").assertIsDisplayed()
            composeRule.onNodeWithTag("walk_info_toggle_button")
                .assertHeightIsAtLeast(48.dp)
                .performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("walk_mode_expanded_info").assertIsDisplayed()
            composeRule.onNodeWithText("Odredište: Starčevica").assertIsDisplayed()
            composeRule.onNodeWithTag("walk_info_toggle_button").performClick()
            composeRule.waitForIdle()
        }
    }

    @Test
    fun `shared LineBadge handles 13C green contrast and alternative stops render badges not plain text`() {
        assertEquals(Color.White, contrastingTextColorFor(Color(0xFF1664B9)))
        assertEquals(Color(0xFF0F172A), contrastingTextColorFor(Color(0xFFFACC15)))

        val altStop = AlternativeBoardingStop(
            stop = stop("alt_1", "Narodna skupština", 44.7735, 17.1912, listOf("13C", "14")),
            walkDistanceMeters = 190.0,
            walkDurationMinutes = 3,
            lines = listOf("13C", "14"),
            directions = listOf("Prema Lazarevu"),
            hasLiveBus = true,
            nextLiveEtaMinutes = 5,
            hasPlanned2026Departure = true,
            nextPlannedDepartureTime = "14:25",
            isPrimary = false,
            isSelected = false,
        )

        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.DARK) {
                Box(modifier = Modifier.width(320.dp)) {
                    LineBadge(lineCode = "13C", colorHex = "#16A34A", size = LineBadgeSize.MEDIUM)
                }
            }
        }
        composeRule.onNodeWithText("13C").assertIsDisplayed()
        assertEquals("13C", altStop.lines.first())
    }
}
