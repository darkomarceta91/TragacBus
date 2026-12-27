package com.example.service

import com.example.data.model.ActiveBusTrackingState
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.JourneyTrackingState
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.LocationState
import com.example.data.model.TrackingPhase
import kotlin.math.roundToInt

/**
 * Tracks a passenger's live progress along a direct or multi-line transfer journey.
 * Reports distance to the next stop, remaining stops, and explicit transfer alerts.
 */
class JourneyTrackingService {

    fun evaluateTracking(
        journey: JourneyOption,
        userLocation: GeoCoord,
        destinationCoord: GeoCoord,
        activeVehicles: List<com.example.data.model.BusVehicle>? = null,
    ): JourneyTrackingState {
        val trackedIds = journey.selectedTrackerIds.ifEmpty {
            journey.legs.mapNotNull { it.selectedVehicleTrackerId }
        }
        val missingVehicleId = if (activeVehicles != null && trackedIds.isNotEmpty()) {
            val presentIds = activeVehicles.map { it.trackerId }.toSet()
            trackedIds.firstOrNull { it !in presentIds }
        } else {
            null
        }
        val baseState = evaluateTrackingCore(journey, userLocation, destinationCoord)
        return if (missingVehicleId != null) {
            baseState.copy(
                trackedVehicleGone = true,
                statusMessage = "${baseState.statusMessage} (Signal vozila $missingVehicleId je izgubljen.)",
            )
        } else {
            baseState
        }
    }

