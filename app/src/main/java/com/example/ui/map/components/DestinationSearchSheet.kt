package com.example.ui.map.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DirectionsBus
import androidx.compose.material.icons.outlined.LocalHospital
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LocationCity
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.data.local.SavedDestination
import com.example.data.model.DestinationResult
import com.example.data.model.DestinationSource
import com.example.data.model.GeoCoord
import com.example.service.GeoMath
import com.example.ui.map.LocationPickerTarget
import com.example.ui.theme.BlBusThemeTokens

/**
 * Full destination & origin search sheet combining instant cached OSM bus stops
 * with debounced, rate-limited OpenStreetMap Nominatim geocoding for Banja Luka.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DestinationSearchSheet(
    target: LocationPickerTarget,
    query: String,
    results: List<DestinationResult>,
    isSearching: Boolean,
    originCoord: GeoCoord,
    onQueryChange: (String) -> Unit,
    onUseMyLocation: () -> Unit,
    onUseBoskaCenter: () -> Unit,
    onSelectResult: (DestinationResult) -> Unit,
    onDismiss: () -> Unit,
    recentDestinations: List<SavedDestination> = emptyList(),
    favoriteDestinations: List<SavedDestination> = emptyList(),
    onSelectSaved: ((SavedDestination) -> Unit)? = null,
    onRemoveRecent: ((String) -> Unit)? = null,
    onToggleFavorite: ((DestinationResult) -> Unit)? = null,
    onRenameFavorite: ((String, String) -> Unit)? = null,
    onRemoveFavorite: ((String) -> Unit)? = null,
) {
    val colors = BlBusThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var renameTarget by remember { mutableStateOf<SavedDestination?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    val isMatchedFavorite: (id: String, stopId: String?, name: String, lat: Double, lon: Double) -> Boolean =
        remember(favoriteDestinations) {
            { id, stopId, name, lat, lon ->
                val normName = name.trim().lowercase()
                favoriteDestinations.any { fav ->
                    if (id.isNotBlank() && fav.id == id) return@any true
                    val hasFavStop = !fav.stopId.isNullOrBlank()
                    val hasCandStop = !stopId.isNullOrBlank()
                    if (hasFavStop && hasCandStop) return@any fav.stopId == stopId
                    if (normName.isNotEmpty() && fav.name.trim().lowercase() == normName) {
                        val d = com.example.service.GeoMath.distanceMeters(
                            com.example.data.model.GeoCoord(fav.lat, fav.lon),
                            com.example.data.model.GeoCoord(lat, lon),
                        )
                        if (d <= 25.0) return@any true
                    }
                    false
                }
            }
        }

    renameTarget?.let { targetFav ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = colors.surface,
            title = {
                Text(
                    text = stringResource(R.string.dest_rename_dialog_title),
                    color = colors.textPrimary,
                )
            },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.dest_rename_hint),
                            color = colors.textSecondary,
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dest_rename_input"),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameFavorite?.invoke(targetFav.id, renameDraft)
                        renameTarget = null
                    },
                    modifier = Modifier.testTag("dest_rename_save_button"),
                ) {
                    Text(
                        text = stringResource(R.string.dest_rename_save),
                        color = colors.accent,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { renameTarget = null },
                    modifier = Modifier.testTag("dest_rename_cancel_button"),
                ) {
                    Text(
                        text = stringResource(R.string.dest_rename_cancel),
                        color = colors.textSecondary,
                    )
                }
            },
        )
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
                .padding(bottom = 24.dp)
                .testTag("destination_search_sheet"),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (target == LocationPickerTarget.ORIGIN) {
                        stringResource(R.string.picker_origin_title)
                    } else {
                        stringResource(R.string.dest_search_title)
                    },
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = colors.textPrimary,
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("dest_search_close_button"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_close),
                        tint = colors.textSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = {
                    Text(
                        text = stringResource(R.string.dest_search_placeholder),
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textSecondary,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = null,
                        tint = colors.accent,
                    )
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.action_clear_filter),
                                tint = colors.textSecondary,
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
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dest_search_input"),
            )

            if (isSearching) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    color = colors.accent,
                    trackColor = colors.surfaceElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
            } else {
                Spacer(modifier = Modifier.height(6.dp))
                if (query.trim().length < 2 && target == LocationPickerTarget.DESTINATION) {
                    Text(
                        text = stringResource(R.string.dest_search_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
            }

            if (target == LocationPickerTarget.ORIGIN && query.isBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                QuickOriginTile(
                    icon = Icons.Outlined.MyLocation,
                    title = stringResource(R.string.picker_use_my_location),
                    subtitle = stringResource(R.string.picker_use_my_location_sub),
                    accentColor = colors.accent,
                    onClick = onUseMyLocation,
                    testTag = "dest_use_my_location",
                )
                Spacer(modifier = Modifier.height(8.dp))
                QuickOriginTile(
                    icon = Icons.Outlined.LocationCity,
                    title = stringResource(R.string.picker_use_boska_center),
                    subtitle = stringResource(R.string.picker_use_boska_center_sub),
                    accentColor = colors.live,
                    onClick = onUseBoskaCenter,
                    testTag = "dest_use_boska_center",
                )
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = colors.divider)
            }

            Spacer(modifier = Modifier.height(8.dp))

            val showSavedSections = target == LocationPickerTarget.DESTINATION &&
                query.isBlank() &&
                (favoriteDestinations.isNotEmpty() || recentDestinations.isNotEmpty())

            if (results.isEmpty() && !isSearching && !showSavedSections) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.dest_search_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 390.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    if (showSavedSections && favoriteDestinations.isNotEmpty()) {
                        item(key = "header_favorites") {
                            Text(
                                text = stringResource(R.string.dest_favorites_title),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = colors.accent,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                                    .testTag("dest_favorites_header"),
                            )
                        }
                        items(favoriteDestinations, key = { "fav_${it.id}" }) { fav ->
                            SavedDestinationRow(
                                item = fav,
                                isFavorite = true,
                                originCoord = originCoord,
                                onSelect = {
                                    if (onSelectSaved != null) {
                                        onSelectSaved(fav)
                                    } else {
                                        onSelectResult(fav.toDestinationResult())
                                    }
                                },
                                onRename = if (onRenameFavorite != null) {
                                    {
                                        renameTarget = fav
                                        renameDraft = fav.customLabel ?: fav.name
                                    }
                                } else null,
                                onToggleOrRemove = {
                                    if (onRemoveFavorite != null) {
                                        onRemoveFavorite(fav.id)
                                    } else {
                                        onToggleFavorite?.invoke(fav.toDestinationResult())
                                    }
                                },
                            )
                            HorizontalDivider(
                                color = colors.divider,
                                modifier = Modifier.padding(start = 58.dp, end = 8.dp),
                            )
                        }
                    }

                    if (showSavedSections && recentDestinations.isNotEmpty()) {
                        item(key = "header_recents") {
                            Text(
                                text = stringResource(R.string.dest_recents_title),
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = colors.textSecondary,
                                modifier = Modifier
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                                    .testTag("dest_recents_header"),
                            )
                        }
                        items(recentDestinations, key = { "rec_${it.id}" }) { rec ->
                            val isFav = isMatchedFavorite(rec.id, rec.stopId, rec.name, rec.lat, rec.lon)
                            SavedDestinationRow(
                                item = rec,
                                isFavorite = false,
                                isMarkedFavorite = isFav,
                                originCoord = originCoord,
                                onSelect = {
                                    if (onSelectSaved != null) {
                                        onSelectSaved(rec)
                                    } else {
                                        onSelectResult(rec.toDestinationResult())
                                    }
                                },
                                onStarClick = if (onToggleFavorite != null) {
                                    { onToggleFavorite(rec.toDestinationResult()) }
                                } else null,
                                onToggleOrRemove = { onRemoveRecent?.invoke(rec.id) },
                            )
                            HorizontalDivider(
                                color = colors.divider,
                                modifier = Modifier.padding(start = 58.dp, end = 8.dp),
                            )
                        }
                    }

                    if (results.isNotEmpty() && showSavedSections) {
                        item(key = "spacer_results") {
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                    }
                    items(results, key = { it.id }) { item ->
                        val distanceM = GeoMath.distanceMeters(
                            originCoord,
                            GeoCoord(item.lat, item.lon),
                        )
                        val distanceText = if (distanceM < 1000.0) {
                            stringResource(R.string.picker_distance_meters, distanceM.toInt())
                        } else {
                            stringResource(R.string.picker_distance_km, distanceM / 1000.0)
                        }
                        val icon = iconForDestination(item)
                        val isBusStop = item.source == DestinationSource.BUS_STOP
                        val tint = if (isBusStop) colors.accent else colors.live
                        val bg = if (isBusStop) colors.accentSoft else colors.liveBg

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onSelectResult(item) }
                                .padding(horizontal = 8.dp, vertical = 12.dp)
                                .testTag("dest_result_row_${item.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(bg),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val subtitle = buildString {
                                    if (!item.locationType.isNullOrBlank()) {
                                        append(item.locationType)
                                        if (item.address.isNotBlank()) append(" · ")
                                    }
                                    append(item.address)
                                }
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = distanceText,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.textSecondary,
                                )
                            }
                            if (target == LocationPickerTarget.DESTINATION && onToggleFavorite != null) {
                                val isFav = isMatchedFavorite(item.id, item.stop?.id, item.name, item.lat, item.lon)
                                IconButton(
                                    onClick = { onToggleFavorite(item) },
                                    modifier = Modifier.testTag("dest_fav_toggle_${item.id}"),
                                ) {
                                    Icon(
                                        imageVector = if (isFav) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                                        contentDescription = stringResource(
                                            if (isFav) R.string.dest_remove_favorite else R.string.dest_save_favorite,
                                        ),
                                        tint = if (isFav) colors.warning else colors.textSecondary,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                        if (item != results.last()) {
                            HorizontalDivider(
                                color = colors.divider,
                                modifier = Modifier.padding(start = 58.dp, end = 8.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedDestinationRow(
    item: SavedDestination,
    isFavorite: Boolean,
    isMarkedFavorite: Boolean = isFavorite,
    originCoord: GeoCoord,
    onSelect: () -> Unit,
    onRename: (() -> Unit)? = null,
    onStarClick: (() -> Unit)? = null,
    onToggleOrRemove: () -> Unit,
) {
    val colors = BlBusThemeTokens.colors
    val distanceM = GeoMath.distanceMeters(originCoord, GeoCoord(item.lat, item.lon))
    val distanceText = if (distanceM < 1000.0) {
        stringResource(R.string.picker_distance_meters, distanceM.toInt())
    } else {
        stringResource(R.string.picker_distance_km, distanceM / 1000.0)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onSelect)
            .padding(horizontal = 8.dp, vertical = 8.dp)
            .testTag(if (isFavorite) "dest_fav_row_${item.id}" else "dest_recent_row_${item.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(if (isFavorite) colors.warningBg else colors.surfaceElevated),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isFavorite) Icons.Rounded.Star else Icons.Outlined.History,
                contentDescription = null,
                tint = if (isFavorite) colors.warning else colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.displayName,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val sub = buildString {
                if (!item.customLabel.isNullOrBlank() && item.customLabel != item.name) {
                    append(item.name)
                    if (item.address.isNotBlank()) append(" · ")
                }
                if (item.address.isNotBlank()) append(item.address)
                if (isNotEmpty()) append(" · ")
                append(distanceText)
            }
            Text(
                text = sub,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isFavorite && onRename != null) {
            IconButton(
                onClick = onRename,
                modifier = Modifier.testTag("dest_fav_rename_${item.id}"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = stringResource(R.string.dest_rename_favorite),
                    tint = colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else if (!isFavorite && onStarClick != null) {
            IconButton(
                onClick = onStarClick,
                modifier = Modifier.testTag("dest_recent_star_${item.id}"),
            ) {
                Icon(
                    imageVector = if (isMarkedFavorite) Icons.Rounded.Star else Icons.Outlined.StarOutline,
                    contentDescription = stringResource(
                        if (isMarkedFavorite) R.string.dest_remove_favorite else R.string.dest_save_favorite,
                    ),
                    tint = if (isMarkedFavorite) colors.warning else colors.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        IconButton(
            onClick = onToggleOrRemove,
            modifier = Modifier.testTag(
                if (isFavorite) "dest_fav_remove_${item.id}" else "dest_recent_remove_${item.id}",
            ),
        ) {
            Icon(
                imageVector = if (isFavorite) Icons.Outlined.DeleteOutline else Icons.Outlined.Close,
                contentDescription = stringResource(
                    if (isFavorite) R.string.dest_remove_favorite else R.string.dest_remove_recent_cd,
                ),
                tint = colors.textMuted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

private fun iconForDestination(item: DestinationResult): ImageVector {
    if (item.source == DestinationSource.BUS_STOP) return Icons.Outlined.DirectionsBus
    return when (item.locationType) {
        "Bolnica", "Apoteka" -> Icons.Outlined.LocalHospital
        "Škola", "Fakultet" -> Icons.Outlined.School
        "Tržni centar", "Prodavnica" -> Icons.Outlined.Storefront
        "Naselje" -> Icons.Outlined.LocationCity
        "Autobuska stanica" -> Icons.Outlined.DirectionsBus
        "Ulica" -> Icons.Outlined.LocationOn
        else -> Icons.Outlined.Place
    }
}

@Composable
private fun QuickOriginTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentColor: Color,
    onClick: () -> Unit,
    testTag: String,
) {
    val colors = BlBusThemeTokens.colors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(accentColor.copy(alpha = if (colors.isDark) 0.16f else 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(19.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.textPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        }
    }
}
