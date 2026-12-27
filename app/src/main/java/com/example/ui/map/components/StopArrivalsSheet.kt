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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.EtaSource
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.StopArrivalStatus
import com.example.data.model.StopLineGroup
import com.example.data.model.TrackedBusArrival
import com.example.data.model.parseHexColor
import com.example.ui.theme.BlBusThemeTokens

/**
 * Modern scrollable bottom sheet opened when tapping any physical bus stop on the map.
 * Displays ONLY lines genuinely serving this stop (verified stop↔route association),
 * grouping concrete vehicles separately by [trackerId] with honest ETA and GPS age.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StopArrivalsSheet(
    stop: BusStop,
    routes: List<BusRoute>,
    lineGroups: List<StopLineGroup>,
    sortMode: ArrivalSortMode,
    onSortModeChange: (ArrivalSortMode) -> Unit,
    onLineClick: (String) -> Unit,
    onBusClick: (TrackedBusArrival, BusStop) -> Unit,
    onDismiss: () -> Unit,
    canAlightEarly: Boolean = false,
    onEarlyAlight: ((BusStop) -> Unit)? = null,
) {
    val colors = BlBusThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val routeColors = routes.associate { it.code to it.colorHex }
    val displayLineCodes = if (lineGroups.isNotEmpty()) {
        lineGroups.map { it.lineCode }
    } else {
        stop.lines.distinct()
    }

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
                .padding(bottom = 22.dp)
                .testTag("stop_arrivals_sheet"),
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.LocationOn,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.stop_label_prefix),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = colors.accent,
                    )
                    Text(
                        text = stop.name,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!stop.directionHint.isNullOrBlank()) {
                        Text(
                            text = stop.directionHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("stop_arrivals_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = colors.textSecondary,
                    )
                }
            }

            if (canAlightEarly && onEarlyAlight != null) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    onClick = { onEarlyAlight(stop) },
                    shape = RoundedCornerShape(12.dp),
                    color = colors.accentSoft,
                    border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("early_alight_button"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.LocationOn,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.journey_early_alight_button),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Verified lines serving this physical stop
            Text(
                text = stringResource(R.string.stop_lines_label),
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                displayLineCodes.forEach { code ->
                    val hex = routeColors[code] ?: routeColors[code.trim().uppercase()]
                    Surface(
                        onClick = { onLineClick(code) },
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Transparent,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("stop_line_badge_$code"),
                    ) {
                        LineBadge(
                            lineCode = code,
                            colorHex = hex,
                            size = LineBadgeSize.MEDIUM,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = colors.divider)
            Spacer(modifier = Modifier.height(12.dp))

            // Arrivals header + sort switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.stop_arrivals_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.bgSecondary)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    SortPill(
                        label = stringResource(R.string.stop_sort_by_time),
                        selected = sortMode == ArrivalSortMode.BY_TIME,
                        onClick = { onSortModeChange(ArrivalSortMode.BY_TIME) },
                        testTag = "sort_by_time_button",
                    )
                    SortPill(
                        label = stringResource(R.string.stop_sort_by_line),
                        selected = sortMode == ArrivalSortMode.BY_LINE,
                        onClick = { onSortModeChange(ArrivalSortMode.BY_LINE) },
                        testTag = "sort_by_line_button",
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            if (lineGroups.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.stop_no_arrivals),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    items(lineGroups, key = { it.lineCode }) { group ->
                        StopLineGroupCard(
                            group = group,
                            onLineClick = { onLineClick(group.lineCode) },
                            onBusClick = { bus -> onBusClick(bus, stop) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SortPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) colors.surface else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, colors.border) else null,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) colors.accent else colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StopLineGroupCard(
    group: StopLineGroup,
    onLineClick: () -> Unit,
    onBusClick: (TrackedBusArrival) -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    val lineColor = parseHexColor(group.lineColorHex)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("stop_group_${group.lineCode}"),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // Line Header (clickable to highlight line on map)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onLineClick)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LineBadge(
                    lineCode = group.lineCode,
                    colorHex = group.lineColorHex,
                    size = LineBadgeSize.LARGE,
                    modifier = Modifier.widthIn(min = 48.dp),
                )

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.lineName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!group.directionLabel.isNullOrBlank() && group.directionLabel != group.lineName) {
                        Text(
                            text = stringResource(R.string.direction_prefix, group.directionLabel),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!group.scheduledTime.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Schedule,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = stringResource(R.string.schedule_prefix, group.scheduledTime),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (group.buses.isEmpty()) {
                val isTurnaround = group.arrivalStatus == StopArrivalStatus.NEEDS_TURNAROUND
                val isPlanned = !isTurnaround &&
                    group.arrivalStatus == StopArrivalStatus.PLANNED_DEPARTURE &&
                    !group.plannedDepartureTime.isNullOrBlank()
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = when {
                        isTurnaround -> colors.warningBg
                        isPlanned -> colors.accentSoft
                        else -> colors.bgSecondary
                    },
                    border = when {
                        isTurnaround -> BorderStroke(1.dp, colors.warning.copy(alpha = 0.55f))
                        isPlanned -> BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f))
                        else -> null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("stop_group_status_${group.lineCode}"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StatusBadgePill(
                            text = when {
                                isTurnaround -> stringResource(R.string.stop_status_turnaround)
                                isPlanned -> stringResource(R.string.stop_status_planned)
                                else -> stringResource(R.string.stop_status_unavailable)
                            },
                            bgColor = when {
                                isTurnaround -> colors.warning.copy(alpha = 0.16f)
                                isPlanned -> colors.accent.copy(alpha = 0.14f)
                                else -> colors.border.copy(alpha = 0.45f)
                            },
                            fgColor = when {
                                isTurnaround -> colors.warning
                                isPlanned -> colors.accent
                                else -> colors.textSecondary
                            },
                        )
                        val bodyText = when {
                            isTurnaround && !group.originTerminalName.isNullOrBlank() && !group.plannedDepartureTime.isNullOrBlank() ->
                                stringResource(
                                    R.string.stop_turnaround_terminus_format,
                                    group.originTerminalName,
                                    group.plannedDepartureTime,
                                )
                            isTurnaround && !group.originTerminalName.isNullOrBlank() ->
                                stringResource(
                                    R.string.stop_turnaround_terminus_only,
                                    group.originTerminalName,
                                )
                            isPlanned && !group.originTerminalName.isNullOrBlank() ->
                                stringResource(
                                    R.string.journey_planned_depart_format,
                                    group.plannedDepartureTime,
                                    group.originTerminalName,
                                )
                            isPlanned ->
                                stringResource(R.string.schedule_prefix, group.plannedDepartureTime)
                            else ->
                                group.statusNote ?: stringResource(R.string.stop_no_confirmed_departure)
                        }
                        Text(
                            text = bodyText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = if (isTurnaround || isPlanned) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = when {
                                isTurnaround -> colors.warning
                                isPlanned -> colors.textPrimary
                                else -> colors.unavailable
                            },
                        )
                        if (isTurnaround) {
                            Text(
                                text = group.statusNote ?: stringResource(
                                    R.string.stop_turnaround_honest_note,
                                    group.originTerminalName ?: "",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        } else if (isPlanned) {
                            Text(
                                text = stringResource(R.string.journey_planned_eta_honest),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    group.buses.forEach { bus ->
                        ConcreteBusRow(
                            bus = bus,
                            onClick = { onBusClick(bus) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBadgePill(
    text: String,
    bgColor: Color,
    fgColor: Color,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = fgColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ConcreteBusRow(
    bus: TrackedBusArrival,
    onClick: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    val isStale = bus.trackingStatus == LiveTrackingStatus.STALE_DATA
    val isTurnaround = !isStale && (bus.requiresTurnaround || bus.arrivalStatus == StopArrivalStatus.NEEDS_TURNAROUND)
    val isApproachingLive = !isStale && !isTurnaround &&
        bus.trackingStatus == LiveTrackingStatus.LIVE &&
        bus.source == EtaSource.LIVE_GPS_ESTIMATE &&
        bus.etaMinutes != null

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = colors.surface,
        border = BorderStroke(
            1.dp,
            when {
                isApproachingLive -> colors.live.copy(alpha = 0.7f)
                isTurnaround || isStale -> colors.warning.copy(alpha = 0.6f)
                else -> colors.border.copy(alpha = 0.85f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .testTag("stop_bus_row_${bus.lineCode}_${bus.trackerId}"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isStale || isTurnaround -> colors.warningBg
                            isApproachingLive -> colors.liveBg
                            else -> colors.accentSoft
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.DirectionsBus,
                    contentDescription = null,
                    tint = when {
                        isStale || isTurnaround -> colors.warning
                        isApproachingLive -> colors.live
                        else -> colors.accent
                    },
                    modifier = Modifier.size(16.dp),
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = stringResource(R.string.bus_label_with_id, bus.trackerId),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                when {
                    isApproachingLive -> {
                        val etaMin = bus.etaMinutes ?: 0
                        val isLowSoon = bus.isLowConfidence && etaMin in 1..3
                        val isLowUnreliable = bus.isLowConfidence && etaMin > 3
                        StatusBadgePill(
                            text = stringResource(R.string.stop_status_approaching),
                            bgColor = if (bus.isLowConfidence && etaMin > 0) colors.warningBg else colors.liveBg,
                            fgColor = if (bus.isLowConfidence && etaMin > 0) colors.warning else colors.live,
                        )
                        val etaText = when {
                            etaMin <= 0 -> stringResource(R.string.eta_now)
                            isLowSoon -> stringResource(R.string.eta_soon)
                            isLowUnreliable -> stringResource(R.string.eta_low_confidence)
                            else -> stringResource(R.string.stop_eta_approx_min, etaMin)
                        }
                        Text(
                            text = etaText,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = if (bus.isLowConfidence && etaMin > 0) colors.warning else colors.live,
                        )
                    }
                    isTurnaround -> {
                        val termName = bus.originTerminalName ?: bus.turnaroundStopName
                        StatusBadgePill(
                            text = stringResource(R.string.stop_status_turnaround),
                            bgColor = colors.warningBg,
                            fgColor = colors.warning,
                        )
                        if (!termName.isNullOrBlank()) {
                            val termInfo = if (!bus.plannedDepartureTime.isNullOrBlank()) {
                                stringResource(R.string.stop_turnaround_terminus_format, termName, bus.plannedDepartureTime)
                            } else {
                                stringResource(R.string.stop_turnaround_terminus_only, termName)
                            }
                            Text(
                                text = termInfo,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.textPrimary,
                            )
                            Text(
                                text = stringResource(R.string.stop_turnaround_honest_note, termName),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.journey_eta_unreliable),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.warning,
                            )
                        }
                    }
                    isStale -> {
                        Text(
                            text = stringResource(R.string.stop_line_stale_gps),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.warning,
                        )
                    }
                    else -> {
                        Text(
                            text = stringResource(R.string.stop_no_confirmed_departure),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            when {
                isApproachingLive -> {
                    val etaMin = bus.etaMinutes ?: 0
                    val isLowSoon = bus.isLowConfidence && etaMin in 1..3
                    val isLowUnreliable = bus.isLowConfidence && etaMin > 3
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (bus.isLowConfidence && etaMin > 0) colors.warningBg else colors.liveBg)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = when {
                                etaMin <= 0 -> stringResource(R.string.eta_now)
                                isLowSoon -> stringResource(R.string.eta_soon)
                                isLowUnreliable -> "—"
                                else -> stringResource(R.string.eta_approx_minutes_format, etaMin)
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = if (bus.isLowConfidence && etaMin > 0) colors.warning else colors.live,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                isTurnaround && !bus.plannedDepartureTime.isNullOrBlank() -> {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(colors.accentSoft)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = bus.plannedDepartureTime,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = colors.accent,
                            maxLines = 1,
                        )
                    }
                }
                isStale -> {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(colors.warningBg)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.tracking_status_stale),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = colors.warning,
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
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                    ) {
                        Text(
                            text = "—",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.unavailable,
                        )
                    }
                }
            }

            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .size(18.dp),
            )
        }
    }
}
