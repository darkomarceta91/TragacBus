package com.example

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.AppThemeMode
import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.GeoCoord
import com.example.data.model.RouteWaySegment
import com.example.data.model.ScheduleDateTime
import com.example.data.model.StopArrivalStatus
import com.example.data.model.StopLineGroup
import com.example.service.ArrivalEstimationService
import com.example.service.ScheduleService
import com.example.ui.map.components.StopArrivalsSheet
import com.example.ui.theme.BlBusTheme
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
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
import org.robolectric.annotation.Config
import java.io.File
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OppositeSideEtaRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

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
    private lateinit var scheduleService: ScheduleService
    private lateinit var routes: List<BusRoute>
    private lateinit var stops: List<BusStop>
    private val nowSec = 1_750_000_000L
    private val zone: TimeZone = TimeZone.getTimeZone("Europe/Sarajevo")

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
            BusStop(it.id, it.name, it.lat, it.lon, it.lines, it.directionHint)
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

    private fun makeService(withSchedule: Boolean = true): ArrivalEstimationService =
        ArrivalEstimationService(
            nowEpochSecProvider = { nowSec },
            scheduleService = if (withSchedule) scheduleService else null,
            nowDateTimeProvider = { blTime(2026, 12, 28, 10, 0) },
        )

    private fun makeTwinRoute(): Pair<BusRoute, Pair<BusStop, BusStop>> {
        val stopNorth = BusStop("twin_nb", "Test Twin", 44.7800, 17.19022, listOf("13A"))
        val stopSouth = BusStop("twin_sb", "Test Twin", 44.7800, 17.18978, listOf("13A"))
        val terminusNorth = BusStop("term_n", "Zalužani", 44.7900, 17.19000, listOf("13A"))
        val terminusSouth = BusStop("term_s", "Nova bolnica", 44.7700, 17.19000, listOf("13A"))
        val wayUp = RouteWaySegment("w_up", null, listOf(GeoCoord(44.7700, 17.19015), GeoCoord(44.7900, 17.19015)))
        val wayDown = RouteWaySegment("w_down", null, listOf(GeoCoord(44.7900, 17.18985), GeoCoord(44.7700, 17.18985)))
        val route = BusRoute(
            code = "13A",
            name = "Nova bolnica - Zalužani",
            colorHex = "#1E88E5",
            slug = "linija-13a",
            category = "gradska",
            stops = listOf(terminusSouth, stopNorth, stopSouth, terminusNorth),
            ways = listOf(wayUp, wayDown),
        )
        return route to (stopNorth to stopSouth)
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        scheduleService = ScheduleService(context = app)
        val loaded = loadRealRoutes()
        routes = loaded.first
        stops = loaded.second
    }

    @Test
    fun o01_realInternacionalTwinStopsRejectOppositeCarriageway() {
        val route13a = routes.first { it.code == "13A" }
        val stopNb = stops.first { it.id == "osm_node_6577695101" }
        val stopSb = stops.first { it.id == "osm_node_6577695102" }
        val svc = makeService()

        assertTrue(
            svc.isOppositeCarriagewayForStop(17.3f, GeoCoord(stopNb.lat, stopNb.lon), stopNb.id, route13a) xor
                svc.isOppositeCarriagewayForStop(17.3f, GeoCoord(stopSb.lat, stopSb.lon), stopSb.id, route13a),
        )
        val nbRejectedUp = svc.isOppositeCarriagewayForStop(17.3f, GeoCoord(stopNb.lat, stopNb.lon), stopNb.id, route13a)
        val nbRejectedDown = svc.isOppositeCarriagewayForStop(197.3f, GeoCoord(stopNb.lat, stopNb.lon), stopNb.id, route13a)
        assertTrue(nbRejectedUp xor nbRejectedDown)
    }

    @Test
    fun o02_tightUrbanTwinStopRejectsWrongSideAndAcceptsRightSide() {
        val (route, pair) = makeTwinRoute()
        val (stopNb, stopSb) = pair
        val svc = makeService()

        assertFalse(svc.isOppositeCarriagewayForStop(0f, GeoCoord(stopNb.lat, stopNb.lon), stopNb.id, route))
        assertTrue(svc.isOppositeCarriagewayForStop(0f, GeoCoord(stopSb.lat, stopSb.lon), stopSb.id, route))
        assertFalse(svc.isOppositeCarriagewayForStop(180f, GeoCoord(stopSb.lat, stopSb.lon), stopSb.id, route))
        assertTrue(svc.isOppositeCarriagewayForStop(180f, GeoCoord(stopNb.lat, stopNb.lon), stopNb.id, route))
    }

    @Test
    fun o03_rightDirectionLiveBusReturnsApproachingStopWithEta() {
        val (route, pair) = makeTwinRoute()
        val (stopNb, _) = pair
        val bus = BusVehicle("B1", "13A", "13A", route.name, route.colorHex, route.slug, route.category, 44.7760, 17.19015, 0f, nowSec - 5L)
        val svc = makeService()

        val groups = svc.buildStopLineGroups(stopNb, listOf(route), listOf(bus), sortMode = ArrivalSortMode.BY_TIME)
        assertEquals(1, groups.size)
        assertEquals(StopArrivalStatus.APPROACHING_STOP, groups.first().arrivalStatus)
        assertNotNull(groups.first().bestEtaMinutes)
    }

    @Test
    fun o04_oppositeSideBusReturnsNeedsTurnaroundWithoutFakeLiveEta() {
        val (route, pair) = makeTwinRoute()
        val (_, stopSb) = pair
        val bus = BusVehicle("B_OPP", "13A", "13A", route.name, route.colorHex, route.slug, route.category, 44.7760, 17.19015, 0f, nowSec - 5L)
        val svc = makeService(withSchedule = true)

        val arr = svc.estimateCatchableArrivalForLine(
            stop = stopSb,
            route = route,
            vehicles = listOf(bus),
            minWalkMinutes = 0,
        ).catchable
        assertEquals(StopArrivalStatus.NEEDS_TURNAROUND, arr.arrivalStatus)
        assertTrue(arr.requiresTurnaround)
        assertNull("Turnaround bus must NOT show fake live ETA minutes when schedule 2026 is attached", arr.etaMinutes)
        assertNotNull(arr.turnaroundStopName)
        assertNotNull(arr.plannedDepartureTime)
        assertTrue(arr.directionStatusNote?.contains("okrene") == true)
    }

    @Test
    fun o05_noLiveBusWith2026ScheduleReturnsPlannedDeparture() {
        val (route, pair) = makeTwinRoute()
        val (stopNb, _) = pair
        val svc = makeService(withSchedule = true)

        val groups = svc.buildStopLineGroups(stopNb, listOf(route), emptyList(), sortMode = ArrivalSortMode.BY_TIME)
        assertEquals(1, groups.size)
        assertEquals(StopArrivalStatus.PLANNED_DEPARTURE, groups.first().arrivalStatus)
        assertNull(groups.first().bestEtaMinutes)
        assertNotNull(groups.first().plannedDepartureTime)
        assertNotNull(groups.first().originTerminalName)
    }

    @Test
    fun o06_noLiveBusAndNo2026ScheduleReturnsUnavailable() {
        val stop = BusStop("u1", "Nepoznata", 44.78, 17.19, listOf("99Z"))
        val route = BusRoute(
            code = "99Z",
            name = "Nepostojeća",
            colorHex = "#999999",
            slug = "linija-99z",
            category = "gradska",
            stops = listOf(stop),
            ways = emptyList(),
        )
        val svc = makeService(withSchedule = true)

        val groups = svc.buildStopLineGroups(stop, listOf(route), emptyList(), sortMode = ArrivalSortMode.BY_TIME)
        assertEquals(1, groups.size)
        assertEquals(StopArrivalStatus.UNAVAILABLE, groups.first().arrivalStatus)
        assertNull(groups.first().bestEtaMinutes)
        assertNull(groups.first().plannedDepartureTime)
    }

    @Test
    fun o07_staleGpsBusIsNeverMarkedApproachingStop() {
        val (route, pair) = makeTwinRoute()
        val (stopNb, _) = pair
        val staleBus = BusVehicle("B_STALE", "13A", "13A", route.name, route.colorHex, route.slug, route.category, 44.7760, 17.19015, 0f, nowSec - 600L)
        val svc = makeService(withSchedule = true)

        val groups = svc.buildStopLineGroups(stopNb, listOf(route), listOf(staleBus), sortMode = ArrivalSortMode.BY_TIME)
        assertEquals(1, groups.size)
        assertFalse(groups.first().arrivalStatus == StopArrivalStatus.APPROACHING_STOP)
        assertNull(groups.first().bestEtaMinutes)
    }

    @Test
    fun o08_lineGroupRendersAllFourDistinctStatusBadges() {
        val stop = BusStop("s_sort", "Centar", 44.77, 17.19, listOf("1", "2", "3", "4"))
        val gUnavailable = StopLineGroup(
            lineCode = "4",
            lineName = "Linija 4",
            lineColorHex = "#999999",
            directionLabel = null,
            arrivalStatus = StopArrivalStatus.UNAVAILABLE,
        )
        val gPlanned = StopLineGroup(
            lineCode = "3",
            lineName = "Linija 3",
            lineColorHex = "#1E88E5",
            directionLabel = null,
            scheduledTime = "10:15",
            arrivalStatus = StopArrivalStatus.PLANNED_DEPARTURE,
            originTerminalName = "Nova bolnica",
            plannedDepartureTime = "10:15",
            minutesUntilTerminalDeparture = 15L,
        )
        val gTurn = StopLineGroup(
            lineCode = "2",
            lineName = "Linija 2",
            lineColorHex = "#F59E0B",
            directionLabel = null,
            arrivalStatus = StopArrivalStatus.NEEDS_TURNAROUND,
            originTerminalName = "Zalužani",
            plannedDepartureTime = "10:20",
            minutesUntilTerminalDeparture = 20L,
        )
        val liveVehicle = BusVehicle(
            trackerId = "LIVE_1",
            line = "1",
            lineId = "1",
            routeName = "Linija 1",
            colorHex = "#10B981",
            slug = "linija-1",
            category = "gradska",
            lat = 44.771,
            lon = 17.19,
            bearing = 0f,
            timestampSec = nowSec - 5L,
        )
        val gLive = StopLineGroup(
            lineCode = "1",
            lineName = "Linija 1",
            lineColorHex = "#10B981",
            directionLabel = null,
            buses = listOf(
                com.example.data.model.TrackedBusArrival(
                    vehicle = liveVehicle,
                    lineCode = "1",
                    lineColorHex = "#10B981",
                    directionLabel = "Centar",
                    etaMinutes = 4,
                    distanceMeters = 600.0,
                    etaStatus = com.example.data.model.EtaStatus.LIVE_ETA,
                    source = com.example.data.model.EtaSource.LIVE_GPS_ESTIMATE,
                    dataAgeSec = 5L,
                    isStale = false,
                    trackingStatus = com.example.data.model.LiveTrackingStatus.LIVE,
                    isApproachingStop = true,
                    arrivalStatus = StopArrivalStatus.APPROACHING_STOP,
                )
            ),
            arrivalStatus = StopArrivalStatus.APPROACHING_STOP,
        )

        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                StopArrivalsSheet(
                    stop = stop,
                    routes = emptyList(),
                    lineGroups = listOf(gLive, gTurn, gPlanned, gUnavailable),
                    sortMode = ArrivalSortMode.BY_TIME,
                    onSortModeChange = {},
                    onLineClick = {},
                    onBusClick = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        val listNode = composeRule.onNode(androidx.compose.ui.test.hasScrollToIndexAction())
        listNode.performScrollToNode(hasText("DOLAZI NA OVU STANICU"))
        composeRule.onNodeWithText("DOLAZI NA OVU STANICU", useUnmergedTree = true).assertExists()
        listNode.performScrollToNode(hasText("PRVO SE OKREĆE"))
        composeRule.onNodeWithText("PRVO SE OKREĆE", useUnmergedTree = true).assertExists()
        listNode.performScrollToNode(hasText("PLANIRANI POLAZAK"))
        composeRule.onNodeWithText("PLANIRANI POLAZAK", useUnmergedTree = true).assertExists()
        listNode.performScrollToNode(hasText("NEMA POTVRĐENOG POLASKA"))
        composeRule.onNodeWithText("NEMA POTVRĐENOG POLASKA", useUnmergedTree = true).assertExists()
    }

    @Test
    fun o09_turnaroundBusDoesNotRenderLiveMinutesTextInSheet() {
        val stop = BusStop("s_turn", "Internacional", 44.79, 17.20, listOf("13A"))
        val group = StopLineGroup(
            lineCode = "13A",
            lineName = "Nova bolnica - Zalužani",
            lineColorHex = "#1E88E5",
            directionLabel = "Nova bolnica",
            buses = emptyList(),
            arrivalStatus = StopArrivalStatus.NEEDS_TURNAROUND,
            originTerminalName = "Zalužani",
            plannedDepartureTime = "10:15",
            minutesUntilTerminalDeparture = 15L,
            statusNote = "Autobus prvo treba da se okrene i krene iz Zalužani. Vrijeme dolaska na ovu stanicu trenutno nije moguće pouzdano procijeniti.",
        )
        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.DARK) {
                StopArrivalsSheet(
                    stop = stop,
                    routes = emptyList(),
                    lineGroups = listOf(group),
                    sortMode = ArrivalSortMode.BY_TIME,
                    onSortModeChange = {},
                    onLineClick = {},
                    onBusClick = { _, _ -> },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("PRVO SE OKREĆE", useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("Okretište: Zalužani · Planirani polazak: 10:15", useUnmergedTree = true).assertExists()
        assertEquals(0, composeRule.onAllNodes(hasText("Stiže za približno", substring = true), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun o10_distinctStopIdsNeverConflateOppositeDirections() {
        val (route, pair) = makeTwinRoute()
        val (stopNb, stopSb) = pair
        val bus = BusVehicle("B_ONLY_NB", "13A", "13A", route.name, route.colorHex, route.slug, route.category, 44.7760, 17.19015, 0f, nowSec - 5L)
        val svc = makeService(withSchedule = true)

        val nbGroup = svc.buildStopLineGroups(stopNb, listOf(route), listOf(bus), sortMode = ArrivalSortMode.BY_TIME).first()
        val sbGroup = svc.buildStopLineGroups(stopSb, listOf(route), listOf(bus), sortMode = ArrivalSortMode.BY_TIME).first()
        assertEquals(StopArrivalStatus.APPROACHING_STOP, nbGroup.arrivalStatus)
        assertEquals(StopArrivalStatus.NEEDS_TURNAROUND, sbGroup.arrivalStatus)
    }
}
