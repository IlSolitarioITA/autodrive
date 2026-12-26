package com.autodrive.phone.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.autodrive.phone.audio.PhoneTtsManager
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.protocol.AlongRoutePoi
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.TrafficSegment
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Executes Photon geocoding and OSRM routing HTTPS requests directly over `:phone`'s cellular 4G/5G
 * network on behalf of `:headunit`, returning raw JSON over the local WebSocket in <1s.
 */
class PhoneMapBridge(
    context: Context,
    private val connector: DualNetworkConnector,
    private val preferences: PhonePreferences,
    private val ttsManager: PhoneTtsManager,
    private val onRouteCalculated: ((Double, Double, Double, Double) -> Unit)? = null,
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
                    is AutoMessage.VoiceNavigateDestination -> launch { handleVoiceNavigateDestination(message) }
                    is AutoMessage.AlongRoutePoiRequest -> launch { handleAlongRoutePoiRequest(message) }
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

    private suspend fun handleVoiceNavigateDestination(request: AutoMessage.VoiceNavigateDestination) {
        val cleanQuery = request.query.trim()
        if (cleanQuery.isEmpty()) return

        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
        val bias = if (request.fromLat != null && request.fromLon != null) {
            "&lat=${request.fromLat}&lon=${request.fromLon}"
        } else {
            ""
        }

        // 1. Geocode via Photon -> automatic Nominatim fallback on cellular 4G/5G.
        val geoJson = runCatching {
            val body = executeCellularGet("https://photon.komoot.io/api/?q=$encoded&limit=3&lang=it$bias")
            val count = JSONObject(body).optJSONArray("features")?.length() ?: 0
            if (count > 0) body else null
        }.getOrNull() ?: runCatching {
            val rawArray = executeCellularGet("https://nominatim.openstreetmap.org/search?format=json&limit=3&q=$encoded")
            convertNominatimToPhotonGeoJson(rawArray)
        }.getOrNull()

        val bestPlace = geoJson?.let { extractTopGeocodedPlace(it, cleanQuery) }
        if (bestPlace == null) {
            ttsManager.speak("Non ho trovato la località $cleanQuery", priority = true)
            return
        }

        val (placeLabel, destLat, destLon) = bestPlace
        val startLat = request.fromLat ?: 45.4642
        val startLon = request.fromLon ?: 9.1900

        onRouteCalculated?.invoke(startLat, startLon, destLat, destLon)

        // 2. Immediately calculate route (TomTom if API key present, else OSRM).
        val routeJson = computeRouteJson(
            fromLat = startLat,
            fromLon = startLon,
            toLat = destLat,
            toLon = destLon,
            headingDegrees = request.headingDegrees,
        )

        if (routeJson.isNullOrBlank()) {
            ttsManager.speak("Impossibile calcolare il percorso verso $placeLabel", priority = true)
            return
        }

        connector.send(
            AutoMessage.DirectRoutePush(
                destinationLabel = placeLabel,
                destLat = destLat,
                destLon = destLon,
                rawRouteJson = routeJson,
                trafficSegments = extractTrafficBarSegments(routeJson),
            ),
        )
        ttsManager.speak("Avvio la navigazione verso $placeLabel", priority = true)
    }

    private fun extractTopGeocodedPlace(
        photonGeoJson: String,
        fallbackLabel: String,
    ): Triple<String, Double, Double>? {
        return runCatching {
            val features = JSONObject(photonGeoJson).optJSONArray("features") ?: return null
            if (features.length() == 0) return null
            val feat = features.getJSONObject(0)
            val coords = feat.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return null
            if (coords.length() < 2) return null
            val lon = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            if (lat.isNaN() || lon.isNaN()) return null

            val props = feat.optJSONObject("properties") ?: JSONObject()
            val name = props.optString("name", "").trim()
                .ifBlank { props.optString("street", "").trim() }
                .ifBlank { props.optString("city", "").trim() }
                .ifBlank { fallbackLabel }
            Triple(name, lat, lon)
        }.getOrNull()
    }

    private suspend fun handleAlongRoutePoiRequest(request: AutoMessage.AlongRoutePoiRequest) {
        val points = mutableListOf<Pair<Double, Double>>()
        var i = 0
        while (i + 1 < request.routeSamplePoints.size) {
            points.add(request.routeSamplePoints[i] to request.routeSamplePoints[i + 1])
            i += 2
        }
        if (points.isEmpty()) {
            connector.send(
                AutoMessage.AlongRoutePoiResponse(
                    requestId = request.requestId,
                    category = request.category,
                    pois = emptyList(),
                    error = "Nessun percorso attivo per cercare POI",
                ),
            )
            return
        }

        val tomtomKey = runCatching { preferences.settings.first().tomtomApiKey.trim() }.getOrDefault("")
        val searchQuery = when (request.category.lowercase()) {
            "benzinaio", "fuel", "distributore" -> "distributore carburante"
            "area di servizio", "services", "autogrill" -> "area di servizio"
            "parcheggio", "parking" -> "parcheggio"
            else -> request.category
        }

        val pois = if (tomtomKey.isNotBlank()) {
            queryTomTomAlongRoute(searchQuery, request.category, points, tomtomKey)
                .ifEmpty { queryOverpassAlongRoute(request.category, points) }
        } else {
            queryOverpassAlongRoute(request.category, points)
        }

        connector.send(
            AutoMessage.AlongRoutePoiResponse(
                requestId = request.requestId,
                category = request.category,
                pois = pois.take(3),
                error = if (pois.isEmpty()) "Nessun ${request.category} trovato lungo i prossimi 15 km" else null,
            ),
        )
    }

    private fun queryTomTomAlongRoute(
        query: String,
        categoryLabel: String,
        corridorPoints: List<Pair<Double, Double>>,
        apiKey: String,
    ): List<AlongRoutePoi> {
        return runCatching {
            val encodedQuery = URLEncoder.encode(query, "UTF-8")
            val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
            val url = "https://api.tomtom.com/search/2/searchAlongRoute/$encodedQuery.json" +
                "?key=$encodedKey&maxDetourTime=900&limit=6&language=it-IT"

            val ptsArray = JSONArray()
            for ((lat, lon) in corridorPoints.take(25)) {
                ptsArray.put(JSONObject().put("lat", lat).put("lon", lon))
            }
            val payload = JSONObject().put("route", JSONObject().put("points", ptsArray)).toString()
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val body = buildCellularHttpClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                resp.body?.string().orEmpty()
            }
            val results = JSONObject(body).optJSONArray("results") ?: return@runCatching emptyList()
            val out = mutableListOf<AlongRoutePoi>()
            for (i in 0 until results.length()) {
                val item = results.optJSONObject(i) ?: continue
                val pos = item.optJSONObject("position") ?: continue
                val lat = pos.optDouble("lat", Double.NaN)
                val lon = pos.optDouble("lon", Double.NaN)
                if (lat.isNaN() || lon.isNaN()) continue
                val poiObj = item.optJSONObject("poi")
                val name = poiObj?.optString("name", "")?.trim().orEmpty().ifBlank { categoryLabel }
                val addr = item.optJSONObject("address")?.optString("freeformAddress", "")?.trim().orEmpty()
                val detourSec = item.optInt("detourTime", -1)
                val detourMeters = item.optDouble("detourOffset", Double.NaN)
                val minCorridorDist = minDistToCorridorMeters(lat, lon, corridorPoints)
                val detourKm = if (!detourMeters.isNaN() && detourMeters > 0.0) {
                    (detourMeters / 1000.0)
                } else {
                    (minCorridorDist * 2.0 / 1000.0)
                }
                val detourMin = if (detourSec > 0) {
                    max(1, (detourSec / 60.0).roundToInt())
                } else {
                    max(1, (detourKm * 1.8).roundToInt())
                }
                out.add(
                    AlongRoutePoi(
                        name = name,
                        category = categoryLabel,
                        lat = lat,
                        lon = lon,
                        detourKm = ((detourKm * 10.0).roundToInt() / 10.0).coerceAtLeast(0.1),
                        detourMin = detourMin,
                        address = addr,
                    ),
                )
            }
            out.sortedBy { it.detourKm }
        }.getOrDefault(emptyList())
    }

    private fun queryOverpassAlongRoute(
        categoryLabel: String,
        corridorPoints: List<Pair<Double, Double>>,
    ): List<AlongRoutePoi> {
        return runCatching {
            var minLat = Double.MAX_VALUE
            var maxLat = -Double.MAX_VALUE
            var minLon = Double.MAX_VALUE
            var maxLon = -Double.MAX_VALUE
            for ((lat, lon) in corridorPoints) {
                if (lat < minLat) minLat = lat
                if (lat > maxLat) maxLat = lat
                if (lon < minLon) minLon = lon
                if (lon > maxLon) maxLon = lon
            }
            val pad = 0.015
            val bbox = String.format(
                Locale.US,
                "%.4f,%.4f,%.4f,%.4f",
                minLat - pad,
                minLon - pad,
                maxLat + pad,
                maxLon + pad,
            )
            val filter = when (categoryLabel.lowercase()) {
                "benzinaio", "fuel", "distributore" -> "node[\"amenity\"=\"fuel\"]($bbox);way[\"amenity\"=\"fuel\"]($bbox);"
                "area di servizio", "services", "autogrill" -> "node[\"highway\"=\"services\"]($bbox);way[\"highway\"=\"services\"]($bbox);node[\"highway\"=\"rest_area\"]($bbox);"
                "parcheggio", "parking" -> "node[\"amenity\"=\"parking\"]($bbox);way[\"amenity\"=\"parking\"]($bbox);"
                else -> "node[\"amenity\"=\"fuel\"]($bbox);"
            }
            val query = "[out:json][timeout:6];($filter);out center tags 20;"
            val encodedBody = "data=${URLEncoder.encode(query, "UTF-8")}"
            val req = Request.Builder()
                .url("https://overpass-api.de/api/interpreter")
                .header("User-Agent", USER_AGENT)
                .post(encodedBody.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()

            val body = buildCellularHttpClient().newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyList()
                resp.body?.string().orEmpty()
            }
            val elements = JSONObject(body).optJSONArray("elements") ?: return@runCatching emptyList()
            val out = mutableListOf<AlongRoutePoi>()
            for (i in 0 until elements.length()) {
                val elem = elements.optJSONObject(i) ?: continue
                val center = elem.optJSONObject("center")
                val lat = elem.optDouble("lat", center?.optDouble("lat", Double.NaN) ?: Double.NaN)
                val lon = elem.optDouble("lon", center?.optDouble("lon", Double.NaN) ?: Double.NaN)
                if (lat.isNaN() || lon.isNaN()) continue

                val distToRouteM = minDistToCorridorMeters(lat, lon, corridorPoints)
                if (distToRouteM > 2_500.0) continue

                val tags = elem.optJSONObject("tags")
                val name = tags?.optString("name", "")?.trim().orEmpty()
                    .ifBlank { tags?.optString("brand", "")?.trim().orEmpty() }
                    .ifBlank { categoryLabel.replaceFirstChar { it.uppercase() } }
                val addr = tags?.optString("addr:street", "")?.trim().orEmpty()
                val detourKm = ((distToRouteM * 2.0 / 1000.0) * 10.0).roundToInt() / 10.0
                val detourMin = max(1, (detourKm * 2.0).roundToInt())

                out.add(
                    AlongRoutePoi(
                        name = name,
                        category = categoryLabel,
                        lat = lat,
                        lon = lon,
                        detourKm = detourKm.coerceAtLeast(0.1),
                        detourMin = detourMin,
                        address = addr,
                    ),
                )
            }
            out.sortedBy { it.detourKm }
        }.getOrDefault(emptyList())
    }

    private fun minDistToCorridorMeters(
        lat: Double,
        lon: Double,
        corridor: List<Pair<Double, Double>>,
    ): Double {
        val latScale = 111_320.0
        val lonScale = 111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        var best = Double.MAX_VALUE
        for ((pLat, pLon) in corridor) {
            val d = hypot((pLon - lon) * lonScale, (pLat - lat) * latScale)
            if (d < best) best = d
        }
        return best
    }

    private suspend fun computeRouteJson(
        fromLat: Double,
        fromLon: Double,
        toLat: Double,
        toLon: Double,
        headingDegrees: Float?,
        avoidTolls: Boolean = false,
        maxAlternatives: Int = 0,
        waypointLat: Double? = null,
        waypointLon: Double? = null,
    ): String? {
        val tomtomKey = runCatching { preferences.settings.first().tomtomApiKey.trim() }.getOrDefault("")
        val normalizedHeading = headingDegrees?.let { h ->
            (((h.toInt()) % 360) + 360) % 360
        }

        if (tomtomKey.isNotBlank()) {
            val tomtom = runCatching {
                val encodedKey = URLEncoder.encode(tomtomKey, "UTF-8")
                val headingParam = if (normalizedHeading != null) "&vehicleHeading=$normalizedHeading" else ""
                val avoidParam = if (avoidTolls) "&avoid=tollRoads" else ""
                val altParam = if (maxAlternatives > 0 && waypointLat == null) "&maxAlternatives=${min(maxAlternatives, 2)}" else ""
                val coordsPath = if (waypointLat != null && waypointLon != null) {
                    "$fromLat,$fromLon:$waypointLat,$waypointLon:$toLat,$toLon"
                } else {
                    "$fromLat,$fromLon:$toLat,$toLon"
                }
                val routingUrl = "https://api.tomtom.com/routing/1/calculateRoute/$coordsPath/json" +
                    "?traffic=true&routeType=fastest&instructionsType=text&language=it-IT" +
                    "&sectionType=traffic&sectionType=roadworks&sectionType=speedLimit&sectionType=lanes$headingParam$avoidParam$altParam&key=$encodedKey"
                val routingJson = executeCellularGet(routingUrl)
                val incidentsJson = fetchTomTomIncidentsForRoute(routingJson, encodedKey)
                JSONObject().apply {
                    put("provider", "tomtom")
                    put("routing", JSONObject(routingJson))
                    if (!incidentsJson.isNullOrBlank()) {
                        put("incidents", JSONObject(incidentsJson))
                    }
                }.toString()
            }.getOrNull()
            if (!tomtom.isNullOrBlank()) return tomtom
        }

        return runCatching {
            val bearingsParam = if (normalizedHeading != null && waypointLat == null) "&bearings=$normalizedHeading,45;" else ""
            val excludeParam = if (avoidTolls) "&exclude=toll" else ""
            val altParam = if (maxAlternatives > 0 && waypointLat == null) "&alternatives=true" else ""
            val coordsPath = if (waypointLat != null && waypointLon != null) {
                "$fromLon,$fromLat;$waypointLon,$waypointLat;$toLon,$toLat"
            } else {
                "$fromLon,$fromLat;$toLon,$toLat"
            }
            val url = "https://router.project-osrm.org/route/v1/driving/$coordsPath" +
                "?overview=full&geometries=geojson&steps=true$bearingsParam$excludeParam$altParam"
            executeCellularGet(url)
        }.getOrNull()
    }

    private suspend fun handleRouteRequest(request: AutoMessage.RouteRequest) {
        onRouteCalculated?.invoke(request.fromLat, request.fromLon, request.toLat, request.toLon)
        val json = computeRouteJson(
            fromLat = request.fromLat,
            fromLon = request.fromLon,
            toLat = request.toLat,
            toLon = request.toLon,
            headingDegrees = request.headingDegrees,
            avoidTolls = request.avoidTolls,
            maxAlternatives = request.maxAlternatives,
            waypointLat = request.waypointLat,
            waypointLon = request.waypointLon,
        )
        val response = if (!json.isNullOrBlank()) {
            AutoMessage.RouteResponse(
                requestId = request.requestId,
                rawJson = json,
                error = null,
                trafficSegments = extractTrafficBarSegments(json),
            )
        } else {
            AutoMessage.RouteResponse(
                requestId = request.requestId,
                rawJson = "",
                error = "Errore calcolo percorso",
            )
        }
        connector.send(response)
    }

    private fun extractTrafficBarSegments(rawRouteJson: String): List<TrafficSegment> {
        val defaultGreen = listOf(TrafficSegment(startFraction = 0f, endFraction = 1f, severity = 0))
        return runCatching {
            val root = JSONObject(rawRouteJson)
            if (root.optString("provider") != "tomtom") return@runCatching defaultGreen
            val route0 = root.optJSONObject("routing")
                ?.optJSONArray("routes")
                ?.optJSONObject(0)
                ?: return@runCatching defaultGreen

            var totalPoints = 0
            val legs = route0.optJSONArray("legs")
            if (legs != null) {
                for (l in 0 until legs.length()) {
                    totalPoints += legs.optJSONObject(l)?.optJSONArray("points")?.length() ?: 0
                }
            }
            if (totalPoints < 2) return@runCatching defaultGreen

            val maxIdx = (totalPoints - 1).toFloat()
            val sections = route0.optJSONArray("sections") ?: return@runCatching defaultGreen
            val rawDelays = mutableListOf<TrafficSegment>()
            for (i in 0 until sections.length()) {
                val sec = sections.optJSONObject(i) ?: continue
                val secType = sec.optString("sectionType", "").uppercase()
                if (secType != "TRAFFIC" && secType != "ROADWORKS") continue

                val startIdx = sec.optInt("startPointIndex", -1).coerceIn(0, totalPoints - 1)
                val endIdx = sec.optInt("endPointIndex", -1).coerceIn(startIdx, totalPoints - 1)
                if (endIdx <= startIdx) continue

                val magnitude = sec.optInt("magnitudeOfDelay", 0)
                val simpleCat = sec.optString("simpleCategory", "").uppercase()
                val severity = when {
                    magnitude >= 3 || simpleCat == "ROAD_CLOSED" || simpleCat == "ACCIDENT" -> 3
                    magnitude == 2 || secType == "ROADWORKS" -> 2
                    magnitude == 1 -> 1
                    else -> 0
                }
                if (severity <= 0) continue

                rawDelays.add(
                    TrafficSegment(
                        startFraction = (startIdx / maxIdx).coerceIn(0f, 1f),
                        endFraction = (endIdx / maxIdx).coerceIn(0f, 1f),
                        severity = severity,
                    ),
                )
            }

            if (rawDelays.isEmpty()) return@runCatching defaultGreen

            val sorted = rawDelays.sortedBy { it.startFraction }
            val result = mutableListOf<TrafficSegment>()
            var cursor = 0f
            for (seg in sorted) {
                val s = seg.startFraction.coerceAtLeast(cursor)
                val e = seg.endFraction.coerceAtLeast(s)
                if (s - cursor > 0.002f) {
                    result.add(TrafficSegment(cursor, s, 0))
                }
                if (e - s > 0.002f) {
                    result.add(TrafficSegment(s, e, seg.severity))
                    cursor = e
                }
            }
            if (1f - cursor > 0.002f) {
                result.add(TrafficSegment(cursor, 1f, 0))
            }
            result.ifEmpty { defaultGreen }
        }.getOrDefault(defaultGreen)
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
