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
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import com.autodrive.headunit.data.HeadunitPreferences
import com.autodrive.headunit.media.HeadunitMediaRepository
import com.autodrive.headunit.navigation.FavoritesRepository
import com.autodrive.headunit.navigation.GoogleMapsLauncher
import com.autodrive.protocol.MediaAction
import com.autodrive.protocol.NavAction
import com.autodrive.protocol.PlaceCategory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.sqrt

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
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val voskJson = Json { ignoreUnknownKeys = true }

    @Volatile
    private var voskModel: Model? = null

    @Volatile
    private var ttsReady: Boolean = false
    private var textToSpeech: TextToSpeech? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var commandListenJob: Job? = null
    private var wakeWordJob: Job? = null
    private var autoHideJob: Job? = null

    private val _state = MutableStateFlow(VoiceAssistantState())
    val state: StateFlow<VoiceAssistantState> = _state.asStateFlow()

    init {
        initTts()
        observeWakeWordPreference()
        scope.launch { ensureModelLoaded() }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        scope.launch {
            preferences.saveWakeWordEnabled(enabled)
        }
    }

    fun startCommandListening() {
        if (!hasRecordAudioPermission()) {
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

        commandListenJob = scope.launch {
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

    private fun observeWakeWordPreference() {
        scope.launch {
            preferences.settings.collect { settings ->
                _state.update { it.copy(wakeWordEnabled = settings.wakeWordEnabled) }
                if (settings.wakeWordEnabled) {
                    startWakeWordLoopIfReady()
                } else {
                    wakeWordJob?.cancel()
                    wakeWordJob = null
                    if (_state.value.status == VoiceStatus.WAKE_WORD_STANDBY) {
                        _state.update { it.copy(status = VoiceStatus.IDLE) }
                    }
                }
            }
        }
    }

    private fun startWakeWordLoopIfReady() {
        if (wakeWordJob?.isActive == true || commandListenJob?.isActive == true) return
        if (!_state.value.wakeWordEnabled || !hasRecordAudioPermission()) return

        wakeWordJob = scope.launch {
            val model = ensureModelLoaded() ?: return@launch
            runWakeWordLoop(model)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runWakeWordLoop(model: Model) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return
        }

        val recognizer = Recognizer(model, SAMPLE_RATE_HZ.toFloat())
        val buffer = ShortArray(2048)

        _state.update { it.copy(status = VoiceStatus.WAKE_WORD_STANDBY, errorMessage = null) }

        var triggeredInlineCommand: String? = null
        try {
            recorder.startRecording()
            while (scope.isActive && _state.value.wakeWordEnabled) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read <= 0) continue

                val isFinal = recognizer.acceptWaveForm(buffer, read)
                val text = if (isFinal) {
                    extractVoskField(recognizer.result, "text")
                } else {
                    extractVoskField(recognizer.partialResult, "partial")
                }

                if (text.isNotBlank() && VoiceCommandParser.containsWakeWord(text)) {
                    val remainder = VoiceCommandParser.stripWakeWord(text)
                    triggeredInlineCommand = if (isFinal && remainder.isNotBlank()) remainder else ""
                    break
                }
            }
        } catch (_: Throwable) {
            // AudioRecord interrupted or released.
        } finally {
            runCatching {
                recorder.stop()
                recorder.release()
            }
            runCatching { recognizer.close() }
        }

        val trigger = triggeredInlineCommand
        if (trigger != null) {
            if (trigger.isNotBlank()) {
                val intent = VoiceCommandParser.parse(trigger)
                if (intent !is VoiceIntent.Unknown) {
                    executeIntent(trigger, intent, pausedMusicBefore = false)
                    return
                }
            }
            startCommandListening()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun runActiveCommandCapture(model: Model) {
        val wasPlayingMusic = mediaRepository.mediaState.value.isPlaying
        requestDuckAudioFocus()
        if (wasPlayingMusic) {
            mediaRepository.togglePlayPause()
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(4096)

        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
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

        try {
            recorder.startRecording()
            while (scope.isActive) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read <= 0) continue

                val amp = computeNormalizedRms(buffer, read)
                if (amp > SPEECH_ACTIVITY_THRESHOLD) {
                    lastSpeechMs = System.currentTimeMillis()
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

                val now = System.currentTimeMillis()
                val elapsed = now - startMs
                val silenceDuration = now - lastSpeechMs
                if (elapsed >= MAX_LISTEN_MS ||
                    (elapsed >= MIN_LISTEN_MS && silenceDuration >= SILENCE_TIMEOUT_MS)
                ) {
                    val fallback = extractVoskField(recognizer.finalResult, "text")
                    if (fallback.isNotBlank()) {
                        finalTranscript = fallback
                    } else {
                        finalTranscript = _state.value.liveTranscript
                    }
                    break
                }
            }
        } catch (_: Throwable) {
            // Cancelled or microphone error.
        } finally {
            runCatching {
                recorder.stop()
                recorder.release()
            }
            runCatching { recognizer.close() }
        }

        _state.update { it.copy(status = VoiceStatus.PROCESSING, amplitude = 0f) }

        val intent = VoiceCommandParser.parse(finalTranscript)
        executeIntent(finalTranscript, intent, pausedMusicBefore = wasPlayingMusic)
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
        private const val SAMPLE_RATE_HZ: Int = 16_000
        private const val MIN_LISTEN_MS: Long = 1_500L
        private const val SILENCE_TIMEOUT_MS: Long = 1_600L
        private const val MAX_LISTEN_MS: Long = 7_000L
        private const val SPEECH_ACTIVITY_THRESHOLD: Float = 0.08f
    }
}
