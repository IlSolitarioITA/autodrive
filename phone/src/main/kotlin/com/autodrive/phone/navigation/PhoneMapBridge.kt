package com.autodrive.phone.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Executes Photon geocoding and OSRM routing HTTPS requests directly over `:phone`'s cellular 4G/5G
 * network on behalf of `:headunit`, returning raw JSON over the local WebSocket in <1s.
 */
class PhoneMapBridge(
    context: Context,
    private val connector: DualNetworkConnector,
    private val preferences: PhonePreferences,
) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    init {
        scope.launch {
            connector.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.SearchQuery -> launch { handleSearchQuery(message) }
                    is AutoMessage.RouteRequest -> launch { handleRouteRequest(message) }
                    else -> Unit
                }
            }
        }
    }

    private suspend fun handleSearchQuery(request: AutoMessage.SearchQuery) {
        val cleanQuery = request.query.trim()
        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
        val bias = if (request.biasLat != null && request.biasLon != null) {
            "&lat=${request.biasLat}&lon=${request.biasLon}"
        } else {
            ""
        }

        // 1. Primary: Photon (limit=6, lang=it, mandatory User-Agent: AutoDriveApp/1.0)
        val photonUrl = "https://photon.komoot.io/api/?q=$encoded&limit=6&lang=it$bias"
        val photonResult = runCatching { executeCellularGet(photonUrl) }

        val photonHasResults = photonResult.getOrNull()?.let { body ->
            runCatching {
                (JSONObject(body).optJSONArray("features")?.length() ?: 0) > 0
            }.getOrDefault(false)
        } ?: false

        if (photonHasResults) {
            connector.send(
                AutoMessage.SearchResponse(
                    requestId = request.requestId,
                    rawJson = photonResult.getOrThrow(),
                    error = null,
                ),
            )
            return
        }

        // 2. Automatic fallback: Nominatim if Photon failed or returned 0 results
        val nominatimUrl = "https://nominatim.openstreetmap.org/search?format=json&limit=6&q=$encoded"
        val nominatimResult = runCatching {
            val rawArray = executeCellularGet(nominatimUrl)
            convertNominatimToPhotonGeoJson(rawArray)
        }

        val response = nominatimResult.fold(
            onSuccess = { geoJson ->
                AutoMessage.SearchResponse(
                    requestId = request.requestId,
                    rawJson = geoJson,
                    error = null,
                )
            },
            onFailure = { nomErr ->
                val photonErrMsg = photonResult.exceptionOrNull()?.message
                val combinedErr = when {
                    !photonErrMsg.isNullOrBlank() && !nomErr.message.isNullOrBlank() ->
                        "Errore rete ricerca (Photon: $photonErrMsg / Nominatim: ${nomErr.message})"
                    !nomErr.message.isNullOrBlank() ->
                        "Errore rete ricerca: ${nomErr.message}"
                    !photonErrMsg.isNullOrBlank() ->
                        "Errore rete ricerca: $photonErrMsg"
                    else -> "Errore rete durante la ricerca"
                }
                AutoMessage.SearchResponse(
                    requestId = request.requestId,
                    rawJson = "",
                    error = combinedErr,
                )
            },
        )
        connector.send(response)
    }

    private fun convertNominatimToPhotonGeoJson(nominatimBody: String): String {
        val arr = JSONArray(nominatimBody)
        val features = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val lat = item.optString("lat").toDoubleOrNull() ?: continue
            val lon = item.optString("lon").toDoubleOrNull() ?: continue
            val displayName = item.optString("display_name", "").trim()
            val name = item.optString("name", "").trim()
                .ifBlank { displayName.substringBefore(',').trim() }
            val subtitle = displayName.substringAfter(',', "").trim()

            val props = JSONObject().apply {
                put("name", name)
                if (subtitle.isNotBlank()) {
                    put("city", subtitle)
                }
            }
            val geom = JSONObject().apply {
                put("type", "Point")
                put("coordinates", JSONArray().put(lon).put(lat))
            }
            features.put(
                JSONObject().apply {
                    put("type", "Feature")
                    put("geometry", geom)
                    put("properties", props)
                },
            )
        }
        return JSONObject().put("features", features).toString()
    }

    private suspend fun handleRouteRequest(request: AutoMessage.RouteRequest) {
        val tomtomKey = runCatching { preferences.settings.first().tomtomApiKey.trim() }.getOrDefault("")

        val normalizedHeading = request.headingDegrees?.let { h ->
            (((h.toInt()) % 360) + 360) % 360
        }

        if (tomtomKey.isNotBlank()) {
            val tomtomResult = runCatching {
                val encodedKey = URLEncoder.encode(tomtomKey, "UTF-8")
                val headingParam = if (normalizedHeading != null) {
                    "&vehicleHeading=$normalizedHeading"
                } else {
                    ""
                }
                val routingUrl = "https://api.tomtom.com/routing/1/calculateRoute/" +
                    "${request.fromLat},${request.fromLon}:${request.toLat},${request.toLon}/json" +
                    "?traffic=true&routeType=fastest&instructionsType=text&language=it-IT" +
                    "&sectionType=traffic&sectionType=roadworks$headingParam&key=$encodedKey"
                val routingJson = executeCellularGet(routingUrl)
                val incidentsJson = fetchTomTomIncidentsForRoute(routingJson, encodedKey)

                JSONObject().apply {
                    put("provider", "tomtom")
                    put("routing", JSONObject(routingJson))
                    if (!incidentsJson.isNullOrBlank()) {
                        put("incidents", JSONObject(incidentsJson))
                    }
                }.toString()
            }

            if (tomtomResult.isSuccess) {
                connector.send(
                    AutoMessage.RouteResponse(
                        requestId = request.requestId,
                        rawJson = tomtomResult.getOrThrow(),
                        error = null,
                    ),
                )
                return
            }
            // If TomTom fails, fall through to automatic OSRM fallback.
        }

        val result = runCatching {
            val bearingsParam = if (normalizedHeading != null) {
                "&bearings=$normalizedHeading,45;"
            } else {
                ""
            }
            val url = "https://router.project-osrm.org/route/v1/driving/" +
                "${request.fromLon},${request.fromLat};${request.toLon},${request.toLat}" +
                "?overview=full&geometries=geojson&steps=true$bearingsParam"
            executeCellularGet(url)
        }

        val response = result.fold(
            onSuccess = { json ->
                AutoMessage.RouteResponse(
                    requestId = request.requestId,
                    rawJson = json,
                    error = null,
                )
            },
            onFailure = { err ->
                AutoMessage.RouteResponse(
                    requestId = request.requestId,
                    rawJson = "",
                    error = err.message ?: "Errore calcolo percorso OSRM",
                )
            },
        )
        connector.send(response)
    }

    private fun fetchTomTomIncidentsForRoute(routingJson: String, encodedKey: String): String? {
        return runCatching {
            val root = JSONObject(routingJson)
            val routes = root.optJSONArray("routes") ?: return null
            if (routes.length() == 0) return null
            val legs = routes.getJSONObject(0).optJSONArray("legs") ?: return null
            if (legs.length() == 0) return null
            val points = legs.getJSONObject(0).optJSONArray("points") ?: return null
            if (points.length() == 0) return null

            var minLat = Double.MAX_VALUE
            var maxLat = -Double.MAX_VALUE
            var minLon = Double.MAX_VALUE
            var maxLon = -Double.MAX_VALUE
            for (i in 0 until points.length()) {
                val pt = points.optJSONObject(i) ?: continue
                val lat = pt.optDouble("latitude", Double.NaN)
                val lon = pt.optDouble("longitude", Double.NaN)
                if (lat.isNaN() || lon.isNaN()) continue
                if (lat < minLat) minLat = lat
                if (lat > maxLat) maxLat = lat
                if (lon < minLon) minLon = lon
                if (lon > maxLon) maxLon = lon
            }
            if (minLat > maxLat || minLon > maxLon) return null

            val pad = 0.015
            val bbox = "${minLon - pad},${minLat - pad},${maxLon + pad},${maxLat + pad}"
            val fields = URLEncoder.encode(
                "{incidents{type,geometry{type,coordinates},properties{iconCategory,magnitudeOfDelay,events{description},from,to}}}",
                "UTF-8",
            )
            val incidentsUrl = "https://api.tomtom.com/traffic/services/5/incidentDetails" +
                "?bbox=$bbox&language=it-IT&fields=$fields&key=$encodedKey"
            executeCellularGet(incidentsUrl)
        }.getOrNull()
    }

    private fun executeCellularGet(url: String): String {
        val client = buildCellularHttpClient()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "it")
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            return resp.body?.string().orEmpty()
        }
    }

    private fun buildCellularHttpClient(): OkHttpClient {
        val cellular = resolveCellularNetwork()
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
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

    companion object {
        private const val USER_AGENT: String = "AutoDriveApp/1.0"
    }
}
