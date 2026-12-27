package com.example.ui.map

import android.Manifest
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.GpsNotFixed
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.BanjaLukaSeedData
import com.example.data.model.DataSourceMode
import com.example.data.model.LineDisplayMode
import com.example.data.model.MapTileStyle
import com.example.ui.map.components.ActiveTrackingPanel
import com.example.ui.map.components.BusDetailsSheet
import com.example.ui.map.components.DataInfoSheet
import com.example.ui.map.components.DestinationSearchSheet
import com.example.ui.map.components.DiagnosticsSheet
import com.example.ui.map.components.HomePlannerPanel
import com.example.ui.map.components.JourneyDetailsPanel
import com.example.ui.map.components.JourneyResultsSheet
import com.example.service.HeadingSensorSource
import com.example.service.HeadingSmoother
import com.example.ui.map.components.LineBadgeSequence
import com.example.ui.map.components.LineBadgeSize
import com.example.ui.map.components.LineFilterSheet
import com.example.ui.map.components.LinijeButton
import com.example.ui.map.components.MapControlsStack
import com.example.ui.map.components.MapMyLocationButton
import com.example.ui.map.components.MapTapOutcome
import com.example.ui.map.components.resolveMapTapOutcome
import com.example.data.model.WalkingNavTarget
import com.example.ui.map.components.StopArrivalsSheet
import com.example.ui.map.components.StopDisambiguationSheet
import com.example.ui.map.components.StopSearchSheet
import com.example.ui.map.components.RedVoznjeButton
import com.example.ui.map.components.TerminalScheduleSheet
import com.example.ui.map.overlays.MidnightBlueStyleManager
import com.example.ui.map.overlays.TransitOverlayManager
import com.example.ui.splash.BlBusSplashScreen
import com.example.ui.theme.BlBusThemeTokens
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import kotlin.math.hypot

private const val INITIAL_OVERVIEW_ZOOM = 11.7
private const val INITIAL_ZOOM_3D = 16.2
private const val INITIAL_TILT_3D = 55.0
private const val TILT_2D = 0.0

