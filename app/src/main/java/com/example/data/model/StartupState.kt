package com.example.data.model

/**
 * Real initialization phases shown on the BL BUS startup Splash Screen.
 */
enum class StartupPhase {
    INITIALIZING,     // „Pokrećemo BL BUS...“
    LOADING_ROUTES,   // „Učitavamo autobuske linije...“
    PREPARING_MAP,    // „Pripremamo mapu...“
    CONNECTING_BUSES, // „Povezujemo se sa autobusima...“
    READY,            // „Sve je spremno!“
}

/**
 * Tracks real, non-blocking startup readiness across local DB seeding,
 * graph warmup, GPS permission check, MapLibre style load, and initial bus fetch.
 * Never invents fake numeric progress percentages.
 */
data class StartupState(
    val phase: StartupPhase = StartupPhase.INITIALIZING,
    val routesLoaded: Boolean = false,
    val servicesInitialized: Boolean = false,
    val gpsPermissionChecked: Boolean = false,
    val mapReady: Boolean = false,
    val mapLoadTimedOut: Boolean = false,
    val busFetchFinished: Boolean = false,
    val isSlowLoading: Boolean = false,
    val offlineNotice: String? = null,
    val gpsNotice: String? = null,
    val isSplashVisible: Boolean = true,
    val scheduleLoaded: Boolean = false,
    val introCompleted: Boolean = false,
    val isBackgroundSyncing: Boolean = false,
) {
    val isReadyToShowApp: Boolean
        get() = routesLoaded &&
            servicesInitialized &&
            gpsPermissionChecked &&
            (mapReady || mapLoadTimedOut) &&
            busFetchFinished
}
