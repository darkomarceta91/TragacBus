package com.example.data.local

import android.content.Context
import com.example.data.model.AppThemeMode
import com.example.data.model.LineDisplayMode
import com.example.data.model.MapViewMode

/**
 * Lightweight local preference store for map presentation and appearance settings.
 * Defaults to [MapViewMode.MODE_2D], [LineDisplayMode.SELECTED], and [AppThemeMode.LIGHT].
 */
class MapPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getMapViewMode(): MapViewMode {
        val raw = prefs.getString(KEY_MAP_VIEW_MODE, MapViewMode.MODE_3D.name)
        return runCatching { MapViewMode.valueOf(raw ?: MapViewMode.MODE_3D.name) }
            .getOrDefault(MapViewMode.MODE_3D)
    }

    fun setMapViewMode(mode: MapViewMode) {
        prefs.edit().putString(KEY_MAP_VIEW_MODE, mode.name).apply()
    }

    fun getLineDisplayMode(): LineDisplayMode {
        val raw = prefs.getString(KEY_LINE_DISPLAY_MODE, LineDisplayMode.SELECTED.name)
        return when (raw) {
            "RELEVANT", LineDisplayMode.SELECTED.name -> LineDisplayMode.SELECTED
            LineDisplayMode.ALL.name -> LineDisplayMode.ALL
            else -> LineDisplayMode.SELECTED
        }
    }

    fun hasExplicitLineDisplayMode(): Boolean =
        prefs.contains(KEY_LINE_DISPLAY_MODE)

    fun setLineDisplayMode(mode: LineDisplayMode) {
        prefs.edit().putString(KEY_LINE_DISPLAY_MODE, mode.name).apply()
    }

    fun getSelectedLines(): Set<String> =
        prefs.getStringSet(KEY_SELECTED_LINES, emptySet())
            ?.map { it.trim().uppercase() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()

    fun setSelectedLines(lines: Set<String>) {
        val normalized = lines.map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()
        prefs.edit().putStringSet(KEY_SELECTED_LINES, normalized).apply()
    }

    fun isShowRouteLines(): Boolean =
        prefs.getBoolean(KEY_SHOW_ROUTE_LINES, true)

    fun setShowRouteLines(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_ROUTE_LINES, show).apply()
    }

    fun isShowStops(): Boolean =
        prefs.getBoolean(KEY_SHOW_STOPS, true)

    fun setShowStops(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_STOPS, show).apply()
    }

    fun isShowBuses(): Boolean =
        prefs.getBoolean(KEY_SHOW_BUSES, true)

    fun setShowBuses(show: Boolean) {
        prefs.edit().putBoolean(KEY_SHOW_BUSES, show).apply()
    }

    fun getAppThemeMode(): AppThemeMode {
        val raw = prefs.getString(KEY_APP_THEME_MODE, AppThemeMode.LIGHT.name)
        return runCatching { AppThemeMode.valueOf(raw ?: AppThemeMode.LIGHT.name) }
            .getOrDefault(AppThemeMode.LIGHT)
    }

    fun setAppThemeMode(mode: AppThemeMode) {
        prefs.edit().putString(KEY_APP_THEME_MODE, mode.name).apply()
    }

    fun isDebugModeEnabled(): Boolean =
        prefs.getBoolean(KEY_DEBUG_MODE_ENABLED, false)

    fun setDebugModeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEBUG_MODE_ENABLED, enabled).apply()
    }

    companion object {
        private const val PREFS_NAME = "bl_bus_map_prefs"
        private const val KEY_MAP_VIEW_MODE = "map_view_mode"
        private const val KEY_LINE_DISPLAY_MODE = "line_display_mode"
        private const val KEY_SELECTED_LINES = "selected_lines"
        private const val KEY_SHOW_ROUTE_LINES = "show_route_lines"
        private const val KEY_SHOW_STOPS = "show_stops"
        private const val KEY_SHOW_BUSES = "show_buses"
        private const val KEY_APP_THEME_MODE = "app_theme_mode"
        private const val KEY_DEBUG_MODE_ENABLED = "debug_mode_enabled"
    }
}
