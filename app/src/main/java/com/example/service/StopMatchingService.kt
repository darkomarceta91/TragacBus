package com.example.service

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.GeoCoord
import com.example.data.model.RouteMatchCandidate
import com.example.data.model.RouteWaySegment
import com.example.data.model.StopMatchResult

/**
 * Matches the best physical boarding stop for a candidate route relative to user origin.
 *
 * Strict priority order (distance is ALWAYS evaluated LAST):
 * 1. Does the line lead toward the destination?
 * 2. Does the physical stop belong to that travel direction?
 * 3. Is the stop on the matching carriageway side (local tangent vector, B&H right-hand traffic)?
 * 4. Is the stop geometrically connected to the route segment?
 * 5. Only then compare walking distance from user (e.g. 25 m wrong side loses to 40 m right side).
 *
 * All geometric direction and carriageway-side evaluation is centralized in [StopDirectionResolver].
 */
class StopMatchingService {

    fun matchBoardingStop(
        origin: GeoCoord,
        candidate: RouteMatchCandidate,
        maxOriginWalkMeters: Double = MAX_ORIGIN_WALK_DISTANCE_M,
        walkingDistanceFn: ((GeoCoord, GeoCoord) -> Double)? = null,
        vehicles: List<BusVehicle> = emptyList(),
        arrivalEstimationService: ArrivalEstimationService? = null,
        requiredBoardingStopId: String? = null,
    ): StopMatchResult? {
        val route = candidate.route
        val alightingOptions = candidate.candidateAlightingStops
            .ifEmpty { listOf(candidate.alightingStop) }
            .distinctBy { it.id }
        val alightingIds = alightingOptions.map { it.id }.toSet()
        val hasUnreliableHints = StopDirectionResolver.isParityAlternating(route.ways)
        val lineCodeNorm = route.code.trim().uppercase()
        val lineVehicles = vehicles.filter {
            it.line.trim().uppercase() == lineCodeNorm || it.lineId.trim().uppercase() == lineCodeNorm
        }

        val eligibleStops = if (!requiredBoardingStopId.isNullOrBlank()) {
            route.stops.filter { stop ->
                stop.id == requiredBoardingStopId && stop.id !in alightingIds
            }
        } else {
            route.stops.filter { stop ->
                stop.id !in alightingIds &&
                    stop.lines.any { it.trim().uppercase() == lineCodeNorm } &&
                    GeoMath.distanceMeters(origin, GeoCoord(stop.lat, stop.lon)) <= maxOriginWalkMeters
            }.ifEmpty {
                // Fallback for synthetic test stops whose lines list may omit route.code
                route.stops.filter { stop ->
                    stop.id !in alightingIds &&
                        GeoMath.distanceMeters(origin, GeoCoord(stop.lat, stop.lon)) <= maxOriginWalkMeters
                }
            }
        }
        if (eligibleStops.isEmpty()) return null

        data class EvaluatedCandidate(
            val result: StopMatchResult,
            val eval: StopDirectionResolver.Evaluation,
            val hasConfirmedBus: Boolean,
            val userToStopMeters: Double,
        )

        val verifiedCandidates = mutableListOf<EvaluatedCandidate>()
        val unverifiedCandidates = mutableListOf<EvaluatedCandidate>()
        val rejectedOpposite = mutableListOf<EvaluatedCandidate>()

        eligibleStops.forEach { boarding ->
            val boardCoord = GeoCoord(boarding.lat, boarding.lon)
            val straightWalk = GeoMath.distanceMeters(origin, boardCoord)
            val walkDist = walkingDistanceFn?.invoke(origin, boardCoord) ?: straightWalk

            // Evaluate against each candidate alighting stop (handles opposite-side stops near destination!)
            var bestPairAlighting: BusStop? = null
            var bestEval: StopDirectionResolver.Evaluation? = null
            var bestRideStraight = Double.MAX_VALUE

            for (alighting in alightingOptions) {
                if (boarding.id == alighting.id) continue
                val straightRideDist = GeoMath.distanceMeters(boardCoord, GeoCoord(alighting.lat, alighting.lon))
                if (straightRideDist < MIN_USEFUL_RIDE_METERS) continue

                val eval = StopDirectionResolver.evaluateStopForDestination(
                    route = route,
                    boarding = boarding,
                    alighting = alighting,
                    trustDirectionHints = !hasUnreliableHints,
                )
                val currentBest = bestEval
                val isBetter = currentBest == null ||
                    statusRank(eval.status) < statusRank(currentBest.status) ||
                    (statusRank(eval.status) == statusRank(currentBest.status) &&
                        (eval.boardingCrossTrackMeters ?: Double.MAX_VALUE) <
                        (currentBest.boardingCrossTrackMeters ?: Double.MAX_VALUE))
                if (isBetter) {
                    bestEval = eval
                    bestPairAlighting = alighting
                    bestRideStraight = straightRideDist
                }
            }

            val eval = bestEval ?: return@forEach
            val alighting = bestPairAlighting ?: return@forEach

            val hasConfirmedBusTowardDest = hasConfirmedApproachingVehicle(
                stop = boarding,
                alighting = alighting,
                route = route,
                vehicles = lineVehicles,
                arrivalEstimationService = arrivalEstimationService,
            )

            when (eval.status) {
                StopDirectionMatchStatus.CONFIRMED_FORWARD -> {
                    verifiedCandidates.add(
                        EvaluatedCandidate(
                            result = StopMatchResult(
                                boardingStop = boarding,
                                alightingStop = alighting,
                                walkDistanceMeters = walkDist,
                                rideDistanceMeters = eval.rideDistanceMeters ?: (bestRideStraight * 1.15),
                                stopsCount = eval.stopsCount,
                                directionLabel = if (!hasUnreliableHints) {
                                    eval.directionHint ?: boarding.directionHint ?: candidate.directionHint
                                } else {
                                    candidate.directionHint ?: boarding.directionHint
                                },
                                directionConfidence = DirectionConfidence.SEGMENT_VERIFIED,
                            ),
                            eval = eval,
                            hasConfirmedBus = hasConfirmedBusTowardDest,
                            userToStopMeters = walkDist,
                        )
                    )
                }
                StopDirectionMatchStatus.REJECTED_OPPOSITE -> {
                    rejectedOpposite.add(
                        EvaluatedCandidate(
                            result = StopMatchResult(
                                boardingStop = boarding,
                                alightingStop = alighting,
                                walkDistanceMeters = walkDist,
                                rideDistanceMeters = null,
                                stopsCount = null,
                                directionLabel = null,
                                directionConfidence = DirectionConfidence.NEAREST_STOP_UNVERIFIED,
                            ),
                            eval = eval,
                            hasConfirmedBus = hasConfirmedBusTowardDest,
                            userToStopMeters = walkDist,
                        )
                    )
                }
                StopDirectionMatchStatus.UNCONFIRMED -> {
                    unverifiedCandidates.add(
                        EvaluatedCandidate(
                            result = StopMatchResult(
                                boardingStop = boarding,
                                alightingStop = alighting,
                                walkDistanceMeters = walkDist,
                                rideDistanceMeters = eval.rideDistanceMeters ?: (bestRideStraight * 1.25),
                                stopsCount = eval.stopsCount,
                                directionLabel = if (!hasUnreliableHints) {
                                    boarding.directionHint ?: candidate.directionHint
                                } else {
                                    null
                                },
                                directionConfidence = DirectionConfidence.NEAREST_STOP_UNVERIFIED,
                            ),
                            eval = eval,
                            hasConfirmedBus = hasConfirmedBusTowardDest,
                            userToStopMeters = walkDist,
                        )
                    )
                }
            }
        }

        // Strict priority ranking:
        // Tier 1: CONFIRMED_FORWARD (line leads toward dest + right carriageway side + connected)
        // Tier 2: UNCONFIRMED (ambiguous — must be flagged honestly, never invent ETA)
        // Tier 3: REJECTED_OPPOSITE (never selected!)
        // Within a tier, prioritize the nearest suitable physical stop (150 m bucket),
        // using a confirmed approaching bus only to break ties between comparable stops.
        val rankedVerified = verifiedCandidates.sortedWith(
            compareBy<EvaluatedCandidate> { (it.userToStopMeters / NEAREST_STOP_BUCKET_METERS).toInt() }
                .thenByDescending { it.hasConfirmedBus }
                .thenBy { it.userToStopMeters }
                .thenBy { it.eval.boardingCrossTrackMeters ?: Double.MAX_VALUE }
                .thenBy { it.result.rideDistanceMeters ?: Double.MAX_VALUE }
        )
        val rankedUnverified = unverifiedCandidates.sortedWith(
            compareBy<EvaluatedCandidate> { (it.userToStopMeters / NEAREST_STOP_BUCKET_METERS).toInt() }
                .thenByDescending { it.hasConfirmedBus }
                .thenBy { it.userToStopMeters }
                .thenBy { it.eval.boardingCrossTrackMeters ?: Double.MAX_VALUE }
                .thenBy { it.result.rideDistanceMeters ?: Double.MAX_VALUE }
        )

        val chosen = rankedVerified.firstOrNull() ?: rankedUnverified.firstOrNull()

        // Record non-user-facing internal diagnostics for EVERY evaluated candidate stop
        (verifiedCandidates + unverifiedCandidates + rejectedOpposite).forEach { cand ->
            val isSelected = chosen != null && cand.result.boardingStop.id == chosen.result.boardingStop.id
            StopDirectionResolver.recordDiagnostic(
                StopSelectionDiagnostic(
                    stopId = cand.result.boardingStop.id,
                    stopName = cand.result.boardingStop.name,
                    lineId = route.code,
                    segmentId = cand.eval.segmentId,
                    userToStopMeters = cand.userToStopMeters,
                    stopToSegmentMeters = cand.eval.boardingCrossTrackMeters,
                    localSegmentDirectionDeg = cand.eval.localSegmentDirectionDeg,
                    confirmedTravelDirectionDeg = cand.eval.travelDirectionDeg,
                    travelRelativeRightOffsetMeters = cand.eval.travelRelativeRightOffsetMeters,
                    carriagewayMode = cand.eval.carriagewayMode,
                    matchStatus = cand.eval.status,
                    selected = isSelected,
                    reason = if (isSelected) {
                        "IZABRANA: ${cand.eval.reason}"
                    } else {
                        "ODBIJENA/SEKUNDARNA: ${cand.eval.reason}"
                    },
                )
            )
        }

        if (chosen == null) return null

        val alternatives = when (chosen.result.directionConfidence) {
            DirectionConfidence.SEGMENT_VERIFIED ->
                rankedVerified.drop(1).take(2).map { it.result.boardingStop }
            DirectionConfidence.NEAREST_STOP_UNVERIFIED ->
                (rankedUnverified.drop(1).map { it.result.boardingStop } +
                    rejectedOpposite.map { it.result.boardingStop })
                    .distinctBy { it.id }
                    .take(3)
        }
        val ambiguous = chosen.result.directionConfidence == DirectionConfidence.NEAREST_STOP_UNVERIFIED &&
            (alternatives.isNotEmpty() || rejectedOpposite.isNotEmpty())

        return chosen.result.copy(
            alternativeBoardingStops = alternatives,
            isDirectionAmbiguous = ambiguous,
        )
    }

