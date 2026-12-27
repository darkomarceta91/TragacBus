package com.example.service

import android.content.Context
import com.example.data.BanjaLukaSeedData
import com.example.data.local.RouteDao
import com.example.data.local.RouteEntity
import com.example.data.local.StopDao
import com.example.data.local.StopEntity
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.GeoCoord
import com.example.data.model.RouteCompleteness
import com.example.data.model.RouteWaySegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class RouteService(
    private val context: Context,
    private val routeDao: RouteDao,
    private val stopDao: StopDao,
) {
    /**
     * Reactive stream of routes hydrated with their matching physical stops.
     * Does not deduplicate stops by name and does not assume sorted stop order.
     */
    val routesFlow: Flow<List<BusRoute>> =
        combine(routeDao.observeAllRoutes(), stopDao.observeAllStops()) { routeEntities, stopEntities ->
            val stops = stopEntities.map { it.toDomain() }
            routeEntities
                .map { entity ->
                    val normalizedCode = entity.code.trim().uppercase()
                    val routeStops = stops.filter { stop ->
                        stop.lines.any { it.trim().uppercase() == normalizedCode }
                    }
                    entity.toDomain(routeStops)
                }
                .sortedWith(routeCodeComparator)
        }

    val stopsFlow: Flow<List<BusStop>> =
        stopDao.observeAllStops().let { flow ->
            combine(flow) { array -> array[0].map { it.toDomain() } }
        }

    suspend fun ensureSeeded() = withContext(Dispatchers.IO) {
        // Re-seed automatically if empty OR if cache still holds the older 5-line / 99-stop dataset
        if (stopDao.getStopCount() < 200 || routeDao.getRouteCount() < 24) {
            val loaded = loadOsmRoutesFromAssets()
            val now = System.currentTimeMillis()
            if (loaded != null) {
                stopDao.insertAll(loaded.second.map { it.toEntity(now) })
                routeDao.insertAll(loaded.first.map { it.toEntity(now) })
            } else {
                val stops = BanjaLukaSeedData.buildStops()
                val routes = BanjaLukaSeedData.buildRoutes(stops)
                stopDao.insertAll(stops.map { it.toEntity(now) })
                routeDao.insertAll(routes.map { it.toEntity(now) })
            }
        }
    }

    private fun loadOsmRoutesFromAssets(): Pair<List<BusRoute>, List<BusStop>>? {
        return try {
            val jsonText = context.assets.open("bl_routes_osm.json").bufferedReader().use { it.readText() }
            val root = JSONObject(jsonText)

            val stopsArr = root.getJSONArray("stops")
            val stops = mutableListOf<BusStop>()
            for (i in 0 until stopsArr.length()) {
                val obj = stopsArr.getJSONObject(i)
                val linesArr = obj.optJSONArray("lines") ?: JSONArray()
                val lines = buildList {
                    for (j in 0 until linesArr.length()) {
                        linesArr.optString(j).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
                stops.add(
                    BusStop(
                        id = obj.getString("id"),
                        name = obj.getString("name"),
                        lat = obj.getDouble("lat"),
                        lon = obj.getDouble("lon"),
                        lines = lines,
                        directionHint = obj.optString("directionHint").takeIf { it.isNotBlank() && it != "null" },
                        scheduledDepartures = emptyMap(),
                    )
                )
            }

            val routesArr = root.getJSONArray("routes")
            val routes = mutableListOf<BusRoute>()
            for (i in 0 until routesArr.length()) {
                val obj = routesArr.getJSONObject(i)
                val code = obj.getString("code")
                val waysArr = obj.optJSONArray("ways") ?: JSONArray()
                val segments = mutableListOf<RouteWaySegment>()
                for (w in 0 until waysArr.length()) {
                    val segObj = waysArr.getJSONObject(w)
                    val ptsArr = segObj.optJSONArray("points") ?: JSONArray()
                    val coords = buildList {
                        for (p in 0 until ptsArr.length()) {
                            val pair = ptsArr.optJSONArray(p) ?: continue
                            if (pair.length() >= 2) {
                                // Asset stores [latitude, longitude] matching BLinfo JSON convention
                                add(GeoCoord(lat = pair.getDouble(0), lon = pair.getDouble(1)))
                            }
                        }
                    }
                    if (coords.size >= 2) {
                        segments.add(
                            RouteWaySegment(
                                segmentId = segObj.optString("segmentId", "${code}_osm_$w"),
                                directionHint = segObj.optString("directionHint").takeIf { it.isNotBlank() && it != "null" },
                                points = coords,
                            )
                        )
                    }
                }
                val completeness = parseCompleteness(
                    obj.optString("completenessStatus")
                        .ifBlank { obj.optString("dataReliability") }
                )
                routes.add(
                    BusRoute(
                        code = code,
                        name = obj.getString("name"),
                        colorHex = obj.getString("color"),
                        slug = obj.optString("slug", "linija-$code"),
                        category = obj.optString("category", "urban"),
                        ways = segments,
                        stops = stops.filter { stop ->
                            val normalizedCode = code.trim().uppercase()
                            stop.lines.any { it.trim().uppercase() == normalizedCode }
                        },
                        operator = obj.optString("operator").takeIf { it.isNotBlank() && it != "null" },
                        group = obj.optString("group").takeIf { it.isNotBlank() && it != "null" },
                        dataSource = obj.optString("dataSource").takeIf { it.isNotBlank() && it != "null" },
                        completeness = completeness,
                        hasGpsCoverage = obj.optBoolean("hasGpsCoverage", true),
                        officialStopCount = obj.optInt("officialStopCount", 0).takeIf { it > 0 },
                        officialDurationMin = obj.optInt("officialDurationMin", 0).takeIf { it > 0 },
                        timetablePdfUrl = obj.optString("timetablePdfUrl").takeIf { it.isNotBlank() && it != "null" },
                        reviewNote = obj.optString("reviewNote").takeIf { it.isNotBlank() && it != "null" },
                    )
                )
            }
            routes.sortedWith(routeCodeComparator) to stops
        } catch (_: Exception) {
            null
        }
    }

    private fun BusStop.toEntity(nowMs: Long): StopEntity {
        val schedObj = JSONObject()
        scheduledDepartures.forEach { (line, times) ->
            schedObj.put(line, JSONArray(times))
        }
        return StopEntity(
            id = id,
            name = name,
            lat = lat,
            lon = lon,
            linesCsv = lines.joinToString(","),
            directionHint = directionHint,
            schedulesJson = schedObj.toString(),
            updatedAtMs = nowMs,
        )
    }

    private fun StopEntity.toDomain(): BusStop {
        val schedMap = mutableMapOf<String, List<String>>()
        if (schedulesJson.isNotBlank()) {
            val obj = JSONObject(schedulesJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val line = keys.next()
                val arr = obj.optJSONArray(line) ?: continue
                val list = buildList {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
                if (list.isNotEmpty()) schedMap[line] = list
            }
        }
        return BusStop(
            id = id,
            name = name,
            lat = lat,
            lon = lon,
            lines = linesCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() },
            directionHint = directionHint,
            scheduledDepartures = schedMap,
        )
    }

    private fun BusRoute.toEntity(nowMs: Long): RouteEntity {
        val waysArray = JSONArray()
        ways.forEach { segment ->
            val segObj = JSONObject().apply {
                put("segmentId", segment.segmentId)
                put("directionHint", segment.directionHint ?: "")
                val pts = JSONArray()
                segment.points.forEach { coord ->
                    pts.put(JSONArray().apply {
                        put(coord.lat)
                        put(coord.lon)
                    })
                }
                put("points", pts)
            }
            waysArray.put(segObj)
        }
        return RouteEntity(
            code = code,
            name = name,
            colorHex = colorHex,
            slug = slug,
            category = category,
            waysJson = waysArray.toString(),
            updatedAtMs = nowMs,
            operator = operator,
            lineGroup = group,
            dataSource = dataSource,
            completenessStatus = completeness.name,
            hasGpsCoverage = hasGpsCoverage,
            officialStopCount = officialStopCount,
            officialDurationMin = officialDurationMin,
            timetablePdfUrl = timetablePdfUrl,
            reviewNote = reviewNote,
        )
    }

    private fun RouteEntity.toDomain(stops: List<BusStop>): BusRoute {
        val segments = mutableListOf<RouteWaySegment>()
        if (waysJson.isNotBlank()) {
            val waysArray = JSONArray(waysJson)
            for (i in 0 until waysArray.length()) {
                val segObj = waysArray.getJSONObject(i)
                val ptsArr = segObj.optJSONArray("points") ?: JSONArray()
                val coords = buildList {
                    for (j in 0 until ptsArr.length()) {
                        val pair = ptsArr.optJSONArray(j) ?: continue
                        if (pair.length() >= 2) {
                            add(GeoCoord(lat = pair.getDouble(0), lon = pair.getDouble(1)))
                        }
                    }
                }
                if (coords.size >= 2) {
                    segments.add(
                        RouteWaySegment(
                            segmentId = segObj.optString("segmentId", "${code}_seg_$i"),
                            directionHint = segObj.optString("directionHint").takeIf { it.isNotBlank() },
                            points = coords,
                        )
                    )
                }
            }
        }
        return BusRoute(
            code = code,
            name = name,
            colorHex = colorHex,
            slug = slug,
            category = category,
            ways = segments,
            stops = stops,
            operator = operator,
            group = lineGroup,
            dataSource = dataSource,
            completeness = parseCompleteness(completenessStatus),
            hasGpsCoverage = hasGpsCoverage,
            officialStopCount = officialStopCount,
            officialDurationMin = officialDurationMin,
            timetablePdfUrl = timetablePdfUrl,
            reviewNote = reviewNote,
        )
    }

    private fun parseCompleteness(raw: String?): RouteCompleteness = when (raw?.trim()?.uppercase()) {
        "VERIFIED" -> RouteCompleteness.VERIFIED
        "PARTIAL" -> RouteCompleteness.PARTIAL
        "UNVERIFIED" -> RouteCompleteness.UNVERIFIED
        else -> RouteCompleteness.VERIFIED
    }

    companion object {
        val routeCodeComparator: Comparator<BusRoute> = compareBy(
            { it.code.takeWhile { ch -> ch.isDigit() }.toIntOrNull() ?: Int.MAX_VALUE },
            { it.code.dropWhile { ch -> ch.isDigit() } },
            { it.code },
        )
    }
}
