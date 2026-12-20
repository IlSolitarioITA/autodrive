package com.autodrive.protocol

object NetworkConfig {
    const val WS_PORT: Int = 8765
    const val PROXY_PORT: Int = 8766
    const val OTA_HTTP_PORT: Int = 8767
    const val BT_SPP_UUID: String = "8ce255c0-200a-11e0-ac64-0800200c9a66"
    const val HEARTBEAT_INTERVAL_MS: Long = 4_000L
    const val HEARTBEAT_TIMEOUT_MS: Long = 20_000L
    const val OTA_CHUNK_SIZE: Int = 32_768
}
