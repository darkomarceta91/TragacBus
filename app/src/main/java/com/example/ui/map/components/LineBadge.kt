package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.model.parseHexColor
import com.example.ui.theme.BlBusThemeTokens

enum class LineBadgeSize {
    COMPACT,
    SMALL,
    MEDIUM,
    LARGE,
}

private val DarkInkOnLightBadge = Color(0xFF0F172A)

/**
 * Picks high-contrast foreground ink for any bus line badge background color.
 * Guarantees bright colors (yellow, lime, light green, cyan) stay crisp and readable.
 */
fun contrastingTextColorFor(background: Color): Color {
    // WCAG relative luminance comparison against pure white vs dark slate ink.
    val lum = background.luminance()
    val whiteContrast = 1.05f / (lum + 0.05f)
    val darkContrast = (lum + 0.05f) / (DarkInkOnLightBadge.luminance() + 0.05f)
    return if (whiteContrast >= darkContrast) Color.White else DarkInkOnLightBadge
}

/**
 * Single shared BL BUS badge for displaying a transit line code (e.g. `13C`, `14`, `17`)
 * with its official line color and automatically balanced contrast text.
 */
@Composable
fun LineBadge(
    lineCode: String,
    colorHex: String?,
    modifier: Modifier = Modifier,
    size: LineBadgeSize = LineBadgeSize.MEDIUM,
    showBusIcon: Boolean = false,
    outlinedUnselected: Boolean = false,
    fallbackColor: Color = BlBusThemeTokens.colors.accent,
) {
    val colors = BlBusThemeTokens.colors
    val baseColor = parseHexColor(colorHex, fallback = fallbackColor)

    val cornerRadius: Dp
    val hPad: Dp
    val vPad: Dp
    val iconSize: Dp
    val textStyle = when (size) {
        LineBadgeSize.COMPACT -> {
            cornerRadius = 6.dp
            hPad = 6.dp
            vPad = 2.dp
            iconSize = 11.dp
            MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold)
        }
        LineBadgeSize.SMALL -> {
            cornerRadius = 7.dp
            hPad = 7.dp
            vPad = 3.dp
            iconSize = 12.dp
            MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
        }
        LineBadgeSize.MEDIUM -> {
            cornerRadius = 8.dp
            hPad = 9.dp
            vPad = 4.dp
            iconSize = 14.dp
            MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
        }
        LineBadgeSize.LARGE -> {
            cornerRadius = 9.dp
            hPad = 11.dp
            vPad = 5.dp
            iconSize = 16.dp
            MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
        }
    }

    val shape = RoundedCornerShape(cornerRadius)
    val bgColor = if (outlinedUnselected) colors.bgSecondary else baseColor
    val fgColor = if (outlinedUnselected) baseColor else contrastingTextColorFor(baseColor)

    Box(
        modifier = modifier
            .clip(shape)
            .background(bgColor)
            .then(
                if (outlinedUnselected) {
                    Modifier.border(BorderStroke(1.dp, baseColor.copy(alpha = if (colors.isDark) 0.55f else 0.45f)), shape)
                } else {
                    Modifier
                }
            )
            .padding(horizontal = hPad, vertical = vPad),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (showBusIcon) 3.dp else 0.dp),
        ) {
            if (showBusIcon) {
                Icon(
                    imageVector = Icons.Outlined.DirectionsBus,
                    contentDescription = null,
                    tint = fgColor,
                    modifier = Modifier.size(iconSize),
                )
            }
            Text(
                text = lineCode.trim(),
                style = textStyle,
                color = fgColor,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

/**
 * Renders a sequence of connected bus line badges (e.g. `13C → 14`).
 */
@Composable
fun LineBadgeSequence(
    legs: List<Pair<String, String?>>,
    modifier: Modifier = Modifier,
    size: LineBadgeSize = LineBadgeSize.SMALL,
    arrowColor: Color = BlBusThemeTokens.colors.textSecondary,
    useIconArrow: Boolean = false,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        legs.forEachIndexed { idx, (code, hex) ->
            LineBadge(
                lineCode = code,
                colorHex = hex,
                size = size,
            )
            if (idx < legs.lastIndex) {
                if (useIconArrow) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                        contentDescription = null,
                        tint = arrowColor,
                        modifier = Modifier.size(12.dp),
                    )
                } else {
                    Text(
                        text = "→",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = arrowColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
