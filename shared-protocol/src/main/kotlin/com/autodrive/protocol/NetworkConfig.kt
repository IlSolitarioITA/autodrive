package com.autodrive.protocol

object NetworkConfig {
    const val WS_PORT: Int = 8765
    const val PROXY_PORT: Int = 8766
    const val HEARTBEAT_INTERVAL_MS: Long = 3_000L
    const val HEARTBEAT_TIMEOUT_MS: Long = 10_000L
    const val OTA_CHUNK_SIZE: Int = 32_768
}
