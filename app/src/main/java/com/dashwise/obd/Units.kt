package com.dashwise.obd

/**
 * Metric ↔ imperial for gauges. Values are always measured and stored in the signal's own
 * (metric) unit; only the display is converted.
 */
object Units {

    private class Conv(val to: String, val toDisplay: (Double) -> Double, val fromDisplay: (Double) -> Double, val extraDecimals: Int = 0)

    private val IMPERIAL: Map<String, Conv> = mapOf(
        "°C" to Conv("°F", { it * 9.0 / 5.0 + 32.0 }, { (it - 32.0) * 5.0 / 9.0 }),
        "kPa" to Conv("psi", { it * 0.145038 }, { it / 0.145038 }, 1),
        "bar" to Conv("psi", { it * 14.5038 }, { it / 14.5038 }, -1),
        "km/h" to Conv("mph", { it * 0.621371 }, { it / 0.621371 }),
        "km" to Conv("mi", { it * 0.621371 }, { it / 0.621371 }),
        "L/h" to Conv("gal/h", { it * 0.264172 }, { it / 0.264172 }),
        "Nm" to Conv("lb·ft", { it * 0.737562 }, { it / 0.737562 }),
        // UK miles per (imperial) gallon – an inverse scale: lower L/100 km = higher mpg
        "L/100km" to Conv("mpg", { if (it > 0.05) 282.481 / it else 0.0 }, { if (it > 0.05) 282.481 / it else 0.0 }),
    )

    /** True when the unit has an imperial counterpart (so the toggle makes sense). */
    fun convertible(unit: String) = unit in IMPERIAL

    fun label(unit: String, imperial: Boolean): String =
        if (imperial) IMPERIAL[unit]?.to ?: unit else unit

    fun toDisplay(value: Double, unit: String, imperial: Boolean): Double =
        if (imperial) IMPERIAL[unit]?.toDisplay?.invoke(value) ?: value else value

    fun fromDisplay(value: Double, unit: String, imperial: Boolean): Double =
        if (imperial) IMPERIAL[unit]?.fromDisplay?.invoke(value) ?: value else value

    /** Decimals that keep about the same precision after conversion (bar → psi needs fewer). */
    fun decimals(base: Int, unit: String, imperial: Boolean): Int =
        if (imperial) (base + (IMPERIAL[unit]?.extraDecimals ?: 0)).coerceIn(0, 4) else base
}
