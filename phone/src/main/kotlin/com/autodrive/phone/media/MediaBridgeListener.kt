package com.autodrive.phone.media

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.SearchManager
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.support.v4.media.MediaBrowserCompat
import android.util.Base64
import com.autodrive.phone.PhoneRuntime
import com.autodrive.phone.data.PhoneSettings
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.phone.service.CompanionForegroundService
import com.autodrive.phone.voice.EmojiVoiceMapper
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.MediaAction
import com.autodrive.protocol.MediaLibraryItem
import com.autodrive.protocol.MediaQueueItem
import com.autodrive.protocol.NotificationActionType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MediaBridgeListener :
    NotificationListenerService(),
    MediaSessionManager.OnActiveSessionsChangedListener {

    private data class CachedNotificationReply(
        val key: String,
        val actionIntent: PendingIntent?,
        val remoteInput: RemoteInput?,
        val timestamp: Long,
    )

    private data class IndexedTrack(
        val mediaId: String,
        val title: String,
        val artist: String,
    )

    private data class IndexedPlaylist(
        val mediaId: String,
        val title: String,
        val isPlayable: Boolean,
        val isBrowsable: Boolean,
    )

    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private lateinit var runtime: PhoneRuntime
    private lateinit var audioManager: AudioManager
    private lateinit var mediaSessionManager: MediaSessionManager
    private lateinit var lyricsRepository: LyricsRepository

    @Volatile
    private var lastLyricsTrackKey: String = ""
    private var lyricsFetchJob: Job? = null

    private var activeController: MediaController? = null
    private var volumeReceiverRegistered: Boolean = false
    private var bluetoothReceiverRegistered: Boolean = false
    private var audioDeviceCallbackRegistered: Boolean = false
    private var recoveryFocusRequest: AudioFocusRequest? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var audioHijackedByOtherBt: Boolean = false

    @Volatile
    private var activeOtherBtDeviceName: String? = null
    private var mediaBrowser: MediaBrowserCompat? = null
    private var mediaBrowserPackage: String? = null
    private val indexedLibraryTracks = CopyOnWriteArrayList<IndexedTrack>()
    private val indexedPlaylists = CopyOnWriteArrayList<IndexedPlaylist>()
    private val nonEmptyBrowsableIds = ConcurrentHashMap.newKeySet<String>()
    private val emptyOrFailedBrowsableIds = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var indexedPackageName: String = ""
    private var libraryIndexJob: Job? = null

    @Volatile
    private var allowedPackages: Set<String> = PhoneSettings.DEFAULT_NOTIFICATION_PACKAGES

    @Volatile
    private var autoPlayMusicEnabled: Boolean = false

    @Volatile
    private var autoPlayTriggeredForSession: Boolean = false

    private var autoPlayJob: Job? = null

    private val cachedReplies = ConcurrentHashMap<String, CachedNotificationReply>()

    private data class CachedChatMessage(
        val key: String,
        val appName: String,
        val sender: String,
        val text: String,
        val actionIntent: PendingIntent?,
        val remoteInput: RemoteInput?,
        val cachedAtMs: Long,
    )

    private val cachedChatMessages = ConcurrentHashMap<String, CachedChatMessage>()

    @Volatile
    private var lastTitle: String = ""

    @Volatile
    private var lastArtworkHash: Long = 0L

    @Volatile
    private var lastSentArtworkHash: Long = 0L

    @Volatile
    private var cachedArtworkBase64: String? = null

    private var artworkRecheckJob: Job? = null
    private var trackChangeRecheckJob: Job? = null
    private var positionHeartbeatJob: Job? = null

    @Volatile
    private var localFavoriteOverride: Boolean? = null

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            pushCurrentMediaState(forceIncludeArtwork = false)
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            localFavoriteOverride = null
            pushCurrentMediaState(forceIncludeArtwork = false)
        }

        override fun onAudioInfoChanged(info: MediaController.PlaybackInfo) {
            pushCurrentMediaState(forceIncludeArtwork = false)
        }

        override fun onSessionDestroyed() {
            detachController()
            refreshActiveSessions()
        }
    }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == VOLUME_CHANGED_ACTION) {
                pushCurrentMediaState(forceIncludeArtwork = false)
            }
        }
    }

    /**
     * Dynamic Bluetooth receiver hosted inside the OS-kept-alive NotificationListenerService.
     * Bypasses Samsung/OEM background wake restrictions so car BT ignition triggers auto-connect reliably.
     */
    private val carBluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            val btDevice: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }

            val carBtPrefs = runtime.carBluetoothPrefs
            val isTargetCarDevice = carBtPrefs.matchesTargetDevice(btDevice)
            val wsConnected = runtime.connector.state.value.wsStatus == WsClientStatus.CONNECTED

            // Handle Bluetooth A2DP active device switch (multi-device BT conflict during active car session)
            if (action == ACTION_A2DP_ACTIVE_DEVICE_CHANGED) {
                if (wsConnected && carBtPrefs.state.value.selectedDevices.isNotEmpty()) {
                    if (btDevice != null && !isTargetCarDevice) {
                        val otherName = runCatching { btDevice.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Altro BT"
                        handleAudioHijackedByOtherBt(otherName)
                    } else if (audioHijackedByOtherBt && (btDevice == null || isTargetCarDevice)) {
                        scope.launch { performPhoneAudioRecovery(reason = "a2dp_returned_to_car") }
                    }
                }
                return
            }

            val isConnectedEvent = when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> true
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                -> intent.getIntExtra(
                    BluetoothProfile.EXTRA_STATE,
                    BluetoothProfile.STATE_DISCONNECTED,
                ) == BluetoothProfile.STATE_CONNECTED
                else -> false
            }
            val isDisconnectedEvent = when (action) {
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> true
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED,
                -> intent.getIntExtra(
                    BluetoothProfile.EXTRA_STATE,
                    BluetoothProfile.STATE_DISCONNECTED,
                ) == BluetoothProfile.STATE_DISCONNECTED
                else -> false
            }
            if (!isConnectedEvent && !isDisconnectedEvent) return

            // Non-car Bluetooth device connected/disconnected during an active AutoDrive session:
            // NEVER tear down WebSocket/GPS — pause cleanly on hijack and auto-recover on disconnect.
            if (!isTargetCarDevice) {
                if (wsConnected && btDevice != null && carBtPrefs.state.value.selectedDevices.isNotEmpty()) {
                    val otherName = runCatching { btDevice.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Altro BT"
                    if (isConnectedEvent && action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) {
                        handleAudioHijackedByOtherBt(otherName)
                    } else if (isDisconnectedEvent && audioHijackedByOtherBt) {
                        scope.launch { performPhoneAudioRecovery(reason = "other_bt_disconnected") }
                    }
                }
                return
            }

            if (!carBtPrefs.state.value.autoTriggerEnabled) return

            if (isConnectedEvent) {
                carBtPrefs.setLastKnownTargetConnected(true)
                carBtPrefs.recordBtEvent("BT connesso", "Avvio riconnessione rapida...")
                CompanionForegroundService.startAutoConnect(applicationContext)
                maybeTriggerAutoPlayForSession()
            } else {
                carBtPrefs.setLastKnownTargetConnected(false)
                carBtPrefs.recordBtEvent("BT disconnesso", "In attesa del Bluetooth auto")
                resetAutoPlaySession()
                runCatching { runtime.parkingLocationStore.saveCurrentParkingLocation() }
                CompanionForegroundService.stopAutoConnect(applicationContext)
            }
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            val wsConnected = runtime.connector.state.value.wsStatus == WsClientStatus.CONNECTED
            val selectedCars = runtime.carBluetoothPrefs.state.value.selectedDevices
            if (!wsConnected || selectedCars.isEmpty()) return

            val addedA2dp = addedDevices.orEmpty().firstOrNull {
                it.isSink && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            } ?: return
            val devName = addedA2dp.productName?.toString()?.trim().orEmpty()
            val matchesCar = selectedCars.any { car ->
                car.name.isNotBlank() && devName.equals(car.name, ignoreCase = true)
            }
            if (devName.isNotBlank() && !matchesCar) {
                handleAudioHijackedByOtherBt(devName)
            }
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (!audioHijackedByOtherBt) return
            val removedA2dp = removedDevices.orEmpty().any {
                it.isSink && it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
            }
            if (removedA2dp) {
                scope.launch { performPhoneAudioRecovery(reason = "other_a2dp_removed") }
            }
        }
    }

    private fun handleAudioHijackedByOtherBt(deviceName: String) {
        if (audioHijackedByOtherBt && activeOtherBtDeviceName == deviceName) return
        audioHijackedByOtherBt = true
        activeOtherBtDeviceName = deviceName
        runCatching { activeController?.transportControls?.pause() }
        scope.launch {
            runtime.connector.send(
                AutoMessage.AudioRouteState(
                    isCarAudioActive = false,
                    activeDeviceName = deviceName,
                ),
            )
        }
    }

    private suspend fun performPhoneAudioRecovery(reason: String) {
        try {
            // 1. Abandon any stale AudioFocus and briefly acquire AUDIOFOCUS_GAIN on STREAM_MUSIC.
            recoveryFocusRequest?.let { prev ->
                runCatching { audioManager.abandonAudioFocusRequest(prev) }
            }
            val gainReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .build()
            recoveryFocusRequest = gainReq
            runCatching { audioManager.requestAudioFocus(gainReq) }
            delay(250L)
            runCatching { audioManager.abandonAudioFocusRequest(gainReq) }
            recoveryFocusRequest = null

            // 2. Cleanly refresh active media session state without blocking Main Thread.
            audioHijackedByOtherBt = false
            activeOtherBtDeviceName = null
            val carName = runtime.carBluetoothPrefs.state.value.selectedDevices.firstOrNull()?.name
            runtime.connector.send(
                AutoMessage.AudioRouteState(
                    isCarAudioActive = true,
                    activeDeviceName = carName,
                ),
            )
            // 3. Instruct :headunit to wake the MCU A2DP audio channel cleanly.
            runtime.connector.send(AutoMessage.TriggerMcuAudioRecovery(reason = reason))
            pushCurrentMediaState(forceIncludeArtwork = false)
        } catch (t: Throwable) {
            DiagnosticLogger.logError("AUDIO_RECOVERY", "Errore ripristino audio BT ($reason)", t)
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        runtime = PhoneRuntime.getInstance(applicationContext)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        mediaSessionManager =
            getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        lyricsRepository = LyricsRepository(applicationContext, runtime.connector)

        registerCarBluetoothReceiver()
        registerAudioDeviceCallback()
        observeAllowedPackages()
        observeIncomingCommands()
        observeWebSocketReconnects()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        _listenerConnected.value = true
        registerVolumeReceiver()
        registerMediaSessionListener()
        refreshActiveSessions()
    }

    override fun onListenerDisconnected() {
        _listenerConnected.value = false
        unregisterMediaSessionListener()
        unregisterVolumeReceiver()
        disconnectMediaBrowser()
        detachController()
        cachedReplies.clear()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (activeInstance === this) activeInstance = null
        _listenerConnected.value = false
        unregisterCarBluetoothReceiver()
        unregisterAudioDeviceCallback()
        unregisterMediaSessionListener()
        unregisterVolumeReceiver()
        disconnectMediaBrowser()
        detachController()
        cachedReplies.clear()
        scope.cancel()
        super.onDestroy()
    }

    override fun onActiveSessionsChanged(controllers: MutableList<MediaController>?) {
        selectController(controllers.orEmpty())
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == applicationContext.packageName) return

        val notification = sbn.notification ?: return
        val flags = notification.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val isCall = notification.category == Notification.CATEGORY_CALL
        val isMediaNotif = runCatching {
            notification.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true ||
                (activeController != null && pkg == activeController?.packageName && sbn.isOngoing)
        }.getOrDefault(false)
        if (isMediaNotif) {
            pushCurrentMediaState(forceIncludeArtwork = false)
            return
        }
        val isSystemOrPersistent = pkg == "android" ||
            pkg == "com.android.systemui" ||
            notification.category == Notification.CATEGORY_TRANSPORT ||
            notification.category == Notification.CATEGORY_SERVICE ||
            notification.category == Notification.CATEGORY_PROGRESS ||
            notification.category == Notification.CATEGORY_STATUS
        if (isSystemOrPersistent) return
        if (sbn.isOngoing && !isCall) return

        // Android Auto-style dedicated WhatsApp / Telegram messaging bridge
        if (pkg in CHAT_PACKAGES) {
            try {
                if (isCall || sbn.isOngoing) return
                // Ignore silent / min-priority group notifications.
                @Suppress("DEPRECATION")
                if (notification.priority <= Notification.PRIORITY_MIN) return
                val extras = notification.extras ?: return
                val sender = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
                val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                val text = (bigText ?: rawText).orEmpty()
                if (sender.isBlank() && text.isBlank()) return

                val replyAction = runCatching { findReplyAction(notification) }.getOrNull()
                val appName = resolveChatAppName(pkg)
                val now = System.currentTimeMillis()
                pruneExpiredChatMessages(now)
                cachedChatMessages[sbn.key] = CachedChatMessage(
                    key = sbn.key,
                    appName = appName,
                    sender = sender.ifBlank { appName },
                    text = text,
                    actionIntent = replyAction?.first,
                    remoteInput = replyAction?.second,
                    cachedAtMs = now,
                )

                val chatMsg = AutoMessage.IncomingChatMessage(
                    notificationKey = sbn.key,
                    appName = appName,
                    sender = sender.ifBlank { appName },
                    text = text,
                    canReply = replyAction != null,
                    timestampMs = sbn.postTime,
                )
                scope.launch {
                    runtime.connector.send(chatMsg)
                }
            } catch (_: Throwable) {
                // Ignore corrupted OEM notification Bundles safely.
            }
            return
        }

        val isAllowedApp = pkg in allowedPackages ||
            isCall ||
            notification.category == Notification.CATEGORY_MESSAGE
        if (!isAllowedApp) return

        val (title, text) = try {
            val extras = notification.extras ?: return
            val t = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            t to (bigText ?: rawText).orEmpty()
        } catch (_: Throwable) {
            return
        }
        if (title.isBlank() && text.isBlank()) return

        val replyAction = findReplyAction(notification)
        pruneReplyCacheIfNeeded()
        cachedReplies[sbn.key] = CachedNotificationReply(
            key = sbn.key,
            actionIntent = replyAction?.first,
            remoteInput = replyAction?.second,
            timestamp = sbn.postTime,
        )

        val appName = resolveAppLabel(pkg)
        val event = AutoMessage.NotificationEvent(
            id = sbn.key,
            appPackage = pkg,
            appName = appName,
            title = title.ifBlank { appName },
            text = text,
            timestamp = sbn.postTime,
        )

        scope.launch {
            runtime.connector.send(event)
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        cachedReplies.remove(sbn.key)
        cachedChatMessages.remove(sbn.key)
    }

    private fun observeAllowedPackages() {
        scope.launch {
            runtime.preferences.settings.collect { settings ->
                allowedPackages = settings.allowedNotificationPackages
            }
        }
    }

    private fun observeIncomingCommands() {
        scope.launch {
            runtime.connector.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.MediaCommand -> handleMediaCommand(message)
                    is AutoMessage.MediaSeekTo -> handleMediaSeekTo(message.positionMs)
                    is AutoMessage.NotificationAction -> handleNotificationAction(message)
                    is AutoMessage.ReadChatMessage -> handleReadChatMessage(message.notificationKey)
                    is AutoMessage.ReplyChatMessageVoice -> handleReplyChatMessageVoice(message.notificationKey)
                    is AutoMessage.DismissChatMessage -> handleDismissChatMessage(message.notificationKey)
                    is AutoMessage.VoiceSendWhatsApp -> handleVoiceSendWhatsApp(message.recipientName, message.messageText)
                    is AutoMessage.VoiceShareEtaWhatsApp -> handleVoiceShareEtaWhatsApp(message)
                    is AutoMessage.RequestMediaLibrary -> launch { handleRequestMediaLibrary(message) }
                    is AutoMessage.PlayMediaItem -> handlePlayMediaItem(message)
                    is AutoMessage.SearchAndPlayMusic -> launch { handleSearchAndPlayMusic(message.query) }
                    is AutoMessage.RequestAudioRecovery -> launch { performPhoneAudioRecovery(reason = "headunit_manual_tap") }
                    else -> Unit
                }
            }
        }
    }

    private fun handlePlayMediaItem(command: AutoMessage.PlayMediaItem) {
        val controls = activeController?.transportControls ?: return
        runCatching {
            if (command.queueId != null) {
                controls.skipToQueueItem(command.queueId!!)
            } else if (command.mediaId.isNotBlank()) {
                controls.playFromMediaId(command.mediaId, null)
            }
        }
        scheduleTrackChangeMetadataRechecks()
    }

    private suspend fun handleRequestMediaLibrary(request: AutoMessage.RequestMediaLibrary) {
        val controller = activeController
        val pkg = controller?.packageName.orEmpty()
        val appName = if (pkg.isNotBlank()) resolveAppLabel(pkg) else "Nessuna app attiva"

        // Always extract active queue from MediaController (works on Spotify, YTM, Metrolist, etc.).
        val queueItems = extractQueueItems(controller)

        if (pkg.isBlank()) {
            runtime.connector.send(
                AutoMessage.MediaLibraryResponse(
                    appName = appName,
                    parentId = request.parentId,
                    items = emptyList(),
                    supportsBrowsing = false,
                    queueItems = queueItems,
                ),
            )
            return
        }

        val (supportsBrowsing, rawItems) = browseActiveMediaService(pkg, request.parentId)

        // Filter out unusable / empty / inaccessible folders so the UI shows only real playable items
        // or categories that actually yield playable content.
        val filteredItems = if (request.parentId.isNullOrBlank()) {
            filterValidRootItems(pkg, rawItems)
        } else {
            filterValidChildren(pkg, rawItems)
        }

        // Kick off background indexing of accessible library nodes for Level-1 fuzzy search.
        triggerBackgroundLibraryIndexing(pkg)

        runtime.connector.send(
            AutoMessage.MediaLibraryResponse(
                appName = appName,
                parentId = request.parentId,
                items = filteredItems,
                supportsBrowsing = supportsBrowsing && filteredItems.isNotEmpty(),
                queueItems = queueItems,
            ),
        )
    }

    private suspend fun filterValidChildren(
        packageName: String,
        rawItems: List<MediaLibraryItem>,
    ): List<MediaLibraryItem> {
        val result = mutableListOf<MediaLibraryItem>()
        for (item in rawItems) {
            if (item.isPlayable) {
                result.add(item)
                continue
            }
            if (!item.isBrowsable || item.mediaId in emptyOrFailedBrowsableIds) continue
            if (item.mediaId in nonEmptyBrowsableIds) {
                result.add(item)
                continue
            }
            val (ok, children) = browseActiveMediaService(packageName, item.mediaId)
            val playableChildren = children.filter { it.isPlayable }
            if (ok && playableChildren.isNotEmpty()) {
                nonEmptyBrowsableIds.add(item.mediaId)
                cachePlayableItems(playableChildren)
                result.add(item)
            } else {
                emptyOrFailedBrowsableIds.add(item.mediaId)
            }
        }
        return result
    }

    private suspend fun filterValidRootItems(
        packageName: String,
        rawItems: List<MediaLibraryItem>,
    ): List<MediaLibraryItem> {
        val result = mutableListOf<MediaLibraryItem>()
        for (item in rawItems) {
            if (item.isPlayable) {
                result.add(item)
                continue
            }
            if (!item.isBrowsable) continue
            if (item.mediaId in emptyOrFailedBrowsableIds) continue
            if (item.mediaId in nonEmptyBrowsableIds) {
                result.add(item)
                continue
            }
            // Probe root category and verify it actually leads to playable tracks (not empty/blocked subfolders).
            val (ok, children) = browseActiveMediaService(packageName, item.mediaId)
            val playableChildren = children.filter { it.isPlayable }
            if (ok && playableChildren.isNotEmpty()) {
                nonEmptyBrowsableIds.add(item.mediaId)
                cachePlayableItems(playableChildren)
                result.add(item)
                continue
            }
            val subFolders = children.filter { it.isBrowsable && it.mediaId !in emptyOrFailedBrowsableIds }.take(4)
            var foundPlayableSub = false
            if (ok && subFolders.isNotEmpty()) {
                for (sub in subFolders) {
                    val (subOk, subChildren) = browseActiveMediaService(packageName, sub.mediaId)
                    val subPlayable = subChildren.filter { it.isPlayable }
                    if (subOk && subPlayable.isNotEmpty()) {
                        nonEmptyBrowsableIds.add(sub.mediaId)
                        cachePlayableItems(subPlayable)
                        foundPlayableSub = true
                        break
                    } else {
                        emptyOrFailedBrowsableIds.add(sub.mediaId)
                    }
                }
            }
            if (foundPlayableSub) {
                nonEmptyBrowsableIds.add(item.mediaId)
                result.add(item)
            } else {
                emptyOrFailedBrowsableIds.add(item.mediaId)
            }
        }
        return result
    }

    private fun cachePlayableItems(items: List<MediaLibraryItem>) {
        if (indexedLibraryTracks.size >= MAX_INDEXED_TRACKS) return
        val existingIds = indexedLibraryTracks.map { it.mediaId }.toHashSet()
        for (item in items) {
            if (!item.isPlayable || item.mediaId.isBlank() || item.title.isBlank()) continue
            if (existingIds.add(item.mediaId)) {
                indexedLibraryTracks.add(
                    IndexedTrack(
                        mediaId = item.mediaId,
                        title = item.title,
                        artist = item.subtitle,
                    ),
                )
                if (indexedLibraryTracks.size >= MAX_INDEXED_TRACKS) break
            }
        }
    }

    private fun cachePlaylistNodes(items: List<MediaLibraryItem>) {
        if (indexedPlaylists.size >= MAX_INDEXED_PLAYLISTS) return
        val existingIds = indexedPlaylists.map { it.mediaId }.toHashSet()
        for (item in items) {
            if (item.mediaId.isBlank() || item.title.isBlank()) continue
            if (!item.isBrowsable && !item.isPlayable) continue
            if (existingIds.add(item.mediaId)) {
                indexedPlaylists.add(
                    IndexedPlaylist(
                        mediaId = item.mediaId,
                        title = item.title,
                        isPlayable = item.isPlayable,
                        isBrowsable = item.isBrowsable,
                    ),
                )
                if (indexedPlaylists.size >= MAX_INDEXED_PLAYLISTS) break
            }
        }
    }

    private fun triggerBackgroundLibraryIndexing(packageName: String) {
        if (packageName.isBlank()) return
        if (indexedPackageName == packageName && (libraryIndexJob?.isActive == true || indexedLibraryTracks.isNotEmpty())) {
            return
        }
        indexedPackageName = packageName
        indexedLibraryTracks.clear()
        indexedPlaylists.clear()
        nonEmptyBrowsableIds.clear()
        emptyOrFailedBrowsableIds.clear()

        libraryIndexJob?.cancel()
        libraryIndexJob = scope.launch {
            runCatching {
                val (rootOk, rootItems) = browseActiveMediaService(packageName, null)
                if (!rootOk || rootItems.isEmpty()) return@launch
                cachePlayableItems(rootItems)
                cachePlaylistNodes(rootItems.filter { it.isBrowsable })

                val browsableRoots = rootItems.filter { it.isBrowsable }.take(12)
                for (rootCat in browsableRoots) {
                    if (indexedLibraryTracks.size >= MAX_INDEXED_TRACKS) break
                    val (catOk, children) = browseActiveMediaService(packageName, rootCat.mediaId)
                    val usable = children.filter { it.isPlayable || it.isBrowsable }
                    if (catOk && usable.isNotEmpty()) {
                        nonEmptyBrowsableIds.add(rootCat.mediaId)
                        cachePlayableItems(usable)
                        cachePlaylistNodes(usable.filter { it.isBrowsable })
                        // Descend one more level into playlists/albums if present.
                        for (sub in usable.filter { it.isBrowsable }.take(12)) {
                            if (indexedLibraryTracks.size >= MAX_INDEXED_TRACKS) break
                            val (subOk, subChildren) = browseActiveMediaService(packageName, sub.mediaId)
                            if (subOk && subChildren.isNotEmpty()) {
                                nonEmptyBrowsableIds.add(sub.mediaId)
                                cachePlayableItems(subChildren)
                                cachePlaylistNodes(subChildren.filter { it.isBrowsable })
                            } else {
                                emptyOrFailedBrowsableIds.add(sub.mediaId)
                            }
                        }
                    } else {
                        emptyOrFailedBrowsableIds.add(rootCat.mediaId)
                    }
                }
            }
        }
    }

    /**
     * Two-level voice playlist search with Italian spoken emoji mapping (e.g. "cuore giallo" -> 💛):
     * Level 1: Search indexed MediaBrowser playlists/nodes matching raw name OR emoji-mapped name
     *          (exact/contains or fuzzy >= 70%) -> playFromMediaId (or first playable child if browsable-only).
     * Level 2: Global fallback via playFromSearch(mappedQuery, extras) with Playlist media focus.
     */
    private suspend fun handleSearchAndPlayPlaylist(rawName: String) {
        val cleanRaw = rawName.trim()
        if (cleanRaw.isBlank()) return
        val mappedQuery = EmojiVoiceMapper.mapItalianWordsToEmoji(cleanRaw).ifBlank { cleanRaw }

        val controller = activeController ?: return
        val controls = controller.transportControls ?: return
        val pkg = controller.packageName.orEmpty()

        if (pkg.isNotBlank() && indexedPlaylists.isEmpty()) {
            triggerBackgroundLibraryIndexing(pkg)
            withTimeoutOrNull(2_000L) {
                libraryIndexJob?.join()
            }
        }

        // Level 1: Local MediaBrowser playlist match (comparing both original and emoji-mapped names).
        val bestPlaylist = findBestPlaylistMatch(cleanRaw, mappedQuery, indexedPlaylists.toList())
        if (bestPlaylist != null) {
            if (bestPlaylist.isPlayable) {
                runCatching { controls.playFromMediaId(bestPlaylist.mediaId, null) }
                return
            }
            if (bestPlaylist.isBrowsable && pkg.isNotBlank()) {
                val (ok, children) = browseActiveMediaService(pkg, bestPlaylist.mediaId)
                val firstPlayable = if (ok) children.firstOrNull { it.isPlayable && it.mediaId.isNotBlank() } else null
                if (firstPlayable != null) {
                    runCatching { controls.playFromMediaId(firstPlayable.mediaId, null) }
                    return
                }
            }
            runCatching { controls.playFromMediaId(bestPlaylist.mediaId, null) }
            return
        }

        // Level 2: Global player fallback with Playlist EXTRA_MEDIA_FOCUS + emoji-mapped query.
        val extras = Bundle().apply {
            putString(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE)
            putString(SearchManager.QUERY, mappedQuery)
        }
        runCatching {
            controls.playFromSearch(mappedQuery, extras)
        }
    }

    private fun findBestPlaylistMatch(
        rawQuery: String,
        mappedQuery: String,
        candidates: List<IndexedPlaylist>,
    ): IndexedPlaylist? {
        if (candidates.isEmpty()) return null
        val rawLower = rawQuery.lowercase(Locale.ITALIAN).trim()
        val mappedLower = mappedQuery.lowercase(Locale.ITALIAN).trim()
        val normRaw = normalizeForSearch(rawQuery)
        val normMapped = normalizeForSearch(mappedQuery)

        var best: IndexedPlaylist? = null
        var bestScore = 0.0

        for (pl in candidates) {
            val titleLower = pl.title.lowercase(Locale.ITALIAN).trim()
            val normTitle = normalizeForSearch(pl.title)

            // Direct raw/emoji comparison first (normalizeForSearch strips non-alphanumeric emojis).
            val directScore = when {
                mappedLower.isNotEmpty() && titleLower == mappedLower -> 1.0
                rawLower.isNotEmpty() && titleLower == rawLower -> 1.0
                mappedLower.isNotEmpty() && titleLower.contains(mappedLower) -> 0.94
                rawLower.isNotEmpty() && titleLower.contains(rawLower) -> 0.92
                else -> 0.0
            }
            val fuzzyRaw = if (normRaw.isNotBlank() && normTitle.isNotBlank()) {
                computeFuzzyScore(normRaw, normTitle)
            } else 0.0
            val fuzzyMapped = if (normMapped.isNotBlank() && normTitle.isNotBlank()) {
                computeFuzzyScore(normMapped, normTitle)
            } else 0.0

            val score = max(directScore, max(fuzzyRaw, fuzzyMapped))
            if (score > bestScore) {
                bestScore = score
                best = pl
            }
        }
        return if (bestScore >= FUZZY_MATCH_THRESHOLD) best else null
    }

    /**
     * Two-level intelligent music search:
     * Level 1: Fuzzy match (>= 70%) against cached library/history/liked tracks -> playFromMediaId.
     * Level 2: Fallback to active app global catalog search -> playFromSearch.
     */
    private suspend fun handleSearchAndPlayMusic(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isBlank()) return
        val controller = activeController ?: return
        val controls = controller.transportControls ?: return
        val pkg = controller.packageName.orEmpty()

        // Ensure we have indexed tracks if the app supports browsing and cache is empty.
        if (pkg.isNotBlank() && indexedLibraryTracks.isEmpty()) {
            triggerBackgroundLibraryIndexing(pkg)
            withTimeoutOrNull(2_000L) {
                libraryIndexJob?.join()
            }
        }

        // Level 1: Search indexed local library + active queue with fuzzy matching (>= 0.70).
        val queueCandidates = extractQueueItems(controller)
            .filter { it.mediaId.isNotBlank() }
            .map { IndexedTrack(mediaId = it.mediaId, title = it.title, artist = it.subtitle) }
        val allCandidates = (indexedLibraryTracks.toList() + queueCandidates)
            .distinctBy { it.mediaId }

        val bestMatch = findBestFuzzyTrackMatch(query, allCandidates)
        if (bestMatch != null) {
            runCatching {
                controls.playFromMediaId(bestMatch.mediaId, null)
            }
            return
        }

        // Level 2: Global search in the active music app (Metrolist / YouTube Music / Spotify).
        runCatching {
            controls.playFromSearch(query, Bundle())
        }
    }

    private fun findBestFuzzyTrackMatch(
        rawQuery: String,
        candidates: List<IndexedTrack>,
    ): IndexedTrack? {
        if (candidates.isEmpty()) return null
        val normQuery = normalizeForSearch(rawQuery)
        if (normQuery.isBlank()) return null

        var bestTrack: IndexedTrack? = null
        var bestScore = 0.0

        for (track in candidates) {
            val normTitle = normalizeForSearch(track.title)
            val normArtist = normalizeForSearch(track.artist)
            val normCombined = "$normTitle $normArtist".trim()

            val titleScore = computeFuzzyScore(normQuery, normTitle)
            val combinedScore = computeFuzzyScore(normQuery, normCombined)
            val score = max(titleScore, combinedScore)
            if (score > bestScore) {
                bestScore = score
                bestTrack = track
            }
        }
        return if (bestScore >= FUZZY_MATCH_THRESHOLD) bestTrack else null
    }

    private fun computeFuzzyScore(query: String, target: String): Double {
        if (query.isBlank() || target.isBlank()) return 0.0
        if (query == target) return 1.0

        // Spaceless comparison: catches joined words ("kidyugi" == "kid yugi" -> 1.0) & phonetic typos ("kid yuri").
        val qCompact = query.replace(" ", "")
        val tCompact = target.replace(" ", "")
        val compactScore = when {
            qCompact.isEmpty() || tCompact.isEmpty() -> 0.0
            qCompact == tCompact -> 1.0
            qCompact.length >= 4 && (tCompact.contains(qCompact) || qCompact.contains(tCompact)) -> 0.92
            else -> {
                val ml = max(qCompact.length, tCompact.length)
                (1.0 - levenshteinDistance(qCompact, tCompact).toDouble() / ml.toDouble()).coerceAtLeast(0.0)
            }
        }
        if (compactScore >= 0.98) return compactScore

        if (target.contains(query)) {
            val ratio = query.length.toDouble() / target.length.toDouble()
            return max(compactScore, (0.82 + 0.16 * ratio).coerceAtMost(0.98))
        }

        // Whole-string Levenshtein similarity
        val maxLen = max(query.length, target.length)
        val fullSim = 1.0 - (levenshteinDistance(query, target).toDouble() / maxLen.toDouble())

        // Token-level partial/fuzzy word matching (handles minor voice transcription typos)
        val qTokens = query.split(' ').filter { it.length >= 2 }
        val tTokens = target.split(' ').filter { it.length >= 2 }
        if (qTokens.isEmpty() || tTokens.isEmpty()) return max(fullSim, compactScore)

        var matchedScoreSum = 0.0
        for (qt in qTokens) {
            var bestTokenSim = 0.0
            for (tt in tTokens) {
                val sim = when {
                    tt == qt -> 1.0
                    tt.contains(qt) || qt.contains(tt) -> 0.88
                    else -> {
                        val d = levenshteinDistance(qt, tt)
                        val ml = max(qt.length, tt.length)
                        (1.0 - d.toDouble() / ml.toDouble()).coerceAtLeast(0.0)
                    }
                }
                if (sim > bestTokenSim) bestTokenSim = sim
            }
            matchedScoreSum += bestTokenSim
        }
        val tokenAvg = matchedScoreSum / qTokens.size.toDouble()
        return max(compactScore, max(fullSim, tokenAvg))
    }

    private fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost,
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    private fun normalizeForSearch(input: String): String {
        val lower = input.lowercase(Locale.ITALIAN)
        val decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun extractQueueItems(controller: MediaController?): List<MediaQueueItem> {
        val queue: List<MediaSession.QueueItem> = runCatching { controller?.queue.orEmpty() }
            .getOrDefault(emptyList())
        return queue.take(MAX_LIBRARY_ITEMS).mapNotNull { item ->
            val desc = item.description ?: return@mapNotNull null
            val title = desc.title?.toString()?.trim().orEmpty()
            if (title.isBlank()) return@mapNotNull null
            val subtitle = desc.subtitle?.toString()?.trim().orEmpty()
            MediaQueueItem(
                queueId = item.queueId,
                mediaId = desc.mediaId.orEmpty(),
                title = title,
                subtitle = subtitle,
            )
        }
    }

    private suspend fun browseActiveMediaService(
        packageName: String,
        requestedParentId: String?,
    ): Pair<Boolean, List<MediaLibraryItem>> {
        val serviceComponent = findMediaBrowserServiceComponent(packageName) ?: return false to emptyList()

        val browser = ensureConnectedMediaBrowser(packageName, serviceComponent)
            ?: return false to emptyList()

        val targetParentId = requestedParentId?.takeIf { it.isNotBlank() }
            ?: runCatching { browser.root }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return false to emptyList()

        val resultDeferred = CompletableDeferred<List<MediaLibraryItem>?>()
        val subscriptionCallback = object : MediaBrowserCompat.SubscriptionCallback() {
            override fun onChildrenLoaded(
                parentId: String,
                children: MutableList<MediaBrowserCompat.MediaItem>,
            ) {
                if (!resultDeferred.isCompleted) {
                    val mapped = children.take(MAX_LIBRARY_ITEMS).mapNotNull { child ->
                        val desc = child.description
                        val id = child.mediaId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        val title = desc.title?.toString()?.trim().orEmpty().ifBlank { id }
                        val subtitle = desc.subtitle?.toString()?.trim().orEmpty()
                        MediaLibraryItem(
                            mediaId = id,
                            title = title,
                            subtitle = subtitle,
                            isBrowsable = child.isBrowsable,
                            isPlayable = child.isPlayable,
                        )
                    }
                    resultDeferred.complete(mapped)
                }
            }

            override fun onError(parentId: String) {
                if (!resultDeferred.isCompleted) {
                    resultDeferred.complete(null)
                }
            }
        }

        return try {
            withContext(Dispatchers.Main) {
                runCatching {
                    browser.unsubscribe(targetParentId)
                    browser.subscribe(targetParentId, subscriptionCallback)
                }.onFailure {
                    if (!resultDeferred.isCompleted) resultDeferred.complete(null)
                }
            }
            val loaded = withTimeoutOrNull(MEDIA_BROWSER_TIMEOUT_MS) { resultDeferred.await() }
            withContext(Dispatchers.Main) {
                runCatching { browser.unsubscribe(targetParentId, subscriptionCallback) }
            }
            if (loaded != null) {
                true to loaded
            } else {
                false to emptyList()
            }
        } catch (_: Throwable) {
            false to emptyList()
        }
    }

    private suspend fun ensureConnectedMediaBrowser(
        packageName: String,
        serviceComponent: ComponentName,
    ): MediaBrowserCompat? {
        val existing = mediaBrowser
        if (existing != null && mediaBrowserPackage == packageName && existing.isConnected) {
            return existing
        }

        disconnectMediaBrowser()

        val connectedDeferred = CompletableDeferred<Boolean>()
        val newBrowser = withContext(Dispatchers.Main) {
            val callback = object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() {
                    if (!connectedDeferred.isCompleted) connectedDeferred.complete(true)
                }

                override fun onConnectionFailed() {
                    if (!connectedDeferred.isCompleted) connectedDeferred.complete(false)
                }

                override fun onConnectionSuspended() {
                    if (!connectedDeferred.isCompleted) connectedDeferred.complete(false)
                }
            }
            MediaBrowserCompat(applicationContext, serviceComponent, callback, null).also {
                mediaBrowser = it
                mediaBrowserPackage = packageName
                runCatching { it.connect() }.onFailure {
                    if (!connectedDeferred.isCompleted) connectedDeferred.complete(false)
                }
            }
        }

        val ok = withTimeoutOrNull(MEDIA_BROWSER_TIMEOUT_MS) { connectedDeferred.await() } == true
        if (!ok || !newBrowser.isConnected) {
            disconnectMediaBrowser()
            return null
        }
        return newBrowser
    }

    private fun disconnectMediaBrowser() {
        val current = mediaBrowser
        mediaBrowser = null
        mediaBrowserPackage = null
        if (current != null) {
            scope.launch(Dispatchers.Main) {
                runCatching {
                    if (current.isConnected) current.disconnect()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun findMediaBrowserServiceComponent(packageName: String): ComponentName? {
        val actions = listOf(
            "android.media.browse.MediaBrowserService",
            "androidx.media3.session.MediaLibraryService",
        )
        for (action in actions) {
            val intent = Intent(action).setPackage(packageName)
            val resolved = runCatching {
                packageManager.queryIntentServices(intent, 0)
            }.getOrDefault(emptyList())
            val info = resolved.firstOrNull()?.serviceInfo
            if (info != null) {
                return ComponentName(info.packageName, info.name)
            }
        }
        return null
    }

    private fun handleNotificationAction(action: AutoMessage.NotificationAction) {
        when (action.type) {
            NotificationActionType.DISMISS -> {
                cachedReplies.remove(action.id)
                runCatching { cancelNotification(action.id) }
            }

            NotificationActionType.REPLY -> {
                val replyText = action.replyText?.trim().orEmpty()
                if (replyText.isEmpty()) return
                val cached = cachedReplies[action.id] ?: return
                val pendingIntent = cached.actionIntent ?: return
                val remoteInput = cached.remoteInput ?: return

                val fillInIntent = Intent()
                val results = Bundle().apply {
                    putCharSequence(remoteInput.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(arrayOf(remoteInput), fillInIntent, results)

                runCatching {
                    pendingIntent.send(applicationContext, 0, fillInIntent)
                    cachedReplies.remove(action.id)
                }
            }
        }
    }

    private fun findReplyAction(notification: Notification): Pair<PendingIntent, RemoteInput>? {
        val actions = notification.actions ?: return null
        for (action in actions) {
            val remoteInputs = action.remoteInputs ?: continue
            val input = remoteInputs.firstOrNull { it.allowFreeFormInput }
                ?: remoteInputs.firstOrNull()
                ?: continue
            val pendingIntent = action.actionIntent ?: continue
            return pendingIntent to input
        }
        return null
    }

    private fun resolveAppLabel(packageName: String): String {
        return runCatching {
            val appInfo = packageManager.getApplicationInfo(packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        }.getOrDefault(packageName)
    }

    private fun pruneReplyCacheIfNeeded() {
        if (cachedReplies.size < MAX_CACHED_REPLIES) return
        val oldestKeys = cachedReplies.values
            .sortedBy { it.timestamp }
            .take(cachedReplies.size - MAX_CACHED_REPLIES + 1)
            .map { it.key }
        for (key in oldestKeys) {
            cachedReplies.remove(key)
        }
    }

    private fun registerMediaSessionListener() {
        val component = ComponentName(this, MediaBridgeListener::class.java)
        runCatching {
            mediaSessionManager.addOnActiveSessionsChangedListener(this, component)
        }
    }

    private fun unregisterMediaSessionListener() {
        runCatching {
            mediaSessionManager.removeOnActiveSessionsChangedListener(this)
        }
    }

    private fun refreshActiveSessions() {
        val component = ComponentName(this, MediaBridgeListener::class.java)
        val controllers = runCatching {
            mediaSessionManager.getActiveSessions(component)
        }.getOrDefault(emptyList())
        selectController(controllers)
    }

    private fun selectController(controllers: List<MediaController>) {
        val preferred = controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull()

        if (preferred?.sessionToken == activeController?.sessionToken) {
            pushCurrentMediaState(forceIncludeArtwork = false)
            return
        }

        detachController()
        activeController = preferred
        preferred?.registerCallback(controllerCallback)
        localFavoriteOverride = null
        pushCurrentMediaState(forceIncludeArtwork = true)
        val pkg = preferred?.packageName.orEmpty()
        if (pkg.isNotBlank()) {
            triggerBackgroundLibraryIndexing(pkg)
        }
    }

    private fun detachController() {
        activeController?.let { controller ->
            runCatching { controller.unregisterCallback(controllerCallback) }
        }
        activeController = null
    }

    private fun observeWebSocketReconnects() {
        scope.launch {
            runtime.preferences.settings.collect { settings ->
                autoPlayMusicEnabled = settings.autoPlayMusicInCar
                if (autoPlayMusicEnabled) {
                    maybeTriggerAutoPlayForSession()
                }
            }
        }
        scope.launch {
            runtime.connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        pushCurrentMediaState(forceIncludeArtwork = true)
                        maybeTriggerAutoPlayForSession()
                        updatePositionSyncHeartbeat(
                            isPlaying = activeController?.playbackState?.state == PlaybackState.STATE_PLAYING,
                            wsConnected = true,
                        )
                    } else {
                        resetAutoPlaySession()
                        updatePositionSyncHeartbeat(isPlaying = false, wsConnected = false)
                    }
                }
        }
    }

    private fun resetAutoPlaySession() {
        autoPlayTriggeredForSession = false
        autoPlayJob?.cancel()
        autoPlayJob = null
    }

    private fun maybeTriggerAutoPlayForSession() {
        if (!autoPlayMusicEnabled || autoPlayTriggeredForSession) return
        val wsConnected = runtime.connector.state.value.wsStatus == WsClientStatus.CONNECTED
        val btConnected = runtime.carBluetoothPrefs.isCarBluetoothConnectedCached()
        if (!wsConnected || !btConnected) return

        autoPlayTriggeredForSession = true
        autoPlayJob?.cancel()
        autoPlayJob = scope.launch {
            delay(AUTO_PLAY_DELAY_MS)
            if (!autoPlayMusicEnabled) return@launch
            if (runtime.connector.state.value.wsStatus != WsClientStatus.CONNECTED) return@launch
            if (activeController == null) {
                runCatching { refreshActiveSessions() }
            }
            val controller = activeController ?: return@launch
            val isAlreadyPlaying = runCatching {
                controller.playbackState?.state == PlaybackState.STATE_PLAYING
            }.getOrDefault(false)
            if (!isAlreadyPlaying) {
                runCatching { controller.transportControls?.play() }
                delay(300L)
                pushCurrentMediaState(forceIncludeArtwork = false)
            }
        }
    }

    private fun handleMediaSeekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        runCatching {
            activeController?.transportControls?.seekTo(clamped)
        }
        scope.launch {
            delay(300L)
            pushCurrentMediaState(forceIncludeArtwork = false)
        }
    }

    private fun handleMediaCommand(command: AutoMessage.MediaCommand) {
        val controller = activeController
        val controls = controller?.transportControls

        when (command.action) {
            MediaAction.PLAY_PAUSE -> {
                val isPlaying = controller?.playbackState?.state == PlaybackState.STATE_PLAYING
                if (isPlaying) controls?.pause() else controls?.play()
            }

            MediaAction.NEXT -> {
                controls?.skipToNext()
                scheduleTrackChangeMetadataRechecks()
            }

            MediaAction.PREV -> {
                controls?.skipToPrevious()
                scheduleTrackChangeMetadataRechecks()
            }
            MediaAction.SEEK -> {
                command.seekPositionMs?.let { pos ->
                    controls?.seekTo(pos.coerceAtLeast(0L))
                }
            }

            MediaAction.VOLUME_UP -> {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_RAISE,
                    0,
                )
                pushCurrentMediaState(forceIncludeArtwork = false)
            }

            MediaAction.VOLUME_DOWN -> {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_LOWER,
                    0,
                )
                pushCurrentMediaState(forceIncludeArtwork = false)
            }

            MediaAction.TOGGLE_FAVORITE -> {
                if (controller != null) {
                    toggleFavoriteOnController(controller)
                }
            }
        }
    }

    private fun toggleFavoriteOnController(controller: MediaController) {
        val controls = controller.transportControls
        val customActions = controller.playbackState?.customActions.orEmpty()
        val favoriteCustomAction = customActions.firstOrNull { action ->
            val key = "${action.action} ${action.name}".lowercase()
            key.contains("fav") ||
                key.contains("heart") ||
                key.contains("like") ||
                key.contains("thumb")
        }

        val currentFav = resolveFavoriteState(controller.metadata)
        val nextFav = !currentFav
        localFavoriteOverride = nextFav

        if (favoriteCustomAction != null) {
            controls.sendCustomAction(favoriteCustomAction, favoriteCustomAction.extras)
        } else {
            val rating = when (controller.ratingType) {
                Rating.RATING_THUMB_UP_DOWN -> Rating.newThumbRating(nextFav)
                Rating.RATING_5_STARS -> Rating.newStarRating(Rating.RATING_5_STARS, if (nextFav) 5f else 0f)
                else -> Rating.newHeartRating(nextFav)
            }
            controls.setRating(rating)
        }

        pushCurrentMediaState(forceIncludeArtwork = false)
    }

    private fun pushCurrentMediaState(forceIncludeArtwork: Boolean) {
        scope.launch {
            try {
                val controller = activeController
                val metadata = controller?.metadata
                val playback = controller?.playbackState

                val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
                val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                    ?: ""
                val album = metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty()
                val durationMs = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION)
                    ?.coerceAtLeast(0L) ?: 0L

                val isPlaying = playback?.state == PlaybackState.STATE_PLAYING
                val positionMs = computeCurrentPositionMs(playback, durationMs)

                val titleChanged = title != lastTitle
                val bitmap = extractArtworkBitmap(controller, metadata)
                val currentArtHash = bitmap?.let { computeArtworkHash(it) } ?: 0L

                val artworkToSend: String? = when {
                    titleChanged -> {
                        lastTitle = title
                        scheduleArtworkRechecks()
                        if (bitmap != null && currentArtHash != 0L && currentArtHash != lastArtworkHash) {
                            val encoded = encodeArtworkBase64(bitmap)
                            lastArtworkHash = currentArtHash
                            lastSentArtworkHash = currentArtHash
                            cachedArtworkBase64 = encoded
                            encoded
                        } else {
                            // New cover not ready yet (or still showing previous track's bitmap): clear immediately.
                            cachedArtworkBase64 = null
                            lastSentArtworkHash = 0L
                            ""
                        }
                    }

                    bitmap != null && currentArtHash != 0L && currentArtHash != lastSentArtworkHash -> {
                        val encoded = encodeArtworkBase64(bitmap)
                        lastArtworkHash = currentArtHash
                        lastSentArtworkHash = currentArtHash
                        cachedArtworkBase64 = encoded
                        encoded
                    }

                    forceIncludeArtwork -> cachedArtworkBase64
                    else -> null
                }

                val volume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val isFavorite = localFavoriteOverride ?: resolveFavoriteState(metadata)

                val stateMessage = AutoMessage.MediaState(
                    title = title,
                    artist = artist,
                    album = album,
                    isPlaying = isPlaying,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    artworkBase64 = artworkToSend,
                    volume = volume,
                    maxVolume = maxVolume,
                    isFavorite = isFavorite,
                )

                runtime.connector.send(stateMessage)

                val lyricsTrackKey = "$artist|$title"
                val wsConnected = runtime.connector.state.value.wsStatus == WsClientStatus.CONNECTED
                updatePositionSyncHeartbeat(isPlaying = isPlaying, wsConnected = wsConnected)
                if (wsConnected && title.isNotBlank() && (lyricsTrackKey != lastLyricsTrackKey || forceIncludeArtwork)) {
                    lastLyricsTrackKey = lyricsTrackKey
                    fetchAndSendLyricsAsync(title = title, artist = artist, durationMs = durationMs)
                }
            } catch (_: Throwable) {
                // Guard against vendor ArrayMap / RemoteException / Binder errors on Dispatchers.IO.
            }
        }
    }

    private fun fetchAndSendLyricsAsync(title: String, artist: String, durationMs: Long) {
        lyricsFetchJob?.cancel()
        lyricsFetchJob = scope.launch(Dispatchers.IO) {
            try {
                val lyricsState = lyricsRepository.fetchLyrics(
                    title = title,
                    artist = artist,
                    durationMs = durationMs,
                )
                if (runtime.connector.state.value.wsStatus == WsClientStatus.CONNECTED) {
                    runtime.connector.send(lyricsState)
                }
            } catch (_: Throwable) {
                // Never crash MediaBridgeListener on LRCLIB network/parsing issues.
            }
        }
    }

    private fun scheduleArtworkRechecks() {
        artworkRecheckJob?.cancel()
        artworkRecheckJob = scope.launch {
            delay(400L)
            pushCurrentMediaState(forceIncludeArtwork = false)
            delay(600L)
            pushCurrentMediaState(forceIncludeArtwork = false)
        }
    }

    /**
     * Forces two async metadata/playbackState re-reads (+700ms and +2000ms) after track-change
     * commands (NEXT, PREV, PLAY_MEDIA_ITEM) so slow/low-signal apps like Metrolist never leave
     * the headunit stuck on the previous track.
     */
    private fun scheduleTrackChangeMetadataRechecks() {
        trackChangeRecheckJob?.cancel()
        trackChangeRecheckJob = scope.launch {
            delay(700L)
            pushCurrentMediaState(forceIncludeArtwork = true)
            delay(1_300L)
            pushCurrentMediaState(forceIncludeArtwork = true)
        }
    }

    private fun computeArtworkHash(bitmap: Bitmap): Long {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return 0L
        return runCatching {
            val w = bitmap.width
            val h = bitmap.height
            var hash = 1125899906842597L
            hash = 31L * hash + w
            hash = 31L * hash + h
            val grid = 16
            for (gy in 0 until grid) {
                val y = ((gy * h) / grid).coerceIn(0, h - 1)
                for (gx in 0 until grid) {
                    val x = ((gx * w) / grid).coerceIn(0, w - 1)
                    hash = 31L * hash + bitmap.getPixel(x, y)
                }
            }
            if (hash == 0L) 1L else hash
        }.getOrDefault(0L)
    }

    private fun extractArtworkBitmap(
        controller: MediaController?,
        metadata: MediaMetadata?,
    ): Bitmap? {
        return try {
            val fromMetadata = metadata?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: metadata?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            if (fromMetadata != null) return fromMetadata

            extractNotificationLargeIcon(controller)
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractNotificationLargeIcon(controller: MediaController?): Bitmap? {
        return try {
            val activeNotifs = runCatching { activeNotifications }.getOrNull() ?: return null
            val targetPkg = controller?.packageName
            val mediaSbn = activeNotifs.firstOrNull { sbn ->
                runCatching {
                    val extras = sbn.notification?.extras ?: return@runCatching false
                    val hasMediaSession = extras.containsKey(Notification.EXTRA_MEDIA_SESSION)
                    val matchesPkg = targetPkg != null && sbn.packageName == targetPkg
                    matchesPkg && (hasMediaSession || sbn.isOngoing)
                }.getOrDefault(false)
            } ?: activeNotifs.firstOrNull { sbn ->
                runCatching {
                    sbn.notification?.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true
                }.getOrDefault(false)
            } ?: return null

            val notification = mediaSbn.notification ?: return null
            val largeIcon = runCatching { notification.getLargeIcon() }.getOrNull()
            if (largeIcon != null) {
                val drawable = runCatching { largeIcon.loadDrawable(applicationContext) }.getOrNull()
                if (drawable != null) {
                    return drawableToBitmap(drawable)
                }
            }

            val extras = notification.extras ?: return null
            val extraBitmap = runCatching {
                extras.getParcelable<Bitmap>(Notification.EXTRA_LARGE_ICON)
            }.getOrNull()
            if (extraBitmap != null) return extraBitmap

            val extraIcon = runCatching {
                extras.getParcelable<android.graphics.drawable.Icon>(Notification.EXTRA_LARGE_ICON)
            }.getOrNull()
            val extraDrawable = extraIcon?.let { runCatching { it.loadDrawable(applicationContext) }.getOrNull() }
            extraDrawable?.let { drawableToBitmap(it) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun drawableToBitmap(drawable: android.graphics.drawable.Drawable): Bitmap? {
        if (drawable is android.graphics.drawable.BitmapDrawable && drawable.bitmap != null) {
            return drawable.bitmap
        }
        val width = drawable.intrinsicWidth.takeIf { it > 0 } ?: MAX_ARTWORK_DIMENSION_PX
        val height = drawable.intrinsicHeight.takeIf { it > 0 } ?: MAX_ARTWORK_DIMENSION_PX
        return runCatching {
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            bmp
        }.getOrNull()
    }

    private fun updatePositionSyncHeartbeat(isPlaying: Boolean, wsConnected: Boolean) {
        if (!isPlaying || !wsConnected) {
            positionHeartbeatJob?.cancel()
            positionHeartbeatJob = null
            return
        }
        if (positionHeartbeatJob?.isActive == true) return
        positionHeartbeatJob = scope.launch {
            while (true) {
                delay(POSITION_HEARTBEAT_INTERVAL_MS)
                val connected = runtime.connector.state.value.wsStatus == WsClientStatus.CONNECTED
                val playing = activeController?.playbackState?.state == PlaybackState.STATE_PLAYING
                if (!connected || !playing) break
                pushCurrentMediaState(forceIncludeArtwork = false)
            }
        }
    }

    private fun computeCurrentPositionMs(playback: PlaybackState?, durationMs: Long): Long {
        if (playback == null) return 0L
        val basePos = playback.position.coerceAtLeast(0L)
        val exactPosMs = if (playback.state == PlaybackState.STATE_PLAYING && playback.lastPositionUpdateTime > 0L) {
            val speed = playback.playbackSpeed.takeIf { it > 0f } ?: 1.0f
            val elapsed = (SystemClock.elapsedRealtime() - playback.lastPositionUpdateTime)
                .coerceAtLeast(0L)
            (basePos + (elapsed * speed).toLong()).coerceAtLeast(0L)
        } else {
            basePos
        }
        return if (durationMs > 0L) exactPosMs.coerceIn(0L, durationMs) else exactPosMs
    }

    private fun resolveFavoriteState(metadata: MediaMetadata?): Boolean {
        val rating = metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            ?: metadata?.getRating(MediaMetadata.METADATA_KEY_RATING)
            ?: return false
        return when {
            rating.ratingStyle == Rating.RATING_HEART -> rating.hasHeart()
            rating.ratingStyle == Rating.RATING_THUMB_UP_DOWN -> rating.isThumbUp
            rating.ratingStyle == Rating.RATING_5_STARS -> rating.starRating >= 4f
            else -> rating.isRated
        }
    }

    private fun encodeArtworkBase64(source: Bitmap): String? {
        return runCatching {
            val maxDim = max(source.width, source.height).coerceAtLeast(1)
            val scaled = if (maxDim > MAX_ARTWORK_DIMENSION_PX) {
                val ratio = MAX_ARTWORK_DIMENSION_PX.toFloat() / maxDim.toFloat()
                val targetW = (source.width * ratio).roundToInt().coerceAtLeast(1)
                val targetH = (source.height * ratio).roundToInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(source, targetW, targetH, true)
            } else {
                source
            }

            val output = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, ARTWORK_JPEG_QUALITY, output)
            if (scaled !== source) {
                scaled.recycle()
            }
            Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
        }.getOrNull()
    }

    private fun registerVolumeReceiver() {
        if (volumeReceiverRegistered) return
        val filter = IntentFilter(VOLUME_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(volumeReceiver, filter)
        }
        volumeReceiverRegistered = true
    }

    private fun unregisterVolumeReceiver() {
        if (!volumeReceiverRegistered) return
        runCatching { unregisterReceiver(volumeReceiver) }
        volumeReceiverRegistered = false
    }

    private fun registerCarBluetoothReceiver() {
        if (bluetoothReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(ACTION_A2DP_ACTIVE_DEVICE_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(carBluetoothReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(carBluetoothReceiver, filter)
            }
            bluetoothReceiverRegistered = true
        }
    }

    private fun registerAudioDeviceCallback() {
        if (audioDeviceCallbackRegistered) return
        runCatching {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
            audioDeviceCallbackRegistered = true
        }
    }

    private fun unregisterAudioDeviceCallback() {
        if (!audioDeviceCallbackRegistered) return
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        audioDeviceCallbackRegistered = false
    }

    private fun unregisterCarBluetoothReceiver() {
        if (!bluetoothReceiverRegistered) return
        runCatching { unregisterReceiver(carBluetoothReceiver) }
        bluetoothReceiverRegistered = false
    }

    private fun handleReadChatMessage(notificationKey: String) {
        val now = System.currentTimeMillis()
        pruneExpiredChatMessages(now)
        val chat = cachedChatMessages[notificationKey] ?: return
        val spoken = "Messaggio su ${chat.appName} da ${chat.sender}: ${chat.text}"
        runtime.ttsManager.speak(spoken, priority = true)
    }

    private fun handleDismissChatMessage(notificationKey: String) {
        cachedChatMessages.remove(notificationKey)
        runCatching { cancelNotification(notificationKey) }
    }

    private fun handleReplyChatMessageVoice(notificationKey: String) {
        val now = System.currentTimeMillis()
        pruneExpiredChatMessages(now)
        val chat = cachedChatMessages[notificationKey] ?: return
        val pendingIntent = chat.actionIntent ?: return
        val remoteInput = chat.remoteInput ?: return

        runtime.remoteMicStreamer.recognizeSingleUtteranceItalian { transcript ->
            val replyText = transcript?.trim().orEmpty()
            if (replyText.isEmpty()) {
                runtime.ttsManager.speak("Nessuna risposta riconosciuta", priority = true)
                return@recognizeSingleUtteranceItalian
            }
            val sent = runCatching {
                val fillInIntent = Intent()
                val results = Bundle().apply {
                    putCharSequence(remoteInput.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(arrayOf(remoteInput), fillInIntent, results)
                pendingIntent.send(applicationContext, 0, fillInIntent)
                cachedChatMessages.remove(notificationKey)
                true
            }.getOrDefault(false)

            if (sent) {
                runtime.ttsManager.speak("Risposta inviata", priority = true)
            } else {
                runtime.ttsManager.speak("Impossibile inviare la risposta", priority = true)
            }
        }
    }

    private fun handleVoiceShareEtaWhatsApp(req: AutoMessage.VoiceShareEtaWhatsApp) {
        val dest = req.destinationLabel?.trim()
        val remSec = req.remainingDurationSeconds
        if (dest.isNullOrBlank() || remSec == null || remSec <= 0.0) {
            runtime.ttsManager.speak("Nessuna navigazione attiva al momento", priority = true)
            return
        }
        val etaMs = System.currentTimeMillis() + (remSec * 1_000.0).toLong()
        val etaStr = java.text.SimpleDateFormat("HH:mm", java.util.Locale.ITALIAN)
            .format(java.util.Date(etaMs))
        val text = "Ciao, sto guidando verso $dest, dovrei arrivare verso le $etaStr"
        handleVoiceSendWhatsApp(req.recipientName, text)
    }

    private fun handleVoiceSendWhatsApp(recipientName: String, messageText: String) {
        val cleanRecipient = recipientName.trim()
        val cleanMessage = messageText.trim()
        if (cleanRecipient.isEmpty() || cleanMessage.isEmpty()) return

        val now = System.currentTimeMillis()
        pruneExpiredChatMessages(now)

        // Level 1 (100% hands-free): fuzzy match against recent WhatsApp notifications with RemoteInput (up to 60 min).
        val normQuery = normalizeForFuzzy(cleanRecipient)
        val bestRecent = cachedChatMessages.values
            .filter {
                it.appName.contains("WhatsApp", ignoreCase = true) &&
                    it.actionIntent != null &&
                    it.remoteInput != null
            }
            .map { chat -> chat to fuzzySenderScore(normQuery, chat.sender) }
            .filter { (_, score) -> score >= 0.75 }
            .maxByOrNull { (chat, score) -> score * 1000.0 + (chat.cachedAtMs / 1_000_000_000.0) }
            ?.first

        if (bestRecent != null && bestRecent.actionIntent != null && bestRecent.remoteInput != null) {
            val sent = runCatching {
                val fillInIntent = Intent()
                val results = Bundle().apply {
                    putCharSequence(bestRecent.remoteInput.resultKey, cleanMessage)
                }
                RemoteInput.addResultsToIntent(arrayOf(bestRecent.remoteInput), fillInIntent, results)
                bestRecent.actionIntent.send(applicationContext, 0, fillInIntent)
                true
            }.getOrDefault(false)

            if (sent) {
                runtime.ttsManager.speak("Messaggio inviato a ${bestRecent.sender}", priority = true)
                return
            }
        }

        // Level 2 (Fallback contacts): look up contact phone number and prepare WhatsApp intent.
        val contact = runtime.callManager.findBestContact(cleanRecipient)
        if (contact == null) {
            runtime.ttsManager.speak("Contatto $cleanRecipient non trovato", priority = true)
            return
        }

        val normalizedPhone = normalizeWhatsAppPhoneNumber(contact.number)
        if (normalizedPhone.isBlank()) {
            runtime.ttsManager.speak("Numero non valido per ${contact.name}", priority = true)
            return
        }

        runCatching {
            val url = "https://api.whatsapp.com/send?phone=$normalizedPhone&text=${android.net.Uri.encode(cleanMessage)}"
            val waIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            applicationContext.startActivity(waIntent)
        }
        runtime.ttsManager.speak(
            "Nessuna chat recente aperta con ${contact.name}, ho preparato il messaggio su WhatsApp sul telefono",
            priority = true,
        )
    }

    private fun normalizeWhatsAppPhoneNumber(rawNumber: String): String {
        val trimmed = rawNumber.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return ""
        return when {
            hasPlus -> digits
            digits.startsWith("00") -> digits.removePrefix("00")
            digits.startsWith("39") && digits.length >= 11 -> digits
            else -> "39$digits"
        }
    }

    private fun fuzzySenderScore(normQuery: String, sender: String): Double {
        val normSender = normalizeForFuzzy(sender)
        if (normSender.isBlank() || normQuery.isBlank()) return 0.0
        if (normSender == normQuery) return 1.0
        if (normSender.contains(normQuery)) return 0.90
        if (normQuery.contains(normSender) && normSender.length >= 3) return 0.82
        var best = computeLevenshteinSimilarity(normQuery, normSender)
        for (token in normSender.split(" ").filter { it.isNotBlank() }) {
            val s = computeLevenshteinSimilarity(normQuery, token)
            if (s > best) best = s
        }
        return best
    }

    private fun normalizeForFuzzy(input: String): String {
        val lower = input.lowercase(java.util.Locale.ITALIAN)
        val decomposed = java.text.Normalizer.normalize(lower, java.text.Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun computeLevenshteinSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 1.0
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            System.arraycopy(curr, 0, prev, 0, b.length + 1)
        }
        return 1.0 - (prev[b.length].toDouble() / maxLen.toDouble())
    }

    private fun pruneExpiredChatMessages(nowMs: Long) {
        val iterator = cachedChatMessages.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowMs - entry.value.cachedAtMs > CHAT_CACHE_TTL_MS) {
                iterator.remove()
            }
        }
    }

    private fun resolveChatAppName(pkg: String): String {
        return when (pkg) {
            "com.whatsapp" -> "WhatsApp"
            "com.whatsapp.w4b" -> "WhatsApp Business"
            "org.telegram.messenger", "org.thunderdog.challegram" -> "Telegram"
            else -> resolveAppLabel(pkg)
        }
    }

    companion object {
        private val CHAT_PACKAGES: Set<String> = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "org.thunderdog.challegram",
        )
        private const val CHAT_CACHE_TTL_MS: Long = 60L * 60L * 1_000L
        private const val MAX_ARTWORK_DIMENSION_PX: Int = 256
        private const val ARTWORK_JPEG_QUALITY: Int = 75
        private const val MAX_CACHED_REPLIES: Int = 50
        private const val MAX_LIBRARY_ITEMS: Int = 80
        private const val MAX_INDEXED_TRACKS: Int = 400
        private const val MAX_INDEXED_PLAYLISTS: Int = 120
        private const val FUZZY_MATCH_THRESHOLD: Double = 0.68
        private const val MEDIA_BROWSER_TIMEOUT_MS: Long = 3_500L
        private const val AUTO_PLAY_DELAY_MS: Long = 1_500L
        private const val POSITION_HEARTBEAT_INTERVAL_MS: Long = 3_000L
        private const val VOLUME_CHANGED_ACTION: String = "android.media.VOLUME_CHANGED_ACTION"
        private const val ACTION_A2DP_ACTIVE_DEVICE_CHANGED: String =
            "android.bluetooth.a2dp.profile.action.ACTIVE_DEVICE_CHANGED"

        private val _listenerConnected = MutableStateFlow(false)
        val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

        @Volatile
        private var activeInstance: MediaBridgeListener? = null

        fun isActiveMediaPlaying(): Boolean {
            return runCatching {
                activeInstance?.activeController?.playbackState?.state == PlaybackState.STATE_PLAYING
            }.getOrDefault(false)
        }

        fun pauseActiveMedia(): Boolean {
            val controller = activeInstance?.activeController ?: return false
            return runCatching {
                controller.transportControls?.pause()
                true
            }.getOrDefault(false)
        }

        fun playActiveMedia(): Boolean {
            val controller = activeInstance?.activeController ?: return false
            return runCatching {
                controller.transportControls?.play()
                true
            }.getOrDefault(false)
        }

        fun skipToNextActiveMedia(): Boolean {
            val instance = activeInstance ?: return false
            val controller = instance.activeController ?: return false
            return runCatching {
                controller.transportControls?.skipToNext()
                instance.scheduleTrackChangeMetadataRechecks()
                true
            }.getOrDefault(false)
        }

        fun skipToPreviousActiveMedia(): Boolean {
            val instance = activeInstance ?: return false
            val controller = instance.activeController ?: return false
            return runCatching {
                controller.transportControls?.skipToPrevious()
                instance.scheduleTrackChangeMetadataRechecks()
                true
            }.getOrDefault(false)
        }

        fun searchAndPlayMusicFromVoice(query: String): Boolean {
            val instance = activeInstance ?: return false
            val clean = query.trim()
            if (clean.isEmpty()) return false
            instance.scope.launch {
                instance.handleSearchAndPlayMusic(clean)
                instance.scheduleTrackChangeMetadataRechecks()
            }
            return true
        }

        fun searchAndPlayPlaylistFromVoice(playlistName: String): Boolean {
            val instance = activeInstance ?: return false
            val clean = playlistName.trim()
            if (clean.isEmpty()) return false
            instance.scope.launch {
                instance.handleSearchAndPlayPlaylist(clean)
                instance.scheduleTrackChangeMetadataRechecks()
            }
            return true
        }

        fun sendWhatsAppFromVoice(recipientName: String, messageText: String): Boolean {
            val instance = activeInstance ?: return false
            val cleanRecipient = recipientName.trim()
            val cleanMessage = messageText.trim()
            if (cleanRecipient.isEmpty() || cleanMessage.isEmpty()) return false
            instance.scope.launch {
                instance.handleVoiceSendWhatsApp(cleanRecipient, cleanMessage)
            }
            return true
        }
    }
}
