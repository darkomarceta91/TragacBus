package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.TransferWithinAStation
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.AlternativeBoardingStop
import com.example.data.model.DirectionConfidence
import com.example.data.model.EtaSource
import com.example.data.model.JourneyCategoryBadge
import com.example.data.model.JourneyOption
import com.example.data.model.WalkingSource
import com.example.data.model.parseHexColor
import com.example.ui.theme.BlBusThemeTokens

/**
 * Bottom sheet displaying ranked direct and multi-line transfer bus journey options.
 * Strictly distinguishes GPS estimate, official schedule, and unavailable arrival data.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JourneyResultsSheet(
    destinationName: String,
    options: List<JourneyOption>,
    onSelectOption: (JourneyOption) -> Unit,
    onDismiss: () -> Unit,
    debugModeEnabled: Boolean = false,
    isLoading: Boolean = false,
    errorMessage: String? = null,
    searchDiagnostic: com.example.service.JourneyPlannerService.JourneySearchDiagnostic? = null,
    alternativeStops: List<AlternativeBoardingStop> = emptyList(),
    selectedAlternativeStopId: String? = null,
    onSelectAlternativeStop: ((AlternativeBoardingStop) -> Unit)? = null,
    routeColors: Map<String, String> = emptyMap(),
) {
    val colors = BlBusThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    var isAltStopsExpanded by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp)
                .testTag("journey_results_sheet"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.journey_results_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                    )
                    Text(
                        text = destinationName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("journey_results_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = colors.textSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${stringResource(R.string.journey_results_subtitle)} · ${stringResource(R.string.journey_walk_approx_note)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (isLoading) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("journey_results_loading"),
                ) {
                    Row(
                        modifier = Modifier.padding(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        CircularProgressIndicator(
                            color = colors.accent,
                            trackColor = colors.accentSoft,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(28.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.journey_searching_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.textPrimary,
                            )
                            Text(
                                text = stringResource(R.string.journey_searching_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            } else if (!errorMessage.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("journey_results_error"),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.journey_search_error_title),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.warning,
                        )
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                        )
                    }
                }
            } else if (options.isEmpty()) {
                val hasGraphPath = searchDiagnostic != null &&
                    searchDiagnostic.graphCandidatesCount > 0 &&
                    !searchDiagnostic.reasonSummary.isNullOrBlank()
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(
                        1.dp,
                        if (hasGraphPath) colors.warning.copy(alpha = 0.55f) else colors.border,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(if (hasGraphPath) "journey_graph_found_no_bus_card" else "journey_empty_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (hasGraphPath) R.string.journey_graph_found_no_bus_title
                                else R.string.journey_no_direct_title
                            ),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = if (hasGraphPath) colors.warning else colors.textPrimary,
                        )
                        Text(
                            text = if (hasGraphPath) {
                                searchDiagnostic!!.reasonSummary!!
                            } else {
                                stringResource(R.string.journey_no_direct_body)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                        )
                    }
                }
                if (alternativeStops.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    AlternativeStopsCollapsibleSection(
                        alternativeStops = alternativeStops,
                        selectedStopId = selectedAlternativeStopId,
                        isExpanded = isAltStopsExpanded,
                        onToggleExpanded = { isAltStopsExpanded = !isAltStopsExpanded },
                        onSelectStop = { alt -> onSelectAlternativeStop?.invoke(alt) },
                        routeColors = routeColors,
                    )
                }
            } else {
                val hasAnyLiveEta = options.any { it.arrival.source != EtaSource.UNAVAILABLE }
                if (!hasAnyLiveEta) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.warningBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                            .testTag("planned_only_banner"),
                    ) {
                        Text(
                            text = stringResource(R.string.debug_planned_only_banner),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.warning,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    itemsIndexed(options, key = { _, opt -> opt.id }) { index, option ->
                        JourneyOptionCard(
                            optionIndex = index + 1,
                            option = option,
                            debugModeEnabled = debugModeEnabled,
                            onClick = { onSelectOption(option) },
                        )
                    }
                    if (alternativeStops.isNotEmpty()) {
                        item(key = "alt_stops_section") {
                            AlternativeStopsCollapsibleSection(
                                alternativeStops = alternativeStops,
                                selectedStopId = selectedAlternativeStopId,
                                isExpanded = isAltStopsExpanded,
                                onToggleExpanded = { isAltStopsExpanded = !isAltStopsExpanded },
                                onSelectStop = { alt -> onSelectAlternativeStop?.invoke(alt) },
                                routeColors = routeColors,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlternativeStopsCollapsibleSection(
    alternativeStops: List<AlternativeBoardingStop>,
    selectedStopId: String?,
    isExpanded: Boolean,
    onToggleExpanded: () -> Unit,
    onSelectStop: (AlternativeBoardingStop) -> Unit,
    routeColors: Map<String, String> = emptyMap(),
) {
    val colors = BlBusThemeTokens.colors
    val altTeal = if (colors.isDark) Color(0xFF2DD4BF) else Color(0xFF0F766E)
    val altTealBg = if (colors.isDark) Color(0x1F2DD4BF) else Color(0x140F766E)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, if (isExpanded) altTeal.copy(alpha = 0.6f) else colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("alt_stops_section"),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onToggleExpanded)
                    .padding(horizontal = 4.dp, vertical = 6.dp)
                    .testTag("alt_stops_toggle_header"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.alt_stops_section_title, alternativeStops.size),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                    )
                    Text(
                        text = stringResource(R.string.alt_stops_section_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = if (isExpanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    tint = colors.textSecondary,
                )
            }
            if (isExpanded) {
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    alternativeStops.forEach { alt ->
                        val isSelected = alt.stop.id == selectedStopId || alt.isSelected
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) altTealBg else colors.surface,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) altTeal else colors.border,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectStop(alt) }
                                .testTag("alt_stop_row_${alt.stop.id}"),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = alt.stop.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.size(6.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.DirectionsWalk,
                                            contentDescription = null,
                                            tint = altTeal,
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Text(
                                            text = "${formatMeters(alt.walkDistanceMeters)} · ~${alt.walkDurationMinutes} min",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = altTeal,
                                        )
                                    }
                                }
                                if (alt.lines.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        alt.lines.distinct().forEach { code ->
                                            LineBadge(
                                                lineCode = code,
                                                colorHex = routeColors[code] ?: routeColors[code.trim().uppercase()],
                                                size = LineBadgeSize.COMPACT,
                                            )
                                        }
                                    }
                                }
                                if (alt.directions.isNotEmpty()) {
                                    Text(
                                        text = alt.directions.joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (alt.isPrimary) {
                                        AltBadgeChip(
                                            text = stringResource(R.string.alt_stops_primary_badge),
                                            tint = colors.accent,
                                            bg = colors.accentSoft,
                                        )
                                    } else if (isSelected) {
                                        AltBadgeChip(
                                            text = stringResource(R.string.alt_stops_selected_badge),
                                            tint = altTeal,
                                            bg = altTealBg,
                                        )
                                    }
                                    if (alt.hasLiveBus) {
                                        val liveLabel = alt.nextLiveEtaMinutes?.let {
                                            "${stringResource(R.string.alt_stops_live_badge)} · ~$it min"
                                        } ?: stringResource(R.string.alt_stops_live_badge)
                                        AltBadgeChip(
                                            text = liveLabel,
                                            tint = colors.live,
                                            bg = colors.liveBg,
                                        )
                                    }
                                    if (alt.hasPlanned2026Departure) {
                                        val schedLabel = alt.nextPlannedDepartureTime?.let {
                                            "${stringResource(R.string.alt_stops_schedule_badge)} · $it"
                                        } ?: stringResource(R.string.alt_stops_schedule_badge)
                                        AltBadgeChip(
                                            text = schedLabel,
                                            tint = colors.accent,
                                            bg = colors.accentSoft,
                                        )
                                    }
                                    if (!alt.hasLiveBus && !alt.hasPlanned2026Departure) {
                                        AltBadgeChip(
                                            text = stringResource(R.string.alt_stops_no_bus_badge),
                                            tint = colors.textMuted,
                                            bg = colors.bgSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AltBadgeChip(text: String, tint: Color, bg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = tint,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JourneyOptionCard(
    optionIndex: Int,
    option: JourneyOption,
    debugModeEnabled: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    val walkToText = formatMeters(option.walkToBoarding.distanceMeters)
    val walkFromText = formatMeters(option.walkFromAlighting.distanceMeters)
    val totalWalkText = formatMeters(option.totalWalkDistanceMeters)

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(
            width = if (option.isRecommended) 1.5.dp else 1.dp,
            color = if (option.isRecommended) colors.accent else colors.border,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag("journey_option_card_${option.lineSequenceLabel.replace(" ", "")}"),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Option title + transfer summary
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (option.isMultiLine) {
                        stringResource(R.string.journey_option_title_transfer, optionIndex)
                    } else {
                        stringResource(R.string.journey_option_title_direct, optionIndex)
                    },
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = if (option.isRecommended) colors.accent else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(
                    text = when (option.transferCount) {
                        0 -> stringResource(R.string.journey_direct_badge)
                        1 -> stringResource(R.string.journey_one_transfer_badge)
                        else -> stringResource(R.string.journey_multi_transfer_badge, option.transferCount)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (option.transferCount == 0) colors.live else colors.warning,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Line sequence pills + honest ETA badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    val legList = option.legs
                    if (legList.isNotEmpty()) {
                        legList.forEachIndexed { idx, leg ->
                            LineCodePill(code = leg.lineCode, colorHex = leg.lineColorHex)
                            if (idx < legList.lastIndex) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                                    contentDescription = null,
                                    tint = colors.warning,
                                    modifier = Modifier
                                        .size(14.dp)
                                        .align(Alignment.CenterVertically),
                                )
                            }
                        }
                    } else {
                        LineCodePill(code = option.lineCode, colorHex = option.lineColorHex)
                    }
                }

                // First bus catchable arrival badge
                ArrivalBadgeBlock(option = option)
            }

            // Category badges + total duration (ONLY if honestly computable!) + total walk
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val leastWalkTint = if (colors.isDark) Color(0xFF7CE8C4) else Color(0xFF0F766E)
                val leastWalkBg = if (colors.isDark) Color(0x1F7CE8C4) else Color(0x1A0F766E)
                val fewestTxTint = if (colors.isDark) Color(0xFFC4B5FD) else Color(0xFF6D28D9)
                val fewestTxBg = if (colors.isDark) Color(0x1FC4B5FD) else Color(0x176D28D9)
                option.categoryBadges.forEach { badge ->
                    val (label, tint, bg) = when (badge) {
                        JourneyCategoryBadge.RECOMMENDED ->
                            Triple(stringResource(R.string.journey_recommended_badge), colors.accent, colors.accentSoft)
                        JourneyCategoryBadge.FASTEST ->
                            Triple(stringResource(R.string.journey_fastest_badge), colors.live, colors.liveBg)
                        JourneyCategoryBadge.LEAST_WALKING ->
                            Triple(stringResource(R.string.journey_least_walk_badge), leastWalkTint, leastWalkBg)
                        JourneyCategoryBadge.FEWEST_TRANSFERS ->
                            Triple(stringResource(R.string.journey_fewest_tx_badge), fewestTxTint, fewestTxBg)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(bg)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = tint,
                        )
                    }
                }
                option.totalDurationMinutes?.let { totalMin ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.bgSecondary)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.journey_total_time, totalMin),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.bgSecondary)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.journey_total_walk, totalWalkText),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                    )
                }
            }

            if (option.earliestMissedEtaMinutes != null && option.arrival.source != EtaSource.UNAVAILABLE) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.journey_missed_earlier_next, option.earliestMissedEtaMinutes),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.warning,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val arrival = option.arrival
            if (arrival.requiresTurnaround || arrival.source == EtaSource.OFFICIAL_SCHEDULE) {
                val isTurnaround = arrival.requiresTurnaround
                val depTime = arrival.plannedDepartureTime ?: arrival.scheduledTime
                val termName = arrival.originTerminalName ?: arrival.turnaroundStopName
                val departureLine = when {
                    depTime != null && !termName.isNullOrBlank() ->
                        stringResource(R.string.journey_planned_depart_format, depTime, termName)
                    isTurnaround && !termName.isNullOrBlank() ->
                        stringResource(R.string.stop_turnaround_terminus_only, termName)
                    else -> null
                }
                if (departureLine != null || arrival.etaMinutes == null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isTurnaround) colors.warningBg else colors.accentSoft)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (departureLine != null) {
                            Text(
                                text = departureLine,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isTurnaround) colors.warning else colors.accent,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (arrival.etaMinutes == null) {
                            Text(
                                text = stringResource(R.string.journey_planned_eta_honest),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Detailed leg-by-leg & transfer timeline
            if (option.isMultiLine && option.legs.isNotEmpty()) {
                StopLineRow(
                    dotColor = colors.accent,
                    role = stringResource(R.string.journey_board_label),
                    stopName = option.legs.first().boardingStop.name,
                    walkDetail = stringResource(R.string.journey_distance_info, walkToText),
                )
                option.legs.forEachIndexed { idx, leg ->
                    Spacer(modifier = Modifier.height(5.dp))
                    val metaParts = buildList {
                        leg.directionLabel?.let { add(it) }
                        leg.stopsCount?.let { c -> add(if (c == 1) "1 stanica" else "$c stanica") }
                        leg.rideDurationMinutes?.let { add("~$it min") }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(start = 18.dp),
                    ) {
                        LineBadge(
                            lineCode = leg.lineCode,
                            colorHex = leg.lineColorHex,
                            size = LineBadgeSize.COMPACT,
                        )
                        if (metaParts.isNotEmpty()) {
                            Text(
                                text = metaParts.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (idx < option.transfers.size) {
                        val tx = option.transfers[idx]
                        Spacer(modifier = Modifier.height(5.dp))
                        val txWalkText = formatMeters(tx.walkingLeg.distanceMeters)
                        val txDetail = if (tx.isSamePhysicalStop) {
                            stringResource(R.string.journey_transfer_same_stop, tx.toLineCode)
                        } else {
                            stringResource(R.string.journey_distance_info, txWalkText) +
                                " · ${tx.toStop.name}"
                        }
                        StopLineRow(
                            dotColor = colors.warning,
                            role = stringResource(R.string.journey_transfer_label),
                            stopName = tx.fromStop.name,
                            walkDetail = txDetail,
                        )
                        tx.catchabilityNote?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.labelSmall,
                                color = when (tx.isTimedCatchable) {
                                    true -> colors.live
                                    false -> colors.warning
                                    null -> colors.textMuted
                                },
                                modifier = Modifier.padding(start = 19.dp, top = 2.dp),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(5.dp))
                StopLineRow(
                    dotColor = colors.live,
                    role = stringResource(R.string.journey_alight_label),
                    stopName = option.legs.last().alightingStop.name,
                    walkDetail = stringResource(R.string.journey_distance_to_dest, walkFromText),
                )
            } else {
                // Direct route compact layout
                StopLineRow(
                    dotColor = colors.accent,
                    role = stringResource(R.string.journey_board_label),
                    stopName = option.boardingStop.name,
                    walkDetail = stringResource(R.string.journey_distance_info, walkToText),
                )
                Spacer(modifier = Modifier.height(6.dp))
                StopLineRow(
                    dotColor = colors.live,
                    role = stringResource(R.string.journey_alight_label),
                    stopName = option.alightingStop.name,
                    walkDetail = stringResource(R.string.journey_distance_to_dest, walkFromText),
                )
            }

            // Extra honest metadata row (verified stop count, ride duration, or unverified/incomplete warning)
            if (option.stopsCount != null || option.rideDurationMinutes != null ||
                option.directionConfidence == DirectionConfidence.NEAREST_STOP_UNVERIFIED ||
                option.hasIncompleteDataWarning
            ) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    option.stopsCount?.let { count ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(colors.bgSecondary)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = if (count == 1) {
                                    stringResource(R.string.journey_stops_one)
                                } else {
                                    stringResource(R.string.journey_stops_count, count)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    option.rideDurationMinutes?.let { rideMin ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(colors.bgSecondary)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.journey_ride_duration, rideMin),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                    if (option.directionConfidence == DirectionConfidence.NEAREST_STOP_UNVERIFIED) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(7.dp))
                                .background(colors.warningBg)
                                .padding(horizontal = 7.dp, vertical = 3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = colors.warning,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = stringResource(R.string.journey_direction_unverified),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warning,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (debugModeEnabled) {
                Spacer(modifier = Modifier.height(6.dp))
                val legRelStr = if (option.legs.isNotEmpty()) {
                    option.legs.joinToString(" → ") { "${it.lineCode}:${it.reliability.name}" }
                } else {
                    "${option.lineCode}:${option.reliability.name}"
                }
                val walkSources = buildList {
                    add("start=${option.walkToBoarding.source.name}")
                    option.transfers.forEachIndexed { i, tx -> add("tx$i=${tx.walkingLeg.source.name}") }
                    add("end=${option.walkFromAlighting.source.name}")
                }.joinToString(", ")
                Text(
                    text = "ETA=${option.arrival.source.name} (${option.arrival.etaStatus.name}) · Walk: $walkSources · Etape: $legRelStr",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                )
            }
        }
    }
}

@Composable
private fun LineCodePill(code: String, colorHex: String) {
    LineBadge(
        lineCode = code,
        colorHex = colorHex,
        size = LineBadgeSize.MEDIUM,
        showBusIcon = true,
    )
}

@Composable
private fun ArrivalBadgeBlock(option: JourneyOption) {
    val colors = BlBusThemeTokens.colors
    val arrival = option.arrival
    when {
        arrival.requiresTurnaround -> {
            Column(horizontalAlignment = Alignment.End) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.warningBg)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = arrival.plannedDepartureTime
                            ?: arrival.scheduledTime
                            ?: stringResource(R.string.journey_status_turnaround_badge),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.warning,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.journey_status_turnaround_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.warning,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        arrival.source == EtaSource.LIVE_GPS_ESTIMATE && !arrival.isStale -> {
            Column(horizontalAlignment = Alignment.End) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.liveBg)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if ((arrival.etaMinutes ?: 0) <= 0) {
                            stringResource(R.string.eta_now)
                        } else {
                            stringResource(R.string.eta_minutes_format, arrival.etaMinutes ?: 0)
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.live,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = buildString {
                        option.arrivalClockTime?.let { append("$it · ") }
                        append(stringResource(R.string.journey_status_live_badge))
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.live,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        arrival.source == EtaSource.OFFICIAL_SCHEDULE -> {
            Column(horizontalAlignment = Alignment.End) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.accentSoft)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = arrival.plannedDepartureTime
                            ?: arrival.scheduledTime
                            ?: stringResource(R.string.journey_status_planned_badge),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.journey_status_planned_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        else -> {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(9.dp))
                    .background(colors.bgSecondary)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = option.earliestMissedEtaMinutes?.let {
                        stringResource(R.string.journey_missed_earlier_only, it)
                    } ?: stringResource(R.string.journey_eta_unavailable_short),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (option.earliestMissedEtaMinutes != null) colors.warning else colors.unavailable,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StopLineRow(
    dotColor: Color,
    role: String,
    stopName: String,
    walkDetail: String,
) {
    val colors = BlBusThemeTokens.colors
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(9.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = role.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = dotColor,
                )
                Text(
                    text = stopName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.LocationOn,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier.size(12.dp),
                )
                Text(
                    text = walkDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun formatMeters(meters: Double): String {
    return if (meters < 1000.0) {
        stringResource(R.string.picker_distance_meters, meters.toInt())
    } else {
        stringResource(R.string.picker_distance_km, meters / 1000.0)
    }
}
