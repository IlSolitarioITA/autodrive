package com.autodrive.phone.data

import com.autodrive.phone.navigation.FavoritesRepository
import com.autodrive.protocol.SavedPlace
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class BackupBtDevice(
    val address: String,
    val name: String,
)

@Serializable
data class AutoDriveConfigBackup(
    val version: Int = 1,
    val exportedAtMs: Long = 0L,
    val wifiSsid: String = "",
    val wifiPassphrase: String = "",
    val hostIpOverride: String = "",
    val useExistingWifi: Boolean = false,
    val otaRepoUrl: String = "",
    val jarvisWakeWordEnabled: Boolean = false,
    val jarvisWakeWordThreshold: Float = 0.48f,
    val autoPlayMusicInCar: Boolean = false,
    val autoCarBtEnabled: Boolean = true,
    val selectedBtDevices: List<BackupBtDevice> = emptyList(),
    val places: List<SavedPlace> = emptyList(),
    val tomtomApiKey: String? = null,
    val geminiApiKey: String? = null,
)

/**
 * Exports and restores AutoDrive `:phone` configuration to/from portable JSON via Android's
 * Storage Access Framework (zero storage permissions required).
 */
class ConfigBackupManager(
    private val preferences: PhonePreferences,
    private val carBluetoothPrefs: CarBluetoothPreferences,
    private val favoritesRepository: FavoritesRepository,
) {
    private val prettyJson = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun exportToJson(includeApiKeys: Boolean): String {
        val settings = preferences.settings.first()
        val bt = carBluetoothPrefs.state.value
        val places = favoritesRepository.places.value

        val backup = AutoDriveConfigBackup(
            version = 1,
            exportedAtMs = System.currentTimeMillis(),
            wifiSsid = settings.wifiSsid,
            wifiPassphrase = settings.wifiPassphrase,
            hostIpOverride = settings.hostIpOverride,
            useExistingWifi = settings.useExistingWifi,
            otaRepoUrl = settings.otaRepoUrl,
            jarvisWakeWordEnabled = settings.jarvisWakeWordEnabled,
            jarvisWakeWordThreshold = settings.jarvisWakeWordThreshold,
            autoPlayMusicInCar = settings.autoPlayMusicInCar,
            autoCarBtEnabled = bt.autoTriggerEnabled,
            selectedBtDevices = bt.selectedDevices.map { BackupBtDevice(it.address, it.name) },
            places = places,
            tomtomApiKey = if (includeApiKeys) settings.tomtomApiKey else null,
            geminiApiKey = if (includeApiKeys) settings.geminiApiKey else null,
        )
        return prettyJson.encodeToString(AutoDriveConfigBackup.serializer(), backup)
    }

    suspend fun importFromJson(rawJson: String): Result<String> {
        return try {
            if (rawJson.isBlank()) {
                return Result.failure(IllegalArgumentException("File JSON vuoto"))
            }
            val parsed = prettyJson.decodeFromString(AutoDriveConfigBackup.serializer(), rawJson)

            preferences.saveWifiConfig(
                ssid = parsed.wifiSsid,
                passphrase = parsed.wifiPassphrase,
                hostIpOverride = parsed.hostIpOverride,
                useExistingWifi = parsed.useExistingWifi,
            )
            if (parsed.otaRepoUrl.isNotBlank()) {
                preferences.saveOtaRepoUrl(parsed.otaRepoUrl)
            }
            preferences.saveJarvisWakeWordEnabled(parsed.jarvisWakeWordEnabled)
            preferences.saveJarvisWakeWordThreshold(parsed.jarvisWakeWordThreshold)
            preferences.saveAutoPlayMusicInCar(parsed.autoPlayMusicInCar)
            if (parsed.tomtomApiKey != null) {
                preferences.saveTomTomApiKey(parsed.tomtomApiKey)
            }
            if (parsed.geminiApiKey != null) {
                preferences.saveGeminiApiKey(parsed.geminiApiKey)
            }

            carBluetoothPrefs.restoreSettings(
                autoTriggerEnabled = parsed.autoCarBtEnabled,
                devices = parsed.selectedBtDevices.map { BondedBtDevice(it.address, it.name) },
            )

            if (parsed.places.isNotEmpty()) {
                favoritesRepository.replacePlaces(parsed.places)
            }

            Result.success("Configurazione ripristinata")
        } catch (t: Throwable) {
            Result.failure(IllegalArgumentException("File backup non valido: ${t.message}"))
        }
    }
}
