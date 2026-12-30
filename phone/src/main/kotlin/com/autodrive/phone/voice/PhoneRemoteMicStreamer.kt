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
import com.autodrive.phone.media.MediaBridgeListener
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
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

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
    private var voiceWatchdogJob: Job? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val voiceSessionFinished = AtomicBoolean(true)

    @Volatile
    private var micMode: VoiceMicMode = VoiceMicMode.PHONE

    @Volatile
    private var wakeStreamRequested: Boolean = false

    @Volatile
    private var speechRecognitionActive: Boolean = false

    @Volatile
    private var wasMusicPlayingBeforeVoice: Boolean = false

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
            onAfterSpeechFinish?.invoke()
            return
        }

        // Capture real MediaController playback state BEFORE pausing, then pause music + request exclusive focus.
        voiceSessionFinished.set(false)
        onBeforeSpeechStart?.invoke()
        wasMusicPlayingBeforeVoice = MediaBridgeListener.isActiveMediaPlaying() ||
            runCatching { audioManager.isMusicActive }.getOrDefault(false)
        if (wasMusicPlayingBeforeVoice) {
            pauseMusicForVoice()
        }
        requestTransientExclusiveFocus()
        speechRecognitionActive = true
        stopStreaming()

        // 10-second watchdog: if SpeechRecognizer hangs without calling onResults/onError,
        // force clean teardown so music resumes and OpenWakeWordManager always restarts.
        voiceWatchdogJob?.cancel()
        voiceWatchdogJob = scope.launch {
            delay(VOICE_SESSION_WATCHDOG_MS)
            if (!voiceSessionFinished.get()) {
                DiagnosticLogger.logError("SPEECH", "Watchdog 10s scaduto: chiusura forzata sessione vocale")
                connector.send(
                    AutoMessage.VoiceTranscript(
                        text = "",
                        isFinal = true,
                        error = "Timeout microfono: riprova.",
                    ),
                )
                finishVoiceSession(shouldResumeMusic = true)
            }
        }

        scope.launch(Dispatchers.Main) {
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                scope.launch {
                    connector.send(
                        AutoMessage.VoiceTranscript(
                            text = "",
                            isFinal = true,
                            error = "Riconoscimento vocale Android non disponibile sul telefono.",
                        ),
                    )
                }
                finishVoiceSession(shouldResumeMusic = true)
                return@launch
            }

            destroySpeechRecognizerOnMain()

            var lastPartial = ""

            val recognizer = runCatching {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            }.getOrNull()

            if (recognizer == null) {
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
                finishVoiceSession(shouldResumeMusic = true)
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
                        if (voiceSessionFinished.get()) return
                        val best = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                            .ifBlank { lastPartial }

                        val shouldResume = dispatchLocalPhoneVoiceAction(best)

                        scope.launch {
                            connector.send(
                                AutoMessage.VoiceTranscript(
                                    text = best,
                                    isFinal = true,
                                ),
                            )
                        }
                        finishVoiceSession(shouldResumeMusic = shouldResume)
                    }

                    override fun onError(error: Int) {
                        if (voiceSessionFinished.get()) return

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
                        val shouldResume = if (fallbackText.isNotBlank()) {
                            dispatchLocalPhoneVoiceAction(fallbackText)
                        } else {
                            true
                        }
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
                        finishVoiceSession(shouldResumeMusic = shouldResume)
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
                finishVoiceSession(shouldResumeMusic = true)
            }
        }
    }

    /**
     * Centralized, idempotent voice session teardown:
     * 1. Cancels watchdog & destroys SpeechRecognizer on Main Thread.
     * 2. Always abandons AudioFocus so Android frees the audio channel immediately.
     * 3. After 350ms, resumes music via MediaController if it was playing before voice and user didn't say pause/stop.
     * 4. Signals OpenWakeWordManager to cleanly restart (with fresh buffers + AudioRecord).
     */
    private fun finishVoiceSession(shouldResumeMusic: Boolean) {
        if (!voiceSessionFinished.compareAndSet(false, true)) return

        voiceWatchdogJob?.cancel()
        voiceWatchdogJob = null
        speechRecognitionActive = false
        val resumeAfter = wasMusicPlayingBeforeVoice && shouldResumeMusic
        wasMusicPlayingBeforeVoice = false

        scope.launch(Dispatchers.Main) {
            destroySpeechRecognizerOnMain()
        }
        abandonTransientDuckFocus()

        scope.launch {
            if (resumeAfter) {
                delay(RESUME_MUSIC_DELAY_MS)
                resumeMusicAfterVoice()
            }
            resumeWakeStreamIfRequested()
            onAfterSpeechFinish?.invoke()
        }
    }

    /**
     * Dispatches phone-side voice actions (volume, track skip next/prev, 2-level music search)
     * and returns whether `finishVoiceSession` should resume the previously paused track.
     */
    private fun dispatchLocalPhoneVoiceAction(raw: String): Boolean {
        val norm = normalizeVoiceText(raw)
        if (norm.isBlank()) return true

        // 1. Volume commands -> send VoiceVolumeCommand to :headunit, resume music normally.
        parseItalianVolumeCommand(norm)?.let { volumeCmd ->
            scope.launch { connector.send(volumeCmd) }
            return true
        }

        // 2. Pause / Stop commands -> do NOT resume music after voice session.
        if (isPauseOrStopCommand(norm)) {
            return false
        }

        // 3. Track skip NEXT ("prossima canzone", "cambia canzone", "avanti", "salta", "brano successivo")
        if (isSkipNextCommand(norm)) {
            scope.launch {
                delay(200L)
                MediaBridgeListener.skipToNextActiveMedia()
            }
            // Let skipToNext start the new track cleanly; if it wasn't playing, resume after 350ms ensures playback.
            return true
        }

        // 4. Track skip PREVIOUS ("canzone precedente", "torna indietro", "brano precedente", "ricomincia")
        if (isSkipPreviousCommand(norm)) {
            scope.launch {
                delay(200L)
                MediaBridgeListener.skipToPreviousActiveMedia()
            }
            return true
        }

        // 5. Dedicated Playlist playback ("metti la playlist ...", "riproduci la playlist ...", "playlist ...")
        // Supports spoken Italian emoji names (e.g. "cuore giallo" -> 💛).
        extractVoicePlaylistQuery(norm)?.let { playlistName ->
            scope.launch {
                delay(200L)
                MediaBridgeListener.searchAndPlayPlaylistFromVoice(playlistName)
            }
            // Leave the newly started playlist playing without sending a duplicate play().
            return false
        }

        // 6. Two-level intelligent music search ("metti ...", "riproduci ...", "fai partire ...", "cerca canzone ...")
        extractVoiceMusicSearchQuery(norm)?.let { songQuery ->
            scope.launch {
                delay(200L)
                MediaBridgeListener.searchAndPlayMusicFromVoice(songQuery)
            }
            // Do NOT send a duplicate play() on the old track that could interrupt the newly searched song.
            return false
        }

        return true
    }

    private fun isSkipNextCommand(norm: String): Boolean {
        return norm == "avanti" ||
            norm == "salta" ||
            norm.contains("prossima canzone") ||
            norm.contains("cambia canzone") ||
            norm.contains("canzone successiva") ||
            norm.contains("brano successivo") ||
            norm.contains("salta canzone") ||
            norm.contains("salta brano")
    }

    private fun isSkipPreviousCommand(norm: String): Boolean {
        return norm == "indietro" ||
            norm == "ricomincia" ||
            norm.contains("canzone precedente") ||
            norm.contains("torna indietro") ||
            norm.contains("brano precedente") ||
            norm.contains("ricomincia canzone") ||
            norm.contains("ricomincia brano")
    }

    private fun extractVoicePlaylistQuery(norm: String): String? {
        val prefixes = listOf(
            "fai partire la playlist ",
            "fai partire playlist ",
            "riproduci la playlist ",
            "riproduci playlist ",
            "metti la playlist ",
            "metti playlist ",
            "avvia la playlist ",
            "avvia playlist ",
            "cerca la playlist ",
            "cerca playlist ",
            "playlist ",
        )
        for (prefix in prefixes) {
            val idx = norm.indexOf(prefix)
            if (idx >= 0) {
                val name = norm.substring(idx + prefix.length).trim()
                if (name.isNotEmpty()) {
                    return name
                }
            }
        }
        return null
    }

    private fun extractVoiceMusicSearchQuery(norm: String): String? {
        val prefixes = listOf(
            "cerca la canzone ",
            "cerca canzone ",
            "fai partire la canzone ",
            "fai partire il brano ",
            "fai partire ",
            "metti la canzone ",
            "riproduci la canzone ",
            "metti il brano ",
            "riproduci il brano ",
            "metti su ",
            "riproduci ",
            "suona ",
            "metti ",
        )
        for (prefix in prefixes) {
            val idx = norm.indexOf(prefix)
            if (idx >= 0) {
                val query = norm.substring(idx + prefix.length).trim()
                if (query.isNotEmpty() &&
                    query != "in pausa" &&
                    query != "mi piace" &&
                    query != "muto" &&
                    !query.startsWith("il volume") &&
                    !query.startsWith("volume")
                ) {
                    return query
                }
            }
        }
        return null
    }

    private fun isPauseOrStopCommand(norm: String): Boolean {
        if (norm.isBlank()) return false
        return norm == "pausa" ||
            norm == "stop" ||
            norm.contains("metti in pausa") ||
            norm.contains("ferma musica") ||
            norm.contains("ferma la musica") ||
            norm.contains("stop musica")
    }

    private fun parseItalianVolumeCommand(raw: String): AutoMessage.VoiceVolumeCommand? {
        val norm = normalizeVoiceText(raw)
        if (norm.isBlank()) return null

        // Explicit numeric level: "volume al 20", "metti il volume a 15", "imposta volume 50 percento"
        val setMatch = Regex("""(?:volume|imposta\s+volume|metti\s+(?:il\s+)?volume)\s+(?:a|al)?\s*(\d{1,3})\s*(percento|per\s+cento|%)?""")
            .find(norm)
        if (setMatch != null) {
            val number = setMatch.groupValues[1].toIntOrNull()
            if (number != null) {
                val isPercent = setMatch.groupValues[2].isNotBlank() || norm.contains("percento") || norm.contains("%")
                return AutoMessage.VoiceVolumeCommand(action = "SET", value = number, isPercent = isPercent)
            }
        }

        if (norm.contains("volume al massimo") || norm.contains("volume massimo") || norm.contains("al massimo il volume")) {
            return AutoMessage.VoiceVolumeCommand(action = "MAX")
        }
        if (norm == "muta" || norm == "silenzia" || norm.contains("togli l audio") || norm.contains("togli audio") || norm.contains("metti muto")) {
            return AutoMessage.VoiceVolumeCommand(action = "MUTE")
        }
        if (norm.contains("riattiva l audio") || norm.contains("riattiva audio") || norm.contains("togli il muto") || norm.contains("togli muto")) {
            return AutoMessage.VoiceVolumeCommand(action = "UNMUTE")
        }
        if (norm.contains("alza il volume") || norm.contains("alza volume") || norm.contains("alza un po il volume") ||
            norm.contains("volume su") || norm == "piu alto"
        ) {
            return AutoMessage.VoiceVolumeCommand(action = "UP")
        }
        if (norm.contains("abbassa il volume") || norm.contains("abbassa volume") ||
            norm.contains("volume giu") || norm == "meno alto"
        ) {
            return AutoMessage.VoiceVolumeCommand(action = "DOWN")
        }
        return null
    }

    private fun normalizeVoiceText(raw: String): String {
        val decomposed = Normalizer.normalize(raw.lowercase(Locale.ITALIAN), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace("'", " ")
            .replace(Regex("[^a-z0-9%\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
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

    private fun pauseMusicForVoice() {
        if (!MediaBridgeListener.pauseActiveMedia()) {
            runCatching {
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            }
        }
    }

    private fun resumeMusicAfterVoice() {
        if (!MediaBridgeListener.playActiveMedia()) {
            runCatching {
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
            }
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
        private const val RESUME_MUSIC_DELAY_MS: Long = 350L
        private const val VOICE_SESSION_WATCHDOG_MS: Long = 10_000L
    }
}