    private fun evaluateTrackingCore(
        journey: JourneyOption,
        userLocation: GeoCoord,
        destinationCoord: GeoCoord,
    ): JourneyTrackingState {
        val legs = journey.legs
        if (legs.isEmpty()) {
            val dBoard = GeoMath.distanceMeters(userLocation, GeoCoord(journey.boardingStop.lat, journey.boardingStop.lon))
            val dAlight = GeoMath.distanceMeters(userLocation, GeoCoord(journey.alightingStop.lat, journey.alightingStop.lon))
            val dDest = GeoMath.distanceMeters(userLocation, destinationCoord)
            val phase = when {
                dDest <= ARRIVED_RADIUS_M -> TrackingPhase.ARRIVED
                dAlight <= STOP_PROXIMITY_M -> TrackingPhase.WALK_TO_DESTINATION
                dBoard <= STOP_PROXIMITY_M -> TrackingPhase.WAIT_AT_STOP
                else -> TrackingPhase.WALK_TO_FIRST_STOP
            }
            return JourneyTrackingState(
                journeyId = journey.id,
                currentLegIndex = 0,
                phase = phase,
                nextStop = when (phase) {
                    TrackingPhase.WALK_TO_FIRST_STOP, TrackingPhase.WAIT_AT_STOP -> journey.boardingStop
                    TrackingPhase.RIDE_BUS -> journey.alightingStop
                    else -> null
                },
                transferTargetStop = null,
                nextLineCode = journey.lineCode,
                distanceToNextTargetMeters = when (phase) {
                    TrackingPhase.WALK_TO_FIRST_STOP, TrackingPhase.WAIT_AT_STOP -> dBoard
                    TrackingPhase.RIDE_BUS -> dAlight
                    else -> dDest
                },
                remainingStopsOnLeg = journey.stopsCount,
                remainingTotalStops = journey.stopsCount,
                statusMessage = buildSingleLegMessage(phase, journey.lineCode, journey.boardingStop, journey.alightingStop, dBoard, dDest),
                isApproachingAlighting = phase == TrackingPhase.RIDE_BUS && dAlight <= APPROACHING_STOP_M,
            )
        }

        // Check final destination arrival first
        val distToFinalDest = GeoMath.distanceMeters(userLocation, destinationCoord)
        if (distToFinalDest <= ARRIVED_RADIUS_M) {
            return JourneyTrackingState(
                journeyId = journey.id,
                currentLegIndex = legs.lastIndex,
                phase = TrackingPhase.ARRIVED,
                nextStop = null,
                transferTargetStop = null,
                nextLineCode = null,
                distanceToNextTargetMeters = distToFinalDest,
                remainingStopsOnLeg = 0,
                remainingTotalStops = 0,
                statusMessage = "Stigli ste na odredište.",
            )
        }

        // Find the closest point across all legs and transfers to determine the user's current stage
        var bestLegIdx = 0
        var bestDistToLeg = Double.MAX_VALUE
        legs.forEachIndexed { idx, leg ->
            val d = if (leg.routePolyline.size >= 2) {
                GeoMath.projectOntoPolyline(leg.routePolyline, userLocation).crossTrackMeters
            } else {
                minOf(
                    GeoMath.distanceMeters(userLocation, GeoCoord(leg.boardingStop.lat, leg.boardingStop.lon)),
                    GeoMath.distanceMeters(userLocation, GeoCoord(leg.alightingStop.lat, leg.alightingStop.lon)),
                )
            }
            if (d < bestDistToLeg) {
                bestDistToLeg = d
                bestLegIdx = idx
            }
        }

        // Check if user is actively in a transfer walk corridor between two legs
        journey.transfers.forEachIndexed { txIdx, tx ->
            val dFrom = GeoMath.distanceMeters(userLocation, GeoCoord(tx.fromStop.lat, tx.fromStop.lon))
            val dTo = GeoMath.distanceMeters(userLocation, GeoCoord(tx.toStop.lat, tx.toStop.lon))
            if (dFrom <= APPROACHING_STOP_M && txIdx + 1 < legs.size) {
                val nextLeg = legs[txIdx + 1]
                val remAfter = legs.drop(txIdx + 1).mapNotNull { it.stopsCount }.takeIf { it.size == legs.size - (txIdx + 1) }?.sum()
                return if (dTo <= STOP_PROXIMITY_M) {
                    JourneyTrackingState(
                        journeyId = journey.id,
                        currentLegIndex = txIdx + 1,
                        phase = TrackingPhase.WAIT_AT_TRANSFER,
                        nextStop = tx.toStop,
                        transferTargetStop = tx.toStop,
                        nextLineCode = nextLeg.lineCode,
                        distanceToNextTargetMeters = dTo,
                        remainingStopsOnLeg = nextLeg.stopsCount,
                        remainingTotalStops = remAfter,
                        statusMessage = "Sačekaj liniju ${nextLeg.lineCode} na stanici ${tx.toStop.name}.",
                        isApproachingTransfer = true,
                    )
                } else {
                    JourneyTrackingState(
                        journeyId = journey.id,
                        currentLegIndex = txIdx,
                        phase = TrackingPhase.WALK_TO_TRANSFER,
                        nextStop = tx.toStop,
                        transferTargetStop = tx.toStop,
                        nextLineCode = nextLeg.lineCode,
                        distanceToNextTargetMeters = dTo,
                        remainingStopsOnLeg = nextLeg.stopsCount,
                        remainingTotalStops = remAfter,
                        statusMessage = "Presjedanje na stanici ${tx.toStop.name} (${dTo.roundToInt()} m, linija ${nextLeg.lineCode}).",
                        isApproachingTransfer = true,
                    )
                }
            }
        }

        val currentLeg = legs[bestLegIdx]
        val dBoard = GeoMath.distanceMeters(userLocation, GeoCoord(currentLeg.boardingStop.lat, currentLeg.boardingStop.lon))
        val dAlight = GeoMath.distanceMeters(userLocation, GeoCoord(currentLeg.alightingStop.lat, currentLeg.alightingStop.lon))

        // Check if on final leg and already past alighting stop heading to destination
        if (bestLegIdx == legs.lastIndex && dAlight <= APPROACHING_STOP_M && distToFinalDest < GeoMath.distanceMeters(
                GeoCoord(currentLeg.boardingStop.lat, currentLeg.boardingStop.lon),
                destinationCoord,
            )
        ) {
            return JourneyTrackingState(
                journeyId = journey.id,
                currentLegIndex = bestLegIdx,
                phase = TrackingPhase.WALK_TO_DESTINATION,
                nextStop = null,
                transferTargetStop = null,
                nextLineCode = null,
                distanceToNextTargetMeters = distToFinalDest,
                remainingStopsOnLeg = 0,
                remainingTotalStops = 0,
                statusMessage = "Završna stanica: ${currentLeg.alightingStop.name} (${distToFinalDest.roundToInt()} m od cilja).",
                isApproachingAlighting = true,
            )
        }

        // Before boarding first leg
        if (bestLegIdx == 0 && dBoard > STOP_PROXIMITY_M && dBoard < dAlight) {
            val totalRem = legs.mapNotNull { it.stopsCount }.takeIf { it.size == legs.size }?.sum()
            return JourneyTrackingState(
                journeyId = journey.id,
                currentLegIndex = 0,
                phase = TrackingPhase.WALK_TO_FIRST_STOP,
                nextStop = currentLeg.boardingStop,
                transferTargetStop = journey.transfers.firstOrNull()?.fromStop,
                nextLineCode = currentLeg.lineCode,
                distanceToNextTargetMeters = dBoard,
                remainingStopsOnLeg = currentLeg.stopsCount,
                remainingTotalStops = totalRem,
                statusMessage = "Polazna stanica: ${currentLeg.boardingStop.name} (${dBoard.roundToInt()} m, linija ${currentLeg.lineCode}).",
            )
        }

        if (dBoard <= STOP_PROXIMITY_M) {
            val totalRem = legs.drop(bestLegIdx).mapNotNull { it.stopsCount }.takeIf { it.size == legs.size - bestLegIdx }?.sum()
            return JourneyTrackingState(
                journeyId = journey.id,
                currentLegIndex = bestLegIdx,
                phase = if (bestLegIdx == 0) TrackingPhase.WAIT_AT_STOP else TrackingPhase.WAIT_AT_TRANSFER,
                nextStop = currentLeg.boardingStop,
                transferTargetStop = journey.transfers.getOrNull(bestLegIdx)?.fromStop,
                nextLineCode = currentLeg.lineCode,
                distanceToNextTargetMeters = dBoard,
                remainingStopsOnLeg = currentLeg.stopsCount,
                remainingTotalStops = totalRem,
                statusMessage = "Sačekaj liniju ${currentLeg.lineCode} na stanici ${currentLeg.boardingStop.name}.",
            )
        }

        // Active ride on currentLeg
        val (nextStopOnLeg, remStopsOnLeg) = estimateProgressAlongLeg(currentLeg, userLocation)
        val hasTransferAfter = bestLegIdx < legs.lastIndex
        val approachingTarget = dAlight <= APPROACHING_STOP_M
        val nextTx = journey.transfers.getOrNull(bestLegIdx)
        val remAfterLegs = legs.drop(bestLegIdx + 1).mapNotNull { it.stopsCount }
        val totalRemStops = if (remStopsOnLeg != null && remAfterLegs.size == legs.size - (bestLegIdx + 1)) {
            remStopsOnLeg + remAfterLegs.sum()
        } else {
            null
        }

        val status = when {
            approachingTarget && hasTransferAfter && nextTx != null ->
                "Uskoro siđi na ${currentLeg.alightingStop.name} i presjedni na liniju ${nextTx.toLineCode}."
            approachingTarget ->
                "Uskoro siđi na stanici ${currentLeg.alightingStop.name}."
            hasTransferAfter && nextTx != null ->
                "Linija ${currentLeg.lineCode}: sljedeća stanica ${nextStopOnLeg?.name ?: currentLeg.alightingStop.name} · presjedanje na ${nextTx.toLineCode} (${currentLeg.alightingStop.name})."
            else ->
                "Linija ${currentLeg.lineCode}: sljedeća stanica ${nextStopOnLeg?.name ?: currentLeg.alightingStop.name}."
        }

        return JourneyTrackingState(
            journeyId = journey.id,
            currentLegIndex = bestLegIdx,
            phase = TrackingPhase.RIDE_BUS,
            nextStop = nextStopOnLeg ?: currentLeg.alightingStop,
            transferTargetStop = nextTx?.fromStop,
            nextLineCode = if (hasTransferAfter) nextTx?.toLineCode else currentLeg.lineCode,
            distanceToNextTargetMeters = dAlight,
            remainingStopsOnLeg = remStopsOnLeg,
            remainingTotalStops = totalRemStops,
            statusMessage = status,
            isApproachingTransfer = approachingTarget && hasTransferAfter,
            isApproachingAlighting = approachingTarget && !hasTransferAfter,
        )
    }

