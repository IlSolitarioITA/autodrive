package com.autodrive.protocol

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

object ProtocolJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "type"
    }

    fun encode(message: AutoMessage): String =
        json.encodeToString(AutoMessage.serializer(), message)

    fun decode(raw: String): AutoMessage =
        json.decodeFromString(AutoMessage.serializer(), raw)

    fun decodeOrNull(raw: String): AutoMessage? =
        try {
            decode(raw)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
}