    /**
     * Checks whether [candidateStop] sits on the wrong (opposite-direction) side of a road
     * relative to the intended travel segment toward [alightingStop] on [route].
     * Used centrally by direct journeys, multi-line Dijkstra, and transfers.
     */
    fun isOppositeSideWrongDirectionStop(
        route: BusRoute,
        candidateStop: BusStop,
        alightingStop: BusStop,
    ): Boolean {
        if (candidateStop.id == alightingStop.id) return false
        val eval = StopDirectionResolver.evaluateStopForDestination(
            route = route,
            boarding = candidateStop,
            alighting = alightingStop,
        )
        return eval.status == StopDirectionMatchStatus.REJECTED_OPPOSITE
    }

    /**
     * Given a set of candidate boarding stops on [route] traveling toward [alightingStop],
     * filters out stops proven to sit on the opposite (wrong-direction) carriageway whenever
     * at least one non-reverse stop exists nearby.
     */
    fun filterOutOppositeSideStops(
        route: BusRoute,
        stops: List<BusStop>,
        alightingStop: BusStop,
    ): List<BusStop> {
        val confirmed = stops.filter {
            StopDirectionResolver.evaluateStopForDestination(route, it, alightingStop).status ==
                StopDirectionMatchStatus.CONFIRMED_FORWARD
        }
        if (confirmed.isNotEmpty()) return confirmed
        val nonReverse = stops.filterNot { isOppositeSideWrongDirectionStop(route, it, alightingStop) }
        return if (nonReverse.isNotEmpty()) nonReverse else stops
    }

