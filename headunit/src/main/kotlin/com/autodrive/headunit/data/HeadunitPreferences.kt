package com.autodrive.headunit.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.headunitDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "headunit_preferences",
)

enum class WifiHostMode {
    WIFI_DIRECT,
    LOCAL_ONLY_HOTSPOT,
}

data class HeadunitSettings(
    val wifiSsid: String = "",
    val wifiPassphrase: String = "",
    val btMusicPackage: String = "",
    val btMusicActivity: String = "",
    val hostMode: WifiHostMode = WifiHostMode.LOCAL_ONLY_HOTSPOT,
    val wakeWordEnabled: Boolean = false,
)

class HeadunitPreferences(private val context: Context) {

    private object Keys {
        val WIFI_SSID = stringPreferencesKey("wifi_ssid")
        val WIFI_PASSPHRASE = stringPreferencesKey("wifi_passphrase")
        val BT_MUSIC_PACKAGE = stringPreferencesKey("bt_music_package")
        val BT_MUSIC_ACTIVITY = stringPreferencesKey("bt_music_activity")
        val HOST_MODE = stringPreferencesKey("host_mode")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
    }

    val settings: Flow<HeadunitSettings> = context.headunitDataStore.data.map { prefs ->
        val modeName = prefs[Keys.HOST_MODE]
        val hostMode = WifiHostMode.entries.firstOrNull { it.name == modeName }
            ?: WifiHostMode.LOCAL_ONLY_HOTSPOT
        HeadunitSettings(
            wifiSsid = prefs[Keys.WIFI_SSID].orEmpty(),
            wifiPassphrase = prefs[Keys.WIFI_PASSPHRASE].orEmpty(),
            btMusicPackage = prefs[Keys.BT_MUSIC_PACKAGE].orEmpty(),
            btMusicActivity = prefs[Keys.BT_MUSIC_ACTIVITY].orEmpty(),
            hostMode = hostMode,
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
        )
    }

    suspend fun saveWifiCredentials(ssid: String, passphrase: String) {
        context.headunitDataStore.edit { prefs ->
            prefs[Keys.WIFI_SSID] = ssid
            prefs[Keys.WIFI_PASSPHRASE] = passphrase
        }
    }

    suspend fun saveBtMusicComponent(packageName: String, activityName: String = "") {
        context.headunitDataStore.edit { prefs ->
            prefs[Keys.BT_MUSIC_PACKAGE] = packageName.trim()
            prefs[Keys.BT_MUSIC_ACTIVITY] = activityName.trim()
        }
    }

    suspend fun saveHostMode(mode: WifiHostMode) {
        context.headunitDataStore.edit { prefs ->
            prefs[Keys.HOST_MODE] = mode.name
        }
    }

    suspend fun saveWakeWordEnabled(enabled: Boolean) {
        context.headunitDataStore.edit { prefs ->
            prefs[Keys.WAKE_WORD_ENABLED] = enabled
        }
    }
}
