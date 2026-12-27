package com.example

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.BlBusDatabase
import com.example.data.model.ArrivalSortMode
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.DataReliability
import com.example.data.model.EtaSource
import com.example.data.model.GeoCoord
import com.example.data.model.LiveTrackingStatus
import com.example.data.model.RouteCompleteness
import com.example.data.model.RouteWaySegment
import com.example.data.remote.BlInfoLiveApi
import com.example.data.remote.BlInfoLiveResponse
import com.example.service.ArrivalEstimationService
import com.example.service.BlInfoLiveBusService
import com.example.service.GeoMath
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.RouteAnalysisService
import com.example.service.RouteDiagnosticsService
import com.example.service.RouteService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.VehicleDirectionStatus
import com.example.service.WalkingDirectionsService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FinalValidationRobolectricTest {

    private fun openSeededDatabase(dbName: String): Pair<BlBusDatabase, RouteService> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase(dbName)
        val db = Room.databaseBuilder(context, BlBusDatabase::class.java, dbName)
            .addMigrations(BlBusDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        val routeService = RouteService(context, db.routeDao(), db.stopDao())
        return db to routeService
    }

    private fun buildPlanner(nowSec: Long = 1_798_138_418L): JourneyPlannerService {
        val walk = WalkingDirectionsService()
        val graph = TransitGraphService()
        val arrival = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
        return JourneyPlannerService(
            routeAnalysisService = RouteAnalysisService(),
            stopMatchingService = StopMatchingService(),
            walkingDirectionsService = walk,
            arrivalEstimationService = arrival,
            transitGraphService = graph,
            transferDiscoveryService = TransferDiscoveryService(walk),
            journeyScoringService = JourneyScoringService(),
        )
    }

    @Test
    fun `room migration v2 to v3 preserves existing cached rows and upgrades schema cleanly`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "test_blbus_migration_v2_v3.db"
        context.deleteDatabase(dbName)
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()

        // Create authentic v2 SQLite schema with pre-existing legacy rows
        val rawDb = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `routes_cache` (
                `code` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `colorHex` TEXT NOT NULL,
                `slug` TEXT NOT NULL,
                `category` TEXT NOT NULL,
                `waysJson` TEXT NOT NULL,
                `updatedAtMs` INTEGER NOT NULL,
                PRIMARY KEY(`code`)
            )
            """.trimIndent()
        )
        rawDb.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `stops_cache` (
                `id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `lat` REAL NOT NULL,
                `lon` REAL NOT NULL,
                `linesCsv` TEXT NOT NULL,
                `directionHint` TEXT,
                `schedulesJson` TEXT NOT NULL,
                `updatedAtMs` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        rawDb.execSQL(
            """
            INSERT INTO routes_cache (code, name, colorHex, slug, category, waysJson, updatedAtMs)
            VALUES ('13', 'Lazarevo - Obilićevo', '#E53935', 'linija-13', 'urban', '[]', 1700000000000)
            """.trimIndent()
        )
        rawDb.execSQL(
            """
            INSERT INTO routes_cache (code, name, colorHex, slug, category, waysJson, updatedAtMs)
            VALUES ('USER_KEEP', 'Saved custom route', '#123456', 'saved-custom', 'urban', '[]', 1700000000001)
            """.trimIndent()
        )
        rawDb.execSQL(
            """
            INSERT INTO stops_cache (id, name, lat, lon, linesCsv, directionHint, schedulesJson, updatedAtMs)
            VALUES ('user_stop_keep', 'Test Saved Stop', 44.7722, 17.1910, '13', NULL, '{}', 1700000000002)
            """.trimIndent()
        )
        rawDb.version = 2
        rawDb.close()

        // Open with Room v3 + MIGRATION_2_3 (NO destructive fallback!)
        val migratedDb = Room.databaseBuilder(context, BlBusDatabase::class.java, dbName)
            .addMigrations(BlBusDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        try {
            val routesBeforeReseed = migratedDb.routeDao().observeAllRoutes().first()
            val stopsBeforeReseed = migratedDb.stopDao().observeAllStops().first()

            // Existing v2 rows must survive migration untouched
            assertEquals(2, routesBeforeReseed.size)
            val savedRoute = routesBeforeReseed.first { it.code == "USER_KEEP" }
            assertEquals("Saved custom route", savedRoute.name)
            assertEquals("VERIFIED", savedRoute.completenessStatus)
            assertTrue(savedRoute.hasGpsCoverage)
            assertNull(savedRoute.operator)

            assertEquals(1, stopsBeforeReseed.size)
            assertEquals("user_stop_keep", stopsBeforeReseed.first().id)

            // Now simulate first launch after upgrade: ensureSeeded() expands 2->24+ without wiping existing rows
            val routeService = RouteService(context, migratedDb.routeDao(), migratedDb.stopDao())
            routeService.ensureSeeded()
            assertEquals(25, migratedDb.routeDao().getRouteCount()) // 24 catalog + USER_KEEP preserved
            assertEquals(400, migratedDb.stopDao().getStopCount()) // 399 catalog + user_stop_keep preserved

            // Restart idempotency: running ensureSeeded() again must not duplicate rows
            routeService.ensureSeeded()
            assertEquals(25, migratedDb.routeDao().getRouteCount())
            assertEquals(400, migratedDb.stopDao().getStopCount())
        } finally {
            migratedDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `clean install seeds 24 routes and 399 stops offline without duplicates across restarts`() = runBlocking {
        val dbName = "test_blbus_clean_seed.db"
        val (db, routeService) = openSeededDatabase(dbName)
        try {
            // Seed twice to simulate app restart with no internet access
            routeService.ensureSeeded()
            val routesFirst = routeService.routesFlow.first()
            val stopsFirst = routeService.stopsFlow.first()

            assertEquals(24, routesFirst.size)
            assertEquals(399, stopsFirst.size)
            assertEquals(399, stopsFirst.map { it.id }.toSet().size)

            routeService.ensureSeeded()
            val routesSecond = routeService.routesFlow.first()
            val stopsSecond = routeService.stopsFlow.first()

            assertEquals(24, routesSecond.size)
            assertEquals(399, stopsSecond.size)

            // Exact PARTIAL set check
            val partialCodes = routesSecond
                .filter { it.completeness == RouteCompleteness.PARTIAL }
                .map { it.code }
                .toSet()
            assertEquals(
                setOf("7", "8", "9B", "13B", "13P", "19", "20"),
                partialCodes,
            )

            // Confirm 13B has 1 distinct directionHint (OSM roundtrip=yes) and 2 disconnected components
            val line13B = routesSecond.first { it.code == "13B" }
            assertEquals(1, line13B.ways.mapNotNull { it.directionHint }.toSet().size)
            val gap13B = RouteDiagnosticsService().inspectRouteGap("13B", routesSecond, stopsSecond)
            assertNotNull(gap13B)
            assertEquals(2, gap13B!!.componentCount)
            assertTrue(gap13B.gapMeters in 55.0..70.0)
        } finally {
            db.close()
            ApplicationProvider.getApplicationContext<Context>().deleteDatabase(dbName)
        }
    }

    @Test
    fun `gps validation rejects stale and off-route vehicles and keeps 9C and 39A free of fake LIVE status`() = runBlocking {
        val dbName = "test_blbus_gps_val.db"
        val (db, routeService) = openSeededDatabase(dbName)
        try {
            routeService.ensureSeeded()
            val routes = routeService.routesFlow.first()
            val nowSec = 1_798_138_418L

            // Parse real-shaped BLinfo JSON response where 9C and 39A are absent
            val sampleJson = """
                {
                  "status": "success",
                  "timestamp": $nowSec,
                  "count": 5,
                  "active_lines": {"1": 2, "10": 1, "13A": 1, "9B": 1},
                  "vehicles": [
                    {"tracker_id": "1-ok", "line": "1", "lat": 44.7720, "lon": 17.1910, "bearing": 90, "timestamp": ${nowSec - 15}},
                    {"tracker_id": "1-suburban-off", "line": "1", "lat": 44.8350, "lon": 17.2550, "bearing": 45, "timestamp": ${nowSec - 10}},
                    {"tracker_id": "10-stale", "line": "10", "lat": 44.7720, "lon": 17.1910, "bearing": 180, "timestamp": ${nowSec - 400}},
                    {"tracker_id": "13A-far", "line": "13A", "lat": 44.8600, "lon": 17.2000, "bearing": 180, "timestamp": ${nowSec - 20}},
                    {"tracker_id": "9B-mid", "line": "9B", "lat": 44.7759, "lon": 17.1924, "bearing": 90, "timestamp": ${nowSec - 5}}
                  ]
                }
            """.trimIndent()
            val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
            val dto = moshi.adapter(BlInfoLiveResponse::class.java).fromJson(sampleJson)!!
            val liveService = BlInfoLiveBusService(object : BlInfoLiveApi {
                override suspend fun fetchLiveVehicles(): BlInfoLiveResponse = dto
            })
            val snap = liveService.fetchSnapshot(routes)
            assertEquals(listOf("1", "10", "13A", "9B"), snap.activeLines)
            assertFalse("9C must not appear in activeLines", "9C" in snap.activeLines)
            assertFalse("39A must not appear in activeLines", "39A" in snap.activeLines)

            val diagService = RouteDiagnosticsService(
                staleThresholdSeconds = 180L,
                maxVehicleSnapMeters = 60.0,
                nowEpochSecProvider = { nowSec },
            )
            val vehDiags = diagService.inspectVehicles(snap.vehicles, routes)
            val staleDiag = vehDiags.first { it.vehicle.trackerId == "10-stale" }
            assertTrue("Vehicle >180s old must be flagged stale", staleDiag.isStale)
            val far1Diag = vehDiags.first { it.vehicle.trackerId == "1-suburban-off" }
            assertEquals(VehicleDirectionStatus.OFF_ROUTE, far1Diag.directionStatus)
            val far13ADiag = vehDiags.first { it.vehicle.trackerId == "13A-far" }
            assertEquals(VehicleDirectionStatus.OFF_ROUTE, far13ADiag.directionStatus)

            // Verify ArrivalEstimationService rejects stale & off-route buses and never marks 9C/39A LIVE
            val arrivalService = ArrivalEstimationService(nowEpochSecProvider = { nowSec })
            val line10 = routes.first { it.code == "10" }
            val line10Stop = line10.stops.first()
            val line10Groups = arrivalService.buildStopLineGroups(
                stop = line10Stop,
                routes = listOf(line10),
                vehicles = snap.vehicles,
                sortMode = ArrivalSortMode.BY_TIME,
            )
            assertTrue(line10Groups.first().buses.all { it.isStale && it.trackingStatus == LiveTrackingStatus.STALE_DATA && it.etaMinutes == null })

            // Opposite direction bus rejected for approaching ETA (>100 m separation so outside 25 m stop tolerance)
            val line1 = routes.first { it.code == "1" }
            val seg = line1.ways.maxBy { GeoMath.distanceMeters(it.points.first(), it.points.last()) }
            val pStart = seg.points[0]
            val pNext = seg.points[1]
            val pAhead = seg.points.last()
            val fwdBrg = GeoMath.bearingDegrees(pStart, pNext)
            val oppBrg = (fwdBrg + 180f) % 360f
            val stopAhead = BusStop("test_ahead", "Test Ahead", pAhead.lat, pAhead.lon, listOf("1"))
            val singleSegRoute = line1.copy(ways = listOf(seg), stops = listOf(stopAhead))
            val oppBus = BusVehicle("OPP-1", "1", "61", line1.name, line1.colorHex, line1.slug, "urban", pStart.lat, pStart.lon, oppBrg, nowSec, speedKmh = 25)
            val oppRes = arrivalService.estimateCatchableArrivalForLine(stopAhead, singleSegRoute, listOf(oppBus), 0)
            assertEquals(EtaSource.UNAVAILABLE, oppRes.catchable.source)

            // 9C and 39A have no live buses -> UNAVAILABLE, never LIVE
            for (code in listOf("9C", "39A")) {
                val r = routes.first { it.code == code }
                assertFalse(r.hasGpsCoverage)
                val res = arrivalService.estimateCatchableArrivalForLine(r.stops.first(), r, snap.vehicles, 0)
                assertEquals(EtaSource.UNAVAILABLE, res.catchable.source)
                assertNull(res.catchable.etaMinutes)
            }
        } finally {
            db.close()
            ApplicationProvider.getApplicationContext<Context>().deleteDatabase(dbName)
        }
    }

    @Test
    fun `planner passes all 7 validation scenarios without fake connections or ETAs`() = runBlocking {
        val dbName = "test_blbus_planner_7.db"
        val (db, routeService) = openSeededDatabase(dbName)
        try {
            routeService.ensureSeeded()
            val routes = routeService.routesFlow.first()
            val stops = routeService.stopsFlow.first()
            val planner = buildPlanner()

            val geomOnly = JourneyPlannerService.PlannerConfig(requireActiveBus = false)

            // (1) Direct journey between distant neighborhoods (line 13A: Nova bolnica -> Zalužani)
            val line13A = routes.first { it.code == "13A" }
            val novaBolnica = line13A.stops.minBy { it.lat }
            val zaluzani = line13A.stops.maxBy { it.lat }
            val s1 = planner.planJourneys(GeoCoord(novaBolnica.lat, novaBolnica.lon), GeoCoord(zaluzani.lat, zaluzani.lon), routes, emptyList(), config = geomOnly)
            assertTrue("Scenario 1: direct distant journey expected", s1.isNotEmpty())
            assertTrue("Scenario 1: direct option should exist", s1.any { it.transferCount == 0 })

            // (2) Journey between neighborhoods without direct line (Zeleni Vir / line 3 -> Zalužani / line 13A)
            val line3 = routes.first { it.code == "3" }
            val zeleniVir = line3.stops.maxBy { it.lon }
            val s2 = planner.planJourneys(GeoCoord(zeleniVir.lat, zeleniVir.lon), GeoCoord(zaluzani.lat, zaluzani.lon), routes, emptyList(), config = geomOnly)
            assertTrue("Scenario 2: transfer journey expected", s2.isNotEmpty())
            assertTrue("Scenario 2: must require transfer", s2.all { it.transferCount >= 1 })

            // (3) Transfer at SAME physical stop (synthetic 2-line hub with shared physical stop ID)
            val sharedStop = BusStop("hub_same", "Shared Hub", 44.7720, 17.1910, listOf("A1", "B1"))
            val aStart = BusStop("a_start", "A Start", 44.7600, 17.1910, listOf("A1"))
            val bEnd = BusStop("b_end", "B End", 44.7720, 17.2050, listOf("B1"))
            val routeA1 = BusRoute("A1", "Line A1", "#111111", "a1", "urban",
                ways = listOf(RouteWaySegment("a1_0", "Hub", listOf(GeoCoord(aStart.lat, aStart.lon), GeoCoord(sharedStop.lat, sharedStop.lon)))),
                stops = listOf(aStart, sharedStop))
            val routeB1 = BusRoute("B1", "Line B1", "#222222", "b1", "urban",
                ways = listOf(RouteWaySegment("b1_0", "End", listOf(GeoCoord(sharedStop.lat, sharedStop.lon), GeoCoord(bEnd.lat, bEnd.lon)))),
                stops = listOf(sharedStop, bEnd))
            val s3 = planner.planJourneys(GeoCoord(aStart.lat, aStart.lon), GeoCoord(bEnd.lat, bEnd.lon), listOf(routeA1, routeB1), emptyList(), config = geomOnly)
            assertTrue("Scenario 3: same-physical-stop transfer expected", s3.isNotEmpty())
            assertTrue("Scenario 3: transfer must be marked same physical stop", s3.first().transfers.first().isSamePhysicalStop)
            assertEquals(0.0, s3.first().transfers.first().walkingLeg.distanceMeters, 0.01)

            // (4) Transfer at DIFFERENT but connected physical stops (~120 m walk)
            val aHub = BusStop("hub_a", "Hub A", 44.7720, 17.1910, listOf("A2"))
            val bHub = BusStop("hub_b", "Hub B", 44.7731, 17.1910, listOf("B2"))
            val a2Start = BusStop("a2_start", "A2 Start", 44.7600, 17.1910, listOf("A2"))
            val b2End = BusStop("b2_end", "B2 End", 44.7731, 17.2050, listOf("B2"))
            val routeA2 = BusRoute("A2", "Line A2", "#111111", "a2", "urban",
                ways = listOf(RouteWaySegment("a2_0", "Hub A", listOf(GeoCoord(a2Start.lat, a2Start.lon), GeoCoord(aHub.lat, aHub.lon)))),
                stops = listOf(a2Start, aHub))
            val routeB2 = BusRoute("B2", "Line B2", "#222222", "b2", "urban",
                ways = listOf(RouteWaySegment("b2_0", "End", listOf(GeoCoord(bHub.lat, bHub.lon), GeoCoord(b2End.lat, b2End.lon)))),
                stops = listOf(bHub, b2End))
            val s4 = planner.planJourneys(GeoCoord(a2Start.lat, a2Start.lon), GeoCoord(b2End.lat, b2End.lon), listOf(routeA2, routeB2), emptyList(), config = geomOnly)
            assertTrue("Scenario 4: cross-stop transfer expected", s4.isNotEmpty())
            val tr4 = s4.first().transfers.first()
            assertFalse("Scenario 4: must NOT falsely merge distinct stops", tr4.isSamePhysicalStop)
            assertTrue("Scenario 4: walking distance ~122 m", tr4.walkingLeg.distanceMeters in 80.0..250.0)

            // (5) Good direct line preferred over transfer (Centar -> Starčevica corridor)
            val centar = GeoCoord(44.7722, 17.1910)
            val starcevica = GeoCoord(44.7568, 17.2039)
            val s5 = planner.planJourneys(centar, starcevica, routes, emptyList(), config = geomOnly)
            assertTrue("Scenario 5: options expected", s5.isNotEmpty())
            assertEquals("Scenario 5: top recommendation must be direct", 0, s5.first().transferCount)

            // (6) Journey involving a PARTIAL line (line 7, which has 347.7m gap & Skupština 83.1m)
            val line7 = routes.first { it.code == "7" }
            assertEquals(RouteCompleteness.PARTIAL, line7.completeness)
            val s6 = planner.planJourneys(
                GeoCoord(line7.stops.first().lat, line7.stops.first().lon),
                GeoCoord(line7.stops.last().lat, line7.stops.last().lon),
                listOf(line7),
                emptyList(),
                config = geomOnly,
            )
            val diag7 = TransitGraphService().buildGraph(listOf(line7)).getQuality("7")!!
            assertEquals(2, diag7.connectedComponents)
            assertTrue("Line 7 quality must not pretend to be VERIFIED", diag7.reliability != DataReliability.VERIFIED)
            // Either planner rejects unverified cross-gap journey OR flags it honestly
            s6.forEach { opt ->
                assertEquals(EtaSource.UNAVAILABLE, opt.arrival.source)
                assertNull(opt.totalDurationMinutes)
            }

            // (7) No GPS signal anywhere -> honest UNAVAILABLE ETA and null total duration
            s1.forEach { opt ->
                assertEquals(EtaSource.UNAVAILABLE, opt.arrival.source)
                assertNull("Scenario 7: totalDurationMinutes must never be fabricated without GPS", opt.totalDurationMinutes)
            }

            // Also verify zero orphan stops across catalog
            assertTrue(stops.all { it.lines.isNotEmpty() })
        } finally {
            db.close()
            ApplicationProvider.getApplicationContext<Context>().deleteDatabase(dbName)
        }
    }
}
