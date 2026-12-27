package com.example

import com.example.data.model.StartupPhase
import com.example.data.model.StartupState
import com.example.ui.map.MainMapViewModel
import com.example.ui.splash.BanjaLuka3DIntroData
import com.example.ui.splash.Camera3DProjector
import com.example.ui.splash.StreetPathSampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class IntroAndStartupSyncTest {

    @Test
    fun `intro duration stays inside cinematic 4 to 5 second target`() {
        assertTrue(MainMapViewModel.INTRO_DURATION_MS in 4000L..5200L)
        assertTrue(MainMapViewModel.INTRO_REDUCE_MOTION_MS in 600L..1600L)
        assertTrue(MainMapViewModel.INTRO_HARD_TIMEOUT_MS > MainMapViewModel.INTRO_DURATION_MS)
        assertTrue(MainMapViewModel.INTRO_HARD_TIMEOUT_MS <= 6000L)
    }

    @Test
    fun `hero boulevard has valid continuous downtown Banja Luka geometry`() {
        val pts = BanjaLuka3DIntroData.heroBoulevard
        assertTrue("Hero boulevard must have multiple OSM waypoints", pts.size >= 10)
        assertTrue("Street network must contain downtown cross avenues", BanjaLuka3DIntroData.streetNetwork.size >= 8)

        val sampler = BanjaLuka3DIntroData.heroPathSampler
        assertTrue("Hero boulevard must span over 600m downtown", sampler.totalLength > 600f)

        val start = sampler.sampleAtFraction(0f)
        val mid = sampler.sampleAtFraction(0.5f)
        val end = sampler.sampleAtFraction(1f)
        assertTrue(start.x.isFinite() && start.y.isFinite() && start.headingRad.isFinite())
        assertTrue(mid.x.isFinite() && mid.y.isFinite() && mid.headingRad.isFinite())
        assertTrue(end.x.isFinite() && end.y.isFinite() && end.headingRad.isFinite())
        assertTrue("Bus must progress forward continuously", mid.distanceAlong > start.distanceAlong)
        assertTrue("Bus must progress toward Boska end", end.distanceAlong > mid.distanceAlong)
    }

    @Test
    fun `bus tangent stays normalized and aligned along boulevard direction`() {
        val sampler = StreetPathSampler(BanjaLuka3DIntroData.heroBoulevard)
        for (i in 0..20) {
            val f = i / 20f
            val s = sampler.sampleAtFraction(f)
            val mag = hypot(s.dirX, s.dirY)
            assertEquals("Unit tangent vector expected at f=$f", 1f, mag, 0.01f)
            assertTrue("Heading must be finite at f=$f", s.headingRad.isFinite())
        }
    }

    @Test
    fun `no 3D building overlaps any road corridor in the downtown scene`() {
        val buildings = BanjaLuka3DIntroData.buildings
        assertTrue("Scene must include extruded 3D buildings", buildings.size >= 15)
        for (b in buildings) {
            val cornerRadius = hypot(b.halfW, b.halfD)
            val clearance = BanjaLuka3DIntroData.minDistanceToAnyRoad(b.cx, b.cy)
            assertTrue(
                "Building at (${b.cx}, ${b.cy}) overlaps road (clearance=$clearance, radius=$cornerRadius)",
                clearance >= cornerRadius,
            )
            assertTrue("Building height must be positive", b.height > 10f)
        }
    }

    @Test
    fun `camera 3D projector produces finite coordinates across full transition`() {
        val projector = Camera3DProjector()
        val steps = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        for (t in steps) {
            val pitch = 24f + (55f - 24f) * t
            val yaw = -16f * (1f - t)
            val dist = 640f + (265f - 640f) * t
            projector.configure(
                targetX = 0f,
                targetY = 0f,
                yawDeg = yaw,
                pitchDeg = pitch,
                cameraDistanceMeters = dist,
                viewportWidthPx = 1080f,
                viewportHeightPx = 2400f,
            )
            val p = projector.project(0f, 0f, 0f)
            assertTrue("Projected point must be visible at t=$t", p.visible)
            assertTrue("Projected X must be finite at t=$t", p.x.isFinite())
            assertTrue("Projected Y must be finite at t=$t", p.y.isFinite())
        }
    }

    @Test
    fun `startup state defaults stay compatible with cold start intro and background sync`() {
        val state = StartupState()
        assertEquals(StartupPhase.INITIALIZING, state.phase)
        assertTrue(state.isSplashVisible)
        assertFalse(state.introCompleted)
        assertFalse(state.scheduleLoaded)
        assertFalse(state.isBackgroundSyncing)

        val slowAfterIntro = state.copy(
            introCompleted = true,
            isSplashVisible = false,
            isBackgroundSyncing = true,
            offlineNotice = "Offline režim",
        )
        assertFalse(slowAfterIntro.isSplashVisible)
        assertTrue(slowAfterIntro.isBackgroundSyncing)
        assertFalse(slowAfterIntro.isReadyToShowApp)
    }

    @Test
    fun `offline and missing GPS startup flags still complete without blocking map`() {
        val readyNoGpsOffline = StartupState(
            routesLoaded = true,
            servicesInitialized = true,
            gpsPermissionChecked = true,
            mapReady = false,
            mapLoadTimedOut = true,
            busFetchFinished = true,
            scheduleLoaded = true,
            introCompleted = true,
            isSplashVisible = false,
            isBackgroundSyncing = false,
            gpsNotice = "GPS dozvola nije odobrena",
            offlineNotice = "Offline režim",
        )
        assertTrue(readyNoGpsOffline.isReadyToShowApp)
        assertFalse(readyNoGpsOffline.isSplashVisible)
        assertFalse(readyNoGpsOffline.isBackgroundSyncing)
    }
}
