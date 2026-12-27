package com.example.service

import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DataReliability
import com.example.data.model.GeoCoord
import com.example.data.model.RouteCompleteness
import com.example.data.model.RouteWaySegment
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos

/**
 * Pure read-only diagnostics inspector for field testing.
 * Never mutates [TransitGraph] or auto-bridges disconnected OSM segments.
 */
data class LineDiagnostic(
    val lineCode: String,
    val lineName: String,
    val reliability: DataReliability,
    val isDirectionReliable: Boolean,
    val isOrderComplete: Boolean,
    val connectedComponents: Int,
    val largestGapMeters: Double,
    val mappedStops: Int,
    val totalStops: Int,
    val unmappedStopIds: List<String>,
    val activeVehicleCount: Int,
    val mappedVehicleCount: Int,
    val warnings: List<String>,
    val operator: String? = null,
    val group: String? = null,
    val completeness: RouteCompleteness = RouteCompleteness.VERIFIED,
    val hasGpsCoverage: Boolean = true,
)

data class RouteGapDiagnostic(
    val lineCode: String,
    val componentCount: Int,
    val componentSegments: List<List<RouteWaySegment>>,
    val componentStopCounts: List<Int>,
    val gapMeters: Double,
    val fromSegmentId: String,
    val fromCoord: GeoCoord,
    val toSegmentId: String,
    val toCoord: GeoCoord,
    val nearbyRouteCodes: List<String>,
    val manualCorrectionHint: String,
)

enum class VehicleDirectionStatus {
    OK,
    WRONG_DIRECTION,
    NO_BEARING,
    OFF_ROUTE,
    UNMAPPED_LINE,
}

data class VehicleDiagnostic(
    val vehicle: BusVehicle,
    val ageSeconds: Long,
    val isStale: Boolean,
    val isLineInOsm: Boolean,
    val isMappedToRoute: Boolean,
    val snapDistanceMeters: Double?,
    val matchedSegmentId: String?,
    val headingDeltaDeg: Float?,
    val directionStatus: VehicleDirectionStatus,
)

data class FieldTestScenario(
    val id: String,
    val title: String,
    val originName: String,
    val originCoord: GeoCoord,
    val destinationName: String,
    val destinationCoord: GeoCoord,
    val expectDirectPreferred: Boolean,
)

