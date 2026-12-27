package com.example.data.model

enum class DestinationSource {
    GEOCODED_OSM,
    BUS_STOP,
}

/**
 * Unified destination/origin search result returned by DestinationSearchService.
 */
data class DestinationResult(
    val id: String,
    val name: String,
    val address: String,
    val lat: Double,
    val lon: Double,
    val locationType: String? = null,
    val category: String? = null,
    val source: DestinationSource = DestinationSource.GEOCODED_OSM,
    val stop: BusStop? = null,
)

/**
 * Identifies how a walking leg was computed so the UI stays strictly honest about precision.
 */
enum class WalkingSource {
    VALHALLA_OSM,             // Routed via Valhalla pedestrian engine over OpenStreetMap ways
    STREET_NETWORK_OSM,       // Routed over dedicated pedestrian network edges
    ROUTE_CORRIDOR_ESTIMATE,  // Routed over mapped Banja Luka street/corridor geometry from OSM ways
    STRAIGHT_ESTIMATE_DETOUR, // Conservative detour estimate over straight-line distance (approximate)
}

/**
 * Single concise pedestrian navigation instruction derived strictly from routing engine data.
 */
data class WalkingManeuver(
    val instruction: String,
    val distanceMeters: Double,
    val durationMinutes: Int,
    val type: Int = 0,
    val location: GeoCoord? = null,
)

/**
 * Walking leg computed via pluggable pedestrian router (Valhalla OSM) or local fallback estimator.
 */
data class WalkingLeg(
    val from: GeoCoord,
    val to: GeoCoord,
    val distanceMeters: Double,
    val durationMinutes: Int,
    val polyline: List<GeoCoord>,
    val source: WalkingSource = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
    val crossesMajorRoadHint: Boolean = false,
    val note: String? = null,
    val reliability: DataReliability = when (source) {
        WalkingSource.VALHALLA_OSM, WalkingSource.STREET_NETWORK_OSM -> DataReliability.VERIFIED
        WalkingSource.ROUTE_CORRIDOR_ESTIMATE -> DataReliability.INFERRED
        WalkingSource.STRAIGHT_ESTIMATE_DETOUR -> DataReliability.AMBIGUOUS
    },
    val isConfirmedPath: Boolean = source != WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
    val maneuvers: List<WalkingManeuver> = emptyList(),
    val providerName: String? = null,
)

enum class WalkingNavTarget {
    TO_BOARDING_STOP,
    TO_DESTINATION,
}

/**
 * Live state for pedestrian GPS navigation along either Walk A (to boarding stop)
 * or Walk C (from alighting stop to final destination). Never alters bus route state.
 */
data class ActiveWalkingNavState(
    val target: WalkingNavTarget = WalkingNavTarget.TO_BOARDING_STOP,
    val targetLabel: String = "",
    val routeLeg: WalkingLeg,
    val currentManeuverIndex: Int = 0,
    val remainingDistanceMeters: Double = 0.0,
    val remainingDurationMinutes: Int = 0,
    val isOffRoute: Boolean = false,
    val isRerouting: Boolean = false,
    val hasArrived: Boolean = false,
    val errorMessage: String? = null,
) {
    val currentManeuver: WalkingManeuver?
        get() = routeLeg.maneuvers.getOrNull(currentManeuverIndex)
}

enum class DirectionConfidence {
    SEGMENT_VERIFIED,        // Stops sit on the same or chained OSM corridor in forward order
    NEAREST_STOP_UNVERIFIED, // Stops serve the same line, but exact order could not be proven from fragmented OSM ways
}

enum class EdgeConfidence {
    SEGMENT_VERIFIED,    // Directly connected on the same raw OSM way segment
    CHAINED_VERIFIED,    // Bridged across a small intersection/split gap along a geometrically chained corridor
    CORRIDOR_UNVERIFIED, // Inferred without full continuous geometry (marked incomplete)
}

enum class JourneyCategoryBadge {
    RECOMMENDED,
    FASTEST,
    LEAST_WALKING,
    FEWEST_TRANSFERS,
}

/**
 * Describes data completeness and reliability for a single route in the transit graph.
 */
