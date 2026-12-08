package com.dashwise.auto

/**
 * When the car screen interrupts with a full-screen warning (Android Auto's IOT category allows
 * "notify users about an event"). Plain logic, no Android, so it can be unit-tested.
 *
 * Each problem fires ONCE and only re-arms after it has clearly cleared, so a value hovering around
 * a limit never pops up again and again. Voltage problems must last a while (no alarm for a dip),
 * and only count while the engine runs and the alternator has had time to start charging.
 */
class CarAlerts {
    enum class Kind { COOLANT_HOT, OIL_HOT, NOT_CHARGING, OVER_VOLTAGE }

    data class Alert(val kind: Kind, val value: Double)

    private val armed = Kind.entries.toMutableSet()
    private var runningSince: Long? = null
    private var lowSince: Long? = null
    private var highSince: Long? = null
    private var voltsOkSince: Long? = null

    /**
     * Feed the latest values (null = unknown). [voltsFromEcu] = [volts] is the ECU's own reading
     * (PID 42); the adapter's reading is ~0.7 V lower under load, so it gets a lower limit.
     * Returns at most one new alert.
     */
    fun check(now: Long, rpm: Double?, coolant: Double?, oil: Double?, volts: Double?, voltsFromEcu: Boolean): Alert? {
        val running = rpm != null && rpm > 300
        runningSince = if (running) runningSince ?: now else null

        // Re-arm once clearly back to normal.
        if (coolant != null && coolant < COOLANT_REARM) armed += Kind.COOLANT_HOT
        if (oil != null && oil < OIL_REARM) armed += Kind.OIL_HOT

        var fired: Alert? = null
        fun fire(kind: Kind, v: Double) {
            if (fired == null && kind in armed) {
                armed -= kind
                fired = Alert(kind, v)
            }
        }

        if (coolant != null && coolant >= COOLANT_HOT) fire(Kind.COOLANT_HOT, coolant)
        if (oil != null && oil >= OIL_HOT) fire(Kind.OIL_HOT, oil)

        val charging = running && now - (runningSince ?: now) >= com.dashwise.drive.BatteryCheck.CHARGE_SETTLE_MS
        if (charging && volts != null) {
            val low = volts < (if (voltsFromEcu) NOT_CHARGING_ECU else NOT_CHARGING_ADAPTER)
            val high = volts > OVER_VOLTAGE
            lowSince = if (low) lowSince ?: now else null
            highSince = if (high) highSince ?: now else null
            voltsOkSince = if (!low && !high) voltsOkSince ?: now else null
            if (voltsOkSince != null && now - voltsOkSince!! >= VOLTS_REARM_MS) {
                armed += Kind.NOT_CHARGING
                armed += Kind.OVER_VOLTAGE
            }
            if (lowSince != null && now - lowSince!! >= NOT_CHARGING_MS) fire(Kind.NOT_CHARGING, volts)
            if (highSince != null && now - highSince!! >= OVER_VOLTAGE_MS) fire(Kind.OVER_VOLTAGE, volts)
        } else {
            lowSince = null
            highSince = null
        }
        return fired
    }

    companion object {
        const val COOLANT_HOT = 110.0 // some engines run 100–105 °C on purpose
        const val COOLANT_REARM = 104.0
        const val OIL_HOT = 135.0 // the oil gauge's red zone
        const val OIL_REARM = 125.0
        const val NOT_CHARGING_ECU = 12.8
        const val NOT_CHARGING_ADAPTER = 12.3
        const val OVER_VOLTAGE = 15.5
        const val NOT_CHARGING_MS = 60_000L
        const val OVER_VOLTAGE_MS = 30_000L
        const val VOLTS_REARM_MS = 60_000L
    }
}
