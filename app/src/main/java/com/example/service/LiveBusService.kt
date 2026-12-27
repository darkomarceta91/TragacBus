package com.example.service

import com.example.data.model.BusRoute
import com.example.data.model.BusVehicle
import com.example.data.model.DataSourceMode
import com.example.data.model.GeoCoord
import com.example.data.model.LiveBusSnapshot
import com.example.data.remote.BlInfoLiveApi
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

interface LiveBusService {
    val sourceMode: DataSourceMode
    suspend fun fetchSnapshot(routes: List<BusRoute>): LiveBusSnapshot
}

/**
 * Retrofit-backed live GPS client targeting https://blinfo.eu/api/live.php.
 * Uses only public unauthenticated requests without cookies or private tokens.
 */
class BlInfoLiveBusService(
    private val api: BlInfoLiveApi,
    private val nowEpochSecProvider: () -> Long = { System.currentTimeMillis() / 1000L },
    private val staleThresholdSeconds: Long = ArrivalEstimationService.DEFAULT_STALE_GPS_SEC,
) : LiveBusService {
    override val sourceMode: DataSourceMode = DataSourceMode.BLINFO_LIVE

    override suspend fun fetchSnapshot(routes: List<BusRoute>): LiveBusSnapshot {
        val startNs = System.nanoTime()
        val response = try {
            api.fetchLiveVehicles()
        } catch (t: Throwable) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
            TransitPerfLogger.warn(
                "HTTP fetchLiveVehicles FAILED durationMs=${TransitPerfLogger.formatMs(elapsedMs)} thread=${TransitPerfLogger.currentThreadName()} err=${t::class.simpleName}:${t.message}",
                t,
            )
            throw t
        }
        val httpElapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val systemNowSec = nowEpochSecProvider()
        val rootTimestampSec = response.timestamp?.takeIf { it > 0L } ?: 0L
        val isRootTimestampFresh = rootTimestampSec > 0L && (systemNowSec - rootTimestampSec) <= staleThresholdSeconds
        val nowSec = if (rootTimestampSec > 0L) rootTimestampSec else systemNowSec
        val routeByCode = routes.associateBy { normalizeLineCode(it.code) }
        val routeBySlug = routes.filter { it.slug.isNotBlank() }.associateBy { normalizeLineCode(it.slug) }

        val vehiclesByTracker = LinkedHashMap<String, BusVehicle>()
        var droppedInvalidCoords = 0
        var droppedMissingLine = 0
        var usedRootTs = 0
        var staleRootTs = 0

        response.vehicles.orEmpty().forEach { dto ->
            val lat = dto.lat
            val lon = dto.lon
            if (lat == null || lon == null || !isValidBanjaLukaCoordinate(lat, lon)) {
                droppedInvalidCoords++
                return@forEach
            }
            val rawLine = dto.line?.trim().orEmpty()
            val rawLineId = dto.lineId?.trim().orEmpty()
            val rawSlug = dto.slug?.trim().orEmpty()
            val matchedRoute = routeByCode[normalizeLineCode(rawLine)]
                ?: routeByCode[normalizeLineCode(rawLineId)]
                ?: routeBySlug[normalizeLineCode(rawSlug)]
                ?: routeBySlug[normalizeLineCode(rawLine)]

            val canonicalLine = matchedRoute?.code
                ?: rawLine.takeIf { it.isNotEmpty() }?.let(::normalizeLineCode)
                ?: rawLineId.takeIf { it.isNotEmpty() }?.let(::normalizeLineCode)
                ?: ""
            if (canonicalLine.isEmpty()) {
                droppedMissingLine++
                return@forEach
            }

            // Timestamp resolution rule:
            // 1. Prefer valid per-vehicle dto.timestamp (> 0).
            // 2. Otherwise fall back to response.timestamp ONLY when valid (> 0) and within staleThresholdSeconds (180s).
            // 3. Never assign system clock time; leave as 0L so downstream marks the vehicle STALE.
            val vehicleTs = dto.timestamp?.takeIf { it > 0L }
            val fixTimestampSec = when {
                vehicleTs != null -> vehicleTs
                isRootTimestampFresh -> {
                    usedRootTs++
                    rootTimestampSec
                }
                else -> {
                    if (rootTimestampSec > 0L) staleRootTs++
                    0L
                }
            }
            val trackerId = dto.trackerId?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${canonicalLine}_${lat}_${lon}"
            val vehicle = BusVehicle(
                trackerId = trackerId,
                line = canonicalLine,
                lineId = rawLineId.ifEmpty { canonicalLine },
                routeName = dto.routeName?.takeIf { it.isNotBlank() } ?: matchedRoute?.name ?: canonicalLine,
                colorHex = dto.color?.takeIf { it.isNotBlank() } ?: matchedRoute?.colorHex ?: "#1664B9",
                slug = rawSlug.ifEmpty { matchedRoute?.slug ?: canonicalLine },
                category = dto.category?.takeIf { it.isNotBlank() } ?: matchedRoute?.category ?: "urban",
                lat = lat,
                lon = lon,
                bearing = dto.bearing?.takeIf { it.isFinite() },
                timestampSec = fixTimestampSec,
                directionLabel = null,
                speedKmh = null,
            )
            // Keep separate vehicles per trackerId; if duplicate trackerId appears, keep the fresher fix.
            val existing = vehiclesByTracker[trackerId]
            if (existing == null || vehicle.timestampSec >= existing.timestampSec) {
                vehiclesByTracker[trackerId] = vehicle
            }
        }

        val vehicles = vehiclesByTracker.values.toList()
        val activeLines = vehicles.map { it.line }.distinct().sorted()
        val missingVehicleTs = response.vehicles.orEmpty().count { it.timestamp == null || it.timestamp <= 0L }
        val withBearing = response.vehicles.orEmpty().count { it.bearing != null && it.bearing.isFinite() }
        val freshAfterParse = vehicles.count { it.timestampSec > 0L && (systemNowSec - it.timestampSec) <= staleThresholdSeconds }
        val staleAfterParse = vehicles.size - freshAfterParse

        TransitPerfLogger.info(
            "GPS_ACTIVE_VEHICLES source=BLINFO_LIVE durationMs=${TransitPerfLogger.formatMs(httpElapsedMs)} thread=${TransitPerfLogger.currentThreadName()} " +
                "rawCount=${response.vehicles?.size ?: 0} mapped=${vehicles.size} activeLines=${activeLines.size} " +
                "rootTs=$rootTimestampSec rootFresh=$isRootTimestampFresh missingVehicleTs=$missingVehicleTs " +
                "usedRootTs=$usedRootTs staleRootTs=$staleRootTs freshAfterParse=$freshAfterParse staleAfterParse=$staleAfterParse " +
                "withBearing=$withBearing droppedCoords=$droppedInvalidCoords droppedLine=$droppedMissingLine"
        )

        return LiveBusSnapshot(
            status = response.status ?: "ok",
            timestamp = nowSec,
            count = vehicles.size,
            activeLines = activeLines,
            vehicles = vehicles,
            sourceMode = DataSourceMode.BLINFO_LIVE,
        )
    }

    companion object {
        fun normalizeLineCode(raw: String?): String =
            raw.orEmpty().trim().uppercase().replace(" ", "")

        fun isValidBanjaLukaCoordinate(lat: Double, lon: Double): Boolean {
            if (!lat.isFinite() || !lon.isFinite()) return false
            if (lat == 0.0 && lon == 0.0) return false
            return lat in 44.3..45.2 && lon in 16.6..17.7
        }
    }
}

