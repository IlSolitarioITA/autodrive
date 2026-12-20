package com.autodrive.headunit.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.speech.tts.TextToSpeech
import android.util.Base64
import androidx.core.content.ContextCompat
import com.autodrive.headunit.data.HeadunitPreferences
import com.autodrive.headunit.data.VoiceMicSource
import com.autodrive.headunit.media.HeadunitMediaRepository
import com.autodrive.headunit.navigation.FavoritesRepository
import com.autodrive.headunit.navigation.GoogleMapsLauncher
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.MediaAction
import com.autodrive.protocol.NavAction
import com.autodrive.protocol.PlaceCategory
import com.autodrive.protocol.VoiceMicMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

enum class VoiceStatus {
    IDLE,
    LOADING_MODEL,
    MODEL_MISSING,
    WAKE_WORD_STANDBY,
    LISTENING,
    PROCESSING,
    SPEAKING_CONFIRMATION,
    ERROR,
}

data class VoiceAssistantState(
    val status: VoiceStatus = VoiceStatus.IDLE,
    val wakeWordEnabled: Boolean = false,
    val modelReady: Boolean = false,
    val liveTranscript: String = "",
    val lastConfirmation: String = "",
    val amplitude: Float = 0f,
    val errorMessage: String? = null,
) {
    val isOverlayVisible: Boolean
        get() = status == VoiceStatus.LISTENING ||
            status == VoiceStatus.PROCESSING ||
            status == VoiceStatus.SPEAKING_CONFIRMATION ||
            (status == VoiceStatus.ERROR && !errorMessage.isNullOrBlank())
}

