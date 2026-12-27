package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AltRoute
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.BusRoute
import com.example.data.model.LineDisplayMode
import com.example.data.model.RouteCompleteness
import com.example.data.model.parseHexColor
import com.example.ui.theme.BlBusThemeTokens

/**
 * Single centralized "Linije" button shown on the map instead of a horizontal chip row.
 */
@Composable
fun LinijeButton(
    lineDisplayMode: LineDisplayMode,
    selectedCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BlBusThemeTokens.colors
    val isActive = lineDisplayMode == LineDisplayMode.ALL || selectedCount > 0
    val label = when {
        lineDisplayMode == LineDisplayMode.ALL -> stringResource(R.string.filter_button_all)
        selectedCount > 0 -> stringResource(R.string.filter_button_with_count, selectedCount)
        else -> stringResource(R.string.action_filter_lines)
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (isActive) colors.accentStrong else colors.surfaceGlass,
        border = if (isActive) null else BorderStroke(1.dp, colors.border.copy(alpha = 0.9f)),
        shadowElevation = if (colors.isDark) 6.dp else 4.dp,
        modifier = modifier
            .heightIn(min = 48.dp)
            .minimumInteractiveComponentSize()
            .testTag("open_line_filter_button"),
    ) {
        val contentTint = if (isActive) colors.onAccent else colors.textPrimary
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Tune,
                contentDescription = stringResource(R.string.cd_open_filter),
                tint = if (isActive) colors.onAccent else colors.accent,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = contentTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LineFilterSheet(
    routes: List<BusRoute>,
    lineDisplayMode: LineDisplayMode,
    selectedLines: Set<String>,
    showRouteLines: Boolean,
    showStops: Boolean,
    showBuses: Boolean,
    liveCountByLine: Map<String, Int>,
    staleCountByLine: Map<String, Int>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onLineDisplayModeChange: (LineDisplayMode) -> Unit,
    onToggleRouteLines: (Boolean) -> Unit,
    onToggleStops: (Boolean) -> Unit,
    onToggleBuses: (Boolean) -> Unit,
    onToggleLine: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: ((
        mode: LineDisplayMode,
        selectedLines: Set<String>,
        showRouteLines: Boolean,
        showStops: Boolean,
        showBuses: Boolean,
    ) -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = BlBusThemeTokens.colors

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        contentColor = colors.textPrimary,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            val boundedMaxHeight = (maxHeight * 0.90f).coerceAtLeast(220.dp)
            LineFilterSheetContent(
                routes = routes,
                lineDisplayMode = lineDisplayMode,
                selectedLines = selectedLines,
                showRouteLines = showRouteLines,
                showStops = showStops,
                showBuses = showBuses,
                liveCountByLine = liveCountByLine,
                staleCountByLine = staleCountByLine,
                searchQuery = searchQuery,
                onSearchQueryChange = onSearchQueryChange,
                onLineDisplayModeChange = onLineDisplayModeChange,
                onToggleRouteLines = onToggleRouteLines,
                onToggleStops = onToggleStops,
                onToggleBuses = onToggleBuses,
                onToggleLine = onToggleLine,
                onClearAll = onClearAll,
                onDismiss = onDismiss,
                onConfirm = onConfirm,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = boundedMaxHeight),
            )
        }
    }
}

/**
 * Reusable inner content for LineFilterSheet with:
 * 1) Fixed header (title + optional clear + close)
 * 2) Independently scrollable middle area (mode switcher, layer toggles, search, 24 routes)
 * 3) Fixed bottom footer ("Potvrdi") always pinned inside the viewport
 *
 * Buffers draft state locally when [onConfirm] is provided so changes commit ONLY on "Potvrdi".
 */
