package com.autodrive.headunit.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Base64
import com.autodrive.headunit.data.HeadunitPreferences
import com.autodrive.headunit.data.VolumeControlTarget
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.MediaAction
import com.autodrive.protocol.MediaLibraryItem
import com.autodrive.protocol.MediaQueueItem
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

data class MediaLibraryUiState(
    val loading: Boolean = false,
    val appName: String = "",
    val supportsBrowsing: Boolean = false,
    val currentParentId: String? = null,
    val currentFolderTitle: String = "Libreria",
    val parentStack: List<Pair<String?, String>> = emptyList(),
    val libraryItems: List<MediaLibraryItem> = emptyList(),
    val queueItems: List<MediaQueueItem> = emptyList(),
)

class HeadunitMediaRepository(
    context: Context,
    private val server: AutoDriveServer,
    private val preferences: HeadunitPreferences,
) {
    private val appContext = context.applicationContext
    private val audioManager =
        appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var lastTrackKey: String = ""

    @Volatile
    private var volumeControlTarget: VolumeControlTarget = VolumeControlTarget.PHONE_BLUETOOTH

    @Volatile
    private var phoneVolume: Int = 8

    @Volatile
    private var phoneMaxVolume: Int = 15

    private val _mediaState = MutableStateFlow(
        HeadunitMediaUiState(
            volume = readLocalVolume(),
            maxVolume = readLocalMaxVolume(),
        ),
    )
    val mediaState: StateFlow<HeadunitMediaUiState> = _mediaState.asStateFlow()

    private val _libraryState = MutableStateFlow(MediaLibraryUiState())
    val libraryState: StateFlow<MediaLibraryUiState> = _libraryState.asStateFlow()

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == VOLUME_CHANGED_ACTION) {
                syncLocalVolumeToState()
            }
        }
    }

    private val volumeContentObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            super.onChange(selfChange)
            syncLocalVolumeToState()
        }
    }

    init {
        registerLocalVolumeObservers()

        scope.launch {
            preferences.settings.collect { settings ->
                val changed = volumeControlTarget != settings.volumeControlTarget
                volumeControlTarget = settings.volumeControlTarget
                if (changed) {
                    syncActiveVolumeToState()
                }
            }
        }

        scope.launch {
            server.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.MediaState -> applyIncomingMediaState(message)
                    is AutoMessage.VolumeState -> applyIncomingVolumeState(message)
                    is AutoMessage.MediaLibraryResponse -> applyIncomingMediaLibrary(message)
                    else -> Unit
                }
            }
        }
    }

    private fun registerLocalVolumeObservers() {
        val filter = IntentFilter(VOLUME_CHANGED_ACTION)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(volumeReceiver, filter)
            }
        }
        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.System.CONTENT_URI,
                true,
                volumeContentObserver,
            )
        }
    }

    private fun readLocalVolume(): Int {
        return runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(0)
            .coerceAtLeast(0)
    }

    private fun readLocalMaxVolume(): Int {
        return runCatching { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
            .getOrDefault(15)
            .coerceAtLeast(1)
    }

    private fun syncLocalVolumeToState() {
        val currentVol = readLocalVolume()
        val maxVol = readLocalMaxVolume()
        if (volumeControlTarget == VolumeControlTarget.LOCAL_TABLET) {
            _mediaState.update { state ->
                if (state.volume == currentVol && state.maxVolume == maxVol) {
                    state
                } else {
                    state.copy(volume = currentVol, maxVolume = maxVol)
                }
            }
        }
    }

    private fun syncActiveVolumeToState() {
        val (vol, max) = if (volumeControlTarget == VolumeControlTarget.PHONE_BLUETOOTH) {
            phoneVolume.coerceIn(0, phoneMaxVolume) to phoneMaxVolume.coerceAtLeast(1)
        } else {
            readLocalVolume() to readLocalMaxVolume()
        }
        _mediaState.update { state ->
            if (state.volume == vol && state.maxVolume == max) {
                state
            } else {
                state.copy(volume = vol, maxVolume = max)
            }
        }
    }

    private fun applyIncomingVolumeState(incoming: AutoMessage.VolumeState) {
        val max = incoming.max.coerceAtLeast(1)
        val level = incoming.level.coerceIn(0, max)
        phoneMaxVolume = max
        phoneVolume = level
        if (volumeControlTarget == VolumeControlTarget.PHONE_BLUETOOTH) {
            _mediaState.update { state ->
                if (state.volume == level && state.maxVolume == max) {
                    state
                } else {
                    state.copy(volume = level, maxVolume = max)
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
        } else if (artworkBase64 != null || trackChanged) {
            // Explicit empty string "" or track change clears stale previous artwork immediately.
            nextBitmap = null
            nextPalette = AdaptivePalette()
        }

        lastTrackKey = trackKey

        if (incoming.maxVolume > 0) {
            phoneMaxVolume = incoming.maxVolume.coerceAtLeast(1)
            phoneVolume = incoming.volume.coerceIn(0, phoneMaxVolume)
        }

        val (activeVol, activeMaxVol) = if (volumeControlTarget == VolumeControlTarget.PHONE_BLUETOOTH) {
            phoneVolume to phoneMaxVolume
        } else {
            readLocalVolume() to readLocalMaxVolume()
        }

        _mediaState.update {
            HeadunitMediaUiState(
                title = incoming.title,
                artist = incoming.artist,
                album = incoming.album,
                isPlaying = incoming.isPlaying,
                positionMs = incoming.positionMs,
                durationMs = incoming.durationMs,
                volume = activeVol,
                maxVolume = activeMaxVol,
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

    private fun applyIncomingMediaLibrary(response: AutoMessage.MediaLibraryResponse) {
        _libraryState.update { current ->
            current.copy(
                loading = false,
                appName = response.appName,
                supportsBrowsing = response.supportsBrowsing,
                currentParentId = response.parentId,
                libraryItems = response.items,
                queueItems = response.queueItems,
            )
        }
    }

    fun openMediaLibraryRoot() {
        _libraryState.update {
            it.copy(
                loading = true,
                currentParentId = null,
                currentFolderTitle = "Libreria",
                parentStack = emptyList(),
            )
        }
        scope.launch {
            server.send(AutoMessage.RequestMediaLibrary(parentId = null))
        }
    }

    fun browseLibraryFolder(mediaId: String, folderTitle: String) {
        val prev = _libraryState.value
        val updatedStack = prev.parentStack + (prev.currentParentId to prev.currentFolderTitle)
        _libraryState.update {
            it.copy(
                loading = true,
                currentParentId = mediaId,
                currentFolderTitle = folderTitle.ifBlank { "Cartella" },
                parentStack = updatedStack,
            )
        }
        scope.launch {
            server.send(AutoMessage.RequestMediaLibrary(parentId = mediaId))
        }
    }

    fun navigateLibraryBack() {
        val current = _libraryState.value
        val stack = current.parentStack
        if (stack.isEmpty()) {
            openMediaLibraryRoot()
            return
        }
        val (targetParentId, targetTitle) = stack.last()
        _libraryState.update {
            it.copy(
                loading = true,
                currentParentId = targetParentId,
                currentFolderTitle = targetTitle,
                parentStack = stack.dropLast(1),
            )
        }
        scope.launch {
            server.send(AutoMessage.RequestMediaLibrary(parentId = targetParentId))
        }
    }

    fun playLibraryItem(mediaId: String) {
        if (mediaId.isBlank()) return
        scope.launch {
            server.send(AutoMessage.PlayMediaItem(mediaId = mediaId, queueId = null))
        }
    }

    fun playQueueItem(queueId: Long, mediaId: String = "") {
        scope.launch {
            server.send(AutoMessage.PlayMediaItem(mediaId = mediaId, queueId = queueId))
        }
    }

    fun searchAndPlayMusic(query: String) {
        val clean = query.trim()
        if (clean.isBlank()) return
        scope.launch {
            server.send(AutoMessage.SearchAndPlayMusic(query = clean))
        }
    }

    fun togglePlayPause() = sendCommand(MediaAction.PLAY_PAUSE)

    fun skipNext() = sendCommand(MediaAction.NEXT)

    fun skipPrevious() = sendCommand(MediaAction.PREV)

    fun setVolume(level: Int) {
        if (volumeControlTarget == VolumeControlTarget.PHONE_BLUETOOTH) {
            val maxVol = phoneMaxVolume.coerceAtLeast(1)
            val clamped = level.coerceIn(0, maxVol)
            phoneVolume = clamped
            _mediaState.update { state ->
                if (state.volume == clamped && state.maxVolume == maxVol) {
                    state
                } else {
                    state.copy(volume = clamped, maxVolume = maxVol)
                }
            }
            scope.launch {
                server.send(AutoMessage.SetVolume(level = clamped))
            }
            return
        }

        val maxVol = readLocalMaxVolume()
        val clamped = level.coerceIn(0, maxVol)
        val before = readLocalVolume()
        if (clamped != before) {
            runCatching {
                audioManager.setStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    clamped,
                    AudioManager.FLAG_SHOW_UI,
                )
            }
            // Fallback for car headunit MCUs that ignore direct setStreamVolume calls:
            // step the volume using adjustStreamVolume with FLAG_SHOW_UI.
            val afterSet = readLocalVolume()
            if (afterSet != clamped) {
                val diff = clamped - afterSet
                val direction = if (diff > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                val steps = kotlin.math.abs(diff).coerceAtMost(maxVol)
                repeat(steps) {
                    runCatching {
                        audioManager.adjustStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            direction,
                            AudioManager.FLAG_SHOW_UI,
                        )
                    }
                }
            }
        }
        val finalVol = readLocalVolume().takeIf { it == clamped } ?: clamped
        _mediaState.update { state ->
            if (state.volume == finalVol && state.maxVolume == maxVol) {
                state
            } else {
                state.copy(volume = finalVol, maxVolume = maxVol)
            }
        }
    }

    fun volumeUp() {
        val current = if (volumeControlTarget == VolumeControlTarget.PHONE_BLUETOOTH) {
            phoneVolume
        } else {
            readLocalVolume()
        }
        setVolume(current + 1)
    }

    fun volumeDown() {
        val current = if (volumeControlTarget == VolumeControlTarget.PHONE_BLUETOOTH) {
            phoneVolume
        } else {
            readLocalVolume()
        }
        setVolume(current - 1)
    }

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

    companion object {
        private const val VOLUME_CHANGED_ACTION: String = "android.media.VOLUME_CHANGED_ACTION"
    }
}
