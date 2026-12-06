package com.dashwise.obd

import com.dashwise.elm.hex2

/**
 * Standard SAE J1979 mode 01 values with their official formulas. Only numeric PIDs are listed
 * (status bitmaps such as 03, 12, 13, 1C, 51 are left out). PIDs that already have a hand-made
 * [Signals] entry (RPM, speed, trims, …) are not duplicated: [extraSignals] only holds the rest.
 *
 * Which ones the car really has is decided at runtime from the 0100/0120/0140… bitmaps.
 */
object PidCatalog {

    class Entry(
        val pid: Int,
        val name: String,
        val unit: String,
        val bytes: Int,
        val decimals: Int,
        val min: Double,
        val max: Double,
        val fast: Boolean,
        val severity: ((Double) -> Float)? = null,
        val fn: (IntArray) -> Double,
    )

    private fun a(d: IntArray) = d[0].toDouble()
    private fun ab(d: IntArray) = 256.0 * d[0] + d[1]
    private fun pct(d: IntArray) = d[0] * 100.0 / 255.0
    private fun trim(d: IntArray) = (d[0] - 128) * 100.0 / 128.0
    private fun temp(d: IntArray) = d[0] - 40.0
    private fun catTemp(d: IntArray) = ab(d) / 10.0 - 40.0
    private fun o2v(d: IntArray) = d[0] / 200.0

    val entries: List<Entry> = listOf(
        Entry(0x01, "Stored trouble codes", "", 4, 0, 0.0, 20.0, false) { (it[0] and 0x7F).toDouble() },
        Entry(0x04, "Engine load", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x05, "Coolant", "°C", 1, 0, -20.0, 130.0, false) { temp(it) },
        Entry(0x06, "STFT B1", "%", 1, 1, -25.0, 25.0, true) { trim(it) },
        Entry(0x07, "LTFT B1", "%", 1, 1, -25.0, 25.0, false) { trim(it) },
        Entry(0x08, "STFT B2", "%", 1, 1, -25.0, 25.0, true) { trim(it) },
        Entry(0x09, "LTFT B2", "%", 1, 1, -25.0, 25.0, false) { trim(it) },
        Entry(0x0A, "Fuel pressure", "kPa", 1, 0, 0.0, 765.0, true) { 3.0 * it[0] },
        Entry(0x0B, "MAP", "kPa", 1, 0, 0.0, 255.0, true) { a(it) },
        Entry(0x0C, "RPM", "rpm", 2, 0, 0.0, 7000.0, true) { ab(it) / 4.0 },
        Entry(0x0D, "Speed", "km/h", 1, 0, 0.0, 220.0, true) { a(it) },
        Entry(0x0E, "Timing adv", "°", 1, 1, -20.0, 50.0, true) { it[0] / 2.0 - 64.0 },
        Entry(0x0F, "Intake air", "°C", 1, 0, -20.0, 90.0, false) { temp(it) },
        Entry(0x10, "MAF", "g/s", 2, 2, 0.0, 120.0, true) { ab(it) / 100.0 },
        Entry(0x11, "Throttle", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x14, "O2 B1S1", "V", 2, 3, 0.0, 1.1, true) { o2v(it) },
        Entry(0x15, "O2 B1S2", "V", 2, 3, 0.0, 1.1, false) { o2v(it) },
        Entry(0x16, "O2 B1S3", "V", 2, 3, 0.0, 1.1, false) { o2v(it) },
        Entry(0x17, "O2 B1S4", "V", 2, 3, 0.0, 1.1, false) { o2v(it) },
        Entry(0x18, "O2 B2S1", "V", 2, 3, 0.0, 1.1, true) { o2v(it) },
        Entry(0x19, "O2 B2S2", "V", 2, 3, 0.0, 1.1, false) { o2v(it) },
        Entry(0x1A, "O2 B2S3", "V", 2, 3, 0.0, 1.1, false) { o2v(it) },
        Entry(0x1B, "O2 B2S4", "V", 2, 3, 0.0, 1.1, false) { o2v(it) },
        Entry(0x1F, "Run time since start", "s", 2, 0, 0.0, 7200.0, false) { ab(it) },
        Entry(0x21, "Distance with MIL on", "km", 2, 0, 0.0, 1000.0, false) { ab(it) },
        Entry(0x22, "Fuel rail (rel. vacuum)", "bar", 2, 2, 0.0, 60.0, true) { ab(it) * 0.079 / 100.0 },
        Entry(0x23, "Fuel rail", "bar", 2, 1, 0.0, 250.0, true) { ab(it) * 10.0 / 100.0 },
        Entry(0x24, "O2 B1S1 lambda", "λ", 4, 3, 0.6, 1.4, true) { ab(it) * 2.0 / 65536.0 },
        Entry(0x2C, "Commanded EGR", "%", 1, 0, 0.0, 100.0, false) { pct(it) },
        Entry(0x2D, "EGR error", "%", 1, 1, -100.0, 100.0, false) { trim(it) },
        Entry(0x2E, "Commanded evap purge", "%", 1, 0, 0.0, 100.0, false) { pct(it) },
        Entry(0x2F, "Fuel level", "%", 1, 0, 0.0, 100.0, false) { pct(it) },
        Entry(0x30, "Warm-ups since codes cleared", "", 1, 0, 0.0, 255.0, false) { a(it) },
        Entry(0x31, "Distance since codes cleared", "km", 2, 0, 0.0, 10000.0, false) { ab(it) },
        Entry(0x32, "Evap vapour pressure", "Pa", 2, 0, -8192.0, 8192.0, false) {
            val raw = ab(it).toInt()
            (if (raw >= 0x8000) raw - 0x10000 else raw) / 4.0
        },
        Entry(0x33, "Baro", "kPa", 1, 0, 70.0, 110.0, false) { a(it) },
        Entry(0x34, "O2 B1S1 lambda (wide-band)", "λ", 4, 3, 0.6, 1.4, true) { ab(it) * 2.0 / 65536.0 },
        Entry(0x3C, "Catalyst temp B1S1", "°C", 2, 0, 0.0, 1000.0, false, GaugeSpec.rising(850.0, 950.0)) { catTemp(it) },
        Entry(0x3D, "Catalyst temp B2S1", "°C", 2, 0, 0.0, 1000.0, false, GaugeSpec.rising(850.0, 950.0)) { catTemp(it) },
        Entry(0x3E, "Catalyst temp B1S2", "°C", 2, 0, 0.0, 1000.0, false) { catTemp(it) },
        Entry(0x3F, "Catalyst temp B2S2", "°C", 2, 0, 0.0, 1000.0, false) { catTemp(it) },
        Entry(0x42, "ECU voltage", "V", 2, 2, 10.0, 16.0, false, GaugeSpec.band(11.5, 12.2, 14.8, 15.5)) { ab(it) / 1000.0 },
        Entry(0x43, "Absolute load", "%", 2, 0, 0.0, 200.0, true) { ab(it) * 100.0 / 255.0 },
        Entry(0x44, "Commanded lambda", "λ", 2, 3, 0.6, 1.4, true) { ab(it) * 2.0 / 65536.0 },
        Entry(0x45, "Relative throttle", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x46, "Ambient air", "°C", 1, 0, -30.0, 50.0, false) { temp(it) },
        Entry(0x47, "Throttle position B", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x48, "Throttle position C", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x49, "Accelerator pedal D", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x4A, "Accelerator pedal E", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x4B, "Accelerator pedal F", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x4C, "Commanded throttle", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x4D, "Time with MIL on", "min", 2, 0, 0.0, 1000.0, false) { ab(it) },
        Entry(0x4E, "Time since codes cleared", "min", 2, 0, 0.0, 10000.0, false) { ab(it) },
        Entry(0x52, "Ethanol", "%", 1, 0, 0.0, 100.0, false) { pct(it) },
        Entry(0x5A, "Relative pedal", "%", 1, 0, 0.0, 100.0, true) { pct(it) },
        Entry(0x5C, "Oil temperature", "°C", 1, 0, -20.0, 150.0, false, GaugeSpec.rising(120.0, 135.0)) { temp(it) },
        Entry(0x5D, "Injection timing", "°", 2, 1, -210.0, 302.0, true) { ab(it) / 128.0 - 210.0 },
        Entry(0x5E, "Fuel rate", "L/h", 2, 2, 0.0, 30.0, true) { ab(it) / 20.0 },
        Entry(0x61, "Driver demand torque", "%", 1, 0, -125.0, 130.0, true) { it[0] - 125.0 },
        Entry(0x62, "Actual torque", "%", 1, 0, -125.0, 130.0, true) { it[0] - 125.0 },
        Entry(0x63, "Reference torque", "Nm", 2, 0, 0.0, 500.0, false) { ab(it) },
        Entry(0xA6, "Odometer", "km", 4, 1, 0.0, 300000.0, false) {
            (it[0].toLong() shl 24 or (it[1].toLong() shl 16) or (it[2].toLong() shl 8) or it[3].toLong()) / 10.0
        },
    )

