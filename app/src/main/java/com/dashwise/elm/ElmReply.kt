package com.dashwise.elm

import java.io.ByteArrayOutputStream
import java.util.Locale

fun Byte.u(): Int = toInt() and 0xFF

fun ByteArray.toHex(separator: String = " "): String =
    joinToString(separator) { String.format(Locale.ROOT, "%02X", it.u()) }

fun IntArray.toHex(separator: String = " "): String =
    joinToString(separator) { String.format(Locale.ROOT, "%02X", it and 0xFF) }

fun hex2(v: Int): String = String.format(Locale.ROOT, "%02X", v and 0xFF)
fun hex4(v: Int): String = String.format(Locale.ROOT, "%04X", v and 0xFFFF)

enum class ReplyStatus { OK, NO_DATA, ERROR }

/**
 * How replies look on the car's bus: 11-bit CAN (3-digit IDs, ISO-TP), 29-bit CAN (8-digit IDs,
 * ISO-TP) or the older K-line / J1850 protocols (headers off, one line per reply).
 */
enum class BusMode { CAN11, CAN29, LEGACY }

/**
 * A parsed reply to an OBD request, sent with headers on (ATH1) and spaces off (ATS0).
 * [frames] maps the responding CAN ID (e.g. "7E8") to the reassembled ISO-TP payload,
 * which starts with the service byte (0x41, 0x62, 0x7F …).
 */
class ElmReply(
    val command: String,
    val raw: String,
    val frames: Map<String, ByteArray>,
    val status: ReplyStatus,
    val errorText: String?,
) {
    /**
     * The bytes after `service+0x40` and [prefix] (e.g. PID or DID), or null when no frame
     * from [fromHeader] (any header when null) is a matching positive response.
     */
    fun positive(service: Int, prefix: IntArray = IntArray(0), fromHeader: String? = null): IntArray? {
        val want = service + 0x40
        for ((header, p) in frames) {
            if (fromHeader != null && header != fromHeader) continue
            if (p.size < 1 + prefix.size || p[0].u() != want) continue
            if (prefix.indices.all { p[1 + it].u() == prefix[it] }) {
                return IntArray(p.size - 1 - prefix.size) { p[1 + prefix.size + it].u() }
            }
        }
        return null
    }

    /**
     * The CAN ID of a frame that is a positive response to [service]/[prefix], or null.
     * With several answering ECUs (broadcast), [prefer] wins when it is among them.
     */
    fun positiveHeader(service: Int, prefix: IntArray = IntArray(0), prefer: String? = null): String? {
        if (prefer != null && positive(service, prefix, prefer) != null) return prefer
        return frames.keys.firstOrNull { positive(service, prefix, it) != null }
    }

    /** Negative response code (third byte of `7F <service> <NRC>`), or null. */
    fun negative(service: Int, fromHeader: String? = null): Int? {
        for ((header, p) in frames) {
            if (fromHeader != null && header != fromHeader) continue
            if (p.size >= 3 && p[0].u() == 0x7F && p[1].u() == service) return p[2].u()
        }
        return null
    }

    fun summary(): String = when (status) {
        ReplyStatus.OK -> frames.entries.joinToString(" | ") { "${it.key}: ${it.value.toHex()}" }
        else -> errorText ?: status.name
    }
}

object ElmParser {

    private val ERROR_MARKERS = listOf(
        "NO DATA", "CAN ERROR", "UNABLE TO CONNECT", "BUS INIT", "BUS BUSY", "BUS ERROR",
        "FB ERROR", "DATA ERROR", "BUFFER FULL", "STOPPED", "RX ERROR", "ERR", "?",
        "LV RESET", "ACT ALERT",
    )

