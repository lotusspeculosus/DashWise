package com.dashwise.drive

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * G-force from the phone's motion sensors, in the car's own directions whatever way the phone is
 * mounted: gravity gives "up"; the direction of travel is learned from moments when the OBD speed
 * clearly rises or falls (the horizontal acceleration then points forwards or backwards).
 * Until then the forward/backward value comes from the OBD speed change alone.
 */
class GForceMeter(context: Context) : SensorEventListener {

    data class State(
        /** + = accelerating, − = braking (g). */
        val longitudinal: Double = 0.0,
        /** + = to the right, − = to the left (g); null until the direction is learned. */
        val lateral: Double? = null,
        val maxAccel: Double = 0.0,
        val maxBrake: Double = 0.0,
        val maxLeft: Double = 0.0,
        val maxRight: Double = 0.0,
        val trail: List<Pair<Double, Double>> = emptyList(),
        val calibrated: Boolean = false,
        val available: Boolean = true,
    )

    private val sm = context.getSystemService(SensorManager::class.java)
    private val linear = sm?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gravitySensor = sm?.getDefaultSensor(Sensor.TYPE_GRAVITY)

    private val _state = MutableStateFlow(State(available = linear != null && gravitySensor != null))
    val state: StateFlow<State> = _state.asStateFlow()

    private val up = DoubleArray(3)
    private var haveUp = false
    private val fwdSum = DoubleArray(3)
    private var fwdSamples = 0
    private var fwd: DoubleArray? = null
    private val filtered = DoubleArray(3)
    private var lastEmit = 0L

    // OBD speed derivative
    private var lastSpeedT = 0L
    private var lastSpeed = -1.0
    @Volatile private var obdAccel = 0.0 // m/s²
    @Volatile private var obdAccelAt = 0L

    fun start() {
        if (linear == null || gravitySensor == null) return
        sm.registerListener(this, linear, SensorManager.SENSOR_DELAY_GAME)
        sm.registerListener(this, gravitySensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        sm?.unregisterListener(this)
    }

    fun resetPeaks() {
        _state.value = _state.value.copy(maxAccel = 0.0, maxBrake = 0.0, maxLeft = 0.0, maxRight = 0.0, trail = emptyList())
    }

    /** Feed each new OBD speed reading (km/h at time ms). */
    fun onSpeed(t: Long, kmh: Double) {
        if (lastSpeed >= 0 && t > lastSpeedT) {
            val dt = (t - lastSpeedT) / 1000.0
            if (dt in 0.05..2.0) {
                obdAccel = (kmh - lastSpeed) / 3.6 / dt
                obdAccelAt = t
            }
        }
        lastSpeedT = t
        lastSpeed = kmh
    }

    override fun onSensorChanged(e: SensorEvent) {
        when (e.sensor.type) {
            Sensor.TYPE_GRAVITY -> {
                val n = norm(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
                if (n > 1) {
                    for (i in 0..2) up[i] = e.values[i] / n
                    haveUp = true
                }
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> if (haveUp) onLinear(e)
        }
    }

    private fun onLinear(e: SensorEvent) {
        // low-pass, then remove the vertical part
        for (i in 0..2) filtered[i] = filtered[i] * 0.8 + e.values[i] * 0.2
        val vert = dot(filtered, up)
        val h = DoubleArray(3) { filtered[it] - vert * up[it] }
        val now = System.currentTimeMillis()

        // learn "forward" while the car clearly speeds up or slows down
        val oa = if (now - obdAccelAt < 1_500) obdAccel else 0.0
        val hn = norm(h[0], h[1], h[2])
        if (abs(oa) > 1.0 && hn > 0.6) {
            val sign = if (oa > 0) 1.0 else -1.0
            for (i in 0..2) fwdSum[i] += sign * h[i] / hn
            fwdSamples++
            if (fwdSamples >= 15) {
                // keep it horizontal and unit length
                val v = fwdSum.copyOf()
                val vv = dot(v, up)
                for (i in 0..2) v[i] -= vv * up[i]
                val n = norm(v[0], v[1], v[2])
                if (n > 0.1) fwd = DoubleArray(3) { v[it] / n }
            }
        }

        if (now - lastEmit < 100) return // ~10 updates per second is plenty for the screen
        lastEmit = now
        val f = fwd
        val s = _state.value
        val long: Double
        val lat: Double?
        if (f != null) {
            val right = cross(f, up) // forward × up = right
            long = dot(h, f) / G
            lat = dot(h, right) / G
        } else {
            long = oa / G
            lat = null
        }
        val trail = (s.trail + ((lat ?: 0.0) to long)).takeLast(60)
        _state.value = s.copy(
            longitudinal = long,
            lateral = lat,
            maxAccel = maxOf(s.maxAccel, long),
            maxBrake = maxOf(s.maxBrake, -long),
            maxLeft = maxOf(s.maxLeft, -(lat ?: 0.0)),
            maxRight = maxOf(s.maxRight, lat ?: 0.0),
            trail = trail,
            calibrated = f != null,
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun norm(x: Double, y: Double, z: Double) = sqrt(x * x + y * y + z * z)
    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    companion object {
        const val G = 9.80665
    }
}
