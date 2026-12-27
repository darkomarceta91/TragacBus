package com.example.ui.map

import com.example.data.model.GeoCoord
import com.example.data.model.JourneyOption
import com.example.data.model.WalkingLeg
import kotlin.math.roundToInt

/**
 * Pure, testable geographic bounding-box helper for framing a complete selected journey
 * on the MapLibre camera.
 *
 * Design guarantees:
 * - Never includes the approaching/selected bus location (which can be km away at another terminal).
 * - Always converts GeoJSON coordinates strictly from `[longitude, latitude]` to `GeoCoord(lat, lon)`.
 * - Rejects null, NaN, Infinite, (0.0, 0.0), swapped `(lon, lat)`, and out-of-city coordinates.
 * - Computes safe camera padding clamped to viewport dimensions so short screens never collapse/invert.
 * - Clamps computed zoom to avoid extreme zoom-ins on short walks or city-wide zoom-outs.
 */
object RouteBoundsCalculator {
    const val MIN_BL_LAT = 44.55
    const val MAX_BL_LAT = 44.98
    const val MIN_BL_LON = 16.90
    const val MAX_BL_LON = 17.45

    const val MIN_ROUTE_ZOOM = 11.2
    const val MAX_ROUTE_ZOOM = 16.8
    const val SINGLE_POINT_ZOOM = 15.6

    data class RouteBoundsResult(
        val points: List<GeoCoord>,
        val missingSegments: List<String> = emptyList(),
        val skippedInvalidCount: Int = 0,
    )