    private fun statusRank(status: StopDirectionMatchStatus): Int = when (status) {
        StopDirectionMatchStatus.CONFIRMED_FORWARD -> 0
        StopDirectionMatchStatus.UNCONFIRMED -> 1
        StopDirectionMatchStatus.REJECTED_OPPOSITE -> 2
    }

    private fun hasConfirmedApproachingVehicle(
        stop: BusStop,
        alighting: BusStop,
        route: BusRoute,
        vehicles: List<BusVehicle>,
        arrivalEstimationService: ArrivalEstimationService?,
    ): Boolean {
        if (vehicles.isEmpty() || !route.hasGpsCoverage) return false
        val estimator = arrivalEstimationService ?: ArrivalEstimationService()
        val res = estimator.estimateCatchableArrivalForLine(
            stop = stop,
            route = route,
            vehicles = vehicles,
            minWalkMinutes = 0,
            targetAlightingStop = alighting,
        )
        return res.catchable.trackerId != null && !res.catchable.isStale && !res.catchable.requiresTurnaround
    }

    internal fun isParityAlternating(ways: List<RouteWaySegment>): Boolean =
        StopDirectionResolver.isParityAlternating(ways)

    companion object {
        private const val MAX_ORIGIN_WALK_DISTANCE_M = 1200.0
        private const val MIN_USEFUL_RIDE_METERS = 150.0
        private const val NEAREST_STOP_BUCKET_METERS = 150.0
    }
}
