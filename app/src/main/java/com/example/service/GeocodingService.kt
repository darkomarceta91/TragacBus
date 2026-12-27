package com.example.service

import com.example.data.model.DestinationResult
import com.example.data.model.DestinationSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.IOException

/**
 * Free OpenStreetMap Nominatim geocoder scoped to Banja Luka.
 * Respects Nominatim usage rules: custom User-Agent, >= 1.1s request spacing,
 * in-memory LRU cache, and no API key required.
 */
class GeocodingService(
    private val okHttpClient: OkHttpClient,
) {
    private val requestMutex = Mutex()
    private var lastRequestMs = 0L

    private val cache = object : LinkedHashMap<String, List<DestinationResult>>(40, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<DestinationResult>>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }

    suspend fun searchBanjaLuka(rawQuery: String, limit: Int = 6): List<DestinationResult> =
        withContext(Dispatchers.IO) {
            val cleaned = rawQuery.trim()
            if (cleaned.length < MIN_QUERY_LENGTH) return@withContext emptyList()

            val cacheKey = cleaned.lowercase()
            synchronized(cache) {
                cache[cacheKey]?.let { return@withContext it }
            }

            val normalized = normalizeQuery(cleaned)
            var results = executeThrottledSearch(normalized, limit)

            // Fallback: if multi-word local phrase (e.g. "Bingo Budžak") returned empty,
            // try querying the leading brand/object token inside Banja Luka bbox.
            if (results.isEmpty() && normalized.contains(" ")) {
                val firstToken = normalized.substringBefore(" ").trim()
                if (firstToken.length >= 4 && !firstToken.equals("banja", ignoreCase = true)) {
                    results = executeThrottledSearch(firstToken, limit)
                }
            }

            val ranked = results
                .distinctBy { "${it.name.lowercase()}_${(it.lat * 1000).toInt()}_${(it.lon * 1000).toInt()}" }
                .sortedByDescending { rankResult(it, cleaned) }
                .take(limit)

            synchronized(cache) {
                cache[cacheKey] = ranked
            }
            ranked
        }

    private suspend fun executeThrottledSearch(query: String, limit: Int): List<DestinationResult> {
        return requestMutex.withLock {
            val elapsed = System.currentTimeMillis() - lastRequestMs
            if (lastRequestMs > 0L && elapsed < MIN_REQUEST_INTERVAL_MS) {
                delay(MIN_REQUEST_INTERVAL_MS - elapsed)
            }
            lastRequestMs = System.currentTimeMillis()

            val fullQuery = if (query.contains("banja luka", ignoreCase = true) ||
                query.contains("banjaluka", ignoreCase = true)
            ) {
                query
            } else {
                "$query Banja Luka"
            }

            val url = NOMINATIM_BASE_URL.toHttpUrl().newBuilder()
                .addQueryParameter("q", fullQuery)
                .addQueryParameter("format", "jsonv2")
                .addQueryParameter("addressdetails", "1")
                .addQueryParameter("limit", (limit * 2).coerceAtMost(12).toString())
                .addQueryParameter("viewbox", BANJA_LUKA_VIEWBOX)
                .addQueryParameter("bounded", "1")
                .addQueryParameter("countrycodes", "ba")
                .addQueryParameter("accept-language", "bs,hr,en")
                .build()

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .get()
                .build()

            val startNs = System.nanoTime()
            try {
                okHttpClient.newCall(request).execute().use { response ->
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                    if (!response.isSuccessful) {
                        TransitPerfLogger.warn(
                            "HTTP nominatim status=${response.code} durationMs=${TransitPerfLogger.formatMs(elapsedMs)} thread=${TransitPerfLogger.currentThreadName()}"
                        )
                        return emptyList()
                    }
                    val body = response.body?.string().orEmpty()
                    TransitPerfLogger.info(
                        "HTTP nominatim OK durationMs=${TransitPerfLogger.formatMs(elapsedMs)} thread=${TransitPerfLogger.currentThreadName()} bytes=${body.length}"
                    )
                    if (body.isBlank()) return emptyList()
                    parseNominatimJson(body)
                }
            } catch (e: IOException) {
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                TransitPerfLogger.warn(
                    "HTTP nominatim IOException durationMs=${TransitPerfLogger.formatMs(elapsedMs)} thread=${TransitPerfLogger.currentThreadName()} err=${e.message}"
                )
                emptyList()
            } catch (e: Exception) {
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                TransitPerfLogger.warn(
                    "HTTP nominatim Exception durationMs=${TransitPerfLogger.formatMs(elapsedMs)} thread=${TransitPerfLogger.currentThreadName()} err=${e::class.simpleName}:${e.message}"
                )
                emptyList()
            }
        }
    }

    private fun parseNominatimJson(jsonText: String): List<DestinationResult> {
        val arr = JSONArray(jsonText)
        val out = mutableListOf<DestinationResult>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val lat = obj.optString("lat").toDoubleOrNull() ?: continue
            val lon = obj.optString("lon").toDoubleOrNull() ?: continue
            val placeId = obj.optString("place_id", "${lat}_${lon}")
            val displayName = obj.optString("display_name")
            val rawName = obj.optString("name").takeIf { it.isNotBlank() }
                ?: displayName.substringBefore(",").trim()
            if (rawName.isBlank()) continue

            val category = obj.optString("category").takeIf { it.isNotBlank() }
            val type = obj.optString("type").takeIf { it.isNotBlank() }
            val addrObj = obj.optJSONObject("address")
            val shortAddress = buildShortAddress(addrObj, displayName, rawName)

            out.add(
                DestinationResult(
                    id = "osm_$placeId",
                    name = rawName,
                    address = shortAddress,
                    lat = lat,
                    lon = lon,
                    locationType = mapReadableType(category, type),
                    category = category,
                    source = DestinationSource.GEOCODED_OSM,
                )
            )
        }
        return out
    }

    private fun buildShortAddress(
        addrObj: org.json.JSONObject?,
        displayName: String,
        primaryName: String,
    ): String {
        if (addrObj != null) {
            val road = addrObj.optString("road")
            val house = addrObj.optString("house_number")
            val quarter = addrObj.optString("quarter")
                .ifBlank { addrObj.optString("suburb") }
                .ifBlank { addrObj.optString("neighbourhood") }
            val parts = mutableListOf<String>()
            if (road.isNotBlank()) {
                parts.add(if (house.isNotBlank()) "$road $house" else road)
            }
            if (quarter.isNotBlank() && !quarter.equals(primaryName, ignoreCase = true)) {
                parts.add(quarter)
            }
            if (parts.isNotEmpty()) return parts.joinToString(", ")
        }
        return displayName.split(",")
            .drop(1)
            .take(2)
            .joinToString(",") { it.trim() }
            .ifBlank { "Banja Luka" }
    }

    private fun normalizeQuery(raw: String): String {
        val lower = raw.lowercase()
        return when {
            lower == "ukc" || lower.startsWith("ukc ") ->
                "Univerzitetski klinički centar"
            lower == "kc" || lower.startsWith("kc ") ->
                "Klinički centar"
            lower.contains("delta") && !lower.contains("planet") ->
                "Delta Planet"
            lower == "boska" ->
                "Robna kuća Boska"
            lower.contains("bingo") && lower.contains("budžak") ->
                "Bingo"
            lower.contains("bingo") && lower.contains("budzak") ->
                "Bingo"
            else -> raw
        }
    }

    private fun rankResult(result: DestinationResult, query: String): Int {
        var score = 0
        val qLower = query.lowercase()
        val nLower = result.name.lowercase()
        if (nLower == qLower) score += 40
        else if (nLower.startsWith(qLower)) score += 20
        else if (nLower.contains(qLower)) score += 10

        when (result.category) {
            "place" -> score += 35
            "amenity" -> when (result.locationType) {
                "Bolnica", "Škola", "Fakultet", "Autobuska stanica" -> score += 30
                "Autopraonica" -> score -= 25
                else -> score += 10
            }
            "shop" -> when (result.locationType) {
                "Tržni centar" -> score += 28
                "Prodavnica", "Supermarket" -> score += 20
                else -> score += 12
            }
            "highway", "building" -> score += 8
        }
        return score
    }

    private fun mapReadableType(category: String?, type: String?): String? {
        return when (type) {
            "hospital", "clinic" -> "Bolnica"
            "school" -> "Škola"
            "university", "college" -> "Fakultet"
            "mall" -> "Tržni centar"
            "supermarket", "department_store", "convenience" -> "Prodavnica"
            "quarter", "suburb", "neighbourhood" -> "Naselje"
            "bus_station" -> "Autobuska stanica"
            "bus_stop" -> "Stanica"
            "pharmacy" -> "Apoteka"
            "park" -> "Park"
            "car_wash" -> "Autopraonica"
            "residential", "primary", "secondary", "tertiary" -> "Ulica"
            else -> when (category) {
                "place" -> "Naselje"
                "highway" -> "Ulica"
                else -> null
            }
        }
    }

    companion object {
        private const val NOMINATIM_BASE_URL = "https://nominatim.openstreetmap.org/search"
        // West, North, East, South bounding box covering greater Banja Luka
        private const val BANJA_LUKA_VIEWBOX = "17.05,44.88,17.32,44.68"
        private const val USER_AGENT = "BLBusAndroidApp/1.0 (Banja Luka Public Transit)"
        private const val MIN_QUERY_LENGTH = 2
        private const val MIN_REQUEST_INTERVAL_MS = 1100L
        private const val MAX_CACHE_ENTRIES = 40
    }
}
