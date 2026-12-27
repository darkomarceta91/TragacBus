package com.example.service

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.DataReliability
import com.example.data.model.EdgeConfidence
import com.example.data.model.GeoCoord
import com.example.data.model.RouteDataQuality
import com.example.data.model.RouteWaySegment
import java.util.PriorityQueue
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Builds a physical transit graph from Banja Luka bus routes and stops.
 *
 * Key engineering invariants:
 * 1. NEVER assumes JSON array order of `stops` is driving order.
 * 2. NEVER trusts parity-alternating `directionHint` values (`i % 2`) from raw OSM exports.
 * 3. NEVER blindly bridges large gaps (e.g. 120 m) across unconnected streets. Uses strict
 *    geometric continuity (<= 28 m endpoint-to-endpoint or perpendicular T-junction projection).
 *    Disconnected fragments stay separated and are reported honestly as [DataReliability.AMBIGUOUS].
 * 4. Preserves original raw segment geometry untouched.
 * 5. Never deduplicates stops by name; always uses stable stop ID (or coordinate+line fallback).
 * 6. Tracks explicit [DataReliability] per edge and per route ([RouteDataQuality]).
 */
class TransitGraphService {

    data class TransitEdge(
        val fromStopId: String,
        val toStopId: String,
        val routeCode: String,
        val routeName: String,
        val colorHex: String,
        val distanceMeters: Double,
        val estimatedRideMinutes: Int,
        val polyline: List<GeoCoord>,
        val edgeConfidence: EdgeConfidence,
        val directionLabel: String?,
        val isRouteDataIncomplete: Boolean,
        val reliability: DataReliability = DataReliability.INFERRED,
    )

    data class TransitGraph(
        val routesByCode: Map<String, BusRoute>,
        val stopsById: Map<String, BusStop>,
        val outgoingEdges: Map<String, List<TransitEdge>>,
        val incomingEdges: Map<String, List<TransitEdge>> = emptyMap(),
        val edgesByRoute: Map<String, List<TransitEdge>>,
        val routeQuality: Map<String, RouteDataQuality>,
        val allStops: List<BusStop>,
    ) {
        fun getQuality(routeCode: String): RouteDataQuality? = routeQuality[routeCode]
        fun getOutgoing(stopId: String): List<TransitEdge> = outgoingEdges[stopId].orEmpty()
        fun getIncoming(stopId: String): List<TransitEdge> = incomingEdges[stopId].orEmpty()
        fun hasIncomingOnLine(stopId: String, lineCode: String): Boolean =
            incomingEdges[stopId]?.any { it.routeCode == lineCode } == true
        fun hasOutgoingOnLine(stopId: String, lineCode: String): Boolean =
            outgoingEdges[stopId]?.any { it.routeCode == lineCode } == true
    }

    private val cacheLock = Any()
    @Volatile
    private var cachedSignature: Long = 0L
    @Volatile
    private var cachedGraph: TransitGraph? = null

    fun buildOrGetGraph(routes: List<BusRoute>): TransitGraph {
        val signature = computeSignature(routes)
        val existing = cachedGraph
        if (existing != null && signature == cachedSignature) {
            return existing
        }
        synchronized(cacheLock) {
            val rechecked = cachedGraph
            if (rechecked != null && signature == cachedSignature) {
                return rechecked
            }
            val built = buildGraph(routes)
            cachedSignature = signature
            cachedGraph = built
            return built
        }
    }