class RouteDiagnosticsService(
    private val staleThresholdSeconds: Long = 180L,
    private val maxVehicleSnapMeters: Double = 60.0,
    private val nowEpochSecProvider: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    fun buildLineDiagnostics(
        routes: List<BusRoute>,
        stops: List<BusStop>,
        vehicles: List<BusVehicle>,
        graph: TransitGraphService.TransitGraph,
    ): List<LineDiagnostic> {
        return routes.map { route ->
            val quality = graph.getQuality(route.code)
            val routeStops = stops.filter { route.code in it.lines }
            val lineVehicles = vehicles.filter { it.line == route.code }
            val mappedVehicles = lineVehicles.count { v ->
                nearestProjectionToRoute(GeoCoord(v.lat, v.lon), route)?.distanceMeters?.let {
                    it <= maxVehicleSnapMeters
                } == true
            }
            LineDiagnostic(
                lineCode = route.code,
                lineName = route.name,
                reliability = quality?.reliability ?: DataReliability.INVALID,
                isDirectionReliable = quality?.isDirectionReliable ?: false,
                isOrderComplete = quality?.isOrderComplete ?: false,
                connectedComponents = quality?.connectedComponents ?: 0,
                largestGapMeters = quality?.largestGapMeters ?: 0.0,
                mappedStops = quality?.mappedStops ?: 0,
                totalStops = routeStops.size,
                unmappedStopIds = quality?.unmappedStopIds ?: emptyList(),
                activeVehicleCount = lineVehicles.size,
                mappedVehicleCount = mappedVehicles,
                warnings = quality?.warnings ?: listOf("Nema podataka o grafu za liniju ${route.code}."),
                operator = route.operator,
                group = route.group,
                completeness = route.completeness,
                hasGpsCoverage = route.hasGpsCoverage,
            )
        }
    }

    /**
     * Inspects all disconnected components of a specific route (especially 13B)
     * preserving original OSM coordinates verbatim without bridging any gap.
     */
    fun inspectRouteGap(
        routeCode: String,
        routes: List<BusRoute>,
        stops: List<BusStop>,
        joinThresholdMeters: Double = 28.0,
    ): RouteGapDiagnostic? {
        val route = routes.find { it.code == routeCode } ?: return null
        val ways = route.ways.filter { it.points.size >= 2 }
        if (ways.size < 2) return null

        val adj = Array(ways.size) { mutableSetOf<Int>() }
        for (i in ways.indices) {
            for (j in i + 1 until ways.size) {
                val dist = minSegmentDistance(ways[i], ways[j]).distanceMeters
                if (dist <= joinThresholdMeters) {
                    adj[i].add(j)
                    adj[j].add(i)
                }
            }
        }

        val visited = BooleanArray(ways.size)
        val components = mutableListOf<List<Int>>()
        for (i in ways.indices) {
            if (visited[i]) continue
            val queue = ArrayDeque<Int>()
            val comp = mutableListOf<Int>()
            queue.add(i)
            visited[i] = true
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                comp.add(cur)
                for (nxt in adj[cur]) {
                    if (!visited[nxt]) {
                        visited[nxt] = true
                        queue.add(nxt)
                    }
                }
            }
            components.add(comp.sorted())
        }

        if (components.size < 2) return null

        val routeStops = stops.filter { routeCode in it.lines }
        val componentStopCounts = components.map { comp ->
            routeStops.count { stop ->
                val p = GeoCoord(stop.lat, stop.lon)
                comp.any { wi ->
                    minDistPointToWay(p, ways[wi]) <= 45.0
                }
            }
        }

        var best: SegmentGap? = null
        for (i in components[0]) {
            for (j in components[1]) {
                val gap = minSegmentDistance(ways[i], ways[j])
                if (best == null || gap.distanceMeters < best.distanceMeters) {
                    best = gap
                }
            }
        }
        val closest = best ?: return null
        val mid = GeoCoord(
            lat = (closest.fromCoord.lat + closest.toCoord.lat) / 2.0,
            lon = (closest.fromCoord.lon + closest.toCoord.lon) / 2.0,
        )

        val nearbyRouteCodes = routes
            .filter { it.code != routeCode }
            .filter { other -> other.ways.any { minDistPointToWay(mid, it) <= 35.0 } }
            .map { it.code }
            .sorted()

        val hint = if (nearbyRouteCodes.isNotEmpty()) {
            "Nedostaje kratki OSM konektor (~${closest.distanceMeters.toInt()} m) između ${closest.fromSegmentId} i ${closest.toSegmentId}. Linije ${nearbyRouteCodes.joinToString(", ")} prolaze kroz isti koridor (~35 m), pa je uzrok najvjerovatnije nepotpuna relacija a ne greška u koordinatama."
        } else {
            "Prekid od ~${closest.distanceMeters.toInt()} m između ${closest.fromSegmentId} i ${closest.toSegmentId}. Provjeriti ručno da li nedostaje segment ulice ili postoji greška u koordinatama."
        }

        return RouteGapDiagnostic(
            lineCode = routeCode,
            componentCount = components.size,
            componentSegments = components.map { comp -> comp.map { ways[it] } },
            componentStopCounts = componentStopCounts,
            gapMeters = closest.distanceMeters,
            fromSegmentId = closest.fromSegmentId,
            fromCoord = closest.fromCoord,
            toSegmentId = closest.toSegmentId,
            toCoord = closest.toCoord,
            nearbyRouteCodes = nearbyRouteCodes,
            manualCorrectionHint = hint,
        )
    }

    fun inspectVehicles(
        vehicles: List<BusVehicle>,
        routes: List<BusRoute>,
    ): List<VehicleDiagnostic> {
        val nowSec = nowEpochSecProvider()
        val routesByCode = routes.associateBy { it.code }
        return vehicles
            .sortedWith(compareBy({ it.line !in routesByCode }, { it.line }, { it.trackerId }))
            .map { vehicle ->
                val age = (nowSec - vehicle.timestampSec).coerceAtLeast(0L)
                val isStale = vehicle.timestampSec <= 0L || age > staleThresholdSeconds
                val route = routesByCode[vehicle.line]
                if (route == null) {
                    VehicleDiagnostic(
                        vehicle = vehicle,
                        ageSeconds = age,
                        isStale = isStale,
                        isLineInOsm = false,
                        isMappedToRoute = false,
                        snapDistanceMeters = null,
                        matchedSegmentId = null,
                        headingDeltaDeg = null,
                        directionStatus = VehicleDirectionStatus.UNMAPPED_LINE,
                    )
                } else {
                    val proj = nearestProjectionToRoute(GeoCoord(vehicle.lat, vehicle.lon), route)
                    val mapped = proj != null && proj.distanceMeters <= maxVehicleSnapMeters
                    val brg = vehicle.bearing
                    val delta = if (proj != null && brg != null) {
                        val fwd = angularDiff(brg, proj.segmentBearingDeg)
                        val rev = angularDiff(brg, (proj.segmentBearingDeg + 180f) % 360f)
                        minOf(fwd, rev)
                    } else null
                    val status = when {
                        !mapped -> VehicleDirectionStatus.OFF_ROUTE
                        brg == null || delta == null -> VehicleDirectionStatus.NO_BEARING
                        delta <= 90f -> VehicleDirectionStatus.OK
                        else -> VehicleDirectionStatus.WRONG_DIRECTION
                    }
                    VehicleDiagnostic(
                        vehicle = vehicle,
                        ageSeconds = age,
                        isStale = isStale,
                        isLineInOsm = true,
                        isMappedToRoute = mapped,
                        snapDistanceMeters = proj?.distanceMeters,
                        matchedSegmentId = proj?.segmentId,
                        headingDeltaDeg = delta,
                        directionStatus = status,
                    )
                }
            }
    }

    /**
     * Five requested field-test scenarios using verified Banja Luka coordinates from loaded OSM data.
     */
    fun buildFieldTestScenarios(): List<FieldTestScenario> {
        val lazarevo = GeoCoord(44.7995, 17.2069)
        val starcevica = GeoCoord(44.7568, 17.2039)
        val centar = GeoCoord(44.7722, 17.1910)
        val deltaPlanet = GeoCoord(44.7824, 17.2030)
        return listOf(
            FieldTestScenario(
                id = "laz_star",
                title = "Lazarevo → Starčevica",
                originName = "Lazarevo",
                originCoord = lazarevo,
                destinationName = "Starčevica",
                destinationCoord = starcevica,
                expectDirectPreferred = false,
            ),
            FieldTestScenario(
                id = "star_laz",
                title = "Starčevica → Lazarevo",
                originName = "Starčevica",
                originCoord = starcevica,
                destinationName = "Lazarevo",
                destinationCoord = lazarevo,
                expectDirectPreferred = false,
            ),
            FieldTestScenario(
                id = "laz_centar",
                title = "Lazarevo → Centar",
                originName = "Lazarevo",
                originCoord = lazarevo,
                destinationName = "Centar (Boska)",
                destinationCoord = centar,
                expectDirectPreferred = true,
            ),
            FieldTestScenario(
                id = "centar_star",
                title = "Centar → Starčevica",
                originName = "Centar (Boska)",
                originCoord = centar,
                destinationName = "Starčevica",
                destinationCoord = starcevica,
                expectDirectPreferred = true,
            ),
            FieldTestScenario(
                id = "centar_delta",
                title = "Centar → Delta Planet",
                originName = "Centar (Boska)",
                originCoord = centar,
                destinationName = "Delta Planet",
                destinationCoord = deltaPlanet,
                expectDirectPreferred = true,
            ),
        )
    }

    private data class SegmentGap(
        val distanceMeters: Double,
        val fromSegmentId: String,
        val fromCoord: GeoCoord,
        val toSegmentId: String,
        val toCoord: GeoCoord,
    )

    private data class RouteProjection(
        val distanceMeters: Double,
        val segmentId: String,
        val segmentBearingDeg: Float,
    )

    private fun minSegmentDistance(w1: RouteWaySegment, w2: RouteWaySegment): SegmentGap {
        var best: SegmentGap? = null
        val ends1 = listOf(w1.points.first(), w1.points.last())
        val ends2 = listOf(w2.points.first(), w2.points.last())
        for (e in ends1) {
            val proj = projectOntoWay(e, w2)
            if (best == null || proj.first < best.distanceMeters) {
                best = SegmentGap(proj.first, w1.segmentId, e, w2.segmentId, proj.second)
            }
        }
        for (e in ends2) {
            val proj = projectOntoWay(e, w1)
            if (best == null || proj.first < best.distanceMeters) {
                best = SegmentGap(proj.first, w1.segmentId, proj.second, w2.segmentId, e)
            }
        }
        return best!!
    }

    private fun minDistPointToWay(point: GeoCoord, way: RouteWaySegment): Double =
        projectOntoWay(point, way).first

    private fun projectOntoWay(point: GeoCoord, way: RouteWaySegment): Pair<Double, GeoCoord> {
        var bestDist = Double.MAX_VALUE
        var bestCoord = way.points.first()
        for (i in 0 until way.points.lastIndex) {
            val a = way.points[i]
            val b = way.points[i + 1]
            val hit = projectOntoSegment(point, a, b)
            if (hit.first < bestDist) {
                bestDist = hit.first
                bestCoord = hit.second
            }
        }
        return bestDist to bestCoord
    }

    private fun nearestProjectionToRoute(point: GeoCoord, route: BusRoute): RouteProjection? {
        var best: RouteProjection? = null
        for (way in route.ways) {
            if (way.points.size < 2) continue
            for (i in 0 until way.points.lastIndex) {
                val a = way.points[i]
                val b = way.points[i + 1]
                val hit = projectOntoSegment(point, a, b)
                if (best == null || hit.first < best.distanceMeters) {
                    best = RouteProjection(
                        distanceMeters = hit.first,
                        segmentId = way.segmentId,
                        segmentBearingDeg = GeoMath.bearingDegrees(a, b),
                    )
                }
            }
        }
        return best
    }

    private fun projectOntoSegment(p: GeoCoord, a: GeoCoord, b: GeoCoord): Pair<Double, GeoCoord> {
        val latRad = Math.toRadians(p.lat)
        val metersPerDegLon = 111320.0 * cos(latRad)
        val metersPerDegLat = 111320.0
        val px = (p.lon - a.lon) * metersPerDegLon
        val py = (p.lat - a.lat) * metersPerDegLat
        val bx = (b.lon - a.lon) * metersPerDegLon
        val by = (b.lat - a.lat) * metersPerDegLat
        val denom = bx * bx + by * by
        val t = if (denom < 1e-9) 0.0 else ((px * bx + py * by) / denom).coerceIn(0.0, 1.0)
        val closest = GeoCoord(
            lat = a.lat + t * (b.lat - a.lat),
            lon = a.lon + t * (b.lon - a.lon),
        )
        return GeoMath.distanceMeters(p, closest) to closest
    }

    private fun angularDiff(a: Float, b: Float): Float {
        val diff = abs(((a - b) % 360f + 540f) % 360f - 180f)
        return diff
    }
}