    private val byPid = entries.associateBy { it.pid }
    fun entry(pid: Int): Entry? = byPid[pid]

    /** PIDs already shown by a hand-made signal (RPM, rail with fallbacks, lambda 34/24 …). */
    val coveredByCurated: Set<Int> by lazy {
        Signals.CURATED.flatMap { s -> s.candidates.map { it.pid } }.toSet()
    }

    fun signalId(pid: Int) = "pid_" + hex2(pid).lowercase()

    /** Catalog entries without a curated signal, as normal signals ("pid_5c", …). */
    val extraSignals: List<Signal> by lazy {
        entries.filter { it.pid !in coveredByCurated }.map { e ->
            Signal(
                id = signalId(e.pid),
                label = e.name,
                unit = e.unit,
                csvName = e.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_') +
                    (if (e.unit.isNotEmpty()) "_" + unitSuffix(e.unit) else ""),
                decimals = e.decimals,
                fast = e.fast,
                gauge = GaugeSpec(e.min, e.max, e.severity),
                candidates = listOf(Decoder(e.pid, e.bytes, e.fn)),
            )
        }
    }

    private fun unitSuffix(unit: String) = when (unit) {
        "°C" -> "c"
        "%" -> "pct"
        "°" -> "deg"
        "λ" -> "lambda"
        "L/h" -> "lph"
        else -> unit.lowercase().replace(Regex("[^a-z0-9]+"), "")
    }

    /** Which PID (if any) a signal reads, for the "your car" overview. */
    fun pidsOf(signal: Signal): List<Int> = signal.candidates.map { it.pid }
}