data class RouteDataQuality(
    val routeCode: String,
    val totalStops: Int,
    val mappedStops: Int,
    val verifiedDirectedEdges: Int,
    val chainedEdges: Int,
    val isDirectionReliable: Boolean,
    val isOrderComplete: Boolean,
    val warnings: List<String> = emptyList(),
    val reliability: DataReliability = DataReliability.INFERRED,
    val connectedComponents: Int = 1,
    val unmappedStopIds: List<String> = emptyList(),
    val unreliableSegments: List<String> = emptyList(),
    val largestGapMeters: Double = 0.0,
)

/**
 * One bus ride segment within a direct or multi-line transfer journey.
 */
data class TransitLeg(
    val lineCode: String,
    val lineName: String,
    val lineColorHex: String,
    val directionLabel: String?,
    val boardingStop: BusStop,
    val alightingStop: BusStop,
    val intermediateStops: List<BusStop> = emptyList(),
    val allStopsInOrder: List<BusStop> = emptyList(),
    val stopsCount: Int?, // Non-null ONLY when order is verified from the graph
    val rideDistanceMeters: Double?,
    val rideDurationMinutes: Int?, // Non-null ONLY when ride distance is reliably derived
    val routePolyline: List<GeoCoord> = emptyList(),
    val arrival: StopArrival,
    val arrivalClockTime: String? = null,
    val earliestMissedEtaMinutes: Int? = null,
    val directionConfidence: DirectionConfidence,
    val edgeConfidence: EdgeConfidence = EdgeConfidence.SEGMENT_VERIFIED,
    val isRouteDataIncomplete: Boolean = false,
    val matchingVehicles: List<BusVehicle> = emptyList(),
    val reliability: DataReliability = DataReliability.INFERRED,
    val selectedVehicleTrackerId: String? = arrival.trackerId,
    val nextAlternativeEtaMinutes: Int? = arrival.nextAlternativeEtaMinutes,
)

/**
 * Physical walking connection between two stops used to transfer from one line to another.
 * Stops are NEVER treated as identical purely because they share the same name.
 */
data class TransferConnection(
    val fromStop: BusStop,
    val toStop: BusStop,
    val fromLineCode: String,
    val toLineCode: String,
    val walkingLeg: WalkingLeg,
    val isSamePhysicalStop: Boolean,
    val isPractical: Boolean,
    val exceedsDefaultThreshold: Boolean = false,
    val crossesMajorRoadWarning: Boolean = false,
    val transferBufferMinutes: Int = 0,
    val reasonNote: String? = null,
    val isTimedCatchable: Boolean? = null, // null when GPS/ETA insufficient to verify timing
    val catchabilityNote: String? = null,
    val firstBusArrivalMinutes: Int? = null,
    val secondBusArrivalMinutes: Int? = null,
    val nextAlternativeEtaMinutes: Int? = null,
)

/**
 * Transparent breakdown of the custom multi-criteria cost used to rank journeys.
 */
data class JourneyRankingBreakdown(
    val walkOriginCost: Double,
    val waitFirstCost: Double,
    val rideCost: Double,
    val transferWalkCost: Double,
    val transferWaitCost: Double,
    val walkDestinationCost: Double,
    val transferPenalty: Double,
    val reliabilityPenalty: Double,
    val totalCost: Double,
    val rankingReason: String,
    val transferRiskPenalty: Double = 0.0,
    val walkQualityPenalty: Double = 0.0,
    val gpsReliabilityPenalty: Double = 0.0,
)

/**
 * Direct or multi-line transfer bus journey option ranked by overall practicality.
 * Never fabricates ETA, stop counts, or total ride time when data is insufficient.
 */
