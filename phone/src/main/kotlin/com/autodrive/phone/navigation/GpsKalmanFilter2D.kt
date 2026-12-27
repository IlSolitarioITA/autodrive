package com.autodrive.phone.navigation

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class FilteredGpsSample(
    val lat: Double,
    val lon: Double,
    val speedMps: Float,
    val bearing: Float,
    val accuracy: Float,
    val timestampMs: Long,
)

/**
 * Constant-velocity 2D Kalman Filter for automotive GPS stabilization.
 * - State vector: [x, y, vx, vy] in local meters relative to the first valid fix origin.
 * - Rejects inaccurate fixes (accuracy > 25m) and physically impossible jumps (> 70 m/s).
 * - Freezes bearing below 2.0 m/s (~7 km/h) to prevent map spinning at traffic lights,
 *   and applies circular shortest-angle interpolation while moving.
 */
class GpsKalmanFilter2D {

    private var initialized: Boolean = false
    private var originLat: Double = 0.0
    private var originLon: Double = 0.0
    private var lonMetersPerDeg: Double = 111_320.0

    // State: [x, y, vx, vy]
    private var x: Double = 0.0
    private var y: Double = 0.0
    private var vx: Double = 0.0
    private var vy: Double = 0.0

    // Separate 2x2 covariance blocks for X and Y axes (decoupled constant-velocity model)
    private var px00: Double = 25.0
    private var px01: Double = 0.0
    private var px11: Double = 10.0

    private var py00: Double = 25.0
    private var py01: Double = 0.0
    private var py11: Double = 10.0

    private var lastElapsedMs: Long = 0L
    private var lastRawX: Double = 0.0
    private var lastRawY: Double = 0.0
    private var stableBearing: Float = 0f
    private var hasStableBearing: Boolean = false

    fun reset() {
        initialized = false
        lastElapsedMs = 0L
        hasStableBearing = false
    }

