package com.example.service

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.GeoCoord
import com.example.data.model.RouteWaySegment
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.cos

/**
 * Classification of how a physical bus stop aligns with the intended travel direction
 * along a specific route's real OSM geometry.
 */
enum class StopDirectionMatchStatus {
    /** Stop is geometrically confirmed to serve travel toward the destination (matching carriageway / right-hand side). */
    CONFIRMED_FORWARD,

    /** Stop is geometrically confirmed to sit on the opposite (wrong-direction) carriageway or side of the street. */
    REJECTED_OPPOSITE,

    /** Available OSM geometry and evidence cannot reliably prove which direction this stop serves. */
    UNCONFIRMED,
}

/**
 * Internal non-user-facing diagnostic record for stop/carriageway selection analysis.
 */
data class StopSelectionDiagnostic(
    val stopId: String,
    val stopName: String,
    val lineId: String,
    val segmentId: String?,
    val userToStopMeters: Double,
    val stopToSegmentMeters: Double?,
    val localSegmentDirectionDeg: Float?,
    val confirmedTravelDirectionDeg: Float?,
    val travelRelativeRightOffsetMeters: Double?,
    val carriagewayMode: String,
    val matchStatus: StopDirectionMatchStatus,
    val selected: Boolean,
    val reason: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Centralized, geometry-first resolver that determines whether a physical bus stop serves
 * travel toward a target destination stop on a specific [BusRoute].
 *
 * Key engineering invariants:
 * 1. **Never hardcodes street names or "side A is always right"** — side of the road
 *    depends exclusively on the **local travel tangent vector** toward the destination.
 * 2. **Works on ALL street topologies found in Banja Luka OSM data**:
 *    - Separate dual carriageways (~15% of stop-line pairs): compares perpendicular distance
 *      to forward vs reverse carriageway AND corridor-midpoint right-hand side.
 *    - Single shared OSM centerline ways (~85% of stop-line pairs): determines actual travel
 *      direction (`+1` or `-1` along the way) and applies right-hand traffic side
 *      (`travelRelativeRightOffset = signedRightOffset * travelDir`) relative to the local tangent!
 *    - Multi-segment fragmented OSM ways: chains connected segments while blocking ~180° terminus U-turns.
 * 3. **100% invariant to reversed OSM coordinate arrays**: reversing a way flips both the
 *    segment direction and raw signed lateral offset, so `travelRelativeRightOffset` stays identical.
 * 4. **100% local on curved streets**: uses the local tangent vector at the exact perpendicular
 *    projection point (never the straight-line chord of the whole route).
 * 5. **Never blindly trusts `directionHint`**: detects missing or parity-alternating hints and
 *    relies strictly on provable geometry (and optional live vehicle evidence upstream).
 * 6. **Per-`(stop.id, lineCode)` evaluation**: shared stops serving multiple lines are evaluated
 *    separately against each line's own OSM ways and destination direction.
 * 7. **Honest ambiguity**: when geometry cannot distinguish left vs right (e.g. stop centered on
 *    a single way within [MIN_SIDE_OFFSET_M] and no separate parallel carriageway), returns
 *    [StopDirectionMatchStatus.UNCONFIRMED] instead of guessing.
 */
object StopDirectionResolver {

    data class Evaluation(
        val status: StopDirectionMatchStatus,
        val rideDistanceMeters: Double?,
        val stopsCount: Int?,
        val directionHint: String?,
        val segmentId: String?,
        val boardingCrossTrackMeters: Double?,
        val localSegmentDirectionDeg: Float?,
        val travelDirectionDeg: Float?,
        val travelRelativeRightOffsetMeters: Double?,
        val carriagewayMode: String,
        val reason: String,
    )

    private val diagnosticsLock = Any()
    private val recentDiagnosticsBuffer = ArrayDeque<StopSelectionDiagnostic>()

    @Volatile
    var diagnosticsEnabled: Boolean = true

    fun getRecentDiagnostics(): List<StopSelectionDiagnostic> = synchronized(diagnosticsLock) {
        recentDiagnosticsBuffer.toList()
    }

    fun clearDiagnostics() = synchronized(diagnosticsLock) {
        recentDiagnosticsBuffer.clear()
    }

    internal fun recordDiagnostic(record: StopSelectionDiagnostic) {
        if (!diagnosticsEnabled) return
        synchronized(diagnosticsLock) {
            if (recentDiagnosticsBuffer.size >= MAX_DIAGNOSTIC_ENTRIES) {
                recentDiagnosticsBuffer.removeFirst()
            }
            recentDiagnosticsBuffer.addLast(record)
        }
    }

    /**
     * Evaluates a single physical [boarding] stop relative to [alighting] on [route].
     *
     * When [trustDirectionHints] is null, automatically distrusts parity-alternating hints.
     */
    fun evaluateStopForDestination(
        route: BusRoute,
        boarding: BusStop,
        alighting: BusStop,
        trustDirectionHints: Boolean? = null,
    ): Evaluation {
        if (boarding.id == alighting.id) {
            return unconfirmedEval("NO_MATCH", "Polazna i odredišna stanica su iste.")
        }
        val validWays = route.ways.filter { it.points.size >= 2 }
        if (validWays.isEmpty()) {
            return unconfirmedEval("NO_MATCH", "Linija ${route.code} nema geometriju trase.")
        }

        val effectiveTrustHints = trustDirectionHints ?: !isParityAlternating(validWays)
        val boardCoord = GeoCoord(boarding.lat, boarding.lon)
        val alightCoord = GeoCoord(alighting.lat, alighting.lon)
        val stopDir = if (effectiveTrustHints) {
            boarding.directionHint?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        // First collect all candidate same-way hits where BOTH boarding and alighting sit on the corridor
        data class SameWayHit(
            val seg: RouteWaySegment,
            val bProj: GeoMath.DetailedPolylineProjection,
            val aProj: GeoMath.DetailedPolylineProjection,
            val delta: Double,
            val travelDir: Double, // +1.0 if aProj > bProj (stored order), -1.0 if reversed relative to travel
            val hintMatches: Boolean,
        )

        val sameWayHits = ArrayList<SameWayHit>()
        var closestForwardCrossTrack = Double.MAX_VALUE
        var closestReverseCrossTrack = Double.MAX_VALUE
        var closestReverseHit: SameWayHit? = null
        var closestForwardHit: SameWayHit? = null

        validWays.forEach { seg ->
            val bProj = GeoMath.projectOntoPolylineDetailed(seg.points, boardCoord)
            val aProj = GeoMath.projectOntoPolylineDetailed(seg.points, alightCoord)
            if (bProj.crossTrackMeters > CORRIDOR_SNAP_M || aProj.crossTrackMeters > CORRIDOR_SNAP_M) {
                return@forEach
            }
            val delta = aProj.distanceAlongMeters - bProj.distanceAlongMeters
            if (abs(delta) < MIN_USEFUL_RIDE_METERS) return@forEach

            val segDir = if (effectiveTrustHints) {
                seg.directionHint?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val hintMatches = !effectiveTrustHints || stopDir == null || segDir == null ||
                stopDir == segDir || stopDir.contains(segDir) || segDir.contains(stopDir)

            val travelDir = if (delta > 0.0) 1.0 else -1.0
            val hit = SameWayHit(seg, bProj, aProj, delta, travelDir, hintMatches)
            sameWayHits.add(hit)

            if (delta > 0.0) {
                if (bProj.crossTrackMeters < closestForwardCrossTrack) {
                    closestForwardCrossTrack = bProj.crossTrackMeters
                    closestForwardHit = hit
                }
            } else {
                if (bProj.crossTrackMeters < closestReverseCrossTrack) {
                    closestReverseCrossTrack = bProj.crossTrackMeters
                    closestReverseHit = hit
                }
            }
        }

        // Case 1: Dual parallel carriageways visible on same-way check (one forward way, one reverse way)
        val fwdHit = closestForwardHit
        val revHit = closestReverseHit
        val hasDualSameWay = fwdHit != null && revHit != null &&
            fwdHit.seg.segmentId != revHit.seg.segmentId &&
            GeoMath.angleDifferenceDegrees(
                fwdHit.bProj.segmentBearingDeg,
                revHit.bProj.segmentBearingDeg,
            ) >= OPPOSITE_HEADING_MIN_DEG &&
            GeoMath.distanceMeters(
                fwdHit.bProj.projectedCoord,
                revHit.bProj.projectedCoord,
            ) <= DUAL_CARRIAGEWAY_MAX_SEP_M

        if (hasDualSameWay && fwdHit != null && revHit != null) {
            return evaluateDualCarriageway(
                route = route,
                boarding = boarding,
                alighting = alighting,
                fwdSeg = fwdHit.seg,
                fwdProj = fwdHit.bProj,
                fwdDelta = fwdHit.delta,
                revSeg = revHit.seg,
                revProj = revHit.bProj,
                effectiveTrustHints = effectiveTrustHints,
            )
        }

        // Case 2: Single-way forward hit (check if a parallel opposite-direction way exists in the route!)
        val bestSingleForward = sameWayHits
            .filter { it.delta > 0.0 }
            .minWithOrNull(
                compareBy<SameWayHit> { !it.hintMatches }
                    .thenBy { it.bProj.crossTrackMeters }
                    .thenBy { it.delta }
            )

        if (bestSingleForward != null) {
            // Check if there is a separate parallel opposite-heading way near the boarding stop
            // (e.g. reverse carriageway is split across multiple fragmented OSM ways!)
            val parallelOpp = findParallelOppositeWay(
                ways = validWays,
                boardCoord = boardCoord,
                refBearingDeg = bestSingleForward.bProj.segmentBearingDeg,
                excludeSegmentId = bestSingleForward.seg.segmentId,
                refProjCoord = bestSingleForward.bProj.projectedCoord,
            )
            if (parallelOpp != null) {
                val (oppSeg, oppProj) = parallelOpp
                // Verify the reverse carriageway physically connects back from alighting -> boarding,
                // OR simply compare corridor-midpoint right-hand side relative to travel tangent!
                val chainedRev = findChainedSegmentMatch(
                    ways = validWays,
                    startCoord = alightCoord,
                    endCoord = boardCoord,
                    trustDirectionHints = effectiveTrustHints,
                    preferredStopDir = null,
                )
                val corridorStatus = classifyDualCorridorSide(
                    boardCoord = boardCoord,
                    fwdProjCoord = bestSingleForward.bProj.projectedCoord,
                    revProjCoord = oppProj.projectedCoord,
                    fwdTravelBearingDeg = bestSingleForward.bProj.segmentBearingDeg,
                )
                val distFwd = bestSingleForward.bProj.crossTrackMeters
                val distRev = oppProj.crossTrackMeters
                val isReverseCloser = distRev + OPPOSITE_CARRIAGEWAY_MARGIN_M < distFwd

                return if (isReverseCloser ||
                    corridorStatus.first == StopDirectionMatchStatus.REJECTED_OPPOSITE ||
                    (chainedRev != null && chainedRev.endCrossTrackMeters + OPPOSITE_CARRIAGEWAY_MARGIN_M < distFwd)
                ) {
                    Evaluation(
                        status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                        rideDistanceMeters = null,
                        stopsCount = null,
                        directionHint = null,
                        segmentId = oppSeg.segmentId,
                        boardingCrossTrackMeters = distRev,
                        localSegmentDirectionDeg = oppProj.segmentBearingDeg,
                        travelDirectionDeg = bestSingleForward.bProj.segmentBearingDeg,
                        travelRelativeRightOffsetMeters = corridorStatus.second,
                        carriagewayMode = "DUAL_CARRIAGEWAY",
                        reason = "Stanica je bliža suprotnoj traci (${format1(distRev)} m vs ${format1(distFwd)} m; bočno=${format1(corridorStatus.second)} m).",
                    )
                } else {
                    val intermediateCount = countIntermediateStops(
                        route, boarding, alighting, bestSingleForward.seg.points,
                        bestSingleForward.bProj.distanceAlongMeters, bestSingleForward.aProj.distanceAlongMeters,
                    )
                    Evaluation(
                        status = StopDirectionMatchStatus.CONFIRMED_FORWARD,
                        rideDistanceMeters = bestSingleForward.delta,
                        stopsCount = intermediateCount + 1,
                        directionHint = if (effectiveTrustHints) bestSingleForward.seg.directionHint else null,
                        segmentId = bestSingleForward.seg.segmentId,
                        boardingCrossTrackMeters = distFwd,
                        localSegmentDirectionDeg = bestSingleForward.bProj.segmentBearingDeg,
                        travelDirectionDeg = bestSingleForward.bProj.segmentBearingDeg,
                        travelRelativeRightOffsetMeters = corridorStatus.second,
                        carriagewayMode = "DUAL_CARRIAGEWAY",
                        reason = "Stanica je na pravoj traci (${format1(distFwd)} m vs ${format1(distRev)} m; bočno=${format1(corridorStatus.second)} m).",
                    )
                }
            }

            // Pure single-centerline corridor (no parallel opposite way — ~85% of Banja Luka!):
            // Determine side relative to the LOCAL travel tangent vector (B&H right-hand traffic).
            return evaluateSingleCenterline(
                route = route,
                boarding = boarding,
                alighting = alighting,
                seg = bestSingleForward.seg,
                bProj = bestSingleForward.bProj,
                aProj = bestSingleForward.aProj,
                travelDir = 1.0,
                effectiveTrustHints = effectiveTrustHints,
                hasParallelOppositeWay = false,
            )
        }

        // Case 3: Single-way REVERSE hit ONLY (no same-way forward hit!).
        // CRITICAL: Distinguish between:
        //   (a) A divided boulevard where this stop truly hugs a one-way reverse carriageway (must REJECT!)
        //   (b) A single shared centerline way whose OSM coordinates happen to be stored in reverse order
        //       relative to our trip (Test F & Banja Luka Line 14 `14_osm_15`, Line 3 `3_osm_0`, etc.!)
        val bestSingleReverse = sameWayHits
            .filter { it.delta < 0.0 }
            .minByOrNull { it.bProj.crossTrackMeters }

        if (bestSingleReverse != null) {
            val parallelOpp = findParallelOppositeWay(
                ways = validWays,
                boardCoord = boardCoord,
                refBearingDeg = bestSingleReverse.bProj.segmentBearingDeg,
                excludeSegmentId = bestSingleReverse.seg.segmentId,
                refProjCoord = bestSingleReverse.bProj.projectedCoord,
            )
            // Also check multi-segment chained forward route (for fragmented divided roads!)
            val chainedForward = if (validWays.size > 1) {
                findChainedSegmentMatch(
                    ways = validWays,
                    startCoord = boardCoord,
                    endCoord = alightCoord,
                    trustDirectionHints = effectiveTrustHints,
                    preferredStopDir = stopDir,
                )
            } else null

            if (chainedForward != null) {
                val distFwd = chainedForward.startCrossTrackMeters
                val distRev = bestSingleReverse.bProj.crossTrackMeters
                val revBearing = bestSingleReverse.bProj.segmentBearingDeg
                val fwdBearing = chainedForward.startBearingDeg
                val corridorStatus = if (parallelOpp != null ||
                    GeoMath.angleDifferenceDegrees(fwdBearing, revBearing) >= OPPOSITE_HEADING_MIN_DEG
                ) {
                    val revCoord = bestSingleReverse.bProj.projectedCoord
                    val fwdCoord = chainedForward.startProjCoord
                    classifyDualCorridorSide(boardCoord, fwdCoord, revCoord, fwdBearing)
                } else null

                val isReverseCloser = distRev + OPPOSITE_CARRIAGEWAY_MARGIN_M < distFwd
                val isWrongSideOfCorridor = corridorStatus?.first == StopDirectionMatchStatus.REJECTED_OPPOSITE

                return if (isReverseCloser || isWrongSideOfCorridor) {
                    Evaluation(
                        status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                        rideDistanceMeters = null,
                        stopsCount = null,
                        directionHint = null,
                        segmentId = bestSingleReverse.seg.segmentId,
                        boardingCrossTrackMeters = distRev,
                        localSegmentDirectionDeg = revBearing,
                        travelDirectionDeg = fwdBearing,
                        travelRelativeRightOffsetMeters = corridorStatus?.second,
                        carriagewayMode = "DUAL_CARRIAGEWAY",
                        reason = "Suprotna traka je bliža (${format1(distRev)} m vs ${format1(distFwd)} m) za povezanu trasu.",
                    )
                } else {
                    Evaluation(
                        status = StopDirectionMatchStatus.CONFIRMED_FORWARD,
                        rideDistanceMeters = chainedForward.distanceMeters,
                        stopsCount = null,
                        directionHint = chainedForward.directionHint,
                        segmentId = chainedForward.startSegmentId,
                        boardingCrossTrackMeters = distFwd,
                        localSegmentDirectionDeg = fwdBearing,
                        travelDirectionDeg = fwdBearing,
                        travelRelativeRightOffsetMeters = corridorStatus?.second,
                        carriagewayMode = "CHAINED",
                        reason = "Povezana trasa naprijed potvrđena (${format1(distFwd)} m).",
                    )
                }
            }

            if (parallelOpp != null) {
                // Separate parallel way EXISTS going in the forward direction!
                // Check corridor-midpoint right-hand side relative to the forward travel tangent
                // (100% invariant even if BOTH parallel OSM ways had reversed coordinate arrays!).
                val (oppSeg, oppProj) = parallelOpp
                val travelBearing = normalizeBearing(bestSingleReverse.bProj.segmentBearingDeg + 180f)
                val corridorStatus = classifyDualCorridorSide(
                    boardCoord = boardCoord,
                    fwdProjCoord = oppProj.projectedCoord,
                    revProjCoord = bestSingleReverse.bProj.projectedCoord,
                    fwdTravelBearingDeg = travelBearing,
                )
                return Evaluation(
                    status = corridorStatus.first,
                    rideDistanceMeters = if (corridorStatus.first == StopDirectionMatchStatus.CONFIRMED_FORWARD) {
                        abs(bestSingleReverse.delta)
                    } else null,
                    stopsCount = null,
                    directionHint = if (effectiveTrustHints && corridorStatus.first == StopDirectionMatchStatus.CONFIRMED_FORWARD) {
                        oppSeg.directionHint
                    } else null,
                    segmentId = if (corridorStatus.first == StopDirectionMatchStatus.CONFIRMED_FORWARD) {
                        oppSeg.segmentId
                    } else bestSingleReverse.seg.segmentId,
                    boardingCrossTrackMeters = if (corridorStatus.first == StopDirectionMatchStatus.CONFIRMED_FORWARD) {
                        oppProj.crossTrackMeters
                    } else bestSingleReverse.bProj.crossTrackMeters,
                    localSegmentDirectionDeg = bestSingleReverse.bProj.segmentBearingDeg,
                    travelDirectionDeg = travelBearing,
                    travelRelativeRightOffsetMeters = corridorStatus.second,
                    carriagewayMode = "DUAL_CARRIAGEWAY",
                    reason = if (corridorStatus.first == StopDirectionMatchStatus.CONFIRMED_FORWARD) {
                        "Dvostruki kolovoz (obrnute koordinate): desna strana smjera (${format1(corridorStatus.second)} m)."
                    } else {
                        "Dvostruki kolovoz: suprotna strana ulice (${format1(corridorStatus.second)} m)."
                    },
                )
            }

            // No parallel opposite way and no chained forward way:
            // Single shared centerline whose raw OSM array order is REVERSED relative to travel!
            // Evaluate right-hand traffic side using travelDir = -1.0!
            return evaluateSingleCenterline(
                route = route,
                boarding = boarding,
                alighting = alighting,
                seg = bestSingleReverse.seg,
                bProj = bestSingleReverse.bProj,
                aProj = bestSingleReverse.aProj,
                travelDir = -1.0,
                effectiveTrustHints = effectiveTrustHints,
                hasParallelOppositeWay = false,
            )
        }

        // Case 4: Boarding and alighting are on DIFFERENT fragmented OSM ways — try chained reachability
        if (validWays.size > 1) {
            val chainedForward = findChainedSegmentMatch(
                ways = validWays,
                startCoord = boardCoord,
                endCoord = alightCoord,
                trustDirectionHints = effectiveTrustHints,
                preferredStopDir = stopDir,
            )
            val chainedReverse = findChainedSegmentMatch(
                ways = validWays,
                startCoord = alightCoord,
                endCoord = boardCoord,
                trustDirectionHints = effectiveTrustHints,
                preferredStopDir = null,
            )
            if (chainedForward != null) {
                if (chainedReverse != null &&
                    chainedReverse.endCrossTrackMeters + OPPOSITE_CARRIAGEWAY_MARGIN_M < chainedForward.startCrossTrackMeters
                ) {
                    return Evaluation(
                        status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                        rideDistanceMeters = null,
                        stopsCount = null,
                        directionHint = null,
                        segmentId = chainedReverse.endSegmentId,
                        boardingCrossTrackMeters = chainedReverse.endCrossTrackMeters,
                        localSegmentDirectionDeg = chainedReverse.endBearingDeg,
                        travelDirectionDeg = chainedForward.startBearingDeg,
                        travelRelativeRightOffsetMeters = null,
                        carriagewayMode = "CHAINED",
                        reason = "Povezani suprotni kolovoz je bliži stanici (${format1(chainedReverse.endCrossTrackMeters)} m vs ${format1(chainedForward.startCrossTrackMeters)} m).",
                    )
                }
                // Single-chain corridor check: if no separate reverse way exists, also verify
                // right-hand side relative to the local tangent of chainedForward.startSegment!
                val seg = validWays.firstOrNull { it.segmentId == chainedForward.startSegmentId }
                val rightOffset = seg?.let {
                    GeoMath.projectOntoPolylineDetailed(it.points, boardCoord).signedRightOffsetMeters
                }
                val hasOppParallel = seg != null && findParallelOppositeWay(
                    ways = validWays,
                    boardCoord = boardCoord,
                    refBearingDeg = chainedForward.startBearingDeg,
                    excludeSegmentId = seg.segmentId,
                    refProjCoord = chainedForward.startProjCoord,
                ) != null

                if (!hasOppParallel && rightOffset != null && rightOffset <= -MIN_SIDE_OFFSET_M) {
                    // Stop sits strictly on the LEFT side of the single centerline travel tangent!
                    return Evaluation(
                        status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                        rideDistanceMeters = null,
                        stopsCount = null,
                        directionHint = null,
                        segmentId = chainedForward.startSegmentId,
                        boardingCrossTrackMeters = chainedForward.startCrossTrackMeters,
                        localSegmentDirectionDeg = chainedForward.startBearingDeg,
                        travelDirectionDeg = chainedForward.startBearingDeg,
                        travelRelativeRightOffsetMeters = rightOffset,
                        carriagewayMode = "CHAINED_SINGLE_CENTERLINE",
                        reason = "Povezana jedna osa ulice: stanica je na lijevoj (suprotnoj) strani (${format1(rightOffset)} m).",
                    )
                }
                if (!hasOppParallel && rightOffset != null && abs(rightOffset) < MIN_SIDE_OFFSET_M) {
                    return Evaluation(
                        status = StopDirectionMatchStatus.UNCONFIRMED,
                        rideDistanceMeters = chainedForward.distanceMeters,
                        stopsCount = null,
                        directionHint = chainedForward.directionHint,
                        segmentId = chainedForward.startSegmentId,
                        boardingCrossTrackMeters = chainedForward.startCrossTrackMeters,
                        localSegmentDirectionDeg = chainedForward.startBearingDeg,
                        travelDirectionDeg = chainedForward.startBearingDeg,
                        travelRelativeRightOffsetMeters = rightOffset,
                        carriagewayMode = "CHAINED_SINGLE_CENTERLINE",
                        reason = "Stanica leži skoro na sredini jedne ose ulice (${format1(rightOffset)} m); smjer nije potvrđen.",
                    )
                }

                return Evaluation(
                    status = StopDirectionMatchStatus.CONFIRMED_FORWARD,
                    rideDistanceMeters = chainedForward.distanceMeters,
                    stopsCount = null,
                    directionHint = chainedForward.directionHint,
                    segmentId = chainedForward.startSegmentId,
                    boardingCrossTrackMeters = chainedForward.startCrossTrackMeters,
                    localSegmentDirectionDeg = chainedForward.startBearingDeg,
                    travelDirectionDeg = chainedForward.startBearingDeg,
                    travelRelativeRightOffsetMeters = rightOffset,
                    carriagewayMode = if (hasOppParallel) "CHAINED_DUAL" else "CHAINED_SINGLE_CENTERLINE",
                    reason = "Povezana trasa u smjeru odredišta potvrđena (bočno=${rightOffset?.let(::format1) ?: "n/a"} m).",
                )
            }

            if (chainedReverse != null) {
                // Reverse chain exists without forward chain: could be either a wrong-side one-way carriageway
                // OR a single-centerline corridor stored in reversed coordinate order!
                val revSeg = validWays.firstOrNull { it.segmentId == chainedReverse.endSegmentId }
                val hasOppParallel = revSeg != null && findParallelOppositeWay(
                    ways = validWays,
                    boardCoord = boardCoord,
                    refBearingDeg = chainedReverse.endBearingDeg,
                    excludeSegmentId = revSeg.segmentId,
                    refProjCoord = chainedReverse.endProjCoord,
                ) != null
                if (hasOppParallel) {
                    return Evaluation(
                        status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                        rideDistanceMeters = null,
                        stopsCount = null,
                        directionHint = null,
                        segmentId = chainedReverse.endSegmentId,
                        boardingCrossTrackMeters = chainedReverse.endCrossTrackMeters,
                        localSegmentDirectionDeg = chainedReverse.endBearingDeg,
                        travelDirectionDeg = normalizeBearing(chainedReverse.endBearingDeg + 180f),
                        travelRelativeRightOffsetMeters = null,
                        carriagewayMode = "CHAINED_DUAL",
                        reason = "Samo suprotna traka povezana od odredišta ka polasku.",
                    )
                }
                // Check reversed-single-centerline lateral side relative to travel toward destination!
                val rawRight = revSeg?.let {
                    GeoMath.projectOntoPolylineDetailed(it.points, boardCoord).signedRightOffsetMeters
                }
                if (rawRight != null) {
                    val travelRelRight = rawRight * -1.0
                    val travelDeg = normalizeBearing(chainedReverse.endBearingDeg + 180f)
                    return when {
                        travelRelRight >= MIN_SIDE_OFFSET_M -> Evaluation(
                            status = StopDirectionMatchStatus.CONFIRMED_FORWARD,
                            rideDistanceMeters = chainedReverse.distanceMeters,
                            stopsCount = null,
                            directionHint = null,
                            segmentId = chainedReverse.endSegmentId,
                            boardingCrossTrackMeters = chainedReverse.endCrossTrackMeters,
                            localSegmentDirectionDeg = chainedReverse.endBearingDeg,
                            travelDirectionDeg = travelDeg,
                            travelRelativeRightOffsetMeters = travelRelRight,
                            carriagewayMode = "CHAINED_SINGLE_CENTERLINE_REVERSED",
                            reason = "Obrnuta jedna osa ulice: stanica je na desnoj strani smjera (${format1(travelRelRight)} m).",
                        )
                        travelRelRight <= -MIN_SIDE_OFFSET_M -> Evaluation(
                            status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                            rideDistanceMeters = null,
                            stopsCount = null,
                            directionHint = null,
                            segmentId = chainedReverse.endSegmentId,
                            boardingCrossTrackMeters = chainedReverse.endCrossTrackMeters,
                            localSegmentDirectionDeg = chainedReverse.endBearingDeg,
                            travelDirectionDeg = travelDeg,
                            travelRelativeRightOffsetMeters = travelRelRight,
                            carriagewayMode = "CHAINED_SINGLE_CENTERLINE_REVERSED",
                            reason = "Obrnuta jedna osa ulice: stanica je na lijevoj (suprotnoj) strani (${format1(travelRelRight)} m).",
                        )
                        else -> Evaluation(
                            status = StopDirectionMatchStatus.UNCONFIRMED,
                            rideDistanceMeters = chainedReverse.distanceMeters,
                            stopsCount = null,
                            directionHint = null,
                            segmentId = chainedReverse.endSegmentId,
                            boardingCrossTrackMeters = chainedReverse.endCrossTrackMeters,
                            localSegmentDirectionDeg = chainedReverse.endBearingDeg,
                            travelDirectionDeg = travelDeg,
                            travelRelativeRightOffsetMeters = travelRelRight,
                            carriagewayMode = "CHAINED_SINGLE_CENTERLINE_REVERSED",
                            reason = "Stanica blizu središnje ose ulice (${format1(travelRelRight)} m); smjer nije potvrđen.",
                        )
                    }
                }
            }
        }

        // Case 5: Fragmented / T-junction / closed-roundabout / reversed OSM ways
        // Build an undirected corridor graph (strictly <= 28 m joins, zero gap fabrication)
        // to find the true travel tangent departing from boarding toward alighting and evaluate
        // right-hand traffic side (B&H) relative to that local travel tangent.
        return evaluateViaUndirectedCorridor(
            route = route,
            boarding = boarding,
            alighting = alighting,
            validWays = validWays,
            effectiveTrustHints = effectiveTrustHints,
        ) ?: unconfirmedEval("NO_MATCH", "Stanica se nije mogla pouzdano povezati sa geometrijom u smjeru odredišta.")
    }

    private fun evaluateDualCarriageway(
        route: BusRoute,
        boarding: BusStop,
        alighting: BusStop,
        fwdSeg: RouteWaySegment,
        fwdProj: GeoMath.DetailedPolylineProjection,
        fwdDelta: Double,
        revSeg: RouteWaySegment,
        revProj: GeoMath.DetailedPolylineProjection,
        effectiveTrustHints: Boolean,
    ): Evaluation {
        val boardCoord = GeoCoord(boarding.lat, boarding.lon)
        val distFwd = fwdProj.crossTrackMeters
        val distRev = revProj.crossTrackMeters
        val corridorSide = classifyDualCorridorSide(
            boardCoord = boardCoord,
            fwdProjCoord = fwdProj.projectedCoord,
            revProjCoord = revProj.projectedCoord,
            fwdTravelBearingDeg = fwdProj.segmentBearingDeg,
        )

        val isReverseCloser = distRev + OPPOSITE_CARRIAGEWAY_MARGIN_M < distFwd
        val isForwardCloser = distFwd + OPPOSITE_CARRIAGEWAY_MARGIN_M < distRev

        // In right-hand traffic (B&H), the RIGHT side of the corridor midpoint along the actual
        // travel vector (fwdTravelBearingDeg) identifies the true forward carriageway even when
        // BOTH parallel OSM ways have their raw coordinate arrays stored in reverse order!
        val effectiveStatus = when {
            corridorSide.first == StopDirectionMatchStatus.CONFIRMED_FORWARD ->
                StopDirectionMatchStatus.CONFIRMED_FORWARD
            corridorSide.first == StopDirectionMatchStatus.REJECTED_OPPOSITE ->
                StopDirectionMatchStatus.REJECTED_OPPOSITE
            isForwardCloser -> StopDirectionMatchStatus.CONFIRMED_FORWARD
            isReverseCloser -> StopDirectionMatchStatus.REJECTED_OPPOSITE
            else -> StopDirectionMatchStatus.UNCONFIRMED
        }

        val usedReversedCarriageway = effectiveStatus == StopDirectionMatchStatus.CONFIRMED_FORWARD && isReverseCloser

        return when (effectiveStatus) {
            StopDirectionMatchStatus.REJECTED_OPPOSITE -> {
                Evaluation(
                    status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                    rideDistanceMeters = null,
                    stopsCount = null,
                    directionHint = null,
                    segmentId = revSeg.segmentId,
                    boardingCrossTrackMeters = distRev,
                    localSegmentDirectionDeg = revProj.segmentBearingDeg,
                    travelDirectionDeg = fwdProj.segmentBearingDeg,
                    travelRelativeRightOffsetMeters = corridorSide.second,
                    carriagewayMode = "DUAL_CARRIAGEWAY",
                    reason = "Dvostruki kolovoz: stanica je na suprotnoj strani ulice (bočno=${format1(corridorSide.second)} m; rev=${format1(distRev)} m, fwd=${format1(distFwd)} m).",
                )
            }
            StopDirectionMatchStatus.CONFIRMED_FORWARD -> {
                val chosenSeg = if (usedReversedCarriageway) revSeg else fwdSeg
                val chosenProj = if (usedReversedCarriageway) revProj else fwdProj
                val aProj = GeoMath.projectOntoPolylineDetailed(chosenSeg.points, GeoCoord(alighting.lat, alighting.lon))
                val minAlong = minOf(chosenProj.distanceAlongMeters, aProj.distanceAlongMeters)
                val maxAlong = maxOf(chosenProj.distanceAlongMeters, aProj.distanceAlongMeters)
                val intermediate = countIntermediateStops(
                    route, boarding, alighting, chosenSeg.points, minAlong, maxAlong,
                )
                Evaluation(
                    status = StopDirectionMatchStatus.CONFIRMED_FORWARD,
                    rideDistanceMeters = if (usedReversedCarriageway) (maxAlong - minAlong).coerceAtLeast(fwdDelta) else fwdDelta,
                    stopsCount = intermediate + 1,
                    directionHint = if (effectiveTrustHints && !usedReversedCarriageway) fwdSeg.directionHint else null,
                    segmentId = chosenSeg.segmentId,
                    boardingCrossTrackMeters = if (usedReversedCarriageway) distRev else distFwd,
                    localSegmentDirectionDeg = chosenProj.segmentBearingDeg,
                    travelDirectionDeg = fwdProj.segmentBearingDeg,
                    travelRelativeRightOffsetMeters = corridorSide.second,
                    carriagewayMode = if (usedReversedCarriageway) "DUAL_CARRIAGEWAY_REVERSED" else "DUAL_CARRIAGEWAY",
                    reason = if (usedReversedCarriageway) {
                        "Dvostruki kolovoz (obrnute koordinate): desna strana smjera (+${format1(corridorSide.second)} m)."
                    } else {
                        "Dvostruki kolovoz: prava traka (${format1(distFwd)} m vs ${format1(distRev)} m; bočno=${format1(corridorSide.second)} m)."
                    },
                )
            }
            StopDirectionMatchStatus.UNCONFIRMED -> Evaluation(
                status = StopDirectionMatchStatus.UNCONFIRMED,
                rideDistanceMeters = fwdDelta,
                stopsCount = null,
                directionHint = null,
                segmentId = fwdSeg.segmentId,
                boardingCrossTrackMeters = minOf(distFwd, distRev),
                localSegmentDirectionDeg = fwdProj.segmentBearingDeg,
                travelDirectionDeg = fwdProj.segmentBearingDeg,
                travelRelativeRightOffsetMeters = corridorSide.second,
                carriagewayMode = "DUAL_CARRIAGEWAY",
                reason = "Dvostruki kolovoz: stanica jednako udaljena od obje trake (${format1(distFwd)} m vs ${format1(distRev)} m).",
            )
        }
    }

    private fun evaluateSingleCenterline(
        route: BusRoute,
        boarding: BusStop,
        alighting: BusStop,
        seg: RouteWaySegment,
        bProj: GeoMath.DetailedPolylineProjection,
        aProj: GeoMath.DetailedPolylineProjection,
        travelDir: Double,
        effectiveTrustHints: Boolean,
        hasParallelOppositeWay: Boolean,
    ): Evaluation {
        val travelRelRight = bProj.signedRightOffsetMeters * travelDir
        val travelDeg = if (travelDir >= 0.0) {
            bProj.segmentBearingDeg
        } else {
            normalizeBearing(bProj.segmentBearingDeg + 180f)
        }
        val rideDist = abs(aProj.distanceAlongMeters - bProj.distanceAlongMeters)
        val minAlong = minOf(bProj.distanceAlongMeters, aProj.distanceAlongMeters)
        val maxAlong = maxOf(bProj.distanceAlongMeters, aProj.distanceAlongMeters)
        val intermediate = countIntermediateStops(route, boarding, alighting, seg.points, minAlong, maxAlong)
        val mode = if (travelDir >= 0.0) {
            if (hasParallelOppositeWay) "DUAL_CARRIAGEWAY" else "SINGLE_CENTERLINE"
        } else {
            "SINGLE_CENTERLINE_REVERSED"
        }

        return when {
            travelRelRight >= MIN_SIDE_OFFSET_M -> Evaluation(
                status = StopDirectionMatchStatus.CONFIRMED_FORWARD,
                rideDistanceMeters = rideDist,
                stopsCount = intermediate + 1,
                directionHint = if (effectiveTrustHints && travelDir > 0.0) seg.directionHint else null,
                segmentId = seg.segmentId,
                boardingCrossTrackMeters = bProj.crossTrackMeters,
                localSegmentDirectionDeg = bProj.segmentBearingDeg,
                travelDirectionDeg = travelDeg,
                travelRelativeRightOffsetMeters = travelRelRight,
                carriagewayMode = mode,
                reason = "Desna strana ulice u smjeru putovanja (+${format1(travelRelRight)} m od ose).",
            )
            travelRelRight <= -MIN_SIDE_OFFSET_M -> Evaluation(
                status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                rideDistanceMeters = null,
                stopsCount = null,
                directionHint = null,
                segmentId = seg.segmentId,
                boardingCrossTrackMeters = bProj.crossTrackMeters,
                localSegmentDirectionDeg = bProj.segmentBearingDeg,
                travelDirectionDeg = travelDeg,
                travelRelativeRightOffsetMeters = travelRelRight,
                carriagewayMode = mode,
                reason = "Lijeva (suprotna) strana ulice u smjeru putovanja (${format1(travelRelRight)} m od ose).",
            )
            else -> Evaluation(
                status = StopDirectionMatchStatus.UNCONFIRMED,
                rideDistanceMeters = rideDist,
                stopsCount = intermediate + 1,
                directionHint = null,
                segmentId = seg.segmentId,
                boardingCrossTrackMeters = bProj.crossTrackMeters,
                localSegmentDirectionDeg = bProj.segmentBearingDeg,
                travelDirectionDeg = travelDeg,
                travelRelativeRightOffsetMeters = travelRelRight,
                carriagewayMode = mode,
                reason = "Stanica preblizu središnje ose ulice (${format1(travelRelRight)} m); strana kolovoza nije potvrđena.",
            )
        }
    }

    /**
     * Computes signed right-hand offset of [boardCoord] relative to the midpoint between two
     * parallel carriageways ([fwdProjCoord] and [revProjCoord]) along [fwdTravelBearingDeg].
     * Works identically whether the raw OSM way coordinates are stored forward or reversed!
     */
    internal fun classifyDualCorridorSide(
        boardCoord: GeoCoord,
        fwdProjCoord: GeoCoord,
        revProjCoord: GeoCoord,
        fwdTravelBearingDeg: Float,
    ): Pair<StopDirectionMatchStatus, Double> {
        val midLat = (fwdProjCoord.lat + revProjCoord.lat) / 2.0
        val midLon = (fwdProjCoord.lon + revProjCoord.lon) / 2.0
        val mLat = 111320.0
        val mLon = 111320.0 * cos(Math.toRadians(midLat))

        // Vector from corridor midpoint to boarding stop in ENU (East=+x, North=+y)
        val vx = (boardCoord.lon - midLon) * mLon
        val vy = (boardCoord.lat - midLat) * mLat

        // Unit forward travel vector from bearing (clockwise from North)
        val rad = Math.toRadians(fwdTravelBearingDeg.toDouble())
        val tx = kotlin.math.sin(rad)
        val ty = kotlin.math.cos(rad)

        // Right-hand normal to (tx, ty) is (ty, -tx)
        val signedRightMeters = ty * vx - tx * vy
        val status = when {
            signedRightMeters >= MIN_SIDE_OFFSET_M -> StopDirectionMatchStatus.CONFIRMED_FORWARD
            signedRightMeters <= -MIN_SIDE_OFFSET_M -> StopDirectionMatchStatus.REJECTED_OPPOSITE
            else -> StopDirectionMatchStatus.UNCONFIRMED
        }
        return status to signedRightMeters
    }

    private fun findParallelOppositeWay(
        ways: List<RouteWaySegment>,
        boardCoord: GeoCoord,
        refBearingDeg: Float,
        excludeSegmentId: String,
        refProjCoord: GeoCoord,
    ): Pair<RouteWaySegment, GeoMath.DetailedPolylineProjection>? {
        var best: Pair<RouteWaySegment, GeoMath.DetailedPolylineProjection>? = null
        ways.forEach { way ->
            if (way.segmentId == excludeSegmentId) return@forEach
            val proj = GeoMath.projectOntoPolylineDetailed(way.points, boardCoord)
            if (proj.crossTrackMeters > DUAL_CARRIAGEWAY_MAX_SEP_M) return@forEach
            if (GeoMath.distanceMeters(proj.projectedCoord, refProjCoord) > DUAL_CARRIAGEWAY_MAX_SEP_M) return@forEach
            if (GeoMath.angleDifferenceDegrees(proj.segmentBearingDeg, refBearingDeg) >= OPPOSITE_HEADING_MIN_DEG) {
                val currentBest = best
                if (currentBest == null || proj.crossTrackMeters < currentBest.second.crossTrackMeters) {
                    best = way to proj
                }
            }
        }
        return best
    }

    private fun countIntermediateStops(
        route: BusRoute,
        boarding: BusStop,
        alighting: BusStop,
        points: List<GeoCoord>,
        minAlong: Double,
        maxAlong: Double,
    ): Int = route.stops.count { stop ->
        if (stop.id == boarding.id || stop.id == alighting.id) return@count false
        val p = GeoMath.projectOntoPolyline(points, GeoCoord(stop.lat, stop.lon))
        p.crossTrackMeters <= CORRIDOR_SNAP_M &&
            p.distanceAlongMeters > minAlong + 25.0 &&
            p.distanceAlongMeters < maxAlong - 25.0
    }

    private data class ChainedMatch(
        val distanceMeters: Double,
        val startSegmentId: String,
        val startCrossTrackMeters: Double,
        val startBearingDeg: Float,
        val startProjCoord: GeoCoord,
        val endSegmentId: String,
        val endCrossTrackMeters: Double,
        val endBearingDeg: Float,
        val endProjCoord: GeoCoord,
        val directionHint: String?,
    )

    private fun findChainedSegmentMatch(
        ways: List<RouteWaySegment>,
        startCoord: GeoCoord,
        endCoord: GeoCoord,
        trustDirectionHints: Boolean,
        preferredStopDir: String?,
    ): ChainedMatch? {
        data class Node(
            val wayIdx: Int,
            val dist: Double,
            val hops: Int,
            val startSegmentId: String,
            val startCrossTrack: Double,
            val startBearingDeg: Float,
            val startProjCoord: GeoCoord,
            val dirHint: String?,
        )

        val validWays = ways.mapIndexedNotNull { idx, seg ->
            if (seg.points.size >= 2) idx to seg else null
        }
        if (validWays.isEmpty()) return null

        val endHits = HashMap<Int, GeoMath.DetailedPolylineProjection>()
        validWays.forEach { (idx, seg) ->
            val p = GeoMath.projectOntoPolylineDetailed(seg.points, endCoord)
            if (p.crossTrackMeters <= CORRIDOR_SNAP_M) {
                endHits[idx] = p
            }
        }
        if (endHits.isEmpty()) return null

        val pq = PriorityQueue<Node>(compareBy { it.dist })
        val visited = HashMap<Int, Double>()

        validWays.forEach { (idx, seg) ->
            val segDir = if (trustDirectionHints) seg.directionHint?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } else null
            if (trustDirectionHints && preferredStopDir != null && segDir != null &&
                preferredStopDir != segDir && !preferredStopDir.contains(segDir) && !segDir.contains(preferredStopDir)
            ) {
                return@forEach
            }
            val sp = GeoMath.projectOntoPolylineDetailed(seg.points, startCoord)
            if (sp.crossTrackMeters <= CORRIDOR_SNAP_M) {
                val ep = endHits[idx]
                if (ep != null && ep.distanceAlongMeters - sp.distanceAlongMeters >= MIN_USEFUL_RIDE_METERS) {
                    return ChainedMatch(
                        distanceMeters = ep.distanceAlongMeters - sp.distanceAlongMeters,
                        startSegmentId = seg.segmentId,
                        startCrossTrackMeters = sp.crossTrackMeters,
                        startBearingDeg = sp.segmentBearingDeg,
                        startProjCoord = sp.projectedCoord,
                        endSegmentId = seg.segmentId,
                        endCrossTrackMeters = ep.crossTrackMeters,
                        endBearingDeg = ep.segmentBearingDeg,
                        endProjCoord = ep.projectedCoord,
                        directionHint = if (trustDirectionHints) seg.directionHint else null,
                    )
                }
                val rem = (sp.totalLengthMeters - sp.distanceAlongMeters).coerceAtLeast(0.0)
                pq.add(
                    Node(
                        wayIdx = idx,
                        dist = rem,
                        hops = 0,
                        startSegmentId = seg.segmentId,
                        startCrossTrack = sp.crossTrackMeters,
                        startBearingDeg = sp.segmentBearingDeg,
                        startProjCoord = sp.projectedCoord,
                        dirHint = if (trustDirectionHints) seg.directionHint else null,
                    )
                )
                visited[idx] = rem
            }
        }

        var best: ChainedMatch? = null
        var pops = 0
        while (pq.isNotEmpty() && pops < MAX_CHAIN_POPS) {
            val cur = pq.poll() ?: break
            pops++
            val known = visited[cur.wayIdx]
            if (known != null && cur.dist > known + 0.01) continue
            val currentBest = best
            if (currentBest != null && cur.dist >= currentBest.distanceMeters) continue
            if (cur.hops >= MAX_CHAIN_HOPS) continue

            val curSeg = ways[cur.wayIdx]
            val curEnd = curSeg.points.last()
            val curEndHeading = GeoMath.bearingDegrees(
                curSeg.points[(curSeg.points.lastIndex - 1).coerceAtLeast(0)],
                curEnd,
            )
            for ((nextIdx, nextSeg) in validWays) {
                if (nextIdx == cur.wayIdx) continue
                val gap = GeoMath.distanceMeters(curEnd, nextSeg.points.first())
                if (gap > MAX_CHAIN_GAP_M) continue

                val nextStartHeading = GeoMath.bearingDegrees(
                    nextSeg.points.first(),
                    nextSeg.points[1.coerceAtMost(nextSeg.points.lastIndex)],
                )
                // Block terminus U-turns (~180° reversal between opposite carriageways)
                if (GeoMath.angleDifferenceDegrees(curEndHeading, nextStartHeading) > MAX_CHAIN_TURN_DEG) {
                    continue
                }

                val hint = if (trustDirectionHints) nextSeg.directionHint ?: cur.dirHint else null
                val ep = endHits[nextIdx]
                if (ep != null) {
                    val total = cur.dist + gap + ep.distanceAlongMeters
                    val latestBest = best
                    if (total >= MIN_USEFUL_RIDE_METERS && (latestBest == null || total < latestBest.distanceMeters)) {
                        best = ChainedMatch(
                            distanceMeters = total,
                            startSegmentId = cur.startSegmentId,
                            startCrossTrackMeters = cur.startCrossTrack,
                            startBearingDeg = cur.startBearingDeg,
                            startProjCoord = cur.startProjCoord,
                            endSegmentId = nextSeg.segmentId,
                            endCrossTrackMeters = ep.crossTrackMeters,
                            endBearingDeg = ep.segmentBearingDeg,
                            endProjCoord = ep.projectedCoord,
                            directionHint = hint,
                        )
                    }
                }
                val nextDist = cur.dist + gap + GeoMath.polylineLength(nextSeg.points)
                val prev = visited[nextIdx]
                if (prev == null || nextDist < prev) {
                    visited[nextIdx] = nextDist
                    pq.add(
                        Node(
                            wayIdx = nextIdx,
                            dist = nextDist,
                            hops = cur.hops + 1,
                            startSegmentId = cur.startSegmentId,
                            startCrossTrack = cur.startCrossTrack,
                            startBearingDeg = cur.startBearingDeg,
                            startProjCoord = cur.startProjCoord,
                            dirHint = hint,
                        )
                    )
                }
            }
        }
        return best
    }

    private data class CorridorEdge(val to: Int, val dist: Double)

    private class CachedCorridorGraph(
        val signature: Long,
        val ways: List<RouteWaySegment>,
        val roadWayIndices: List<Int>,
        val roadWays: List<RouteWaySegment>,
        val nodeCoords: List<GeoCoord>,
        val adj: List<List<CorridorEdge>>,
        val segmentNodes: List<List<Int>>,
    )

    private data class CorridorPathQueryKey(
        val waysSig: Long,
        val fromLatE6: Int,
        val fromLonE6: Int,
        val toLatE6: Int,
        val toLonE6: Int,
    )

    private class CachedCorridorPath(
        val totalDistanceMeters: Double,
        val travelDir: Double,
        val startWayIdx: Int,
        val startProj: GeoMath.DetailedPolylineProjection,
        val travelBearingDeg: Float,
        val pathCoords: List<GeoCoord>,
    )

    private val corridorCacheLock = Any()
    private val corridorCache = object : LinkedHashMap<Long, CachedCorridorGraph>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CachedCorridorGraph>?): Boolean =
            size > MAX_CORRIDOR_CACHE_SIZE
    }
    private val corridorPathCacheLock = Any()
    private val corridorPathCache = object : LinkedHashMap<CorridorPathQueryKey, CachedCorridorPath?>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CorridorPathQueryKey, CachedCorridorPath?>?): Boolean =
            size > MAX_CORRIDOR_PATH_CACHE_SIZE
    }

    private fun isMicroLoopPolygon(seg: RouteWaySegment): Boolean {
        if (seg.points.size < 2) return true
        val isClosed = GeoMath.distanceMeters(seg.points.first(), seg.points.last()) <= 2.0
        return isClosed && GeoMath.polylineLength(seg.points) < MICRO_LOOP_MAX_LEN_M
    }

    private fun computeWaysSignature(ways: List<RouteWaySegment>): Long {
        var h = ways.size.toLong()
        for (w in ways) {
            h = 31L * h + w.segmentId.hashCode()
            h = 31L * h + w.points.size
            if (w.points.isNotEmpty()) {
                h = 31L * h + w.points.first().lat.hashCode()
                h = 31L * h + w.points.last().lon.hashCode()
            }
        }
        return h
    }

    private fun getOrBuildCorridorGraph(ways: List<RouteWaySegment>): CachedCorridorGraph {
        val sig = computeWaysSignature(ways)
        synchronized(corridorCacheLock) {
            corridorCache[sig]?.let { return it }
        }
        val built = buildCorridorGraph(sig, ways)
        synchronized(corridorCacheLock) {
            corridorCache[sig] = built
        }
        return built
    }

    private fun buildCorridorGraph(sig: Long, validWays: List<RouteWaySegment>): CachedCorridorGraph {
        val nodes = ArrayList<GeoCoord>()
        val adj = ArrayList<MutableList<CorridorEdge>>()
        val segmentNodes = ArrayList<MutableList<Int>>(validWays.size)

        fun addNode(coord: GeoCoord): Int {
            val id = nodes.size
            nodes.add(coord)
            adj.add(ArrayList())
            return id
        }

        fun addEdge(a: Int, b: Int, dist: Double) {
            if (a == b) return
            if (adj[a].any { it.to == b }) return
            adj[a].add(CorridorEdge(b, dist))
            adj[b].add(CorridorEdge(a, dist))
        }

        validWays.forEach { seg ->
            val ids = ArrayList<Int>(seg.points.size)
            seg.points.forEach { pt -> ids.add(addNode(pt)) }
            segmentNodes.add(ids)
            for (i in 0 until ids.size - 1) {
                val d = GeoMath.distanceMeters(nodes[ids[i]], nodes[ids[i + 1]])
                if (d >= 0.2) addEdge(ids[i], ids[i + 1], d)
            }
        }

        fun attachProjected(wayIdx: Int, proj: GeoMath.DetailedPolylineProjection): Int {
            val ids = segmentNodes[wayIdx]
            val segIdx = proj.segmentVertexIndex.coerceIn(0, (ids.size - 2).coerceAtLeast(0))
            val startNode = ids[segIdx]
            val endNode = ids[(segIdx + 1).coerceAtMost(ids.lastIndex)]
            val dStart = GeoMath.distanceMeters(nodes[startNode], proj.projectedCoord)
            if (dStart < 2.0) return startNode
            val dEnd = GeoMath.distanceMeters(nodes[endNode], proj.projectedCoord)
            if (dEnd < 2.0) return endNode
            val newNode = addNode(proj.projectedCoord)
            addEdge(newNode, startNode, dStart)
            addEdge(newNode, endNode, dEnd)
            return newNode
        }

        // Strict geometric continuity (endpoint-to-endpoint AND T-junction perpendicular <= 28 m),
        // matching TransitGraphService without fabricating bridges across disconnected streets.
        for (i in validWays.indices) {
            val endpoints = listOf(segmentNodes[i].first(), segmentNodes[i].last())
            for (ep in endpoints) {
                val epCoord = nodes[ep]
                for (j in validWays.indices) {
                    if (i == j) continue
                    val proj = GeoMath.projectOntoPolylineDetailed(validWays[j].points, epCoord)
                    if (proj.crossTrackMeters <= MAX_STRICT_CORRIDOR_JOIN_M) {
                        val targetNode = attachProjected(j, proj)
                        addEdge(ep, targetNode, proj.crossTrackMeters)
                    }
                }
            }
        }

        val nonMicro = validWays.indices.filter { !isMicroLoopPolygon(validWays[it]) }
        val roadWayIndices = if (nonMicro.isNotEmpty()) nonMicro else validWays.indices.toList()
        val roadWays = roadWayIndices.map { validWays[it] }

        return CachedCorridorGraph(
            signature = sig,
            ways = validWays,
            roadWayIndices = roadWayIndices,
            roadWays = roadWays,
            nodeCoords = nodes,
            adj = adj,
            segmentNodes = segmentNodes,
        )
    }

    private fun solveCorridorPath(
        graph: CachedCorridorGraph,
        fromCoord: GeoCoord,
        toCoord: GeoCoord,
    ): CachedCorridorPath? {
        val key = CorridorPathQueryKey(
            waysSig = graph.signature,
            fromLatE6 = (fromCoord.lat * 1_000_000.0).toInt(),
            fromLonE6 = (fromCoord.lon * 1_000_000.0).toInt(),
            toLatE6 = (toCoord.lat * 1_000_000.0).toInt(),
            toLonE6 = (toCoord.lon * 1_000_000.0).toInt(),
        )
        synchronized(corridorPathCacheLock) {
            if (corridorPathCache.containsKey(key)) {
                return corridorPathCache[key]
            }
        }

        var bestFromWayIdx = -1
        var bestFromProj: GeoMath.DetailedPolylineProjection? = null
        var bestToWayIdx = -1
        var bestToProj: GeoMath.DetailedPolylineProjection? = null

        for (wayIdx in graph.roadWayIndices) {
            val pts = graph.ways[wayIdx].points
            val fp = GeoMath.projectOntoPolylineDetailed(pts, fromCoord)
            if (fp.crossTrackMeters <= CORRIDOR_SNAP_M &&
                (bestFromProj == null || fp.crossTrackMeters < bestFromProj.crossTrackMeters)
            ) {
                bestFromProj = fp
                bestFromWayIdx = wayIdx
            }
            val tp = GeoMath.projectOntoPolylineDetailed(pts, toCoord)
            if (tp.crossTrackMeters <= CORRIDOR_SNAP_M &&
                (bestToProj == null || tp.crossTrackMeters < bestToProj.crossTrackMeters)
            ) {
                bestToProj = tp
                bestToWayIdx = wayIdx
            }
        }

        val result: CachedCorridorPath? = run {
            val fProj = bestFromProj ?: return@run null
            val tProj = bestToProj ?: return@run null
            if (bestFromWayIdx < 0 || bestToWayIdx < 0) return@run null

            val fIds = graph.segmentNodes[bestFromWayIdx]
            val fSegIdx = fProj.segmentVertexIndex.coerceIn(0, (fIds.size - 2).coerceAtLeast(0))
            val fNodeA = fIds[fSegIdx]
            val fNodeB = fIds[(fSegIdx + 1).coerceAtMost(fIds.lastIndex)]
            val dFromA = GeoMath.distanceMeters(fProj.projectedCoord, graph.nodeCoords[fNodeA])
            val dFromB = GeoMath.distanceMeters(fProj.projectedCoord, graph.nodeCoords[fNodeB])

            val tIds = graph.segmentNodes[bestToWayIdx]
            val tSegIdx = tProj.segmentVertexIndex.coerceIn(0, (tIds.size - 2).coerceAtLeast(0))
            val tNodeA = tIds[tSegIdx]
            val tNodeB = tIds[(tSegIdx + 1).coerceAtMost(tIds.lastIndex)]
            val dToA = GeoMath.distanceMeters(tProj.projectedCoord, graph.nodeCoords[tNodeA])
            val dToB = GeoMath.distanceMeters(tProj.projectedCoord, graph.nodeCoords[tNodeB])

            val nodeCount = graph.nodeCoords.size
            val dist = DoubleArray(nodeCount) { Double.POSITIVE_INFINITY }
            val firstBranch = IntArray(nodeCount) { 0 } // -1 = via fNodeA, +1 = via fNodeB
            val parent = IntArray(nodeCount) { -1 }

            data class QNode(val nodeId: Int, val g: Double)
            val pq = PriorityQueue<QNode>(compareBy { it.g })

            if (dFromA < dist[fNodeA]) {
                dist[fNodeA] = dFromA
                firstBranch[fNodeA] = -1
                pq.add(QNode(fNodeA, dFromA))
            }
            if (dFromB < dist[fNodeB]) {
                dist[fNodeB] = dFromB
                firstBranch[fNodeB] = 1
                pq.add(QNode(fNodeB, dFromB))
            }

            var bestComplete = Double.POSITIVE_INFINITY
            while (pq.isNotEmpty()) {
                val cur = pq.poll() ?: break
                if (cur.g > dist[cur.nodeId] + 0.01) continue
                // Early exit once no remaining queue entry can beat the best complete path to target!
                if (cur.g >= bestComplete) break
                if (cur.nodeId == tNodeA) {
                    val cand = cur.g + dToA
                    if (cand < bestComplete) bestComplete = cand
                }
                if (cur.nodeId == tNodeB) {
                    val cand = cur.g + dToB
                    if (cand < bestComplete) bestComplete = cand
                }
                for (edge in graph.adj[cur.nodeId]) {
                    val nextG = cur.g + edge.dist
                    if (nextG < dist[edge.to] && nextG < bestComplete) {
                        dist[edge.to] = nextG
                        firstBranch[edge.to] = firstBranch[cur.nodeId]
                        parent[edge.to] = cur.nodeId
                        pq.add(QNode(edge.to, nextG))
                    }
                }
            }

            val totalViaA = dist[tNodeA] + dToA
            val totalViaB = dist[tNodeB] + dToB
            val bestTotal = minOf(totalViaA, totalViaB)
            if (!bestTotal.isFinite() || bestTotal < 15.0) return@run null

            val targetNode = if (totalViaA <= totalViaB) tNodeA else tNodeB
            val travelDir = firstBranch[targetNode].toDouble().takeIf { it != 0.0 } ?: return@run null
            val travelBearingDeg = if (travelDir >= 0.0) {
                fProj.segmentBearingDeg
            } else {
                normalizeBearing(fProj.segmentBearingDeg + 180f)
            }

            val pathCoords = ArrayList<GeoCoord>()
            pathCoords.add(tProj.projectedCoord)
            var cursor = targetNode
            var guard = 0
            while (cursor != -1 && guard++ < nodeCount + 4) {
                pathCoords.add(graph.nodeCoords[cursor])
                cursor = parent[cursor]
            }
            pathCoords.add(fProj.projectedCoord)
            pathCoords.reverse()

            CachedCorridorPath(
                totalDistanceMeters = bestTotal,
                travelDir = travelDir,
                startWayIdx = bestFromWayIdx,
                startProj = fProj,
                travelBearingDeg = travelBearingDeg,
                pathCoords = pathCoords,
            )
        }

        synchronized(corridorPathCacheLock) {
            corridorPathCache[key] = result
        }
        return result
    }

    private fun evaluateViaUndirectedCorridor(
        route: BusRoute,
        boarding: BusStop,
        alighting: BusStop,
        validWays: List<RouteWaySegment>,
        effectiveTrustHints: Boolean,
    ): Evaluation? {
        val graph = getOrBuildCorridorGraph(validWays)
        val boardCoord = GeoCoord(boarding.lat, boarding.lon)
        val alightCoord = GeoCoord(alighting.lat, alighting.lon)
        val path = solveCorridorPath(graph, boardCoord, alightCoord) ?: return null
        if (path.totalDistanceMeters < MIN_USEFUL_RIDE_METERS) return null

        val bProj = path.startProj
        val travelDir = path.travelDir
        val startSeg = graph.ways[path.startWayIdx]
        val travelBearingDeg = path.travelBearingDeg
        val bestTotal = path.totalDistanceMeters
        val intermediate = countIntermediateStops(route, boarding, alighting, path.pathCoords, 0.0, bestTotal)

        val parallelOpp = findParallelOppositeWay(
            ways = graph.roadWays,
            boardCoord = boardCoord,
            refBearingDeg = bProj.segmentBearingDeg,
            excludeSegmentId = startSeg.segmentId,
            refProjCoord = bProj.projectedCoord,
        )

        if (parallelOpp != null) {
            val (_, oppProj) = parallelOpp
            val corridorSide = classifyDualCorridorSide(
                boardCoord = boardCoord,
                fwdProjCoord = bProj.projectedCoord,
                revProjCoord = oppProj.projectedCoord,
                fwdTravelBearingDeg = travelBearingDeg,
            )
            return when (corridorSide.first) {
                StopDirectionMatchStatus.CONFIRMED_FORWARD -> Evaluation(
                    status = StopDirectionMatchStatus.CONFIRMED_FORWARD,
                    rideDistanceMeters = bestTotal,
                    stopsCount = intermediate + 1,
                    directionHint = if (effectiveTrustHints && travelDir > 0.0) startSeg.directionHint else null,
                    segmentId = startSeg.segmentId,
                    boardingCrossTrackMeters = bProj.crossTrackMeters,
                    localSegmentDirectionDeg = bProj.segmentBearingDeg,
                    travelDirectionDeg = travelBearingDeg,
                    travelRelativeRightOffsetMeters = corridorSide.second,
                    carriagewayMode = "CORRIDOR_DUAL_CARRIAGEWAY",
                    reason = "Povezana trasa (dvostruki kolovoz): desna strana smjera (+${format1(corridorSide.second)} m).",
                )
                StopDirectionMatchStatus.REJECTED_OPPOSITE -> Evaluation(
                    status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                    rideDistanceMeters = null,
                    stopsCount = null,
                    directionHint = null,
                    segmentId = startSeg.segmentId,
                    boardingCrossTrackMeters = bProj.crossTrackMeters,
                    localSegmentDirectionDeg = bProj.segmentBearingDeg,
                    travelDirectionDeg = travelBearingDeg,
                    travelRelativeRightOffsetMeters = corridorSide.second,
                    carriagewayMode = "CORRIDOR_DUAL_CARRIAGEWAY",
                    reason = "Povezana trasa (dvostruki kolovoz): suprotna strana ulice (${format1(corridorSide.second)} m).",
                )
                StopDirectionMatchStatus.UNCONFIRMED -> Evaluation(
                    status = StopDirectionMatchStatus.UNCONFIRMED,
                    rideDistanceMeters = bestTotal,
                    stopsCount = intermediate + 1,
                    directionHint = null,
                    segmentId = startSeg.segmentId,
                    boardingCrossTrackMeters = bProj.crossTrackMeters,
                    localSegmentDirectionDeg = bProj.segmentBearingDeg,
                    travelDirectionDeg = travelBearingDeg,
                    travelRelativeRightOffsetMeters = corridorSide.second,
                    carriagewayMode = "CORRIDOR_DUAL_CARRIAGEWAY",
                    reason = "Povezana trasa (dvostruki kolovoz): bočni pomak nejasan (${format1(corridorSide.second)} m).",
                )
            }
        }

        // Single shared centerline (including reversed digitizing order):
        // travelRelativeRight = signedRightOffset * travelDir is 100% invariant to array reversal.
        val travelRelRight = bProj.signedRightOffsetMeters * travelDir
        val mode = if (travelDir >= 0.0) "CORRIDOR_SINGLE_CENTERLINE" else "CORRIDOR_SINGLE_CENTERLINE_REVERSED"
        return when {
            travelRelRight >= MIN_SIDE_OFFSET_M -> Evaluation(
                status = StopDirectionMatchStatus.CONFIRMED_FORWARD,
                rideDistanceMeters = bestTotal,
                stopsCount = intermediate + 1,
                directionHint = if (effectiveTrustHints && travelDir > 0.0) startSeg.directionHint else null,
                segmentId = startSeg.segmentId,
                boardingCrossTrackMeters = bProj.crossTrackMeters,
                localSegmentDirectionDeg = bProj.segmentBearingDeg,
                travelDirectionDeg = travelBearingDeg,
                travelRelativeRightOffsetMeters = travelRelRight,
                carriagewayMode = mode,
                reason = "Povezana trasa (jedna osa): desna strana smjera putovanja (+${format1(travelRelRight)} m od ose).",
            )
            travelRelRight <= -MIN_SIDE_OFFSET_M -> Evaluation(
                status = StopDirectionMatchStatus.REJECTED_OPPOSITE,
                rideDistanceMeters = null,
                stopsCount = null,
                directionHint = null,
                segmentId = startSeg.segmentId,
                boardingCrossTrackMeters = bProj.crossTrackMeters,
                localSegmentDirectionDeg = bProj.segmentBearingDeg,
                travelDirectionDeg = travelBearingDeg,
                travelRelativeRightOffsetMeters = travelRelRight,
                carriagewayMode = mode,
                reason = "Povezana trasa (jedna osa): lijeva (suprotna) strana smjera putovanja (${format1(travelRelRight)} m od ose).",
            )
            else -> Evaluation(
                status = StopDirectionMatchStatus.UNCONFIRMED,
                rideDistanceMeters = bestTotal,
                stopsCount = intermediate + 1,
                directionHint = null,
                segmentId = startSeg.segmentId,
                boardingCrossTrackMeters = bProj.crossTrackMeters,
                localSegmentDirectionDeg = bProj.segmentBearingDeg,
                travelDirectionDeg = travelBearingDeg,
                travelRelativeRightOffsetMeters = travelRelRight,
                carriagewayMode = mode,
                reason = "Povezana trasa (jedna osa): stanica preblizu ose ulice (${format1(travelRelRight)} m).",
            )
        }
    }

    /**
     * Returns the true local travel bearing (degrees, clockwise from North) departing [fromCoord]
     * toward [toCoord] along [route]'s connected corridor graph (handling T-junctions, roundabouts,
     * and reversed OSM segments without fabricating gaps > 28 m). Returns null if disconnected.
     */
    fun corridorDepartureBearingDeg(
        route: BusRoute,
        fromCoord: GeoCoord,
        toCoord: GeoCoord,
    ): Float? {
        val validWays = route.ways.filter { it.points.size >= 2 }
        if (validWays.isEmpty()) return null
        val graph = getOrBuildCorridorGraph(validWays)
        return solveCorridorPath(graph, fromCoord, toCoord)?.travelBearingDeg
    }

    /**
     * Detects unreliable parity-alternating `directionHint` patterns (e.g. `A, B, A, B` by array index).
     */
    fun isParityAlternating(ways: List<RouteWaySegment>): Boolean {
        if (ways.size < 4) return false
        val hints = ways.map { it.directionHint?.trim() }
        if (hints.all { it.isNullOrEmpty() }) return false
        val h0 = hints[0]
        val h1 = hints[1]
        if (h0 != h1) {
            return ways.indices.all { i -> hints[i] == if (i % 2 == 0) h0 else h1 }
        }
        return false
    }

    private fun unconfirmedEval(mode: String, reason: String) = Evaluation(
        status = StopDirectionMatchStatus.UNCONFIRMED,
        rideDistanceMeters = null,
        stopsCount = null,
        directionHint = null,
        segmentId = null,
        boardingCrossTrackMeters = null,
        localSegmentDirectionDeg = null,
        travelDirectionDeg = null,
        travelRelativeRightOffsetMeters = null,
        carriagewayMode = mode,
        reason = reason,
    )

    private fun normalizeBearing(deg: Float): Float = ((deg % 360f) + 360f) % 360f

    private fun format1(v: Double): String = String.format(java.util.Locale.US, "%.1f", v)

    private const val CORRIDOR_SNAP_M = 120.0
    private const val MIN_USEFUL_RIDE_METERS = 150.0
    private const val OPPOSITE_CARRIAGEWAY_MARGIN_M = 3.0
    private const val DUAL_CARRIAGEWAY_MAX_SEP_M = 48.0
    private const val OPPOSITE_HEADING_MIN_DEG = 120f
    private const val MIN_SIDE_OFFSET_M = 1.5
    private const val MAX_CHAIN_GAP_M = 35.0
    private const val MAX_CHAIN_TURN_DEG = 105f
    private const val MAX_CHAIN_HOPS = 12
    private const val MAX_CHAIN_POPS = 180
    private const val MAX_STRICT_CORRIDOR_JOIN_M = 28.0
    private const val MICRO_LOOP_MAX_LEN_M = 35.0
    private const val MAX_CORRIDOR_CACHE_SIZE = 64
    private const val MAX_CORRIDOR_PATH_CACHE_SIZE = 512
    private const val MAX_DIAGNOSTIC_ENTRIES = 200
}
