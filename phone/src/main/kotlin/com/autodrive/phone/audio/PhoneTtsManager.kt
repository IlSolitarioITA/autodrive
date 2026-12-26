package com.autodrive.phone.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Turn-by-Turn & alert Italian Text-To-Speech manager on `:phone`.
 * Requests `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK` on `USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`
 * before speaking so Bluetooth car music smoothly ducks, and abandons focus in `onDone`/`onError`.
 */
class PhoneTtsManager(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val navAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var activeFocusRequest: AudioFocusRequest? = null

    init {
        initTts()
        scope.launch {
            connector.incomingMessages
                .filterIsInstance<AutoMessage.SpeakTts>()
                .collect { msg ->
                    speak(msg.text, msg.priority)
                }
        }
    }

    private fun initTts() {
        runCatching {
            val engine = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val current = tts ?: return@TextToSpeech
                    val res = current.setLanguage(Locale.ITALIAN)
                    current.setAudioAttributes(navAudioAttributes)
                    current.setOnUtteranceProgressListener(
                        object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) = Unit

                            override fun onDone(utteranceId: String?) {
                                abandonDuckFocus()
                            }

                            @Deprecated("Deprecated in Java")
                            override fun onError(utteranceId: String?) {
                                abandonDuckFocus()
                            }

                            override fun onError(utteranceId: String?, errorCode: Int) {
                                abandonDuckFocus()
                            }
                        },
                    )
                    ttsReady = res != TextToSpeech.LANG_MISSING_DATA &&
                        res != TextToSpeech.LANG_NOT_SUPPORTED
                } else {
                    ttsReady = false
                }
            }
            tts = engine
        }.onFailure { err ->
            DiagnosticLogger.logError("TTS", "Errore inizializzazione TextToSpeech", err)
        }
    }

    fun speak(text: String, priority: Boolean = false) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val engine = tts
        if (engine == null || !ttsReady) return

        runCatching {
            requestDuckFocus()
            val queueMode = if (priority) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val utteranceId = "autodrive_nav_${UUID.randomUUID()}"
            val result = engine.speak(clean, queueMode, null, utteranceId)
            if (result != TextToSpeech.SUCCESS) {
                abandonDuckFocus()
            }
        }.onFailure { err ->
            abandonDuckFocus()
            DiagnosticLogger.logError("TTS", "Errore riproduzione TTS", err)
        }
    }

    private fun requestDuckFocus() {
        synchronized(this) {
            if (activeFocusRequest != null) return
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(navAudioAttributes)
                .setOnAudioFocusChangeListener { }
                .build()
            activeFocusRequest = req
            runCatching { audioManager.requestAudioFocus(req) }
        }
    }

    private fun abandonDuckFocus() {
        synchronized(this) {
            val req = activeFocusRequest ?: return
            activeFocusRequest = null
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
    }

    fun shutdown() {
        abandonDuckFocus()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ttsReady = false
    }
}
