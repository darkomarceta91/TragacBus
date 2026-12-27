package com.example

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DestinationHistoryStore
import com.example.data.model.AlternativeBoardingStop
import com.example.data.model.AppThemeMode
import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DestinationResult
import com.example.data.model.DestinationSource
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.LineDisplayMode
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingSource
import com.example.di.AppContainer
import com.example.service.ArrivalEstimationService
import com.example.service.EtaCalibrationTracker
import com.example.service.JourneyPlannerService
import com.example.service.RouteAnalysisService
import com.example.service.StopMatchingService
import com.example.service.WalkingDirectionsService
import com.example.data.model.ActiveBusTrackingState
import com.example.data.model.EtaConfidence
import com.example.data.model.EtaStatus
import com.example.data.model.StopArrivalStatus
import com.example.data.model.StopLineGroup
import com.example.data.model.TrackedBusArrival
import com.example.ui.map.CompassMode
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.components.ActiveTrackingPanel
import com.example.ui.map.components.JourneyResultsSheet
import com.example.ui.map.components.MapControlsStack
import com.example.ui.map.components.MapMyLocationButton
import com.example.ui.map.components.StopArrivalsSheet
import com.example.ui.theme.BlBusTheme
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BlBusDoradaEnhancementsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences(DestinationHistoryStore.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun makeVehicle(
        trackerId: String,
        line: String,
        lat: Double,
        lon: Double,
        timestampSec: Long,
        bearing: Float? = 0f,
    ): BusVehicle = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        routeName = "Linija $line",
        colorHex = "#1664B9",
        slug = line.lowercase(),
        category = "gradska",
        lat = lat,
        lon = lon,
        bearing = bearing,
        timestampSec = timestampSec,
    )

    // --- Requirement 1: ETA Accuracy & Online Calibration ---

    @Test
    fun etaCalibrationTracker_ignoresUnderMinSamplesAndAdjustsAfterReliableArrivals() {
        val tracker = EtaCalibrationTracker(minSamplesForAdjustment = 3)
        // 2 reliable arrivals -> should still return neutral 1.0
        tracker.recordPrediction("t1", "7", "stop_a", predictedSeconds = 360.0, distanceMeters = 900.0, recordedAtSec = 1000L, isReliable = true)
        assertTrue(tracker.recordActualArrival("t1", "7", "stop_a", arrivedAtSec = 1240L)) // 240s vs 360s (0.67 ratio)
        tracker.recordPrediction("t2", "7", "stop_a", predictedSeconds = 360.0, distanceMeters = 900.0, recordedAtSec = 2000L, isReliable = true)
        assertTrue(tracker.recordActualArrival("t2", "7", "stop_a", arrivedAtSec = 2240L))
        assertEquals(
            "Calibration must remain neutral (1.0) with fewer than 3 samples",
            1.0,
            tracker.getCalibrationFactor("7", "stop_a"),
            0.001,
        )

        // 3rd reliable arrival -> activates EWMA adjustment < 1.0
        tracker.recordPrediction("t3", "7", "stop_a", predictedSeconds = 360.0, distanceMeters = 900.0, recordedAtSec = 3000L, isReliable = true)
        assertTrue(tracker.recordActualArrival("t3", "7", "stop_a", arrivedAtSec = 3240L))
        val factor = tracker.getCalibrationFactor("7", "stop_a")
        assertTrue("Expected factor < 1.0 (actual faster than predicted), got $factor", factor < 1.0)
        assertTrue("Factor must remain strictly bounded >= 0.65, got $factor", factor >= 0.65)
    }

    @Test
    fun eta_excludesOldStationarySamplesAndRejectsGpsOutlierJump() {
        val nowSec = 1_750_000_000L
        val routePts = listOf(
            GeoCoord(44.7600, 17.1900),
            GeoCoord(44.7650, 17.1900),
            GeoCoord(44.7700, 17.1900),
            GeoCoord(44.7750, 17.1900),
        )
        val boardingStop = BusStop(id = "st_target", name = "Centar", lat = 44.7750, lon = 17.1900, lines = listOf("7"))
        val route = BusRoute(
            code = "7",
            name = "Linija 7",
            colorHex = "#1664B9",
            slug = "7",
            category = "gradska",
            ways = listOf(RouteWaySegment("seg_nb", "Centar", routePts)),
            stops = listOf(
                BusStop(id = "st_start", name = "Start", lat = 44.7600, lon = 17.1900, lines = listOf("7")),
                boardingStop,
            ),
            hasGpsCoverage = true,
        )

        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        // Feed old stationary dwell + normal ~9.6 m/s cruising + 1 sudden outlier jump
        val samples = listOf(
            makeVehicle("bus_7_a", "7", 44.7600, 17.1900, nowSec - 120L),
            makeVehicle("bus_7_a", "7", 44.7600, 17.1900, nowSec - 105L),
            makeVehicle("bus_7_a", "7", 44.7600, 17.1900, nowSec - 90L),
            makeVehicle("bus_7_a", "7", 44.7610, 17.1900, nowSec - 75L),
            makeVehicle("bus_7_a", "7", 44.7623, 17.1900, nowSec - 60L),
            makeVehicle("bus_7_a", "7", 44.7636, 17.1900, nowSec - 45L),
            makeVehicle("bus_7_a", "7", 44.7675, 17.1900, nowSec - 42L), // sudden outlier jump (~140 m/s)
            makeVehicle("bus_7_a", "7", 44.7649, 17.1900, nowSec - 30L),
            makeVehicle("bus_7_a", "7", 44.7662, 17.1900, nowSec - 15L),
            makeVehicle("bus_7_a", "7", 44.7675, 17.1900, nowSec),
        )
        samples.forEach { arrivalService.recordVehicles(listOf(it)) }

        val arrivals = arrivalService.estimateArrivalsForStop(boardingStop, listOf(route), listOf(samples.last()), ArrivalSortMode.BY_TIME)
        val eta = arrivals.firstOrNull { it.trackerId == "bus_7_a" }
        assertNotNull("Expected ETA for approaching bus", eta)
        assertEquals(EtaSource.LIVE_GPS_ESTIMATE, eta!!.source)
        // Remaining ~835m at ~9.6 m/s ≈ 1.4 min -> should be 1..3 min, NOT inflated by old dwell
        assertTrue("ETA should reflect active cruising speed (~1-3 min), got ${eta.etaMinutes}", (eta.etaMinutes ?: 99) in 1..3)
    }

    @Test
    fun eta_staleVehicleNeverProducesLiveEta() {
        val nowSec = 1_750_000_000L
        val stop = BusStop(id = "st1", name = "Centar", lat = 44.7700, lon = 17.1900, lines = listOf("7"))
        val route = BusRoute(
            code = "7",
            name = "Linija 7",
            colorHex = "#1664B9",
            slug = "7",
            category = "gradska",
            ways = listOf(RouteWaySegment("s1", "Centar", listOf(GeoCoord(44.7650, 17.1900), GeoCoord(44.7700, 17.1900)))),
            stops = listOf(stop),
            hasGpsCoverage = true,
        )
        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        val v1 = makeVehicle("stale_1", "7", 44.7670, 17.1900, nowSec - 620L)
        val v2 = makeVehicle("stale_1", "7", 44.7680, 17.1900, nowSec - 600L) // 10 min old
        arrivalService.recordVehicles(listOf(v1))
        arrivalService.recordVehicles(listOf(v2))

        val result = arrivalService.evaluateSingleVehicleForStop("stale_1", "7", stop, route, listOf(v2), nowSec)
        assertNotNull(result)
        assertTrue("Stale vehicle must be flagged isStale", result!!.isStale)
        assertEquals(LiveTrackingStatus.STALE_DATA, result.trackingStatus)
    }

    // --- Requirement 2: GPS Button Square Geometry on Narrow Phone ---

    @Test
    fun gpsButton_staysSquare50dpOnNarrow320dpPhoneWithLongWarningChip() {
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                Row(
                    modifier = Modifier.width(320.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Senzor orijentacije nije dostupan na uređaju — kompas koristi GPS smjer kretanja.")
                    }
                    MapMyLocationButton(
                        hasPermission = true,
                        isGpsActive = true,
                        onClick = {},
                    )
                }
            }
        }
        val bounds = composeRule.onNodeWithTag("my_location_button")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val width = bounds.right - bounds.left
        val height = bounds.bottom - bounds.top
        assertTrue("GPS button width must be >= 48dp (was $width)", width >= 48.dp)
        assertTrue("GPS button must be square (w=$width, h=$height)", abs((width - height).value) <= 2f)
    }

    // --- Requirement 3: Passed Bus Detection & Recovery ---

    @Test
    fun passedStop_detectsMatchingDirectionPastStopAndDoesNotFlagCloseOrOppositeSide() {
        val nowSec = 1_750_000_000L
        // Right-hand traffic (Banja Luka): northbound uses EAST curb (right side), southbound uses WEST curb (right side).
        val nbWay = RouteWaySegment(
            segmentId = "nb",
            directionHint = "Sjever",
            points = listOf(
                GeoCoord(44.7600, 17.1906),
                GeoCoord(44.7650, 17.1906),
                GeoCoord(44.7700, 17.1906),
            ),
        )
        val sbWay = RouteWaySegment(
            segmentId = "sb",
            directionHint = "Jug",
            points = listOf(
                GeoCoord(44.7700, 17.1900),
                GeoCoord(44.7650, 17.1900),
                GeoCoord(44.7600, 17.1900),
            ),
        )
        val nbStop = BusStop(id = "stop_nb", name = "Kralja Petra", lat = 44.7650, lon = 17.1906, lines = listOf("7"), directionHint = "Sjever")
        val sbStop = BusStop(id = "stop_sb", name = "Kralja Petra", lat = 44.7650, lon = 17.1900, lines = listOf("7"), directionHint = "Jug")
        val route = BusRoute(
            code = "7",
            name = "Linija 7",
            colorHex = "#1664B9",
            slug = "7",
            category = "gradska",
            ways = listOf(nbWay, sbWay),
            stops = listOf(nbStop, sbStop),
            hasGpsCoverage = true,
        )

        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        // Vehicle moving north on EAST curb, already ~180m past nbStop
        val p1 = makeVehicle("bus_passed", "7", 44.7640, 17.1906, nowSec - 30L, bearing = 0f)
        val p2 = makeVehicle("bus_passed", "7", 44.7652, 17.1906, nowSec - 15L, bearing = 0f)
        val p3 = makeVehicle("bus_passed", "7", 44.7666, 17.1906, nowSec, bearing = 0f)
        arrivalService.recordVehicles(listOf(p1))
        arrivalService.recordVehicles(listOf(p2))
        arrivalService.recordVehicles(listOf(p3))

        // Vehicle stopped right at nbStop (~11m past)
        val c1 = makeVehicle("bus_at_stop", "7", 44.7649, 17.1906, nowSec - 20L, bearing = 0f)
        val c2 = makeVehicle("bus_at_stop", "7", 44.7651, 17.1906, nowSec, bearing = 0f)
        arrivalService.recordVehicles(listOf(c1))
        arrivalService.recordVehicles(listOf(c2))

        val passedEval = arrivalService.evaluateSingleVehicleForStop("bus_passed", "7", nbStop, route, listOf(p3), nowSec)
        assertNotNull(passedEval)
        assertEquals("Vehicle 180m past matching stop must be PASSED_STOP", LiveTrackingStatus.PASSED_STOP, passedEval!!.trackingStatus)

        val closeEval = arrivalService.evaluateSingleVehicleForStop("bus_at_stop", "7", nbStop, route, listOf(c2), nowSec)
        assertNotNull(closeEval)
        assertFalse("Vehicle only ~11m from stop must NOT be PASSED_STOP", closeEval!!.trackingStatus == LiveTrackingStatus.PASSED_STOP)

        val oppositeEval = arrivalService.evaluateSingleVehicleForStop("bus_passed", "7", sbStop, route, listOf(p3), nowSec)
        assertNotNull(oppositeEval)
        assertFalse("Northbound passed bus must NOT mark opposite-side stop PASSED_STOP", oppositeEval!!.trackingStatus == LiveTrackingStatus.PASSED_STOP)
    }

    @Test
    fun passedStopRecovery_returnsSeparateLiveCandidateExcludingPassedVehicle() {
        val nowSec = 1_750_000_000L
        val nbWay = RouteWaySegment(
            segmentId = "nb",
            directionHint = "Sjever",
            points = listOf(GeoCoord(44.7600, 17.1900), GeoCoord(44.7650, 17.1900), GeoCoord(44.7700, 17.1900)),
        )
        val stop = BusStop(id = "stop_nb", name = "Kralja Petra", lat = 44.7650, lon = 17.1900, lines = listOf("7"))
        val route = BusRoute("7", "Linija 7", "#1664B9", "7", "gradska", listOf(nbWay), listOf(stop), hasGpsCoverage = true)

        val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        val passedOld1 = makeVehicle("bus_old", "7", 44.7640, 17.1900, nowSec - 30L, bearing = 0f)
        val passedOld2 = makeVehicle("bus_old", "7", 44.7666, 17.1900, nowSec, bearing = 0f)
        val next1 = makeVehicle("bus_next", "7", 44.7608, 17.1900, nowSec - 20L, bearing = 0f)
        val next2 = makeVehicle("bus_next", "7", 44.7620, 17.1900, nowSec, bearing = 0f)
        arrivalService.recordVehicles(listOf(passedOld1, next1))
        arrivalService.recordVehicles(listOf(passedOld2, next2))

        val recovery = arrivalService.findNextDepartureRecovery("7", route, stop, "bus_old", listOf(passedOld2, next2), nowSec)
        assertNotNull("Expected separate live candidate approaching stop", recovery.liveCandidate)
        assertEquals("bus_next", recovery.liveCandidate!!.trackerId)
    }

    // --- Requirement 5: Local Destination History & Favorites ---

    @Test
    fun destinationHistoryStore_persistsDeduplicatesReordersRenamesAndRemoves() {
        var fakeClock = 1000L
        val store1 = DestinationHistoryStore(context, nowMsProvider = { fakeClock++ })
        val boska = DestinationResult("d_boska", "RK Boska", "Trg Krajine 2", 44.7720, 17.1910, source = DestinationSource.GEOCODED_OSM)
        val ukc = DestinationResult("d_ukc", "UKC Paprikovac", "12 beba bb", 44.7830, 17.1810, source = DestinationSource.GEOCODED_OSM)
        val boskaDup = DestinationResult("d_boska_2", "RK Boska", "Trg Krajine", 44.7721, 17.1910, source = DestinationSource.GEOCODED_OSM)

        store1.recordRecent(boska)
        store1.recordRecent(ukc)
        store1.recordRecent(boskaDup) // same name within ~11m -> deduplicated & bumped to top

        // Fresh instance simulating app restart
        val store2 = DestinationHistoryStore(context, nowMsProvider = { fakeClock++ })
        val recents = store2.getRecents()
        assertEquals(2, recents.size)
        assertEquals("RK Boska", recents[0].name)
        assertEquals("UKC Paprikovac", recents[1].name)

        store2.saveFavorite(ukc)
        store2.renameFavorite("d_ukc", "Posao")
        val favs = store2.getFavorites()
        assertEquals(1, favs.size)
        assertEquals("Posao", favs[0].displayName)

        store2.removeRecent(recents[0].id)
        assertEquals(1, store2.getRecents().size)

        store2.removeFavorite("d_ukc")
        assertTrue(store2.getFavorites().isEmpty())
    }

    // --- Requirement 4 & 7: Walk View Recenter & Temporary Route Preview Restore ---

    @Test
    fun routePreview_restoresExactPriorStatesAcrossAllCombinationsAndGuardsOwnership() = runTest {
        val container = AppContainer(context)
        container.mapPreferences.setLineDisplayMode(LineDisplayMode.ALL)
        container.mapPreferences.setSelectedLines(emptySet())
        val vm = MainMapViewModel(container)
        val collector = launch(UnconfinedTestDispatcher()) { vm.uiState.collect {} }

        // 1. ALL -> preview 7 -> X -> ALL
        assertEquals(LineDisplayMode.ALL, vm.uiState.value.lineDisplayMode)
        vm.showTemporaryRoutePreview("7", "bus_details")
        assertEquals(LineDisplayMode.SELECTED, vm.uiState.value.lineDisplayMode)
        assertEquals(setOf("7"), vm.uiState.value.selectedLines)
        // Must NOT overwrite persistent mapPreferences!
        assertEquals(LineDisplayMode.ALL, container.mapPreferences.getLineDisplayMode())
        assertTrue(vm.dismissRoutePreview("bus_details"))
        assertEquals(LineDisplayMode.ALL, vm.uiState.value.lineDisplayMode)
        assertTrue(vm.uiState.value.selectedLines.isEmpty())

        // 2. Clean (SELECTED, empty) -> preview 7 -> X -> clean
        vm.applyLineFilter(LineDisplayMode.SELECTED, emptySet(), true, true, true)
        vm.showTemporaryRoutePreview("7", "bus_details")
        assertEquals(setOf("7"), vm.uiState.value.selectedLines)
        vm.dismissRoutePreview("bus_details")
        assertEquals(LineDisplayMode.SELECTED, vm.uiState.value.lineDisplayMode)
        assertTrue(vm.uiState.value.selectedLines.isEmpty())

        // 3. Single {14} -> preview 7 -> switch preview 9 -> X -> {14}
        vm.applyLineFilter(LineDisplayMode.SELECTED, setOf("14"), true, true, true)
        val tok1 = vm.showTemporaryRoutePreview("7", "bus_details")
        val tok2 = vm.showTemporaryRoutePreview("9", "bus_details")
        assertEquals(setOf("9"), vm.uiState.value.selectedLines)
        assertFalse(vm.dismissRoutePreview("bus_details", tok1))
        assertFalse(vm.dismissRoutePreview("stop_arrivals", tok2))
        assertTrue(vm.dismissRoutePreview("bus_details", tok2))
        assertEquals(setOf("14"), vm.uiState.value.selectedLines)

        // 4. Multi {7, 14} -> preview 9 -> X -> {7, 14}
        vm.applyLineFilter(LineDisplayMode.SELECTED, setOf("7", "14"), true, true, true)
        vm.showTemporaryRoutePreview("9", "stop_arrivals")
        assertEquals(setOf("9"), vm.uiState.value.selectedLines)
        vm.dismissRoutePreview("stop_arrivals")
        assertEquals(setOf("7", "14"), vm.uiState.value.selectedLines)

        collector.cancel()
    }

    @Test
    fun restoreWalkView_resetsAutoFollowPauseAndRequestsFollowHeading() = runTest {
        val container = AppContainer(context)
        val vm = MainMapViewModel(container)
        val collector = launch(UnconfinedTestDispatcher()) { vm.uiState.collect {} }

        val prevRecenter = vm.uiState.value.recenterRequestToken
        val prevCompass = vm.uiState.value.compassModeToken
        vm.restoreWalkView()
        val state = vm.uiState.value
        assertFalse(state.isAutoFollowPaused)
        assertEquals(CompassMode.FOLLOW_HEADING, state.compassMode)
        assertTrue(state.recenterRequestToken > prevRecenter)
        assertEquals("restoreWalkView triggers a single recenter animation without competing compass toggle", prevCompass, state.compassModeToken)

        collector.cancel()
    }

    // --- Requirement 8: Alternative Nearby Boarding Stops ---

    @Test
    fun alternativeBoardingStops_sortsByWalkDistanceAndPreservesOppositeSidesSeparately() {
        val nowSec = 1_750_000_000L
        val origin = GeoCoord(44.7700, 17.1900)
        val stopA = BusStop("stop_west", "Trg", 44.7705, 17.1900, listOf("7"), "Sjever")
        val stopAOpp = BusStop("stop_east", "Trg", 44.7705, 17.1908, listOf("7"), "Jug")
        val stopFar = BusStop("stop_far", "Pozorište", 44.7730, 17.1900, listOf("14"), "Centar")
        val route7 = BusRoute(
            code = "7", name = "Linija 7", colorHex = "#1664B9", slug = "7", category = "gradska",
            ways = listOf(RouteWaySegment("s7", "Sjever", listOf(GeoCoord(44.7690, 17.1900), GeoCoord(44.7750, 17.1900)))),
            stops = listOf(stopA, stopAOpp),
            hasGpsCoverage = true,
        )
        val route14 = BusRoute(
            code = "14", name = "Linija 14", colorHex = "#14B8A6", slug = "14", category = "gradska",
            ways = listOf(RouteWaySegment("s14", "Centar", listOf(GeoCoord(44.7720, 17.1900), GeoCoord(44.7760, 17.1900)))),
            stops = listOf(stopFar),
            hasGpsCoverage = false,
        )
        val analysis = RouteAnalysisService()
        val planner = JourneyPlannerService(
            routeAnalysisService = analysis,
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = WalkingDirectionsService(),
            arrivalEstimationService = ArrivalEstimationService(nowEpochSecProvider = { nowSec }),
            scheduleService = null,
        )
        val alts = planner.findNearbyAlternativeBoardingStops(
            origin = origin,
            primaryStopId = stopA.id,
            routes = listOf(route7, route14),
            vehicles = emptyList(),
        )
        assertEquals("Opposite-side twin stops must remain distinct entries", 3, alts.size)
        assertEquals("stop_west", alts[0].stop.id)
        assertTrue(alts[0].isPrimary)
        assertEquals("stop_east", alts[1].stop.id)
        assertFalse(alts[1].isPrimary)
        assertEquals("stop_far", alts[2].stop.id)
        assertFalse("No LIVE vehicle should not flag hasLiveBus", alts[2].hasLiveBus)
        assertTrue("Sorted by walk distance", alts[0].walkDistanceMeters <= alts[1].walkDistanceMeters && alts[1].walkDistanceMeters <= alts[2].walkDistanceMeters)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
    fun journeyResultsSheet_rendersCollapsibleAlternativeStopsSectionAndInvokesCallback() {
        val stopPrimary = BusStop("s_primary", "Boska", 44.7720, 17.1910, listOf("7"), "Sjever")
        val stopAlt = BusStop("s_alt", "Pošta", 44.7730, 17.1915, listOf("14"), "Centar")
        val walk = WalkingLeg(
            from = GeoCoord(44.771, 17.191),
            to = GeoCoord(44.772, 17.191),
            distanceMeters = 120.0,
            durationMinutes = 2,
            polyline = listOf(GeoCoord(44.771, 17.191), GeoCoord(44.772, 17.191)),
            source = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
        )
        val dummyOpt = JourneyOption(
            id = "opt1",
            lineCode = "7",
            lineName = "Linija 7",
            lineColorHex = "#1664B9",
            directionLabel = "Sjever",
            boardingStop = stopPrimary,
            alightingStop = stopAlt,
            walkToBoarding = walk,
            walkFromAlighting = walk,
            arrival = StopArrival(
                id = "arr_1",
                lineCode = "7",
                lineColorHex = "#1664B9",
                destination = "UKC",
                direction = "Sjever",
                etaMinutes = 4,
                scheduledTime = null,
                source = EtaSource.LIVE_GPS_ESTIMATE,
                trackerId = "b1",
                isStale = false,
            ),
            rideDistanceMeters = 900.0,
            rideDurationMinutes = 4,
            stopsCount = 2,
            totalDurationMinutes = 12,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 100.0,
        )
        val altList = listOf(
            AlternativeBoardingStop(stopPrimary, 120.0, 2, listOf("7"), listOf("Sjever"), hasLiveBus = true, nextLiveEtaMinutes = 4, isPrimary = true, isSelected = true),
            AlternativeBoardingStop(stopAlt, 240.0, 3, listOf("14"), listOf("Centar"), hasPlanned2026Departure = true, nextPlannedDepartureTime = "14:30"),
        )
        var pickedStopId: String? = null
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                JourneyResultsSheet(
                    destinationName = "UKC",
                    options = listOf(dummyOpt),
                    onSelectOption = {},
                    onDismiss = {},
                    alternativeStops = altList,
                    selectedAlternativeStopId = stopPrimary.id,
                    onSelectAlternativeStop = { pickedStopId = it.stop.id },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("alt_stops_toggle_header", useUnmergedTree = true).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("alt_stop_row_s_alt", useUnmergedTree = true).performScrollTo().performClick()
        assertEquals("s_alt", pickedStopId)
    }

    @Test
    fun etaCalibration_usesRawBaselineSoPersistentOverestimateConvergesDownward() {
        val tracker = EtaCalibrationTracker()
        val now = 1_750_000_000L
        // Record several raw 420s (7 min) predictions that actually arrived in 120s (2 min)
        repeat(5) { idx ->
            val t0 = now + idx * 600L
            tracker.recordPrediction(
                trackerId = "bus_$idx",
                lineCode = "7",
                stopId = "stop_a",
                predictedSeconds = 420.0,
                distanceMeters = 1800.0,
                recordedAtSec = t0,
                isReliable = true,
            )
            tracker.recordActualArrival(
                trackerId = "bus_$idx",
                lineCode = "7",
                stopId = "stop_a",
                arrivedAtSec = t0 + 120L,
            )
        }
        val factor = tracker.getCalibrationFactor("7", "stop_a")
        assertTrue("Expected downward calibration factor < 0.75, got $factor", factor < 0.75)
        val diag = tracker.getStatForCorridor("7", "stop_a")
        assertNotNull("Expected calibration stats summary to be populated", diag)
        assertEquals("Expected sample count = 5", 5, diag!!.sampleCount)
    }

    @Test
    fun destinationHistory_preservesDistinctOppositeSideStopsWithSameName() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = DestinationHistoryStore(
            context = context,
            prefsName = "test_dest_history_opposite",
        )
        context.getSharedPreferences("test_dest_history_opposite", Context.MODE_PRIVATE).edit().clear().commit()

        val stopNorth = BusStop("s_north", "Boska", 44.77200, 17.19100, listOf("7"), "Sjever")
        val stopSouth = BusStop("s_south", "Boska", 44.77210, 17.19105, listOf("7"), "Jug")
        val resNorth = DestinationResult(
            id = "d_north",
            name = "Boska",
            address = "Centar",
            lat = stopNorth.lat,
            lon = stopNorth.lon,
            source = DestinationSource.BUS_STOP,
            stop = stopNorth,
        )
        val resSouth = DestinationResult(
            id = "d_south",
            name = "Boska",
            address = "Centar",
            lat = stopSouth.lat,
            lon = stopSouth.lon,
            source = DestinationSource.BUS_STOP,
            stop = stopSouth,
        )

        store.recordRecent(resNorth)
        val recents = store.recordRecent(resSouth)
        assertEquals("Opposite-side stops with distinct stopIds must not be deduplicated", 2, recents.size)

        store.saveFavorite(resNorth, customLabel = "Boska Sjever")
        val favs = store.saveFavorite(resSouth, customLabel = "Boska Jug")
        assertEquals("Opposite-side favorite stops must remain distinct", 2, favs.size)
        assertTrue(store.isFavorite(resNorth))
        assertTrue(store.isFavorite(resSouth))
    }

    @Test
    fun routePreviewStack_overlappingDialogsRestoreBaseStateAndFilterClearsStack() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val container = AppContainer(context)
        val vm = MainMapViewModel(container)
        val collector = launch(UnconfinedTestDispatcher()) { vm.uiState.collect {} }

        vm.applyLineFilter(
            mode = LineDisplayMode.SELECTED,
            selectedLines = setOf("14", "17"),
            showRouteLines = true,
            showStops = true,
            showBuses = false,
        )
        val tokenA = vm.showTemporaryRoutePreview("7", owner = "stop_arrivals")
        assertEquals(setOf("7"), vm.uiState.value.selectedLines)

        val tokenB = vm.showTemporaryRoutePreview("10", owner = "bus_details")
        assertEquals(setOf("10"), vm.uiState.value.selectedLines)

        // Closing non-top owner A collapses its snapshot upward into B
        assertTrue(vm.dismissRoutePreview("stop_arrivals", token = tokenA))
        assertEquals("Top dialog B preview stays active", setOf("10"), vm.uiState.value.selectedLines)

        // Closing B restores the original base state (14, 17, showBuses=false)
        assertTrue(vm.dismissRoutePreview("bus_details", token = tokenB))
        assertEquals(LineDisplayMode.SELECTED, vm.uiState.value.lineDisplayMode)
        assertEquals(setOf("14", "17"), vm.uiState.value.selectedLines)
        assertFalse(vm.uiState.value.showBuses)

        // Confirming LineFilter supersedes any open temporary preview
        val tokenC = vm.showTemporaryRoutePreview("19", owner = "stop_arrivals")
        vm.applyLineFilter(
            mode = LineDisplayMode.ALL,
            selectedLines = emptySet(),
            showRouteLines = true,
            showStops = true,
            showBuses = true,
        )
        assertFalse("Preview stack should be cleared after applyLineFilter", vm.dismissRoutePreview("stop_arrivals", token = tokenC))
        assertEquals(LineDisplayMode.ALL, vm.uiState.value.lineDisplayMode)

        collector.cancel()
    }

    @Test
    fun journeyPlanner_requiredBoardingStopIdStrictlyPinsStopNeverDrifts() {
        val nowSec = 1_750_000_000L
        val origin = GeoCoord(44.7700, 17.1900)
        val dest = GeoCoord(44.7820, 17.1900)
        val stopNear = BusStop("stop_near", "Trg", 44.7702, 17.1900, listOf("7"), "Sjever")
        val stopAlt = BusStop("stop_alt", "Pošta", 44.7720, 17.1900, listOf("7"), "Sjever")
        val stopDest = BusStop("stop_dest", "UKC", 44.7820, 17.1900, listOf("7"), "Sjever")
        val route7 = BusRoute(
            code = "7", name = "Linija 7", colorHex = "#1664B9", slug = "7", category = "gradska",
            ways = listOf(RouteWaySegment("s7", "Sjever", listOf(GeoCoord(44.7690, 17.1900), GeoCoord(44.7830, 17.1900)))),
            stops = listOf(stopNear, stopAlt, stopDest),
            hasGpsCoverage = true,
        )
        val vehicle = BusVehicle(
            trackerId = "b1",
            line = "7",
            lineId = "7",
            routeName = "Linija 7",
            colorHex = "#1664B9",
            slug = "7",
            category = "gradska",
            lat = 44.7692,
            lon = 17.1900,
            bearing = 0f,
            timestampSec = nowSec - 5L,
            speedKmh = 25,
        )
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = WalkingDirectionsService(),
            arrivalEstimationService = ArrivalEstimationService(nowEpochSecProvider = { nowSec }),
            scheduleService = null,
        )
        val pinned = planner.planJourneys(
            origin = origin,
            destination = dest,
            routes = listOf(route7),
            vehicles = listOf(vehicle),
            config = JourneyPlannerService.PlannerConfig(
                requiredBoardingStopId = stopAlt.id,
                requireActiveBus = false,
            ),
        )
        assertTrue("Expected at least one pinned journey", pinned.isNotEmpty())
        assertTrue(pinned.all { it.boardingStop.id == stopAlt.id })
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
    fun stopArrivalsSheet_hasCloseButtonAndShowsHonestLowConfidenceEta() {
        val stop = BusStop("s1", "Boska", 44.7720, 17.1910, listOf("7"), "Sjever")
        val route = BusRoute("7", "Linija 7", "#1664B9", "7", "gradska", emptyList(), listOf(stop), hasGpsCoverage = true)
        val lowFarBus = TrackedBusArrival(
            vehicle = BusVehicle(
                trackerId = "v_far",
                line = "7",
                lineId = "7",
                routeName = "Linija 7",
                colorHex = "#1664B9",
                slug = "7",
                category = "gradska",
                lat = 44.7600,
                lon = 17.1910,
                bearing = 0f,
                timestampSec = 1_750_000_000L,
            ),
            lineCode = "7",
            lineColorHex = "#1664B9",
            directionLabel = "Sjever",
            etaMinutes = 12,
            distanceMeters = 2400.0,
            source = EtaSource.LIVE_GPS_ESTIMATE,
            etaStatus = EtaStatus.ESTIMATED,
            dataAgeSec = 10L,
            isStale = false,
            trackingStatus = LiveTrackingStatus.LIVE,
            isApproachingStop = true,
            arrivalStatus = StopArrivalStatus.APPROACHING_STOP,
            etaConfidence = EtaConfidence.LOW,
            isLowConfidence = true,
        )
        var dismissed = false
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                StopArrivalsSheet(
                    stop = stop,
                    routes = listOf(route),
                    lineGroups = listOf(
                        StopLineGroup(
                            lineCode = "7",
                            lineName = "Linija 7",
                            lineColorHex = "#1664B9",
                            directionLabel = "Sjever",
                            buses = listOf(lowFarBus),
                            arrivalStatus = StopArrivalStatus.APPROACHING_STOP,
                        )
                    ),
                    sortMode = ArrivalSortMode.BY_TIME,
                    onSortModeChange = {},
                    onLineClick = {},
                    onBusClick = { _, _ -> },
                    onDismiss = { dismissed = true },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Vrijeme dolaska nije pouzdano dostupno", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("stop_arrivals_close_button", useUnmergedTree = true).performClick()
        assertTrue("Expected X button to dismiss StopArrivalsSheet", dismissed)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
    fun activeTrackingPanel_lowConfidenceOver3MinShowsHonestMessageNotSoon() {
        val stop = BusStop("s1", "Boska", 44.7720, 17.1910, listOf("7"), "Sjever")
        val tracking = ActiveBusTrackingState(
            trackerId = "v1",
            lineCode = "7",
            lineName = "Linija 7",
            lineColorHex = "#1664B9",
            stop = stop,
            vehicle = BusVehicle(
                trackerId = "v1",
                line = "7",
                lineId = "7",
                routeName = "Linija 7",
                colorHex = "#1664B9",
                slug = "7",
                category = "gradska",
                lat = 44.7600,
                lon = 17.1910,
                bearing = 0f,
                timestampSec = 1_750_000_000L,
            ),
            directionLabel = "Sjever",
            distanceMeters = 2000.0,
            etaMinutes = 11,
            etaSource = EtaSource.LIVE_GPS_ESTIMATE,
            etaStatus = EtaStatus.ESTIMATED,
            dataAgeSec = 10L,
            trackingStatus = LiveTrackingStatus.LIVE,
            isApproachingStop = true,
            userDistanceToStopMeters = 120.0,
            isUserLocationAvailable = true,
            isUserLocationStale = false,
            lastUpdatedEpochSec = 1_750_000_000L,
            etaConfidence = EtaConfidence.LOW,
            isLowConfidence = true,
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
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("tracking_eta_low_confidence", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("—", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
    fun journeyResultsSheet_rendersAlternativeStopsEvenWhenOptionsEmpty() {
        val stopAlt = BusStop("s_alt", "Pošta", 44.7730, 17.1915, listOf("14"), "Centar")
        val altList = listOf(
            AlternativeBoardingStop(stopAlt, 240.0, 3, listOf("14"), listOf("Centar"), hasPlanned2026Departure = true, nextPlannedDepartureTime = "14:30"),
        )
        var pickedStopId: String? = null
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                JourneyResultsSheet(
                    destinationName = "UKC",
                    options = emptyList(),
                    onSelectOption = {},
                    onDismiss = {},
                    alternativeStops = altList,
                    onSelectAlternativeStop = { pickedStopId = it.stop.id },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("alt_stops_toggle_header", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("alt_stop_row_s_alt", useUnmergedTree = true).performClick()
        assertEquals("s_alt", pickedStopId)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w320dp-h640dp-mdpi")
    fun mapControlsStack_withMyLocationButtonStaysSquare50dp() {
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                Row(
                    modifier = Modifier.width(320.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    Text("Upozorenje: dug tekst o GPS statusu", modifier = Modifier.weight(1f))
                    MapControlsStack(
                        is3DTiltEnabled = true,
                        onToggleTilt = {},
                        bearingDegrees = 0f,
                        onResetNorth = {},
                        showMyLocationButton = true,
                        hasLocationPermission = true,
                        isGpsActive = true,
                        onMyLocationClick = {},
                    )
                }
            }
        }
        val bounds = composeRule.onNodeWithTag("my_location_button", useUnmergedTree = true)
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        val widthDp = (bounds.right - bounds.left).value
        val heightDp = (bounds.bottom - bounds.top).value
        assertTrue("Expected ~50dp width, got $widthDp", abs(widthDp - 50f) <= 2f)
        assertTrue("Expected ~50dp height, got $heightDp", abs(heightDp - 50f) <= 2f)
    }
}