data class JourneyOption(
    val id: String,
    val lineCode: String,
    val lineName: String,
    val lineColorHex: String,
    val directionLabel: String?,
    val boardingStop: BusStop,
    val alightingStop: BusStop,
    val walkToBoarding: WalkingLeg,
    val walkFromAlighting: WalkingLeg,
    val arrival: StopArrival,
    val rideDistanceMeters: Double?,
    val rideDurationMinutes: Int?,
    val stopsCount: Int?, // Non-null ONLY when verified along same/connected segment
    val totalDurationMinutes: Int?, // Non-null ONLY when all legs (walk + wait + ride) are known
    val directionConfidence: DirectionConfidence,
    val matchingVehicles: List<BusVehicle> = emptyList(),
    val practicalityScore: Double,
    val isRecommended: Boolean = false,
    val earliestMissedEtaMinutes: Int? = null,
    val arrivalClockTime: String? = null,
    // Multi-line transfer extensions (backwards-compatible defaults for direct callers)
    val legs: List<TransitLeg> = emptyList(),
    val transfers: List<TransferConnection> = emptyList(),
    val transferCount: Int = 0,
    val totalWalkDistanceMeters: Double = walkToBoarding.distanceMeters + walkFromAlighting.distanceMeters,
    val totalWalkDurationMinutes: Int = walkToBoarding.durationMinutes + walkFromAlighting.durationMinutes,
    val categoryBadges: List<JourneyCategoryBadge> = emptyList(),
    val scoringBreakdown: JourneyRankingBreakdown? = null,
    val hasIncompleteDataWarning: Boolean = false,
    val dataWarningNote: String? = null,
    val reliability: DataReliability = DataReliability.INFERRED,
    val hasTimedTransferRisk: Boolean = false,
    val selectedTrackerIds: List<String> = emptyList(),
    val alternativeBoardingStops: List<BusStop> = emptyList(),
    val isDirectionAmbiguous: Boolean = false,
) {
    val isMultiLine: Boolean get() = transferCount > 0 || legs.size > 1
    val lineSequenceLabel: String get() = if (legs.isNotEmpty()) {
        legs.joinToString(" → ") { it.lineCode }
    } else {
        lineCode
    }

    /**
     * Exact ordered stops belonging strictly to the selected journey segment(s),
     * preserving intermediate stops (for early alighting) and exact physical stop IDs.
     */
    fun activeSegmentStops(): List<BusStop> {
        val result = LinkedHashMap<String, BusStop>()
        if (legs.isNotEmpty()) {
            legs.forEach { leg ->
                val ordered = if (leg.allStopsInOrder.isNotEmpty()) {
                    leg.allStopsInOrder
                } else {
                    buildList {
                        add(leg.boardingStop)
                        addAll(leg.intermediateStops)
                        add(leg.alightingStop)
                    }
                }
                ordered.forEach { stop ->
                    if (stop.id !in result) result[stop.id] = stop
                }
            }
        } else {
            result[boardingStop.id] = boardingStop
            result[alightingStop.id] = alightingStop
        }
        return result.values.toList()
    }

    fun activeSegmentStopIds(): Set<String> = activeSegmentStops().map { it.id }.toSet()

    /** Returns true if [stopId] is a valid intermediate stop (strictly after boarding, before final alighting). */
    fun canAlightEarlyAt(stopId: String): Boolean {
        if (stopId == boardingStop.id || stopId == alightingStop.id) return false
        return if (legs.isNotEmpty()) {
            legs.any { leg ->
                val ordered = if (leg.allStopsInOrder.isNotEmpty()) {
                    leg.allStopsInOrder
                } else {
                    buildList {
                        add(leg.boardingStop)
                        addAll(leg.intermediateStops)
                        add(leg.alightingStop)
                    }
                }
                val idx = ordered.indexOfFirst { it.id == stopId }
                idx in 1 until ordered.lastIndex
            }
        } else {
            false
        }
    }

    /**
     * Trims the active journey to end at an intermediate [stop] selected for early alighting.
     * Does not modify the global route/stop catalog.
     */
    fun truncateForEarlyAlighting(stop: BusStop): JourneyOption? {
        if (!canAlightEarlyAt(stop.id)) return null
        val newLegs = mutableListOf<TransitLeg>()
        val newTransfers = mutableListOf<TransferConnection>()
        for (i in legs.indices) {
            val leg = legs[i]
            val ordered = if (leg.allStopsInOrder.isNotEmpty()) {
                leg.allStopsInOrder
            } else {
                buildList {
                    add(leg.boardingStop)
                    addAll(leg.intermediateStops)
                    add(leg.alightingStop)
                }
            }
            val hitIdx = ordered.indexOfFirst { it.id == stop.id }
            if (hitIdx in 1 until ordered.lastIndex) {
                val trimmedStops = ordered.subList(0, hitIdx + 1)
                val trimmedPolyline = if (leg.routePolyline.size >= 2) {
                    val proj = com.example.service.GeoMath.projectOntoPolyline(leg.routePolyline, GeoCoord(stop.lat, stop.lon))
                    val targetDist = proj.distanceAlongMeters.coerceIn(0.0, proj.totalLengthMeters)
                    val out = mutableListOf<GeoCoord>()
                    var acc = 0.0
                    out.add(leg.routePolyline.first())
                    for (j in 1 until leg.routePolyline.size) {
                        val segLen = com.example.service.GeoMath.distanceMeters(leg.routePolyline[j - 1], leg.routePolyline[j])
                        if (acc + segLen <= targetDist) {
                            out.add(leg.routePolyline[j])
                            acc += segLen
                        } else {
                            out.add(com.example.service.GeoMath.sampleAtDistance(leg.routePolyline, targetDist).coord)
                            break
                        }
                    }
                    if (out.size >= 2) out else leg.routePolyline
                } else {
                    leg.routePolyline
                }
                val newDist = if (trimmedPolyline.size >= 2) {
                    com.example.service.GeoMath.polylineLength(trimmedPolyline)
                } else {
                    null
                }
                val newRideMin = newDist?.let { (it / 300.0).toInt().coerceAtLeast(1) }
                newLegs.add(
                    leg.copy(
                        alightingStop = stop,
                        intermediateStops = if (trimmedStops.size > 2) trimmedStops.subList(1, trimmedStops.size - 1) else emptyList(),
                        allStopsInOrder = trimmedStops,
                        stopsCount = trimmedStops.size - 1,
                        rideDistanceMeters = newDist,
                        rideDurationMinutes = newRideMin,
                        routePolyline = trimmedPolyline,
                    )
                )
                break
            } else {
                newLegs.add(leg)
                if (i < transfers.size) {
                    newTransfers.add(transfers[i])
                }
            }
        }
        val totalStops = newLegs.mapNotNull { it.stopsCount }.takeIf { it.size == newLegs.size }?.sum()
        val totalRideMin = newLegs.mapNotNull { it.rideDurationMinutes }.takeIf { it.size == newLegs.size }?.sum()
        return copy(
            alightingStop = stop,
            legs = newLegs,
            transfers = newTransfers,
            transferCount = newTransfers.size,
            stopsCount = totalStops,
            rideDurationMinutes = totalRideMin,
            rideDistanceMeters = newLegs.mapNotNull { it.rideDistanceMeters }.takeIf { it.size == newLegs.size }?.sum(),
        )
    }
}

