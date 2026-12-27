package com.example.service

import com.example.data.model.BusStop
import com.example.data.model.GeoCoord
import com.example.data.model.TransferConnection
import com.example.data.model.WalkingSource

/**
 * Discovers physically practical transfer connections between different bus lines.
 *
 * Rules:
 * - Never considers two stops identical purely because their names match; always uses coordinates.
 * - Uses [WalkingDirectionsService] so walking paths follow mapped street/pedestrian corridors.
 * - Checks whether the target line actually advances the passenger closer to the destination.
 * - Enforces configurable transfer walking threshold (default 300 m, extended fallback when requested).
 */
class TransferDiscoveryService(
    private val walkingDirectionsService: WalkingDirectionsService,
) {

    fun findTransfersFromStop(
        fromStop: BusStop,
        fromLineCode: String,
        allStops: List<BusStop>,
        destination: GeoCoord,
        graph: TransitGraphService.TransitGraph,
        maxWalkMeters: Double = DEFAULT_MAX_TRANSFER_WALK_M,
        defaultThresholdMeters: Double = DEFAULT_MAX_TRANSFER_WALK_M,
        blockedStopPairs: Set<Pair<String, String>> = emptySet(),
    ): List<TransferConnection> {
        val fromCoord = GeoCoord(fromStop.lat, fromStop.lon)
        val distFromCurrentToDest = GeoMath.distanceMeters(fromCoord, destination)
        val connections = ArrayList<TransferConnection>()

        // Verify that fromLine actually reaches fromStop in the transit graph
        if (graph.incomingEdges.isNotEmpty() && !graph.hasIncomingOnLine(fromStop.id, fromLineCode)) {
            return emptyList()
        }

        allStops.forEach { targetStop ->
            // Skip explicitly blocked/unwalkable pairs (either direction)
            if ((fromStop.id to targetStop.id) in blockedStopPairs ||
                (targetStop.id to fromStop.id) in blockedStopPairs
            ) {
                return@forEach
            }

            // Candidate lines at targetStop must differ from current line and actually depart from targetStop
            val candidateLines = targetStop.lines.filter {
                it != fromLineCode && it in graph.routesByCode && graph.hasOutgoingOnLine(targetStop.id, it)
            }
            if (candidateLines.isEmpty()) return@forEach

            val targetCoord = GeoCoord(targetStop.lat, targetStop.lon)
            val straightDist = GeoMath.distanceMeters(fromCoord, targetCoord)
            // Fast pre-filter before running Dijkstra walking path
            if (straightDist > maxWalkMeters) return@forEach

            // Strict physical identity check: NEVER treat two distinct stop IDs across the street
            // (e.g., 14 m or 21 m apart) as the exact same platform!
            val isSamePhysicalStop = (fromStop.id.isNotBlank() && fromStop.id == targetStop.id) ||
                straightDist < SAME_COORDINATE_EPSILON_M

            val walkingLeg = if (isSamePhysicalStop) {
                walkingDirectionsService.buildWalkingLeg(fromCoord, targetCoord, checkCrossRoadHint = false).copy(
                    distanceMeters = 0.0,
                    durationMinutes = 0,
                    source = WalkingSource.STREET_NETWORK_OSM,
                    reliability = com.example.data.model.DataReliability.VERIFIED,
                    isConfirmedPath = true,
                    note = "Presjedanje na istoj stanici",
                )
            } else {
                walkingDirectionsService.buildWalkingLeg(
                    from = fromCoord,
                    to = targetCoord,
                    checkCrossRoadHint = true,
                )
            }

            // Reject if true street/pedestrian walking distance exceeds the allowed threshold
            if (walkingLeg.distanceMeters > maxWalkMeters) return@forEach

            val exceedsDefault = walkingLeg.distanceMeters > defaultThresholdMeters

            candidateLines.forEach { targetLine ->
                // Verify targetLine actually departs from targetStop in the transit graph
                if (!graph.hasOutgoingOnLine(targetStop.id, targetLine)) return@forEach

                // Progress check: does targetLine have an outgoing reachable stop that gets closer to destination?
                val makesProgress = lineMakesProgressToward(
                    startStopId = targetStop.id,
                    lineCode = targetLine,
                    currentDistToDest = distFromCurrentToDest,
                    destination = destination,
                    graph = graph,
                )
                if (!makesProgress) return@forEach

                val bufferMinutes = if (isSamePhysicalStop) {
                    SAME_STOP_TRANSFER_BUFFER_MIN
                } else {
                    walkingLeg.durationMinutes + CROSS_STOP_BOARDING_BUFFER_MIN
                }

                val crossWarning = !isSamePhysicalStop && walkingLeg.crossesMajorRoadHint
                val reasonNote = when {
                    isSamePhysicalStop -> "Presjedanje na istoj stanici"
                    crossWarning -> "Provjeri pješački prelaz preko saobraćajnice"
                    exceedsDefault -> "Duža pješačka veza (${walkingLeg.distanceMeters.toInt()} m)"
                    walkingLeg.source == WalkingSource.STREET_NETWORK_OSM -> "Potvrđena pješačka veza"
                    walkingLeg.source == WalkingSource.ROUTE_CORRIDOR_ESTIMATE -> "Pješačenje duž mapirane ulice"
                    else -> "Okvirna pješačka procjena — putanja nije potvrđena"
                }

                connections.add(
                    TransferConnection(
                        fromStop = fromStop,
                        toStop = targetStop,
                        fromLineCode = fromLineCode,
                        toLineCode = targetLine,
                        walkingLeg = walkingLeg,
                        isSamePhysicalStop = isSamePhysicalStop,
                        isPractical = true,
                        exceedsDefaultThreshold = exceedsDefault,
                        crossesMajorRoadWarning = crossWarning,
                        transferBufferMinutes = bufferMinutes,
                        reasonNote = reasonNote,
                    )
                )
            }
        }

        // Sort best practical transfers first (same physical stop, confirmed walk, shorter walk)
        return connections.sortedWith(
            compareBy<TransferConnection> { !it.isSamePhysicalStop }
                .thenBy { it.exceedsDefaultThreshold }
                .thenBy { !it.walkingLeg.isConfirmedPath }
                .thenBy { it.walkingLeg.distanceMeters }
        )
    }

    /**
     * Checks whether boarding [lineCode] at [startStopId] has at least one connected stop
     * strictly closer to [destination] than the current transfer point (avoids pointless loops/backtracking).
     */
    private fun lineMakesProgressToward(
        startStopId: String,
        lineCode: String,
        currentDistToDest: Double,
        destination: GeoCoord,
        graph: TransitGraphService.TransitGraph,
    ): Boolean {
        val visited = HashSet<String>()
        val queue = ArrayDeque<String>()
        queue.addLast(startStopId)
        visited.add(startStopId)
        var hops = 0
        while (queue.isNotEmpty() && hops < MAX_PROGRESS_CHECK_NODES) {
            val u = queue.removeFirst()
            hops++
            val edges = graph.getOutgoing(u)
            for (edge in edges) {
                if (edge.routeCode != lineCode) continue
                val v = edge.toStopId
                if (!visited.add(v)) continue
                val stop = graph.stopsById[v] ?: continue
                val d = GeoMath.distanceMeters(GeoCoord(stop.lat, stop.lon), destination)
                if (d < currentDistToDest - MIN_PROGRESS_METERS) return true
                queue.addLast(v)
            }
        }
        return false
    }

    companion object {
        const val DEFAULT_MAX_TRANSFER_WALK_M = 300.0
        const val EXTENDED_MAX_TRANSFER_WALK_M = 550.0
        private const val SAME_COORDINATE_EPSILON_M = 3.0 // Practically identical coordinates only
        private const val SAME_STOP_TRANSFER_BUFFER_MIN = 2
        private const val CROSS_STOP_BOARDING_BUFFER_MIN = 2
        private const val MIN_PROGRESS_METERS = 150.0
        private const val MAX_PROGRESS_CHECK_NODES = 18
    }
}
