package com.example.service

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.GeoCoord
import com.example.data.model.TransitLeg
import java.util.PriorityQueue
import kotlin.math.abs

/**
 * Status of the remaining route segment drawn between an actively tracked bus and its target stop.
 */
enum class RemainingSegmentStatus {
    ACTIVE,
    ARRIVED,
    PASSED_STOP,
    OFF_ROUTE,
    OPPOSITE_DIRECTION,
    STALE,
    UNAVAILABLE,
}

data class RemainingSegmentResult(
    val polyline: List<GeoCoord>,
    val status: RemainingSegmentStatus,
    val remainingDistanceMeters: Double? = null,
)

/**
 * Pure real-geometry split of a single journey leg along its actual OSM street corridor:
 * - [approachPolylines]: street geometry leading BEFORE the boarding stop (where the bus approaches from).
 * - [journeyPolylines]: street geometry FROM the boarding stop onward to the alighting stop.
 *
 * Uses strictly real OSM way coordinates — never fabricates straight lines between stops or
 * invents a split point when a live vehicle location is unavailable.
 */
data class SplitJourneyRoute(
    val lineCode: String,
    val lineColorHex: String,
    val legIndex: Int,
    val approachPolylines: List<List<GeoCoord>>,
    val journeyPolylines: List<List<GeoCoord>>,
    val restOfRoutePolylines: List<List<GeoCoord>> = emptyList(),
)

object RouteSegmentSplitter {

    private const val CORRIDOR_SNAP_M = 135.0
    private const val MAX_CHAIN_GAP_M = 35.0
    private const val MAX_UPSTREAM_HOPS = 12
    private const val MIN_SUBSEGMENT_LEN_M = 12.0

    fun splitRouteForJourneyLeg(
        route: BusRoute,
        leg: TransitLeg,
        legIndex: Int,
        selectedVehicle: BusVehicle? = null,
        isVehicleStale: Boolean = false,
    ): SplitJourneyRoute {
        val boardCoord = GeoCoord(leg.boardingStop.lat, leg.boardingStop.lon)
        val alightCoord = GeoCoord(leg.alightingStop.lat, leg.alightingStop.lon)

        val validWays = route.ways.filter { it.points.size >= 2 }
        val journeyPolylines = resolveJourneyPolylines(leg, validWays, boardCoord, alightCoord)

        // Desired initial departure heading at boarding stop (strictly from real geometry)
        val desiredHeading = deriveDepartureHeading(journeyPolylines.firstOrNull(), boardCoord, alightCoord)
        val (approachPolylines, visitedApproachWayIndices) = resolveApproachPolylinesWithIndices(
            validWays = validWays,
            boardCoord = boardCoord,
            desiredHeading = desiredHeading,
            selectedVehicle = selectedVehicle?.takeIf { !isVehicleStale },
        )
        val restOfRoutePolylines = resolveRestOfRoutePolylines(
            validWays = validWays,
            alightCoord = alightCoord,
            visitedApproachWayIndices = visitedApproachWayIndices,
            journeyPolylines = journeyPolylines,
            approachPolylines = approachPolylines,
        )

        return SplitJourneyRoute(
            lineCode = leg.lineCode.trim().uppercase(),
            lineColorHex = leg.lineColorHex,
            legIndex = legIndex,
            approachPolylines = approachPolylines,
            journeyPolylines = journeyPolylines,
            restOfRoutePolylines = restOfRoutePolylines,
        )
    }

    private fun resolveJourneyPolylines(
        leg: TransitLeg,
        validWays: List<com.example.data.model.RouteWaySegment>,
        boardCoord: GeoCoord,
        alightCoord: GeoCoord,
    ): List<List<GeoCoord>> {
        if (leg.routePolyline.size >= 2) {
            return listOf(leg.routePolyline)
        }
        // Fallback: slice matching real OSM segment between boardingStop and alightingStop
        var bestSlice: List<GeoCoord>? = null
        var bestCrossTrack = Double.MAX_VALUE
        for (seg in validWays) {
            for (reversed in listOf(false, true)) {
                val pts = if (reversed) seg.points.asReversed() else seg.points
                val bp = GeoMath.projectOntoPolyline(pts, boardCoord)
                val ap = GeoMath.projectOntoPolyline(pts, alightCoord)
                if (bp.crossTrackMeters <= CORRIDOR_SNAP_M &&
                    ap.crossTrackMeters <= CORRIDOR_SNAP_M &&
                    ap.distanceAlongMeters > bp.distanceAlongMeters + MIN_SUBSEGMENT_LEN_M
                ) {
                    val totalCt = bp.crossTrackMeters + ap.crossTrackMeters
                    if (totalCt < bestCrossTrack) {
                        val sliced = slicePolylineBetween(pts, bp.distanceAlongMeters, ap.distanceAlongMeters)
                        if (sliced.size >= 2) {
                            bestCrossTrack = totalCt
                            bestSlice = sliced
                        }
                    }
                }
            }
        }
        return if (bestSlice != null) listOf(bestSlice) else emptyList()
    }