    fun lines(raw: String): List<String> =
        raw.replace("\u0000", "")
            .split('\r', '\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != ">" && !it.startsWith("SEARCHING") }

    /** Text replies (AT commands) on one line, for logs and banners. */
    fun oneLine(raw: String): String = lines(raw).joinToString(" ")

    fun parse(command: String, raw: String, bus: BusMode = BusMode.CAN11): ElmReply {
        val assembler = IsoTpAssembler()
        val legacy = LinkedHashMap<String, ByteArray>()
        var error: String? = null
        for (line in lines(raw)) {
            val compact = line.replace(" ", "").uppercase(Locale.ROOT)
            when {
                bus == BusMode.CAN11 && isFrameLine(compact) ->
                    assembler.feed(compact.substring(0, 3), hexToBytes(compact.substring(3)))
                bus == BusMode.CAN29 && isFrame29(compact) ->
                    assembler.feed(compact.substring(0, 8), hexToBytes(compact.substring(8)))
                bus == BusMode.LEGACY && isLegacyLine(compact) ->
                    // K-line / J1850 with headers off: every line is one complete reply (no ISO-TP).
                    legacy[if (legacy.isEmpty()) LEGACY_ECU else "$LEGACY_ECU${legacy.size + 1}"] = hexToBytes(compact)
                ERROR_MARKERS.any { line.contains(it) } -> error = line
            }
        }
        val frames: Map<String, ByteArray> = if (bus == BusMode.LEGACY) legacy else assembler.result()
        val status = when {
            frames.isNotEmpty() -> ReplyStatus.OK
            error == null || error.contains("NO DATA") -> ReplyStatus.NO_DATA
            else -> ReplyStatus.ERROR
        }
        return ElmReply(command, raw, frames, status, error ?: if (frames.isEmpty()) "NO DATA" else null)
    }

    /** "7E8064100BE3EB811": 3 hex digits of 11-bit CAN ID, then whole data bytes. */
    private fun isFrameLine(s: String): Boolean =
        s.length >= 5 && (s.length - 3) % 2 == 0 && s.all { it in '0'..'9' || it in 'A'..'F' }

    /** "18DAF110064100BE3EB811": 8 hex digits of 29-bit CAN ID, then whole data bytes. */
    private fun isFrame29(s: String): Boolean =
        s.length >= 10 && s.length % 2 == 0 && s.all { it in '0'..'9' || it in 'A'..'F' }

    /** "4100BE3EB811": a whole reply as hex (K-line / J1850, headers off). */
    private fun isLegacyLine(s: String): Boolean =
        s.length >= 4 && s.length % 2 == 0 && s.all { it in '0'..'9' || it in 'A'..'F' }

    /** Name used for the (only) answering ECU on K-line / J1850 buses, where headers are off. */
    const val LEGACY_ECU = "ECU"

    fun hexToBytes(s: String): ByteArray =
        ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/**
 * Reassembles ISO 15765-2 frames per CAN ID. The ELM327 prints each CAN frame on its own line
 * (with the PCI byte, because headers are on), so multi-frame replies such as the VIN or long
 * mode 22 records arrive as a first frame (1x) followed by consecutive frames (2x).
 */
class IsoTpAssembler {
    private class Pending(val expected: Int) {
        val buffer = ByteArrayOutputStream()
    }

    private val done = LinkedHashMap<String, ByteArray>()
    private val pending = HashMap<String, Pending>()

    fun feed(header: String, data: ByteArray) {
        if (data.isEmpty()) return
        val pci = data[0].u()
        when (pci shr 4) {
            0x0 -> { // single frame
                val len = pci and 0x0F
                if (len in 1 until data.size) done[header] = data.copyOfRange(1, 1 + len)
            }
            0x1 -> { // first frame
                if (data.size < 2) return
                val len = ((pci and 0x0F) shl 8) or data[1].u()
                val p = Pending(len)
                p.buffer.write(data, 2, data.size - 2)
                pending[header] = p
                finishIfComplete(header, p)
            }
            0x2 -> { // consecutive frame
                val p = pending[header] ?: return
                p.buffer.write(data, 1, data.size - 1)
                finishIfComplete(header, p)
            }
            else -> Unit // flow control or junk
        }
    }

    private fun finishIfComplete(header: String, p: Pending) {
        if (p.buffer.size() >= p.expected) {
            done[header] = p.buffer.toByteArray().copyOf(p.expected)
            pending.remove(header)
        }
    }

    fun result(): Map<String, ByteArray> = done
}

/** Common UDS negative response codes, for display. */
fun nrcName(code: Int): String = when (code) {
    0x10 -> "generalReject"
    0x11 -> "serviceNotSupported"
    0x12 -> "subFunctionNotSupported"
    0x13 -> "incorrectLength"
    0x14 -> "responseTooLong"
    0x21 -> "busyRepeatRequest"
    0x22 -> "conditionsNotCorrect"
    0x31 -> "requestOutOfRange"
    0x33 -> "securityAccessDenied"
    0x78 -> "responsePending"
    0x7E -> "subFunctionNotSupportedInActiveSession"
    0x7F -> "serviceNotSupportedInActiveSession"
    else -> "NRC 0x${hex2(code)}"
}
