package com.example

import com.example.data.model.StartupPhase
import com.example.data.model.StartupState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupStateTest {

    @Test
    fun `initial startup state blocks premature splash dismissal`() {
        val state = StartupState()
        assertEquals(StartupPhase.INITIALIZING, state.phase)
        assertTrue(state.isSplashVisible)
        assertFalse(state.isReadyToShowApp)
    }

    @Test
    fun `every mandatory step is required before app is marked ready`() {
        val allDone = StartupState(
            routesLoaded = true,
            servicesInitialized = true,
            gpsPermissionChecked = true,
            mapReady = true,
            busFetchFinished = true,
        )
        assertTrue(allDone.isReadyToShowApp)
        assertFalse(allDone.copy(routesLoaded = false).isReadyToShowApp)
        assertFalse(allDone.copy(servicesInitialized = false).isReadyToShowApp)
        assertFalse(allDone.copy(gpsPermissionChecked = false).isReadyToShowApp)
        assertFalse(allDone.copy(mapReady = false, mapLoadTimedOut = false).isReadyToShowApp)
        assertFalse(allDone.copy(busFetchFinished = false).isReadyToShowApp)
    }

    @Test
    fun `offline map timeout still allows startup to finish with local data`() {
        val offlineReady = StartupState(
            routesLoaded = true,
            servicesInitialized = true,
            gpsPermissionChecked = true,
            mapReady = false,
            mapLoadTimedOut = true,
            busFetchFinished = true,
            offlineNotice = "Offline režim",
        )
        assertTrue(offlineReady.isReadyToShowApp)
    }
}
