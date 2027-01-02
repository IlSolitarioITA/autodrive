package com.autodrive.phone.ota

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.provider.Settings
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import com.autodrive.phone.BuildConfig
import com.autodrive.phone.MainActivity
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WifiLinkStatus
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.NetworkConfig
import com.autodrive.protocol.ProtocolJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@Serializable
data class RemoteOtaManifest(
    val versionCode: Long,
    val versionName: String,
    val sha256: String,
    val apkUrl: String,
)

@Serializable
data class RemoteOtaReleaseBundle(
    val headunit: RemoteOtaManifest? = null,
    val phone: RemoteOtaManifest? = null,
)

@Serializable
private data class GitHubReleaseResponse(
    val assets: List<GitHubReleaseAsset> = emptyList(),
)

@Serializable
private data class GitHubReleaseAsset(
    val name: String,
    @SerialName("browser_download_url")
    val browserDownloadUrl: String,
)

enum class PhoneOtaStatus {
    IDLE,
    CHECKING,
    DOWNLOADING,
    READY_TO_OFFER,
    OFFERED,
    TRANSFERRING,
    COMPLETED,
    UP_TO_DATE,
    DECLINED,
    ERROR,
}

data class PhoneOtaState(
    val status: PhoneOtaStatus = PhoneOtaStatus.IDLE,
    val repoUrl: String = "",
    val tabletVersionRaw: String? = null,
    val tabletVersionCode: Long? = null,
    val remoteVersionName: String? = null,
    val remoteVersionCode: Long? = null,
    val downloadProgress: Float = 0f,
    val transferProgress: Float = 0f,
    val statusMessage: String = "Configura il repository GitHub per gli aggiornamenti OTA",
    val phoneLocalVersionName: String = BuildConfig.VERSION_NAME,
    val phoneLocalVersionCode: Long = BuildConfig.VERSION_CODE.toLong(),
    val phoneUpdateAvailable: RemoteOtaManifest? = null,
    val phoneUpdateDownloading: Boolean = false,
    val phoneUpdateProgress: Float = 0f,
    val phoneUpdateMessage: String? = null,
)

