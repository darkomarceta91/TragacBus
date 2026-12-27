package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface RouteDao {
    @Query("SELECT * FROM routes_cache ORDER BY code ASC")
    fun observeAllRoutes(): Flow<List<RouteEntity>>

    @Query("SELECT COUNT(*) FROM routes_cache")
    suspend fun getRouteCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(routes: List<RouteEntity>)
}

@Dao
interface StopDao {
    @Query("SELECT * FROM stops_cache ORDER BY name ASC, id ASC")
    fun observeAllStops(): Flow<List<StopEntity>>

    @Query("SELECT COUNT(*) FROM stops_cache")
    suspend fun getStopCount(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(stops: List<StopEntity>)
}
