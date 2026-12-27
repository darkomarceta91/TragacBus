package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.GpsOff
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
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
import com.example.data.model.BusRoute
import com.example.data.model.BusVehicle
import com.example.data.model.DepartureReviewStatus
import com.example.data.model.ScheduleDeparture
import com.example.data.model.ScheduleDocument
import com.example.data.model.ScheduleMappingStatus
import com.example.data.model.ScheduleRegime
import com.example.data.model.ScheduleValidityStatus
import com.example.data.model.ServiceDayType
import com.example.data.model.TerminalGpsMatchStatus
import com.example.data.model.TerminalScheduleSummary
import com.example.data.model.parseHexColor
import com.example.data.model.ScheduleDateTime
import com.example.service.ScheduleService
import com.example.ui.theme.BlBusThemeTokens

/**
 * Compact map overlay button to open the official terminal timetable sheet.
 */
@Composable
fun RedVoznjeButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceGlass,
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.9f)),
        shadowElevation = if (colors.isDark) 6.dp else 4.dp,
        modifier = modifier
            .heightIn(min = 48.dp)
            .minimumInteractiveComponentSize()
            .testTag("open_schedule_button"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Schedule,
                contentDescription = stringResource(R.string.cd_open_schedule),
                tint = colors.accent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.schedule_button_label),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Versioned official timetable sheet showing terminal departures strictly separated from live GPS.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScheduleSheet(
    scheduleService: ScheduleService,
    routes: List<BusRoute>,
    liveVehicles: List<BusVehicle>,
    staleTrackerIds: Set<String>,
    initialLineCode: String? = null,
    onDismiss: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sortedRoutes = remember(routes) {
        routes.sortedWith(compareBy({ it.code.filter(Char::isDigit).toIntOrNull() ?: 999 }, { it.code }))
    }
    var selectedLineCode by remember(initialLineCode, sortedRoutes) {
        mutableStateOf(
            initialLineCode?.takeIf { code -> sortedRoutes.any { it.code.equals(code, ignoreCase = true) } }
                ?: sortedRoutes.firstOrNull { it.code == "13" }?.code
                ?: sortedRoutes.firstOrNull()?.code
                ?: "13"
        )
    }
    var dayOverride by remember { mutableStateOf<ServiceDayType?>(null) }
    var regimeOverride by remember { mutableStateOf<ScheduleRegime?>(null) }
    var showUnmapped by remember { mutableStateOf(false) }

    val now = remember(liveVehicles, selectedLineCode, dayOverride, regimeOverride) {
        ScheduleDateTime.now(ScheduleService.BANJA_LUKA_TIME_ZONE)
    }
    val allDocs = remember(now.date) { scheduleService.getDocumentsSorted(now.date) }
    val doc = remember(now.date) { scheduleService.getActiveDocument(now.date) }
    val versionConflicts = remember(allDocs) { scheduleService.detectVersionConflicts(allDocs) }
    val docHasReduced = remember(doc) { scheduleService.hasReducedRegime(doc) }
    val effectiveRegime = if (docHasReduced) {
        scheduleService.resolveRegime(now.date, doc, regimeOverride)
    } else {
        ScheduleRegime.REGULAR
    }
    val validityStatus = remember(doc, now.date) {
        doc?.let { scheduleService.getValidityStatus(it, now.date) } ?: ScheduleValidityStatus.UNVERIFIED
    }
    val summaries = remember(doc, selectedLineCode, dayOverride, regimeOverride, liveVehicles, staleTrackerIds) {
        scheduleService.getTerminalSummariesForAppLine(
            appLineId = selectedLineCode,
            now = now,
            dayTypeOverride = dayOverride,
            liveVehicles = liveVehicles,
            staleTrackerIds = staleTrackerIds,
            doc = doc,
            regime = regimeOverride,
        )
    }
    val unmappedLines = remember(doc) { scheduleService.getUnmappedLines(doc) }
    val selectedRoute = sortedRoutes.firstOrNull { it.code.equals(selectedLineCode, ignoreCase = true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .testTag("terminal_schedule_sheet"),
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 18.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.schedule_sheet_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(R.string.schedule_sheet_subtitle),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("schedule_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = colors.textSecondary,
                    )
                }
            }

            HorizontalDivider(color = colors.divider)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 580.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                // Validity banner
                item(key = "validity_banner") {
                    ValidityBanner(
                        status = validityStatus,
                        validFrom = doc?.validity?.validFrom.orEmpty(),
                        validUntil = doc?.validity?.validUntil.orEmpty(),
                        sourceDoc = doc?.validity?.sourceDocument ?: "?",
                        lastCheckedAt = doc?.validity?.lastCheckedAt,
                        conflictCount = versionConflicts.size,
                        holidayUnconfirmed = doc?.hasHolidayCalendar == false,
                    )
                }

                // Active schedule is exclusively 2026; legacy 2025 version picker removed.

                // Line selector row (all 24 catalog lines)
                item(key = "line_selector") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        sortedRoutes.forEach { route ->
                            val selected = route.code.equals(selectedLineCode, ignoreCase = true)
                            val lineColor = parseHexColor(route.colorHex)
                            Surface(
                                onClick = { selectedLineCode = route.code },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) lineColor else colors.surfaceElevated,
                                border = BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) lineColor else colors.border,
                                ),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .minimumInteractiveComponentSize()
                                    .testTag("schedule_line_chip_${route.code}"),
                            ) {
                                Box(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = route.code,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = if (selected) contrastingTextColorFor(lineColor) else colors.textPrimary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                // Day type selector pills
                item(key = "day_selector") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        DayPill(
                            label = stringResource(R.string.schedule_day_auto),
                            selected = dayOverride == null,
                            onClick = { dayOverride = null },
                            testTag = "schedule_day_auto",
                        )
                        DayPill(
                            label = stringResource(R.string.schedule_day_workday),
                            selected = dayOverride == ServiceDayType.WORKDAY,
                            onClick = { dayOverride = ServiceDayType.WORKDAY },
                            testTag = "schedule_day_workday",
                        )
                        DayPill(
                            label = stringResource(R.string.schedule_day_saturday),
                            selected = dayOverride == ServiceDayType.SATURDAY,
                            onClick = { dayOverride = ServiceDayType.SATURDAY },
                            testTag = "schedule_day_saturday",
                        )
                        DayPill(
                            label = stringResource(R.string.schedule_day_sunday),
                            selected = dayOverride == ServiceDayType.SUNDAY_HOLIDAY,
                            onClick = { dayOverride = ServiceDayType.SUNDAY_HOLIDAY },
                            testTag = "schedule_day_sunday",
                        )
                    }
                }

                // Regular / Reduced (school break) regime toggle when supported by selected version
                if (docHasReduced) {
                    item(key = "regime_selector") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                DayPill(
                                    label = stringResource(R.string.schedule_regime_regular),
                                    selected = effectiveRegime == ScheduleRegime.REGULAR,
                                    onClick = { regimeOverride = ScheduleRegime.REGULAR },
                                    testTag = "schedule_regime_regular",
                                )
                                DayPill(
                                    label = stringResource(R.string.schedule_regime_reduced),
                                    selected = effectiveRegime == ScheduleRegime.REDUCED,
                                    onClick = { regimeOverride = ScheduleRegime.REDUCED },
                                    testTag = "schedule_regime_reduced",
                                )
                            }
                            if (doc?.hasSchoolBreakCalendar == false) {
                                Text(
                                    text = stringResource(R.string.schedule_school_break_unconfirmed),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.warning,
                                    modifier = Modifier
                                        .padding(horizontal = 2.dp)
                                        .testTag("schedule_regime_unconfirmed_note"),
                                )
                            }
                        }
                    }
                }

                // Selected route title + missing/review info
                if (selectedRoute != null) {
                    item(key = "selected_route_header") {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "${selectedRoute.code} · ${selectedRoute.name}",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val firstLine = summaries.firstOrNull()?.scheduleLine
                            val lineSourceDoc = firstLine?.sourceDocument
                            if (!lineSourceDoc.isNullOrBlank()) {
                                Text(
                                    text = stringResource(R.string.schedule_line_source, lineSourceDoc),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (firstLine?.mappingStatus == ScheduleMappingStatus.NEEDS_REVIEW) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.warningBg,
                                    border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.5f)),
                                ) {
                                    Text(
                                        text = stringResource(R.string.schedule_mapping_review_badge),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.warning,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (summaries.isEmpty()) {
                    item(key = "no_schedule_for_line") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = colors.surfaceElevated,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("schedule_missing_line_card"),
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Info,
                                    contentDescription = null,
                                    tint = colors.warning,
                                    modifier = Modifier.size(20.dp),
                                )
                                Text(
                                    text = stringResource(R.string.schedule_missing_line_active, selectedLineCode),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }
                } else {
                    items(summaries, key = { it.direction.directionId }) { summary ->
                        TerminalDirectionCard(summary = summary)
                    }
                }

                // Explicit separation disclaimer
                item(key = "disclaimer") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.bgSecondary,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Info,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = TerminalScheduleSummary.SCHEDULE_DISCLAIMER,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }

                // Collapsible list of UNMAPPED suburban lines
                if (unmappedLines.isNotEmpty()) {
                    item(key = "unmapped_section") {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = colors.surfaceElevated,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("schedule_unmapped_section"),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable { showUnmapped = !showUnmapped }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.schedule_unmapped_section, unmappedLines.size),
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.textPrimary,
                                        )
                                        Text(
                                            text = stringResource(R.string.schedule_unmapped_note),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textSecondary,
                                        )
                                    }
                                    Icon(
                                        imageVector = if (showUnmapped) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                    )
                                }
                                if (showUnmapped) {
                                    HorizontalDivider(color = colors.divider)
                                    Column(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        unmappedLines.forEach { ul ->
                                            Text(
                                                text = "• [${ul.pdfSection}] ${ul.displayName} (UNMAPPED)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.textSecondary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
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
}

@Composable
private fun ValidityBanner(
    status: ScheduleValidityStatus,
    validFrom: String,
    validUntil: String,
    sourceDoc: String,
    lastCheckedAt: String?,
    conflictCount: Int,
    holidayUnconfirmed: Boolean,
) {
    val colors = BlBusThemeTokens.colors
    val isWarningIcon = status == ScheduleValidityStatus.NEEDS_REVIEW || conflictCount > 0
    val bg = when (status) {
        ScheduleValidityStatus.VALID -> colors.liveBg
        ScheduleValidityStatus.NEEDS_REVIEW -> colors.warningBg
        ScheduleValidityStatus.EXPIRED, ScheduleValidityStatus.UNVERIFIED -> colors.accentSoft
    }
    val fg = when (status) {
        ScheduleValidityStatus.VALID -> colors.live
        ScheduleValidityStatus.NEEDS_REVIEW -> colors.warning
        ScheduleValidityStatus.EXPIRED, ScheduleValidityStatus.UNVERIFIED -> colors.accent
    }
    val badgeText = when (status) {
        ScheduleValidityStatus.VALID -> stringResource(R.string.schedule_validity_valid, validFrom, validUntil)
        ScheduleValidityStatus.NEEDS_REVIEW -> stringResource(R.string.schedule_validity_review)
        ScheduleValidityStatus.EXPIRED, ScheduleValidityStatus.UNVERIFIED -> stringResource(R.string.schedule_validity_active_2026)
    }
    val periodLabel = if (validFrom.isNotBlank() && validUntil.isNotBlank()) {
        " ($validFrom – $validUntil)"
    } else {
        ""
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = bg,
        border = BorderStroke(1.dp, fg.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("schedule_validity_banner"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = if (isWarningIcon) Icons.Outlined.WarningAmber else Icons.Outlined.Schedule,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text = "Izvor: $sourceDoc$periodLabel",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (status == ScheduleValidityStatus.UNVERIFIED || status == ScheduleValidityStatus.EXPIRED) {
                Text(
                    text = stringResource(R.string.schedule_validity_active_2026_detail),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
            }
            if (!lastCheckedAt.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.schedule_last_checked, lastCheckedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
            }
            if (conflictCount > 0) {
                Text(
                    text = stringResource(R.string.schedule_conflict_warning, conflictCount),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = colors.error,
                )
            }
            if (holidayUnconfirmed) {
                Text(
                    text = stringResource(R.string.schedule_holiday_unconfirmed),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun DayPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) colors.accentSoft else colors.surfaceElevated,
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                ),
                color = if (selected) colors.accent else colors.textSecondary,
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TerminalDirectionCard(summary: TerminalScheduleSummary) {
    val colors = BlBusThemeTokens.colors
    var expanded by remember(summary.direction.directionId, summary.effectiveDayType) {
        mutableStateOf(false)
    }

    val gpsBg = when (summary.gpsStatus) {
        TerminalGpsMatchStatus.GPS_CONFIRMED -> colors.liveBg
        TerminalGpsMatchStatus.GPS_UNLINKED_VEHICLES,
        TerminalGpsMatchStatus.GPS_STALE_ONLY -> colors.warningBg
        TerminalGpsMatchStatus.GPS_UNCONFIRMED_NO_BUS -> colors.bgSecondary
    }
    val gpsFg = when (summary.gpsStatus) {
        TerminalGpsMatchStatus.GPS_CONFIRMED -> colors.live
        TerminalGpsMatchStatus.GPS_UNLINKED_VEHICLES,
        TerminalGpsMatchStatus.GPS_STALE_ONLY -> colors.warning
        TerminalGpsMatchStatus.GPS_UNCONFIRMED_NO_BUS -> colors.textSecondary
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("schedule_direction_card_${summary.direction.directionId}"),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = summary.direction.directionName,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val regimeText = if (summary.hasReducedRegime) {
                    " · ${regimeLabel(summary.regime)}"
                } else ""
                Text(
                    text = "Okretište: ${summary.direction.originTerminalName} · ${dayTypeLabel(summary.effectiveDayType)}$regimeText",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (!summary.operatesOnDay) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.errorBg,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = summary.nonOperatingReason ?: "Ne saobraća na odabrani dan.",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.error,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val lastCodeLabel = summary.lastPlannedDeparture?.departure?.specialCode?.let { code ->
                        val explained = summary.resolvedCodeExplanations[code]
                        if (explained != null) "$code · $explained" else "oznaka: $code"
                    }
                    val nextCodeLabel = summary.nextPlannedDeparture?.departure?.specialCode?.let { code ->
                        val explained = summary.resolvedCodeExplanations[code]
                        if (explained != null) "$code · $explained" else "oznaka: $code"
                    }
                    val lastTime = summary.lastPlannedDeparture?.departure?.formattedTime
                    val lastIsConfirmed = summary.isLiveGpsConfirmed
                    val lastLabel = if (lastIsConfirmed) {
                        stringResource(R.string.schedule_last_departure_confirmed)
                    } else {
                        stringResource(R.string.schedule_last_departure_planned)
                    }
                    val lastSub = buildList {
                        if (lastTime != null) {
                            add(
                                ScheduleService.formatScheduleStatusLabel(
                                    time = lastTime,
                                    terminalName = summary.direction.originTerminalName,
                                    isUpcoming = false,
                                    isGpsConfirmed = lastIsConfirmed,
                                )
                            )
                        }
                        if (lastCodeLabel != null) add(lastCodeLabel)
                    }.joinToString(" · ").takeIf { it.isNotBlank() }

                    val nextTime = summary.nextPlannedDeparture?.departure?.formattedTime
                    val nextSub = buildList {
                        if (nextTime != null) {
                            add(
                                ScheduleService.formatScheduleStatusLabel(
                                    time = nextTime,
                                    terminalName = summary.direction.originTerminalName,
                                    isUpcoming = true,
                                    isGpsConfirmed = false,
                                )
                            )
                        }
                        summary.minutesUntilNext?.takeIf { it >= 0 }?.let {
                            add(stringResource(R.string.schedule_in_minutes, it.toInt()))
                        }
                        if (nextCodeLabel != null) add(nextCodeLabel)
                    }.joinToString(" · ").takeIf { it.isNotBlank() }

                    DepartureMetricBox(
                        label = lastLabel,
                        value = lastTime ?: "—",
                        sub = lastSub,
                        modifier = Modifier.weight(1f),
                    )
                    DepartureMetricBox(
                        label = stringResource(R.string.schedule_next_departure),
                        value = nextTime ?: "—",
                        sub = nextSub,
                        highlight = true,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // GPS confirmation status (strictly separated from schedule)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = gpsBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("schedule_gps_status_${summary.direction.directionId}"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (summary.isLiveGpsConfirmed) Icons.Outlined.GpsFixed else Icons.Outlined.GpsOff,
                        contentDescription = null,
                        tint = gpsFg,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = summary.gpsStatusMessage,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = gpsFg,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Line / variant / anomaly notes
            if (summary.notes.isNotEmpty() || summary.needsReviewCount > 0) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (summary.needsReviewCount > 0) {
                        Text(
                            text = "⚠ ${summary.needsReviewCount} polazak(a) označeno kao NEEDS_REVIEW (izvorna vrijednost sačuvana).",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.warning,
                        )
                    }
                    summary.notes.forEach { note ->
                        Text(
                            text = "• $note",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            // Confirmed special code legend for this direction/day
            if (summary.resolvedCodeExplanations.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.bgSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("schedule_code_legend_${summary.direction.directionId}"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.schedule_code_legend_title),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary,
                        )
                        summary.resolvedCodeExplanations.forEach { (code, explanation) ->
                            Text(
                                text = "$code = $explanation",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }

            // Expandable full departure list
            if (summary.departuresForDay.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (expanded) {
                            stringResource(R.string.schedule_hide_departures)
                        } else {
                            stringResource(R.string.schedule_show_all_departures, summary.departuresForDay.size)
                        },
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.accent,
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = colors.accent,
                    )
                }
                if (expanded) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        summary.departuresForDay.forEach { dep ->
                            DepartureChip(
                                dep = dep,
                                codeExplanation = dep.specialCode?.let { summary.resolvedCodeExplanations[it] },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DepartureMetricBox(
    label: String,
    value: String,
    sub: String?,
    highlight: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (highlight) colors.accentSoft else colors.surface,
        border = BorderStroke(1.dp, if (highlight) colors.accent.copy(alpha = 0.4f) else colors.border),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = if (highlight) colors.accent else colors.textPrimary,
                maxLines = 1,
            )
            if (!sub.isNullOrBlank()) {
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DepartureChip(
    dep: ScheduleDeparture,
    codeExplanation: String? = null,
) {
    val colors = BlBusThemeTokens.colors
    val isReview = dep.reviewStatus == DepartureReviewStatus.NEEDS_REVIEW
    val bg = if (isReview) colors.warningBg else colors.surface
    val border = if (isReview) colors.warning else colors.border
    val textColor = if (isReview) colors.warning else colors.textPrimary
    val label = when {
        isReview -> "${dep.rawTime} !"
        !dep.specialCode.isNullOrBlank() && !codeExplanation.isNullOrBlank() ->
            "${dep.formattedTime} ${dep.specialCode} · $codeExplanation"
        !dep.specialCode.isNullOrBlank() -> "${dep.formattedTime}${dep.specialCode}"
        else -> dep.formattedTime
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (isReview || !dep.specialCode.isNullOrBlank()) FontWeight.Bold else FontWeight.Medium,
            ),
            color = textColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun dayTypeLabel(dayType: ServiceDayType): String = when (dayType) {
    ServiceDayType.WORKDAY -> "Radni dan"
    ServiceDayType.SATURDAY -> "Subota"
    ServiceDayType.SUNDAY_HOLIDAY -> "Nedjelja i praznik"
    ServiceDayType.EVERY_DAY -> "Svaki dan"
}

private fun regimeLabel(regime: ScheduleRegime): String = when (regime) {
    ScheduleRegime.REGULAR -> "Redovni režim*"
    ScheduleRegime.REDUCED -> "Redukovani režim** (raspust)"
}