    private fun resolveApproachPolylinesWithIndices(
        validWays: List<com.example.data.model.RouteWaySegment>,
        boardCoord: GeoCoord,
        desiredHeading: Float?,
        selectedVehicle: BusVehicle?,
    ): Pair<List<List<GeoCoord>>, Set<Int>> {
        if (validWays.isEmpty()) return emptyList<List<GeoCoord>>() to emptySet()

        data class OrientedWay(val wayIdx: Int, val pts: List<GeoCoord>, val len: Double)
        val oriented = ArrayList<OrientedWay>(validWays.size * 2)
        validWays.forEachIndexed { idx, seg ->
            val len = GeoMath.polylineLength(seg.points)
            oriented.add(OrientedWay(idx, seg.points, len))
            oriented.add(OrientedWay(idx, seg.points.asReversed(), len))
        }

        // Find the oriented segment that best matches boardingStop AND onward travel heading.
        // If a fresh concrete vehicle lies upstream on that segment, boost it so the bus visually sits on approach_route.
        val vehCoord = selectedVehicle?.let { GeoCoord(it.lat, it.lon) }
        var bestIdx = -1
        var bestProj: GeoMath.PolylineProjection? = null
        var bestScore = Double.MAX_VALUE

        oriented.forEachIndexed { oIdx, ow ->
            val bp = GeoMath.projectOntoPolyline(ow.pts, boardCoord)
            if (bp.crossTrackMeters > CORRIDOR_SNAP_M) return@forEachIndexed

            val headingPenalty = if (desiredHeading != null) {
                val segHeading = localHeadingAt(ow.pts, bp.distanceAlongMeters)
                val diff = GeoMath.angleDifferenceDegrees(desiredHeading, segHeading)
                if (diff > 95f) return@forEachIndexed // opposite direction segment!
                diff * 2.5
            } else {
                0.0
            }

            // Bonus if the concrete approaching bus sits upstream on this same oriented segment
            val vehicleBonus = if (vehCoord != null) {
                val vp = GeoMath.projectOntoPolyline(ow.pts, vehCoord)
                if (vp.crossTrackMeters <= CORRIDOR_SNAP_M && vp.distanceAlongMeters <= bp.distanceAlongMeters + 15.0) {
                    -120.0
                } else {
                    0.0
                }
            } else {
                0.0
            }

            val score = bp.crossTrackMeters + headingPenalty + vehicleBonus
            if (score < bestScore) {
                bestScore = score
                bestIdx = oIdx
                bestProj = bp
            }
        }

        if (bestIdx == -1 || bestProj == null) return emptyList<List<GeoCoord>>() to emptySet()

        val result = ArrayList<List<GeoCoord>>()
        val startOw = oriented[bestIdx]

        // Slice the boarding segment strictly UP TO the boarding stop projection
        if (bestProj!!.distanceAlongMeters >= MIN_SUBSEGMENT_LEN_M) {
            val beforeBoard = slicePolylineBetween(startOw.pts, 0.0, bestProj!!.distanceAlongMeters)
            if (beforeBoard.size >= 2) {
                result.add(beforeBoard)
            }
        }

        // Walk upstream along connected OSM way segments (<= 35 m intersection gap) so the full
        // approach corridor leading into the boarding stop is drawn with higher transparency.
        val visitedWayIndices = mutableSetOf(startOw.wayIdx)
        val queue = ArrayDeque<Pair<OrientedWay, Int>>()
        queue.addLast(startOw to 0)

        while (queue.isNotEmpty()) {
            val (curOw, hops) = queue.removeFirst()
            if (hops >= MAX_UPSTREAM_HOPS) continue
            val curStart = curOw.pts.first()
            val curStartHeading = localHeadingAt(curOw.pts, 0.0)

            var bestPrev: OrientedWay? = null
            var bestPrevScore = Double.MAX_VALUE
            for (cand in oriented) {
                if (cand.wayIdx in visitedWayIndices) continue
                val gap = GeoMath.distanceMeters(cand.pts.last(), curStart)
                if (gap > MAX_CHAIN_GAP_M) continue
                val candEndHeading = localHeadingAt(cand.pts, cand.len)
                val angleDiff = GeoMath.angleDifferenceDegrees(candEndHeading, curStartHeading)
                if (angleDiff > 105f) continue
                val score = gap + angleDiff * 0.5
                if (score < bestPrevScore) {
                    bestPrevScore = score
                    bestPrev = cand
                }
            }
            if (bestPrev != null) {
                visitedWayIndices.add(bestPrev.wayIdx)
                result.add(bestPrev.pts)
                queue.addLast(bestPrev to (hops + 1))
            }
        }

        return result to visitedWayIndices
    }

