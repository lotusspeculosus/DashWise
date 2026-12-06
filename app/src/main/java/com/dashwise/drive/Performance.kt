package com.dashwise.drive

import org.json.JSONArray
import org.json.JSONObject

/**
 * Acceleration timers from OBD speed samples: 0–100 km/h, 80–120 km/h and the 1/4 mile (402 m)
 * from standstill. Crossing moments are interpolated between samples, so with fast speed polling
 * (~6–8 samples/s) results are good to about ±0.1–0.2 s.
 */
class PerformanceTimer {

    enum class Kind(val label: String) { ZERO_100("0–100 km/h"), MID_80_120("80–120 km/h"), QUARTER_MILE("1/4 mile") }

    data class Result(val kind: Kind, val seconds: Double, val endSpeedKmh: Double, val at: Long) {
        fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("s", seconds).put("v", endSpeedKmh).put("at", at)

        companion object {
            fun fromJson(o: JSONObject): Result? = runCatching {
                Result(Kind.valueOf(o.getString("kind")), o.getDouble("s"), o.getDouble("v"), o.getLong("at"))
            }.getOrNull()
        }
    }

    /** What each timer is doing, for the screen. */
    enum class Phase { WAITING, ARMED, RUNNING }

    var zeroPhase = Phase.WAITING; private set
    var midPhase = Phase.WAITING; private set

    private var lastT = 0L
    private var lastV = -1.0
    private var standingSince = 0L

    // 0–100 and 1/4 mile share the start (leaving standstill)
    private var runStart = 0L
    private var runDistance = 0.0
    private var zeroDone = false
    private var quarterDone = false

    // 80–120
    private var midStart = 0L

    fun reset() {
        lastT = 0; lastV = -1.0; standingSince = 0
        zeroPhase = Phase.WAITING; midPhase = Phase.WAITING
        runStart = 0; runDistance = 0.0; zeroDone = false; quarterDone = false; midStart = 0
    }

    /** Feed one speed sample (km/h at time [t] ms). Returns results finished by this sample. */
    fun onSpeed(t: Long, v: Double): List<Result> {
        val out = mutableListOf<Result>()
        if (lastV < 0 || t <= lastT) {
            lastT = t; lastV = v
            if (v < STILL) standingSince = t
            return out
        }
        val dt = (t - lastT) / 1000.0
        // ---- standstill → armed → running ----
        if (v < STILL) {
            if (standingSince == 0L) standingSince = t
            if (t - standingSince >= 1_000) {
                zeroPhase = Phase.ARMED
                runStart = 0; runDistance = 0.0; zeroDone = false; quarterDone = false
            }
        } else {
            standingSince = 0
            if (zeroPhase == Phase.ARMED && lastV < STILL) {
                // left standstill between the two samples: assume the car started moving halfway
                runStart = lastT + (t - lastT) / 2
                runDistance = 0.0
                zeroPhase = Phase.RUNNING
            }
        }
        if (zeroPhase == Phase.RUNNING) {
            val stepM = (lastV + v) / 2 / 3.6 * dt
            if (!quarterDone && runDistance + stepM >= QUARTER_M) {
                val f = ((QUARTER_M - runDistance) / stepM).coerceIn(0.0, 1.0)
                val tEnd = lastT + (t - lastT) * f
                out += Result(Kind.QUARTER_MILE, (tEnd - runStart) / 1000.0, lastV + (v - lastV) * f, t)
                quarterDone = true
            }
            runDistance += stepM
            if (!zeroDone && lastV < 100.0 && v >= 100.0) {
                out += Result(Kind.ZERO_100, (cross(lastT, lastV, t, v, 100.0) - runStart) / 1000.0, 100.0, t)
                zeroDone = true
            }
            // a run ends when both are done, or when the car slows down clearly (aborted)
            if ((zeroDone && quarterDone) || v < lastV - 8.0) zeroPhase = Phase.WAITING
        }
        // ---- 80–120 (rolling) ----
        when {
            v < 75.0 -> midPhase = Phase.ARMED
            midPhase == Phase.ARMED && lastV < 80.0 && v >= 80.0 -> {
                midStart = cross(lastT, lastV, t, v, 80.0).toLong(); midPhase = Phase.RUNNING
            }
            midPhase == Phase.RUNNING && lastV < 120.0 && v >= 120.0 -> {
                out += Result(Kind.MID_80_120, (cross(lastT, lastV, t, v, 120.0) - midStart) / 1000.0, 120.0, t)
                midPhase = Phase.WAITING
            }
            midPhase == Phase.RUNNING && v < lastV - 8.0 -> midPhase = Phase.WAITING // lifted off: aborted
        }
        lastT = t; lastV = v
        return out
    }

    /** Time (ms) at which the speed passed [target] between two samples, linearly interpolated. */
    private fun cross(t1: Long, v1: Double, t2: Long, v2: Double, target: Double): Double =
        if (v2 == v1) t2.toDouble() else t1 + (t2 - t1) * ((target - v1) / (v2 - v1)).coerceIn(0.0, 1.0)

    companion object {
        const val QUARTER_M = 402.336
        /** OBD speed comes in whole km/h: anything below this is standing still. */
        const val STILL = 0.5

        fun toJson(list: List<Result>): String = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
        fun fromJson(s: String?): List<Result> = runCatching {
            val a = JSONArray(s ?: "[]")
            List(a.length()) { a.getJSONObject(it) }.mapNotNull { Result.fromJson(it) }
        }.getOrDefault(emptyList())
    }
}