    fun buildGraph(routes: List<BusRoute>): TransitGraph {
        val routesByCode = routes.associateBy { it.code }
        val stopsById = LinkedHashMap<String, BusStop>()
        val outgoing = HashMap<String, MutableList<TransitEdge>>()
        val incoming = HashMap<String, MutableList<TransitEdge>>()
        val byRoute = HashMap<String, MutableList<TransitEdge>>()
        val qualityMap = HashMap<String, RouteDataQuality>()

        routes.forEach { route ->
            route.stops.forEach { stop ->
                val stableId = stableStopIdentity(stop, route.code)
                if (stableId !in stopsById) {
                    stopsById[stableId] = stop
                }
            }
            val result = buildRouteSubgraph(route)
            byRoute[route.code] = result.edges.toMutableList()
            qualityMap[route.code] = result.quality
            result.edges.forEach { edge ->
                outgoing.getOrPut(edge.fromStopId) { ArrayList() }.add(edge)
                incoming.getOrPut(edge.toStopId) { ArrayList() }.add(edge)
            }
        }

        return TransitGraph(
            routesByCode = routesByCode,
            stopsById = stopsById,
            outgoingEdges = outgoing,
            incomingEdges = incoming,
            edgesByRoute = byRoute,
            routeQuality = qualityMap,
            allStops = stopsById.values.toList(),
        )
    }

    private data class RouteSubgraphResult(
        val edges: List<TransitEdge>,
        val quality: RouteDataQuality,
    )

    private data class CorridorNode(val id: Int, val coord: GeoCoord)
    private data class CorridorEdge(
        val to: Int,
        val distanceMeters: Double,
        val rawSegmentId: String,
        val isGapBridge: Boolean,
    )

    private data class StopAnchor(
        val stop: BusStop,
        val stableId: String,
        val nodeId: Int,
        val snapMeters: Double,
        val rawSegmentId: String,
        val wayIndex: Int,
    )

    private data class ProjectionHit(
        val wayIndex: Int,
        val segStartVertexIdx: Int,
        val fractionT: Double,
        val projectedCoord: GeoCoord,
        val distanceMeters: Double,
    )

