package com.autodrive.phone.navigation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class SpeedCameraNode(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val type: String, // "AUTOVELOX" or "TUTOR"
    val maxSpeedKmh: Int? = null,
)

/**
 * Queries Overpass API for `highway=speed_camera` and `enforcement=average_speed` nodes
 * along the active route bounding box or every 3 km in free drive, caching them in memory
 * and pushing directional `SpeedCameraAlert` messages to `:headunit` within 500m ahead.
 */
class PhoneSpeedCameraDetector(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val camerasById = ConcurrentHashMap<Long, SpeedCameraNode>()
    private val lastOverspeedBeepByCameraId = ConcurrentHashMap<Long, Long>()
    private val queryInFlight = AtomicBoolean(false)

    @Volatile
    private var lastFreeDriveQueryLat: Double = Double.NaN

    @Volatile
    private var lastFreeDriveQueryLon: Double = Double.NaN

    @Volatile
    private var lastFreeDriveQueryMs: Long = 0L

    @Volatile
    private var lastSentAlertMs: Long = 0L

    @Volatile
    private var activeAlertCameraId: Long? = null

    fun onRouteCalculated(
        fromLat: Double,
        fromLon: Double,
        toLat: Double,
        toLon: Double,
    ) {
        if (!fromLat.isFinite() || !fromLon.isFinite() || !toLat.isFinite() || !toLon.isFinite()) return
        val pad = 0.02
        val rawMinLat = min(fromLat, toLat) - pad
        val rawMaxLat = max(fromLat, toLat) + pad
        val rawMinLon = min(fromLon, toLon) - pad
        val rawMaxLon = max(fromLon, toLon) + pad

        // Cap bbox span to ~1.2 deg (~130km) around start so Overpass always responds fast within 6s.
        val minLat = max(rawMinLat, fromLat - 0.6)
        val maxLat = min(rawMaxLat, fromLat + 0.6)
        val minLon = max(rawMinLon, fromLon - 0.6)
        val maxLon = min(rawMaxLon, fromLon + 0.6)

        fetchCamerasInBbox(minLat, minLon, maxLat, maxLon)
    }

    fun onLocationFix(
        lat: Double,
        lon: Double,
        speedMps: Float,
        bearingDeg: Float,
        currentSpeedLimitKmh: Int? = null,
    ) {
        if (connector.state.value.wsStatus != WsClientStatus.CONNECTED) return
        if (!lat.isFinite() || !lon.isFinite()) return

        // Periodic free-drive refresh every 3 km (or first fix).
        val now = System.currentTimeMillis()
        val movedFromLastQuery = if (!lastFreeDriveQueryLat.isNaN() && !lastFreeDriveQueryLon.isNaN()) {
            haversineMeters(lastFreeDriveQueryLat, lastFreeDriveQueryLon, lat, lon)
        } else {
            Double.MAX_VALUE
        }
        if (movedFromLastQuery >= FREE_DRIVE_REFRESH_METERS && (now - lastFreeDriveQueryMs >= MIN_QUERY_COOLDOWN_MS)) {
            lastFreeDriveQueryLat = lat
            lastFreeDriveQueryLon = lon
            lastFreeDriveQueryMs = now
            val delta = 0.045 // ~5 km radius
            fetchCamerasInBbox(lat - delta, lon - delta, lat + delta, lon + delta)
        }

        evaluateAheadCameras(lat, lon, speedMps, bearingDeg, currentSpeedLimitKmh, now)
    }

    private fun evaluateAheadCameras(
        lat: Double,
        lon: Double,
        speedMps: Float,
        bearingDeg: Float,
        currentSpeedLimitKmh: Int?,
        nowMs: Long,
    ) {
        if (camerasById.isEmpty()) return

        var closestCam: SpeedCameraNode? = null
        var closestDist = Double.MAX_VALUE

        for (cam in camerasById.values) {
            val dist = haversineMeters(lat, lon, cam.lat, cam.lon)
            if (dist > ALERT_DISTANCE_METERS || dist < 10.0) continue

            // Directional filter: must be ahead within ±40° of vehicle bearing and < 35m lateral offset.
            if (speedMps >= MIN_DIRECTIONAL_SPEED_MPS && bearingDeg.isFinite()) {
                val bearingToCam = bearingDegrees(lat, lon, cam.lat, cam.lon)
                val angleDiff = angularDiffDegrees(bearingDeg.toDouble(), bearingToCam)
                if (angleDiff > MAX_AHEAD_ANGLE_DEG) continue

                val lateralMeters = dist * sin(Math.toRadians(angleDiff))
                if (lateralMeters > MAX_LATERAL_METERS) continue
            }

            if (dist < closestDist) {
                closestDist = dist
                closestCam = cam
            }
        }

        if (closestCam != null) {
            // Discreet acoustic double-beep ONLY when approaching a speed camera / tutor AND
            // exceeding the camera limit (or current road limit) by > 5 km/h (60s cooldown per camera).
            val effectiveLimit = closestCam.maxSpeedKmh ?: currentSpeedLimitKmh
            val speedKmh = speedMps * 3.6f
            if (effectiveLimit != null && effectiveLimit > 0 && speedKmh > effectiveLimit + OVERSPEED_MARGIN_KMH) {
                val lastBeep = lastOverspeedBeepByCameraId[closestCam.id] ?: 0L
                if (nowMs - lastBeep >= OVERSPEED_BEEP_COOLDOWN_MS) {
                    lastOverspeedBeepByCameraId[closestCam.id] = nowMs
                    playCameraOverspeedBeep()
                }
            }

            val roundedDist = ((closestDist / 10.0).roundToInt() * 10).coerceAtLeast(10)
            val isNewCamera = activeAlertCameraId != closestCam.id
            if (isNewCamera || (nowMs - lastSentAlertMs >= ALERT_UPDATE_THROTTLE_MS)) {
                activeAlertCameraId = closestCam.id
                lastSentAlertMs = nowMs
                scope.launch {
                    connector.send(
                        AutoMessage.SpeedCameraAlert(
                            type = closestCam.type,
                            distanceMeters = roundedDist,
                            maxSpeedKmh = closestCam.maxSpeedKmh,
                        ),
                    )
                }
            }
        } else if (activeAlertCameraId != null) {
            activeAlertCameraId = null
            lastSentAlertMs = nowMs
            scope.launch {
                connector.send(
                    AutoMessage.SpeedCameraAlert(
                        type = "",
                        distanceMeters = -1,
                        maxSpeedKmh = null,
                    ),
                )
            }
        }
    }

    private fun fetchCamerasInBbox(
        minLat: Double,
        minLon: Double,
        maxLat: Double,
        maxLon: Double,
    ) {
        if (!queryInFlight.compareAndSet(false, true)) return
        scope.launch {
            val (cellularNet, releaseCallback) = acquireCellularNetwork()
            try {
                val client = buildOutboundHttpClient(cellularNet)
                val bbox = String.format(Locale.US, "%.4f,%.4f,%.4f,%.4f", minLat, minLon, maxLat, maxLon)
                val overpassQuery =
                    "[out:json][timeout:5];(node[\"highway\"=\"speed_camera\"]($bbox);" +
                        "node[\"enforcement\"=\"average_speed\"]($bbox);" +
                        "relation[\"enforcement\"=\"average_speed\"]($bbox););out center tags;"
                val encodedBody = "data=${URLEncoder.encode(overpassQuery, "UTF-8")}"

                val request = Request.Builder()
                    .url(OVERPASS_URL)
                    .header("User-Agent", "AutoDriveApp/1.0")
                    .post(encodedBody.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                    .build()

                val responseBody = client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@launch
                    resp.body?.string().orEmpty()
                }
                if (responseBody.isBlank()) return@launch

                val root = JSONObject(responseBody)
                val elements = root.optJSONArray("elements") ?: return@launch
                for (i in 0 until elements.length()) {
                    val elem = elements.optJSONObject(i) ?: continue
                    val id = elem.optLong("id", -1L)
                    if (id <= 0L) continue

                    val center = elem.optJSONObject("center")
                    val lat = elem.optDouble("lat", center?.optDouble("lat", Double.NaN) ?: Double.NaN)
                    val lon = elem.optDouble("lon", center?.optDouble("lon", Double.NaN) ?: Double.NaN)
                    if (lat.isNaN() || lon.isNaN()) continue

                    val tags = elem.optJSONObject("tags")
                    val enforcement = tags?.optString("enforcement", "").orEmpty()
                    val type = if (enforcement.equals("average_speed", ignoreCase = true)) {
                        "TUTOR"
                    } else {
                        "AUTOVELOX"
                    }
                    val maxSpeed = tags?.optString("maxspeed", "")
                        ?.let { Regex("""(\d+)""").find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
                        ?.takeIf { it in 20..150 }

                    camerasById[id] = SpeedCameraNode(
                        id = id,
                        lat = lat,
                        lon = lon,
                        type = type,
                        maxSpeedKmh = maxSpeed,
                    )
                }

                // Keep memory cache bounded.
                if (camerasById.size > MAX_CACHED_CAMERAS) {
                    val excess = camerasById.keys.take(camerasById.size - MAX_CACHED_CAMERAS)
                    excess.forEach { camerasById.remove(it) }
                }
            } catch (t: Throwable) {
                DiagnosticLogger.logError("CAMERA", "Errore Overpass autovelox", t)
            } finally {
                releaseCallback()
                queryInFlight.set(false)
            }
        }
    }

    private suspend fun acquireCellularNetwork(): Pair<Network?, () -> Unit> {
        resolveCellularNetwork()?.let { existing ->
            return existing to {}
        }

        val deferred = CompletableDeferred<Network?>()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!deferred.isCompleted) deferred.complete(network)
            }

            override fun onUnavailable() {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }

        val registered = runCatching {
            connectivityManager.requestNetwork(request, callback, 2_500)
            true
        }.getOrDefault(false)

        if (!registered) return null to {}

        val acquired = withTimeoutOrNull(2_700L) { deferred.await() }
        if (acquired == null) {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
            return null to {}
        }
        return acquired to {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveCellularNetwork(): Network? {
        connector.getCellularNetwork()?.let { return it }
        return runCatching {
            connectivityManager.allNetworks.firstOrNull { network ->
                val caps = connectivityManager.getNetworkCapabilities(network)
                caps != null &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrNull()
    }

    private fun buildOutboundHttpClient(cellularNetwork: Network?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(18, TimeUnit.SECONDS)
        if (cellularNetwork != null) {
            builder.socketFactory(cellularNetwork.socketFactory)
            builder.dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        cellularNetwork.getAllByName(hostname).toList()
                },
            )
        }
        return builder.build()
    }

    private fun playCameraOverspeedBeep() {
        runCatching {
            val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            audioManager?.requestAudioFocus(focusRequest)
            val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 75)
            toneGen.startTone(ToneGenerator.TONE_PROP_BEEP2, 240)
            scope.launch {
                delay(350L)
                runCatching { toneGen.release() }
                runCatching { audioManager?.abandonAudioFocusRequest(focusRequest) }
            }
        }
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return r * c
    }

    private fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    private fun angularDiffDegrees(a: Double, b: Double): Double {
        val diff = abs(a - b) % 360.0
        return if (diff > 180.0) 360.0 - diff else diff
    }

    companion object {
        private const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"
        private const val FREE_DRIVE_REFRESH_METERS = 3_000.0
        private const val MIN_QUERY_COOLDOWN_MS = 15_000L
        private const val ALERT_DISTANCE_METERS = 500.0
        private const val MAX_AHEAD_ANGLE_DEG = 40.0
        private const val MAX_LATERAL_METERS = 35.0
        private const val MIN_DIRECTIONAL_SPEED_MPS = 2.0f
        private const val ALERT_UPDATE_THROTTLE_MS = 1_500L
        private const val OVERSPEED_MARGIN_KMH = 5f
        private const val OVERSPEED_BEEP_COOLDOWN_MS = 60_000L
        private const val MAX_CACHED_CAMERAS = 500
    }
}
