package com.dashwise.ble

/**
 * Friendly names for adapters on screen. Some adapters advertise a name meant for iPhones
 * (the Vgate iCar Pro BLE calls itself "IOS-Vlink"); this is an Android app, so that prefix is
 * dropped for display. The raw name is still used for matching and in the debug log.
 */
object AdapterNames {
    private val PLATFORM_PREFIX = Regex("^(?i)ios[-_ ]+")

    fun display(raw: String?): String? {
        val name = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val stripped = PLATFORM_PREFIX.replace(name, "").trim()
        return when {
            stripped.equals("vlink", ignoreCase = true) -> "Vgate iCar Pro"
            stripped.isEmpty() -> name
            else -> stripped
        }
    }

    /**
     * Carista's own adapters. Logs from other users show them refusing standard OBD on every
     * protocol while the same car answers an ordinary ELM327 adapter; they seem to be meant for the
     * Carista app only (not confirmed by Carista).
     */
    fun isCarista(raw: String?): Boolean = raw?.contains("carista", ignoreCase = true) == true

    /**
     * Bluetooth devices that are known not to be OBD adapters (a user once picked a RaceBox GPS lap
     * timer). Only a hint for the device lists; they can still be picked.
     */
    fun knownNotObd(raw: String?): Boolean {
        val compact = raw?.uppercase().orEmpty().replace("-", "").replace(" ", "").replace("_", "")
        if (compact.isEmpty()) return false
        return NOT_OBD.any { compact.contains(it) }
    }

    private val NOT_OBD = listOf(
        "RACEBOX", "GARMIN", "AIRPODS", "BUDS", "WATCH", "FITBIT", "JBL", "BOSE", "BEATS",
        "HEADPHONE", "HEADSET", "SPEAKER", "SOUNDBAR", "POLAR", "WAHOO", "GOPRO",
    )
}
