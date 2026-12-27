package com.example.ui.map

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.BanjaLukaSeedData
import com.example.data.local.SavedDestination
import com.example.data.model.ActiveBusTrackingState
import com.example.data.model.AlternativeBoardingStop
import com.example.data.model.AppThemeMode
import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DataSourceMode
import com.example.data.model.DestinationResult
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.JourneyTrackingState
import com.example.data.model.LineDisplayMode
import com.example.data.model.LocationState
import com.example.data.model.MapTileStyle
import com.example.data.model.StartupPhase
import com.example.data.model.StartupState
import com.example.data.model.StopArrival
import com.example.data.model.StopLineGroup
import com.example.data.model.TrackedBusArrival
import com.example.di.AppContainer
import com.example.service.GeoMath
import com.example.service.ValhallaWalkingRouteProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class LocationPickerTarget {
    ORIGIN,
    DESTINATION,
}

enum class PlanningStep {
    DESTINATION,
    ORIGIN,
    RESULTS,
}

enum class OriginSourceMode {
    MY_LOCATION,
    BOSKA_CENTER,
    MANUAL_STOP,
}

enum class CompassMode {
    NORTH_UP,
    FOLLOW_HEADING,
}

data class MapFocusRequest(
    val coord: GeoCoord,
    val zoom: Double,
    val token: Int,
)

data class MapBoundsRequest(
    val points: List<GeoCoord>,
    val paddingDp: Int = 72,
    val token: Int,
    val journeyId: String? = null,
    val selectionToken: Long = 0L,
    val isPanelCollapsedHint: Boolean = false,
    val force2D: Boolean = false,
    val isWalkingOverview: Boolean = false,
)

data class TrackedBusTarget(
    val trackerId: String?,
    val lineCode: String,
    val stop: BusStop,
    val journeyId: String? = null,
    val isFromJourney: Boolean = false,
)

data class HomePlannerState(
    val isExpanded: Boolean = true,
    val currentStep: PlanningStep = PlanningStep.DESTINATION,
    val originSourceMode: OriginSourceMode = OriginSourceMode.MY_LOCATION,
    val hasExplicitOriginSelection: Boolean = false,
    val isManualStopMapSelectionActive: Boolean = false,
    val showManualOriginStopSheet: Boolean = false,
    val gpsOriginPending: Boolean = false,
    val gpsOriginError: String? = null,
    val selectedOriginStop: BusStop? = null,
    val selectedOriginPlace: DestinationResult? = null,
    val selectedDestinationStop: BusStop? = null,
    val selectedDestinationPlace: DestinationResult? = null,
    val activePickerTarget: LocationPickerTarget? = null,
    val stopPickerQuery: String = "",
    val searchResults: List<DestinationResult> = emptyList(),
    val isSearchingDestination: Boolean = false,
    val isPlanningJourney: Boolean = false,
    val journeySearchError: String? = null,
    val journeySearchDiagnostic: com.example.service.JourneyPlannerService.JourneySearchDiagnostic? = null,
    val noDirectRouteMessage: Boolean = false,
    val matchedRouteSummary: Pair<String, String>? = null, // (lineCode, boardingStopName)
    val journeyOptions: List<JourneyOption> = emptyList(),
    val showJourneyResultsSheet: Boolean = false,
    val activeJourney: JourneyOption? = null,
    val isTrackingJourney: Boolean = false,
    val trackingState: JourneyTrackingState? = null,
    val alternativeStops: List<AlternativeBoardingStop> = emptyList(),
    val selectedAlternativeStopId: String? = null,
    val primaryOriginStopBackup: BusStop? = null,
    val primaryBoardingStopName: String? = null,
    val originalJourneyOptions: List<JourneyOption> = emptyList(),
) {
    val originDisplayLabel: String?
        get() = selectedOriginPlace?.name ?: selectedOriginStop?.name

    val destinationDisplayLabel: String?
        get() = selectedDestinationPlace?.name ?: selectedDestinationStop?.name

    val destinationCoord: GeoCoord?
        get() = selectedDestinationPlace?.let { GeoCoord(it.lat, it.lon) }
            ?: selectedDestinationStop?.let { GeoCoord(it.lat, it.lon) }
}

data class MainMapUiState(
    val routes: List<BusRoute> = emptyList(),
    val stops: List<BusStop> = emptyList(),
    val vehicles: List<BusVehicle> = emptyList(),
    val selectedLines: Set<String> = emptySet(),
    val selectedBus: BusVehicle? = null,
    val busDetailStopContext: BusStop? = null,
    val busDetailArrival: TrackedBusArrival? = null,
    val selectedStop: BusStop? = null,
    val nearbyStopChoices: List<BusStop> = emptyList(),
    val stopArrivals: List<StopArrival> = emptyList(),
    val stopLineGroups: List<StopLineGroup> = emptyList(),
    val arrivalSortMode: ArrivalSortMode = ArrivalSortMode.BY_TIME,
    val searchQuery: String = "",
    val showFilterSheet: Boolean = false,
    val showDataInfoSheet: Boolean = false,
    val dataSourceMode: DataSourceMode = DataSourceMode.BLINFO_LIVE,
    val mapTileStyle: MapTileStyle = MapTileStyle.CARTO_POSITRON,
    val isRefreshing: Boolean = false,
    val lastUpdatedSec: Long = 0L,
    val statusWarning: String? = null,
    val locationState: LocationState = LocationState(),
    val isUserLocationStale: Boolean = false,
    val recenterRequestToken: Int = 0,
    val is3DTiltEnabled: Boolean = true,
    val cameraTiltRequestToken: Int = 0,
    val lineDisplayMode: LineDisplayMode = LineDisplayMode.SELECTED,
    val showAllRoutesOnMap: Boolean = lineDisplayMode == LineDisplayMode.ALL,
    val showRouteLines: Boolean = true,
    val showStops: Boolean = true,
    val showBuses: Boolean = true,
    val staleTrackerIds: Set<String> = emptySet(),
    val liveCountByLine: Map<String, Int> = emptyMap(),
    val staleCountByLine: Map<String, Int> = emptyMap(),
    val appThemeMode: AppThemeMode = AppThemeMode.LIGHT,
    val homePlanner: HomePlannerState = HomePlannerState(),
    val focusRequest: MapFocusRequest? = null,
    val boundsRequest: MapBoundsRequest? = null,
    val activeBusTracking: ActiveBusTrackingState? = null,
    val isAutoFollowPaused: Boolean = false,
    val debugModeEnabled: Boolean = false,
    val showDiagnosticsSheet: Boolean = false,
    val show13BGapOverlay: Boolean = false,
    val lineDiagnostics: List<com.example.service.LineDiagnostic> = emptyList(),
    val route13BGap: com.example.service.RouteGapDiagnostic? = null,
    val vehicleDiagnostics: List<com.example.service.VehicleDiagnostic> = emptyList(),
    val fieldTestScenarios: List<com.example.service.FieldTestScenario> = emptyList(),
    val startupState: StartupState = StartupState(),
    val activeWalkToStopLeg: com.example.data.model.WalkingLeg? = null,
    val activeWalkToDestLeg: com.example.data.model.WalkingLeg? = null,
    val walkingRouteError: String? = null,
    val activeWalkingNav: com.example.data.model.ActiveWalkingNavState? = null,
    val isCleanMapMode: Boolean = false,
    val compassMode: CompassMode = CompassMode.NORTH_UP,
    val compassModeToken: Int = 0,
    val compassSensorAvailable: Boolean = true,
    val isJourneyPanelCollapsed: Boolean = false,
    val showCollapsedCtaPulse: Boolean = false,
    val hasArrivedAtBoardingStop: Boolean = false,
    val arrivedStopName: String? = null,
    val recentDestinations: List<SavedDestination> = emptyList(),
    val favoriteDestinations: List<SavedDestination> = emptyList(),
    val activeRoutePreviewLine: String? = null,
    val activeRoutePreviewOwner: String? = null,
) {
    /** True when the user has opened a selected journey in focused distraction-free mode. */
    val isActiveJourneyFocused: Boolean
        get() = homePlanner.activeJourney != null
    /** Line codes belonging to the currently selected journey option (or empty if none selected). */
    val activeJourneyLineCodes: Set<String>
        get() = homePlanner.activeJourney?.let { journey ->
            if (journey.legs.isNotEmpty()) journey.legs.map { it.lineCode }.toSet()
            else setOf(journey.lineCode)
        } ?: emptySet()

    /** All line codes participating in currently displayed journey options. */
    val journeyOptionLineCodes: Set<String>
        get() = buildSet {
            homePlanner.journeyOptions.forEach { opt ->
                if (opt.legs.isNotEmpty()) opt.legs.forEach { add(it.lineCode) }
                else add(opt.lineCode)
            }
        }

    /** Primary relevant lines for the current trip/filter state (keeps map uncluttered). */
    val relevantLineCodes: Set<String>
        get() = when {
            activeJourneyLineCodes.isNotEmpty() && selectedLines.isEmpty() -> activeJourneyLineCodes
            selectedLines.isNotEmpty() -> selectedLines
            journeyOptionLineCodes.isNotEmpty() -> journeyOptionLineCodes
            activeBusTracking != null -> setOf(activeBusTracking.lineCode)
            else -> emptySet()
        }

    /** Subtle secondary lines from other recommended journey options (hidden in focused active journey mode). */
    val dimmedRoutes: List<BusRoute>
        get() {
            if (!showRouteLines) return emptyList()
            if (homePlanner.activeJourney != null) return emptyList()
            if (lineDisplayMode == LineDisplayMode.ALL) return emptyList()
            if (activeJourneyLineCodes.isEmpty()) return emptyList()
            val normalizedSelected = selectedLines.map { it.trim().uppercase() }.toSet()
            val otherCodes = journeyOptionLineCodes - activeJourneyLineCodes - normalizedSelected
            if (otherCodes.isEmpty()) return emptyList()
            return routes.filter { it.code.trim().uppercase() in otherCodes && it.ways.any { w -> w.points.size >= 2 } }
        }

    val activeJourneyLegIndex: Int
        get() {
            val legs = homePlanner.activeJourney?.legs.orEmpty()
            if (legs.isEmpty()) return 0
            val idx = homePlanner.trackingState?.currentLegIndex ?: 0
            return idx.coerceIn(0, legs.lastIndex)
        }

    val activeJourneySelectedLeg: com.example.data.model.TransitLeg?
        get() = homePlanner.activeJourney?.legs?.getOrNull(activeJourneyLegIndex)

    /**
     * Concrete trackerId strictly for the active leg of the selected journey.
     * Never substitutes a vehicle from a different transfer leg.
     */
    val activeJourneySelectedTrackerId: String?
        get() {
            val journey = homePlanner.activeJourney ?: return null
            val leg = activeJourneySelectedLeg
            return if (leg != null) {
                leg.selectedVehicleTrackerId ?: leg.arrival.trackerId
            } else {
                journey.selectedTrackerIds.firstOrNull() ?: journey.arrival.trackerId
            }
        }

    val activeJourneySelectedVehicle: BusVehicle?
        get() {
            val tid = activeJourneySelectedTrackerId?.takeIf { it.isNotBlank() } ?: return null
            val legLine = (activeJourneySelectedLeg?.lineCode ?: homePlanner.activeJourney?.lineCode)
                ?.trim()?.uppercase()
            val route = legLine?.let { code -> routes.firstOrNull { it.code.trim().uppercase() == code } }
            if (route != null && !route.hasGpsCoverage) return null
            return vehicles.firstOrNull {
                it.trackerId == tid &&
                    it.trackerId.isNotBlank() &&
                    com.example.service.BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon)
            }
        }

    val activeJourneyIsVehicleStale: Boolean
        get() {
            val v = activeJourneySelectedVehicle ?: return false
            return v.trackerId in staleTrackerIds
        }

    val isActiveJourneyBusLost: Boolean
        get() = homePlanner.activeJourney != null &&
            (activeJourneySelectedVehicle == null || activeJourneyIsVehicleStale)

    val activeJourneyBusDistanceMeters: Double?
        get() {
            if (activeJourneySelectedVehicle == null || activeJourneyIsVehicleStale) return null
            val leg = activeJourneySelectedLeg
            val tracking = activeBusTracking
            return if (tracking != null && tracking.trackerId == activeJourneySelectedTrackerId && tracking.distanceMeters != null) {
                tracking.distanceMeters
            } else {
                leg?.arrival?.distanceMeters ?: homePlanner.activeJourney?.arrival?.distanceMeters
            }
        }

    val activeJourneyUserDistanceToStopMeters: Double?
        get() {
            val stop = activeJourneySelectedLeg?.boardingStop ?: homePlanner.activeJourney?.boardingStop ?: return null
            val lat = locationState.lat ?: return null
            val lon = locationState.lon ?: return null
            if (!locationState.hasPermission || !locationState.isGpsEnabled) return null
            return com.example.service.GeoMath.distanceMeters(
                GeoCoord(lat, lon),
                GeoCoord(stop.lat, stop.lon),
            )
        }

    val visibleVehicles: List<BusVehicle>
        get() {
            val trackedId = activeBusTracking?.trackerId
            val selectedId = selectedBus?.trackerId
            val activeJourneyTargetId = activeJourneySelectedTrackerId
            val journeyTrackerIds = homePlanner.activeJourney?.selectedTrackerIds.orEmpty().toSet()
            val mustIncludeIds = buildSet {
                trackedId?.let(::add)
                selectedId?.let(::add)
                activeJourneyTargetId?.let(::add)
                addAll(journeyTrackerIds)
            }
            val routeCoverageByCode = routes.associate { it.code.trim().uppercase() to it.hasGpsCoverage }
            val validVehicles = vehicles.filter {
                it.trackerId.isNotBlank() &&
                    com.example.service.BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon) &&
                    (routeCoverageByCode[it.line.trim().uppercase()] ?: true)
            }
            if (!showBuses) {
                return if (mustIncludeIds.isEmpty()) emptyList()
                else validVehicles.filter { it.trackerId in mustIncludeIds }
            }
            val normalizedSelected = selectedLines.map { it.trim().uppercase() }.toSet()
            val normalizedActiveJourney = activeJourneyLineCodes.map { it.trim().uppercase() }.toSet()
            val normalizedOptions = journeyOptionLineCodes.map { it.trim().uppercase() }.toSet()
            val baseList = when {
                homePlanner.activeJourney != null ->
                    validVehicles.filter { it.line.trim().uppercase() in normalizedActiveJourney }
                lineDisplayMode == LineDisplayMode.ALL -> validVehicles
                normalizedSelected.isNotEmpty() ->
                    validVehicles.filter { it.line.trim().uppercase() in normalizedSelected }
                normalizedOptions.isNotEmpty() ->
                    validVehicles.filter { it.line.trim().uppercase() in normalizedOptions }
                else -> emptyList()
            }
            if (mustIncludeIds.isEmpty()) return baseList
            val extras = validVehicles.filter { it.trackerId in mustIncludeIds && baseList.none { b -> b.trackerId == it.trackerId } }
            return if (extras.isEmpty()) baseList else baseList + extras
        }

    val visibleStops: List<BusStop>
        get() {
            // In Focused Active Journey Mode, strictly show ONLY the selected A..H segment(s) stops
            // matched by exact physical stop.id — never leak unrelated nearby stops onto the route.
            val activeJourney = homePlanner.activeJourney
            if (activeJourney != null && !homePlanner.isManualStopMapSelectionActive) {
                val segmentStops = activeJourney.activeSegmentStops()
                if (segmentStops.isNotEmpty()) {
                    val ambiguousPairStops = if (activeJourney.isDirectionAmbiguous &&
                        activeJourney.alternativeBoardingStops.isNotEmpty()
                    ) {
                        activeJourney.alternativeBoardingStops
                    } else {
                        emptyList()
                    }
                    return (segmentStops + ambiguousPairStops).distinctBy { it.id }
                }
            }

            val uniqueStops = stops.distinctBy { it.id }
            if (homePlanner.isManualStopMapSelectionActive) return uniqueStops

            val normalizedSelected = selectedLines.map { it.trim().uppercase() }.toSet()
            val filterCodes = when {
                normalizedSelected.isNotEmpty() -> normalizedSelected
                lineDisplayMode == LineDisplayMode.ALL -> emptySet()
                relevantLineCodes.isNotEmpty() -> relevantLineCodes.map { it.trim().uppercase() }.toSet()
                else -> emptySet()
            }

            val mustIncludeIds = buildSet {
                selectedStop?.id?.let(::add)
                activeBusTracking?.stop?.id?.let(::add)
                if (filterCodes.isEmpty() || homePlanner.showJourneyResultsSheet) {
                    homePlanner.selectedOriginStop?.id?.let(::add)
                    homePlanner.selectedDestinationStop?.id?.let(::add)
                }
                if (homePlanner.showJourneyResultsSheet) {
                    homePlanner.alternativeStops.forEach { add(it.stop.id) }
                }
            }

            if (!showStops) {
                return if (selectedStop == null && activeBusTracking?.stop == null) emptyList()
                else uniqueStops.filter { it.id == selectedStop?.id || it.id == activeBusTracking?.stop?.id }
            }
            if (lineDisplayMode == LineDisplayMode.ALL && normalizedSelected.isEmpty()) return uniqueStops
            if (filterCodes.isEmpty()) {
                return if (mustIncludeIds.isEmpty()) emptyList()
                else uniqueStops.filter { it.id in mustIncludeIds }
            }

            // Prefer authoritative route.stops membership for selected lines so stops off the
            // actual route geometry never leak through loose stop.lines tags.
            val matchingRoutes = routes.filter { it.code.trim().uppercase() in filterCodes }
            val authoritativeRouteStopIds = matchingRoutes
                .flatMap { it.stops }
                .map { it.id }
                .toSet()
            val hasAuthoritativeMatches = authoritativeRouteStopIds.isNotEmpty() &&
                uniqueStops.any { it.id in authoritativeRouteStopIds }

            return uniqueStops.filter { stop ->
                val isOnSelectedRoute = if (hasAuthoritativeMatches) {
                    stop.id in authoritativeRouteStopIds
                } else {
                    stop.lines.any { it.trim().uppercase() in filterCodes }
                }
                isOnSelectedRoute || stop.id in mustIncludeIds
            }
        }

    val visibleRoutes: List<BusRoute>
        get() {
            val normalizedActive = activeJourneyLineCodes.map { it.trim().uppercase() }.toSet()
            val normalizedSelected = selectedLines.map { it.trim().uppercase() }.toSet()
            val normalizedRelevant = relevantLineCodes.map { it.trim().uppercase() }.toSet()
            val withGeometry = routes.filter { it.ways.any { w -> w.points.size >= 2 } }
            if (!showRouteLines) {
                // Active journey priority: keep active journey line(s) visible while exploring
                return if (normalizedActive.isNotEmpty()) {
                    withGeometry.filter { it.code.trim().uppercase() in normalizedActive }
                } else {
                    emptyList()
                }
            }
            return when {
                homePlanner.activeJourney != null ->
                    withGeometry.filter { it.code.trim().uppercase() in normalizedActive }
                lineDisplayMode == LineDisplayMode.ALL -> withGeometry
                normalizedSelected.isNotEmpty() ->
                    withGeometry.filter { it.code.trim().uppercase() in normalizedSelected }
                normalizedRelevant.isNotEmpty() ->
                    withGeometry.filter { it.code.trim().uppercase() in normalizedRelevant }
                else -> emptyList()
            }
        }

    val effectiveOriginCoord: GeoCoord
        get() {
            val manualPlace = homePlanner.selectedOriginPlace
            if (homePlanner.originSourceMode == OriginSourceMode.MANUAL_STOP && manualPlace != null) {
                return GeoCoord(manualPlace.lat, manualPlace.lon)
            }
            val manual = homePlanner.selectedOriginStop
            if (homePlanner.originSourceMode == OriginSourceMode.MANUAL_STOP && manual != null) {
                return GeoCoord(manual.lat, manual.lon)
            }
            val lat = locationState.lat
            val lon = locationState.lon
            val isInBanjaLuka = homePlanner.originSourceMode == OriginSourceMode.MY_LOCATION &&
                locationState.hasPermission &&
                locationState.isGpsEnabled &&
                lat != null && lon != null &&
                lat in 44.55..44.98 && lon in 16.90..17.45
            return if (isInBanjaLuka) GeoCoord(lat!!, lon!!) else BanjaLukaSeedData.banjaLukaCenter
        }

    val isUsingBoskaFallback: Boolean
        get() {
            if (homePlanner.originSourceMode == OriginSourceMode.BOSKA_CENTER) return true
            if (homePlanner.originSourceMode == OriginSourceMode.MANUAL_STOP &&
                (homePlanner.selectedOriginPlace != null || homePlanner.selectedOriginStop != null)
            ) return false
            val lat = locationState.lat
            val lon = locationState.lon
            val validGps = locationState.hasPermission &&
                locationState.isGpsEnabled &&
                lat != null && lon != null &&
                lat in 44.55..44.98 && lon in 16.90..17.45
            return !validGps
        }

    val filteredCatalogRoutes: List<BusRoute>
        get() {
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) return routes
            return routes.filter {
                it.code.lowercase().contains(q) || it.name.lowercase().contains(q)
            }
        }

    val filteredPickerStops: List<BusStop>
        get() {
            val q = homePlanner.stopPickerQuery.trim().lowercase()
            val origin = effectiveOriginCoord
            val baseList = if (q.isEmpty()) {
                stops
            } else {
                stops.filter { stop ->
                    stop.name.lowercase().contains(q) ||
                        (stop.directionHint?.lowercase()?.contains(q) == true) ||
                        stop.lines.any { it.lowercase().contains(q) }
                }
            }
            return baseList.sortedBy { GeoMath.distanceMeters(origin, GeoCoord(it.lat, it.lon)) }
        }
}

