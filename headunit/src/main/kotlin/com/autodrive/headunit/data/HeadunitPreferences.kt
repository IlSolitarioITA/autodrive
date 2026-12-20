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

enum class McuAudioUnlockMode {
    AUTO,
    ALWAYS,
    DISABLED,
}

enum class MapThemePreference {
    AUTO,
    DAY,
    NIGHT,
}

enum class VolumeControlTarget {
    PHONE_BLUETOOTH,
    LOCAL_TABLET,
}

enum class VoiceMicSource {
    SMARTPHONE,
    TABLET,
}

data class HeadunitSettings(
    val wifiSsid: String = "",
    val wifiPassphrase: String = "",
    val btMusicPackage: String = "",
    val btMusicActivity: String = "",
    val mcuUnlockMode: McuAudioUnlockMode = McuAudioUnlockMode.AUTO,
    val mapThemeMode: MapThemePreference = MapThemePreference.AUTO,
    val volumeControlTarget: VolumeControlTarget = VolumeControlTarget.PHONE_BLUETOOTH,
    val voiceMicSource: VoiceMicSource = VoiceMicSource.SMARTPHONE,
    val hostMode: WifiHostMode = WifiHostMode.WIFI_DIRECT,
    val wakeWordEnabled: Boolean = false,
)

class HeadunitPreferences(private val context: Context) {

    private object Keys {
        val WIFI_SSID = stringPreferencesKey("wifi_ssid")
        val WIFI_PASSPHRASE = stringPreferencesKey("wifi_passphrase")
        val BT_MUSIC_PACKAGE = stringPreferencesKey("bt_music_package")
        val BT_MUSIC_ACTIVITY = stringPreferencesKey("bt_music_activity")
        val MCU_UNLOCK_MODE = stringPreferencesKey("mcu_unlock_mode")
        val MAP_THEME_MODE = stringPreferencesKey("map_theme_mode")
        val VOLUME_CONTROL_TARGET = stringPreferencesKey("volume_control_target")
        val VOICE_MIC_SOURCE = stringPreferencesKey("voice_mic_source")
        val HOST_MODE = stringPreferencesKey("host_mode")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
    }

    val settings: Flow<HeadunitSettings> = context.headunitDataStore.data.map { prefs ->
        val modeName = prefs[Keys.HOST_MODE]
        val hostMode = WifiHostMode.entries.firstOrNull { it.name == modeName }
            ?: WifiHostMode.WIFI_DIRECT
        val mcuModeName = prefs[Keys.MCU_UNLOCK_MODE]
        val mcuUnlockMode = McuAudioUnlockMode.entries.firstOrNull { it.name == mcuModeName }
            ?: McuAudioUnlockMode.AUTO
        val mapThemeName = prefs[Keys.MAP_THEME_MODE]
        val mapThemeMode = MapThemePreference.entries.firstOrNull { it.name == mapThemeName }
            ?: MapThemePreference.AUTO
        val volumeTargetName = prefs[Keys.VOLUME_CONTROL_TARGET]
        val volumeControlTarget = VolumeControlTarget.entries.firstOrNull { it.name == volumeTargetName }
            ?: VolumeControlTarget.PHONE_BLUETOOTH
        val voiceMicName = prefs[Keys.VOICE_MIC_SOURCE]
        val voiceMicSource = VoiceMicSource.entries.firstOrNull { it.name == voiceMicName }
            ?: VoiceMicSource.SMARTPHONE
        HeadunitSettings(
            wifiSsid = prefs[Keys.WIFI_SSID].orEmpty(),
            wifiPassphrase = prefs[Keys.WIFI_PASSPHRASE].orEmpty(),
            btMusicPackage = prefs[Keys.BT_MUSIC_PACKAGE].orEmpty(),
            btMusicActivity = prefs[Keys.BT_MUSIC_ACTIVITY].orEmpty(),
            mcuUnlockMode = mcuUnlockMode,
            mapThemeMode = mapThemeMode,
            volumeControlTarget = volumeControlTarget,
            voiceMicSource = voiceMicSource,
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

    suspend fun saveMcuUnlockMode(mode: McuAudioUnlockMode) {
        context.headunitDataStore.edit { prefs ->
            prefs[Keys.MCU_UNLOCK_MODE] = mode.name
        }
    }

    suspend fun saveMapThemeMode(mode: MapThemePreference) {
        context.headunitDataStore.edit { prefs ->
            prefs[Keys.MAP_THEME_MODE] = mode.name
        }
    }

    suspend fun saveVolumeControlTarget(target: VolumeControlTarget) {
        context.headunitDataStore.edit { prefs ->
            prefs[Keys.VOLUME_CONTROL_TARGET] = target.name
        }
    }

    suspend fun saveVoiceMicSource(source: VoiceMicSource) {
        context.headunitDataStore.edit { prefs ->
            prefs[Keys.VOICE_MIC_SOURCE] = source.name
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
