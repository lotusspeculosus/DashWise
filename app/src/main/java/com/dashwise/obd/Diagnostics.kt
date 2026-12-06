package com.dashwise.obd

import android.content.Context

/**
 * Plain-language trouble codes and emission readiness (both read-only: mode 03 and mode 01 PID 01).
 */
object Diagnostics {

    // ---- trouble codes ------------------------------------------------------------------------

    /** What a code means. [severity]: 1 = check soon, 2 = have it checked promptly, 3 = serious / stop. */
    data class DtcInfo(
        val code: String,
        val description: String,
        val system: String,
        val manufacturerSpecific: Boolean,
        val known: Boolean,
        val severity: Int,
    )

    @Volatile private var table: Map<String, Pair<String, Int>>? = null

    /** Loads the generic code table from assets once (`assets/dtc/codes_en.tsv`). */
    fun load(context: Context) {
        if (table != null) return
        table = context.assets.open("dtc/codes_en.tsv").bufferedReader().useLines { lines -> parseTable(lines.toList()) }
    }

    fun parseTable(lines: List<String>): Map<String, Pair<String, Int>> =
        lines.filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 2) null else p[0].trim().uppercase() to (p[1].trim() to (p.getOrNull(2)?.trim()?.toIntOrNull() ?: 1))
        }.toMap()

    /** For tests: use a table without Android assets. */
    fun setTable(t: Map<String, Pair<String, Int>>) {
        table = t
    }

    fun describe(code: String): DtcInfo {
        val c = code.trim().uppercase()
        val system = systemOf(c)
        val maker = isManufacturerSpecific(c)
        val hit = table?.get(c)
        return when {
            hit != null -> DtcInfo(c, hit.first, system, maker, true, hit.second)
            maker -> DtcInfo(c, "Manufacturer-specific code – the exact meaning depends on the make. Area: ${system.lowercase()}.", system, true, false, 1)
            else -> DtcInfo(c, "Generic code in the area: ${system.lowercase()}.", system, false, false, 1)
        }
    }

    /** P1xxx, P30xx–P33xx, C1/C2, B1/B2, U1/U2 are defined by each car maker; the rest is generic (SAE). */
    fun isManufacturerSpecific(code: String): Boolean {
        if (code.length < 5) return false
        val d1 = code[1]
        return when (code[0]) {
            'P' -> d1 == '1' || (d1 == '3' && code[2] in '0'..'3')
            else -> d1 == '1' || d1 == '2'
        }
    }

    fun systemOf(code: String): String {
        if (code.length < 5) return "Unknown"
        return when (code[0]) {
            'P' -> when (code[2]) {
                '0' -> "Fuel, air and emission controls"
                '1', '2' -> "Fuel and air metering"
                '3' -> "Ignition system or misfire"
                '4' -> "Auxiliary emission controls"
                '5' -> "Vehicle speed, idle control and inputs"
                '6' -> "Engine computer and outputs"
                '7', '8', '9' -> "Transmission"
                'A', 'B', 'C' -> "Hybrid / electric drive"
                else -> "Powertrain"
            }
            'C' -> "Chassis (brakes, steering, suspension)"
            'B' -> "Body (airbags, comfort, lights)"
            'U' -> "Network communication between control units"
            else -> "Unknown"
        }
    }

    // ---- emission readiness (mode 01 PID 01) -----------------------------------------------------

    data class Monitor(val name: String, val available: Boolean, val complete: Boolean)

    data class Readiness(
        val milOn: Boolean,
        val dtcCount: Int,
        val diesel: Boolean,
        val monitors: List<Monitor>,
    ) {
        val supported: List<Monitor> get() = monitors.filter { it.available }
        val incomplete: List<Monitor> get() = supported.filter { !it.complete }
        /** All supported self-tests done and no warning light: what an emission test with OBD looks at. */
        val ready: Boolean get() = !milOn && incomplete.isEmpty()
    }

    private val CONTINUOUS = listOf("Misfire", "Fuel system", "Components")
    private val SPARK = listOf("Catalyst", "Heated catalyst", "Evaporative system", "Secondary air", "A/C refrigerant", "Oxygen sensor", "Oxygen sensor heater", "EGR / VVT system")
    private val DIESEL = listOf("NMHC catalyst", "NOx / SCR aftertreatment", null, "Boost pressure", null, "Exhaust gas sensor", "Particulate filter", "EGR / VVT system")

    /** [d] = the 4 data bytes A B C D after "41 01" (SAE J1979). */
    fun parseReadiness(d: IntArray): Readiness? {
        if (d.size < 4) return null
        val (a, b, c, dd) = d
        val diesel = (b shr 3) and 1 == 1
        val monitors = mutableListOf<Monitor>()
        CONTINUOUS.forEachIndexed { i, name ->
            monitors += Monitor(name, (b shr i) and 1 == 1, (b shr (i + 4)) and 1 == 0)
        }
        val names = if (diesel) DIESEL else SPARK
        names.forEachIndexed { i, name ->
            if (name != null) monitors += Monitor(name, (c shr i) and 1 == 1, (dd shr i) and 1 == 0)
        }
        return Readiness(milOn = (a shr 7) and 1 == 1, dtcCount = a and 0x7F, diesel = diesel, monitors = monitors)
    }

    // ---- freeze frame (mode 02) -------------------------------------------------------------------

    /** The standard values worth showing from a freeze frame (PID, label). */
    val FREEZE_PIDS: List<Int> = listOf(0x02, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x11)
}