@Composable
internal fun LineFilterSheetContent(
    routes: List<BusRoute>,
    lineDisplayMode: LineDisplayMode,
    selectedLines: Set<String>,
    showRouteLines: Boolean,
    showStops: Boolean,
    showBuses: Boolean,
    liveCountByLine: Map<String, Int>,
    staleCountByLine: Map<String, Int>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onLineDisplayModeChange: (LineDisplayMode) -> Unit,
    onToggleRouteLines: (Boolean) -> Unit,
    onToggleStops: (Boolean) -> Unit,
    onToggleBuses: (Boolean) -> Unit,
    onToggleLine: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: ((
        mode: LineDisplayMode,
        selectedLines: Set<String>,
        showRouteLines: Boolean,
        showStops: Boolean,
        showBuses: Boolean,
    ) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = BlBusThemeTokens.colors
    val useDraftBuffer = onConfirm != null

    var draftMode by remember { mutableStateOf(lineDisplayMode) }
    var draftSelectedLines by remember {
        mutableStateOf(selectedLines.map { it.trim().uppercase() }.toSet())
    }
    var draftShowRouteLines by remember { mutableStateOf(showRouteLines) }
    var draftShowStops by remember { mutableStateOf(showStops) }
    var draftShowBuses by remember { mutableStateOf(showBuses) }
    var draftQuery by remember { mutableStateOf(searchQuery) }

    val effectiveMode = if (useDraftBuffer) draftMode else lineDisplayMode
    val effectiveSelected = if (useDraftBuffer) {
        draftSelectedLines
    } else {
        selectedLines.map { it.trim().uppercase() }.toSet()
    }
    val effectiveShowRoutes = if (useDraftBuffer) draftShowRouteLines else showRouteLines
    val effectiveShowStops = if (useDraftBuffer) draftShowStops else showStops
    val effectiveShowBuses = if (useDraftBuffer) draftShowBuses else showBuses
    val effectiveQuery = if (useDraftBuffer) draftQuery else searchQuery

    val displayedRoutes = remember(routes, effectiveQuery, useDraftBuffer) {
        if (!useDraftBuffer) {
            routes
        } else {
            val q = effectiveQuery.trim().lowercase()
            if (q.isEmpty()) routes
            else routes.filter {
                it.code.lowercase().contains(q) || it.name.lowercase().contains(q)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("line_filter_sheet"),
    ) {
        // 1. Fixed header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 6.dp)
                .testTag("line_filter_header"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.filter_sheet_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (effectiveSelected.isNotEmpty() && effectiveMode == LineDisplayMode.SELECTED) {
                TextButton(
                    onClick = {
                        if (useDraftBuffer) {
                            draftSelectedLines = emptySet()
                            draftMode = LineDisplayMode.SELECTED
                        } else {
                            onClearAll()
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("filter_clear_all_button"),
                ) {
                    Text(
                        text = stringResource(R.string.action_clear_all),
                        color = colors.accent,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("filter_close_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.action_close),
                    tint = colors.textSecondary,
                )
            }
        }

        HorizontalDivider(color = colors.divider)

        // 2. Scrollable middle section (mode pills, 3 layer toggles, hint, search, route list)
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .testTag("filter_scrollable_list"),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        ) {
            item(key = "mode_selector") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ModeOptionPill(
                            label = stringResource(R.string.filter_selected_lines),
                            selected = effectiveMode == LineDisplayMode.SELECTED,
                            onClick = {
                                if (useDraftBuffer) {
                                    draftMode = LineDisplayMode.SELECTED
                                } else {
                                    onLineDisplayModeChange(LineDisplayMode.SELECTED)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("mode_selected_lines_button"),
                        )
                        ModeOptionPill(
                            label = stringResource(R.string.filter_all_lines),
                            selected = effectiveMode == LineDisplayMode.ALL,
                            onClick = {
                                if (useDraftBuffer) {
                                    draftMode = LineDisplayMode.ALL
                                    draftSelectedLines = emptySet()
                                } else {
                                    onLineDisplayModeChange(LineDisplayMode.ALL)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("mode_all_lines_button"),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            item(key = "layer_toggles") {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) {
                        LayerToggleRow(
                            icon = Icons.Outlined.AltRoute,
                            label = stringResource(R.string.filter_toggle_routes),
                            checked = effectiveShowRoutes,
                            onCheckedChange = { checked ->
                                if (useDraftBuffer) draftShowRouteLines = checked
                                else onToggleRouteLines(checked)
                            },
                            testTag = "toggle_show_routes",
                        )
                        HorizontalDivider(color = colors.divider)
                        LayerToggleRow(
                            icon = Icons.Outlined.Place,
                            label = stringResource(R.string.filter_toggle_stops),
                            checked = effectiveShowStops,
                            onCheckedChange = { checked ->
                                if (useDraftBuffer) draftShowStops = checked
                                else onToggleStops(checked)
                            },
                            testTag = "toggle_show_stops",
                        )
                        HorizontalDivider(color = colors.divider)
                        LayerToggleRow(
                            icon = Icons.Outlined.DirectionsBus,
                            label = stringResource(R.string.filter_toggle_buses),
                            checked = effectiveShowBuses,
                            onCheckedChange = { checked ->
                                if (useDraftBuffer) draftShowBuses = checked
                                else onToggleBuses(checked)
                            },
                            testTag = "toggle_show_buses",
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (effectiveMode == LineDisplayMode.SELECTED && effectiveSelected.isEmpty()) {
                item(key = "empty_selection_banner") {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = colors.accentSoft,
                        border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.3f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("filter_none_selected_banner"),
                    ) {
                        Text(
                            text = stringResource(R.string.filter_none_selected_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }

            item(key = "search_input") {
                OutlinedTextField(
                    value = effectiveQuery,
                    onValueChange = { q ->
                        if (useDraftBuffer) draftQuery = q
                        else onSearchQueryChange(q)
                    },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.filter_search_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingIcon = {
                        if (effectiveQuery.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    if (useDraftBuffer) draftQuery = ""
                                    else onSearchQueryChange("")
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = stringResource(R.string.action_clear_filter),
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        focusedContainerColor = colors.surfaceElevated,
                        unfocusedContainerColor = colors.surfaceElevated,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        focusedPlaceholderColor = colors.textMuted,
                        unfocusedPlaceholderColor = colors.textMuted,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("filter_search_input"),
                )
                Spacer(modifier = Modifier.height(10.dp))
            }

            if (displayedRoutes.isEmpty()) {
                item(key = "empty_results") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.filter_empty_results),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                items(displayedRoutes, key = { it.code }) { route ->
                    val normCode = route.code.trim().uppercase()
                    val isSelected = normCode in effectiveSelected ||
                        effectiveMode == LineDisplayMode.ALL
                    val isChecked = normCode in effectiveSelected
                    val lineColor = parseHexColor(route.colorHex)
                    val liveCount = liveCountByLine[normCode] ?: 0
                    val staleCount = staleCountByLine[normCode] ?: 0
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isChecked && effectiveMode == LineDisplayMode.SELECTED) {
                                    colors.accentSoft
                                } else {
                                    Color.Transparent
                                }
                            )
                            .clickable {
                                if (useDraftBuffer) {
                                    if (draftMode == LineDisplayMode.ALL) {
                                        draftMode = LineDisplayMode.SELECTED
                                        draftSelectedLines = setOf(normCode)
                                    } else {
                                        draftSelectedLines = if (normCode in draftSelectedLines) {
                                            draftSelectedLines - normCode
                                        } else {
                                            draftSelectedLines + normCode
                                        }
                                    }
                                } else {
                                    onToggleLine(route.code)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 10.dp)
                            .testTag("filter_route_row_${route.code}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineBadge(
                            lineCode = route.code,
                            colorHex = route.colorHex,
                            size = LineBadgeSize.MEDIUM,
                            modifier = Modifier.widthIn(min = 50.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = route.name,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subtitleParts = buildList {
                                add(stringResource(R.string.picker_stops_count, route.stops.size))
                                route.group?.takeIf { it.isNotBlank() }?.let(::add)
                                route.operator?.replace(" d.o.o. Banja Luka", "")?.takeIf { it.isNotBlank() }?.let(::add)
                            }
                            Text(
                                text = subtitleParts.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(top = 2.dp),
                            ) {
                                when {
                                    !route.hasGpsCoverage -> {
                                        Text(
                                            text = stringResource(R.string.filter_line_no_gps),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textSecondary,
                                        )
                                    }
                                    liveCount > 0 -> {
                                        Text(
                                            text = stringResource(R.string.filter_line_active_buses, liveCount),
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.live,
                                        )
                                    }
                                    staleCount > 0 -> {
                                        Text(
                                            text = stringResource(R.string.filter_line_stale_buses, staleCount),
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.warning,
                                        )
                                    }
                                    else -> {
                                        Text(
                                            text = stringResource(R.string.filter_line_no_active_bus),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted,
                                        )
                                    }
                                }
                                if (route.completeness != RouteCompleteness.VERIFIED) {
                                    val label = if (route.completeness == RouteCompleteness.PARTIAL) {
                                        "Djelimično"
                                    } else {
                                        "Nepotvrđeno"
                                    }
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.warning,
                                    )
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) colors.accentStrong else colors.bgSecondary),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    tint = colors.onAccent,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        }
                    }
                    if (route != displayedRoutes.last()) {
                        HorizontalDivider(
                            color = colors.divider,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        )
                    }
                }
            }
        }

        // 3. Fixed bottom confirmation footer (ALWAYS visible outside scroll view)
        HorizontalDivider(color = colors.divider)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.surface)
                .padding(horizontal = 18.dp, vertical = 12.dp)
                .testTag("line_filter_footer"),
        ) {
            Button(
                onClick = {
                    if (onConfirm != null) {
                        onConfirm(
                            draftMode,
                            draftSelectedLines,
                            draftShowRouteLines,
                            draftShowStops,
                            draftShowBuses,
                        )
                    } else {
                        onDismiss()
                    }
                },
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentStrong,
                    contentColor = colors.onAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("filter_apply_button"),
            ) {
                Text(
                    text = stringResource(R.string.action_confirm),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ModeOptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) colors.accentStrong else Color.Transparent,
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                ),
                color = if (selected) colors.onAccent else colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LayerToggleRow(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    val colors = BlBusThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (checked) colors.accent else colors.textMuted,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accentStrong,
            ),
            modifier = Modifier.testTag(testTag),
        )
    }
}
