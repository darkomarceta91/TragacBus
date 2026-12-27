package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.example.data.model.AppThemeMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.JourneyTrackingState
import com.example.data.model.LineDisplayMode
import com.example.data.model.LocationState
import com.example.data.model.RouteCompleteness
import com.example.data.model.RouteMatchCandidate
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopArrival
import com.example.data.model.TrackingPhase
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingSource
import com.example.service.ArrivalEstimationService
import com.example.service.GeoMath
import com.example.service.RouteSegmentSplitter
import com.example.service.StopMatchingService
import com.example.ui.map.HomePlannerState
import com.example.ui.map.MainMapUiState
import com.example.ui.map.components.JourneyDetailsPanel
import com.example.ui.map.overlays.TransitOverlayManager
import com.example.ui.theme.BlBusTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.geojson.LineString
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class JourneyBusSplitAndDirectionFixTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val nowSec = 1_700_000_000L

    /**
     * Builds a realistic Banja Luka north-south corridor with a curved detour so geometry
     * checks prove real street shapes are preserved (not straight-line chords).
     *
     * Forward (North -> South): way_fwd runs from 44.7820 -> 44.7770 (curved west) -> 44.7720 -> 44.7670
     * Reverse (South -> North): way_rev sits 18 m east (opposite side of divided boulevard) running South -> North
     */
    private fun buildDividedBoulevardRoute(
        parityHints: Boolean = false,
        colorHex: String = "#0E8A7D",
    ): BusRoute {
        val fwdPts = listOf(
            GeoCoord(44.7820, 17.1900),
            GeoCoord(44.7795, 17.1892), // genuine curve west
            GeoCoord(44.7770, 17.1900), // near boarding stop
            GeoCoord(44.7745, 17.1909), // genuine curve east
            GeoCoord(44.7720, 17.1900), // intermediate
            GeoCoord(44.7670, 17.1900), // near alighting stop
        )
        // Reverse carriageway ~18 m east (+0.00023 deg lon)
        val revPts = fwdPts.asReversed().map { GeoCoord(it.lat, it.lon + 0.00023) }

        val stopFwdBoard = BusStop(
            id = "S_FWD_BOARD",
            name = "Polazak Pravi Smjer",
            lat = 44.7770,
            lon = 17.18998,
            lines = listOf("13A"),
            directionHint = if (parityHints) "Sjever" else "Centar",
        )
        val stopRevOpposite = BusStop(
            id = "S_REV_OPPOSITE",
            name = "Polazak Suprotni Smjer",
            lat = 44.7770,
            lon = 17.19023,
            lines = listOf("13A"),
            directionHint = if (parityHints) "Centar" else "Sjever",
        )
        val stopAlight = BusStop(
            id = "S_ALIGHT",
            name = "Odrediste Centar",
            lat = 44.7670,
            lon = 17.1900,
            lines = listOf("13A"),
            directionHint = if (parityHints) "Sjever" else "Centar",
        )

        val ways = if (parityHints) {
            listOf(
                RouteWaySegment("w1", "Sjever", fwdPts.subList(0, 3)),
                RouteWaySegment("w2", "Centar", fwdPts.subList(2, 6)),
                RouteWaySegment("w3", "Sjever", revPts.subList(0, 3)),
                RouteWaySegment("w4", "Centar", revPts.subList(2, 6)),
            )
        } else {
            listOf(
                RouteWaySegment("w_fwd", "Centar", fwdPts),
                RouteWaySegment("w_rev", "Sjever", revPts),
            )
        }

        return BusRoute(
            code = "13A",
            name = "Nova Varoš – Centar",
            colorHex = colorHex,
            slug = "linija-13a",
            category = "urban",
            stops = listOf(stopRevOpposite, stopFwdBoard, stopAlight),
            ways = ways,
            hasGpsCoverage = true,
            completeness = RouteCompleteness.VERIFIED,
        )
    }

    private fun testVehicle(
        trackerId: String,
        line: String = "13A",
        lat: Double,
        lon: Double,
        bearing: Float = 180f,
        speedKmh: Int = 25,
        timestampSec: Long = nowSec - 10L,
        colorHex: String = "#0E8A7D",
    ) = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        slug = "linija-${line.lowercase()}",
        routeName = "Linija $line",
        colorHex = colorHex,
        lat = lat,
        lon = lon,
        bearing = bearing,
        speedKmh = speedKmh,
        timestampSec = timestampSec,
        directionLabel = "Centar",
        category = "urban",
    )

    private fun buildJourney(
        route: BusRoute,
        boarding: BusStop,
        alighting: BusStop,
        trackerId: String?,
        distanceMeters: Double? = 420.0,
        isStale: Boolean = false,
        extraLeg: TransitLeg? = null,
        isAmbiguous: Boolean = false,
        alternatives: List<BusStop> = emptyList(),
    ): JourneyOption {
        val arrival = StopArrival(
            id = "ARR_${route.code}_${trackerId.orEmpty()}",
            lineCode = route.code,
            lineColorHex = route.colorHex,
            destination = route.name,
            direction = "Centar",
            etaMinutes = if (trackerId != null && !isStale) 2 else null,
            scheduledTime = null,
            source = if (trackerId != null && !isStale) EtaSource.LIVE_GPS_ESTIMATE else EtaSource.UNAVAILABLE,
            trackerId = trackerId,
            distanceMeters = distanceMeters,
            etaStatus = if (trackerId != null && !isStale) EtaStatus.LIVE_ETA else EtaStatus.UNAVAILABLE,
            isStale = isStale,
        )
        val walk = WalkingLeg(
            from = GeoCoord(boarding.lat + 0.0004, boarding.lon),
            to = GeoCoord(boarding.lat, boarding.lon),
            distanceMeters = 45.0,
            durationMinutes = 1,
            polyline = listOf(GeoCoord(boarding.lat + 0.0004, boarding.lon), GeoCoord(boarding.lat, boarding.lon)),
            source = WalkingSource.VALHALLA_OSM,
        )
        val leg0 = TransitLeg(
            lineCode = route.code,
            lineName = route.name,
            lineColorHex = route.colorHex,
            directionLabel = "Centar",
            boardingStop = boarding,
            alightingStop = alighting,
            allStopsInOrder = listOf(boarding, alighting),
            stopsCount = 1,
            rideDistanceMeters = 1100.0,
            rideDurationMinutes = 4,
            routePolyline = listOf(
                GeoCoord(44.7770, 17.1900),
                GeoCoord(44.7745, 17.1909),
                GeoCoord(44.7720, 17.1900),
                GeoCoord(44.7670, 17.1900),
            ),
            arrival = arrival,
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            selectedVehicleTrackerId = trackerId,
        )
        val legs = listOfNotNull(leg0, extraLeg)
        return JourneyOption(
            id = "J_${route.code}",
            lineCode = route.code,
            lineName = route.name,
            lineColorHex = route.colorHex,
            directionLabel = "Centar",
            boardingStop = boarding,
            alightingStop = extraLeg?.alightingStop ?: alighting,
            walkToBoarding = walk,
            walkFromAlighting = walk,
            arrival = arrival,
            rideDistanceMeters = 1100.0,
            rideDurationMinutes = 4,
            stopsCount = legs.size,
            totalDurationMinutes = if (trackerId != null && !isStale) 8 else null,
            directionConfidence = if (isAmbiguous) DirectionConfidence.NEAREST_STOP_UNVERIFIED else DirectionConfidence.SEGMENT_VERIFIED,
            practicalityScore = 10.0,
            legs = legs,
            transferCount = if (extraLeg != null) 1 else 0,
            selectedTrackerIds = legs.mapNotNull { it.selectedVehicleTrackerId },
            alternativeBoardingStops = alternatives,
            isDirectionAmbiguous = isAmbiguous,
        )
    }

    // 1 & 2. Selected journey surfaces its concrete bus by trackerId even when showBuses is false
    @Test
    fun `01 and 02 selected journey shows exact concrete bus bound by trackerId`() {
        val route = buildDividedBoulevardRoute()
        val board = route.stops.first { it.id == "S_FWD_BOARD" }
        val alight = route.stops.first { it.id == "S_ALIGHT" }
        val targetBus = testVehicle("TRK-EXACT-1", "13A", lat = 44.7805, lon = 17.1896)
        val otherBus = testVehicle("TRK-OTHER-2", "13A", lat = 44.7700, lon = 17.1902, bearing = 0f)
        val journey = buildJourney(route, board, alight, trackerId = "TRK-EXACT-1")

        val state = MainMapUiState(
            routes = listOf(route),
            stops = route.stops,
            vehicles = listOf(targetBus, otherBus),
            showBuses = false,
            homePlanner = HomePlannerState(activeJourney = journey),
            locationState = LocationState(hasPermission = true, isGpsEnabled = true, lat = 44.7775, lon = 17.1899),
        )

        assertEquals("TRK-EXACT-1", state.activeJourneySelectedTrackerId)
        assertEquals("TRK-EXACT-1", state.activeJourneySelectedVehicle?.trackerId)
        assertTrue(state.visibleVehicles.any { it.trackerId == "TRK-EXACT-1" })
        assertNotNull(state.activeJourneyUserDistanceToStopMeters)
        assertEquals(420.0, state.activeJourneyBusDistanceMeters ?: -1.0, 0.01)
    }

    // 3 & 4. Opposite-direction bus is rejected; multiple same-line buses are ranked properly
    @Test
    fun `03 and 04 opposite direction bus rejected and multiple same line buses ranked`() {
        val route = buildDividedBoulevardRoute()
        val board = route.stops.first { it.id == "S_FWD_BOARD" }
        val alight = route.stops.first { it.id == "S_ALIGHT" }
        val estimator = ArrivalEstimationService(nowEpochSecProvider = { nowSec })

        val oppositeBus = testVehicle("TRK-OPP", "13A", lat = 44.7760, lon = 17.19023, bearing = 0f, speedKmh = 30)
        val closerGoodBus = testVehicle("TRK-NEAR-GOOD", "13A", lat = 44.7790, lon = 17.1894, bearing = 180f, speedKmh = 28)
        val fartherGoodBus = testVehicle("TRK-FAR-GOOD", "13A", lat = 44.7818, lon = 17.1900, bearing = 180f, speedKmh = 28)

        val res = estimator.estimateCatchableArrivalForLine(
            stop = board,
            route = route,
            vehicles = listOf(oppositeBus, fartherGoodBus, closerGoodBus),
            minWalkMinutes = 0,
            targetAlightingStop = alight,
        )

        assertEquals("TRK-NEAR-GOOD", res.catchable.trackerId)
        assertNotEquals("TRK-OPP", res.catchable.trackerId)
        assertTrue(res.allApproachingCandidates.none { it.trackerId == "TRK-OPP" })
        assertEquals("TRK-FAR-GOOD", res.catchable.nextAlternativeTrackerId)
    }

    // 5. Stale GPS is NOT shown as LIVE
    @Test
    fun `05 stale GPS bus is marked stale and never displayed as LIVE`() {
        val route = buildDividedBoulevardRoute()
        val board = route.stops.first { it.id == "S_FWD_BOARD" }
        val alight = route.stops.first { it.id == "S_ALIGHT" }
        val staleBus = testVehicle("TRK-STALE", "13A", lat = 44.7805, lon = 17.1896, timestampSec = nowSec - 600L)
        val journey = buildJourney(route, board, alight, trackerId = "TRK-STALE", distanceMeters = null, isStale = true)

        val state = MainMapUiState(
            routes = listOf(route),
            stops = route.stops,
            vehicles = listOf(staleBus),
            staleTrackerIds = setOf("TRK-STALE"),
            homePlanner = HomePlannerState(activeJourney = journey),
        )
        assertTrue(state.activeJourneyIsVehicleStale)
        assertNull(state.activeJourneyBusDistanceMeters)

        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.DARK) {
                JourneyDetailsPanel(
                    option = journey,
                    destinationName = "Centar",
                    isTracking = false,
                    selectedBusVehicle = staleBus,
                    isSelectedBusStale = true,
                    busDistanceToStopMeters = null,
                    userDistanceToStopMeters = 55.0,
                    onBackToResults = {},
                    onToggleTracking = {},
                    onClose = {},
                )
            }
        }
        composeRule.onNodeWithTag("journey_bus_status_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Autobus 13A · ZASTARJELI PODACI").assertIsDisplayed()
    }

    // 6. Unavailable GPS keeps route & boarding stop and shows honest message
    @Test
    fun `06 missing GPS keeps route and boarding stop and shows unavailable message`() {
        val route = buildDividedBoulevardRoute()
        val board = route.stops.first { it.id == "S_FWD_BOARD" }
        val alight = route.stops.first { it.id == "S_ALIGHT" }
        val journey = buildJourney(route, board, alight, trackerId = null, distanceMeters = null)

        val state = MainMapUiState(
            routes = listOf(route),
            stops = route.stops,
            vehicles = emptyList(),
            homePlanner = HomePlannerState(activeJourney = journey),
        )
        assertEquals(listOf("13A"), state.visibleRoutes.map { it.code })
        assertTrue(state.visibleStops.any { it.id == board.id })
        assertNull(state.activeJourneySelectedVehicle)

        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                JourneyDetailsPanel(
                    option = journey,
                    destinationName = "Centar",
                    isTracking = false,
                    selectedBusVehicle = null,
                    onBackToResults = {},
                    onToggleTracking = {},
                    onClose = {},
                )
            }
        }
        composeRule.onNodeWithText("Lokacija autobusa više nije dostupna").assertIsDisplayed()
    }

    // 7, 8 & 9. Split route: transparent approach_route before boarding, bold journey_route after, same color, real curved OSM geometry
    @Test
    fun `07 08 09 split route preserves same color higher transparency for approach and real curved geometry`() {
        val route = buildDividedBoulevardRoute(colorHex = "#0E8A7D")
        val board = route.stops.first { it.id == "S_FWD_BOARD" }
        val alight = route.stops.first { it.id == "S_ALIGHT" }
        val approachingBus = testVehicle("TRK-APP", "13A", lat = 44.7805, lon = 17.1896, bearing = 180f)
        val journey = buildJourney(route, board, alight, trackerId = "TRK-APP")

        val split = RouteSegmentSplitter.splitRouteForJourneyLeg(
            route = route,
            leg = journey.legs.first(),
            legIndex = 0,
            selectedVehicle = approachingBus,
            isVehicleStale = false,
        )

        assertTrue("Expected real approach geometry before boarding stop", split.approachPolylines.isNotEmpty())
        assertTrue("Expected real journey geometry after boarding stop", split.journeyPolylines.isNotEmpty())
        // Real curve vertex (17.1892) must be preserved in approach_route — not collapsed to a straight line!
        val allApproachPts = split.approachPolylines.flatten()
        assertTrue(allApproachPts.any { kotlin.math.abs(it.lon - 17.1892) < 0.0002 })

        // Verify GeoJSON features share the exact same color and split cleanly into approach_route / journey_route
        val fc = TransitOverlayManager.buildSplitJourneyFeatureCollection(listOf(split))
        val feats = fc.features().orEmpty()
        val approachFeats = feats.filter { it.getStringProperty(TransitOverlayManager.PROP_ROUTE_PART) == TransitOverlayManager.ROUTE_PART_APPROACH }
        val journeyFeats = feats.filter { it.getStringProperty(TransitOverlayManager.PROP_ROUTE_PART) == TransitOverlayManager.ROUTE_PART_JOURNEY }
        assertTrue(approachFeats.isNotEmpty())
        assertTrue(journeyFeats.isNotEmpty())

        val approachColors = approachFeats.map { it.getStringProperty(TransitOverlayManager.PROP_LINE_COLOR)?.uppercase() }.toSet()
        val journeyColors = journeyFeats.map { it.getStringProperty(TransitOverlayManager.PROP_LINE_COLOR)?.uppercase() }.toSet()
        assertEquals(setOf("#0E8A7D"), approachColors)
        assertEquals(setOf("#0E8A7D"), journeyColors)

        // Strict opacity contrast invariants
        assertTrue(TransitOverlayManager.APPROACH_LINE_OPACITY_DARK < TransitOverlayManager.JOURNEY_LINE_OPACITY)
        assertTrue(TransitOverlayManager.APPROACH_LINE_OPACITY_LIGHT < TransitOverlayManager.JOURNEY_LINE_OPACITY)

        // Approach ends at boarding stop where journey starts
        val approachLast = (approachFeats.first().geometry() as LineString).coordinates().last()
        val approachEndCoord = GeoCoord(approachLast.latitude(), approachLast.longitude())
        assertTrue(GeoMath.distanceMeters(approachEndCoord, GeoCoord(board.lat, board.lon)) <= 15.0)
    }

    // 10 & 12. Opposite-side stop closer to user is rejected in favor of slightly farther right-direction stop
    @Test
    fun `10 and 12 closer opposite side stop rejected in favor of farther right direction stop`() {
        val route = buildDividedBoulevardRoute(parityHints = false)
        val stopOpposite = route.stops.first { it.id == "S_REV_OPPOSITE" }
        val stopForward = route.stops.first { it.id == "S_FWD_BOARD" }
        val stopAlight = route.stops.first { it.id == "S_ALIGHT" }

        // User stands RIGHT NEXT to the opposite-side stop (closer to S_REV_OPPOSITE than S_FWD_BOARD!)
        val userOrigin = GeoCoord(stopOpposite.lat, stopOpposite.lon + 0.00003)
        val dOpp = GeoMath.distanceMeters(userOrigin, GeoCoord(stopOpposite.lat, stopOpposite.lon))
        val dFwd = GeoMath.distanceMeters(userOrigin, GeoCoord(stopForward.lat, stopForward.lon))
        assertTrue("Precondition: opposite-side stop must be closer to user", dOpp < dFwd)

        val candidate = RouteMatchCandidate(
            route = route,
            alightingStop = stopAlight,
            distanceToDestinationMeters = 10.0,
            geometryDistanceMeters = 10.0,
            directionHint = "Centar",
        )
        val match = StopMatchingService().matchBoardingStop(userOrigin, candidate)
        assertNotNull(match)
        assertEquals("S_FWD_BOARD", match!!.boardingStop.id)
        assertEquals(DirectionConfidence.SEGMENT_VERIFIED, match.directionConfidence)
    }

    // 11. Unreliable parity-alternating directionHint never causes wrong opposite-side pick
    @Test
    fun `11 parity alternating unreliable directionHint still selects right side stop`() {
        val route = buildDividedBoulevardRoute(parityHints = true)
        val stopOpposite = route.stops.first { it.id == "S_REV_OPPOSITE" }
        val stopAlight = route.stops.first { it.id == "S_ALIGHT" }
        val userOrigin = GeoCoord(stopOpposite.lat, stopOpposite.lon + 0.00003)

        val matcher = StopMatchingService()
        assertTrue(matcher.isParityAlternating(route.ways))

        val candidate = RouteMatchCandidate(
            route = route,
            alightingStop = stopAlight,
            distanceToDestinationMeters = 10.0,
            geometryDistanceMeters = 10.0,
            directionHint = null,
        )
        val match = matcher.matchBoardingStop(userOrigin, candidate)
        assertNotNull(match)
        assertEquals("S_FWD_BOARD", match!!.boardingStop.id)
    }

    // 13. Transfers display the right concrete bus per leg (never leg 0 bus on leg 1!)
    @Test
    fun `13 transfer journey switches concrete highlighted vehicle per segment`() {
        val route1 = buildDividedBoulevardRoute()
        val board1 = route1.stops.first { it.id == "S_FWD_BOARD" }
        val transferStop = route1.stops.first { it.id == "S_ALIGHT" }
        val alight2 = BusStop("S_FINAL", "Finalna Stanica", 44.7600, 17.1900, listOf("6"))

        val busLeg0 = testVehicle("TRK-LINE-13A", "13A", lat = 44.7800, lon = 17.1895)
        val busLeg1 = testVehicle("TRK-LINE-6", "6", lat = 44.7690, lon = 17.1900, colorHex = "#2563EB")

        val leg1 = TransitLeg(
            lineCode = "6",
            lineName = "Lauš – Centar",
            lineColorHex = "#2563EB",
            directionLabel = "Centar",
            boardingStop = transferStop,
            alightingStop = alight2,
            allStopsInOrder = listOf(transferStop, alight2),
            stopsCount = 1,
            rideDistanceMeters = 800.0,
            rideDurationMinutes = 3,
            routePolyline = listOf(GeoCoord(transferStop.lat, transferStop.lon), GeoCoord(alight2.lat, alight2.lon)),
            arrival = StopArrival(
                id = "ARR_6",
                lineCode = "6",
                lineColorHex = "#2563EB",
                destination = "Centar",
                direction = "Centar",
                etaMinutes = 5,
                scheduledTime = null,
                source = EtaSource.LIVE_GPS_ESTIMATE,
                trackerId = "TRK-LINE-6",
                distanceMeters = 600.0,
                etaStatus = EtaStatus.LIVE_ETA,
            ),
            directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
            selectedVehicleTrackerId = "TRK-LINE-6",
        )
        val journey = buildJourney(route1, board1, transferStop, trackerId = "TRK-LINE-13A", extraLeg = leg1)

        val stateLeg0 = MainMapUiState(
            routes = listOf(route1),
            stops = route1.stops + alight2,
            vehicles = listOf(busLeg0, busLeg1),
            homePlanner = HomePlannerState(
                activeJourney = journey,
                isTrackingJourney = true,
                trackingState = JourneyTrackingState(
                    journeyId = journey.id,
                    currentLegIndex = 0,
                    phase = TrackingPhase.WAIT_AT_STOP,
                    nextStop = board1,
                    transferTargetStop = transferStop,
                    nextLineCode = "13A",
                    distanceToNextTargetMeters = 30.0,
                    remainingStopsOnLeg = 1,
                    remainingTotalStops = 2,
                    statusMessage = "Sačekaj 13A",
                ),
            ),
        )
        assertEquals("TRK-LINE-13A", stateLeg0.activeJourneySelectedTrackerId)
        assertEquals("TRK-LINE-13A", stateLeg0.activeJourneySelectedVehicle?.trackerId)

        val stateLeg1 = stateLeg0.copy(
            homePlanner = stateLeg0.homePlanner.copy(
                trackingState = stateLeg0.homePlanner.trackingState!!.copy(
                    currentLegIndex = 1,
                    phase = TrackingPhase.WAIT_AT_TRANSFER,
                    nextStop = transferStop,
                    nextLineCode = "6",
                ),
            ),
        )
        assertEquals("TRK-LINE-6", stateLeg1.activeJourneySelectedTrackerId)
        assertEquals("TRK-LINE-6", stateLeg1.activeJourneySelectedVehicle?.trackerId)
        assertNotEquals("TRK-LINE-13A", stateLeg1.activeJourneySelectedVehicle?.trackerId)
    }

    // 14. GPS position updates reuse stable feature IDs and deduplicate by trackerId
    @Test
    fun `14 bus marker update deduplicates by trackerId and updates position with stable id`() {
        val busOld = testVehicle("TRK-DUP", "13A", lat = 44.7800, lon = 17.1895)
        val busDup = testVehicle("TRK-DUP", "13A", lat = 44.7801, lon = 17.1895)
        val fc1 = TransitOverlayManager.buildBusFeaturesForTest(listOf(busOld, busDup), trackedTrackerId = "TRK-DUP")
        assertEquals(1, fc1.features().orEmpty().size)
        assertEquals("bus_TRK-DUP", fc1.features()!!.first().id())

        val busMoved = busOld.copy(lat = 44.7782, lon = 17.1898)
        val fc2 = TransitOverlayManager.buildBusFeaturesForTest(listOf(busMoved), trackedTrackerId = "TRK-DUP")
        assertEquals(1, fc2.features().orEmpty().size)
        val feat2 = fc2.features()!!.first()
        assertEquals("bus_TRK-DUP", feat2.id())
        val pt2 = feat2.geometry() as org.maplibre.geojson.Point
        assertEquals(44.7782, pt2.latitude(), 0.00001)
    }

    // 15. Active journey & existing line filter modes still work harmoniously + ambiguous direction banner
    @Test
    fun `15 active journey coexists with line filters and renders ambiguous direction alternatives`() {
        val route = buildDividedBoulevardRoute()
        val board = route.stops.first { it.id == "S_FWD_BOARD" }
        val alt = route.stops.first { it.id == "S_REV_OPPOSITE" }
        val alight = route.stops.first { it.id == "S_ALIGHT" }
        val journey = buildJourney(
            route,
            board,
            alight,
            trackerId = null,
            isAmbiguous = true,
            alternatives = listOf(alt),
        )

        val state = MainMapUiState(
            routes = listOf(route),
            stops = route.stops,
            lineDisplayMode = LineDisplayMode.SELECTED,
            selectedLines = setOf("13A"),
            showRouteLines = true,
            showStops = true,
            showBuses = true,
            homePlanner = HomePlannerState(activeJourney = journey),
        )
        assertEquals(listOf("13A"), state.visibleRoutes.map { it.code })
        assertTrue(state.visibleStops.isNotEmpty())

        composeRule.setContent {
            BlBusTheme(themeMode = AppThemeMode.LIGHT) {
                JourneyDetailsPanel(
                    option = journey,
                    destinationName = "Centar",
                    isTracking = false,
                    onBackToResults = {},
                    onToggleTracking = {},
                    onClose = {},
                )
            }
        }
        composeRule.onNodeWithTag("journey_ambiguous_direction_banner").assertIsDisplayed()
        composeRule.onNodeWithText("Smjer nije pouzdano potvrđen").assertIsDisplayed()
    }
}
