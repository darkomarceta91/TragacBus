package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GpsFixed
import androidx.compose.material.icons.outlined.GpsNotFixed
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.BlBusThemeTokens
import kotlin.math.abs

/**
 * Pure decision outcome for a single map tap so bus/stop selection,
 * card dismissal, and clean map browsing mode never conflict.
 */
enum class MapTapOutcome {
    SELECT_BUS,
    SELECT_STOP,
    DISMISS_BUS_CARD,
    COLLAPSE_JOURNEY_PANEL,
    TOGGLE_CLEAN_MAP_MODE,
    NO_OP,
}

fun resolveMapTapOutcome(
    hasBusHit: Boolean,
    hasStopHit: Boolean,
    hasSelectedBus: Boolean,
    isActiveJourneyFocused: Boolean,
    hasActiveBusTracking: Boolean,
    isManualStopSelectionActive: Boolean,
): MapTapOutcome = when {
    hasBusHit -> MapTapOutcome.SELECT_BUS
    hasStopHit -> MapTapOutcome.SELECT_STOP
    hasSelectedBus -> MapTapOutcome.DISMISS_BUS_CARD
    isActiveJourneyFocused && !hasActiveBusTracking && !isManualStopSelectionActive -> MapTapOutcome.COLLAPSE_JOURNEY_PANEL
    hasActiveBusTracking || isManualStopSelectionActive -> MapTapOutcome.NO_OP
    else -> MapTapOutcome.TOGGLE_CLEAN_MAP_MODE
}

/**
 * Vertical non-overlapping group of right-side map controls:
 * 2D/3D camera tilt button stacked cleanly above the dedicated Compose compass button.
 */
@Composable
fun MapControlsStack(
    is3DTiltEnabled: Boolean,
    bearingDegrees: Float,
    onToggleTilt: () -> Unit,
    onResetNorth: () -> Unit,
    modifier: Modifier = Modifier,
    compassMode: com.example.ui.map.CompassMode = com.example.ui.map.CompassMode.NORTH_UP,
    showMyLocationButton: Boolean = false,
    hasLocationPermission: Boolean = false,
    isGpsActive: Boolean = false,
    onMyLocationClick: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .wrapContentSize()
            .testTag("map_controls_stack"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MapTiltToggleButton(
            is3DTiltEnabled = is3DTiltEnabled,
            onClick = onToggleTilt,
        )
        MapCompassButton(
            bearingDegrees = bearingDegrees,
            compassMode = compassMode,
            onClick = onResetNorth,
        )
        if (showMyLocationButton && onMyLocationClick != null) {
            MapMyLocationButton(
                hasPermission = hasLocationPermission,
                isGpsActive = isGpsActive,
                onClick = onMyLocationClick,
            )
        }
    }
}

@Composable
fun MapTiltToggleButton(
    is3DTiltEnabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BlBusThemeTokens.colors
    val cd = stringResource(R.string.cd_toggle_camera_tilt)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = if (is3DTiltEnabled) colors.accentSoft else colors.surfaceGlass,
        border = BorderStroke(
            width = 1.dp,
            color = if (is3DTiltEnabled) colors.accent else colors.border,
        ),
        shadowElevation = if (colors.isDark) 6.dp else 3.dp,
        modifier = modifier
            .wrapContentSize()
            .requiredSize(50.dp)
            .aspectRatio(1f)
            .semantics { contentDescription = cd }
            .testTag("toggle_3d_tilt_button"),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = if (is3DTiltEnabled) {
                    stringResource(R.string.camera_mode_3d)
                } else {
                    stringResource(R.string.camera_mode_2d)
                },
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                color = if (is3DTiltEnabled) colors.accent else colors.textPrimary,
            )
        }
    }
}

@Composable
fun MapCompassButton(
    bearingDegrees: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compassMode: com.example.ui.map.CompassMode = com.example.ui.map.CompassMode.NORTH_UP,
) {
    val colors = BlBusThemeTokens.colors
    val isFollowHeading = compassMode == com.example.ui.map.CompassMode.FOLLOW_HEADING
    val isRotated = abs(((bearingDegrees % 360f) + 540f) % 360f - 180f) >= 1.5f
    val isActiveVisual = isFollowHeading || isRotated
    val cd = stringResource(
        if (isFollowHeading) R.string.cd_compass_follow_heading
        else R.string.cd_compass_north_up
    )
    val northColor = if (isFollowHeading) colors.accent else Color(0xFFDC2626)
    val southColor = if (colors.isDark) colors.textMuted else colors.textSecondary.copy(alpha = 0.65f)
    val centerDotColor = if (isFollowHeading) Color.White else colors.surface

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = when {
            isFollowHeading -> colors.accentStrong.copy(alpha = if (colors.isDark) 0.28f else 0.16f)
            isActiveVisual -> colors.accentSoft
            else -> colors.surfaceGlass
        },
        border = BorderStroke(
            width = if (isFollowHeading) 2.dp else if (isActiveVisual) 1.5.dp else 1.dp,
            color = if (isActiveVisual) colors.accent else colors.border,
        ),
        shadowElevation = if (colors.isDark) 6.dp else 3.dp,
        modifier = modifier
            .wrapContentSize()
            .requiredSize(50.dp)
            .aspectRatio(1f)
            .semantics {
                contentDescription = cd
            }
            .testTag("map_compass_button"),
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .size(24.dp)
                    .graphicsLayer { rotationZ = -bearingDegrees },
            ) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val halfW = size.width * 0.21f
                val tipTop = size.height * 0.08f
                val tipBottom = size.height * 0.92f

                val northPath = Path().apply {
                    moveTo(cx, tipTop)
                    lineTo(cx - halfW, cy)
                    lineTo(cx + halfW, cy)
                    close()
                }
                val southPath = Path().apply {
                    moveTo(cx, tipBottom)
                    lineTo(cx - halfW, cy)
                    lineTo(cx + halfW, cy)
                    close()
                }
                drawPath(northPath, color = northColor)
                drawPath(southPath, color = southColor)
                drawCircle(color = centerDotColor, radius = size.width * 0.085f, center = center)
                if (isFollowHeading) {
                    drawCircle(
                        color = colors.accent,
                        radius = size.width * 0.46f,
                        center = center,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.6.dp.toPx()),
                    )
                }
            }
        }
    }
}

/**
 * Cohesive GPS / My Location map control matched to [MapTiltToggleButton] and [MapCompassButton].
 * Uses a 50dp rounded surface, symmetric 13dp internal padding, and a centered 24dp GPS icon.
 */
@Composable
fun MapMyLocationButton(
    hasPermission: Boolean,
    isGpsActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = BlBusThemeTokens.colors
    val cd = stringResource(R.string.cd_recenter_map)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = when {
            isGpsActive -> colors.accentSoft
            colors.isDark -> colors.surfaceGlass
            else -> colors.surface
        },
        border = BorderStroke(
            width = if (isGpsActive) 1.5.dp else 1.dp,
            color = if (isGpsActive) colors.accent else colors.border,
        ),
        shadowElevation = if (colors.isDark) 6.dp else 3.dp,
        modifier = modifier
            .wrapContentSize()
            .requiredSize(50.dp)
            .aspectRatio(1f)
            .semantics { contentDescription = cd }
            .testTag("my_location_button"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(13.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = when {
                    !hasPermission -> Icons.Outlined.MyLocation
                    isGpsActive -> Icons.Outlined.GpsFixed
                    else -> Icons.Outlined.GpsNotFixed
                },
                contentDescription = null,
                tint = if (isGpsActive) colors.accent else colors.textPrimary,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}