class LocalVoiceAssistant(
    context: Context,
    private val preferences: HeadunitPreferences,
    private val mediaRepository: HeadunitMediaRepository,
    private val favoritesRepository: FavoritesRepository,
    private val mapsLauncher: GoogleMapsLauncher,
    private val server: AutoDriveServer,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val voskJson = Json { ignoreUnknownKeys = true }

    @Volatile
    private var voskModel: Model? = null

    @Volatile
    private var ttsReady: Boolean = false
    @Volatile
    private var usePhoneMicFallback: Boolean = false
    @Volatile
    private var preferredMicSource: VoiceMicSource = VoiceMicSource.SMARTPHONE
    @Volatile
    private var lastWakeWordTriggerMs: Long = 0L
    private var textToSpeech: TextToSpeech? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        // Restart wake-word stream cleanly whenever audio focus changes (e.g. music starts/stops).
        if (focusChange == AudioManager.AUDIOFOCUS_GAIN ||
            focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ||
            focusChange == AudioManager.AUDIOFOCUS_LOSS
        ) {
            if (_state.value.wakeWordEnabled && commandListenJob?.isActive != true) {
                scope.launch {
                    delay(400L)
                    if (_state.value.wakeWordEnabled && commandListenJob?.isActive != true) {
                        wakeWordJob?.cancel()
                        wakeWordJob = null
                        startWakeWordLoopIfReady()
                    }
                }
            }
        }
    }

    private var commandListenJob: Job? = null
    private var wakeWordJob: Job? = null
    private var autoHideJob: Job? = null

    private val _state = MutableStateFlow(VoiceAssistantState())
    val state: StateFlow<VoiceAssistantState> = _state.asStateFlow()

    init {
        initTts()
        observeWakeWordPreference()
        observeServerConnectionForMicMode()
        scope.launch { ensureModelLoaded() }
    }

    fun speakNotification(appName: String, sender: String, text: String) {
        val spoken = buildString {
            if (appName.isNotBlank()) append("Messaggio $appName ")
            if (sender.isNotBlank()) append("da $sender. ")
            if (text.isNotBlank()) append(text)
        }.trim()
        if (spoken.isNotBlank()) {
            speakItalian(spoken)
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        scope.launch {
            preferences.saveWakeWordEnabled(enabled)
        }
    }

    fun startCommandListening() {
        val usePhone = shouldUsePhoneMic()
        if (!usePhone && !hasRecordAudioPermission()) {
            _state.update {
                it.copy(
                    status = VoiceStatus.ERROR,
                    errorMessage = "Permesso microfono (RECORD_AUDIO) richiesto.",
                )
            }
            scheduleOverlayAutoHide()
            return
        }

        wakeWordJob?.cancel()
        wakeWordJob = null
        commandListenJob?.cancel()
        autoHideJob?.cancel()
        lastWakeWordTriggerMs = System.currentTimeMillis()

        commandListenJob = scope.launch {
            if (usePhone) {
                runPhoneSpeechRecognizerCapture()
                return@launch
            }

            val model = ensureModelLoaded()
            if (model == null) {
                _state.update {
                    it.copy(
                        status = VoiceStatus.ERROR,
                        errorMessage = "Modello offline '$MODEL_DIR_NAME' non trovato in assets o filesDir.",
                    )
                }
                scheduleOverlayAutoHide()
                return@launch
            }

            runActiveCommandCapture(model)
        }
    }

    fun stopListening() {
        commandListenJob?.cancel()
        commandListenJob = null
        abandonAudioFocus()
        _state.update {
            it.copy(
                status = if (it.wakeWordEnabled && it.modelReady) {
                    VoiceStatus.WAKE_WORD_STANDBY
                } else {
                    VoiceStatus.IDLE
                },
                amplitude = 0f,
            )
        }
        if (_state.value.wakeWordEnabled) {
            startWakeWordLoopIfReady()
        }
    }

    fun shutdown() {
        commandListenJob?.cancel()
        wakeWordJob?.cancel()
        autoHideJob?.cancel()
        scope.launch { server.send(AutoMessage.VoiceMicControl(active = false)) }
        abandonAudioFocus()
        runCatching { voskModel?.close() }
        voskModel = null
        runCatching {
            textToSpeech?.stop()
            textToSpeech?.shutdown()
        }
        textToSpeech = null
    }

    private fun initTts() {
        textToSpeech = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = textToSpeech?.setLanguage(Locale.ITALIAN)
                ttsReady = res != TextToSpeech.LANG_MISSING_DATA &&
                    res != TextToSpeech.LANG_NOT_SUPPORTED
            }
        }
    }

    private fun observeServerConnectionForMicMode() {
        scope.launch {
            server.connectionState
                .map { it.status == ServerStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        syncPhoneMicModeToPeer()
                        if (_state.value.wakeWordEnabled &&
                            preferredMicSource == VoiceMicSource.SMARTPHONE &&
                            commandListenJob?.isActive != true
                        ) {
                            wakeWordJob?.cancel()
                            wakeWordJob = null
                            startWakeWordLoopIfReady()
                        }
                    }
                }
        }
    }

    private suspend fun syncPhoneMicModeToPeer() {
        if (server.connectionState.value.status != ServerStatus.CONNECTED) return
        val mode = if (preferredMicSource == VoiceMicSource.SMARTPHONE || usePhoneMicFallback) {
            VoiceMicMode.PHONE
        } else {
            VoiceMicMode.TABLET
        }
        server.send(AutoMessage.SetVoiceMicMode(mode = mode))
    }

    private fun observeWakeWordPreference() {
        scope.launch {
            preferences.settings.collect { settings ->
                val micChanged = preferredMicSource != settings.voiceMicSource
                preferredMicSource = settings.voiceMicSource
                if (settings.voiceMicSource == VoiceMicSource.TABLET) {
                    usePhoneMicFallback = false
                }
                if (micChanged) {
                    syncPhoneMicModeToPeer()
                }
                _state.update { it.copy(wakeWordEnabled = settings.wakeWordEnabled) }
                if (settings.wakeWordEnabled) {
                    if (micChanged && wakeWordJob?.isActive == true) {
                        wakeWordJob?.cancel()
                        wakeWordJob = null
                    }
                    startWakeWordLoopIfReady()
                } else {
                    wakeWordJob?.cancel()
                    wakeWordJob = null
                    server.send(AutoMessage.VoiceMicControl(active = false))
                    if (_state.value.status == VoiceStatus.WAKE_WORD_STANDBY) {
                        _state.update { it.copy(status = VoiceStatus.IDLE) }
                    }
                }
            }
        }
    }

    private fun shouldUsePhoneMic(): Boolean {
        val phoneConnected = server.connectionState.value.status == ServerStatus.CONNECTED
        if (!phoneConnected) return false
        return preferredMicSource == VoiceMicSource.SMARTPHONE || usePhoneMicFallback
    }

    private fun startWakeWordLoopIfReady() {
        if (wakeWordJob?.isActive == true || commandListenJob?.isActive == true) return
        if (!_state.value.wakeWordEnabled) return
        if (!shouldUsePhoneMic() && !hasRecordAudioPermission()) return

        wakeWordJob = scope.launch {
            val model = ensureModelLoaded() ?: return@launch
            runWakeWordLoop(model)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runWakeWordLoop(model: Model) {
        while (scope.isActive && _state.value.wakeWordEnabled) {
            if (shouldUsePhoneMic()) {
                val triggered = runPhoneMicWakeWordLoop(model)
                if (triggered != null) {
                    handleWakeWordTrigger(triggered)
                    return
                }
                delay(1_000L)
                continue
            }

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)

            val recorder = createAudioRecordWithFallback(minBuf * 2)
            if (recorder == null) {
                if (server.connectionState.value.status == ServerStatus.CONNECTED) {
                    usePhoneMicFallback = true
                    continue
                }
                delay(1_500L)
                continue
            }

            val fx = attachAudioEffects(recorder.audioSessionId)
            // Restricted 2-word JSON grammar + word-level confidence to prevent false positives during music.
            val recognizer = Recognizer(model, SAMPLE_RATE_HZ.toFloat(), WAKE_WORD_GRAMMAR_JSON).apply {
                setWords(true)
            }
            val buffer = ShortArray(2048)

            _state.update { it.copy(status = VoiceStatus.WAKE_WORD_STANDBY, errorMessage = null) }

            var triggeredInlineCommand: String? = null
            var zeroAmpStartMs = 0L
            var switchedToPhoneMic = false

            try {
                recorder.startRecording()
                while (scope.isActive && _state.value.wakeWordEnabled) {
                    if (shouldUsePhoneMic()) {
                        switchedToPhoneMic = true
                        break
                    }
                    val read = recorder.read(buffer, 0, buffer.size)
                    if (read <= 0) {
                        delay(50L)
                        break
                    }

                    // Detect MCU-blocked microphone (3s of consecutive zero amplitude).
                    val now = System.currentTimeMillis()
                    if (isZeroAmplitude(buffer, read)) {
                        if (zeroAmpStartMs == 0L) {
                            zeroAmpStartMs = now
                        } else if (now - zeroAmpStartMs >= ZERO_AMP_FALLBACK_MS &&
                            server.connectionState.value.status == ServerStatus.CONNECTED
                        ) {
                            usePhoneMicFallback = true
                            switchedToPhoneMic = true
                            break
                        }
                    } else {
                        zeroAmpStartMs = 0L
                    }

                    // Soft dynamic normalization (paired with hardware AGC/AEC/NS).
                    normalizeSoftly(buffer, read)

                    val isFinal = recognizer.acceptWaveForm(buffer, read)
                    // Check ONLY final JSON results with >= 0.85 word confidence + 3000ms cooldown.
                    if (isFinal) {
                        val resultJson = recognizer.result
                        if (isConfidentWakeWordResult(resultJson) && isWakeWordCooldownElapsed()) {
                            lastWakeWordTriggerMs = System.currentTimeMillis()
                            triggeredInlineCommand = ""
                            break
                        }
                    }
                }
            } catch (_: Throwable) {
                // AudioRecord interrupted (e.g. audio focus change) — outer loop will restart cleanly.
            } finally {
                fx.releaseAll()
                runCatching {
                    recorder.stop()
                    recorder.release()
                }
                runCatching { recognizer.close() }
            }

            if (triggeredInlineCommand != null) {
                handleWakeWordTrigger(triggeredInlineCommand)
                return
            }

            if (!switchedToPhoneMic && scope.isActive && _state.value.wakeWordEnabled) {
                delay(600L)
            }
        }
    }

    private suspend fun runPhoneMicWakeWordLoop(model: Model): String? {
        // Restricted 2-word JSON grammar + word-level confidence on smartphone mic stream.
        val recognizer = Recognizer(model, SAMPLE_RATE_HZ.toFloat(), WAKE_WORD_GRAMMAR_JSON).apply {
            setWords(true)
        }
        _state.update { it.copy(status = VoiceStatus.WAKE_WORD_STANDBY, errorMessage = null) }
        server.send(AutoMessage.SetVoiceMicMode(mode = VoiceMicMode.PHONE))
        server.send(AutoMessage.VoiceMicControl(active = true))
        var triggered: String? = null
        try {
            server.incomingMessages
                .filterIsInstance<AutoMessage.VoiceAudioChunk>()
                .collect { chunk ->
                    if (!scope.isActive || !_state.value.wakeWordEnabled || !shouldUsePhoneMic()) {
                        throw kotlinx.coroutines.CancellationException("Stop phone mic wake-word")
                    }
                    val samples = decodePcm16Base64(chunk.pcmBase64)
                    if (samples.isEmpty()) return@collect
                    normalizeSoftly(samples, samples.size)
                    val isFinal = recognizer.acceptWaveForm(samples, samples.size)
                    if (isFinal) {
                        val resultJson = recognizer.result
                        if (isConfidentWakeWordResult(resultJson) && isWakeWordCooldownElapsed()) {
                            lastWakeWordTriggerMs = System.currentTimeMillis()
                            triggered = ""
                            throw kotlinx.coroutines.CancellationException("Wake word matched")
                        }
                    }
                }
        } catch (_: Throwable) {
            // Cancelled on match or disconnect.
        } finally {
            server.send(AutoMessage.VoiceMicControl(active = false))
            runCatching { recognizer.close() }
        }
        return triggered
    }

    private suspend fun runPhoneSpeechRecognizerCapture() {
        val wasPlayingMusic = mediaRepository.mediaState.value.isPlaying
        requestDuckAudioFocus()
        if (wasPlayingMusic) {
            mediaRepository.togglePlayPause()
        }

        _state.update {
            it.copy(
                status = VoiceStatus.LISTENING,
                liveTranscript = "",
                lastConfirmation = "",
                amplitude = 0.25f,
                errorMessage = null,
            )
        }

        server.send(AutoMessage.SetVoiceMicMode(mode = VoiceMicMode.PHONE))
        server.send(AutoMessage.TriggerManualVoiceListen(timestamp = System.currentTimeMillis()))

        var finalTranscript = ""
        var remoteError: String? = null

        try {
            withTimeoutOrNull(PHONE_SPEECH_LISTEN_TIMEOUT_MS) {
                server.incomingMessages
                    .filterIsInstance<AutoMessage.VoiceTranscript>()
                    .collect { transcript ->
                        if (transcript.isFinal) {
                            finalTranscript = transcript.text.trim()
                            remoteError = transcript.error
                            if (finalTranscript.isNotBlank()) {
                                _state.update { it.copy(liveTranscript = finalTranscript, amplitude = 0f) }
                            }
                            throw kotlinx.coroutines.CancellationException("Phone speech final received")
                        } else {
                            val partial = transcript.text.trim()
                            if (partial.isNotBlank()) {
                                _state.update { it.copy(liveTranscript = partial, amplitude = 0.55f) }
                            }
                        }
                    }
            }
        } catch (_: Throwable) {
            // Final transcript received or cancelled.
        }

        if (finalTranscript.isBlank() && !remoteError.isNullOrBlank()) {
            restoreAudioAfterCapture(wasPlayingMusic, shouldResumeMusic = true)
            _state.update {
                it.copy(
                    status = VoiceStatus.ERROR,
                    amplitude = 0f,
                    errorMessage = remoteError,
                )
            }
            scheduleOverlayAutoHide()
            return
        }

        _state.update { it.copy(status = VoiceStatus.PROCESSING, amplitude = 0f) }
        val intent = VoiceCommandParser.parse(finalTranscript)
        executeIntent(finalTranscript, intent, pausedMusicBefore = wasPlayingMusic)
    }

    private fun handleWakeWordTrigger(trigger: String) {
        // Always transition to full unrestricted Recognizer for the command (which pauses/ducks music cleanly).
        startCommandListening()
    }

    @SuppressLint("MissingPermission")
    private suspend fun runActiveCommandCapture(model: Model) {
        val wasPlayingMusic = mediaRepository.mediaState.value.isPlaying
        requestDuckAudioFocus()
        if (wasPlayingMusic) {
            mediaRepository.togglePlayPause()
        }

        if (shouldUsePhoneMic()) {
            runPhoneMicCommandCapture(model, wasPlayingMusic)
            return
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val recorder = createAudioRecordWithFallback(minBuf * 2)
        if (recorder == null) {
            if (server.connectionState.value.status == ServerStatus.CONNECTED) {
                usePhoneMicFallback = true
                runPhoneMicCommandCapture(model, wasPlayingMusic)
                return
            }
            restoreAudioAfterCapture(wasPlayingMusic, shouldResumeMusic = true)
            _state.update {
                it.copy(
                    status = VoiceStatus.ERROR,
                    errorMessage = "Impossibile inizializzare il microfono.",
                )
            }
            scheduleOverlayAutoHide()
            return
        }

        val fx = attachAudioEffects(recorder.audioSessionId)
        val recognizer = Recognizer(model, SAMPLE_RATE_HZ.toFloat())
        val buffer = ShortArray(2048)

        _state.update {
            it.copy(
                status = VoiceStatus.LISTENING,
                liveTranscript = "",
                lastConfirmation = "",
                amplitude = 0f,
                errorMessage = null,
            )
        }

        var finalTranscript = ""
        val startMs = System.currentTimeMillis()
        var lastSpeechMs = startMs
        var zeroAmpStartMs = 0L
        var fallbackToPhone = false

        try {
            recorder.startRecording()
            while (scope.isActive) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read <= 0) continue

                val now = System.currentTimeMillis()
                if (isZeroAmplitude(buffer, read)) {
                    if (zeroAmpStartMs == 0L) {
                        zeroAmpStartMs = now
                    } else if (now - zeroAmpStartMs >= ZERO_AMP_FALLBACK_MS &&
                        server.connectionState.value.status == ServerStatus.CONNECTED
                    ) {
                        usePhoneMicFallback = true
                        fallbackToPhone = true
                        break
                    }
                } else {
                    zeroAmpStartMs = 0L
                }

                // Soft dynamic normalization (paired with hardware AGC/AEC/NS).
                normalizeSoftly(buffer, read)

                val amp = computeNormalizedRms(buffer, read)
                if (amp > SPEECH_ACTIVITY_THRESHOLD) {
                    lastSpeechMs = now
                }

                val isFinal = recognizer.acceptWaveForm(buffer, read)
                if (isFinal) {
                    val resultText = extractVoskField(recognizer.result, "text")
                    if (resultText.isNotBlank()) {
                        finalTranscript = resultText
                        _state.update { it.copy(liveTranscript = resultText, amplitude = amp) }
                        break
                    }
                } else {
                    val partial = extractVoskField(recognizer.partialResult, "partial")
                    _state.update {
                        it.copy(
                            liveTranscript = partial.ifBlank { it.liveTranscript },
                            amplitude = amp,
                        )
                    }
                }

                val elapsed = now - startMs
                val silenceDuration = now - lastSpeechMs
                if (elapsed >= MAX_LISTEN_MS ||
                    (elapsed >= MIN_LISTEN_MS && silenceDuration >= SILENCE_TIMEOUT_MS)
                ) {
                    val fallback = extractVoskField(recognizer.finalResult, "text")
                    finalTranscript = if (fallback.isNotBlank()) fallback else _state.value.liveTranscript
                    break
                }
            }
        } catch (_: Throwable) {
            // Cancelled or microphone error.
        } finally {
            fx.releaseAll()
            runCatching {
                recorder.stop()
                recorder.release()
            }
            runCatching { recognizer.close() }
        }

        if (fallbackToPhone) {
            runPhoneMicCommandCapture(model, wasPlayingMusic)
            return
        }

        _state.update { it.copy(status = VoiceStatus.PROCESSING, amplitude = 0f) }

        val intent = VoiceCommandParser.parse(finalTranscript)
        executeIntent(finalTranscript, intent, pausedMusicBefore = wasPlayingMusic)
    }

    private suspend fun runPhoneMicCommandCapture(model: Model, wasPlayingMusic: Boolean) {
        val recognizer = Recognizer(model, SAMPLE_RATE_HZ.toFloat())
        _state.update {
            it.copy(
                status = VoiceStatus.LISTENING,
                liveTranscript = "",
                lastConfirmation = "",
                amplitude = 0f,
                errorMessage = null,
            )
        }

        server.send(AutoMessage.VoiceMicControl(active = true))
        var finalTranscript = ""
        val startMs = System.currentTimeMillis()
        var lastSpeechMs = startMs

        try {
            withTimeoutOrNull(MAX_LISTEN_MS) {
                server.incomingMessages
                    .filterIsInstance<AutoMessage.VoiceAudioChunk>()
                    .collect { chunk ->
                        val samples = decodePcm16Base64(chunk.pcmBase64)
                        if (samples.isEmpty()) return@collect
                        normalizeSoftly(samples, samples.size)
                        val amp = computeNormalizedRms(samples, samples.size)
                        val now = System.currentTimeMillis()
                        if (amp > SPEECH_ACTIVITY_THRESHOLD) {
                            lastSpeechMs = now
                        }
                        val isFinal = recognizer.acceptWaveForm(samples, samples.size)
                        if (isFinal) {
                            val resultText = extractVoskField(recognizer.result, "text")
                            if (resultText.isNotBlank()) {
                                finalTranscript = resultText
                                _state.update { it.copy(liveTranscript = resultText, amplitude = amp) }
                                throw kotlinx.coroutines.CancellationException("Final command received")
                            }
                        } else {
                            val partial = extractVoskField(recognizer.partialResult, "partial")
                            _state.update {
                                it.copy(
                                    liveTranscript = partial.ifBlank { it.liveTranscript },
                                    amplitude = amp,
                                )
                            }
                        }
                        if (now - startMs >= MIN_LISTEN_MS && now - lastSpeechMs >= SILENCE_TIMEOUT_MS) {
                            val fallback = extractVoskField(recognizer.finalResult, "text")
                            finalTranscript = if (fallback.isNotBlank()) fallback else _state.value.liveTranscript
                            throw kotlinx.coroutines.CancellationException("Silence timeout")
                        }
                    }
            }
        } catch (_: Throwable) {
            // Finished or timed out.
        } finally {
            server.send(AutoMessage.VoiceMicControl(active = false))
            if (finalTranscript.isBlank()) {
                val fallback = runCatching { extractVoskField(recognizer.finalResult, "text") }.getOrDefault("")
                finalTranscript = fallback.ifBlank { _state.value.liveTranscript }
            }
            runCatching { recognizer.close() }
        }

        _state.update { it.copy(status = VoiceStatus.PROCESSING, amplitude = 0f) }
        val intent = VoiceCommandParser.parse(finalTranscript)
        executeIntent(finalTranscript, intent, pausedMusicBefore = wasPlayingMusic)
    }

    private data class AudioEffectBundle(
        val aec: AcousticEchoCanceler?,
        val ns: NoiseSuppressor?,
        val agc: AutomaticGainControl?,
    ) {
        fun releaseAll() {
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { agc?.release() }
        }
    }

    private fun attachAudioEffects(audioSessionId: Int): AudioEffectBundle {
        val aec = if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(audioSessionId)?.apply { enabled = true } }.getOrNull()
        } else null
        val ns = if (NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(audioSessionId)?.apply { enabled = true } }.getOrNull()
        } else null
        val agc = if (AutomaticGainControl.isAvailable()) {
            runCatching { AutomaticGainControl.create(audioSessionId)?.apply { enabled = true } }.getOrNull()
        } else null
        return AudioEffectBundle(aec, ns, agc)
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordWithFallback(bufferBytes: Int): AudioRecord? {
        val sources = listOf(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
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

    private fun isZeroAmplitude(samples: ShortArray, count: Int): Boolean {
        for (i in 0 until count) {
            if (samples[i].toInt() != 0) return false
        }
        return true
    }

    /**
     * Gentle RMS-based soft normalization with tanh limiter (replaces harsh fixed 2.5x gain
     * so audio stays clean when paired with hardware AGC/AEC/NS).
     */
    private fun normalizeSoftly(samples: ShortArray, count: Int) {
        if (count <= 0) return
        var maxAbs = 0
        for (i in 0 until count) {
            val a = abs(samples[i].toInt())
            if (a > maxAbs) maxAbs = a
        }
        if (maxAbs < 120) return
        val targetPeak = 18_000.0
        val gain = (targetPeak / maxAbs.toDouble()).coerceIn(0.85, 2.2)
        val softKnee = 27_852.0
        val headroom = 32_767.0 - softKnee
        for (i in 0 until count) {
            val scaled = samples[i].toDouble() * gain
            val absVal = abs(scaled)
            val limited = if (absVal <= softKnee) {
                scaled
            } else {
                val sign = if (scaled >= 0.0) 1.0 else -1.0
                sign * (softKnee + headroom * tanh((absVal - softKnee) / headroom))
            }
            samples[i] = limited.toInt().coerceIn(-32_768, 32_767).toShort()
        }
    }

    private fun decodePcm16Base64(base64: String): ShortArray {
        return runCatching {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val shortCount = bytes.size / 2
            val shorts = ShortArray(shortCount)
            ByteBuffer.wrap(bytes, 0, shortCount * 2)
                .order(ByteOrder.LITTLE_ENDIAN)
                .asShortBuffer()
                .get(shorts)
            shorts
        }.getOrDefault(ShortArray(0))
    }

    private fun executeIntent(
        transcript: String,
        intent: VoiceIntent,
        pausedMusicBefore: Boolean,
    ) {
        var confirmation = intent.spokenConfirmation
        var shouldResumeMusic = true

        when (intent) {
            is VoiceIntent.Media -> {
                when (intent.command.action) {
                    MediaAction.NEXT -> mediaRepository.skipNext()
                    MediaAction.PREV -> mediaRepository.skipPrevious()
                    MediaAction.PLAY_PAUSE -> {
                        // Music was already paused during listening if it was playing.
                        if (!pausedMusicBefore) {
                            mediaRepository.togglePlayPause()
                        }
                        shouldResumeMusic = false
                    }

                    MediaAction.TOGGLE_FAVORITE -> mediaRepository.toggleFavorite()
                    MediaAction.VOLUME_UP -> mediaRepository.volumeUp()
                    MediaAction.VOLUME_DOWN -> mediaRepository.volumeDown()
                    MediaAction.SEEK -> intent.command.seekPositionMs?.let { mediaRepository.seekTo(it) }
                }
            }

            is VoiceIntent.NavigateFavorite -> {
                val place = favoritesRepository.places.value.firstOrNull { it.category == intent.category }
                if (place != null) {
                    mapsLauncher.navigateToPlace(place)
                } else {
                    val label = if (intent.category == PlaceCategory.HOME) "casa" else "lavoro"
                    confirmation = "Indirizzo $label non ancora impostato"
                }
            }

            is VoiceIntent.Navigation -> {
                when (intent.command.action) {
                    NavAction.START_NAVIGATION -> {
                        mapsLauncher.startNavigation(
                            query = intent.command.query,
                            lat = intent.command.lat,
                            lon = intent.command.lon,
                            label = intent.command.label,
                        )
                    }

                    NavAction.SEARCH -> {
                        intent.command.query?.let { mapsLauncher.searchPoi(it) }
                    }

                    NavAction.STOP_NAVIGATION -> {
                        mapsLauncher.stopNavigationAndReturn()
                    }
                }
            }

            is VoiceIntent.PlayMusicQuery -> {
                mediaRepository.searchAndPlayMusic(intent.query)
                // Do not send an extra togglePlayPause() that would pause the newly started track.
                shouldResumeMusic = false
            }

            is VoiceIntent.Unknown -> Unit
        }

        _state.update {
            it.copy(
                status = VoiceStatus.SPEAKING_CONFIRMATION,
                liveTranscript = transcript,
                lastConfirmation = confirmation,
                amplitude = 0f,
            )
        }

        speakItalian(confirmation)
        lastWakeWordTriggerMs = System.currentTimeMillis()
        restoreAudioAfterCapture(pausedMusicBefore, shouldResumeMusic)
        scheduleOverlayAutoHide()
    }

    private fun speakItalian(text: String) {
        if (!ttsReady || text.isBlank()) return
        runCatching {
            textToSpeech?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "autodrive_voice_ack")
        }
    }

    private fun restoreAudioAfterCapture(
        pausedMusicBefore: Boolean,
        shouldResumeMusic: Boolean,
    ) {
        abandonAudioFocus()
        if (pausedMusicBefore && shouldResumeMusic) {
            scope.launch {
                delay(1_200L)
                mediaRepository.togglePlayPause()
            }
        }
    }

    private fun scheduleOverlayAutoHide() {
        autoHideJob?.cancel()
        autoHideJob = scope.launch {
            delay(3_200L)
            _state.update {
                it.copy(
                    status = if (it.wakeWordEnabled && it.modelReady) {
                        VoiceStatus.WAKE_WORD_STANDBY
                    } else {
                        VoiceStatus.IDLE
                    },
                    amplitude = 0f,
                    errorMessage = null,
                )
            }
            if (_state.value.wakeWordEnabled) {
                startWakeWordLoopIfReady()
            }
        }
    }

    private fun ensureModelLoaded(): Model? {
        voskModel?.let { return it }

        _state.update { it.copy(status = VoiceStatus.LOADING_MODEL) }

        val modelDir = resolveOrExtractModelDir()
        if (modelDir == null || !modelDir.exists()) {
            _state.update {
                it.copy(
                    status = VoiceStatus.MODEL_MISSING,
                    modelReady = false,
                )
            }
            return null
        }

        return runCatching {
            val loaded = Model(modelDir.absolutePath)
            voskModel = loaded
            _state.update {
                it.copy(
                    status = if (it.wakeWordEnabled) VoiceStatus.WAKE_WORD_STANDBY else VoiceStatus.IDLE,
                    modelReady = true,
                    errorMessage = null,
                )
            }
            loaded
        }.onFailure { err ->
            _state.update {
                it.copy(
                    status = VoiceStatus.ERROR,
                    modelReady = false,
                    errorMessage = "Errore caricamento modello Vosk: ${err.message}",
                )
            }
        }.getOrNull()
    }

    private fun resolveOrExtractModelDir(): File? {
        val internalDir = File(appContext.filesDir, MODEL_DIR_NAME)
        if (isValidVoskModelDir(internalDir)) return internalDir

        val externalDir = appContext.getExternalFilesDir(null)?.let { File(it, MODEL_DIR_NAME) }
        if (externalDir != null && isValidVoskModelDir(externalDir)) return externalDir

        val assetEntries = runCatching { appContext.assets.list(MODEL_DIR_NAME) }.getOrNull()
        if (assetEntries != null && assetEntries.isNotEmpty()) {
            copyAssetDirRecursive(MODEL_DIR_NAME, internalDir)
            if (isValidVoskModelDir(internalDir)) return internalDir
        }
        return null
    }

    private fun isValidVoskModelDir(dir: File): Boolean {
        return dir.isDirectory && (dir.listFiles()?.isNotEmpty() == true)
    }

    private fun copyAssetDirRecursive(assetPath: String, targetDir: File) {
        val entries = appContext.assets.list(assetPath).orEmpty()
        if (entries.isEmpty()) {
            targetDir.parentFile?.mkdirs()
            appContext.assets.open(assetPath).use { input ->
                FileOutputStream(targetDir).use { output ->
                    input.copyTo(output)
                }
            }
        } else {
            targetDir.mkdirs()
            for (child in entries) {
                copyAssetDirRecursive("$assetPath/$child", File(targetDir, child))
            }
        }
    }

    private fun isWakeWordCooldownElapsed(): Boolean {
        return System.currentTimeMillis() - lastWakeWordTriggerMs >= WAKE_WORD_COOLDOWN_MS
    }

    /**
     * Validates a final Vosk JSON result with word-level confidences enabled (`setWords(true)`).
     * Requires:
     * - non-blank text containing a 2-word wake phrase (not `[unk]`)
     * - at least 2 recognized non-`[unk]` words
     * - average word confidence >= 0.85
     */
    internal fun isConfidentWakeWordResult(jsonString: String?): Boolean {
        if (jsonString.isNullOrBlank()) return false
        return runCatching {
            val root = voskJson.parseToJsonElement(jsonString).jsonObject
            val text = root["text"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (text.isBlank() || text == "[unk]" || !VoiceCommandParser.containsWakeWord(text)) {
                return@runCatching false
            }

            val wordsArray = root["result"]?.jsonArray ?: return@runCatching false
            val confidences = wordsArray.mapNotNull { elem ->
                val obj = elem.jsonObject
                val word = obj["word"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (word.isBlank() || word == "[unk]") return@mapNotNull null
                obj["conf"]?.jsonPrimitive?.doubleOrNull
            }
            if (confidences.size < 2) return@runCatching false
            val avgConfidence = confidences.average()
            avgConfidence >= WAKE_WORD_MIN_CONFIDENCE
        }.getOrDefault(false)
    }

    private fun extractVoskField(jsonString: String?, field: String): String {
        if (jsonString.isNullOrBlank()) return ""
        return runCatching {
            voskJson.parseToJsonElement(jsonString)
                .jsonObject[field]
                ?.jsonPrimitive
                ?.content
                ?.trim()
                .orEmpty()
        }.getOrDefault("")
    }

    private fun computeNormalizedRms(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSquares = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSquares += s * s
        }
        val rms = sqrt(sumSquares / count.toDouble())
        return (rms / 6000.0).toFloat().coerceIn(0f, 1f)
    }

    private fun requestDuckAudioFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        audioFocusRequest = request
        runCatching { audioManager.requestAudioFocus(request) }
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        audioFocusRequest = null
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        const val MODEL_DIR_NAME: String = "vosk-model-small-it-0.22"
        private const val WAKE_WORD_GRAMMAR_JSON: String =
            """["ehi jarvis", "hey jarvis", "ei jarvis", "ehi giarvis", "hey giarvis", "[unk]"]"""
        private const val WAKE_WORD_MIN_CONFIDENCE: Double = 0.85
        private const val WAKE_WORD_COOLDOWN_MS: Long = 3_000L
        private const val PHONE_SPEECH_LISTEN_TIMEOUT_MS: Long = 10_000L
        private const val SAMPLE_RATE_HZ: Int = 16_000
        private const val MIN_LISTEN_MS: Long = 1_500L
        private const val SILENCE_TIMEOUT_MS: Long = 1_600L
        private const val MAX_LISTEN_MS: Long = 7_000L
        private const val SPEECH_ACTIVITY_THRESHOLD: Float = 0.08f
        private const val ZERO_AMP_FALLBACK_MS: Long = 3_000L
    }
}
