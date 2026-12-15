package com.autodrive.headunit.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.MediaAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HeadunitMediaUiState(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Int = 0,
    val maxVolume: Int = 15,
    val isFavorite: Boolean = false,
    val artworkBitmap: Bitmap? = null,
    val palette: AdaptivePalette = AdaptivePalette(),
    val lastSyncedAtMs: Long = 0L,
) {
    val hasActiveTrack: Boolean
        get() = title.isNotBlank() || artist.isNotBlank()
}

class HeadunitMediaRepository(
    private val server: AutoDriveServer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var lastTrackKey: String = ""

    private val _mediaState = MutableStateFlow(HeadunitMediaUiState())
    val mediaState: StateFlow<HeadunitMediaUiState> = _mediaState.asStateFlow()

    init {
        scope.launch {
            server.incomingMessages.collect { message ->
                if (message is AutoMessage.MediaState) {
                    applyIncomingMediaState(message)
                }
            }
        }
    }

    private suspend fun applyIncomingMediaState(incoming: AutoMessage.MediaState) {
        val trackKey = "${incoming.title}|${incoming.artist}|${incoming.album}"
        val trackChanged = trackKey != lastTrackKey

        var nextBitmap = _mediaState.value.artworkBitmap
        var nextPalette = _mediaState.value.palette

        val artworkBase64 = incoming.artworkBase64
        if (!artworkBase64.isNullOrBlank()) {
            val decoded = decodeBitmap(artworkBase64)
            if (decoded != null) {
                nextBitmap = decoded
                nextPalette = ArtworkPaletteExtractor.extract(decoded)
            }
        } else if (trackChanged) {
            nextBitmap = null
            nextPalette = AdaptivePalette()
        }

        lastTrackKey = trackKey

        _mediaState.update {
            HeadunitMediaUiState(
                title = incoming.title,
                artist = incoming.artist,
                album = incoming.album,
                isPlaying = incoming.isPlaying,
                positionMs = incoming.positionMs,
                durationMs = incoming.durationMs,
                volume = incoming.volume,
                maxVolume = incoming.maxVolume.coerceAtLeast(1),
                isFavorite = incoming.isFavorite,
                artworkBitmap = nextBitmap,
                palette = nextPalette,
                lastSyncedAtMs = System.currentTimeMillis(),
            )
        }
    }

    private suspend fun decodeBitmap(base64: String): Bitmap? = withContext(Dispatchers.Default) {
        runCatching {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    fun togglePlayPause() = sendCommand(MediaAction.PLAY_PAUSE)

    fun skipNext() = sendCommand(MediaAction.NEXT)

    fun skipPrevious() = sendCommand(MediaAction.PREV)

    fun volumeUp() = sendCommand(MediaAction.VOLUME_UP)

    fun volumeDown() = sendCommand(MediaAction.VOLUME_DOWN)

    fun toggleFavorite() {
        _mediaState.update { it.copy(isFavorite = !it.isFavorite) }
        sendCommand(MediaAction.TOGGLE_FAVORITE)
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        _mediaState.update {
            it.copy(
                positionMs = clamped,
                lastSyncedAtMs = System.currentTimeMillis(),
            )
        }
        scope.launch {
            server.send(
                AutoMessage.MediaCommand(
                    action = MediaAction.SEEK,
                    seekPositionMs = clamped,
                ),
            )
        }
    }

    private fun sendCommand(action: MediaAction) {
        scope.launch {
            server.send(AutoMessage.MediaCommand(action = action))
        }
    }
}
