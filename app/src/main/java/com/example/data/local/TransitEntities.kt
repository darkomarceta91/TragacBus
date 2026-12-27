package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "routes_cache")
data class RouteEntity(
    @PrimaryKey val code: String,
    val name: String,
    val colorHex: String,
    val slug: String,
    val category: String,
    val waysJson: String,
    val updatedAtMs: Long,
    val operator: String? = null,
    val lineGroup: String? = null,
    val dataSource: String? = null,
    val completenessStatus: String = "VERIFIED",
    val hasGpsCoverage: Boolean = true,
    val officialStopCount: Int? = null,
    val officialDurationMin: Int? = null,
    val timetablePdfUrl: String? = null,
    val reviewNote: String? = null,
)

@Entity(tableName = "stops_cache")
data class StopEntity(
    @PrimaryKey val id: String,
    val name: String,
    val lat: Double,
    val lon: Double,
    val linesCsv: String,
    val directionHint: String?,
    val schedulesJson: String,
    val updatedAtMs: Long,
)
