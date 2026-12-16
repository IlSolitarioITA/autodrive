package com.autodrive.headunit.navigation

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * Computes local sunrise and sunset times using NOAA solar position equations.
 * Used by MapLibre Auto Day/Night mode with current GPS coordinates
 * (or Italy fallback 41.9, 12.5 when GPS fix is unavailable).
 */
object SolarCalculator {

    const val FALLBACK_LAT: Double = 41.9
    const val FALLBACK_LON: Double = 12.5

    data class SunTimes(
        val sunriseMinutesUtc: Double,
        val sunsetMinutesUtc: Double,
    )

    fun isDaytime(
        lat: Double? = null,
        lon: Double? = null,
        calendar: Calendar = Calendar.getInstance(),
    ): Boolean {
        val effLat = (lat ?: FALLBACK_LAT).coerceIn(-89.0, 89.0)
        val effLon = (lon ?: FALLBACK_LON).coerceIn(-180.0, 180.0)

        val sunTimes = computeSunTimesUtc(effLat, effLon, calendar) ?: return true

        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = calendar.timeInMillis
        }
        val nowMinutesUtc = utcCal.get(Calendar.HOUR_OF_DAY) * 60.0 +
            utcCal.get(Calendar.MINUTE) +
            utcCal.get(Calendar.SECOND) / 60.0

        val sunrise = normalizeMinutes(sunTimes.sunriseMinutesUtc)
        val sunset = normalizeMinutes(sunTimes.sunsetMinutesUtc)

        return if (sunrise < sunset) {
            nowMinutesUtc in sunrise..sunset
        } else {
            // Wraps across UTC midnight (e.g. far-west or far-east longitudes).
            nowMinutesUtc >= sunrise || nowMinutesUtc <= sunset
        }
    }

    internal fun computeSunTimesUtc(
        latDeg: Double,
        lonDeg: Double,
        calendar: Calendar,
    ): SunTimes? {
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = calendar.timeInMillis
        }
        val dayOfYear = utcCal.get(Calendar.DAY_OF_YEAR)

        // NOAA fractional year (radians) at 12:00 UTC
        val gamma = (2.0 * PI / 365.0) * (dayOfYear - 1)

        // Equation of time (minutes)
        val eqTime = 229.18 * (
            0.000075 +
                0.001868 * cos(gamma) -
                0.032077 * sin(gamma) -
                0.014615 * cos(2.0 * gamma) -
                0.040849 * sin(2.0 * gamma)
            )

        // Solar declination angle (radians)
        val decl = 0.006918 -
            0.399912 * cos(gamma) +
            0.070257 * sin(gamma) -
            0.006758 * cos(2.0 * gamma) +
            0.000907 * sin(2.0 * gamma) -
            0.002697 * cos(3.0 * gamma) +
            0.00148 * sin(3.0 * gamma)

        val latRad = Math.toRadians(latDeg)
        // Official sunrise/sunset solar zenith = 90.833 degrees
        val zenithRad = Math.toRadians(90.833)

        val cosHa = (cos(zenithRad) / (cos(latRad) * cos(decl))) - (tan(latRad) * tan(decl))
        if (cosHa < -1.0 || cosHa > 1.0) {
            return null
        }

        val haDeg = Math.toDegrees(acos(cosHa))
        val sunriseUtc = 720.0 - 4.0 * (lonDeg + haDeg) - eqTime
        val sunsetUtc = 720.0 - 4.0 * (lonDeg - haDeg) - eqTime
        return SunTimes(sunriseMinutesUtc = sunriseUtc, sunsetMinutesUtc = sunsetUtc)
    }

    private fun normalizeMinutes(minutes: Double): Double {
        var m = minutes % 1440.0
        if (m < 0.0) m += 1440.0
        return m
    }
}