    private fun estimateProgressAlongLeg(leg: com.example.data.model.TransitLeg, user: GeoCoord): Pair<BusStop?, Int?> {
        val ordered = leg.allStopsInOrder
        if (ordered.size < 2) return leg.alightingStop to leg.stopsCount

        var closestIdx = 0
        var closestDist = Double.MAX_VALUE
        ordered.forEachIndexed { idx, stop ->
            val d = GeoMath.distanceMeters(user, GeoCoord(stop.lat, stop.lon))
            if (d < closestDist) {
                closestDist = d
                closestIdx = idx
            }
        }
        val nextIdx = (closestIdx + 1).coerceAtMost(ordered.lastIndex)
        val remaining = (ordered.lastIndex - closestIdx).coerceAtLeast(1)
        return ordered[nextIdx] to remaining
    }

    private fun buildSingleLegMessage(
        phase: TrackingPhase,
        lineCode: String,
        boarding: BusStop,
        alighting: BusStop,
        dBoard: Double,
        dDest: Double,
    ): String = when (phase) {
        TrackingPhase.WALK_TO_FIRST_STOP -> "Polazna stanica: ${boarding.name} (${dBoard.roundToInt()} m, linija $lineCode)."
        TrackingPhase.WAIT_AT_STOP -> "Sačekaj liniju $lineCode na stanici ${boarding.name}."
        TrackingPhase.RIDE_BUS -> "Vozi se linijom $lineCode do stanice ${alighting.name}."
        TrackingPhase.WALK_TO_DESTINATION -> "Završna stanica: ${alighting.name} (${dDest.roundToInt()} m od cilja)."
        TrackingPhase.ARRIVED -> "Stigli ste na odredište."
        else -> "Prati putovanje linijom $lineCode."
    }