class OtaManagerPhone(
    context: Context,
    private val preferences: PhonePreferences,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    private val otaCacheDir = File(appContext.cacheDir, "ota").apply { mkdirs() }
    private val cachedHeadunitApkFile = File(otaCacheDir, "headunit-release.apk")
    private val cachedPhoneApkFile = File(otaCacheDir, "phone-release.apk")

    @Volatile
    private var verifiedHeadunitManifest: RemoteOtaManifest? = null

    @Volatile
    private var localApkServerSocket: ServerSocket? = null
    private var localApkServerJob: Job? = null

    private var checkJob: Job? = null
    private var transferJob: Job? = null
    private var phoneUpdateJob: Job? = null

    private val _state = MutableStateFlow(PhoneOtaState(repoUrl = DEFAULT_OWNER_REPO))
    val state: StateFlow<PhoneOtaState> = _state.asStateFlow()

    init {
        observePreferences()
        observeConnectionAndMessages()
        // Automatically check for updates on app launch over cellular 4G/5G.
        checkForUpdates()
    }

    fun checkForUpdates(
        explicitRepoUrl: String? = null,
        autoInstallPhoneUpdate: Boolean = false,
    ) {
        if (checkJob?.isActive == true) return
        checkJob = scope.launch {
            val rawRepo = explicitRepoUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: preferences.settings.first().otaRepoUrl.trim().takeIf { it.isNotEmpty() }
                ?: DEFAULT_OWNER_REPO
            val ownerRepo = normalizeOwnerRepo(rawRepo) ?: DEFAULT_OWNER_REPO

            _state.update {
                it.copy(
                    status = PhoneOtaStatus.CHECKING,
                    repoUrl = ownerRepo,
                    downloadProgress = 0f,
                    statusMessage = "Controllo aggiornamenti su GitHub Releases ($ownerRepo)...",
                )
            }

            val (cellularNet, releaseCellularCallback) = acquireCellularNetworkForOta()
            val connState = connector.state.value
            val onOfflineHeadunitWifi =
                connState.wifiStatus == WifiLinkStatus.CONNECTED || connState.wsStatus == WsClientStatus.CONNECTED
            if (cellularNet == null && onOfflineHeadunitWifi && !autoInstallPhoneUpdate) {
                releaseCellularCallback()
                // Automatic background/connect check while on headunit Wi-Fi Direct without cellular yet:
                // silently defer instead of failing with UnknownHostException.
                _state.update {
                    it.copy(
                        status = PhoneOtaStatus.IDLE,
                        statusMessage = "In attesa rete 4G/5G per controllo OTA...",
                    )
                }
                return@launch
            }
            val client = buildOutboundHttpClient(cellularNet)

            try {
                val bundle = fetchLatestReleaseBundle(client, ownerRepo)
                if (bundle == null || (bundle.headunit == null && bundle.phone == null)) {
                    _state.update {
                        it.copy(
                            status = PhoneOtaStatus.ERROR,
                            statusMessage = "Nessun file version.json valido trovato nell'ultima GitHub Release.",
                        )
                    }
                    return@launch
                }

                // 1. Evaluate Phone self-update against BuildConfig.VERSION_CODE
                val phoneManifest = bundle.phone
                val localPhoneCode = BuildConfig.VERSION_CODE.toLong()
                if (phoneManifest != null && phoneManifest.versionCode > localPhoneCode) {
                    _state.update {
                        it.copy(
                            phoneUpdateAvailable = phoneManifest,
                            phoneUpdateMessage = "Nuova versione app telefono disponibile: v${phoneManifest.versionName}",
                        )
                    }
                    if (autoInstallPhoneUpdate) {
                        // User manually clicked "Controlla aggiornamento" in foreground: no notification,
                        // start download + installer immediately.
                        cancelPhoneUpdateNotification()
                        downloadAndInstallPhoneUpdate()
                    } else if (!isAppInForeground()) {
                        // Background automatic check: show notification only when app is not in foreground.
                        showPhoneUpdateNotification(phoneManifest)
                    }
                } else {
                    _state.update {
                        it.copy(
                            phoneUpdateAvailable = null,
                            phoneUpdateMessage = if (phoneManifest != null) {
                                "App telefono già aggiornata (v${BuildConfig.VERSION_NAME})."
                            } else {
                                null
                            },
                        )
                    }
                }

                // 2. Evaluate Headunit OTA auto-download over 4G/5G + local HTTP :8767 server
                val headunitManifest = bundle.headunit
                if (headunitManifest == null) {
                    _state.update {
                        it.copy(
                            status = PhoneOtaStatus.UP_TO_DATE,
                            statusMessage = "Nessun pacchetto headunit presente in version.json.",
                        )
                    }
                    return@launch
                }

                val tabletCode = _state.value.tabletVersionCode
                _state.update {
                    it.copy(
                        remoteVersionCode = headunitManifest.versionCode,
                        remoteVersionName = headunitManifest.versionName,
                    )
                }

                if (tabletCode != null && headunitManifest.versionCode <= tabletCode) {
                    _state.update {
                        it.copy(
                            status = PhoneOtaStatus.UP_TO_DATE,
                            statusMessage = "Tablet già aggiornato (v${headunitManifest.versionName}, code $tabletCode).",
                        )
                    }
                    return@launch
                }

                val hasSha = headunitManifest.sha256.isNotBlank()
                val alreadyValid = cachedHeadunitApkFile.exists() &&
                    cachedHeadunitApkFile.length() > 0L &&
                    (!hasSha || computeSha256(cachedHeadunitApkFile).equals(headunitManifest.sha256, ignoreCase = true))

                if (!alreadyValid) {
                    _state.update {
                        it.copy(
                            status = PhoneOtaStatus.DOWNLOADING,
                            downloadProgress = 0f,
                            statusMessage = "Download automatico APK tablet v${headunitManifest.versionName} su 4G/5G...",
                        )
                    }
                    downloadApk(client, headunitManifest.apkUrl, cachedHeadunitApkFile) { fraction ->
                        _state.update { it.copy(downloadProgress = fraction) }
                    }

                    if (hasSha) {
                        val actualHash = computeSha256(cachedHeadunitApkFile)
                        if (!actualHash.equals(headunitManifest.sha256, ignoreCase = true)) {
                            cachedHeadunitApkFile.delete()
                            verifiedHeadunitManifest = null
                            _state.update {
                                it.copy(
                                    status = PhoneOtaStatus.ERROR,
                                    statusMessage = "SHA-256 non valido per headunit-release.apk. File scartato.",
                                )
                            }
                            return@launch
                        }
                    }
                }

                verifiedHeadunitManifest = headunitManifest
                startLocalApkHttpServer()
                _state.update {
                    it.copy(
                        status = PhoneOtaStatus.READY_TO_OFFER,
                        downloadProgress = 1f,
                        statusMessage = "APK tablet v${headunitManifest.versionName} pronto sul telefono (${cachedHeadunitApkFile.length() / 1024} KB).",
                    )
                }

                sendUpdateReadyIfConnected()
            } catch (t: Throwable) {
                DiagnosticLogger.logError("OTA", "Errore controllo OTA", t)
                _state.update {
                    it.copy(
                        status = PhoneOtaStatus.ERROR,
                        statusMessage = "Errore controllo OTA: ${t.message}",
                    )
                }
            } finally {
                releaseCellularCallback()
            }
        }
    }

    fun downloadAndInstallPhoneUpdate() {
        val manifest = _state.value.phoneUpdateAvailable ?: return
        if (phoneUpdateJob?.isActive == true) return

        if (!appContext.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { appContext.startActivity(settingsIntent) }
            _state.update {
                it.copy(
                    phoneUpdateMessage = "Abilita 'Installa app sconosciute' per AutoDrive e ripremi Aggiorna App Telefono.",
                )
            }
            return
        }

        cancelPhoneUpdateNotification()
        phoneUpdateJob = scope.launch {
            _state.update {
                it.copy(
                    phoneUpdateDownloading = true,
                    phoneUpdateProgress = 0f,
                    phoneUpdateMessage = "Download app telefono v${manifest.versionName}...",
                )
            }

            val (cellularNet, releaseCellularCallback) = acquireCellularNetworkForOta()
            val client = buildOutboundHttpClient(cellularNet)

            try {
                val hasSha = manifest.sha256.isNotBlank()
                val alreadyValid = cachedPhoneApkFile.exists() &&
                    cachedPhoneApkFile.length() > 0L &&
                    (!hasSha || computeSha256(cachedPhoneApkFile).equals(manifest.sha256, ignoreCase = true))

                if (!alreadyValid) {
                    downloadApk(client, manifest.apkUrl, cachedPhoneApkFile) { fraction ->
                        _state.update { it.copy(phoneUpdateProgress = fraction) }
                    }
                    if (hasSha) {
                        val actualHash = computeSha256(cachedPhoneApkFile)
                        if (!actualHash.equals(manifest.sha256, ignoreCase = true)) {
                            cachedPhoneApkFile.delete()
                            _state.update {
                                it.copy(
                                    phoneUpdateDownloading = false,
                                    phoneUpdateProgress = 0f,
                                    phoneUpdateMessage = "Verifica SHA-256 fallita per phone-release.apk.",
                                )
                            }
                            return@launch
                        }
                    }
                }

                val apkUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    cachedPhoneApkFile,
                )

                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK,
                    )
                }

                cancelPhoneUpdateNotification()
                withContext(Dispatchers.Main) {
                    appContext.startActivity(installIntent)
                }

                _state.update {
                    it.copy(
                        phoneUpdateDownloading = false,
                        phoneUpdateProgress = 1f,
                        phoneUpdateMessage = "Installer Android avviato per v${manifest.versionName}.",
                    )
                }
            } catch (t: Throwable) {
                DiagnosticLogger.logError("OTA", "Errore aggiornamento app telefono", t)
                _state.update {
                    it.copy(
                        phoneUpdateDownloading = false,
                        phoneUpdateMessage = "Errore aggiornamento app telefono: ${t.message}",
                    )
                }
            } finally {
                releaseCellularCallback()
            }
        }
    }

    private fun observePreferences() {
        scope.launch {
            preferences.settings.collect { settings ->
                _state.update { it.copy(repoUrl = settings.otaRepoUrl) }
            }
        }
    }

    private fun observeConnectionAndMessages() {
        scope.launch {
            connector.state
                .map { Triple(it.wsStatus, it.peerAppVersion, it.cellularActive) }
                .distinctUntilChanged()
                .collect { (wsStatus, peerVersion, cellularActive) ->
                    if (!peerVersion.isNullOrBlank()) {
                        val parsedCode = parseVersionCode(peerVersion)
                        _state.update {
                            it.copy(
                                tabletVersionRaw = peerVersion,
                                tabletVersionCode = parsedCode,
                            )
                        }
                    }

                    if (wsStatus == WsClientStatus.CONNECTED) {
                        if (verifiedHeadunitManifest != null) {
                            sendUpdateReadyIfConnected()
                        }
                        checkForUpdates()
                    }
                }
        }

        scope.launch {
            connector.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.Handshake -> {
                        val parsedCode = message.versionCode ?: parseVersionCode(message.appVersion)
                        _state.update {
                            it.copy(
                                tabletVersionRaw = message.appVersion,
                                tabletVersionCode = parsedCode,
                            )
                        }
                        if (verifiedHeadunitManifest != null) {
                            sendUpdateReadyIfConnected()
                        } else {
                            checkForUpdates()
                        }
                    }

                    is AutoMessage.OtaRequest -> {
                        if (message.accept) {
                            startChunkTransfer()
                        } else {
                            _state.update {
                                it.copy(
                                    status = PhoneOtaStatus.DECLINED,
                                    statusMessage = "Aggiornamento posticipato dal tablet.",
                                )
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }
    }

    private suspend fun sendUpdateReadyIfConnected() {
        val manifest = verifiedHeadunitManifest ?: return
        if (!cachedHeadunitApkFile.exists() || cachedHeadunitApkFile.length() <= 0L) return
        if (connector.state.value.wsStatus != WsClientStatus.CONNECTED) return

        val tabletCode = _state.value.tabletVersionCode
        if (tabletCode != null && manifest.versionCode <= tabletCode) {
            _state.update {
                it.copy(
                    status = PhoneOtaStatus.UP_TO_DATE,
                    statusMessage = "Tablet già aggiornato alla v${manifest.versionName}.",
                )
            }
            return
        }

        startLocalApkHttpServer()
        val phoneWifiIp = resolvePhoneLocalWifiIp()
        if (phoneWifiIp.isNullOrBlank()) {
            // Fallback to legacy chunk offer if Wi-Fi IP could not be resolved.
            sendLegacyOfferIfConnected(manifest)
            return
        }

        val localPhoneCode = BuildConfig.VERSION_CODE.toLong()
        val localPhoneName = BuildConfig.VERSION_NAME
        val phoneRemote = _state.value.phoneUpdateAvailable
        val remoteCode = maxOf(manifest.versionCode, phoneRemote?.versionCode ?: 0L)
        val remoteName = phoneRemote?.versionName?.takeIf { it.isNotBlank() } ?: manifest.versionName
        val isPhoneUpToDate = localPhoneCode >= remoteCode

        val localUrl = "http://$phoneWifiIp:${NetworkConfig.OTA_HTTP_PORT}$OTA_APK_ENDPOINT"
        val sent = connector.send(
            AutoMessage.OtaUpdateReady(
                versionCode = manifest.versionCode,
                versionName = manifest.versionName,
                localUrl = localUrl,
                sizeBytes = cachedHeadunitApkFile.length(),
                sha256 = manifest.sha256.takeIf { it.isNotBlank() },
                phoneVersionName = localPhoneName,
                phoneVersionCode = localPhoneCode,
                remoteVersionName = remoteName,
                remoteVersionCode = remoteCode,
                isPhoneUpToDate = isPhoneUpToDate,
            ),
        )
        if (sent) {
            _state.update {
                it.copy(
                    status = PhoneOtaStatus.OFFERED,
                    statusMessage = if (isPhoneUpToDate) {
                        "Aggiornamento v${manifest.versionName} notificato al tablet via Wi-Fi locale (:8767)."
                    } else {
                        "Aggiornamento v${manifest.versionName} segnalato al tablet (bloccato finché il telefono non è aggiornato)."
                    },
                )
            }
        }
    }

    private suspend fun sendLegacyOfferIfConnected(manifest: RemoteOtaManifest) {
        val localPhoneCode = BuildConfig.VERSION_CODE.toLong()
        val localPhoneName = BuildConfig.VERSION_NAME
        val phoneRemote = _state.value.phoneUpdateAvailable
        val remoteCode = maxOf(manifest.versionCode, phoneRemote?.versionCode ?: 0L)
        val remoteName = phoneRemote?.versionName?.takeIf { it.isNotBlank() } ?: manifest.versionName
        val isPhoneUpToDate = localPhoneCode >= remoteCode

        val sent = connector.send(
            AutoMessage.OtaOffer(
                versionCode = manifest.versionCode,
                versionName = manifest.versionName,
                sha256 = manifest.sha256,
                totalBytes = cachedHeadunitApkFile.length(),
                phoneVersionName = localPhoneName,
                phoneVersionCode = localPhoneCode,
                remoteVersionName = remoteName,
                remoteVersionCode = remoteCode,
                isPhoneUpToDate = isPhoneUpToDate,
            ),
        )
        if (sent) {
            _state.update {
                it.copy(
                    status = PhoneOtaStatus.OFFERED,
                    statusMessage = "Offerta OTA v${manifest.versionName} inviata al tablet.",
                )
            }
        }
    }

    private fun startLocalApkHttpServer() {
        if (localApkServerJob?.isActive == true) return
        localApkServerJob = scope.launch {
            var server: ServerSocket? = null
            try {
                server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), NetworkConfig.OTA_HTTP_PORT), 16)
                }
                localApkServerSocket = server
                while (isActive && !server.isClosed) {
                    val client = try {
                        server.accept()
                    } catch (_: SocketException) {
                        break
                    }
                    launch { serveApkHttpClient(client) }
                }
            } catch (_: Throwable) {
                // Port unavailable or server stopped.
            } finally {
                runCatching { server?.close() }
                if (localApkServerSocket === server) {
                    localApkServerSocket = null
                }
            }
        }
    }

    private fun serveApkHttpClient(client: Socket) {
        try {
            client.soTimeout = 15_000
            val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.US_ASCII))
            val requestLine = reader.readLine().orEmpty()
            while (true) {
                val header = reader.readLine()
                if (header.isNullOrEmpty()) break
            }

            val out = BufferedOutputStream(client.getOutputStream(), STREAM_BUFFER_SIZE)
            val apkFile = cachedHeadunitApkFile
            if (!requestLine.startsWith("GET $OTA_APK_ENDPOINT") || !apkFile.exists()) {
                val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                out.write(notFound.toByteArray(Charsets.US_ASCII))
                out.flush()
                return
            }

            val totalBytes = apkFile.length()
            val headers = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: application/vnd.android.package-archive\r\n")
                append("Content-Length: $totalBytes\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(headers.toByteArray(Charsets.US_ASCII))

            _state.update {
                it.copy(
                    status = PhoneOtaStatus.TRANSFERRING,
                    transferProgress = 0f,
                    statusMessage = "Invio APK al tablet tramite Wi-Fi Direct (:8767)...",
                )
            }

            var sentBytes = 0L
            BufferedInputStream(FileInputStream(apkFile), STREAM_BUFFER_SIZE).use { input ->
                val buffer = ByteArray(STREAM_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    sentBytes += read
                    if (totalBytes > 0L) {
                        val frac = (sentBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        _state.update { it.copy(transferProgress = frac) }
                    }
                }
            }
            out.flush()
            _state.update {
                it.copy(
                    status = PhoneOtaStatus.COMPLETED,
                    transferProgress = 1f,
                    statusMessage = "APK inviato al tablet con successo.",
                )
            }
        } catch (_: Throwable) {
            // Client disconnected.
        } finally {
            runCatching { client.close() }
        }
    }

    private fun resolvePhoneLocalWifiIp(): String? {
        connector.getLocalWifiIp()?.let { return it }
        return runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .mapNotNull { it.hostAddress }
                .firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") }
        }.getOrNull()
    }

    /**
     * Resolves an active cellular 4G/5G [Network], actively requesting one from [ConnectivityManager]
     * if Android put mobile data on standby while connected to the tablet's local Wi-Fi Direct.
     */
    private suspend fun acquireCellularNetworkForOta(): Pair<Network?, () -> Unit> {
        resolveCellularNetwork()?.let { existing ->
            return existing to {}
        }

        val deferred = CompletableDeferred<Network?>()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!deferred.isCompleted) deferred.complete(network)
            }

            override fun onUnavailable() {
                if (!deferred.isCompleted) deferred.complete(null)
            }
        }

        val registered = runCatching {
            connectivityManager.requestNetwork(request, callback, 3_000)
            true
        }.getOrDefault(false)

        if (!registered) {
            return null to {}
        }

        val acquired = withTimeoutOrNull(3_200L) { deferred.await() }
        if (acquired == null) {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
            return null to {}
        }
        return acquired to {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveCellularNetwork(): Network? {
        connector.getCellularNetwork()?.let { return it }
        return runCatching {
            connectivityManager.allNetworks.firstOrNull { network ->
                val caps = connectivityManager.getNetworkCapabilities(network)
                caps != null &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
        }.getOrNull()
    }

    private fun isAppInForeground(): Boolean {
        return runCatching {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }.getOrDefault(false)
    }

    private fun cancelPhoneUpdateNotification() {
        runCatching {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(OTA_NOTIFICATION_ID)
        }
    }

    private fun showPhoneUpdateNotification(manifest: RemoteOtaManifest) {
        runCatching {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                OTA_NOTIFICATION_CHANNEL_ID,
                "Aggiornamenti AutoDrive",
                NotificationManager.IMPORTANCE_HIGH,
            )
            manager.createNotificationChannel(channel)

            val openIntent = Intent(appContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NEW_TASK
                putExtra(EXTRA_OPEN_OTA_UPDATE, true)
            }
            val pendingIntent = PendingIntent.getActivity(
                appContext,
                OTA_NOTIFICATION_ID,
                openIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

            val notification = NotificationCompat.Builder(appContext, OTA_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Aggiornamento AutoDrive v${manifest.versionName} disponibile")
                .setContentText("Tocca per aggiornare AutoDrive Telefono.")
                .setAutoCancel(true)
                .setContentIntent(pendingIntent)
                .build()

            manager.notify(OTA_NOTIFICATION_ID, notification)
        }
    }

    private fun startChunkTransfer() {
        if (transferJob?.isActive == true) return
        val manifest = verifiedHeadunitManifest ?: return
        if (!cachedHeadunitApkFile.exists()) {
            _state.update {
                it.copy(
                    status = PhoneOtaStatus.ERROR,
                    statusMessage = "APK OTA non presente in cache.",
                )
            }
            return
        }

        transferJob = scope.launch {
            val totalBytes = cachedHeadunitApkFile.length().coerceAtLeast(1L)
            _state.update {
                it.copy(
                    status = PhoneOtaStatus.TRANSFERRING,
                    transferProgress = 0f,
                    statusMessage = "Invio APK v${manifest.versionName} al tablet (blocchi 32KB)...",
                )
            }

            try {
                FileInputStream(cachedHeadunitApkFile).use { input ->
                    val buffer = ByteArray(NetworkConfig.OTA_CHUNK_SIZE)
                    var offset = 0L

                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break

                        val chunkBytes = if (read == buffer.size) buffer else buffer.copyOf(read)
                        val nextOffset = offset + read
                        val isLast = nextOffset >= totalBytes

                        val sent = connector.send(
                            AutoMessage.OtaChunk(
                                offset = offset,
                                dataBase64 = Base64.encodeToString(chunkBytes, Base64.NO_WRAP),
                                isLast = isLast,
                            ),
                        )
                        if (!sent) {
                            throw IllegalStateException("Connessione WebSocket interrotta durante invio OTA")
                        }

                        offset = nextOffset
                        val progress = (offset.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        _state.update { it.copy(transferProgress = progress) }
                    }
                }

                _state.update {
                    it.copy(
                        status = PhoneOtaStatus.COMPLETED,
                        transferProgress = 1f,
                        statusMessage = "Trasferimento OTA v${manifest.versionName} completato.",
                    )
                }
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        status = PhoneOtaStatus.ERROR,
                        statusMessage = "Errore trasferimento OTA: ${t.message}",
                    )
                }
            }
        }
    }

    private fun fetchLatestReleaseBundle(
        client: OkHttpClient,
        ownerRepo: String,
    ): RemoteOtaReleaseBundle? {
        // Primary direct fetch: https://github.com/<owner/repo>/releases/latest/download/version.json
        val directUrl = "https://github.com/$ownerRepo/releases/latest/download/version.json"
        val directBody = runCatching {
            val req = Request.Builder()
                .url(directUrl)
                .header("User-Agent", "AutoDrive-Phone-OTA")
                .build()
            client.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.body?.string()?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()

        val manifestBody = directBody ?: run {
            val releaseRequest = Request.Builder()
                .url("https://api.github.com/repos/$ownerRepo/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "AutoDrive-Phone-OTA")
                .build()

            val releaseBody = client.newCall(releaseRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("GitHub API HTTP ${response.code}")
                }
                response.body?.string().orEmpty()
            }

            val release = ProtocolJson.json.decodeFromString(
                GitHubReleaseResponse.serializer(),
                releaseBody,
            )
            val versionAsset = release.assets.firstOrNull {
                it.name.equals("version.json", ignoreCase = true)
            } ?: return null

            val manifestRequest = Request.Builder()
                .url(versionAsset.browserDownloadUrl)
                .header("User-Agent", "AutoDrive-Phone-OTA")
                .build()

            client.newCall(manifestRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("version.json HTTP ${response.code}")
                }
                response.body?.string().orEmpty()
            }
        }

        val jsonObj = JSONObject(manifestBody)
        val topVersionCode = jsonObj.optLong("versionCode", 0L)
        val topVersionName = jsonObj.optString("versionName", "").trim()
        val topPhoneUrl = jsonObj.optString("phoneApkUrl", "").trim()
        val topHeadunitUrl = jsonObj.optString("headunitApkUrl", "").trim()

        if (topVersionCode > 0L && (topPhoneUrl.isNotBlank() || topHeadunitUrl.isNotBlank())) {
            val phoneSha = jsonObj.optString("phoneSha256", "").trim()
            val headunitSha = jsonObj.optString("headunitSha256", "").trim()
            return RemoteOtaReleaseBundle(
                phone = if (topPhoneUrl.isNotBlank()) {
                    RemoteOtaManifest(
                        versionCode = topVersionCode,
                        versionName = topVersionName.ifBlank { topVersionCode.toString() },
                        sha256 = phoneSha,
                        apkUrl = topPhoneUrl,
                    )
                } else {
                    null
                },
                headunit = if (topHeadunitUrl.isNotBlank()) {
                    RemoteOtaManifest(
                        versionCode = topVersionCode,
                        versionName = topVersionName.ifBlank { topVersionCode.toString() },
                        sha256 = headunitSha,
                        apkUrl = topHeadunitUrl,
                    )
                } else {
                    null
                },
            )
        }

        val root = ProtocolJson.json.parseToJsonElement(manifestBody).jsonObject
        return if (root.containsKey("headunit") || root.containsKey("phone")) {
            ProtocolJson.json.decodeFromString(RemoteOtaReleaseBundle.serializer(), manifestBody)
        } else {
            // Legacy flat version.json fallback (headunit only).
            val legacy = ProtocolJson.json.decodeFromString(RemoteOtaManifest.serializer(), manifestBody)
            RemoteOtaReleaseBundle(headunit = legacy, phone = null)
        }
    }

    private fun downloadApk(
        client: OkHttpClient,
        apkUrl: String,
        targetFile: File,
        onProgress: (Float) -> Unit,
    ) {
        val parentDir = targetFile.parentFile
        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }
        if (parentDir != null && !parentDir.exists()) {
            throw IllegalStateException("Impossibile creare la cartella OTA: ${parentDir.absolutePath}")
        }

        val tempFile = File(parentDir, "${targetFile.name}.part")
        if (tempFile.exists()) {
            tempFile.delete()
        }

        val request = Request.Builder()
            .url(apkUrl)
            .header("User-Agent", "AutoDrive-Phone-OTA")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Download APK HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("Empty APK response body")
            val totalLength = body.contentLength()
            var downloaded = 0L

            if (parentDir != null && !parentDir.exists()) {
                parentDir.mkdirs()
            }
            if (parentDir != null && !parentDir.exists()) {
                throw IllegalStateException("Cartella OTA non disponibile: ${parentDir.absolutePath}")
            }
            if (tempFile.exists()) {
                tempFile.delete()
            }

            body.byteStream().use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (totalLength > 0L) {
                            onProgress((downloaded.toFloat() / totalLength.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                    output.flush()
                }
            }
        }

        if (parentDir != null && !parentDir.exists()) {
            parentDir.mkdirs()
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
    }

    private fun buildOutboundHttpClient(cellularNetwork: Network?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)

        if (cellularNetwork != null) {
            builder.socketFactory(cellularNetwork.socketFactory)
            builder.dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        cellularNetwork.getAllByName(hostname).toList()
                },
            )
        }
        return builder.build()
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun normalizeOwnerRepo(raw: String): String? {
        val cleaned = raw.trim()
            .removePrefix("https://github.com/")
            .removePrefix("http://github.com/")
            .removePrefix("github.com/")
            .removeSuffix(".git")
            .trim('/')
        val parts = cleaned.split('/')
        return if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
            "${parts[0]}/${parts[1]}"
        } else {
            null
        }
    }

    private fun parseVersionCode(appVersion: String): Long? {
        val parenMatch = Regex("""\((\d+)\)""").find(appVersion)
        if (parenMatch != null) {
            return parenMatch.groupValues[1].toLongOrNull()
        }
        val parts = appVersion.trim().removePrefix("v").split('.')
        if (parts.size == 3) {
            val maj = parts[0].toLongOrNull() ?: return null
            val min = parts[1].toLongOrNull() ?: return null
            val pat = parts[2].toLongOrNull() ?: return null
            return maj * 10_000L + min * 100L + pat
        }
        return appVersion.trim().toLongOrNull()
    }

    companion object {
        const val DEFAULT_OWNER_REPO: String = "IlSolitarioITA/autodrive"
        const val OTA_APK_ENDPOINT: String = "/headunit-release.apk"
        const val EXTRA_OPEN_OTA_UPDATE: String = "extra_open_ota_update"
        private const val STREAM_BUFFER_SIZE: Int = 16 * 1024
        private const val OTA_NOTIFICATION_CHANNEL_ID: String = "autodrive_ota_updates"
        private const val OTA_NOTIFICATION_ID: Int = 3001
    }
}
