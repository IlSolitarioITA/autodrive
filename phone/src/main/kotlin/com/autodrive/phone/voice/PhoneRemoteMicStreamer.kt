package com.autodrive.phone.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import androidx.core.content.ContextCompat
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Fallback remote microphone streamer on `:phone`.
 * Activated automatically by `:headunit` via [AutoMessage.VoiceMicControl] if the car tablet's
 * MCU microphone returns zero amplitude for 3 consecutive seconds.
 */
class PhoneRemoteMicStreamer(
    context: Context,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var streamJob: Job? = null

    init {
        scope.launch {
            connector.incomingMessages.collect { message ->
                if (message is AutoMessage.VoiceMicControl) {
                    if (message.active) {
                        startStreaming()
                    } else {
                        stopStreaming()
                    }
                }
            }
        }
        scope.launch {
            connector.state.collect { state ->
                if (state.wsStatus != WsClientStatus.CONNECTED) {
                    stopStreaming()
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startStreaming() {
        if (streamJob?.isActive == true) return
        if (ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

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
                while (isActive && connector.state.value.wsStatus == WsClientStatus.CONNECTED) {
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
