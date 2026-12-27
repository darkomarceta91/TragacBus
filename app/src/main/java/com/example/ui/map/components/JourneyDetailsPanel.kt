package com.example.ui.map.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.TransferWithinAStation
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.material3.minimumInteractiveComponentSize
import com.example.R
import com.example.data.model.ActiveWalkingNavState
import com.example.data.model.EtaSource
import com.example.data.model.JourneyOption
import com.example.data.model.JourneyTrackingState
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingNavTarget
import com.example.data.model.WalkingSource
import com.example.data.model.parseHexColor
import com.example.ui.theme.BlBusThemeTokens

/**
 * Floating step-by-step Journey Details panel over the live 3D map.
 * Supports direct and multi-line transfer itineraries, real-time bus tracking,
 * turnaround estimates, honest unavailable ETA messaging, and Valhalla OSM walking navigation.
 */
@Composable
fun JourneyDetailsPanel(
    option: JourneyOption,
    destinationName: String,
    isTracking: Boolean,
    trackingState: JourneyTrackingState? = null,
    walkToStopLeg: WalkingLeg? = null,
    walkToDestLeg: WalkingLeg? = null,
    walkingRouteError: String? = null,
    activeWalkingNav: ActiveWalkingNavState? = null,
    isAutoFollowPaused: Boolean = false,
    onBackToResults: () -> Unit,
    onToggleTracking: () -> Unit,
    onRefocus: (() -> Unit)? = null,
    onStartWalkingNav: ((WalkingNavTarget) -> Unit)? = null,
    onStopWalkingNav: (() -> Unit)? = null,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    debugModeEnabled: Boolean = false,
    selectedBusVehicle: com.example.data.model.BusVehicle? = null,
    isSelectedBusStale: Boolean = false,
    busDistanceToStopMeters: Double? = null,
    userDistanceToStopMeters: Double? = null,
    isCollapsed: Boolean = false,
    showCtaPulse: Boolean = false,
    onToggleCollapsed: (() -> Unit)? = null,
    hasArrivedAtBoardingStop: Boolean = false,
    isUsingAlternativeStop: Boolean = false,
    primaryStopName: String? = null,
    onRevertToPrimaryStop: (() -> Unit)? = null,
) {
    val colors = BlBusThemeTokens.colors
    val walkToStr = formatMeters(walkToStopLeg?.distanceMeters ?: option.walkToBoarding.distanceMeters)
    val walkFromStr = formatMeters(walkToDestLeg?.distanceMeters ?: option.walkFromAlighting.distanceMeters)
    val legs = option.legs

    AnimatedContent(
        targetState = isCollapsed,
        transitionSpec = {
            fadeIn(tween(220)) togetherWith fadeOut(tween(180))
        },
        modifier = modifier.fillMaxWidth(),
        label = "journey_panel_collapse",
    ) { collapsed ->
        if (collapsed) {
            if (activeWalkingNav != null) {
                CompactWalkModeInfoCard(
                    option = option,
                    destinationName = destinationName,
                    activeWalkingNav = activeWalkingNav,
                    walkToDestLeg = walkToDestLeg,
                    selectedBusVehicle = selectedBusVehicle,
                    isSelectedBusStale = isSelectedBusStale,
                    onOpenFullDetails = { onToggleCollapsed?.invoke() },
                    onStopWalking = { onStopWalkingNav?.invoke() },
                    onClose = onClose,
                )
            } else {
                CollapsedJourneyTab(
                    option = option,
                    activeWalkingNav = activeWalkingNav,
                    selectedBusVehicle = selectedBusVehicle,
                    isSelectedBusStale = isSelectedBusStale,
                    showCtaPulse = showCtaPulse,
                    onExpand = { onToggleCollapsed?.invoke() },
                    onClose = onClose,
                )
            }
            return@AnimatedContent
        }

        Surface(
            shape = RoundedCornerShape(22.dp),
            color = colors.surfaceGlass,
            border = BorderStroke(
                1.dp,
                when {
                    activeWalkingNav != null -> colors.accent.copy(alpha = 0.75f)
                    isTracking && trackingState?.isApproachingTransfer == true -> colors.warning.copy(alpha = 0.85f)
                    isTracking -> colors.live.copy(alpha = 0.7f)
                    else -> colors.border
                },
            ),
            shadowElevation = if (colors.isDark) 10.dp else 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("journey_details_panel"),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBackToResults,
                        modifier = Modifier.testTag("journey_back_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.journey_back_to_results),
                            tint = colors.textPrimary,
                        )
                    }

                    if (legs.isNotEmpty()) {
                        LineBadgeSequence(
                            legs = legs.map { it.lineCode to it.lineColorHex },
                            size = LineBadgeSize.MEDIUM,
                            arrowColor = colors.warning,
                            useIconArrow = true,
                        )
                    } else {
                        LineBadge(
                            lineCode = option.lineCode,
                            colorHex = option.lineColorHex,
                            size = LineBadgeSize.LARGE,
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (isTracking) {
                                stringResource(R.string.journey_tracking_active)
                            } else {
                                stringResource(R.string.journey_details_title)
                            },
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (isTracking) colors.live else colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = destinationName,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (onToggleCollapsed != null) {
                        IconButton(
                            onClick = onToggleCollapsed,
                            modifier = Modifier.testTag("journey_collapse_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.cd_collapse_journey_panel),
                                tint = colors.textSecondary,
                            )
                        }
                    }

                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("journey_details_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.action_close),
                            tint = colors.textSecondary,
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

            if (isUsingAlternativeStop && !primaryStopName.isNullOrBlank()) {
                val altTeal = if (colors.isDark) Color(0xFF2DD4BF) else Color(0xFF0F766E)
                val altTealBg = if (colors.isDark) Color(0x1F2DD4BF) else Color(0x140F766E)
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = altTealBg,
                    border = BorderStroke(1.dp, altTeal.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("alt_stop_active_banner"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.alt_stops_using_banner, option.boardingStop.name),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = altTeal,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (onRevertToPrimaryStop != null) {
                            OutlinedButton(
                                onClick = onRevertToPrimaryStop,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, altTeal.copy(alpha = 0.7f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("revert_to_primary_stop_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.alt_stops_revert_button, primaryStopName),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = altTeal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            if (hasArrivedAtBoardingStop && activeWalkingNav == null) {
                val reliableEtaMinutes = option.arrival
                    .takeIf {
                        it.source == EtaSource.LIVE_GPS_ESTIMATE &&
                            !it.isStale &&
                            !isSelectedBusStale &&
                            selectedBusVehicle != null
                    }
                    ?.etaMinutes
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.liveBg,
                    border = BorderStroke(1.5.dp, colors.live.copy(alpha = 0.85f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("arrived_at_stop_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = colors.live,
                            modifier = Modifier.size(24.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.walking_arrived_banner_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = colors.live,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (reliableEtaMinutes != null) {
                                    stringResource(R.string.walking_arrived_eta_body, reliableEtaMinutes)
                                } else {
                                    stringResource(R.string.walking_arrived_no_gps_body)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (activeWalkingNav != null) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (activeWalkingNav.isOffRoute) colors.warningBg else colors.accentSoft,
                    border = BorderStroke(
                        1.dp,
                        if (activeWalkingNav.isOffRoute) colors.warning.copy(alpha = 0.7f) else colors.accent.copy(alpha = 0.6f),
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("active_walking_nav_card"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DirectionsWalk,
                            contentDescription = null,
                            tint = if (activeWalkingNav.isOffRoute) colors.warning else colors.accent,
                            modifier = Modifier.size(22.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            val title = when {
                                activeWalkingNav.isRerouting -> stringResource(R.string.walking_nav_rerouting)
                                activeWalkingNav.isOffRoute -> stringResource(R.string.walking_nav_off_route)
                                activeWalkingNav.hasArrived && activeWalkingNav.target == WalkingNavTarget.TO_BOARDING_STOP ->
                                    stringResource(R.string.walking_nav_arrived_stop)
                                activeWalkingNav.hasArrived ->
                                    stringResource(R.string.walking_nav_arrived_dest)
                                else -> activeWalkingNav.currentManeuver?.instruction
                                    ?: stringResource(
                                        if (activeWalkingNav.target == WalkingNavTarget.TO_BOARDING_STOP) {
                                            R.string.walking_nav_to_stop_label
                                        } else {
                                            R.string.walking_nav_to_dest_label
                                        },
                                        activeWalkingNav.targetLabel,
                                    )
                            }
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val providerLabel = stringResource(
                                if (activeWalkingNav.routeLeg.source == WalkingSource.VALHALLA_OSM) {
                                    R.string.walking_nav_provider_osm
                                } else {
                                    R.string.walking_nav_provider_local
                                }
                            )
                            Text(
                                text = "${formatMeters(activeWalkingNav.remainingDistanceMeters)} · ~${activeWalkingNav.remainingDurationMinutes} min · $providerLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (onStopWalkingNav != null) {
                            OutlinedButton(
                                onClick = onStopWalkingNav,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("stop_walking_nav_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.walking_nav_stop_button),
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (!walkingRouteError.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.warningBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("walking_route_error_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = colors.warning,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = walkingRouteError,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.warning,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            // Concrete bus status banner (LIVE / TURNAROUND / PLANNED 2026 / STALE / UNAVAILABLE)
            val arrival = option.arrival
            val isTurnaroundStatus = arrival.requiresTurnaround
            val isPlannedScheduleStatus = !isTurnaroundStatus && arrival.source == EtaSource.OFFICIAL_SCHEDULE
            val isConfirmedLiveBus = selectedBusVehicle != null && !isSelectedBusStale && !isTurnaroundStatus
            val bannerBg = when {
                isConfirmedLiveBus -> colors.liveBg
                isTurnaroundStatus -> colors.warningBg
                isPlannedScheduleStatus -> colors.accentSoft
                selectedBusVehicle != null && isSelectedBusStale -> colors.warningBg
                else -> colors.bgSecondary
            }
            val bannerBorder = when {
                isConfirmedLiveBus -> colors.live.copy(alpha = 0.55f)
                isTurnaroundStatus -> colors.warning.copy(alpha = 0.6f)
                isPlannedScheduleStatus -> colors.accent.copy(alpha = 0.5f)
                selectedBusVehicle != null && isSelectedBusStale -> colors.warning.copy(alpha = 0.6f)
                else -> colors.border
            }
            val bannerTint = when {
                isConfirmedLiveBus -> colors.live
                isTurnaroundStatus -> colors.warning
                isPlannedScheduleStatus -> colors.accent
                selectedBusVehicle != null && isSelectedBusStale -> colors.warning
                else -> colors.textSecondary
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = bannerBg,
                border = BorderStroke(1.dp, bannerBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("journey_bus_status_banner"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (isPlannedScheduleStatus) Icons.Outlined.Schedule else Icons.Outlined.DirectionsBus,
                        contentDescription = null,
                        tint = bannerTint,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        val depTime = arrival.plannedDepartureTime ?: arrival.scheduledTime
                        val originTerm = arrival.originTerminalName ?: arrival.turnaroundStopName
                        val primaryText = when {
                            isConfirmedLiveBus && busDistanceToStopMeters != null -> stringResource(
                                R.string.journey_bus_live_status,
                                selectedBusVehicle!!.line,
                                formatMeters(busDistanceToStopMeters),
                            )
                            isConfirmedLiveBus -> stringResource(
                                R.string.journey_bus_located_status,
                                selectedBusVehicle!!.line,
                            )
                            isTurnaroundStatus && depTime != null && !originTerm.isNullOrBlank() ->
                                "${stringResource(R.string.journey_status_turnaround_badge)} · ${stringResource(R.string.journey_planned_depart_format, depTime, originTerm)}"
                            isTurnaroundStatus && !originTerm.isNullOrBlank() ->
                                "${stringResource(R.string.journey_status_turnaround_badge)} · ${stringResource(R.string.stop_turnaround_terminus_only, originTerm)}"
                            isPlannedScheduleStatus && depTime != null && !originTerm.isNullOrBlank() ->
                                "${stringResource(R.string.journey_status_planned_badge)} · ${stringResource(R.string.journey_planned_depart_format, depTime, originTerm)}"
                            isPlannedScheduleStatus && depTime != null ->
                                "${stringResource(R.string.journey_status_planned_badge)} · $depTime"
                            selectedBusVehicle != null && isSelectedBusStale -> stringResource(
                                R.string.journey_bus_stale_status,
                                selectedBusVehicle.line,
                            )
                            else -> stringResource(R.string.journey_bus_unavailable)
                        }
                        Text(
                            text = primaryText,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = bannerTint,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if ((isTurnaroundStatus || isPlannedScheduleStatus) && arrival.etaMinutes == null) {
                            Text(
                                text = stringResource(R.string.journey_planned_eta_honest),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (userDistanceToStopMeters != null) {
                            Text(
                                text = stringResource(
                                    R.string.tracking_user_distance,
                                    formatMeters(userDistanceToStopMeters),
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))

            if (option.isDirectionAmbiguous && option.alternativeBoardingStops.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.warningBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("journey_ambiguous_direction_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = colors.warning,
                            modifier = Modifier.size(16.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.journey_direction_ambiguous_title),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.warning,
                            )
                            Text(
                                text = stringResource(
                                    R.string.journey_direction_ambiguous_alts,
                                    option.alternativeBoardingStops.joinToString(", ") { it.name },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }

            if (option.arrival.requiresTurnaround && !option.arrival.turnaroundStopName.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.warningBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("journey_turnaround_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = colors.warning,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.journey_turnaround_note, option.arrival.turnaroundStopName),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.warning,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (!isTracking) {
                // Visual vertical timeline: Tvoje putovanje (< WALK > → < STOP > → < BUS > → [TRANSFER] → < DESTINATION >)
                Text(
                    text = stringResource(R.string.journey_timeline_title),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.textSecondary,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("journey_vertical_timeline"),
                ) {
                    val walkLeg = walkToStopLeg ?: option.walkToBoarding
                    val walkToMeta = buildString {
                        append(formatMeters(walkLeg.distanceMeters))
                        append(" · ~${walkLeg.durationMinutes} min")
                        if (!walkingRouteError.isNullOrBlank()) {
                            append(" · ")
                            append(stringResource(R.string.journey_timeline_walk_unavailable))
                        }
                    }
                    TimelineStepRow(
                        icon = Icons.Outlined.DirectionsWalk,
                        iconTint = colors.accent,
                        title = stringResource(R.string.journey_timeline_walk_to_stop),
                        meta = walkToMeta,
                        showBottomRail = true,
                        railColor = colors.accent.copy(alpha = 0.45f),
                    )

                    if (legs.isNotEmpty()) {
                        legs.forEachIndexed { idx, leg ->
                            val legWaitMeta = formatWaitMeta(
                                source = leg.arrival.source,
                                etaMinutes = leg.arrival.etaMinutes,
                                clockTime = leg.arrivalClockTime,
                                scheduledTime = leg.arrival.scheduledTime,
                                missedEarlier = if (idx == 0) option.earliestMissedEtaMinutes else leg.earliestMissedEtaMinutes,
                                requiresTurnaround = leg.arrival.requiresTurnaround,
                                originTerminalName = leg.arrival.originTerminalName ?: leg.arrival.turnaroundStopName,
                                plannedDepartureTime = leg.arrival.plannedDepartureTime,
                            )
                            val legStopTint = when {
                                leg.arrival.requiresTurnaround -> colors.warning
                                leg.arrival.source == EtaSource.LIVE_GPS_ESTIMATE && !leg.arrival.isStale -> colors.live
                                leg.arrival.source == EtaSource.OFFICIAL_SCHEDULE -> colors.accent
                                else -> colors.unavailable
                            }
                            TimelineStepRow(
                                icon = Icons.Outlined.LocationOn,
                                iconTint = legStopTint,
                                title = if (idx == 0) {
                                    "${stringResource(R.string.journey_timeline_board_stop)}: ${leg.boardingStop.name}"
                                } else {
                                    "${stringResource(R.string.journey_timeline_transfer)}: ${leg.boardingStop.name}"
                                },
                                meta = legWaitMeta,
                                metaBadge = leg.lineCode to leg.lineColorHex,
                                showTopRail = true,
                                showBottomRail = true,
                                railColor = parseHexColor(leg.lineColorHex).copy(alpha = 0.65f),
                            )
                            val rideMeta = buildList {
                                leg.directionLabel?.takeIf { it.isNotBlank() }?.let { add(it) }
                                leg.stopsCount?.let { count ->
                                    add(if (count == 1) stringResource(R.string.journey_stops_one) else stringResource(R.string.journey_stops_count, count))
                                }
                                leg.rideDurationMinutes?.let { min -> add("~$min min") }
                            }.joinToString(" · ").takeIf { it.isNotEmpty() }
                            TimelineStepRow(
                                icon = Icons.Outlined.DirectionsBus,
                                iconTint = parseHexColor(leg.lineColorHex),
                                title = "${stringResource(R.string.journey_timeline_ride_bus)} → ${leg.alightingStop.name}",
                                titleBadge = leg.lineCode to leg.lineColorHex,
                                meta = rideMeta,
                                showTopRail = true,
                                showBottomRail = true,
                                railColor = parseHexColor(leg.lineColorHex).copy(alpha = 0.65f),
                            )
                            if (idx < option.transfers.size) {
                                val tx = option.transfers[idx]
                                val nextLegColorHex = option.legs.getOrNull(idx + 1)?.lineColorHex
                                val txWalkStr = formatMeters(tx.walkingLeg.distanceMeters)
                                val txMeta = buildString {
                                    if (tx.isSamePhysicalStop) {
                                        append(stringResource(R.string.journey_transfer_same_stop, tx.toLineCode))
                                    } else {
                                        append("$txWalkStr · ~${tx.walkingLeg.durationMinutes} min")
                                    }
                                    tx.catchabilityNote?.let { append(" · $it") }
                                }
                                TimelineStepRow(
                                    icon = Icons.Outlined.TransferWithinAStation,
                                    iconTint = colors.warning,
                                    title = "${stringResource(R.string.journey_transfer_label)}: ${tx.fromStop.name} → ${tx.toStop.name}",
                                    metaBadge = tx.toLineCode to nextLegColorHex,
                                    meta = txMeta,
                                    showTopRail = true,
                                    showBottomRail = true,
                                    railColor = colors.warning.copy(alpha = 0.55f),
                                )
                            }
                        }
                    } else {
                        val waitMeta = formatWaitMeta(
                            source = option.arrival.source,
                            etaMinutes = option.arrival.etaMinutes,
                            clockTime = option.arrivalClockTime,
                            scheduledTime = option.arrival.scheduledTime,
                            missedEarlier = option.earliestMissedEtaMinutes,
                            requiresTurnaround = option.arrival.requiresTurnaround,
                            originTerminalName = option.arrival.originTerminalName ?: option.arrival.turnaroundStopName,
                            plannedDepartureTime = option.arrival.plannedDepartureTime,
                        )
                        val stopTint = when {
                            option.arrival.requiresTurnaround -> colors.warning
                            option.arrival.source == EtaSource.LIVE_GPS_ESTIMATE && !option.arrival.isStale -> colors.live
                            option.arrival.source == EtaSource.OFFICIAL_SCHEDULE -> colors.accent
                            else -> colors.unavailable
                        }
                        TimelineStepRow(
                            icon = Icons.Outlined.LocationOn,
                            iconTint = stopTint,
                            title = "${stringResource(R.string.journey_timeline_board_stop)}: ${option.boardingStop.name}",
                            meta = waitMeta,
                            metaBadge = option.lineCode to option.lineColorHex,
                            showTopRail = true,
                            showBottomRail = true,
                            railColor = parseHexColor(option.lineColorHex).copy(alpha = 0.65f),
                        )
                        val rideMeta = buildList {
                            option.directionLabel?.takeIf { it.isNotBlank() }?.let { add(it) }
                            option.stopsCount?.let { count ->
                                add(if (count == 1) stringResource(R.string.journey_stops_one) else stringResource(R.string.journey_stops_count, count))
                            }
                            option.rideDurationMinutes?.let { min -> add("~$min min") }
                        }.joinToString(" · ").takeIf { it.isNotEmpty() }
                        TimelineStepRow(
                            icon = Icons.Outlined.DirectionsBus,
                            iconTint = parseHexColor(option.lineColorHex),
                            title = "${stringResource(R.string.journey_timeline_ride_bus)} → ${option.alightingStop.name}",
                            titleBadge = option.lineCode to option.lineColorHex,
                            meta = rideMeta,
                            showTopRail = true,
                            showBottomRail = true,
                            railColor = parseHexColor(option.lineColorHex).copy(alpha = 0.65f),
                        )
                    }

                    val walkFromMeta = buildString {
                        append(stringResource(R.string.journey_distance_to_dest, walkFromStr))
                        walkToDestLeg?.let {
                            append(" · ~${it.durationMinutes} min")
                        }
                    }
                    TimelineStepRow(
                        icon = Icons.Outlined.Flag,
                        iconTint = colors.destGreen,
                        title = "${stringResource(R.string.journey_timeline_destination)}: $destinationName",
                        meta = "${option.alightingStop.name} · $walkFromMeta",
                        showTopRail = true,
                        showBottomRail = false,
                        railColor = colors.destGreen.copy(alpha = 0.55f),
                    )
                }
            } else {
                // Compact live tracking view highlighting next stop & transfer point
                val isTransferAlert = trackingState?.isApproachingTransfer == true
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isTransferAlert) colors.warningBg else colors.liveBg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (isTransferAlert) Icons.Outlined.TransferWithinAStation else Icons.Outlined.Navigation,
                            contentDescription = null,
                            tint = if (isTransferAlert) colors.warning else colors.live,
                            modifier = Modifier.size(20.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = trackingState?.statusMessage
                                    ?: "${option.boardingStop.name} → ${option.alightingStop.name}",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val remInfo = buildString {
                                trackingState?.remainingStopsOnLeg?.let {
                                    append(stringResource(R.string.journey_remaining_stops, it))
                                } ?: option.stopsCount?.let {
                                    append(stringResource(R.string.journey_remaining_stops, it))
                                }
                                trackingState?.transferTargetStop?.let { txStop ->
                                    if (isNotEmpty()) append(" · ")
                                    append("${stringResource(R.string.journey_transfer_label)}: ${txStop.name}")
                                }
                            }
                            if (remInfo.isNotEmpty()) {
                                Text(
                                    text = remInfo,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isTransferAlert) colors.warning else colors.live,
                                )
                            }
                        }
                    }
                }
            }

            if (debugModeEnabled) {
                Spacer(modifier = Modifier.height(6.dp))
                val legRel = if (legs.isNotEmpty()) {
                    legs.joinToString(" → ") { "${it.lineCode}:${it.reliability.name}(${it.arrival.etaStatus.name})" }
                } else {
                    "${option.lineCode}:${option.reliability.name}(${option.arrival.etaStatus.name})"
                }
                Text(
                    text = "ETA=${option.arrival.source.name} · Pješke=${option.walkToBoarding.source.name} · $legRel",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Single clear primary action when a journey is selected: "VODI ME DO STANICE".
            if (onStartWalkingNav != null && activeWalkingNav == null) {
                Button(
                    onClick = { onStartWalkingNav(WalkingNavTarget.TO_BOARDING_STOP) },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accentStrong,
                        contentColor = colors.onAccent,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .testTag("walk_to_stop_nav_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DirectionsWalk,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.walking_nav_lead_to_stop),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            }
        }
    }
}

@Composable
private fun CollapsedJourneyTab(
    option: JourneyOption,
    activeWalkingNav: ActiveWalkingNavState?,
    selectedBusVehicle: com.example.data.model.BusVehicle?,
    isSelectedBusStale: Boolean,
    showCtaPulse: Boolean = false,
    onExpand: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    val density = LocalDensity.current
    val firstBoardingName = option.legs.firstOrNull()?.boardingStop?.name ?: option.boardingStop.name
    val (statusLabel, statusTint, statusBg) = when {
        activeWalkingNav != null -> Triple(
            stringResource(R.string.journey_collapsed_nav),
            colors.accent,
            colors.accentSoft,
        )
        option.arrival.requiresTurnaround -> Triple(
            stringResource(R.string.journey_status_turnaround_badge),
            colors.warning,
            colors.warningBg,
        )
        selectedBusVehicle != null && !isSelectedBusStale -> Triple(
            stringResource(R.string.journey_collapsed_live),
            colors.live,
            colors.liveBg,
        )
        option.arrival.source == EtaSource.OFFICIAL_SCHEDULE -> Triple(
            stringResource(R.string.journey_status_planned_badge),
            colors.accent,
            colors.accentSoft,
        )
        isSelectedBusStale -> Triple(
            stringResource(R.string.journey_collapsed_stale),
            colors.warning,
            colors.warningBg,
        )
        else -> Triple(
            stringResource(R.string.journey_collapsed_unavailable),
            colors.unavailable,
            colors.bgSecondary,
        )
    }

    val nextActionText = when {
        activeWalkingNav != null -> stringResource(R.string.journey_collapsed_next_walk, activeWalkingNav.targetLabel)
        option.arrival.requiresTurnaround -> stringResource(R.string.journey_collapsed_next_wait, option.lineCode)
        selectedBusVehicle != null && !isSelectedBusStale -> stringResource(R.string.journey_collapsed_next_ride, option.lineCode)
        else -> stringResource(R.string.journey_collapsed_next_walk, firstBoardingName)
    }
    val metricsText = buildString {
        option.totalDurationMinutes?.let {
            append("~$it min · ")
        }
        append(stringResource(R.string.journey_total_walk, formatMeters(option.totalWalkDistanceMeters)))
    }

    val isPulseActive = showCtaPulse && activeWalkingNav == null
    val progress: Float
    val glowAlpha: Float
    if (isPulseActive) {
        val infinite = rememberInfiniteTransition(label = "collapsed_cta_pulse")
        val animProgress by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 3200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "cta_border_progress",
        )
        val pulseAlpha by infinite.animateFloat(
            initialValue = 0.55f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "cta_glow_alpha",
        )
        progress = animProgress
        glowAlpha = pulseAlpha
    } else {
        progress = 0f
        glowAlpha = 0f
    }

    val glowColorPrimary = colors.accent
    val glowColorSecondary = if (colors.isDark) Color(0xFF38BDF8) else Color(0xFF0EA5E9)
    val baseBorderColor = when {
        activeWalkingNav != null -> colors.accent.copy(alpha = 0.7f)
        selectedBusVehicle != null && !isSelectedBusStale && !option.arrival.requiresTurnaround -> colors.live.copy(alpha = 0.55f)
        option.arrival.requiresTurnaround -> colors.warning.copy(alpha = 0.55f)
        option.arrival.source == EtaSource.OFFICIAL_SCHEDULE -> colors.accent.copy(alpha = 0.45f)
        else -> colors.border
    }

    val borderPath = remember { Path() }
    val segmentPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceGlass,
        border = BorderStroke(1.dp, if (isPulseActive) glowColorPrimary.copy(alpha = 0.30f) else baseBorderColor),
        shadowElevation = if (colors.isDark) 8.dp else 5.dp,
        modifier = Modifier
            .fillMaxWidth()
            .drawWithContent {
                drawContent()
                if (isPulseActive && size.width > 0f && size.height > 0f) {
                    val strokePx = with(density) { 2.5.dp.toPx() }
                    val halfStroke = strokePx / 2f
                    val radiusPx = (with(density) { 18.dp.toPx() } - halfStroke).coerceAtLeast(0f)

                    borderPath.reset()
                    borderPath.addRoundRect(
                        RoundRect(
                            rect = Rect(
                                left = halfStroke,
                                top = halfStroke,
                                right = (size.width - halfStroke).coerceAtLeast(halfStroke),
                                bottom = (size.height - halfStroke).coerceAtLeast(halfStroke),
                            ),
                            cornerRadius = CornerRadius(radiusPx, radiusPx),
                        ),
                    )
                    pathMeasure.setPath(borderPath, forceClosed = true)
                    val totalLength = pathMeasure.length
                    if (totalLength > 0f) {
                        val segmentLength = totalLength * 0.24f
                        val start = (progress * totalLength) % totalLength
                        val end = start + segmentLength

                        segmentPath.reset()
                        if (end <= totalLength) {
                            pathMeasure.getSegment(start, end, segmentPath, startWithMoveTo = true)
                        } else {
                            pathMeasure.getSegment(start, totalLength, segmentPath, startWithMoveTo = true)
                            pathMeasure.getSegment(0f, end - totalLength, segmentPath, startWithMoveTo = true)
                        }

                        drawPath(
                            path = segmentPath,
                            color = glowColorSecondary.copy(alpha = glowAlpha * 0.32f),
                            style = Stroke(width = strokePx * 2.2f, cap = StrokeCap.Round),
                        )
                        drawPath(
                            path = segmentPath,
                            color = glowColorPrimary.copy(alpha = glowAlpha),
                            style = Stroke(width = strokePx, cap = StrokeCap.Round),
                        )
                    }
                }
            }
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onExpand)
            .testTag("journey_collapsed_tab"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val badgeLegs = if (option.legs.isNotEmpty()) {
                option.legs.map { it.lineCode to it.lineColorHex }
            } else {
                listOf(option.lineCode to option.lineColorHex)
            }
            LineBadgeSequence(
                legs = badgeLegs,
                size = LineBadgeSize.SMALL,
                arrowColor = colors.textSecondary,
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = nextActionText,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = metricsText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(statusBg)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = statusTint,
                            maxLines = 1,
                        )
                    }
                }
                if (isPulseActive) {
                    Text(
                        text = stringResource(R.string.journey_collapsed_tap_for_details),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                        maxLines = 1,
                        modifier = Modifier.testTag("journey_collapsed_cta_hint"),
                    )
                }
            }

            IconButton(
                onClick = onExpand,
                modifier = Modifier.testTag("journey_expand_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.cd_expand_journey_panel),
                    tint = colors.accent,
                )
            }

            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("journey_collapsed_close_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.action_close),
                    tint = colors.textSecondary,
                )
            }
        }
    }
}

/**
 * Compact, collapsible edge-docked Walk Mode travel info card shown above the bottom edge
 * while walking to the first boarding stop. Keeps the 3D walking map clear and never overlaps
 * MapControlsStack or the My Location button.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactWalkModeInfoCard(
    option: JourneyOption,
    destinationName: String,
    activeWalkingNav: ActiveWalkingNavState,
    walkToDestLeg: WalkingLeg?,
    selectedBusVehicle: com.example.data.model.BusVehicle?,
    isSelectedBusStale: Boolean,
    onOpenFullDetails: () -> Unit,
    onStopWalking: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    var isExpandedInfo by remember { mutableStateOf(false) }

    val firstLeg = option.legs.firstOrNull()
    val firstBoardingName = firstLeg?.boardingStop?.name ?: option.boardingStop.name
    val firstArrival = firstLeg?.arrival ?: option.arrival
    val firstDirection = firstLeg?.directionLabel ?: option.directionLabel
    val finalAlightName = option.legs.lastOrNull()?.alightingStop?.name ?: option.alightingStop.name
    val finalWalkDist = walkToDestLeg?.distanceMeters ?: option.walkFromAlighting.distanceMeters

    val hasLiveEta = firstArrival.source == EtaSource.LIVE_GPS_ESTIMATE &&
        firstArrival.etaMinutes != null &&
        !firstArrival.isStale &&
        !isSelectedBusStale &&
        !firstArrival.requiresTurnaround &&
        selectedBusVehicle != null
    val plannedTime = firstArrival.plannedDepartureTime ?: firstArrival.scheduledTime

    val badgeLegs = if (option.legs.isNotEmpty()) {
        option.legs.map { it.lineCode to it.lineColorHex }
    } else {
        listOf(option.lineCode to option.lineColorHex)
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceGlass,
        border = BorderStroke(1.2.dp, colors.accent.copy(alpha = 0.65f)),
        shadowElevation = if (colors.isDark) 8.dp else 5.dp,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("journey_collapsed_tab"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Compact primary row: Walk ETA, distance, first boarding stop, toggle, stop/close
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { isExpandedInfo = !isExpandedInfo }
                    .testTag("walk_mode_info_header"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DirectionsWalk,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(
                                R.string.walk_mode_eta_walk_format,
                                activeWalkingNav.remainingDurationMinutes.coerceAtLeast(1),
                            ),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary,
                            maxLines = 1,
                        )
                        Text(
                            text = "· ${formatMeters(activeWalkingNav.remainingDistanceMeters)}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.accent,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = stringResource(R.string.walk_mode_stop_label, firstBoardingName),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                IconButton(
                    onClick = { isExpandedInfo = !isExpandedInfo },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("walk_info_toggle_button"),
                ) {
                    Icon(
                        imageVector = if (isExpandedInfo) Icons.Outlined.KeyboardArrowDown else Icons.Outlined.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.cd_toggle_walk_info),
                        tint = colors.accent,
                    )
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("journey_collapsed_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = colors.textSecondary,
                    )
                }
            }

            // Compact secondary line + LIVE / 2026 status strip (always legible in one glance)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 6.dp),
            ) {
                LineBadgeSequence(
                    legs = badgeLegs,
                    size = LineBadgeSize.COMPACT,
                    arrowColor = colors.warning,
                )
                if (hasLiveEta) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.liveBg)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.walk_mode_live_eta_format, firstArrival.etaMinutes!!),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = colors.live,
                            maxLines = 1,
                        )
                    }
                } else if (plannedTime != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.accentSoft)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.walk_mode_planned_2026_format, plannedTime),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.accent,
                            maxLines = 1,
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.bgSecondary)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.journey_collapsed_unavailable),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.unavailable,
                            maxLines = 1,
                        )
                    }
                }
            }

            // Expandable detail block: direction, transfer, final stop, final walk, destination
            AnimatedVisibility(
                visible = isExpandedInfo,
                enter = expandVertically(tween(180)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(150)) + fadeOut(tween(120)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp, end = 6.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.bgSecondary.copy(alpha = 0.85f))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .testTag("walk_mode_expanded_info"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!firstDirection.isNullOrBlank()) {
                        Text(
                            text = stringResource(R.string.walk_mode_line_direction_format, firstDirection),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    option.transfers.forEach { tx ->
                        val txNextHex = option.legs.firstOrNull { it.lineCode == tx.toLineCode }?.lineColorHex
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.walk_mode_transfer_format, tx.fromStop.name),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = colors.warning,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            LineBadge(
                                lineCode = tx.toLineCode,
                                colorHex = txNextHex,
                                size = LineBadgeSize.COMPACT,
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.walk_mode_alight_format, finalAlightName),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (finalWalkDist > 20.0) {
                        Text(
                            text = stringResource(R.string.walk_mode_final_walk_format, formatMeters(finalWalkDist)),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = stringResource(R.string.walk_mode_dest_format, destinationName),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onStopWalking,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("walk_mode_stop_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.walking_nav_stop_button),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                            )
                        }
                        Button(
                            onClick = onOpenFullDetails,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("walk_mode_full_details_button"),
                        ) {
                            Text(
                                text = stringResource(R.string.walk_mode_details_chip),
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun formatWaitMeta(
    source: EtaSource,
    etaMinutes: Int?,
    clockTime: String?,
    scheduledTime: String?,
    missedEarlier: Int?,
    requiresTurnaround: Boolean = false,
    originTerminalName: String? = null,
    plannedDepartureTime: String? = null,
): String {
    val depTime = plannedDepartureTime ?: scheduledTime
    return when {
        requiresTurnaround -> buildString {
            append(stringResource(R.string.journey_status_turnaround_badge))
            if (depTime != null && !originTerminalName.isNullOrBlank()) {
                append(" · ")
                append(stringResource(R.string.journey_planned_depart_format, depTime, originTerminalName))
            } else if (!originTerminalName.isNullOrBlank()) {
                append(" · ")
                append(stringResource(R.string.stop_turnaround_terminus_only, originTerminalName))
            }
        }
        source == EtaSource.LIVE_GPS_ESTIMATE -> {
            val min = etaMinutes ?: 0
            val lbl = if (min <= 0) stringResource(R.string.eta_now) else stringResource(R.string.eta_minutes_format, min)
            val clock = clockTime?.let { " ($it)" } ?: ""
            val missed = missedEarlier?.let {
                " · " + stringResource(R.string.journey_missed_earlier_next, it)
            } ?: ""
            "$lbl$clock · ${stringResource(R.string.journey_status_live_badge)}$missed"
        }
        source == EtaSource.OFFICIAL_SCHEDULE -> buildString {
            if (depTime != null && !originTerminalName.isNullOrBlank()) {
                append(stringResource(R.string.journey_planned_depart_format, depTime, originTerminalName))
            } else if (depTime != null) {
                append(depTime)
            }
            if (isNotEmpty()) append(" · ")
            append(stringResource(R.string.journey_status_planned_badge))
        }
        else -> {
            missedEarlier?.let {
                stringResource(R.string.journey_missed_earlier_only, it)
            } ?: stringResource(R.string.journey_eta_unreliable)
        }
    }
}

@Composable
private fun TimelineStepRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    meta: String?,
    titleBadge: Pair<String, String?>? = null,
    metaBadge: Pair<String, String?>? = null,
    showTopRail: Boolean = false,
    showBottomRail: Boolean = false,
    railColor: Color = iconTint.copy(alpha = 0.45f),
) {
    val colors = BlBusThemeTokens.colors
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(26.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(6.dp)
                    .background(if (showTopRail) railColor else Color.Transparent),
            )
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(iconTint.copy(alpha = if (colors.isDark) 0.18f else 0.13f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(15.dp),
                )
            }
            if (showBottomRail) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(14.dp)
                        .background(railColor),
                )
            } else {
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(top = 4.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (titleBadge != null) {
                    LineBadge(
                        lineCode = titleBadge.first,
                        colorHex = titleBadge.second,
                        size = LineBadgeSize.COMPACT,
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            if (!meta.isNullOrBlank() || metaBadge != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (metaBadge != null) {
                        LineBadge(
                            lineCode = metaBadge.first,
                            colorHex = metaBadge.second,
                            size = LineBadgeSize.COMPACT,
                        )
                    }
                    if (!meta.isNullOrBlank()) {
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }
        }
    }
}