    /**
     * Collects the rest of the route's real OSM geometry (after the alighting stop and any
     * remaining route ways not already included in [approachPolylines] or [journeyPolylines])
     * so selecting a suggested journey always displays the ENTIRE line corridor.
     */
    private fun resolveRestOfRoutePolylines(
        validWays: List<com.example.data.model.RouteWaySegment>,
        alightCoord: GeoCoord,
        visitedApproachWayIndices: Set<Int>,
        journeyPolylines: List<List<GeoCoord>>,
        approachPolylines: List<List<GeoCoord>>,
    ): List<List<GeoCoord>> {
        if (validWays.isEmpty()) return emptyList()
        val result = ArrayList<List<GeoCoord>>()
        val primaryJourney = journeyPolylines.firstOrNull()

        validWays.forEachIndexed { wayIdx, seg ->
            val pts = seg.points
            if (pts.size < 2) return@forEachIndexed
            if (wayIdx in visitedApproachWayIndices) {
                // Keep the tail after the alighting stop if it sits on the same way segment
                val ap = GeoMath.projectOntoPolyline(pts, alightCoord)
                val len = GeoMath.polylineLength(pts)
                if (ap.crossTrackMeters <= CORRIDOR_SNAP_M) {
                    val forwardRem = len - ap.distanceAlongMeters
                    if (forwardRem >= MIN_SUBSEGMENT_LEN_M) {
                        val afterFwd = slicePolylineBetween(pts, ap.distanceAlongMeters, len)
                        if (afterFwd.size >= 2 && !isMostlyCoveredBy(afterFwd, journeyPolylines) && !isMostlyCoveredBy(afterFwd, approachPolylines)) {
                            result.add(afterFwd)
                        }
                    }
                    if (ap.distanceAlongMeters >= MIN_SUBSEGMENT_LEN_M) {
                        val afterRev = slicePolylineBetween(pts, 0.0, ap.distanceAlongMeters)
                        if (afterRev.size >= 2 && !isMostlyCoveredBy(afterRev, journeyPolylines) && !isMostlyCoveredBy(afterRev, approachPolylines)) {
                            result.add(afterRev)
                        }
                    }
                }
                return@forEachIndexed
            }

            // Skip ways already completely rendered as part of the bold planned journey ride
            if (primaryJourney != null && isMostlyCoveredBy(pts, journeyPolylines)) {
                return@forEachIndexed
            }

            // If a way overlaps partially with the planned ride (e.g. goes past alighting stop),
            // emit the full way underneath in the muted rest-of-route layer so no tail is lost.
            result.add(pts)
        }
        return result
    }

    private fun isMostlyCoveredBy(candidate: List<GeoCoord>, existing: List<List<GeoCoord>>): Boolean {
        if (existing.isEmpty() || candidate.size < 2) return false
        val len = GeoMath.polylineLength(candidate)
        if (len < 1.0) return true
        val samples = listOf(0.15, 0.5, 0.85).map { frac ->
            GeoMath.sampleAtDistance(candidate, len * frac).coord
        }
        return samples.all { pt ->
            existing.any { poly ->
                poly.size >= 2 && GeoMath.projectOntoPolyline(poly, pt).crossTrackMeters <= 25.0
            }
        }
    }

