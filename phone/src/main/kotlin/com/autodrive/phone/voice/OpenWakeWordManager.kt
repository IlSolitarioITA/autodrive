package com.autodrive.phone.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.FloatBuffer
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 100% free, offline, keyless openWakeWord (ONNX Runtime) wake-word manager ("Hey Jarvis") on `:phone`.
 *
 * Pipeline:
 * 1. Captures 16 kHz mono 16-bit PCM via [AudioRecord] in 1280-sample (80 ms) frames
 *    with 480-sample (30 ms) STFT overlap for continuous mel frames.
 * 2. `melspectrogram.onnx` -> normalizes `x / 10.0f + 2.0f` -> rolling mel buffer.
 * 3. Every 76 mel frames -> `embedding_model.onnx` -> rolling 16x96 embedding buffer.
 * 4. `hey_jarvis_v0.1.onnx` on `(1, 16, 96)` -> wake-word score in `0.0f..1.0f`.
 *
 * Lifecycle:
 * - Active ONLY while `:phone` is connected to `:headunit` (WebSocket connected),
 *   the user toggle is ON, and `RECORD_AUDIO` permission is granted.
 * - Immediately stops and releases [AudioRecord] on disconnect or wake-word detection.
 * - Hands off cleanly to Google [android.speech.SpeechRecognizer] and restarts 500 ms after completion.
 */
