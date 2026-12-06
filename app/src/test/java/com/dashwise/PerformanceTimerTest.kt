package com.dashwise

import com.dashwise.drive.PerformanceTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic runs at 7 samples per second, like fast speed polling. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class PerformanceTimerTest {
    private val step = 143L // ms

    /** Constant acceleration [a] km/h per s from standstill, after [still] ms parked. */
    private fun run(timer: PerformanceTimer, a: Double, untilS: Double, still: Long = 2_000): List<PerformanceTimer.Result> {
        val out = mutableListOf<PerformanceTimer.Result>()
        var t = 0L
        while (t < still) { out += timer.onSpeed(t, 0.0); t += step }
        val t0 = t - step / 2 // the car starts somewhere between the last 0 and the first moving sample
        while ((t - t0) / 1000.0 < untilS) {
            val v = a * (t - t0) / 1000.0
            out += timer.onSpeed(t, v)
            t += step
        }
        return out
    }

    @Test
    fun zeroToHundredAndQuarterMile() {
        val timer = PerformanceTimer()
        // 12.5 km/h per s → 100 km/h after exactly 8.0 s
        val results = run(timer, 12.5, 20.0)
        val zero = results.first { it.kind == PerformanceTimer.Kind.ZERO_100 }
        assertEquals(8.0, zero.seconds, 0.1)
        // 402 m at constant a = 3.472 m/s²: t = sqrt(2·402.3/3.472) = 15.22 s, v = 190 km/h
        val q = results.first { it.kind == PerformanceTimer.Kind.QUARTER_MILE }
        assertEquals(15.22, q.seconds, 0.15)
        assertEquals(190.3, q.endSpeedKmh, 2.0)
    }

    @Test
    fun eightyToHundredTwentyRolling() {
        val timer = PerformanceTimer()
        var t = 0L
        var v = 60.0
        val out = mutableListOf<PerformanceTimer.Result>()
        while (v < 130) { out += timer.onSpeed(t, v); t += step; v += 8.0 * step / 1000.0 } // 8 km/h per s
        val mid = out.first { it.kind == PerformanceTimer.Kind.MID_80_120 }
        assertEquals(5.0, mid.seconds, 0.1) // 40 km/h at 8 km/h/s
    }

    @Test
    fun noRunWithoutStandstillAndAbortOnLift() {
        val timer = PerformanceTimer()
        var t = 0L
        // already rolling: 0–100 must not start
        var out = (0 until 40).flatMap { i -> timer.onSpeed(t + i * step, 30.0 + i) }
        assertTrue(out.none { it.kind == PerformanceTimer.Kind.ZERO_100 })
        // a run that is aborted (slows down at 60) gives no 0–100
        val t2 = PerformanceTimer()
        t = 0
        repeat(15) { out = t2.onSpeed(t, 0.0); t += step }
        val all = mutableListOf<PerformanceTimer.Result>()
        var speed = 0.0
        repeat(40) { speed += 2.0; all += t2.onSpeed(t, speed); t += step }   // up to 80
        repeat(10) { speed -= 10.0; all += t2.onSpeed(t, speed.coerceAtLeast(0.0)); t += step }
        repeat(30) { speed += 3.0; all += t2.onSpeed(t, speed); t += step }   // accelerates again without stopping
        assertTrue(all.none { it.kind == PerformanceTimer.Kind.ZERO_100 })
    }

    @Test
    fun jsonRoundTrip() {
        val r = listOf(PerformanceTimer.Result(PerformanceTimer.Kind.ZERO_100, 7.84, 100.0, 1L))
        assertEquals(r, PerformanceTimer.fromJson(PerformanceTimer.toJson(r)))
    }
}