    data class SafePaddingPx(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    fun isValidBanjaLukaLatLng(lat: Double, lon: Double): Boolean {
        if (!lat.isFinite() || !lon.isFinite()) return false
        if (lat == 0.0 && lon == 0.0) return false
        return lat in MIN_BL_LAT..MAX_BL_LAT && lon in MIN_BL_LON..MAX_BL_LON
    }

    fun isValidBanjaLukaCoord(coord: GeoCoord?): Boolean {
        if (coord == null) return false
        return isValidBanjaLukaLatLng(coord.lat, coord.lon)
    }

    /**
     * Converts GeoJSON LineString positions (`[longitude, latitude]`) into validated [GeoCoord]s.
     */
    fun extractValidGeoJsonLineString(positions: List<List<Double>>): List<GeoCoord> {
        val result = ArrayList<GeoCoord>(positions.size)
        for (pos in positions) {
            if (pos.size < 2) continue
            val lon = pos[0]
            val lat = pos[1]
            if (isValidBanjaLukaLatLng(lat, lon)) {
                result.add(GeoCoord(lat = lat, lon = lon))
            }
        }
        return result
    }

    /**
     * Converts GeoJSON MultiLineString positions (`[[[longitude, latitude], ...], ...]`)
     * into validated [GeoCoord]s.
     */
    fun extractValidGeoJsonMultiLineString(lines: List<List<List<Double>>>): List<GeoCoord> {
        val result = ArrayList<GeoCoord>()
        for (line in lines) {
            result.addAll(extractValidGeoJsonLineString(line))
        }
        return result
    }

    /**
     * Filters any raw list of [GeoCoord]s to unique valid Banja Luka coordinates.
     */
    fun filterValidDistinct(raw: List<GeoCoord>): Pair<List<GeoCoord>, Int> {
        val seen = HashSet<Long>(raw.size)
        val out = ArrayList<GeoCoord>(raw.size)
        var skipped = 0
        for (pt in raw) {
            if (!isValidBanjaLukaCoord(pt)) {
                skipped++
                continue
            }
            // Quantize to ~1e-6 deg (~0.11m) to avoid degenerate duplicates in bounds builder
            val key = ((pt.lat * 1_000_000.0).roundToInt().toLong() shl 32) xor
                ((pt.lon * 1_000_000.0).roundToInt().toLong() and 0xFFFF_FFFFL)
            if (seen.add(key)) {
                out.add(pt)
            }
        }
        return out to skipped
    }

    /**
     * Builds the complete geographic point set for an active [JourneyOption]:
     * - Real journey origin ([effectiveOrigin]: GPS, manual stop, or Boska fallback)
     * - Walk to first boarding stop (`walkToStopLeg` preferred, else `option.walkToBoarding`)
     * - Every bus leg polyline (or boarding/alighting stop fallback, logged in `missingSegments`)
     * - Every transfer stop pair & transfer walking polyline
     * - Walk from final alighting stop (`walkToDestLeg` preferred, else `option.walkFromAlighting`)
     * - Final [destination] coordinate
     *
     * Intentionally EXCLUDES any live bus/vehicle coordinate.
     */
    fun computeCompleteJourneyPoints(
        option: JourneyOption,
        effectiveOrigin: GeoCoord?,
        destination: GeoCoord?,
        walkToStopLeg: WalkingLeg? = null,
        walkToDestLeg: WalkingLeg? = null,
    ): RouteBoundsResult {
        val raw = ArrayList<GeoCoord>(64)
        val missingSegments = mutableListOf<String>()

        fun addIfPresent(coord: GeoCoord?, segmentLabel: String? = null) {
            if (coord == null) return
            if (isValidBanjaLukaCoord(coord)) {
                raw.add(coord)
            } else if (segmentLabel != null) {
                missingSegments.add(segmentLabel)
            }
        }

        fun addPolyline(polyline: List<GeoCoord>, segmentLabel: String): Boolean {
            val valid = polyline.filter(::isValidBanjaLukaCoord)
            if (valid.size >= 2) {
                raw.addAll(valid)
                return true
            }
            if (valid.size == 1) {
                raw.add(valid.first())
            }
            missingSegments.add(segmentLabel)
            return false
        }

        // 1. Real user origin
        addIfPresent(effectiveOrigin, "origin")

        // 2. Walking segment from origin to first boarding stop
        val walkStartPoly = walkToStopLeg?.polyline?.takeIf { it.size >= 2 }
            ?: option.walkToBoarding.polyline
        if (walkStartPoly.size >= 2) {
            addPolyline(walkStartPoly, "walk_to_boarding")
        } else if (option.walkToBoarding.distanceMeters > 20.0) {
            missingSegments.add("walk_to_boarding")
        }

        // 3. All bus legs & explicit boarding/alighting stops
        if (option.legs.isNotEmpty()) {
            option.legs.forEachIndexed { idx, leg ->
                addIfPresent(GeoCoord(leg.boardingStop.lat, leg.boardingStop.lon), "leg_${idx}_${leg.lineCode}_board")
                addIfPresent(GeoCoord(leg.alightingStop.lat, leg.alightingStop.lon), "leg_${idx}_${leg.lineCode}_alight")
                if (leg.routePolyline.size >= 2) {
                    addPolyline(leg.routePolyline, "leg_${idx}_${leg.lineCode}_polyline")
                } else {
                    missingSegments.add("leg_${idx}_${leg.lineCode}_polyline")
                }
            }
        } else {
            addIfPresent(GeoCoord(option.boardingStop.lat, option.boardingStop.lon), "boarding_stop")
            addIfPresent(GeoCoord(option.alightingStop.lat, option.alightingStop.lon), "alighting_stop")
            missingSegments.add("bus_legs_empty")
        }

        // 4. All transfer stops & walking polylines
        option.transfers.forEachIndexed { idx, transfer ->
            addIfPresent(GeoCoord(transfer.fromStop.lat, transfer.fromStop.lon), "transfer_${idx}_from")
            addIfPresent(GeoCoord(transfer.toStop.lat, transfer.toStop.lon), "transfer_${idx}_to")
            if (transfer.walkingLeg.polyline.size >= 2) {
                addPolyline(transfer.walkingLeg.polyline, "transfer_${idx}_walk")
            } else if (transfer.walkingLeg.distanceMeters > 20.0) {
                missingSegments.add("transfer_${idx}_walk")
            }
        }

        // 5. Final walking segment from alighting stop to destination
        val walkEndPoly = walkToDestLeg?.polyline?.takeIf { it.size >= 2 }
            ?: option.walkFromAlighting.polyline
        if (walkEndPoly.size >= 2) {
            addPolyline(walkEndPoly, "walk_to_destination")
        } else if (option.walkFromAlighting.distanceMeters > 20.0) {
            missingSegments.add("walk_to_destination")
        }

        // 6. Final destination coordinate
        addIfPresent(destination, "destination")

        val (distinctValid, skippedCount) = filterValidDistinct(raw)
        return RouteBoundsResult(
            points = distinctValid,
            missingSegments = missingSegments.distinct(),
            skippedInvalidCount = skippedCount,
        )
    }

    /**
     * Clamps requested screen-space padding so MapLibre never receives inverted or degenerate
     * padding on compact phones, landscape layouts, or split-screen windows.
     */
    fun computeSafePaddingPx(
        viewportWidthPx: Int,
        viewportHeightPx: Int,
        topPx: Int,
        bottomPx: Int,
        sidePx: Int,
    ): SafePaddingPx {
        val safeW = viewportWidthPx.coerceAtLeast(1)
        val safeH = viewportHeightPx.coerceAtLeast(1)

        val maxSideTotal = (safeW * 0.45f).roundToInt().coerceAtLeast(0)
        val clampedSide = sidePx.coerceAtLeast(0).coerceAtMost(maxSideTotal / 2)

        val maxVerticalTotal = (safeH * 0.72f).roundToInt().coerceAtLeast(0)
        val reqTop = topPx.coerceAtLeast(0)
        val reqBottom = bottomPx.coerceAtLeast(0)
        val reqTotal = reqTop + reqBottom
        val (clampedTop, clampedBottom) = if (reqTotal > maxVerticalTotal && reqTotal > 0) {
            val scale = maxVerticalTotal.toFloat() / reqTotal.toFloat()
            (reqTop * scale).roundToInt() to (reqBottom * scale).roundToInt()
        } else {
            reqTop to reqBottom
        }

        return SafePaddingPx(
            left = clampedSide,
            top = clampedTop,
            right = clampedSide,
            bottom = clampedBottom,
        )
    }

    /**
     * Clamps MapLibre-computed zoom to sensible urban transit limits so short routes
     * never zoom excessively into a single building and wide routes stay readable.
     */
    fun clampRouteZoom(zoom: Double, distinctPointCount: Int): Double {
        if (distinctPointCount < 2 || !zoom.isFinite()) return SINGLE_POINT_ZOOM
        return zoom.coerceIn(MIN_ROUTE_ZOOM, MAX_ROUTE_ZOOM)
    }

    /**
     * Returns true when the bounding box spans essentially zero area (< ~15m in both axes).
     */
    fun isDegenerateBounds(points: List<GeoCoord>): Boolean {
        if (points.size < 2) return true
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (pt in points) {
            if (pt.lat < minLat) minLat = pt.lat
            if (pt.lat > maxLat) maxLat = pt.lat
            if (pt.lon < minLon) minLon = pt.lon
            if (pt.lon > maxLon) maxLon = pt.lon
        }
        return (maxLat - minLat) < 0.00014 && (maxLon - minLon) < 0.00018
    }
}