enum class TrackingPhase {
    WALK_TO_FIRST_STOP,
    WAIT_AT_STOP,
    RIDE_BUS,
    WALK_TO_TRANSFER,
    WAIT_AT_TRANSFER,
    WALK_TO_DESTINATION,
    ARRIVED,
}

/**
 * Real-time guidance snapshot produced by JourneyTrackingService during active journey tracking.
 */
data class JourneyTrackingState(
    val journeyId: String,
    val currentLegIndex: Int,
    val phase: TrackingPhase,
    val nextStop: BusStop?,
    val transferTargetStop: BusStop?,
    val nextLineCode: String?,
    val distanceToNextTargetMeters: Double,
    val remainingStopsOnLeg: Int?,
    val remainingTotalStops: Int?,
    val statusMessage: String,
    val isApproachingTransfer: Boolean = false,
    val isApproachingAlighting: Boolean = false,
    val trackedVehicleGone: Boolean = false,
)

data class RouteMatchCandidate(
    val route: BusRoute,
    val alightingStop: BusStop,
    val distanceToDestinationMeters: Double,
    val geometryDistanceMeters: Double,
    val directionHint: String?,
    val candidateAlightingStops: List<BusStop> = listOf(alightingStop),
)

data class StopMatchResult(
    val boardingStop: BusStop,
    val alightingStop: BusStop,
    val walkDistanceMeters: Double,
    val rideDistanceMeters: Double?,
    val stopsCount: Int?,
    val directionLabel: String?,
    val directionConfidence: DirectionConfidence,
    val alternativeBoardingStops: List<BusStop> = emptyList(),
    val isDirectionAmbiguous: Boolean = false,
)

/**
 * Nearby physically distinct boarding stop discovered alongside the primary recommended stop.
 * Never merges opposite-side twin stops (`stop.id` is always preserved).
 */
data class AlternativeBoardingStop(
    val stop: BusStop,
    val walkDistanceMeters: Double,
    val walkDurationMinutes: Int,
    val lines: List<String>,
    val directions: List<String>,
    val hasLiveBus: Boolean = false,
    val nextLiveEtaMinutes: Int? = null,
    val hasPlanned2026Departure: Boolean = false,
    val nextPlannedDepartureTime: String? = null,
    val isPrimary: Boolean = false,
    val isSelected: Boolean = false,
)