/**
 * Development GPS snapshot generator that moves buses smoothly along actual multi-segment
 * Banja Luka `ways` corridors so ETA history tracking, segment snapping, and bearing can be
 * thoroughly tested without relying on an unconfirmed external endpoint.
 */
class MockLiveBusService : LiveBusService {
    override val sourceMode: DataSourceMode = DataSourceMode.MOCK_DEV

    private data class SimVehicle(
        val trackerId: String,
        val lineCode: String,
        val segmentIndex: Int,
        var distanceMeters: Double,
        val speedMps: Double,
        val directionLabel: String?,
        val stationary: Boolean = false,
    )

    private val lock = Any()
    private var lastTickMs: Long = 0L
    private var simVehicles: List<SimVehicle>? = null
    private var cachedRoutesRef: List<BusRoute>? = null
    private var sortedSegmentsCache: Map<String, List<Pair<com.example.data.model.RouteWaySegment, Double>>> = emptyMap()

    private fun initVehicles(): List<SimVehicle> = listOf(
        SimVehicle("BL-13-01", "13", segmentIndex = 0, distanceMeters = 60.0, speedMps = 7.4, directionLabel = "Obilićevo"),
        SimVehicle("BL-13-02", "13", segmentIndex = 1, distanceMeters = 200.0, speedMps = 7.2, directionLabel = "Lazarevo"),
        SimVehicle("BL-13-03", "13", segmentIndex = 2, distanceMeters = 40.0, speedMps = 7.3, directionLabel = "Centar"),
        SimVehicle("BL-13A-01", "13A", segmentIndex = 1, distanceMeters = 80.0, speedMps = 7.8, directionLabel = "Nova bolnica"),
        SimVehicle("BL-13A-02", "13A", segmentIndex = 1, distanceMeters = 420.0, speedMps = 7.5, directionLabel = "Zalužani"),
        SimVehicle("BL-13A-03", "13A", segmentIndex = 0, distanceMeters = 450.0, speedMps = 8.0, directionLabel = "Zalužani"),
        SimVehicle("BL-13B-01", "13B", segmentIndex = 2, distanceMeters = 120.0, speedMps = 7.1, directionLabel = "Poslovna škola"),
        SimVehicle("BL-13B-02", "13B", segmentIndex = 1, distanceMeters = 350.0, speedMps = 7.3, directionLabel = "Centar"),
        SimVehicle("BL-13B-03", "13B", segmentIndex = 0, distanceMeters = 650.0, speedMps = 7.0, directionLabel = "Novo groblje"),
        SimVehicle("BL-14-01", "14", segmentIndex = 1, distanceMeters = 80.0, speedMps = 7.5, directionLabel = "Starčevica"),
        SimVehicle("BL-14-02", "14", segmentIndex = 1, distanceMeters = 380.0, speedMps = 7.2, directionLabel = "Borik"),
        SimVehicle("BL-14-03", "14", segmentIndex = 2, distanceMeters = 150.0, speedMps = 7.4, directionLabel = "Centar"),
        SimVehicle("BL-17-01", "17", segmentIndex = 2, distanceMeters = 40.0, speedMps = 6.9, directionLabel = "Nova bolnica"),
        SimVehicle("BL-17-02", "17", segmentIndex = 1, distanceMeters = 100.0, speedMps = 6.8, directionLabel = "Obilićevo"),
        SimVehicle("BL-17-03", "17", segmentIndex = 4, distanceMeters = 50.0, speedMps = 7.0, directionLabel = "Centar"),
    )

