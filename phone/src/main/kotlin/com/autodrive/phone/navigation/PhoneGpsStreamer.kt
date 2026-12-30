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
import com.autodrive.phone.diagnostics.DiagnosticLogger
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
 * High-precision, zero-lag automotive GPS streamer on `:phone`.
 * - Primary: direct `LocationManager.GPS_PROVIDER` (`maxUpdateDelayMillis = 0L`, 250ms interval)
 *   for instant hardware Doppler speed and minimal latency.
 * - Fallback: `FusedLocationProviderClient` (`PRIORITY_HIGH_ACCURACY`, `GRANULARITY_FINE`,
 *   `maxUpdateDelayMillis = 0L`) if direct GPS provider is unavailable.
 * - Uses hardware Doppler `location.speed` directly (clamped to `0f` below `0.8 m/s`) without
 *   Kalman velocity distortion, and attaches real `fixTimestampElapsedMs`.
 * - Attaches Italian anti-overpass free-drive road speed limits (`speedLimitKmh`).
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

    @Volatile
    private var prevFallbackLocation: Location? = null

    @Volatile
    private var lastForwardedElapsedNanos: Long = 0L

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
        // Discard stale fixes older than 2000ms or older than the latest already-forwarded fix.
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        val ageNanos = nowNanos - location.elapsedRealtimeNanos
        if (ageNanos > MAX_FIX_AGE_NANOS) return
        if (location.elapsedRealtimeNanos <= lastForwardedElapsedNanos) return
        if (location.hasAccuracy() && location.accuracy > MAX_ACCURACY_METERS) return

        lastForwardedElapsedNanos = location.elapsedRealtimeNanos

        val ts = if (location.time > 0L) location.time else System.currentTimeMillis()
        val elapsedMs = location.elapsedRealtimeNanos / 1_000_000L
        val fixAgeMs = (ageNanos / 1_000_000L).coerceAtLeast(0L)

        // Resilient speed calculation:
        // 1. Hardware Doppler speed when from GPS_PROVIDER or > 0.3 m/s.
        // 2. Otherwise fallback distanceBetween / dtSec when 0.2s <= dtSec <= 5.0s and accuracy <= 35m.
        val isDirectGps = location.provider.equals(LocationManager.GPS_PROVIDER, ignoreCase = true)
        val rawSpeedMps = if (location.hasSpeed() && location.speed >= 0f && (isDirectGps || location.speed > 0.3f)) {
            location.speed
        } else {
            computeFallbackSpeedMps(location)
        }
        prevFallbackLocation = location
        val cleanSpeedMps = if (rawSpeedMps < ZERO_SPEED_THRESHOLD_MPS) 0f else rawSpeedMps

        val filtered = kalmanFilter.process(
            lat = location.latitude,
            lon = location.longitude,
            speedMps = cleanSpeedMps,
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
            speedMps = cleanSpeedMps,
            headingDeg = filtered.bearing,
        )
        onValidLocationFix?.invoke(
            filtered.lat,
            filtered.lon,
            cleanSpeedMps,
            filtered.bearing,
            speedLimitResolver.currentSpeedLimitKmh,
        )

        val msg = AutoMessage.LocationUpdate(
            lat = filtered.lat,
            lon = filtered.lon,
            speedMps = cleanSpeedMps,
            bearing = filtered.bearing,
            accuracy = filtered.accuracy,
            timestampMs = filtered.timestampMs,
            speedLimitKmh = speedLimitResolver.currentSpeedLimitKmh,
            fixTimestampElapsedMs = elapsedMs,
            fixAgeMs = fixAgeMs,
        )
        scope.launch {
            connector.send(msg)
        }
    }

    private fun computeFallbackSpeedMps(current: Location): Float {
        if (current.hasAccuracy() && current.accuracy > FALLBACK_SPEED_MAX_ACCURACY_M) return 0f
        val prev = prevFallbackLocation ?: return 0f
        val dtSec = ((current.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1_000_000_000.0)
        if (dtSec < 0.2 || dtSec > 5.0) return 0f
        val distResult = FloatArray(1)
        Location.distanceBetween(prev.latitude, prev.longitude, current.latitude, current.longitude, distResult)
        val speed = (distResult[0].toDouble() / dtSec).toFloat()
        return if (speed.isFinite() && speed in 0f..70f) speed else 0f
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
        prevFallbackLocation = null
        lastForwardedElapsedNanos = 0L
        isStreaming = true
        DiagnosticLogger.logInfo("GPS", "GPS attivo su smartphone (sorgente primaria per headunit)")

        // Immediately send the last known location so :headunit centers the map right away
        // without waiting for a cold GPS fix (works even when phone screen is off).
        emitImmediateLastKnownLocation()

        scope.launch(Dispatchers.Main) {
            // Run BOTH direct hardware GPS_PROVIDER (minTime=0) AND high-accuracy FusedLocation in parallel,
            // forwarding whichever produces the freshest elapsedRealtimeNanos fix.
            startDirectPlatformGps()
            val fusedStarted = fusedClient?.let { client ->
                runCatching {
                    val req = FusedLocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, FUSED_INTERVAL_MS)
                        .setGranularity(Granularity.GRANULARITY_FINE)
                        .setMinUpdateIntervalMillis(FUSED_MIN_UPDATE_INTERVAL_MS)
                        .setMaxUpdateDelayMillis(0L)
                        .setWaitForAccurateLocation(false)
                        .build()
                    client.requestLocationUpdates(req, fusedCallback, Looper.getMainLooper())
                    true
                }.getOrDefault(false)
            } ?: false
            usingFusedClient = fusedStarted
        }
    }

    @SuppressLint("MissingPermission")
    private fun emitImmediateLastKnownLocation() {
        val lm = locationManager
        val platformBest = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        ).mapNotNull { provider ->
            runCatching { lm?.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }

        if (platformBest != null) {
            sendLastKnownSeedLocation(platformBest)
        }

        fusedClient?.let { client ->
            runCatching {
                client.lastLocation.addOnSuccessListener { fusedLoc ->
                    if (fusedLoc != null && isStreaming && lastForwardedElapsedNanos == 0L) {
                        if (platformBest == null || fusedLoc.time > platformBest.time) {
                            sendLastKnownSeedLocation(fusedLoc)
                        }
                    }
                }
            }
        }
    }

    private fun sendLastKnownSeedLocation(location: Location) {
        if (!isStreaming) return
        val ageMs = (System.currentTimeMillis() - location.time).coerceAtLeast(0L)
        if (ageMs > LAST_KNOWN_MAX_AGE_MS) return
        val msg = AutoMessage.LocationUpdate(
            lat = location.latitude,
            lon = location.longitude,
            speedMps = 0f,
            bearing = if (location.hasBearing()) location.bearing else 0f,
            accuracy = if (location.hasAccuracy()) location.accuracy else 25f,
            timestampMs = System.currentTimeMillis(),
            speedLimitKmh = speedLimitResolver.currentSpeedLimitKmh,
            fixTimestampElapsedMs = SystemClock.elapsedRealtime(),
            fixAgeMs = 0L,
        )
        scope.launch {
            connector.send(msg)
        }
    }

    @SuppressLint("MissingPermission")
    private fun startDirectPlatformGps(): Boolean {
        val lm = locationManager ?: return false
        return runCatching {
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) return@runCatching false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val request = PlatformLocationRequest.Builder(DIRECT_GPS_INTERVAL_MS)
                    .setQuality(PlatformLocationRequest.QUALITY_HIGH_ACCURACY)
                    .setMinUpdateIntervalMillis(0L)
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
                    0L,
                    MIN_DISTANCE_M,
                    platformListener,
                    Looper.getMainLooper(),
                )
            }
            true
        }.getOrDefault(false)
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
        private const val DIRECT_GPS_INTERVAL_MS: Long = 0L
        private const val FUSED_INTERVAL_MS: Long = 250L
        private const val FUSED_MIN_UPDATE_INTERVAL_MS: Long = 200L
        private const val MIN_DISTANCE_M: Float = 0f
        private const val MAX_ACCURACY_METERS: Float = 45f
        private const val FALLBACK_SPEED_MAX_ACCURACY_M: Float = 35f
        private const val ZERO_SPEED_THRESHOLD_MPS: Float = 0.7f // ~2.5 km/h anti-jitter floor
        private const val MAX_FIX_AGE_NANOS: Long = 2_000_000_000L // 2000ms
        private const val LAST_KNOWN_MAX_AGE_MS: Long = 30L * 60L * 1_000L // 30 min seed window
    }
}
