package com.example.service

import com.example.data.model.DataReliability
import com.example.data.model.GeoCoord
import com.example.data.model.WalkingLeg
import com.example.data.model.WalkingManeuver
import com.example.data.model.WalkingSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Pluggable interface for real street-network pedestrian routing (OSM/Valhalla or alternatives).
 * Never returns fake straight-line geometry pretending to be a street route.
 */
interface WalkingRouteProvider {
    val providerName: String

    suspend fun fetchWalkingRoute(
        from: GeoCoord,
        to: GeoCoord,
        targetIsStop: Boolean,
    ): Result<WalkingLeg>
}

/**
 * Progress snapshot computed strictly against real GPS coordinates and the active walking polyline.
 */
data class WalkingProgressUpdate(
    val distanceToRouteMeters: Double,
    val distanceToEndMeters: Double,
    val remainingDistanceMeters: Double,
    val remainingDurationMinutes: Int,
    val currentManeuverIndex: Int,
    val isOffRoute: Boolean,
    val hasArrived: Boolean,
)

/**
 * Valhalla OpenStreetMap pedestrian routing provider.
 * Uses `polyline6` (1e-6 precision) geometry and maps ONLY real Valhalla maneuvers
 * to concise Serbian/Bosnian instructions without inventing crossings or sidewalks.
 */