    private fun deriveDepartureHeading(
        journeyPoly: List<GeoCoord>?,
        boardCoord: GeoCoord,
        alightCoord: GeoCoord,
    ): Float? {
        if (journeyPoly != null && journeyPoly.size >= 2) {
            val bp = GeoMath.projectOntoPolyline(journeyPoly, boardCoord)
            val lookAhead = (bp.distanceAlongMeters + 45.0).coerceAtMost(bp.totalLengthMeters)
            if (lookAhead - bp.distanceAlongMeters >= 5.0) {
                val p0 = GeoMath.sampleAtDistance(journeyPoly, bp.distanceAlongMeters).coord
                val p1 = GeoMath.sampleAtDistance(journeyPoly, lookAhead).coord
                return GeoMath.bearingDegrees(p0, p1)
            }
            return GeoMath.bearingDegrees(journeyPoly[0], journeyPoly[1])
        }
        return if (GeoMath.distanceMeters(boardCoord, alightCoord) >= 20.0) {
            GeoMath.bearingDegrees(boardCoord, alightCoord)
        } else {
            null
        }
    }

    private fun localHeadingAt(pts: List<GeoCoord>, distAlong: Double): Float {
        val total = GeoMath.polylineLength(pts)
        val clamped = distAlong.coerceIn(0.0, total)
        val fwd = (clamped + 35.0).coerceAtMost(total)
        return if (fwd - clamped >= 5.0) {
            GeoMath.bearingDegrees(
                GeoMath.sampleAtDistance(pts, clamped).coord,
                GeoMath.sampleAtDistance(pts, fwd).coord,
            )
        } else {
            val back = (clamped - 35.0).coerceAtLeast(0.0)
            GeoMath.bearingDegrees(
                GeoMath.sampleAtDistance(pts, back).coord,
                GeoMath.sampleAtDistance(pts, clamped).coord,
            )
        }
    }

    internal fun slicePolylineBetween(
        pts: List<GeoCoord>,
        startDistMeters: Double,
        endDistMeters: Double,
    ): List<GeoCoord> {
        if (pts.size < 2) return emptyList()
        val total = GeoMath.polylineLength(pts)
        val s = startDistMeters.coerceIn(0.0, total)
        val e = endDistMeters.coerceIn(s, total)
        if (e - s < 1.0) return emptyList()

        val out = ArrayList<GeoCoord>()
        out.add(GeoMath.sampleAtDistance(pts, s).coord)
        var acc = 0.0
        for (i in 1 until pts.size) {
            val segLen = GeoMath.distanceMeters(pts[i - 1], pts[i])
            val nextAcc = acc + segLen
            if (nextAcc > s + 0.5 && nextAcc < e - 0.5) {
                out.add(pts[i])
            }
            acc = nextAcc
            if (acc >= e) break
        }
        val endPt = GeoMath.sampleAtDistance(pts, e).coord
        val last = out.lastOrNull()
        if (last == null || abs(last.lat - endPt.lat) > 1e-7 || abs(last.lon - endPt.lon) > 1e-7) {
            out.add(endPt)
        }
        return if (out.size >= 2) out else emptyList()
    }

    const val ARRIVED_AT_STOP_METERS = 35.0
    const val PASSED_STOP_MIN_METERS = 45.0
    private const val MAX_TRACKING_HEADING_DELTA_DEG = 85f
    private const val MAX_FORWARD_CHAIN_HOPS = 16
    private const val MAX_FORWARD_CHAIN_POPS = 400

