package com.autodrive.phone.media

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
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
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.support.v4.media.MediaBrowserCompat
import android.util.Base64
import com.autodrive.phone.PhoneRuntime
import com.autodrive.phone.data.PhoneSettings
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.phone.service.CompanionForegroundService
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

    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private lateinit var runtime: PhoneRuntime
    private lateinit var audioManager: AudioManager
    private lateinit var mediaSessionManager: MediaSessionManager

    private var activeController: MediaController? = null
    private var volumeReceiverRegistered: Boolean = false
    private var bluetoothReceiverRegistered: Boolean = false
    private var mediaBrowser: MediaBrowserCompat? = null
    private var mediaBrowserPackage: String? = null
    private val indexedLibraryTracks = CopyOnWriteArrayList<IndexedTrack>()
    private val nonEmptyBrowsableIds = ConcurrentHashMap.newKeySet<String>()
    private val emptyOrFailedBrowsableIds = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var indexedPackageName: String = ""
    private var libraryIndexJob: Job? = null

    @Volatile
    private var allowedPackages: Set<String> = PhoneSettings.DEFAULT_NOTIFICATION_PACKAGES

    private val cachedReplies = ConcurrentHashMap<String, CachedNotificationReply>()

    @Volatile
    private var lastTitle: String = ""

    @Volatile
    private var lastArtworkHash: Long = 0L

    @Volatile
    private var lastSentArtworkHash: Long = 0L

    @Volatile
    private var cachedArtworkBase64: String? = null

    private var artworkRecheckJob: Job? = null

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

            val btDevice: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }

            val carBtPrefs = runtime.carBluetoothPrefs
            if (!carBtPrefs.state.value.autoTriggerEnabled) return
            if (!carBtPrefs.matchesTargetDevice(btDevice)) return

            if (isConnectedEvent) {
                carBtPrefs.setLastKnownTargetConnected(true)
                carBtPrefs.recordBtEvent("BT connesso", "Avvio riconnessione rapida...")
                CompanionForegroundService.startAutoConnect(applicationContext)
            } else {
                carBtPrefs.setLastKnownTargetConnected(false)
                carBtPrefs.recordBtEvent("BT disconnesso", "In attesa del Bluetooth auto")
                CompanionForegroundService.stopAutoConnect(applicationContext)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runtime = PhoneRuntime.getInstance(applicationContext)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        mediaSessionManager =
            getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager

        registerCarBluetoothReceiver()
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
        _listenerConnected.value = false
        unregisterCarBluetoothReceiver()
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
                    is AutoMessage.NotificationAction -> handleNotificationAction(message)
                    is AutoMessage.RequestMediaLibrary -> launch { handleRequestMediaLibrary(message) }
                    is AutoMessage.PlayMediaItem -> handlePlayMediaItem(message)
                    is AutoMessage.SearchAndPlayMusic -> launch { handleSearchAndPlayMusic(message.query) }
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

    private fun triggerBackgroundLibraryIndexing(packageName: String) {
        if (packageName.isBlank()) return
        if (indexedPackageName == packageName && (libraryIndexJob?.isActive == true || indexedLibraryTracks.isNotEmpty())) {
            return
        }
        indexedPackageName = packageName
        indexedLibraryTracks.clear()
        nonEmptyBrowsableIds.clear()
        emptyOrFailedBrowsableIds.clear()

        libraryIndexJob?.cancel()
        libraryIndexJob = scope.launch {
            runCatching {
                val (rootOk, rootItems) = browseActiveMediaService(packageName, null)
                if (!rootOk || rootItems.isEmpty()) return@launch
                cachePlayableItems(rootItems)

                val browsableRoots = rootItems.filter { it.isBrowsable }.take(12)
                for (rootCat in browsableRoots) {
                    if (indexedLibraryTracks.size >= MAX_INDEXED_TRACKS) break
                    val (catOk, children) = browseActiveMediaService(packageName, rootCat.mediaId)
                    val usable = children.filter { it.isPlayable || it.isBrowsable }
                    if (catOk && usable.isNotEmpty()) {
                        nonEmptyBrowsableIds.add(rootCat.mediaId)
                        cachePlayableItems(usable)
                        // Descend one more level into playlists/albums if present.
                        for (sub in usable.filter { it.isBrowsable }.take(6)) {
                            if (indexedLibraryTracks.size >= MAX_INDEXED_TRACKS) break
                            val (subOk, subChildren) = browseActiveMediaService(packageName, sub.mediaId)
                            if (subOk && subChildren.isNotEmpty()) {
                                nonEmptyBrowsableIds.add(sub.mediaId)
                                cachePlayableItems(subChildren)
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
        if (target.contains(query)) {
            val ratio = query.length.toDouble() / target.length.toDouble()
            return (0.82 + 0.16 * ratio).coerceAtMost(0.98)
        }

        // Whole-string Levenshtein similarity
        val maxLen = max(query.length, target.length)
        val fullSim = 1.0 - (levenshteinDistance(query, target).toDouble() / maxLen.toDouble())

        // Token-level partial/fuzzy word matching (handles minor voice transcription typos)
        val qTokens = query.split(' ').filter { it.length >= 2 }
        val tTokens = target.split(' ').filter { it.length >= 2 }
        if (qTokens.isEmpty() || tTokens.isEmpty()) return fullSim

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
        return max(fullSim, tokenAvg)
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
            runtime.connector.state
                .map { it.wsStatus == WsClientStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        pushCurrentMediaState(forceIncludeArtwork = true)
                    }
                }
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

            MediaAction.NEXT -> controls?.skipToNext()
            MediaAction.PREV -> controls?.skipToPrevious()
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
            } catch (_: Throwable) {
                // Guard against vendor ArrayMap / RemoteException / Binder errors on Dispatchers.IO.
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

    private fun computeCurrentPositionMs(playback: PlaybackState?, durationMs: Long): Long {
        if (playback == null) return 0L
        var pos = playback.position.coerceAtLeast(0L)
        if (playback.state == PlaybackState.STATE_PLAYING && playback.lastPositionUpdateTime > 0L) {
            val elapsed = (SystemClock.elapsedRealtime() - playback.lastPositionUpdateTime)
                .coerceAtLeast(0L)
            pos += (elapsed * playback.playbackSpeed).toLong()
        }
        return if (durationMs > 0L) pos.coerceIn(0L, durationMs) else pos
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

    private fun unregisterCarBluetoothReceiver() {
        if (!bluetoothReceiverRegistered) return
        runCatching { unregisterReceiver(carBluetoothReceiver) }
        bluetoothReceiverRegistered = false
    }

    companion object {
        private const val MAX_ARTWORK_DIMENSION_PX: Int = 256
        private const val ARTWORK_JPEG_QUALITY: Int = 75
        private const val MAX_CACHED_REPLIES: Int = 50
        private const val MAX_LIBRARY_ITEMS: Int = 80
        private const val MAX_INDEXED_TRACKS: Int = 400
        private const val FUZZY_MATCH_THRESHOLD: Double = 0.70
        private const val MEDIA_BROWSER_TIMEOUT_MS: Long = 3_500L
        private const val VOLUME_CHANGED_ACTION: String = "android.media.VOLUME_CHANGED_ACTION"

        private val _listenerConnected = MutableStateFlow(false)
        val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()
    }
}
