package com.dashwise.sim

import android.os.SystemClock
import com.dashwise.elm.hex2
import java.util.Locale
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * A pretend adapter + car for testing without the car (debug builds only; picked as the
 * "Simulator" adapter). It behaves like the real car did in the 2026-11-28 log:
 *  - 0100 sent to 7E0 → 7F 01 11, the same request via 7DF works (engine answers as 7E8)
 *  - the same supported-PID bitmaps (BE3FB813 / A005A001 / 6AD00000)
 *  - 0902 → NO DATA, every 22xxxx → 7F 22 11
 * Live values follow a short loop: cold start, idle, then city/motorway driving with boost.
 *
 * Commands reach this class only after [com.dashwise.safety.CommandGuard] accepted them.
 */
object Simulator {
    const val ADDRESS = "SIMULATOR"
    const val NAME = "Simulator (demo car)"

    /** True while the app is connected to the simulator (uploads and trip history are skipped). */
    @Volatile var active = false

    private var header = "7DF"
    private var startedAt = 0L
    private val rnd = Random(42)

    /**
     * Test mode "slow broadcast" (switched on by the file files/sim_slow_broadcast): the ECU answers
     * 7DF only after 450 ms, which an adapter with adaptive timing (or a wait below 450 ms) misses –
     * like a user's car with a clone adapter. Needs ATAT0 + a long ATST, see ObdSession.slowBroadcast.
     */
    private var slowBroadcast = false
    /** The file contains "never": 7DF never answers (tests the error card + connection report). */
    private var neverBroadcast = false
    private var adaptiveOff = false
    private var waitSt = 0x32

    /**
     * Test mode "other protocol" (file files/sim_protocol with an ELM number, e.g. 3 = K-line,
     * 7 = 29-bit CAN): the car only answers on that protocol, found by the automatic search
     * (ATSP0). On 29-bit the engine still refuses 0100 on 11-bit 7E0 (7F 01 11), like the car in a
     * user's log. Default 6 = 11-bit CAN 500k.
     */
    private var carProtocol = '6'

    /** Unit tests: the car's protocol / "never answers standard OBD" without the files on a phone. */
    @Volatile var testProtocol: Char? = null
    @Volatile var testNeverAnswers = false
    /** Unit tests: an adapter that answers "?" to every command (seen with a vLinker MS). */
    @Volatile var testRejectsAll = false
    /** Unit tests: a car that gives this VIN (and after how long). */
    @Volatile var testVin: String? = null
    @Volatile var testVinDelayMs = 0L
    /** The adapter's protocol (ATSPx); '0' = automatic search not done yet. */
    private var adapterProtocol = '6'
    private var autoFound = false
    private var headersOn = true

    /** Extra time the last reply takes (read once by the transport). */
    @Volatile private var extraDelayMs = 0L

    fun reset() {
        header = "7DF"
        startedAt = SystemClock.elapsedRealtime()
        val mode = java.io.File("/data/user/0/com.dashwise/files/sim_slow_broadcast")
        slowBroadcast = mode.exists()
        neverBroadcast = slowBroadcast && runCatching { mode.readText().trim() == "never" }.getOrDefault(false)
        adaptiveOff = false
        waitSt = 0x32
        carProtocol = testProtocol ?: runCatching { java.io.File("/data/user/0/com.dashwise/files/sim_protocol").readText().trim().first() }
            .getOrNull()?.takeIf { it in '1'..'9' } ?: '6'
        if (testNeverAnswers) { slowBroadcast = true; neverBroadcast = true }
        adapterProtocol = '6'
        autoFound = false
        headersOn = true
        // Test mode "hot engine" (file files/sim_hot): coolant keeps rising to 115 °C, for the car-screen warning.
        hot = java.io.File("/data/user/0/com.dashwise/files/sim_hot").exists()
    }

    @Volatile private var hot = false

    fun takeExtraDelay(): Long = extraDelayMs.also { extraDelayMs = 0 }

