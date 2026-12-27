package com.example.service

import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.EtaConfidence
import com.example.data.model.EtaSource
import com.example.data.model.EtaStatus
import com.example.data.model.GeoCoord
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.NextDepartureRecovery
import com.example.data.model.RouteWaySegment
import com.example.data.model.ScheduleDateTime
import com.example.data.model.StopArrival
import com.example.data.model.StopArrivalStatus
import com.example.data.model.StopLineGroup
import com.example.data.model.TrackedBusArrival
import com.example.data.model.VehicleHistoryPoint
import kotlin.math.cos
import kotlin.math.sin
import java.util.Calendar
import java.util.Locale
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Estimates bus arrivals strictly from fresh GPS telemetry + geometrically validated OSM route segments.
 *
 * Key guarantees:
 * 1. Every vehicle is tracked and evaluated individually by `trackerId` (never merged by line code).
 * 2. Configurable GPS freshness threshold ([staleThresholdSeconds]); stale vehicles are NEVER marked
 *    as `LIVE_ETA` or selected as fresh approaching buses.
 * 3. Strictly rejects buses driving in the opposite direction — even if geographically close (< 60 m).
 * 4. Chains across adjacent OSM way segments in EITHER digitizing orientation using geometry + heading.
 * 5. Derives stabilized speed along actual route geometry (not air distance), excluding stale terminal
 *    stops when actively moving and rejecting GPS jump outliers with median/MAD filtering.
 * 6. Adjusts remaining distance cautiously for GPS data age and applies bounded online calibration
 *    learned strictly from verified predicted-vs-actual arrivals at the same stop/line.
 * 7. Picks the FIRST catchable bus after [minWalkMinutes], records missed earlier buses, AND exposes
 *    the next alternative approaching bus (`nextAlternativeEtaMinutes`, `nextAlternativeTrackerId`).
 */
