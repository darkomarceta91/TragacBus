package com.example.data.model

import androidx.compose.ui.graphics.Color
import com.example.ui.theme.TransitBlue

data class GeoCoord(
    val lat: Double,
    val lon: Double,
)

/**
 * Mirrors a single vehicle record from https://blinfo.eu/api/live.php
 */
data class BusVehicle(
    val trackerId: String,
    val line: String,
    val lineId: String,
    val routeName: String,
    val colorHex: String,
    val slug: String,
    val category: String,
    val lat: Double,
    val lon: Double,
    val bearing: Float?,
    val timestampSec: Long,
    val directionLabel: String? = null,
    val speedKmh: Int? = null,
)

data class LiveBusSnapshot(
    val status: String,
    val timestamp: Long,
    val count: Int,
    val activeLines: List<String>,
    val vehicles: List<BusVehicle>,
    val sourceMode: DataSourceMode,
    val errorMessage: String? = null,
)

/**
 * A single disconnected polyline segment inside a route's `ways` array.
 * Coordinates are stored as [latitude, longitude] pairs without merging segments.
 */
data class RouteWaySegment(
    val segmentId: String,
    val directionHint: String?,
    val points: List<GeoCoord>,
)

/**
 * Physical bus stop. Duplicate names are intentionally preserved because
 * opposite-side stops represent separate physical locations.
 */
data class BusStop(
    val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val lines: List<String>,
    val directionHint: String? = null,
    val scheduledDepartures: Map<String, List<String>> = emptyMap(),
)

/**
 * Catalog-level completeness and verification state for a Banja Luka bus line.
 */
enum class RouteCompleteness {
    VERIFIED,
    PARTIAL,
    UNVERIFIED,
}

data class BusRoute(
    val code: String,
    val name: String,
    val colorHex: String,
    val slug: String,
    val category: String,
    val ways: List<RouteWaySegment>,
    val stops: List<BusStop>,
    val operator: String? = null,
    val group: String? = null,
    val dataSource: String? = null,
    val completeness: RouteCompleteness = RouteCompleteness.VERIFIED,
    val hasGpsCoverage: Boolean = true,
    val officialStopCount: Int? = null,
    val officialDurationMin: Int? = null,
    val timetablePdfUrl: String? = null,
    val reviewNote: String? = null,
)

data class VehicleHistoryPoint(
    val lat: Double,
    val lon: Double,
    val timestampMs: Long,
    val bearing: Float?,
)

/**
 * Honest reliability classification for graph geometry, stop order, directions, and walking paths.
 */
enum class DataReliability {
    VERIFIED,
    INFERRED,
    AMBIGUOUS,
    INVALID,
}

/**
 * User-facing ETA freshness/precision classification.
 */
enum class EtaStatus {
    LIVE_ETA,
    ESTIMATED,
    UNAVAILABLE,
}

enum class EtaConfidence {
    HIGH,
    MEDIUM,
    LOW,
    NONE,
}

/**
 * Map presentation mode persisted locally. Default for new users is 2D.
 */
enum class MapViewMode {
    MODE_2D,
    MODE_3D,
}

/**
 * Controls which bus route lines are drawn on the map.
 * Default for new installations is [SELECTED] to keep the map uncluttered.
 */
enum class LineDisplayMode {
    SELECTED,
    ALL,
}

/**
 * Application visual theme preference persisted locally.
 * Defaults to [DARK] (Midnight Blue) for both existing and new installations.
 */
enum class AppThemeMode {
    LIGHT,
    DARK,
    SYSTEM,
}

/**
 * Distinct domain model for a transit line (separated from concrete vehicles and trips).
 */
data class TransitLine(
    val code: String,
    val name: String,
    val colorHex: String,
    val slug: String,
    val category: String,
    val operator: String? = null,
    val group: String? = null,
    val completeness: RouteCompleteness = RouteCompleteness.VERIFIED,
    val hasGpsCoverage: Boolean = true,
)

/**
 * Alias representing a single physical GPS-tracked vehicle (identified by trackerId).
 */
typealias TransitVehicle = BusVehicle

/**
 * Represents a concrete directional trip run by a specific vehicle along a line.
 */
data class TransitTrip(
    val tripId: String,
    val lineCode: String,
    val vehicleTrackerId: String,
    val directionLabel: String?,
    val isActive: Boolean = true,
)

enum class EtaSource {
    LIVE_GPS_ESTIMATE,
    OFFICIAL_SCHEDULE,
    UNAVAILABLE,
}

enum class StopArrivalStatus {
    APPROACHING_STOP,
    NEEDS_TURNAROUND,
    PLANNED_DEPARTURE,
    PASSED_STOP,
    UNAVAILABLE,
}