    /** The adapter's text reply to one command, including the final '>' prompt. */
    fun reply(command: String): String {
        val cmd = command.trim().uppercase(Locale.ROOT).replace(" ", "")
        if (testRejectsAll) return "$cmd\r?\r\r>"
        val body = when {
            cmd == "ATZ" -> { header = "7DF"; adaptiveOff = false; waitSt = 0x32; adapterProtocol = '6'; autoFound = false; headersOn = true; "\r\rELM327 v2.3" }
            cmd.startsWith("ATSP") && cmd.length == 5 -> { adapterProtocol = cmd[4]; autoFound = false; "OK" }
            cmd == "ATH0" -> { headersOn = false; "OK" }
            cmd == "ATH1" -> { headersOn = true; "OK" }
            cmd == "ATAT0" -> { adaptiveOff = true; "OK" }
            cmd.startsWith("ATST") -> { waitSt = cmd.substring(4).toIntOrNull(16) ?: waitSt; "OK" }
            cmd == "ATI" -> "ELM327 v2.3"
            cmd == "ATRV" -> String.format(Locale.ROOT, "%.1fV", volts())
            cmd == "ATDPN" -> if (adapterProtocol == '0') "A0" else if (autoFound) "A$adapterProtocol" else "$adapterProtocol"
            cmd == "ATDP" -> com.dashwise.elm.ObdSession.protocolName(adapterProtocol) ?: "AUTO"
            cmd.startsWith("ATSH") -> { header = cmd.substring(4); "OK" }
            cmd == "ATE0" -> "ATE0\rOK" // the real Vgate echoes this one before echo goes off
            cmd.startsWith("AT") -> "OK"
            else -> obd(cmd)
        }
        return body + "\r\r>"
    }

    /** One reply as the adapter prints it on the current protocol (11/29-bit CAN with PCI byte, K-line/J1850 without). */
    private fun frame(vararg bytes: Int): String {
        val data = bytes.joinToString("") { hex2(it) }
        return when (adapterProtocol) {
            '7', '9' -> "18DAF110" + hex2(bytes.size) + data
            '1', '2', '3', '4', '5' -> if (headersOn) "486B10" + data + "00" else data
            else -> "7E8" + hex2(bytes.size) + data
        }
    }

    private fun obd(cmd: String): String {
        if (cmd.length < 2) return "?"
        if (adapterProtocol == '0') {
            // Automatic search: the adapter tries every protocol with a broadcast 0100.
            if (carProtocol == '6' && neverBroadcast) { extraDelayMs = 9_000; return "SEARCHING...\rUNABLE TO CONNECT" }
            extraDelayMs = if (carProtocol in "12345") 6_000 else 2_000
            adapterProtocol = carProtocol
            autoFound = true
            return "SEARCHING...\r" + obd(cmd)
        }
        if (adapterProtocol != carProtocol) {
            if (carProtocol in "79" && adapterProtocol in "68" && header == "7E0" && cmd.startsWith("01")) return frame(0x7F, 0x01, 0x11)
            return if (adapterProtocol in "6789") "NO DATA" else { extraDelayMs = 2_500; "BUS INIT: ...ERROR" }
        }
        if (adapterProtocol !in "68") {
            // 29-bit CAN / K-line: no ATSH, the adapter's default (functional) header.
            val service = cmd.substring(0, 2).toIntOrNull(16) ?: return "?"
            if (service == 0x01) {
                if (adapterProtocol in "12345") extraDelayMs = 60
                val pid = cmd.substring(2, 4).toInt(16)
                return pidData(pid)?.let { frame(0x41, pid, *it) } ?: "NO DATA"
            }
            return if (service == 0x03) frame(0x43, 0x00) else "NO DATA"
        }
        val service = cmd.substring(0, 2).toIntOrNull(16) ?: return "?"
        return when (service) {
            0x01 -> {
                if (header == "7E0") return frame(0x7F, 0x01, 0x11) // like the real ECM
                if (header != "7DF") return "NO DATA"
                if (slowBroadcast) {
                    val waitMs = waitSt * 4L
                    if (neverBroadcast || !adaptiveOff || waitMs < 450) {
                        extraDelayMs = if (adaptiveOff) waitMs else 100
                        return "NO DATA"
                    }
                    extraDelayMs = 450 + waitMs // the adapter keeps listening for the full wait after the answer
                }
                val pid = cmd.substring(2, 4).toInt(16)
                pidData(pid)?.let { frame(0x41, pid, *it) } ?: "NO DATA"
            }
            0x03 -> frame(0x43, 0x00) // no stored codes
            0x09 -> testVin?.takeIf { cmd == "0902" }?.let { vin ->
                extraDelayMs = testVinDelayMs
                multiFrame(intArrayOf(0x49, 0x02, 0x01) + vin.map { it.code })
            } ?: "NO DATA"            // like many cars, no VIN this way
            0x22 -> if (header == "7E0" && cmd.length == 6) did(cmd.substring(2).toInt(16)) else if (header == "7DF") "NO DATA" else frame(0x7F, 0x22, 0x11)
            0x21 -> if (header == "7E0" && cmd == "2100") engineBlock() else "NO DATA"
            else -> "NO DATA"
        }
    }