    private fun buildRouteSubgraph(route: BusRoute): RouteSubgraphResult {
        val validWays = route.ways.filter { it.points.size >= 2 }
        if (route.stops.isEmpty() || validWays.isEmpty()) {
            return RouteSubgraphResult(
                edges = emptyList(),
                quality = RouteDataQuality(
                    routeCode = route.code,
                    totalStops = route.stops.size,
                    mappedStops = 0,
                    verifiedDirectedEdges = 0,
                    chainedEdges = 0,
                    isDirectionReliable = false,
                    isOrderComplete = false,
                    warnings = listOf("Nedostaje geometrija trase ili lista stanica za liniju ${route.code}."),
                    reliability = DataReliability.INVALID,
                    connectedComponents = 0,
                    unmappedStopIds = route.stops.map { stableStopIdentity(it, route.code) },
                    unreliableSegments = validWays.map { it.segmentId },
                    largestGapMeters = 0.0,
                ),
            )
        }

        // Detect unreliable directionHint patterns (strict parity alternation OR single/missing direction)
        val hasParityAlternation = isParityAlternating(validWays)
        val uniqueDirHints = validWays.mapNotNull { it.directionHint?.trim()?.takeIf { s -> s.isNotEmpty() } }.toSet()
        val isDirectionReliable = !hasParityAlternation && uniqueDirHints.size >= 2

        val warnings = mutableListOf<String>()
        val unreliableSegments = LinkedHashSet<String>()
        if (hasParityAlternation) {
            warnings.add("Oznake smjera u OSM podacima se naizmjenično smjenjuju; smjer nije pouzdan i ne koristi se po indeksu.")
            unreliableSegments.addAll(validWays.map { it.segmentId })
        } else if (uniqueDirHints.size < 2) {
            warnings.add("Nedostaje potvrđen suprotan smjer u OSM podacima za liniju ${route.code}.")
            if (uniqueDirHints.isEmpty()) {
                unreliableSegments.addAll(validWays.map { it.segmentId })
            }
        }
        val hasSchedules = route.stops.any { it.scheduledDepartures[route.code]?.isNotEmpty() == true }
        if (!hasSchedules) {
            warnings.add("Zvanični red vožnje nije dostupan za liniju ${route.code}.")
        }

        // Step 1: Build an undirected street-corridor graph preserving raw way vertices.
        val nodes = ArrayList<CorridorNode>()
        val adj = ArrayList<MutableList<CorridorEdge>>()
        val segmentNodes = ArrayList<MutableList<Int>>()

        fun addNode(coord: GeoCoord): Int {
            val id = nodes.size
            nodes.add(CorridorNode(id, coord))
            adj.add(ArrayList())
            return id
        }

        fun addUndirectedEdge(a: Int, b: Int, dist: Double, segId: String, isGap: Boolean) {
            if (a == b) return
            if (adj[a].any { it.to == b && !it.isGapBridge && !isGap }) return
            adj[a].add(CorridorEdge(b, dist, segId, isGap))
            adj[b].add(CorridorEdge(a, dist, segId, isGap))
        }

        validWays.forEach { seg ->
            val ids = ArrayList<Int>(seg.points.size)
            for (pt in seg.points) {
                ids.add(addNode(pt))
            }
            segmentNodes.add(ids)
            for (i in 0 until ids.size - 1) {
                val d = GeoMath.distanceMeters(nodes[ids[i]].coord, nodes[ids[i + 1]].coord)
                if (d >= 0.2) {
                    addUndirectedEdge(ids[i], ids[i + 1], d, seg.segmentId, isGap = false)
                }
            }
        }

        // Helper: find best perpendicular projection of `coord` onto a given way segment
        fun projectOntoWay(wayIdx: Int, coord: GeoCoord): ProjectionHit {
            val pts = validWays[wayIdx].points
            val refCos = cos(Math.toRadians(coord.lat))
            val mLat = 111320.0
            val mLon = 111320.0 * refCos
            var bestDist = Double.MAX_VALUE
            var bestSeg = 0
            var bestT = 0.0
            var bestCoord = pts.first()

            for (i in 0 until pts.size - 1) {
                val a = pts[i]
                val b = pts[i + 1]
                val ax = (a.lon - coord.lon) * mLon
                val ay = (a.lat - coord.lat) * mLat
                val bx = (b.lon - coord.lon) * mLon
                val by = (b.lat - coord.lat) * mLat
                val dx = bx - ax
                val dy = by - ay
                val lenSq = dx * dx + dy * dy
                val t = if (lenSq > 0.0001) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
                val px = ax + t * dx
                val py = ay + t * dy
                val d = sqrt(px * px + py * py)
                if (d < bestDist) {
                    bestDist = d
                    bestSeg = i
                    bestT = t
                    bestCoord = GeoCoord(
                        lat = a.lat + (b.lat - a.lat) * t,
                        lon = a.lon + (b.lon - a.lon) * t,
                    )
                }
            }
            return ProjectionHit(wayIdx, bestSeg, bestT, bestCoord, bestDist)
        }

        // Helper: attach an extra projected node into the corridor at `hit`, connecting it to segment vertices
        fun attachProjectedNode(hit: ProjectionHit, segId: String): Int {
            val ids = segmentNodes[hit.wayIndex]
            val startNode = ids[hit.segStartVertexIdx]
            val endNode = ids[hit.segStartVertexIdx + 1]
            if (hit.fractionT <= 0.02) return startNode
            if (hit.fractionT >= 0.98) return endNode

            // Reuse existing node if practically identical (< 2 m)
            val dStart = GeoMath.distanceMeters(nodes[startNode].coord, hit.projectedCoord)
            if (dStart < 2.0) return startNode
            val dEnd = GeoMath.distanceMeters(nodes[endNode].coord, hit.projectedCoord)
            if (dEnd < 2.0) return endNode

            val newNode = addNode(hit.projectedCoord)
            addUndirectedEdge(newNode, startNode, dStart, segId, isGap = false)
            addUndirectedEdge(newNode, endNode, dEnd, segId, isGap = false)
            return newNode
        }

        // Step 2: Connect ways strictly at real geometric intersections / split points (<= 28 m).
        // We check BOTH endpoint-to-endpoint AND endpoint-to-segment perpendicular projection.
        // We DO NOT bridge gaps > 28 m across unconnected streets!
        val wayAdj = Array(validWays.size) { HashSet<Int>() }
        var largestUsedJoinGapM = 0.0

        for (i in validWays.indices) {
            val epStart = segmentNodes[i].first()
            val epEnd = segmentNodes[i].last()
            val endpoints = listOf(epStart, epEnd)
            for (ep in endpoints) {
                val epCoord = nodes[ep].coord
                for (j in validWays.indices) {
                    if (i == j) continue
                    val hit = projectOntoWay(j, epCoord)
                    if (hit.distanceMeters <= MAX_STRICT_JOIN_M) {
                        val targetNode = attachProjectedNode(hit, validWays[j].segmentId)
                        if (adj[ep].none { it.to == targetNode }) {
                            addUndirectedEdge(
                                a = ep,
                                b = targetNode,
                                dist = hit.distanceMeters,
                                segId = "join_${validWays[i].segmentId}_${validWays[j].segmentId}",
                                isGap = hit.distanceMeters > STRICT_DIRECT_JOIN_M,
                            )
                            wayAdj[i].add(j)
                            wayAdj[j].add(i)
                            if (hit.distanceMeters > largestUsedJoinGapM) {
                                largestUsedJoinGapM = hit.distanceMeters
                            }
                        }
                    }
                }
            }
        }

        // Compute connected components over raw ways (honestly exposes broken/disconnected geometries!)
        val wayComponent = IntArray(validWays.size) { -1 }
        var componentCount = 0
        for (i in validWays.indices) {
            if (wayComponent[i] != -1) continue
            val q = ArrayDeque<Int>()
            q.addLast(i)
            wayComponent[i] = componentCount
            while (q.isNotEmpty()) {
                val u = q.removeFirst()
                for (v in wayAdj[u]) {
                    if (wayComponent[v] == -1) {
                        wayComponent[v] = componentCount
                        q.addLast(v)
                    }
                }
            }
            componentCount++
        }

        // Measure minimum gap between disconnected components when > 1 exists
        var largestGapMeters = largestUsedJoinGapM
        if (componentCount > 1) {
            var minInterCompGap = Double.MAX_VALUE
            for (i in validWays.indices) {
                val endpointsI = listOf(validWays[i].points.first(), validWays[i].points.last())
                for (j in validWays.indices) {
                    if (wayComponent[i] == wayComponent[j]) continue
                    for (pt in endpointsI) {
                        val d = projectOntoWay(j, pt).distanceMeters
                        if (d < minInterCompGap) minInterCompGap = d
                    }
                }
            }
            if (minInterCompGap < Double.MAX_VALUE) {
                largestGapMeters = maxOf(largestGapMeters, minInterCompGap)
                warnings.add(
                    "Geometrija linije ${route.code} je podijeljena na $componentCount nepovezanih dijelova (jaz ~${minInterCompGap.roundToInt()} m); kontinuitet nije izmišljen."
                )
            }
            // Mark segments outside the largest component as unreliable
            val sizes = (0 until componentCount).associateWith { c -> wayComponent.count { it == c } }
            val mainComp = sizes.maxByOrNull { it.value }?.key ?: 0
            validWays.forEachIndexed { idx, way ->
                if (wayComponent[idx] != mainComp) {
                    unreliableSegments.add(way.segmentId)
                }
            }
        }

        // Step 3: Project every physical stop onto the closest valid way segment (perpendicular projection <= 45 m).
        // Never silently snap stops far away from the route geometry.
        val anchors = ArrayList<StopAnchor>()
        val anchorByStopId = HashMap<String, StopAnchor>()
        val stopsAtNode = HashMap<Int, MutableList<StopAnchor>>()
        val unmappedStopIds = ArrayList<String>()

        route.stops.forEach { stop ->
            val stableId = stableStopIdentity(stop, route.code)
            val stopCoord = GeoCoord(stop.lat, stop.lon)
            var bestHit: ProjectionHit? = null
            for (i in validWays.indices) {
                val hit = projectOntoWay(i, stopCoord)
                if (bestHit == null || hit.distanceMeters < bestHit!!.distanceMeters) {
                    bestHit = hit
                }
            }
            if (bestHit != null && bestHit!!.distanceMeters <= MAX_STOP_SNAP_M) {
                val way = validWays[bestHit!!.wayIndex]
                val nodeId = attachProjectedNode(bestHit!!, way.segmentId)
                val anchor = StopAnchor(
                    stop = stop,
                    stableId = stableId,
                    nodeId = nodeId,
                    snapMeters = bestHit!!.distanceMeters,
                    rawSegmentId = way.segmentId,
                    wayIndex = bestHit!!.wayIndex,
                )
                anchors.add(anchor)
                anchorByStopId[stableId] = anchor
                stopsAtNode.getOrPut(nodeId) { ArrayList() }.add(anchor)
            } else {
                unmappedStopIds.add(stableId)
            }
        }

        if (unmappedStopIds.isNotEmpty()) {
            warnings.add(
                "${unmappedStopIds.size}/${route.stops.size} stanica nije pouzdano mapirano na geometriju linije ${route.code} (> ${MAX_STOP_SNAP_M.toInt()} m)."
            )
        }

        // Step 4: Bounded Dijkstra from each anchored physical stop to discover TRUE consecutive stops
        // strictly within the same connected component (never jumps across gaps!).
        val builtEdges = ArrayList<TransitEdge>()
        val addedPairKeys = HashSet<String>()
        var verifiedCount = 0
        var chainedCount = 0
        val isOrderIncomplete = unmappedStopIds.isNotEmpty() || componentCount > 1

        val routeReliability = when {
            anchors.isEmpty() -> DataReliability.INVALID
            componentCount > 1 || unmappedStopIds.isNotEmpty() -> DataReliability.AMBIGUOUS
            isDirectionReliable -> DataReliability.VERIFIED
            else -> DataReliability.INFERRED
        }

        val routeIncomplete = routeReliability != DataReliability.VERIFIED

        anchors.forEach { originAnchor ->
            val stopA = originAnchor.stop
            val dist = DoubleArray(nodes.size) { Double.POSITIVE_INFINITY }
            val parent = IntArray(nodes.size) { -1 }
            val parentSeg = arrayOfNulls<String>(nodes.size)
            val usedGap = BooleanArray(nodes.size)

            dist[originAnchor.nodeId] = 0.0
            data class QNode(val nodeId: Int, val g: Double)
            val pq = PriorityQueue<QNode>(compareBy { it.g })
            pq.add(QNode(originAnchor.nodeId, 0.0))

            val discoveredTargets = ArrayList<Pair<StopAnchor, Double>>()
            val seenTargetIds = HashSet<String>()

            while (pq.isNotEmpty()) {
                val cur = pq.poll() ?: break
                if (cur.g > dist[cur.nodeId] + 0.01) continue
                if (cur.g > MAX_CONSECUTIVE_STOP_DIST_M) continue

                val nodeAnchors = stopsAtNode[cur.nodeId]
                var hitNextDistinctStop = false
                if (cur.nodeId != originAnchor.nodeId && nodeAnchors != null && cur.g >= MIN_INTER_STOP_RIDE_M) {
                    for (cand in nodeAnchors) {
                        if (cand.stableId == originAnchor.stableId) continue
                        // Do NOT collapse stops by name globally; only skip opposite-side duplicate of
                        // the exact same name on the opposite lane across the same intersection (< 150 m)
                        // when we haven't yet ridden a meaningful urban block.
                        if (cand.stop.name.equals(stopA.name, ignoreCase = true) && cur.g < 150.0) continue
                        if (seenTargetIds.add(cand.stableId)) {
                            discoveredTargets.add(cand to cur.g)
                            hitNextDistinctStop = true
                        }
                    }
                }
                if (hitNextDistinctStop) continue

                for (edge in adj[cur.nodeId]) {
                    val nextG = cur.g + edge.distanceMeters
                    if (nextG < dist[edge.to] && nextG <= MAX_CONSECUTIVE_STOP_DIST_M) {
                        dist[edge.to] = nextG
                        parent[edge.to] = cur.nodeId
                        parentSeg[edge.to] = edge.rawSegmentId
                        usedGap[edge.to] = usedGap[cur.nodeId] || edge.isGapBridge
                        pq.add(QNode(edge.to, nextG))
                    }
                }
            }

            discoveredTargets.forEach { (targetAnchor, rideDist) ->
                val stopB = targetAnchor.stop
                val pairKey = "${originAnchor.stableId}|${targetAnchor.stableId}|${route.code}"
                if (!addedPairKeys.add(pairKey)) return@forEach

                val polyline = ArrayList<GeoCoord>()
                var anyGapBridge = false
                val segIdsSeen = HashSet<String>()
                var cursor = targetAnchor.nodeId
                while (cursor != -1) {
                    polyline.add(nodes[cursor].coord)
                    if (usedGap[cursor]) anyGapBridge = true
                    parentSeg[cursor]?.let { segIdsSeen.add(it) }
                    cursor = parent[cursor]
                }
                polyline.reverse()

                val isSameRawSegment = segIdsSeen.size == 1 && !anyGapBridge
                val edgeConf = if (isSameRawSegment) {
                    verifiedCount++
                    EdgeConfidence.SEGMENT_VERIFIED
                } else {
                    chainedCount++
                    EdgeConfidence.CHAINED_VERIFIED
                }

                val edgeReliability = when {
                    componentCount > 1 && originAnchor.rawSegmentId in unreliableSegments -> DataReliability.AMBIGUOUS
                    isSameRawSegment && isDirectionReliable -> DataReliability.VERIFIED
                    componentCount == 1 -> DataReliability.INFERRED
                    else -> DataReliability.AMBIGUOUS
                }

                val directionLabel = inferDirectionLabel(
                    route = route,
                    fromStop = stopA,
                    toStop = stopB,
                    isDirectionReliable = isDirectionReliable,
                    rawSegId = originAnchor.rawSegmentId,
                    validWays = validWays,
                )
                val rideMinutes = (rideDist / AVG_URBAN_BUS_SPEED_MPM).roundToInt().coerceAtLeast(1)

                builtEdges.add(
                    TransitEdge(
                        fromStopId = stopA.id,
                        toStopId = stopB.id,
                        routeCode = route.code,
                        routeName = route.name,
                        colorHex = route.colorHex,
                        distanceMeters = rideDist,
                        estimatedRideMinutes = rideMinutes,
                        polyline = if (polyline.size >= 2) polyline else listOf(
                            GeoCoord(stopA.lat, stopA.lon),
                            GeoCoord(stopB.lat, stopB.lon),
                        ),
                        edgeConfidence = edgeConf,
                        directionLabel = directionLabel,
                        isRouteDataIncomplete = routeIncomplete,
                        reliability = edgeReliability,
                    )
                )
            }
        }

        val finalReliability = when {
            builtEdges.isEmpty() -> DataReliability.INVALID
            else -> routeReliability
        }

        val quality = RouteDataQuality(
            routeCode = route.code,
            totalStops = route.stops.size,
            mappedStops = anchors.size,
            verifiedDirectedEdges = verifiedCount,
            chainedEdges = chainedCount,
            isDirectionReliable = isDirectionReliable,
            isOrderComplete = !isOrderIncomplete && builtEdges.isNotEmpty(),
            warnings = warnings,
            reliability = finalReliability,
            connectedComponents = componentCount,
            unmappedStopIds = unmappedStopIds,
            unreliableSegments = unreliableSegments.toList(),
            largestGapMeters = largestGapMeters,
        )

        return RouteSubgraphResult(edges = builtEdges, quality = quality)
    }

