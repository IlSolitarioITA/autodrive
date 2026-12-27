package com.autodrive.phone.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.VoiceMicMode
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Smartphone microphone & speech bridge for `:headunit`.
 * - Streams 16kHz mono PCM with AEC/NS/AGC when `:headunit` runs wake-word detection in PHONE mode.
 * - Runs native Android [SpeechRecognizer] on the Main Thread when `:headunit` triggers
 *   [AutoMessage.TriggerManualVoiceListen] (either manual mic tap or post-wake-word command),
 *   sending live partials and final transcript back via [AutoMessage.VoiceTranscript].
 */
class PhoneRemoteMicStreamer(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private var streamJob: Job? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    @Volatile
    private var micMode: VoiceMicMode = VoiceMicMode.PHONE

    @Volatile
    private var wakeStreamRequested: Boolean = false

    @Volatile
    private var speechRecognitionActive: Boolean = false

    @Volatile
    private var pausedMusicForSpeech: Boolean = false

    @Volatile
    var onBeforeSpeechStart: (() -> Unit)? = null

    @Volatile
    var onAfterSpeechFinish: (() -> Unit)? = null

    fun triggerSpeechRecognitionFromWakeWord() {
        startNativeSpeechRecognition()
    }

    init {
        scope.launch {
            connector.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.SetVoiceMicMode -> {
                        micMode = message.mode
                        if (message.mode == VoiceMicMode.TABLET) {
                            wakeStreamRequested = false
                            stopStreaming()
                            stopSpeechRecognizer()
                        }
                    }

                    is AutoMessage.VoiceMicControl -> {
                        // Continuous background PCM streaming disabled;
                        // voice assistant uses openWakeWord (ONNX) wake-word + on-demand Google SpeechRecognizer.
                        wakeStreamRequested = false
                        stopStreaming()
                    }

                    is AutoMessage.TriggerVoiceCommand,
                    is AutoMessage.TriggerManualVoiceListen -> {
                        startNativeSpeechRecognition()
                    }

                    else -> Unit
                }
            }
        }
        scope.launch {
            connector.state.collect { state ->
                if (state.wsStatus != WsClientStatus.CONNECTED) {
                    wakeStreamRequested = false
                    stopStreaming()
                    stopSpeechRecognizer()
                }
            }
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Captures a single Italian voice utterance via Android's native [SpeechRecognizer]
     * (used for replying to WhatsApp/Telegram chat notifications) and delivers the final text
     * to [onResult] (or null if permission/recognition failed).
     */
    fun recognizeSingleUtteranceItalian(onResult: (String?) -> Unit) {
        if (!hasRecordAudioPermission()) {
            onResult(null)
            return
        }

        onBeforeSpeechStart?.invoke()
        requestTransientDuckFocus()
        speechRecognitionActive = true
        stopStreaming()

        scope.launch(Dispatchers.Main) {
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                speechRecognitionActive = false
                abandonTransientDuckFocus()
                onResult(null)
                onAfterSpeechFinish?.invoke()
                return@launch
            }

            destroySpeechRecognizerOnMain()

            var lastPartial = ""
            var delivered = false
            fun deliver(text: String?) {
                if (delivered) return
                delivered = true
                speechRecognitionActive = false
                destroySpeechRecognizerOnMain()
                abandonTransientDuckFocus()
                onResult(text?.trim()?.takeIf { it.isNotBlank() })
                onAfterSpeechFinish?.invoke()
            }

            val recognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }.getOrNull()
            if (recognizer == null) {
                deliver(null)
                return@launch
            }

            speechRecognizer = recognizer
            recognizer.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotBlank()) lastPartial = partial
                    }

                    override fun onResults(results: Bundle?) {
                        val best = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                            .ifBlank { lastPartial }
                        deliver(best)
                    }

                    override fun onError(error: Int) {
                        deliver(lastPartial.takeIf { it.isNotBlank() })
                    }
                },
            )

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "it-IT")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
            }

            runCatching {
                recognizer.startListening(intent)
            }.onFailure {
                deliver(null)
            }
        }
    }

    private fun startNativeSpeechRecognition() {
        if (!hasRecordAudioPermission()) {
            scope.launch {
                connector.send(
                    AutoMessage.VoiceTranscript(
                        text = "",
                        isFinal = true,
                        error = "Permesso microfono (RECORD_AUDIO) non concesso su AutoDrive Telefono.",
                    ),
                )
            }
            return
        }

        // Pause music + request exclusive transient focus so background audio is muted while listening.
        onBeforeSpeechStart?.invoke()
        pauseMusicIfPlaying()
        requestTransientExclusiveFocus()
        speechRecognitionActive = true
        stopStreaming()

        scope.launch(Dispatchers.Main) {
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                speechRecognitionActive = false
                abandonTransientDuckFocus()
                resumeMusicIfPaused()
                scope.launch {
                    connector.send(
                        AutoMessage.VoiceTranscript(
                            text = "",
                            isFinal = true,
                            error = "Riconoscimento vocale Android non disponibile sul telefono.",
                        ),
                    )
                }
                resumeWakeStreamIfRequested()
                onAfterSpeechFinish?.invoke()
                return@launch
            }

            destroySpeechRecognizerOnMain()

            var lastPartial = ""
            var deliveredFinal = false

            val recognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }.getOrNull()

            if (recognizer == null) {
                speechRecognitionActive = false
                abandonTransientDuckFocus()
                resumeMusicIfPaused()
                DiagnosticLogger.logError("SPEECH", "createSpeechRecognizer ha restituito null")
                playSpeechErrorTone()
                scope.launch {
                    connector.send(
                        AutoMessage.VoiceTranscript(
                            text = "",
                            isFinal = true,
                            error = "Impossibile avviare il microfono sullo smartphone.",
                        ),
                    )
                }
                resumeWakeStreamIfRequested()
                onAfterSpeechFinish?.invoke()
                return@launch
            }

            speechRecognizer = recognizer
            recognizer.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (partial.isNotBlank()) {
                            lastPartial = partial
                            scope.launch {
                                connector.send(
                                    AutoMessage.VoiceTranscript(
                                        text = partial,
                                        isFinal = false,
                                    ),
                                )
                            }
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (deliveredFinal) return
                        deliveredFinal = true
                        val best = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                            .ifBlank { lastPartial }

                        destroySpeechRecognizerOnMain()
                        speechRecognitionActive = false
                        abandonTransientDuckFocus()
                        resumeMusicIfPaused()
                        scope.launch {
                            connector.send(
                                AutoMessage.VoiceTranscript(
                                    text = best,
                                    isFinal = true,
                                ),
                            )
                        }
                        resumeWakeStreamIfRequested()
                        onAfterSpeechFinish?.invoke()
                    }

                    override fun onError(error: Int) {
                        if (deliveredFinal) return
                        deliveredFinal = true
                        destroySpeechRecognizerOnMain()
                        speechRecognitionActive = false
                        abandonTransientDuckFocus()
                        resumeMusicIfPaused()

                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                            error == SpeechRecognizer.ERROR_CLIENT ||
                            error == SpeechRecognizer.ERROR_AUDIO
                        ) {
                            DiagnosticLogger.logError(
                                "SPEECH",
                                "Errore SpeechRecognizer in background/schermo bloccato: code=$error (${mapSpeechError(error)})",
                            )
                            playSpeechErrorTone()
                        }

                        val fallbackText = lastPartial.trim()
                        val errMsg = if (fallbackText.isBlank()) mapSpeechError(error) else null
                        scope.launch {
                            connector.send(
                                AutoMessage.VoiceTranscript(
                                    text = fallbackText,
                                    isFinal = true,
                                    error = errMsg,
                                ),
                            )
                        }
                        resumeWakeStreamIfRequested()
                        onAfterSpeechFinish?.invoke()
                    }
                },
            )

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "it-IT")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "it-IT")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            }

            runCatching {
                recognizer.startListening(intent)
            }.onFailure { err ->
                destroySpeechRecognizerOnMain()
                speechRecognitionActive = false
                abandonTransientDuckFocus()
                resumeMusicIfPaused()
                DiagnosticLogger.logError("SPEECH", "Eccezione startListening SpeechRecognizer", err)
                playSpeechErrorTone()
                scope.launch {
                    connector.send(
                        AutoMessage.VoiceTranscript(
                            text = "",
                            isFinal = true,
                            error = "Errore avvio microfono smartphone: ${err.message}",
                        ),
                    )
                }
                resumeWakeStreamIfRequested()
                onAfterSpeechFinish?.invoke()
            }
        }
    }

    private fun stopSpeechRecognizer() {
        speechRecognitionActive = false
        scope.launch(Dispatchers.Main) {
            destroySpeechRecognizerOnMain()
        }
    }

    private fun requestTransientExclusiveFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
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

    private fun pauseMusicIfPlaying() {
        runCatching {
            if (audioManager.isMusicActive) {
                pausedMusicForSpeech = true
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            } else {
                pausedMusicForSpeech = false
            }
        }
    }

    private fun resumeMusicIfPaused() {
        if (!pausedMusicForSpeech) return
        pausedMusicForSpeech = false
        runCatching {
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
            audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
        }
    }

    private fun playSpeechErrorTone() {
        runCatching {
            val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 75)
            toneGen.startTone(ToneGenerator.TONE_PROP_NACK, 220)
            scope.launch {
                delay(320L)
                runCatching { toneGen.release() }
            }
        }
    }

    private fun requestTransientDuckFocus() {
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

    private fun abandonTransientDuckFocus() {
        audioFocusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        audioFocusRequest = null
    }

    private fun destroySpeechRecognizerOnMain() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
        abandonTransientDuckFocus()
    }

    private fun resumeWakeStreamIfRequested() {
        scope.launch {
            delay(350L)
            if (wakeStreamRequested && !speechRecognitionActive && micMode == VoiceMicMode.PHONE) {
                startStreaming()
            }
        }
    }

    private fun mapSpeechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Errore audio microfono smartphone."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Permesso microfono mancante sul telefono."
        SpeechRecognizer.ERROR_NO_MATCH -> "Nessun comando vocale rilevato."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Tempo scaduto: nessun comando vocale."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Errore rete riconoscimento vocale."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Microfono smartphone occupato, riprova."
        else -> "Errore riconoscimento vocale ($code)."
    }

    @SuppressLint("MissingPermission")
    private fun startStreaming() {
        if (streamJob?.isActive == true || speechRecognitionActive) return
        if (!hasRecordAudioPermission()) return

        streamJob = scope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)

            val recorder = createAudioRecord(minBuf * 2) ?: return@launch
            val aec = if (AcousticEchoCanceler.isAvailable()) {
                runCatching { AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true } }.getOrNull()
            } else null
            val ns = if (NoiseSuppressor.isAvailable()) {
                runCatching { NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true } }.getOrNull()
            } else null
            val agc = if (AutomaticGainControl.isAvailable()) {
                runCatching { AutomaticGainControl.create(recorder.audioSessionId)?.apply { enabled = true } }.getOrNull()
            } else null

            val shortBuf = ShortArray(FRAME_SHORTS)
            val byteBuf = ByteArray(FRAME_SHORTS * 2)

            try {
                recorder.startRecording()
                while (isActive && !speechRecognitionActive && connector.state.value.wsStatus == WsClientStatus.CONNECTED) {
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue

                    val bb = ByteBuffer.wrap(byteBuf, 0, read * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (i in 0 until read) {
                        bb.putShort(shortBuf[i])
                    }
                    val b64 = Base64.encodeToString(byteBuf, 0, read * 2, Base64.NO_WRAP)
                    connector.send(AutoMessage.VoiceAudioChunk(pcmBase64 = b64))
                }
            } catch (_: Throwable) {
                // Stream stopped or interrupted.
            } finally {
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { agc?.release() }
                runCatching {
                    recorder.stop()
                    recorder.release()
                }
            }
        }
    }

    private fun stopStreaming() {
        streamJob?.cancel()
        streamJob = null
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufferBytes: Int): AudioRecord? {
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

    companion object {
        private const val SAMPLE_RATE_HZ: Int = 16_000
        private const val FRAME_SHORTS: Int = 2048
    }
}
