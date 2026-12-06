package com.dashwise.obd

/**
 * Fuel for the consumption calculation. With a mass air flow sensor, fuel flow ≈ air ÷ air-fuel
 * ratio (stoichiometric in closed loop), corrected by the fuel trims, divided by density for litres.
 * Diesel runs lean at a varying ratio, so it can only use the engine's own fuel rate (PID 5E).
 */
enum class FuelType(val label: String, val afr: Double?, val densityGPerL: Double) {
    PETROL("Petrol (E5)", 14.7, 745.0),
    E10("Petrol E10", 14.1, 750.0),
    DIESEL("Diesel", null, 832.0),
    LPG("LPG", 15.5, 540.0);

    /** Litres per hour from MAF (g/s) and the total fuel trim (%), or null when this fuel can't use MAF. */
    fun litresPerHour(mafGs: Double, trimPct: Double): Double? {
        val ratio = afr ?: return null
        val fuelGs = mafGs / ratio * (1 + trimPct / 100.0)
        return (fuelGs * 3600.0 / densityGPerL).coerceAtLeast(0.0)
    }

    companion object {
        fun of(name: String?): FuelType = entries.firstOrNull { it.name == name } ?: PETROL

        /** L/100 km from L/h and km/h; null when (almost) standing still. */
        fun per100km(litresPerHour: Double, speedKmh: Double): Double? =
            if (speedKmh < 5.0) null else (litresPerHour / speedKmh * 100.0).coerceAtMost(99.9)
    }
}