    override suspend fun fetchSnapshot(routes: List<BusRoute>): LiveBusSnapshot = synchronized(lock) {
        val nowMs = System.currentTimeMillis()
        val nowSec = nowMs / 1000L
        val routeMap = routes.associateBy { it.code }
        val activeSims = simVehicles ?: initVehicles().also { simVehicles = it }

        if (cachedRoutesRef !== routes || sortedSegmentsCache.isEmpty()) {
            sortedSegmentsCache = routes.associate { route ->
                route.code to route.ways
                    .map { seg -> seg to GeoMath.polylineLength(seg.points) }
                    .sortedByDescending { it.second }
            }
            cachedRoutesRef = routes
        }

        val dtSec = if (lastTickMs == 0L) 0.0 else ((nowMs - lastTickMs) / 1000.0).coerceIn(0.0, 20.0)
        lastTickMs = nowMs

        val vehicles = activeSims.mapNotNull { sim ->
            val route = routeMap[sim.lineCode] ?: return@mapNotNull null
            val sortedSegments = sortedSegmentsCache[sim.lineCode] ?: return@mapNotNull null
            val (segment, totalLen) = sortedSegments.getOrNull(sim.segmentIndex) ?: sortedSegments.firstOrNull() ?: return@mapNotNull null
            if (totalLen <= 1.0) return@mapNotNull null

            if (!sim.stationary && dtSec > 0.0) {
                sim.distanceMeters = (sim.distanceMeters + sim.speedMps * dtSec) % totalLen
            }

            val sample = GeoMath.sampleAtDistance(segment.points, sim.distanceMeters)
            BusVehicle(
                trackerId = sim.trackerId,
                line = route.code,
                lineId = route.code,
                routeName = route.name,
                colorHex = route.colorHex,
                slug = route.slug,
                category = route.category,
                lat = sample.coord.lat,
                lon = sample.coord.lon,
                bearing = sample.bearing,
                timestampSec = nowSec,
                directionLabel = sim.directionLabel ?: segment.directionHint,
                speedKmh = if (sim.stationary) 0 else (sim.speedMps * 3.6).toInt(),
            )
        }

        LiveBusSnapshot(
            status = "mock_ok",
            timestamp = nowSec,
            count = vehicles.size,
            activeLines = vehicles.map { it.line }.distinct().sorted(),
            vehicles = vehicles,
            sourceMode = DataSourceMode.MOCK_DEV,
        )
    }
}