    /**
     * Computes ONLY the remaining real OSM route geometry between [vehicle]'s projected position
     * and [targetStop]. Never draws the full route and never falls back to a straight air line.
     */
    fun computeRemainingSegmentToStop(
        route: BusRoute?,
        vehicle: BusVehicle?,
        targetStop: BusStop,
        isVehicleStale: Boolean = false,
        hasConfirmedPassedHistory: Boolean = false,
    ): RemainingSegmentResult {
        if (route == null || vehicle == null) {
            return RemainingSegmentResult(emptyList(), RemainingSegmentStatus.UNAVAILABLE)
        }
        if (isVehicleStale) {
            return RemainingSegmentResult(emptyList(), RemainingSegmentStatus.STALE)
        }
        val validWays = route.ways.filter { it.points.size >= 2 }
        if (validWays.isEmpty()) {
            return RemainingSegmentResult(emptyList(), RemainingSegmentStatus.UNAVAILABLE)
        }

        val vehCoord = GeoCoord(vehicle.lat, vehicle.lon)
        val stopCoord = GeoCoord(targetStop.lat, targetStop.lon)
        val directDist = GeoMath.distanceMeters(vehCoord, stopCoord)

        // Pre-build oriented ways (both digitizing directions) for real corridor matching
        data class OrientedWay(val wayIdx: Int, val pts: List<GeoCoord>, val len: Double)
        val oriented = ArrayList<OrientedWay>(validWays.size * 2)
        validWays.forEachIndexed { idx, seg ->
            val len = GeoMath.polylineLength(seg.points)
            oriented.add(OrientedWay(idx, seg.points, len))
            oriented.add(OrientedWay(idx, seg.points.asReversed(), len))
        }

        // Check if vehicle is on-corridor at all
        val onCorridorStarts = oriented.mapIndexedNotNull { oIdx, ow ->
            val vp = GeoMath.projectOntoPolyline(ow.pts, vehCoord)
            if (vp.crossTrackMeters <= CORRIDOR_SNAP_M) Triple(oIdx, ow, vp) else null
        }
        if (onCorridorStarts.isEmpty()) {
            return RemainingSegmentResult(emptyList(), RemainingSegmentStatus.OFF_ROUTE)
        }

        val bearing = vehicle.bearing?.takeIf { it.isFinite() }

        // Check heading compatibility with at least one oriented way at vehicle position
        val headingCompatibleStarts = if (bearing != null) {
            onCorridorStarts.filter { (_, ow, vp) ->
                val segHeading = localHeadingAt(ow.pts, vp.distanceAlongMeters)
                GeoMath.angleDifferenceDegrees(bearing, segHeading) <= MAX_TRACKING_HEADING_DELTA_DEG
            }
        } else {
            onCorridorStarts
        }
        if (headingCompatibleStarts.isEmpty()) {
            return RemainingSegmentResult(emptyList(), RemainingSegmentStatus.OPPOSITE_DIRECTION)
        }

        // Immediate arrival check strictly when vehicle is on-corridor & near target stop
        if (directDist <= ARRIVED_AT_STOP_METERS) {
            return RemainingSegmentResult(emptyList(), RemainingSegmentStatus.ARRIVED, directDist)
        }

        // 1. Direct same-segment forward slice (bus -> targetStop)
        var bestSlice: List<GeoCoord>? = null
        var bestDist = Double.MAX_VALUE
        var sawBehindOnSameWay = false
        var bestPassedMeters = 0.0
        for ((_, ow, vp) in headingCompatibleStarts) {
            val sp = GeoMath.projectOntoPolyline(ow.pts, stopCoord)
            if (sp.crossTrackMeters > CORRIDOR_SNAP_M) continue
            if (sp.distanceAlongMeters >= vp.distanceAlongMeters - 20.0) {
                val rem = (sp.distanceAlongMeters - vp.distanceAlongMeters).coerceAtLeast(0.0)
                if (rem <= ARRIVED_AT_STOP_METERS) {
                    return RemainingSegmentResult(emptyList(), RemainingSegmentStatus.ARRIVED, rem)
                }
                if (rem < bestDist) {
                    val sliced = slicePolylineBetween(ow.pts, vp.distanceAlongMeters, sp.distanceAlongMeters)
                    if (sliced.size >= 2) {
                        bestDist = rem
                        bestSlice = sliced
                    }
                }
            } else {
                sawBehindOnSameWay = true
                val pastMeters = vp.distanceAlongMeters - sp.distanceAlongMeters
                if (pastMeters > bestPassedMeters) {
                    bestPassedMeters = pastMeters
                }
            }
        }
        if (bestSlice != null) {
            return RemainingSegmentResult(bestSlice, RemainingSegmentStatus.ACTIVE, bestDist)
        }

        // 2. Forward chain across connected OSM way segments (<= 35 m intersection gap)
        val stopHits = HashMap<Int, GeoMath.PolylineProjection>()
        oriented.forEachIndexed { oIdx, ow ->
            val sp = GeoMath.projectOntoPolyline(ow.pts, stopCoord)
            if (sp.crossTrackMeters <= CORRIDOR_SNAP_M) {
                stopHits[oIdx] = sp
            }
        }
        if (stopHits.isEmpty()) {
            return RemainingSegmentResult(emptyList(), RemainingSegmentStatus.UNAVAILABLE)
        }

        data class ChainNode(
            val oIdx: Int,
            val distMeters: Double,
            val hops: Int,
            val path: List<List<GeoCoord>>,
        )
        val pq = PriorityQueue<ChainNode>(compareBy { it.distMeters })
        val bestVisited = HashMap<Int, Double>()

        for ((oIdx, ow, vp) in headingCompatibleStarts) {
            val remOnStart = (ow.len - vp.distanceAlongMeters).coerceAtLeast(0.0)
            val tail = slicePolylineBetween(ow.pts, vp.distanceAlongMeters, ow.len)
            pq.add(ChainNode(oIdx, remOnStart, 0, if (tail.size >= 2) listOf(tail) else emptyList()))
            bestVisited[oIdx] = remOnStart
        }

        var bestChainDist = Double.MAX_VALUE
        var bestChainPoly: List<GeoCoord>? = null
        var pops = 0
        while (pq.isNotEmpty() && pops < MAX_FORWARD_CHAIN_POPS) {
            val cur = pq.poll() ?: break
            pops++
            val knownBest = bestVisited[cur.oIdx]
            if (knownBest != null && cur.distMeters > knownBest + 0.01) continue
            if (cur.distMeters >= bestChainDist || cur.hops >= MAX_FORWARD_CHAIN_HOPS) continue
            val curEnd = oriented[cur.oIdx].pts.last()

            for (nextOIdx in oriented.indices) {
                if (nextOIdx == cur.oIdx || nextOIdx == (cur.oIdx xor 1)) continue
                val nextOw = oriented[nextOIdx]
                val gap = GeoMath.distanceMeters(curEnd, nextOw.pts.first())
                if (gap > MAX_CHAIN_GAP_M) continue

                val sp = stopHits[nextOIdx]
                if (sp != null) {
                    val total = cur.distMeters + gap + sp.distanceAlongMeters
                    if (total < bestChainDist) {
                        val endSlice = slicePolylineBetween(nextOw.pts, 0.0, sp.distanceAlongMeters)
                        val merged = mergePolylines(cur.path + listOfNotNull(endSlice.takeIf { it.size >= 2 }))
                        if (merged.size >= 2) {
                            bestChainDist = total
                            bestChainPoly = merged
                        }
                    }
                }
                val nextDist = cur.distMeters + gap + nextOw.len
                val prev = bestVisited[nextOIdx]
                if (prev == null || nextDist < prev) {
                    bestVisited[nextOIdx] = nextDist
                    pq.add(ChainNode(nextOIdx, nextDist, cur.hops + 1, cur.path + listOf(nextOw.pts)))
                }
            }
        }

        return when {
            bestChainPoly != null && bestChainDist <= ARRIVED_AT_STOP_METERS ->
                RemainingSegmentResult(emptyList(), RemainingSegmentStatus.ARRIVED, bestChainDist)
            bestChainPoly != null ->
                RemainingSegmentResult(bestChainPoly, RemainingSegmentStatus.ACTIVE, bestChainDist)
            sawBehindOnSameWay && hasConfirmedPassedHistory && bestPassedMeters >= PASSED_STOP_MIN_METERS ->
                RemainingSegmentResult(emptyList(), RemainingSegmentStatus.PASSED_STOP, -bestPassedMeters)
            sawBehindOnSameWay ->
                RemainingSegmentResult(emptyList(), RemainingSegmentStatus.OPPOSITE_DIRECTION)
            else ->
                RemainingSegmentResult(emptyList(), RemainingSegmentStatus.UNAVAILABLE)
        }
    }

    private fun mergePolylines(parts: List<List<GeoCoord>>): List<GeoCoord> {
        val merged = ArrayList<GeoCoord>()
        parts.forEach { part ->
            part.forEach { pt ->
                val last = merged.lastOrNull()
                if (last == null || abs(last.lat - pt.lat) > 1e-7 || abs(last.lon - pt.lon) > 1e-7) {
                    merged.add(pt)
                }
            }
        }
        return merged
    }
}
