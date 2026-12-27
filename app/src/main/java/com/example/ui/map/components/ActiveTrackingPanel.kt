package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.GpsOff
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.NotificationsActive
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
import com.example.data.model.ActiveBusTrackingState
import com.example.data.model.EtaSource
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.parseHexColor
import com.example.ui.theme.BlBusThemeTokens

/**
 * Floating live tracking panel shown during BOTH "Prati putovanje" and "Prati ovaj autobus" modes.
 * Displays the concrete tracked vehicle, waiting stop, honest ETA (only when reliable), GPS age,
 * user location freshness (without walking navigation), LIVE/STALE/UNAVAILABLE status, approaching
 * alert, and a "Ponovo fokusiraj" button that respects manual map panning.
 */
@Composable
fun ActiveTrackingPanel(
    tracking: ActiveBusTrackingState,
    isAutoFollowPaused: Boolean,
    transferInfo: String? = null,
    onRefocus: () -> Unit,
    onStopTracking: () -> Unit,
    modifier: Modifier = Modifier,
    remainingSegmentStatus: com.example.service.RemainingSegmentStatus? = null,
    onShowNextDeparture: (() -> Unit)? = null,
    onTrackAlternativeBus: ((com.example.data.model.TrackedBusArrival) -> Unit)? = null,
) {
    val colors = BlBusThemeTokens.colors
    val lineColor = parseHexColor(tracking.lineColorHex)
    val isPassedStop = tracking.hasPassedStop ||
        tracking.trackingStatus == LiveTrackingStatus.PASSED_STOP ||
        remainingSegmentStatus == com.example.service.RemainingSegmentStatus.PASSED_STOP
    val (statusLabel, statusColor, statusBg) = when {
        isPassedStop -> Triple(
            stringResource(R.string.tracking_status_passed),
            colors.error,
            colors.errorBg,
        )
        tracking.trackingStatus == LiveTrackingStatus.LIVE -> Triple(
            stringResource(R.string.tracking_status_live),
            colors.live,
            colors.liveBg,
        )
        tracking.trackingStatus == LiveTrackingStatus.STALE_DATA -> Triple(
            stringResource(R.string.tracking_status_stale),
            colors.warning,
            colors.warningBg,
        )
        else -> Triple(
            stringResource(R.string.tracking_status_unavailable),
            colors.error,
            colors.errorBg,
        )
    }

    val borderColor = when {
        isPassedStop -> colors.error.copy(alpha = 0.75f)
        tracking.isApproachingStop -> colors.live
        tracking.trackingStatus == LiveTrackingStatus.STALE_DATA -> colors.warning.copy(alpha = 0.7f)
        tracking.trackingStatus == LiveTrackingStatus.VEHICLE_UNAVAILABLE -> colors.error.copy(alpha = 0.7f)
        else -> colors.accent.copy(alpha = 0.65f)
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = colors.surfaceGlass,
        border = BorderStroke(if (tracking.isApproachingStop) 1.8.dp else 1.2.dp, borderColor),
        shadowElevation = 12.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("active_tracking_panel"),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            // Top row: line pill + line name + LIVE/STALE/UNAVAILABLE status chip
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LineBadge(
                    lineCode = tracking.lineCode,
                    colorHex = tracking.lineColorHex,
                    size = LineBadgeSize.LARGE,
                    showBusIcon = true,
                )

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tracking.lineName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (!tracking.trackerId.isNullOrBlank()) {
                            stringResource(R.string.tracking_vehicle_label, tracking.trackerId)
                        } else {
                            stringResource(R.string.tracking_vehicle_none)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = statusBg,
                    modifier = Modifier.testTag("tracking_status_badge"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = onStopTracking,
                    modifier = Modifier.testTag("active_tracking_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.cd_stop_bus_tracking),
                        tint = colors.textSecondary,
                    )
                }
            }

            val isArrived = !isPassedStop && remainingSegmentStatus == com.example.service.RemainingSegmentStatus.ARRIVED
            val isOffRoute = !isPassedStop && remainingSegmentStatus == com.example.service.RemainingSegmentStatus.OFF_ROUTE
            val isOpposite = !isPassedStop && remainingSegmentStatus == com.example.service.RemainingSegmentStatus.OPPOSITE_DIRECTION

            // Status highlight banners: Passed stop / Arrived / Off-route / Opposite direction / Approaching / Turnaround
            if (isPassedStop) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.errorBg,
                    border = BorderStroke(1.2.dp, colors.error.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("passed_bus_card"),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = colors.error,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.passed_bus_card_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = colors.error,
                            )
                        }
                        Text(
                            text = stringResource(R.string.passed_bus_card_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                        )
                        val recovery = tracking.nextDepartureRecovery
                        if (recovery == null) {
                            if (onShowNextDeparture != null) {
                                Spacer(modifier = Modifier.height(2.dp))
                                OutlinedButton(
                                    onClick = onShowNextDeparture,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, colors.accent),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .testTag("passed_bus_show_next_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Schedule,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.passed_bus_show_next_button),
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = colors.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        } else {
                            Spacer(modifier = Modifier.height(4.dp))
                            if (recovery.liveCandidate != null) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = colors.liveBg,
                                    border = BorderStroke(1.dp, colors.live.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("passed_bus_live_candidate"),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = stringResource(R.string.passed_bus_next_live_title),
                                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                color = colors.live,
                                            )
                                            val liveCandidateEta = recovery.liveCandidate.etaMinutes ?: 0
                                            val liveCandidateText = when {
                                                liveCandidateEta <= 0 -> "${recovery.liveCandidate.trackerId} · ${stringResource(R.string.eta_now)}"
                                                recovery.liveCandidate.isLowConfidence && liveCandidateEta <= 3 ->
                                                    "${recovery.liveCandidate.trackerId} · ${stringResource(R.string.eta_soon)}"
                                                recovery.liveCandidate.isLowConfidence ->
                                                    "${recovery.liveCandidate.trackerId} · ${stringResource(R.string.eta_low_confidence)}"
                                                else -> stringResource(
                                                    R.string.passed_bus_next_live_eta,
                                                    recovery.liveCandidate.trackerId,
                                                    liveCandidateEta,
                                                )
                                            }
                                            Text(
                                                text = liveCandidateText,
                                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                                color = if (recovery.liveCandidate.isLowConfidence && liveCandidateEta > 0) {
                                                    colors.warning
                                                } else {
                                                    colors.textPrimary
                                                },
                                            )
                                        }
                                        if (onTrackAlternativeBus != null) {
                                            OutlinedButton(
                                                onClick = { onTrackAlternativeBus(recovery.liveCandidate) },
                                                shape = RoundedCornerShape(10.dp),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("passed_bus_track_next_live_button"),
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.tracking_status_live),
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = colors.live,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = colors.surfaceElevated,
                                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("passed_bus_planned_recovery"),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = stringResource(R.string.passed_bus_next_planned_title),
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = colors.accent,
                                    )
                                    Text(
                                        text = if (!recovery.plannedDepartureTime.isNullOrBlank() && !recovery.originTerminalName.isNullOrBlank()) {
                                            stringResource(
                                                R.string.passed_bus_next_planned_format,
                                                recovery.plannedDepartureTime,
                                                recovery.originTerminalName,
                                            )
                                        } else {
                                            stringResource(R.string.passed_bus_next_planned_none)
                                        },
                                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                        color = colors.textPrimary,
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (isArrived) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.liveBg,
                    border = BorderStroke(1.dp, colors.live.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tracking_arrived_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = colors.live,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.tracking_arrived_banner),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = colors.live,
                        )
                    }
                }
            } else if (isOffRoute || isOpposite) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.warningBg,
                    border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tracking_warning_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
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
                            text = stringResource(
                                if (isOffRoute) R.string.tracking_off_route_banner
                                else R.string.tracking_opposite_dir_banner
                            ),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.warning,
                        )
                    }
                }
            } else if (tracking.isApproachingStop) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.liveBg,
                    border = BorderStroke(1.dp, colors.live.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tracking_approaching_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.NotificationsActive,
                            contentDescription = null,
                            tint = colors.live,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.tracking_approaching_banner),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = colors.live,
                        )
                    }
                }
            } else if (tracking.requiresTurnaround && !tracking.turnaroundStopName.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = colors.warningBg,
                    border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tracking_turnaround_banner"),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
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
                            text = stringResource(R.string.journey_turnaround_note, tracking.turnaroundStopName),
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.warning,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Main metrics card: Waiting Stop + ETA / Distance + GPS age
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val hideEta = isPassedStop ||
                        remainingSegmentStatus == com.example.service.RemainingSegmentStatus.OFF_ROUTE ||
                        remainingSegmentStatus == com.example.service.RemainingSegmentStatus.OPPOSITE_DIRECTION ||
                        remainingSegmentStatus == com.example.service.RemainingSegmentStatus.ARRIVED
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.LocationOn,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Column {
                                Text(
                                    text = stringResource(R.string.stop_label_prefix),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.accent,
                                )
                                Text(
                                    text = tracking.stop.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(10.dp))

                        // Honest ETA display — never fabricated, cleared on passed/off-route/opposite/arrived
                        if (!hideEta &&
                            tracking.trackingStatus == LiveTrackingStatus.LIVE &&
                            tracking.etaSource == EtaSource.LIVE_GPS_ESTIMATE &&
                            tracking.etaMinutes != null
                        ) {
                            val isLowSoon = tracking.isLowConfidence && tracking.etaMinutes in 1..3
                            val isLowUnreliable = tracking.isLowConfidence && tracking.etaMinutes > 3
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isLowSoon || isLowUnreliable) colors.warningBg else colors.liveBg)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = when {
                                        tracking.etaMinutes <= 0 -> stringResource(R.string.eta_soon)
                                        isLowSoon -> stringResource(R.string.eta_soon)
                                        isLowUnreliable -> "—"
                                        else -> stringResource(R.string.eta_approx_minutes_format, tracking.etaMinutes)
                                    },
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = if (isLowSoon || isLowUnreliable) colors.warning else colors.live,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (isPassedStop) colors.errorBg else colors.bgSecondary)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = if (isPassedStop) stringResource(R.string.tracking_status_passed) else "—",
                                    style = if (isPassedStop) {
                                        MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
                                    } else {
                                        MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                                    },
                                    color = if (isPassedStop) colors.error else colors.unavailable,
                                )
                            }
                        }
                    }

                    if (!hideEta &&
                        tracking.trackingStatus == LiveTrackingStatus.LIVE &&
                        tracking.etaSource == EtaSource.LIVE_GPS_ESTIMATE &&
                        tracking.isLowConfidence &&
                        (tracking.etaMinutes ?: 0) > 3
                    ) {
                        Text(
                            text = stringResource(R.string.eta_low_confidence),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.warning,
                            modifier = Modifier.testTag("tracking_eta_low_confidence"),
                        )
                    }

                    // Bus distance + last GPS update age
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (tracking.distanceMeters != null && !isPassedStop) {
                            val distStr = formatMeters(tracking.distanceMeters)
                            Text(
                                text = stringResource(R.string.bus_distance_from_stop, distStr),
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = colors.textPrimary,
                            )
                        } else if (!tracking.statusNote.isNullOrBlank()) {
                            Text(
                                text = tracking.statusNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = when (tracking.trackingStatus) {
                                    LiveTrackingStatus.STALE_DATA -> colors.warning
                                    LiveTrackingStatus.VEHICLE_UNAVAILABLE, LiveTrackingStatus.PASSED_STOP -> colors.error
                                    LiveTrackingStatus.LIVE -> colors.textSecondary
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // User GPS distance / freshness (strictly informational — NO walking navigation)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val userIcon = when {
                            !tracking.isUserLocationAvailable -> Icons.Outlined.GpsOff
                            tracking.isUserLocationStale -> Icons.Outlined.WarningAmber
                            else -> Icons.Outlined.MyLocation
                        }
                        val userTint = when {
                            !tracking.isUserLocationAvailable -> colors.unavailable
                            tracking.isUserLocationStale -> colors.warning
                            else -> colors.accent
                        }
                        val userText = when {
                            !tracking.isUserLocationAvailable ->
                                stringResource(R.string.tracking_user_gps_unavailable)
                            tracking.isUserLocationStale ->
                                stringResource(
                                    R.string.tracking_user_gps_stale,
                                    tracking.userDistanceToStopMeters?.let { formatMeters(it) } ?: "?",
                                )
                            tracking.userDistanceToStopMeters != null ->
                                stringResource(
                                    R.string.tracking_user_distance,
                                    formatMeters(tracking.userDistanceToStopMeters),
                                )
                            else -> stringResource(R.string.tracking_user_gps_unavailable)
                        }
                        Icon(
                            imageVector = userIcon,
                            contentDescription = null,
                            tint = userTint,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = userText,
                            style = MaterialTheme.typography.bodySmall,
                            color = userTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!transferInfo.isNullOrBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.TransferWithinAStation,
                                contentDescription = null,
                                tint = colors.warning,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = transferInfo,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.warning,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Action: Stop Tracking (GPS button on the map serves as the single refocus control)
            Button(
                onClick = onStopTracking,
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accentStrong,
                    contentColor = colors.onAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("tracking_stop_button"),
            ) {
                Text(
                    text = stringResource(R.string.tracking_stop_button),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
