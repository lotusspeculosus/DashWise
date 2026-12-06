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
}
