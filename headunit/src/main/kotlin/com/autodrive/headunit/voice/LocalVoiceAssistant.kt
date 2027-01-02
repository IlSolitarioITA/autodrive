package com.autodrive.headunit.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import com.autodrive.headunit.data.HeadunitPreferences
import com.autodrive.headunit.diagnostics.DiagnosticLogger
import com.autodrive.headunit.media.HeadunitMediaRepository
import com.autodrive.headunit.navigation.FavoritesRepository
import com.autodrive.headunit.navigation.GoogleMapsLauncher
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.protocol.AutoMessage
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
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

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
    val modelReady: Boolean = true,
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

/**
 * Unified tap-to-speak voice assistant on `:headunit`.
 * Delegates speech recognition to Google `SpeechRecognizer` on `:phone` via WebSocket
 * (`TriggerVoiceCommand` -> `VoiceTranscript`) and executes parsed commands + Italian TTS feedback.
 */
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

    @Volatile
    private var ttsReady: Boolean = false
    private var textToSpeech: TextToSpeech? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    private var commandListenJob: Job? = null
    private var autoHideJob: Job? = null

    private val _state = MutableStateFlow(VoiceAssistantState())
    val state: StateFlow<VoiceAssistantState> = _state.asStateFlow()

    init {
        initTts()
        _state.update { it.copy(status = VoiceStatus.IDLE, wakeWordEnabled = false, modelReady = true) }
        scope.launch {
            server.incomingMessages
                .filterIsInstance<AutoMessage.WakeWordTriggered>()
                .collect {
                    startListeningFromRemoteWakeWord()
                }
        }
    }

    private fun startListeningFromRemoteWakeWord() {
        commandListenJob?.cancel()
        autoHideJob?.cancel()
        commandListenJob = scope.launch {
            runPhoneSpeechRecognizerCapture(sendTriggerToPhone = false)
        }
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

    fun setWakeWordEnabled(@Suppress("UNUSED_PARAMETER") enabled: Boolean) {
        scope.launch {
            preferences.saveWakeWordEnabled(false)
        }
    }

    fun startCommandListening() {
        commandListenJob?.cancel()
        autoHideJob?.cancel()

        if (server.connectionState.value.status != ServerStatus.CONNECTED) {
            _state.update {
                it.copy(
                    status = VoiceStatus.ERROR,
                    errorMessage = "Collega lo smartphone per usare l'assistente vocale.",
                )
            }
            scheduleOverlayAutoHide()
            return
        }

        commandListenJob = scope.launch {
            runPhoneSpeechRecognizerCapture()
        }
    }

    fun stopListening() {
        commandListenJob?.cancel()
        commandListenJob = null
        abandonAudioFocus()
        _state.update {
            it.copy(
                status = VoiceStatus.IDLE,
                amplitude = 0f,
            )
        }
    }

    fun shutdown() {
        commandListenJob?.cancel()
        autoHideJob?.cancel()
        abandonAudioFocus()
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

    private suspend fun runPhoneSpeechRecognizerCapture(sendTriggerToPhone: Boolean = true) {
        // Music pause/resume is orchestrated centrally by :phone's finishVoiceSession() so both sides never double-toggle.
        requestDuckAudioFocus()

        _state.update {
            it.copy(
                status = VoiceStatus.LISTENING,
                liveTranscript = "",
                lastConfirmation = "",
                amplitude = 0.25f,
                errorMessage = null,
            )
        }

        if (sendTriggerToPhone) {
            server.send(AutoMessage.TriggerVoiceCommand(timestamp = System.currentTimeMillis()))
        }

        var finalTranscript = ""
        var remoteError: String? = null
        var handledByPhone = false
        var phoneConfirmation: String? = null

        try {
            withTimeoutOrNull(PHONE_SPEECH_LISTEN_TIMEOUT_MS) {
                server.incomingMessages
                    .filterIsInstance<AutoMessage.VoiceTranscript>()
                    .collect { transcript ->
                        if (transcript.isFinal) {
                            finalTranscript = transcript.text.trim()
                            remoteError = transcript.error
                            handledByPhone = transcript.handledByPhone
                            phoneConfirmation = transcript.confirmationText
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
            DiagnosticLogger.logError("VOICE", remoteError!!)
            abandonAudioFocus()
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

        if (handledByPhone) {
            abandonAudioFocus()
            _state.update {
                it.copy(
                    status = VoiceStatus.SPEAKING_CONFIRMATION,
                    liveTranscript = finalTranscript,
                    lastConfirmation = phoneConfirmation?.takeIf { c -> c.isNotBlank() } ?: finalTranscript,
                    amplitude = 0f,
                )
            }
            scheduleOverlayAutoHide()
            return
        }

        _state.update { it.copy(status = VoiceStatus.PROCESSING, amplitude = 0f) }
        val intent = VoiceCommandParser.parse(finalTranscript)
        executeIntent(finalTranscript, intent, pausedMusicBefore = false)
    }

    private fun executeIntent(
        transcript: String,
        intent: VoiceIntent,
        pausedMusicBefore: Boolean,
    ) {
        var confirmation = intent.spokenConfirmation
        var shouldResumeMusic = true
        var phoneHandlesTts = false

        when (intent) {
            is VoiceIntent.Media -> {
                when (intent.command.action) {
                    MediaAction.NEXT -> mediaRepository.skipNext()
                    MediaAction.PREV -> mediaRepository.skipPrevious()
                    MediaAction.PLAY_PAUSE -> {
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
                shouldResumeMusic = false
            }

            is VoiceIntent.CallContact -> {
                shouldResumeMusic = false
                phoneHandlesTts = true
                scope.launch {
                    server.send(AutoMessage.VoiceCallContact(contactName = intent.contactName))
                }
            }

            is VoiceIntent.SendWhatsApp -> {
                phoneHandlesTts = true
                scope.launch {
                    server.send(
                        AutoMessage.VoiceSendWhatsApp(
                            recipientName = intent.recipientName,
                            messageText = intent.messageText,
                        ),
                    )
                }
            }

            is VoiceIntent.VoiceNavigateInstant -> {
                phoneHandlesTts = true
                val nav = mapsLauncher.state.value
                scope.launch {
                    server.send(
                        AutoMessage.VoiceNavigateDestination(
                            query = intent.destination,
                            fromLat = nav.currentLat,
                            fromLon = nav.currentLon,
                            headingDegrees = nav.phoneGpsFix?.bearing,
                        ),
                    )
                }
            }

            is VoiceIntent.SearchPoiAlongRoute -> {
                mapsLauncher.searchPoiAlongRoute(intent.category)
            }

            is VoiceIntent.ShareEtaWhatsApp -> {
                phoneHandlesTts = true
                val active = mapsLauncher.state.value.activeRoute
                scope.launch {
                    server.send(
                        AutoMessage.VoiceShareEtaWhatsApp(
                            recipientName = intent.recipientName,
                            destinationLabel = active?.destinationLabel,
                            remainingDurationSeconds = active?.remainingDurationSeconds,
                        ),
                    )
                }
            }

            is VoiceIntent.VolumeHandledByPhone -> {
                // Already applied on headunit via AutoMessage.VoiceVolumeCommand from :phone; keep brief visual confirmation without TTS overlap.
                phoneHandlesTts = true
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

        if (!phoneHandlesTts) {
            speakItalian(confirmation)
        }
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
                    status = VoiceStatus.IDLE,
                    amplitude = 0f,
                    errorMessage = null,
                )
            }
        }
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

    companion object {
        private const val PHONE_SPEECH_LISTEN_TIMEOUT_MS: Long = 10_000L
    }
}
