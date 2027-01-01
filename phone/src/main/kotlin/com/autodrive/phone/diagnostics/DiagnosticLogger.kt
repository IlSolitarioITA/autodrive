package com.autodrive.phone.diagnostics

import android.content.Context
import android.util.Log
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.protocol.AutoMessage
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Unified diagnostic error logger for `:phone`.
 * Writes local errors to `autodrive_errors.log` and merges both `[PHONE]` and remote
 * `[HEADUNIT]` entries into `autodrive_unified_logs.txt` (max 200KB with oldest-line rotation).
 */
object DiagnosticLogger {
    private const val LOCAL_ERROR_FILE: String = "autodrive_errors.log"
    private const val UNIFIED_LOG_FILE: String = "autodrive_unified_logs.txt"
    private const val MAX_LOG_BYTES: Long = 200L * 1024L
    private const val TAG: String = "PHONE"

    private val lock = Any()
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var syncAttached: Boolean = false

    private val _unifiedLogLineCount = MutableStateFlow(0)
    val unifiedLogLineCount: StateFlow<Int> = _unifiedLogLineCount.asStateFlow()

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            refreshLineCount()
        }
    }

    fun attachConnector(connector: DualNetworkConnector) {
        if (syncAttached) return
        syncAttached = true
        scope.launch {
            connector.incomingMessages.collect { message ->
                if (message is AutoMessage.DiagnosticLogBatch) {
                    if (message.entries.isNotEmpty()) {
                        appendRemoteHeadunitEntries(message.entries)
                        connector.send(AutoMessage.DiagnosticLogAck(count = message.entries.size))
                    }
                }
            }
        }
    }

    fun logInfo(category: String, message: String) {
        // Info/status logs go to Logcat ONLY (never persisted to unified error log files).
        Log.d("AutoDrive-$category", message)
    }

    fun logError(category: String, message: String, throwable: Throwable? = null) {
        Log.e("AutoDrive-$category", message, throwable)
        writeLocalEntry(category, message, throwable)
    }

    fun appendRemoteHeadunitEntries(entries: List<String>) {
        val ctx = appContext ?: return
        val cleaned = entries.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return
        synchronized(lock) {
            runCatching {
                val unifiedFile = File(ctx.filesDir, UNIFIED_LOG_FILE)
                appendWithRotation(unifiedFile, cleaned)
                _unifiedLogLineCount.value = countLines(unifiedFile)
            }
        }
    }

    fun readUnifiedLogs(context: Context = appContext ?: throw IllegalStateException("Logger not initialized")): String {
        init(context)
        return synchronized(lock) {
            runCatching {
                val file = File(context.applicationContext.filesDir, UNIFIED_LOG_FILE)
                if (file.exists()) file.readText(Charsets.UTF_8) else ""
            }.getOrDefault("")
        }
    }

    fun getUnifiedLogFile(context: Context): File {
        init(context)
        val file = File(context.applicationContext.filesDir, UNIFIED_LOG_FILE)
        if (!file.exists()) {
            runCatching { file.writeText("", Charsets.UTF_8) }
        }
        return file
    }

    fun clearUnifiedLogs(context: Context = appContext ?: throw IllegalStateException("Logger not initialized")) {
        init(context)
        synchronized(lock) {
            runCatching {
                File(context.applicationContext.filesDir, LOCAL_ERROR_FILE).delete()
                File(context.applicationContext.filesDir, UNIFIED_LOG_FILE).delete()
                _unifiedLogLineCount.value = 0
            }
        }
    }

    fun refreshLineCount() {
        val ctx = appContext ?: return
        synchronized(lock) {
            val file = File(ctx.filesDir, UNIFIED_LOG_FILE)
            _unifiedLogLineCount.value = if (file.exists()) countLines(file) else 0
        }
    }

    private fun writeLocalEntry(category: String, message: String, throwable: Throwable?) {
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
                val unifiedFile = File(ctx.filesDir, UNIFIED_LOG_FILE)
                appendWithRotation(unifiedFile, linesToWrite)
                _unifiedLogLineCount.value = countLines(unifiedFile)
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
            // Drop oldest lines until <= 80% of MAX_LOG_BYTES to avoid rotating on every single write.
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

    private fun countLines(file: File): Int {
        if (!file.exists() || file.length() == 0L) return 0
        return runCatching {
            file.readLines(Charsets.UTF_8).count { it.isNotBlank() }
        }.getOrDefault(0)
    }
}