class OpenWakeWordManager(
    context: Context,
    private val preferences: PhonePreferences,
    private val connector: DualNetworkConnector,
    private val remoteMicStreamer: PhoneRemoteMicStreamer,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        DiagnosticLogger.logError("OPENWAKEWORD", "Eccezione coroutine OpenWakeWord", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)

    private val lock = Any()
    private var ortEnv: OrtEnvironment? = null
    private var melSession: OrtSession? = null
    private var embeddingSession: OrtSession? = null
    private var wakeWordSession: OrtSession? = null
    private var listenJob: Job? = null
    private var restartJob: Job? = null
    private var otherAppResumeJob: Job? = null
    private val handoffInProgress = AtomicBoolean(false)
    private val lastTriggerElapsedMs = AtomicLong(0L)
    private val systemSilenceLoggedOnce = AtomicBoolean(false)

    @Volatile
    private var activeAudioSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE

    @Volatile
    private var lastKnownOurSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE

    @Volatile
    private var pausedForOtherApp: Boolean = false

    @Volatile
    private var suspendedBySystemSilence: Boolean = false

    @Volatile
    private var bootstrapAttemptInProgress: Boolean = false

    private val _isSuspendedBySystem = MutableStateFlow(false)
    val isSuspendedBySystem: StateFlow<Boolean> = _isSuspendedBySystem.asStateFlow()

    private val _micVerifiedActive = MutableStateFlow(false)
    val micVerifiedActive: StateFlow<Boolean> = _micVerifiedActive.asStateFlow()

    @Volatile
    private var latestConnected: Boolean = false

    @Volatile
    private var latestEnabled: Boolean = false

    @Volatile
    private var latestThreshold: Float = DEFAULT_THRESHOLD

    private val _statusText = MutableStateFlow("Disattivata")
    val statusText: StateFlow<String> = _statusText.asStateFlow()

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            // If suspended due to system silence (background / locked screen start), NEVER schedule
            // an automatic retry from audio config churn — wait strictly for foreground resume.
            if (suspendedBySystemSilence) return

            val list = configs.orEmpty()
            val ourSession = activeAudioSessionId
            val lastOurSession = lastKnownOurSessionId

            val otherAppActive = list.any { cfg ->
                val sid = cfg.clientAudioSessionId
                sid != ourSession && sid != lastOurSession
            }
            val ourSilenced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                ourSession != AudioManager.AUDIO_SESSION_ID_GENERATE
            ) {
                list.any { cfg -> cfg.clientAudioSessionId == ourSession && cfg.isClientSilenced }
            } else {
                false
            }

            if (otherAppActive) {
                // Another app (WhatsApp, Telegram, call, camera, etc.) is recording:
                // release AudioRecord immediately so that app gets 100% clean mic access.
                otherAppResumeJob?.cancel()
                otherAppResumeJob = null
                if (!pausedForOtherApp) {
                    pausedForOtherApp = true
                    stopListeningInternal()
                    if (latestEnabled && latestConnected) {
                        _statusText.value = "In pausa (microfono in uso da altra app)"
                    }
                }
                return
            }

            if (pausedForOtherApp) {
                // The other app stopped recording: automatically resume after 1.5s.
                otherAppResumeJob?.cancel()
                otherAppResumeJob = scope.launch {
                    delay(OTHER_APP_RESUME_DELAY_MS)
                    pausedForOtherApp = false
                    if (!suspendedBySystemSilence) {
                        evaluateLifecycle()
                    }
                }
                return
            }

            if (ourSilenced && !handoffInProgress.get()) {
                handleSystemSilencedMicrophone()
            }
        }
    }

    init {
        runCatching {
            audioManager.registerAudioRecordingCallback(recordingCallback, mainHandler)
        }

        remoteMicStreamer.onBeforeSpeechStart = {
            pauseForSpeechRecognizer()
        }
        remoteMicStreamer.onAfterSpeechFinish = {
            scheduleRestartAfterSpeech()
        }

        scope.launch {
            combine(
                connector.state.map { it.wsStatus == WsClientStatus.CONNECTED }.distinctUntilChanged(),
                preferences.settings.map { it.jarvisWakeWordEnabled to it.jarvisWakeWordThreshold }
                    .distinctUntilChanged(),
            ) { connected, (enabled, threshold) ->
                Triple(connected, enabled, threshold)
            }.collect { (connected, enabled, threshold) ->
                latestConnected = connected
                latestEnabled = enabled
                latestThreshold = threshold.coerceIn(0.20f, 0.95f)
                if (!connected || !enabled) {
                    pausedForOtherApp = false
                    suspendedBySystemSilence = false
                    _isSuspendedBySystem.value = false
                    systemSilenceLoggedOnce.set(false)
                }
                evaluateLifecycle()
            }
        }
    }

    fun refreshAfterPermissionGrant() {
        scope.launch {
            suspendedBySystemSilence = false
            _isSuspendedBySystem.value = false
            systemSilenceLoggedOnce.set(false)
            evaluateLifecycle()
        }
    }

    /**
     * Called from MainActivity.onResume(), VoiceWakeBootstrapActivity, or ACTION_USER_PRESENT
     * during an active car session: clears any system-silence suspension and restarts wake-word
     * with a fresh microphone FGS token so it keeps working even after locking the screen again.
     */
    fun resumeFromForeground() {
        scope.launch {
            val wasSuspended = suspendedBySystemSilence
            suspendedBySystemSilence = false
            _isSuspendedBySystem.value = false
            systemSilenceLoggedOnce.set(false)
            if (wasSuspended || (latestEnabled && latestConnected && listenJob?.isActive != true)) {
                evaluateLifecycle()
            }
        }
    }

    fun markBootstrapStarted() {
        bootstrapAttemptInProgress = true
        _micVerifiedActive.value = false
    }

    fun onBootstrapFinished() {
        if (bootstrapAttemptInProgress) {
            bootstrapAttemptInProgress = false
            if (!_micVerifiedActive.value && suspendedBySystemSilence) {
                if (systemSilenceLoggedOnce.compareAndSet(false, true)) {
                    DiagnosticLogger.logError(
                        "OPENWAKEWORD",
                        "Microfono bloccato dal Keyguard a schermo spento",
                    )
                }
            }
        }
    }

    private fun handleSystemSilencedMicrophone() {
        if (suspendedBySystemSilence) return
        suspendedBySystemSilence = true
        _isSuspendedBySystem.value = true
        _micVerifiedActive.value = false
        pausedForOtherApp = false
        restartJob?.cancel()
        restartJob = null
        otherAppResumeJob?.cancel()
        otherAppResumeJob = null
        stopListeningInternal()
        val canDrawOverlays = runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)
        if (systemSilenceLoggedOnce.compareAndSet(false, true)) {
            when {
                !canDrawOverlays -> DiagnosticLogger.logError(
                    "OPENWAKEWORD",
                    "Serve 'Appare in alto' per avviare Jarvis a schermo bloccato",
                )
                bootstrapAttemptInProgress -> DiagnosticLogger.logError(
                    "OPENWAKEWORD",
                    "Microfono bloccato dal Keyguard a schermo spento",
                )
                else -> DiagnosticLogger.logInfo(
                    "OPENWAKEWORD",
                    "Microfono sospeso dal sistema: avvio bootstrap microfono in corso",
                )
            }
        }
        if (latestEnabled && latestConnected) {
            _statusText.value = if (!canDrawOverlays) {
                "Sospesa (attiva 'Appare in alto' per avvio a schermo bloccato)"
            } else {
                "Sospesa dal sistema (sblocca o apri app per riattivare)"
            }
        }
    }

    private fun evaluateLifecycle() {
        restartJob?.cancel()
        restartJob = null

        if (!latestEnabled) {
            stopListeningInternal()
            _statusText.value = "Disattivata"
            return
        }
        if (!hasRecordAudioPermission()) {
            stopListeningInternal()
            _statusText.value = "Permesso microfono mancante"
            return
        }
        if (!latestConnected) {
            stopListeningInternal()
            _statusText.value = "In attesa di connessione auto"
            return
        }
        if (handoffInProgress.get() || pausedForOtherApp || suspendedBySystemSilence) {
            return
        }

        startListeningInternal()
    }

    private fun ensureModelsLoadedLocked(): Boolean {
        if (melSession != null && embeddingSession != null && wakeWordSession != null) {
            return true
        }
        return try {
            val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
            }
            val melBytes = appContext.assets.open(ASSET_MEL).use { it.readBytes() }
            val embBytes = appContext.assets.open(ASSET_EMBEDDING).use { it.readBytes() }
            val kwBytes = appContext.assets.open(ASSET_HEY_JARVIS).use { it.readBytes() }

            melSession = env.createSession(melBytes, opts)
            embeddingSession = env.createSession(embBytes, opts)
            wakeWordSession = env.createSession(kwBytes, opts)
            opts.close()
            true
        } catch (t: Throwable) {
            DiagnosticLogger.logError("OPENWAKEWORD", "Errore caricamento modelli ONNX da assets/wakeword", t)
            closeSessionsLocked()
            _statusText.value = "Errore caricamento modelli Jarvis"
            false
        }
    }

    private fun startListeningInternal() {
        synchronized(lock) {
            if (listenJob?.isActive == true) {
                _statusText.value = "Attiva in ascolto"
                return
            }
            if (!ensureModelsLoadedLocked()) {
                return
            }

            listenJob = scope.launch(Dispatchers.Default) {
                runDetectionLoop()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun runDetectionLoop() {
        val minBufBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(FRAME_SAMPLES * 2 * 4)

        val recorder = createAudioRecord(minBufBytes)
        if (recorder == null) {
            DiagnosticLogger.logError("OPENWAKEWORD", "Impossibile inizializzare AudioRecord (16kHz MONO)")
            _statusText.value = "Errore microfono"
            return
        }

        // Attach NoiseSuppressor only if available (no VOICE_COMMUNICATION / AEC VoIP mode that blocks WhatsApp).
        val sessionId = recorder.audioSessionId
        activeAudioSessionId = sessionId
        lastKnownOurSessionId = sessionId
        val ns = if (runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)) {
            runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
        } else null

        val env = ortEnv ?: run {
            activeAudioSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
            runCatching { ns?.release() }
            runCatching { recorder.release() }
            return
        }
        val melSess = melSession ?: return
        val embSess = embeddingSession ?: return
        val kwSess = wakeWordSession ?: return

        val melInputName = melSess.inputNames.first()
        val embInputName = embSess.inputNames.first()
        val kwInputName = kwSess.inputNames.first()

        val pcmShorts = ShortArray(FRAME_SAMPLES)
        // 480-sample overlap (3 STFT hops) + 1280 new samples = 1760 samples -> 8 continuous mel frames per 80ms chunk.
        val overlapFloats = FloatArray(STFT_OVERLAP_SAMPLES)
        val melInputFloats = FloatArray(STFT_OVERLAP_SAMPLES + FRAME_SAMPLES)
        val melFrames = ArrayDeque<FloatArray>(MAX_MEL_FRAMES + 16)
        val embeddings = ArrayDeque<FloatArray>(EMBEDDING_WINDOW_SIZE + 4)

        val embInputBuffer = FloatArray(MEL_WINDOW_FRAMES * MEL_BINS)
        val kwInputBuffer = FloatArray(EMBEDDING_WINDOW_SIZE * EMBEDDING_DIM)
        var consecutiveZeroFrames = 0

        try {
            _micVerifiedActive.value = false
            recorder.startRecording()
            _statusText.value = "Attiva in ascolto"

            while (
                scope.isActive &&
                listenJob?.isActive == true &&
                latestEnabled &&
                latestConnected &&
                !handoffInProgress.get() &&
                !pausedForOtherApp &&
                !suspendedBySystemSilence
            ) {
                val read = readFullFrame(recorder, pcmShorts)
                if (read < FRAME_SAMPLES) {
                    if (read < 0) break
                    continue
                }

                // Zero-stream guard: if Android silenced the mic in background (>3s of all zeros),
                // pause cleanly instead of retrying in an infinite 60s loop.
                var hasNonZero = false
                for (i in 0 until FRAME_SAMPLES) {
                    if (pcmShorts[i].toInt() != 0) {
                        hasNonZero = true
                        break
                    }
                }
                if (!hasNonZero) {
                    consecutiveZeroFrames++
                    if (consecutiveZeroFrames >= ZERO_STREAM_THRESHOLD_FRAMES) {
                        handleSystemSilencedMicrophone()
                        break
                    }
                } else {
                    consecutiveZeroFrames = 0
                    if (!_micVerifiedActive.value) {
                        val silencedNow = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            runCatching {
                                audioManager.activeRecordingConfigurations.any { cfg ->
                                    cfg.clientAudioSessionId == sessionId && cfg.isClientSilenced
                                }
                            }.getOrDefault(false)
                        } else {
                            false
                        }
                        if (!silencedNow) {
                            _micVerifiedActive.value = true
                        }
                    }
                }

                // Build overlapped PCM float buffer (raw 16-bit scale expected by openWakeWord melspectrogram.onnx).
                System.arraycopy(overlapFloats, 0, melInputFloats, 0, STFT_OVERLAP_SAMPLES)
                for (i in 0 until FRAME_SAMPLES) {
                    melInputFloats[STFT_OVERLAP_SAMPLES + i] = pcmShorts[i].toFloat()
                }
                System.arraycopy(
                    melInputFloats,
                    FRAME_SAMPLES,
                    overlapFloats,
                    0,
                    STFT_OVERLAP_SAMPLES,
                )

                // Step 1: Audio PCM -> Mel-spectrogram frames (normalized: x / 10.0 + 2.0).
                val newMelFrames = runMelSpectrogram(env, melSess, melInputName, melInputFloats)
                for (frame in newMelFrames) {
                    melFrames.addLast(frame)
                    while (melFrames.size > MAX_MEL_FRAMES) {
                        melFrames.removeFirst()
                    }
                }

                if (melFrames.size < MEL_WINDOW_FRAMES) {
                    continue
                }

                // Step 2: Latest 76 mel frames -> 96-dim audio embedding.
                val startIdx = melFrames.size - MEL_WINDOW_FRAMES
                var outPos = 0
                var idx = 0
                for (frame in melFrames) {
                    if (idx >= startIdx) {
                        System.arraycopy(frame, 0, embInputBuffer, outPos, MEL_BINS)
                        outPos += MEL_BINS
                    }
                    idx++
                }

                val embedding = runEmbeddingModel(env, embSess, embInputName, embInputBuffer)
                if (embedding != null) {
                    embeddings.addLast(embedding)
                    while (embeddings.size > EMBEDDING_WINDOW_SIZE) {
                        embeddings.removeFirst()
                    }
                }

                if (embeddings.size < EMBEDDING_WINDOW_SIZE) {
                    continue
                }

                // Step 3: Rolling 16 embeddings (1, 16, 96) -> "Hey Jarvis" probability score.
                var embOutPos = 0
                for (emb in embeddings) {
                    System.arraycopy(emb, 0, kwInputBuffer, embOutPos, EMBEDDING_DIM)
                    embOutPos += EMBEDDING_DIM
                }

                val score = runWakeWordModel(env, kwSess, kwInputName, kwInputBuffer)
                val now = SystemClock.elapsedRealtime()
                if (score >= latestThreshold && now - lastTriggerElapsedMs.get() >= COOLDOWN_MS) {
                    lastTriggerElapsedMs.set(now)
                    // Immediately stop and release AudioRecord + NoiseSuppressor before handing off to SpeechRecognizer.
                    activeAudioSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
                    runCatching { ns?.release() }
                    runCatching {
                        if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            recorder.stop()
                        }
                    }
                    runCatching { recorder.release() }
                    onJarvisDetected(score)
                    return
                }
            }
        } catch (t: Throwable) {
            if (latestEnabled && latestConnected && !handoffInProgress.get() && !pausedForOtherApp && !suspendedBySystemSilence) {
                DiagnosticLogger.logError("OPENWAKEWORD", "Errore loop rilevamento OpenWakeWord", t)
            }
        } finally {
            _micVerifiedActive.value = false
            activeAudioSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
            runCatching { ns?.release() }
            runCatching {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop()
                }
            }
            runCatching { recorder.release() }
        }
    }

    private fun readFullFrame(recorder: AudioRecord, target: ShortArray): Int {
        var offset = 0
        while (offset < target.size) {
            val r = recorder.read(target, offset, target.size - offset)
            if (r <= 0) return r
            offset += r
        }
        return offset
    }

    private fun runMelSpectrogram(
        env: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        samples: FloatArray,
    ): List<FloatArray> {
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(samples),
            longArrayOf(1L, samples.size.toLong()),
        )
        return tensor.use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val outTensor = result[0] as? OnnxTensor ?: return emptyList()
                val raw = outTensor.floatBuffer
                val total = raw.remaining()
                val numFrames = total / MEL_BINS
                if (numFrames <= 0) return emptyList()
                val frames = ArrayList<FloatArray>(numFrames)
                for (f in 0 until numFrames) {
                    val frame = FloatArray(MEL_BINS)
                    for (b in 0 until MEL_BINS) {
                        frame[b] = raw.get() / 10.0f + 2.0f
                    }
                    frames.add(frame)
                }
                frames
            }
        }
    }

    private fun runEmbeddingModel(
        env: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        melWindow: FloatArray,
    ): FloatArray? {
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(melWindow),
            longArrayOf(1L, MEL_WINDOW_FRAMES.toLong(), MEL_BINS.toLong(), 1L),
        )
        return tensor.use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val outTensor = result[0] as? OnnxTensor ?: return null
                val raw = outTensor.floatBuffer
                if (raw.remaining() < EMBEDDING_DIM) return null
                val emb = FloatArray(EMBEDDING_DIM)
                raw.get(emb, 0, EMBEDDING_DIM)
                emb
            }
        }
    }

    private fun runWakeWordModel(
        env: OrtEnvironment,
        session: OrtSession,
        inputName: String,
        embeddingWindow: FloatArray,
    ): Float {
        val tensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(embeddingWindow),
            longArrayOf(1L, EMBEDDING_WINDOW_SIZE.toLong(), EMBEDDING_DIM.toLong()),
        )
        return tensor.use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { result ->
                val outTensor = result[0] as? OnnxTensor ?: return 0f
                val raw = outTensor.floatBuffer
                if (raw.hasRemaining()) raw.get() else 0f
            }
        }
    }

    private fun onJarvisDetected(score: Float) {
        if (!handoffInProgress.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                stopListeningInternal()
                _statusText.value = "Hey Jarvis rilevato — In ascolto..."
                DiagnosticLogger.logInfo("OPENWAKEWORD", "Wake-word rilevata (score=${"%.2f".format(score)}, soglia=${"%.2f".format(latestThreshold)})")

                // 1. Play short confirmation beep.
                playConfirmationBeep()

                // 2. Notify :headunit to display "In ascolto..." and duck/pause music.
                connector.send(AutoMessage.WakeWordTriggered(keyword = "Hey Jarvis"))

                // 3. Short settle delay before handing off microphone to Google SpeechRecognizer.
                delay(150L)
                remoteMicStreamer.triggerSpeechRecognitionFromWakeWord()
            } catch (t: Throwable) {
                DiagnosticLogger.logError("OPENWAKEWORD", "Errore handoff Jarvis -> SpeechRecognizer", t)
                handoffInProgress.set(false)
                scheduleRestartAfterSpeech()
            }
        }
    }

    private fun pauseForSpeechRecognizer() {
        restartJob?.cancel()
        restartJob = null
        stopListeningInternal()
    }

    private fun scheduleRestartAfterSpeech() {
        handoffInProgress.set(false)
        restartJob?.cancel()
        if (suspendedBySystemSilence) return
        restartJob = scope.launch {
            delay(RESTART_DELAY_MS)
            // Ensure previous listen loop is fully stopped so mel/embedding buffers and AudioRecord start fresh.
            stopListeningInternal()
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

    private fun stopListeningInternal() {
        synchronized(lock) {
            listenJob?.cancel()
            listenJob = null
        }
    }

    private fun closeSessionsLocked() {
        runCatching { melSession?.close() }
        runCatching { embeddingSession?.close() }
        runCatching { wakeWordSession?.close() }
        melSession = null
        embeddingSession = null
        wakeWordSession = null
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferBytes: Int): AudioRecord? {
        // Use VOICE_RECOGNITION (fallback MIC); NEVER VOICE_COMMUNICATION (triggers VoIP routing & blocks WhatsApp).
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val THRESHOLD_LOW_SENSITIVITY: Float = 0.62f
        const val THRESHOLD_MEDIUM_SENSITIVITY: Float = 0.48f
        const val THRESHOLD_HIGH_SENSITIVITY: Float = 0.35f
        const val DEFAULT_THRESHOLD: Float = THRESHOLD_MEDIUM_SENSITIVITY

        private const val SAMPLE_RATE_HZ: Int = 16_000
        private const val FRAME_SAMPLES: Int = 1_280 // 80 ms @ 16 kHz
        private const val STFT_OVERLAP_SAMPLES: Int = 480 // 3 x 160-sample STFT hop
        private const val MEL_BINS: Int = 32
        private const val MEL_WINDOW_FRAMES: Int = 76
        private const val MAX_MEL_FRAMES: Int = 160
        private const val EMBEDDING_DIM: Int = 96
        private const val EMBEDDING_WINDOW_SIZE: Int = 16
        private const val COOLDOWN_MS: Long = 2_000L
        private const val RESTART_DELAY_MS: Long = 600L
        private const val OTHER_APP_RESUME_DELAY_MS: Long = 1_500L
        private const val ZERO_STREAM_THRESHOLD_FRAMES: Int = 38 // ~3.04s of all-zero 80ms frames

        private const val ASSET_MEL: String = "wakeword/melspectrogram.onnx"
        private const val ASSET_EMBEDDING: String = "wakeword/embedding_model.onnx"
        private const val ASSET_HEY_JARVIS: String = "wakeword/hey_jarvis_v0.1.onnx"
    }
}