data class StopArrival(
    val id: String,
    val lineCode: String,
    val lineColorHex: String,
    val destination: String?,
    val direction: String?,
    val etaMinutes: Int?,
    val scheduledTime: String?,
    val source: EtaSource,
    val trackerId: String? = null,
    val distanceMeters: Double? = null,
    val etaStatus: EtaStatus = when (source) {
        EtaSource.LIVE_GPS_ESTIMATE -> EtaStatus.LIVE_ETA
        EtaSource.OFFICIAL_SCHEDULE -> EtaStatus.ESTIMATED
        EtaSource.UNAVAILABLE -> EtaStatus.UNAVAILABLE
    },
    val isStale: Boolean = false,
    val dataAgeSec: Long? = null,
    val nextAlternativeEtaMinutes: Int? = null,
    val nextAlternativeTrackerId: String? = null,
    val requiresTurnaround: Boolean = false,
    val turnaroundStopName: String? = null,
    val turnaroundEtaMinutes: Int? = null,
    val directionStatusNote: String? = null,
    val arrivalStatus: StopArrivalStatus = when {
        requiresTurnaround -> StopArrivalStatus.NEEDS_TURNAROUND
        source == EtaSource.LIVE_GPS_ESTIMATE && !isStale && etaMinutes != null -> StopArrivalStatus.APPROACHING_STOP
        source == EtaSource.OFFICIAL_SCHEDULE -> StopArrivalStatus.PLANNED_DEPARTURE
        else -> StopArrivalStatus.UNAVAILABLE
    },
    val originTerminalName: String? = null,
    val plannedDepartureTime: String? = null,
    val minutesUntilTerminalDeparture: Long? = null,
    val isPlannedDeparture: Boolean = source == EtaSource.OFFICIAL_SCHEDULE,
    val scheduleServiceDayType: ServiceDayType? = null,
    val scheduleRegime: ScheduleRegime? = null,
    val etaConfidence: EtaConfidence = when {
        source == EtaSource.LIVE_GPS_ESTIMATE && !isStale && etaStatus == EtaStatus.LIVE_ETA -> EtaConfidence.HIGH
        source == EtaSource.LIVE_GPS_ESTIMATE && !isStale && etaStatus == EtaStatus.ESTIMATED -> EtaConfidence.MEDIUM
        else -> EtaConfidence.NONE
    },
    val isLowConfidence: Boolean = false,
    val isApproximate: Boolean = source == EtaSource.LIVE_GPS_ESTIMATE,
    val hasPassedStop: Boolean = false,
)

enum class ArrivalSortMode {
    BY_TIME,
    BY_LINE,
}

/**
 * Real-time reliability status for an actively tracked bus or stop vehicle row.
 */
enum class LiveTrackingStatus {
    LIVE,
    STALE_DATA,
    PASSED_STOP,
    VEHICLE_UNAVAILABLE,
}

/**
 * Recovery lookup result shown after a tracked bus has reliably passed the user's physical stop.
 * Strictly separates any separate LIVE approaching vehicle from a planned 2026 schedule departure.
 */
data class NextDepartureRecovery(
    val lineCode: String,
    val stopId: String,
    val stopName: String,
    val plannedDepartureTime: String? = null,
    val originTerminalName: String? = null,
    val destinationTerminalName: String? = null,
    val minutesUntilDeparture: Long? = null,
    val isSameDay: Boolean = true,
    val liveCandidate: TrackedBusArrival? = null,
    val note: String? = null,
)

/**
 * Concrete GPS-tracked vehicle evaluated strictly against a specific physical [BusStop].
 * Multiple buses on the same line are always represented as separate entries by [trackerId].
 */
data class TrackedBusArrival(
    val vehicle: BusVehicle,
    val trackerId: String = vehicle.trackerId,
    val lineCode: String,
    val lineColorHex: String,
    val directionLabel: String?,
    val etaMinutes: Int?,
    val distanceMeters: Double?,
    val source: EtaSource,
    val etaStatus: EtaStatus,
    val dataAgeSec: Long?,
    val isStale: Boolean,
    val trackingStatus: LiveTrackingStatus,
    val isApproachingStop: Boolean,
    val statusNote: String? = null,
    val requiresTurnaround: Boolean = false,
    val turnaroundStopName: String? = null,
    val turnaroundEtaMinutes: Int? = null,
    val arrivalStatus: StopArrivalStatus = when {
        requiresTurnaround -> StopArrivalStatus.NEEDS_TURNAROUND
        !isStale && source == EtaSource.LIVE_GPS_ESTIMATE && etaMinutes != null -> StopArrivalStatus.APPROACHING_STOP
        else -> StopArrivalStatus.UNAVAILABLE
    },
    val originTerminalName: String? = null,
    val plannedDepartureTime: String? = null,
    val minutesUntilTerminalDeparture: Long? = null,
    val isPlannedDeparture: Boolean = false,
    val scheduleServiceDayType: ServiceDayType? = null,
    val scheduleRegime: ScheduleRegime? = null,
    val etaConfidence: EtaConfidence = when {
        !isStale && source == EtaSource.LIVE_GPS_ESTIMATE && etaStatus == EtaStatus.LIVE_ETA -> EtaConfidence.HIGH
        !isStale && source == EtaSource.LIVE_GPS_ESTIMATE && etaStatus == EtaStatus.ESTIMATED -> EtaConfidence.MEDIUM
        else -> EtaConfidence.NONE
    },
    val isLowConfidence: Boolean = false,
    val hasPassedStop: Boolean = false,
)

