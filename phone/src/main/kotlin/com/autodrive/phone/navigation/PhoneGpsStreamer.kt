package com.autodrive.phone.navigation

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Zero-latency GPS streamer on `:phone`.
 * Uses direct LocationManager.GPS_PROVIDER (minTimeMs = 200L, minDistanceM = 0f, maxUpdateDelayMillis = 0L),
 * discards fixes older than 2000ms using elapsedRealtimeNanos(), and sends LocationUpdate immediately
 * over WebSocket (tcpNoDelay = true) with zero debounce or throttling.
 */
class PhoneGpsStreamer(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    private var isStreaming: Boolean = false

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (!isStreaming) return
            // Discard stale fixes older than 2000ms using monotonic elapsedRealtimeNanos().
            val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
            if (ageNanos > MAX_FIX_AGE_NANOS) return

            val ts = if (location.time > 0L) location.time else System.currentTimeMillis()
            val msg = AutoMessage.LocationUpdate(
                lat = location.latitude,
                lon = location.longitude,
                speedMps = if (location.hasSpeed()) location.speed else 0f,
                bearing = if (location.hasBearing()) location.bearing else 0f,
                accuracy = if (location.hasAccuracy()) location.accuracy else 0f,
                timestampMs = ts,
            )
            scope.launch {
                connector.send(msg)
            }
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

    @SuppressLint("MissingPermission")
    private fun startStreaming() {
        if (isStreaming) return
        val lm = locationManager ?: return
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) return

        isStreaming = true
        scope.launch(Dispatchers.Main) {
            runCatching {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val request = LocationRequest.Builder(INTERVAL_MS)
                            .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                            .setMinUpdateIntervalMillis(MIN_UPDATE_INTERVAL_MS)
                            .setMaxUpdateDelayMillis(0L)
                            .setMinUpdateDistanceMeters(MIN_DISTANCE_M)
                            .build()
                        lm.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            request,
                            appContext.mainExecutor,
                            locationListener,
                        )
                    } else {
                        lm.requestLocationUpdates(
                            LocationManager.GPS_PROVIDER,
                            INTERVAL_MS,
                            MIN_DISTANCE_M,
                            locationListener,
                            Looper.getMainLooper(),
                        )
                    }
                    lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { last ->
                        val ageMs = System.currentTimeMillis() - last.time
                        if (ageMs in 0..15_000L) {
                            locationListener.onLocationChanged(last)
                        }
                    }
                }
            }
        }
    }

    private fun stopStreaming() {
        if (!isStreaming) return
        isStreaming = false
        val lm = locationManager ?: return
        scope.launch(Dispatchers.Main) {
            runCatching { lm.removeUpdates(locationListener) }
        }
    }

    companion object {
        private const val INTERVAL_MS: Long = 200L
        private const val MIN_UPDATE_INTERVAL_MS: Long = 200L
        private const val MIN_DISTANCE_M: Float = 0f
        private const val MAX_FIX_AGE_NANOS: Long = 2_000_000_000L // 2000ms
    }
}
