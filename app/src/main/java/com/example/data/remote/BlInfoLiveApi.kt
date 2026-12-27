package com.example.data.remote

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import retrofit2.http.GET

@JsonClass(generateAdapter = true)
data class BlInfoLiveResponse(
    @Json(name = "status") val status: String? = null,
    @Json(name = "timestamp") val timestamp: Long? = null,
    @Json(name = "count") val count: Int? = null,
    @Json(name = "active_lines") val activeLines: Map<String, Int>? = null,
    @Json(name = "vehicles") val vehicles: List<BlInfoVehicleDto>? = null,
)

@JsonClass(generateAdapter = true)
data class BlInfoVehicleDto(
    @Json(name = "tracker_id") val trackerId: String? = null,
    @Json(name = "line") val line: String? = null,
    @Json(name = "line_id") val lineId: String? = null,
    @Json(name = "route_name") val routeName: String? = null,
    @Json(name = "color") val color: String? = null,
    @Json(name = "slug") val slug: String? = null,
    @Json(name = "category") val category: String? = null,
    @Json(name = "lat") val lat: Double? = null,
    @Json(name = "lon") val lon: Double? = null,
    @Json(name = "bearing") val bearing: Float? = null,
    @Json(name = "timestamp") val timestamp: Long? = null,
)

/**
 * Modular Retrofit contract for the public BLinfo GPS snapshot endpoint.
 * Does NOT send any private cookies, tokens, or authentication headers.
 */
interface BlInfoLiveApi {
    @GET("api/live.php")
    suspend fun fetchLiveVehicles(): BlInfoLiveResponse
}
