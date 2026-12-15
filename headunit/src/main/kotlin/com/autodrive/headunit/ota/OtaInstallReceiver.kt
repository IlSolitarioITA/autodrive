package com.autodrive.headunit.ota

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.autodrive.headunit.HeadunitRuntime

class OtaInstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_INSTALL_RESULT) return

        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE,
        )
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        val otaManager = HeadunitRuntime.getInstance(context.applicationContext).otaManager

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                    otaManager.onInstallPendingUserConfirmation()
                } else {
                    otaManager.onInstallFailure("Intent di conferma installazione mancante")
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                otaManager.onInstallSuccess()
            }

            else -> {
                val detail = message.ifBlank { "Codice errore PackageInstaller: $status" }
                otaManager.onInstallFailure(detail)
            }
        }
    }

    companion object {
        const val ACTION_INSTALL_RESULT: String = "com.autodrive.headunit.ota.INSTALL_RESULT"
    }
}