@Composable
fun MainMapScreen(viewModel: MainMapViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = BlBusThemeTokens.colors
    val isDark = colors.isDark
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        viewModel.onLocationPermissionResult()
    }
    val gpsOriginPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val granted = result.values.any { it }
        viewModel.onGpsOriginPermissionResult(granted)
    }
    // Location permission is intentionally NOT requested on app launch.
    // It is only requested contextually when the user taps My Location or selects "Moja trenutna lokacija".

    val isCleanMapBrowsing = state.isCleanMapMode &&
        !state.isActiveJourneyFocused &&
        state.activeBusTracking == null &&
        state.selectedBus == null

    val canNavigateBack = state.homePlanner.showManualOriginStopSheet ||
        state.homePlanner.isManualStopMapSelectionActive ||
        state.activeWalkingNav != null ||
        state.homePlanner.activeJourney != null ||
        isCleanMapBrowsing ||
        (state.selectedBus == null && state.activeBusTracking == null && state.homePlanner.currentStep != PlanningStep.DESTINATION)
    BackHandler(enabled = canNavigateBack) {
        if (isCleanMapBrowsing &&
            !state.homePlanner.showManualOriginStopSheet &&
            !state.homePlanner.isManualStopMapSelectionActive
        ) {
            viewModel.setCleanMapMode(false)
        } else {
            viewModel.goBackStep()
        }
    }

    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var loadedStyle by remember { mutableStateOf<Style?>(null) }
    var styleReloadCount by remember { mutableIntStateOf(0) }
    var mapLoadFailed by remember { mutableStateOf(false) }
    var mapRetryToken by remember { mutableIntStateOf(0) }
    var showScheduleSheet by remember { mutableStateOf(false) }
    var scheduleInitialLineCode by remember { mutableStateOf<String?>(null) }
    var hasUserMovedMap by remember { mutableStateOf(false) }
    var hasAppliedInitialOverviewFit by remember { mutableStateOf(false) }
    var mapBearingDegrees by remember { mutableFloatStateOf(0f) }
    var isMapDestroyed by remember { mutableStateOf(false) }
    var latestState by remember { mutableStateOf(state) }
    latestState = state
    var latestIsDark by remember { mutableStateOf(isDark) }
    latestIsDark = isDark

    val mapView = remember {
        MapLibre.getInstance(context.applicationContext)
        MapView(context).apply {
            onCreate(Bundle())
            setBackgroundColor(android.graphics.Color.parseColor(if (isDark) "#071426" else "#EEF1F4"))
        }
    }

    val failLoadingListener = remember {
        MapView.OnDidFailLoadingMapListener { _ ->
            if (!isMapDestroyed) {
                mapLoadFailed = true
                viewModel.onMapStyleFailed()
            }
        }
    }

    // Properly forward MapView lifecycle events with double-destroy protection
    DisposableEffect(lifecycleOwner, mapView) {
        fun safeDestroy() {
            if (!isMapDestroyed) {
                isMapDestroyed = true
                loadedStyle = null
                mapLibreMap = null
                mapView.removeOnDidFailLoadingMapListener(failLoadingListener)
                mapView.onPause()
                mapView.onStop()
                mapView.onDestroy()
            }
        }
        mapView.addOnDidFailLoadingMapListener(failLoadingListener)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> if (!isMapDestroyed) mapView.onStart()
                Lifecycle.Event.ON_RESUME -> if (!isMapDestroyed) mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> if (!isMapDestroyed) mapView.onPause()
                Lifecycle.Event.ON_STOP -> if (!isMapDestroyed) mapView.onStop()
                Lifecycle.Event.ON_DESTROY -> safeDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            safeDestroy()
        }
    }

    // Initialize MapLibre camera, gestures, click listeners, and OpenFreeMap Liberty style
    LaunchedEffect(mapView) {
        mapView.getMapAsync { map ->
            mapLibreMap = map
            map.uiSettings.apply {
                // Use dedicated Compose compass stacked with 2D/3D toggle so they never overlap
                isCompassEnabled = false
                isLogoEnabled = false
                isAttributionEnabled = false
                isRotateGesturesEnabled = true
                isTiltGesturesEnabled = true
                isZoomGesturesEnabled = true
                isScrollGesturesEnabled = true
            }

            map.setMinZoomPreference(10.5)
            map.setMaxZoomPreference(19.5)

            // Start zoomed-out over Banja Luka so all bus lines are immediately visible on launch.
            // User GPS focus is only triggered when tapping My Location or selecting "Moja trenutna lokacija".
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(BanjaLukaSeedData.banjaLukaCenter.lat, BanjaLukaSeedData.banjaLukaCenter.lon))
                .zoom(INITIAL_OVERVIEW_ZOOM)
                .tilt(TILT_2D)
                .bearing(0.0)
                .build()

            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    hasUserMovedMap = true
                    viewModel.onMapPannedByUser()
                }
            }

            map.addOnCameraMoveListener {
                val bearing = map.cameraPosition.bearing.toFloat()
                if (kotlin.math.abs(bearing - mapBearingDegrees) >= 0.5f) {
                    mapBearingDegrees = bearing
                }
            }

            map.addOnCameraIdleListener {
                mapBearingDegrees = map.cameraPosition.bearing.toFloat()
                viewModel.onCameraTiltUpdatedByGesture(map.cameraPosition.tilt)
            }

            map.addOnMapClickListener { latLng ->
                val density = context.resources.displayMetrics.density
                val screenPoint = map.projection.toScreenLocation(latLng)
                val tapRadiusPx = 22f * density
                val hitRect = android.graphics.RectF(
                    screenPoint.x - tapRadiusPx,
                    screenPoint.y - tapRadiusPx,
                    screenPoint.x + tapRadiusPx,
                    screenPoint.y + tapRadiusPx,
                )

                fun screenDistTo(lat: Double, lon: Double): Float {
                    val p = map.projection.toScreenLocation(LatLng(lat, lon))
                    return hypot((p.x - screenPoint.x).toDouble(), (p.y - screenPoint.y).toDouble()).toFloat()
                }

                // Query closest bus AND closest stops inside tight tap box so clicks stay accurate
                val busHits = map.queryRenderedFeatures(hitRect, TransitOverlayManager.BUSES_LAYER_ID)
                    .mapNotNull { feat ->
                        val id = feat.getStringProperty(TransitOverlayManager.PROP_TRACKER_ID)
                        val bus = id?.let { tid -> latestState.visibleVehicles.find { it.trackerId == tid } }
                        bus?.let { it to screenDistTo(it.lat, it.lon) }
                    }
                    .distinctBy { it.first.trackerId }
                    .sortedBy { it.second }

                val stopHits = map.queryRenderedFeatures(hitRect, TransitOverlayManager.STOPS_LAYER_ID)
                    .mapNotNull { feat ->
                        val id = feat.getStringProperty(TransitOverlayManager.PROP_STOP_ID)
                        val stop = id?.let { sid -> latestState.visibleStops.find { it.id == sid } }
                        stop?.let { it to screenDistTo(it.lat, it.lon) }
                    }
                    .distinctBy { it.first.id }
                    .sortedBy { it.second }

                val bestBus = busHits.firstOrNull()
                val bestStop = stopHits.firstOrNull()

                val busPreferred = bestBus != null && (bestStop == null || bestBus.second <= bestStop.second + 4f * density)
                val outcome = resolveMapTapOutcome(
                    hasBusHit = busPreferred,
                    hasStopHit = !busPreferred && bestStop != null,
                    hasSelectedBus = latestState.selectedBus != null,
                    isActiveJourneyFocused = latestState.isActiveJourneyFocused,
                    hasActiveBusTracking = latestState.activeBusTracking != null,
                    isManualStopSelectionActive = latestState.homePlanner.isManualStopMapSelectionActive,
                )

                when (outcome) {
                    MapTapOutcome.SELECT_BUS -> {
                        viewModel.selectBus(bestBus!!.first)
                        true
                    }
                    MapTapOutcome.SELECT_STOP -> {
                        val tappedStop = bestStop!!.first
                        val closeStops = stopHits.filter { it.second <= bestStop.second + 18f * density }
                        if (closeStops.size > 1) {
                            viewModel.showNearbyStopChoices(closeStops.map { it.first })
                        } else if (latestState.homePlanner.isManualStopMapSelectionActive) {
                            viewModel.selectExactOriginStop(tappedStop)
                        } else {
                            viewModel.selectStop(tappedStop)
                        }
                        true
                    }
                    MapTapOutcome.DISMISS_BUS_CARD -> {
                        viewModel.selectBus(null)
                        true
                    }
                    MapTapOutcome.COLLAPSE_JOURNEY_PANEL -> {
                        viewModel.setJourneyPanelCollapsed(true)
                        true
                    }
                    MapTapOutcome.TOGGLE_CLEAN_MAP_MODE -> {
                        viewModel.toggleCleanMapMode()
                        true
                    }
                    MapTapOutcome.NO_OP -> false
                }
            }

            map.setStyle(Style.Builder().fromUri(MidnightBlueStyleManager.LIBERTY_STYLE_URL)) { style ->
                if (isMapDestroyed) return@setStyle
                mapLoadFailed = false
                MidnightBlueStyleManager.applyTheme(
                    style = style,
                    isDark = latestIsDark,
                    is3DEnabled = latestState.is3DTiltEnabled,
                )
                TransitOverlayManager.ensureLayers(context, style)
                TransitOverlayManager.applyTheme(style, isDark = latestIsDark)
                loadedStyle = style
                styleReloadCount += 1
                viewModel.onMapStyleLoaded()
            }
        }
    }

    // Retry loading OpenFreeMap Liberty style on explicit user retry
    LaunchedEffect(mapRetryToken) {
        if (mapRetryToken == 0) return@LaunchedEffect
        val map = mapLibreMap ?: return@LaunchedEffect
        mapLoadFailed = false
        map.setStyle(Style.Builder().fromUri(MidnightBlueStyleManager.LIBERTY_STYLE_URL)) { fresh ->
            if (isMapDestroyed) return@setStyle
            mapLoadFailed = false
            if (state.mapTileStyle == MapTileStyle.CARTO_POSITRON) {
                MidnightBlueStyleManager.applyTheme(fresh, isDark = isDark, is3DEnabled = state.is3DTiltEnabled)
            }
            TransitOverlayManager.ensureLayers(context, fresh)
            TransitOverlayManager.applyTheme(fresh, isDark = isDark)
            loadedStyle = fresh
            styleReloadCount += 1
        }
    }

    // Re-apply BL BUS style vs raw Liberty if toggled in Settings
    var lastAppliedTileStyle by remember { mutableStateOf(state.mapTileStyle) }
    LaunchedEffect(state.mapTileStyle, mapLibreMap) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val currentStyle = loadedStyle ?: return@LaunchedEffect
        if (state.mapTileStyle == lastAppliedTileStyle) return@LaunchedEffect
        lastAppliedTileStyle = state.mapTileStyle
        if (state.mapTileStyle == MapTileStyle.CARTO_POSITRON) {
            MidnightBlueStyleManager.applyTheme(currentStyle, isDark = isDark, is3DEnabled = state.is3DTiltEnabled)
            TransitOverlayManager.ensureLayers(context, currentStyle)
            TransitOverlayManager.applyTheme(currentStyle, isDark = isDark)
            styleReloadCount += 1
        } else {
            map.setStyle(Style.Builder().fromUri(MidnightBlueStyleManager.LIBERTY_STYLE_URL)) { fresh ->
                if (isMapDestroyed) return@setStyle
                mapLoadFailed = false
                MidnightBlueStyleManager.set3DBuildingsVisible(fresh, visible = state.is3DTiltEnabled)
                TransitOverlayManager.ensureLayers(context, fresh)
                TransitOverlayManager.applyTheme(fresh, isDark = isDark)
                loadedStyle = fresh
                styleReloadCount += 1
            }
        }
    }

    // Switch Light / Dark map theme IN-PLACE without reloading tiles, resetting camera, or dropping layers/markers
    LaunchedEffect(loadedStyle, styleReloadCount, isDark) {
        val style = loadedStyle ?: return@LaunchedEffect
        mapView.setBackgroundColor(android.graphics.Color.parseColor(if (isDark) "#071426" else "#EEF1F4"))
        if (state.mapTileStyle == MapTileStyle.CARTO_POSITRON) {
            MidnightBlueStyleManager.applyTheme(style, isDark = isDark, is3DEnabled = state.is3DTiltEnabled)
        }
        TransitOverlayManager.applyTheme(style, isDark = isDark)
    }

    // Toggle 3D building extrusions IN-PLACE without reloading the map style or losing overlays/tracking
    LaunchedEffect(loadedStyle, styleReloadCount, state.is3DTiltEnabled) {
        val style = loadedStyle ?: return@LaunchedEffect
        MidnightBlueStyleManager.set3DBuildingsVisible(style, visible = state.is3DTiltEnabled)
    }

    val activeLegIdx = state.activeJourneyLegIndex
    val activeJourneyBus = state.activeJourneySelectedVehicle
    val splitJourneyRoutes = remember(
        state.homePlanner.activeJourney,
        state.routes,
        activeLegIdx,
        activeJourneyBus?.trackerId,
        activeJourneyBus?.lat,
        activeJourneyBus?.lon,
        state.activeJourneyIsVehicleStale,
    ) {
        val journey = state.homePlanner.activeJourney ?: return@remember emptyList()
        val routesByCode = state.routes.associateBy { it.code.trim().uppercase() }
        journey.legs.mapIndexedNotNull { idx, leg ->
            val route = routesByCode[leg.lineCode.trim().uppercase()] ?: return@mapIndexedNotNull null
            val legBus = if (idx == activeLegIdx) {
                activeJourneyBus
            } else {
                val tid = leg.selectedVehicleTrackerId ?: leg.arrival.trackerId
                tid?.let { id -> state.vehicles.firstOrNull { it.trackerId == id } }
            }
            val legBusStale = legBus?.trackerId?.let { it in state.staleTrackerIds } ?: false
            com.example.service.RouteSegmentSplitter.splitRouteForJourneyLeg(
                route = route,
                leg = leg,
                legIndex = idx,
                selectedVehicle = legBus,
                isVehicleStale = legBusStale,
            )
        }
    }

    // Compute strictly the remaining OSM route geometry for standalone bus-to-stop tracking
    val standaloneTracking = state.activeBusTracking?.takeIf { !it.isFromJourney }
    val remainingTrackingSegment = remember(
        standaloneTracking?.trackerId,
        standaloneTracking?.lineCode,
        standaloneTracking?.stop?.id,
        standaloneTracking?.vehicle?.lat,
        standaloneTracking?.vehicle?.lon,
        standaloneTracking?.vehicle?.bearing,
        standaloneTracking?.trackingStatus,
        state.routes,
    ) {
        val tracking = standaloneTracking ?: return@remember null
        val route = state.routes.firstOrNull {
            it.code.trim().uppercase() == tracking.lineCode.trim().uppercase()
        }
        val isStale = tracking.trackingStatus == com.example.data.model.LiveTrackingStatus.STALE_DATA
        com.example.service.RouteSegmentSplitter.computeRemainingSegmentToStop(
            route = route,
            vehicle = tracking.vehicle,
            targetStop = tracking.stop,
            isVehicleStale = isStale,
        )
    }

    // Separate targeted overlay updates so GPS ticks never re-upload routes, stops, or buses!
    LaunchedEffect(
        loadedStyle,
        styleReloadCount,
        state.visibleRoutes,
        state.dimmedRoutes,
        splitJourneyRoutes.isNotEmpty(),
        standaloneTracking?.lineCode,
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        TransitOverlayManager.ensureLayers(context, style)
        val trackedLineNorm = standaloneTracking?.lineCode?.trim()?.uppercase()
        when {
            trackedLineNorm != null -> {
                // During bus-to-stop tracking, suppress the full route of the tracked line so ONLY
                // the remaining route segment between the bus and the selected stop is drawn.
                TransitOverlayManager.updateRoutes(style, emptyList(), emptyList())
            }
            splitJourneyRoutes.isNotEmpty() -> {
                // Suppress full-opacity base line under active split journey so approach_route transparency stays clear!
                val splitLineCodes = splitJourneyRoutes.map { it.lineCode }.toSet()
                val nonSplitRoutes = state.visibleRoutes.filter { it.code.trim().uppercase() !in splitLineCodes }
                TransitOverlayManager.updateRoutes(style, nonSplitRoutes, emptyList())
            }
            else -> {
                TransitOverlayManager.updateRoutes(style, state.visibleRoutes, state.dimmedRoutes)
            }
        }
    }

    val trackedStopId = state.activeBusTracking?.stop?.id
    val highlightedStopIds = remember(state.homePlanner.activeJourney, state.busDetailStopContext) {
        buildSet {
            state.busDetailStopContext?.id?.let(::add)
            state.homePlanner.activeJourney?.let { journey ->
                add(journey.boardingStop.id)
                add(journey.alightingStop.id)
                journey.legs.forEach {
                    add(it.boardingStop.id)
                    add(it.alightingStop.id)
                }
            }
        }
    }

    val transferStopIds = remember(state.homePlanner.activeJourney) {
        state.homePlanner.activeJourney?.let { journey ->
            journey.transfers.flatMap { listOf(it.fromStop.id, it.toStop.id) }.toSet()
        } ?: emptySet()
    }

    val alternativeStopIds = remember(
        state.homePlanner.alternativeStops,
        state.homePlanner.primaryOriginStopBackup?.id,
        state.homePlanner.showJourneyResultsSheet,
        state.homePlanner.activeJourney,
    ) {
        if (state.homePlanner.showJourneyResultsSheet && state.homePlanner.activeJourney == null) {
            state.homePlanner.alternativeStops
                .filter { !it.isPrimary && it.stop.id != state.homePlanner.primaryOriginStopBackup?.id }
                .map { it.stop.id }
                .toSet()
        } else {
            emptySet()
        }
    }

    LaunchedEffect(
        loadedStyle,
        styleReloadCount,
        state.visibleStops,
        state.selectedStop?.id,
        state.selectedLines,
        highlightedStopIds,
        transferStopIds,
        trackedStopId,
        alternativeStopIds,
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        TransitOverlayManager.ensureLayers(context, style)
        TransitOverlayManager.updateStops(
            style = style,
            stops = state.visibleStops,
            selectedStopId = state.selectedStop?.id,
            isFiltered = state.selectedLines.isNotEmpty() || (
                state.lineDisplayMode == LineDisplayMode.SELECTED &&
                    state.relevantLineCodes.isNotEmpty() &&
                    !state.homePlanner.isManualStopMapSelectionActive
                ),
            highlightedStopIds = highlightedStopIds,
            transferStopIds = transferStopIds,
            trackedStopId = trackedStopId,
            alternativeStopIds = alternativeStopIds,
        )
    }

    // Render remaining bus-to-stop segment OR split approach_route + journey_route & Valhalla OSM walking routes
    LaunchedEffect(
        loadedStyle,
        styleReloadCount,
        standaloneTracking?.lineCode,
        standaloneTracking?.lineColorHex,
        remainingTrackingSegment,
        state.homePlanner.activeJourney,
        splitJourneyRoutes,
        state.activeWalkToStopLeg,
        state.activeWalkToDestLeg,
        state.activeWalkingNav?.target,
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        TransitOverlayManager.ensureLayers(context, style)
        val journey = state.homePlanner.activeJourney
        val isWalkingToFirstStop = state.activeWalkingNav?.target == WalkingNavTarget.TO_BOARDING_STOP
        when {
            standaloneTracking != null -> {
                TransitOverlayManager.updateTrackedRemainingSegment(
                    style = style,
                    lineCode = standaloneTracking.lineCode,
                    lineColorHex = standaloneTracking.lineColorHex,
                    polyline = remainingTrackingSegment?.polyline.orEmpty(),
                )
            }
            splitJourneyRoutes.isNotEmpty() -> {
                TransitOverlayManager.updateJourneyLegsSplit(style, splitJourneyRoutes)
            }
            else -> {
                TransitOverlayManager.updateJourneyLegs(style, journey?.legs.orEmpty())
            }
        }
        TransitOverlayManager.updateWalkingPaths(
            style,
            listOfNotNull(state.activeWalkToStopLeg),
        )
        // During active walking navigation to the first boarding stop, show ONLY that active walking path.
        TransitOverlayManager.updateWalkToDestPaths(
            style,
            if (isWalkingToFirstStop) emptyList() else listOfNotNull(state.activeWalkToDestLeg),
        )
        TransitOverlayManager.updateTransferWalkPaths(
            style,
            if (isWalkingToFirstStop) emptyList() else journey?.transfers?.map { it.walkingLeg }.orEmpty(),
        )
    }

    LaunchedEffect(loadedStyle, styleReloadCount, state.homePlanner.destinationCoord) {
        val style = loadedStyle ?: return@LaunchedEffect
        TransitOverlayManager.ensureLayers(context, style)
        TransitOverlayManager.updateDestinationMarker(style, state.homePlanner.destinationCoord)
    }

    LaunchedEffect(
        loadedStyle,
        styleReloadCount,
        state.locationState.hasPermission,
        state.locationState.isGpsEnabled,
        state.locationState.lat,
        state.locationState.lon,
        state.locationState.accuracyMeters,
        state.isUserLocationStale,
        isDark,
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        TransitOverlayManager.ensureLayers(context, style)
        TransitOverlayManager.updateUserLocation(
            context = context,
            style = style,
            locationState = state.locationState,
            isStale = state.isUserLocationStale,
            isDark = isDark,
        )
    }

    val highlightedBusTrackerId = state.activeBusTracking?.trackerId ?: state.activeJourneySelectedTrackerId
    LaunchedEffect(
        loadedStyle,
        styleReloadCount,
        state.visibleVehicles,
        state.selectedBus?.trackerId,
        highlightedBusTrackerId,
        state.staleTrackerIds,
    ) {
        val style = loadedStyle ?: return@LaunchedEffect
        TransitOverlayManager.ensureLayers(context, style)
        TransitOverlayManager.updateBuses(
            context = context,
            style = style,
            vehicles = state.visibleVehicles,
            selectedTrackerId = state.selectedBus?.trackerId,
            trackedTrackerId = highlightedBusTrackerId,
            staleTrackerIds = state.staleTrackerIds,
        )
    }

    LaunchedEffect(loadedStyle, styleReloadCount, state.debugModeEnabled, state.show13BGapOverlay, state.route13BGap) {
        val style = loadedStyle ?: return@LaunchedEffect
        TransitOverlayManager.ensureLayers(context, style)
        TransitOverlayManager.updateDebugRouteGap(
            style = style,
            gap = state.route13BGap,
            visible = state.debugModeEnabled && state.show13BGapOverlay,
        )
    }

    // Existing HeadingSensorSource + HeadingSmoother drives compass follow mode (no duplicate sensor stack).
    val headingSensorSource = remember(context) { HeadingSensorSource(context) }
    val headingSmoother = remember { HeadingSmoother() }
    val sensorAzimuth by headingSensorSource.azimuthDegrees.collectAsStateWithLifecycle()
    val isWalkingNavActive = state.activeWalkingNav != null
    val isCompassFollowActive = state.compassMode == CompassMode.FOLLOW_HEADING

    LaunchedEffect(headingSensorSource) {
        viewModel.setHeadingSensorAvailable(headingSensorSource.isAvailable)
    }

    DisposableEffect(isCompassFollowActive, headingSensorSource) {
        if (isCompassFollowActive && headingSensorSource.isAvailable) {
            headingSensorSource.start()
        } else {
            headingSensorSource.stop()
            headingSmoother.reset()
        }
        onDispose { headingSensorSource.stop() }
    }

    val smoothedNavHeading = remember(
        isCompassFollowActive,
        state.locationState.bearing,
        sensorAzimuth,
    ) {
        if (!isCompassFollowActive) null
        else headingSmoother.update(
            gpsBearing = state.locationState.bearing,
            speedMps = null,
            sensorAzimuth = sensorAzimuth,
            hasGpsMovement = false,
        )
    }

    var lastNavLat by remember { mutableStateOf<Double?>(null) }
    var lastNavLon by remember { mutableStateOf<Double?>(null) }
    var lastNavBearing by remember { mutableStateOf<Float?>(null) }
    var lastCompassModeToken by remember { mutableIntStateOf(0) }

    var wasWalkingNavActive by remember { mutableStateOf(isWalkingNavActive) }
    LaunchedEffect(mapLibreMap, isWalkingNavActive) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (wasWalkingNavActive && !isWalkingNavActive) {
            val resetPos = CameraPosition.Builder(map.cameraPosition)
                .padding(0.0, 0.0, 0.0, 0.0)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(resetPos), 360)
        }
        wasWalkingNavActive = isWalkingNavActive
    }

    // Smoothly react to explicit compass mode toggle clicks without resetting zoom, route, stop, or 2D/3D preference.
    LaunchedEffect(mapLibreMap, state.compassModeToken) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (state.compassModeToken == lastCompassModeToken) return@LaunchedEffect
        lastCompassModeToken = state.compassModeToken
        val current = map.cameraPosition
        if (state.compassMode == CompassMode.NORTH_UP) {
            lastNavBearing = 0f
            val northPos = CameraPosition.Builder(current)
                .bearing(0.0)
                .tilt(if (state.is3DTiltEnabled) INITIAL_TILT_3D else TILT_2D)
                .padding(0.0, 0.0, 0.0, 0.0)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(northPos), 420)
        } else {
            val lat = state.locationState.lat
            val lon = state.locationState.lon
            val isInBanjaLuka = state.locationState.hasPermission &&
                state.locationState.isGpsEnabled &&
                lat != null && lon != null &&
                lat in 44.55..44.98 && lon in 16.90..17.45
            val targetHeading = (smoothedNavHeading ?: state.locationState.bearing ?: current.bearing.toFloat()).toDouble()
            val builder = CameraPosition.Builder(current)
                .tilt(57.0)
                .bearing(targetHeading)
            if (isInBanjaLuka && lat != null && lon != null && isWalkingNavActive) {
                val density = context.resources.displayMetrics.density
                builder.target(LatLng(lat, lon))
                    .zoom(17.8)
                    .padding(0.0, 210.0 * density, 0.0, 140.0 * density)
                lastNavLat = lat
                lastNavLon = lon
            }
            lastNavBearing = targetHeading.toFloat()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(builder.build()), 450)
        }
    }

    // Smooth heading-follow & walking navigation camera: respects manual pan (isAutoFollowPaused) and NORTH_UP toggle.
    LaunchedEffect(
        mapLibreMap,
        isWalkingNavActive,
        isCompassFollowActive,
        state.isAutoFollowPaused,
        state.locationState.lat,
        state.locationState.lon,
        smoothedNavHeading,
    ) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (!isCompassFollowActive || state.isAutoFollowPaused) return@LaunchedEffect
        val lat = state.locationState.lat
        val lon = state.locationState.lon
        val hasValidBlGps = isWalkingNavActive &&
            state.locationState.hasPermission &&
            state.locationState.isGpsEnabled &&
            lat != null && lon != null &&
            lat in 44.55..44.98 && lon in 16.90..17.45
        // On devices without a compass sensor, still follow GPS position during active walk navigation.
        val targetBearing = smoothedNavHeading ?: if (hasValidBlGps) {
            lastNavBearing ?: state.locationState.bearing ?: map.cameraPosition.bearing.toFloat()
        } else {
            return@LaunchedEffect
        }

        val prevLat = lastNavLat
        val prevLon = lastNavLon
        val prevBearing = lastNavBearing
        val movedEnough = hasValidBlGps && (prevLat == null || prevLon == null ||
            com.example.service.GeoMath.distanceMeters(
                com.example.data.model.GeoCoord(prevLat, prevLon),
                com.example.data.model.GeoCoord(lat!!, lon!!),
            ) >= 2.0)
        val turnedEnough = prevBearing == null ||
            kotlin.math.abs(HeadingSmoother.shortestAngleDelta(prevBearing, targetBearing)) >= 3.5f
        if (!movedEnough && !turnedEnough) return@LaunchedEffect

        lastNavBearing = targetBearing
        if (hasValidBlGps && lat != null && lon != null) {
            lastNavLat = lat
            lastNavLon = lon
            val density = context.resources.displayMetrics.density
            val pos = CameraPosition.Builder()
                .target(LatLng(lat, lon))
                .zoom(17.8)
                .tilt(57.0)
                .bearing(targetBearing.toDouble())
                .padding(0.0, 210.0 * density, 0.0, 140.0 * density)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 450)
        } else {
            val pos = CameraPosition.Builder(map.cameraPosition)
                .tilt(57.0)
                .bearing(targetBearing.toDouble())
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 380)
        }
    }

    val composeDensity = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(composeDensity)
    val navBarBottomPx = WindowInsets.navigationBars.getBottom(composeDensity)

    // One-shot startup city overview fit so ALL loaded Banja Luka bus lines fit cleanly on screen
    // before any manual pan, line selection, or journey planning.
    LaunchedEffect(mapLibreMap, state.visibleRoutes.size) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (hasAppliedInitialOverviewFit || hasUserMovedMap) return@LaunchedEffect
        if (state.homePlanner.activeJourney != null ||
            state.activeBusTracking != null ||
            state.selectedLines.isNotEmpty() ||
            state.selectedStop != null ||
            state.selectedBus != null ||
            state.boundsRequest != null
        ) {
            return@LaunchedEffect
        }
        val routesToFit = state.visibleRoutes
        if (routesToFit.isEmpty()) return@LaunchedEffect
        val pts = RouteBoundsCalculator.filterValidDistinct(
            routesToFit.flatMap { route -> route.ways.flatMap { it.points } }
        ).first
        if (pts.size < 2) return@LaunchedEffect
        val w = mapView.width
        val h = mapView.height
        if (w <= 0 || h <= 0) return@LaunchedEffect
        hasAppliedInitialOverviewFit = true
        val density = context.resources.displayMetrics.density
        val safePad = RouteBoundsCalculator.computeSafePaddingPx(
            viewportWidthPx = w,
            viewportHeightPx = h,
            topPx = statusBarTopPx + (72f * density).toInt(),
            bottomPx = navBarBottomPx + (120f * density).toInt(),
            sidePx = (24f * density).toInt(),
        )
        val bounds = LatLngBounds.Builder().apply {
            pts.forEach { include(LatLng(it.lat, it.lon)) }
        }.build()
        val computed = map.getCameraForLatLngBounds(
            bounds,
            intArrayOf(safePad.left, safePad.top, safePad.right, safePad.bottom),
            0.0,
            TILT_2D,
        )
        val target = computed?.target
        if (computed != null && target != null &&
            RouteBoundsCalculator.isValidBanjaLukaLatLng(target.latitude, target.longitude)
        ) {
            val pos = CameraPosition.Builder()
                .target(target)
                .zoom(computed.zoom.coerceIn(10.5, 12.6))
                .tilt(TILT_2D)
                .bearing(0.0)
                .padding(0.0, 0.0, 0.0, 0.0)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 500)
        }
    }

    // Explicit My Location button handler: recenter on valid GPS or Banja Luka center (Boska).
    var lastRecenterToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(mapLibreMap, state.recenterRequestToken) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (state.recenterRequestToken == lastRecenterToken) return@LaunchedEffect
        lastRecenterToken = state.recenterRequestToken

        val lat = state.locationState.lat
        val lon = state.locationState.lon
        val isInBanjaLuka = state.locationState.hasPermission &&
            state.locationState.isGpsEnabled &&
            lat != null && lon != null &&
            lat in 44.55..44.98 && lon in 16.90..17.45

        if (isWalkingNavActive && isInBanjaLuka) {
            val density = context.resources.displayMetrics.density
            val restoreBearing = (smoothedNavHeading ?: lastNavBearing ?: state.locationState.bearing ?: 0f).toDouble()
            lastNavLat = lat
            lastNavLon = lon
            lastNavBearing = restoreBearing.toFloat()
            val pos = CameraPosition.Builder()
                .target(LatLng(lat!!, lon!!))
                .zoom(17.8)
                .tilt(57.0)
                .bearing(restoreBearing)
                .padding(0.0, 210.0 * density, 0.0, 140.0 * density)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 550)
        } else {
            val targetTilt = if (state.is3DTiltEnabled) INITIAL_TILT_3D else TILT_2D
            if (isInBanjaLuka) {
                val pos = CameraPosition.Builder()
                    .target(LatLng(lat!!, lon!!))
                    .zoom(15.6)
                    .tilt(targetTilt)
                    .padding(0.0, 0.0, 0.0, 0.0)
                    .build()
                map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 650)
            } else {
                val boska = CameraPosition.Builder()
                    .target(LatLng(BanjaLukaSeedData.banjaLukaCenter.lat, BanjaLukaSeedData.banjaLukaCenter.lon))
                    .zoom(INITIAL_ZOOM_3D)
                    .tilt(targetTilt)
                    .bearing(0.0)
                    .padding(0.0, 0.0, 0.0, 0.0)
                    .build()
                map.animateCamera(CameraUpdateFactory.newCameraPosition(boska), 650)
            }
        }
    }

    // Animate camera smoothly between 2D (0°) and 3D (45°), preserving target, zoom, and bearing!
    var lastTiltToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(mapLibreMap, state.cameraTiltRequestToken) {
        val map = mapLibreMap ?: return@LaunchedEffect
        if (state.cameraTiltRequestToken == lastTiltToken) return@LaunchedEffect
        lastTiltToken = state.cameraTiltRequestToken
        val current = map.cameraPosition
        val pos = CameraPosition.Builder(current)
            .tilt(if (state.is3DTiltEnabled) INITIAL_TILT_3D else TILT_2D)
            .bearing(current.bearing)
            .build()
        map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 500)
    }

    // Smoothly focus camera when the user picks a stop or searches a route
    var lastFocusToken by remember { mutableIntStateOf(0) }
    LaunchedEffect(mapLibreMap, state.focusRequest?.token) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val req = state.focusRequest ?: return@LaunchedEffect
        if (req.token == lastFocusToken) return@LaunchedEffect
        lastFocusToken = req.token
        val targetTilt = if (state.is3DTiltEnabled) INITIAL_TILT_3D else TILT_2D
        val pos = CameraPosition.Builder()
            .target(LatLng(req.coord.lat, req.coord.lon))
            .zoom(req.zoom)
            .tilt(targetTilt)
            .build()
        map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 650)
    }

    // Smoothly frame complete route bounds with strict validation, stale-request rejection,
    // viewport readiness waiting, padding clamping, and min/max zoom clamping.
    var lastBoundsToken by remember { mutableIntStateOf(0) }
    var latestSeenSelectionToken by remember { mutableLongStateOf(0L) }
    var pendingBoundsRequest by remember { mutableStateOf<MapBoundsRequest?>(null) }

    fun applySafeBounds(
        map: MapLibreMap,
        req: MapBoundsRequest,
        viewportW: Int,
        viewportH: Int,
        isCollapsed: Boolean,
        is3DTilt: Boolean,
    ): Boolean {
        if (viewportW <= 0 || viewportH <= 0) return false
        val pts = RouteBoundsCalculator.filterValidDistinct(req.points).first
        if (pts.isEmpty()) return true
        val targetTilt = when {
            req.force2D -> TILT_2D
            is3DTilt -> INITIAL_TILT_3D
            else -> TILT_2D
        }
        val currentBearing = if (req.force2D) 0.0 else map.cameraPosition.bearing

        if (pts.size < 2 || RouteBoundsCalculator.isDegenerateBounds(pts)) {
            val single = pts.first()
            val pos = CameraPosition.Builder()
                .target(LatLng(single.lat, single.lon))
                .zoom(RouteBoundsCalculator.SINGLE_POINT_ZOOM)
                .tilt(targetTilt)
                .bearing(currentBearing)
                .padding(0.0, 0.0, 0.0, 0.0)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 650)
            return true
        }

        val density = context.resources.displayMetrics.density
        val sidePx = (req.paddingDp * density).toInt()
        val topPx = statusBarTopPx + ((when {
            req.isWalkingOverview -> 78f
            latestState.isActiveJourneyFocused -> 76f
            else -> 128f
        }) * density).toInt()
        val rawBottomDp = when {
            req.isWalkingOverview -> 238f
            !latestState.isActiveJourneyFocused -> if (req.force2D) 220f else 256f
            isCollapsed -> 136f
            else -> (viewportH / density * 0.44f).coerceIn(220f, 340f)
        }
        val bottomPx = navBarBottomPx + (rawBottomDp * density).toInt()
        val safePad = RouteBoundsCalculator.computeSafePaddingPx(
            viewportWidthPx = viewportW,
            viewportHeightPx = viewportH,
            topPx = topPx,
            bottomPx = bottomPx,
            sidePx = sidePx,
        )

        val builder = LatLngBounds.Builder()
        pts.forEach { builder.include(LatLng(it.lat, it.lon)) }
        val bounds = builder.build()

        // Clear any lingering Walk Mode camera padding so getCameraForLatLngBounds never offsets.
        val existingPad = map.cameraPosition.padding
        if (existingPad != null && existingPad.any { it != 0.0 }) {
            map.moveCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder(map.cameraPosition)
                        .padding(0.0, 0.0, 0.0, 0.0)
                        .build()
                )
            )
        }

        val computed = map.getCameraForLatLngBounds(
            bounds,
            intArrayOf(safePad.left, safePad.top, safePad.right, safePad.bottom),
            0.0,
            targetTilt,
        )
        val computedTarget = computed?.target
        if (computed != null &&
            computedTarget != null &&
            RouteBoundsCalculator.isValidBanjaLukaLatLng(computedTarget.latitude, computedTarget.longitude)
        ) {
            // Slight zoom-out safety margin on 2D route/walk overviews prevents endpoints hugging edges.
            val rawZoom = if (req.force2D) computed.zoom - 0.12 else computed.zoom
            val clampedZoom = RouteBoundsCalculator.clampRouteZoom(rawZoom, pts.size)
            val pos = CameraPosition.Builder()
                .target(computedTarget)
                .zoom(clampedZoom)
                .tilt(targetTilt)
                .bearing(0.0)
                .padding(0.0, 0.0, 0.0, 0.0)
                .build()
            map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 650)
        } else {
            // Safe fallback clearing any stale Walk Mode camera padding.
            val fallbackCenter = LatLng(
                pts.map { it.lat }.average(),
                pts.map { it.lon }.average(),
            )
            if (RouteBoundsCalculator.isValidBanjaLukaLatLng(fallbackCenter.latitude, fallbackCenter.longitude)) {
                val pos = CameraPosition.Builder()
                    .target(fallbackCenter)
                    .zoom(RouteBoundsCalculator.MIN_ROUTE_ZOOM + 1.4)
                    .tilt(targetTilt)
                    .bearing(0.0)
                    .padding(0.0, 0.0, 0.0, 0.0)
                    .build()
                map.animateCamera(CameraUpdateFactory.newCameraPosition(pos), 650)
            }
        }
        return true
    }

    // Wait for valid MapView dimensions before executing deferred bounds fitting.
    DisposableEffect(mapView, mapLibreMap) {
        val map = mapLibreMap
        val listener = android.view.View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val w = right - left
            val h = bottom - top
            val sizeChanged = (w != (oldRight - oldLeft)) || (h != (oldBottom - oldTop))
            val pending = pendingBoundsRequest
            if (map != null && pending != null && w > 0 && h > 0) {
                if (pending.selectionToken >= latestSeenSelectionToken) {
                    val applied = applySafeBounds(
                        map = map,
                        req = pending,
                        viewportW = w,
                        viewportH = h,
                        isCollapsed = latestState.isJourneyPanelCollapsed,
                        is3DTilt = latestState.is3DTiltEnabled,
                    )
                    if (applied) pendingBoundsRequest = null
                } else {
                    pendingBoundsRequest = null
                }
            } else if (sizeChanged && map != null && w > 0 && h > 0 && latestState.activeWalkingNav == null) {
                val latestReq = latestState.boundsRequest
                if (latestReq != null &&
                    latestState.isActiveJourneyFocused &&
                    !latestState.isAutoFollowPaused &&
                    latestReq.selectionToken >= latestSeenSelectionToken
                ) {
                    applySafeBounds(
                        map = map,
                        req = latestReq,
                        viewportW = w,
                        viewportH = h,
                        isCollapsed = latestState.isJourneyPanelCollapsed,
                        is3DTilt = latestState.is3DTiltEnabled,
                    )
                }
            }
        }
        mapView.addOnLayoutChangeListener(listener)
        onDispose { mapView.removeOnLayoutChangeListener(listener) }
    }

    LaunchedEffect(mapLibreMap, state.boundsRequest?.token) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val req = state.boundsRequest ?: return@LaunchedEffect
        if (req.token == lastBoundsToken) return@LaunchedEffect
        lastBoundsToken = req.token
        // Reject stale async bounds requests superseded by a newer journey selection.
        if (req.selectionToken > 0L && req.selectionToken < latestSeenSelectionToken) return@LaunchedEffect
        if (req.selectionToken > latestSeenSelectionToken) {
            latestSeenSelectionToken = req.selectionToken
        }
        val applied = applySafeBounds(
            map = map,
            req = req,
            viewportW = mapView.width,
            viewportH = mapView.height,
            isCollapsed = req.isPanelCollapsedHint || state.isJourneyPanelCollapsed,
            is3DTilt = state.is3DTiltEnabled,
        )
        if (!applied) {
            pendingBoundsRequest = req
        } else {
            pendingBoundsRequest = null
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg),
    ) {
        // Full-bleed MapLibre 3D MapView
        AndroidView(
            factory = { mapView },
            modifier = Modifier
                .fillMaxSize()
                .testTag("banja_luka_map_view"),
        )

        // Top translucent header + line display toggle
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val isFocusedJourney = state.isActiveJourneyFocused
            if (isFocusedJourney) {
                val activeJourney = state.homePlanner.activeJourney
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceGlass,
                    border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
                    shadowElevation = if (isDark) 6.dp else 3.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .testTag("focused_journey_top_bar"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = viewModel::backToJourneyResults,
                            modifier = Modifier.testTag("focused_journey_back_button"),
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.journey_back_to_results),
                                tint = colors.textPrimary,
                            )
                        }
                        if (activeJourney != null) {
                            val badgeLegs = if (activeJourney.legs.isNotEmpty()) {
                                activeJourney.legs.map { it.lineCode to it.lineColorHex }
                            } else {
                                listOf(activeJourney.lineCode to activeJourney.lineColorHex)
                            }
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                LineBadgeSequence(
                                    legs = badgeLegs,
                                    size = LineBadgeSize.MEDIUM,
                                    arrowColor = colors.textSecondary,
                                )
                                Text(
                                    text = state.homePlanner.destinationDisplayLabel ?: activeJourney.alightingStop.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        IconButton(
                            onClick = viewModel::closeJourneyDetails,
                            modifier = Modifier.testTag("focused_journey_close_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.action_close),
                                tint = colors.textSecondary,
                            )
                        }
                    }
                }
            } else {
                AnimatedVisibility(
                    visible = !isCleanMapBrowsing,
                    enter = slideInVertically(tween(220)) { -it / 2 } + fadeIn(tween(200)),
                    exit = slideOutVertically(tween(180)) { -it / 2 } + fadeOut(tween(160)),
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surfaceGlass,
                        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
                        shadowElevation = if (isDark) 6.dp else 3.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp)
                            .testTag("home_top_header_card"),
                    ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.accent.copy(alpha = if (isDark) 0.22f else 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DirectionsBus,
                                contentDescription = null,
                                tint = if (isDark) Color.White else colors.accent,
                                modifier = Modifier.size(19.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.app_name),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = colors.textPrimary,
                                )
                                val isLive = state.dataSourceMode == DataSourceMode.BLINFO_LIVE && state.statusWarning == null
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (isLive) colors.liveBg else colors.warningBg)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = if (isLive) {
                                            stringResource(R.string.status_live_badge)
                                        } else {
                                            stringResource(R.string.status_mock_badge)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isLive) colors.live else colors.warning,
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.app_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }

                        IconButton(
                            onClick = viewModel::refreshNow,
                            modifier = Modifier.testTag("refresh_buses_button"),
                        ) {
                            if (state.isRefreshing) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = stringResource(R.string.cd_refresh_buses),
                                    tint = colors.textPrimary.copy(alpha = 0.9f),
                                    modifier = Modifier.size(21.dp),
                                )
                            }
                        }

                        IconButton(
                            onClick = viewModel::openDataInfoSheet,
                            modifier = Modifier.testTag("open_info_sheet_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = stringResource(R.string.cd_open_info),
                                tint = colors.textPrimary.copy(alpha = 0.9f),
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                }
                }
            }

            AnimatedVisibility(
                visible = state.statusWarning != null,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                val warningText = when (state.statusWarning) {
                    "live_unavailable" -> stringResource(R.string.status_error_live_unavailable)
                    "live_stale" -> stringResource(R.string.status_error_live_stale)
                    else -> stringResource(R.string.status_error_fallback)
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.errorBg,
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = colors.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = warningText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.error,
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = mapLoadFailed,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceGlass,
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .testTag("map_load_error_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = colors.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.map_load_error),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        Surface(
                            onClick = { mapRetryToken += 1 },
                            shape = RoundedCornerShape(8.dp),
                            color = colors.accentSoft,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("map_retry_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.action_retry),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.accent,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            }

            // Centralized "Linije" button (left) + vertical non-overlapping 2D/3D & Compass stack (right)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                if (!state.isActiveJourneyFocused && state.routes.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LinijeButton(
                            lineDisplayMode = state.lineDisplayMode,
                            selectedCount = state.selectedLines.size,
                            onClick = viewModel::openFilterSheet,
                        )
                        RedVoznjeButton(
                            onClick = {
                                scheduleInitialLineCode = state.selectedLines.firstOrNull()
                                showScheduleSheet = true
                            },
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                MapControlsStack(
                    is3DTiltEnabled = state.is3DTiltEnabled,
                    bearingDegrees = mapBearingDegrees,
                    compassMode = state.compassMode,
                    onToggleTilt = viewModel::onToggleCameraTilt,
                    onResetNorth = viewModel::toggleCompassMode,
                )
            }
        }

        // Bottom overlay area: camera controls, attribution + author signature, bottom cards
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 14.dp)
                .padding(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.compassMode == CompassMode.FOLLOW_HEADING && !state.compassSensorAvailable) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.surfaceGlass,
                            border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.6f)),
                            shadowElevation = if (isDark) 4.dp else 2.dp,
                            modifier = Modifier.testTag("compass_sensor_unavailable_chip"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.WarningAmber,
                                    contentDescription = null,
                                    tint = colors.warning,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = stringResource(R.string.compass_sensor_unavailable),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (state.locationState.hasPermission && !state.locationState.isGpsEnabled) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = colors.surfaceGlass,
                            border = BorderStroke(1.dp, colors.border),
                            shadowElevation = if (isDark) 4.dp else 2.dp,
                            modifier = Modifier.testTag("gps_disabled_chip"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.LocationOff,
                                    contentDescription = null,
                                    tint = colors.warning,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = stringResource(R.string.location_gps_disabled),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = isCleanMapBrowsing,
                        enter = fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 3 },
                        exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { it / 3 },
                    ) {
                        Surface(
                            onClick = { viewModel.setCleanMapMode(false) },
                            shape = RoundedCornerShape(14.dp),
                            color = colors.surfaceGlass,
                            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.9f)),
                            shadowElevation = if (isDark) 6.dp else 4.dp,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("exit_clean_map_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Search,
                                    contentDescription = stringResource(R.string.action_plan_trip),
                                    tint = colors.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.action_plan_trip),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }

                    // Discrete attribution badge
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.attributionBg,
                    ) {
                        Text(
                            text = stringResource(R.string.map_attribution),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary.copy(alpha = 0.9f),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        )
                    }
                }

                // Right cohesive square rounded GPS control: My Location (50dp, 13dp padding, 24dp icon)
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    val isGpsActive = state.locationState.hasPermission &&
                        state.locationState.isGpsEnabled &&
                        state.locationState.isTrackingEnabled
                    MapMyLocationButton(
                        hasPermission = state.locationState.hasPermission,
                        isGpsActive = isGpsActive,
                        onClick = {
                            if (!state.locationState.hasPermission) {
                                locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                    )
                                )
                            } else {
                                viewModel.onRecenterLocationClicked()
                            }
                        },
                    )
                }
            }

            // Prominent full-width "Vrati pogled" CTA whenever walk mode is in 2D overview / paused follow
            AnimatedVisibility(
                visible = isWalkingNavActive && state.isAutoFollowPaused,
                enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 2 },
                exit = fadeOut(tween(150)) + slideOutVertically(tween(150)) { it / 2 },
            ) {
                Surface(
                    onClick = viewModel::restoreWalkView,
                    shape = RoundedCornerShape(16.dp),
                    color = colors.accentStrong,
                    contentColor = colors.onAccent,
                    border = BorderStroke(1.5.dp, Color.White.copy(alpha = if (isDark) 0.28f else 0.40f)),
                    shadowElevation = if (isDark) 8.dp else 5.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("walk_recenter_view_button"),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CenterFocusStrong,
                            contentDescription = stringResource(R.string.cd_walk_recenter_view),
                            tint = colors.onAccent,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(horizontalAlignment = Alignment.Start) {
                            Text(
                                text = stringResource(R.string.walk_recenter_view_button),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = colors.onAccent,
                                maxLines = 1,
                            )
                            Text(
                                text = stringResource(R.string.walk_recenter_view_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onAccent.copy(alpha = 0.88f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            // Priority order: BusDetailsSheet > ActiveTrackingPanel > JourneyDetailsPanel > HomePlannerPanel
            AnimatedVisibility(
                visible = state.selectedBus != null,
                enter = slideInVertically { it / 2 } + fadeIn(),
                exit = slideOutVertically { it / 2 } + fadeOut(),
            ) {
                state.selectedBus?.let { bus ->
                    val diag = if (state.debugModeEnabled) {
                        state.vehicleDiagnostics.find { it.vehicle.trackerId == bus.trackerId }
                    } else null
                    BusDetailsSheet(
                        bus = bus,
                        isLineFiltered = state.selectedLines.size == 1 && bus.line in state.selectedLines,
                        onShowRoute = { line -> viewModel.showTemporaryRoutePreview(line, "bus_details") },
                        onDismiss = {
                            viewModel.dismissRoutePreview("bus_details")
                            viewModel.selectBus(null)
                        },
                        stopContext = state.busDetailStopContext,
                        busArrival = state.busDetailArrival,
                        onTrackBusAtStop = viewModel::startTrackingBusAtStop,
                        debugInfo = diag,
                    )
                }
            }

            AnimatedVisibility(
                visible = state.selectedBus == null && state.activeBusTracking != null,
                enter = slideInVertically { it / 2 } + fadeIn(),
                exit = slideOutVertically { it / 2 } + fadeOut(),
            ) {
                state.activeBusTracking?.let { tracking ->
                    val transferInfo = if (tracking.isFromJourney) {
                        state.homePlanner.activeJourney?.transfers?.firstOrNull()?.let { tx ->
                            stringResource(R.string.tracking_transfer_info, tx.fromStop.name, tx.toLineCode)
                        }
                    } else null
                    ActiveTrackingPanel(
                        tracking = tracking,
                        isAutoFollowPaused = state.isAutoFollowPaused,
                        transferInfo = transferInfo,
                        onRefocus = viewModel::refocusActiveTracking,
                        onStopTracking = viewModel::stopActiveBusTracking,
                        remainingSegmentStatus = if (!tracking.isFromJourney) remainingTrackingSegment?.status else null,
                        onShowNextDeparture = viewModel::showNextDepartureForTrackedBus,
                        onTrackAlternativeBus = viewModel::trackAlternativeBusFromRecovery,
                    )
                }
            }

            AnimatedVisibility(
                visible = state.selectedBus == null && state.activeBusTracking == null && state.homePlanner.activeJourney != null,
                enter = slideInVertically { it / 2 } + fadeIn(),
                exit = slideOutVertically { it / 2 } + fadeOut(),
            ) {
                state.homePlanner.activeJourney?.let { journey ->
                    JourneyDetailsPanel(
                        option = journey,
                        destinationName = state.homePlanner.destinationDisplayLabel ?: journey.alightingStop.name,
                        isTracking = state.homePlanner.isTrackingJourney,
                        trackingState = state.homePlanner.trackingState,
                        walkToStopLeg = state.activeWalkToStopLeg,
                        walkToDestLeg = state.activeWalkToDestLeg,
                        walkingRouteError = state.walkingRouteError,
                        activeWalkingNav = state.activeWalkingNav,
                        isAutoFollowPaused = state.isAutoFollowPaused,
                        onBackToResults = viewModel::backToJourneyResults,
                        onToggleTracking = viewModel::toggleJourneyTracking,
                        onRefocus = viewModel::refocusActiveJourney,
                        onStartWalkingNav = viewModel::startWalkingNavigation,
                        onStopWalkingNav = viewModel::stopWalkingNavigation,
                        onClose = viewModel::closeJourneyDetails,
                        debugModeEnabled = state.debugModeEnabled,
                        selectedBusVehicle = state.activeJourneySelectedVehicle,
                        isSelectedBusStale = state.activeJourneyIsVehicleStale,
                        busDistanceToStopMeters = state.activeJourneyBusDistanceMeters,
                        userDistanceToStopMeters = state.activeJourneyUserDistanceToStopMeters,
                        isCollapsed = state.isJourneyPanelCollapsed,
                        showCtaPulse = state.showCollapsedCtaPulse,
                        onToggleCollapsed = viewModel::toggleJourneyPanelCollapsed,
                        hasArrivedAtBoardingStop = state.hasArrivedAtBoardingStop,
                        isUsingAlternativeStop = state.homePlanner.primaryOriginStopBackup?.let {
                            journey.boardingStop.id != it.id
                        } == true,
                        primaryStopName = state.homePlanner.primaryBoardingStopName,
                        onRevertToPrimaryStop = viewModel::revertToPrimaryBoardingStop,
                    )
                }
            }

            AnimatedVisibility(
                visible = !isCleanMapBrowsing &&
                    state.selectedBus == null &&
                    state.activeBusTracking == null &&
                    state.homePlanner.activeJourney == null,
                enter = slideInVertically(tween(220)) { it / 2 } + fadeIn(tween(200)),
                exit = slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(160)),
            ) {
                HomePlannerPanel(
                    planner = state.homePlanner,
                    locationState = state.locationState,
                    lineDisplayMode = state.lineDisplayMode,
                    onToggleExpanded = {
                        if (!state.homePlanner.isExpanded &&
                            state.homePlanner.currentStep == PlanningStep.DESTINATION &&
                            state.homePlanner.destinationDisplayLabel == null
                        ) {
                            viewModel.openDestinationPicker()
                        } else {
                            viewModel.toggleHomePanelExpanded()
                        }
                    },
                    onDestinationClick = viewModel::openDestinationPicker,
                    onChooseMyLocationOrigin = {
                        viewModel.useMyLocationAsOrigin()
                        if (!state.locationState.hasPermission) {
                            gpsOriginPermissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                )
                            )
                        }
                    },
                    onChooseManualStopOrigin = viewModel::startManualOriginMapSelection,
                    onOpenManualOriginSearch = viewModel::openManualOriginSearchSheet,
                    onBackStep = viewModel::goBackStep,
                    onNewTrip = viewModel::startNewTrip,
                    onReopenResults = viewModel::reopenJourneyResultsSheet,
                    onExploreAllLinesClick = viewModel::openFilterSheet,
                    onClearClick = viewModel::clearTripInputs,
                )
            }

            // Discrete author signature in the footer (hidden in focused active journey and clean map mode)
            if (!state.isActiveJourneyFocused && !isCleanMapBrowsing) {
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = colors.attributionBg,
                    ) {
                        Text(
                            text = stringResource(R.string.author_signature),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                .testTag("home_author_signature"),
                        )
                    }
                }
            }
        }

        // Discrete non-blocking sync indicator if backend/map finishes after the intro completes
        AnimatedVisibility(
            visible = !state.startupState.isSplashVisible && state.startupState.isBackgroundSyncing,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(260)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = colors.surfaceGlass,
                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
                shadowElevation = 6.dp,
                modifier = Modifier.testTag("intro_background_sync_pill"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 2.dp,
                        color = colors.accent,
                    )
                    Text(
                        text = if (state.startupState.offlineNotice != null) {
                            stringResource(R.string.intro_offline_sync_label)
                        } else {
                            stringResource(R.string.intro_background_sync_label)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                    )
                }
            }
        }

        // Premium two-scene cinematic intro ("Powered by Tragac" -> 3D Banja Luka bus flyover)
        AnimatedVisibility(
            visible = state.startupState.isSplashVisible,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(180)),
        ) {
            BlBusSplashScreen(
                startupState = state.startupState,
                onIntroFinished = viewModel::onIntroAnimationFinished,
            )
        }
    }

    state.homePlanner.activePickerTarget?.let { target ->
        DestinationSearchSheet(
            target = target,
            query = state.homePlanner.stopPickerQuery,
            results = state.homePlanner.searchResults,
            isSearching = state.homePlanner.isSearchingDestination,
            originCoord = state.effectiveOriginCoord,
            onQueryChange = viewModel::onStopPickerQueryChanged,
            onUseMyLocation = {
                viewModel.useMyLocationAsOrigin()
                if (!state.locationState.hasPermission) {
                    gpsOriginPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        )
                    )
                }
            },
            onUseBoskaCenter = viewModel::useBoskaAsOrigin,
            onSelectResult = viewModel::selectDestinationResult,
            onDismiss = viewModel::closeStopPicker,
            recentDestinations = state.recentDestinations,
            favoriteDestinations = state.favoriteDestinations,
            onSelectSaved = viewModel::selectSavedDestination,
            onRemoveRecent = viewModel::removeRecentDestination,
            onToggleFavorite = viewModel::toggleFavoriteDestination,
            onRenameFavorite = viewModel::renameFavoriteDestination,
            onRemoveFavorite = viewModel::removeFavoriteDestination,
        )
    }

    if (state.homePlanner.showManualOriginStopSheet) {
        StopSearchSheet(
            target = LocationPickerTarget.ORIGIN,
            query = state.homePlanner.stopPickerQuery,
            stops = state.filteredPickerStops,
            routes = state.routes,
            originCoord = state.effectiveOriginCoord,
            onQueryChange = viewModel::onStopPickerQueryChanged,
            onUseMyLocation = {
                viewModel.useMyLocationAsOrigin()
                if (!state.locationState.hasPermission) {
                    gpsOriginPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        )
                    )
                }
            },
            onUseBoskaCenter = viewModel::useBoskaAsOrigin,
            onSelectStop = viewModel::selectExactOriginStop,
            onDismiss = viewModel::closeManualOriginSearchSheet,
            showQuickOriginOptions = false,
        )
    }

    if (state.homePlanner.showJourneyResultsSheet) {
        JourneyResultsSheet(
            destinationName = state.homePlanner.destinationDisplayLabel ?: "",
            options = state.homePlanner.journeyOptions,
            onSelectOption = viewModel::selectJourneyOption,
            onDismiss = viewModel::closeJourneyResultsSheet,
            debugModeEnabled = state.debugModeEnabled,
            isLoading = state.homePlanner.isPlanningJourney,
            errorMessage = state.homePlanner.journeySearchError,
            searchDiagnostic = state.homePlanner.journeySearchDiagnostic,
            alternativeStops = state.homePlanner.alternativeStops,
            selectedAlternativeStopId = state.homePlanner.selectedAlternativeStopId,
            onSelectAlternativeStop = viewModel::selectAlternativeBoardingStop,
            routeColors = state.routes.associate { it.code to it.colorHex } +
                state.routes.associate { it.code.trim().uppercase() to it.colorHex },
        )
    }

    if (state.nearbyStopChoices.size > 1) {
        StopDisambiguationSheet(
            stops = state.nearbyStopChoices,
            routes = state.routes,
            onSelectStop = { stop ->
                if (state.homePlanner.isManualStopMapSelectionActive) {
                    viewModel.selectExactOriginStop(stop)
                } else {
                    viewModel.selectStop(stop)
                }
            },
            onDismiss = viewModel::dismissNearbyStopChoices,
        )
    }

    state.selectedStop?.let { stop ->
        StopArrivalsSheet(
            stop = stop,
            routes = state.routes,
            lineGroups = state.stopLineGroups,
            sortMode = state.arrivalSortMode,
            onSortModeChange = viewModel::setArrivalSortMode,
            onLineClick = { line -> viewModel.showTemporaryRoutePreview(line, "stop_arrivals") },
            onBusClick = { busArrival, targetStop ->
                viewModel.dismissRoutePreview("stop_arrivals")
                viewModel.startTrackingBusAtStop(busArrival.vehicle, targetStop)
            },
            onDismiss = {
                viewModel.dismissRoutePreview("stop_arrivals")
                viewModel.selectStop(null)
            },
            canAlightEarly = state.homePlanner.activeJourney?.canAlightEarlyAt(stop.id) == true,
            onEarlyAlight = viewModel::selectEarlyAlightingStop,
        )
    }

    if (state.showFilterSheet) {
        LineFilterSheet(
            routes = state.routes,
            lineDisplayMode = state.lineDisplayMode,
            selectedLines = state.selectedLines,
            showRouteLines = state.showRouteLines,
            showStops = state.showStops,
            showBuses = state.showBuses,
            liveCountByLine = state.liveCountByLine,
            staleCountByLine = state.staleCountByLine,
            searchQuery = state.searchQuery,
            onSearchQueryChange = viewModel::onSearchQueryChanged,
            onLineDisplayModeChange = viewModel::setLineDisplayMode,
            onToggleRouteLines = viewModel::setShowRouteLines,
            onToggleStops = viewModel::setShowStops,
            onToggleBuses = viewModel::setShowBuses,
            onToggleLine = viewModel::toggleLineSelection,
            onClearAll = viewModel::clearLineFilter,
            onDismiss = viewModel::closeFilterSheet,
            onConfirm = viewModel::applyLineFilter,
        )
    }

    if (state.showDataInfoSheet) {
        DataInfoSheet(
            appThemeMode = state.appThemeMode,
            onAppThemeModeChange = viewModel::setAppThemeMode,
            dataSourceMode = state.dataSourceMode,
            mapTileStyle = state.mapTileStyle,
            onDataSourceChange = viewModel::setDataSourceMode,
            onMapTileStyleChange = viewModel::setMapTileStyle,
            onDismiss = viewModel::closeDataInfoSheet,
        )
    }

    if (state.debugModeEnabled && state.showDiagnosticsSheet) {
        DiagnosticsSheet(
            dataSourceMode = state.dataSourceMode,
            lineDiagnostics = state.lineDiagnostics,
            route13BGap = state.route13BGap,
            show13BGapOverlay = state.show13BGapOverlay,
            vehicleDiagnostics = state.vehicleDiagnostics,
            scenarios = state.fieldTestScenarios,
            onToggle13BGapOverlay = viewModel::toggle13BGapOverlay,
            onFocus13BGap = viewModel::focusOn13BGap,
            onFocusVehicle = viewModel::focusOnVehicle,
            onRunScenario = viewModel::runFieldTestScenario,
            onDismiss = viewModel::closeDiagnosticsSheet,
        )
    }

    if (showScheduleSheet) {
        TerminalScheduleSheet(
            scheduleService = viewModel.scheduleService,
            routes = state.routes,
            liveVehicles = state.vehicles,
            staleTrackerIds = state.staleTrackerIds,
            initialLineCode = scheduleInitialLineCode,
            onDismiss = { showScheduleSheet = false },
        )
    }
}
