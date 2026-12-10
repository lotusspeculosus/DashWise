package com.dashwise.safety

import java.util.Locale

/**
 * The single gate every command goes through before it is written to the adapter.
 * It is checked twice: in [com.dashwise.elm.ElmLink.send] and again in
 * [com.dashwise.ble.BleTransport.writeCommand], which is the only code that writes to GATT.
 *
 * What reaches the car:
 *  - OBD services 01 (current data), 03 (stored DTCs), 09 (vehicle info) and
 *    22 (ReadDataByIdentifier), plus exactly one manufacturer request: 21 00 (Suzuki engine data
 *    block, read-only; approved by the user 2026-12-06). All read-only.
 *  - Nothing else. 04 (clear DTCs), 10, 11, 14, 19, 27, 2E, 2F, 31, 34–37, 3E, 85 and every other
 *    21 xx are rejected.
 *
 * What reaches only the adapter:
 *  - A fixed list of AT commands (reset, echo/linefeed/spaces/headers off/on, protocol selection
 *    ATSP0–9, voltage, version, timeout).
 *  - ATSH only with a diagnostic request ID (7DF, 7E0–7E7). Otherwise an allowed payload such as
 *    "0103" could be put on an arbitrary CAN ID where some module would read it as a control frame.
 *  - Raw-CAN and monitor modes (ATCAF0, ATMA, ATCM, ATBD, ATPP …) are not on the list.
 */
object CommandGuard {

    val ALLOWED_SERVICES: Set<Int> = setOf(0x01, 0x03, 0x09, 0x22)

    /**
     * Manufacturer service 0x21 ("read data by local identifier", read-only): ONLY the Suzuki engine
     * data block 21 00. Approved by the user on 2026-12-06 after a live test (oil temperature is in
     * that block). The header is limited to the engine ECU 7E0 by [com.dashwise.elm.ObdSession.readLocalId].
     */
    const val ENGINE_BLOCK = "2100"

    val ALLOWED_HEADERS: Set<String> = setOf("7DF") + (0..7).map { "7E$it" }

    private val FIXED_AT = setOf(
        "ATZ", "ATE0", "ATL0", "ATS0", "ATH1", "ATSP6",
        "ATAT0", // adaptive timing off (adapter-only, user-approved 2026-12-08) – for adapters that give up on 7DF too early
        // Protocol selection and headers off (adapter-only, user-approved 2026-12-10): automatic search
        // (ATSP0) and the nine OBD2 protocols – CAN 11/29-bit, ISO 9141-2 / KWP2000 K-line, J1850. ATH0
        // is needed on K-line / J1850, where replies are read without headers.
        "ATSP0", "ATSP1", "ATSP2", "ATSP3", "ATSP4", "ATSP5", "ATSP7", "ATSP8", "ATSP9", "ATH0",
        "ATRV", "ATI", "AT@1", "ATDP", "ATDPN",
    )

    private val HEX = Regex("^[0-9A-F]+$")

    sealed interface Verdict {
        data class Allowed(val command: String) : Verdict
        data class Rejected(val reason: String) : Verdict
    }

    fun check(raw: String): Verdict {
        val cmd = raw.trim().replace(" ", "").uppercase(Locale.ROOT)
        if (cmd.isEmpty()) {
            return Verdict.Rejected("empty command (a bare CR repeats the previous command)")
        }
        if (!cmd.all { it in '0'..'9' || it in 'A'..'Z' || it == '@' }) {
            return Verdict.Rejected("illegal characters")
        }
        return if (cmd.startsWith("AT")) checkAt(cmd) else checkObd(cmd)
    }

    /** Returns the normalised command, or throws [ForbiddenCommandException]. */
    fun requireAllowed(raw: String): String = when (val v = check(raw)) {
        is Verdict.Allowed -> v.command
        is Verdict.Rejected -> throw ForbiddenCommandException(raw, v.reason)
    }

    private fun checkAt(cmd: String): Verdict = when {
        cmd in FIXED_AT -> Verdict.Allowed(cmd)
        cmd.startsWith("ATSH") -> {
            val header = cmd.removePrefix("ATSH")
            if (header in ALLOWED_HEADERS) Verdict.Allowed(cmd)
            else Verdict.Rejected("header '$header' is not a diagnostic request ID")
        }
        cmd.startsWith("ATST") && cmd.length == 6 && HEX.matches(cmd.substring(4)) -> Verdict.Allowed(cmd)
        else -> Verdict.Rejected("AT command not whitelisted")
    }

    private fun checkObd(cmd: String): Verdict {
        if (!HEX.matches(cmd)) return Verdict.Rejected("not a hex request")
        if (cmd.length % 2 != 0) return Verdict.Rejected("odd number of hex digits")
        val service = cmd.substring(0, 2).toInt(16)
        if (service == 0x21) {
            return if (cmd == ENGINE_BLOCK) Verdict.Allowed(cmd)
            else Verdict.Rejected("service 0x21: only the engine data block 21 00 is allowed")
        }
        if (service !in ALLOWED_SERVICES) {
            return Verdict.Rejected(String.format(Locale.ROOT, "service 0x%02X is not whitelisted", service))
        }
        val dataBytes = cmd.length / 2 - 1
        val shapeOk = when (service) {
            0x01 -> dataBytes in 1..6   // 1–6 PIDs
            0x03 -> dataBytes == 0
            0x09 -> dataBytes == 1
            0x22 -> dataBytes == 2      // exactly one 16-bit DID
            else -> false
        }
        if (!shapeOk) return Verdict.Rejected("wrong length for service ${cmd.substring(0, 2)}")
        return Verdict.Allowed(cmd)
    }
}

class ForbiddenCommandException(command: String, reason: String) :
    SecurityException("Blocked \"$command\": $reason")
