package com.example.ui.map.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.AltRoute
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.EditLocationAlt
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.LineDisplayMode
import com.example.data.model.LocationState
import com.example.ui.map.HomePlannerState
import com.example.ui.map.OriginSourceMode
import com.example.ui.map.PlanningStep
import com.example.ui.theme.BlBusThemeTokens

/**
 * 3-step Destination-First Midnight Blue 3D floating Home Planner card:
 * 1. Destination ("Gdje želiš da ideš?") — single large search field only.
 * 2. Origin ("Odakle polaziš?") — two clear cards: real GPS location or manual map/list stop selection.
 * 3. Results — compact trip summary with quick access to all recommended options, Back, and New Trip.
 */
@Composable
fun HomePlannerPanel(
    planner: HomePlannerState,
    locationState: LocationState,
    lineDisplayMode: LineDisplayMode,
    onToggleExpanded: () -> Unit,
    onDestinationClick: () -> Unit,
    onChooseMyLocationOrigin: () -> Unit,
    onChooseManualStopOrigin: () -> Unit,
    onOpenManualOriginSearch: () -> Unit,
    onBackStep: () -> Unit,
    onNewTrip: () -> Unit,
    onReopenResults: () -> Unit,
    onExploreAllLinesClick: () -> Unit,
    onClearClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BlBusThemeTokens.colors
    if (!planner.isExpanded) {
        Surface(
            onClick = onToggleExpanded,
            shape = RoundedCornerShape(18.dp),
            color = colors.surfaceGlass,
            border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.5f)),
            shadowElevation = if (colors.isDark) 8.dp else 5.dp,
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag("home_planner_collapsed_pill"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = stringResource(R.string.cd_expand_home_panel),
                        tint = colors.accent,
                        modifier = Modifier.size(19.dp),
                    )
                }
                Text(
                    text = planner.destinationDisplayLabel
                        ?: stringResource(R.string.flow_dest_question),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Outlined.DirectionsBus,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        return
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = colors.surfaceGlass,
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.9f)),
        shadowElevation = if (colors.isDark) 10.dp else 6.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("home_planner_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            when {
                planner.currentStep == PlanningStep.ORIGIN && planner.isManualStopMapSelectionActive -> {
                    ManualMapSelectionContent(
                        destinationLabel = planner.destinationDisplayLabel,
                        onOpenSearch = onOpenManualOriginSearch,
                        onBack = onBackStep,
                    )
                }

                planner.currentStep == PlanningStep.DESTINATION -> {
                    StepOneDestinationContent(
                        planner = planner,
                        onToggleExpanded = onToggleExpanded,
                        onDestinationClick = onDestinationClick,
                        onExploreAllLinesClick = onExploreAllLinesClick,
                    )
                }

                planner.currentStep == PlanningStep.ORIGIN -> {
                    StepTwoOriginContent(
                        planner = planner,
                        locationState = locationState,
                        onToggleExpanded = onToggleExpanded,
                        onDestinationClick = onDestinationClick,
                        onChooseMyLocationOrigin = onChooseMyLocationOrigin,
                        onChooseManualStopOrigin = onChooseManualStopOrigin,
                        onOpenManualOriginSearch = onOpenManualOriginSearch,
                        onBack = onBackStep,
                    )
                }

                else -> {
                    StepThreeResultsSummaryContent(
                        planner = planner,
                        lineDisplayMode = lineDisplayMode,
                        onToggleExpanded = onToggleExpanded,
                        onDestinationClick = onDestinationClick,
                        onReopenResults = onReopenResults,
                        onBack = onBackStep,
                        onNewTrip = onNewTrip,
                        onClearClick = onClearClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepOneDestinationContent(
    planner: HomePlannerState,
    onToggleExpanded: () -> Unit,
    onDestinationClick: () -> Unit,
    onExploreAllLinesClick: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    StepIndicatorRow(
        activeStep = PlanningStep.DESTINATION,
        trailing = {
            IconButton(
                onClick = onToggleExpanded,
                modifier = Modifier.testTag("home_collapse_panel_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.cd_collapse_home_panel),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(24.dp),
                )
            }
        },
    )

    Spacer(modifier = Modifier.height(6.dp))

    Text(
        text = stringResource(R.string.flow_dest_question),
        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
        color = colors.textPrimary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag("step_one_question_title"),
    )

    Spacer(modifier = Modifier.height(12.dp))

    // Single large clear search field — never asks for origin yet!
    Surface(
        onClick = onDestinationClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.2.dp, colors.accent.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .testTag("home_destination_field"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(colors.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = null,
                    tint = colors.accent,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = planner.destinationDisplayLabel
                    ?: stringResource(R.string.flow_dest_field_placeholder),
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = if (planner.destinationDisplayLabel != null) FontWeight.SemiBold else FontWeight.Normal,
                ),
                color = if (planner.destinationDisplayLabel != null) colors.textPrimary else colors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }

    Spacer(modifier = Modifier.height(10.dp))

    Surface(
        onClick = onExploreAllLinesClick,
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceElevated.copy(alpha = 0.9f),
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("home_explore_lines_button"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.AltRoute,
                contentDescription = null,
                tint = colors.accent,
                modifier = Modifier.size(17.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.home_explore_all_lines),
                style = MaterialTheme.typography.labelLarge,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StepTwoOriginContent(
    planner: HomePlannerState,
    locationState: LocationState,
    onToggleExpanded: () -> Unit,
    onDestinationClick: () -> Unit,
    onChooseMyLocationOrigin: () -> Unit,
    onChooseManualStopOrigin: () -> Unit,
    onOpenManualOriginSearch: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    StepIndicatorRow(
        activeStep = PlanningStep.ORIGIN,
        leading = {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("planner_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.flow_back_button),
                    tint = colors.textPrimary,
                )
            }
        },
        trailing = {
            IconButton(
                onClick = onToggleExpanded,
                modifier = Modifier.testTag("home_collapse_panel_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.cd_collapse_home_panel),
                    tint = colors.textSecondary,
                )
            }
        },
    )

    // Selected destination chip — tap to change destination
    planner.destinationDisplayLabel?.let { destLabel ->
        Surface(
            onClick = onDestinationClick,
            shape = RoundedCornerShape(12.dp),
            color = colors.surfaceElevated.copy(alpha = 0.9f),
            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.85f)),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("selected_destination_chip"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.LocationOn,
                    contentDescription = null,
                    tint = colors.destGreen,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.home_destination_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = destLabel,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.flow_change_dest_button),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.accent,
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
    }

    Text(
        text = stringResource(R.string.flow_origin_question),
        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
        color = colors.textPrimary,
        modifier = Modifier.testTag("step_two_question_title"),
    )

    Spacer(modifier = Modifier.height(10.dp))

    // Option A: Real GPS location (never substitutes Boska center!)
    OriginChoiceCard(
        icon = Icons.Outlined.MyLocation,
        iconTint = colors.accent,
        title = stringResource(R.string.flow_origin_gps_title),
        subtitle = if (planner.gpsOriginPending && locationState.hasPermission) {
            stringResource(R.string.flow_origin_gps_waiting)
        } else {
            stringResource(R.string.flow_origin_gps_subtitle)
        },
        showProgress = planner.gpsOriginPending && locationState.hasPermission,
        onClick = onChooseMyLocationOrigin,
        testTag = "origin_option_my_location",
    )

    Spacer(modifier = Modifier.height(8.dp))

    // Option B: Manual stop selection on MapLibre map or searchable 399-stop list
    OriginChoiceCard(
        icon = Icons.Outlined.EditLocationAlt,
        iconTint = colors.destGreen,
        title = stringResource(R.string.flow_origin_manual_title),
        subtitle = stringResource(R.string.flow_origin_manual_subtitle),
        showProgress = false,
        onClick = onChooseManualStopOrigin,
        testTag = "origin_option_manual_stop",
    )

    AnimatedVisibility(
        visible = planner.gpsOriginError != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        planner.gpsOriginError?.let { errorText ->
            Column(modifier = Modifier.padding(top = 10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.warningBg)
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                        .testTag("gps_origin_error_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = colors.warning,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.warning,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    onClick = onOpenManualOriginSearch,
                    shape = RoundedCornerShape(12.dp),
                    color = colors.accentSoft,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("gps_fallback_manual_stop_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.flow_manual_search_stops_button),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.accent,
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
private fun ManualMapSelectionContent(
    destinationLabel: String?,
    onOpenSearch: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.testTag("planner_back_button"),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = stringResource(R.string.flow_back_button),
                tint = colors.textPrimary,
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.flow_manual_map_banner_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.flow_manual_map_banner_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    destinationLabel?.let {
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "${stringResource(R.string.home_destination_label)}: $it",
            style = MaterialTheme.typography.labelSmall,
            color = colors.destGreen,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp),
        )
    }

    Spacer(modifier = Modifier.height(10.dp))

    Button(
        onClick = onOpenSearch,
        shape = RoundedCornerShape(14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accentStrong,
            contentColor = colors.onAccent,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("manual_search_stops_button"),
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = stringResource(R.string.flow_manual_search_stops_button),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StepThreeResultsSummaryContent(
    planner: HomePlannerState,
    lineDisplayMode: LineDisplayMode,
    onToggleExpanded: () -> Unit,
    onDestinationClick: () -> Unit,
    onReopenResults: () -> Unit,
    onBack: () -> Unit,
    onNewTrip: () -> Unit,
    onClearClick: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    StepIndicatorRow(
        activeStep = PlanningStep.RESULTS,
        leading = {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("planner_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.flow_back_button),
                    tint = colors.textPrimary,
                )
            }
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onClearClick,
                    modifier = Modifier.testTag("home_clear_inputs_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.flow_new_trip_button),
                        tint = colors.textSecondary,
                    )
                }
                IconButton(
                    onClick = onToggleExpanded,
                    modifier = Modifier.testTag("home_collapse_panel_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.cd_collapse_home_panel),
                        tint = colors.textSecondary,
                    )
                }
            }
        },
    )

    val originLabel = when {
        planner.originSourceMode == OriginSourceMode.MANUAL_STOP && planner.originDisplayLabel != null ->
            planner.originDisplayLabel!!
        planner.originSourceMode == OriginSourceMode.MY_LOCATION ->
            stringResource(R.string.flow_origin_label_gps)
        else ->
            stringResource(R.string.home_origin_fallback_boska)
    }

    val destLabel = planner.destinationDisplayLabel ?: ""

    Surface(
        onClick = onDestinationClick,
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceElevated.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.9f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .testTag("trip_summary_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "$originLabel → $destLabel",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            planner.selectedOriginStop?.directionHint?.takeIf { it.isNotBlank() }?.let { hint ->
                Text(
                    text = hint,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val modeText = if (lineDisplayMode == LineDisplayMode.ALL) {
                stringResource(R.string.flow_mode_all_lines)
            } else {
                stringResource(R.string.flow_mode_relevant_lines)
            }
            Text(
                text = modeText,
                style = MaterialTheme.typography.labelSmall,
                color = colors.accent,
            )
        }
    }

    AnimatedVisibility(visible = planner.noDirectRouteMessage) {
        Text(
            text = stringResource(R.string.journey_no_direct_title),
            style = MaterialTheme.typography.bodySmall,
            color = colors.warning,
            modifier = Modifier.padding(top = 8.dp, start = 4.dp),
        )
    }

    Spacer(modifier = Modifier.height(10.dp))

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = onReopenResults,
            enabled = planner.journeyOptions.isNotEmpty() && !planner.isPlanningJourney,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentStrong,
                contentColor = colors.onAccent,
            ),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .testTag("reopen_results_button"),
        ) {
            if (planner.isPlanningJourney) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = colors.onAccent,
                    modifier = Modifier.size(16.dp),
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.DirectionsBus,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.flow_view_options_button),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Surface(
            onClick = onNewTrip,
            shape = RoundedCornerShape(14.dp),
            color = colors.surfaceElevated,
            border = BorderStroke(1.dp, colors.border),
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .heightIn(min = 48.dp)
                .testTag("new_trip_button"),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = stringResource(R.string.flow_new_trip_button),
                    tint = colors.textPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = stringResource(R.string.flow_new_trip_button),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StepIndicatorRow(
    activeStep: PlanningStep,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = BlBusThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(modifier = Modifier.width(2.dp))
            }
            val steps = listOf(
                PlanningStep.DESTINATION to stringResource(R.string.flow_step_destination),
                PlanningStep.ORIGIN to stringResource(R.string.flow_step_origin),
                PlanningStep.RESULTS to stringResource(R.string.flow_step_results),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                steps.forEachIndexed { idx, (step, _) ->
                    val isCurrent = step == activeStep
                    val isDone = step.ordinal < activeStep.ordinal
                    Box(
                        modifier = Modifier
                            .size(width = if (isCurrent) 22.dp else 8.dp, height = 8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isCurrent -> colors.accent
                                    isDone -> colors.destGreen
                                    else -> colors.border
                                }
                            ),
                    )
                    if (idx == activeStep.ordinal) {
                        Text(
                            text = steps[idx].second,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.accent,
                        )
                    }
                }
            }
        }
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
private fun OriginChoiceCard(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    subtitle: String,
    showProgress: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, iconTint.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(iconTint.copy(alpha = if (colors.isDark) 0.16f else 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                if (showProgress) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = iconTint,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
