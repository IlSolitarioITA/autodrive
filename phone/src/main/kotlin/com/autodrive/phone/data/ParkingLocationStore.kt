package com.autodrive.phone.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

data class ParkedCarLocation(
    val lat: Double,
    val lon: Double,
    val timestampMs: Long,
    val address: String? = null,
)

/**
 * Automatically remembers the last valid GPS location when the car's Bluetooth disconnects,
 * persisting it in SharedPreferences so the user can walk back to their parked car.
 */
class ParkingLocationStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    private var lastLiveLat: Double = Double.NaN

    @Volatile
    private var lastLiveLon: Double = Double.NaN

    @Volatile
    private var lastLiveFixMs: Long = 0L

    @Volatile
    private var lastSavedTriggerMs: Long = 0L

    private val _parkedLocation = MutableStateFlow(loadSaved())
    val parkedLocation: StateFlow<ParkedCarLocation?> = _parkedLocation.asStateFlow()

    fun updateLastKnownFix(lat: Double, lon: Double) {
        if (!lat.isFinite() || !lon.isFinite()) return
        lastLiveLat = lat
        lastLiveLon = lon
        lastLiveFixMs = System.currentTimeMillis()
    }

    fun saveCurrentParkingLocation() {
        val now = System.currentTimeMillis()
        // Deduplicate rapid disconnect callbacks from multiple BT receivers.
        if (now - lastSavedTriggerMs < SAVE_DEBOUNCE_MS) return

        val coords = resolveBestAvailableCoords(now) ?: return
        lastSavedTriggerMs = now

        val initial = ParkedCarLocation(
            lat = coords.first,
            lon = coords.second,
            timestampMs = now,
            address = null,
        )
        persist(initial)
        _parkedLocation.value = initial

        // Best-effort reverse geocoding in background to enrich with street address.
        scope.launch {
            val resolvedAddress = reverseGeocodeAddress(coords.first, coords.second)
            if (!resolvedAddress.isNullOrBlank()) {
                val current = _parkedLocation.value
                if (current != null && current.timestampMs == now) {
                    val enriched = current.copy(address = resolvedAddress)
                    persist(enriched)
                    _parkedLocation.value = enriched
                }
            }
        }
    }

    fun clearParkingLocation() {
        prefs.edit().clear().apply()
        _parkedLocation.value = null
    }

    @SuppressLint("MissingPermission")
    private fun resolveBestAvailableCoords(nowMs: Long): Pair<Double, Double>? {
        if (!lastLiveLat.isNaN() && !lastLiveLon.isNaN() && (nowMs - lastLiveFixMs) <= MAX_LIVE_FIX_AGE_MS) {
            return lastLiveLat to lastLiveLon
        }

        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        val lm = locationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
        )
        var best: Location? = null
        for (provider in providers) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best?.let { it.latitude to it.longitude }
    }

    @Suppress("DEPRECATION")
    private fun reverseGeocodeAddress(lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        return runCatching {
            val geocoder = Geocoder(appContext, Locale.ITALIAN)
            val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Synchronous fallback still works cleanly on IO thread, or null if restricted.
                geocoder.getFromLocation(lat, lon, 1)
            } else {
                geocoder.getFromLocation(lat, lon, 1)
            }
            val addr = list?.firstOrNull() ?: return@runCatching null
            val street = listOfNotNull(
                addr.thoroughfare?.takeIf { it.isNotBlank() },
                addr.subThoroughfare?.takeIf { it.isNotBlank() },
            ).joinToString(" ")
            val city = addr.locality?.takeIf { it.isNotBlank() }
                ?: addr.subAdminArea?.takeIf { it.isNotBlank() }
            listOfNotNull(
                street.takeIf { it.isNotBlank() },
                city,
            ).joinToString(", ").takeIf { it.isNotBlank() }
                ?: addr.getAddressLine(0)?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun persist(location: ParkedCarLocation) {
        prefs.edit()
            .putString(KEY_LAT, location.lat.toString())
            .putString(KEY_LON, location.lon.toString())
            .putLong(KEY_TIMESTAMP_MS, location.timestampMs)
            .putString(KEY_ADDRESS, location.address)
            .apply()
    }

    private fun loadSaved(): ParkedCarLocation? {
        val lat = prefs.getString(KEY_LAT, null)?.toDoubleOrNull() ?: return null
        val lon = prefs.getString(KEY_LON, null)?.toDoubleOrNull() ?: return null
        val ts = prefs.getLong(KEY_TIMESTAMP_MS, 0L)
        if (ts <= 0L) return null
        val addr = prefs.getString(KEY_ADDRESS, null)?.takeIf { it.isNotBlank() }
        return ParkedCarLocation(lat = lat, lon = lon, timestampMs = ts, address = addr)
    }

    companion object {
        private const val PREFS_NAME = "autodrive_parking_pin"
        private const val KEY_LAT = "lat"
        private const val KEY_LON = "lon"
        private const val KEY_TIMESTAMP_MS = "timestamp_ms"
        private const val KEY_ADDRESS = "address"
        private const val SAVE_DEBOUNCE_MS = 5_000L
        private const val MAX_LIVE_FIX_AGE_MS = 5L * 60L * 1_000L
    }
}
