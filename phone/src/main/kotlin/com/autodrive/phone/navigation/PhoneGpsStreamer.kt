package com.autodrive.phone.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest as PlatformLocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Granularity
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest as FusedLocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * High-precision automotive GPS streamer on `:phone`.
 * - Primary: FusedLocationProviderClient (PRIORITY_HIGH_ACCURACY, GRANULARITY_FINE,
 *   interval = 250ms, minUpdateInterval = 200ms, maxUpdateDelay = 0ms).
 * - Fallback: direct LocationManager.GPS_PROVIDER if Play Services FusedLocation is unavailable.
 * - Filters incoming fixes through a constant-velocity 2D Kalman Filter (rejecting accuracy > 25m
 *   and impossible > 70 m/s jumps, freezing bearing < 2.0 m/s).
 * - Attaches anti-overpass free-drive road speed limits (`speedLimitKmh`).
 */
class PhoneGpsStreamer(
    context: Context,
    private val connector: DualNetworkConnector,
    preferences: PhonePreferences,
    private val onValidLocationFix: ((Double, Double, Float, Float, Int?) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val fusedClient: FusedLocationProviderClient? = runCatching {
        LocationServices.getFusedLocationProviderClient(appContext)
    }.getOrNull()

    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val kalmanFilter = GpsKalmanFilter2D()
    private val speedLimitResolver = PhoneSpeedLimitResolver(appContext, connector, preferences)

    @Volatile
    private var isStreaming: Boolean = false

    @Volatile
    private var usingFusedClient: Boolean = false

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            handleRawLocation(location)
        }
    }

    private val platformListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleRawLocation(location)
        }

        @Deprecated("Deprecated in Android API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    init {
        scope.launch {
            connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        startStreaming()
                    } else {
                        stopStreaming()
                    }
                }
        }
    }

    private fun handleRawLocation(location: Location) {
        if (!isStreaming) return
        // Discard stale fixes older than 2000ms using monotonic elapsedRealtimeNanos().
        val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        if (ageNanos > MAX_FIX_AGE_NANOS) return

        val ts = if (location.time > 0L) location.time else System.currentTimeMillis()
        val elapsedMs = location.elapsedRealtimeNanos / 1_000_000L
        val filtered = kalmanFilter.process(
            lat = location.latitude,
            lon = location.longitude,
            speedMps = if (location.hasSpeed()) location.speed else 0f,
            hasBearing = location.hasBearing(),
            rawBearing = if (location.hasBearing()) location.bearing else 0f,
            hasAccuracy = location.hasAccuracy(),
            accuracy = if (location.hasAccuracy()) location.accuracy else 0f,
            elapsedMs = elapsedMs,
            timestampMs = ts,
        ) ?: return

        // Non-blocking background speed-limit lookup (throttled every 5s or 150m).
        speedLimitResolver.onLocationFix(
            lat = filtered.lat,
            lon = filtered.lon,
            speedMps = filtered.speedMps,
            headingDeg = filtered.bearing,
        )
        onValidLocationFix?.invoke(
            filtered.lat,
            filtered.lon,
            filtered.speedMps,
            filtered.bearing,
            speedLimitResolver.currentSpeedLimitKmh,
        )

        val msg = AutoMessage.LocationUpdate(
            lat = filtered.lat,
            lon = filtered.lon,
            speedMps = filtered.speedMps,
            bearing = filtered.bearing,
            accuracy = filtered.accuracy,
            timestampMs = filtered.timestampMs,
            speedLimitKmh = speedLimitResolver.currentSpeedLimitKmh,
        )
        scope.launch {
            connector.send(msg)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startStreaming() {
        if (isStreaming) return
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) return

        kalmanFilter.reset()
        isStreaming = true

        scope.launch(Dispatchers.Main) {
            val fusedStarted = fusedClient?.let { client ->
                runCatching {
                    val req = FusedLocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, INTERVAL_MS)
                        .setGranularity(Granularity.GRANULARITY_FINE)
                        .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
                        .setMaxUpdateDelayMillis(0L)
                        .build()
                    client.requestLocationUpdates(req, fusedCallback, Looper.getMainLooper())
                    true
                }.getOrDefault(false)
            } ?: false

            if (fusedStarted) {
                usingFusedClient = true
            } else {
                usingFusedClient = false
                startPlatformGpsFallback()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startPlatformGpsFallback() {
        val lm = locationManager ?: return
        runCatching {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val request = PlatformLocationRequest.Builder(INTERVAL_MS)
                        .setQuality(PlatformLocationRequest.QUALITY_HIGH_ACCURACY)
                        .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
                        .setMaxUpdateDelayMillis(0L)
                        .setMinUpdateDistanceMeters(MIN_DISTANCE_M)
                        .build()
                    lm.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        request,
                        appContext.mainExecutor,
                        platformListener,
                    )
                } else {
                    lm.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        INTERVAL_MS,
                        MIN_DISTANCE_M,
                        platformListener,
                        Looper.getMainLooper(),
                    )
                }
            }
        }
    }

    private fun stopStreaming() {
        if (!isStreaming) return
        isStreaming = false
        kalmanFilter.reset()
        scope.launch(Dispatchers.Main) {
            if (usingFusedClient) {
                runCatching { fusedClient?.removeLocationUpdates(fusedCallback) }
                usingFusedClient = false
            }
            runCatching { locationManager?.removeUpdates(platformListener) }
        }
    }

    companion object {
        private const val INTERVAL_MS: Long = 250L
        private const val MIN_UPDATE_INTERVAL_MS: Long = 200L
        private const val MIN_DISTANCE_M: Float = 0f
        private const val MAX_FIX_AGE_NANOS: Long = 2_000_000_000L // 2000ms
    }
}