/**
 * All genuinely connected buses serving one line at a specific physical [BusStop].
 */
data class StopLineGroup(
    val lineCode: String,
    val lineName: String,
    val lineColorHex: String,
    val directionLabel: String?,
    val scheduledTime: String? = null,
    val buses: List<TrackedBusArrival> = emptyList(),
    val staleVehicleCount: Int = 0,
    val hasActiveVehicles: Boolean = buses.isNotEmpty(),
    val arrivalStatus: StopArrivalStatus = when {
        buses.any { !it.isStale && !it.requiresTurnaround && it.arrivalStatus == StopArrivalStatus.APPROACHING_STOP } ->
            StopArrivalStatus.APPROACHING_STOP
        buses.any { !it.isStale && it.requiresTurnaround } ->
            StopArrivalStatus.NEEDS_TURNAROUND
        !scheduledTime.isNullOrBlank() ->
            StopArrivalStatus.PLANNED_DEPARTURE
        else ->
            StopArrivalStatus.UNAVAILABLE
    },
    val originTerminalName: String? = null,
    val plannedDepartureTime: String? = null,
    val minutesUntilTerminalDeparture: Long? = null,
    val statusNote: String? = null,
) {
    val bestEtaMinutes: Int?
        get() = buses.filter { !it.requiresTurnaround && !it.isStale }.mapNotNull { it.etaMinutes }.minOrNull()
}

/**
 * State for active live tracking of a concrete vehicle relative to a chosen boarding/target stop.
 * Shared by both "Prati putovanje" and "Prati ovaj autobus" modes.
 */
data class ActiveBusTrackingState(
    val trackerId: String?,
    val lineCode: String,
    val lineName: String,
    val lineColorHex: String,
    val stop: BusStop,
    val vehicle: BusVehicle?,
    val directionLabel: String?,
    val distanceMeters: Double?,
    val etaMinutes: Int?,
    val etaSource: EtaSource,
    val etaStatus: EtaStatus,
    val dataAgeSec: Long?,
    val trackingStatus: LiveTrackingStatus,
    val isApproachingStop: Boolean,
    val userDistanceToStopMeters: Double?,
    val isUserLocationAvailable: Boolean,
    val isUserLocationStale: Boolean,
    val lastUpdatedEpochSec: Long?,
    val statusNote: String? = null,
    val journeyId: String? = null,
    val isFromJourney: Boolean = false,
    val requiresTurnaround: Boolean = false,
    val turnaroundStopName: String? = null,
    val hasPassedStop: Boolean = false,
    val isLowConfidence: Boolean = false,
    val etaConfidence: EtaConfidence = EtaConfidence.NONE,
    val nextDepartureRecovery: NextDepartureRecovery? = null,
)

enum class DataSourceMode {
    MOCK_DEV,
    BLINFO_LIVE,
}

enum class MapTileStyle {
    CARTO_POSITRON,
    OSM_STANDARD,
}

data class LocationState(
    val hasPermission: Boolean = false,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyMeters: Float? = null,
    val bearing: Float? = null,
    val timestampMs: Long = 0L,
    val isTrackingEnabled: Boolean = false,
    val isGpsEnabled: Boolean = true,
)

fun parseHexColor(hex: String?, fallback: Color = TransitBlue): Color {
    if (hex.isNullOrBlank()) return fallback
    return try {
        val cleaned = hex.trim().removePrefix("#")
        val value = when (cleaned.length) {
            6 -> 0xFF000000 or cleaned.toLong(16)
            8 -> cleaned.toLong(16)
            else -> return fallback
        }
        Color(value.toInt())
    } catch (_: IllegalArgumentException) {
        fallback
    }
}

fun parseHexColorInt(hex: String?, fallback: Int = 0xFF1664B9.toInt()): Int {
    if (hex.isNullOrBlank()) return fallback
    return try {
        android.graphics.Color.parseColor(if (hex.startsWith("#")) hex else "#$hex")
    } catch (_: IllegalArgumentException) {
        fallback
    }
}
