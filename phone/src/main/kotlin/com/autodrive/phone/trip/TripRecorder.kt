package com.autodrive.phone.trip

import android.content.Context
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.ProtocolJson
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@Serializable
data class TripRecord(
    val id: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val distanceKm: Double,
    val durationSec: Long,
    val avgSpeedKmh: Int,
    val maxSpeedKmh: Int,
)

/**
 * Lightweight OBD-free Trip Computer on `:phone`.
 * Automatically starts a session when connected to the car (WebSocket active), accumulates
 * Kalman-filtered GPS distance (only for valid movements with `speed > 1.0 m/s`), duration,
 * average speed and max speed, pushes live stats to `:headunit`, and persists completed trips
 * `>= 0.5 km` in `trips_history.json` (max 100 entries).
 */
class TripRecorder(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val historyFile = File(appContext.filesDir, HISTORY_FILE_NAME)
    private val listSerializer = ListSerializer(TripRecord.serializer())
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val lock = Any()
    private var sessionActive: Boolean = false
    private var sessionId: String = ""
    private var sessionStartMs: Long = 0L
    private var accumulatedMeters: Double = 0.0
    private var maxSpeedMps: Float = 0f
    private var lastLat: Double = Double.NaN
    private var lastLon: Double = Double.NaN
    private var lastPushMs: Long = 0L

    private val _history = MutableStateFlow<List<TripRecord>>(emptyList())
    val history: StateFlow<List<TripRecord>> = _history.asStateFlow()

    private val _activeTrip = MutableStateFlow<TripRecord?>(null)
    val activeTrip: StateFlow<TripRecord?> = _activeTrip.asStateFlow()

    init {
        scope.launch {
            _history.value = loadHistoryFromDisk()
        }
        scope.launch {
            connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        startSession()
                    } else {
                        endSessionAndSaveIfEligible()
                    }
                }
        }
    }

    fun onLocationFix(lat: Double, lon: Double, speedMps: Float) {
        if (!lat.isFinite() || !lon.isFinite()) return
        val now = System.currentTimeMillis()
        var liveUpdateToSend: AutoMessage.TripStatsUpdate? = null

        synchronized(lock) {
            if (!sessionActive) return

            if (speedMps > MIN_MOVING_SPEED_MPS) {
                if (!lastLat.isNaN() && !lastLon.isNaN()) {
                    val stepMeters = haversineMeters(lastLat, lastLon, lat, lon)
                    if (stepMeters in 0.5..MAX_SINGLE_STEP_METERS) {
                        accumulatedMeters += stepMeters
                    }
                }
                lastLat = lat
                lastLon = lon
                if (speedMps > maxSpeedMps) {
                    maxSpeedMps = speedMps
                }
            } else if (lastLat.isNaN() || lastLon.isNaN()) {
                lastLat = lat
                lastLon = lon
            }

            val snapshot = buildSnapshotLocked(now)
            _activeTrip.value = snapshot

            if (now - lastPushMs >= HEADUNIT_PUSH_INTERVAL_MS) {
                lastPushMs = now
                liveUpdateToSend = AutoMessage.TripStatsUpdate(
                    distanceKm = snapshot.distanceKm,
                    durationSec = snapshot.durationSec,
                    avgSpeedKmh = snapshot.avgSpeedKmh,
                    maxSpeedKmh = snapshot.maxSpeedKmh,
                )
            }
        }

        liveUpdateToSend?.let { msg ->
            scope.launch { connector.send(msg) }
        }
    }

    fun deleteTrip(id: String) {
        scope.launch {
            val updated = _history.value.filterNot { it.id == id }
            _history.value = updated
            saveHistoryToDisk(updated)
        }
    }

    fun clearHistory() {
        scope.launch {
            _history.value = emptyList()
            saveHistoryToDisk(emptyList())
        }
    }

    private fun startSession() {
        synchronized(lock) {
            if (sessionActive) return
            sessionActive = true
            sessionId = UUID.randomUUID().toString()
            sessionStartMs = System.currentTimeMillis()
            accumulatedMeters = 0.0
            maxSpeedMps = 0f
            lastLat = Double.NaN
            lastLon = Double.NaN
            lastPushMs = 0L
            _activeTrip.value = buildSnapshotLocked(sessionStartMs)
        }
    }

    private fun endSessionAndSaveIfEligible() {
        val completed: TripRecord? = synchronized(lock) {
            if (!sessionActive) return
            sessionActive = false
            val now = System.currentTimeMillis()
            val finalRecord = buildSnapshotLocked(now)
            _activeTrip.value = null
            if (accumulatedMeters >= MIN_SAVE_DISTANCE_METERS) finalRecord else null
        }

        if (completed != null) {
            scope.launch {
                val updated = (listOf(completed) + _history.value).take(MAX_HISTORY_ENTRIES)
                _history.value = updated
                saveHistoryToDisk(updated)
            }
        }
    }

    private fun buildSnapshotLocked(nowMs: Long): TripRecord {
        val durationSec = max(1L, (nowMs - sessionStartMs) / 1_000L)
        val distanceKm = ((accumulatedMeters / 1_000.0) * 100.0).roundToInt() / 100.0
        val avgKmh = if (durationSec > 0L) {
            ((accumulatedMeters / durationSec.toDouble()) * 3.6).roundToInt().coerceAtLeast(0)
        } else {
            0
        }
        val maxKmh = (maxSpeedMps * 3.6f).roundToInt().coerceAtLeast(avgKmh)
        return TripRecord(
            id = sessionId,
            startedAtMs = sessionStartMs,
            endedAtMs = nowMs,
            distanceKm = distanceKm,
            durationSec = durationSec,
            avgSpeedKmh = avgKmh,
            maxSpeedKmh = maxKmh,
        )
    }

    private fun loadHistoryFromDisk(): List<TripRecord> {
        if (!historyFile.exists()) return emptyList()
        return runCatching {
            val raw = historyFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) emptyList() else ProtocolJson.json.decodeFromString(listSerializer, raw)
        }.getOrDefault(emptyList())
    }

    private fun saveHistoryToDisk(trips: List<TripRecord>) {
        runCatching {
            val encoded = ProtocolJson.json.encodeToString(listSerializer, trips)
            historyFile.writeText(encoded, Charsets.UTF_8)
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

    companion object {
        private const val HISTORY_FILE_NAME = "trips_history.json"
        private const val MAX_HISTORY_ENTRIES = 100
        private const val MIN_MOVING_SPEED_MPS = 1.0f
        private const val MAX_SINGLE_STEP_METERS = 250.0
        private const val MIN_SAVE_DISTANCE_METERS = 500.0 // 0.5 km
        private const val HEADUNIT_PUSH_INTERVAL_MS = 3_000L
    }
}
