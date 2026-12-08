package com.dashwise.drive

/**
 * The battery part of the car check, kept free of Android so it can be unit-tested.
 *
 * Lessons from real drives (2026-12-08):
 *  - The adapter's own reading (ATRV) is about 0.7 V lower than the ECU's (PID 42) while the engine
 *    runs (wiring/OBD-pin drop under load). Charging is therefore judged on the ECU voltage when the
 *    car has PID 42, and only with wider limits on the adapter reading.
 *  - Readings after the engine stopped (end of a trip) are not "while driving".
 *  - The alternator needs a moment after starting: the first [CHARGE_SETTLE_MS] after every engine
 *    start are left out.
 *  - A resting value taken with the ignition on (fuel pump, ECU, fans) reads lower than a real rest.
 *    A value from before the ignition (adapter awake, ECU silent) is preferred; otherwise the value
 *    is labelled "ignition on" and judged with lower limits.
 */
object BatteryCheck {
    data class Sample(val at: Long, val v: Double, val ignitionOn: Boolean)

    /** Left out of the charging average after each engine start. */
    const val CHARGE_SETTLE_MS = 30_000L
    /** Samples this close before the engine started belong to cranking, not rest. */
    const val CRANK_WINDOW_MS = 15_000L
    /** How old an ignition-off reading may be to count as this start's resting voltage. */
    const val REST_OFF_MAX_AGE_MS = 15 * 60_000L
    /** How old an ignition-on reading may be. */
    const val REST_ON_MAX_AGE_MS = 120_000L
    /** Samples kept by the sampler. */
    const val KEEP_MS = REST_OFF_MAX_AGE_MS

    data class AtStart(val restV: Double?, val restIgnitionOn: Boolean, val crankV: Double?)

    fun atStart(samples: List<Sample>, startedAt: Long): AtStart {
        val crank = samples.filter { it.at >= startedAt - CRANK_WINDOW_MS && it.ignitionOn }
        val before = samples.filter { it.at < startedAt - CRANK_WINDOW_MS }
        val off = before.filter { !it.ignitionOn && it.at >= startedAt - REST_OFF_MAX_AGE_MS }.takeLast(10)
        val on = before.filter { it.ignitionOn && it.at >= startedAt - REST_ON_MAX_AGE_MS }
        val offV = median(off.map { it.v })
        val onV = median(on.map { it.v })
        val restV = offV ?: onV
        // Cranking = a clear dip below the ignition-on level just before the start. Without an
        // ignition-on reference (only ignition-off rest), demand a bigger dip so the normal drop when
        // the ignition comes on isn't taken for cranking.
        val crankMin = crank.minOfOrNull { it.v }
        val crankV = when {
            crankMin == null -> null
            onV != null -> crankMin.takeIf { it < onV - 0.3 }
            offV != null -> crankMin.takeIf { it < offV - 1.0 }
            else -> null
        }
        return AtStart(restV, restIgnitionOn = offV == null, crankV = crankV)
    }

    /** "Battery low" in the car check. */
    fun restLow(v: Double, ignitionOn: Boolean) = v < (if (ignitionOn) 11.6 else 12.0)

    /** "Weak – have it tested" on the Car screen (a little stricter than [restLow]). */
    fun restWeak(v: Double, ignitionOn: Boolean) = v < (if (ignitionOn) 11.8 else 12.2)

    /** Limits for the trip's average charging voltage. */
    fun chargingOk(avg: Double, fromEcu: Boolean) = if (fromEcu) avg in 13.2..15.0 else avg in 12.5..15.0

    /** Limits for one reading while driving (10 in a row outside → trip warning). */
    fun readingOk(v: Double, fromEcu: Boolean) = if (fromEcu) v in 13.0..15.2 else v in 12.3..15.2

    /** True when this reading may count as "engine running, alternator charging". */
    fun countsAsCharging(rpm: Double?, now: Long, runningSince: Long) =
        rpm != null && rpm > 300 && now - runningSince >= CHARGE_SETTLE_MS

    private fun median(xs: List<Double>): Double? {
        if (xs.isEmpty()) return null
        val s = xs.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }
}
