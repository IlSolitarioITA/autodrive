package com.autodrive.headunit.ota

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Base64
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

enum class HeadunitOtaStatus {
    IDLE,
    OFFER_AVAILABLE,
    RECEIVING,
    VERIFYING,
    INSTALLING,
    INSTALLED,
    ERROR,
}

data class HeadunitOtaState(
    val status: HeadunitOtaStatus = HeadunitOtaStatus.IDLE,
    val offer: AutoMessage.OtaOffer? = null,
    val bytesReceived: Long = 0L,
    val progress: Float = 0f,
    val statusMessage: String = "",
)

class OtaManagerHeadunit(
    context: Context,
    private val server: AutoDriveServer,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fileMutex = Mutex()

    private val otaDir = File(appContext.cacheDir, "ota").apply { mkdirs() }
    private val incomingApkFile = File(otaDir, "incoming-headunit-update.apk")

    private val _state = MutableStateFlow(HeadunitOtaState())
    val state: StateFlow<HeadunitOtaState> = _state.asStateFlow()

    init {
        scope.launch {
            server.incomingMessages.collect { message ->
                when (message) {
                    is AutoMessage.OtaOffer -> handleOffer(message)
                    is AutoMessage.OtaChunk -> handleChunk(message)
                    else -> Unit
                }
            }
        }
    }

    fun acceptOffer() {
        val offer = _state.value.offer ?: return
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
                    statusMessage = "Ricezione aggiornamento v${offer.versionName} dal telefono...",
                )
            }
            server.send(AutoMessage.OtaRequest(accept = true))
        }
    }

    fun declineOffer() {
        scope.launch {
            server.send(AutoMessage.OtaRequest(accept = false))
            _state.value = HeadunitOtaState()
        }
    }

    fun dismissBanner() {
        _state.value = HeadunitOtaState()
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
        _state.value = HeadunitOtaState(
            status = HeadunitOtaStatus.OFFER_AVAILABLE,
            offer = offer,
            bytesReceived = 0L,
            progress = 0f,
            statusMessage = "Aggiornamento AutoDrive disponibile (v${offer.versionName})",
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
        return runCatching {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        }.getOrDefault(1L)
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
