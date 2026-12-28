package com.autodrive.phone.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Resolves free-drive road speed limits over `:phone`'s cellular 4G/5G network with
 * overpass / secondary-road protection:
 * - Queries TomTom Reverse Geocode (`returnSpeedLimit=true&heading=...`) when API key is configured,
 *   falling back to Overpass/OSM (`maxspeed`) with road-orientation filtering.
 * - Throttled to at most once every 5s or 150m driven.
 * - Rejects roads whose orientation differs by > 35° from the vehicle heading.
 * - Rejects sudden drops (e.g., 130/110 -> 50 km/h) while driving steadily above 90 km/h.
 * - Applies 2-reading hysteresis before switching to a new speed limit.
 */
class PhoneSpeedLimitResolver(
    context: Context,
    private val connector: DualNetworkConnector,
    private val preferences: PhonePreferences,
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    var currentSpeedLimitKmh: Int? = null
        private set

    @Volatile
    private var pendingLimitKmh: Int? = null

    @Volatile
    private var pendingConfirmCount: Int = 0

    @Volatile
    private var lastQueryTimeMs: Long = 0L

    @Volatile
    private var lastQueryLat: Double = Double.NaN

    @Volatile
    private var lastQueryLon: Double = Double.NaN

    @Volatile
    private var queryInFlight: Boolean = false

    @Volatile
    private var lastLoggedKey: String = ""

    fun reset() {
        currentSpeedLimitKmh = null
        pendingLimitKmh = null
        pendingConfirmCount = 0
        lastQueryTimeMs = 0L
        lastQueryLat = Double.NaN
        lastQueryLon = Double.NaN
    }

    fun onLocationFix(
        lat: Double,
        lon: Double,
        speedMps: Float,
        headingDeg: Float,
    ) {
        if (queryInFlight) return
        val now = System.currentTimeMillis()
        val elapsedMs = now - lastQueryTimeMs
        val movedMeters = if (!lastQueryLat.isNaN() && !lastQueryLon.isNaN()) {
            haversineMeters(lastQueryLat, lastQueryLon, lat, lon)
        } else {
            Double.MAX_VALUE
        }

        if (elapsedMs < MIN_QUERY_INTERVAL_MS && movedMeters < MIN_QUERY_DISTANCE_METERS) {
            return
        }

        queryInFlight = true
        lastQueryTimeMs = now
        lastQueryLat = lat
        lastQueryLon = lon

        scope.launch {
            try {
                val normalizedHeading = (((headingDeg.toInt()) % 360) + 360) % 360
                val tomtomKey = runCatching { preferences.settings.first().tomtomApiKey.trim() }.getOrDefault("")
                var sourceTag = "OVERPASS"
                val candidate = if (tomtomKey.isNotBlank()) {
                    val rev = queryTomTomReverseGeocode(lat, lon, normalizedHeading, tomtomKey)
                    if (rev != null) {
                        sourceTag = "TOMTOM_REV"
                        rev
                    } else {
                        sourceTag = "OVERPASS"
                        queryOverpassSpeedLimit(lat, lon, normalizedHeading, speedMps)
                    }
                } else {
                    queryOverpassSpeedLimit(lat, lon, normalizedHeading, speedMps)
                }

                if (candidate != null && candidate in 10..200) {
                    val prev = currentSpeedLimitKmh
                    applyWithOverpassGuardAndHysteresis(candidate, speedMps)
                    val updated = currentSpeedLimitKmh
                    val logKey = "$sourceTag:$updated"
                    if (updated != null && (updated != prev || logKey != lastLoggedKey)) {
                        lastLoggedKey = logKey
                        DiagnosticLogger.logInfo("SPEED_LIMIT", "Limite rilevato ($sourceTag): $updated km/h")
                    }
                }
            } catch (t: Throwable) {
                val errKey = "ERR:${t.javaClass.simpleName}"
                if (errKey != lastLoggedKey) {
                    lastLoggedKey = errKey
                    DiagnosticLogger.logError("SPEED_LIMIT", "Errore rilevamento limite velocità", t)
                }
            } finally {
                queryInFlight = false
            }
        }
    }

    private fun applyWithOverpassGuardAndHysteresis(candidateKmh: Int, speedMps: Float) {
        val current = currentSpeedLimitKmh
        val speedKmh = speedMps * 3.6f

        // Overpass / side-road guard: while cruising steadily at high speed on a fast road (>= 90 km/h limit),
        // ignore abrupt downward jumps to <= 50 km/h caused by overpasses or parallel urban streets.
        if (current != null &&
            current >= 90 &&
            speedKmh > 80f &&
            candidateKmh <= 50
        ) {
            return
        }

        // Accept immediately on first valid reading so the sign appears right away.
        if (current == null) {
            currentSpeedLimitKmh = candidateKmh
            pendingLimitKmh = null
            pendingConfirmCount = 0
            return
        }

        if (current == candidateKmh) {
            pendingLimitKmh = null
            pendingConfirmCount = 0
            return
        }

        // Hysteresis: require 2 consecutive coherent readings to accept a new speed limit.
        if (pendingLimitKmh == candidateKmh) {
            pendingConfirmCount++
            if (pendingConfirmCount >= REQUIRED_CONSECUTIVE_READINGS) {
                currentSpeedLimitKmh = candidateKmh
                pendingLimitKmh = null
                pendingConfirmCount = 0
            }
        } else {
            pendingLimitKmh = candidateKmh
            pendingConfirmCount = 1
        }
    }

    private fun queryTomTomReverseGeocode(
        lat: Double,
        lon: Double,
        headingDeg: Int,
        apiKey: String,
    ): Int? {
        return runCatching {
            val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
            val url = "https://api.tomtom.com/search/2/reverseGeocode/$lat,$lon.json" +
                "?returnSpeedLimit=true&heading=$headingDeg&radius=25&key=$encodedKey"
            val body = executeCellularGet(url)
            val root = JSONObject(body)
            val addresses = root.optJSONArray("addresses") ?: return@runCatching null
            if (addresses.length() == 0) return@runCatching null
            val firstEntry = addresses.getJSONObject(0)
            val addrObj = firstEntry.optJSONObject("address")
            val rawLimit = addrObj?.optString("speedLimit", "")?.takeIf { it.isNotBlank() }
                ?: firstEntry.optString("speedLimit", "")
            parseSpeedLimitString(rawLimit)
        }.getOrNull()
    }

    private fun queryOverpassSpeedLimit(
        lat: Double,
        lon: Double,
        headingDeg: Int,
        speedMps: Float,
    ): Int? {
        return runCatching {
            // 35m radius querying all highway ways so Italian OSM defaults also work when maxspeed is omitted.
            val query = "[out:json][timeout:4];way(around:35,$lat,$lon)[\"highway\"];out tags geom 10;"
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://overpass-api.de/api/interpreter?data=$encoded"
            val body = executeCellularGet(url)
            val root = JSONObject(body)
            val elements = root.optJSONArray("elements") ?: return@runCatching null

            var bestLimit: Int? = null
            var bestDistanceM = Double.MAX_VALUE
            val checkOrientation = speedMps >= 2.0f

            for (i in 0 until elements.length()) {
                val el = elements.optJSONObject(i) ?: continue
                val tags = el.optJSONObject("tags") ?: continue
                val limit = resolveItalianOsmSpeedLimit(tags) ?: continue
                val geom = el.optJSONArray("geometry")

                if (geom != null && geom.length() >= 2) {
                    val closest = computeClosestSegmentDistanceAndBearing(lat, lon, geom)
                    if (closest != null) {
                        val (segDistM, roadBearing) = closest
                        if (checkOrientation) {
                            val diff = bidirectionalAngleDiff(headingDeg.toDouble(), roadBearing)
                            // Overpass protection: discard crossing roads differing by > 35°.
                            if (diff > MAX_ROAD_HEADING_DIFF_DEG) continue
                        }
                        if (segDistM < bestDistanceM) {
                            bestDistanceM = segDistM
                            bestLimit = limit
                        }
                        continue
                    }
                }
                if (bestLimit == null) {
                    bestLimit = limit
                }
            }
            bestLimit
        }.getOrNull()
    }

    private fun resolveItalianOsmSpeedLimit(tags: JSONObject): Int? {
        val rawMaxSpeed = tags.optString("maxspeed", "").trim()
        if (rawMaxSpeed.isNotBlank()) {
            parseSpeedLimitString(rawMaxSpeed)?.let { return it }
        }
        return when (tags.optString("highway", "").trim().lowercase()) {
            "motorway", "motorway_link" -> 130
            "trunk", "trunk_link" -> 110
            "primary", "secondary" -> 90
            "residential", "living_street", "unclassified" -> 50
            else -> null
        }
    }

    private fun computeClosestSegmentDistanceAndBearing(
        lat: Double,
        lon: Double,
        geom: org.json.JSONArray,
    ): Pair<Double, Double>? {
        var bestDist = Double.MAX_VALUE
        var bestBearing: Double? = null
        for (i in 0 until geom.length() - 1) {
            val p1 = geom.optJSONObject(i) ?: continue
            val p2 = geom.optJSONObject(i + 1) ?: continue
            val lat1 = p1.optDouble("lat", Double.NaN)
            val lon1 = p1.optDouble("lon", Double.NaN)
            val lat2 = p2.optDouble("lat", Double.NaN)
            val lon2 = p2.optDouble("lon", Double.NaN)
            if (lat1.isNaN() || lon1.isNaN() || lat2.isNaN() || lon2.isNaN()) continue
            val midLat = (lat1 + lat2) * 0.5
            val midLon = (lon1 + lon2) * 0.5
            val d = haversineMeters(lat, lon, midLat, midLon)
            if (d < bestDist) {
                bestDist = d
                bestBearing = computeBearingDegrees(lat1, lon1, lat2, lon2)
            }
        }
        return bestBearing?.let { bestDist to it }
    }

    private fun computeBearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)) % 360.0) + 360.0) % 360.0
    }

    private fun bidirectionalAngleDiff(a: Double, b: Double): Double {
        val d1 = abs(((a - b + 540.0) % 360.0) - 180.0)
        val d2 = abs(((a - ((b + 180.0) % 360.0) + 540.0) % 360.0) - 180.0)
        return minOf(d1, d2)
    }

    private fun parseSpeedLimitString(raw: String): Int? {
        val clean = raw.trim().uppercase()
        if (clean.isBlank()) return null
        when (clean) {
            "IT:URBAN" -> return 50
            "IT:RURAL" -> return 90
            "IT:MOTORWAY" -> return 130
            "IT:TRUNK" -> return 110
        }
        val match = Regex("""\d+(\.\d+)?""").find(clean) ?: return null
        val num = match.value.toDoubleOrNull()?.roundToInt() ?: return null
        return if (clean.contains("MPH")) {
            (num * 1.60934).roundToInt()
        } else {
            num
        }
    }

    private fun executeCellularGet(url: String): String {
        val client = buildCellularHttpClient()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AutoDriveApp/1.0")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun buildCellularHttpClient(): OkHttpClient {
        val cellular = resolveCellularNetwork()
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .followRedirects(true)
        if (cellular != null) {
            builder.socketFactory(cellular.socketFactory)
            builder.dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        cellular.getAllByName(hostname).toList()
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
        val dLat = (lat2 - lat1) * 111_320.0
        val dLon = (lon2 - lon1) * 111_320.0 * cos(Math.toRadians((lat1 + lat2) * 0.5)).coerceAtLeast(0.01)
        return hypot(dLat, dLon)
    }

    companion object {
        private const val MIN_QUERY_INTERVAL_MS: Long = 5_000L
        private const val MIN_QUERY_DISTANCE_METERS: Double = 150.0
        private const val MAX_ROAD_HEADING_DIFF_DEG: Double = 35.0
        private const val REQUIRED_CONSECUTIVE_READINGS: Int = 2
    }
}