    fun process(
        lat: Double,
        lon: Double,
        speedMps: Float,
        hasBearing: Boolean,
        rawBearing: Float,
        hasAccuracy: Boolean,
        accuracy: Float,
        elapsedMs: Long,
        timestampMs: Long,
    ): FilteredGpsSample? {
        // 1. Reject low-accuracy fixes (> 25m).
        if (hasAccuracy && accuracy > MAX_ACCURACY_METERS) {
            return null
        }
        val clampedAcc = if (hasAccuracy && accuracy > 0f) accuracy.coerceIn(3f, MAX_ACCURACY_METERS) else 8f

        if (!initialized) {
            originLat = lat
            originLon = lon
            lonMetersPerDeg = (LAT_METERS_PER_DEG * cos(Math.toRadians(lat))).coerceAtLeast(1_000.0)
            x = 0.0
            y = 0.0
            val initBearing = if (hasBearing) normalizeAngle(rawBearing) else 0f
            val initRad = Math.toRadians(initBearing.toDouble())
            vx = speedMps.toDouble() * sin(initRad)
            vy = speedMps.toDouble() * cos(initRad)
            val initVar = (clampedAcc * clampedAcc).toDouble()
            px00 = initVar
            px01 = 0.0
            px11 = 16.0
            py00 = initVar
            py01 = 0.0
            py11 = 16.0
            lastElapsedMs = elapsedMs
            lastRawX = 0.0
            lastRawY = 0.0
            if (hasBearing && speedMps >= BEARING_FREEZE_SPEED_MPS) {
                stableBearing = initBearing
                hasStableBearing = true
            }
            initialized = true
            return FilteredGpsSample(
                lat = lat,
                lon = lon,
                speedMps = speedMps,
                bearing = stableBearing,
                accuracy = clampedAcc,
                timestampMs = timestampMs,
            )
        }

        val dtSec = ((elapsedMs - lastElapsedMs).coerceAtLeast(0L)) / 1000.0
        if (dtSec > 10.0) {
            // Long GPS gap: re-initialize filter cleanly on fresh fix.
            reset()
            return process(lat, lon, speedMps, hasBearing, rawBearing, hasAccuracy, accuracy, elapsedMs, timestampMs)
        }

        val measX = (lon - originLon) * lonMetersPerDeg
        val measY = (lat - originLat) * LAT_METERS_PER_DEG

        // 2. Reject physically impossible jumps (> 70 m/s).
        if (dtSec > 0.05) {
            val jumpDist = hypot(measX - lastRawX, measY - lastRawY)
            if (jumpDist / dtSec > MAX_PLAUSIBLE_SPEED_MPS) {
                return null
            }
        }

        lastRawX = measX
        lastRawY = measY
        lastElapsedMs = elapsedMs

        // 3. Constant-velocity 2D Kalman Predict + Update (decoupled X & Y axes).
        val dt = dtSec.coerceIn(0.05, 5.0)
        val dt2 = dt * dt
        val dt3 = dt2 * dt
        val dt4 = dt2 * dt2
        val qAcc = PROCESS_ACCEL_VARIANCE
        val q00 = 0.25 * dt4 * qAcc
        val q01 = 0.5 * dt3 * qAcc
        val q11 = dt2 * qAcc
        val rVar = (clampedAcc * clampedAcc).toDouble()

        // Predict X
        val predX = x + vx * dt
        val ppx00 = px00 + 2.0 * dt * px01 + dt2 * px11 + q00
        val ppx01 = px01 + dt * px11 + q01
        val ppx11 = px11 + q11
        val sx = ppx00 + rVar
        val kx0 = ppx00 / sx
        val kx1 = ppx01 / sx
        val innovX = measX - predX
        x = predX + kx0 * innovX
        vx += kx1 * innovX
        px00 = (1.0 - kx0) * ppx00
        px01 = (1.0 - kx0) * ppx01
        px11 = ppx11 - kx1 * ppx01

        // Predict Y
        val predY = y + vy * dt
        val ppy00 = py00 + 2.0 * dt * py01 + dt2 * py11 + q00
        val ppy01 = py01 + dt * py11 + q01
        val ppy11 = py11 + q11
        val sy = ppy00 + rVar
        val ky0 = ppy00 / sy
        val ky1 = ppy01 / sy
        val innovY = measY - predY
        y = predY + ky0 * innovY
        vy += ky1 * innovY
        py00 = (1.0 - ky0) * ppy00
        py01 = (1.0 - ky0) * ppy01
        py11 = ppy11 - ky1 * ppy01

        // 4. Stabilize bearing: freeze below 2.0 m/s (~7 km/h); circular shortest-angle while moving.
        if (speedMps >= BEARING_FREEZE_SPEED_MPS && hasBearing) {
            val target = normalizeAngle(rawBearing)
            stableBearing = if (!hasStableBearing) {
                hasStableBearing = true
                target
            } else {
                interpolateAngleCircular(stableBearing, target, BEARING_INTERP_ALPHA)
            }
        }

        val filteredLat = originLat + (y / LAT_METERS_PER_DEG)
        val filteredLon = originLon + (x / lonMetersPerDeg)

        return FilteredGpsSample(
            lat = filteredLat,
            lon = filteredLon,
            speedMps = speedMps,
            bearing = stableBearing,
            accuracy = clampedAcc,
            timestampMs = timestampMs,
        )
    }

    private fun normalizeAngle(deg: Float): Float = ((deg % 360f) + 360f) % 360f

    private fun interpolateAngleCircular(current: Float, target: Float, alpha: Float): Float {
        val delta = ((target - current + 540f) % 360f) - 180f
        return normalizeAngle(current + alpha * delta)
    }

    companion object {
        private const val LAT_METERS_PER_DEG: Double = 111_320.0
        private const val MAX_ACCURACY_METERS: Float = 25f
        private const val MAX_PLAUSIBLE_SPEED_MPS: Double = 70.0 // 252 km/h impossible jump guard
        private const val BEARING_FREEZE_SPEED_MPS: Float = 2.0f // ~7.2 km/h
        private const val BEARING_INTERP_ALPHA: Float = 0.55f
        private const val PROCESS_ACCEL_VARIANCE: Double = 36.0 // (6 m/s^2)^2 high processNoise -> zero longitudinal lag
    }
}
