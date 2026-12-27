package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AppThemeMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.LocationState
import com.example.data.model.RouteMatchCandidate
import com.example.data.model.RouteWaySegment
import com.example.data.model.ScheduleDate
import com.example.data.model.ScheduleDateTime
import com.example.data.model.ScheduleRegime
import com.example.data.model.ServiceDayType
import com.example.data.model.StopArrival
import com.example.data.model.StopArrivalStatus
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingNavTarget
import com.example.data.model.WalkingSource
import com.example.di.AppContainer
import com.example.service.ArrivalEstimationService
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.LocationService
import com.example.service.RouteAnalysisService
import com.example.service.ScheduleService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
import com.example.ui.map.HomePlannerState
import com.example.ui.map.MainMapViewModel
import com.example.ui.map.PlanningStep
import com.example.ui.map.components.MapTapOutcome
import com.example.ui.map.components.resolveMapTapOutcome
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Planner2026AndUxRegressionTest {

    private data class AssetRoot(val routes: List<AssetRoute>, val stops: List<AssetStop>)
    private data class AssetRoute(
        val code: String,
        val name: String,
        val color: String,
        val slug: String? = null,
        val category: String? = null,
        val hasGpsCoverage: Boolean? = null,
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

    private lateinit var app: Application
    private lateinit var container: AppContainer
    private lateinit var scheduleService: ScheduleService
    private lateinit var routes: List<BusRoute>
    private lateinit var stops: List<BusStop>
    private val zone: TimeZone = TimeZone.getTimeZone("Europe/Sarajevo")
    private val nowEpochSec = 1_750_000_000L

    private fun blTime(y: Int, m: Int, d: Int, h: Int, min: Int): ScheduleDateTime =
        ScheduleDateTime.of(y, m, d, h, min, zone)

    private fun loadRealRoutes(): Pair<List<BusRoute>, List<BusStop>> {
        val file = listOf(
            File("src/main/assets/bl_routes_osm.json"),
            File("app/src/main/assets/bl_routes_osm.json"),
        ).firstOrNull { it.exists() }
            ?: error("Could not locate bl_routes_osm.json from ${File(".").absolutePath}")

        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val root = moshi.adapter(AssetRoot::class.java).fromJson(file.readText())
            ?: error("Failed to parse bl_routes_osm.json")

        val loadedStops = root.stops.map {
            BusStop(
                id = it.id,
                name = it.name,
                lat = it.lat,
                lon = it.lon,
                lines = it.lines,
                directionHint = it.directionHint,
            )
        }
        val loadedRoutes = root.routes.map { r ->
            BusRoute(
                code = r.code,
                name = r.name,
                colorHex = r.color,
                slug = r.slug ?: "linija-${r.code}",
                category = r.category ?: "gradska",
                hasGpsCoverage = r.hasGpsCoverage ?: true,
                stops = loadedStops.filter { s -> r.code in s.lines },
                ways = r.ways.map { w ->
                    RouteWaySegment(
                        segmentId = w.segmentId,
                        directionHint = w.directionHint,
                        points = w.points.map { p -> GeoCoord(p[0], p[1]) },
                    )
                },
            )
        }
        return loadedRoutes to loadedStops
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        container = AppContainer(app)
        scheduleService = ScheduleService(context = app)
        val loaded = loadRealRoutes()
        routes = loaded.first
        stops = loaded.second
    }

    @Test
    fun p01_activeScheduleUsesOnly2026WithCorrectCopyHelpers() {
        val docs = scheduleService.getDocuments()
        assertEquals(1, docs.size)
        val doc = docs.first()
        assertEquals("2026_unverified_24lines", doc.validity.scheduleVersion)
        assertEquals(24, doc.lines.size)
        assertEquals(51, doc.directions.size)
        assertEquals(6652, doc.departures.size)
        assertNull(scheduleService.estimateTerminalToStopMinutes("13A", "Nova bolnica", stops.first()))

        assertEquals(
            "Krenuo u 08:15 iz Nova bolnica",
            ScheduleService.formatScheduleStatusLabel("08:15", "Nova bolnica", isUpcoming = false, isGpsConfirmed = true),
        )
        assertEquals(
            "Polazi u 08:30 iz Nova bolnica",
            ScheduleService.formatScheduleStatusLabel("08:30", "Nova bolnica", isUpcoming = true, isGpsConfirmed = false),
        )
        assertEquals(
            "Planirano u 07:45 iz Nova bolnica",
            ScheduleService.formatScheduleStatusLabel("07:45", "Nova bolnica", isUpcoming = false, isGpsConfirmed = false),
        )
        assertFalse(
            ScheduleService.formatScheduleStatusLabel("07:45", "Nova bolnica", isUpcoming = false, isGpsConfirmed = false)
                .contains("Posljednji planirani"),
        )
    }

    @Test
    fun p02_workdaySaturdaySundayAndRegimeNeverGuessesReduced() {
        val doc = scheduleService.getActiveDocument(ScheduleDate(2026, 12, 25))!!
        assertFalse(doc.hasSchoolBreakCalendar)
        assertEquals(ScheduleRegime.REGULAR, scheduleService.resolveRegime(ScheduleDate(2026, 12, 28), doc, null))
        assertEquals(ScheduleRegime.REDUCED, scheduleService.resolveRegime(ScheduleDate(2026, 12, 28), doc, ScheduleRegime.REDUCED))

        val wd = scheduleService.findNextDepartureForDirection("13A", preferTerminusName = "Nova bolnica", now = blTime(2026, 12, 28, 10, 0), doc = doc)
        val sat = scheduleService.findNextDepartureForDirection("13A", preferTerminusName = "Nova bolnica", now = blTime(2026, 12, 26, 10, 0), doc = doc)
        val sun = scheduleService.findNextDepartureForDirection("13A", preferTerminusName = "Nova bolnica", now = blTime(2026, 12, 27, 10, 0), doc = doc)
        assertNotNull(wd)
        assertNotNull(sat)
        assertNotNull(sun)
        assertEquals(ServiceDayType.WORKDAY, wd!!.departure.serviceDayType)
        assertEquals(ServiceDayType.SATURDAY, sat!!.departure.serviceDayType)
        assertEquals(ServiceDayType.SUNDAY_HOLIDAY, sun!!.departure.serviceDayType)
    }

    @Test
    fun p03_nearestStopBeatsDistantStopInStopMatchingAndPlanner() {
        val sNear = BusStop("near_100m", "Internacional", 44.8009, 17.2000, listOf("13A"))
        val sFar = BusStop("far_950m", "Široka Rijeka", 44.8085, 17.2000, listOf("19"))
        val sDest = BusStop("dest", "Borik", 44.7700, 17.2000, listOf("13A", "19"))
        val nearRoute = BusRoute(
            code = "13A",
            name = "Nova bolnica - Zalužani",
            colorHex = "#1E88E5",
            slug = "linija-13a",
            category = "gradska",
            stops = listOf(sNear, sDest),
            ways = listOf(RouteWaySegment("w13a", null, listOf(GeoCoord(44.8009, 17.2000), GeoCoord(44.7700, 17.2000)))),
        )
        val farRoute = BusRoute(
            code = "19",
            name = "Šargovac - Centar",
            colorHex = "#E53935",
            slug = "linija-19",
            category = "gradska",
            stops = listOf(sFar, sDest),
            ways = listOf(RouteWaySegment("w19", null, listOf(GeoCoord(44.8085, 17.2000), GeoCoord(44.7700, 17.2000)))),
        )
        val matcher = StopMatchingService()
        val nearMatch = matcher.matchBoardingStop(
            GeoCoord(44.8000, 17.2000),
            RouteMatchCandidate(nearRoute, sDest, 0.0, 0.0, null),
        )
        val farMatch = matcher.matchBoardingStop(
            GeoCoord(44.8000, 17.2000),
            RouteMatchCandidate(farRoute, sDest, 0.0, 0.0, null),
        )
        assertNotNull(nearMatch)
        assertNotNull(farMatch)
        assertTrue(nearMatch!!.walkDistanceMeters < 150.0)
        assertTrue(farMatch!!.walkDistanceMeters > 800.0)

        val walking = WalkingDirectionsService()
        val arrival = ArrivalEstimationService(
            nowEpochSecProvider = { nowEpochSec },
            scheduleService = scheduleService,
            nowDateTimeProvider = { blTime(2026, 12, 28, 10, 0) },
        )
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = matcher,
            walkingDirectionsService = walking,
            arrivalEstimationService = arrival,
            transitGraphService = TransitGraphService(),
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
            scheduleService = scheduleService,
        )
        val farBus = BusVehicle(
            trackerId = "BUS_19_LIVE",
            line = "19",
            lineId = "19",
            routeName = farRoute.name,
            colorHex = farRoute.colorHex,
            slug = farRoute.slug,
            category = farRoute.category,
            lat = 44.8080,
            lon = 17.2000,
            bearing = 180f,
            timestampSec = nowEpochSec - 5L,
        )
        val options = planner.planJourneys(
            origin = GeoCoord(44.8000, 17.2000),
            destination = GeoCoord(44.7700, 17.2000),
            routes = listOf(nearRoute, farRoute),
            vehicles = listOf(farBus),
        )
        assertTrue(options.isNotEmpty())
        assertEquals(
            "Nearest stop (13A ~100m with 2026 schedule) must beat distant 19 (~950m)",
            "13A",
            options.first().lineCode,
        )
        assertEquals(EtaSource.OFFICIAL_SCHEDULE, options.first().arrival.source)
        assertNull("Planned terminal departure must NOT invent totalDurationMinutes", options.first().totalDurationMinutes)
    }

    @Test
    fun p04_plannerWithRealAssetsSupportsBingoToBorikAndStepeBarVia2026Schedule() {
        val walking = WalkingDirectionsService()
        val arrival = ArrivalEstimationService(
            nowEpochSecProvider = { nowEpochSec },
            scheduleService = scheduleService,
            nowDateTimeProvider = { blTime(2026, 12, 28, 10, 0) },
        )
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = arrival,
            transitGraphService = TransitGraphService(),
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
            scheduleService = scheduleService,
        )
        val bingoCoord = GeoCoord(44.79955, 17.20631)
        val stepeBarCoord = GeoCoord(44.75657, 17.20673)
        val borikCoord = GeoCoord(44.7736, 17.2112)

        val toStepe = planner.planJourneys(bingoCoord, stepeBarCoord, routes, vehicles = emptyList())
        assertTrue("Expected scheduled 2026 journey option from Bingo Lazarevo to Stepe Bar", toStepe.isNotEmpty())
        assertEquals(EtaSource.OFFICIAL_SCHEDULE, toStepe.first().arrival.source)
        assertNotNull(toStepe.first().arrival.plannedDepartureTime)
        assertNotNull(toStepe.first().arrival.originTerminalName)
        assertNull("Must not fabricate intermediate total duration without live ETA", toStepe.first().totalDurationMinutes)

        val toBorik = planner.planJourneys(bingoCoord, borikCoord, routes, vehicles = emptyList())
        assertTrue("Expected scheduled 2026 journey option from Bingo Lazarevo to Borik", toBorik.isNotEmpty())
        assertTrue(toBorik.first().walkToBoarding.distanceMeters < 450.0)
    }

    @Test
    fun p05_strictGpsOnlyPlannerModeStillRejectsWhenNoLiveBus() {
        val walking = WalkingDirectionsService()
        val arrival = ArrivalEstimationService(nowEpochSecProvider = { nowEpochSec }, scheduleService = scheduleService)
        val planner = JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walking,
            arrivalEstimationService = arrival,
            transitGraphService = TransitGraphService(),
            transferDiscoveryService = TransferDiscoveryService(walking),
            journeyScoringService = JourneyScoringService(),
            scheduleService = scheduleService,
        )
        val opts = planner.planJourneys(
            origin = GeoCoord(44.79955, 17.20631),
            destination = GeoCoord(44.75657, 17.20673),
            routes = routes,
            vehicles = emptyList(),
            config = JourneyPlannerService.PlannerConfig(allowScheduledDepartures = false),
        )
        assertTrue(opts.isEmpty())
    }

    @Test
    fun p06_collapseExpandBackAndXResetPreserveGlobalPrefs() {
        val stopA = stops[0]
        val stopB = stops[1]
        val stopC = stops[2]
        val r1 = routes.first()
        val r2 = routes.last()
        val walkA = WalkingLeg(GeoCoord(stopA.lat, stopA.lon), GeoCoord(stopA.lat, stopA.lon), 120.0, 2, listOf(GeoCoord(stopA.lat, stopA.lon)), WalkingSource.STRAIGHT_ESTIMATE_DETOUR)
        val walkC = WalkingLeg(GeoCoord(stopC.lat, stopC.lon), GeoCoord(stopC.lat, stopC.lon), 150.0, 2, listOf(GeoCoord(stopC.lat, stopC.lon)), WalkingSource.STRAIGHT_ESTIMATE_DETOUR)
        val plannedArr = StopArrival(
            id = "arr_1",
            lineCode = r1.code,
            lineColorHex = r1.colorHex,
            destination = "Centar",
            direction = "Centar",
            etaMinutes = null,
            scheduledTime = "10:15",
            source = EtaSource.OFFICIAL_SCHEDULE,
            arrivalStatus = StopArrivalStatus.PLANNED_DEPARTURE,
            originTerminalName = "Nova bolnica",
            plannedDepartureTime = "10:15",
        )
        val transferOption = JourneyOption(
            id = "tx_test",
            lineCode = r1.code,
            lineName = r1.name,
            lineColorHex = r1.colorHex,
            directionLabel = "Centar",
            boardingStop = stopA,
            alightingStop = stopC,
            walkToBoarding = walkA,
            walkFromAlighting = walkC,
            arrival = plannedArr,
            rideDistanceMeters = 3000.0,
            rideDurationMinutes = 10,
            stopsCount = 6,
            totalDurationMinutes = null,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 100.0,
            legs = listOf(
                TransitLeg(r1.code, r1.name, r1.colorHex, "Centar", stopA, stopB, stopsCount = 3, rideDistanceMeters = 1500.0, rideDurationMinutes = 5, arrival = plannedArr, directionConfidence = DirectionConfidence.SEGMENT_VERIFIED),
                TransitLeg(r2.code, r2.name, r2.colorHex, "Starčevica", stopB, stopC, stopsCount = 3, rideDistanceMeters = 1500.0, rideDurationMinutes = 5, arrival = plannedArr, directionConfidence = DirectionConfidence.SEGMENT_VERIFIED),
            ),
            transferCount = 1,
        )

        assertEquals(
            MapTapOutcome.COLLAPSE_JOURNEY_PANEL,
            resolveMapTapOutcome(
                hasBusHit = false,
                hasStopHit = false,
                hasSelectedBus = false,
                isActiveJourneyFocused = true,
                hasActiveBusTracking = false,
                isManualStopSelectionActive = false,
            ),
        )
        assertEquals(
            MapTapOutcome.SELECT_STOP,
            resolveMapTapOutcome(
                hasBusHit = false,
                hasStopHit = true,
                hasSelectedBus = false,
                isActiveJourneyFocused = true,
                hasActiveBusTracking = false,
                isManualStopSelectionActive = false,
            ),
        )

        container.mapPreferences.setAppThemeMode(AppThemeMode.DARK)
        container.mapPreferences.setSelectedLines(setOf("13A"))
        val vm = MainMapViewModel(container)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        var current = vm.uiState.value
        val job = scope.launch { vm.uiState.collect { current = it } }
        try {
            vm.setJourneyOptionsForTest(listOf(transferOption))
            vm.selectJourneyOption(transferOption)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(current.isJourneyPanelCollapsed)
            assertTrue(current.showCollapsedCtaPulse)

            vm.setJourneyPanelCollapsed(false)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(current.isJourneyPanelCollapsed)
            assertFalse(current.showCollapsedCtaPulse)
            assertNotNull(current.homePlanner.activeJourney)
            vm.setJourneyPanelCollapsed(true)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(current.isJourneyPanelCollapsed)
            assertFalse(current.showCollapsedCtaPulse)
            vm.setJourneyPanelCollapsed(false)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(current.isJourneyPanelCollapsed)

            // Back from Journey Details returns to RESULTS preserving options
            vm.goBackStep()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull(current.homePlanner.activeJourney)
            assertTrue(current.homePlanner.showJourneyResultsSheet)
            assertEquals(1, current.homePlanner.journeyOptions.size)
            assertEquals(PlanningStep.RESULTS, current.homePlanner.currentStep)

            // Back from RESULTS returns to DESTINATION home planner preserving global line filter
            vm.goBackStep()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(PlanningStep.DESTINATION, current.homePlanner.currentStep)
            assertFalse(current.homePlanner.showJourneyResultsSheet)
            assertEquals(setOf("13A"), current.selectedLines)

            // X reset preserves global prefs
            vm.selectJourneyOption(transferOption)
            vm.clearTripInputs()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull(current.homePlanner.activeJourney)
            assertTrue(current.homePlanner.journeyOptions.isEmpty())
            assertEquals(PlanningStep.DESTINATION, current.homePlanner.currentStep)
            assertEquals(setOf("13A"), current.selectedLines)
            assertEquals(AppThemeMode.DARK, container.mapPreferences.getAppThemeMode())
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    @Test
    fun p07_backFromWalkModeReturnsToResultsAndTargetsFirstBoardingStop() {
        val stopA = stops[0]
        val stopB = stops[1]
        val stopC = stops[2]
        val r1 = routes.first()
        val r2 = routes.last()
        val walkLeg = WalkingLeg(GeoCoord(stopA.lat, stopA.lon), GeoCoord(stopA.lat, stopA.lon), 120.0, 2, listOf(GeoCoord(stopA.lat, stopA.lon)), WalkingSource.STRAIGHT_ESTIMATE_DETOUR)
        val arr = StopArrival("a", r1.code, r1.colorHex, "Centar", "Centar", 5, null, EtaSource.LIVE_GPS_ESTIMATE)
        val option = JourneyOption(
            id = "walk_test",
            lineCode = r1.code,
            lineName = r1.name,
            lineColorHex = r1.colorHex,
            directionLabel = "Centar",
            boardingStop = stopB, // Intentionally differs from legs.first().boardingStop
            alightingStop = stopC,
            walkToBoarding = walkLeg,
            walkFromAlighting = walkLeg,
            arrival = arr,
            rideDistanceMeters = 2000.0,
            rideDurationMinutes = 7,
            stopsCount = 4,
            totalDurationMinutes = 16,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 10.0,
            legs = listOf(
                TransitLeg(r1.code, r1.name, r1.colorHex, "Centar", stopA, stopB, arrival = arr, stopsCount = 2, rideDistanceMeters = 1000.0, rideDurationMinutes = 3, directionConfidence = DirectionConfidence.SEGMENT_VERIFIED),
                TransitLeg(r2.code, r2.name, r2.colorHex, "Starčevica", stopB, stopC, arrival = arr, stopsCount = 2, rideDistanceMeters = 1000.0, rideDurationMinutes = 4, directionConfidence = DirectionConfidence.SEGMENT_VERIFIED),
            ),
            transferCount = 1,
        )
        val vm = MainMapViewModel(container)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)
        var current = vm.uiState.value
        val job = scope.launch { vm.uiState.collect { current = it } }
        try {
            vm.setJourneyOptionsForTest(listOf(option))
            vm.selectJourneyOption(option)
            container.locationService.updateTestLocationForUnitTests(GeoCoord(stopA.lat - 0.0005, stopA.lon))
            vm.startWalkingNavigation(WalkingNavTarget.TO_BOARDING_STOP)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            val nav = current.activeWalkingNav
            assertNotNull(nav)
            assertEquals(stopA.name, nav!!.targetLabel)

            // Back in WALK MODE stops nav and returns to RESULTS preserving options
            vm.goBackStep()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertNull(current.activeWalkingNav)
            assertNull(current.homePlanner.activeJourney)
            assertTrue(current.homePlanner.showJourneyResultsSheet)
            assertEquals(1, current.homePlanner.journeyOptions.size)
            assertEquals(PlanningStep.RESULTS, current.homePlanner.currentStep)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }

    private fun MainMapViewModel.setJourneyOptionsForTest(options: List<JourneyOption>) {
        val field = MainMapViewModel::class.java.getDeclaredField("_homePlanner")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(this) as MutableStateFlow<HomePlannerState>
        flow.value = flow.value.copy(
            currentStep = PlanningStep.RESULTS,
            journeyOptions = options,
            showJourneyResultsSheet = true,
        )
    }

    private fun LocationService.updateTestLocationForUnitTests(coord: GeoCoord) {
        val field = LocationService::class.java.getDeclaredField("_locationState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(this) as MutableStateFlow<LocationState>
        flow.value = LocationState(
            hasPermission = true,
            lat = coord.lat,
            lon = coord.lon,
            accuracyMeters = 5f,
            timestampMs = System.currentTimeMillis(),
            isTrackingEnabled = true,
            isGpsEnabled = true,
        )
    }
}