class ArrivalEstimationService(
    val staleThresholdSeconds: Long = DEFAULT_STALE_GPS_SEC,
    private val nowEpochSecProvider: () -> Long = { System.currentTimeMillis() / 1000L },
    private val scheduleService: ScheduleService? = null,
    private val nowDateTimeProvider: () -> ScheduleDateTime = {
        ScheduleDateTime.now(ScheduleService.BANJA_LUKA_TIME_ZONE)
    },
    val calibrationTracker: EtaCalibrationTracker = EtaCalibrationTracker(),
) {

    private val historyByTracker = ConcurrentHashMap<String, ArrayDeque<VehicleHistoryPoint>>()

    private data class CachedOrientedWay(
        val origWayIdx: Int,
        val subSegIdx: Int,
        val pts: List<GeoCoord>,
        val rawDirHint: String?,
        val len: Double,
        val startBearing: Float,
        val endBearing: Float,
    )

    private data class ChainEdge(val nextOIdx: Int, val gap: Double)

    private class RouteChainCache(
        val oriented: List<CachedOrientedWay>,
        val adjacency: List<List<ChainEdge>>,
    )

    private val chainCacheLock = Any()
    private val chainCache = object : LinkedHashMap<Long, RouteChainCache>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, RouteChainCache>?): Boolean =
            size > MAX_ROUTE_CHAIN_CACHE_SIZE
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

    private fun computeEndpointBearing(pts: List<GeoCoord>, fromStart: Boolean): Float {
        if (pts.size < 2) return 0f
        if (fromStart) {
            val origin = pts[0]
            for (k in 1..pts.lastIndex) {
                if (GeoMath.distanceMeters(origin, pts[k]) >= 1.0) {
                    return GeoMath.bearingDegrees(origin, pts[k])
                }
            }
            return GeoMath.bearingDegrees(pts[0], pts[pts.lastIndex])
        } else {
            val dest = pts[pts.lastIndex]
            for (k in pts.lastIndex - 1 downTo 0) {
                if (GeoMath.distanceMeters(pts[k], dest) >= 1.0) {
                    return GeoMath.bearingDegrees(pts[k], dest)
                }
            }
            return GeoMath.bearingDegrees(pts[0], pts[pts.lastIndex])
        }
    }

    private fun getOrBuildRouteChainCache(ways: List<RouteWaySegment>): RouteChainCache {
        val sig = computeWaysSignature(ways)
        synchronized(chainCacheLock) {
            chainCache[sig]?.let { return it }
        }

        // Collect all endpoints of valid ways so T-junctions and roundabout entries/exits
        // can be split in-memory without mutating the underlying OSM geometry.
        data class WayEndpoint(val origWayIdx: Int, val coord: GeoCoord)
        val endpoints = ArrayList<WayEndpoint>(ways.size * 2)
        ways.forEachIndexed { idx, seg ->
            if (seg.points.size < 2) return@forEachIndexed
            endpoints.add(WayEndpoint(idx, seg.points.first()))
            endpoints.add(WayEndpoint(idx, seg.points.last()))
        }

        val oriented = ArrayList<CachedOrientedWay>(ways.size * 4)
        var nextSubSegIdx = 0
        ways.forEachIndexed { idx, seg ->
            val pts = seg.points
            if (pts.size < 2) return@forEachIndexed

            val splitIndices = HashSet<Int>()
            for (ep in endpoints) {
                if (ep.origWayIdx == idx) continue
                var bestK = -1
                var bestDist = Double.MAX_VALUE
                for (k in pts.indices) {
                    val p = pts[k]
                    if (abs(ep.coord.lat - p.lat) > JUNCTION_BBOX_LAT_DEG ||
                        abs(ep.coord.lon - p.lon) > JUNCTION_BBOX_LON_DEG
                    ) continue
                    val d = GeoMath.distanceMeters(p, ep.coord)
                    if (d < bestDist) {
                        bestDist = d
                        bestK = k
                    }
                }
                if (bestDist <= JUNCTION_SPLIT_METERS && bestK > 0 && bestK < pts.lastIndex) {
                    splitIndices.add(bestK)
                }
            }

            val cuts = if (splitIndices.isEmpty()) {
                listOf(0, pts.lastIndex)
            } else {
                ArrayList<Int>(splitIndices.size + 2).apply {
                    add(0)
                    addAll(splitIndices.sorted())
                    add(pts.lastIndex)
                }
            }

            for (c in 0 until cuts.lastIndex) {
                val from = cuts[c]
                val to = cuts[c + 1]
                if (to <= from) continue
                val subPts = if (from == 0 && to == pts.lastIndex) {
                    pts
                } else {
                    ArrayList(pts.subList(from, to + 1))
                }
                val len = GeoMath.polylineLength(subPts)
                val fwdStartB = computeEndpointBearing(subPts, fromStart = true)
                val fwdEndB = computeEndpointBearing(subPts, fromStart = false)
                val revStartB = (fwdEndB + 180f) % 360f
                val revEndB = (fwdStartB + 180f) % 360f
                val subSegId = nextSubSegIdx++
                oriented.add(CachedOrientedWay(idx, subSegId, subPts, seg.directionHint, len, fwdStartB, fwdEndB))
                oriented.add(CachedOrientedWay(idx, subSegId, subPts.asReversed(), seg.directionHint, len, revStartB, revEndB))
            }
        }

        val adjacency = ArrayList<List<ChainEdge>>(oriented.size)
        for (i in oriented.indices) {
            val curOw = oriented[i]
            val curEnd = curOw.pts.last()
            val edges = ArrayList<ChainEdge>()
            for (j in oriented.indices) {
                val nextOw = oriented[j]
                if (nextOw.subSegIdx == curOw.subSegIdx) continue
                val nextStart = nextOw.pts.first()
                if (abs(curEnd.lat - nextStart.lat) > JUNCTION_BBOX_LAT_DEG ||
                    abs(curEnd.lon - nextStart.lon) > JUNCTION_BBOX_LON_DEG
                ) continue
                val gap = GeoMath.distanceMeters(curEnd, nextStart)
                if (gap <= MAX_CHAIN_GAP_METERS) {
                    // Block sharp instant U-turns onto opposing lanes/ways while permitting
                    // straight continuations, normal turns, and roundabout entries/exits.
                    if (curOw.len >= 1.0 && nextOw.len >= 1.0) {
                        val turnAngle = GeoMath.angleDifferenceDegrees(curOw.endBearing, nextOw.startBearing)
                        if (turnAngle > MAX_CHAIN_TURN_ANGLE_DEGREES) continue
                    }
                    edges.add(ChainEdge(j, gap))
                }
            }
            adjacency.add(edges)
        }
        val built = RouteChainCache(oriented, adjacency)
        synchronized(chainCacheLock) {
            chainCache[sig] = built
        }
        return built
    }

    data class CatchableArrivalResult(
        val catchable: StopArrival,
        val missedEarlierEtaMinutes: Int?,
        val arrivalClockTime: String?,
        val allApproachingCandidates: List<StopArrival> = emptyList(),
        val staleVehicleCount: Int = 0,
    )

    companion object {
        const val DEFAULT_STALE_GPS_SEC = 180L // 3 minutes
        private const val MAX_HISTORY_POINTS = 12
        private const val MIN_SAMPLE_DT_SEC = 1.5
        private const val MAX_SAMPLE_DT_SEC = 120.0
        private const val MIN_VALID_SPEED_MPS = 1.2 // ~4.3 km/h (below = stationary/traffic)
        private const val MAX_VALID_SPEED_MPS = 28.0 // ~100 km/h (above = GPS jump)
        const val DEFAULT_URBAN_BUS_SPEED_MPS = 22.0 / 3.6 // ~22 km/h conservative urban fallback for bearing-only fresh GPS
        private const val MAX_CORRIDOR_SNAP_METERS = 185.0
        private const val MAX_HEADING_DELTA_DEGREES = 90f
        private const val MAX_CHAIN_GAP_METERS = 35.0
        private const val JUNCTION_SPLIT_METERS = 25.0
        private const val JUNCTION_BBOX_LAT_DEG = 0.0005 // ~55 m at Banja Luka latitude
        private const val JUNCTION_BBOX_LON_DEG = 0.0007 // ~55 m at Banja Luka latitude
        private const val MAX_CHAIN_TURN_ANGLE_DEGREES = 135f
        private const val MAX_CHAIN_HOPS = 48
        private const val MAX_CHAIN_POP_COUNT = 1024
        private const val MAX_ROUTE_CHAIN_CACHE_SIZE = 64
        private const val MAX_RELIABLE_ETA_MIN = 45
        private const val MAX_SCHEDULE_WINDOW_MIN = 90
        const val APPROACHING_STOP_METERS = 250.0
        const val TURNAROUND_STOP_MATCH_METERS = 120.0
        const val MAX_TURNAROUND_ETA_MIN = 45
        const val UNRELIABLE_ETA_NOTE = "Dolazak nije moguće pouzdano procijeniti"
        const val NO_CONFIRMED_DEPARTURE_NOTE = "Trenutno nema potvrđenog polaska prema ovoj stanici."
        private const val TWIN_SAME_NAME_MAX_METERS = 160.0
        private const val TWIN_DIFF_NAME_MAX_METERS = 65.0
        private const val TWIN_MIN_DISTANCE_METERS = 6.0
        private const val TWIN_MIN_RIGHT_LATERAL_METERS = 5.0
        private const val TWIN_SAME_NAME_MIN_LATERAL_RATIO = 0.12
        private const val TWIN_DIFF_NAME_MIN_LATERAL_RATIO = 0.25
        private const val TWIN_MAX_ALONG_METERS = 155.0
        const val PASSED_STOP_CONFIRM_METERS = 45.0
        const val ARRIVAL_CONFIRM_METERS = 45.0
        private const val MAX_AGE_EXTRAPOLATION_SEC = 45.0
        private const val HIGH_AGE_LOW_CONFIDENCE_SEC = 105L
        private const val OUTLIER_JUMP_MULTIPLIER = 2.6
        const val PASSED_STOP_STATUS_NOTE = "Autobus je već prošao ovu stanicu."
        const val LOW_CONFIDENCE_ETA_NOTE = "Vrijeme dolaska nije pouzdano dostupno"
    }

    fun isVehicleStale(vehicle: BusVehicle, nowSec: Long = nowEpochSecProvider()): Boolean {
        if (vehicle.timestampSec <= 0L) return true
        val ageSec = nowSec - vehicle.timestampSec
        return ageSec > staleThresholdSeconds
    }

    /**
     * Single source of truth determining whether a live GPS vehicle is genuinely eligible
     * to appear as an active marker on the map and back a journey recommendation.
     */
    fun isVehicleEligibleForLiveMap(
        vehicle: BusVehicle,
        route: BusRoute? = null,
        nowSec: Long = nowEpochSecProvider(),
    ): Boolean {
        if (vehicle.trackerId.isBlank()) return false
        if (!BlInfoLiveBusService.isValidBanjaLukaCoordinate(vehicle.lat, vehicle.lon)) return false
        if (isVehicleStale(vehicle, nowSec)) return false
        if (route != null) {
            if (!route.hasGpsCoverage) return false
            val codeNorm = route.code.trim().uppercase()
            val vLineNorm = vehicle.line.trim().uppercase()
            val vLineIdNorm = vehicle.lineId.trim().uppercase()
            if (vLineNorm != codeNorm && vLineIdNorm != codeNorm) return false
        }
        return true
    }

    enum class RejectionCategory {
        NO_GPS,
        STALE_GPS,
        WRONG_DIRECTION,
        OFF_ROUTE,
    }

    data class RejectionDiagnostic(
        val category: RejectionCategory,
        val reason: String,
    )

    /**
     * Read-only diagnostic helper explaining why [arrival] failed [isCatchableLiveArrivalEligible].
     * Never alters any freshness, direction, or eligibility rule.
     */
    fun diagnoseEligibilityFailure(
        arrival: StopArrival,
        route: BusRoute?,
        vehicles: List<BusVehicle>,
        nowSec: Long = nowEpochSecProvider(),
        boardingStop: BusStop? = null,
        alightingStop: BusStop? = null,
    ): RejectionDiagnostic {
        if (route == null) return RejectionDiagnostic(RejectionCategory.NO_GPS, "missing_route")
        if (!route.hasGpsCoverage) {
            return RejectionDiagnostic(RejectionCategory.NO_GPS, "route_has_no_gps_coverage:${route.code}")
        }
        val routeCodeNorm = route.code.trim().uppercase()
        val lineVehicles = vehicles.filter {
            it.trackerId.isNotBlank() &&
                BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon) &&
                (it.line.trim().uppercase() == routeCodeNorm || it.lineId.trim().uppercase() == routeCodeNorm)
        }
        if (lineVehicles.isEmpty()) {
            return RejectionDiagnostic(RejectionCategory.NO_GPS, "no_vehicle_for_line:${route.code}")
        }
        val missingTs = lineVehicles.count { it.timestampSec <= 0L }
        val expiredTs = lineVehicles.count { it.timestampSec > 0L && isVehicleStale(it, nowSec) }
        val fresh = lineVehicles.filterNot { isVehicleStale(it, nowSec) }
        if (fresh.isEmpty()) {
            return if (missingTs > 0) {
                RejectionDiagnostic(RejectionCategory.STALE_GPS, "missing_vehicle_timestamp(${missingTs}/${lineVehicles.size}):${route.code}")
            } else {
                RejectionDiagnostic(RejectionCategory.STALE_GPS, "stale_vehicle_age(${expiredTs}/${lineVehicles.size}):${route.code}")
            }
        }
        if (arrival.requiresTurnaround) {
            return RejectionDiagnostic(RejectionCategory.WRONG_DIRECTION, "requires_turnaround:${route.code}")
        }
        if (arrival.isStale) {
            return RejectionDiagnostic(RejectionCategory.STALE_GPS, "arrival_marked_stale:${route.code}")
        }
        val intendedBearing = if (boardingStop != null && alightingStop != null && boardingStop.id != alightingStop.id) {
            GeoMath.bearingDegrees(
                GeoCoord(boardingStop.lat, boardingStop.lon),
                GeoCoord(alightingStop.lat, alightingStop.lon),
            )
        } else {
            null
        }
        var noMotion = 0
        var offRoute = 0
        var wrongHeading = 0
        for (v in fresh) {
            val motion = deriveMotion(v)
            if (motion == null || motion.speedMps < MIN_VALID_SPEED_MPS || motion.speedMps > MAX_VALID_SPEED_MPS) {
                noMotion++
                continue
            }
            val vCoord = GeoCoord(v.lat, v.lon)
            var minCross = Double.MAX_VALUE
            var alignedAny = false
            for (seg in route.ways) {
                if (seg.points.size < 2) continue
                val proj = GeoMath.projectOntoPolyline(seg.points, vCoord)
                if (proj.crossTrackMeters < minCross) minCross = proj.crossTrackMeters
                if (proj.crossTrackMeters <= MAX_CORRIDOR_SNAP_METERS) {
                    for (dir in 0..1) {
                        val pts = if (dir == 0) seg.points else seg.points.asReversed()
                        val dAlong = if (dir == 0) proj.distanceAlongMeters else proj.totalLengthMeters - proj.distanceAlongMeters
                        val lookAhead = (dAlong + 45.0).coerceAtMost(proj.totalLengthMeters)
                        val lookBack = (dAlong - 45.0).coerceAtLeast(0.0)
                        val segHeading = if (lookAhead - dAlong >= 5.0) {
                            GeoMath.bearingDegrees(
                                GeoMath.sampleAtDistance(pts, dAlong).coord,
                                GeoMath.sampleAtDistance(pts, lookAhead).coord,
                            )
                        } else {
                            GeoMath.bearingDegrees(
                                GeoMath.sampleAtDistance(pts, lookBack).coord,
                                GeoMath.sampleAtDistance(pts, dAlong).coord,
                            )
                        }
                        if (intendedBearing != null &&
                            GeoMath.angleDifferenceDegrees(segHeading, intendedBearing) > MAX_HEADING_DELTA_DEGREES
                        ) {
                            continue
                        }
                        if (GeoMath.angleDifferenceDegrees(motion.headingDegrees, segHeading) <= MAX_HEADING_DELTA_DEGREES) {
                            alignedAny = true
                        }
                    }
                }
            }
            if (minCross > MAX_CORRIDOR_SNAP_METERS) {
                offRoute++
            } else if (!alignedAny) {
                wrongHeading++
            }
        }
        return when {
            noMotion == fresh.size -> RejectionDiagnostic(RejectionCategory.NO_GPS, "missing_speed_or_history(${noMotion}/${fresh.size}):${route.code}")
            offRoute == fresh.size -> RejectionDiagnostic(RejectionCategory.OFF_ROUTE, "all_fresh_off_route(${offRoute}/${fresh.size}):${route.code}")
            wrongHeading > 0 -> RejectionDiagnostic(RejectionCategory.WRONG_DIRECTION, "heading_mismatch(${wrongHeading}/${fresh.size}):${route.code}")
            offRoute > 0 -> RejectionDiagnostic(RejectionCategory.OFF_ROUTE, "partial_off_route(${offRoute}/${fresh.size}):${route.code}")
            arrival.etaMinutes == null -> RejectionDiagnostic(RejectionCategory.NO_GPS, "no_catchable_forward_eta(source=${arrival.source},fresh=${fresh.size},noMotion=$noMotion):${route.code}")
            else -> RejectionDiagnostic(RejectionCategory.NO_GPS, "ineligible_arrival(source=${arrival.source}):${route.code}")
        }
    }

    internal fun hasUsableMotion(vehicle: BusVehicle): Boolean {
        val m = deriveMotion(vehicle) ?: return false
        return m.speedMps in MIN_VALID_SPEED_MPS..MAX_VALID_SPEED_MPS
    }

    /**
     * Strict planner gate: returns true ONLY when [arrival] is backed by a fresh,
     * valid, non-stale, forward-direction GPS vehicle actually eligible to render on the map.
     */
    fun isCatchableLiveArrivalEligible(
        arrival: StopArrival,
        route: BusRoute?,
        vehicles: List<BusVehicle>,
        nowSec: Long = nowEpochSecProvider(),
    ): Boolean {
        if (route == null || !route.hasGpsCoverage) return false
        if (arrival.source != EtaSource.LIVE_GPS_ESTIMATE) return false
        if (arrival.isStale) return false
        if (arrival.requiresTurnaround) return false
        if (arrival.etaMinutes == null) return false
        val tid = arrival.trackerId?.takeIf { it.isNotBlank() } ?: return false
        val matchedVehicle = vehicles.firstOrNull { it.trackerId == tid } ?: return false
        return isVehicleEligibleForLiveMap(matchedVehicle, route, nowSec)
    }

    fun vehicleAgeSeconds(vehicle: BusVehicle, nowSec: Long = nowEpochSecProvider()): Long? {
        if (vehicle.timestampSec <= 0L) return null
        return (nowSec - vehicle.timestampSec).coerceAtLeast(0L)
    }

    fun recordVehicles(vehicles: List<BusVehicle>) {
        val nowMs = nowEpochSecProvider() * 1000L
        vehicles.forEach { vehicle ->
            val deque = historyByTracker.getOrPut(vehicle.trackerId) { ArrayDeque() }
            val pointTimeMs = (vehicle.timestampSec * 1000L).takeIf { it > 0L } ?: nowMs
            synchronized(deque) {
                val last = deque.lastOrNull()
                if (last == null || pointTimeMs > last.timestampMs) {
                    deque.addLast(
                        VehicleHistoryPoint(
                            lat = vehicle.lat,
                            lon = vehicle.lon,
                            timestampMs = pointTimeMs,
                            bearing = vehicle.bearing,
                        )
                    )
                    while (deque.size > MAX_HISTORY_POINTS) {
                        deque.removeFirst()
                    }
                }
            }
        }
    }

    fun estimateArrivalsForStop(
        stop: BusStop,
        routes: List<BusRoute>,
        vehicles: List<BusVehicle>,
        sortMode: ArrivalSortMode,
    ): List<StopArrival> {
        val routeMap = routes.associateBy { it.code }
        val results = mutableListOf<StopArrival>()

        stop.lines.forEach { lineCode ->
            val route = routeMap[lineCode]
            if (route != null) {
                val res = estimateCatchableArrivalForLine(
                    stop = stop,
                    route = route,
                    vehicles = vehicles,
                    minWalkMinutes = 0,
                )
                results.add(res.catchable)
            } else {
                val nextSched = findNextScheduledDeparture(stop.scheduledDepartures[lineCode], minMinutesUntil = 0)
                results.add(
                    if (nextSched != null) {
                        StopArrival(
                            id = "${stop.id}_${lineCode}_sched",
                            lineCode = lineCode,
                            lineColorHex = "#1664B9",
                            destination = null,
                            direction = stop.directionHint,
                            etaMinutes = nextSched.minutesUntil,
                            scheduledTime = nextSched.timeText,
                            source = EtaSource.OFFICIAL_SCHEDULE,
                            etaStatus = EtaStatus.ESTIMATED,
                        )
                    } else {
                        StopArrival(
                            id = "${stop.id}_${lineCode}_unavail",
                            lineCode = lineCode,
                            lineColorHex = "#1664B9",
                            destination = null,
                            direction = stop.directionHint,
                            etaMinutes = null,
                            scheduledTime = null,
                            source = EtaSource.UNAVAILABLE,
                            etaStatus = EtaStatus.UNAVAILABLE,
                            directionStatusNote = UNRELIABLE_ETA_NOTE,
                        )
                    }
                )
            }
        }

        return when (sortMode) {
            ArrivalSortMode.BY_TIME -> results.sortedWith(
                compareBy<StopArrival> { it.etaMinutes == null }
                    .thenBy { it.etaMinutes ?: Int.MAX_VALUE }
                    .thenBy { it.lineCode }
            )
            ArrivalSortMode.BY_LINE -> results.sortedBy { it.lineCode }
        }
    }

    /**
     * Evaluates EVERY individual vehicle on [route] against [stop] and picks the FIRST fresh,
     * correctly-directed, approaching bus arriving at or after [minWalkMinutes].
     * Also exposes the next following bus (if any) without fabricating ETAs.
     */
    fun estimateCatchableArrivalForLine(
        stop: BusStop,
        route: BusRoute,
        vehicles: List<BusVehicle>,
        minWalkMinutes: Int,
        targetAlightingStop: BusStop? = null,
        desiredDirectionCoord: GeoCoord? = null,
    ): CatchableArrivalResult {
        val nowSec = nowEpochSecProvider()
        val stopCoord = GeoCoord(stop.lat, stop.lon)
        val onwardCoord = desiredDirectionCoord
            ?: targetAlightingStop?.takeIf { it.id != stop.id }?.let { GeoCoord(it.lat, it.lon) }
        val routeCodeNorm = route.code.trim().uppercase()
        val lineVehicles = vehicles.filter {
            it.trackerId.isNotBlank() &&
                BlInfoLiveBusService.isValidBanjaLukaCoordinate(it.lat, it.lon) &&
                (it.line.trim().uppercase() == routeCodeNorm || it.lineId.trim().uppercase() == routeCodeNorm)
        }
        val staleCount = lineVehicles.count { isVehicleStale(it, nowSec) }
        val freshVehicles = lineVehicles.filterNot { isVehicleStale(it, nowSec) }

        val hasParityAlt = computeHasParityAlt(route)
        val liveCandidates = if (route.hasGpsCoverage) {
            freshVehicles.mapNotNull { vehicle ->
                computeVehicleEtaToStop(
                    vehicle = vehicle,
                    route = route,
                    stopCoord = stopCoord,
                    stopId = stop.id,
                    nowSec = nowSec,
                    hasParityAlt = hasParityAlt,
                    desiredOnwardCoord = onwardCoord,
                )
            }.sortedWith(
                // 1. Correct direction (direct forward only here; turnaround evaluated separately)
                // 2. Progress along route toward stop (distanceMeters) when ETA is equal / close
                // 3. GPS reliability (LIVE_ETA before ESTIMATED)
                // 4. Estimated arrival time (etaMinutes)
                compareBy<StopArrival> { it.etaMinutes ?: Int.MAX_VALUE }
                    .thenBy { it.etaStatus != EtaStatus.LIVE_ETA }
                    .thenBy { it.distanceMeters ?: Double.MAX_VALUE }
                    .thenBy { it.trackerId.orEmpty() }
            )
        } else {
            emptyList()
        }

        val missedEarlier = liveCandidates
            .firstOrNull { (it.etaMinutes ?: Int.MAX_VALUE) < minWalkMinutes }
            ?.etaMinutes

        val catchableList = liveCandidates
            .filter { (it.etaMinutes ?: -1) >= minWalkMinutes }

        val catchableLive = catchableList.firstOrNull()
        val secondCatchable = catchableList.getOrNull(1)

        if (catchableLive != null) {
            val nextSched = findNextScheduledDeparture(stop.scheduledDepartures[route.code], minWalkMinutes)
            val clock = catchableLive.etaMinutes?.let { formatClockTimeFromNow(it) }
            return CatchableArrivalResult(
                catchable = catchableLive.copy(
                    scheduledTime = nextSched?.timeText,
                    nextAlternativeEtaMinutes = secondCatchable?.etaMinutes,
                    nextAlternativeTrackerId = secondCatchable?.trackerId,
                ),
                missedEarlierEtaMinutes = missedEarlier,
                arrivalClockTime = clock,
                allApproachingCandidates = liveCandidates,
                staleVehicleCount = staleCount,
            )
        }

        // Only if NO direct forward bus exists (and route has GPS coverage), check verified
        // turnaround alternatives along opposite direction ending at a real terminus stop.
        val turnaroundCandidates = if (liveCandidates.isEmpty() && route.hasGpsCoverage) {
            freshVehicles.mapNotNull { vehicle ->
                computeTurnaroundArrivalToStop(
                    vehicle = vehicle,
                    route = route,
                    stopCoord = stopCoord,
                    stopId = stop.id,
                    nowSec = nowSec,
                    hasParityAlt = hasParityAlt,
                    desiredOnwardCoord = onwardCoord,
                    targetAlightingStopId = targetAlightingStop?.id,
                )
            }.sortedWith(
                compareBy<StopArrival> { it.etaMinutes ?: Int.MAX_VALUE }
                    .thenBy { it.distanceMeters ?: Double.MAX_VALUE }
            )
        } else {
            emptyList()
        }

        val catchableTurnaround = turnaroundCandidates.firstOrNull { cand ->
            if (cand.etaMinutes != null) cand.etaMinutes >= minWalkMinutes
            else cand.plannedDepartureTime != null
        }
        if (catchableTurnaround != null) {
            val nextSched = findNextScheduledDeparture(stop.scheduledDepartures[route.code], minWalkMinutes)
            val clock = catchableTurnaround.etaMinutes?.let { formatClockTimeFromNow(it) }
                ?: catchableTurnaround.plannedDepartureTime
            return CatchableArrivalResult(
                catchable = catchableTurnaround.copy(
                    scheduledTime = catchableTurnaround.plannedDepartureTime ?: nextSched?.timeText,
                ),
                missedEarlierEtaMinutes = missedEarlier,
                arrivalClockTime = clock,
                allApproachingCandidates = turnaroundCandidates,
                staleVehicleCount = staleCount,
            )
        }

        // Check 2026 official schedule for next planned terminal departure in this direction
        val planned2026 = scheduleService?.findNextDepartureForDirection(
            appLineId = route.code,
            route = route,
            targetStop = stop,
            onwardCoord = onwardCoord,
            now = nowDateTimeProvider(),
        )
        if (planned2026 != null) {
            return CatchableArrivalResult(
                catchable = StopArrival(
                    id = "${stop.id}_${route.code}_sched2026_${planned2026.departure.departureId}",
                    lineCode = route.code,
                    lineColorHex = route.colorHex,
                    destination = planned2026.destinationTerminalName,
                    direction = planned2026.direction.directionName,
                    etaMinutes = null, // NEVER fabricate intermediate-stop arrival time from terminal departure!
                    scheduledTime = planned2026.formattedTime,
                    source = EtaSource.OFFICIAL_SCHEDULE,
                    etaStatus = EtaStatus.ESTIMATED,
                    arrivalStatus = StopArrivalStatus.PLANNED_DEPARTURE,
                    originTerminalName = planned2026.originTerminalName,
                    plannedDepartureTime = planned2026.formattedTime,
                    minutesUntilTerminalDeparture = planned2026.minutesUntilDeparture,
                    isPlannedDeparture = true,
                    scheduleServiceDayType = planned2026.serviceDayType,
                    scheduleRegime = planned2026.regime,
                    directionStatusNote = ScheduleService.formatScheduleStatusLabel(
                        time = planned2026.formattedTime,
                        terminalName = planned2026.originTerminalName,
                        isUpcoming = planned2026.isUpcoming,
                        isGpsConfirmed = false,
                    ),
                ),
                missedEarlierEtaMinutes = missedEarlier,
                arrivalClockTime = planned2026.formattedTime,
                allApproachingCandidates = liveCandidates,
                staleVehicleCount = staleCount,
            )
        }

        // Fallback to per-stop scheduledDepartures only if attached directly to stop
        val catchableSched = findNextScheduledDeparture(stop.scheduledDepartures[route.code], minWalkMinutes)
        if (catchableSched != null) {
            return CatchableArrivalResult(
                catchable = StopArrival(
                    id = "${stop.id}_${route.code}_sched",
                    lineCode = route.code,
                    lineColorHex = route.colorHex,
                    destination = route.name,
                    direction = stop.directionHint,
                    etaMinutes = catchableSched.minutesUntil,
                    scheduledTime = catchableSched.timeText,
                    source = EtaSource.OFFICIAL_SCHEDULE,
                    etaStatus = EtaStatus.ESTIMATED,
                    arrivalStatus = StopArrivalStatus.PLANNED_DEPARTURE,
                    isPlannedDeparture = true,
                ),
                missedEarlierEtaMinutes = missedEarlier,
                arrivalClockTime = catchableSched.timeText,
                allApproachingCandidates = liveCandidates,
                staleVehicleCount = staleCount,
            )
        }

        // Honestly unavailable when no fresh, correctly-directed live bus or official timetable exists
        return CatchableArrivalResult(
            catchable = StopArrival(
                id = "${stop.id}_${route.code}_unavail",
                lineCode = route.code,
                lineColorHex = route.colorHex,
                destination = route.name,
                direction = stop.directionHint,
                etaMinutes = null,
                scheduledTime = null,
                source = EtaSource.UNAVAILABLE,
                etaStatus = EtaStatus.UNAVAILABLE,
                isStale = staleCount > 0 && freshVehicles.isEmpty(),
                directionStatusNote = UNRELIABLE_ETA_NOTE,
            ),
            missedEarlierEtaMinutes = missedEarlier,
            arrivalClockTime = null,
            allApproachingCandidates = liveCandidates,
            staleVehicleCount = staleCount,
        )
    }

    /**
     * Builds grouped line arrivals for a physical [stop], strictly including ONLY lines that
     * genuinely serve [stop] via [BusStop.lines] AND matching [BusRoute.stops] (never because
     * route polyline geometry merely passes near the stop).
     *
     * Every concrete vehicle (`trackerId`) is listed separately with its own ETA, distance, GPS age,
     * and freshness status. Opposite-direction vehicles are excluded from approaching estimates.
     */
    fun buildStopLineGroups(
        stop: BusStop,
        routes: List<BusRoute>,
        vehicles: List<BusVehicle>,
        sortMode: ArrivalSortMode,
    ): List<StopLineGroup> {
        val nowSec = nowEpochSecProvider()
        val routeMap = routes.associateBy { it.code }
        val stopCoord = GeoCoord(stop.lat, stop.lon)

        val groups = stop.lines.distinct().mapNotNull { lineCode ->
            val route = routeMap[lineCode] ?: return@mapNotNull null
            // Verify real stop↔route association (not just geometric proximity)
            val isRealStopOnRoute = route.stops.any { it.id == stop.id && lineCode in it.lines }
            if (!isRealStopOnRoute) return@mapNotNull null

            val hasParityAlt = computeHasParityAlt(route)
            val lineVehicles = vehicles.filter { it.line == lineCode }
            val evaluatedBuses = mutableListOf<TrackedBusArrival>()
            var staleCount = 0

            lineVehicles.forEach { vehicle ->
                val ageSec = vehicleAgeSeconds(vehicle, nowSec)
                if (isVehicleStale(vehicle, nowSec)) {
                    staleCount += 1
                    evaluatedBuses.add(
                        TrackedBusArrival(
                            vehicle = vehicle,
                            lineCode = route.code,
                            lineColorHex = route.colorHex,
                            directionLabel = vehicle.directionLabel ?: stop.directionHint,
                            etaMinutes = null,
                            distanceMeters = null,
                            source = EtaSource.UNAVAILABLE,
                            etaStatus = EtaStatus.UNAVAILABLE,
                            dataAgeSec = ageSec,
                            isStale = true,
                            trackingStatus = LiveTrackingStatus.STALE_DATA,
                            isApproachingStop = false,
                            statusNote = "Zastarjeli GPS podaci",
                        )
                    )
                    return@forEach
                }

                if (!route.hasGpsCoverage) return@forEach

                val etaArrival = computeVehicleEtaToStop(
                    vehicle = vehicle,
                    route = route,
                    stopCoord = stopCoord,
                    stopId = stop.id,
                    nowSec = nowSec,
                    hasParityAlt = hasParityAlt,
                )
                if (etaArrival != null) {
                    val dist = etaArrival.distanceMeters
                    val etaMin = etaArrival.etaMinutes
                    val approaching = (dist != null && dist <= APPROACHING_STOP_METERS) ||
                        (etaMin != null && etaMin <= 1)
                    evaluatedBuses.add(
                        TrackedBusArrival(
                            vehicle = vehicle,
                            lineCode = route.code,
                            lineColorHex = route.colorHex,
                            directionLabel = etaArrival.direction ?: vehicle.directionLabel ?: stop.directionHint,
                            etaMinutes = etaMin,
                            distanceMeters = dist,
                            source = etaArrival.source,
                            etaStatus = etaArrival.etaStatus,
                            dataAgeSec = ageSec,
                            isStale = false,
                            trackingStatus = LiveTrackingStatus.LIVE,
                            isApproachingStop = approaching,
                            statusNote = etaArrival.directionStatusNote,
                            arrivalStatus = StopArrivalStatus.APPROACHING_STOP,
                        )
                    )
                }
            }

            // Offer verified turnaround options ONLY if no direct forward bus exists on this line
            if (evaluatedBuses.none { !it.isStale && it.etaMinutes != null } && route.hasGpsCoverage) {
                lineVehicles.filterNot { isVehicleStale(it, nowSec) }.forEach { vehicle ->
                    val turnaround = computeTurnaroundArrivalToStop(
                        vehicle = vehicle,
                        route = route,
                        stopCoord = stopCoord,
                        stopId = stop.id,
                        nowSec = nowSec,
                        hasParityAlt = hasParityAlt,
                    )
                    if (turnaround != null) {
                        evaluatedBuses.add(
                            TrackedBusArrival(
                                vehicle = vehicle,
                                lineCode = route.code,
                                lineColorHex = route.colorHex,
                                directionLabel = turnaround.direction ?: vehicle.directionLabel ?: stop.directionHint,
                                etaMinutes = turnaround.etaMinutes,
                                distanceMeters = turnaround.distanceMeters,
                                source = turnaround.source,
                                etaStatus = turnaround.etaStatus,
                                dataAgeSec = vehicleAgeSeconds(vehicle, nowSec),
                                isStale = false,
                                trackingStatus = LiveTrackingStatus.LIVE,
                                isApproachingStop = false,
                                statusNote = turnaround.directionStatusNote,
                                requiresTurnaround = true,
                                turnaroundStopName = turnaround.turnaroundStopName,
                                turnaroundEtaMinutes = turnaround.turnaroundEtaMinutes,
                                arrivalStatus = StopArrivalStatus.NEEDS_TURNAROUND,
                                originTerminalName = turnaround.originTerminalName,
                                plannedDepartureTime = turnaround.plannedDepartureTime,
                                minutesUntilTerminalDeparture = turnaround.minutesUntilTerminalDeparture,
                                isPlannedDeparture = turnaround.isPlannedDeparture,
                                scheduleServiceDayType = turnaround.scheduleServiceDayType,
                                scheduleRegime = turnaround.scheduleRegime,
                            )
                        )
                    }
                }
            }

            val sortedBuses = evaluatedBuses.sortedWith(
                compareBy<TrackedBusArrival> { it.isStale }
                    .thenBy { it.requiresTurnaround }
                    .thenBy { it.etaMinutes == null }
                    .thenBy { it.etaMinutes ?: Int.MAX_VALUE }
                    .thenBy { it.distanceMeters ?: Double.MAX_VALUE }
                    .thenBy { it.trackerId }
            )

            val hasApproachingLive = sortedBuses.any {
                !it.isStale && !it.requiresTurnaround && it.etaMinutes != null
            }
            val firstTurnaround = sortedBuses.firstOrNull { !it.isStale && it.requiresTurnaround }
            val nextSched = findNextScheduledDeparture(stop.scheduledDepartures[lineCode], minMinutesUntil = 0)
            val planned2026 = if (!hasApproachingLive && firstTurnaround == null) {
                scheduleService?.findNextDepartureForDirection(
                    appLineId = route.code,
                    route = route,
                    targetStop = stop,
                    now = nowDateTimeProvider(),
                )
            } else {
                null
            }
            val groupStatus = when {
                hasApproachingLive -> StopArrivalStatus.APPROACHING_STOP
                firstTurnaround != null -> StopArrivalStatus.NEEDS_TURNAROUND
                planned2026 != null || nextSched != null -> StopArrivalStatus.PLANNED_DEPARTURE
                else -> StopArrivalStatus.UNAVAILABLE
            }
            val groupOriginTerminal = firstTurnaround?.originTerminalName ?: planned2026?.originTerminalName
            val groupPlannedTime = firstTurnaround?.plannedDepartureTime ?: planned2026?.formattedTime
            val groupPlannedMinutes = firstTurnaround?.minutesUntilTerminalDeparture ?: planned2026?.minutesUntilDeparture
            val groupStatusNote = when (groupStatus) {
                StopArrivalStatus.APPROACHING_STOP -> null
                StopArrivalStatus.NEEDS_TURNAROUND -> firstTurnaround?.statusNote
                StopArrivalStatus.PLANNED_DEPARTURE -> planned2026?.let {
                    ScheduleService.formatScheduleStatusLabel(
                        time = it.formattedTime,
                        terminalName = it.originTerminalName,
                        isUpcoming = it.isUpcoming,
                        isGpsConfirmed = false,
                    )
                }
                StopArrivalStatus.PASSED_STOP -> "Autobus je već prošao ovu stanicu."
                StopArrivalStatus.UNAVAILABLE -> NO_CONFIRMED_DEPARTURE_NOTE
            }
            StopLineGroup(
                lineCode = route.code,
                lineName = route.name,
                lineColorHex = route.colorHex,
                directionLabel = sortedBuses.firstOrNull()?.directionLabel
                    ?: planned2026?.direction?.directionName
                    ?: stop.directionHint,
                scheduledTime = groupPlannedTime ?: nextSched?.timeText,
                buses = sortedBuses,
                staleVehicleCount = staleCount,
                hasActiveVehicles = sortedBuses.isNotEmpty(),
                arrivalStatus = groupStatus,
                originTerminalName = groupOriginTerminal,
                plannedDepartureTime = groupPlannedTime,
                minutesUntilTerminalDeparture = groupPlannedMinutes,
                statusNote = groupStatusNote,
            )
        }

        return when (sortMode) {
            ArrivalSortMode.BY_TIME -> groups.sortedWith(
                compareBy<StopLineGroup> { statusSortRank(it.arrivalStatus) }
                    .thenBy { it.bestEtaMinutes ?: Int.MAX_VALUE }
                    .thenBy { it.minutesUntilTerminalDeparture ?: Long.MAX_VALUE }
                    .thenBy { !it.hasActiveVehicles }
                    .thenBy { it.lineCode }
            )
            ArrivalSortMode.BY_LINE -> groups.sortedBy { it.lineCode }
        }
    }

    private fun statusSortRank(status: StopArrivalStatus): Int = when (status) {
        StopArrivalStatus.APPROACHING_STOP -> 0
        StopArrivalStatus.NEEDS_TURNAROUND -> 1
        StopArrivalStatus.PLANNED_DEPARTURE -> 2
        StopArrivalStatus.PASSED_STOP -> 3
        StopArrivalStatus.UNAVAILABLE -> 4
    }

    /**
     * Evaluates a single concrete vehicle ([trackerId]) strictly against [stop] without
     * ever substituting a different vehicle. Returns null if [trackerId] is missing from [vehicles].
     */
    fun evaluateSingleVehicleForStop(
        trackerId: String,
        lineCode: String,
        stop: BusStop,
        route: BusRoute?,
        vehicles: List<BusVehicle>,
        nowSec: Long = nowEpochSecProvider(),
    ): TrackedBusArrival? {
        val normLine = lineCode.trim().uppercase()
        val vehicle = vehicles.find {
            it.trackerId == trackerId &&
                (it.line.trim().uppercase() == normLine || it.lineId.trim().uppercase() == normLine)
        } ?: return null
        val ageSec = vehicleAgeSeconds(vehicle, nowSec)
        val colorHex = route?.colorHex ?: vehicle.colorHex

        if (isVehicleStale(vehicle, nowSec)) {
            return TrackedBusArrival(
                vehicle = vehicle,
                lineCode = lineCode,
                lineColorHex = colorHex,
                directionLabel = vehicle.directionLabel ?: stop.directionHint,
                etaMinutes = null,
                distanceMeters = null,
                source = EtaSource.UNAVAILABLE,
                etaStatus = EtaStatus.UNAVAILABLE,
                dataAgeSec = ageSec,
                isStale = true,
                trackingStatus = LiveTrackingStatus.STALE_DATA,
                isApproachingStop = false,
                statusNote = "Zastarjeli GPS podaci",
            )
        }

        if (route != null && route.hasGpsCoverage) {
            val stopCoord = GeoCoord(stop.lat, stop.lon)
            val hasParityAlt = computeHasParityAlt(route)
            val etaArrival = computeVehicleEtaToStop(
                vehicle = vehicle,
                route = route,
                stopCoord = stopCoord,
                stopId = stop.id,
                nowSec = nowSec,
                hasParityAlt = hasParityAlt,
            )
            if (etaArrival != null && !etaArrival.requiresTurnaround) {
                val dist = etaArrival.distanceMeters
                val etaMin = etaArrival.etaMinutes
                val approaching = !etaArrival.requiresTurnaround && (
                    (dist != null && dist <= APPROACHING_STOP_METERS) ||
                        (etaMin != null && etaMin <= 1)
                    )
                return TrackedBusArrival(
                    vehicle = vehicle,
                    lineCode = route.code,
                    lineColorHex = route.colorHex,
                    directionLabel = etaArrival.direction ?: vehicle.directionLabel ?: stop.directionHint,
                    etaMinutes = etaMin,
                    distanceMeters = dist,
                    source = etaArrival.source,
                    etaStatus = etaArrival.etaStatus,
                    dataAgeSec = ageSec,
                    isStale = false,
                    trackingStatus = LiveTrackingStatus.LIVE,
                    isApproachingStop = approaching,
                    statusNote = etaArrival.directionStatusNote,
                    requiresTurnaround = etaArrival.requiresTurnaround,
                    turnaroundStopName = etaArrival.turnaroundStopName,
                    turnaroundEtaMinutes = etaArrival.turnaroundEtaMinutes,
                    arrivalStatus = etaArrival.arrivalStatus,
                    originTerminalName = etaArrival.originTerminalName,
                    plannedDepartureTime = etaArrival.plannedDepartureTime,
                    minutesUntilTerminalDeparture = etaArrival.minutesUntilTerminalDeparture,
                    isPlannedDeparture = etaArrival.isPlannedDeparture,
                    scheduleServiceDayType = etaArrival.scheduleServiceDayType,
                    scheduleRegime = etaArrival.scheduleRegime,
                    etaConfidence = etaArrival.etaConfidence,
                    isLowConfidence = etaArrival.isLowConfidence,
                    hasPassedStop = false,
                )
            }

            // Strictly confirm whether this fresh vehicle has already passed the exact physical stop.
            // Checked BEFORE turnaround fallback so a bus that just passed our stop moving away
            // in the matching direction is accurately flagged PASSED_STOP instead of turnaround.
            val passedDist = detectVehiclePassedStopMeters(vehicle, route, stop, nowSec)
            if (passedDist != null) {
                val effectiveArrivedAtSec = if (vehicle.timestampSec > 0L) vehicle.timestampSec else nowSec
                calibrationTracker.recordActualArrival(
                    trackerId = vehicle.trackerId,
                    lineCode = route.code,
                    stopId = stop.id,
                    arrivedAtSec = effectiveArrivedAtSec,
                )
                return TrackedBusArrival(
                    vehicle = vehicle,
                    lineCode = route.code,
                    lineColorHex = route.colorHex,
                    directionLabel = vehicle.directionLabel ?: stop.directionHint,
                    etaMinutes = null,
                    distanceMeters = passedDist,
                    source = EtaSource.UNAVAILABLE,
                    etaStatus = EtaStatus.UNAVAILABLE,
                    dataAgeSec = ageSec,
                    isStale = false,
                    trackingStatus = LiveTrackingStatus.PASSED_STOP,
                    isApproachingStop = false,
                    statusNote = PASSED_STOP_STATUS_NOTE,
                    arrivalStatus = StopArrivalStatus.PASSED_STOP,
                    etaConfidence = EtaConfidence.NONE,
                    isLowConfidence = false,
                    hasPassedStop = true,
                )
            }

            val turnaroundArrival = computeTurnaroundArrivalToStop(
                vehicle = vehicle,
                route = route,
                stopCoord = stopCoord,
                stopId = stop.id,
                nowSec = nowSec,
                hasParityAlt = hasParityAlt,
            )
            if (turnaroundArrival != null) {
                return TrackedBusArrival(
                    vehicle = vehicle,
                    lineCode = route.code,
                    lineColorHex = route.colorHex,
                    directionLabel = turnaroundArrival.direction ?: vehicle.directionLabel ?: stop.directionHint,
                    etaMinutes = turnaroundArrival.etaMinutes,
                    distanceMeters = turnaroundArrival.distanceMeters,
                    source = turnaroundArrival.source,
                    etaStatus = turnaroundArrival.etaStatus,
                    dataAgeSec = ageSec,
                    isStale = false,
                    trackingStatus = LiveTrackingStatus.LIVE,
                    isApproachingStop = false,
                    statusNote = turnaroundArrival.directionStatusNote,
                    requiresTurnaround = true,
                    turnaroundStopName = turnaroundArrival.turnaroundStopName,
                    turnaroundEtaMinutes = turnaroundArrival.turnaroundEtaMinutes,
                    arrivalStatus = turnaroundArrival.arrivalStatus,
                    originTerminalName = turnaroundArrival.originTerminalName,
                    plannedDepartureTime = turnaroundArrival.plannedDepartureTime,
                    minutesUntilTerminalDeparture = turnaroundArrival.minutesUntilTerminalDeparture,
                    isPlannedDeparture = turnaroundArrival.isPlannedDeparture,
                    scheduleServiceDayType = turnaroundArrival.scheduleServiceDayType,
                    scheduleRegime = turnaroundArrival.scheduleRegime,
                    etaConfidence = EtaConfidence.MEDIUM,
                )
            }
        }

        // Fresh vehicle exists in feed, but ETA cannot be reliably derived (e.g. stationary, no bearing/speed, broken route gap)
        return TrackedBusArrival(
            vehicle = vehicle,
            lineCode = lineCode,
            lineColorHex = colorHex,
            directionLabel = vehicle.directionLabel ?: stop.directionHint,
            etaMinutes = null,
            distanceMeters = null,
            source = EtaSource.UNAVAILABLE,
            etaStatus = EtaStatus.UNAVAILABLE,
            dataAgeSec = ageSec,
            isStale = false,
            trackingStatus = LiveTrackingStatus.LIVE,
            isApproachingStop = false,
            statusNote = UNRELIABLE_ETA_NOTE,
            etaConfidence = EtaConfidence.NONE,
            isLowConfidence = true,
        )
    }

    /**
     * Strictly determines whether [vehicle] has already passed the exact physical [stop]
     * along a matching oriented route corridor & carriageway side.
     *
     * Returns positive meters past the stop if confirmed, or `null` if:
     * - vehicle is stale or off-corridor,
     * - vehicle is merely close/stopped at the stop (< [PASSED_STOP_CONFIRM_METERS]),
     * - vehicle serves the opposite-side twin stop, or
     * - insufficient heading/geometry evidence exists.
     */
    fun detectVehiclePassedStopMeters(
        vehicle: BusVehicle,
        route: BusRoute,
        stop: BusStop,
        nowSec: Long = nowEpochSecProvider(),
    ): Double? {
        if (!route.hasGpsCoverage || route.ways.isEmpty()) return null
        if (isVehicleStale(vehicle, nowSec)) return null
        val stopCoord = GeoCoord(stop.lat, stop.lon)
        val vehicleCoord = GeoCoord(vehicle.lat, vehicle.lon)
        val motionHeading = deriveMotion(vehicle, route)?.headingDegrees
            ?: vehicle.bearing?.takeIf { it.isFinite() }
            ?: return null

        val directDist = GeoMath.distanceMeters(vehicleCoord, stopCoord)
        // Never mark a bus as passed simply because it is right at or approaching the stop.
        if (directDist < PASSED_STOP_CONFIRM_METERS) return null

        var bestPassedMeters: Double? = null
        var sawForwardReachable = false

        val historyPoints = historyByTracker[vehicle.trackerId]?.let { deque ->
            synchronized(deque) { deque.toList() }
        }.orEmpty()

        for (segment in route.ways) {
            val forwardPts = segment.points
            if (forwardPts.size < 2) continue
            val fwdVehProj = GeoMath.projectOntoPolyline(forwardPts, vehicleCoord)
            if (fwdVehProj.crossTrackMeters > MAX_CORRIDOR_SNAP_METERS) continue
            val fwdStopProj = GeoMath.projectOntoPolyline(forwardPts, stopCoord)
            if (fwdStopProj.crossTrackMeters > MAX_CORRIDOR_SNAP_METERS) continue

            for (dir in 0..1) {
                val totalLen = fwdVehProj.totalLengthMeters
                val vehDistAlong = if (dir == 0) fwdVehProj.distanceAlongMeters else totalLen - fwdVehProj.distanceAlongMeters
                val stopDistAlong = if (dir == 0) fwdStopProj.distanceAlongMeters else totalLen - fwdStopProj.distanceAlongMeters
                val pts = if (dir == 0) forwardPts else forwardPts.asReversed()

                val lookAhead = (vehDistAlong + 45.0).coerceAtMost(totalLen)
                val lookBack = (vehDistAlong - 45.0).coerceAtLeast(0.0)
                val segHeading = if (lookAhead - vehDistAlong >= 5.0) {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(pts, vehDistAlong).coord,
                        GeoMath.sampleAtDistance(pts, lookAhead).coord,
                    )
                } else {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(pts, lookBack).coord,
                        GeoMath.sampleAtDistance(pts, vehDistAlong).coord,
                    )
                }
                if (GeoMath.angleDifferenceDegrees(motionHeading, segHeading) > MAX_HEADING_DELTA_DEGREES) {
                    continue
                }

                // Do NOT mark passed if this oriented pass serves the opposite-side twin stop!
                val localStopAhead = (stopDistAlong + 35.0).coerceAtMost(totalLen)
                val localStopBack = (stopDistAlong - 35.0).coerceAtLeast(0.0)
                val localHeadingAtStop = if (localStopAhead - stopDistAlong >= 5.0) {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(pts, stopDistAlong).coord,
                        GeoMath.sampleAtDistance(pts, localStopAhead).coord,
                    )
                } else if (stopDistAlong - localStopBack >= 5.0) {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(pts, localStopBack).coord,
                        GeoMath.sampleAtDistance(pts, stopDistAlong).coord,
                    )
                } else {
                    motionHeading
                }
                if (isOppositeCarriagewayForStop(localHeadingAtStop, stopCoord, stop.id, route)) {
                    continue
                }

                val remaining = stopDistAlong - vehDistAlong
                if (remaining >= -25.0) {
                    sawForwardReachable = true
                    continue
                }

                val pastMeters = vehDistAlong - stopDistAlong
                // Extra history check: if we have prior history, verify vehicle wasn't jumping from nowhere
                val hadHistoryBeforeOrAtStop = historyPoints.any { hp ->
                    val hpProj = GeoMath.projectOntoPolyline(pts, GeoCoord(hp.lat, hp.lon))
                    hpProj.crossTrackMeters <= MAX_CORRIDOR_SNAP_METERS &&
                        hpProj.distanceAlongMeters <= stopDistAlong + 20.0
                }
                // Confirm passage when either:
                // (a) history confirms the vehicle progressed past the stop (>= 30m), OR
                // (b) vehicle is cleanly past stop along exact matching oriented corridor (>= 45m)
                if ((hadHistoryBeforeOrAtStop && pastMeters >= 30.0) || pastMeters >= PASSED_STOP_CONFIRM_METERS) {
                    if (bestPassedMeters == null || pastMeters < bestPassedMeters) {
                        bestPassedMeters = pastMeters
                    }
                }
            }
        }

        if (sawForwardReachable) return null
        if (bestPassedMeters == null) return null

        // Verify via chained route search that no connected loop reaches the stop ahead
        if (route.ways.size > 1) {
            val chainedAhead = findChainedForwardDistance(
                ways = route.ways,
                vehicleCoord = vehicleCoord,
                motionHeading = motionHeading,
                stopCoord = stopCoord,
                trustDirHint = !computeHasParityAlt(route),
                route = route,
                stopId = stop.id,
            )
            if (chainedAhead != null) return null
        }

        return bestPassedMeters
    }

    /**
     * Resolves recovery options after a tracked bus has passed [stop]:
     * 1. Checks if another fresh LIVE bus (excluding [passedTrackerId]) is approaching the same
     *    physical [stop] in the matching direction (kept as a separate candidate).
     * 2. Queries the official 2026 schedule for the next planned terminal departure (never mixed
     *    with or presented as a LIVE ETA).
     */
    fun findNextDepartureRecovery(
        lineCode: String,
        route: BusRoute?,
        stop: BusStop,
        passedTrackerId: String?,
        vehicles: List<BusVehicle>,
        nowSec: Long = nowEpochSecProvider(),
        desiredOnwardCoord: GeoCoord? = null,
    ): NextDepartureRecovery {
        val normLine = lineCode.trim().uppercase()
        val liveCandidate = if (route != null && route.hasGpsCoverage) {
            vehicles
                .filter { v ->
                    v.trackerId.isNotBlank() &&
                        v.trackerId != passedTrackerId &&
                        (v.line.trim().uppercase() == normLine || v.lineId.trim().uppercase() == normLine) &&
                        !isVehicleStale(v, nowSec)
                }
                .mapNotNull { v ->
                    val arr = evaluateSingleVehicleForStop(
                        trackerId = v.trackerId,
                        lineCode = route.code,
                        route = route,
                        stop = stop,
                        vehicles = vehicles,
                        nowSec = nowSec,
                    )
                    if (arr != null &&
                        arr.trackingStatus == LiveTrackingStatus.LIVE &&
                        !arr.hasPassedStop &&
                        !arr.requiresTurnaround &&
                        arr.source == EtaSource.LIVE_GPS_ESTIMATE &&
                        arr.etaMinutes != null
                    ) arr else null
                }
                .minByOrNull { it.etaMinutes ?: Int.MAX_VALUE }
        } else null

        val scheduleLookup = scheduleService?.findNextDepartureForDirection(
            appLineId = normLine,
            route = route,
            targetStop = stop,
            onwardCoord = desiredOnwardCoord,
            now = nowDateTimeProvider(),
        )

        val note = when {
            scheduleLookup != null ->
                "Polazi u ${scheduleLookup.formattedTime} iz ${scheduleLookup.originTerminalName} (planirano – red vožnje 2026)."
            liveCandidate != null ->
                "Nema narednog planiranog polaska u redu vožnje 2026, ali je pronađeno drugo LIVE vozilo."
            else ->
                "Trenutno nema dostupnog narednog polaska u redu vožnje 2026 za ovu liniju i smjer."
        }

        return NextDepartureRecovery(
            lineCode = normLine,
            stopId = stop.id,
            stopName = stop.name,
            plannedDepartureTime = scheduleLookup?.formattedTime,
            originTerminalName = scheduleLookup?.originTerminalName,
            destinationTerminalName = scheduleLookup?.destinationTerminalName,
            minutesUntilDeparture = scheduleLookup?.minutesUntilDeparture,
            isSameDay = scheduleLookup?.isSameDay ?: true,
            liveCandidate = liveCandidate,
            note = note,
        )
    }

    private fun computeHasParityAlt(route: BusRoute): Boolean {
        if (route.ways.size < 4) return false
        val h0 = route.ways[0].directionHint?.trim()
        val h1 = route.ways[1].directionHint?.trim()
        return h0 != h1 && route.ways.indices.all { i ->
            route.ways[i].directionHint?.trim() == if (i % 2 == 0) h0 else h1
        }
    }

    private fun computeVehicleEtaToStop(
        vehicle: BusVehicle,
        route: BusRoute,
        stopCoord: GeoCoord,
        stopId: String,
        nowSec: Long,
        hasParityAlt: Boolean = computeHasParityAlt(route),
        desiredOnwardCoord: GeoCoord? = null,
    ): StopArrival? {
        val motion = deriveMotion(vehicle, route) ?: return null
        if (motion.speedMps < MIN_VALID_SPEED_MPS || motion.speedMps > MAX_VALID_SPEED_MPS) return null

        val vehicleCoord = GeoCoord(vehicle.lat, vehicle.lon)
        var bestDist = Double.MAX_VALUE
        var bestDirectionLabel: String? = null
        var corridorBearingResolved = false
        var cachedCorridorBearing: Float? = null

        // 1. Direct same-segment match (check BOTH forward and reversed digitizing orientation!)
        // When [desiredOnwardCoord] is known, strictly reject any orientation where the user's
        // intended alighting stop/destination lies BEHIND the boarding stop.
        for (segment in route.ways) {
            val forwardPts = segment.points
            if (forwardPts.size < 2) continue

            // Project vehicle and stop ONCE on forwardPts; reversed direction mirrors distanceAlongMeters
            val fwdVehProj = GeoMath.projectOntoPolyline(forwardPts, vehicleCoord)
            if (fwdVehProj.crossTrackMeters > MAX_CORRIDOR_SNAP_METERS) continue
            val fwdStopProj = GeoMath.projectOntoPolyline(forwardPts, stopCoord)
            if (fwdStopProj.crossTrackMeters > MAX_CORRIDOR_SNAP_METERS) continue

            var fwdTargetProjResolved = false
            var fwdTargetProj: GeoMath.PolylineProjection? = null

            for (dir in 0..1) {
                val totalLen = fwdVehProj.totalLengthMeters
                val vehDistAlong = if (dir == 0) fwdVehProj.distanceAlongMeters else totalLen - fwdVehProj.distanceAlongMeters
                val stopDistAlong = if (dir == 0) fwdStopProj.distanceAlongMeters else totalLen - fwdStopProj.distanceAlongMeters

                val remainingDist = stopDistAlong - vehDistAlong
                if (remainingDist < -25.0) continue

                val pts = if (dir == 0) forwardPts else forwardPts.asReversed()

                if (desiredOnwardCoord != null) {
                    if (!fwdTargetProjResolved) {
                        fwdTargetProj = GeoMath.projectOntoPolyline(forwardPts, desiredOnwardCoord)
                        fwdTargetProjResolved = true
                    }
                    val targetCrossTrack = fwdTargetProj!!.crossTrackMeters
                    if (targetCrossTrack > MAX_CORRIDOR_SNAP_METERS) {
                        // Target is on a different segment (e.g. separated by T-junction / roundabout).
                        // Verify via shared corridor graph that travel along this oriented way departs toward target.
                        if (!corridorBearingResolved) {
                            cachedCorridorBearing = StopDirectionResolver.corridorDepartureBearingDeg(
                                route = route,
                                fromCoord = stopCoord,
                                toCoord = desiredOnwardCoord,
                            )
                            corridorBearingResolved = true
                        }
                        val corridorBearing = cachedCorridorBearing ?: continue
                        val stopAheadDist = (stopDistAlong + 35.0).coerceAtMost(totalLen)
                        val stopBackDist = (stopDistAlong - 35.0).coerceAtLeast(0.0)
                        val wayDirAtStop = if (stopAheadDist - stopDistAlong >= 5.0) {
                            GeoMath.bearingDegrees(
                                GeoMath.sampleAtDistance(pts, stopDistAlong).coord,
                                GeoMath.sampleAtDistance(pts, stopAheadDist).coord,
                            )
                        } else {
                            GeoMath.bearingDegrees(
                                GeoMath.sampleAtDistance(pts, stopBackDist).coord,
                                GeoMath.sampleAtDistance(pts, stopDistAlong).coord,
                            )
                        }
                        if (GeoMath.angleDifferenceDegrees(wayDirAtStop, corridorBearing) > MAX_HEADING_DELTA_DEGREES) {
                            // Opposite direction relative to passenger's intended corridor trip!
                            continue
                        }
                    } else {
                        val targetDistAlong = if (dir == 0) {
                            fwdTargetProj.distanceAlongMeters
                        } else {
                            totalLen - fwdTargetProj.distanceAlongMeters
                        }
                        if (targetDistAlong <= stopDistAlong + 15.0) {
                            // Opposite direction relative to passenger's intended trip (target is behind boarding stop).
                            continue
                        }
                    }
                }

                val lookAheadDist = (vehDistAlong + 45.0).coerceAtMost(totalLen)
                val lookBackDist = (vehDistAlong - 45.0).coerceAtLeast(0.0)
                val segHeading = if (lookAheadDist - vehDistAlong >= 5.0) {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(pts, vehDistAlong).coord,
                        GeoMath.sampleAtDistance(pts, lookAheadDist).coord,
                    )
                } else {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(pts, lookBackDist).coord,
                        GeoMath.sampleAtDistance(pts, vehDistAlong).coord,
                    )
                }
                val headingDelta = GeoMath.angleDifferenceDegrees(motion.headingDegrees, segHeading)
                // Strictly reject buses traveling the OPPOSITE direction even when close to the stop!
                if (headingDelta > MAX_HEADING_DELTA_DEGREES) {
                    continue
                }

                // Strictly reject buses serving the opposite-side twin stop (right-hand traffic check)!
                val localStopAhead = (stopDistAlong + 35.0).coerceAtMost(totalLen)
                val localStopBack = (stopDistAlong - 35.0).coerceAtLeast(0.0)
                val localHeadingAtStop = if (localStopAhead - stopDistAlong >= 5.0) {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(pts, stopDistAlong).coord,
                        GeoMath.sampleAtDistance(pts, localStopAhead).coord,
                    )
                } else if (stopDistAlong - localStopBack >= 5.0) {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(pts, localStopBack).coord,
                        GeoMath.sampleAtDistance(pts, stopDistAlong).coord,
                    )
                } else {
                    motion.headingDegrees
                }
                if (isOppositeCarriagewayForStop(localHeadingAtStop, stopCoord, stopId, route)) {
                    continue
                }

                val clampedDist = remainingDist.coerceAtLeast(0.0)
                if (clampedDist < bestDist) {
                    bestDist = clampedDist
                    bestDirectionLabel = if (!hasParityAlt) segment.directionHint else null
                }
            }
        }

        // 2. If not on the same single fragment, search forward across connected OSM segments
        //    (allowing either digitizing orientation of each way segment, strictly <= 35 m gap).
        if (bestDist == Double.MAX_VALUE && route.ways.size > 1) {
            val chained = findChainedForwardDistance(
                ways = route.ways,
                vehicleCoord = vehicleCoord,
                motionHeading = motion.headingDegrees,
                stopCoord = stopCoord,
                trustDirHint = !hasParityAlt,
                desiredOnwardCoord = desiredOnwardCoord,
                route = route,
                stopId = stopId,
            )
            if (chained != null) {
                bestDist = chained.first
                bestDirectionLabel = chained.second
            }
        }

        if (bestDist == Double.MAX_VALUE) return null

        val ageSec = vehicleAgeSeconds(vehicle, nowSec) ?: 0L
        // Cautiously project remaining distance forward for fresh GPS feed cadence latency
        // (capped at MAX_AGE_EXTRAPOLATION_SEC so stale or noisy feeds are never extrapolated).
        val effectiveAgeSec = ageSec.toDouble().coerceIn(0.0, MAX_AGE_EXTRAPOLATION_SEC)
        val ageAdjustedDist = (bestDist - motion.speedMps * effectiveAgeSec).coerceAtLeast(0.0)

        val sampleTimestampSec = if (vehicle.timestampSec > 0L) vehicle.timestampSec else nowSec
        // Confirm verified arrival for online calibration when vehicle reaches stop vicinity
        if (bestDist <= ARRIVAL_CONFIRM_METERS) {
            calibrationTracker.recordActualArrival(
                trackerId = vehicle.trackerId,
                lineCode = route.code,
                stopId = stopId,
                arrivedAtSec = sampleTimestampSec,
            )
        }

        val rawEtaSec = ageAdjustedDist / motion.speedMps
        val calibrationFactor = calibrationTracker.getCalibrationFactor(route.code, stopId)
        val calibratedEtaSec = rawEtaSec * calibrationFactor
        val etaMinutes = (calibratedEtaSec / 60.0).roundToInt().coerceAtLeast(0)
        if (etaMinutes > MAX_RELIABLE_ETA_MIN) return null

        val isHighAge = ageSec > HIGH_AGE_LOW_CONFIDENCE_SEC
        val confidence = when {
            motion.isFallbackSpeed -> EtaConfidence.LOW
            motion.isHighVariance && motion.sampleCount < 3 -> EtaConfidence.LOW
            isHighAge -> EtaConfidence.LOW
            motion.fromHistory && motion.sampleCount >= 2 && !motion.isHighVariance && ageSec <= 60L -> EtaConfidence.HIGH
            motion.fromHistory || (vehicle.speedKmh != null && vehicle.bearing != null) -> EtaConfidence.MEDIUM
            else -> EtaConfidence.LOW
        }
        val isLowConfidence = confidence == EtaConfidence.LOW
        val status = when (confidence) {
            EtaConfidence.HIGH -> EtaStatus.LIVE_ETA
            EtaConfidence.MEDIUM -> if (motion.fromHistory || (vehicle.speedKmh != null && vehicle.bearing != null)) EtaStatus.LIVE_ETA else EtaStatus.ESTIMATED
            EtaConfidence.LOW, EtaConfidence.NONE -> EtaStatus.ESTIMATED
        }

        // Record reliable uncalibrated approach predictions for online calibration
        // so actual/predicted ratio converges instead of oscillating against itself.
        calibrationTracker.recordPrediction(
            trackerId = vehicle.trackerId,
            lineCode = route.code,
            stopId = stopId,
            predictedSeconds = rawEtaSec,
            distanceMeters = ageAdjustedDist,
            recordedAtSec = sampleTimestampSec,
            isReliable = !isLowConfidence && !motion.isFallbackSpeed,
        )

        return StopArrival(
            id = "${stopId}_${vehicle.line}_${vehicle.trackerId}",
            lineCode = vehicle.line,
            lineColorHex = vehicle.colorHex,
            destination = bestDirectionLabel ?: vehicle.directionLabel ?: route.name,
            direction = bestDirectionLabel ?: vehicle.directionLabel,
            etaMinutes = etaMinutes,
            scheduledTime = null,
            source = EtaSource.LIVE_GPS_ESTIMATE,
            trackerId = vehicle.trackerId,
            distanceMeters = ageAdjustedDist,
            etaStatus = status,
            isStale = false,
            dataAgeSec = ageSec,
            etaConfidence = confidence,
            isLowConfidence = isLowConfidence,
            isApproximate = true,
            hasPassedStop = false,
        )
    }

    /**
     * Forward search across connected OSM way fragments in either digitizing orientation,
     * validating heading continuity at start and bridging only small intersection gaps (<= 35 m).
     */
    private fun findChainedForwardDistance(
        ways: List<RouteWaySegment>,
        vehicleCoord: GeoCoord,
        motionHeading: Float,
        stopCoord: GeoCoord,
        trustDirHint: Boolean,
        desiredOnwardCoord: GeoCoord? = null,
        route: BusRoute? = null,
        stopId: String? = null,
    ): Pair<Double, String?>? {
        data class NodeState(
            val oIdx: Int,
            val distMeters: Double,
            val hops: Int,
            val dirHint: String?,
            val passedBoarding: Boolean = false,
            val distToBoarding: Double = 0.0,
        )

        val chainCacheData = getOrBuildRouteChainCache(ways)
        val oriented = chainCacheData.oriented
        val adjacency = chainCacheData.adjacency
        if (oriented.isEmpty()) return null

        val stopHits = HashMap<Int, GeoMath.PolylineProjection>()
        val targetHits = HashMap<Int, GeoMath.PolylineProjection>()
        for (i in 0 until oriented.size step 2) {
            val ow = oriented[i]
            val revOw = oriented[i + 1]
            val fwdStop = GeoMath.projectOntoPolyline(ow.pts, stopCoord)
            if (fwdStop.crossTrackMeters <= MAX_CORRIDOR_SNAP_METERS) {
                stopHits[i] = fwdStop
                stopHits[i + 1] = GeoMath.PolylineProjection(
                    distanceAlongMeters = fwdStop.totalLengthMeters - fwdStop.distanceAlongMeters,
                    totalLengthMeters = fwdStop.totalLengthMeters,
                    crossTrackMeters = fwdStop.crossTrackMeters,
                )
            }
            if (desiredOnwardCoord != null) {
                val fwdTarget = GeoMath.projectOntoPolyline(ow.pts, desiredOnwardCoord)
                if (fwdTarget.crossTrackMeters <= MAX_CORRIDOR_SNAP_METERS) {
                    targetHits[i] = fwdTarget
                    targetHits[i + 1] = GeoMath.PolylineProjection(
                        distanceAlongMeters = fwdTarget.totalLengthMeters - fwdTarget.distanceAlongMeters,
                        totalLengthMeters = fwdTarget.totalLengthMeters,
                        crossTrackMeters = fwdTarget.crossTrackMeters,
                    )
                }
            }
            // Keep revOw referenced cleanly without altering indices
            @Suppress("UNUSED_EXPRESSION") revOw
        }
        if (stopHits.isEmpty()) return null
        if (desiredOnwardCoord != null && targetHits.isEmpty()) return null

        val startQueue = PriorityQueue<NodeState>(compareBy { it.distMeters })
        val bestVisited = HashMap<Int, Double>()

        for (i in 0 until oriented.size step 2) {
            val fwdOw = oriented[i]
            val fwdProj = GeoMath.projectOntoPolyline(fwdOw.pts, vehicleCoord)
            if (fwdProj.crossTrackMeters > MAX_CORRIDOR_SNAP_METERS) continue
            for (dir in 0..1) {
                val oIdx = i + dir
                val ow = oriented[oIdx]
                val distAlong = if (dir == 0) fwdProj.distanceAlongMeters else fwdProj.totalLengthMeters - fwdProj.distanceAlongMeters
                val totalLen = fwdProj.totalLengthMeters
                val lookAheadDist = (distAlong + 45.0).coerceAtMost(totalLen)
                val segHeading = if (lookAheadDist - distAlong >= 5.0) {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(ow.pts, distAlong).coord,
                        GeoMath.sampleAtDistance(ow.pts, lookAheadDist).coord,
                    )
                } else {
                    GeoMath.bearingDegrees(ow.pts[ow.pts.lastIndex - 1], ow.pts.last())
                }
                val headingDelta = GeoMath.angleDifferenceDegrees(motionHeading, segHeading)
                if (headingDelta <= MAX_HEADING_DELTA_DEGREES) {
                    val stopProjOnStart = stopHits[oIdx]
                    val targetProjOnStart = if (desiredOnwardCoord != null) targetHits[oIdx] else null
                    // If both boarding stop and target appear on the starting segment with target behind stop,
                    // this oriented way moves opposite to the passenger's trip.
                    if (desiredOnwardCoord != null &&
                        stopProjOnStart != null &&
                        targetProjOnStart != null &&
                        targetProjOnStart.distanceAlongMeters <= stopProjOnStart.distanceAlongMeters + 15.0
                    ) {
                        continue
                    }
                    val passedOnStart = stopProjOnStart != null &&
                        stopProjOnStart.distanceAlongMeters >= distAlong - 25.0
                    val distToBoard = if (passedOnStart) {
                        (stopProjOnStart.distanceAlongMeters - distAlong).coerceAtLeast(0.0)
                    } else {
                        0.0
                    }
                    val remainingToEnd = (totalLen - distAlong).coerceAtLeast(0.0)
                    val visitKey = if (passedOnStart) (oIdx shl 1) or 1 else (oIdx shl 1)
                    val dirHint = if (trustDirHint) ow.rawDirHint else null
                    startQueue.add(NodeState(oIdx, remainingToEnd, 0, dirHint, passedOnStart, distToBoard))
                    bestVisited[visitKey] = remainingToEnd
                }
            }
        }

        var bestResult: Pair<Double, String?>? = null
        var pops = 0
        while (startQueue.isNotEmpty() && pops < MAX_CHAIN_POP_COUNT) {
            val cur = startQueue.poll() ?: break
            pops++
            val visitKey = if (cur.passedBoarding) (cur.oIdx shl 1) or 1 else (cur.oIdx shl 1)
            val knownBest = bestVisited[visitKey]
            if (knownBest != null && cur.distMeters > knownBest + 0.01) continue
            val currentBest = bestResult
            if (currentBest != null && (if (cur.passedBoarding) cur.distToBoarding else cur.distMeters) >= currentBest.first) continue
            if (cur.hops >= MAX_CHAIN_HOPS) continue

            for (edge in adjacency[cur.oIdx]) {
                val nextOIdx = edge.nextOIdx
                val gap = edge.gap
                val nextOw = oriented[nextOIdx]
                val hint = (if (trustDirHint) nextOw.rawDirHint else null) ?: cur.dirHint

                if (desiredOnwardCoord == null) {
                    val stopProj = stopHits[nextOIdx]
                    if (stopProj != null) {
                        val total = cur.distMeters + gap + stopProj.distanceAlongMeters
                        val latestBest = bestResult
                        if (latestBest == null || total < latestBest.first) {
                            bestResult = total to hint
                        }
                    }
                    val nextEndDist = cur.distMeters + gap + nextOw.len
                    val nextKey = nextOIdx shl 1
                    val prevBest = bestVisited[nextKey]
                    if (prevBest == null || nextEndDist < prevBest) {
                        bestVisited[nextKey] = nextEndDist
                        startQueue.add(NodeState(nextOIdx, nextEndDist, cur.hops + 1, hint))
                    }
                } else {
                    val stopProj = stopHits[nextOIdx]
                    val targetProj = targetHits[nextOIdx]
                    if (cur.passedBoarding) {
                        // Already passed boarding stop — look for onward target strictly ahead
                        if (targetProj != null) {
                            if (bestResult == null || cur.distToBoarding < bestResult!!.first) {
                                bestResult = cur.distToBoarding to hint
                            }
                        }
                        val nextEndDist = cur.distMeters + gap + nextOw.len
                        val nextKey = (nextOIdx shl 1) or 1
                        val prevBest = bestVisited[nextKey]
                        if (prevBest == null || nextEndDist < prevBest) {
                            bestVisited[nextKey] = nextEndDist
                            startQueue.add(NodeState(nextOIdx, nextEndDist, cur.hops + 1, hint, true, cur.distToBoarding))
                        }
                    } else if (stopProj != null) {
                        // Check right-hand-traffic side at the boarding stop before accepting
                        if (route != null && stopId != null) {
                            val sDist = stopProj.distanceAlongMeters
                            val sAhead = (sDist + 35.0).coerceAtMost(nextOw.len)
                            val sBack = (sDist - 35.0).coerceAtLeast(0.0)
                            val sHeading = if (sAhead - sDist >= 5.0) {
                                GeoMath.bearingDegrees(
                                    GeoMath.sampleAtDistance(nextOw.pts, sDist).coord,
                                    GeoMath.sampleAtDistance(nextOw.pts, sAhead).coord,
                                )
                            } else if (sDist - sBack >= 5.0) {
                                GeoMath.bearingDegrees(
                                    GeoMath.sampleAtDistance(nextOw.pts, sBack).coord,
                                    GeoMath.sampleAtDistance(nextOw.pts, sDist).coord,
                                )
                            } else {
                                nextOw.startBearing
                            }
                            if (isOppositeCarriagewayForStop(sHeading, stopCoord, stopId, route)) {
                                continue
                            }
                        }
                        val boardDist = cur.distMeters + gap + stopProj.distanceAlongMeters
                        if (targetProj != null && targetProj.distanceAlongMeters > stopProj.distanceAlongMeters + 15.0) {
                            if (bestResult == null || boardDist < bestResult!!.first) {
                                bestResult = boardDist to hint
                            }
                        } else {
                            // Continue forward from boarding segment to confirm onward target is ahead
                            val nextEndDist = cur.distMeters + gap + nextOw.len
                            val nextKey = (nextOIdx shl 1) or 1
                            val prevBest = bestVisited[nextKey]
                            if (prevBest == null || nextEndDist < prevBest) {
                                bestVisited[nextKey] = nextEndDist
                                startQueue.add(NodeState(nextOIdx, nextEndDist, cur.hops + 1, hint, true, boardDist))
                            }
                        }
                    } else {
                        val nextEndDist = cur.distMeters + gap + nextOw.len
                        val nextKey = nextOIdx shl 1
                        val prevBest = bestVisited[nextKey]
                        if (prevBest == null || nextEndDist < prevBest) {
                            bestVisited[nextKey] = nextEndDist
                            startQueue.add(NodeState(nextOIdx, nextEndDist, cur.hops + 1, hint, false, 0.0))
                        }
                    }
                }
            }
        }

        return bestResult
    }

    /**
     * Right-hand-traffic carriageway side check for Banja Luka physical stops.
     *
     * If the same line serves a sibling physical stop close across the street (tight twin pairs
     * like `Centar - Pošta` at 14 m, or staggered pairs like `Internacional` at 126 m), and that
     * sibling lies decisively on the RIGHT (curb/boarding) side of [approachHeadingDegrees] while
     * [stopId] lies on the LEFT, this pass serves the opposite-side stop and must be rejected.
     */
    internal fun isOppositeCarriagewayForStop(
        approachHeadingDegrees: Float,
        stopCoord: GeoCoord,
        stopId: String,
        route: BusRoute,
    ): Boolean {
        val thisStop = route.stops.firstOrNull { it.id == stopId } ?: return false
        val thisNameNorm = thisStop.name.trim().lowercase(Locale.ROOT)
        val lineCode = route.code
        val rad = Math.toRadians(approachHeadingDegrees.toDouble())
        val tx = sin(rad) // East component of travel direction
        val ty = cos(rad) // North component of travel direction
        // 90° clockwise from travel vector = RIGHT-hand curb side in right-hand traffic
        val rx = ty
        val ry = -tx
        val cosLat = cos(Math.toRadians(stopCoord.lat))

        for (other in route.stops) {
            if (other.id == stopId) continue
            if (lineCode !in other.lines) continue
            val isSameName = other.name.trim().lowercase(Locale.ROOT) == thisNameNorm
            val maxDist = if (isSameName) TWIN_SAME_NAME_MAX_METERS else TWIN_DIFF_NAME_MAX_METERS
            val dx = (other.lon - stopCoord.lon) * 111_320.0 * cosLat
            val dy = (other.lat - stopCoord.lat) * 111_320.0
            val dist = kotlin.math.sqrt(dx * dx + dy * dy)
            if (dist < TWIN_MIN_DISTANCE_METERS || dist > maxDist) continue

            val along = dx * tx + dy * ty
            if (abs(along) > TWIN_MAX_ALONG_METERS) continue
            val rightOffset = dx * rx + dy * ry
            val minRatio = if (isSameName) TWIN_SAME_NAME_MIN_LATERAL_RATIO else TWIN_DIFF_NAME_MIN_LATERAL_RATIO
            if (rightOffset >= TWIN_MIN_RIGHT_LATERAL_METERS && rightOffset >= abs(along) * minRatio) {
                return true
            }
        }
        return false
    }

    /**
     * Evaluates whether an opposite-direction vehicle can reach a REAL physical terminus stop
     * along its current heading and then return along verified route geometry (<= 35 m gaps)
     * back to [stopCoord] (and onward to [desiredOnwardCoord] when specified).
     *
     * Never invents dwell time at the terminus, never fabricates a turnaround without a matching
     * physical stop (<= 120 m) and connected return geometry, and always marks `requiresTurnaround = true`
     * with `EtaStatus.ESTIMATED`.
     */
    private fun computeTurnaroundArrivalToStop(
        vehicle: BusVehicle,
        route: BusRoute,
        stopCoord: GeoCoord,
        stopId: String,
        nowSec: Long,
        hasParityAlt: Boolean,
        desiredOnwardCoord: GeoCoord? = null,
        targetAlightingStopId: String? = null,
    ): StopArrival? {
        if (!route.hasGpsCoverage || route.stops.isEmpty() || route.ways.isEmpty()) return null
        val motion = deriveMotion(vehicle, route) ?: return null
        if (motion.speedMps < MIN_VALID_SPEED_MPS || motion.speedMps > MAX_VALID_SPEED_MPS) return null

        data class TermNode(val oIdx: Int, val distMeters: Double, val hops: Int)

        val chainCacheData = getOrBuildRouteChainCache(route.ways)
        val oriented = chainCacheData.oriented
        val adjacency = chainCacheData.adjacency
        if (oriented.isEmpty()) return null

        val vehicleCoord = GeoCoord(vehicle.lat, vehicle.lon)
        val queue = PriorityQueue<TermNode>(compareBy { it.distMeters })
        val bestVisited = HashMap<Int, Double>()

        for (i in 0 until oriented.size step 2) {
            val fwdOw = oriented[i]
            val fwdProj = GeoMath.projectOntoPolyline(fwdOw.pts, vehicleCoord)
            if (fwdProj.crossTrackMeters > MAX_CORRIDOR_SNAP_METERS) continue
            for (dir in 0..1) {
                val oIdx = i + dir
                val ow = oriented[oIdx]
                val distAlong = if (dir == 0) fwdProj.distanceAlongMeters else fwdProj.totalLengthMeters - fwdProj.distanceAlongMeters
                val totalLen = fwdProj.totalLengthMeters
                val lookAhead = (distAlong + 45.0).coerceAtMost(totalLen)
                val segHeading = if (lookAhead - distAlong >= 5.0) {
                    GeoMath.bearingDegrees(
                        GeoMath.sampleAtDistance(ow.pts, distAlong).coord,
                        GeoMath.sampleAtDistance(ow.pts, lookAhead).coord,
                    )
                } else {
                    GeoMath.bearingDegrees(ow.pts[ow.pts.lastIndex - 1], ow.pts.last())
                }
                if (GeoMath.angleDifferenceDegrees(motion.headingDegrees, segHeading) <= MAX_HEADING_DELTA_DEGREES) {
                    val rem = (totalLen - distAlong).coerceAtLeast(0.0)
                    queue.add(TermNode(oIdx, rem, 0))
                    bestVisited[oIdx] = rem
                }
            }
        }
        if (queue.isEmpty()) return null

        // Precompute which oriented ways hit the target stop (project once per segment, mirror for reversed)
        val stopHits = HashMap<Int, GeoMath.PolylineProjection>()
        for (i in 0 until oriented.size step 2) {
            val fwdStop = GeoMath.projectOntoPolyline(oriented[i].pts, stopCoord)
            if (fwdStop.crossTrackMeters <= MAX_CORRIDOR_SNAP_METERS) {
                stopHits[i] = fwdStop
                stopHits[i + 1] = GeoMath.PolylineProjection(
                    distanceAlongMeters = fwdStop.totalLengthMeters - fwdStop.distanceAlongMeters,
                    totalLengthMeters = fwdStop.totalLengthMeters,
                    crossTrackMeters = fwdStop.crossTrackMeters,
                )
            }
        }
        if (stopHits.isEmpty()) return null

        // Walk forward along the vehicle's current heading to find genuine route dead-ends/termini
        var bestTotalDist = Double.MAX_VALUE
        var bestOutboundDist = Double.MAX_VALUE
        var bestTerminusStop: BusStop? = null
        var bestReturnHint: String? = null
        var pops = 0

        while (queue.isNotEmpty() && pops < MAX_CHAIN_POP_COUNT) {
            val cur = queue.poll() ?: break
            pops++
            val knownBest = bestVisited[cur.oIdx]
            if (knownBest != null && cur.distMeters > knownBest + 0.01) continue
            if (cur.distMeters >= bestTotalDist) continue

            val curOw = oriented[cur.oIdx]
            val curEnd = curOw.pts.last()

            var hasContinuation = false
            if (cur.hops < MAX_CHAIN_HOPS) {
                val edges = adjacency[cur.oIdx]
                if (edges.isNotEmpty()) {
                    hasContinuation = true
                    for (edge in edges) {
                        val nextOw = oriented[edge.nextOIdx]
                        val nextDist = cur.distMeters + edge.gap + nextOw.len
                        val prev = bestVisited[edge.nextOIdx]
                        if (prev == null || nextDist < prev) {
                            bestVisited[edge.nextOIdx] = nextDist
                            queue.add(TermNode(edge.nextOIdx, nextDist, cur.hops + 1))
                        }
                    }
                }
            }

            if (!hasContinuation) {
                // Verify that this forward dead-end matches a REAL physical stop on this route
                val terminusStop = route.stops.minByOrNull { stop ->
                    GeoMath.distanceMeters(curEnd, GeoCoord(stop.lat, stop.lon))
                } ?: continue
                val distToStop = GeoMath.distanceMeters(curEnd, GeoCoord(terminusStop.lat, terminusStop.lon))
                if (distToStop > TURNAROUND_STOP_MATCH_METERS) continue
                // Never treat the user's own target stop as a turnaround ahead of them
                if (terminusStop.id == stopId || terminusStop.id == targetAlightingStopId) continue

                val incomingHeading = GeoMath.bearingDegrees(
                    curOw.pts[curOw.pts.lastIndex - 1],
                    curOw.pts.last(),
                )
                val returnHeading = (incomingHeading + 180f) % 360f
                val returnMatch = findChainedForwardDistance(
                    ways = route.ways,
                    vehicleCoord = curEnd,
                    motionHeading = returnHeading,
                    stopCoord = stopCoord,
                    trustDirHint = !hasParityAlt,
                    desiredOnwardCoord = desiredOnwardCoord,
                ) ?: run {
                    // Check direct same-segment return on the reversed orientation of curOw
                    val revPts = curOw.pts.asReversed()
                    val startProj = GeoMath.projectOntoPolyline(revPts, curEnd)
                    val endProj = stopHits[cur.oIdx xor 1]
                    val onwardOk = if (desiredOnwardCoord != null && endProj != null) {
                        val tProj = GeoMath.projectOntoPolyline(revPts, desiredOnwardCoord)
                        tProj.crossTrackMeters <= MAX_CORRIDOR_SNAP_METERS &&
                            tProj.distanceAlongMeters > endProj.distanceAlongMeters + 15.0
                    } else {
                        true
                    }
                    if (endProj != null &&
                        onwardOk &&
                        startProj.crossTrackMeters <= MAX_CORRIDOR_SNAP_METERS &&
                        endProj.distanceAlongMeters >= startProj.distanceAlongMeters - 25.0
                    ) {
                        val dirHint = if (!hasParityAlt) curOw.rawDirHint else null
                        (endProj.distanceAlongMeters - startProj.distanceAlongMeters).coerceAtLeast(0.0) to dirHint
                    } else {
                        null
                    }
                } ?: continue

                val total = cur.distMeters + returnMatch.first
                if (total < bestTotalDist) {
                    bestTotalDist = total
                    bestOutboundDist = cur.distMeters
                    bestTerminusStop = terminusStop
                    bestReturnHint = returnMatch.second
                }
            }
        }

        val terminus = bestTerminusStop ?: return null
        val totalEtaMin = (bestTotalDist / motion.speedMps / 60.0).roundToInt().coerceAtLeast(0)
        if (totalEtaMin > MAX_TURNAROUND_ETA_MIN) return null
        val outboundEtaMin = (bestOutboundDist / motion.speedMps / 60.0).roundToInt().coerceAtLeast(0)

        val targetStopObj = route.stops.firstOrNull { it.id == stopId }
        val scheduleLookup = scheduleService?.let { svc ->
            svc.findNextDepartureFromTerminus(
                appLineId = route.code,
                terminusName = terminus.name,
                route = route,
                targetStop = targetStopObj,
                onwardCoord = desiredOnwardCoord,
                now = nowDateTimeProvider(),
            ) ?: svc.findNextDepartureForDirection(
                appLineId = route.code,
                route = route,
                targetStop = targetStopObj,
                onwardCoord = desiredOnwardCoord,
                now = nowDateTimeProvider(),
                preferTerminusName = terminus.name,
            )
        }
        val honestTurnaroundNote = "Autobus prvo treba da se okrene i krene iz ${terminus.name}. " +
            "Vrijeme dolaska na ovu stanicu trenutno nije moguće pouzdano procijeniti."

        return StopArrival(
            id = "${stopId}_${vehicle.line}_${vehicle.trackerId}_turn",
            lineCode = vehicle.line,
            lineColorHex = vehicle.colorHex,
            destination = scheduleLookup?.destinationTerminalName ?: bestReturnHint ?: route.name,
            direction = scheduleLookup?.direction?.directionName ?: bestReturnHint ?: vehicle.directionLabel,
            // When 2026 scheduleService is active, NEVER display a fake LIVE arrival ETA for a bus
            // that still has to turn around at a terminus. Keep outbound turnaroundEtaMinutes only internally.
            etaMinutes = if (scheduleService != null) null else totalEtaMin,
            scheduledTime = scheduleLookup?.formattedTime,
            source = EtaSource.LIVE_GPS_ESTIMATE,
            trackerId = vehicle.trackerId,
            distanceMeters = bestTotalDist,
            etaStatus = EtaStatus.ESTIMATED,
            isStale = false,
            dataAgeSec = vehicleAgeSeconds(vehicle, nowSec),
            requiresTurnaround = true,
            turnaroundStopName = terminus.name,
            turnaroundEtaMinutes = outboundEtaMin,
            directionStatusNote = honestTurnaroundNote,
            arrivalStatus = StopArrivalStatus.NEEDS_TURNAROUND,
            originTerminalName = scheduleLookup?.originTerminalName ?: terminus.name,
            plannedDepartureTime = scheduleLookup?.formattedTime,
            minutesUntilTerminalDeparture = scheduleLookup?.minutesUntilDeparture,
            isPlannedDeparture = scheduleLookup != null,
            scheduleServiceDayType = scheduleLookup?.serviceDayType,
            scheduleRegime = scheduleLookup?.regime,
        )
    }

    private data class SmoothedMotion(
        val speedMps: Double,
        val headingDegrees: Float,
        val fromHistory: Boolean,
        val isFallbackSpeed: Boolean = false,
        val sampleCount: Int = 0,
        val isHighVariance: Boolean = false,
    )

    private fun deriveMotion(vehicle: BusVehicle, route: BusRoute? = null): SmoothedMotion? {
        val history = historyByTracker[vehicle.trackerId]
        if (history != null) {
            val snapshot = synchronized(history) {
                if (history.size >= 2) history.toList() else null
            }
            if (snapshot != null) {
                val multi = deriveSmoothedMotion(snapshot, route)
                if (multi != null) return multi
            }
        }
        val speedKmh = vehicle.speedKmh
        val bearing = vehicle.bearing
        if (speedKmh != null && speedKmh > 4 && bearing != null && bearing.isFinite()) {
            return SmoothedMotion(
                speedMps = speedKmh / 3.6,
                headingDegrees = bearing,
                fromHistory = false,
                sampleCount = 1,
            )
        }
        // Conservative urban-speed fallback ONLY when fresh, bearing is valid, no reported speed,
        // and no confirmed history exists (if stationary history exists, multi != null returned above).
        if (!isVehicleStale(vehicle) && speedKmh == null && bearing != null && bearing.isFinite()) {
            return SmoothedMotion(
                speedMps = DEFAULT_URBAN_BUS_SPEED_MPS,
                headingDegrees = bearing,
                fromHistory = false,
                isFallbackSpeed = true,
                sampleCount = 0,
            )
        }
        return null
    }

    /**
     * Computes stabilized velocity and heading from consecutive GPS samples:
     * 1. Measures progress along actual OSM route geometry when both points snap onto the same
     *    corridor segment (falls back to geodesic distance only when off-corridor or across segments).
     * 2. Rejects GPS jumps above [MAX_VALID_SPEED_MPS] and sudden outlier spikes using median/MAD.
     * 3. When recent samples show active motion (>= [MIN_VALID_SPEED_MPS]), excludes older stationary
     *    samples (terminal dwell / red light) so they do not artificially drag down speed and inflate ETA.
     * 4. Computes a recency-weighted average over surviving valid samples.
     */
    private fun deriveSmoothedMotion(
        points: List<VehicleHistoryPoint>,
        route: BusRoute? = null,
    ): SmoothedMotion? {
        data class SpeedSample(
            val speedMps: Double,
            val timestampMs: Long,
            val isMoving: Boolean,
        )

        val rawSamples = ArrayList<SpeedSample>()
        var latestHeading: Float? = null

        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            val dtSec = (curr.timestampMs - prev.timestampMs) / 1000.0
            if (dtSec < MIN_SAMPLE_DT_SEC || dtSec > MAX_SAMPLE_DT_SEC) continue
            val prevCoord = GeoCoord(prev.lat, prev.lon)
            val currCoord = GeoCoord(curr.lat, curr.lon)
            val routeDist = computeRouteStepDistanceMeters(prevCoord, currCoord, route)
            val distM = routeDist ?: GeoMath.distanceMeters(prevCoord, currCoord)
            val speed = distM / dtSec
            if (speed.isFinite() && speed in 0.0..MAX_VALID_SPEED_MPS) {
                rawSamples.add(
                    SpeedSample(
                        speedMps = speed,
                        timestampMs = curr.timestampMs,
                        isMoving = speed >= MIN_VALID_SPEED_MPS,
                    )
                )
                if (distM > 5.0) {
                    latestHeading = GeoMath.bearingDegrees(prevCoord, currCoord)
                } else if (curr.bearing != null && curr.bearing.isFinite()) {
                    latestHeading = curr.bearing
                }
            }
        }

        if (rawSamples.isEmpty()) return null

        // If the vehicle is actively moving in its most recent sample(s), exclude older stationary
        // samples (e.g. terminal dwell / red light) so ETA is not inflated (7 min instead of 2 min).
        val recentMoving = rawSamples.takeLast(2).any { it.isMoving }
        val relevant = if (recentMoving) {
            rawSamples.filter { it.isMoving }
        } else {
            rawSamples
        }
        if (relevant.isEmpty()) return null

        // Outlier rejection via median + MAD / jump multiplier (rejects single bad GPS jumps < 100 km/h)
        val sortedSpeeds = relevant.map { it.speedMps }.sorted()
        val medianSpeed = if (sortedSpeeds.size % 2 == 1) {
            sortedSpeeds[sortedSpeeds.size / 2]
        } else {
            (sortedSpeeds[sortedSpeeds.size / 2 - 1] + sortedSpeeds[sortedSpeeds.size / 2]) * 0.5
        }
        val filtered = if (relevant.size >= 3 && medianSpeed >= MIN_VALID_SPEED_MPS) {
            val deviations = sortedSpeeds.map { abs(it - medianSpeed) }.sorted()
            val mad = deviations[deviations.size / 2]
            val band = maxOf(mad * 3.5, medianSpeed * 0.65)
            val kept = relevant.filter {
                abs(it.speedMps - medianSpeed) <= band &&
                    it.speedMps <= medianSpeed * OUTLIER_JUMP_MULTIPLIER
            }
            if (kept.isNotEmpty()) kept else relevant
        } else {
            relevant
        }

        // Recency-weighted mean (newest samples contribute most)
        var weightSum = 0.0
        var weightedSpeedSum = 0.0
        filtered.forEachIndexed { idx, s ->
            val w = 1.0 + idx * 0.5
            weightSum += w
            weightedSpeedSum += s.speedMps * w
        }
        val smoothedSpeed = weightedSpeedSum / weightSum

        val isHighVariance = if (filtered.size >= 2 && smoothedSpeed >= MIN_VALID_SPEED_MPS) {
            val spread = (filtered.maxOf { it.speedMps } - filtered.minOf { it.speedMps }) / smoothedSpeed
            spread > 0.95
        } else {
            false
        }

        val heading = latestHeading ?: points.last().bearing ?: return null
        return SmoothedMotion(
            speedMps = smoothedSpeed,
            headingDegrees = heading,
            fromHistory = true,
            sampleCount = filtered.size,
            isHighVariance = isHighVariance,
        )
    }

    /**
     * Measures driven distance between two consecutive GPS samples along the matching OSM route way
     * segment whenever both points snap reliably to the corridor. Returns `null` if off-corridor or
     * spanning disjoint segments (caller falls back to geodesic distance).
     */
    private fun computeRouteStepDistanceMeters(
        from: GeoCoord,
        to: GeoCoord,
        route: BusRoute?,
    ): Double? {
        if (route == null || route.ways.isEmpty()) return null
        val straight = GeoMath.distanceMeters(from, to)
        if (straight < 1.0) return 0.0
        var bestArcDist: Double? = null
        var bestCrossTrackSum = Double.MAX_VALUE
        for (way in route.ways) {
            val pts = way.points
            if (pts.size < 2) continue
            val p1 = GeoMath.projectOntoPolyline(pts, from)
            if (p1.crossTrackMeters > 60.0) continue
            val p2 = GeoMath.projectOntoPolyline(pts, to)
            if (p2.crossTrackMeters > 60.0) continue
            val arcDist = abs(p2.distanceAlongMeters - p1.distanceAlongMeters)
            // Sanity bound: curved road distance shouldn't exceed 3.5x straight-line step
            if (arcDist >= straight * 0.85 && arcDist <= straight * 3.5) {
                val crossSum = p1.crossTrackMeters + p2.crossTrackMeters
                if (crossSum < bestCrossTrackSum) {
                    bestCrossTrackSum = crossSum
                    bestArcDist = arcDist
                }
            }
        }
        return bestArcDist
    }

    private data class ScheduleMatch(val timeText: String, val minutesUntil: Int)

    private fun findNextScheduledDeparture(times: List<String>?, minMinutesUntil: Int): ScheduleMatch? {
        if (times.isNullOrEmpty()) return null
        val now = Calendar.getInstance()
        val nowMinutes = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)

        return times.mapNotNull { timeStr ->
            val parts = timeStr.trim().split(":")
            if (parts.size != 2) return@mapNotNull null
            val h = parts[0].toIntOrNull() ?: return@mapNotNull null
            val m = parts[1].toIntOrNull() ?: return@mapNotNull null
            val depMinutes = h * 60 + m
            val diff = when {
                depMinutes >= nowMinutes -> depMinutes - nowMinutes
                else -> (depMinutes + 24 * 60) - nowMinutes
            }
            if (diff in minMinutesUntil..MAX_SCHEDULE_WINDOW_MIN) ScheduleMatch(timeStr, diff) else null
        }.minByOrNull { it.minutesUntil }
    }

    private fun formatClockTimeFromNow(minutesFromNow: Int): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.MINUTE, minutesFromNow.coerceAtLeast(0))
        return String.format(Locale.getDefault(), "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }
}
