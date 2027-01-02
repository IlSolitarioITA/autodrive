package com.autodrive.headunit.ota

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import androidx.core.content.FileProvider
import com.autodrive.headunit.BuildConfig
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

enum class HeadunitOtaStatus {
    IDLE,
    OFFER_AVAILABLE,
    RECEIVING,
    VERIFYING,
    READY_TO_INSTALL,
    INSTALLING,
    INSTALLED,
    ERROR,
}

data class HeadunitOtaState(
    val status: HeadunitOtaStatus = HeadunitOtaStatus.IDLE,
    val offer: AutoMessage.OtaOffer? = null,
    val readyUpdate: AutoMessage.OtaUpdateReady? = null,
    val bytesReceived: Long = 0L,
    val progress: Float = 0f,
    val statusMessage: String = "",
    val phoneVersionName: String = "",
    val phoneVersionCode: Long = 0L,
    val remoteVersionName: String = "",
    val remoteVersionCode: Long = 0L,
    val isPhoneUpToDate: Boolean = true,
    val bannerDismissed: Boolean = false,
) {
    val hasAvailableUpdate: Boolean
        get() = readyUpdate != null || offer != null

    val availableVersionName: String
        get() = readyUpdate?.versionName
            ?: offer?.versionName
            ?: remoteVersionName
}