class MainMapViewModel(
    private val container: AppContainer,
) : ViewModel() {

    private val routeService = container.routeService
    private val locationService = container.locationService
    private val arrivalService = container.arrivalEstimationService
    private val destinationSearchService = container.destinationSearchService
    private val journeyPlannerService = container.journeyPlannerService
    private val journeyTrackingService = container.journeyTrackingService
    private val walkingDirectionsService = container.walkingDirectionsService
    private val walkingRouteProvider = container.walkingRouteProvider
    val scheduleService: com.example.service.ScheduleService = container.scheduleService

    private val mapPreferences = container.mapPreferences
    private val destinationHistoryStore = container.destinationHistoryStore
    private val _destinationHistory = MutableStateFlow(
        destinationHistoryStore.getRecents() to destinationHistoryStore.getFavorites(),
    )
    private val _selectedLines = MutableStateFlow<Set<String>>(mapPreferences.getSelectedLines())
    private val _showRouteLines = MutableStateFlow(mapPreferences.isShowRouteLines())
    private val _showStops = MutableStateFlow(mapPreferences.isShowStops())
    private val _showBuses = MutableStateFlow(mapPreferences.isShowBuses())
    private val _vehicles = MutableStateFlow<List<BusVehicle>>(emptyList())
    private val _selectedBus = MutableStateFlow<BusVehicle?>(null)
    private val _busDetailStopContext = MutableStateFlow<BusStop?>(null)
    private val _busDetailArrival = MutableStateFlow<TrackedBusArrival?>(null)
    private val _selectedStop = MutableStateFlow<BusStop?>(null)
    private val _nearbyStopChoices = MutableStateFlow<List<BusStop>>(emptyList())
    private val _arrivalSortMode = MutableStateFlow(ArrivalSortMode.BY_TIME)
    private val _searchQuery = MutableStateFlow("")
    private val _showFilterSheet = MutableStateFlow(false)
    private val _showDataInfoSheet = MutableStateFlow(false)
    private val _isCleanMapMode = MutableStateFlow(false)
    private val _dataSourceMode = MutableStateFlow(DataSourceMode.BLINFO_LIVE)
    private val _mapTileStyle = MutableStateFlow(MapTileStyle.CARTO_POSITRON)
    private val _isRefreshing = MutableStateFlow(false)
    private val _lastUpdatedSec = MutableStateFlow(0L)
    private val _statusWarning = MutableStateFlow<String?>(null)
    private val _recenterRequestToken = MutableStateFlow(0)
    private val _is3DTiltEnabled = MutableStateFlow(
        mapPreferences.getMapViewMode() == com.example.data.model.MapViewMode.MODE_3D
    )
    private val _cameraTiltRequestToken = MutableStateFlow(0)
    private val _lineDisplayMode = MutableStateFlow(
        if (mapPreferences.hasExplicitLineDisplayMode()) {
            mapPreferences.getLineDisplayMode()
        } else {
            LineDisplayMode.ALL
        }
    )
    private val _appThemeMode = MutableStateFlow(mapPreferences.getAppThemeMode())
    val appThemeMode: StateFlow<AppThemeMode> = _appThemeMode.asStateFlow()
    private val _homePlanner = MutableStateFlow(HomePlannerState(isExpanded = false))
    private val _focusRequest = MutableStateFlow<MapFocusRequest?>(null)
    private val _boundsRequest = MutableStateFlow<MapBoundsRequest?>(null)
    private val _activeTrackedTarget = MutableStateFlow<TrackedBusTarget?>(null)
    private val _activeBusTracking = MutableStateFlow<ActiveBusTrackingState?>(null)
    private val _isAutoFollowPaused = MutableStateFlow(false)
    private val _compassMode = MutableStateFlow(CompassMode.NORTH_UP)
    private val _compassModeToken = MutableStateFlow(0)
    private val _compassSensorAvailable = MutableStateFlow(true)
    private val _isJourneyPanelCollapsed = MutableStateFlow(false)
    private val _showCollapsedCtaPulse = MutableStateFlow(false)
    private val _debugModeEnabled = MutableStateFlow(mapPreferences.isDebugModeEnabled())
    private val _showDiagnosticsSheet = MutableStateFlow(false)
    private val _show13BGapOverlay = MutableStateFlow(false)
    private val _startupState = MutableStateFlow(StartupState())
    val startupState: StateFlow<StartupState> = _startupState.asStateFlow()
    private val _stopArrivals = MutableStateFlow<List<StopArrival>>(emptyList())
    private val _stopLineGroups = MutableStateFlow<List<StopLineGroup>>(emptyList())
    private val _lineDiagnostics = MutableStateFlow<List<com.example.service.LineDiagnostic>>(emptyList())
    private val _route13BGap = MutableStateFlow<com.example.service.RouteGapDiagnostic?>(null)
    private val _vehicleDiagnostics = MutableStateFlow<List<com.example.service.VehicleDiagnostic>>(emptyList())
    private val _walkingState = MutableStateFlow(WalkingUiState())
    private val diagnosticsService = container.routeDiagnosticsService
    private val fieldTestScenarios = diagnosticsService.buildFieldTestScenarios()

    private var pollingJob: Job? = null
    private var searchJob: Job? = null
    private var journeySearchJob: Job? = null
    private var journeyRefreshJob: Job? = null
    private var stopArrivalsJob: Job? = null
    private var activeTrackingJob: Job? = null
    private var busDetailEvalJob: Job? = null
    private var diagnosticsJob: Job? = null
    private var walkingFetchJob: Job? = null
    private var walkingRerouteJob: Job? = null
    private var slowLoadingJob: Job? = null
    private var mapTimeoutJob: Job? = null
    private var startupFinishJob: Job? = null
    private var introHardTimeoutJob: Job? = null
    private var inFlightSearchKey: String? = null
    private val searchGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val journeySelectionSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val activeTrackingSessionId = java.util.concurrent.atomic.AtomicLong(0L)
    private val routePreviewTokenSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val _routePreviewStack = MutableStateFlow<List<RoutePreviewState>>(emptyList())
    private var preTrackingSelectedLines: Set<String>? = null
    private var preTrackingLineDisplayMode: LineDisplayMode? = null
    private var lastAutoFitBusCoord: GeoCoord? = null
    private var consecutiveArrivedStopSamples: Int = 0
    private var lastPlanTimestampMs: Long = 0L
    private var lastWalkingRerouteMs: Long = 0L
    internal var plannerInvocationCount: Int = 0
        private set
    private var hasInitialized = false
    @Volatile
    private var latestRoutes: List<BusRoute> = emptyList()
    @Volatile
    private var latestStops: List<BusStop> = emptyList()

    private val baseDataFlow = combine(
        routeService.routesFlow.onStart { emit(emptyList()) },
        routeService.stopsFlow.onStart { emit(emptyList()) },
        _vehicles,
        _selectedLines,
    ) { routes, stops, vehicles, selectedLines ->
        latestRoutes = routes
        latestStops = stops
        BaseTransitBundle(routes, stops, vehicles, selectedLines)
    }

    private val selectionFlow = combine(
        _selectedBus,
        _selectedStop,
        _arrivalSortMode,
        _searchQuery,
    ) { bus, stop, sortMode, query ->
        SelectionBundle(bus, stop, sortMode, query)
    }

    private val chromeFlow = combine(
        _showFilterSheet,
        _showDataInfoSheet,
        _dataSourceMode,
        _mapTileStyle,
        combine(_isRefreshing, _isCleanMapMode) { refreshing, clean -> refreshing to clean },
    ) { showFilter, showInfo, sourceMode, tileStyle, refreshAndClean ->
        ChromeBundle(showFilter, showInfo, sourceMode, tileStyle, refreshAndClean.first, refreshAndClean.second)
    }

    private val metaFlow = combine(
        _lastUpdatedSec,
        _statusWarning,
        locationService.locationState,
        _recenterRequestToken,
        combine(_is3DTiltEnabled, _cameraTiltRequestToken) { is3d, token -> is3d to token },
    ) { lastUpdated, warning, loc, recenterToken, tiltPair ->
        MetaBundle(lastUpdated, warning, loc, recenterToken, tiltPair.first, tiltPair.second)
    }

    private val debugFlow = combine(
        _debugModeEnabled,
        _showDiagnosticsSheet,
        _show13BGapOverlay,
        _startupState,
    ) { enabled, showSheet, showGap, startup ->
        DebugBundle(enabled, showSheet, showGap, startup)
    }

    private val layerVisibilityFlow = combine(
        _showRouteLines,
        _showStops,
        _showBuses,
    ) { showRoutes, showStops, showBuses ->
        Triple(showRoutes, showStops, showBuses)
    }

    private val plannerFlow = combine(
        _lineDisplayMode,
        _appThemeMode,
        _homePlanner,
        combine(_focusRequest, layerVisibilityFlow) { focus, layers -> focus to layers },
        debugFlow,
    ) { displayMode, themeMode, planner, focusAndLayers, dbg ->
        PlannerBundle(
            lineDisplayMode = displayMode,
            appThemeMode = themeMode,
            homePlanner = planner,
            focusRequest = focusAndLayers.first,
            debugModeEnabled = dbg.debugModeEnabled,
            showDiagnosticsSheet = dbg.showDiagnosticsSheet,
            show13BGapOverlay = dbg.show13BGapOverlay,
            startupState = dbg.startupState,
            showRouteLines = focusAndLayers.second.first,
            showStops = focusAndLayers.second.second,
            showBuses = focusAndLayers.second.third,
        )
    }

    private val compassAndPanelFlow = combine(
        _compassMode,
        _compassModeToken,
        _compassSensorAvailable,
        combine(_isJourneyPanelCollapsed, _showCollapsedCtaPulse) { collapsed, cta -> collapsed to cta },
        combine(_destinationHistory, _routePreviewStack) { hist, stack -> hist to stack.lastOrNull() },
    ) { mode, token, available, panelPair, histAndPreview ->
        CompassPanelBundle(
            mode = mode,
            token = token,
            sensorAvailable = available,
            isJourneyPanelCollapsed = panelPair.first,
            showCollapsedCtaPulse = panelPair.second,
            recentDestinations = histAndPreview.first.first,
            favoriteDestinations = histAndPreview.first.second,
            routePreview = histAndPreview.second,
        )
    }

    private val trackingExtrasFlow = combine(
        _busDetailStopContext,
        _busDetailArrival,
        combine(_nearbyStopChoices, compassAndPanelFlow) { nearby, cp -> nearby to cp },
        combine(_boundsRequest, _walkingState) { bounds, walk -> bounds to walk },
        combine(_activeBusTracking, _isAutoFollowPaused) { tracking, paused -> tracking to paused },
    ) { detailStop, detailArr, nearbyAndCompass, boundsAndWalk, trackingPair ->
        TrackingExtrasBundle(
            busDetailStopContext = detailStop,
            busDetailArrival = detailArr,
            nearbyStopChoices = nearbyAndCompass.first,
            boundsRequest = boundsAndWalk.first,
            activeBusTracking = trackingPair.first,
            isAutoFollowPaused = trackingPair.second,
            walkingState = boundsAndWalk.second,
            compassPanel = nearbyAndCompass.second,
        )
    }

    private val backgroundResultsFlow = combine(
        _stopArrivals,
        _stopLineGroups,
        _lineDiagnostics,
        _route13BGap,
        _vehicleDiagnostics,
    ) { arrivals, lineGroups, lineDiags, gap13B, vehDiags ->
        BackgroundResultsBundle(arrivals, lineGroups, lineDiags, gap13B, vehDiags)
    }

    private val coreUiFlow = combine(
        baseDataFlow,
        selectionFlow,
        chromeFlow,
        metaFlow,
        plannerFlow,
    ) { base, sel, chrome, meta, planner ->
        CoreUiBundle(base, sel, chrome, meta, planner)
    }

    // Pure lightweight state assembly on Main thread — NO pathfinding, graph building, or ETA calculation here!
    val uiState: StateFlow<MainMapUiState> = combine(
        coreUiFlow,
        backgroundResultsFlow,
        trackingExtrasFlow,
    ) { core, bg, tx ->
        val base = core.base
        val sel = core.sel
        val chrome = core.chrome
        val meta = core.meta
        val planner = core.planner

        // Keep selected bus coordinates synced with latest snapshot
        val updatedSelectedBus = sel.bus?.let { current ->
            base.vehicles.find { it.trackerId == current.trackerId } ?: current
        }

        val hasCoords = meta.location.hasPermission &&
            meta.location.isGpsEnabled &&
            meta.location.lat != null &&
            meta.location.lon != null
        val userStale = hasCoords && !journeyTrackingService.isUserLocationFresh(meta.location)

        val routeByNormCode = base.routes.associateBy { it.code.trim().uppercase() }
        val staleIds = mutableSetOf<String>()
        val liveCounts = mutableMapOf<String, Int>()
        val staleCounts = mutableMapOf<String, Int>()
        base.vehicles.forEach { v ->
            if (v.trackerId.isBlank()) return@forEach
            if (!com.example.service.BlInfoLiveBusService.isValidBanjaLukaCoordinate(v.lat, v.lon)) return@forEach
            val key = v.line.trim().uppercase()
            val route = routeByNormCode[key]
            if (route != null && !route.hasGpsCoverage) return@forEach
            if (arrivalService.isVehicleStale(v)) {
                staleIds.add(v.trackerId)
                staleCounts[key] = (staleCounts[key] ?: 0) + 1
            } else {
                liveCounts[key] = (liveCounts[key] ?: 0) + 1
            }
        }

        MainMapUiState(
            routes = base.routes,
            stops = base.stops,
            vehicles = base.vehicles,
            selectedLines = base.selectedLines,
            selectedBus = updatedSelectedBus,
            busDetailStopContext = tx.busDetailStopContext,
            busDetailArrival = tx.busDetailArrival,
            selectedStop = sel.stop,
            nearbyStopChoices = tx.nearbyStopChoices,
            stopArrivals = bg.arrivals,
            stopLineGroups = bg.lineGroups,
            arrivalSortMode = sel.sortMode,
            searchQuery = sel.query,
            showFilterSheet = chrome.showFilter,
            showDataInfoSheet = chrome.showInfo,
            dataSourceMode = chrome.sourceMode,
            mapTileStyle = chrome.tileStyle,
            isRefreshing = chrome.refreshing,
            lastUpdatedSec = meta.lastUpdated,
            statusWarning = meta.warning,
            locationState = meta.location,
            isUserLocationStale = userStale,
            recenterRequestToken = meta.recenterToken,
            is3DTiltEnabled = meta.is3DTiltEnabled,
            cameraTiltRequestToken = meta.cameraTiltRequestToken,
            lineDisplayMode = planner.lineDisplayMode,
            showAllRoutesOnMap = planner.lineDisplayMode == LineDisplayMode.ALL,
            showRouteLines = planner.showRouteLines,
            showStops = planner.showStops,
            showBuses = planner.showBuses,
            staleTrackerIds = staleIds,
            liveCountByLine = liveCounts,
            staleCountByLine = staleCounts,
            appThemeMode = planner.appThemeMode,
            homePlanner = planner.homePlanner,
            focusRequest = planner.focusRequest,
            boundsRequest = tx.boundsRequest,
            activeBusTracking = tx.activeBusTracking,
            isAutoFollowPaused = tx.isAutoFollowPaused,
            debugModeEnabled = planner.debugModeEnabled,
            showDiagnosticsSheet = planner.showDiagnosticsSheet,
            show13BGapOverlay = planner.show13BGapOverlay,
            lineDiagnostics = bg.lineDiags,
            route13BGap = bg.gap13B,
            vehicleDiagnostics = bg.vehDiags,
            fieldTestScenarios = if (planner.debugModeEnabled) fieldTestScenarios else emptyList(),
            startupState = planner.startupState,
            activeWalkToStopLeg = tx.walkingState.walkToStopLeg,
            activeWalkToDestLeg = tx.walkingState.walkToDestLeg,
            walkingRouteError = tx.walkingState.errorMessage,
            activeWalkingNav = tx.walkingState.activeNav,
            isCleanMapMode = chrome.isCleanMapMode,
            compassMode = tx.compassPanel.mode,
            compassModeToken = tx.compassPanel.token,
            compassSensorAvailable = tx.compassPanel.sensorAvailable,
            isJourneyPanelCollapsed = tx.compassPanel.isJourneyPanelCollapsed,
            showCollapsedCtaPulse = tx.compassPanel.showCollapsedCtaPulse,
            hasArrivedAtBoardingStop = tx.walkingState.hasArrivedAtBoardingStop,
            arrivedStopName = tx.walkingState.arrivedStopName,
            recentDestinations = tx.compassPanel.recentDestinations,
            favoriteDestinations = tx.compassPanel.favoriteDestinations,
            activeRoutePreviewLine = tx.compassPanel.routePreview?.previewLineCode,
            activeRoutePreviewOwner = tx.compassPanel.routePreview?.owner,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MainMapUiState(),
    )

    init {
        startBackgroundObservers()
        startInitializationIfNeeded()
    }

    /**
     * Observes only the minimal keys needed for stop arrivals, live journey ETA refreshes,
     * and debug diagnostics — executing all heavy work off Main on Dispatchers.Default with cancellation.
     */
    private fun startBackgroundObservers() {
        // 1. Stop arrivals & per-vehicle line groups computed on Dispatchers.Default ONLY when stop/routes/vehicles/sort change.
        //    Never triggers journey planner recalculation!
        viewModelScope.launch {
            combine(
                _selectedStop,
                routeService.routesFlow,
                _vehicles,
                _arrivalSortMode,
            ) { stop, routes, vehicles, sortMode ->
                StopArrivalsKey(stop, routes, vehicles, sortMode)
            }.collect { key ->
                stopArrivalsJob?.cancel()
                val stop = key.stop
                if (stop == null || key.routes.isEmpty()) {
                    _stopArrivals.value = emptyList()
                    _stopLineGroups.value = emptyList()
                    return@collect
                }
                stopArrivalsJob = viewModelScope.launch {
                    val computed = try {
                        withContext(Dispatchers.Default) {
                            val flat = arrivalService.estimateArrivalsForStop(
                                stop = stop,
                                routes = key.routes,
                                vehicles = key.vehicles,
                                sortMode = key.sortMode,
                            )
                            val grouped = arrivalService.buildStopLineGroups(
                                stop = stop,
                                routes = key.routes,
                                vehicles = key.vehicles,
                                sortMode = key.sortMode,
                            )
                            flat to grouped
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        com.example.service.TransitPerfLogger.warn(
                            "stopArrivals failed: ${t::class.simpleName}:${t.message}",
                            t,
                        )
                        emptyList<StopArrival>() to emptyList()
                    }
                    _stopArrivals.value = computed.first
                    _stopLineGroups.value = computed.second
                }
            }
        }

        // 1b. Active live bus tracking (shared by "Prati putovanje" and "Prati ovaj autobus")
        viewModelScope.launch {
            combine(
                _activeTrackedTarget,
                routeService.routesFlow,
                _vehicles,
                locationService.locationState,
            ) { target, routes, vehicles, loc ->
                ActiveTrackingKey(target, routes, vehicles, loc)
            }.collect { key ->
                activeTrackingJob?.cancel()
                val target = key.target
                if (target == null) {
                    activeTrackingSessionId.incrementAndGet()
                    _activeBusTracking.value = null
                    return@collect
                }
                val sessionId = activeTrackingSessionId.get()
                activeTrackingJob = viewModelScope.launch {
                    val route = key.routes.find { it.code.trim().uppercase() == target.lineCode.trim().uppercase() }
                    val state = try {
                        withContext(Dispatchers.Default) {
                            journeyTrackingService.buildActiveBusTrackingState(
                                trackerId = target.trackerId,
                                lineCode = target.lineCode,
                                stop = target.stop,
                                route = route,
                                vehicles = key.vehicles,
                                locationState = key.location,
                                arrivalEstimationService = arrivalService,
                                journeyId = target.journeyId,
                                isFromJourney = target.isFromJourney,
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        com.example.service.TransitPerfLogger.warn(
                            "activeTracking failed: ${t::class.simpleName}:${t.message}",
                            t,
                        )
                        null
                    }
                    // Discard stale async results if the user pressed X or started a different tracking session
                    if (!isActive || activeTrackingSessionId.get() != sessionId || _activeTrackedTarget.value == null) {
                        return@launch
                    }
                    _activeBusTracking.value = state
                    if (state != null && !_isAutoFollowPaused.value) {
                        val busCoord = state.vehicle?.let { GeoCoord(it.lat, it.lon) }
                        val movedSignificantly = busCoord != null && (
                            lastAutoFitBusCoord == null ||
                                GeoMath.distanceMeters(lastAutoFitBusCoord!!, busCoord) > 45.0
                            )
                        if (movedSignificantly) {
                            lastAutoFitBusCoord = busCoord
                            emitTrackingBounds(state, key.location)
                        }
                    }
                }
            }
        }

        // 1c. Refresh busDetailArrival live when inspecting a concrete bus in context of a stop
        viewModelScope.launch {
            combine(
                _selectedBus.map { it?.trackerId to it?.line }.distinctUntilChanged(),
                _busDetailStopContext,
                routeService.routesFlow,
                _vehicles,
            ) { busKey, stopCtx, routes, vehicles ->
                BusDetailEvalKey(busKey.first, busKey.second, stopCtx, routes, vehicles)
            }.collect { key ->
                busDetailEvalJob?.cancel()
                val trackerId = key.trackerId
                val lineCode = key.lineCode
                val stop = key.stop
                if (trackerId == null || lineCode == null || stop == null) {
                    _busDetailArrival.value = null
                    return@collect
                }
                busDetailEvalJob = viewModelScope.launch {
                    val route = key.routes.find { it.code == lineCode }
                    val eval = try {
                        withContext(Dispatchers.Default) {
                            arrivalService.evaluateSingleVehicleForStop(
                                trackerId = trackerId,
                                lineCode = lineCode,
                                stop = stop,
                                route = route,
                                vehicles = key.vehicles,
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    _busDetailArrival.value = eval
                }
            }
        }

        // 1b. Dedicated walking navigation GPS observer — fires on every distinct real GPS fix
        //     (including timestampMs) so 2-sample arrival confirmation works even when standing still.
        viewModelScope.launch {
            locationService.locationState
                .distinctUntilChanged { a, b ->
                    a.lat == b.lat &&
                        a.lon == b.lon &&
                        a.timestampMs == b.timestampMs &&
                        a.hasPermission == b.hasPermission &&
                        a.isGpsEnabled == b.isGpsEnabled
                }
                .collect { loc ->
                    updateWalkingNavigationProgress(loc)
                }
        }

        // 2. Live GPS journey ETA refreshes ONLY while in RESULTS step, throttled so 4s GPS ticks
        //    never trigger excessive full planner recalculations or run when origin/dest aren't set!
        viewModelScope.launch {
            val plannerRefreshKeyFlow = _homePlanner.map { hp ->
                val isVisible = hp.currentStep == PlanningStep.RESULTS &&
                    (hp.showJourneyResultsSheet || hp.activeJourney != null) &&
                    hp.hasExplicitOriginSelection
                JourneyRefreshTrigger(
                    isVisible = isVisible,
                    destCoord = hp.destinationCoord,
                    originSourceMode = hp.originSourceMode,
                    originId = hp.selectedOriginPlace?.id ?: hp.selectedOriginStop?.id,
                    activeJourneyId = hp.activeJourney?.id,
                    isTracking = hp.isTrackingJourney,
                )
            }.distinctUntilChanged()

            combine(
                plannerRefreshKeyFlow,
                routeService.routesFlow,
                _vehicles,
                locationService.locationState.map { GeoCoordKey(it.lat, it.lon, it.hasPermission, it.isGpsEnabled) }.distinctUntilChanged(),
            ) { trigger, routes, vehicles, _ ->
                Triple(trigger, routes, vehicles)
            }.collect { (trigger, routes, vehicles) ->
                // Also resolve pending GPS origin automatically when a real Banja Luka fix arrives
                val pendingHp = _homePlanner.value
                if (pendingHp.gpsOriginPending && pendingHp.currentStep == PlanningStep.ORIGIN && pendingHp.destinationCoord != null) {
                    val realGps = resolveRealGpsOrigin(locationService.locationState.value)
                    if (realGps != null) {
                        _homePlanner.update {
                            it.copy(
                                gpsOriginPending = false,
                                gpsOriginError = null,
                                originSourceMode = OriginSourceMode.MY_LOCATION,
                                hasExplicitOriginSelection = true,
                                currentStep = PlanningStep.RESULTS,
                            )
                        }
                        launchJourneySearch(originCoord = realGps, destCoord = pendingHp.destinationCoord!!)
                        return@collect
                    }
                }

                // Skip if a user-initiated search is already running or nothing active is shown
                if (!trigger.isVisible || trigger.destCoord == null || routes.isEmpty()) {
                    journeyRefreshJob?.cancel()
                    return@collect
                }
                if (journeySearchJob?.isActive == true) return@collect

                // Throttle automatic background GPS-tick refreshes to >= 15s to prevent redundant re-plans
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastPlanTimestampMs < GPS_REFRESH_THROTTLE_MS) {
                    return@collect
                }

                journeyRefreshJob?.cancel()
                val refreshGen = searchGeneration.get()
                journeyRefreshJob = viewModelScope.launch {
                    val plannerSnapshot = _homePlanner.value
                    val destCoord = plannerSnapshot.destinationCoord ?: return@launch
                    val originCoord = resolveStrictOrigin(plannerSnapshot, locationService.locationState.value)
                        ?: return@launch
                    try {
                        lastPlanTimestampMs = System.currentTimeMillis()
                        plannerInvocationCount += 1
                        val (refreshedResult, refreshedActive, updatedTracking) = withContext(Dispatchers.Default) {
                            val jobActive = currentCoroutineContext()
                            val res = journeyPlannerService.planJourneysWithDiagnostics(
                                origin = originCoord,
                                destination = destCoord,
                                routes = routes,
                                vehicles = vehicles,
                                isCancelled = { !jobActive.isActive || searchGeneration.get() != refreshGen },
                            )
                            val opts = res.options
                            val active = plannerSnapshot.activeJourney?.let { cur ->
                                opts.find { it.id == cur.id } ?: reconcileActiveJourneyWithLiveFeed(
                                    journey = cur,
                                    routes = routes,
                                    vehicles = vehicles,
                                )
                            }
                            val tracking = if (plannerSnapshot.isTrackingJourney && active != null) {
                                journeyTrackingService.evaluateTracking(
                                    journey = active,
                                    userLocation = originCoord,
                                    destinationCoord = destCoord,
                                    activeVehicles = vehicles,
                                )
                            } else {
                                null
                            }
                            Triple(res, active, tracking)
                        }
                        if (!isActive || searchGeneration.get() != refreshGen || journeySearchJob?.isActive == true) return@launch
                        val refreshedOptions = refreshedResult.options
                        if (updatedTracking != null && refreshedActive != null) {
                            val activeLeg = refreshedActive.legs.getOrNull(updatedTracking.currentLegIndex)
                            val curTarget = _activeTrackedTarget.value
                            if (activeLeg != null && curTarget != null && curTarget.isFromJourney) {
                                val nextTid = activeLeg.selectedVehicleTrackerId ?: activeLeg.arrival.trackerId
                                if (curTarget.lineCode != activeLeg.lineCode || curTarget.trackerId != nextTid) {
                                    _activeTrackedTarget.value = curTarget.copy(
                                        trackerId = nextTid,
                                        lineCode = activeLeg.lineCode,
                                        stop = activeLeg.boardingStop,
                                    )
                                }
                            }
                        }
                        _homePlanner.update { cur ->
                            if (cur.destinationCoord != destCoord || cur.currentStep != PlanningStep.RESULTS) return@update cur
                            cur.copy(
                                journeyOptions = refreshedOptions,
                                journeySearchDiagnostic = if (refreshedOptions.isEmpty()) refreshedResult.diagnostic else null,
                                noDirectRouteMessage = refreshedOptions.isEmpty() && cur.activeJourney == null,
                                activeJourney = cur.activeJourney?.let { refreshedActive ?: it },
                                trackingState = if (cur.isTrackingJourney) updatedTracking else null,
                            )
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        com.example.service.TransitPerfLogger.warn(
                            "journeyRefresh failed: ${t::class.simpleName}:${t.message}",
                            t,
                        )
                    }
                }
            }
        }

        // 3. Debug diagnostics computed on Dispatchers.Default ONLY when DEBUG mode is active (cached graph!)
        viewModelScope.launch {
            combine(
                _debugModeEnabled,
                _showDiagnosticsSheet,
                _show13BGapOverlay,
                _selectedBus.map { it?.trackerId }.distinctUntilChanged(),
                routeService.routesFlow,
            ) { enabled, showSheet, showGap, selBusId, routes ->
                DiagnosticsTrigger(enabled, showSheet, showGap, selBusId != null, routes)
            }.combine(_vehicles) { trig, vehicles ->
                trig to vehicles
            }.collect { (trig, vehicles) ->
                diagnosticsJob?.cancel()
                if (!trig.enabled || trig.routes.isEmpty()) {
                    if (!trig.enabled) {
                        _lineDiagnostics.value = emptyList()
                        _route13BGap.value = null
                        _vehicleDiagnostics.value = emptyList()
                    }
                    return@collect
                }
                if (!trig.showSheet && !trig.showGap && !trig.hasSelectedBus) return@collect

                diagnosticsJob = viewModelScope.launch {
                    val stopsSnapshot = latestStops
                    try {
                        val result = withContext(Dispatchers.Default) {
                            val graph = container.transitGraphService.buildOrGetGraph(trig.routes)
                            val lineDiags = if (trig.showSheet) {
                                diagnosticsService.buildLineDiagnostics(trig.routes, stopsSnapshot, vehicles, graph)
                            } else {
                                _lineDiagnostics.value
                            }
                            val gap13B = _route13BGap.value
                                ?: diagnosticsService.inspectRouteGap("13B", trig.routes, stopsSnapshot)
                            val vehDiags = if (trig.showSheet || trig.hasSelectedBus) {
                                diagnosticsService.inspectVehicles(vehicles, trig.routes)
                            } else {
                                _vehicleDiagnostics.value
                            }
                            Triple(lineDiags, gap13B, vehDiags)
                        }
                        _lineDiagnostics.value = result.first
                        _route13BGap.value = result.second
                        _vehicleDiagnostics.value = result.third
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        com.example.service.TransitPerfLogger.warn(
                            "diagnostics failed: ${t::class.simpleName}:${t.message}",
                            t,
                        )
                    }
                }
            }
        }
    }

    /**
     * Runs real startup initialization exactly once per ViewModel lifecycle,
     * preventing duplicate seeding/requests on configuration changes or rotations.
     */
    private fun startInitializationIfNeeded() {
        if (hasInitialized) return
        hasInitialized = true

        // Inform user gracefully if initialization takes longer than 4s
        slowLoadingJob = viewModelScope.launch {
            delay(SLOW_LOADING_HINT_MS)
            if (_startupState.value.isSplashVisible && !_startupState.value.isReadyToShowApp) {
                _startupState.update { it.copy(isSlowLoading = true) }
            }
        }

        // Hard safety guard: never lock the user on the intro if animations or APIs stall
        introHardTimeoutJob = viewModelScope.launch {
            delay(INTRO_HARD_TIMEOUT_MS)
            if (_startupState.value.isSplashVisible) {
                onIntroAnimationFinished()
            }
        }

        // Parallel non-blocking warmup for the 2026 timetable catalog (never blocks app entry)
        viewModelScope.launch(Dispatchers.Default) {
            runCatching { container.scheduleService.getActiveDocument() }
                .onFailure { t ->
                    com.example.service.TransitPerfLogger.warn(
                        "scheduleService warmup failed: ${t::class.simpleName}:${t.message}",
                        t,
                    )
                }
            _startupState.update { it.copy(scheduleLoaded = true) }
        }

        // Never hang indefinitely waiting for map tiles when offline
        mapTimeoutJob = viewModelScope.launch {
            delay(MAP_STYLE_TIMEOUT_MS)
            val cur = _startupState.value
            if (!cur.mapReady && !cur.mapLoadTimedOut) {
                _startupState.update {
                    it.copy(
                        mapLoadTimedOut = true,
                        offlineNotice = it.offlineNotice
                            ?: "Offline režim: prikazujemo lokalne linije dok mapa ne bude dostupna.",
                    )
                }
                tryFinishStartup()
            }
        }

        viewModelScope.launch {
            _startupState.update { it.copy(phase = StartupPhase.LOADING_ROUTES) }
            routeService.ensureSeeded()
            val routes = routeService.routesFlow.first { it.isNotEmpty() }
            latestRoutes = routes
            _startupState.update { it.copy(routesLoaded = true) }

            // Warm up transit graph off the main thread so first journey search is instant
            withContext(Dispatchers.Default) {
                container.transitGraphService.buildGraph(routes)
            }

            // Non-blocking GPS permission & state check (never blocks app launch if denied)
            locationService.refreshPermissionAndStart()
            val locState = locationService.locationState.value
            val gpsNote = when {
                !locState.hasPermission -> "GPS dozvola nije odobrena – aplikacija radi bez vaše lokacije."
                !locState.isGpsEnabled -> "GPS je isključen – aplikacija radi uz ručni izbor polaska."
                else -> null
            }
            _startupState.update {
                it.copy(
                    servicesInitialized = true,
                    gpsPermissionChecked = true,
                    gpsNotice = gpsNote,
                    phase = if (it.mapReady || it.mapLoadTimedOut) {
                        StartupPhase.CONNECTING_BUSES
                    } else {
                        StartupPhase.PREPARING_MAP
                    },
                )
            }

            // Bounded initial GPS bus fetch so offline/slow API never stalls startup
            val fetchedInTime = withTimeoutOrNull(BUS_INITIAL_FETCH_TIMEOUT_MS) {
                refreshBusesInternal()
                true
            } ?: false
            _startupState.update {
                it.copy(
                    busFetchFinished = true,
                    offlineNotice = if (!fetchedInTime) {
                        it.offlineNotice ?: "Trenutno nema veze sa autobusima; koriste se lokalni podaci."
                    } else {
                        it.offlineNotice
                    },
                    phase = if (it.mapReady || it.mapLoadTimedOut) {
                        it.phase
                    } else {
                        StartupPhase.PREPARING_MAP
                    },
                )
            }

            tryFinishStartup()
            startPolling()
        }
    }

    fun onMapStyleLoaded() {
        mapTimeoutJob?.cancel()
        if (_startupState.value.mapReady) return
        _startupState.update {
            it.copy(
                mapReady = true,
                offlineNotice = if (it.busFetchFinished) it.offlineNotice else null,
                phase = if (!it.busFetchFinished && it.servicesInitialized) {
                    StartupPhase.CONNECTING_BUSES
                } else {
                    it.phase
                },
            )
        }
        tryFinishStartup()
    }

    fun onMapStyleFailed() {
        mapTimeoutJob?.cancel()
        if (_startupState.value.mapReady || _startupState.value.mapLoadTimedOut) return
        _startupState.update {
            it.copy(
                mapLoadTimedOut = true,
                offlineNotice = "Offline režim: prikazujemo lokalne linije dok mapa ne bude dostupna.",
            )
        }
        tryFinishStartup()
    }

    /**
     * Called once by the cinematic intro when its timeline completes (or when Reduce Motion
     * finishes its short static reveal). Never replays on background resume or config changes
     * because [hasInitialized] and [StartupState.introCompleted] live in ViewModel state.
     */
    fun onIntroAnimationFinished() {
        introHardTimeoutJob?.cancel()
        slowLoadingJob?.cancel()
        val snapshot = _startupState.value
        if (snapshot.introCompleted && !snapshot.isSplashVisible) return
        val stillLoading = !snapshot.isReadyToShowApp
        _startupState.update {
            it.copy(
                introCompleted = true,
                isSplashVisible = false,
                isSlowLoading = false,
                isBackgroundSyncing = stillLoading,
            )
        }
    }

    private fun tryFinishStartup() {
        val snapshot = _startupState.value
        if (!snapshot.isReadyToShowApp) return
        slowLoadingJob?.cancel()
        mapTimeoutJob?.cancel()
        _startupState.update {
            it.copy(
                phase = StartupPhase.READY,
                isSlowLoading = false,
                isBackgroundSyncing = false,
            )
        }
        // Let the 4–5s cinematic intro finish smoothly instead of cutting short on fast loads.
        if (snapshot.introCompleted && snapshot.isSplashVisible && startupFinishJob == null) {
            startupFinishJob = viewModelScope.launch {
                delay(READY_FLASH_MS)
                _startupState.update { it.copy(isSplashVisible = false, isBackgroundSyncing = false) }
            }
        }
    }

    private fun startPolling() {
        pollingJob?.cancel()
        pollingJob = viewModelScope.launch {
            while (isActive) {
                // Delay first because startInitializationIfNeeded() just executed the initial fetch.
                delay(4000L)
                refreshBusesInternal()
            }
        }
    }

    fun refreshNow() {
        viewModelScope.launch { refreshBusesInternal() }
    }

    private suspend fun refreshBusesInternal() {
        val routesSnapshot = latestRoutes
        if (routesSnapshot.isEmpty()) return
        _isRefreshing.value = true
        val mode = _dataSourceMode.value
        val fetchDispatcher = if (mode == DataSourceMode.BLINFO_LIVE) Dispatchers.IO else Dispatchers.Default
        try {
            val snapshot = withTimeoutOrNull(BUS_POLL_TIMEOUT_MS) {
                withContext(fetchDispatcher) {
                    val fetched = when (mode) {
                        DataSourceMode.MOCK_DEV -> container.mockLiveBusService.fetchSnapshot(routesSnapshot)
                        DataSourceMode.BLINFO_LIVE -> container.blInfoLiveBusService.fetchSnapshot(routesSnapshot)
                    }
                    arrivalService.recordVehicles(fetched.vehicles)
                    fetched
                }
            }
            if (snapshot != null) {
                _vehicles.value = snapshot.vehicles
                _lastUpdatedSec.value = snapshot.timestamp
                _statusWarning.value = null
            } else if (mode == DataSourceMode.BLINFO_LIVE) {
                com.example.service.TransitPerfLogger.warn("Live bus fetch timed out after ${BUS_POLL_TIMEOUT_MS}ms")
                _statusWarning.value = if (_vehicles.value.isNotEmpty()) "live_stale" else "live_unavailable"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            com.example.service.TransitPerfLogger.warn("refreshBusesInternal failed: ${t::class.simpleName}:${t.message}", t)
            if (mode == DataSourceMode.BLINFO_LIVE) {
                _statusWarning.value = if (_vehicles.value.isNotEmpty()) "live_stale" else "live_unavailable"
            }
        } finally {
            _isRefreshing.value = false
        }
    }

    fun toggleLineSelection(lineCode: String) {
        val norm = lineCode.trim().uppercase()
        // If user picks a specific line while in ALL mode, switch cleanly into SELECTED mode with that line
        if (_lineDisplayMode.value == LineDisplayMode.ALL) {
            _lineDisplayMode.value = LineDisplayMode.SELECTED
            mapPreferences.setLineDisplayMode(LineDisplayMode.SELECTED)
            _selectedLines.value = setOf(norm)
            mapPreferences.setSelectedLines(setOf(norm))
        } else {
            _selectedLines.update { current ->
                val normalized = current.map { it.trim().uppercase() }.toSet()
                val next = if (norm in normalized) normalized - norm else normalized + norm
                mapPreferences.setSelectedLines(next)
                next
            }
        }
        // Clear bus selection if its line got filtered out
        val currentBus = _selectedBus.value
        val activeSet = _selectedLines.value
        if (currentBus != null && activeSet.isNotEmpty() && currentBus.line.trim().uppercase() !in activeSet) {
            _selectedBus.value = null
        }
    }

    fun selectSingleLine(lineCode: String) {
        val norm = lineCode.trim().uppercase()
        _lineDisplayMode.value = LineDisplayMode.SELECTED
        mapPreferences.setLineDisplayMode(LineDisplayMode.SELECTED)
        _selectedLines.value = setOf(norm)
        mapPreferences.setSelectedLines(setOf(norm))
        // Ensure complete route trajectory and all physical stops are visible when user taps "Prikaži trasu"
        _showRouteLines.value = true
        mapPreferences.setShowRouteLines(true)
        _showStops.value = true
        mapPreferences.setShowStops(true)
        _selectedStop.value = null
        // Exit any active journey focus lock so the full line and both directions render completely
        if (_homePlanner.value.activeJourney != null || _homePlanner.value.isManualStopMapSelectionActive) {
            clearWalkingState()
            _homePlanner.update {
                it.copy(
                    activeJourney = null,
                    isTrackingJourney = false,
                    trackingState = null,
                    isManualStopMapSelectionActive = false,
                )
            }
        }
        fitBoundsToLines(setOf(norm))
    }

    /**
     * Opens a temporary, non-persistent route preview for [lineCode] owned by [owner]
     * (e.g. `"bus_details"` or `"stop_arrivals"`). Snapshots the previous route display state
     * once so closing the dialog via X restores the exact prior view without altering
     * [mapPreferences], GPS, camera, zoom, tilt, theme, or active navigation.
     */
    fun showTemporaryRoutePreview(lineCode: String, owner: String): Long {
        val norm = lineCode.trim().uppercase()
        val currentStack = _routePreviewStack.value
        val existingIdx = currentStack.indexOfFirst { it.owner == owner }
        val token = routePreviewTokenSeq.incrementAndGet()
        if (existingIdx >= 0) {
            val existing = currentStack[existingIdx]
            val updated = existing.copy(previewLineCode = norm, token = token)
            _routePreviewStack.value = currentStack.toMutableList().apply { this[existingIdx] = updated }
            if (existingIdx == currentStack.lastIndex) {
                _lineDisplayMode.value = LineDisplayMode.SELECTED
                _selectedLines.value = setOf(norm)
                _showRouteLines.value = true
                _showStops.value = true
            }
            return token
        }
        val snapshot = RouteDisplaySnapshot(
            lineDisplayMode = _lineDisplayMode.value,
            selectedLines = _selectedLines.value,
            showRouteLines = _showRouteLines.value,
            showStops = _showStops.value,
            showBuses = _showBuses.value,
        )
        _routePreviewStack.value = currentStack + RoutePreviewState(
            owner = owner,
            previewLineCode = norm,
            snapshot = snapshot,
            token = token,
        )
        _lineDisplayMode.value = LineDisplayMode.SELECTED
        _selectedLines.value = setOf(norm)
        _showRouteLines.value = true
        _showStops.value = true
        return token
    }

    /**
     * Restores the exact route display state captured before [showTemporaryRoutePreview]
     * only if [owner] (and optional [token]) is present in the preview stack.
     * Supports independent overlapping dialogs via LIFO snapshot collapsing and guards
     * against stale async events.
     */
    fun dismissRoutePreview(owner: String, token: Long? = null): Boolean {
        val stack = _routePreviewStack.value
        val idx = stack.indexOfLast { it.owner == owner }
        if (idx < 0) return false
        val target = stack[idx]
        if (token != null && target.token != token) return false

        val mutable = stack.toMutableList()
        if (idx == mutable.lastIndex) {
            mutable.removeAt(idx)
            _routePreviewStack.value = mutable
            val newTop = mutable.lastOrNull()
            if (newTop != null) {
                _lineDisplayMode.value = LineDisplayMode.SELECTED
                _selectedLines.value = setOf(newTop.previewLineCode)
                _showRouteLines.value = true
                _showStops.value = true
            } else {
                val snap = target.snapshot
                _lineDisplayMode.value = snap.lineDisplayMode
                _selectedLines.value = snap.selectedLines
                _showRouteLines.value = snap.showRouteLines
                _showStops.value = snap.showStops
                _showBuses.value = snap.showBuses
            }
        } else {
            // Non-top dialog closed first: hand its snapshot upward so closing the top dialog
            // restores the true base map state rather than the closed dialog's temporary preview.
            val above = mutable[idx + 1]
            mutable[idx + 1] = above.copy(snapshot = target.snapshot)
            mutable.removeAt(idx)
            _routePreviewStack.value = mutable
        }
        return true
    }

    /**
     * Atomically commits confirmed draft selections from LineFilterSheet ("Potvrdi")
     * to ViewModel state and MapPreferences without losing camera position or GPS state.
     */
    fun applyLineFilter(
        mode: LineDisplayMode,
        selectedLines: Set<String>,
        showRouteLines: Boolean,
        showStops: Boolean,
        showBuses: Boolean,
    ) {
        val normalized = if (mode == LineDisplayMode.ALL) {
            emptySet()
        } else {
            selectedLines.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()
        }
        // Confirming an explicit filter supersedes any temporary dialog route preview.
        _routePreviewStack.value = emptyList()
        _lineDisplayMode.value = mode
        mapPreferences.setLineDisplayMode(mode)
        _selectedLines.value = normalized
        mapPreferences.setSelectedLines(normalized)
        _showRouteLines.value = showRouteLines
        mapPreferences.setShowRouteLines(showRouteLines)
        _showStops.value = showStops
        mapPreferences.setShowStops(showStops)
        _showBuses.value = showBuses
        mapPreferences.setShowBuses(showBuses)

        val currentBus = _selectedBus.value
        if (currentBus != null && mode == LineDisplayMode.SELECTED && normalized.isNotEmpty() &&
            currentBus.line.trim().uppercase() !in normalized
        ) {
            _selectedBus.value = null
        }
        val currentStop = _selectedStop.value
        if (currentStop != null && mode == LineDisplayMode.SELECTED && normalized.isNotEmpty()) {
            val routeStopIds = latestRoutes
                .filter { it.code.trim().uppercase() in normalized }
                .flatMap { it.stops }
                .map { it.id }
                .toSet()
            val stopBelongs = if (routeStopIds.isNotEmpty()) {
                currentStop.id in routeStopIds
            } else {
                currentStop.lines.any { it.trim().uppercase() in normalized }
            }
            if (!stopBelongs) {
                _selectedStop.value = null
            }
        }
        // Clear stale active journey lock when explicitly browsing lines from the filter sheet
        if (_homePlanner.value.activeJourney != null) {
            clearWalkingState()
            _homePlanner.update {
                it.copy(
                    activeJourney = null,
                    isTrackingJourney = false,
                    trackingState = null,
                )
            }
        }
        _showFilterSheet.value = false
        if (mode == LineDisplayMode.SELECTED && normalized.isNotEmpty()) {
            fitBoundsToLines(normalized)
        }
    }

    private fun fitBoundsToLines(lineCodes: Set<String>) {
        val normalized = lineCodes.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()
        if (normalized.isEmpty()) return
        val matchedRoutes = latestRoutes.filter { it.code.trim().uppercase() in normalized }
        if (matchedRoutes.isEmpty()) return
        val points = buildList {
            matchedRoutes.forEach { route ->
                route.ways.forEach { way ->
                    addAll(way.points)
                }
                route.stops.forEach { stop ->
                    add(GeoCoord(stop.lat, stop.lon))
                }
            }
        }
        if (points.isEmpty()) return
        requestMapBounds(
            points = points,
            paddingDp = 36,
            isPanelCollapsedHint = true,
            force2D = true,
        )
    }

    fun clearLineFilter() {
        _selectedLines.value = emptySet()
        mapPreferences.setSelectedLines(emptySet())
        _lineDisplayMode.value = LineDisplayMode.SELECTED
        mapPreferences.setLineDisplayMode(LineDisplayMode.SELECTED)
        _homePlanner.update { it.copy(matchedRouteSummary = null, noDirectRouteMessage = false) }
    }

    fun setShowRouteLines(show: Boolean) {
        _showRouteLines.value = show
        mapPreferences.setShowRouteLines(show)
    }

    fun setShowStops(show: Boolean) {
        _showStops.value = show
        mapPreferences.setShowStops(show)
    }

    fun setShowBuses(show: Boolean) {
        _showBuses.value = show
        mapPreferences.setShowBuses(show)
    }

    /**
     * Switches between SELECTED (manual line selection) and ALL (all 24 lines).
     * Never re-runs the journey planner and never clears active bus tracking!
     */
    fun setLineDisplayMode(mode: LineDisplayMode) {
        if (_lineDisplayMode.value == mode && (mode == LineDisplayMode.ALL || _selectedLines.value.isNotEmpty())) return
        _lineDisplayMode.value = mode
        mapPreferences.setLineDisplayMode(mode)
        if (mode == LineDisplayMode.ALL) {
            _selectedLines.value = emptySet()
            mapPreferences.setSelectedLines(emptySet())
        } else if (_homePlanner.value.activeJourney != null) {
            val active = _homePlanner.value.activeJourney!!
            val journeyLines = if (active.legs.isNotEmpty()) {
                active.legs.map { it.lineCode.trim().uppercase() }.toSet()
            } else {
                setOf(active.lineCode.trim().uppercase())
            }
            _selectedLines.value = journeyLines
            mapPreferences.setSelectedLines(journeyLines)
        }
    }

    fun toggleLineDisplayMode() {
        val next = if (_lineDisplayMode.value == LineDisplayMode.ALL) {
            LineDisplayMode.SELECTED
        } else {
            LineDisplayMode.ALL
        }
        setLineDisplayMode(next)
    }

    fun toggleShowAllRoutes() = toggleLineDisplayMode()

    /**
     * Switches between LIGHT, DARK (Midnight Blue), and SYSTEM themes immediately
     * and persists the preference locally. Never re-runs the journey planner, resets
     * camera state, or interrupts active bus tracking.
     */
    fun setAppThemeMode(mode: AppThemeMode) {
        if (_appThemeMode.value == mode) return
        _appThemeMode.value = mode
        mapPreferences.setAppThemeMode(mode)
    }

    fun toggleHomePanelExpanded() {
        _homePlanner.update { it.copy(isExpanded = !it.isExpanded) }
    }

    fun openOriginPicker() {
        val initial = destinationSearchService.searchLocalStops(
            query = "",
            stops = latestStops,
            originCoord = uiState.value.effectiveOriginCoord,
            limit = 15,
        )
        _homePlanner.update {
            it.copy(
                activePickerTarget = LocationPickerTarget.ORIGIN,
                stopPickerQuery = "",
                searchResults = initial,
                isSearchingDestination = false,
                noDirectRouteMessage = false,
            )
        }
    }

    fun openDestinationPicker() {
        _isCleanMapMode.value = false
        val initial = destinationSearchService.searchLocalStops(
            query = "",
            stops = latestStops,
            originCoord = uiState.value.effectiveOriginCoord,
            limit = 15,
        )
        _homePlanner.update {
            it.copy(
                isExpanded = true,
                activePickerTarget = LocationPickerTarget.DESTINATION,
                stopPickerQuery = "",
                searchResults = initial,
                isSearchingDestination = false,
                noDirectRouteMessage = false,
            )
        }
    }

    fun closeStopPicker() {
        searchJob?.cancel()
        _homePlanner.update {
            it.copy(
                activePickerTarget = null,
                stopPickerQuery = "",
                isSearchingDestination = false,
            )
        }
    }

    fun onStopPickerQueryChanged(query: String) {
        val originCoord = uiState.value.effectiveOriginCoord
        val localHits = destinationSearchService.searchLocalStops(
            query = query,
            stops = latestStops,
            originCoord = originCoord,
            limit = if (query.isBlank()) 15 else 6,
        )
        _homePlanner.update {
            it.copy(
                stopPickerQuery = query,
                searchResults = localHits,
                isSearchingDestination = query.trim().length >= 2,
            )
        }

        searchJob?.cancel()
        if (query.trim().length >= 2) {
            searchJob = viewModelScope.launch {
                // Debounce typing to respect Nominatim rate limits
                delay(550L)
                val merged = try {
                    withContext(Dispatchers.IO) {
                        destinationSearchService.searchDestinations(
                            query = query,
                            stops = latestStops,
                            originCoord = originCoord,
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    com.example.service.TransitPerfLogger.warn("destinationSearch failed: ${t::class.simpleName}:${t.message}", t)
                    localHits
                }
                _homePlanner.update { current ->
                    if (current.stopPickerQuery == query) {
                        current.copy(searchResults = merged, isSearchingDestination = false)
                    } else {
                        current
                    }
                }
            }
        }
    }

    fun useMyLocationAsOrigin() {
        locationService.refreshPermissionAndStart()
        searchJob?.cancel()
        val loc = locationService.locationState.value
        val realGps = resolveRealGpsOrigin(loc)
        val destCoord = _homePlanner.value.destinationCoord

        if (!loc.hasPermission) {
            _homePlanner.update {
                it.copy(
                    originSourceMode = OriginSourceMode.MY_LOCATION,
                    isManualStopMapSelectionActive = false,
                    showManualOriginStopSheet = false,
                    selectedOriginStop = null,
                    selectedOriginPlace = null,
                    hasExplicitOriginSelection = false,
                    gpsOriginPending = true,
                    gpsOriginError = null,
                    activePickerTarget = null,
                    stopPickerQuery = "",
                    isSearchingDestination = false,
                    noDirectRouteMessage = false,
                    matchedRouteSummary = null,
                )
            }
            return
        }

        if (realGps == null) {
            // Never substitute city center (Boska) for GPS!
            _homePlanner.update {
                it.copy(
                    originSourceMode = OriginSourceMode.MY_LOCATION,
                    isManualStopMapSelectionActive = false,
                    showManualOriginStopSheet = false,
                    selectedOriginStop = null,
                    selectedOriginPlace = null,
                    hasExplicitOriginSelection = false,
                    gpsOriginPending = loc.isGpsEnabled,
                    gpsOriginError = "Trenutna GPS lokacija nije dostupna ili je izvan Banje Luke. Odaberi polaznu stanicu ručno.",
                    activePickerTarget = null,
                    stopPickerQuery = "",
                    isSearchingDestination = false,
                    noDirectRouteMessage = false,
                    matchedRouteSummary = null,
                )
            }
            return
        }

        _homePlanner.update {
            it.copy(
                originSourceMode = OriginSourceMode.MY_LOCATION,
                hasExplicitOriginSelection = true,
                isManualStopMapSelectionActive = false,
                showManualOriginStopSheet = false,
                gpsOriginPending = false,
                gpsOriginError = null,
                selectedOriginStop = null,
                selectedOriginPlace = null,
                activePickerTarget = null,
                stopPickerQuery = "",
                isSearchingDestination = false,
                noDirectRouteMessage = false,
                matchedRouteSummary = null,
                activeJourney = null,
                journeyOptions = emptyList(),
                isTrackingJourney = false,
                trackingState = null,
                currentStep = if (destCoord != null) PlanningStep.RESULTS else PlanningStep.ORIGIN,
            )
        }
        requestMapFocus(realGps, zoom = 15.2)
        if (destCoord != null) {
            launchJourneySearch(originCoord = realGps, destCoord = destCoord)
        }
    }

    fun onGpsOriginPermissionResult(granted: Boolean) {
        locationService.refreshPermissionAndStart()
        val waiting = _homePlanner.value.gpsOriginPending
        if (!waiting) return
        if (!granted) {
            _homePlanner.update {
                it.copy(
                    gpsOriginPending = false,
                    hasExplicitOriginSelection = false,
                    gpsOriginError = "GPS dozvola nije odobrena. Odaberi polaznu stanicu ručno.",
                )
            }
            return
        }
        val realGps = resolveRealGpsOrigin(locationService.locationState.value)
        val destCoord = _homePlanner.value.destinationCoord
        if (realGps != null && destCoord != null) {
            _homePlanner.update {
                it.copy(
                    originSourceMode = OriginSourceMode.MY_LOCATION,
                    hasExplicitOriginSelection = true,
                    gpsOriginPending = false,
                    gpsOriginError = null,
                    currentStep = PlanningStep.RESULTS,
                )
            }
            requestMapFocus(realGps, zoom = 15.2)
            launchJourneySearch(originCoord = realGps, destCoord = destCoord)
        } else if (realGps == null && !locationService.locationState.value.isGpsEnabled) {
            _homePlanner.update {
                it.copy(
                    gpsOriginPending = false,
                    gpsOriginError = "GPS je isključen na uređaju. Odaberi polaznu stanicu ručno.",
                )
            }
        }
    }

    /**
     * Activates Step 2B: direct map selection over all 399 physical stops without requiring GPS.
     */
    fun startManualOriginMapSelection() {
        searchJob?.cancel()
        journeySearchJob?.cancel()
        _homePlanner.update {
            it.copy(
                currentStep = PlanningStep.ORIGIN,
                originSourceMode = OriginSourceMode.MANUAL_STOP,
                isManualStopMapSelectionActive = true,
                showManualOriginStopSheet = false,
                gpsOriginPending = false,
                gpsOriginError = null,
                activePickerTarget = null,
                stopPickerQuery = "",
                isSearchingDestination = false,
                noDirectRouteMessage = false,
            )
        }
    }

    fun openManualOriginSearchSheet() {
        _homePlanner.update {
            it.copy(
                currentStep = PlanningStep.ORIGIN,
                originSourceMode = OriginSourceMode.MANUAL_STOP,
                isManualStopMapSelectionActive = true,
                showManualOriginStopSheet = true,
                stopPickerQuery = "",
                gpsOriginPending = false,
                gpsOriginError = null,
            )
        }
    }

    fun closeManualOriginSearchSheet() {
        _homePlanner.update {
            it.copy(showManualOriginStopSheet = false, stopPickerQuery = "")
        }
    }

    /**
     * Selects an exact physical [BusStop] by ID as the journey origin without ever substituting
     * another nearby stop, works completely without GPS permission, and runs planning if destination is set.
     */
    fun selectExactOriginStop(stop: BusStop) {
        searchJob?.cancel()
        val destCoord = _homePlanner.value.destinationCoord
        val place = DestinationResult(
            id = "stop_${stop.id}",
            name = stop.name,
            address = stop.directionHint ?: "",
            lat = stop.lat,
            lon = stop.lon,
            locationType = "Stanica",
            stop = stop,
        )
        _selectedStop.value = null
        _nearbyStopChoices.value = emptyList()
        if (_activeTrackedTarget.value?.isFromJourney == true) {
            _activeTrackedTarget.value = null
            _activeBusTracking.value = null
            _isAutoFollowPaused.value = false
            lastAutoFitBusCoord = null
        }
        _selectedLines.value = emptySet()
        _homePlanner.update {
            it.copy(
                originSourceMode = OriginSourceMode.MANUAL_STOP,
                hasExplicitOriginSelection = true,
                isManualStopMapSelectionActive = false,
                showManualOriginStopSheet = false,
                gpsOriginPending = false,
                gpsOriginError = null,
                selectedOriginStop = stop,
                selectedOriginPlace = place,
                activePickerTarget = null,
                stopPickerQuery = "",
                isSearchingDestination = false,
                noDirectRouteMessage = false,
                matchedRouteSummary = null,
                activeJourney = null,
                journeyOptions = emptyList(),
                isTrackingJourney = false,
                trackingState = null,
                currentStep = if (destCoord != null) PlanningStep.RESULTS else PlanningStep.ORIGIN,
            )
        }
        requestMapFocus(GeoCoord(stop.lat, stop.lon), zoom = 15.4)
        if (destCoord != null) {
            launchJourneySearch(originCoord = GeoCoord(stop.lat, stop.lon), destCoord = destCoord)
        }
    }

    fun goBackStep() {
        searchJob?.cancel()
        journeySearchJob?.cancel()
        journeyRefreshJob?.cancel()
        searchGeneration.incrementAndGet()
        inFlightSearchKey = null
        val cur = _homePlanner.value
        when {
            cur.showManualOriginStopSheet -> {
                _homePlanner.update { it.copy(showManualOriginStopSheet = false, stopPickerQuery = "") }
            }
            cur.isManualStopMapSelectionActive -> {
                _homePlanner.update { it.copy(isManualStopMapSelectionActive = false) }
            }
            _walkingState.value.activeNav != null -> {
                // Back in WALK MODE: stop walking nav and return to the suggested journeys list.
                backToJourneyResults()
            }
            cur.activeJourney != null -> {
                // Back in Journey Details: return to the suggested journeys list.
                backToJourneyResults()
            }
            cur.currentStep == PlanningStep.RESULTS -> {
                // Back on Results list: return to home planner screen while preserving saved global line filters.
                clearWalkingState()
                _isJourneyPanelCollapsed.value = false
                if (_activeTrackedTarget.value?.isFromJourney == true) {
                    _activeTrackedTarget.value = null
                    _activeBusTracking.value = null
                    _isAutoFollowPaused.value = false
                    lastAutoFitBusCoord = null
                }
                _selectedLines.value = mapPreferences.getSelectedLines()
                _lineDisplayMode.value = if (mapPreferences.hasExplicitLineDisplayMode()) {
                    mapPreferences.getLineDisplayMode()
                } else {
                    LineDisplayMode.ALL
                }
                _homePlanner.update {
                    it.copy(
                        currentStep = PlanningStep.DESTINATION,
                        showJourneyResultsSheet = false,
                        isPlanningJourney = false,
                        activeJourney = null,
                        isTrackingJourney = false,
                        trackingState = null,
                    )
                }
            }
            cur.currentStep == PlanningStep.ORIGIN -> {
                _homePlanner.update {
                    it.copy(
                        currentStep = PlanningStep.DESTINATION,
                        isManualStopMapSelectionActive = false,
                        showManualOriginStopSheet = false,
                        gpsOriginPending = false,
                        gpsOriginError = null,
                    )
                }
            }
        }
    }

    fun startNewTrip() = clearTripInputs()

    fun useBoskaAsOrigin() {
        searchJob?.cancel()
        val destCoord = _homePlanner.value.destinationCoord
        _homePlanner.update {
            it.copy(
                originSourceMode = OriginSourceMode.BOSKA_CENTER,
                hasExplicitOriginSelection = true,
                isManualStopMapSelectionActive = false,
                showManualOriginStopSheet = false,
                gpsOriginPending = false,
                gpsOriginError = null,
                selectedOriginStop = null,
                selectedOriginPlace = null,
                activePickerTarget = null,
                stopPickerQuery = "",
                isSearchingDestination = false,
                noDirectRouteMessage = false,
                matchedRouteSummary = null,
                currentStep = if (destCoord != null) PlanningStep.RESULTS else PlanningStep.ORIGIN,
            )
        }
        requestMapFocus(BanjaLukaSeedData.banjaLukaCenter, zoom = 15.2)
        if (destCoord != null) {
            launchJourneySearch(originCoord = BanjaLukaSeedData.banjaLukaCenter, destCoord = destCoord)
        }
    }

    fun selectDestinationResult(result: DestinationResult) {
        val target = _homePlanner.value.activePickerTarget ?: return
        searchJob?.cancel()
        if (target == LocationPickerTarget.ORIGIN) {
            val exactStop = result.stop
            if (exactStop != null) {
                selectExactOriginStop(exactStop)
            } else {
                val destCoord = _homePlanner.value.destinationCoord
                _selectedLines.value = emptySet()
                _homePlanner.update {
                    it.copy(
                        originSourceMode = OriginSourceMode.MANUAL_STOP,
                        hasExplicitOriginSelection = true,
                        isManualStopMapSelectionActive = false,
                        showManualOriginStopSheet = false,
                        gpsOriginPending = false,
                        gpsOriginError = null,
                        selectedOriginStop = null,
                        selectedOriginPlace = result,
                        activePickerTarget = null,
                        stopPickerQuery = "",
                        isSearchingDestination = false,
                        noDirectRouteMessage = false,
                        matchedRouteSummary = null,
                        activeJourney = null,
                        journeyOptions = emptyList(),
                        isTrackingJourney = false,
                        trackingState = null,
                        currentStep = if (destCoord != null) PlanningStep.RESULTS else PlanningStep.ORIGIN,
                    )
                }
                requestMapFocus(GeoCoord(result.lat, result.lon), zoom = 15.4)
                if (destCoord != null) {
                    launchJourneySearch(originCoord = GeoCoord(result.lat, result.lon), destCoord = destCoord)
                }
            }
            return
        }

        // DESTINATION selection: invalidate stale results & NEVER plan before origin is explicitly chosen!
        journeySearchJob?.cancel()
        journeyRefreshJob?.cancel()
        searchGeneration.incrementAndGet()
        inFlightSearchKey = null
        if (_activeTrackedTarget.value?.isFromJourney == true) {
            _activeTrackedTarget.value = null
            _activeBusTracking.value = null
            _isAutoFollowPaused.value = false
            lastAutoFitBusCoord = null
        }
        _isJourneyPanelCollapsed.value = false
        _selectedLines.value = mapPreferences.getSelectedLines()

        val prev = _homePlanner.value
        // Persist successfully selected destination locally (never failed searches).
        recordRecentDestination(result)
        val newDestCoord = GeoCoord(result.lat, result.lon)
        val sameAsManualOrigin = prev.selectedOriginStop != null &&
            (prev.selectedOriginStop.id == result.stop?.id ||
                GeoMath.distanceMeters(GeoCoord(prev.selectedOriginStop.lat, prev.selectedOriginStop.lon), newDestCoord) < 35.0)
        val keepExistingOrigin = prev.hasExplicitOriginSelection &&
            !sameAsManualOrigin &&
            (prev.originSourceMode != OriginSourceMode.MY_LOCATION || resolveRealGpsOrigin(locationService.locationState.value) != null)
        val shouldReplanImmediately = prev.currentStep == PlanningStep.RESULTS && keepExistingOrigin

        _homePlanner.update { current ->
            current.copy(
                isExpanded = true,
                selectedDestinationStop = result.stop,
                selectedDestinationPlace = result,
                selectedOriginStop = if (keepExistingOrigin) current.selectedOriginStop else null,
                selectedOriginPlace = if (keepExistingOrigin) current.selectedOriginPlace else null,
                hasExplicitOriginSelection = keepExistingOrigin,
                activePickerTarget = null,
                stopPickerQuery = "",
                isSearchingDestination = false,
                isManualStopMapSelectionActive = false,
                showManualOriginStopSheet = false,
                gpsOriginPending = false,
                gpsOriginError = null,
                isPlanningJourney = false,
                journeySearchError = null,
                noDirectRouteMessage = false,
                matchedRouteSummary = null,
                journeyOptions = emptyList(),
                showJourneyResultsSheet = false,
                activeJourney = null,
                isTrackingJourney = false,
                trackingState = null,
                currentStep = if (shouldReplanImmediately) PlanningStep.RESULTS else PlanningStep.ORIGIN,
            )
        }
        requestMapFocus(newDestCoord, zoom = 15.4)
        if (shouldReplanImmediately) {
            val originCoord = resolveStrictOrigin(_homePlanner.value, locationService.locationState.value)
            if (originCoord != null) {
                launchJourneySearch(originCoord = originCoord, destCoord = newDestCoord)
            } else {
                _homePlanner.update { it.copy(currentStep = PlanningStep.ORIGIN, hasExplicitOriginSelection = false) }
            }
        }
    }

    fun selectStopForPicker(stop: BusStop) {
        selectDestinationResult(
            DestinationResult(
                id = "stop_${stop.id}",
                name = stop.name,
                address = stop.directionHint ?: "",
                lat = stop.lat,
                lon = stop.lon,
                locationType = "Stanica",
                stop = stop,
            )
        )
    }

    fun swapOriginDestination() {
        val current = _homePlanner.value
        val destPlace = current.selectedDestinationPlace
        val destStop = current.selectedDestinationStop
        if (destPlace == null && destStop == null) return
        val prevOriginPlace = current.selectedOriginPlace
        val prevOriginStop = current.selectedOriginStop
        if (_activeTrackedTarget.value?.isFromJourney == true) {
            _activeTrackedTarget.value = null
            _activeBusTracking.value = null
            _isAutoFollowPaused.value = false
            lastAutoFitBusCoord = null
        }
        _homePlanner.update {
            it.copy(
                originSourceMode = OriginSourceMode.MANUAL_STOP,
                selectedOriginStop = destStop,
                selectedOriginPlace = destPlace,
                selectedDestinationStop = prevOriginStop,
                selectedDestinationPlace = prevOriginPlace,
                noDirectRouteMessage = false,
                matchedRouteSummary = null,
                journeyOptions = emptyList(),
                showJourneyResultsSheet = false,
                activeJourney = null,
                isTrackingJourney = false,
            )
        }
    }

    /**
     * Full unified reset triggered by the X button on a selected journey, top bar, or planner.
     * Clears ALL trip-specific state (journey, route highlights, boarding/alighting markers,
     * walking navigation, trip-linked tracking, collapsed tab, pending async results),
     * while PRESERVING global user preferences (saved line filters, layers, and theme).
     */
    fun clearTripInputs() {
        searchJob?.cancel()
        journeySearchJob?.cancel()
        journeyRefreshJob?.cancel()
        searchGeneration.incrementAndGet()
        journeySelectionSeq.incrementAndGet()
        inFlightSearchKey = null
        clearWalkingState()
        _isCleanMapMode.value = false
        _isJourneyPanelCollapsed.value = false
        _showCollapsedCtaPulse.value = false
        _compassMode.value = CompassMode.NORTH_UP
        _compassModeToken.update { it + 1 }
        // Restore user's saved global line filter preferences instead of wiping them
        _selectedLines.value = mapPreferences.getSelectedLines()
        _lineDisplayMode.value = if (mapPreferences.hasExplicitLineDisplayMode()) {
            mapPreferences.getLineDisplayMode()
        } else {
            LineDisplayMode.ALL
        }
        if (_activeTrackedTarget.value?.isFromJourney == true) {
            _activeTrackedTarget.value = null
            _activeBusTracking.value = null
            _isAutoFollowPaused.value = false
            lastAutoFitBusCoord = null
        } else {
            _isAutoFollowPaused.value = false
        }
        _homePlanner.update {
            it.copy(
                isExpanded = false,
                currentStep = PlanningStep.DESTINATION,
                originSourceMode = OriginSourceMode.MY_LOCATION,
                hasExplicitOriginSelection = false,
                isManualStopMapSelectionActive = false,
                showManualOriginStopSheet = false,
                gpsOriginPending = false,
                gpsOriginError = null,
                selectedOriginStop = null,
                selectedOriginPlace = null,
                selectedDestinationStop = null,
                selectedDestinationPlace = null,
                isPlanningJourney = false,
                journeySearchError = null,
                journeySearchDiagnostic = null,
                noDirectRouteMessage = false,
                matchedRouteSummary = null,
                journeyOptions = emptyList(),
                showJourneyResultsSheet = false,
                activeJourney = null,
                isTrackingJourney = false,
                trackingState = null,
                alternativeStops = emptyList(),
                selectedAlternativeStopId = null,
                primaryOriginStopBackup = null,
                primaryBoardingStopName = null,
                originalJourneyOptions = emptyList(),
            )
        }
    }

    fun dismissNoDirectRouteMessage() {
        _homePlanner.update { it.copy(noDirectRouteMessage = false, journeySearchError = null) }
    }

    fun findQuickRoute() {
        val planner = _homePlanner.value
        val destCoord = planner.destinationCoord ?: run {
            openDestinationPicker()
            return
        }
        if (!planner.hasExplicitOriginSelection) {
            _homePlanner.update { it.copy(currentStep = PlanningStep.ORIGIN) }
            return
        }
        val originCoord = resolveStrictOrigin(planner, locationService.locationState.value) ?: run {
            _homePlanner.update {
                it.copy(
                    currentStep = PlanningStep.ORIGIN,
                    hasExplicitOriginSelection = false,
                    gpsOriginError = "Trenutna GPS lokacija nije dostupna. Odaberi polaznu stanicu ručno.",
                )
            }
            return
        }
        launchJourneySearch(originCoord = originCoord, destCoord = destCoord)
    }

    fun reopenJourneyResultsSheet() {
        if (_homePlanner.value.journeyOptions.isNotEmpty()) {
            _homePlanner.update { it.copy(showJourneyResultsSheet = true, currentStep = PlanningStep.RESULTS) }
        }
    }

    private fun launchJourneySearch(originCoord: GeoCoord, destCoord: GeoCoord) {
        val routesSnapshot = latestRoutes
        val vehiclesSnapshot = _vehicles.value
        val searchKey = "${originCoord.lat},${originCoord.lon}->${destCoord.lat},${destCoord.lon}|${routesSnapshot.size}"
        if (journeySearchJob?.isActive == true && inFlightSearchKey == searchKey) {
            return
        }

        journeyRefreshJob?.cancel()
        journeySearchJob?.cancel()
        val gen = searchGeneration.incrementAndGet()
        inFlightSearchKey = searchKey

        _selectedBus.value = null
        _selectedStop.value = null
        _isJourneyPanelCollapsed.value = false
        _selectedLines.value = emptySet()
        _homePlanner.update {
            it.copy(
                currentStep = PlanningStep.RESULTS,
                isPlanningJourney = true,
                journeySearchError = null,
                journeySearchDiagnostic = null,
                showJourneyResultsSheet = true,
                noDirectRouteMessage = false,
            )
        }

        journeySearchJob = viewModelScope.launch {
            try {
                lastPlanTimestampMs = System.currentTimeMillis()
                plannerInvocationCount += 1
                val planResult = withContext(Dispatchers.Default) {
                    val ctx = currentCoroutineContext()
                    journeyPlannerService.planJourneysWithDiagnostics(
                        origin = originCoord,
                        destination = destCoord,
                        routes = routesSnapshot,
                        vehicles = vehiclesSnapshot,
                        isCancelled = { !ctx.isActive || searchGeneration.get() != gen },
                    )
                }
                if (!isActive || searchGeneration.get() != gen || inFlightSearchKey != searchKey) return@launch
                inFlightSearchKey = null
                val options = planResult.options
                val primaryStop = options.firstOrNull()?.boardingStop
                val altStops = withContext(Dispatchers.Default) {
                    journeyPlannerService.findNearbyAlternativeBoardingStops(
                        origin = originCoord,
                        primaryStopId = primaryStop?.id,
                        selectedStopId = primaryStop?.id,
                        destination = destCoord,
                        routes = routesSnapshot,
                        vehicles = vehiclesSnapshot,
                    )
                }
                if (!isActive || searchGeneration.get() != gen) return@launch
                _homePlanner.update {
                    it.copy(
                        currentStep = PlanningStep.RESULTS,
                        isPlanningJourney = false,
                        journeySearchError = null,
                        journeySearchDiagnostic = if (options.isEmpty()) planResult.diagnostic else null,
                        journeyOptions = options,
                        showJourneyResultsSheet = true,
                        noDirectRouteMessage = options.isEmpty(),
                        matchedRouteSummary = options.firstOrNull()?.let { first ->
                            first.lineSequenceLabel to first.boardingStop.name
                        },
                        alternativeStops = altStops,
                        selectedAlternativeStopId = primaryStop?.id,
                        primaryOriginStopBackup = primaryStop,
                        primaryBoardingStopName = primaryStop?.name,
                        originalJourneyOptions = options,
                    )
                }
            } catch (ce: CancellationException) {
                if (inFlightSearchKey == searchKey) inFlightSearchKey = null
                throw ce
            } catch (t: Throwable) {
                com.example.service.TransitPerfLogger.error(
                    "launchJourneySearch failed: ${t::class.simpleName}:${t.message}",
                    t,
                )
                if (searchGeneration.get() != gen) return@launch
                if (inFlightSearchKey == searchKey) inFlightSearchKey = null
                _homePlanner.update {
                    it.copy(
                        isPlanningJourney = false,
                        journeySearchError = "Došlo je do greške pri planiranju rute. Pokušajte ponovo.",
                        journeySearchDiagnostic = null,
                        noDirectRouteMessage = true,
                        journeyOptions = emptyList(),
                    )
                }
            }
        }
    }

    fun closeJourneyResultsSheet() {
        journeySearchJob?.cancel()
        searchGeneration.incrementAndGet()
        inFlightSearchKey = null
        _homePlanner.update { it.copy(showJourneyResultsSheet = false, isPlanningJourney = false) }
    }

    fun selectJourneyOption(option: JourneyOption) {
        val selToken = journeySelectionSeq.incrementAndGet()
        val lineCodes = if (option.legs.isNotEmpty()) {
            option.legs.map { it.lineCode }.toSet()
        } else {
            setOf(option.lineCode)
        }
        _selectedLines.value = lineCodes
        _selectedBus.value = null
        _selectedStop.value = null
        _isCleanMapMode.value = false
        _isAutoFollowPaused.value = false
        clearWalkingState()
        _isJourneyPanelCollapsed.value = true
        _showCollapsedCtaPulse.value = true
        _homePlanner.update {
            it.copy(
                currentStep = PlanningStep.RESULTS,
                showJourneyResultsSheet = false,
                activeJourney = option,
                isTrackingJourney = false,
                trackingState = null,
            )
        }
        fitBoundsToActiveJourney(
            option = option,
            selectionToken = selToken,
            isCollapsed = true,
        )
        fetchValhallaWalkingLegsForJourney(option, selectionToken = selToken)
    }

    fun refocusActiveJourney() {
        val journey = _homePlanner.value.activeJourney ?: return
        _isAutoFollowPaused.value = false
        fitBoundsToActiveJourney(
            option = journey,
            selectionToken = journeySelectionSeq.get(),
            isCollapsed = _isJourneyPanelCollapsed.value,
        )
    }

    private fun resolveJourneyOriginForBounds(planner: HomePlannerState): GeoCoord? {
        val loc = locationService.locationState.value
        val manualPlace = planner.selectedOriginPlace
        if (planner.originSourceMode == OriginSourceMode.MANUAL_STOP && manualPlace != null) {
            return GeoCoord(manualPlace.lat, manualPlace.lon)
                .takeIf(RouteBoundsCalculator::isValidBanjaLukaCoord)
        }
        val manualStop = planner.selectedOriginStop
        if (planner.originSourceMode == OriginSourceMode.MANUAL_STOP && manualStop != null) {
            return GeoCoord(manualStop.lat, manualStop.lon)
                .takeIf(RouteBoundsCalculator::isValidBanjaLukaCoord)
        }
        if (planner.originSourceMode == OriginSourceMode.BOSKA_CENTER) {
            return BanjaLukaSeedData.banjaLukaCenter
        }
        return resolveRealGpsOrigin(loc) ?: BanjaLukaSeedData.banjaLukaCenter
    }

    private fun fitBoundsToActiveJourney(
        option: JourneyOption,
        selectionToken: Long = journeySelectionSeq.get(),
        isCollapsed: Boolean = _isJourneyPanelCollapsed.value,
        walkToStopOverride: com.example.data.model.WalkingLeg? = _walkingState.value.walkToStopLeg,
        walkToDestOverride: com.example.data.model.WalkingLeg? = _walkingState.value.walkToDestLeg,
    ) {
        val planner = _homePlanner.value
        val effectiveOrigin = resolveJourneyOriginForBounds(planner)
        val destination = planner.destinationCoord
            ?.takeIf(RouteBoundsCalculator::isValidBanjaLukaCoord)
        val boundsResult = RouteBoundsCalculator.computeCompleteJourneyPoints(
            option = option,
            effectiveOrigin = effectiveOrigin,
            destination = destination,
            walkToStopLeg = walkToStopOverride,
            walkToDestLeg = walkToDestOverride,
        )
        if (boundsResult.missingSegments.isNotEmpty()) {
            com.example.service.TransitPerfLogger.warn(
                "fitBoundsToActiveJourney(${option.id}): missing segments=${boundsResult.missingSegments}, skippedInvalid=${boundsResult.skippedInvalidCount}",
            )
        }
        if (boundsResult.points.isEmpty()) return
        val activeLineCodes = if (option.legs.isNotEmpty()) {
            option.legs.map { it.lineCode.trim().uppercase() }.toSet()
        } else {
            setOf(option.lineCode.trim().uppercase())
        }
        // Include the full OSM route geometry of the selected line(s) so the user sees the entire
        // line, where buses are currently located on it, and which direction they are heading.
        val fullRoutePoints = latestRoutes
            .filter { it.code.trim().uppercase() in activeLineCodes }
            .flatMap { route -> route.ways.flatMap { it.points } }
        val combinedPoints = if (fullRoutePoints.isNotEmpty()) {
            boundsResult.points + fullRoutePoints
        } else {
            boundsResult.points
        }
        requestMapBounds(
            points = combinedPoints,
            paddingDp = if (isCollapsed) 36 else 44,
            journeyId = option.id,
            selectionToken = selectionToken,
            isPanelCollapsedHint = isCollapsed,
            force2D = true,
        )
    }

    fun selectEarlyAlightingStop(stop: BusStop) {
        val current = _homePlanner.value.activeJourney ?: return
        val updated = current.truncateForEarlyAlighting(stop) ?: return
        val selToken = journeySelectionSeq.incrementAndGet()
        _selectedStop.value = null
        _isAutoFollowPaused.value = false
        _homePlanner.update {
            it.copy(
                activeJourney = updated,
                trackingState = null,
            )
        }
        fitBoundsToActiveJourney(updated, selectionToken = selToken)
        fetchValhallaWalkingLegsForJourney(updated, selectionToken = selToken)
    }

    fun startWalkingNavigation(target: com.example.data.model.WalkingNavTarget) {
        val journey = _homePlanner.value.activeJourney ?: return
        val realGps = resolveRealGpsOrigin(locationService.locationState.value)
        if (realGps == null) {
            _walkingState.update {
                it.copy(
                    errorMessage = "GPS lokacija nije dostupna za pješačku navigaciju.",
                    activeNav = null,
                )
            }
            return
        }
        val startSelToken = journeySelectionSeq.get()
        // Collapse dialog and stop CTA pulse immediately when walking navigation starts.
        _isJourneyPanelCollapsed.value = true
        _showCollapsedCtaPulse.value = false

        val firstBoardingStop = journey.legs.firstOrNull()?.boardingStop ?: journey.boardingStop
        val targetCoord = when (target) {
            com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP ->
                GeoCoord(firstBoardingStop.lat, firstBoardingStop.lon)
            com.example.data.model.WalkingNavTarget.TO_DESTINATION ->
                _homePlanner.value.destinationCoord ?: GeoCoord(journey.alightingStop.lat, journey.alightingStop.lon)
        }
        val targetLabel = when (target) {
            com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP -> firstBoardingStop.name
            com.example.data.model.WalkingNavTarget.TO_DESTINATION ->
                _homePlanner.value.destinationDisplayLabel ?: journey.alightingStop.name
        }
        val existingLeg = when (target) {
            com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP -> _walkingState.value.walkToStopLeg
            com.example.data.model.WalkingNavTarget.TO_DESTINATION -> _walkingState.value.walkToDestLeg
        }
        val localFallbackLeg = existingLeg ?: walkingDirectionsService.buildWalkingLeg(
            from = realGps,
            to = targetCoord,
        )
        // Start in a clean 2D overview fitted from user GPS to the target stop so the user can
        // immediately see the full walking path and tap the full-width "Vrati pogled" button
        // to switch into close 3D heading-follow navigation.
        _isAutoFollowPaused.value = true
        _compassMode.value = CompassMode.NORTH_UP
        _compassModeToken.update { it + 1 }
        locationService.setTrackingEnabled(true)
        requestMapBounds(
            points = buildList {
                add(realGps)
                addAll(localFallbackLeg.polyline)
                add(targetCoord)
            },
            paddingDp = 42,
            selectionToken = startSelToken,
            isPanelCollapsedHint = true,
            force2D = true,
            isWalkingOverview = true,
        )

        val immediateProgress = ValhallaWalkingRouteProvider.evaluateWalkingProgress(localFallbackLeg, realGps)
        val sensorNotice = if (!_compassSensorAvailable.value) {
            "Senzor orijentacije nije dostupan na uređaju."
        } else null
        consecutiveArrivedStopSamples = 0
        _walkingState.update { st ->
            val nav = com.example.data.model.ActiveWalkingNavState(
                target = target,
                targetLabel = targetLabel,
                routeLeg = localFallbackLeg,
                currentManeuverIndex = immediateProgress.currentManeuverIndex,
                remainingDistanceMeters = immediateProgress.remainingDistanceMeters,
                remainingDurationMinutes = immediateProgress.remainingDurationMinutes,
                isOffRoute = immediateProgress.isOffRoute,
                hasArrived = immediateProgress.hasArrived,
            )
            when (target) {
                com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP ->
                    st.copy(
                        walkToStopLeg = localFallbackLeg,
                        activeNav = nav,
                        errorMessage = sensorNotice,
                        hasArrivedAtBoardingStop = false,
                        arrivedStopName = null,
                    )
                com.example.data.model.WalkingNavTarget.TO_DESTINATION ->
                    st.copy(walkToDestLeg = localFallbackLeg, activeNav = nav, errorMessage = sensorNotice)
            }
        }
        if (existingLeg != null && existingLeg.source == com.example.data.model.WalkingSource.VALHALLA_OSM) {
            return
        }

        // Upgrade seamlessly to Valhalla OSM walking route if reachable; never abort active nav on failure.
        walkingFetchJob?.cancel()
        walkingFetchJob = viewModelScope.launch {
            val res = walkingRouteProvider.fetchWalkingRoute(
                from = realGps,
                to = targetCoord,
                targetIsStop = target == com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP,
            )
            res.onSuccess { leg ->
                if (journeySelectionSeq.get() != startSelToken) return@onSuccess
                if (_homePlanner.value.activeJourney?.id != journey.id) return@onSuccess
                if (_walkingState.value.activeNav?.target != target) return@onSuccess
                val progress = ValhallaWalkingRouteProvider.evaluateWalkingProgress(leg, realGps)
                _walkingState.update { st ->
                    val nav = com.example.data.model.ActiveWalkingNavState(
                        target = target,
                        targetLabel = targetLabel,
                        routeLeg = leg,
                        currentManeuverIndex = progress.currentManeuverIndex,
                        remainingDistanceMeters = progress.remainingDistanceMeters,
                        remainingDurationMinutes = progress.remainingDurationMinutes,
                        isOffRoute = progress.isOffRoute,
                        hasArrived = progress.hasArrived,
                    )
                    when (target) {
                        com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP ->
                            st.copy(walkToStopLeg = leg, activeNav = nav, errorMessage = sensorNotice)
                        com.example.data.model.WalkingNavTarget.TO_DESTINATION ->
                            st.copy(walkToDestLeg = leg, activeNav = nav, errorMessage = sensorNotice)
                    }
                }
                if (_isAutoFollowPaused.value && _compassMode.value == CompassMode.NORTH_UP) {
                    requestMapBounds(
                        points = buildList {
                            add(realGps)
                            addAll(leg.polyline)
                            add(targetCoord)
                        },
                        paddingDp = 42,
                        selectionToken = startSelToken,
                        isPanelCollapsedHint = true,
                        force2D = true,
                        isWalkingOverview = true,
                    )
                }
            }.onFailure { err ->
                if (journeySelectionSeq.get() != startSelToken) return@onFailure
                // Keep active walking navigation running with the local leg and show honest fallback note.
                _walkingState.update { st ->
                    st.copy(errorMessage = sensorNotice ?: err.message)
                }
            }
        }
    }

    fun stopWalkingNavigation() {
        walkingRerouteJob?.cancel()
        consecutiveArrivedStopSamples = 0
        _walkingState.update { it.copy(activeNav = null) }
    }

    private fun fetchValhallaWalkingLegsForJourney(
        option: JourneyOption,
        selectionToken: Long = journeySelectionSeq.get(),
    ) {
        walkingFetchJob?.cancel()
        val destCoord = _homePlanner.value.destinationCoord
        val realGps = resolveRealGpsOrigin(locationService.locationState.value)
        val firstBoardingStop = option.legs.firstOrNull()?.boardingStop ?: option.boardingStop
        val boardingCoord = GeoCoord(firstBoardingStop.lat, firstBoardingStop.lon)
        val alightingCoord = GeoCoord(option.alightingStop.lat, option.alightingStop.lon)

        walkingFetchJob = viewModelScope.launch {
            var walkStop: com.example.data.model.WalkingLeg? = null
            var walkDest: com.example.data.model.WalkingLeg? = null
            var errorMsg: String? = null

            if (realGps != null && GeoMath.distanceMeters(realGps, boardingCoord) > 20.0) {
                walkingRouteProvider.fetchWalkingRoute(
                    from = realGps,
                    to = boardingCoord,
                    targetIsStop = true,
                ).onSuccess { walkStop = it }
                    .onFailure { errorMsg = it.message ?: ValhallaWalkingRouteProvider.UNAVAILABLE_MESSAGE }
            }

            if (destCoord != null && GeoMath.distanceMeters(alightingCoord, destCoord) > 20.0) {
                walkingRouteProvider.fetchWalkingRoute(
                    from = alightingCoord,
                    to = destCoord,
                    targetIsStop = false,
                ).onSuccess { walkDest = it }
                    .onFailure { if (errorMsg == null) errorMsg = it.message ?: ValhallaWalkingRouteProvider.UNAVAILABLE_MESSAGE }
            }

            // Guard against stale async walking responses overwriting a newly selected journey.
            if (journeySelectionSeq.get() != selectionToken ||
                _homePlanner.value.activeJourney?.id != option.id
            ) {
                return@launch
            }

            _walkingState.update { st ->
                st.copy(
                    walkToStopLeg = walkStop,
                    walkToDestLeg = walkDest,
                    errorMessage = errorMsg,
                )
            }
        }
    }

    private fun updateWalkingNavigationProgress(location: LocationState) {
        val currentNav = _walkingState.value.activeNav ?: return
        val realGps = resolveRealGpsOrigin(location) ?: return
        val progress = ValhallaWalkingRouteProvider.evaluateWalkingProgress(
            leg = currentNav.routeLeg,
            userLocation = realGps,
        )
        if (currentNav.target == com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP) {
            if (progress.hasArrived) {
                consecutiveArrivedStopSamples++
                if (consecutiveArrivedStopSamples >= REQUIRED_CONSECUTIVE_ARRIVAL_SAMPLES) {
                    consecutiveArrivedStopSamples = 0
                    walkingRerouteJob?.cancel()
                    _compassMode.value = CompassMode.NORTH_UP
                    _compassModeToken.update { it + 1 }
                    _walkingState.update { st ->
                        st.copy(
                            activeNav = null,
                            walkToStopLeg = null,
                            hasArrivedAtBoardingStop = true,
                            arrivedStopName = currentNav.targetLabel,
                        )
                    }
                    return
                }
            } else {
                consecutiveArrivedStopSamples = 0
            }
        }
        _walkingState.update { st ->
            val nav = st.activeNav ?: return@update st
            st.copy(
                activeNav = nav.copy(
                    currentManeuverIndex = progress.currentManeuverIndex,
                    remainingDistanceMeters = progress.remainingDistanceMeters,
                    remainingDurationMinutes = progress.remainingDurationMinutes,
                    isOffRoute = progress.isOffRoute,
                    hasArrived = progress.hasArrived,
                ),
            )
        }
        if (progress.isOffRoute) {
            val nowMs = System.currentTimeMillis()
            if (walkingRerouteJob?.isActive != true &&
                (nowMs - lastWalkingRerouteMs) >= ValhallaWalkingRouteProvider.REROUTE_COOLDOWN_MS
            ) {
                lastWalkingRerouteMs = nowMs
                val targetCoord = currentNav.routeLeg.to
                val targetIsStop = currentNav.target == com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP
                _walkingState.update { st ->
                    st.copy(activeNav = st.activeNav?.copy(isRerouting = true))
                }
                walkingRerouteJob = viewModelScope.launch {
                    val res = walkingRouteProvider.fetchWalkingRoute(
                        from = realGps,
                        to = targetCoord,
                        targetIsStop = targetIsStop,
                    )
                    res.onSuccess { leg ->
                        val updatedProgress = ValhallaWalkingRouteProvider.evaluateWalkingProgress(leg, realGps)
                        _walkingState.update { st ->
                            val nav = st.activeNav ?: return@update st
                            val nextNav = nav.copy(
                                routeLeg = leg,
                                currentManeuverIndex = updatedProgress.currentManeuverIndex,
                                remainingDistanceMeters = updatedProgress.remainingDistanceMeters,
                                remainingDurationMinutes = updatedProgress.remainingDurationMinutes,
                                isOffRoute = updatedProgress.isOffRoute,
                                isRerouting = false,
                                hasArrived = updatedProgress.hasArrived,
                                errorMessage = null,
                            )
                            when (currentNav.target) {
                                com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP ->
                                    st.copy(walkToStopLeg = leg, activeNav = nextNav)
                                com.example.data.model.WalkingNavTarget.TO_DESTINATION ->
                                    st.copy(walkToDestLeg = leg, activeNav = nextNav)
                            }
                        }
                    }.onFailure { err ->
                        _walkingState.update { st ->
                            st.copy(
                                activeNav = st.activeNav?.copy(
                                    isRerouting = false,
                                    errorMessage = err.message ?: ValhallaWalkingRouteProvider.UNAVAILABLE_MESSAGE,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    private fun clearWalkingState() {
        walkingFetchJob?.cancel()
        walkingRerouteJob?.cancel()
        lastWalkingRerouteMs = 0L
        consecutiveArrivedStopSamples = 0
        _walkingState.value = WalkingUiState()
    }

    fun backToJourneyResults() {
        clearWalkingState()
        _isJourneyPanelCollapsed.value = false
        _compassMode.value = CompassMode.NORTH_UP
        _compassModeToken.update { it + 1 }
        if (_activeTrackedTarget.value?.isFromJourney == true) {
            _activeTrackedTarget.value = null
            _activeBusTracking.value = null
            _isAutoFollowPaused.value = false
            lastAutoFitBusCoord = null
        } else {
            _isAutoFollowPaused.value = false
        }
        _homePlanner.update {
            it.copy(
                currentStep = if (it.journeyOptions.isNotEmpty()) PlanningStep.RESULTS else it.currentStep,
                activeJourney = null,
                isTrackingJourney = false,
                trackingState = null,
                showJourneyResultsSheet = true,
            )
        }
    }

    fun toggleJourneyTracking() {
        val current = _homePlanner.value
        val journey = current.activeJourney ?: return
        val next = !current.isTrackingJourney

        if (next) {
            val dest = current.destinationCoord
            val origin = resolveEffectiveOrigin(current, locationService.locationState.value)
            val tracking = if (dest != null) {
                journeyTrackingService.evaluateTracking(
                    journey = journey,
                    userLocation = origin,
                    destinationCoord = dest,
                    activeVehicles = _vehicles.value,
                )
            } else {
                null
            }
            val firstLeg = journey.legs.firstOrNull()
            val trackerId = firstLeg?.selectedVehicleTrackerId
                ?: journey.selectedTrackerIds.firstOrNull()
                ?: journey.arrival.trackerId
            val lineCode = firstLeg?.lineCode ?: journey.lineCode
            val targetStop = firstLeg?.boardingStop ?: journey.boardingStop

            _selectedBus.value = null
            _busDetailStopContext.value = null
            _busDetailArrival.value = null
            _selectedStop.value = null
            _selectedLines.value = setOf(lineCode)
            _isAutoFollowPaused.value = false
            lastAutoFitBusCoord = null
            activeTrackingSessionId.incrementAndGet()

            val target = TrackedBusTarget(
                trackerId = trackerId,
                lineCode = lineCode,
                stop = targetStop,
                journeyId = journey.id,
                isFromJourney = true,
            )
            _activeTrackedTarget.value = target
            _homePlanner.update { it.copy(isTrackingJourney = true, trackingState = tracking) }

            val initialBus = trackerId?.let { id -> _vehicles.value.find { it.trackerId == id } }
            val pts = buildTrackingBoundsPoints(
                stop = targetStop,
                bus = initialBus,
                loc = locationService.locationState.value,
            )
            requestMapBounds(pts, paddingDp = 76)
        } else {
            activeTrackingJob?.cancel()
            activeTrackingSessionId.incrementAndGet()
            _activeTrackedTarget.value = null
            _activeBusTracking.value = null
            _isAutoFollowPaused.value = false
            lastAutoFitBusCoord = null
            _homePlanner.update { it.copy(isTrackingJourney = false, trackingState = null) }
        }
    }

    fun closeJourneyDetails() {
        clearTripInputs()
    }

    /**
     * Opens details for a concrete bus selected from a Stop Arrivals sheet, fitting the map
     * to show BOTH that specific vehicle and the chosen stop.
     */
    fun inspectBusFromStop(busArrival: TrackedBusArrival, stop: BusStop) {
        _selectedStop.value = null
        _nearbyStopChoices.value = emptyList()
        _selectedBus.value = busArrival.vehicle
        _busDetailStopContext.value = stop
        _busDetailArrival.value = busArrival
        _selectedLines.value = setOf(busArrival.lineCode)

        val busCoord = GeoCoord(busArrival.vehicle.lat, busArrival.vehicle.lon)
        val stopCoord = GeoCoord(stop.lat, stop.lon)
        requestMapBounds(listOf(busCoord, stopCoord), paddingDp = 84)
    }

    /**
     * Starts dedicated live tracking for a concrete [trackerId] relative to [stop].
     * Reuses the same polling stream and [ActiveBusTrackingState] as journey tracking.
     */
    fun startTrackingBusAtStop(bus: BusVehicle, stop: BusStop) {
        // Save the user's current global filters once when entering standalone bus-to-stop tracking
        // so pressing X restores the map cleanly without touching theme, 2D/3D, or preferences.
        if (_activeTrackedTarget.value == null || _activeTrackedTarget.value?.isFromJourney == true) {
            preTrackingSelectedLines = _selectedLines.value
            preTrackingLineDisplayMode = _lineDisplayMode.value
        }
        activeTrackingJob?.cancel()
        activeTrackingSessionId.incrementAndGet()
        _selectedBus.value = null
        _busDetailStopContext.value = null
        _busDetailArrival.value = null
        _selectedStop.value = null
        _nearbyStopChoices.value = emptyList()
        _selectedLines.value = setOf(bus.line)
        _isAutoFollowPaused.value = false
        lastAutoFitBusCoord = null
        _homePlanner.update { it.copy(isTrackingJourney = false, trackingState = null) }

        val target = TrackedBusTarget(
            trackerId = bus.trackerId,
            lineCode = bus.line,
            stop = stop,
            journeyId = null,
            isFromJourney = false,
        )
        _activeTrackedTarget.value = target
        val pts = listOf(GeoCoord(stop.lat, stop.lon), GeoCoord(bus.lat, bus.lon))
        requestMapBounds(pts, paddingDp = 76)
    }

    /**
     * Completely clears standalone bus-to-stop tracking focus (or journey tracking focus),
     * invalidates any in-flight async updates via [activeTrackingSessionId], removes target/bus
     * focus and remaining route segment, and restores the user's global line filters.
     * Never resets theme, 2D/3D camera mode, GPS permission, or saved preferences.
     */
    fun stopActiveBusTracking() {
        val wasFromJourney = _activeTrackedTarget.value?.isFromJourney == true
        activeTrackingJob?.cancel()
        activeTrackingSessionId.incrementAndGet()
        _activeTrackedTarget.value = null
        _activeBusTracking.value = null
        _selectedBus.value = null
        _busDetailStopContext.value = null
        _busDetailArrival.value = null
        _isAutoFollowPaused.value = false
        lastAutoFitBusCoord = null
        if (wasFromJourney) {
            _homePlanner.update { it.copy(isTrackingJourney = false, trackingState = null) }
        } else {
            preTrackingSelectedLines?.let { _selectedLines.value = it }
            preTrackingLineDisplayMode?.let { _lineDisplayMode.value = it }
        }
        preTrackingSelectedLines = null
        preTrackingLineDisplayMode = null
    }

    fun refocusActiveTracking() {
        val state = _activeBusTracking.value ?: return
        _isAutoFollowPaused.value = false
        lastAutoFitBusCoord = state.vehicle?.let { GeoCoord(it.lat, it.lon) }
        emitTrackingBounds(state, locationService.locationState.value)
    }

    /**
     * Queries the official 2026 schedule and any separate approaching LIVE vehicle for the
     * currently tracked bus that has already passed the selected physical stop.
     */
    fun showNextDepartureForTrackedBus() {
        val current = _activeBusTracking.value ?: return
        val routes = latestRoutes
        val vehicles = _vehicles.value
        val route = routes.find { it.code.trim().uppercase() == current.lineCode.trim().uppercase() }
        val onwardCoord = _homePlanner.value.activeJourney?.alightingStop
            ?.takeIf { it.id != current.stop.id }
            ?.let { GeoCoord(it.lat, it.lon) }
        viewModelScope.launch {
            val recovery = withContext(Dispatchers.Default) {
                arrivalService.findNextDepartureRecovery(
                    lineCode = current.lineCode,
                    route = route,
                    stop = current.stop,
                    passedTrackerId = current.trackerId,
                    vehicles = vehicles,
                    desiredOnwardCoord = onwardCoord,
                )
            }
            _activeBusTracking.update { st ->
                if (st != null && st.stop.id == current.stop.id && st.lineCode == current.lineCode) {
                    st.copy(nextDepartureRecovery = recovery)
                } else {
                    st
                }
            }
        }
    }

    /**
     * Switches live tracking to a separate approaching LIVE vehicle discovered in the
     * passed-bus recovery card, without losing the selected stop context.
     */
    fun trackAlternativeBusFromRecovery(candidate: TrackedBusArrival) {
        val stop = _activeBusTracking.value?.stop ?: return
        startTrackingBusAtStop(candidate.vehicle, stop)
    }

    /**
     * Restores close 3D walking navigation camera (zoom ~17.8, tilt ~57°, heading follow)
     * without resetting the active trip, line, stop, or destination.
     */
    fun restoreWalkView() {
        _isAutoFollowPaused.value = false
        _compassMode.value = CompassMode.FOLLOW_HEADING
        // Trigger a single clean camera restore animation in MainMapScreen's recenter handler.
        _recenterRequestToken.update { it + 1 }
    }

    // --- Local-only Destination History & Favorites (SharedPreferences, no account/cloud) ---

    private fun refreshDestinationHistoryState() {
        _destinationHistory.value = destinationHistoryStore.getRecents() to destinationHistoryStore.getFavorites()
    }

    private fun recordRecentDestination(result: DestinationResult) {
        if (result.name.isBlank()) return
        val updatedRecents = destinationHistoryStore.recordRecent(result)
        _destinationHistory.value = updatedRecents to destinationHistoryStore.getFavorites()
    }

    fun removeRecentDestination(id: String) {
        val updated = destinationHistoryStore.removeRecent(id)
        _destinationHistory.value = updated to destinationHistoryStore.getFavorites()
    }

    fun toggleFavoriteDestination(result: DestinationResult, customLabel: String? = null) {
        val currentFavs = destinationHistoryStore.getFavorites()
        val existing = currentFavs.firstOrNull {
            destinationHistoryStore.isSameDestination(
                it,
                SavedDestination.fromDestinationResult(result),
            )
        }
        val updated = if (existing != null) {
            destinationHistoryStore.removeFavorite(existing.id)
        } else {
            destinationHistoryStore.saveFavorite(result, customLabel)
        }
        _destinationHistory.value = destinationHistoryStore.getRecents() to updated
    }

    fun saveFavoriteDestination(result: DestinationResult, customLabel: String? = null) {
        val updated = destinationHistoryStore.saveFavorite(result, customLabel)
        _destinationHistory.value = destinationHistoryStore.getRecents() to updated
    }

    fun renameFavoriteDestination(id: String, newLabel: String) {
        val updated = destinationHistoryStore.renameFavorite(id, newLabel)
        _destinationHistory.value = destinationHistoryStore.getRecents() to updated
    }

    fun removeFavoriteDestination(id: String) {
        val updated = destinationHistoryStore.removeFavorite(id)
        _destinationHistory.value = destinationHistoryStore.getRecents() to updated
    }

    fun selectSavedDestination(saved: SavedDestination) {
        val matchingStop = saved.stopId?.let { sid -> latestStops.firstOrNull { it.id == sid } }
        val result = saved.toDestinationResult().copy(stop = matchingStop)
        selectDestinationResult(result)
    }

    // --- Alternative Nearby Boarding Stops ---

    /**
     * Switches the boarding stop to an explicitly selected nearby physical stop [alt],
     * preserving exact `alt.stop.id` (never merging opposite sides), recalculating journey
     * options from that stop, and updating walking navigation/distance cleanly.
     */
    fun selectAlternativeBoardingStop(alt: AlternativeBoardingStop) {
        val planner = _homePlanner.value
        val destCoord = planner.destinationCoord ?: return
        val routesSnapshot = latestRoutes
        val vehiclesSnapshot = _vehicles.value
        val altCoord = GeoCoord(alt.stop.lat, alt.stop.lon)
        val gen = searchGeneration.incrementAndGet()
        journeySearchJob?.cancel()
        _homePlanner.update { st ->
            st.copy(
                isPlanningJourney = true,
                selectedAlternativeStopId = alt.stop.id,
                alternativeStops = st.alternativeStops.map { item ->
                    item.copy(isSelected = item.stop.id == alt.stop.id)
                },
            )
        }
        journeySearchJob = viewModelScope.launch {
            val planResult = withContext(Dispatchers.Default) {
                journeyPlannerService.planJourneysWithDiagnostics(
                    origin = altCoord,
                    destination = destCoord,
                    routes = routesSnapshot,
                    vehicles = vehiclesSnapshot,
                    config = com.example.service.JourneyPlannerService.PlannerConfig(requiredBoardingStopId = alt.stop.id),
                    isCancelled = { searchGeneration.get() != gen },
                )
            }
            if (!isActive || searchGeneration.get() != gen) return@launch
            val userOrigin = resolveStrictOrigin(_homePlanner.value, locationService.locationState.value) ?: altCoord
            val walkToAlt = walkingDirectionsService.buildWalkingLeg(userOrigin, altCoord)
            val rebasedOptions = planResult.options.map { opt ->
                val totalWalkDist = walkToAlt.distanceMeters + opt.walkFromAlighting.distanceMeters +
                    opt.transfers.sumOf { it.walkingLeg.distanceMeters }
                val totalWalkMin = walkToAlt.durationMinutes + opt.walkFromAlighting.durationMinutes +
                    opt.transfers.sumOf { it.walkingLeg.durationMinutes }
                opt.copy(
                    walkToBoarding = walkToAlt,
                    totalWalkDistanceMeters = totalWalkDist,
                    totalWalkDurationMinutes = totalWalkMin,
                )
            }
            val wasTrackingActiveJourney = _homePlanner.value.activeJourney != null
            val wasWalkingToBoarding = _walkingState.value.activeNav?.target ==
                com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP
            val selectedOpt = if (wasTrackingActiveJourney) rebasedOptions.firstOrNull() else null
            _homePlanner.update { st ->
                st.copy(
                    isPlanningJourney = false,
                    journeyOptions = rebasedOptions,
                    noDirectRouteMessage = rebasedOptions.isEmpty(),
                    journeySearchDiagnostic = if (rebasedOptions.isEmpty()) planResult.diagnostic else null,
                    activeJourney = selectedOpt,
                    matchedRouteSummary = rebasedOptions.firstOrNull()?.let { first ->
                        first.lineSequenceLabel to first.boardingStop.name
                    },
                )
            }
            if (selectedOpt != null) {
                val selToken = journeySelectionSeq.incrementAndGet()
                val lineCodes = if (selectedOpt.legs.isNotEmpty()) {
                    selectedOpt.legs.map { it.lineCode }.toSet()
                } else {
                    setOf(selectedOpt.lineCode)
                }
                _selectedLines.value = lineCodes
                fitBoundsToActiveJourney(selectedOpt, selectionToken = selToken)
                fetchValhallaWalkingLegsForJourney(selectedOpt, selectionToken = selToken)
                if (wasWalkingToBoarding) {
                    startWalkingNavigation(com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP)
                }
            } else if (wasTrackingActiveJourney && wasWalkingToBoarding) {
                clearWalkingState()
            }
        }
    }

    /**
     * Reverts back to the primary recommended boarding stop and its original journey options
     * in one tap without requiring the user to re-enter the destination.
     */
    fun revertToPrimaryBoardingStop() {
        val planner = _homePlanner.value
        val primaryStop = planner.primaryOriginStopBackup ?: return
        val restoredOptions = planner.originalJourneyOptions
        val wasWalkingToBoarding = _walkingState.value.activeNav?.target ==
            com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP
        val activeRestored = if (planner.activeJourney != null || planner.showJourneyResultsSheet.not()) {
            restoredOptions.firstOrNull()
        } else {
            null
        }
        _homePlanner.update { st ->
            st.copy(
                selectedAlternativeStopId = primaryStop.id,
                alternativeStops = st.alternativeStops.map { item ->
                    item.copy(isSelected = item.stop.id == primaryStop.id)
                },
                journeyOptions = restoredOptions,
                noDirectRouteMessage = restoredOptions.isEmpty(),
                activeJourney = activeRestored,
                matchedRouteSummary = restoredOptions.firstOrNull()?.let { first ->
                    first.lineSequenceLabel to first.boardingStop.name
                },
            )
        }
        if (activeRestored != null) {
            val selToken = journeySelectionSeq.incrementAndGet()
            val lineCodes = if (activeRestored.legs.isNotEmpty()) {
                activeRestored.legs.map { it.lineCode }.toSet()
            } else {
                setOf(activeRestored.lineCode)
            }
            _selectedLines.value = lineCodes
            fitBoundsToActiveJourney(activeRestored, selectionToken = selToken)
            fetchValhallaWalkingLegsForJourney(activeRestored, selectionToken = selToken)
            if (wasWalkingToBoarding) {
                startWalkingNavigation(com.example.data.model.WalkingNavTarget.TO_BOARDING_STOP)
            }
        }
    }

    fun showNearbyStopChoices(stops: List<BusStop>) {
        if (stops.size == 1) {
            selectStop(stops.first())
        } else {
            _nearbyStopChoices.value = stops
        }
    }

    fun dismissNearbyStopChoices() {
        _nearbyStopChoices.value = emptyList()
    }

    private fun emitTrackingBounds(state: ActiveBusTrackingState, loc: LocationState) {
        val pts = buildTrackingBoundsPoints(
            stop = state.stop,
            bus = state.vehicle,
            loc = loc,
        )
        requestMapBounds(pts, paddingDp = 76)
    }

    private fun buildTrackingBoundsPoints(
        stop: BusStop,
        bus: BusVehicle?,
        loc: LocationState,
    ): List<GeoCoord> = buildList {
        add(GeoCoord(stop.lat, stop.lon))
        if (bus != null) {
            add(GeoCoord(bus.lat, bus.lon))
        }
        val lat = loc.lat
        val lon = loc.lon
        val inBanjaLukaFresh = journeyTrackingService.isUserLocationFresh(loc) &&
            lat != null && lon != null &&
            lat in 44.55..44.98 && lon in 16.90..17.45
        if (inBanjaLukaFresh) {
            add(GeoCoord(lat!!, lon!!))
        }
    }

    private fun resolveRealGpsOrigin(loc: LocationState): GeoCoord? {
        val lat = loc.lat
        val lon = loc.lon
        val valid = loc.hasPermission &&
            loc.isGpsEnabled &&
            lat != null && lon != null &&
            lat in 44.55..44.98 && lon in 16.90..17.45
        return if (valid) GeoCoord(lat!!, lon!!) else null
    }

    private fun resolveStrictOrigin(planner: HomePlannerState, loc: LocationState): GeoCoord? {
        if (planner.originSourceMode == OriginSourceMode.MANUAL_STOP) {
            planner.selectedOriginStop?.let { return GeoCoord(it.lat, it.lon) }
            planner.selectedOriginPlace?.let { return GeoCoord(it.lat, it.lon) }
            return null
        }
        if (planner.originSourceMode == OriginSourceMode.BOSKA_CENTER) {
            return BanjaLukaSeedData.banjaLukaCenter
        }
        // Strict GPS mode: NEVER substitute city center (Boska) for missing GPS!
        return resolveRealGpsOrigin(loc)
    }

    private fun resolveEffectiveOrigin(planner: HomePlannerState, loc: LocationState): GeoCoord {
        return resolveStrictOrigin(planner, loc) ?: BanjaLukaSeedData.banjaLukaCenter
    }

    private fun requestMapFocus(coord: GeoCoord, zoom: Double) {
        _focusRequest.update { prev ->
            MapFocusRequest(coord = coord, zoom = zoom, token = (prev?.token ?: 0) + 1)
        }
    }

    private fun requestMapBounds(
        points: List<GeoCoord>,
        paddingDp: Int = 72,
        journeyId: String? = null,
        selectionToken: Long = journeySelectionSeq.get(),
        isPanelCollapsedHint: Boolean = _isJourneyPanelCollapsed.value,
        force2D: Boolean = false,
        isWalkingOverview: Boolean = false,
    ) {
        val valid = RouteBoundsCalculator.filterValidDistinct(points).first
        if (valid.isEmpty()) return
        _boundsRequest.update { prev ->
            MapBoundsRequest(
                points = valid,
                paddingDp = paddingDp,
                token = (prev?.token ?: 0) + 1,
                journeyId = journeyId,
                selectionToken = selectionToken,
                isPanelCollapsedHint = isPanelCollapsedHint,
                force2D = force2D,
                isWalkingOverview = isWalkingOverview,
            )
        }
    }

    fun onSearchQueryChanged(query: String) {
        _searchQuery.value = query
    }

    fun openFilterSheet() {
        _showFilterSheet.value = true
    }

    fun closeFilterSheet() {
        _showFilterSheet.value = false
    }

    fun toggleCleanMapMode() {
        // Never hide active journey or live bus tracking UI during an active trip
        if (_homePlanner.value.activeJourney != null || _activeBusTracking.value != null) return
        _isCleanMapMode.update { !it }
    }

    fun setCleanMapMode(enabled: Boolean) {
        if (enabled && (_homePlanner.value.activeJourney != null || _activeBusTracking.value != null)) return
        _isCleanMapMode.value = enabled
    }

    fun openDataInfoSheet() {
        _showDataInfoSheet.value = true
    }

    fun closeDataInfoSheet() {
        _showDataInfoSheet.value = false
    }

    fun setDebugModeEnabled(enabled: Boolean) {
        _debugModeEnabled.value = enabled
        mapPreferences.setDebugModeEnabled(enabled)
        if (!enabled) {
            _showDiagnosticsSheet.value = false
            _show13BGapOverlay.value = false
        }
    }

    fun openDiagnosticsSheet() {
        _showDataInfoSheet.value = false
        _showDiagnosticsSheet.value = true
    }

    fun closeDiagnosticsSheet() {
        _showDiagnosticsSheet.value = false
    }

    fun toggle13BGapOverlay() {
        _show13BGapOverlay.update { !it }
    }

    fun focusOn13BGap() {
        val cachedGap = _route13BGap.value
        if (cachedGap != null) {
            applyFocus13BGap(cachedGap)
            return
        }
        viewModelScope.launch {
            val routesSnapshot = latestRoutes
            val stopsSnapshot = latestStops
            val gap = withContext(Dispatchers.Default) {
                diagnosticsService.inspectRouteGap("13B", routesSnapshot, stopsSnapshot)
            } ?: return@launch
            _route13BGap.value = gap
            applyFocus13BGap(gap)
        }
    }

    private fun applyFocus13BGap(gap: com.example.service.RouteGapDiagnostic) {
        _show13BGapOverlay.value = true
        _showDiagnosticsSheet.value = false
        val mid = GeoCoord(
            lat = (gap.fromCoord.lat + gap.toCoord.lat) / 2.0,
            lon = (gap.fromCoord.lon + gap.toCoord.lon) / 2.0,
        )
        requestMapFocus(mid, zoom = 16.8)
    }

    fun focusOnVehicle(vehicle: BusVehicle) {
        _showDiagnosticsSheet.value = false
        _selectedLines.value = emptySet()
        _selectedBus.value = vehicle
        _selectedStop.value = null
        requestMapFocus(GeoCoord(vehicle.lat, vehicle.lon), zoom = 15.8)
    }

    fun runFieldTestScenario(scenario: com.example.service.FieldTestScenario) {
        val originPlace = DestinationResult(
            id = "sc_orig_${scenario.id}",
            name = scenario.originName,
            address = "Odabrani scenarij",
            lat = scenario.originCoord.lat,
            lon = scenario.originCoord.lon,
            locationType = "Scenarij",
            stop = null,
        )
        val destPlace = DestinationResult(
            id = "sc_dest_${scenario.id}",
            name = scenario.destinationName,
            address = "Odabrani scenarij",
            lat = scenario.destinationCoord.lat,
            lon = scenario.destinationCoord.lon,
            locationType = "Scenarij",
            stop = null,
        )
        _showDiagnosticsSheet.value = false
        _homePlanner.update {
            it.copy(
                originSourceMode = OriginSourceMode.MANUAL_STOP,
                selectedOriginStop = null,
                selectedOriginPlace = originPlace,
                selectedDestinationStop = null,
                selectedDestinationPlace = destPlace,
                activeJourney = null,
                isTrackingJourney = false,
                journeyOptions = emptyList(),
            )
        }
        launchJourneySearch(
            originCoord = scenario.originCoord,
            destCoord = scenario.destinationCoord,
        )
    }

    fun selectBus(vehicle: BusVehicle?) {
        _selectedBus.value = vehicle
        if (vehicle == null) {
            _busDetailStopContext.value = null
            _busDetailArrival.value = null
        } else {
            _selectedStop.value = null
            _nearbyStopChoices.value = emptyList()
            _busDetailStopContext.value = null
            _busDetailArrival.value = null
        }
    }

    fun selectStop(stop: BusStop?) {
        _selectedStop.value = stop
        _nearbyStopChoices.value = emptyList()
        if (stop != null) {
            _selectedBus.value = null
            _busDetailStopContext.value = null
            _busDetailArrival.value = null
        }
    }

    fun setArrivalSortMode(mode: ArrivalSortMode) {
        _arrivalSortMode.value = mode
    }

    fun setDataSourceMode(mode: DataSourceMode) {
        if (_dataSourceMode.value == mode) return
        _dataSourceMode.value = mode
        _statusWarning.value = null
        refreshNow()
    }

    fun setMapTileStyle(style: MapTileStyle) {
        _mapTileStyle.value = style
    }

    fun toggleCompassMode() {
        val next = if (_compassMode.value == CompassMode.FOLLOW_HEADING) {
            CompassMode.NORTH_UP
        } else {
            CompassMode.FOLLOW_HEADING
        }
        _compassMode.value = next
        if (next == CompassMode.FOLLOW_HEADING) {
            _isAutoFollowPaused.value = false
        }
        _compassModeToken.update { it + 1 }
    }

    fun setCompassMode(mode: CompassMode) {
        if (_compassMode.value == mode) return
        _compassMode.value = mode
        if (mode == CompassMode.FOLLOW_HEADING) {
            _isAutoFollowPaused.value = false
        }
        _compassModeToken.update { it + 1 }
    }

    fun setHeadingSensorAvailable(available: Boolean) {
        _compassSensorAvailable.value = available
    }

    fun toggleJourneyPanelCollapsed() {
        val nextCollapsed = !_isJourneyPanelCollapsed.value
        _isJourneyPanelCollapsed.value = nextCollapsed
        if (!nextCollapsed) {
            // Stop CTA pulse immediately once user taps to open journey details.
            _showCollapsedCtaPulse.value = false
        }
    }

    fun setJourneyPanelCollapsed(collapsed: Boolean) {
        _isJourneyPanelCollapsed.value = collapsed
        if (!collapsed) {
            _showCollapsedCtaPulse.value = false
        }
    }

    /**
     * Reconciles an active journey against the latest BLinfo live snapshot.
     * Never keeps showing a vanished or stale vehicle as LIVE.
     */
    private fun reconcileActiveJourneyWithLiveFeed(
        journey: JourneyOption,
        routes: List<BusRoute>,
        vehicles: List<BusVehicle>,
    ): JourneyOption {
        val routeByCode = routes.associateBy { it.code.trim().uppercase() }
        var anyLost = false
        val updatedLegs = journey.legs.map { leg ->
            val route = routeByCode[leg.lineCode.trim().uppercase()]
            val eligible = arrivalService.isCatchableLiveArrivalEligible(leg.arrival, route, vehicles)
            if (eligible) {
                leg
            } else {
                val tid = leg.selectedVehicleTrackerId ?: leg.arrival.trackerId
                val rawV = tid?.let { id -> vehicles.firstOrNull { it.trackerId == id } }
                val isStaleNow = rawV != null && arrivalService.isVehicleStale(rawV)
                anyLost = true
                leg.copy(
                    arrival = leg.arrival.copy(
                        etaMinutes = null,
                        source = com.example.data.model.EtaSource.UNAVAILABLE,
                        etaStatus = com.example.data.model.EtaStatus.UNAVAILABLE,
                        isStale = isStaleNow,
                        trackerId = if (rawV != null) tid else null,
                        directionStatusNote = if (isStaleNow) {
                            "Zastarjeli GPS podaci"
                        } else {
                            "Lokacija autobusa više nije dostupna"
                        },
                    ),
                    selectedVehicleTrackerId = if (rawV != null) tid else null,
                    matchingVehicles = vehicles.filter { arrivalService.isVehicleEligibleForLiveMap(it, route) },
                )
            }
        }
        val firstLeg = updatedLegs.firstOrNull()
        return if (!anyLost || firstLeg == null) {
            journey
        } else {
            journey.copy(
                legs = updatedLegs,
                arrival = firstLeg.arrival,
                selectedTrackerIds = updatedLegs.mapNotNull { it.selectedVehicleTrackerId }.distinct(),
                matchingVehicles = updatedLegs.flatMap { it.matchingVehicles }.distinctBy { it.trackerId },
                totalDurationMinutes = null,
            )
        }
    }

    fun onMapPannedByUser() {
        if (locationService.locationState.value.isTrackingEnabled) {
            locationService.setTrackingEnabled(false)
        }
        // Pausing camera follow MUST NOT alter the user's manually selected compassMode.
        if ((_activeTrackedTarget.value != null || _homePlanner.value.activeJourney != null || _walkingState.value.activeNav != null || _compassMode.value == CompassMode.FOLLOW_HEADING) && !_isAutoFollowPaused.value) {
            _isAutoFollowPaused.value = true
        }
    }

    fun onRecenterLocationClicked() {
        locationService.refreshPermissionAndStart()
        locationService.setTrackingEnabled(true)
        _isAutoFollowPaused.value = false
        _recenterRequestToken.update { it + 1 }
    }

    fun onToggleCameraTilt() {
        val next3D = !_is3DTiltEnabled.value
        _is3DTiltEnabled.value = next3D
        mapPreferences.setMapViewMode(
            if (next3D) com.example.data.model.MapViewMode.MODE_3D
            else com.example.data.model.MapViewMode.MODE_2D
        )
        _cameraTiltRequestToken.update { it + 1 }
    }

    fun onCameraTiltUpdatedByGesture(tiltDegrees: Double) {
        // Only reflect manual tilt gestures when user is already exploring in 3D mode;
        // never silently override the user's saved 2D default.
        if (_is3DTiltEnabled.value && tiltDegrees < 5.0) {
            // Keep 3D toggle active while allowing user to tilt freely
        }
    }

    fun onLocationPermissionResult() {
        locationService.refreshPermissionAndStart()
    }

    override fun onCleared() {
        super.onCleared()
        pollingJob?.cancel()
        searchJob?.cancel()
        journeySearchJob?.cancel()
        journeyRefreshJob?.cancel()
        stopArrivalsJob?.cancel()
        activeTrackingJob?.cancel()
        busDetailEvalJob?.cancel()
        diagnosticsJob?.cancel()
        walkingFetchJob?.cancel()
        walkingRerouteJob?.cancel()
        slowLoadingJob?.cancel()
        mapTimeoutJob?.cancel()
        startupFinishJob?.cancel()
        introHardTimeoutJob?.cancel()
        locationService.stopUpdates()
    }

    private data class BaseTransitBundle(
        val routes: List<BusRoute>,
        val stops: List<BusStop>,
        val vehicles: List<BusVehicle>,
        val selectedLines: Set<String>,
    )

    private data class SelectionBundle(
        val bus: BusVehicle?,
        val stop: BusStop?,
        val sortMode: ArrivalSortMode,
        val query: String,
    )

    private data class ChromeBundle(
        val showFilter: Boolean,
        val showInfo: Boolean,
        val sourceMode: DataSourceMode,
        val tileStyle: MapTileStyle,
        val refreshing: Boolean,
        val isCleanMapMode: Boolean,
    )

    private data class MetaBundle(
        val lastUpdated: Long,
        val warning: String?,
        val location: LocationState,
        val recenterToken: Int,
        val is3DTiltEnabled: Boolean,
        val cameraTiltRequestToken: Int,
    )

    private data class DebugBundle(
        val debugModeEnabled: Boolean,
        val showDiagnosticsSheet: Boolean,
        val show13BGapOverlay: Boolean,
        val startupState: StartupState,
    )

    private data class PlannerBundle(
        val lineDisplayMode: LineDisplayMode,
        val appThemeMode: AppThemeMode,
        val homePlanner: HomePlannerState,
        val focusRequest: MapFocusRequest?,
        val debugModeEnabled: Boolean,
        val showDiagnosticsSheet: Boolean,
        val show13BGapOverlay: Boolean,
        val startupState: StartupState,
        val showRouteLines: Boolean = true,
        val showStops: Boolean = true,
        val showBuses: Boolean = true,
    )

    private data class CoreUiBundle(
        val base: BaseTransitBundle,
        val sel: SelectionBundle,
        val chrome: ChromeBundle,
        val meta: MetaBundle,
        val planner: PlannerBundle,
    )

    private data class BackgroundResultsBundle(
        val arrivals: List<StopArrival>,
        val lineGroups: List<StopLineGroup>,
        val lineDiags: List<com.example.service.LineDiagnostic>,
        val gap13B: com.example.service.RouteGapDiagnostic?,
        val vehDiags: List<com.example.service.VehicleDiagnostic>,
    )

    private data class WalkingUiState(
        val walkToStopLeg: com.example.data.model.WalkingLeg? = null,
        val walkToDestLeg: com.example.data.model.WalkingLeg? = null,
        val errorMessage: String? = null,
        val activeNav: com.example.data.model.ActiveWalkingNavState? = null,
        val hasArrivedAtBoardingStop: Boolean = false,
        val arrivedStopName: String? = null,
    )

    data class RouteDisplaySnapshot(
        val lineDisplayMode: LineDisplayMode,
        val selectedLines: Set<String>,
        val showRouteLines: Boolean,
        val showStops: Boolean,
        val showBuses: Boolean,
    )

    data class RoutePreviewState(
        val owner: String,
        val previewLineCode: String,
        val snapshot: RouteDisplaySnapshot,
        val token: Long,
    )

    private data class CompassPanelBundle(
        val mode: CompassMode,
        val token: Int,
        val sensorAvailable: Boolean,
        val isJourneyPanelCollapsed: Boolean,
        val showCollapsedCtaPulse: Boolean = false,
        val recentDestinations: List<SavedDestination> = emptyList(),
        val favoriteDestinations: List<SavedDestination> = emptyList(),
        val routePreview: RoutePreviewState? = null,
    )

    private data class TrackingExtrasBundle(
        val busDetailStopContext: BusStop?,
        val busDetailArrival: TrackedBusArrival?,
        val nearbyStopChoices: List<BusStop>,
        val boundsRequest: MapBoundsRequest?,
        val activeBusTracking: ActiveBusTrackingState?,
        val isAutoFollowPaused: Boolean,
        val walkingState: WalkingUiState,
        val compassPanel: CompassPanelBundle = CompassPanelBundle(CompassMode.NORTH_UP, 0, true, false),
    )

    private data class ActiveTrackingKey(
        val target: TrackedBusTarget?,
        val routes: List<BusRoute>,
        val vehicles: List<BusVehicle>,
        val location: LocationState,
    )

    private data class BusDetailEvalKey(
        val trackerId: String?,
        val lineCode: String?,
        val stop: BusStop?,
        val routes: List<BusRoute>,
        val vehicles: List<BusVehicle>,
    )

    private data class StopArrivalsKey(
        val stop: BusStop?,
        val routes: List<BusRoute>,
        val vehicles: List<BusVehicle>,
        val sortMode: ArrivalSortMode,
    )

    private data class GeoCoordKey(
        val lat: Double?,
        val lon: Double?,
        val hasPermission: Boolean,
        val isGpsEnabled: Boolean,
    )

    private data class JourneyRefreshTrigger(
        val isVisible: Boolean,
        val destCoord: GeoCoord?,
        val originSourceMode: OriginSourceMode,
        val originId: String?,
        val activeJourneyId: String?,
        val isTracking: Boolean,
    )

    private data class DiagnosticsTrigger(
        val enabled: Boolean,
        val showSheet: Boolean,
        val showGap: Boolean,
        val hasSelectedBus: Boolean,
        val routes: List<BusRoute>,
    )

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainMapViewModel(container) as T
        }
    }

    companion object {
        const val SLOW_LOADING_HINT_MS = 4000L
        const val MAP_STYLE_TIMEOUT_MS = 7500L
        const val BUS_INITIAL_FETCH_TIMEOUT_MS = 4500L
        const val BUS_POLL_TIMEOUT_MS = 8500L
        const val READY_FLASH_MS = 260L
        const val INTRO_DURATION_MS = 4800L
        const val INTRO_REDUCE_MOTION_MS = 1100L
        const val INTRO_HARD_TIMEOUT_MS = 5600L
        const val GPS_REFRESH_THROTTLE_MS = 15_000L
        const val REQUIRED_CONSECUTIVE_ARRIVAL_SAMPLES = 2
    }
}
