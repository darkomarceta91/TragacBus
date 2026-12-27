package com.example.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.data.model.LocationState
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationAvailability
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class LocationService(private val context: Context) {

    private val fusedClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    private val locationManager: LocationManager? =
        context.getSystemService(LocationManager::class.java)

    private val _locationState = MutableStateFlow(
        LocationState(
            hasPermission = hasLocationPermission(),
            isGpsEnabled = isSystemLocationEnabled(),
        )
    )
    val locationState: StateFlow<LocationState> = _locationState.asStateFlow()

    private var updatesRunning = false
    private var receiverRegistered = false

    private val providersChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != LocationManager.PROVIDERS_CHANGED_ACTION) return
            val enabled = isSystemLocationEnabled()
            _locationState.update { current ->
                if (!enabled) {
                    current.copy(
                        isGpsEnabled = false,
                        lat = null,
                        lon = null,
                        accuracyMeters = null,
                        bearing = null,
                    )
                } else {
                    current.copy(isGpsEnabled = true)
                }
            }
            if (enabled && hasLocationPermission()) {
                refreshPermissionAndStart()
            } else if (!enabled) {
                stopFusedUpdatesOnly()
            }
        }
    }

    private val callback = object : LocationCallback() {
        override fun onLocationAvailability(availability: LocationAvailability) {
            val available = availability.isLocationAvailable && isSystemLocationEnabled()
            if (!available && !isSystemLocationEnabled()) {
                _locationState.update {
                    it.copy(
                        isGpsEnabled = false,
                        lat = null,
                        lon = null,
                        accuracyMeters = null,
                        bearing = null,
                    )
                }
            } else if (isSystemLocationEnabled()) {
                _locationState.update { it.copy(isGpsEnabled = true) }
            }
        }

        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            _locationState.update {
                it.copy(
                    hasPermission = true,
                    isGpsEnabled = true,
                    lat = loc.latitude,
                    lon = loc.longitude,
                    accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else null,
                    bearing = if (loc.hasBearing()) loc.bearing else null,
                    timestampMs = loc.time,
                )
            }
        }
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun isSystemLocationEnabled(): Boolean {
        val lm = locationManager ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lm.isLocationEnabled
            } else {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun setTrackingEnabled(enabled: Boolean) {
        _locationState.update { it.copy(isTrackingEnabled = enabled) }
    }

    private fun ensureProviderReceiverRegistered() {
        if (receiverRegistered) return
        try {
            val filter = IntentFilter(LocationManager.PROVIDERS_CHANGED_ACTION)
            ContextCompat.registerReceiver(
                context,
                providersChangedReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        } catch (_: Exception) {
            // Safe fallback if broadcast registration fails
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshPermissionAndStart() {
        ensureProviderReceiverRegistered()
        val granted = hasLocationPermission()
        val gpsEnabled = isSystemLocationEnabled()
        _locationState.update {
            it.copy(
                hasPermission = granted,
                isGpsEnabled = gpsEnabled,
                lat = if (gpsEnabled && granted) it.lat else null,
                lon = if (gpsEnabled && granted) it.lon else null,
                accuracyMeters = if (gpsEnabled && granted) it.accuracyMeters else null,
            )
        }
        if (!granted || !gpsEnabled) {
            stopFusedUpdatesOnly()
            return
        }
        if (updatesRunning) return
        try {
            fusedClient.lastLocation.addOnSuccessListener { loc ->
                if (loc != null && isSystemLocationEnabled()) {
                    _locationState.update {
                        it.copy(
                            hasPermission = true,
                            isGpsEnabled = true,
                            lat = loc.latitude,
                            lon = loc.longitude,
                            accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else null,
                            bearing = if (loc.hasBearing()) loc.bearing else null,
                            timestampMs = loc.time,
                        )
                    }
                }
            }
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 3000L)
                .setMinUpdateIntervalMillis(1500L)
                .setWaitForAccurateLocation(false)
                .build()
            fusedClient.requestLocationUpdates(request, callback, Looper.getMainLooper())
            updatesRunning = true
        } catch (_: SecurityException) {
            _locationState.update { it.copy(hasPermission = false) }
            updatesRunning = false
        }
    }

    private fun stopFusedUpdatesOnly() {
        if (updatesRunning) {
            try {
                fusedClient.removeLocationUpdates(callback)
            } catch (_: Exception) {
                // Ignore if already unregistered
            }
            updatesRunning = false
        }
    }

    fun stopUpdates() {
        stopFusedUpdatesOnly()
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(providersChangedReceiver)
            } catch (_: Exception) {
                // Already unregistered
            }
            receiverRegistered = false
        }
    }
}
