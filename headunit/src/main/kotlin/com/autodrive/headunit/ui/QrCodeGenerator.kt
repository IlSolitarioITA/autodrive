package com.autodrive.headunit.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class WifiPairingQrPayload(
    val ssid: String,
    val pass: String,
    val ip: String,
)

object QrCodeGenerator {

    private val json = Json { encodeDefaults = true }

    fun encodeWifiPairingJson(ssid: String, passphrase: String, ip: String): String {
        return json.encodeToString(
            WifiPairingQrPayload.serializer(),
            WifiPairingQrPayload(ssid = ssid, pass = passphrase, ip = ip),
        )
    }

    fun generateBitmap(content: String, sizePx: Int = 360): Bitmap? {
        if (content.isBlank()) return null
        return runCatching {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8",
            )
            val bitMatrix = MultiFormatWriter().encode(
                content,
                BarcodeFormat.QR_CODE,
                sizePx,
                sizePx,
                hints,
            )
            val width = bitMatrix.width
            val height = bitMatrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val offset = y * width
                for (x in 0 until width) {
                    pixels[offset + x] = if (bitMatrix[x, y]) {
                        AndroidColor.BLACK
                    } else {
                        AndroidColor.WHITE
                    }
                }
            }
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }
        }.getOrNull()
    }
}
