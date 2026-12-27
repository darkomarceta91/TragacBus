package com.example.data.local

import android.content.Context
import com.example.data.model.DestinationResult
import com.example.data.model.DestinationSource
import com.example.data.model.GeoCoord
import com.example.service.GeoMath
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local-only persistence for recent successfully selected destinations and user-saved favorites.
 * Stored purely in SharedPreferences as JSON — no cloud account, no Firebase, no movement history.
 *
 * Guarantees:
 * - Persists stable ID, name, custom label (for favorites), address, coordinates, location type,
 *   source, and optional physical stop ID.
 * - Deduplicates recents/favorites by stable ID or matching close coordinates (~25 m) + normalized name.
 * - Keeps recents ordered newest-first, capped at [MAX_RECENTS].
 * - Never records failed searches.
 */
data class SavedDestination(
    val id: String,
    val name: String,
    val address: String,
    val lat: Double,
    val lon: Double,
    val source: DestinationSource = DestinationSource.GEOCODED_OSM,
    val locationType: String? = null,
    val stopId: String? = null,
    val customLabel: String? = null,
    val savedAtMs: Long = System.currentTimeMillis(),
) {
    val displayName: String
        get() = customLabel?.takeIf { it.isNotBlank() } ?: name

    fun toDestinationResult(): DestinationResult = DestinationResult(
        id = id,
        name = displayName,
        address = address,
        lat = lat,
        lon = lon,
        source = source,
        locationType = locationType,
        stop = null,
    )

    companion object {
        fun fromDestinationResult(
            result: DestinationResult,
            customLabel: String? = null,
            nowMs: Long = System.currentTimeMillis(),
        ): SavedDestination = SavedDestination(
            id = result.id.ifBlank { "${result.lat}_${result.lon}" },
            name = result.name.trim(),
            address = result.address.trim(),
            lat = result.lat,
            lon = result.lon,
            source = result.source,
            locationType = result.locationType,
            stopId = result.stop?.id,
            customLabel = customLabel?.trim()?.takeIf { it.isNotEmpty() },
            savedAtMs = nowMs,
        )
    }
}

class DestinationHistoryStore(
    context: Context,
    private val prefsName: String = PREFS_NAME,
    private val maxRecents: Int = MAX_RECENTS,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() },
) {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    fun getRecents(): List<SavedDestination> = readList(KEY_RECENTS)

    fun getFavorites(): List<SavedDestination> = readList(KEY_FAVORITES)

    fun recordRecent(result: DestinationResult): List<SavedDestination> {
        val candidate = SavedDestination.fromDestinationResult(result, nowMs = nowMsProvider())
        val existing = readList(KEY_RECENTS)
        val filtered = existing.filterNot { isSameDestination(it, candidate) }
        val updated = (listOf(candidate) + filtered).take(maxRecents)
        writeList(KEY_RECENTS, updated)
        return updated
    }

    fun removeRecent(id: String): List<SavedDestination> {
        val updated = readList(KEY_RECENTS).filterNot { it.id == id }
        writeList(KEY_RECENTS, updated)
        return updated
    }

    fun saveFavorite(
        result: DestinationResult,
        customLabel: String? = null,
    ): List<SavedDestination> {
        val candidate = SavedDestination.fromDestinationResult(
            result = result,
            customLabel = customLabel,
            nowMs = nowMsProvider(),
        )
        val existing = readList(KEY_FAVORITES)
        val previous = existing.firstOrNull { isSameDestination(it, candidate) }
        val merged = if (previous != null && candidate.customLabel.isNullOrBlank()) {
            candidate.copy(customLabel = previous.customLabel)
        } else {
            candidate
        }
        val filtered = existing.filterNot { isSameDestination(it, candidate) }
        val updated = listOf(merged) + filtered
        writeList(KEY_FAVORITES, updated)
        return updated
    }

    fun renameFavorite(id: String, newLabel: String): List<SavedDestination> {
        val trimmed = newLabel.trim()
        val updated = readList(KEY_FAVORITES).map { fav ->
            if (fav.id == id) {
                fav.copy(customLabel = trimmed.takeIf { it.isNotEmpty() })
            } else {
                fav
            }
        }
        writeList(KEY_FAVORITES, updated)
        return updated
    }

    fun removeFavorite(id: String): List<SavedDestination> {
        val updated = readList(KEY_FAVORITES).filterNot { it.id == id }
        writeList(KEY_FAVORITES, updated)
        return updated
    }

    fun isFavorite(result: DestinationResult): Boolean {
        val candidate = SavedDestination.fromDestinationResult(result)
        return readList(KEY_FAVORITES).any { isSameDestination(it, candidate) }
    }

    fun isSameDestination(a: SavedDestination, b: SavedDestination): Boolean {
        if (a.id.isNotBlank() && a.id == b.id) return true
        val hasStopA = !a.stopId.isNullOrBlank()
        val hasStopB = !b.stopId.isNullOrBlank()
        if (hasStopA && hasStopB) {
            return a.stopId == b.stopId
        }
        val nameA = a.name.trim().lowercase()
        val nameB = b.name.trim().lowercase()
        if (nameA == nameB && nameA.isNotEmpty()) {
            val d = GeoMath.distanceMeters(GeoCoord(a.lat, a.lon), GeoCoord(b.lat, b.lon))
            if (d <= DEDUPE_DISTANCE_METERS) return true
        }
        return false
    }

    private fun readList(key: String): List<SavedDestination> {
        val raw = prefs.getString(key, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val srcRaw = obj.optString("source", DestinationSource.GEOCODED_OSM.name)
                    val src = runCatching { DestinationSource.valueOf(srcRaw) }
                        .getOrDefault(DestinationSource.GEOCODED_OSM)
                    add(
                        SavedDestination(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            address = obj.optString("address", ""),
                            lat = obj.getDouble("lat"),
                            lon = obj.getDouble("lon"),
                            source = src,
                            locationType = obj.optString("locationType").takeIf { it.isNotBlank() },
                            stopId = obj.optString("stopId").takeIf { it.isNotBlank() },
                            customLabel = obj.optString("customLabel").takeIf { it.isNotBlank() },
                            savedAtMs = obj.optLong("savedAtMs", 0L),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeList(key: String, list: List<SavedDestination>) {
        val arr = JSONArray()
        list.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("name", item.name)
                    put("address", item.address)
                    put("lat", item.lat)
                    put("lon", item.lon)
                    put("source", item.source.name)
                    if (!item.locationType.isNullOrBlank()) put("locationType", item.locationType)
                    if (!item.stopId.isNullOrBlank()) put("stopId", item.stopId)
                    if (!item.customLabel.isNullOrBlank()) put("customLabel", item.customLabel)
                    put("savedAtMs", item.savedAtMs)
                }
            )
        }
        prefs.edit().putString(key, arr.toString()).commit()
    }

    companion object {
        const val PREFS_NAME = "bl_bus_destinations_prefs"
        private const val KEY_RECENTS = "recent_destinations_json"
        private const val KEY_FAVORITES = "favorite_destinations_json"
        const val MAX_RECENTS = 20
        private const val DEDUPE_DISTANCE_METERS = 25.0
    }
}
