package com.autodrive.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoMessageSerializationTest {

    @Test
    fun roundTripAllAutoMessages() {
        val messages: List<AutoMessage> = listOf(
            AutoMessage.Handshake(
                deviceName = "Pixel 9",
                appVersion = "1.0.0",
                role = DeviceRole.PHONE,
            ),
            AutoMessage.Heartbeat(timestamp = 1_734_266_400_000L),
            AutoMessage.MediaState(
                title = "Nightcall",
                artist = "Kavinsky",
                album = "OutRun",
                isPlaying = true,
                positionMs = 42_000L,
                durationMs = 258_000L,
                artworkBase64 = "iVBORw0KGgo=",
                volume = 12,
                maxVolume = 25,
                isFavorite = true,
            ),
            AutoMessage.MediaState(
                title = "Idle",
                artist = "",
                album = "",
                isPlaying = false,
                positionMs = 0L,
                durationMs = 0L,
                artworkBase64 = null,
                volume = 0,
                maxVolume = 25,
                isFavorite = false,
            ),
            AutoMessage.MediaCommand(
                action = MediaAction.SEEK,
                seekPositionMs = 90_000L,
            ),
            AutoMessage.MediaCommand(
                action = MediaAction.PLAY_PAUSE,
            ),
            AutoMessage.NotificationEvent(
                id = "notif-1",
                appPackage = "com.whatsapp",
                appName = "WhatsApp",
                title = "Alex",
                text = "See you at 7",
                timestamp = 1_734_266_401_000L,
            ),
            AutoMessage.NotificationAction(
                id = "notif-1",
                type = NotificationActionType.REPLY,
                replyText = "On my way!",
            ),
            AutoMessage.NavCommand(
                action = NavAction.START_NAVIGATION,
                query = "Piazza del Duomo, Milano",
                lat = 45.4642,
                lon = 9.1900,
                label = "Duomo",
            ),
            AutoMessage.NavFavoritesSync(
                favorites = listOf(
                    SavedPlace(
                        id = "home",
                        label = "Home",
                        address = "Via Roma 1",
                        lat = 45.4654,
                        lon = 9.1859,
                        category = PlaceCategory.HOME,
                        updatedAtMs = 1_734_266_402_000L,
                    ),
                    SavedPlace(
                        id = "work",
                        label = "Work",
                        category = PlaceCategory.WORK,
                    ),
                ),
            ),
            AutoMessage.OtaOffer(
                versionCode = 2026121501L,
                versionName = "1.1.0",
                sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                totalBytes = 12_345_678L,
            ),
            AutoMessage.OtaRequest(accept = true),
            AutoMessage.OtaChunk(
                offset = 32_768L,
                dataBase64 = "AQIDBA==",
                isLast = false,
            ),
        )

        for (original in messages) {
            val encoded = ProtocolJson.encode(original)
            val decoded = ProtocolJson.decode(encoded)
            assertEquals(original, decoded, "Failed round-trip for $original (json=$encoded)")
        }
    }

    @Test
    fun usesTypeDiscriminatorAndIgnoresUnknownFields() {
        val raw = """
            {
              "type": "handshake",
              "deviceName": "Car Tablet",
              "appVersion": "1.0.0",
              "role": "HEADUNIT",
              "futureField": "ignored"
            }
        """.trimIndent()

        val decoded = ProtocolJson.decode(raw)
        assertEquals(
            AutoMessage.Handshake("Car Tablet", "1.0.0", DeviceRole.HEADUNIT),
            decoded,
        )

        val encoded = ProtocolJson.encode(decoded)
        assertTrue(encoded.contains(""""type":"handshake""""))
    }

    @Test
    fun decodeOrNullReturnsNullOnMalformedPayload() {
        assertNull(ProtocolJson.decodeOrNull("not-json"))
        assertNull(ProtocolJson.decodeOrNull("""{"type":"unknown_msg"}"""))
    }
}
