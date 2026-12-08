package com.dashwise.obd

import com.dashwise.decode.Formula
import com.dashwise.elm.hex4
import kotlin.math.abs

/** How to turn the data bytes of a mode 01 reply (after 41 PID) into a number. */
class Decoder(val pid: Int, val bytes: Int, val fn: (IntArray) -> Double)

enum class Kind { PID, BATTERY, BOOST, DID, LOCAL, CALC }

/**
 * A value inside a manufacturer data block read with service 21 (only 21 00 on the engine is
 * allowed): byte [index] of the data after "61 <lid>", converted with [fn].
 */
class LocalField(val lid: Int, val index: Int, val fn: (Int) -> Double)

/**
 * Display range and warning behaviour of a gauge.
 * [severity] maps a value to 0 (fine, green) … 0.5 (orange) … 1 (limit, red);
 * null means "no limits": the gauge uses the accent colour.
 * [autoRange] gauges scale to the values seen so far (used for user DIDs).
 */
class GaugeSpec(
    val min: Double,
    val max: Double,
    val severity: ((Double) -> Float)? = null,
    val autoRange: Boolean = false,
) {
    companion object {
        fun rising(okUntil: Double, limit: Double): (Double) -> Float =
            { v -> ((v - okUntil) / (limit - okUntil)).coerceIn(0.0, 1.0).toFloat() }

        fun deviation(okWithin: Double, limit: Double): (Double) -> Float =
            { v -> ((abs(v) - okWithin) / (limit - okWithin)).coerceIn(0.0, 1.0).toFloat() }

        fun band(lowLimit: Double, lowOk: Double, highOk: Double, highLimit: Double): (Double) -> Float = { v ->
            when {
                v < lowOk -> ((lowOk - v) / (lowOk - lowLimit)).coerceIn(0.0, 1.0).toFloat()
                v > highOk -> ((v - highOk) / (highLimit - highOk)).coerceIn(0.0, 1.0).toFloat()
                else -> 0f
            }
        }
    }
}

/**
 * One value on the Live screen / in the CSV. For PIDs, [candidates] are tried in order and the
 * first PID the ECU reports as supported is used (e.g. wide-band 0x34, then 0x24 for the O2 sensor).
 * For confirmed mode 22 DIDs, [header], [did] and [formula] are set.
 */
class Signal(
    val id: String,
    label: String,
    val unit: String,
    val csvName: String,
    val decimals: Int,
    val fast: Boolean,
    val gauge: GaugeSpec,
    val candidates: List<Decoder> = emptyList(),
    val kind: Kind = Kind.PID,
    val header: String? = null,
    val did: Int? = null,
    val formula: Formula? = null,
    /** For [Kind.LOCAL]: where the value sits in the 21 xx block ([header] is the ECU, 7E0). */
    val local: LocalField? = null,
) {
    /** The English name (as in CSV files and the code). */
    val labelEn: String = label
    /** The name in the phone's language. */
    val label: String get() = com.dashwise.i18n.I18n.t(labelEn)
}

object Signals {
    private fun ab(d: IntArray) = 256.0 * d[0] + d[1]

    /** Colour limits follow [com.dashwise.drive.DriveLimits] (lower while the engine is cold). */
    val RPM = Signal(
        "rpm", "RPM", "rpm", "rpm", 0, true,
        GaugeSpec(0.0, 7000.0, { v ->
            val ok = com.dashwise.drive.DriveLimits.rpmOkUntil
            val limit = com.dashwise.drive.DriveLimits.rpmLimit
            ((v - ok) / (limit - ok)).coerceIn(0.0, 1.0).toFloat()
        }),
        listOf(Decoder(0x0C, 2) { ab(it) / 4.0 }),
    )
    val SPEED = Signal(
        "speed", "Speed", "km/h", "speed_kmh", 0, true, GaugeSpec(0.0, 220.0),
        listOf(Decoder(0x0D, 1) { it[0].toDouble() }),
    )
    val THROTTLE = Signal(
        "throttle", "Throttle", "%", "throttle_pct", 0, true, GaugeSpec(0.0, 100.0),
        listOf(Decoder(0x11, 1) { it[0] * 100.0 / 255.0 }),
    )
    val STFT = Signal(
        "stft", "STFT B1", "%", "stft_b1_pct", 1, true,
        GaugeSpec(-25.0, 25.0, GaugeSpec.deviation(5.0, 20.0)),
        listOf(Decoder(0x06, 1) { (it[0] - 128) * 100.0 / 128.0 }),
    )
    val LTFT = Signal(
        "ltft", "LTFT B1", "%", "ltft_b1_pct", 1, false,
        GaugeSpec(-25.0, 25.0, GaugeSpec.deviation(5.0, 20.0)),
        listOf(Decoder(0x07, 1) { (it[0] - 128) * 100.0 / 128.0 }),
    )
    val COOLANT = Signal(
        "coolant", "Coolant", "°C", "coolant_c", 0, false,
        GaugeSpec(-20.0, 130.0, GaugeSpec.rising(102.0, 112.0)),
        listOf(Decoder(0x05, 1) { it[0] - 40.0 }),
    )
    /**
     * Engine oil temperature, calculated by the Suzuki engine ECU: byte 8 of the engine data block
     * (21 00 on 7E0), minus 40. Found from Suzuki sensor definitions and confirmed on the user's car
     * in a 17-minute drive (lagged coolant while warming up, settled a few °C above it).
     */
    val OIL = Signal(
        "oil", "Oil temp", "°C", "oil_temp_c", 0, false,
        GaugeSpec(20.0, 140.0, GaugeSpec.rising(120.0, 135.0)),
        kind = Kind.LOCAL, header = "7E0",
        local = LocalField(0x00, 8) { it - 40.0 },
    )
    val IAT = Signal(
        "iat", "Intake air", "°C", "iat_c", 0, false,
        GaugeSpec(-20.0, 90.0, GaugeSpec.rising(50.0, 70.0)),
        listOf(Decoder(0x0F, 1) { it[0] - 40.0 }),
    )
    val MAF = Signal(
        "maf", "MAF", "g/s", "maf_gs", 2, true, GaugeSpec(0.0, 120.0),
        listOf(Decoder(0x10, 2) { ab(it) / 100.0 }),
    )
    val MAP = Signal(
        "map", "MAP", "kPa", "map_kpa", 0, true, GaugeSpec(0.0, 255.0),
        listOf(Decoder(0x0B, 1) { it[0].toDouble() }),
    )
    val BARO = Signal(
        "baro", "Baro", "kPa", "baro_kpa", 0, false, GaugeSpec(70.0, 110.0),
        listOf(Decoder(0x33, 1) { it[0].toDouble() }),
    )
    val BOOST = Signal(
        "boost", "Boost", "bar", "boost_bar", 2, true,
        GaugeSpec(-1.0, 1.6, GaugeSpec.rising(1.2, 1.5)), kind = Kind.BOOST,
    )

