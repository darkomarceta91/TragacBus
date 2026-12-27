package com.example.service

import com.example.data.model.BusRoute
import com.example.data.model.GeoCoord
import com.example.data.model.RouteMatchCandidate

/**
 * Analyzes cached Banja Luka routes to identify which lines genuinely serve a destination.
 * Never selects a route purely by geometric proximity — requires a physical alighting stop
 * within walkable distance so passengers can actually get off there.
 */
class RouteAnalysisService {

    fun findCandidateRoutes(
        destination: GeoCoord,
        routes: List<BusRoute>,
        maxAlightingWalkMeters: Double = MAX_ALIGHTING_STOP_DISTANCE_M,
    ): List<RouteMatchCandidate> {
        val candidates = mutableListOf<RouteMatchCandidate>()

        routes.forEach { route ->
            if (route.stops.isEmpty()) return@forEach

            // 1. Find the closest physical stops on this route to the destination.
            //    Include opposite-side siblings within OPPOSITE_ALIGHTING_WINDOW_M so a stop
            //    across the street near the destination never flips the boarding-side check!
            val sortedStops = route.stops
                .map { stop -> stop to GeoMath.distanceMeters(destination, GeoCoord(stop.lat, stop.lon)) }
                .sortedBy { it.second }
            val (nearestStop, stopDist) = sortedStops.firstOrNull() ?: return@forEach
            if (stopDist > maxAlightingWalkMeters) return@forEach

            val candidateAlightingStops = sortedStops
                .filter { (_, d) -> d <= maxAlightingWalkMeters && d <= stopDist + OPPOSITE_ALIGHTING_WINDOW_M }
                .take(MAX_ALIGHTING_CANDIDATES)
                .map { it.first }

            // 2. Also measure closest distance from the route's OSM geometry for extra context
            var minGeomDist = Double.MAX_VALUE
            var bestDirectionHint: String? = nearestStop.directionHint
            val stopCoord = GeoCoord(nearestStop.lat, nearestStop.lon)

            route.ways.forEach { seg ->
                val proj = GeoMath.projectOntoPolyline(seg.points, destination)
                if (proj.crossTrackMeters < minGeomDist) {
                    minGeomDist = proj.crossTrackMeters
                }
                if (bestDirectionHint == null) {
                    val stopProj = GeoMath.projectOntoPolyline(seg.points, stopCoord)
                    if (stopProj.crossTrackMeters <= CORRIDOR_TOLERANCE_M && !seg.directionHint.isNullOrBlank()) {
                        bestDirectionHint = seg.directionHint
                    }
                }
            }

            candidates.add(
                RouteMatchCandidate(
                    route = route,
                    alightingStop = nearestStop,
                    distanceToDestinationMeters = stopDist,
                    geometryDistanceMeters = if (minGeomDist == Double.MAX_VALUE) stopDist else minGeomDist,
                    directionHint = bestDirectionHint,
                    candidateAlightingStops = candidateAlightingStops,
                )
            )
        }

        return candidates.sortedBy { it.distanceToDestinationMeters }
    }

    companion object {
        private const val MAX_ALIGHTING_STOP_DISTANCE_M = 1100.0
        private const val CORRIDOR_TOLERANCE_M = 120.0
        private const val OPPOSITE_ALIGHTING_WINDOW_M = 120.0
        private const val MAX_ALIGHTING_CANDIDATES = 3
    }
}