class ValhallaWalkingRouteProvider(
    okHttpClient: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val nowMsProvider: () -> Long = System::currentTimeMillis,
    private val minRequestIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
) : WalkingRouteProvider {

    override val providerName: String = "Valhalla (OSM)"

    private val client: OkHttpClient = okHttpClient.newBuilder()
        .connectTimeout(7, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .writeTimeout(7, TimeUnit.SECONDS)
        .build()

    private data class CacheEntry(
        val leg: WalkingLeg,
        val cachedAtMs: Long,
    )

    private val cacheLock = Any()
    private val routeCache = object : LinkedHashMap<String, CacheEntry>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean {
            return size > MAX_CACHE_ENTRIES
        }
    }
    private var lastNetworkCallMs: Long = 0L

    override suspend fun fetchWalkingRoute(
        from: GeoCoord,
        to: GeoCoord,
        targetIsStop: Boolean,
    ): Result<WalkingLeg> = withContext(Dispatchers.IO) {
        val now = nowMsProvider()
        val key = cacheKey(from, to, targetIsStop)

        synchronized(cacheLock) {
            val cached = routeCache[key]
            if (cached != null && (now - cached.cachedAtMs) <= CACHE_TTL_MS) {
                return@withContext Result.success(cached.leg)
            }
            if (lastNetworkCallMs > 0L && (now - lastNetworkCallMs) < minRequestIntervalMs) {
                if (cached != null) {
                    return@withContext Result.success(cached.leg)
                }
                return@withContext Result.failure(IllegalStateException(UNAVAILABLE_MESSAGE))
            }
            lastNetworkCallMs = now
        }

        val requestPayload = buildRequestJson(from, to)
        val request = Request.Builder()
            .url(baseUrl)
            .header("User-Agent", "BL-Bus-Android/1.0")
            .post(requestPayload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException(UNAVAILABLE_MESSAGE)
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) {
                    throw IllegalStateException(UNAVAILABLE_MESSAGE)
                }
                val leg = parseValhallaResponse(
                    jsonString = body,
                    from = from,
                    to = to,
                    targetIsStop = targetIsStop,
                )
                synchronized(cacheLock) {
                    routeCache[key] = CacheEntry(leg, nowMsProvider())
                }
                leg
            }
        }.recoverCatching {
            throw IllegalStateException(UNAVAILABLE_MESSAGE, it)
        }
    }

    fun clearCache() {
        synchronized(cacheLock) {
            routeCache.clear()
            lastNetworkCallMs = 0L
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://valhalla1.openstreetmap.de/route"
        const val UNAVAILABLE_MESSAGE = "Pješačko rutiranje trenutno nije dostupno."
        const val OFF_ROUTE_THRESHOLD_METERS = 45.0
        const val ARRIVED_THRESHOLD_METERS = 25.0
        const val REROUTE_COOLDOWN_MS = 15_000L
        private const val DEFAULT_MIN_INTERVAL_MS = 1_200L
        private const val CACHE_TTL_MS = 15L * 60L * 1000L
        private const val MAX_CACHE_ENTRIES = 64
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun buildRequestJson(from: GeoCoord, to: GeoCoord): String {
            val root = JSONObject()
            val locations = JSONArray().apply {
                put(JSONObject().put("lat", from.lat).put("lon", from.lon))
                put(JSONObject().put("lat", to.lat).put("lon", to.lon))
            }
            root.put("locations", locations)
            root.put("costing", "pedestrian")
            root.put("directions_options", JSONObject().put("units", "km"))
            return root.toString()
        }

        private fun cacheKey(from: GeoCoord, to: GeoCoord, targetIsStop: Boolean): String {
            return String.format(
                Locale.US,
                "%.5f,%.5f->%.5f,%.5f:%d",
                from.lat,
                from.lon,
                to.lat,
                to.lon,
                if (targetIsStop) 1 else 0,
            )
        }

        /**
         * Decodes Valhalla polyline6 encoding (precision 1e-6).
         */
        fun decodePolyline6(encoded: String): List<GeoCoord> {
            if (encoded.isEmpty()) return emptyList()
            val coords = mutableListOf<GeoCoord>()
            var index = 0
            val len = encoded.length
            var lat = 0
            var lon = 0

            while (index < len) {
                var shift = 0
                var result = 0
                var b: Int
                do {
                    if (index >= len) return coords
                    b = encoded[index++].code - 63
                    result = result or ((b and 0x1f) shl shift)
                    shift += 5
                } while (b >= 0x20)
                val dLat = if ((result and 1) != 0) (result shr 1).inv() else result shr 1
                lat += dLat

                shift = 0
                result = 0
                do {
                    if (index >= len) return coords
                    b = encoded[index++].code - 63
                    result = result or ((b and 0x1f) shl shift)
                    shift += 5
                } while (b >= 0x20)
                val dLon = if ((result and 1) != 0) (result shr 1).inv() else result shr 1
                lon += dLon

                coords.add(GeoCoord(lat / 1e6, lon / 1e6))
            }
            return coords
        }

        /**
         * Encodes coordinates into Valhalla polyline6 format (helper useful for tests).
         */
        fun encodePolyline6(coords: List<GeoCoord>): String {
            val out = StringBuilder()
            var lastLat = 0
            var lastLon = 0
            coords.forEach { pt ->
                val lat = (pt.lat * 1e6).roundToInt()
                val lon = (pt.lon * 1e6).roundToInt()
                encodeSigned(lat - lastLat, out)
                encodeSigned(lon - lastLon, out)
                lastLat = lat
                lastLon = lon
            }
            return out.toString()
        }

        private fun encodeSigned(value: Int, out: StringBuilder) {
            var v = if (value < 0) (value shl 1).inv() else value shl 1
            while (v >= 0x20) {
                out.append(((0x20 or (v and 0x1f)) + 63).toChar())
                v = v shr 5
            }
            out.append((v + 63).toChar())
        }

        /**
         * Parses a Valhalla JSON route response into a [WalkingLeg] with genuine OSM geometry
         * and concise Serbian/Bosnian maneuver instructions.
         */
        fun parseValhallaResponse(
            jsonString: String,
            from: GeoCoord,
            to: GeoCoord,
            targetIsStop: Boolean,
        ): WalkingLeg {
            val root = JSONObject(jsonString)
            val trip = root.optJSONObject("trip")
                ?: throw IllegalStateException(UNAVAILABLE_MESSAGE)
            val legs = trip.optJSONArray("legs")
                ?: throw IllegalStateException(UNAVAILABLE_MESSAGE)
            if (legs.length() == 0) throw IllegalStateException(UNAVAILABLE_MESSAGE)

            val legObj = legs.getJSONObject(0)
            val shape = legObj.optString("shape", "")
            val polyline = decodePolyline6(shape)
            if (polyline.size < 2) {
                throw IllegalStateException(UNAVAILABLE_MESSAGE)
            }

            val summary = legObj.optJSONObject("summary") ?: trip.optJSONObject("summary")
            val lengthKm = summary?.optDouble("length", Double.NaN)?.takeIf { !it.isNaN() }
            val timeSec = summary?.optDouble("time", Double.NaN)?.takeIf { !it.isNaN() }

            val distanceMeters = ((lengthKm?.times(1000.0)) ?: GeoMath.polylineLength(polyline))
                .coerceAtLeast(1.0)
            val durationMinutes = ((timeSec?.div(60.0)) ?: (distanceMeters / 80.0))
                .roundToInt()
                .coerceAtLeast(1)

            val rawManeuvers = legObj.optJSONArray("maneuvers")
            val maneuvers = mutableListOf<WalkingManeuver>()
            if (rawManeuvers != null) {
                for (i in 0 until rawManeuvers.length()) {
                    val m = rawManeuvers.optJSONObject(i) ?: continue
                    val type = m.optInt("type", 0)
                    val rawText = m.optString("instruction", "")
                    val mLenMeters = (m.optDouble("length", 0.0) * 1000.0).coerceAtLeast(0.0)
                    val mTimeMin = (m.optDouble("time", 0.0) / 60.0).roundToInt().coerceAtLeast(0)
                    val beginIdx = m.optInt("begin_shape_index", 0).coerceIn(0, polyline.lastIndex)
                    val isLast = (i == rawManeuvers.length() - 1)
                    val translated = mapValhallaManeuver(
                        type = type,
                        rawInstruction = rawText,
                        targetIsStop = targetIsStop,
                        isFinal = isLast,
                    )
                    maneuvers.add(
                        WalkingManeuver(
                            instruction = translated,
                            distanceMeters = mLenMeters,
                            durationMinutes = mTimeMin,
                            type = type,
                            location = polyline[beginIdx],
                        )
                    )
                }
            }

            return WalkingLeg(
                from = from,
                to = to,
                polyline = polyline,
                distanceMeters = distanceMeters,
                durationMinutes = durationMinutes,
                source = WalkingSource.VALHALLA_OSM,
                reliability = DataReliability.VERIFIED,
                maneuvers = maneuvers,
                providerName = "Valhalla (OSM)",
            )
        }

        /**
         * Translates Valhalla maneuver types strictly from actual routing data.
         * Never invents crosswalks/sidewalks — emits "Pređi ulicu" ONLY if Valhalla's own text
         * explicitly mentions a crossing or crosswalk.
         */
        fun mapValhallaManeuver(
            type: Int,
            rawInstruction: String,
            targetIsStop: Boolean,
            isFinal: Boolean,
        ): String {
            val lower = rawInstruction.lowercase(Locale.ROOT)
            if (lower.contains("crosswalk") || lower.contains("cross ")) {
                return "Pređi ulicu"
            }
            // Valhalla maneuver type codes: https://valhalla.github.io/valhalla/api/turn-by-turn/api-reference/
            return when {
                isFinal || type in 4..6 -> if (targetIsStop) "Stigao si do stanice" else "Stigao si do cilja"
                type in 26..27 -> "Uđi na kružni tok"
                type in listOf(9, 10, 11, 18, 20, 23) -> "Skreni desno"
                type in listOf(14, 15, 16, 19, 21, 24) -> "Skreni lijevo"
                type in 12..13 -> "Okreni se"
                else -> "Nastavi pravo"
            }
        }

        /**
         * Evaluates live GPS progress along a verified walking [leg].
         */
        fun evaluateWalkingProgress(
            leg: WalkingLeg,
            userLocation: GeoCoord,
        ): WalkingProgressUpdate {
            val pts = leg.polyline
            if (pts.size < 2) {
                val d = GeoMath.distanceMeters(userLocation, leg.to)
                return WalkingProgressUpdate(
                    distanceToRouteMeters = d,
                    distanceToEndMeters = d,
                    remainingDistanceMeters = d,
                    remainingDurationMinutes = (d / 80.0).roundToInt().coerceAtLeast(if (d <= ARRIVED_THRESHOLD_METERS) 0 else 1),
                    currentManeuverIndex = 0,
                    isOffRoute = d > OFF_ROUTE_THRESHOLD_METERS,
                    hasArrived = d <= ARRIVED_THRESHOLD_METERS,
                )
            }

            val proj = GeoMath.projectOntoPolyline(pts, userLocation)
            val distToEnd = GeoMath.distanceMeters(userLocation, pts.last())
            val remainingDist = (proj.totalLengthMeters - proj.distanceAlongMeters).coerceAtLeast(0.0)
            val remainingMin = if (distToEnd <= ARRIVED_THRESHOLD_METERS) {
                0
            } else {
                (remainingDist / 80.0).roundToInt().coerceAtLeast(1)
            }

            val maneuverIdx = selectCurrentManeuverIndex(leg.maneuvers, userLocation, distToEnd)
            val hasArrived = distToEnd <= ARRIVED_THRESHOLD_METERS
            val isOffRoute = !hasArrived && proj.crossTrackMeters > OFF_ROUTE_THRESHOLD_METERS

            return WalkingProgressUpdate(
                distanceToRouteMeters = proj.crossTrackMeters,
                distanceToEndMeters = distToEnd,
                remainingDistanceMeters = remainingDist,
                remainingDurationMinutes = remainingMin,
                currentManeuverIndex = maneuverIdx,
                isOffRoute = isOffRoute,
                hasArrived = hasArrived,
            )
        }

        private fun selectCurrentManeuverIndex(
            maneuvers: List<WalkingManeuver>,
            userLocation: GeoCoord,
            distToEndMeters: Double,
        ): Int {
            if (maneuvers.isEmpty()) return 0
            if (distToEndMeters <= ARRIVED_THRESHOLD_METERS) return maneuvers.lastIndex
            var bestIdx = 0
            var bestDist = Double.MAX_VALUE
            maneuvers.forEachIndexed { idx, m ->
                val loc = m.location ?: return@forEachIndexed
                val d = GeoMath.distanceMeters(userLocation, loc)
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = idx
                }
            }
            return bestIdx
        }
    }
}