    /**
     * Checks whether the user's GPS fix is available and fresh (not older than [USER_GPS_STALE_MS]).
     * Stale fixes are never silently presented as current location.
     */
    fun isUserLocationFresh(
        locationState: LocationState,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!locationState.hasPermission || !locationState.isGpsEnabled) return false
        if (locationState.lat == null || locationState.lon == null) return false
        if (locationState.timestampMs <= 0L) return false
        return (nowMs - locationState.timestampMs) <= USER_GPS_STALE_MS
    }

    /**
     * Evaluates a concrete tracked vehicle ([trackerId]) against [stop] and user GPS state.
     * Reuses [ArrivalEstimationService.evaluateSingleVehicleForStop] without duplicating ETA math
     * and never substitutes a random nearby vehicle if [trackerId] disappears.
     */
    fun buildActiveBusTrackingState(
        trackerId: String?,
        lineCode: String,
        stop: BusStop,
        route: BusRoute?,
        vehicles: List<BusVehicle>,
        locationState: LocationState,
        arrivalEstimationService: ArrivalEstimationService,
        nowSec: Long = System.currentTimeMillis() / 1000L,
        nowMs: Long = nowSec * 1000L,
        journeyId: String? = null,
        isFromJourney: Boolean = false,
    ): ActiveBusTrackingState {
        val hasUserCoords = locationState.hasPermission &&
            locationState.isGpsEnabled &&
            locationState.lat != null &&
            locationState.lon != null
        val userFresh = isUserLocationFresh(locationState, nowMs)
        val userDistance = if (hasUserCoords) {
            GeoMath.distanceMeters(
                GeoCoord(locationState.lat!!, locationState.lon!!),
                GeoCoord(stop.lat, stop.lon),
            )
        } else {
            null
        }
        val lineName = route?.name ?: "Linija $lineCode"
        val lineColor = route?.colorHex ?: "#4AA3FF"

        val evaluated = if (!trackerId.isNullOrBlank()) {
            arrivalEstimationService.evaluateSingleVehicleForStop(
                trackerId = trackerId,
                lineCode = lineCode,
                stop = stop,
                route = route,
                vehicles = vehicles,
                nowSec = nowSec,
            )
        } else {
            null
        }

        if (evaluated == null) {
            val note = if (trackerId.isNullOrBlank()) {
                ArrivalEstimationService.UNRELIABLE_ETA_NOTE
            } else {
                "Vozilo $trackerId trenutno nije dostupno u GPS prijenosu."
            }
            return ActiveBusTrackingState(
                trackerId = trackerId,
                lineCode = lineCode,
                lineName = lineName,
                lineColorHex = lineColor,
                stop = stop,
                vehicle = null,
                directionLabel = stop.directionHint,
                distanceMeters = null,
                etaMinutes = null,
                etaSource = EtaSource.UNAVAILABLE,
                etaStatus = EtaStatus.UNAVAILABLE,
                dataAgeSec = null,
                trackingStatus = LiveTrackingStatus.VEHICLE_UNAVAILABLE,
                isApproachingStop = false,
                userDistanceToStopMeters = userDistance,
                isUserLocationAvailable = hasUserCoords,
                isUserLocationStale = hasUserCoords && !userFresh,
                lastUpdatedEpochSec = null,
                statusNote = note,
                journeyId = journeyId,
                isFromJourney = isFromJourney,
            )
        }

        return ActiveBusTrackingState(
            trackerId = evaluated.trackerId,
            lineCode = evaluated.lineCode,
            lineName = lineName,
            lineColorHex = evaluated.lineColorHex,
            stop = stop,
            vehicle = evaluated.vehicle,
            directionLabel = evaluated.directionLabel,
            distanceMeters = evaluated.distanceMeters,
            etaMinutes = evaluated.etaMinutes,
            etaSource = evaluated.source,
            etaStatus = evaluated.etaStatus,
            dataAgeSec = evaluated.dataAgeSec,
            trackingStatus = evaluated.trackingStatus,
            isApproachingStop = evaluated.isApproachingStop &&
                !evaluated.isStale &&
                !evaluated.requiresTurnaround &&
                !evaluated.hasPassedStop,
            userDistanceToStopMeters = userDistance,
            isUserLocationAvailable = hasUserCoords,
            isUserLocationStale = hasUserCoords && !userFresh,
            lastUpdatedEpochSec = evaluated.vehicle.timestampSec.takeIf { it > 0L },
            statusNote = evaluated.statusNote,
            journeyId = journeyId,
            isFromJourney = isFromJourney,
            requiresTurnaround = evaluated.requiresTurnaround,
            turnaroundStopName = evaluated.turnaroundStopName,
            hasPassedStop = evaluated.hasPassedStop,
            isLowConfidence = evaluated.isLowConfidence,
            etaConfidence = evaluated.etaConfidence,
        )
    }

    companion object {
        private const val ARRIVED_RADIUS_M = 45.0
        private const val STOP_PROXIMITY_M = 65.0
        private const val APPROACHING_STOP_M = 230.0
        const val USER_GPS_STALE_MS = 60_000L
    }
}
