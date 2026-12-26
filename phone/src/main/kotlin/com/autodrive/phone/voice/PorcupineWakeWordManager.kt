package com.autodrive.phone.voice

import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineManager
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import androidx.core.content.ContextCompat
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 2-stage hybrid hands-free wake-word manager ("Jarvis") on `:phone`:
 * Stage 1: Picovoice Porcupine (`Porcupine.BuiltInKeyword.JARVIS`, sensitivity 0.6f) listens ONLY
 * while `:phone` is connected to `:headunit` (WebSocket active), `RECORD_AUDIO` is granted,
 * and a valid Picovoice AccessKey is configured.
 * Stage 2: On detection, immediately stops Porcupine to free the mic, plays a confirmation beep,
 * notifies `:headunit` (`WakeWordTriggered`), and hands off to Google `SpeechRecognizer`.
 * Automatically restarts Porcupine 500ms after `SpeechRecognizer` finishes (`onResults`/`onError`).
 */
class PorcupineWakeWordManager(
    context: Context,
    private val preferences: PhonePreferences,
    private val connector: DualNetworkConnector,
    private val remoteMicStreamer: PhoneRemoteMicStreamer,
    private val sensitivity: Float = DEFAULT_SENSITIVITY,
) {
    private val appContext = context.applicationContext
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val lock = Any()
    private var porcupineManager: PorcupineManager? = null
    private var restartJob: Job? = null
    private val handoffInProgress = AtomicBoolean(false)

    @Volatile
    private var latestConnected: Boolean = false

    @Volatile
    private var latestEnabled: Boolean = false

    @Volatile
    private var latestAccessKey: String = ""

    private val _statusText = MutableStateFlow("Disattivata")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    init {
        remoteMicStreamer.onBeforeSpeechStart = {
            pauseForSpeechRecognizer()
        }
        remoteMicStreamer.onAfterSpeechFinish = {
            scheduleRestartAfterSpeech()
        }

        scope.launch {
            combine(
                connector.state.map { it.wsStatus == WsClientStatus.CONNECTED }.distinctUntilChanged(),
                preferences.settings.map { it.jarvisWakeWordEnabled to it.picovoiceAccessKey.trim() }
                    .distinctUntilChanged(),
            ) { connected, (enabled, accessKey) ->
                Triple(connected, enabled, accessKey)
            }.collect { (connected, enabled, accessKey) ->
                latestConnected = connected
                latestEnabled = enabled
                latestAccessKey = accessKey
                evaluateLifecycle()
            }
        }
    }

    fun refreshAfterPermissionGrant() {
        scope.launch {
            evaluateLifecycle()
        }
    }

    private fun evaluateLifecycle() {
        restartJob?.cancel()
        restartJob = null

        if (!latestEnabled) {
            stopPorcupineInternal()
            _statusText.value = "Disattivata"
            return
        }
        if (latestAccessKey.isBlank()) {
            stopPorcupineInternal()
            _statusText.value = "Chiave non inserita"
            return
        }
        if (!hasRecordAudioPermission()) {
            stopPorcupineInternal()
            _statusText.value = "Permesso microfono mancante"
            return
        }
        if (!latestConnected) {
            stopPorcupineInternal()
            _statusText.value = "In attesa di connessione auto"
            return
        }
        if (handoffInProgress.get()) {
            return
        }

        startPorcupineInternal(latestAccessKey)
    }

    private fun startPorcupineInternal(accessKey: String) {
        synchronized(lock) {
            stopPorcupineLocked()
            try {
                val manager = PorcupineManager.Builder()
                    .setAccessKey(accessKey)
                    .setKeyword(Porcupine.BuiltInKeyword.JARVIS)
                    .setSensitivity(sensitivity.coerceIn(0.1f, 1.0f))
                    .build(appContext) { _ ->
                        onJarvisDetected()
                    }
                manager.start()
                porcupineManager = manager
                _statusText.value = "Wake-word: Attiva in ascolto"
            } catch (t: Throwable) {
                DiagnosticLogger.logError("PORCUPINE", "Errore avvio Porcupine (verifica AccessKey)", t)
                porcupineManager = null
                _statusText.value = "Errore chiave Picovoice"
            }
        }
    }

    private fun onJarvisDetected() {
        if (!handoffInProgress.compareAndSet(false, true)) return
        scope.launch {
            try {
                // 1. Immediately stop Porcupine to free the microphone cleanly.
                stopPorcupineInternal()
                _statusText.value = "Jarvis rilevato — In ascolto..."

                // 2. Play short confirmation beep.
                playConfirmationBeep()

                // 3. Notify :headunit to display "In ascolto..." and pause music.
                connector.send(AutoMessage.WakeWordTriggered(keyword = "Jarvis"))

                // 4. Short settle delay before handing off microphone to Google SpeechRecognizer.
                delay(150L)
                remoteMicStreamer.triggerSpeechRecognitionFromWakeWord()
            } catch (t: Throwable) {
                DiagnosticLogger.logError("PORCUPINE", "Errore handoff Jarvis -> SpeechRecognizer", t)
                handoffInProgress.set(false)
                scheduleRestartAfterSpeech()
            }
        }
    }

    private fun pauseForSpeechRecognizer() {
        restartJob?.cancel()
        restartJob = null
        stopPorcupineInternal()
    }

    private fun scheduleRestartAfterSpeech() {
        handoffInProgress.set(false)
        restartJob?.cancel()
        restartJob = scope.launch {
            delay(RESTART_DELAY_MS)
            evaluateLifecycle()
        }
    }

    private fun playConfirmationBeep() {
        runCatching {
            val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
            toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 140)
            scope.launch {
                delay(220L)
                runCatching { toneGen.release() }
            }
        }
    }

    private fun stopPorcupineInternal() {
        synchronized(lock) {
            stopPorcupineLocked()
        }
    }

    private fun stopPorcupineLocked() {
        val current = porcupineManager ?: return
        porcupineManager = null
        runCatching { current.stop() }
        runCatching { current.delete() }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val DEFAULT_SENSITIVITY: Float = 0.6f
        private const val RESTART_DELAY_MS: Long = 500L
    }
}
