package com.autodrive.headunit.network

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.autodrive.protocol.NetworkConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

data class TabletProxyState(
    val proxyHost: String = DEFAULT_PROXY_HOST,
    val proxyPort: Int = NetworkConfig.PROXY_PORT,
    val hasWriteSecureSettings: Boolean = false,
    val currentGlobalProxy: String = "",
    val internetViaPhoneActive: Boolean = false,
    val checkingReachability: Boolean = false,
    val statusMessage: String = "Pronto per configurare il proxy",
) {
    val proxyEndpoint: String
        get() = "$proxyHost:$proxyPort"

    companion object {
        const val DEFAULT_PROXY_HOST: String = "192.168.49.1"
    }
}

class TabletProxyManager(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(readCurrentSystemState())
    val state: StateFlow<TabletProxyState> = _state.asStateFlow()

    fun refreshSystemState() {
        _state.update { current ->
            val sys = readCurrentSystemState(current.proxyHost)
            current.copy(
                hasWriteSecureSettings = sys.hasWriteSecureSettings,
                currentGlobalProxy = sys.currentGlobalProxy,
            )
        }
    }

    fun updateProxyHost(host: String) {
        val cleaned = host.trim().ifBlank { TabletProxyState.DEFAULT_PROXY_HOST }
        _state.update { it.copy(proxyHost = cleaned) }
    }

    /**
     * Applies the global HTTP proxy automatically if WRITE_SECURE_SETTINGS is granted.
     * Returns true if applied automatically, or false if the user needs the guided Wi-Fi Settings fallback.
     */
    fun applyGlobalProxyOrGuide(host: String = _state.value.proxyHost): Boolean {
        val targetHost = host.trim().ifBlank { TabletProxyState.DEFAULT_PROXY_HOST }
        val endpoint = "$targetHost:${NetworkConfig.PROXY_PORT}"
        val hasPerm = hasWriteSecureSettings()

        if (!hasPerm) {
            _state.update {
                it.copy(
                    proxyHost = targetHost,
                    hasWriteSecureSettings = false,
                    statusMessage = "Imposta manualmente il proxy Wi-Fi su $endpoint nelle Impostazioni Wi-Fi (oppure concedi WRITE_SECURE_SETTINGS via ADB).",
                )
            }
            return false
        }

        return runCatching {
            Settings.Global.putString(
                appContext.contentResolver,
                Settings.Global.HTTP_PROXY,
                endpoint,
            )
            _state.update {
                it.copy(
                    proxyHost = targetHost,
                    hasWriteSecureSettings = true,
                    currentGlobalProxy = endpoint,
                    statusMessage = "Proxy globale applicato automaticamente: $endpoint",
                )
            }
            checkInternetReachability(targetHost)
            true
        }.getOrElse { err ->
            _state.update {
                it.copy(
                    statusMessage = "Errore applicazione proxy automatico: ${err.message}",
                )
            }
            false
        }
    }

    fun clearGlobalProxy() {
        if (!hasWriteSecureSettings()) {
            _state.update {
                it.copy(statusMessage = "Rimuovi il proxy manualmente dalle Impostazioni Wi-Fi.")
            }
            return
        }
        runCatching {
            Settings.Global.putString(
                appContext.contentResolver,
                Settings.Global.HTTP_PROXY,
                ":0",
            )
            _state.update {
                it.copy(
                    currentGlobalProxy = "",
                    statusMessage = "Proxy globale rimosso.",
                )
            }
        }
    }

    fun openWifiSettings() {
        val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { appContext.startActivity(intent) }
    }

    fun checkInternetReachability(host: String = _state.value.proxyHost) {
        val targetHost = host.trim().ifBlank { TabletProxyState.DEFAULT_PROXY_HOST }
        _state.update {
            it.copy(
                proxyHost = targetHost,
                checkingReachability = true,
                statusMessage = "Verifica raggiungibilità Google tramite $targetHost:${NetworkConfig.PROXY_PORT}...",
            )
        }

        scope.launch {
            val reachableViaProxy = probeGoogleViaProxy(targetHost, NetworkConfig.PROXY_PORT)
            val reachable = reachableViaProxy || probeGoogleDirect()

            _state.update {
                it.copy(
                    checkingReachability = false,
                    internetViaPhoneActive = reachable,
                    statusMessage = when {
                        reachableViaProxy -> "Internet via Telefono attivo (proxy $targetHost:${NetworkConfig.PROXY_PORT} raggiungibile)"
                        reachable -> "Internet attivo (connessione di sistema raggiungibile)"
                        else -> "Internet via Telefono non raggiungibile su $targetHost:${NetworkConfig.PROXY_PORT}"
                    },
                )
            }
        }
    }

    private fun probeGoogleViaProxy(host: String, port: Int): Boolean {
        return runCatching {
            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(host, port))
            val conn = URL(GOOGLE_CHECK_URL).openConnection(proxy) as HttpURLConnection
            conn.connectTimeout = REACHABILITY_TIMEOUT_MS
            conn.readTimeout = REACHABILITY_TIMEOUT_MS
            conn.instanceFollowRedirects = false
            try {
                conn.responseCode in 200..399
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    private fun probeGoogleDirect(): Boolean {
        return runCatching {
            val conn = URL(GOOGLE_CHECK_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = REACHABILITY_TIMEOUT_MS
            conn.readTimeout = REACHABILITY_TIMEOUT_MS
            conn.instanceFollowRedirects = false
            try {
                conn.responseCode in 200..399
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    private fun readCurrentSystemState(
        host: String = TabletProxyState.DEFAULT_PROXY_HOST,
    ): TabletProxyState {
        val globalProxy = runCatching {
            Settings.Global.getString(appContext.contentResolver, Settings.Global.HTTP_PROXY)
        }.getOrNull().orEmpty().takeUnless { it == ":0" }.orEmpty()

        return TabletProxyState(
            proxyHost = host,
            proxyPort = NetworkConfig.PROXY_PORT,
            hasWriteSecureSettings = hasWriteSecureSettings(),
            currentGlobalProxy = globalProxy,
        )
    }

    private fun hasWriteSecureSettings(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.WRITE_SECURE_SETTINGS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val GOOGLE_CHECK_URL: String = "https://clients3.google.com/generate_204"
        private const val REACHABILITY_TIMEOUT_MS: Int = 4_000
    }
}