    /** K14C is direct injection: 0x23 rail gauge pressure (10 kPa/bit), else 0x59 absolute, else 0x22. */
    val RAIL = Signal(
        "rail", "Fuel rail", "bar", "fuel_rail_bar", 1, true, GaugeSpec(0.0, 250.0),
        listOf(
            Decoder(0x23, 2) { ab(it) * 10.0 / 100.0 },
            Decoder(0x59, 2) { ab(it) * 10.0 / 100.0 },
            Decoder(0x22, 2) { ab(it) * 0.079 / 100.0 },
        ),
    )

    val TIMING = Signal(
        "timing", "Timing adv", "°", "timing_deg", 1, true, GaugeSpec(-20.0, 50.0),
        listOf(Decoder(0x0E, 1) { it[0] / 2.0 - 64.0 }),
    )

    /** Wide-band O2 B1S1 as lambda: 0x34 (current type) or 0x24 (voltage type). */
    val O2_LAMBDA = Signal(
        "o2_lambda", "O2 B1S1", "λ", "o2_b1s1_lambda", 3, true, GaugeSpec(0.6, 1.4),
        listOf(
            Decoder(0x34, 4) { ab(it) * 2.0 / 65536.0 },
            Decoder(0x24, 4) { ab(it) * 2.0 / 65536.0 },
        ),
    )
    val O2_S1_V = Signal(
        "o2_s1_v", "O2 B1S1", "V", "o2_b1s1_v", 3, true, GaugeSpec(0.0, 1.1),
        listOf(Decoder(0x14, 2) { it[0] / 200.0 }),
    )
    val O2_S2_V = Signal(
        "o2_s2_v", "O2 B1S2", "V", "o2_b1s2_v", 3, false, GaugeSpec(0.0, 1.1),
        listOf(Decoder(0x15, 2) { it[0] / 200.0 }),
    )

    val BATTERY = Signal(
        "battery", "Battery", "V", "battery_v", 1, false,
        GaugeSpec(10.0, 16.0, GaugeSpec.band(11.5, 12.2, 14.8, 15.5)), kind = Kind.BATTERY,
    )

    /** Fuel use (L/h), calculated from MAF + fuel trims, or the engine's own fuel rate (PID 5E). */
    val FUEL_RATE = Signal("fuel_lh", "Fuel use", "L/h", "fuel_lh", 2, true, GaugeSpec(0.0, 25.0), kind = Kind.CALC)

    /** Consumption while driving (L/100 km); empty while standing still. */
    val ECONOMY = Signal("fuel_l100", "Economy", "L/100km", "fuel_l100km", 1, true, GaugeSpec(0.0, 20.0), kind = Kind.CALC)

    /** Hand-made signals (with fallbacks and colour limits) – these make up the default layout. */
    val CURATED: List<Signal> = listOf(
        RPM, SPEED, BOOST, STFT, LTFT, THROTTLE, MAF, MAP, RAIL, TIMING,
        O2_LAMBDA, O2_S1_V, O2_S2_V, COOLANT, OIL, IAT, BARO, BATTERY, ECONOMY, FUEL_RATE,
    )

    /** Curated signals followed by every other standard mode 01 value from [PidCatalog]. */
    val ALL: List<Signal> by lazy { CURATED + PidCatalog.extraSignals }

    /** The standard oil temperature (PID 5C) – only shown when the ECU lists it as supported. */
    const val OIL_PID_ID = "pid_5c"
    /** PID 42 "control module voltage": the ECU's own reading – used for the charging check. */
    const val ECU_VOLTAGE_ID = "pid_42"

    /** The standard values the Decode recorder correlates unknown DIDs against. */
    val DECODE_REFERENCES: List<Signal> = listOf(COOLANT, IAT, RPM, SPEED, MAP, THROTTLE, BATTERY, STFT, LTFT)

    fun didSignalId(header: String, did: Int) = "did:$header:${hex4(did)}"

    /** A confirmed mode 22 DID shown as a normal gauge. */
    fun forDid(header: String, did: Int, name: String, unit: String, formula: Formula): Signal = Signal(
        id = didSignalId(header, did),
        label = name,
        unit = unit,
        csvName = "did_${header}_${hex4(did)}",
        decimals = 1,
        fast = true,
        gauge = GaugeSpec(0.0, 100.0, autoRange = true),
        kind = Kind.DID,
        header = header,
        did = did,
        formula = formula,
    )
}