object GeoMath {
    private const val EARTH_RADIUS_M = 6371000.0

    data class PolylineSample(val coord: GeoCoord, val bearing: Float)
    data class PolylineProjection(
        val distanceAlongMeters: Double,
        val crossTrackMeters: Double,
        val totalLengthMeters: Double,
    )

    /**
     * Exact projection onto a polyline including local tangent direction and signed lateral side.
     *
     * [signedRightOffsetMeters]:
     * - Positive (`> 0`): target lies to the **RIGHT** of the local segment tangent `[a -> b]`.
     * - Negative (`< 0`): target lies to the **LEFT** of the local segment tangent `[a -> b]`.
     * In right-hand traffic (Bosnia & Herzegovina), a bus traveling in direction `[a -> b]`
     * serves stops on the RIGHT side (`signedRightOffsetMeters > 0`).
     */
    data class DetailedPolylineProjection(
        val distanceAlongMeters: Double,
        val crossTrackMeters: Double,
        val totalLengthMeters: Double,
        val projectedCoord: GeoCoord,
        val segmentBearingDeg: Float,
        val signedRightOffsetMeters: Double,
        val segmentVertexIndex: Int,
    )

    fun distanceMeters(a: GeoCoord, b: GeoCoord): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(h), sqrt((1 - h).coerceAtLeast(0.0)))
    }

    fun bearingDegrees(from: GeoCoord, to: GeoCoord): Float {
        val lat1 = Math.toRadians(from.lat)
        val lat2 = Math.toRadians(to.lat)
        val dLon = Math.toRadians(to.lon - from.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    fun angleDifferenceDegrees(a: Float, b: Float): Float {
        val diff = kotlin.math.abs(a - b) % 360f
        return if (diff > 180f) 360f - diff else diff
    }

    fun polylineLength(points: List<GeoCoord>): Double {
        var total = 0.0
        for (i in 0 until points.size - 1) {
            total += distanceMeters(points[i], points[i + 1])
        }
        return total
    }

    fun sampleAtDistance(points: List<GeoCoord>, targetDist: Double): PolylineSample {
        if (points.isEmpty()) return PolylineSample(GeoCoord(44.7722, 17.1910), 0f)
        if (points.size == 1) return PolylineSample(points[0], 0f)

        var traveled = 0.0
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val segLen = distanceMeters(a, b)
            if (traveled + segLen >= targetDist || i == points.lastIndex - 1) {
                val frac = if (segLen > 0.01) ((targetDist - traveled) / segLen).coerceIn(0.0, 1.0) else 0.0
                val lat = a.lat + (b.lat - a.lat) * frac
                val lon = a.lon + (b.lon - a.lon) * frac
                return PolylineSample(GeoCoord(lat, lon), bearingDegrees(a, b))
            }
            traveled += segLen
        }
        return PolylineSample(points.last(), bearingDegrees(points[points.lastIndex - 1], points.last()))
    }

    fun projectOntoPolyline(points: List<GeoCoord>, target: GeoCoord): PolylineProjection {
        val d = projectOntoPolylineDetailed(points, target)
        return PolylineProjection(d.distanceAlongMeters, d.crossTrackMeters, d.totalLengthMeters)
    }

    /**
     * Projects [target] onto [points] using a local tangent-plane ENU frame centered at [target].
     * Always uses the **local** vertex segment `[a -> b]` tangent (never the whole-line chord),
     * so curved streets report exact local heading and left/right carriageway side.
     */
    fun projectOntoPolylineDetailed(points: List<GeoCoord>, target: GeoCoord): DetailedPolylineProjection {
        val totalLen = polylineLength(points)
        if (points.size < 2) {
            val fallback = points.firstOrNull() ?: target
            return DetailedPolylineProjection(
                distanceAlongMeters = 0.0,
                crossTrackMeters = Double.MAX_VALUE,
                totalLengthMeters = totalLen,
                projectedCoord = fallback,
                segmentBearingDeg = 0f,
                signedRightOffsetMeters = 0.0,
                segmentVertexIndex = 0,
            )
        }

        var bestCrossTrack = Double.MAX_VALUE
        var bestAlong = 0.0
        var bestCoord = points.first()
        var bestBearing = 0f
        var bestSignedRight = 0.0
        var bestSegIdx = 0
        var prefixDist = 0.0

        val refLatRad = Math.toRadians(target.lat)
        val metersPerDegLat = 111320.0
        val metersPerDegLon = 111320.0 * cos(refLatRad)

        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val segLen = distanceMeters(a, b)

            val ax = (a.lon - target.lon) * metersPerDegLon
            val ay = (a.lat - target.lat) * metersPerDegLat
            val bx = (b.lon - target.lon) * metersPerDegLon
            val by = (b.lat - target.lat) * metersPerDegLat

            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq > 0.0001) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
            val px = ax + t * dx
            val py = ay + t * dy
            val dist = sqrt(px * px + py * py)

            if (dist < bestCrossTrack) {
                bestCrossTrack = dist
                bestAlong = prefixDist + t * segLen
                bestCoord = GeoCoord(
                    lat = a.lat + (b.lat - a.lat) * t,
                    lon = a.lon + (b.lon - a.lon) * t,
                )
                bestBearing = if (lenSq > 0.0001) bearingDegrees(a, b) else 0f
                // Vector from projected point to target is (-px, -py).
                // Right-hand normal to tangent (dx, dy) in ENU (East=+x, North=+y) is (dy, -dx) / |T|.
                val vx = -px
                val vy = -py
                val tLen = sqrt(lenSq)
                bestSignedRight = if (tLen > 0.0001) (dy * vx - dx * vy) / tLen else 0.0
                bestSegIdx = i
            }
            prefixDist += segLen
        }
        return DetailedPolylineProjection(
            distanceAlongMeters = bestAlong,
            crossTrackMeters = bestCrossTrack,
            totalLengthMeters = totalLen,
            projectedCoord = bestCoord,
            segmentBearingDeg = bestBearing,
            signedRightOffsetMeters = bestSignedRight,
            segmentVertexIndex = bestSegIdx,
        )
    }
}
