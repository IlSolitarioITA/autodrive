package com.autodrive.phone.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.RoadSignPoint
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fetches nearby road signs (Traffic Lights, STOP signs, Level Crossings ONLY — excludes give_way)
 * from Overpass API over `:phone`'s cellular network and pushes them to `:headunit` via WebSocket.
 *
 * Throttled strictly: re-queries only when vehicle moves > 900m from last bbox center and
 * at least 30s elapsed since the last Overpass call.
 */
class PhoneRoadSignsDetector(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    private var lastQueryCenterLat: Double? = null

    @Volatile
    private var lastQueryCenterLon: Double? = null

    @Volatile
    private var lastQueryElapsedMs: Long = 0L

    @Volatile
    private var queryInFlight: Boolean = false

    @Volatile
    private var cachedSigns: List<RoadSignPoint> = emptyList()

    init {
        scope.launch {
            connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected && cachedSigns.isNotEmpty()) {
                        connector.send(AutoMessage.RoadSignsUpdate(signs = cachedSigns))
                    }
                }
        }
    }

    fun onLocationFix(lat: Double, lon: Double) {
        if (connector.state.value.wsStatus != WsClientStatus.CONNECTED) return
        if (queryInFlight) return

        val nowElapsed = SystemClock.elapsedRealtime()
        if (lastQueryElapsedMs > 0L && nowElapsed - lastQueryElapsedMs < MIN_QUERY_COOLDOWN_MS) {
            return
        }

        val prevLat = lastQueryCenterLat
        val prevLon = lastQueryCenterLon
        val movedEnough = prevLat == null || prevLon == null ||
            haversineMeters(prevLat, prevLon, lat, lon) >= REFRESH_DISTANCE_METERS
        if (!movedEnough) return

        queryInFlight = true
        lastQueryElapsedMs = nowElapsed
        lastQueryCenterLat = lat
        lastQueryCenterLon = lon

        scope.launch {
            try {
                val signs = fetchOverpassRoadSigns(lat, lon)
                if (signs != null) {
                    cachedSigns = signs
                    if (connector.state.value.wsStatus == WsClientStatus.CONNECTED) {
                        connector.send(AutoMessage.RoadSignsUpdate(signs = signs))
                    }
                }
            } catch (t: Throwable) {
                DiagnosticLogger.logError("ROAD_SIGNS", "Errore Overpass segnali stradali", t)
            } finally {
                queryInFlight = false
            }
        }
    }

    private fun fetchOverpassRoadSigns(centerLat: Double, centerLon: Double): List<RoadSignPoint>? {
        val latDelta = BBOX_HALF_SPAN_METERS / 111_320.0
        val lonDelta = BBOX_HALF_SPAN_METERS / (111_320.0 * cos(Math.toRadians(centerLat)).coerceAtLeast(0.15))

        val south = String.format(Locale.US, "%.5f", centerLat - latDelta)
        val north = String.format(Locale.US, "%.5f", centerLat + latDelta)
        val west = String.format(Locale.US, "%.5f", centerLon - lonDelta)
        val east = String.format(Locale.US, "%.5f", centerLon + lonDelta)

        // Explicitly query ONLY traffic_signals, stop, and level_crossing (NO give_way).
        val overpassQuery = """
            [out:json][timeout:12];
            (
              node["highway"="traffic_signals"]($south,$west,$north,$east);
              node["highway"="stop"]($south,$west,$north,$east);
              node["railway"="level_crossing"]($south,$west,$north,$east);
            );
            out body;
        """.trimIndent()

        val formBody = "data=${URLEncoder.encode(overpassQuery, "UTF-8")}"
            .toRequestBody("application/x-www-form-urlencoded".toMediaType())

        val req = Request.Builder()
            .url(OVERPASS_URL)
            .header("User-Agent", USER_AGENT)
            .post(formBody)
            .build()

        val client = buildCellularHttpClient()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        if (body.isBlank()) return null

        val elements = JSONObject(body).optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<RoadSignPoint>(elements.length().coerceAtMost(MAX_SIGNS))
        val seenIds = HashSet<Long>()
        for (i in 0 until elements.length()) {
            if (out.size >= MAX_SIGNS) break
            val el = elements.optJSONObject(i) ?: continue
            val id = el.optLong("id", 0L)
            if (id == 0L || !seenIds.add(id)) continue
            val lat = el.optDouble("lat", Double.NaN)
            val lon = el.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue
            val tags = el.optJSONObject("tags") ?: continue
            val highway = tags.optString("highway", "").lowercase(Locale.ROOT)
            val railway = tags.optString("railway", "").lowercase(Locale.ROOT)

            val signType = when {
                railway == "level_crossing" -> TYPE_LEVEL_CROSSING
                highway == "traffic_signals" -> TYPE_TRAFFIC_LIGHT
                highway == "stop" -> TYPE_STOP
                else -> continue
            }
            out.add(RoadSignPoint(id = id, lat = lat, lon = lon, type = signType))
        }
        return out
    }

    private fun buildCellularHttpClient(): OkHttpClient {
        val cellularNetwork = resolveCellularNetwork()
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

    companion object {
        const val TYPE_TRAFFIC_LIGHT = "TRAFFIC_LIGHT"
        const val TYPE_STOP = "STOP"
        const val TYPE_LEVEL_CROSSING = "LEVEL_CROSSING"

        private const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"
        private const val USER_AGENT = "AutoDriveApp/1.0"
        private const val BBOX_HALF_SPAN_METERS = 1_800.0
        private const val REFRESH_DISTANCE_METERS = 900.0
        private const val MIN_QUERY_COOLDOWN_MS = 30_000L
        private const val MAX_SIGNS = 250
    }
}
