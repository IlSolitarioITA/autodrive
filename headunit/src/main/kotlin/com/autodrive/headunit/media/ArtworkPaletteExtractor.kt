package com.autodrive.headunit.media

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.ui.graphics.Color
import kotlin.math.max

data class AdaptivePalette(
    val backgroundStart: Color = Color(0xFF1A2233),
    val backgroundEnd: Color = Color(0xFF0E131D),
    val accent: Color = Color(0xFF5B9CFF),
)

object ArtworkPaletteExtractor {

    fun extract(bitmap: Bitmap): AdaptivePalette {
        val sample = Bitmap.createScaledBitmap(bitmap, 24, 24, true)
        val hsv = FloatArray(3)

        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0L

        var bestVibrantScore = -1f
        var bestVibrantColor = AndroidColor.rgb(91, 156, 255)

        var bestDarkScore = -1f
        var bestDarkColor = AndroidColor.rgb(26, 34, 51)

        try {
            val width = sample.width
            val height = sample.height
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val pixel = sample.getPixel(x, y)
                    if (AndroidColor.alpha(pixel) < 128) continue

                    val r = AndroidColor.red(pixel)
                    val g = AndroidColor.green(pixel)
                    val b = AndroidColor.blue(pixel)

                    rSum += r
                    gSum += g
                    bSum += b
                    count++

                    AndroidColor.RGBToHSV(r, g, b, hsv)
                    val sat = hsv[1]
                    val value = hsv[2]

                    // Vibrant accent favors saturated, mid-to-high brightness colors.
                    val vibrantScore = sat * 2.2f + (1f - kotlin.math.abs(value - 0.72f))
                    if (sat > 0.25f && value > 0.28f && vibrantScore > bestVibrantScore) {
                        bestVibrantScore = vibrantScore
                        bestVibrantColor = pixel
                    }

                    // Rich dark backdrop favors saturated, low-to-mid brightness colors.
                    val darkScore = sat * 1.5f + (1f - kotlin.math.abs(value - 0.30f))
                    if (value in 0.12f..0.55f && darkScore > bestDarkScore) {
                        bestDarkScore = darkScore
                        bestDarkColor = pixel
                    }
                }
            }
        } finally {
            if (sample !== bitmap) {
                sample.recycle()
            }
        }

        if (count == 0L) return AdaptivePalette()

        val avgColor = AndroidColor.rgb(
            (rSum / count).toInt(),
            (gSum / count).toInt(),
            (bSum / count).toInt(),
        )

        val bgStartInt = darkenColor(
            if (bestDarkScore > 0f) bestDarkColor else avgColor,
            factor = 0.72f,
        )
        val bgEndInt = darkenColor(avgColor, factor = 0.28f)
        val accentInt = boostAccent(bestVibrantColor)

        return AdaptivePalette(
            backgroundStart = Color(bgStartInt),
            backgroundEnd = Color(bgEndInt),
            accent = Color(accentInt),
        )
    }

    private fun darkenColor(colorInt: Int, factor: Float): Int {
        val r = (AndroidColor.red(colorInt) * factor).toInt().coerceIn(10, 220)
        val g = (AndroidColor.green(colorInt) * factor).toInt().coerceIn(10, 220)
        val b = (AndroidColor.blue(colorInt) * factor).toInt().coerceIn(14, 230)
        return AndroidColor.rgb(r, g, b)
    }

    private fun boostAccent(colorInt: Int): Int {
        val hsv = FloatArray(3)
        AndroidColor.colorToHSV(colorInt, hsv)
        hsv[1] = max(hsv[1], 0.45f).coerceAtMost(0.90f)
        hsv[2] = max(hsv[2], 0.72f).coerceAtMost(0.98f)
        return AndroidColor.HSVToColor(hsv)
    }
}
