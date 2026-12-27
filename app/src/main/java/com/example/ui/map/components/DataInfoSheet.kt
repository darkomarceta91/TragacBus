package com.example.ui.map.components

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SettingsBrightness
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.AppThemeMode
import com.example.data.model.DataSourceMode
import com.example.data.model.MapTileStyle
import com.example.ui.theme.BlBusThemeTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DataInfoSheet(
    appThemeMode: AppThemeMode = AppThemeMode.LIGHT,
    onAppThemeModeChange: (AppThemeMode) -> Unit = {},
    dataSourceMode: DataSourceMode,
    mapTileStyle: MapTileStyle,
    onDataSourceChange: (DataSourceMode) -> Unit,
    onMapTileStyleChange: (MapTileStyle) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = BlBusThemeTokens.colors

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp)
                .testTag("data_info_sheet"),
        ) {
            Text(
                text = stringResource(R.string.data_source_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = colors.textPrimary,
            )

            Spacer(modifier = Modifier.height(16.dp))

            // Section: Izgled (Svijetla / Tamna / Automatski)
            SectionHeader(
                icon = Icons.Outlined.Palette,
                title = stringResource(R.string.appearance_section_title),
            )
            Spacer(modifier = Modifier.height(10.dp))

            ThemeModeOptionCard(
                icon = Icons.Outlined.LightMode,
                title = stringResource(R.string.appearance_light),
                selected = appThemeMode == AppThemeMode.LIGHT,
                onClick = { onAppThemeModeChange(AppThemeMode.LIGHT) },
                testTag = "theme_mode_light_option",
            )
            Spacer(modifier = Modifier.height(8.dp))
            ThemeModeOptionCard(
                icon = Icons.Outlined.DarkMode,
                title = stringResource(R.string.appearance_dark),
                selected = appThemeMode == AppThemeMode.DARK,
                onClick = { onAppThemeModeChange(AppThemeMode.DARK) },
                testTag = "theme_mode_dark_option",
            )
            Spacer(modifier = Modifier.height(8.dp))
            ThemeModeOptionCard(
                icon = Icons.Outlined.SettingsBrightness,
                title = stringResource(R.string.appearance_system),
                selected = appThemeMode == AppThemeMode.SYSTEM,
                onClick = { onAppThemeModeChange(AppThemeMode.SYSTEM) },
                testTag = "theme_mode_system_option",
            )

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = colors.divider)
            Spacer(modifier = Modifier.height(14.dp))

            // Section: Izvor podataka
            Text(
                text = stringResource(R.string.data_section_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
            )
            Spacer(modifier = Modifier.height(10.dp))

            OptionCard(
                icon = Icons.Outlined.Memory,
                title = stringResource(R.string.data_source_mock),
                description = stringResource(R.string.data_source_mock_desc),
                selected = dataSourceMode == DataSourceMode.MOCK_DEV,
                onClick = { onDataSourceChange(DataSourceMode.MOCK_DEV) },
                testTag = "source_mock_option",
            )

            Spacer(modifier = Modifier.height(8.dp))

            OptionCard(
                icon = Icons.Outlined.CloudSync,
                title = stringResource(R.string.data_source_live),
                description = stringResource(R.string.data_source_live_desc),
                selected = dataSourceMode == DataSourceMode.BLINFO_LIVE,
                onClick = { onDataSourceChange(DataSourceMode.BLINFO_LIVE) },
                testTag = "source_live_option",
            )

            Spacer(modifier = Modifier.height(16.dp))
            HorizontalDivider(color = colors.divider)
            Spacer(modifier = Modifier.height(14.dp))

            SectionHeader(
                icon = Icons.Outlined.Layers,
                title = stringResource(R.string.map_layer_title),
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TileStyleChip(
                    label = stringResource(R.string.map_layer_light),
                    selected = mapTileStyle == MapTileStyle.CARTO_POSITRON,
                    onClick = { onMapTileStyleChange(MapTileStyle.CARTO_POSITRON) },
                    modifier = Modifier.weight(1f),
                    testTag = "tile_positron_chip",
                )
                TileStyleChip(
                    label = stringResource(R.string.map_layer_osm),
                    selected = mapTileStyle == MapTileStyle.OSM_STANDARD,
                    onClick = { onMapTileStyleChange(MapTileStyle.OSM_STANDARD) },
                    modifier = Modifier.weight(1f),
                    testTag = "tile_osm_chip",
                )
            }

            Spacer(modifier = Modifier.height(18.dp))
            HorizontalDivider(color = colors.divider)
            Spacer(modifier = Modifier.height(14.dp))

            // Section: O aplikaciji + discrete author signature "by darkom91"
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("about_section"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.about_section_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.about_app_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.author_signature),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("settings_author_signature"),
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(icon: ImageVector, title: String) {
    val colors = BlBusThemeTokens.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(17.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.textPrimary,
        )
    }
}

@Composable
private fun ThemeModeOptionCard(
    icon: ImageVector,
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.accentSoft else colors.surfaceElevated,
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.accent.copy(alpha = 0.14f) else colors.surface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) colors.accent else colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (selected) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) colors.accent else colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun OptionCard(
    icon: ImageVector,
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.accentSoft else colors.surfaceElevated,
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (selected) colors.accent.copy(alpha = 0.14f) else colors.surface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) colors.accent else colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = if (selected) Icons.Outlined.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (selected) colors.accent else colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun TileStyleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.accentSoft else colors.surfaceElevated,
        border = BorderStroke(1.dp, if (selected) colors.accent else colors.border),
        modifier = modifier
            .height(48.dp)
            .testTag(testTag),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) colors.accent else colors.textSecondary,
            )
        }
    }
}