    /**
     * A few pretend manufacturer DIDs on the engine ECU, so the deep scan and the Decode tool have
     * something to find in a test build: coolant (A-40), rpm ((A*256+B)/4), a constant, speed via F40D.
     * Everything else: "request out of range", like a real ECU.
     */
    private fun did(id: Int): String {
        val hi = id shr 8
        val lo = id and 0xFF
        return when (id) {
            0x1005 -> frame(0x62, hi, lo, (coolant() + 40).toInt().coerceIn(0, 255))
            0x100C -> (rpm() * 4).toInt().let { frame(0x62, hi, lo, (it shr 8) and 0xFF, it and 0xFF) }
            0x1100 -> frame(0x62, hi, lo, 0x12, 0x34)
            0xF40D -> frame(0x62, hi, lo, speed().toInt().coerceIn(0, 255))
            else -> frame(0x7F, 0x22, 0x31)
        }
    }

    // ---- the pretend engine -------------------------------------------------------------------

    private fun t(): Double = (SystemClock.elapsedRealtime() - startedAt) / 1000.0

    /**
     * Where we are in the loop: 20 s idle after start, then repeating 90 s driving + 40 s standing
     * still (engine idling – lets you test the "parked" unlock). Null = standing still.
     */
    private fun drivePhase(): Double? {
        val tt = t()
        if (tt < 20) return null
        val inLoop = (tt - 20) % 130
        return if (inLoop < 90) inLoop / 90.0 else null
    }

    /** 0…1 accelerator. */
    private fun pedal(): Double {
        val p = drivePhase() ?: return 0.0
        val base = 0.25 + 0.2 * sin(p * 2 * PI) + 0.35 * max(0.0, sin(p * 6 * PI)) // a few hard pulls
        return base.coerceIn(0.0, 1.0)
    }

    private fun speed(): Double {
        val p = drivePhase() ?: return 0.0
        return (60 + 45 * sin(p * 2 * PI - PI / 2) + 10 * sin(p * 9 * PI)).coerceAtLeast(0.0)
    }

    private fun rpm(): Double {
        val v = speed()
        if (v < 1) return 820 + rnd.nextDouble(-20.0, 20.0)
        val gear = when { v < 20 -> 1; v < 40 -> 2; v < 60 -> 3; v < 85 -> 4; v < 110 -> 5; else -> 6 }
        val ratio = doubleArrayOf(0.0, 120.0, 72.0, 50.0, 39.0, 32.0, 27.0)[gear]
        return (v * ratio + 600 * pedal()).coerceIn(800.0, 6200.0)
    }

    private fun coolant() = min(if (hot) 115.0 else 90.0, 7 + t() * 0.9) // starts at 7 °C like the log, warm after ~90 s
    /** Calculated oil temperature: lags coolant while warming up, ends a few °C above it (like the real drive). */
    private fun oil() = min(95.0, 7 + max(0.0, t() - 15) * 0.6)

    /**
     * Pretend Suzuki engine data block (21 00): 208 data bytes, mostly 0xFF like the real one, with
     * oil temperature (byte 8), STFT (17), LTFT (21), coolant (42) and intake air (43). Multi-frame ISO-TP.
     */
    private fun engineBlock(): String {
        fun a(v: Double) = v.roundToInt().coerceIn(0, 255)
        val data = IntArray(208) { 0xFF }
        data[8] = a(oil() + 40)
        data[17] = a(128 + rnd.nextDouble(-4.0, 4.0))
        data[21] = a(128 + 9.0)
        data[42] = a(coolant() + 40)
        data[43] = a(iat() + 40)
        return multiFrame(intArrayOf(0x61, 0x00) + data)
    }