class OtaManagerHeadunit(
    context: Context,
    private val server: AutoDriveServer,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileMutex = Mutex()

    private val otaDir = File(appContext.cacheDir, "ota").apply { mkdirs() }
    private val incomingApkFile = File(otaDir, "incoming-headunit-update.apk")
    private var localDownloadJob: Job? = null

    private val _state = MutableStateFlow(HeadunitOtaState())
    val state: StateFlow<HeadunitOtaState> = _state.asStateFlow()

    init {
        scope.launch {
            server.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.OtaUpdateReady -> handleUpdateReady(message)
                    is AutoMessage.OtaOffer -> handleOffer(message)
                    is AutoMessage.OtaChunk -> handleChunk(message)
                    else -> Unit
                }
            }
        }
    }

    fun acceptOffer() {
        val currentState = _state.value
        if (!currentState.isPhoneUpToDate) {
            val targetVer = currentState.remoteVersionName.ifBlank { currentState.availableVersionName }
            _state.update {
                it.copy(
                    statusMessage = "Aggiorna prima AutoDrive sullo smartphone (v$targetVer) per sbloccare l'aggiornamento sul tablet",
                )
            }
            return
        }

        val ready = currentState.readyUpdate
        if (ready != null) {
            if (currentState.status == HeadunitOtaStatus.READY_TO_INSTALL && incomingApkFile.exists()) {
                if (!appContext.packageManager.canRequestPackageInstalls()) {
                    openUnknownSourcesSettings()
                    _state.update {
                        it.copy(
                            statusMessage = "Abilita 'Installa app sconosciute' per AutoDrive e ripremi Installa ora.",
                        )
                    }
                    return
                }
                launchNativeFileProviderInstaller(ready.versionName)
                return
            }
            startLocalHttpDownloadAndInstall(ready)
            return
        }

        val offer = currentState.offer ?: return
        if (!appContext.packageManager.canRequestPackageInstalls()) {
            openUnknownSourcesSettings()
            _state.update {
                it.copy(
                    statusMessage = "Abilita 'Installa app sconosciute' per AutoDrive e ripremi Installa ora.",
                )
            }
            return
        }

        scope.launch {
            fileMutex.withLock {
                if (incomingApkFile.exists()) incomingApkFile.delete()
                incomingApkFile.createNewFile()
            }
            _state.update {
                it.copy(
                    status = HeadunitOtaStatus.RECEIVING,
                    bytesReceived = 0L,
                    progress = 0f,
                    bannerDismissed = false,
                    statusMessage = "Ricezione aggiornamento v${offer.versionName} dal telefono...",
                )
            }
            server.send(AutoMessage.OtaRequest(accept = true))
        }
    }

    private fun handleUpdateReady(update: AutoMessage.OtaUpdateReady) {
        val currentVersionCode = readLocalVersionCode()
        if (update.versionCode <= currentVersionCode) {
            _state.value = HeadunitOtaState(
                phoneVersionName = update.phoneVersionName,
                phoneVersionCode = update.phoneVersionCode,
                remoteVersionName = update.remoteVersionName,
                remoteVersionCode = update.remoteVersionCode,
                isPhoneUpToDate = update.isPhoneUpToDate,
            )
            return
        }

        val targetRemoteName = update.remoteVersionName.ifBlank { update.versionName }
        val message = if (!update.isPhoneUpToDate) {
            "Aggiorna prima AutoDrive sullo smartphone (v$targetRemoteName) per sbloccare l'aggiornamento sul tablet"
        } else {
            "Nuova versione v${update.versionName} pronta per il download dal telefono"
        }

        _state.update { prev ->
            val keepReady = prev.status == HeadunitOtaStatus.READY_TO_INSTALL &&
                prev.readyUpdate?.versionCode == update.versionCode &&
                incomingApkFile.exists()
            prev.copy(
                status = if (keepReady && update.isPhoneUpToDate) HeadunitOtaStatus.READY_TO_INSTALL else HeadunitOtaStatus.OFFER_AVAILABLE,
                readyUpdate = update,
                phoneVersionName = update.phoneVersionName,
                phoneVersionCode = update.phoneVersionCode,
                remoteVersionName = targetRemoteName,
                remoteVersionCode = update.remoteVersionCode.takeIf { it > 0L } ?: update.versionCode,
                isPhoneUpToDate = update.isPhoneUpToDate,
                bannerDismissed = false,
                statusMessage = message,
            )
        }
    }

    private fun startLocalHttpDownloadAndInstall(update: AutoMessage.OtaUpdateReady) {
        if (!appContext.packageManager.canRequestPackageInstalls()) {
            openUnknownSourcesSettings()
            _state.update {
                it.copy(
                    statusMessage = "Abilita 'Installa app sconosciute' per AutoDrive e ripremi Scarica e installa.",
                )
            }
            return
        }
        if (localDownloadJob?.isActive == true) return

        localDownloadJob = scope.launch {
            _state.update { prev ->
                prev.copy(
                    status = HeadunitOtaStatus.RECEIVING,
                    readyUpdate = update,
                    bytesReceived = 0L,
                    progress = 0f,
                    bannerDismissed = false,
                    statusMessage = "Download v${update.versionName} dal telefono via Wi-Fi Direct...",
                )
            }

            val directClient = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()

            try {
                val tempFile = File(otaDir, "incoming-headunit-update.apk.part")
                tempFile.parentFile?.mkdirs()
                val req = Request.Builder().url(update.localUrl).build()
                directClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw IllegalStateException("HTTP ${resp.code} su ${update.localUrl}")
                    }
                    val body = resp.body ?: throw IllegalStateException("Risposta APK vuota")
                    val total = (body.contentLength().takeIf { it > 0L } ?: update.sizeBytes).coerceAtLeast(1L)
                    var received = 0L

                    body.byteStream().use { input ->
                        FileOutputStream(tempFile).use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                received += read
                                val frac = (received.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                _state.update {
                                    it.copy(bytesReceived = received, progress = frac)
                                }
                            }
                            output.flush()
                        }
                    }
                }

                fileMutex.withLock {
                    if (incomingApkFile.exists()) incomingApkFile.delete()
                    if (!tempFile.renameTo(incomingApkFile)) {
                        tempFile.copyTo(incomingApkFile, overwrite = true)
                        tempFile.delete()
                    }
                }

                val expectedSha = update.sha256?.trim().orEmpty()
                if (expectedSha.isNotBlank()) {
                    _state.update {
                        it.copy(
                            status = HeadunitOtaStatus.VERIFYING,
                            progress = 1f,
                            statusMessage = "Verifica integrità APK v${update.versionName}...",
                        )
                    }
                    val actualSha = fileMutex.withLock { computeSha256(incomingApkFile) }
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        incomingApkFile.delete()
                        _state.update {
                            it.copy(
                                status = HeadunitOtaStatus.ERROR,
                                statusMessage = "SHA-256 non valido per v${update.versionName}.",
                            )
                        }
                        return@launch
                    }
                }

                _state.update {
                    it.copy(
                        status = HeadunitOtaStatus.READY_TO_INSTALL,
                        progress = 1f,
                        statusMessage = "Nuovo aggiornamento v${update.versionName} pronto — Avvio installer...",
                    )
                }
                launchNativeFileProviderInstaller(update.versionName)
            } catch (t: Throwable) {
                _state.update {
                    it.copy(
                        status = HeadunitOtaStatus.ERROR,
                        statusMessage = "Errore download locale OTA: ${t.message}",
                    )
                }
            }
        }
    }

    private fun launchNativeFileProviderInstaller(versionName: String) {
        if (!incomingApkFile.exists()) {
            _state.update {
                it.copy(
                    status = HeadunitOtaStatus.ERROR,
                    statusMessage = "File APK non trovato in cache.",
                )
            }
            return
        }
        scope.launch {
            runCatching {
                val apkUri = FileProvider.getUriForFile(
                    appContext,
                    "${appContext.packageName}.fileprovider",
                    incomingApkFile,
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK,
                    )
                }
                withContext(Dispatchers.Main) {
                    appContext.startActivity(installIntent)
                }
                _state.update {
                    it.copy(
                        status = HeadunitOtaStatus.INSTALLING,
                        statusMessage = "Installer Android avviato per v$versionName...",
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        status = HeadunitOtaStatus.ERROR,
                        statusMessage = "Errore avvio installer: ${err.message}",
                    )
                }
            }
        }
    }

    fun declineOffer() {
        // Hide the popup banner while keeping the update permanently accessible in Impostazioni -> Aggiornamenti.
        _state.update { it.copy(bannerDismissed = true) }
    }

    fun dismissBanner() {
        _state.update { it.copy(bannerDismissed = true) }
    }

    fun onInstallPendingUserConfirmation() {
        _state.update {
            it.copy(
                status = HeadunitOtaStatus.INSTALLING,
                statusMessage = "Conferma l'installazione nel prompt di sistema...",
            )
        }
    }

    fun onInstallSuccess() {
        incomingApkFile.delete()
        _state.update {
            it.copy(
                status = HeadunitOtaStatus.INSTALLED,
                progress = 1f,
                statusMessage = "Aggiornamento installato con successo!",
            )
        }
    }

    fun onInstallFailure(reason: String) {
        _state.update {
            it.copy(
                status = HeadunitOtaStatus.ERROR,
                statusMessage = "Installazione fallita: $reason",
            )
        }
    }

    private fun handleOffer(offer: AutoMessage.OtaOffer) {
        val currentVersionCode = readLocalVersionCode()
        if (offer.versionCode <= currentVersionCode) {
            return
        }
        val targetRemoteName = offer.remoteVersionName.ifBlank { offer.versionName }
        val message = if (!offer.isPhoneUpToDate) {
            "Aggiorna prima AutoDrive sullo smartphone (v$targetRemoteName) per sbloccare l'aggiornamento sul tablet"
        } else {
            "Aggiornamento AutoDrive disponibile (v${offer.versionName})"
        }
        _state.value = HeadunitOtaState(
            status = HeadunitOtaStatus.OFFER_AVAILABLE,
            offer = offer,
            bytesReceived = 0L,
            progress = 0f,
            phoneVersionName = offer.phoneVersionName,
            phoneVersionCode = offer.phoneVersionCode,
            remoteVersionName = targetRemoteName,
            remoteVersionCode = offer.remoteVersionCode.takeIf { it > 0L } ?: offer.versionCode,
            isPhoneUpToDate = offer.isPhoneUpToDate,
            bannerDismissed = false,
            statusMessage = message,
        )
    }

    private suspend fun handleChunk(chunk: AutoMessage.OtaChunk) {
        val offer = _state.value.offer ?: return
        if (_state.value.status != HeadunitOtaStatus.RECEIVING) return

        val decoded = runCatching {
            Base64.decode(chunk.dataBase64, Base64.DEFAULT)
        }.getOrNull()

        if (decoded == null) {
            _state.update {
                it.copy(
                    status = HeadunitOtaStatus.ERROR,
                    statusMessage = "Errore decodifica blocco OTA a offset ${chunk.offset}",
                )
            }
            return
        }

        val receivedTotal = fileMutex.withLock {
            RandomAccessFile(incomingApkFile, "rw").use { raf ->
                raf.seek(chunk.offset)
                raf.write(decoded)
            }
            chunk.offset + decoded.size
        }

        val totalBytes = offer.totalBytes.coerceAtLeast(1L)
        val fraction = (receivedTotal.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        _state.update {
            it.copy(
                bytesReceived = receivedTotal,
                progress = fraction,
            )
        }

        if (chunk.isLast) {
            verifyAndInstall(offer)
        }
    }

    private suspend fun verifyAndInstall(offer: AutoMessage.OtaOffer) {
        _state.update {
            it.copy(
                status = HeadunitOtaStatus.VERIFYING,
                progress = 1f,
                statusMessage = "Verifica integrità SHA-256...",
            )
        }

        val actualSha = fileMutex.withLock { computeSha256(incomingApkFile) }
        if (!actualSha.equals(offer.sha256, ignoreCase = true)) {
            incomingApkFile.delete()
            _state.update {
                it.copy(
                    status = HeadunitOtaStatus.ERROR,
                    statusMessage = "Verifica SHA-256 fallita. Aggiornamento annullato.",
                )
            }
            return
        }

        _state.update {
            it.copy(
                status = HeadunitOtaStatus.INSTALLING,
                statusMessage = "Avvio installazione offline v${offer.versionName}...",
            )
        }

        runCatching {
            installViaPackageInstaller(incomingApkFile)
        }.onFailure { err ->
            _state.update {
                it.copy(
                    status = HeadunitOtaStatus.ERROR,
                    statusMessage = "Errore PackageInstaller: ${err.message}",
                )
            }
        }
    }

    private fun installViaPackageInstaller(apkFile: File) {
        val packageInstaller = appContext.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apkFile.length())

        val sessionId = packageInstaller.createSession(params)
        val session = packageInstaller.openSession(sessionId)

        try {
            FileInputStream(apkFile).use { input ->
                session.openWrite("headunit-update.apk", 0L, apkFile.length()).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                    session.fsync(output)
                }
            }

            val callbackIntent = Intent(appContext, OtaInstallReceiver::class.java).apply {
                action = OtaInstallReceiver.ACTION_INSTALL_RESULT
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                sessionId,
                callbackIntent,
                flags,
            )

            session.commit(pendingIntent.intentSender)
        } finally {
            session.close()
        }
    }

    private fun openUnknownSourcesSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
    }

    private fun readLocalVersionCode(): Long {
        return BuildConfig.VERSION_CODE.toLong()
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
}
