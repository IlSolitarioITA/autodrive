package com.autodrive.phone.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.phoneDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "phone_preferences",
)

data class PhoneSettings(
    val wifiSsid: String = "",
    val wifiPassphrase: String = "",
    val hostIpOverride: String = "",
    val useExistingWifi: Boolean = false,
    val otaRepoUrl: String = "",
    val tomtomApiKey: String = "",
    val geminiApiKey: String = "",
    val jarvisWakeWordEnabled: Boolean = false,
    val jarvisWakeWordThreshold: Float = 0.48f,
    val autoPlayMusicInCar: Boolean = false,
    val allowedNotificationPackages: Set<String> = DEFAULT_NOTIFICATION_PACKAGES,
) {
    companion object {
        val DEFAULT_NOTIFICATION_PACKAGES: Set<String> = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.thoughtcrime.securesms",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.google.android.dialer",
            "com.android.dialer",
            "com.samsung.android.incallui",
        )
    }
}

class PhonePreferences(private val context: Context) {

    private object Keys {
        val WIFI_SSID = stringPreferencesKey("wifi_ssid")
        val WIFI_PASSPHRASE = stringPreferencesKey("wifi_passphrase")
        val HOST_IP_OVERRIDE = stringPreferencesKey("host_ip_override")
        val USE_EXISTING_WIFI = booleanPreferencesKey("use_existing_wifi")
        val OTA_REPO_URL = stringPreferencesKey("ota_repo_url")
        val TOMTOM_API_KEY = stringPreferencesKey("tomtom_api_key")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val JARVIS_WAKE_WORD_ENABLED = booleanPreferencesKey("jarvis_wake_word_enabled")
        val JARVIS_WAKE_WORD_THRESHOLD = floatPreferencesKey("jarvis_wake_word_threshold")
        val AUTO_PLAY_MUSIC_IN_CAR = booleanPreferencesKey("auto_play_music_in_car")
        val ALLOWED_NOTIFICATION_PACKAGES = stringSetPreferencesKey("allowed_notification_packages")
    }

    val settings: Flow<PhoneSettings> = context.phoneDataStore.data.map { prefs ->
        PhoneSettings(
            wifiSsid = prefs[Keys.WIFI_SSID].orEmpty(),
            wifiPassphrase = prefs[Keys.WIFI_PASSPHRASE].orEmpty(),
            hostIpOverride = prefs[Keys.HOST_IP_OVERRIDE].orEmpty(),
            useExistingWifi = prefs[Keys.USE_EXISTING_WIFI] ?: false,
            otaRepoUrl = prefs[Keys.OTA_REPO_URL].orEmpty(),
            tomtomApiKey = prefs[Keys.TOMTOM_API_KEY].orEmpty(),
            geminiApiKey = prefs[Keys.GEMINI_API_KEY].orEmpty(),
            jarvisWakeWordEnabled = prefs[Keys.JARVIS_WAKE_WORD_ENABLED] ?: false,
            jarvisWakeWordThreshold = prefs[Keys.JARVIS_WAKE_WORD_THRESHOLD] ?: 0.48f,
            autoPlayMusicInCar = prefs[Keys.AUTO_PLAY_MUSIC_IN_CAR] ?: false,
            allowedNotificationPackages = prefs[Keys.ALLOWED_NOTIFICATION_PACKAGES]
                ?: PhoneSettings.DEFAULT_NOTIFICATION_PACKAGES,
        )
    }

    suspend fun saveWifiConfig(
        ssid: String,
        passphrase: String,
        hostIpOverride: String,
        useExistingWifi: Boolean = false,
    ) {
        context.phoneDataStore.edit { prefs ->
            prefs[Keys.WIFI_SSID] = ssid.trim()
            prefs[Keys.WIFI_PASSPHRASE] = passphrase.trim()
            prefs[Keys.HOST_IP_OVERRIDE] = hostIpOverride.trim()
            prefs[Keys.USE_EXISTING_WIFI] = useExistingWifi
        }
    }

    suspend fun saveOtaRepoUrl(repoUrl: String) {
        context.phoneDataStore.edit { prefs ->
            prefs[Keys.OTA_REPO_URL] = repoUrl.trim()
        }
    }

    suspend fun saveTomTomApiKey(apiKey: String) {
        context.phoneDataStore.edit { prefs ->
            prefs[Keys.TOMTOM_API_KEY] = apiKey.trim()
        }
    }

    suspend fun saveGeminiApiKey(apiKey: String) {
        context.phoneDataStore.edit { prefs ->
            prefs[Keys.GEMINI_API_KEY] = apiKey.trim()
        }
    }

    suspend fun saveJarvisWakeWordEnabled(enabled: Boolean) {
        context.phoneDataStore.edit { prefs ->
            prefs[Keys.JARVIS_WAKE_WORD_ENABLED] = enabled
        }
    }

    suspend fun saveJarvisWakeWordThreshold(threshold: Float) {
        context.phoneDataStore.edit { prefs ->
            prefs[Keys.JARVIS_WAKE_WORD_THRESHOLD] = threshold.coerceIn(0.20f, 0.95f)
        }
    }

    suspend fun saveAutoPlayMusicInCar(enabled: Boolean) {
        context.phoneDataStore.edit { prefs ->
            prefs[Keys.AUTO_PLAY_MUSIC_IN_CAR] = enabled
        }
    }

    suspend fun toggleAllowedNotificationPackage(packageName: String) {
        context.phoneDataStore.edit { prefs ->
            val current = (prefs[Keys.ALLOWED_NOTIFICATION_PACKAGES]
                ?: PhoneSettings.DEFAULT_NOTIFICATION_PACKAGES).toMutableSet()
            if (!current.add(packageName)) {
                current.remove(packageName)
            }
            prefs[Keys.ALLOWED_NOTIFICATION_PACKAGES] = current
        }
    }
}