    private fun multiFrame(payload: IntArray): String {
        val lines = mutableListOf<String>()
        lines += "7E8" + hex2(0x10 or (payload.size shr 8)) + hex2(payload.size and 0xFF) + payload.take(6).joinToString("") { hex2(it) }
        var i = 6
        var seq = 1
        while (i < payload.size) {
            val chunk = payload.drop(i).take(7)
            lines += "7E8" + hex2(0x20 or (seq and 0x0F)) + chunk.joinToString("") { hex2(it) } + "00".repeat(7 - chunk.size)
            i += 7
            seq++
        }
        return lines.joinToString("\r")
    }
    private fun iat() = 3 + min(25.0, t() * 0.15) + 8 * pedal()
    private fun mapKpa() = if (speed() < 1) 32.0 else 35 + 170 * pedal()
    private fun volts() = if (t() < 3) 12.3 else 14.1 + rnd.nextDouble(-0.05, 0.05)

    private fun pidData(pid: Int): IntArray? {
        fun a(v: Double) = v.roundToInt().coerceIn(0, 255)
        fun ab(v: Double): IntArray { val x = v.roundToInt().coerceIn(0, 65535); return intArrayOf(x shr 8, x and 0xFF) }
        fun pct(p: Double) = a(p * 255.0 / 100.0)
        val load = (20 + 75 * pedal()).coerceAtMost(100.0)
        return when (pid) {
            0x00 -> intArrayOf(0xBE, 0x3F, 0xB8, 0x13)
            0x20 -> intArrayOf(0xA0, 0x05, 0xA0, 0x01)
            0x40 -> intArrayOf(0x6A, 0xD0, 0x00, 0x00)
            0x01 -> intArrayOf(0x00, 0x07, 0xE5, 0x00)              // MIL off, 0 codes
            0x03 -> intArrayOf(0x02, 0x00)                           // closed loop
            0x04 -> intArrayOf(pct(load))
            0x05 -> intArrayOf(a(coolant() + 40))
            0x06 -> intArrayOf(a(128 + rnd.nextDouble(-4.0, 4.0)))   // STFT ±3 %
            0x07 -> intArrayOf(a(128 + 3.0))                          // LTFT +2.3 %
            0x0B -> intArrayOf(a(mapKpa()))
            0x0C -> ab(rpm() * 4)
            0x0D -> intArrayOf(a(speed()))
            0x0E -> intArrayOf(a((12 - 8 * pedal() + 64) * 2))
            0x0F -> intArrayOf(a(iat() + 40))
            0x10 -> ab((2.5 + rpm() / 6000.0 * 110 * (0.2 + pedal())) * 100)
            0x11 -> intArrayOf(pct(15 + 80 * pedal()))
            0x13 -> intArrayOf(0x03)
            0x14 -> intArrayOf(a((0.45 + 0.4 * sin(t() * 5)) * 200), 0xFF)
            0x15 -> intArrayOf(a(0.72 * 200), 0xFF)
            0x1C -> intArrayOf(0x06)
            0x1F -> ab(t())
            0x21 -> ab(0.0)
            0x23 -> ab((50 + 150 * pedal()) * 100 / 10)
            0x2E -> intArrayOf(pct(12.0))
            0x30 -> intArrayOf(12)
            0x31 -> ab(1520.0)
            0x33 -> intArrayOf(102)
            0x42 -> ab(volts() * 1000)
            0x43 -> ab(load * 255 / 100 * 1.1)
            0x45 -> intArrayOf(pct(70 * pedal()))
            0x47 -> intArrayOf(pct(17 + 75 * pedal()))
            0x49 -> intArrayOf(pct(15 + 80 * pedal()))
            0x4A -> intArrayOf(pct(7 + 40 * pedal()))
            0x4C -> intArrayOf(pct(10 + 80 * pedal()))
            else -> null // not supported, like on the real car
        }
    }
}
