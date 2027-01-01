package com.autodrive.headunit.diagnostics

import android.content.Context
import android.util.Log
import com.autodrive.headunit.network.AutoDriveServer
import com.autodrive.headunit.network.ServerStatus
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Unified diagnostic error logger for `:headunit`.
 * Writes entries immediately to local `autodrive_errors.log` and `headunit_pending_logs.txt`
 * (max 200KB with oldest-line rotation), syncing them to `:phone` on WebSocket connect and
 * in real time whenever connected. Clears `headunit_pending_logs.txt` only upon receiving
 * [AutoMessage.DiagnosticLogAck].
 */
object DiagnosticLogger {
    private const val LOCAL_ERROR_FILE: String = "autodrive_errors.log"
    private const val PENDING_LOG_FILE: String = "headunit_pending_logs.txt"
    private const val MAX_LOG_BYTES: Long = 200L * 1024L
    private const val TAG: String = "HEADUNIT"

    private val lock = Any()
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var serverRef: AutoDriveServer? = null

    @Volatile
    private var crashHandlerInstalled: Boolean = false

    @Volatile
    private var syncAttached: Boolean = false

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
        installCrashHandlerIfNeeded()
    }

    fun attachServer(server: AutoDriveServer) {
        serverRef = server
        if (syncAttached) return
        syncAttached = true

        // Flush pending logs whenever WebSocket connects to :phone.
        scope.launch {
            server.connectionState
                .map { it.status == ServerStatus.CONNECTED }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        flushPendingLogs()
                    }
                }
        }

        // Clear local pending buffer ONLY when :phone acknowledges receipt.
        scope.launch {
            server.incomingMessages.collect { message ->
                if (message is AutoMessage.DiagnosticLogAck) {
                    clearPendingLogs()
                }
            }
        }
    }

    fun logInfo(category: String, message: String) {
        // Info/status logs go to Logcat ONLY (never persisted or transmitted via DiagnosticLogBatch).
        Log.d("AutoDrive-$category", message)
    }

    fun logError(category: String, message: String, throwable: Throwable? = null) {
        Log.e("AutoDrive-$category", message, throwable)
        writeEntry(category, message, throwable)
    }

    private fun installCrashHandlerIfNeeded() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                writeEntry(
                    category = "CRASH",
                    message = "Thread=${thread.name}",
                    throwable = throwable,
                    syncImmediately = false,
                )
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun writeEntry(
        category: String,
        message: String,
        throwable: Throwable?,
        syncImmediately: Boolean = true,
    ) {
        val ctx = appContext ?: return
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val extra = throwable?.let { " | ${it.javaClass.simpleName}: ${it.message.orEmpty()}" }.orEmpty()
        val line = "[$ts] [$TAG] $category: $message$extra"
        val stackSnippet = throwable?.let {
            Log.getStackTraceString(it).lineSequence().take(8).joinToString("\n")
        }
        val linesToWrite = if (!stackSnippet.isNullOrBlank()) {
            listOf(line, stackSnippet)
        } else {
            listOf(line)
        }

        synchronized(lock) {
            runCatching {
                appendWithRotation(File(ctx.filesDir, LOCAL_ERROR_FILE), linesToWrite)
                appendWithRotation(File(ctx.filesDir, PENDING_LOG_FILE), linesToWrite)
            }
        }

        if (syncImmediately) {
            val srv = serverRef
            if (srv != null && srv.connectionState.value.status == ServerStatus.CONNECTED) {
                scope.launch {
                    runCatching {
                        srv.send(AutoMessage.DiagnosticLogBatch(entries = linesToWrite))
                    }
                }
            }
        }
    }

    private suspend fun flushPendingLogs() {
        val ctx = appContext ?: return
        val srv = serverRef ?: return
        if (srv.connectionState.value.status != ServerStatus.CONNECTED) return

        val pendingLines = synchronized(lock) {
            runCatching {
                val file = File(ctx.filesDir, PENDING_LOG_FILE)
                if (file.exists()) {
                    file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())
        }
        if (pendingLines.isNotEmpty()) {
            runCatching {
                srv.send(AutoMessage.DiagnosticLogBatch(entries = pendingLines))
            }
        }
    }

    private fun clearPendingLogs() {
        val ctx = appContext ?: return
        synchronized(lock) {
            runCatching {
                val file = File(ctx.filesDir, PENDING_LOG_FILE)
                if (file.exists()) file.writeText("", Charsets.UTF_8)
            }
        }
    }

    private fun appendWithRotation(file: File, newLines: List<String>) {
        file.parentFile?.mkdirs()
        val existingLines = if (file.exists()) {
            runCatching { file.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val combined = ArrayList<String>(existingLines.size + newLines.size)
        combined.addAll(existingLines)
        combined.addAll(newLines)

        var text = combined.joinToString("\n") + "\n"
        var bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_LOG_BYTES) {
            val targetBytes = (MAX_LOG_BYTES * 8L) / 10L
            var startIdx = 0
            while (startIdx < combined.size && bytes.size > targetBytes) {
                startIdx += (combined.size - startIdx).coerceAtLeast(1) / 4 + 1
                text = combined.subList(startIdx.coerceAtMost(combined.size), combined.size)
                    .joinToString("\n") + "\n"
                bytes = text.toByteArray(Charsets.UTF_8)
            }
        }
        file.writeBytes(bytes)
    }
}
