package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Navigation
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Speed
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.EtaSource
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.TrackedBusArrival
import com.example.data.model.parseHexColor
import com.example.ui.theme.BlBusThemeTokens

/**
 * Compact floating info card shown at the bottom of the map when a user taps a bus marker
 * or selects a concrete bus from a stop arrivals sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BusDetailsSheet(
    bus: BusVehicle,
    isLineFiltered: Boolean,
    onShowRoute: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    stopContext: BusStop? = null,
    busArrival: TrackedBusArrival? = null,
    onTrackBusAtStop: ((BusVehicle, BusStop) -> Unit)? = null,
    debugInfo: com.example.service.VehicleDiagnostic? = null,
) {
    val colors = BlBusThemeTokens.colors
    val lineColor = parseHexColor(bus.colorHex)

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = colors.surfaceGlass,
        shadowElevation = 8.dp,
        border = BorderStroke(1.dp, colors.border),
        modifier = modifier
            .fillMaxWidth()
            .testTag("bus_details_card"),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Colored line pill badge
                LineBadge(
                    lineCode = bus.line,
                    colorHex = bus.colorHex,
                    size = LineBadgeSize.LARGE,
                    showBusIcon = true,
                )

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = bus.routeName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val categoryLabel = if (bus.category.equals("suburban", ignoreCase = true)) {
                        stringResource(R.string.bus_category_suburban)
                    } else {
                        stringResource(R.string.bus_category_urban)
                    }
                    Text(
                        text = categoryLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("bus_details_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!bus.directionLabel.isNullOrBlank()) {
                    InfoPill(
                        icon = Icons.Outlined.Navigation,
                        text = stringResource(R.string.bus_heading_label, bus.directionLabel),
                    )
                }
                if (bus.speedKmh != null) {
                    InfoPill(
                        icon = Icons.Outlined.Speed,
                        text = stringResource(R.string.bus_speed_kmh, bus.speedKmh),
                    )
                }
            }

            if (stopContext != null) {
                Spacer(modifier = Modifier.height(10.dp))
                val isStale = busArrival?.trackingStatus == LiveTrackingStatus.STALE_DATA
                val isPassed = busArrival?.hasPassedStop == true ||
                    busArrival?.trackingStatus == LiveTrackingStatus.PASSED_STOP
                val hasValidEta = !isPassed && busArrival != null &&
                    busArrival.trackingStatus == LiveTrackingStatus.LIVE &&
                    busArrival.source == EtaSource.LIVE_GPS_ESTIMATE &&
                    busArrival.etaMinutes != null
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(
                        1.dp,
                        when {
                            isPassed -> colors.error.copy(alpha = 0.65f)
                            busArrival?.isApproachingStop == true -> colors.live.copy(alpha = 0.7f)
                            isStale -> colors.warning.copy(alpha = 0.55f)
                            else -> colors.border
                        },
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("bus_details_stop_context"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.LocationOn,
                            contentDescription = null,
                            tint = if (isPassed) colors.error else colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stopContext.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val detailLine = buildString {
                                if (isPassed) {
                                    append(stringResource(R.string.passed_bus_card_title))
                                } else {
                                    busArrival?.distanceMeters?.let {
                                        append(stringResource(R.string.bus_distance_from_stop, formatMeters(it)))
                                    }
                                    if (isStale) {
                                        if (isNotEmpty()) append(" · ")
                                        append(stringResource(R.string.stop_line_stale_gps))
                                    } else if (busArrival?.requiresTurnaround == true && !busArrival.turnaroundStopName.isNullOrBlank()) {
                                        if (isNotEmpty()) append(" · ")
                                        append(stringResource(R.string.journey_turnaround_note, busArrival.turnaroundStopName))
                                    } else if (!hasValidEta) {
                                        if (isNotEmpty()) append(" · ")
                                        append(stringResource(R.string.eta_low_confidence))
                                    }
                                }
                            }
                            if (detailLine.isNotEmpty()) {
                                Text(
                                    text = detailLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        isPassed -> colors.error
                                        isStale || busArrival?.requiresTurnaround == true -> colors.warning
                                        else -> colors.textSecondary
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (isPassed) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(colors.errorBg)
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.tracking_status_passed),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.error,
                                )
                            }
                        } else if (hasValidEta) {
                            val etaMin = busArrival?.etaMinutes ?: 0
                            val isLow = busArrival?.isLowConfidence == true
                            val isLowUnreliable = isLow && etaMin > 3
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (isLow) colors.warningBg else colors.liveBg)
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = when {
                                        etaMin <= 0 -> stringResource(R.string.eta_soon)
                                        isLowUnreliable -> "—"
                                        isLow -> stringResource(R.string.eta_soon)
                                        else -> stringResource(R.string.eta_approx_minutes_format, etaMin)
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isLow) colors.warning else colors.live,
                                )
                            }
                        } else if (isStale) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(colors.warningBg)
                                    .padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.tracking_status_stale),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.warning,
                                )
                            }
                        }
                    }
                    if (!isPassed && hasValidEta && busArrival?.isLowConfidence == true && (busArrival.etaMinutes ?: 0) > 3) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = stringResource(R.string.eta_low_confidence),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.warning,
                            modifier = Modifier.testTag("bus_details_eta_low_confidence"),
                        )
                    }
                }
            }

            if (debugInfo != null) {
                Spacer(modifier = Modifier.height(8.dp))
                val snapStr = debugInfo.snapDistanceMeters?.let {
                    String.format(java.util.Locale.US, "%.1f m", it)
                } ?: "N/D"
                val segStr = debugInfo.matchedSegmentId ?: "N/D"
                val deltaStr = debugInfo.headingDeltaDeg?.let { "Δ=${it.toInt()}°" } ?: "bez bearing-a"
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Text(
                            text = String.format(
                                java.util.Locale.US,
                                "GPS %.6f, %.6f · Smjer: %s",
                                bus.lat,
                                bus.lon,
                                bus.bearing?.let { "${it.toInt()}°" } ?: "N/D",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                        )
                        Text(
                            text = "Mapirano: ${if (debugInfo.isMappedToRoute) "DA" else "NE"} ($segStr, $snapStr) · $deltaStr · ${debugInfo.directionStatus.name}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (debugInfo.isMappedToRoute && debugInfo.directionStatus == com.example.service.VehicleDirectionStatus.OK) {
                                colors.live
                            } else {
                                colors.warning
                            },
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.bus_tracker_id, bus.trackerId),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(end = 8.dp),
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (stopContext != null && onTrackBusAtStop != null) {
                        Surface(
                            onClick = { onTrackBusAtStop(bus, stopContext) },
                            shape = RoundedCornerShape(10.dp),
                            color = colors.accentStrong,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("bus_track_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.GpsFixed,
                                    contentDescription = null,
                                    tint = colors.onAccent,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = stringResource(R.string.bus_track_this_button),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.onAccent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    val useSoftShowRoute = isLineFiltered || (stopContext != null && onTrackBusAtStop != null)
                    Surface(
                        onClick = { onShowRoute(bus.line) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (useSoftShowRoute) colors.accentSoft else colors.accentStrong,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("bus_show_route_button"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Route,
                                contentDescription = null,
                                tint = if (useSoftShowRoute) colors.accent else colors.onAccent,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = stringResource(R.string.action_show_route),
                                style = MaterialTheme.typography.labelLarge,
                                color = if (useSoftShowRoute) colors.accent else colors.onAccent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
) {
    val colors = BlBusThemeTokens.colors
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(colors.bgSecondary)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(13.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textPrimary,
        )
    }
}