    /**
     * Detects whether raw OSM `directionHint` values alternate purely by array index (`i % 2`).
     */
    private fun isParityAlternating(ways: List<RouteWaySegment>): Boolean {
        if (ways.size < 4) return false
        val hints = ways.map { it.directionHint?.trim() }
        if (hints.all { it.isNullOrEmpty() }) return false
        val h0 = hints[0]
        val h1 = hints[1]
        // Case A: classic A, B, A, B alternation (h0 != h1)
        if (h0 != h1) {
            return ways.indices.all { i -> hints[i] == if (i % 2 == 0) h0 else h1 }
        }
        return false
    }

    private fun inferDirectionLabel(
        route: BusRoute,
        fromStop: BusStop,
        toStop: BusStop,
        isDirectionReliable: Boolean,
        rawSegId: String,
        validWays: List<RouteWaySegment>,
    ): String {
        if (isDirectionReliable) {
            validWays.find { it.segmentId == rawSegId }?.directionHint?.takeIf { it.isNotBlank() }?.let {
                return it
            }
        }
        // Derive meaningful destination endpoint geometrically from movement toward route termini
        val parts = route.name.split("–", "-").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            val firstEndpoint = findEndpointCoord(route, parts.first())
            val lastEndpoint = findEndpointCoord(route, parts.last())
            if (firstEndpoint != null && lastEndpoint != null) {
                val deltaFirst = GeoMath.distanceMeters(GeoCoord(fromStop.lat, fromStop.lon), firstEndpoint) -
                    GeoMath.distanceMeters(GeoCoord(toStop.lat, toStop.lon), firstEndpoint)
                val deltaLast = GeoMath.distanceMeters(GeoCoord(fromStop.lat, fromStop.lon), lastEndpoint) -
                    GeoMath.distanceMeters(GeoCoord(toStop.lat, toStop.lon), lastEndpoint)
                return if (deltaLast >= deltaFirst) parts.last() else parts.first()
            }
        }
        return route.name
    }

    private fun findEndpointCoord(route: BusRoute, endpointName: String): GeoCoord? {
        fun normalize(s: String): String = s.lowercase()
            .replace("ć", "c").replace("č", "c").replace("ž", "z").replace("š", "s").replace("đ", "dj")

        val needle = normalize(endpointName).trim()
        if (needle.isEmpty()) return null

        val exactMatch = route.stops.firstOrNull { stop ->
            normalize(stop.name).contains(needle)
        }
        if (exactMatch != null) return GeoCoord(exactMatch.lat, exactMatch.lon)

        val tokenRegexes = needle.split(Regex("\\s+"))
            .filter { it.length >= 4 }
            .map { Regex("\\b${Regex.escape(it)}\\b") }
        val tokenMatch = if (tokenRegexes.isNotEmpty()) {
            route.stops.firstOrNull { stop ->
                val hay = normalize(stop.name)
                tokenRegexes.any { it.containsMatchIn(hay) }
            }
        } else {
            null
        }
        return tokenMatch?.let { GeoCoord(it.lat, it.lon) }
    }

    private fun stableStopIdentity(stop: BusStop, routeCode: String): String {
        if (stop.id.isNotBlank()) return stop.id
        val latKey = (stop.lat * 100000.0).roundToInt()
        val lonKey = (stop.lon * 100000.0).roundToInt()
        return "${routeCode}_${latKey}_${lonKey}_${stop.directionHint.orEmpty()}"
    }

    private fun computeSignature(routes: List<BusRoute>): Long {
        var h = routes.size.toLong()
        for (r in routes) {
            h = 31L * h + r.code.hashCode()
            h = 31L * h + r.stops.size
            h = 31L * h + r.ways.size
            for (w in r.ways) {
                h = 31L * h + w.segmentId.hashCode()
                h = 31L * h + (w.directionHint?.hashCode() ?: 0)
                h = 31L * h + w.points.size
                if (w.points.isNotEmpty()) {
                    h = 31L * h + w.points.first().lat.hashCode()
                    h = 31L * h + w.points.last().lon.hashCode()
                }
            }
        }
        return h
    }

    companion object {
        const val AVG_URBAN_BUS_SPEED_MPM = 350.0 // ~21 km/h urban speed incl. stops
        private const val STRICT_DIRECT_JOIN_M = 12.0
        private const val MAX_STRICT_JOIN_M = 28.0 // Tight geometric continuity — never blindly bridges disconnected streets!
        private const val MAX_STOP_SNAP_M = 45.0   // Honest perpendicular projection cap (real BL stops are <= 12.6 m)
        private const val MIN_INTER_STOP_RIDE_M = 90.0
        private const val MAX_CONSECUTIVE_STOP_DIST_M = 2600.0
    }
}
