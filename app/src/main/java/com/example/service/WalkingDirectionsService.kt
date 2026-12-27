package com.example.service

import com.example.data.model.GeoCoord
import com.example.data.model.RouteWaySegment
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingSource
import kotlin.math.ceil
import kotlin.math.roundToLong
import java.util.PriorityQueue

/**
 * Estimates practical walking distance, duration, and polyline locally without paid external APIs.
 *
 * Priority:
 * 1. Dedicated pedestrian network edges if provided via [setPedestrianNetwork].
 * 2. Mapped Banja Luka OSM street corridors extracted from route geometries via [setStreetCorridors],
 *    using Dijkstra so walks follow real streets and bridges instead of cutting straight across obstacles.
 * 3. Conservative 1.22x detour estimate over Haversine distance explicitly marked [WalkingSource.STRAIGHT_ESTIMATE_DETOUR].
 */
class WalkingDirectionsService {

    private data class GraphEdge(
        val to: Int,
        val distanceMeters: Double,
        val isDedicatedPedestrian: Boolean,
    )

    private data class WalkCacheKey(
        val fromLatE6: Int,
        val fromLonE6: Int,
        val toLatE6: Int,
        val toLonE6: Int,
        val checkCrossRoadHint: Boolean,
    )

    private class StreetGraphSnapshot(
        val nodeCoords: List<GeoCoord> = emptyList(),
        val adjacency: List<List<GraphEdge>> = emptyList(),
        val isDedicated: Boolean = false,
        val nearestGrid: Map<Long, IntArray> = emptyMap(),
    ) {
        private val cacheLock = Any()
        private val walkCache = object : LinkedHashMap<WalkCacheKey, WalkingLeg>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<WalkCacheKey, WalkingLeg>?): Boolean =
                size > MAX_WALK_CACHE_SIZE
        }

        fun getCached(key: WalkCacheKey): WalkingLeg? = synchronized(cacheLock) { walkCache[key] }

        fun putCached(key: WalkCacheKey, leg: WalkingLeg) = synchronized(cacheLock) {
            walkCache[key] = leg
        }
    }

    private val graphLock = Any()

    @Volatile
    private var graphSnapshot: StreetGraphSnapshot = StreetGraphSnapshot()

    @Volatile
    private var hasDedicatedPedestrianNetwork: Boolean = false

    @Volatile
    private var lastSignature: Long = 0L

    fun setStreetCorridors(ways: List<RouteWaySegment>) {
        if (hasDedicatedPedestrianNetwork) return
        val sig = computeWaysSignature(ways)
        val current = graphSnapshot
        if (sig == lastSignature && current.nodeCoords.isNotEmpty()) return
        synchronized(graphLock) {
            if (hasDedicatedPedestrianNetwork) return
            val recheck = graphSnapshot
            if (sig == lastSignature && recheck.nodeCoords.isNotEmpty()) return
            graphSnapshot = buildStreetGraph(ways.map { it.points }, dedicated = false)
            lastSignature = sig
        }
    }

    fun setPedestrianNetwork(polylines: List<List<GeoCoord>>) {
        synchronized(graphLock) {
            hasDedicatedPedestrianNetwork = polylines.isNotEmpty()
            lastSignature = 0L
            graphSnapshot = buildStreetGraph(polylines, dedicated = true)
        }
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

    private fun buildStreetGraph(polylines: List<List<GeoCoord>>, dedicated: Boolean): StreetGraphSnapshot {
        if (polylines.isEmpty()) {
            return StreetGraphSnapshot(isDedicated = dedicated)
        }

        // Spatial grid quantization (~18m cells) to merge shared intersections accurately without O(N^2)
        val cellMap = HashMap<Long, Int>()
        val coords = ArrayList<GeoCoord>()
        val adj = ArrayList<MutableList<GraphEdge>>()

        fun getOrAddNode(c: GeoCoord): Int {
            val latKey = (c.lat / GRID_LAT_DEG).roundToLong()
            val lonKey = (c.lon / GRID_LON_DEG).roundToLong()
            val key = (latKey shl 32) xor (lonKey and 0xFFFFFFFFL)
            cellMap[key]?.let { return it }

            // Check immediate neighbors only to avoid splitting nodes across grid boundaries
            for (dLat in -1..1) {
                for (dLon in -1..1) {
                    if (dLat == 0 && dLon == 0) continue
                    val nKey = ((latKey + dLat) shl 32) xor ((lonKey + dLon) and 0xFFFFFFFFL)
                    val existing = cellMap[nKey]
                    if (existing != null && GeoMath.distanceMeters(coords[existing], c) <= NODE_MERGE_METERS) {
                        return existing
                    }
                }
            }

            val id = coords.size
            coords.add(c)
            adj.add(ArrayList())
            cellMap[key] = id
            return id
        }

        val addedEdges = HashSet<Long>()
        polylines.forEach { pts ->
            if (pts.size < 2) return@forEach
            var prev = getOrAddNode(pts.first())
            for (i in 1 until pts.size) {
                val curr = getOrAddNode(pts[i])
                if (curr == prev) continue
                val d = GeoMath.distanceMeters(coords[prev], coords[curr])
                if (d < 0.5 || d > MAX_SINGLE_EDGE_METERS) {
                    prev = curr
                    continue
                }
                val a = minOf(prev, curr)
                val b = maxOf(prev, curr)
                val edgeKey = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)
                if (addedEdges.add(edgeKey)) {
                    adj[prev].add(GraphEdge(curr, d, dedicated))
                    adj[curr].add(GraphEdge(prev, d, dedicated))
                }
                prev = curr
            }
        }

        // Build coarse spatial grid (~50m cells) for fast exact nearest-node queries
        val nearestBuckets = HashMap<Long, MutableList<Int>>()
        for (i in coords.indices) {
            val c = coords[i]
            val nLat = (c.lat / NEAREST_GRID_LAT_DEG).roundToLong()
            val nLon = (c.lon / NEAREST_GRID_LON_DEG).roundToLong()
            val bKey = (nLat shl 32) xor (nLon and 0xFFFFFFFFL)
            nearestBuckets.getOrPut(bKey) { ArrayList() }.add(i)
        }
        val nearestGrid = HashMap<Long, IntArray>(nearestBuckets.size)
        for ((k, list) in nearestBuckets) {
            nearestGrid[k] = list.toIntArray()
        }

        return StreetGraphSnapshot(
            nodeCoords = coords,
            adjacency = adj,
            isDedicated = dedicated,
            nearestGrid = nearestGrid,
        )
    }

    fun buildWalkingLeg(
        from: GeoCoord,
        to: GeoCoord,
        checkCrossRoadHint: Boolean = false,
    ): WalkingLeg {
        val snapshot = graphSnapshot
        val dedicated = snapshot.isDedicated
        val straightMeters = GeoMath.distanceMeters(from, to)
        if (straightMeters < 12.0) {
            val src = if (dedicated) {
                WalkingSource.STREET_NETWORK_OSM
            } else {
                WalkingSource.ROUTE_CORRIDOR_ESTIMATE
            }
            return WalkingLeg(
                from = from,
                to = to,
                distanceMeters = straightMeters,
                durationMinutes = 0,
                polyline = listOf(from, to),
                source = src,
                crossesMajorRoadHint = false,
                reliability = if (dedicated) {
                    com.example.data.model.DataReliability.VERIFIED
                } else {
                    com.example.data.model.DataReliability.INFERRED
                },
                isConfirmedPath = true,
            )
        }

        val cacheKey = WalkCacheKey(
            fromLatE6 = (from.lat * 1_000_000.0).toInt(),
            fromLonE6 = (from.lon * 1_000_000.0).toInt(),
            toLatE6 = (to.lat * 1_000_000.0).toInt(),
            toLonE6 = (to.lon * 1_000_000.0).toInt(),
            checkCrossRoadHint = checkCrossRoadHint,
        )
        snapshot.getCached(cacheKey)?.let { return it }

        // Try routing along the mapped street/pedestrian graph first
        val graphPath = findGraphPath(snapshot, from, to, straightMeters)
        val result = if (graphPath != null) {
            val dist = graphPath.distanceMeters
            val minutes = if (dist < 20.0) 0 else ceil(dist / WALK_SPEED_MPM).toInt().coerceAtLeast(1)
            val detourRatio = if (straightMeters > 1.0) dist / straightMeters else 1.0
            val majorRoadCrossHint = checkCrossRoadHint && (straightMeters >= 35.0 && detourRatio > 1.65)
            val source = if (dedicated) {
                WalkingSource.STREET_NETWORK_OSM
            } else {
                WalkingSource.ROUTE_CORRIDOR_ESTIMATE
            }
            val reliability = if (dedicated) {
                com.example.data.model.DataReliability.VERIFIED
            } else {
                com.example.data.model.DataReliability.INFERRED
            }
            val note = when {
                majorRoadCrossHint -> "Mogući prelaz preko veće saobraćajnice ili obilazak"
                source == WalkingSource.STREET_NETWORK_OSM -> "Potvrđena pješačka mreža (OSM)"
                else -> "Procijenjeno duž mapirane mreže ulica (bez zasebnih pješačkih staza)"
            }
            WalkingLeg(
                from = from,
                to = to,
                distanceMeters = dist,
                durationMinutes = minutes,
                polyline = graphPath.polyline,
                source = source,
                crossesMajorRoadHint = majorRoadCrossHint,
                note = note,
                reliability = reliability,
                isConfirmedPath = true,
            )
        } else {
            // Fallback: conservative detour estimate explicitly marked as unconfirmed approximate estimate
            val estimatedMeters = if (straightMeters < 15.0) straightMeters else straightMeters * STREET_DETOUR_FACTOR
            val minutes = if (estimatedMeters < 20.0) 0 else ceil(estimatedMeters / WALK_SPEED_MPM).toInt().coerceAtLeast(1)
            val crossHint = checkCrossRoadHint && straightMeters >= 30.0
            WalkingLeg(
                from = from,
                to = to,
                distanceMeters = estimatedMeters,
                durationMinutes = minutes,
                polyline = listOf(from, to),
                source = WalkingSource.STRAIGHT_ESTIMATE_DETOUR,
                crossesMajorRoadHint = crossHint,
                note = if (crossHint) {
                    "Okvirna procjena — provjeri pješački prelaz (ruta nije potvrđena)"
                } else {
                    "Okvirna procjena udaljenosti — stvarna pješačka ruta nije potvrđena"
                },
                reliability = com.example.data.model.DataReliability.AMBIGUOUS,
                isConfirmedPath = false,
            )
        }
        snapshot.putCached(cacheKey, result)
        return result
    }

    private data class GraphPathResult(val polyline: List<GeoCoord>, val distanceMeters: Double)

    private fun findGraphPath(
        snapshot: StreetGraphSnapshot,
        from: GeoCoord,
        to: GeoCoord,
        straightMeters: Double,
    ): GraphPathResult? {
        val nodeCoords = snapshot.nodeCoords
        val adjacency = snapshot.adjacency
        if (nodeCoords.isEmpty() || straightMeters > MAX_NETWORK_WALK_SEARCH_M) return null

        val snapRadius = if (snapshot.isDedicated) MAX_SNAP_RADIUS_PED_M else MAX_SNAP_RADIUS_STREET_M
        val startNode = findNearestNode(snapshot, from, snapRadius) ?: return null
        val endNode = findNearestNode(snapshot, to, snapRadius) ?: return null

        val startSnapDist = GeoMath.distanceMeters(from, nodeCoords[startNode])
        val endSnapDist = GeoMath.distanceMeters(nodeCoords[endNode], to)

        if (startNode == endNode) {
            val total = startSnapDist + endSnapDist
            if (total > maxOf(straightMeters * MAX_DETOUR_RATIO, straightMeters + 160.0)) return null
            return GraphPathResult(
                polyline = listOf(from, nodeCoords[startNode], to),
                distanceMeters = total,
            )
        }

        val maxSearchDist = maxOf(straightMeters * MAX_DETOUR_RATIO, straightMeters + 220.0)
            .coerceAtMost(MAX_ALLOWED_PATH_M)

        val dist = DoubleArray(nodeCoords.size) { Double.POSITIVE_INFINITY }
        val prev = IntArray(nodeCoords.size) { -1 }
        dist[startNode] = startSnapDist

        data class QItem(val node: Int, val fScore: Double, val gScore: Double)
        val pq = PriorityQueue<QItem>(compareBy { it.fScore })
        pq.add(QItem(startNode, startSnapDist + GeoMath.distanceMeters(nodeCoords[startNode], to), startSnapDist))

        var found = false
        while (pq.isNotEmpty()) {
            val cur = pq.poll() ?: break
            if (cur.gScore > dist[cur.node] + 0.01) continue
            if (cur.node == endNode) {
                found = true
                break
            }
            if (cur.gScore > maxSearchDist) continue

            val neighbors = adjacency[cur.node]
            for (i in neighbors.indices) {
                val edge = neighbors[i]
                val nextG = cur.gScore + edge.distanceMeters
                if (nextG < dist[edge.to] && nextG <= maxSearchDist) {
                    dist[edge.to] = nextG
                    prev[edge.to] = cur.node
                    val h = GeoMath.distanceMeters(nodeCoords[edge.to], nodeCoords[endNode])
                    pq.add(QItem(edge.to, nextG + h, nextG))
                }
            }
        }

        if (!found) return null

        val totalDist = dist[endNode] + endSnapDist
        if (totalDist > maxOf(straightMeters * MAX_DETOUR_RATIO, straightMeters + 200.0)) return null

        val chain = ArrayList<GeoCoord>()
        var cursor = endNode
        while (cursor != -1) {
            chain.add(nodeCoords[cursor])
            cursor = prev[cursor]
        }
        chain.reverse()

        val fullPolyline = ArrayList<GeoCoord>(chain.size + 2)
        if (startSnapDist > 2.0) fullPolyline.add(from)
        fullPolyline.addAll(chain)
        if (endSnapDist > 2.0) fullPolyline.add(to)

        return GraphPathResult(polyline = fullPolyline, distanceMeters = totalDist)
    }

    private fun findNearestNode(snapshot: StreetGraphSnapshot, target: GeoCoord, maxRadius: Double): Int? {
        val nodeCoords = snapshot.nodeCoords
        val grid = snapshot.nearestGrid
        if (grid.isEmpty()) return null

        val latCell = (target.lat / NEAREST_GRID_LAT_DEG).roundToLong()
        val lonCell = (target.lon / NEAREST_GRID_LON_DEG).roundToLong()
        val radiusCells = ceil(maxRadius / NEAREST_GRID_CELL_M).toInt() + 1

        var bestIdx = -1
        var bestDist = maxRadius
        for (dLat in -radiusCells..radiusCells) {
            for (dLon in -radiusCells..radiusCells) {
                val bKey = ((latCell + dLat) shl 32) xor ((lonCell + dLon) and 0xFFFFFFFFL)
                val bucket = grid[bKey] ?: continue
                for (idx in bucket) {
                    val d = GeoMath.distanceMeters(target, nodeCoords[idx])
                    if (d <= bestDist) {
                        bestDist = d
                        bestIdx = idx
                    }
                }
            }
        }
        return if (bestIdx >= 0) bestIdx else null
    }

    companion object {
        private const val STREET_DETOUR_FACTOR = 1.22
        private const val WALK_SPEED_MPM = 78.0 // ~4.7 km/h comfortable urban walking speed
        private const val GRID_LAT_DEG = 0.00016 // ~18 m
        private const val GRID_LON_DEG = 0.00022 // ~18 m at Banja Luka latitude
        private const val NEAREST_GRID_CELL_M = 45.0
        private const val NEAREST_GRID_LAT_DEG = 0.00045 // ~50 m
        private const val NEAREST_GRID_LON_DEG = 0.00063 // ~50 m at Banja Luka latitude
        private const val MAX_WALK_CACHE_SIZE = 2048
        private const val NODE_MERGE_METERS = 16.0
        private const val MAX_SINGLE_EDGE_METERS = 350.0
        private const val MAX_SNAP_RADIUS_STREET_M = 120.0
        private const val MAX_SNAP_RADIUS_PED_M = 90.0
        private const val MAX_NETWORK_WALK_SEARCH_M = 1400.0
        private const val MAX_ALLOWED_PATH_M = 2200.0
        private const val MAX_DETOUR_RATIO = 2.15
    }
}
