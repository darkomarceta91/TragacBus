package com.example.service

import com.example.data.model.BusStop
import com.example.data.model.DestinationResult
import com.example.data.model.DestinationSource
import com.example.data.model.GeoCoord

/**
 * Combines instant local OSM bus stop matching with rate-limited Nominatim geocoding
 * so users get immediate suggestions while typing and full city-wide POI/address coverage.
 */
class DestinationSearchService(
    private val geocodingService: GeocodingService,
) {
    /**
     * Fast, zero-network local search over cached Banja Luka physical bus stops.
     */
    fun searchLocalStops(
        query: String,
        stops: List<BusStop>,
        originCoord: GeoCoord,
        limit: Int = 6,
    ): List<DestinationResult> {
        val q = query.trim().lowercase()
        val matching = if (q.isEmpty()) {
            stops
        } else {
            stops.filter { stop ->
                stop.name.lowercase().contains(q) ||
                    (stop.directionHint?.lowercase()?.contains(q) == true) ||
                    stop.lines.any { it.lowercase() == q }
            }
        }
        return matching
            .sortedBy { GeoMath.distanceMeters(originCoord, GeoCoord(it.lat, it.lon)) }
            .take(limit)
            .map { stop ->
                val addressParts = buildList {
                    stop.directionHint?.takeIf { it.isNotBlank() }?.let { add("Smjer: $it") }
                    if (stop.lines.isNotEmpty()) add("Linije: ${stop.lines.joinToString(", ")}")
                }
                DestinationResult(
                    id = "stop_${stop.id}",
                    name = stop.name,
                    address = addressParts.joinToString(" · ").ifBlank { "Autobuska stanica" },
                    lat = stop.lat,
                    lon = stop.lon,
                    locationType = "Stanica",
                    category = "transit",
                    source = DestinationSource.BUS_STOP,
                    stop = stop,
                )
            }
    }

    /**
     * Executes remote OpenStreetMap Nominatim search and merges nicely with local stop hits.
     */
    suspend fun searchDestinations(
        query: String,
        stops: List<BusStop>,
        originCoord: GeoCoord,
    ): List<DestinationResult> {
        val cleaned = query.trim()
        if (cleaned.length < 2) {
            return searchLocalStops(cleaned, stops, originCoord, limit = 12)
        }

        val remoteResults = geocodingService.searchBanjaLuka(cleaned, limit = 6)
        val localStops = searchLocalStops(cleaned, stops, originCoord, limit = 5)

        // Prioritize real places/POIs from geocoder first, followed by matching bus stops
        val combined = mutableListOf<DestinationResult>()
        combined.addAll(remoteResults)
        localStops.forEach { stopRes ->
            val tooCloseDuplicate = combined.any { existing ->
                existing.name.equals(stopRes.name, ignoreCase = true) &&
                    GeoMath.distanceMeters(
                        GeoCoord(existing.lat, existing.lon),
                        GeoCoord(stopRes.lat, stopRes.lon),
                    ) < 35.0
            }
            if (!tooCloseDuplicate) {
                combined.add(stopRes)
            }
        }
        return combined
    }
}
