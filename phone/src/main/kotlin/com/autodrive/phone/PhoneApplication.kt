package com.autodrive.phone

import android.app.Application
import android.content.Context
import android.util.Log
import com.autodrive.phone.diagnostics.DiagnosticLogger
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhoneApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        DiagnosticLogger.init(this)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val report = buildString {
                    appendLine("AutoDrive Phone Crash — $timestamp")
                    appendLine("Thread: ${thread.name}")
                    appendLine("Version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine()
                    append(Log.getStackTraceString(throwable))
                }
                File(filesDir, CRASH_FILE_NAME).writeText(report, Charsets.UTF_8)
                DiagnosticLogger.logError("CRASH", "Thread=${thread.name}", throwable)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        private const val CRASH_FILE_NAME: String = "last_crash.txt"

        fun readLastCrash(context: Context): String? {
            return runCatching {
                val file = File(context.applicationContext.filesDir, CRASH_FILE_NAME)
                if (file.exists() && file.length() > 0L) {
                    file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }.getOrNull()
        }

        fun clearLastCrash(context: Context): Boolean {
            return runCatching {
                val file = File(context.applicationContext.filesDir, CRASH_FILE_NAME)
                if (file.exists()) file.delete() else true
            }.getOrDefault(false)
        }
    }
}
