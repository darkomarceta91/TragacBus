package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.example.data.model.BusVehicle
import com.example.data.model.DataReliability
import com.example.data.model.DataSourceMode
import com.example.service.FieldTestScenario
import com.example.service.LineDiagnostic
import com.example.service.RouteGapDiagnostic
import com.example.service.VehicleDiagnostic
import com.example.service.VehicleDirectionStatus
import com.example.ui.theme.BlBusPalette
import com.example.ui.theme.BlBusThemeTokens
import java.util.Locale

/**
 * Optional DEBUG-only diagnostics sheet for real-world field testing on Android devices.
 * Never shown to regular users unless explicitly enabled in DataInfoSheet settings.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsSheet(
    dataSourceMode: DataSourceMode,
    lineDiagnostics: List<LineDiagnostic>,
    route13BGap: RouteGapDiagnostic?,
    show13BGapOverlay: Boolean,
    vehicleDiagnostics: List<VehicleDiagnostic>,
    scenarios: List<FieldTestScenario>,
    onToggle13BGapOverlay: () -> Unit,
    onFocus13BGap: () -> Unit,
    onFocusVehicle: (BusVehicle) -> Unit,
    onRunScenario: (FieldTestScenario) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedTab by remember { mutableIntStateOf(0) }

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
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .testTag("diagnostics_sheet"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BugReport,
                        contentDescription = null,
                        tint = colors.warning,
                        modifier = Modifier.size(22.dp),
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.debug_sheet_title),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary,
                        )
                        val sourceLabel = if (dataSourceMode == DataSourceMode.BLINFO_LIVE) {
                            "BLinfo live (blinfo.eu)"
                        } else {
                            "Lokalni podaci"
                        }
                        Text(
                            text = "$sourceLabel · ${vehicleDiagnostics.size} vozila",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("diagnostics_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = colors.textSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val tabs = listOf(
                stringResource(R.string.debug_tab_lines),
                stringResource(R.string.debug_tab_13b),
                stringResource(R.string.debug_tab_vehicles),
                stringResource(R.string.debug_tab_scenarios),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                tabs.forEachIndexed { idx, title ->
                    val active = selectedTab == idx
                    Surface(
                        onClick = { selectedTab = idx },
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) colors.accentSoft else colors.surfaceElevated,
                        border = BorderStroke(1.dp, if (active) colors.accent else colors.border),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("diagnostics_tab_$idx"),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                ),
                                color = if (active) colors.accent else colors.textSecondary,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            when (selectedTab) {
                0 -> LinesTab(lineDiagnostics = lineDiagnostics)
                1 -> Route13BGapTab(
                    gap = route13BGap,
                    showOverlay = show13BGapOverlay,
                    onToggleOverlay = onToggle13BGapOverlay,
                    onFocusGap = onFocus13BGap,
                )
                2 -> VehiclesTab(
                    vehicles = vehicleDiagnostics,
                    onFocusVehicle = onFocusVehicle,
                )
                3 -> ScenariosTab(
                    scenarios = scenarios,
                    dataSourceMode = dataSourceMode,
                    onRunScenario = onRunScenario,
                )
            }
        }
    }
}

@Composable
private fun LinesTab(lineDiagnostics: List<LineDiagnostic>) {
    val colors = BlBusThemeTokens.colors
    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 8.dp),
    ) {
        items(lineDiagnostics, key = { it.lineCode }) { d ->
            val (badgeColor, badgeBg) = reliabilityColors(d.reliability, colors)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Linija ${d.lineCode}",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = colors.textPrimary,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(badgeBg)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = d.reliability.name,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = badgeColor,
                            )
                        }
                    }
                    Text(
                        text = d.lineName,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!d.operator.isNullOrBlank() || !d.group.isNullOrBlank()) {
                        val meta = listOfNotNull(d.group, d.operator).joinToString(" · ")
                        Text(
                            text = meta,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = "Katalog: ${d.completeness.name} · GPS pokrivenost: ${if (d.hasGpsCoverage) "DA" else "NE"}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (d.hasGpsCoverage) colors.live else colors.warning,
                    )
                    Text(
                        text = "Smjer pouzdan: ${if (d.isDirectionReliable) "DA" else "NE"} · Potpuna trasa: ${if (d.isOrderComplete) "DA" else "NE"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "Komponente: ${d.connectedComponents} · Najveći jaz: ${String.format(Locale.US, "%.1f", d.largestGapMeters)} m",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (d.connectedComponents > 1) colors.warning else colors.textSecondary,
                    )
                    Text(
                        text = "Stanice: ${d.mappedStops}/${d.totalStops} · Aktivna vozila: ${d.activeVehicleCount} (mapirano: ${d.mappedVehicleCount})",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                    if (d.unmappedStopIds.isNotEmpty()) {
                        Text(
                            text = "Nemapirane stanice: ${d.unmappedStopIds.joinToString(", ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.error,
                        )
                    }
                    d.warnings.forEach { warn ->
                        Text(
                            text = "• $warn",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.warning,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Route13BGapTab(
    gap: RouteGapDiagnostic?,
    showOverlay: Boolean,
    onToggleOverlay: () -> Unit,
    onFocusGap: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    if (gap == null) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.surfaceElevated,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Nije otkriven prekid na liniji 13B u trenutno učitanim podacima.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                modifier = Modifier.padding(16.dp),
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 8.dp),
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.errorBg,
                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = null,
                            tint = colors.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Otkriven prekid: ${String.format(Locale.US, "%.2f", gap.gapMeters)} m (${gap.componentCount} dijela)",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = colors.error,
                        )
                    }
                    Text(
                        text = gap.manualCorrectionHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                    )
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Originalne koordinate prekida (bez automatskog spajanja)",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                    )
                    Text(
                        text = "Dio 1 (cijan): ${gap.componentSegments.getOrNull(0)?.size ?: 0} segmenata · ${gap.componentStopCounts.getOrNull(0) ?: 0} stanica",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (colors.isDark) Color(0xFF38BDF8) else Color(0xFF0284C7),
                    )
                    Text(
                        text = "  ${gap.fromSegmentId}: ${String.format(Locale.US, "%.6f, %.6f", gap.fromCoord.lat, gap.fromCoord.lon)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = "Dio 2 (narandžasta): ${gap.componentSegments.getOrNull(1)?.size ?: 0} segmenata · ${gap.componentStopCounts.getOrNull(1) ?: 0} stanica",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (colors.isDark) Color(0xFFFB923C) else Color(0xFFEA580C),
                    )
                    Text(
                        text = "  ${gap.toSegmentId}: ${String.format(Locale.US, "%.6f, %.6f", gap.toCoord.lat, gap.toCoord.lon)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                    if (gap.nearbyRouteCodes.isNotEmpty()) {
                        Text(
                            text = "Druge linije kroz isti koridor (~35 m): ${gap.nearbyRouteCodes.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.live,
                        )
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onToggleOverlay,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (showOverlay) colors.error else colors.accentStrong,
                        contentColor = colors.onAccent,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("toggle_13b_gap_overlay_button"),
                ) {
                    Text(
                        text = if (showOverlay) {
                            stringResource(R.string.debug_gap_hide_on_map)
                        } else {
                            stringResource(R.string.debug_gap_show_on_map)
                        },
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                OutlinedButton(
                    onClick = onFocusGap,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, colors.accent),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("focus_13b_gap_button"),
                ) {
                    Text(
                        text = stringResource(R.string.debug_focus_gap),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.accent,
                    )
                }
            }
        }
    }
}

@Composable
private fun VehiclesTab(
    vehicles: List<VehicleDiagnostic>,
    onFocusVehicle: (BusVehicle) -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    if (vehicles.isEmpty()) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = colors.surfaceElevated,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(R.string.debug_no_vehicles),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                modifier = Modifier.padding(16.dp),
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(bottom = 8.dp),
    ) {
        items(vehicles, key = { it.vehicle.trackerId }) { vd ->
            val v = vd.vehicle
            val (statusText, statusColor) = when (vd.directionStatus) {
                VehicleDirectionStatus.OK -> "OK (u smjeru)" to colors.live
                VehicleDirectionStatus.WRONG_DIRECTION -> "SUPROTAN SMJER" to colors.error
                VehicleDirectionStatus.NO_BEARING -> "Nema bearing-a" to colors.warning
                VehicleDirectionStatus.OFF_ROUTE -> "Van OSM trase" to colors.error
                VehicleDirectionStatus.UNMAPPED_LINE -> "Linija nije u OSM" to colors.textMuted
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onFocusVehicle(v) }
                    .testTag("diag_vehicle_${v.trackerId}"),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.GpsFixed,
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "Linija ${v.line} · ID ${v.trackerId}",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = colors.textPrimary,
                            )
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = statusColor,
                        )
                    }
                    Text(
                        text = String.format(Locale.US, "GPS: %.6f, %.6f · Smjer: %s", v.lat, v.lon, v.bearing?.let { "${it.toInt()}°" } ?: "N/D"),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                    Text(
                        text = "Starost GPS-a: ${vd.ageSeconds} s${if (vd.isStale) " (ZASTARJELO)" else ""} · Brzina: ${v.speedKmh?.let { "$it km/h" } ?: "N/D"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (vd.isStale) colors.error else colors.textSecondary,
                    )
                    if (vd.isLineInOsm) {
                        val snapStr = vd.snapDistanceMeters?.let { String.format(Locale.US, "%.1f m", it) } ?: "N/D"
                        val segStr = vd.matchedSegmentId ?: "N/D"
                        val deltaStr = vd.headingDeltaDeg?.let { "Δ=${it.toInt()}°" } ?: ""
                        Text(
                            text = "Mapirano: ${if (vd.isMappedToRoute) "DA" else "NE"} · $segStr ($snapStr) $deltaStr",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (vd.isMappedToRoute) colors.textPrimary else colors.error,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ScenariosTab(
    scenarios: List<FieldTestScenario>,
    dataSourceMode: DataSourceMode,
    onRunScenario: (FieldTestScenario) -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (dataSourceMode != DataSourceMode.BLINFO_LIVE) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = colors.warningBg,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Trenutno su aktivni lokalni podaci. Za provjeru stvarnih vozila prebaci na BLinfo uživo u postavkama.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warning,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            items(scenarios, key = { it.id }) { sc ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onRunScenario(sc) }
                        .testTag("scenario_button_${sc.id}"),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Route,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = sc.title,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = colors.textPrimary,
                            )
                            Text(
                                text = if (sc.expectDirectPreferred) {
                                    "Očekuje se direktna linija"
                                } else {
                                    "Očekuje se ruta sa presjedanjem"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun reliabilityColors(reliability: DataReliability, colors: BlBusPalette): Pair<Color, Color> = when (reliability) {
    DataReliability.VERIFIED -> colors.live to colors.liveBg
    DataReliability.INFERRED -> colors.accent to colors.accentSoft
    DataReliability.AMBIGUOUS -> colors.warning to colors.warningBg
    DataReliability.INVALID -> colors.error to colors.errorBg
}
