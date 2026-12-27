package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.BusRoute
import com.example.data.model.BusStop
import com.example.data.model.BusVehicle
import com.example.data.model.GeoCoord
import com.example.data.model.LineDisplayMode
import com.example.data.model.RouteWaySegment
import com.example.di.AppContainer
import com.example.service.GeoMath
import com.example.service.RemainingSegmentStatus
import com.example.service.RouteSegmentSplitter
import android.os.Looper
import com.example.ui.map.MainMapUiState
import com.example.ui.map.MainMapViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BusToStopTrackingAndResetTest {

    private fun straightCorridorRoute(code: String = "13C"): BusRoute {
        val pts = listOf(
            GeoCoord(44.8000, 17.2000),
            GeoCoord(44.7950, 17.2000),
            GeoCoord(44.7900, 17.2000),
            GeoCoord(44.7850, 17.2000),
        )
        val stop = BusStop(
            id = "s_target",
            name = "Skupština",
            lat = 44.7900,
            lon = 17.2000,
            lines = listOf(code),
        )
        return BusRoute(
            code = code,
            name = "Test corridor",
            colorHex = "#1664B9",
            slug = "test-$code",
            category = "urban",
            ways = listOf(RouteWaySegment("w1", "Centar", pts)),
            stops = listOf(stop),
        )
    }

    private fun makeBus(
        trackerId: String,
        line: String,
        lat: Double,
        lon: Double,
        bearing: Float = 180f,
    ) = BusVehicle(
        trackerId = trackerId,
        line = line,
        lineId = line,
        routeName = "Test",
        colorHex = "#1664B9",
        slug = "test-$line",
        category = "urban",
        lat = lat,
        lon = lon,
        bearing = bearing,
        timestampSec = System.currentTimeMillis() / 1000L,
        directionLabel = "Centar",
        speedKmh = 25,
    )

    @Test
    fun `remaining segment follows real geometry and shrinks as bus approaches target stop`() {
        val route = straightCorridorRoute()
        val stop = route.stops.first()
        val fullLen = GeoMath.polylineLength(route.ways.first().points)

        val busFar = makeBus("b1", "13C", lat = 44.7980, lon = 17.2000, bearing = 180f)
        val resFar = RouteSegmentSplitter.computeRemainingSegmentToStop(route, busFar, stop, isVehicleStale = false)
        assertEquals(RemainingSegmentStatus.ACTIVE, resFar.status)
        assertTrue(resFar.polyline.size >= 2)
        val lenFar = GeoMath.polylineLength(resFar.polyline)
        assertTrue("Remaining segment must be strictly shorter than full route", lenFar < fullLen - 200.0)

        val busCloser = makeBus("b1", "13C", lat = 44.7935, lon = 17.2000, bearing = 180f)
        val resCloser = RouteSegmentSplitter.computeRemainingSegmentToStop(route, busCloser, stop, isVehicleStale = false)
        assertEquals(RemainingSegmentStatus.ACTIVE, resCloser.status)
        val lenCloser = GeoMath.polylineLength(resCloser.polyline)
        assertTrue("Remaining segment must shorten as GPS updates approach stop", lenCloser < lenFar - 300.0)
    }

    @Test
    fun `remaining segment handles arrived off-route opposite-direction stale and unavailable honestly`() {
        val route = straightCorridorRoute()
        val stop = route.stops.first()

        val arrived = RouteSegmentSplitter.computeRemainingSegmentToStop(
            route, makeBus("b1", "13C", lat = 44.79015, lon = 17.2000, bearing = 180f), stop
        )
        assertEquals(RemainingSegmentStatus.ARRIVED, arrived.status)
        assertTrue(arrived.polyline.isEmpty())

        val offRoute = RouteSegmentSplitter.computeRemainingSegmentToStop(
            route, makeBus("b1", "13C", lat = 44.7950, lon = 17.2150, bearing = 180f), stop
        )
        assertEquals(RemainingSegmentStatus.OFF_ROUTE, offRoute.status)
        assertTrue(offRoute.polyline.isEmpty())

        val opposite = RouteSegmentSplitter.computeRemainingSegmentToStop(
            route, makeBus("b1", "13C", lat = 44.7960, lon = 17.2000, bearing = 0f), stop
        )
        assertEquals(RemainingSegmentStatus.OPPOSITE_DIRECTION, opposite.status)
        assertTrue(opposite.polyline.isEmpty())

        val stale = RouteSegmentSplitter.computeRemainingSegmentToStop(
            route, makeBus("b1", "13C", lat = 44.7960, lon = 17.2000, bearing = 180f), stop, isVehicleStale = true
        )
        assertEquals(RemainingSegmentStatus.STALE, stale.status)
        assertTrue(stale.polyline.isEmpty())

        val unavailable = RouteSegmentSplitter.computeRemainingSegmentToStop(null, null, stop)
        assertEquals(RemainingSegmentStatus.UNAVAILABLE, unavailable.status)
        assertTrue(unavailable.polyline.isEmpty())
    }

    @Test
    fun `remaining segment chains connected OSM way segments forward without straight-line fallback`() {
        val w1 = RouteWaySegment(
            "w1", "Centar",
            listOf(GeoCoord(44.8000, 17.2000), GeoCoord(44.7960, 17.2000)),
        )
        val w2 = RouteWaySegment(
            "w2", "Centar",
            // 12m gap at intersection (< 35m MAX_CHAIN_GAP_M), turning east along real street
            listOf(GeoCoord(44.7959, 17.20005), GeoCoord(44.7959, 17.2050)),
        )
        val stop = BusStop("s_turn", "Stop After Turn", 44.7959, 17.2040, listOf("12"))
        val route = BusRoute("12", "Turned Route", "#10B981", "12", "urban", listOf(w1, w2), listOf(stop))
        val bus = makeBus("b12", "12", lat = 44.7985, lon = 17.2000, bearing = 180f)

        val res = RouteSegmentSplitter.computeRemainingSegmentToStop(route, bus, stop)
        assertEquals(RemainingSegmentStatus.ACTIVE, res.status)
        assertTrue("Chained segment must include corner vertex", res.polyline.size >= 4)
        val polyLen = GeoMath.polylineLength(res.polyline)
        val straightDist = GeoMath.distanceMeters(GeoCoord(bus.lat, bus.lon), GeoCoord(stop.lat, stop.lon))
        assertTrue("Chained road geometry must be longer than straight air line", polyLen > straightDist + 30.0)
    }

    @Test
    fun `standalone tracking X reset restores global filters and preserves camera and theme across repeated sessions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vm = MainMapViewModel(AppContainer(context))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var current = MainMapUiState()
        val job = scope.launch { vm.uiState.collect { current = it } }
        fun latest(): MainMapUiState {
            shadowOf(Looper.getMainLooper()).idle()
            return current
        }

        try {
            // Configure global state before tracking
            vm.setLineDisplayMode(LineDisplayMode.SELECTED)
            vm.toggleLineSelection("3B")
            vm.toggleLineSelection("14")
            val initialLines = latest().selectedLines
            val initialMode = latest().lineDisplayMode
            val initial3D = latest().is3DTiltEnabled
            val initialTheme = vm.appThemeMode.value
            assertEquals(setOf("3B", "14"), initialLines)

            val stopA = BusStop("stop_a", "Skupština", 44.7720, 17.1910, listOf("13C"))
            val busA = makeBus("bus_a", "13C", 44.7800, 17.1910, 180f)
            vm.startTrackingBusAtStop(busA, stopA)
            assertEquals(setOf("13C"), latest().selectedLines)

            // Press X to stop tracking
            vm.stopActiveBusTracking()
            assertNull(latest().activeBusTracking)
            assertNull(latest().selectedBus)
            assertEquals(initialLines, latest().selectedLines)
            assertEquals(initialMode, latest().lineDisplayMode)
            assertEquals(initial3D, latest().is3DTiltEnabled)
            assertEquals(initialTheme, vm.appThemeMode.value)

            // Repeat with a second bus & stop
            val stopB = BusStop("stop_b", "O.Š. Branko Radičević", 44.7661, 17.2045, listOf("12"))
            val busB = makeBus("bus_b", "12", 44.7710, 17.1960, 140f)
            vm.startTrackingBusAtStop(busB, stopB)
            assertEquals(setOf("12"), latest().selectedLines)

            vm.stopActiveBusTracking()
            assertNull(latest().activeBusTracking)
            assertNull(latest().selectedBus)
            assertEquals(initialLines, latest().selectedLines)
            assertEquals(initialMode, latest().lineDisplayMode)
            assertEquals(initial3D, latest().is3DTiltEnabled)
            assertEquals(initialTheme, vm.appThemeMode.value)
        } finally {
            job.cancel()
            scope.cancel()
        }
    }
}
