package com.autodrive.phone

import android.content.Context
import com.autodrive.phone.audio.PhoneTtsManager
import com.autodrive.phone.call.PhoneCallManager
import com.autodrive.phone.data.CarBluetoothPreferences
import com.autodrive.phone.data.ConfigBackupManager
import com.autodrive.phone.data.ParkingLocationStore
import com.autodrive.phone.data.PhonePreferences
import com.autodrive.phone.diagnostics.DiagnosticLogger
import com.autodrive.phone.media.MediaBridgeListener
import com.autodrive.phone.media.PhoneVolumeController
import com.autodrive.phone.navigation.FavoritesRepository
import com.autodrive.phone.navigation.PhoneGpsStreamer
import com.autodrive.phone.navigation.PhoneMapBridge
import com.autodrive.phone.navigation.PhoneRoadSignsDetector
import com.autodrive.phone.navigation.PhoneSpeedCameraDetector
import com.autodrive.phone.network.DualNetworkConnector
import com.autodrive.phone.network.LocalInternetProxyServer
import com.autodrive.phone.ota.OtaManagerPhone
import com.autodrive.phone.system.PhoneDeviceStatusMonitor
import com.autodrive.phone.trip.TripRecorder
import com.autodrive.phone.voice.JarvisAiAction
import com.autodrive.phone.voice.JarvisAiBrain
import com.autodrive.phone.voice.OpenWakeWordManager
import com.autodrive.phone.voice.PhoneRemoteMicStreamer
import com.autodrive.phone.voice.VoiceExecutionOutcome
import com.autodrive.phone.weather.PhoneWeatherManager
import com.autodrive.protocol.AutoMessage
import com.autodrive.protocol.PlaceCategory
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class PhoneRuntime private constructor(context: Context) {
    private val appContext = context.applicationContext

    val preferences = PhonePreferences(appContext)
    val carBluetoothPrefs = CarBluetoothPreferences(appContext)
    val connector = DualNetworkConnector(
        context = appContext,
        carBluetoothConnectedProvider = { carBluetoothPrefs.isCarBluetoothConnectedCached() },
    )
    val proxyServer = LocalInternetProxyServer(
        context = appContext,
        localWifiNetworkProvider = { connector.getLocalWifiNetwork() },
        cellularNetworkProvider = { connector.getCellularNetwork() },
    )
    val favoritesRepository = FavoritesRepository(appContext, connector)
    val ttsManager = PhoneTtsManager(appContext, connector)
    val speedCameraDetector = PhoneSpeedCameraDetector(appContext, connector)
    val roadSignsDetector = PhoneRoadSignsDetector(appContext, connector)
    val mapBridge = PhoneMapBridge(
        context = appContext,
        connector = connector,
        preferences = preferences,
        ttsManager = ttsManager,
        onRouteCalculated = { fromLat, fromLon, toLat, toLon ->
            speedCameraDetector.onRouteCalculated(fromLat, fromLon, toLat, toLon)
        },
    )
    val parkingLocationStore = ParkingLocationStore(appContext)
    val tripRecorder = TripRecorder(appContext, connector)
    val deviceStatusMonitor = PhoneDeviceStatusMonitor(appContext, connector)
    val backupManager = ConfigBackupManager(preferences, carBluetoothPrefs, favoritesRepository)
    val weatherManager = PhoneWeatherManager(appContext, connector)
    val callManager = PhoneCallManager(appContext, connector, ttsManager)
    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })

    @Volatile
    private var latestGpsLat: Double? = null

    @Volatile
    private var latestGpsLon: Double? = null

    @Volatile
    private var latestGpsBearing: Float? = null

    val gpsStreamer = PhoneGpsStreamer(
        context = appContext,
        connector = connector,
        preferences = preferences,
        onValidLocationFix = { lat, lon, speedMps, bearing, speedLimitKmh ->
            latestGpsLat = lat
            latestGpsLon = lon
            if (speedMps > 1.0f && bearing.isFinite()) {
                latestGpsBearing = bearing
            }
            parkingLocationStore.updateLastKnownFix(lat, lon)
            tripRecorder.onLocationFix(lat, lon, speedMps)
            weatherManager.onLocationFix(lat, lon)
            speedCameraDetector.onLocationFix(lat, lon, speedMps, bearing, speedLimitKmh)
            roadSignsDetector.onLocationFix(lat, lon)
        },
    )
    val volumeController = PhoneVolumeController(appContext, connector)
    val otaManager = OtaManagerPhone(appContext, preferences, connector)
    val remoteMicStreamer = PhoneRemoteMicStreamer(appContext, connector)
    val jarvisAiBrain = JarvisAiBrain(appContext, preferences, connector)
    val wakeWordManager = OpenWakeWordManager(appContext, preferences, connector, remoteMicStreamer)

    init {
        DiagnosticLogger.init(appContext)
        DiagnosticLogger.attachConnector(connector)
        remoteMicStreamer.onWeatherQuery = { city ->
            runtimeScope.launch {
                weatherManager.handleWeatherQuery(
                    city = city,
                    geocodeCity = { q, biasLat, biasLon -> mapBridge.geocodeTopPlace(q, biasLat, biasLon) },
                    ttsManager = ttsManager,
                )
            }
        }
        remoteMicStreamer.onDistanceInfoQuery = { destination ->
            runtimeScope.launch {
                mapBridge.handleDistanceInfoQuery(
                    destination = destination,
                    currentLat = latestGpsLat,
                    currentLon = latestGpsLon,
                    currentHeading = latestGpsBearing,
                )
            }
        }
        remoteMicStreamer.onResolveAndExecuteVoice = { rawTranscript ->
            val action = jarvisAiBrain.resolve(rawTranscript)
            if (action == null || action.intent.isBlank()) {
                VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
            } else {
                executeJarvisAction(action)
            }
        }
    }

    private suspend fun executeJarvisAction(action: JarvisAiAction): VoiceExecutionOutcome {
        return when (action.intent.uppercase()) {
            JarvisAiBrain.INTENT_VOLUME -> {
                val volAction = action.volumeAction?.uppercase().orEmpty()
                if (volAction.isNotBlank()) {
                    connector.send(
                        AutoMessage.VoiceVolumeCommand(
                            action = volAction,
                            value = action.volumeValue,
                            isPercent = action.isPercent == true,
                        ),
                    )
                    VoiceExecutionOutcome(
                        handledByPhone = true,
                        shouldResumeMusic = true,
                        confirmationText = "Volume aggiornato",
                    )
                } else {
                    VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            JarvisAiBrain.INTENT_MEDIA_CONTROL -> {
                when (action.mediaAction?.uppercase()) {
                    "PAUSE" -> VoiceExecutionOutcome(
                        handledByPhone = true,
                        shouldResumeMusic = false,
                        confirmationText = "Musica in pausa",
                    )
                    "RESUME" -> {
                        runtimeScope.launch {
                            delay(150L)
                            MediaBridgeListener.playActiveMedia()
                        }
                        VoiceExecutionOutcome(
                            handledByPhone = true,
                            shouldResumeMusic = true,
                            confirmationText = "Riprendo la musica",
                        )
                    }
                    "NEXT" -> {
                        runtimeScope.launch {
                            delay(200L)
                            MediaBridgeListener.skipToNextActiveMedia()
                        }
                        VoiceExecutionOutcome(
                            handledByPhone = true,
                            shouldResumeMusic = true,
                            confirmationText = "Brano successivo",
                        )
                    }
                    "PREV" -> {
                        runtimeScope.launch {
                            delay(200L)
                            MediaBridgeListener.skipToPreviousActiveMedia()
                        }
                        VoiceExecutionOutcome(
                            handledByPhone = true,
                            shouldResumeMusic = true,
                            confirmationText = "Brano precedente",
                        )
                    }
                    else -> VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            JarvisAiBrain.INTENT_STOP_NAVIGATION -> {
                connector.send(AutoMessage.VoiceStopNavigationCommand(timestamp = System.currentTimeMillis()))
                ttsManager.speak("Navigazione interrotta.", priority = true)
                VoiceExecutionOutcome(
                    handledByPhone = true,
                    shouldResumeMusic = true,
                    confirmationText = "Navigazione interrotta",
                )
            }

            JarvisAiBrain.INTENT_KARAOKE_MODE -> {
                val enable = action.enable ?: true
                connector.send(AutoMessage.VoiceKaraokeCommand(enable = enable))
                VoiceExecutionOutcome(
                    handledByPhone = true,
                    shouldResumeMusic = true,
                    confirmationText = if (enable) "Modalità Karaoke attiva" else "Karaoke chiuso",
                )
            }

            JarvisAiBrain.INTENT_WEATHER -> {
                val city = action.city?.trim()?.takeIf { it.isNotBlank() }
                runtimeScope.launch {
                    weatherManager.handleWeatherQuery(
                        city = city,
                        geocodeCity = { q, biasLat, biasLon -> mapBridge.geocodeTopPlace(q, biasLat, biasLon) },
                        ttsManager = ttsManager,
                    )
                }
                VoiceExecutionOutcome(
                    handledByPhone = true,
                    shouldResumeMusic = true,
                    confirmationText = if (city != null) "Meteo a $city" else "Meteo locale",
                )
            }

            JarvisAiBrain.INTENT_DISTANCE_INFO -> {
                val dest = (action.destination ?: action.query)?.trim().orEmpty()
                if (dest.isNotBlank()) {
                    runtimeScope.launch {
                        mapBridge.handleDistanceInfoQuery(
                            destination = dest,
                            currentLat = latestGpsLat,
                            currentLon = latestGpsLon,
                            currentHeading = latestGpsBearing,
                        )
                    }
                    VoiceExecutionOutcome(
                        handledByPhone = true,
                        shouldResumeMusic = true,
                        confirmationText = "Distanza per $dest",
                    )
                } else {
                    VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            JarvisAiBrain.INTENT_NAVIGATE -> {
                val dest = (action.destination ?: action.query)?.trim().orEmpty()
                if (dest.isBlank()) {
                    return VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
                val lowerDest = dest.lowercase()
                if (lowerDest == "casa" || lowerDest == "lavoro") {
                    val category = if (lowerDest == "casa") PlaceCategory.HOME else PlaceCategory.WORK
                    val saved = favoritesRepository.places.value.firstOrNull { it.category == category }
                    if (saved != null && !saved.address.isNullOrBlank()) {
                        runtimeScope.launch {
                            mapBridge.startDirectVoiceNavigation(
                                destination = saved.address!!,
                                fromLat = latestGpsLat,
                                fromLon = latestGpsLon,
                                headingDegrees = latestGpsBearing,
                            )
                        }
                        return VoiceExecutionOutcome(
                            handledByPhone = true,
                            shouldResumeMusic = true,
                            confirmationText = "Navigo verso ${saved.label}",
                        )
                    }
                    // Let headunit check its own local Home/Work place if not saved on phone.
                    return VoiceExecutionOutcome(
                        handledByPhone = false,
                        shouldResumeMusic = true,
                        forwardTextToHeadunit = "portami a $lowerDest",
                    )
                }
                runtimeScope.launch {
                    mapBridge.startDirectVoiceNavigation(
                        destination = dest,
                        fromLat = latestGpsLat,
                        fromLon = latestGpsLon,
                        headingDegrees = latestGpsBearing,
                    )
                }
                VoiceExecutionOutcome(
                    handledByPhone = true,
                    shouldResumeMusic = true,
                    confirmationText = "Navigo verso $dest",
                )
            }

            JarvisAiBrain.INTENT_PLAY_PLAYLIST -> {
                val playlist = (action.query ?: action.destination)?.trim().orEmpty()
                if (playlist.isNotBlank()) {
                    runtimeScope.launch {
                        delay(200L)
                        MediaBridgeListener.searchAndPlayPlaylistFromVoice(playlist)
                    }
                    VoiceExecutionOutcome(
                        handledByPhone = true,
                        shouldResumeMusic = false,
                        confirmationText = "Playlist: $playlist",
                    )
                } else {
                    VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            JarvisAiBrain.INTENT_PLAY_MUSIC -> {
                val songQuery = (action.query ?: action.destination)?.trim().orEmpty()
                if (songQuery.isNotBlank()) {
                    runtimeScope.launch {
                        delay(200L)
                        MediaBridgeListener.searchAndPlayMusicFromVoice(songQuery)
                    }
                    VoiceExecutionOutcome(
                        handledByPhone = true,
                        shouldResumeMusic = false,
                        confirmationText = "Riproduco $songQuery",
                    )
                } else {
                    VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            JarvisAiBrain.INTENT_CALL -> {
                val contact = (action.contact ?: action.query)?.trim().orEmpty()
                if (contact.isNotBlank()) {
                    runtimeScope.launch {
                        callManager.handleVoiceCallContact(contact)
                    }
                    VoiceExecutionOutcome(
                        handledByPhone = true,
                        shouldResumeMusic = false,
                        confirmationText = "Chiamo $contact",
                    )
                } else {
                    VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            JarvisAiBrain.INTENT_WHATSAPP -> {
                val contact = action.contact?.trim().orEmpty()
                val msg = action.message?.trim().orEmpty()
                if (contact.isNotBlank() && msg.isNotBlank()) {
                    MediaBridgeListener.sendWhatsAppFromVoice(contact, msg)
                    VoiceExecutionOutcome(
                        handledByPhone = true,
                        shouldResumeMusic = true,
                        confirmationText = "WhatsApp a $contact",
                    )
                } else {
                    VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            JarvisAiBrain.INTENT_SHARE_ETA -> {
                val contact = (action.contact ?: action.query)?.trim().orEmpty()
                if (contact.isNotBlank()) {
                    // Forward to headunit so it attaches the active route's real remaining duration & destination.
                    VoiceExecutionOutcome(
                        handledByPhone = false,
                        shouldResumeMusic = true,
                        forwardTextToHeadunit = "manda orario di arrivo a $contact",
                    )
                } else {
                    VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            JarvisAiBrain.INTENT_SEARCH_POI -> {
                val poi = (action.query ?: "benzinaio").trim()
                // Forward to headunit so it searches along the active route polyline.
                VoiceExecutionOutcome(
                    handledByPhone = false,
                    shouldResumeMusic = true,
                    forwardTextToHeadunit = "cerca $poi lungo il percorso",
                )
            }

            JarvisAiBrain.INTENT_ANSWER_TTS -> {
                val reply = action.replyText?.trim().orEmpty()
                if (reply.isNotBlank()) {
                    ttsManager.speak(reply, priority = true)
                    VoiceExecutionOutcome(
                        handledByPhone = true,
                        shouldResumeMusic = true,
                        confirmationText = reply,
                    )
                } else {
                    VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
                }
            }

            else -> VoiceExecutionOutcome(handledByPhone = false, shouldResumeMusic = true)
        }
    }

    companion object {
        @Volatile
        private var instance: PhoneRuntime? = null

        fun getInstance(context: Context): PhoneRuntime {
            return instance ?: synchronized(this) {
                instance ?: PhoneRuntime(context).also { instance = it }
            }
        }
    }
}
