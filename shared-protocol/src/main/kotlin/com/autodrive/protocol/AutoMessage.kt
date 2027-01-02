package com.autodrive.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class DeviceRole {
    PHONE,
    HEADUNIT,
}

@Serializable
enum class MediaAction {
    PLAY_PAUSE,
    NEXT,
    PREV,
    VOLUME_UP,
    VOLUME_DOWN,
    SEEK,
    TOGGLE_FAVORITE,
}

@Serializable
enum class NotificationActionType {
    DISMISS,
    REPLY,
}

@Serializable
enum class NavAction {
    START_NAVIGATION,
    STOP_NAVIGATION,
    SEARCH,
}

@Serializable
enum class PlaceCategory {
    HOME,
    WORK,
    FAVORITE,
    RECENT,
    CUSTOM,
}

@Serializable
enum class VoiceMicMode {
    TABLET,
    PHONE,
}

@Serializable
data class SavedPlace(
    val id: String,
    val label: String,
    val address: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val category: PlaceCategory = PlaceCategory.CUSTOM,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class MediaLibraryItem(
    val mediaId: String,
    val title: String,
    val subtitle: String = "",
    val isBrowsable: Boolean = false,
    val isPlayable: Boolean = true,
)

@Serializable
data class MediaQueueItem(
    val queueId: Long,
    val mediaId: String = "",
    val title: String,
    val subtitle: String = "",
)

@Serializable
data class AlongRoutePoi(
    val name: String,
    val category: String,
    val lat: Double,
    val lon: Double,
    val detourKm: Double,
    val detourMin: Int,
    val address: String = "",
)

@Serializable
data class LaneInfo(
    val directions: List<String>,
    val isRecommended: Boolean,
)

@Serializable
data class LaneGuidanceState(
    val lanes: List<LaneInfo> = emptyList(),
)

@Serializable
data class TrafficSegment(
    val startFraction: Float,
    val endFraction: Float,
    val severity: Int, // 0=green, 1=yellow, 2=orange, 3=red
)

@Serializable
sealed interface AutoMessage {

    @Serializable
    @SerialName("handshake")
    data class Handshake(
        val deviceName: String,
        val appVersion: String,
        val role: DeviceRole,
        val localIp: String? = null,
        val versionCode: Long? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("heartbeat")
    data class Heartbeat(
        val timestamp: Long,
        val carBluetoothConnected: Boolean? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("media_state")
    data class MediaState(
        val title: String,
        val artist: String,
        val album: String,
        val isPlaying: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val artworkBase64: String? = null,
        val volume: Int,
        val maxVolume: Int,
        val isFavorite: Boolean,
    ) : AutoMessage

    @Serializable
    @SerialName("media_command")
    data class MediaCommand(
        val action: MediaAction,
        val seekPositionMs: Long? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("media_seek_to")
    data class MediaSeekTo(
        val positionMs: Long,
    ) : AutoMessage

    @Serializable
    @SerialName("notification_event")
    data class NotificationEvent(
        val id: String,
        val appPackage: String,
        val appName: String,
        val title: String,
        val text: String,
        val timestamp: Long,
    ) : AutoMessage

    @Serializable
    @SerialName("notification_action")
    data class NotificationAction(
        val id: String,
        @SerialName("actionType")
        val type: NotificationActionType,
        val replyText: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("nav_command")
    data class NavCommand(
        val action: NavAction,
        val query: String? = null,
        val lat: Double? = null,
        val lon: Double? = null,
        val label: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("nav_favorites_sync")
    data class NavFavoritesSync(
        val favorites: List<SavedPlace>,
    ) : AutoMessage

    @Serializable
    @SerialName("ota_offer")
    data class OtaOffer(
        val versionCode: Long,
        val versionName: String,
        val sha256: String,
        val totalBytes: Long,
        val phoneVersionName: String = "",
        val phoneVersionCode: Long = 0L,
        val remoteVersionName: String = "",
        val remoteVersionCode: Long = 0L,
        val isPhoneUpToDate: Boolean = true,
    ) : AutoMessage

    @Serializable
    @SerialName("ota_request")
    data class OtaRequest(
        val accept: Boolean,
    ) : AutoMessage

    @Serializable
    @SerialName("ota_chunk")
    data class OtaChunk(
        val offset: Long,
        val dataBase64: String,
        val isLast: Boolean,
    ) : AutoMessage

    @Serializable
    @SerialName("ota_update_ready")
    data class OtaUpdateReady(
        val versionCode: Long,
        val versionName: String,
        val localUrl: String,
        val sizeBytes: Long,
        val sha256: String? = null,
        val phoneVersionName: String = "",
        val phoneVersionCode: Long = 0L,
        val remoteVersionName: String = "",
        val remoteVersionCode: Long = 0L,
        val isPhoneUpToDate: Boolean = true,
    ) : AutoMessage

    @Serializable
    @SerialName("voice_mic_control")
    data class VoiceMicControl(
        val active: Boolean,
    ) : AutoMessage

    @Serializable
    @SerialName("voice_audio_chunk")
    data class VoiceAudioChunk(
        val pcmBase64: String,
    ) : AutoMessage

    @Serializable
    @SerialName("set_voice_mic_mode")
    data class SetVoiceMicMode(
        val mode: VoiceMicMode,
    ) : AutoMessage

    @Serializable
    @SerialName("trigger_manual_voice_listen")
    data class TriggerManualVoiceListen(
        val timestamp: Long = 0L,
    ) : AutoMessage

    @Serializable
    @SerialName("trigger_voice_command")
    data class TriggerVoiceCommand(
        val timestamp: Long = 0L,
    ) : AutoMessage

    @Serializable
    @SerialName("voice_transcript")
    data class VoiceTranscript(
        val text: String,
        val isFinal: Boolean = true,
        val error: String? = null,
        val handledByPhone: Boolean = false,
        val confirmationText: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("search_query")
    data class SearchQuery(
        val requestId: String,
        val query: String,
        val biasLat: Double? = null,
        val biasLon: Double? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("search_response")
    data class SearchResponse(
        val requestId: String,
        val rawJson: String,
        val error: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("route_request")
    data class RouteRequest(
        val requestId: String,
        val fromLat: Double,
        val fromLon: Double,
        val toLat: Double,
        val toLon: Double,
        val headingDegrees: Float? = null,
        val avoidTolls: Boolean = false,
        val maxAlternatives: Int = 1,
        val waypointLat: Double? = null,
        val waypointLon: Double? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("route_response")
    data class RouteResponse(
        val requestId: String,
        val rawJson: String,
        val error: String? = null,
        val trafficSegments: List<TrafficSegment> = emptyList(),
    ) : AutoMessage

    @Serializable
    @SerialName("volume_state")
    data class VolumeState(
        val level: Int,
        val max: Int,
    ) : AutoMessage

    @Serializable
    @SerialName("set_volume")
    data class SetVolume(
        val level: Int,
    ) : AutoMessage

    @Serializable
    @SerialName("voice_volume_command")
    data class VoiceVolumeCommand(
        val action: String, // UP, DOWN, SET, MAX, MUTE, UNMUTE
        val value: Int? = null,
        val isPercent: Boolean = false,
    ) : AutoMessage

    @Serializable
    @SerialName("request_media_library")
    data class RequestMediaLibrary(
        val parentId: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("media_library_response")
    data class MediaLibraryResponse(
        val appName: String,
        val parentId: String? = null,
        val items: List<MediaLibraryItem> = emptyList(),
        val supportsBrowsing: Boolean = false,
        val queueItems: List<MediaQueueItem> = emptyList(),
    ) : AutoMessage

    @Serializable
    @SerialName("play_media_item")
    data class PlayMediaItem(
        val mediaId: String,
        val queueId: Long? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("search_and_play_music")
    data class SearchAndPlayMusic(
        val query: String,
    ) : AutoMessage

    @Serializable
    @SerialName("location_update")
    data class LocationUpdate(
        val lat: Double,
        val lon: Double,
        val speedMps: Float = 0f,
        val bearing: Float = 0f,
        val accuracy: Float = 0f,
        val timestampMs: Long = 0L,
        val speedLimitKmh: Int? = null,
        val fixTimestampElapsedMs: Long = 0L,
        val fixAgeMs: Long = 0L,
    ) : AutoMessage

    @Serializable
    @SerialName("diagnostic_log_batch")
    data class DiagnosticLogBatch(
        val entries: List<String>,
    ) : AutoMessage

    @Serializable
    @SerialName("diagnostic_log_ack")
    data class DiagnosticLogAck(
        val count: Int = 0,
    ) : AutoMessage

    @Serializable
    @SerialName("weather_update")
    data class WeatherUpdate(
        val temperatureC: Int,
        val weatherCode: Int,
        val isDay: Boolean,
        val locationName: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("speak_tts")
    data class SpeakTts(
        val text: String,
        val priority: Boolean = false,
    ) : AutoMessage

    @Serializable
    @SerialName("speed_camera_alert")
    data class SpeedCameraAlert(
        val type: String,
        val distanceMeters: Int,
        val maxSpeedKmh: Int? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("incoming_chat_message")
    data class IncomingChatMessage(
        val notificationKey: String,
        val appName: String,
        val sender: String,
        val text: String,
        val canReply: Boolean,
        val timestampMs: Long,
    ) : AutoMessage

    @Serializable
    @SerialName("read_chat_message")
    data class ReadChatMessage(
        val notificationKey: String,
    ) : AutoMessage

    @Serializable
    @SerialName("reply_chat_message_voice")
    data class ReplyChatMessageVoice(
        val notificationKey: String,
    ) : AutoMessage

    @Serializable
    @SerialName("dismiss_chat_message")
    data class DismissChatMessage(
        val notificationKey: String,
    ) : AutoMessage

    @Serializable
    @SerialName("incoming_call_state")
    data class IncomingCallState(
        val state: String,
        val callerName: String,
        val callerNumber: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("call_control_action")
    data class CallControlAction(
        val action: String,
    ) : AutoMessage

    @Serializable
    @SerialName("wake_word_triggered")
    data class WakeWordTriggered(
        val keyword: String = "Jarvis",
    ) : AutoMessage

    @Serializable
    @SerialName("voice_call_contact")
    data class VoiceCallContact(
        val contactName: String,
    ) : AutoMessage

    @Serializable
    @SerialName("voice_send_whatsapp")
    data class VoiceSendWhatsApp(
        val recipientName: String,
        val messageText: String,
    ) : AutoMessage

    @Serializable
    @SerialName("voice_navigate_destination")
    data class VoiceNavigateDestination(
        val query: String,
        val fromLat: Double? = null,
        val fromLon: Double? = null,
        val headingDegrees: Float? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("direct_route_push")
    data class DirectRoutePush(
        val destinationLabel: String,
        val destLat: Double,
        val destLon: Double,
        val rawRouteJson: String,
        val trafficSegments: List<TrafficSegment> = emptyList(),
    ) : AutoMessage

    @Serializable
    @SerialName("along_route_poi_request")
    data class AlongRoutePoiRequest(
        val requestId: String,
        val category: String,
        val routeSamplePoints: List<Double>,
    ) : AutoMessage

    @Serializable
    @SerialName("along_route_poi_response")
    data class AlongRoutePoiResponse(
        val requestId: String,
        val category: String,
        val pois: List<AlongRoutePoi> = emptyList(),
        val error: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("voice_share_eta_whatsapp")
    data class VoiceShareEtaWhatsApp(
        val recipientName: String,
        val destinationLabel: String? = null,
        val remainingDurationSeconds: Double? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("trip_stats_update")
    data class TripStatsUpdate(
        val distanceKm: Double,
        val durationSec: Long,
        val avgSpeedKmh: Int,
        val maxSpeedKmh: Int,
    ) : AutoMessage

    @Serializable
    @SerialName("phone_device_status")
    data class PhoneDeviceStatus(
        val batteryPercent: Int,
        val isCharging: Boolean,
        val signalLevel: Int,
        val networkType: String,
    ) : AutoMessage

    @Serializable
    @SerialName("media_lyrics_state")
    data class MediaLyricsState(
        val trackKey: String,
        val isSynced: Boolean,
        val lines: List<LyricLine> = emptyList(),
        val plainText: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("audio_route_state")
    data class AudioRouteState(
        val isCarAudioActive: Boolean,
        val activeDeviceName: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("request_audio_recovery")
    data class RequestAudioRecovery(
        val timestamp: Long = 0L,
    ) : AutoMessage

    @Serializable
    @SerialName("trigger_mcu_audio_recovery")
    data class TriggerMcuAudioRecovery(
        val reason: String? = null,
    ) : AutoMessage

    @Serializable
    @SerialName("road_signs_update")
    data class RoadSignsUpdate(
        val signs: List<RoadSignPoint> = emptyList(),
    ) : AutoMessage

    @Serializable
    @SerialName("voice_stop_navigation")
    data class VoiceStopNavigationCommand(
        val timestamp: Long = 0L,
    ) : AutoMessage

    @Serializable
    @SerialName("voice_karaoke_command")
    data class VoiceKaraokeCommand(
        val enable: Boolean,
    ) : AutoMessage
}

@Serializable
data class RoadSignPoint(
    val id: Long,
    val lat: Double,
    val lon: Double,
    val type: String, // "TRAFFIC_LIGHT" | "STOP" | "LEVEL_CROSSING"
)

@Serializable
data class LyricLine(
    val timeMs: Long,
    val text: String,
)
