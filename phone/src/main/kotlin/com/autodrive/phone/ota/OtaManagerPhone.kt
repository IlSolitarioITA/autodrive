package com.autodrive.phone.ota

import android.content.Context
import android.net.Network
import android.util.Base64
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.WsClientStatus
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.NetworkConfig
import com.autodrive.protocol.ProtocolJson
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
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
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
)

class OtaManagerPhone(
    context: Context,
    private val preferences: PhonePreferences,
    private val connector: DualNetworkConnector,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val otaCacheDir = File(appContext.cacheDir, "ota").apply { mkdirs() }
    private val cachedApkFile = File(otaCacheDir, "headunit-release.apk")

    @Volatile
    private var verifiedManifest: RemoteOtaManifest? = null

    private var checkJob: Job? = null
    private var transferJob: Job? = null

    private val _state = MutableStateFlow(PhoneOtaState())
    val state: StateFlow<PhoneOtaState> = _state.asStateFlow()

    init {
        observePreferences()
        observeConnectionAndMessages()
    }

    fun checkForUpdates(explicitRepoUrl: String? = null) {
        if (checkJob?.isActive == true) return
        checkJob = scope.launch {
            val rawRepo = explicitRepoUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: preferences.settings.first().otaRepoUrl.trim()
            val ownerRepo = normalizeOwnerRepo(rawRepo)
            if (ownerRepo == null) {
                _state.update {
                    it.copy(
                        status = PhoneOtaStatus.ERROR,
                        statusMessage = "Repository GitHub non valido (usa owner/repo o https://github.com/owner/repo)",
                    )
                }
                return@launch
            }

            _state.update {
                it.copy(
                    status = PhoneOtaStatus.CHECKING,
                    repoUrl = ownerRepo,
                    downloadProgress = 0f,
                    statusMessage = "Controllo GitHub Releases per $ownerRepo...",
                )
            }

            val client = buildOutboundHttpClient(connector.getCellularNetwork())

            try {
                val manifest = fetchLatestManifest(client, ownerRepo)
                if (manifest == null) {
                    _state.update {
                        it.copy(
                            status = PhoneOtaStatus.ERROR,
                            statusMessage = "Nessun file version.json trovato nell'ultima GitHub Release.",
                        )
                    }
                    return@launch
                }

                val tabletCode = _state.value.tabletVersionCode
                _state.update {
                    it.copy(
                        remoteVersionCode = manifest.versionCode,
                        remoteVersionName = manifest.versionName,
                    )
                }

                if (tabletCode != null && manifest.versionCode <= tabletCode) {
                    _state.update {
                        it.copy(
                            status = PhoneOtaStatus.UP_TO_DATE,
                            statusMessage = "Tablet già aggiornato (v${manifest.versionName}, code $tabletCode).",
                        )
                    }
                    return@launch
                }

                // Skip re-download if already cached with matching SHA-256.
                val alreadyValid = cachedApkFile.exists() &&
                    computeSha256(cachedApkFile).equals(manifest.sha256, ignoreCase = true)

                if (!alreadyValid) {
                    _state.update {
                        it.copy(
                            status = PhoneOtaStatus.DOWNLOADING,
                            downloadProgress = 0f,
                            statusMessage = "Download APK v${manifest.versionName} su 4G/5G...",
                        )
                    }
                    downloadApk(client, manifest.apkUrl, cachedApkFile) { fraction ->
                        _state.update { it.copy(downloadProgress = fraction) }
                    }

                    val actualHash = computeSha256(cachedApkFile)
                    if (!actualHash.equals(manifest.sha256, ignoreCase = true)) {
                        cachedApkFile.delete()
                        verifiedManifest = null
                        _state.update {
                            it.copy(
                                status = PhoneOtaStatus.ERROR,
                                statusMessage = "SHA-256 non valido dopo il download. File scartato.",
                            )
                        }
                        return@launch
                    }
                }

                verifiedManifest = manifest
                _state.update {
                    it.copy(
                        status = PhoneOtaStatus.READY_TO_OFFER,
                        downloadProgress = 1f,
                        statusMessage = "APK v${manifest.versionName} pronto e verificato (${cachedApkFile.length() / 1024} KB).",
                    )
                }

                sendOfferIfConnected()
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        status = PhoneOtaStatus.ERROR,
                        statusMessage = "Errore controllo OTA: ${t.message}",
                    )
                }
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
                        if (verifiedManifest != null) {
                            sendOfferIfConnected()
                        } else if (cellularActive && _state.value.repoUrl.isNotBlank()) {
                            checkForUpdates()
                        }
                    }
                }
        }

        scope.launch {
            connector.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.Handshake -> {
                        val parsedCode = parseVersionCode(message.appVersion)
                        _state.update {
                            it.copy(
                                tabletVersionRaw = message.appVersion,
                                tabletVersionCode = parsedCode,
                            )
                        }
                        if (verifiedManifest != null) {
                            sendOfferIfConnected()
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

    private suspend fun sendOfferIfConnected() {
        val manifest = verifiedManifest ?: return
        if (!cachedApkFile.exists()) return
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

        val sent = connector.send(
            AutoMessage.OtaOffer(
                versionCode = manifest.versionCode,
                versionName = manifest.versionName,
                sha256 = manifest.sha256,
                totalBytes = cachedApkFile.length(),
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

    private fun startChunkTransfer() {
        if (transferJob?.isActive == true) return
        val manifest = verifiedManifest ?: return
        if (!cachedApkFile.exists()) {
            _state.update {
                it.copy(
                    status = PhoneOtaStatus.ERROR,
                    statusMessage = "APK OTA non presente in cache.",
                )
            }
            return
        }

        transferJob = scope.launch {
            val totalBytes = cachedApkFile.length().coerceAtLeast(1L)
            _state.update {
                it.copy(
                    status = PhoneOtaStatus.TRANSFERRING,
                    transferProgress = 0f,
                    statusMessage = "Invio APK v${manifest.versionName} al tablet (blocchi 32KB)...",
                )
            }

            try {
                FileInputStream(cachedApkFile).use { input ->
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

    private fun fetchLatestManifest(client: OkHttpClient, ownerRepo: String): RemoteOtaManifest? {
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

        val manifestBody = client.newCall(manifestRequest).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("version.json HTTP ${response.code}")
            }
            response.body?.string().orEmpty()
        }

        return ProtocolJson.json.decodeFromString(RemoteOtaManifest.serializer(), manifestBody)
    }

    private fun downloadApk(
        client: OkHttpClient,
        apkUrl: String,
        targetFile: File,
        onProgress: (Float) -> Unit,
    ) {
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.part")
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
        // Preferred Handshake format: "0.1.0 (1)"
        val parenMatch = Regex("""\((\d+)\)""").find(appVersion)
        if (parenMatch != null) {
            return parenMatch.groupValues[1].toLongOrNull()
        }
        // Fallback: semver "1.0.2" -> 10002
        val parts = appVersion.trim().removePrefix("v").split('.')
        if (parts.size == 3) {
            val maj = parts[0].toLongOrNull() ?: return null
            val min = parts[1].toLongOrNull() ?: return null
            val pat = parts[2].toLongOrNull() ?: return null
            return maj * 10_000L + min * 100L + pat
        }
        return appVersion.trim().toLongOrNull()
    }
}
