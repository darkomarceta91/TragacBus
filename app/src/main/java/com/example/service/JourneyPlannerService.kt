package com.example.service

import com.example.data.model.AlternativeBoardingStop
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DirectionConfidence
import com.example.data.model.EdgeConfidence
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.TransferConnection
import com.example.data.model.TransitLeg
import com.example.data.model.WalkingLeg
import java.util.PriorityQueue
import kotlin.math.roundToInt

/**
 * Multi-line public transit journey planner for Banja Luka.
 *
 * Supports:
 * - Direct journeys (0 transfers) — preserves all existing direct-route capabilities.
 * - Single-transfer journeys (1 transfer) with physical walking connections between stops.
 * - Two-transfer journeys (2 transfers) ONLY when genuinely justified over direct/1-transfer routes.
 *
 * Uses Dijkstra over the validated geometric stop-to-stop transit graph built by [TransitGraphService],
 * never assumes JSON array order is driving order, and never fabricates ETA or total travel time.
 */
class JourneyPlannerService(
    private val routeAnalysisService: RouteAnalysisService,
    private val stopMatchingService: StopMatchingService,
    private val walkingDirectionsService: WalkingDirectionsService,
    private val arrivalEstimationService: ArrivalEstimationService,
    private val transitGraphService: TransitGraphService = TransitGraphService(),
    private val transferDiscoveryService: TransferDiscoveryService = TransferDiscoveryService(walkingDirectionsService),
    private val journeyScoringService: JourneyScoringService = JourneyScoringService(),
    private val scheduleService: ScheduleService? = null,
) {

    data class PlannerConfig(
        val maxTransfers: Int = DEFAULT_MAX_TRANSFERS,
        val defaultTransferWalkMeters: Double = TransferDiscoveryService.DEFAULT_MAX_TRANSFER_WALK_M,
        val extendedTransferWalkMeters: Double = TransferDiscoveryService.EXTENDED_MAX_TRANSFER_WALK_M,
        val maxOriginWalkMeters: Double = MAX_ORIGIN_WALK_M,
        val maxDestinationWalkMeters: Double = MAX_DESTINATION_WALK_M,
        val allowExtendedTransferFallback: Boolean = true,
        val blockedTransferStopPairs: Set<Pair<String, String>> = emptySet(),
        val maxResults: Int = 3,
        val requireActiveBus: Boolean = true,
        val allowScheduledDepartures: Boolean? = null,
        val requiredBoardingStopId: String? = null,
    )

    private fun resolveAllowScheduled(config: PlannerConfig): Boolean =
        config.allowScheduledDepartures ?: (scheduleService != null)

    private fun isLegArrivalEligible(
        arrival: com.example.data.model.StopArrival,
        route: BusRoute,
        vehicles: List<BusVehicle>,
        allowScheduledDepartures: Boolean,
    ): Boolean {
        if (arrivalEstimationService.isCatchableLiveArrivalEligible(arrival, route, vehicles)) {
            return true
        }
        if (!allowScheduledDepartures) return false
        // State B: opposite-side bus turning around + confirmed next 2026 terminal departure
        if (arrival.requiresTurnaround && !arrival.plannedDepartureTime.isNullOrBlank()) {
            return true
        }
        // State C: bus hasn't departed terminal yet + confirmed next 2026 terminal departure
        if (arrival.source == EtaSource.OFFICIAL_SCHEDULE && !arrival.plannedDepartureTime.isNullOrBlank()) {
            return true
        }
        return false
    }

    /**
     * Backwards-compatible direct-only planner preserved for existing callers & tests.
     */
    fun planDirectJourneys(
        origin: GeoCoord,
        destination: GeoCoord,
        routes: List<BusRoute>,
        vehicles: List<BusVehicle>,
        requireActiveBus: Boolean = true,
    ): List<JourneyOption> {
        walkingDirectionsService.setStreetCorridors(routes.flatMap { it.ways })
        val graph = transitGraphService.buildOrGetGraph(routes)
        val rawOptions = buildDirectOptionsFromAnalysis(
            origin = origin,
            destination = destination,
            routes = routes,
            vehicles = vehicles,
            graph = graph,
            requireActiveBus = requireActiveBus,
        )
        val sorted = rawOptions.sortedBy { it.practicalityScore }
        return sorted.mapIndexed { idx, opt -> opt.copy(isRecommended = idx == 0) }
    }

    data class JourneySearchDiagnostic(
        val graphCandidatesCount: Int = 0,
        val sampleGraphCandidateLabel: String? = null,
        val sampleTransferStopName: String? = null,
        val missingBusLineCodes: List<String> = emptyList(),
        val rejectedNoGps: Int = 0,
        val rejectedStaleGps: Int = 0,
        val rejectedWrongDirection: Int = 0,
        val rejectedOffRoute: Int = 0,
        val reasonSummary: String? = null,
    )

    data class JourneyPlanResult(
        val options: List<JourneyOption>,
        val diagnostic: JourneySearchDiagnostic? = null,
    )

    /**
     * Smart multi-line planner supporting 0, 1, and (when justified) 2 transfers.
     *
     * [isCancelled] enables prompt cooperative cancellation from coroutines without altering
     * the search algorithm or transfer/ranking rules.
     */
    fun planJourneys(
        origin: GeoCoord,
        destination: GeoCoord,
        routes: List<BusRoute>,
        vehicles: List<BusVehicle>,
        config: PlannerConfig = PlannerConfig(),
        isCancelled: () -> Boolean = { false },
    ): List<JourneyOption> = planJourneysWithDiagnostics(
        origin = origin,
        destination = destination,
        routes = routes,
        vehicles = vehicles,
        config = config,
        isCancelled = isCancelled,
    ).options

    /**
     * Same multi-line planner as [planJourneys], plus structured graph-vs-GPS diagnostics
     * so the UI can explain honestly when valid transfer paths exist in the transit graph
     * but lack a valid active GPS bus on one or more legs.
     */
    fun planJourneysWithDiagnostics(
        origin: GeoCoord,
        destination: GeoCoord,
        routes: List<BusRoute>,
        vehicles: List<BusVehicle>,
        config: PlannerConfig = PlannerConfig(),
        isCancelled: () -> Boolean = { false },
    ): JourneyPlanResult {
        if (routes.isEmpty() || isCancelled()) return JourneyPlanResult(emptyList())

        val searchId = TransitPerfLogger.nextSearchId()
        val totalStartNs = System.nanoTime()
        val diag = DiagnosticCounters()
        val validCoordVehicles = vehicles.count {
            it.trackerId.isNotBlank() && BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon)
        }
        val missingTsVehicles = vehicles.count { it.timestampSec <= 0L }
        val staleVehicles = vehicles.count { arrivalEstimationService.isVehicleStale(it) }
        val freshVehicles = vehicles.count {
            it.trackerId.isNotBlank() &&
                BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon) &&
                !arrivalEstimationService.isVehicleStale(it)
        }
        val freshWithMotion = vehicles.count {
            it.trackerId.isNotBlank() &&
                BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon) &&
                !arrivalEstimationService.isVehicleStale(it) &&
                arrivalEstimationService.hasUsableMotion(it)
        }
        val validOrigin = origin.lat.isFinite() && origin.lon.isFinite() &&
            BlInfoLiveBusService.isValidBanjaLukaCoordinate(origin.lat, origin.lon)
        val validDest = destination.lat.isFinite() && destination.lon.isFinite() &&
            BlInfoLiveBusService.isValidBanjaLukaCoordinate(destination.lat, destination.lon)

        TransitPerfLogger.info(
            "[#$searchId] SEARCH_START thread=${TransitPerfLogger.currentThreadName()} routes=${routes.size} vehicles=${vehicles.size} maxTx=${config.maxTransfers} t=${System.currentTimeMillis()}"
        )
        TransitPerfLogger.info(
            "[#$searchId] PLANNER_REQUEST routes=${routes.size} vehicles=${vehicles.size} maxTransfers=${config.maxTransfers} " +
                "requireActiveBus=${config.requireActiveBus} maxOriginWalkM=${config.maxOriginWalkMeters.toInt()} " +
                "maxDestWalkM=${config.maxDestinationWalkMeters.toInt()} validOrigin=$validOrigin validDest=$validDest"
        )
        TransitPerfLogger.info(
            "[#$searchId] GPS_ACTIVE_VEHICLES total=${vehicles.size} validCoords=$validCoordVehicles " +
                "stale=$staleVehicles missingTs=$missingTsVehicles fresh=$freshVehicles freshWithMotion=$freshWithMotion " +
                "activeLines=${vehicles.map { it.line }.distinct().sorted().size}"
        )

        // Initialize mapped Banja Luka street corridors for realistic walking paths & distances
        TransitPerfLogger.tracePhase(searchId, "setStreetCorridors") {
            walkingDirectionsService.setStreetCorridors(routes.flatMap { it.ways })
        }
        if (isCancelled()) {
            TransitPerfLogger.info("[#$searchId] SEARCH_CANCELLED after=setStreetCorridors")
            return JourneyPlanResult(emptyList())
        }

        // Build/retrieve validated geometric transit graph
        val graph = TransitPerfLogger.tracePhase(searchId, "buildOrGetGraph") {
            transitGraphService.buildOrGetGraph(routes)
        }
        val edgeCount = graph.outgoingEdges.values.sumOf { it.size }
        TransitPerfLogger.info(
            "[#$searchId] GRAPH nodes=${graph.allStops.size} edges=$edgeCount routes=${graph.routesByCode.size}"
        )
        TransitPerfLogger.info(
            "[#$searchId] GRAPH_CANDIDATES nodes=${graph.allStops.size} edges=$edgeCount routes=${graph.routesByCode.size}"
        )
        if (isCancelled()) {
            TransitPerfLogger.info("[#$searchId] SEARCH_CANCELLED after=buildOrGetGraph")
            return JourneyPlanResult(emptyList())
        }

        // Step 1: Collect existing direct-route candidates so direct service is never regressed,
        //         enforcing actual computed walking distance limits.
        val candidates = ArrayList<JourneyOption>()
        val allowScheduled = resolveAllowScheduled(config)
        val directOptions = TransitPerfLogger.tracePhase(searchId, "directAnalysis") {
            try {
                buildDirectOptionsFromAnalysis(
                    origin = origin,
                    destination = destination,
                    routes = routes,
                    vehicles = vehicles,
                    graph = graph,
                    isCancelled = isCancelled,
                    requireActiveBus = config.requireActiveBus,
                    allowScheduledDepartures = allowScheduled,
                    requiredBoardingStopId = config.requiredBoardingStopId,
                    diag = diag,
                ).filter {
                    val withinWalk = it.walkToBoarding.distanceMeters <= config.maxOriginWalkMeters &&
                        it.walkFromAlighting.distanceMeters <= config.maxDestinationWalkMeters
                    if (!withinWalk) diag.recordStopMatch("walk_limit_exceeded:${it.lineCode}")
                    withinWalk
                }
            } catch (t: Throwable) {
                TransitPerfLogger.warn("[#$searchId] directAnalysis recovered from ${t::class.simpleName}:${t.message}", t)
                emptyList()
            }
        }
        candidates.addAll(directOptions)
        TransitPerfLogger.info(
            "[#$searchId] DIRECT_CANDIDATES routeMatches=${diag.directRouteMatches} accepted=${directOptions.size}"
        )
        if (isCancelled()) {
            TransitPerfLogger.info("[#$searchId] SEARCH_CANCELLED after=directAnalysis")
            return JourneyPlanResult(emptyList())
        }

        // Step 2: Run multi-line Dijkstra search with default transfer threshold (300 m)
        val graphCandidates = TransitPerfLogger.tracePhase(searchId, "multiLineSearch_default") {
            try {
                runMultiLineSearch(
                    searchId = searchId,
                    origin = origin,
                    destination = destination,
                    graph = graph,
                    vehicles = vehicles,
                    config = config,
                    activeTransferWalkMeters = config.defaultTransferWalkMeters,
                    isCancelled = isCancelled,
                    diag = diag,
                )
            } catch (t: Throwable) {
                TransitPerfLogger.warn("[#$searchId] multiLineSearch_default recovered from ${t::class.simpleName}:${t.message}", t)
                emptyList()
            }
        }
        candidates.addAll(graphCandidates)
        if (isCancelled()) {
            TransitPerfLogger.info("[#$searchId] SEARCH_CANCELLED after=multiLineSearch_default")
            return JourneyPlanResult(emptyList())
        }

        // Step 3: If no route exists under default 300 m threshold and fallback is enabled,
        //         retry with extended threshold (e.g. 550 m) and clearly mark longer transfer walks.
        if (candidates.isEmpty() && config.allowExtendedTransferFallback && config.maxTransfers > 0 &&
            config.extendedTransferWalkMeters > config.defaultTransferWalkMeters
        ) {
            val fallbackCandidates = TransitPerfLogger.tracePhase(searchId, "multiLineSearch_extended") {
                try {
                    runMultiLineSearch(
                        searchId = searchId,
                        origin = origin,
                        destination = destination,
                        graph = graph,
                        vehicles = vehicles,
                        config = config,
                        activeTransferWalkMeters = config.extendedTransferWalkMeters,
                        isCancelled = isCancelled,
                        diag = diag,
                    )
                } catch (t: Throwable) {
                    TransitPerfLogger.warn("[#$searchId] multiLineSearch_extended recovered from ${t::class.simpleName}:${t.message}", t)
                    emptyList()
                }
            }
            candidates.addAll(fallbackCandidates)
        }
        if (isCancelled()) {
            TransitPerfLogger.info("[#$searchId] SEARCH_CANCELLED after=multiLineSearch_extended")
            return JourneyPlanResult(emptyList())
        }

        // Step 4: Deduplicate, filter unjustified 2-transfer options, and pick top 3 distinct winners
        val ranked = TransitPerfLogger.tracePhase(searchId, "rankingAndScoring") {
            journeyScoringService.selectBestDistinctOptions(
                candidates = candidates,
                maxResults = config.maxResults,
            )
        }
        val totalMs = (System.nanoTime() - totalStartNs) / 1_000_000.0
        TransitPerfLogger.info(
            "[#$searchId] TRANSFER_CANDIDATES lookups=${diag.transferLookupCalls} edgesFound=${diag.transferEdgesFound} " +
                "materialized1Tx=${diag.materialized1Tx} materialized2Tx=${diag.materialized2Tx} accepted1Tx=${diag.accepted1Tx} accepted2Tx=${diag.accepted2Tx}"
        )
        TransitPerfLogger.info("[#$searchId] REJECTED_NO_GPS count=${diag.rejectedNoGps} reasons=${diag.noGpsReasons.take(12)}")
        TransitPerfLogger.info("[#$searchId] REJECTED_STALE_GPS count=${diag.rejectedStaleGps} reasons=${diag.staleGpsReasons.take(12)}")
        TransitPerfLogger.info("[#$searchId] REJECTED_WRONG_DIRECTION count=${diag.rejectedWrongDirection} reasons=${diag.wrongDirReasons.take(12)}")
        TransitPerfLogger.info("[#$searchId] REJECTED_OFF_ROUTE count=${diag.rejectedOffRoute} reasons=${diag.offRouteReasons.take(12)}")
        TransitPerfLogger.info("[#$searchId] REJECTED_STOP_MATCH count=${diag.rejectedStopMatch} reasons=${diag.stopMatchReasons.take(12)}")
        TransitPerfLogger.info(
            "[#$searchId] FINAL_RECOMMENDATIONS rawCandidates=${candidates.size} returned=${ranked.size} " +
                "lines=${ranked.map { it.lineSequenceLabel }} totalMs=${TransitPerfLogger.formatMs(totalMs)}"
        )
        TransitPerfLogger.info(
            "[#$searchId] SEARCH_END totalMs=${TransitPerfLogger.formatMs(totalMs)} thread=${TransitPerfLogger.currentThreadName()} rawCandidates=${candidates.size} returned=${ranked.size} lastOk=${TransitPerfLogger.getLastCompletedPhase()}"
        )
        val searchDiagnostic = if (ranked.isEmpty() && config.requireActiveBus && !isCancelled()) {
            buildEmptySearchDiagnostic(
                searchId = searchId,
                origin = origin,
                destination = destination,
                graph = graph,
                vehicles = vehicles,
                config = config,
                diag = diag,
                isCancelled = isCancelled,
            )
        } else {
            null
        }
        if (searchDiagnostic != null) {
            TransitPerfLogger.info(
                "[#$searchId] EMPTY_DIAG graphCount=${searchDiagnostic.graphCandidatesCount} " +
                    "sample=${searchDiagnostic.sampleGraphCandidateLabel} txStop=${searchDiagnostic.sampleTransferStopName} " +
                    "missingLines=${searchDiagnostic.missingBusLineCodes}"
            )
        }
        return JourneyPlanResult(options = ranked, diagnostic = searchDiagnostic)
    }

    private fun buildEmptySearchDiagnostic(
        searchId: Long,
        origin: GeoCoord,
        destination: GeoCoord,
        graph: TransitGraphService.TransitGraph,
        vehicles: List<BusVehicle>,
        config: PlannerConfig,
        diag: DiagnosticCounters,
        isCancelled: () -> Boolean,
    ): JourneySearchDiagnostic {
        val graphOnlyConfig = config.copy(requireActiveBus = false)
        val graphOnlyCandidates = try {
            runMultiLineSearch(
                searchId = searchId,
                origin = origin,
                destination = destination,
                graph = graph,
                vehicles = emptyList(),
                config = graphOnlyConfig,
                activeTransferWalkMeters = if (config.allowExtendedTransferFallback) {
                    maxOf(config.defaultTransferWalkMeters, config.extendedTransferWalkMeters)
                } else {
                    config.defaultTransferWalkMeters
                },
                isCancelled = isCancelled,
                diag = null,
            )
        } catch (_: Throwable) {
            emptyList()
        }
        val bestGraph = journeyScoringService.selectBestDistinctOptions(
            candidates = graphOnlyCandidates,
            maxResults = 3,
        ).firstOrNull()
        val missingLines = bestGraph?.legs?.mapNotNull { leg ->
            val route = graph.routesByCode[leg.lineCode] ?: return@mapNotNull leg.lineCode
            val check = arrivalEstimationService.estimateCatchableArrivalForLine(
                stop = leg.boardingStop,
                route = route,
                vehicles = vehicles,
                minWalkMinutes = 0,
                targetAlightingStop = leg.alightingStop,
            )
            if (arrivalEstimationService.isCatchableLiveArrivalEligible(check.catchable, route, vehicles)) {
                null
            } else {
                leg.lineCode
            }
        }?.distinct().orEmpty()
        val txStopName = bestGraph?.transfers?.firstOrNull()?.fromStop?.name
        val summary = when {
            bestGraph != null && bestGraph.isMultiLine && missingLines.isNotEmpty() -> {
                val txPart = txStopName?.let { " preko $it" }.orEmpty()
                "Pronađena je ruta sa presjedanjem (${bestGraph.lineSequenceLabel}$txPart), " +
                    "ali trenutno nema aktivnog GPS autobusa u odgovarajućem smjeru na liniji: ${missingLines.joinToString(", ")}."
            }
            bestGraph != null && missingLines.isNotEmpty() -> {
                "Pronađena je direktna linija (${bestGraph.lineSequenceLabel}), " +
                    "ali trenutno nema aktivnog GPS autobusa u odgovarajućem smjeru."
            }
            bestGraph != null -> {
                "Pronađena je moguća putanja (${bestGraph.lineSequenceLabel}), ali nijedan aktivan GPS autobus trenutno ne ispunjava uslove smjera i svježine signala."
            }
            else -> null
        }
        return JourneySearchDiagnostic(
            graphCandidatesCount = graphOnlyCandidates.size,
            sampleGraphCandidateLabel = bestGraph?.lineSequenceLabel,
            sampleTransferStopName = txStopName,
            missingBusLineCodes = missingLines,
            rejectedNoGps = diag.rejectedNoGps,
            rejectedStaleGps = diag.rejectedStaleGps,
            rejectedWrongDirection = diag.rejectedWrongDirection,
            rejectedOffRoute = diag.rejectedOffRoute,
            reasonSummary = summary,
        )
    }

    private class DiagnosticCounters {
        var directRouteMatches: Int = 0
        var transferLookupCalls: Int = 0
        var transferEdgesFound: Int = 0
        var materialized1Tx: Int = 0
        var materialized2Tx: Int = 0
        var accepted1Tx: Int = 0
        var accepted2Tx: Int = 0
        var rejectedNoGps: Int = 0
        var rejectedStaleGps: Int = 0
        var rejectedWrongDirection: Int = 0
        var rejectedOffRoute: Int = 0
        var rejectedStopMatch: Int = 0
        val noGpsReasons = LinkedHashSet<String>()
        val staleGpsReasons = LinkedHashSet<String>()
        val wrongDirReasons = LinkedHashSet<String>()
        val offRouteReasons = LinkedHashSet<String>()
        val stopMatchReasons = LinkedHashSet<String>()

        fun recordRejection(res: ArrivalEstimationService.RejectionDiagnostic) {
            when (res.category) {
                ArrivalEstimationService.RejectionCategory.NO_GPS -> {
                    rejectedNoGps++
                    noGpsReasons.add(res.reason)
                }
                ArrivalEstimationService.RejectionCategory.STALE_GPS -> {
                    rejectedStaleGps++
                    staleGpsReasons.add(res.reason)
                }
                ArrivalEstimationService.RejectionCategory.WRONG_DIRECTION -> {
                    rejectedWrongDirection++
                    wrongDirReasons.add(res.reason)
                }
                ArrivalEstimationService.RejectionCategory.OFF_ROUTE -> {
                    rejectedOffRoute++
                    offRouteReasons.add(res.reason)
                }
            }
        }

        fun recordWrongDirection(reason: String) {
            rejectedWrongDirection++
            wrongDirReasons.add(reason)
        }

        fun recordStopMatch(reason: String) {
            rejectedStopMatch++
            stopMatchReasons.add(reason)
        }
    }

    private fun buildDirectOptionsFromAnalysis(
        origin: GeoCoord,
        destination: GeoCoord,
        routes: List<BusRoute>,
        vehicles: List<BusVehicle>,
        graph: TransitGraphService.TransitGraph,
        isCancelled: () -> Boolean = { false },
        requireActiveBus: Boolean = true,
        allowScheduledDepartures: Boolean = scheduleService != null,
        requiredBoardingStopId: String? = null,
        diag: DiagnosticCounters? = null,
    ): List<JourneyOption> {
        val candidates = routeAnalysisService.findCandidateRoutes(destination, routes)
        diag?.let { it.directRouteMatches += candidates.size }
        if (candidates.isEmpty()) return emptyList()

        return candidates.mapNotNull { candidate ->
            if (isCancelled()) return emptyList()
            val match = stopMatchingService.matchBoardingStop(
                origin = origin,
                candidate = candidate,
                vehicles = vehicles,
                arrivalEstimationService = arrivalEstimationService,
                requiredBoardingStopId = requiredBoardingStopId,
            ) ?: run {
                diag?.recordStopMatch("no_boarding_stop:${candidate.route.code}")
                return@mapNotNull null
            }

            val walkToBoarding = walkingDirectionsService.buildWalkingLeg(
                from = origin,
                to = GeoCoord(match.boardingStop.lat, match.boardingStop.lon),
            )
            val walkFromAlighting = walkingDirectionsService.buildWalkingLeg(
                from = GeoCoord(match.alightingStop.lat, match.alightingStop.lon),
                to = destination,
            )

            val catchableRes = if (match.isDirectionAmbiguous) {
                // Never invent or attach an ETA when carriageway/travel direction is unconfirmed!
                ArrivalEstimationService.CatchableArrivalResult(
                    catchable = com.example.data.model.StopArrival(
                        id = "UNCONFIRMED_${candidate.route.code}_${match.boardingStop.id}",
                        lineCode = candidate.route.code,
                        lineColorHex = candidate.route.colorHex,
                        destination = candidate.route.name,
                        direction = match.directionLabel ?: candidate.route.name,
                        etaMinutes = null,
                        scheduledTime = null,
                        source = EtaSource.UNAVAILABLE,
                        trackerId = null,
                        distanceMeters = null,
                        etaStatus = com.example.data.model.EtaStatus.UNAVAILABLE,
                    ),
                    missedEarlierEtaMinutes = null,
                    arrivalClockTime = null,
                )
            } else {
                arrivalEstimationService.estimateCatchableArrivalForLine(
                    stop = match.boardingStop,
                    route = candidate.route,
                    vehicles = vehicles,
                    minWalkMinutes = walkToBoarding.durationMinutes,
                    targetAlightingStop = match.alightingStop,
                )
            }
            val lineArrival = catchableRes.catchable
            if (requireActiveBus && !isLegArrivalEligible(lineArrival, candidate.route, vehicles, allowScheduledDepartures)) {
                diag?.let {
                    if (match.isDirectionAmbiguous) {
                        it.recordWrongDirection("ambiguous_direction:${candidate.route.code}")
                    } else {
                        it.recordRejection(
                            arrivalEstimationService.diagnoseEligibilityFailure(
                                arrival = lineArrival,
                                route = candidate.route,
                                vehicles = vehicles,
                                boardingStop = match.boardingStop,
                                alightingStop = match.alightingStop,
                            )
                        )
                    }
                }
                return@mapNotNull null
            }

            // Prefer graph-reconstructed stop order & polyline if available for this exact pair
            val graphLeg = extractShortestSingleLineLegFromGraph(
                graph = graph,
                routeCode = candidate.route.code,
                boardingStop = match.boardingStop,
                alightingStop = match.alightingStop,
            )

            val quality = graph.getQuality(candidate.route.code)
            val isIncomplete = quality == null || !quality.isOrderComplete || !quality.isDirectionReliable

            val rideDist = graphLeg?.distanceMeters ?: match.rideDistanceMeters
            // Never let the undirected transit graph overwrite an unconfirmed/ambiguous carriageway direction!
            val effConfidence = when {
                match.isDirectionAmbiguous -> DirectionConfidence.NEAREST_STOP_UNVERIFIED
                match.directionConfidence == DirectionConfidence.SEGMENT_VERIFIED -> DirectionConfidence.SEGMENT_VERIFIED
                graphLeg != null -> DirectionConfidence.NEAREST_STOP_UNVERIFIED
                else -> match.directionConfidence
            }
            val rideMinutes = if (rideDist != null && effConfidence == DirectionConfidence.SEGMENT_VERIFIED) {
                (rideDist / AVG_URBAN_BUS_SPEED_MPM).roundToInt().coerceAtLeast(1)
            } else {
                null
            }

            val waitMinutes = lineArrival.etaMinutes
            val totalMinutes = if (waitMinutes != null && rideMinutes != null) {
                waitMinutes + rideMinutes + walkFromAlighting.durationMinutes
            } else {
                null
            }

            val legStops = graphLeg?.stops ?: listOf(match.boardingStop, match.alightingStop)
            val legStopsCount = graphLeg?.let { it.stops.size - 1 } ?: match.stopsCount
            val matchingVehicles = vehicles.filter {
                arrivalEstimationService.isVehicleEligibleForLiveMap(it, candidate.route)
            }

            val legReliability = when {
                quality == null -> com.example.data.model.DataReliability.INFERRED
                quality.reliability == com.example.data.model.DataReliability.INVALID -> com.example.data.model.DataReliability.INVALID
                effConfidence == DirectionConfidence.NEAREST_STOP_UNVERIFIED -> com.example.data.model.DataReliability.AMBIGUOUS
                else -> quality.reliability
            }

            val leg = TransitLeg(
                lineCode = candidate.route.code,
                lineName = candidate.route.name,
                lineColorHex = candidate.route.colorHex,
                directionLabel = graphLeg?.directionLabel ?: match.directionLabel ?: candidate.route.name,
                boardingStop = match.boardingStop,
                alightingStop = match.alightingStop,
                intermediateStops = if (legStops.size > 2) legStops.subList(1, legStops.size - 1) else emptyList(),
                allStopsInOrder = if (graphLeg != null) legStops else emptyList(),
                stopsCount = legStopsCount,
                rideDistanceMeters = rideDist,
                rideDurationMinutes = rideMinutes,
                routePolyline = graphLeg?.polyline.orEmpty(),
                arrival = lineArrival,
                arrivalClockTime = catchableRes.arrivalClockTime,
                earliestMissedEtaMinutes = catchableRes.missedEarlierEtaMinutes,
                directionConfidence = effConfidence,
                edgeConfidence = graphLeg?.worstConfidence ?: if (effConfidence == DirectionConfidence.SEGMENT_VERIFIED) {
                    EdgeConfidence.SEGMENT_VERIFIED
                } else {
                    EdgeConfidence.CORRIDOR_UNVERIFIED
                },
                isRouteDataIncomplete = isIncomplete,
                matchingVehicles = matchingVehicles,
                reliability = legReliability,
                selectedVehicleTrackerId = lineArrival.trackerId,
                nextAlternativeEtaMinutes = lineArrival.nextAlternativeEtaMinutes,
            )

            val breakdown = journeyScoringService.scoreJourney(
                walkToFirst = walkToBoarding,
                walkFromLast = walkFromAlighting,
                legs = listOf(leg),
                transfers = emptyList(),
            )

            JourneyOption(
                id = "${candidate.route.code}_${match.boardingStop.id}_${match.alightingStop.id}",
                lineCode = candidate.route.code,
                lineName = candidate.route.name,
                lineColorHex = candidate.route.colorHex,
                directionLabel = leg.directionLabel,
                boardingStop = match.boardingStop,
                alightingStop = match.alightingStop,
                walkToBoarding = walkToBoarding,
                walkFromAlighting = walkFromAlighting,
                arrival = lineArrival,
                rideDistanceMeters = rideDist,
                rideDurationMinutes = rideMinutes,
                stopsCount = legStopsCount,
                totalDurationMinutes = totalMinutes,
                directionConfidence = effConfidence,
                matchingVehicles = matchingVehicles,
                practicalityScore = breakdown.totalCost,
                earliestMissedEtaMinutes = catchableRes.missedEarlierEtaMinutes,
                arrivalClockTime = catchableRes.arrivalClockTime,
                legs = listOf(leg),
                transfers = emptyList(),
                transferCount = 0,
                totalWalkDistanceMeters = walkToBoarding.distanceMeters + walkFromAlighting.distanceMeters,
                totalWalkDurationMinutes = walkToBoarding.durationMinutes + walkFromAlighting.durationMinutes,
                scoringBreakdown = breakdown,
                hasIncompleteDataWarning = isIncomplete,
                dataWarningNote = quality?.warnings?.firstOrNull(),
                reliability = legReliability,
                hasTimedTransferRisk = false,
                selectedTrackerIds = listOfNotNull(lineArrival.trackerId),
                alternativeBoardingStops = match.alternativeBoardingStops,
                isDirectionAmbiguous = match.isDirectionAmbiguous,
            )
        }
    }

    private data class SingleLineGraphPath(
        val stops: List<BusStop>,
        val polyline: List<GeoCoord>,
        val distanceMeters: Double,
        val directionLabel: String?,
        val worstConfidence: EdgeConfidence,
    )

    private fun extractShortestSingleLineLegFromGraph(
        graph: TransitGraphService.TransitGraph,
        routeCode: String,
        boardingStop: BusStop,
        alightingStop: BusStop,
    ): SingleLineGraphPath? {
        if (boardingStop.id == alightingStop.id) return null
        val dist = HashMap<String, Double>()
        val prevEdge = HashMap<String, TransitGraphService.TransitEdge>()
        dist[boardingStop.id] = 0.0

        data class NodeItem(val stopId: String, val g: Double)
        val pq = PriorityQueue<NodeItem>(compareBy { it.g })
        pq.add(NodeItem(boardingStop.id, 0.0))

        var found = false
        while (pq.isNotEmpty()) {
            val cur = pq.poll() ?: break
            if (cur.g > (dist[cur.stopId] ?: Double.POSITIVE_INFINITY) + 0.01) continue
            if (cur.stopId == alightingStop.id) {
                found = true
                break
            }
            for (edge in graph.getOutgoing(cur.stopId)) {
                if (edge.routeCode != routeCode) continue
                val nextG = cur.g + edge.distanceMeters
                if (nextG < (dist[edge.toStopId] ?: Double.POSITIVE_INFINITY)) {
                    dist[edge.toStopId] = nextG
                    prevEdge[edge.toStopId] = edge
                    pq.add(NodeItem(edge.toStopId, nextG))
                }
            }
        }
        if (!found) return null

        val edges = ArrayList<TransitGraphService.TransitEdge>()
        var cursor = alightingStop.id
        while (cursor != boardingStop.id) {
            val e = prevEdge[cursor] ?: break
            edges.add(e)
            cursor = e.fromStopId
        }
        if (edges.isEmpty()) return null
        edges.reverse()

        val stops = ArrayList<BusStop>(edges.size + 1)
        stops.add(boardingStop)
        val poly = ArrayList<GeoCoord>()
        var totalDist = 0.0
        var worstConf = EdgeConfidence.SEGMENT_VERIFIED
        edges.forEach { e ->
            graph.stopsById[e.toStopId]?.let { stops.add(it) }
            if (poly.isEmpty()) poly.addAll(e.polyline)
            else poly.addAll(e.polyline.drop(1))
            totalDist += e.distanceMeters
            if (e.edgeConfidence.ordinal > worstConf.ordinal) worstConf = e.edgeConfidence
        }
        return SingleLineGraphPath(
            stops = stops,
            polyline = poly,
            distanceMeters = totalDist,
            directionLabel = edges.lastOrNull()?.directionLabel,
            worstConfidence = worstConf,
        )
    }

    private sealed class PathStep {
        data class Ride(val edge: TransitGraphService.TransitEdge) : PathStep()
        data class Transfer(val connection: TransferConnection) : PathStep()
    }

    private class StepNode(
        val step: PathStep,
        val prev: StepNode?,
    )

    private class SearchState(
        val stopId: String,
        val lineCode: String,
        val transfersUsed: Int,
        val gCost: Double,
        val stepHead: StepNode?,
        val usedLines: Set<String>,
        val parentState: SearchState?,
        val startWalkLeg: WalkingLeg,
        val startStop: BusStop,
        val lastEdgeMoved: Boolean, // prevents transferring immediately at boarding stop before riding
    ) {
        fun hasVisitedStop(targetStopId: String): Boolean {
            var cur: SearchState? = this
            while (cur != null) {
                if (cur.stopId == targetStopId) return true
                cur = cur.parentState
            }
            return false
        }

        fun extractSteps(): List<PathStep> {
            val out = ArrayList<PathStep>()
            var cur = stepHead
            while (cur != null) {
                out.add(cur.step)
                cur = cur.prev
            }
            out.reverse()
            return out
        }
    }

    private fun runMultiLineSearch(
        searchId: Long,
        origin: GeoCoord,
        destination: GeoCoord,
        graph: TransitGraphService.TransitGraph,
        vehicles: List<BusVehicle>,
        config: PlannerConfig,
        activeTransferWalkMeters: Double,
        isCancelled: () -> Boolean,
        diag: DiagnosticCounters? = null,
    ): List<JourneyOption> {
        val pinnedStopId = config.requiredBoardingStopId?.takeIf { it.isNotBlank() }
        val originStops = if (pinnedStopId != null) {
            val pinned = graph.stopsById[pinnedStopId]
            if (pinned != null) {
                val walkLeg = walkingDirectionsService.buildWalkingLeg(origin, GeoCoord(pinned.lat, pinned.lon))
                listOf(pinned to walkLeg)
            } else {
                emptyList()
            }
        } else {
            graph.allStops.mapNotNull { stop ->
                if (isCancelled()) return emptyList()
                val straight = GeoMath.distanceMeters(origin, GeoCoord(stop.lat, stop.lon))
                if (straight > config.maxOriginWalkMeters) return@mapNotNull null
                val walkLeg = walkingDirectionsService.buildWalkingLeg(origin, GeoCoord(stop.lat, stop.lon))
                if (walkLeg.distanceMeters > config.maxOriginWalkMeters) null else stop to walkLeg
            }.sortedBy { it.second.distanceMeters }.take(MAX_START_STOPS)
        }

        val destStopWalks = HashMap<String, WalkingLeg>()
        for (stop in graph.allStops) {
            if (isCancelled()) return emptyList()
            val straight = GeoMath.distanceMeters(GeoCoord(stop.lat, stop.lon), destination)
            if (straight <= config.maxDestinationWalkMeters) {
                val walkLeg = walkingDirectionsService.buildWalkingLeg(GeoCoord(stop.lat, stop.lon), destination)
                if (walkLeg.distanceMeters <= config.maxDestinationWalkMeters) {
                    destStopWalks[stop.id] = walkLeg
                }
            }
        }

        TransitPerfLogger.info(
            "[#$searchId] MATCHED_ORIGIN_STOPS count=${originStops.size} thresholdM=${activeTransferWalkMeters.toInt()} " +
                "stopIds=${originStops.map { it.first.id }}"
        )
        TransitPerfLogger.info(
            "[#$searchId] MATCHED_DESTINATION_STOPS count=${destStopWalks.size} thresholdM=${activeTransferWalkMeters.toInt()} " +
                "stopIds=${destStopWalks.keys.take(12)}"
        )

        if (originStops.isEmpty() || destStopWalks.isEmpty()) {
            diag?.recordStopMatch("no_origin_or_dest_stops(orig=${originStops.size},dest=${destStopWalks.size})")
            return emptyList()
        }

        var transferLookupCalls = 0
        var totalTransferCandidates = 0
        // Cache transfer lookups, wrong-side checks, and live ETA evaluations per search so Dijkstra stays very fast
        val transferCache = HashMap<String, List<TransferConnection>>()
        val wrongSideCache = HashMap<String, Boolean>()
        val arrivalCache = HashMap<String, ArrivalEstimationService.CatchableArrivalResult>()
        fun isWrongSide(route: BusRoute, boarding: BusStop, alighting: BusStop): Boolean {
            val key = "${route.code}|${boarding.id}|${alighting.id}"
            return wrongSideCache.getOrPut(key) {
                stopMatchingService.isOppositeSideWrongDirectionStop(
                    route = route,
                    candidateStop = boarding,
                    alightingStop = alighting,
                )
            }
        }
        fun getTransfers(stop: BusStop, lineCode: String): List<TransferConnection> {
            val key = "${stop.id}|$lineCode"
            return transferCache.getOrPut(key) {
                transferLookupCalls++
                diag?.let { it.transferLookupCalls++ }
                val found = transferDiscoveryService.findTransfersFromStop(
                    fromStop = stop,
                    fromLineCode = lineCode,
                    allStops = graph.allStops,
                    destination = destination,
                    graph = graph,
                    maxWalkMeters = activeTransferWalkMeters,
                    defaultThresholdMeters = config.defaultTransferWalkMeters,
                    blockedStopPairs = config.blockedTransferStopPairs,
                )
                totalTransferCandidates += found.size
                diag?.let { it.transferEdgesFound += found.size }
                found
            }
        }

        // State key: (stopId, lineCode, transfersUsed)
        val bestCostByState = HashMap<String, Double>()
        val pq = PriorityQueue<SearchState>(compareBy { it.gCost + heuristicToDest(it.stopId, graph, destination) })

        originStops.forEach { (startStop, walkLeg) ->
            startStop.lines.filter { it in graph.routesByCode }.forEach { lineCode ->
                val stateKey = "${startStop.id}|$lineCode|0"
                val startCost = walkLeg.distanceMeters * SEARCH_WALK_WEIGHT
                val prevBest = bestCostByState[stateKey]
                if (prevBest == null || startCost < prevBest) {
                    bestCostByState[stateKey] = startCost
                    pq.add(
                        SearchState(
                            stopId = startStop.id,
                            lineCode = lineCode,
                            transfersUsed = 0,
                            gCost = startCost,
                            stepHead = null,
                            usedLines = setOf(lineCode),
                            parentState = null,
                            startWalkLeg = walkLeg,
                            startStop = startStop,
                            lastEdgeMoved = false,
                        )
                    )
                }
            }
        }

        val discoveredRawOptions = ArrayList<JourneyOption>()
        val bestByLineSeqAndStops = HashSet<String>()
        var expandedNodes = 0
        var materializedCount = 0

        while (pq.isNotEmpty() && expandedNodes < MAX_SEARCH_EXPANSIONS && discoveredRawOptions.size < MAX_RAW_CANDIDATES) {
            if (isCancelled()) {
                TransitPerfLogger.info(
                    "[#$searchId] BFS_CANCELLED expanded=$expandedNodes txLookups=$transferLookupCalls txCandidates=$totalTransferCandidates"
                )
                return emptyList()
            }
            val cur = pq.poll() ?: break
            expandedNodes++

            val stateKey = "${cur.stopId}|${cur.lineCode}|${cur.transfersUsed}"
            val knownBest = bestCostByState[stateKey]
            if (knownBest != null && cur.gCost > knownBest + 0.01) continue

            // Check if current stop can alight & walk to destination (must have ridden at least 1 edge!)
            if (cur.lastEdgeMoved) {
                val endWalk = destStopWalks[cur.stopId]
                if (endWalk != null) {
                    val stopKey = "${cur.usedLines.sorted().joinToString(",")}|${cur.startStop.id}|${cur.stopId}|${cur.transfersUsed}"
                    if (stopKey !in bestByLineSeqAndStops) {
                        materializedCount++
                        if (cur.transfersUsed == 1) diag?.let { it.materialized1Tx++ }
                        if (cur.transfersUsed == 2) diag?.let { it.materialized2Tx++ }
                        val option = try {
                            materializeJourneyOption(
                                startWalk = cur.startWalkLeg,
                                endWalk = endWalk,
                                startStop = cur.startStop,
                                steps = cur.extractSteps(),
                                graph = graph,
                                vehicles = vehicles,
                                arrivalCache = arrivalCache,
                                requireActiveBus = config.requireActiveBus,
                                allowScheduledDepartures = resolveAllowScheduled(config),
                                diag = diag,
                            )
                        } catch (t: Throwable) {
                            TransitPerfLogger.warn("[#$searchId] materialize skipped: ${t::class.simpleName}:${t.message}", t)
                            null
                        }
                        if (option != null) {
                            val firstLeg = option.legs.firstOrNull()
                            val firstRoute = firstLeg?.let { graph.routesByCode[it.lineCode] }
                            val isOriginWrongSide = firstLeg != null && firstRoute != null &&
                                isWrongSide(firstRoute, firstLeg.boardingStop, firstLeg.alightingStop) &&
                                originStops.any { (altStop, _) ->
                                    altStop.id != firstLeg.boardingStop.id &&
                                        firstLeg.lineCode in altStop.lines &&
                                        GeoMath.distanceMeters(
                                            GeoCoord(firstLeg.boardingStop.lat, firstLeg.boardingStop.lon),
                                            GeoCoord(altStop.lat, altStop.lon),
                                        ) <= 250.0 &&
                                        !isWrongSide(firstRoute, altStop, firstLeg.alightingStop)
                                }
                            // Also guard EVERY transfer leg against picking the opposite side of the street!
                            val hasWrongSideTransferLeg = option.legs.drop(1).any { leg ->
                                val txRoute = graph.routesByCode[leg.lineCode] ?: return@any false
                                isWrongSide(txRoute, leg.boardingStop, leg.alightingStop) &&
                                    graph.allStops.any { altStop ->
                                        altStop.id != leg.boardingStop.id &&
                                            leg.lineCode in altStop.lines &&
                                            GeoMath.distanceMeters(
                                                GeoCoord(leg.boardingStop.lat, leg.boardingStop.lon),
                                                GeoCoord(altStop.lat, altStop.lon),
                                            ) <= 100.0 &&
                                            !isWrongSide(txRoute, altStop, leg.alightingStop)
                                    }
                            }
                            if (!isOriginWrongSide && !hasWrongSideTransferLeg) {
                                bestByLineSeqAndStops.add(stopKey)
                                discoveredRawOptions.add(option)
                                if (option.transferCount == 1) diag?.let { it.accepted1Tx++ }
                                if (option.transferCount == 2) diag?.let { it.accepted2Tx++ }
                            } else {
                                diag?.recordWrongDirection(
                                    if (isOriginWrongSide) "origin_wrong_side:${firstLeg?.lineCode}" else "transfer_wrong_side:${option.lineSequenceLabel}"
                                )
                            }
                        }
                    }
                }
            }

            // 1. Expand intra-line riding edges (stay on current lineCode)
            val outgoing = graph.getOutgoing(cur.stopId)
            for (edge in outgoing) {
                if (edge.routeCode != cur.lineCode) continue
                if (cur.hasVisitedStop(edge.toStopId)) continue
                val rideCost = edge.distanceMeters * SEARCH_RIDE_WEIGHT
                val nextG = cur.gCost + rideCost
                val nextKey = "${edge.toStopId}|${cur.lineCode}|${cur.transfersUsed}"
                val prev = bestCostByState[nextKey]
                if (prev == null || nextG < prev) {
                    bestCostByState[nextKey] = nextG
                    pq.add(
                        SearchState(
                            stopId = edge.toStopId,
                            lineCode = cur.lineCode,
                            transfersUsed = cur.transfersUsed,
                            gCost = nextG,
                            stepHead = StepNode(PathStep.Ride(edge), cur.stepHead),
                            usedLines = cur.usedLines, // shared immutable reference when line doesn't change!
                            parentState = cur,
                            startWalkLeg = cur.startWalkLeg,
                            startStop = cur.startStop,
                            lastEdgeMoved = true,
                        )
                    )
                }
            }

            // 2. Expand practical transfer edges (switch to another line, up to maxTransfers)
            if (cur.lastEdgeMoved && cur.transfersUsed < config.maxTransfers) {
                val fromStop = graph.stopsById[cur.stopId] ?: continue
                val transfers = getTransfers(fromStop, cur.lineCode)
                for (tx in transfers) {
                    if (tx.toLineCode in cur.usedLines) continue
                    val nextTxCount = cur.transfersUsed + 1
                    val txCost = SEARCH_TRANSFER_BASE_PENALTY +
                        tx.walkingLeg.distanceMeters * SEARCH_TRANSFER_WALK_WEIGHT +
                        (if (tx.exceedsDefaultThreshold) 380.0 else 0.0)
                    val nextG = cur.gCost + txCost
                    val nextKey = "${tx.toStop.id}|${tx.toLineCode}|$nextTxCount"
                    val prev = bestCostByState[nextKey]
                    if (prev == null || nextG < prev) {
                        bestCostByState[nextKey] = nextG
                        pq.add(
                            SearchState(
                                stopId = tx.toStop.id,
                                lineCode = tx.toLineCode,
                                transfersUsed = nextTxCount,
                                gCost = nextG,
                                stepHead = StepNode(PathStep.Transfer(tx), cur.stepHead),
                                usedLines = cur.usedLines + tx.toLineCode,
                                parentState = cur,
                                startWalkLeg = cur.startWalkLeg,
                                startStop = cur.startStop,
                                lastEdgeMoved = false, // must ride at least 1 stop on the new line
                            )
                        )
                    }
                }
            }
        }

        TransitPerfLogger.info(
            "[#$searchId] BFS_STATS thresholdM=${activeTransferWalkMeters.toInt()} startStops=${originStops.size} destStops=${destStopWalks.size} expanded=$expandedNodes txLookups=$transferLookupCalls txCandidates=$totalTransferCandidates materialized=$materializedCount accepted=${discoveredRawOptions.size}"
        )

        return discoveredRawOptions
    }

    private fun heuristicToDest(
        stopId: String,
        graph: TransitGraphService.TransitGraph,
        destination: GeoCoord,
    ): Double {
        val stop = graph.stopsById[stopId] ?: return 0.0
        val straight = GeoMath.distanceMeters(GeoCoord(stop.lat, stop.lon), destination)
        return straight * SEARCH_RIDE_WEIGHT * 0.85 // admissible lower bound
    }

    private fun materializeJourneyOption(
        startWalk: WalkingLeg,
        endWalk: WalkingLeg,
        startStop: BusStop,
        steps: List<PathStep>,
        graph: TransitGraphService.TransitGraph,
        vehicles: List<BusVehicle>,
        arrivalCache: MutableMap<String, ArrivalEstimationService.CatchableArrivalResult>? = null,
        requireActiveBus: Boolean = true,
        allowScheduledDepartures: Boolean = scheduleService != null,
        diag: DiagnosticCounters? = null,
    ): JourneyOption? {
        if (steps.isEmpty()) return null

        // Group consecutive Ride steps into TransitLegs separated by TransferConnections
        val groupedLegs = ArrayList<List<TransitGraphService.TransitEdge>>()
        val transfers = ArrayList<TransferConnection>()
        var currentRideEdges = ArrayList<TransitGraphService.TransitEdge>()

        steps.forEach { step ->
            when (step) {
                is PathStep.Ride -> currentRideEdges.add(step.edge)
                is PathStep.Transfer -> {
                    if (currentRideEdges.isNotEmpty()) {
                        groupedLegs.add(currentRideEdges)
                        currentRideEdges = ArrayList()
                    }
                    transfers.add(step.connection)
                }
            }
        }
        if (currentRideEdges.isNotEmpty()) {
            groupedLegs.add(currentRideEdges)
        }
        if (groupedLegs.isEmpty()) return null
        // Sanity check: transfers count must match legs.size - 1
        if (transfers.size != groupedLegs.size - 1) return null

        var runningMinTimeFromNow = startWalk.durationMinutes
        val transitLegs = ArrayList<TransitLeg>(groupedLegs.size)
        val enrichedTransfers = ArrayList<TransferConnection>(transfers.size)
        var allEtasKnown = true
        var allRideDurationsKnown = true
        var totalRideMeters = 0.0
        var totalRideMinutes = 0
        var anyIncompleteWarning = false
        var hasTimedTransferRisk = false
        var worstReliability = com.example.data.model.DataReliability.VERIFIED
        val warnings = ArrayList<String>()

        groupedLegs.forEachIndexed { legIdx, rideEdges ->
            val firstEdge = rideEdges.first()
            val lastEdge = rideEdges.last()
            val route = graph.routesByCode[firstEdge.routeCode] ?: return null
            val boardingStop = graph.stopsById[firstEdge.fromStopId] ?: return null
            val alightingStop = graph.stopsById[lastEdge.toStopId] ?: return null

            val stopsInOrder = ArrayList<BusStop>(rideEdges.size + 1)
            stopsInOrder.add(boardingStop)
            val poly = ArrayList<GeoCoord>()
            var legDist = 0.0
            var worstEdgeConf = EdgeConfidence.SEGMENT_VERIFIED
            var legEdgeWorstRel = com.example.data.model.DataReliability.VERIFIED
            rideEdges.forEach { e ->
                graph.stopsById[e.toStopId]?.let { stopsInOrder.add(it) }
                if (poly.isEmpty()) poly.addAll(e.polyline)
                else poly.addAll(e.polyline.drop(1))
                legDist += e.distanceMeters
                if (e.edgeConfidence.ordinal > worstEdgeConf.ordinal) worstEdgeConf = e.edgeConfidence
                if (e.reliability.ordinal > legEdgeWorstRel.ordinal) legEdgeWorstRel = e.reliability
            }

            // Skip absurdly short legs (< 120 m)
            if (legDist < 120.0) return null

            val legRideMin = (legDist / AVG_URBAN_BUS_SPEED_MPM).roundToInt().coerceAtLeast(1)
            totalRideMeters += legDist
            totalRideMinutes += legRideMin

            val prevLegArrivalAtTx = if (legIdx > 0 && allEtasKnown) runningMinTimeFromNow else null
            val minArrivalAtBoarding = if (legIdx == 0) {
                startWalk.durationMinutes
            } else {
                val tx = transfers[legIdx - 1]
                if (prevLegArrivalAtTx != null) prevLegArrivalAtTx + tx.transferBufferMinutes else 0
            }

            val arrivalKey = "${boardingStop.id}|${route.code}|${alightingStop.id}|$minArrivalAtBoarding"
            var catchable = arrivalCache?.get(arrivalKey) ?: arrivalEstimationService.estimateCatchableArrivalForLine(
                stop = boardingStop,
                route = route,
                vehicles = vehicles,
                minWalkMinutes = minArrivalAtBoarding,
                targetAlightingStop = alightingStop,
            ).also { res -> arrivalCache?.put(arrivalKey, res) }

            // On transfer legs (legIdx > 0), short urban lines may have a real fresh active GPS bus
            // heading in the right direction that arrives BEFORE the projected transfer arrival time.
            // Do NOT discard the whole transfer route as NO_GPS — keep the active bus strictly validated
            // and flag the transfer honestly as a timed-transfer risk with null totalDurationMinutes.
            var usedEarlierActiveTransferBus = false
            if (requireActiveBus &&
                legIdx > 0 &&
                !arrivalEstimationService.isCatchableLiveArrivalEligible(catchable.catchable, route, vehicles) &&
                catchable.missedEarlierEtaMinutes != null
            ) {
                val fallbackKey = "${boardingStop.id}|${route.code}|${alightingStop.id}|0"
                val earliestActive = arrivalCache?.get(fallbackKey) ?: arrivalEstimationService.estimateCatchableArrivalForLine(
                    stop = boardingStop,
                    route = route,
                    vehicles = vehicles,
                    minWalkMinutes = 0,
                    targetAlightingStop = alightingStop,
                ).also { res -> arrivalCache?.put(fallbackKey, res) }
                if (arrivalEstimationService.isCatchableLiveArrivalEligible(earliestActive.catchable, route, vehicles)) {
                    catchable = earliestActive.copy(
                        missedEarlierEtaMinutes = earliestActive.catchable.etaMinutes ?: catchable.missedEarlierEtaMinutes,
                    )
                    usedEarlierActiveTransferBus = true
                }
            }

            // Active-bus or 2026-schedule gate: EVERY leg must have either a fresh approaching GPS
            // vehicle OR (when 2026 schedule planning is enabled) a confirmed upcoming departure
            // from the matching origin/turnaround terminal.
            if (requireActiveBus && !isLegArrivalEligible(catchable.catchable, route, vehicles, allowScheduledDepartures)) {
                diag?.recordRejection(
                    arrivalEstimationService.diagnoseEligibilityFailure(
                        arrival = catchable.catchable,
                        route = route,
                        vehicles = vehicles,
                        boardingStop = boardingStop,
                        alightingStop = alightingStop,
                    )
                )
                return null
            }

            // Record timed transfer evaluation against concrete vehicles when transferring from a previous leg
            if (legIdx > 0) {
                val rawTx = transfers[legIdx - 1]
                val nextBusEta = catchable.catchable.etaMinutes
                val missedEta = catchable.missedEarlierEtaMinutes
                val isTimedCatchable: Boolean?
                val note: String
                when {
                    prevLegArrivalAtTx == null -> {
                        isTimedCatchable = null
                        note = "Okvirna kombinacija linija — vrijeme prvog autobusa nije dostupno."
                    }
                    usedEarlierActiveTransferBus && nextBusEta != null -> {
                        isTimedCatchable = false
                        hasTimedTransferRisk = true
                        note = "Rizik: trenutni autobus linije ${route.code} stiže za $nextBusEta min, a na presjedanje stižete za $minArrivalAtBoarding min (sljedeći polazak može biti potreban)."
                    }
                    nextBusEta != null -> {
                        val slack = nextBusEta - minArrivalAtBoarding
                        isTimedCatchable = true
                        note = if (missedEta != null) {
                            "Raniji autobus za $missedEta min se ne stiže · sljedeći za $nextBusEta min (rezerva $slack min)."
                        } else {
                            "Presjedanje ostvarivo (rezerva $slack min)."
                        }
                    }
                    missedEta != null -> {
                        isTimedCatchable = false
                        hasTimedTransferRisk = true
                        note = "Rizik: prvi autobus stiže za $missedEta min, a na presjedanje stižete za $minArrivalAtBoarding min."
                    }
                    else -> {
                        isTimedCatchable = null
                        note = "Okvirna kombinacija linija — GPS vrijeme za liniju ${route.code} nije dostupno."
                    }
                }
                enrichedTransfers.add(
                    rawTx.copy(
                        isTimedCatchable = isTimedCatchable,
                        catchabilityNote = note,
                        firstBusArrivalMinutes = prevLegArrivalAtTx,
                        secondBusArrivalMinutes = nextBusEta,
                        nextAlternativeEtaMinutes = catchable.catchable.nextAlternativeEtaMinutes,
                    )
                )
            }

            val legWaitMin = catchable.catchable.etaMinutes
            val isLiveKnownWait = legWaitMin != null &&
                !catchable.catchable.requiresTurnaround &&
                catchable.catchable.source == EtaSource.LIVE_GPS_ESTIMATE &&
                !usedEarlierActiveTransferBus
            if (isLiveKnownWait && (legIdx == 0 || allEtasKnown)) {
                runningMinTimeFromNow = legWaitMin!! + legRideMin
            } else {
                allEtasKnown = false
            }

            val quality = graph.getQuality(route.code)
            val isIncomplete = quality == null || !quality.isOrderComplete || !quality.isDirectionReliable
            if (isIncomplete) {
                anyIncompleteWarning = true
                quality?.warnings?.firstOrNull()?.let { warnings.add("Linija ${route.code}: $it") }
            }

            val dirConf = if (worstEdgeConf == EdgeConfidence.CORRIDOR_UNVERIFIED) {
                DirectionConfidence.NEAREST_STOP_UNVERIFIED
            } else {
                DirectionConfidence.SEGMENT_VERIFIED
            }

            val qRel = quality?.reliability ?: com.example.data.model.DataReliability.INFERRED
            val legRel = if (legEdgeWorstRel.ordinal >= qRel.ordinal) legEdgeWorstRel else qRel
            if (legRel.ordinal > worstReliability.ordinal) worstReliability = legRel

            transitLegs.add(
                TransitLeg(
                    lineCode = route.code,
                    lineName = route.name,
                    lineColorHex = route.colorHex,
                    directionLabel = lastEdge.directionLabel ?: route.name,
                    boardingStop = boardingStop,
                    alightingStop = alightingStop,
                    intermediateStops = if (stopsInOrder.size > 2) stopsInOrder.subList(1, stopsInOrder.size - 1) else emptyList(),
                    allStopsInOrder = stopsInOrder,
                    stopsCount = stopsInOrder.size - 1,
                    rideDistanceMeters = legDist,
                    rideDurationMinutes = legRideMin,
                    routePolyline = poly,
                    arrival = catchable.catchable,
                    arrivalClockTime = catchable.arrivalClockTime,
                    earliestMissedEtaMinutes = catchable.missedEarlierEtaMinutes,
                    directionConfidence = dirConf,
                    edgeConfidence = worstEdgeConf,
                    isRouteDataIncomplete = isIncomplete,
                    matchingVehicles = vehicles.filter {
                        arrivalEstimationService.isVehicleEligibleForLiveMap(it, route)
                    },
                    reliability = legRel,
                    selectedVehicleTrackerId = catchable.catchable.trackerId,
                    nextAlternativeEtaMinutes = catchable.catchable.nextAlternativeEtaMinutes,
                )
            )
        }

        // Strict honesty: totalDurationMinutes is non-null ONLY when every wait + ride + walk time is genuinely known!
        val totalDurationMin = if (allEtasKnown && allRideDurationsKnown && transitLegs.isNotEmpty() && !hasTimedTransferRisk) {
            runningMinTimeFromNow + endWalk.durationMinutes
        } else {
            null
        }

        val firstLeg = transitLegs.first()
        val lastLeg = transitLegs.last()
        val totalWalkDist = startWalk.distanceMeters +
            enrichedTransfers.sumOf { it.walkingLeg.distanceMeters } +
            endWalk.distanceMeters
        val totalWalkMin = startWalk.durationMinutes +
            enrichedTransfers.sumOf { it.walkingLeg.durationMinutes } +
            endWalk.durationMinutes

        val breakdown = journeyScoringService.scoreJourney(
            walkToFirst = startWalk,
            walkFromLast = endWalk,
            legs = transitLegs,
            transfers = enrichedTransfers,
        )

        val totalStops = transitLegs.sumOf { it.stopsCount ?: 0 }.takeIf { transitLegs.all { l -> l.stopsCount != null } }
        val overallConfidence = if (transitLegs.all { it.directionConfidence == DirectionConfidence.SEGMENT_VERIFIED }) {
            DirectionConfidence.SEGMENT_VERIFIED
        } else {
            DirectionConfidence.NEAREST_STOP_UNVERIFIED
        }

        val txCrossRoadWarning = enrichedTransfers.any { it.crossesMajorRoadWarning }
        val txExceededWarning = enrichedTransfers.any { it.exceedsDefaultThreshold }
        if (hasTimedTransferRisk) {
            warnings.add("Rizik propuštanja presjedanja — provjeri sljedeći polazak.")
        }
        if (txExceededWarning) {
            warnings.add("Presjedanje uključuje dužu pješačku vezu (iznad 300 m).")
        }
        if (txCrossRoadWarning) {
            warnings.add("Provjeri bezbjedan pješački prelaz prilikom presjedanja.")
        }

        val id = transitLegs.joinToString("__") { "${it.lineCode}_${it.boardingStop.id}_${it.alightingStop.id}" }

        return JourneyOption(
            id = id,
            lineCode = firstLeg.lineCode,
            lineName = firstLeg.lineName,
            lineColorHex = firstLeg.lineColorHex,
            directionLabel = firstLeg.directionLabel,
            boardingStop = startStop,
            alightingStop = lastLeg.alightingStop,
            walkToBoarding = startWalk,
            walkFromAlighting = endWalk,
            arrival = firstLeg.arrival,
            rideDistanceMeters = totalRideMeters,
            rideDurationMinutes = totalRideMinutes,
            stopsCount = totalStops,
            totalDurationMinutes = totalDurationMin,
            directionConfidence = overallConfidence,
            matchingVehicles = transitLegs.flatMap { it.matchingVehicles }.distinctBy { it.trackerId },
            practicalityScore = breakdown.totalCost,
            earliestMissedEtaMinutes = firstLeg.earliestMissedEtaMinutes,
            arrivalClockTime = firstLeg.arrivalClockTime,
            legs = transitLegs,
            transfers = enrichedTransfers,
            transferCount = enrichedTransfers.size,
            totalWalkDistanceMeters = totalWalkDist,
            totalWalkDurationMinutes = totalWalkMin,
            scoringBreakdown = breakdown,
            hasIncompleteDataWarning = anyIncompleteWarning || txExceededWarning || txCrossRoadWarning || hasTimedTransferRisk,
            dataWarningNote = warnings.firstOrNull(),
            reliability = worstReliability,
            hasTimedTransferRisk = hasTimedTransferRisk,
            selectedTrackerIds = transitLegs.mapNotNull { it.selectedVehicleTrackerId }.distinct(),
        )
    }

    /**
     * Discovers nearby physically distinct boarding stops around [origin], sorted strictly by
     * walking distance, while preserving separate `stop.id` entries for opposite sides of a street.
     * Enriches each candidate with lines, directions, verified LIVE bus presence, and official 2026
     * schedule presence — never mixing LIVE ETAs with planned departures.
     */
    fun findNearbyAlternativeBoardingStops(
        origin: GeoCoord,
        primaryStopId: String?,
        selectedStopId: String? = primaryStopId,
        destination: GeoCoord? = null,
        routes: List<BusRoute>,
        vehicles: List<BusVehicle>,
        maxWalkMeters: Double = MAX_ALTERNATIVE_STOP_WALK_M,
        maxResults: Int = MAX_ALTERNATIVE_STOPS,
    ): List<AlternativeBoardingStop> {
        val uniqueStops = LinkedHashMap<String, BusStop>()
        routes.forEach { route ->
            route.stops.forEach { stop ->
                if (stop.id.isNotBlank()) {
                    uniqueStops.putIfAbsent(stop.id, stop)
                }
            }
        }
        val routeByCode = routes.associateBy { it.code.trim().uppercase() }
        val candidates = uniqueStops.values
            .mapNotNull { stop ->
                val straightDist = GeoMath.distanceMeters(origin, GeoCoord(stop.lat, stop.lon))
                if (straightDist > maxWalkMeters && stop.id != primaryStopId) return@mapNotNull null
                val walkLeg = walkingDirectionsService.buildWalkingLeg(
                    from = origin,
                    to = GeoCoord(stop.lat, stop.lon),
                )
                if (walkLeg.distanceMeters > maxWalkMeters && stop.id != primaryStopId) return@mapNotNull null
                Triple(stop, walkLeg, stop.id == primaryStopId)
            }
            .sortedWith(
                compareBy<Triple<BusStop, WalkingLeg, Boolean>> { it.second.distanceMeters }
                    .thenBy { if (it.third) 0 else 1 }
                    .thenBy { it.first.id },
            )
            .take(maxResults)

        return candidates.map { (stop, walkLeg, isPrimary) ->
            val lineCodes = stop.lines
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
                .distinct()
                .sorted()
            val directions = buildList {
                stop.directionHint?.trim()?.takeIf { it.isNotEmpty() }?.let(::add)
                lineCodes.forEach { code ->
                    val route = routeByCode[code]
                    route?.stops?.firstOrNull { it.id == stop.id }?.directionHint?.trim()
                        ?.takeIf { it.isNotEmpty() && it !in this }
                        ?.let(::add)
                }
            }

            var hasLiveBus = false
            var bestLiveEtaMin: Int? = null
            var hasPlanned2026 = false
            var bestPlannedDep: String? = null
            var bestPlannedMinutesAhead = Long.MAX_VALUE

            for (code in lineCodes) {
                val route = routeByCode[code] ?: continue
                if (route.hasGpsCoverage && vehicles.isNotEmpty()) {
                    val catchable = arrivalEstimationService.estimateCatchableArrivalForLine(
                        stop = stop,
                        route = route,
                        vehicles = vehicles,
                        minWalkMinutes = walkLeg.durationMinutes,
                        desiredDirectionCoord = destination,
                    )
                    val arr = catchable.catchable
                    if (arr.source == EtaSource.LIVE_GPS_ESTIMATE &&
                        !arr.isStale &&
                        !arr.hasPassedStop
                    ) {
                        hasLiveBus = true
                        val eta = arr.etaMinutes
                        if (eta != null && (bestLiveEtaMin == null || eta < bestLiveEtaMin!!)) {
                            bestLiveEtaMin = eta
                        }
                    }
                }
                val lookup = scheduleService?.findNextDepartureForDirection(
                    appLineId = route.code,
                    route = route,
                    targetStop = stop,
                    onwardCoord = destination,
                )
                if (lookup != null) {
                    hasPlanned2026 = true
                    val minsAhead = lookup.minutesUntilDeparture
                    if (bestPlannedDep == null || minsAhead < bestPlannedMinutesAhead) {
                        bestPlannedDep = lookup.formattedTime
                        bestPlannedMinutesAhead = minsAhead
                    }
                }
            }

            AlternativeBoardingStop(
                stop = stop,
                walkDistanceMeters = walkLeg.distanceMeters,
                walkDurationMinutes = walkLeg.durationMinutes,
                lines = lineCodes,
                directions = directions,
                hasLiveBus = hasLiveBus,
                nextLiveEtaMinutes = bestLiveEtaMin,
                hasPlanned2026Departure = hasPlanned2026,
                nextPlannedDepartureTime = bestPlannedDep,
                isPrimary = isPrimary,
                isSelected = stop.id == (selectedStopId ?: primaryStopId),
            )
        }
    }

    companion object {
        const val DEFAULT_MAX_TRANSFERS = 2
        const val MAX_ALTERNATIVE_STOP_WALK_M = 750.0
        const val MAX_ALTERNATIVE_STOPS = 8
        private const val AVG_URBAN_BUS_SPEED_MPM = 350.0
        private const val MAX_ORIGIN_WALK_M = 1200.0
        private const val MAX_DESTINATION_WALK_M = 1100.0
        private const val MAX_START_STOPS = 12
        private const val MAX_SEARCH_EXPANSIONS = 3500
        private const val MAX_RAW_CANDIDATES = 48

        private const val SEARCH_WALK_WEIGHT = 1.25
        private const val SEARCH_RIDE_WEIGHT = 0.16
        private const val SEARCH_TRANSFER_WALK_WEIGHT = 1.85
        private const val SEARCH_TRANSFER_BASE_PENALTY = 520.0
    }
}
