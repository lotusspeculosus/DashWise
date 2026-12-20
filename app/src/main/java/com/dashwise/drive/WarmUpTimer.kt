package com.dashwise.drive

/**
 * How long the engine took to get warm on this trip.
 *
 * A trip often starts a second after connecting, with the engine already running and no temperature
 * read yet. Whether it was a cold start is therefore decided on the first temperature that arrives,
 * not at the start itself (drive of 2026-12-20: no warm-up time although the oil started at 9 °C).
 */
internal class WarmUpTimer(private val start: Long) {
    private var cold: Boolean? = null
    private var source: String? = null
    /** When the engine became warm; null = not yet, or it was warm from the start. */
    var warmAt: Long? = null
        private set

    val seconds: Long? get() = warmAt?.let { (it - start) / 1000 }

    fun update(now: Long, w: WarmUp) {
        if (w.level == WarmUp.Level.UNKNOWN) return
        val coldNow = w.level == WarmUp.Level.COLD || w.level == WarmUp.Level.WARMING
        if (cold == null) {
            // Coolant arrives before the oil temperature but warms up faster: give the oil a moment.
            if (w.source != "oil" && now - start < OIL_WAIT_MS) return
            cold = coldNow
            source = w.source
        }
        // Only the thermometer it started with: coolant is warm minutes before the oil.
        if (cold == true && warmAt == null && !coldNow && w.source == source) warmAt = now
    }

    companion object { const val OIL_WAIT_MS = 10_000L }
}
