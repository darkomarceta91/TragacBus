package com.example.di

import android.content.Context
import com.example.data.local.BlBusDatabase
import com.example.data.remote.BlInfoLiveApi
import com.example.service.ArrivalEstimationService
import com.example.service.BlInfoLiveBusService
import com.example.service.DestinationSearchService
import com.example.service.GeocodingService
import com.example.service.JourneyPlannerService
import com.example.service.JourneyScoringService
import com.example.service.JourneyTrackingService
import com.example.service.LocationService
import com.example.service.MockLiveBusService
import com.example.service.RouteAnalysisService
import com.example.service.RouteDiagnosticsService
import com.example.service.RouteService
import com.example.service.StopMatchingService
import com.example.service.TransferDiscoveryService
import com.example.service.TransitGraphService
import com.example.service.WalkingDirectionsService
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    private val database: BlBusDatabase by lazy {
        BlBusDatabase.getInstance(appContext)
    }

    private val moshi: Moshi by lazy {
        Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()
    }

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val blInfoApi: BlInfoLiveApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://blinfo.eu/")
            .client(okHttpClient)
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(BlInfoLiveApi::class.java)
    }

    val routeService: RouteService by lazy {
        RouteService(
            context = appContext,
            routeDao = database.routeDao(),
            stopDao = database.stopDao(),
        )
    }

    val locationService: LocationService by lazy {
        LocationService(appContext)
    }

    val mockLiveBusService: MockLiveBusService by lazy {
        MockLiveBusService()
    }

    val blInfoLiveBusService: BlInfoLiveBusService by lazy {
        BlInfoLiveBusService(blInfoApi)
    }

    val scheduleService: com.example.service.ScheduleService by lazy {
        com.example.service.ScheduleService(context = appContext)
    }

    val arrivalEstimationService: ArrivalEstimationService by lazy {
        ArrivalEstimationService(
            scheduleService = scheduleService,
        )
    }

    val geocodingService: GeocodingService by lazy {
        GeocodingService(okHttpClient)
    }

    val destinationSearchService: DestinationSearchService by lazy {
        DestinationSearchService(geocodingService)
    }

    val routeAnalysisService: RouteAnalysisService by lazy {
        RouteAnalysisService()
    }

    val stopMatchingService: StopMatchingService by lazy {
        StopMatchingService()
    }

    val walkingDirectionsService: WalkingDirectionsService by lazy {
        WalkingDirectionsService()
    }

    val walkingRouteProvider: com.example.service.WalkingRouteProvider by lazy {
        com.example.service.ValhallaWalkingRouteProvider(okHttpClient)
    }

    val transitGraphService: TransitGraphService by lazy {
        TransitGraphService()
    }

    val transferDiscoveryService: TransferDiscoveryService by lazy {
        TransferDiscoveryService(walkingDirectionsService)
    }

    val journeyScoringService: JourneyScoringService by lazy {
        JourneyScoringService()
    }

    val journeyTrackingService: JourneyTrackingService by lazy {
        JourneyTrackingService()
    }

    val mapPreferences: com.example.data.local.MapPreferences by lazy {
        com.example.data.local.MapPreferences(appContext)
    }

    val destinationHistoryStore: com.example.data.local.DestinationHistoryStore by lazy {
        com.example.data.local.DestinationHistoryStore(appContext)
    }

    val routeDiagnosticsService: RouteDiagnosticsService by lazy {
        RouteDiagnosticsService()
    }

    val journeyPlannerService: JourneyPlannerService by lazy {
        JourneyPlannerService(
            routeAnalysisService = routeAnalysisService,
            stopMatchingService = stopMatchingService,
            walkingDirectionsService = walkingDirectionsService,
            arrivalEstimationService = arrivalEstimationService,
            transitGraphService = transitGraphService,
            transferDiscoveryService = transferDiscoveryService,
            journeyScoringService = journeyScoringService,
            scheduleService = scheduleService,
        )
    }
}
