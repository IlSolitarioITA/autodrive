package com.autodrive.phone.navigation

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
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
        val result = runCatching {
            val encoded = URLEncoder.encode(request.query.trim(), "UTF-8")
            val bias = if (request.biasLat != null && request.biasLon != null) {
                "&lat=${request.biasLat}&lon=${request.biasLon}"
            } else {
                ""
            }
            val url = "https://photon.komoot.io/api/?q=$encoded&limit=5&lang=it$bias"
            executeCellularGet(url)
        }

        val response = result.fold(
            onSuccess = { json ->
                AutoMessage.SearchResponse(
                    requestId = request.requestId,
                    rawJson = json,
                    error = null,
                )
            },
            onFailure = { err ->
                AutoMessage.SearchResponse(
                    requestId = request.requestId,
                    rawJson = "",
                    error = err.message ?: "Errore ricerca Photon",
                )
            },
        )
        connector.send(response)
    }

    private suspend fun handleRouteRequest(request: AutoMessage.RouteRequest) {
        val result = runCatching {
            val url = "https://router.project-osrm.org/route/v1/driving/" +
                "${request.fromLon},${request.fromLat};${request.toLon},${request.toLat}" +
                "?overview=full&geometries=geojson&steps=true"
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

    private fun executeCellularGet(url: String): String {
        val client = buildCellularHttpClient()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AutoDrivePhone/1.0")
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
}
