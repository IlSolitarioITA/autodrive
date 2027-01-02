package com.autodrive.phone.weather

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.autodrive.phone.audio.PhoneTtsManager
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fetches live weather from Open-Meteo (free, no API key) over cellular 4G/5G whenever `:phone`
 * is connected to `:headunit` and has a valid GPS fix.
 * Refreshes every 20 minutes or when the vehicle moves more than 15 km.
 */
class PhoneWeatherManager(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val fetchInFlight = AtomicBoolean(false)

    @Volatile
    private var lastFetchMs: Long = 0L

    @Volatile
    private var lastKnownLat: Double = Double.NaN

    @Volatile
    private var lastKnownLon: Double = Double.NaN

    @Volatile
    private var lastFetchLat: Double = Double.NaN

    @Volatile
    private var lastFetchLon: Double = Double.NaN

    @Volatile
    private var cachedWeather: AutoMessage.WeatherUpdate? = null

    init {
        scope.launch {
            connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        val cached = cachedWeather
                        if (cached != null) {
                            connector.send(cached)
                        }
                    }
                }
        }
    }

    fun onLocationFix(lat: Double, lon: Double) {
        if (!lat.isFinite() || !lon.isFinite()) return
        lastKnownLat = lat
        lastKnownLon = lon
        if (connector.state.value.wsStatus != WsClientStatus.CONNECTED) return

        val now = System.currentTimeMillis()
        val elapsed = now - lastFetchMs
        val movedMeters = if (!lastFetchLat.isNaN() && !lastFetchLon.isNaN()) {
            haversineMeters(lastFetchLat, lastFetchLon, lat, lon)
        } else {
            Double.MAX_VALUE
        }

        val needsFetch = cachedWeather == null ||
            elapsed >= REFRESH_INTERVAL_MS ||
            movedMeters >= REFRESH_DISTANCE_METERS

        if (!needsFetch) return
        if (!fetchInFlight.compareAndSet(false, true)) return

        scope.launch {
            val (cellularNet, releaseCallback) = acquireCellularNetwork()
            try {
                val client = buildOutboundHttpClient(cellularNet)
                val latStr = String.format(Locale.US, "%.4f", lat)
                val lonStr = String.format(Locale.US, "%.4f", lon)
                val url =
                    "https://api.open-meteo.com/v1/forecast?latitude=$latStr&longitude=$lonStr&current=temperature_2m,weather_code,is_day"

                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "AutoDriveApp/1.0")
                    .build()

                val bodyStr = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("Open-Meteo HTTP ${response.code}")
                    }
                    response.body?.string().orEmpty()
                }

                val root = JSONObject(bodyStr)
                val current = root.optJSONObject("current") ?: return@launch
                if (!current.has("temperature_2m")) return@launch

                val tempC = current.getDouble("temperature_2m").roundToInt()
                val weatherCode = current.optInt("weather_code", 0)
                val isDay = current.optInt("is_day", 1) == 1

                val update = AutoMessage.WeatherUpdate(
                    temperatureC = tempC,
                    weatherCode = weatherCode,
                    isDay = isDay,
                    locationName = null,
                )

                cachedWeather = update
                lastFetchMs = System.currentTimeMillis()
                lastFetchLat = lat
                lastFetchLon = lon

                if (connector.state.value.wsStatus == WsClientStatus.CONNECTED) {
                    connector.send(update)
                }
            } catch (t: Throwable) {
                DiagnosticLogger.logError("WEATHER", "Errore Open-Meteo", t)
            } finally {
                releaseCallback()
                fetchInFlight.set(false)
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
            connectivityManager.requestNetwork(request, callback, 3_000)
            true
        }.getOrDefault(false)

        if (!registered) return null to {}

        val acquired = withTimeoutOrNull(3_200L) { deferred.await() }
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

    /**
     * Voice assistant weather query ("Che tempo fa?" / "Meteo a Milano").
     * Uses current GPS fix if [city] is null/blank, otherwise geocodes [city] via [geocodeCity].
     * Queries Open-Meteo over cellular 4G/5G and speaks a natural Italian forecast via [ttsManager].
     */
    suspend fun handleWeatherQuery(
        city: String?,
        geocodeCity: suspend (query: String, biasLat: Double?, biasLon: Double?) -> Triple<String, Double, Double>?,
        ttsManager: PhoneTtsManager,
    ) {
        val cleanCity = city?.trim().orEmpty()
        val biasLat = lastKnownLat.takeIf { it.isFinite() }
        val biasLon = lastKnownLon.takeIf { it.isFinite() }

        val targetPlace: Triple<String, Double, Double> = if (cleanCity.isNotBlank()) {
            val geocoded = runCatching { geocodeCity(cleanCity, biasLat, biasLon) }.getOrNull()
            if (geocoded == null) {
                ttsManager.speak("Non ho trovato la località $cleanCity.", priority = true)
                return
            }
            geocoded
        } else {
            if (biasLat == null || biasLon == null) {
                ttsManager.speak("Posizione GPS non ancora disponibile per il meteo.", priority = true)
                return
            }
            Triple("qui", biasLat, biasLon)
        }

        val (placeLabel, lat, lon) = targetPlace
        val (cellularNet, releaseCallback) = acquireCellularNetwork()
        try {
            val client = buildOutboundHttpClient(cellularNet, readTimeoutSec = 10L)
            val latStr = String.format(Locale.US, "%.4f", lat)
            val lonStr = String.format(Locale.US, "%.4f", lon)
            val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=$latStr&longitude=$lonStr" +
                "&current=temperature_2m,weather_code" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&timezone=auto&forecast_days=1"

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "AutoDriveApp/1.0")
                .build()

            val bodyStr = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("Open-Meteo HTTP ${response.code}")
                }
                response.body?.string().orEmpty()
            }

            val root = JSONObject(bodyStr)
            val current = root.optJSONObject("current")
                ?: throw IllegalStateException("Risposta Open-Meteo incompleta")
            val tempC = current.getDouble("temperature_2m").roundToInt()
            val wmoCode = current.optInt("weather_code", 0)
            val conditionIt = describeWmoCodeItalian(wmoCode)

            val daily = root.optJSONObject("daily")
            val maxArr = daily?.optJSONArray("temperature_2m_max")
            val minArr = daily?.optJSONArray("temperature_2m_min")
            val precipArr = daily?.optJSONArray("precipitation_probability_max")
            val maxC = if (maxArr != null && maxArr.length() > 0 && !maxArr.isNull(0)) {
                maxArr.getDouble(0).roundToInt()
            } else {
                null
            }
            val minC = if (minArr != null && minArr.length() > 0 && !minArr.isNull(0)) {
                minArr.getDouble(0).roundToInt()
            } else {
                null
            }
            val precipProb = if (precipArr != null && precipArr.length() > 0 && !precipArr.isNull(0)) {
                precipArr.optInt(0, -1).takeIf { it >= 0 }
            } else {
                null
            }

            val placePhrase = if (placeLabel.equals("qui", ignoreCase = true)) {
                "Qui ci sono"
            } else {
                "A $placeLabel ci sono"
            }
            val dailyPart = if (maxC != null && minC != null) {
                ". Massima $maxC gradi, minima $minC gradi"
            } else {
                ""
            }
            val rainPart = if (precipProb != null && precipProb >= 25) {
                ", probabilità di pioggia $precipProb percento"
            } else {
                ""
            }

            val spoken = "$placePhrase $tempC gradi, $conditionIt$dailyPart$rainPart."
            ttsManager.speak(spoken, priority = true)
        } catch (t: Throwable) {
            DiagnosticLogger.logError("WEATHER", "Errore richiesta vocale meteo", t)
            ttsManager.speak("Impossibile recuperare le previsioni meteo in questo momento.", priority = true)
        } finally {
            releaseCallback()
        }
    }

    private fun describeWmoCodeItalian(code: Int): String = when (code) {
        0 -> "cielo sereno"
        1 -> "prevalentemente sereno"
        2 -> "parzialmente nuvoloso"
        3 -> "cielo coperto"
        45, 48 -> "nebbia"
        51, 53, 55 -> "pioviggine"
        56, 57 -> "pioviggine gelata"
        61 -> "pioggia debole"
        63 -> "pioggia moderata"
        65 -> "pioggia forte"
        66, 67 -> "pioggia gelata"
        71, 73, 75, 77 -> "neve"
        80, 81, 82 -> "rovesci di pioggia"
        85, 86 -> "rovesci di neve"
        95 -> "temporale"
        96, 99 -> "temporale con grandine"
        else -> "tempo variabile"
    }

    private fun buildOutboundHttpClient(
        cellularNetwork: Network?,
        readTimeoutSec: Long = 15L,
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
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
        private const val REFRESH_INTERVAL_MS: Long = 20L * 60L * 1_000L
        private const val REFRESH_DISTANCE_METERS: Double = 15_000.0
    }
}
