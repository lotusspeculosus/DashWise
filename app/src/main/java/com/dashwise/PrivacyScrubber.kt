package com.dashwise

import java.security.MessageDigest

/**
 * Removes details from debug logs before they leave the phone ("collect less"):
 *  - Bluetooth addresses → a short stable alias (still useful to see "same adapter as before")
 *  - names of other people's Bluetooth devices from the scan summary
 *  - the phone model from the start line
 *  - the names of the adapter and of your cars
 *  - the VIN where the log names it
 *  - the server's address and e-mail addresses
 * Applied to uploads and to the log in "Export drives"; sharing the log yourself (Share log) is unchanged.
 */
object PrivacyScrubber {
    private val MAC = Regex("\\b([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b")
    // Only where the log labels it as a VIN ("vin=…"): raw OBD frames such as 7E8064100BE3FB813
    // are also 17 characters and must stay readable for debugging.
    private val VIN = Regex("(?i)(vin[=: ]+)([A-HJ-NPR-Z0-9]{17})")
    private val SCAN_NAMES = Regex("(BLESCAN\\s+\\d+ devices, \\d+ unnamed); named: .*")
    private val START_MODEL = Regex("(=== app start · [^·]+· Android [^·]+?)· .*? ===")

    private val LINK_NAME = Regex("(LINK\\s+\\w+\\(.*?\\bname=)(?!null\\b).*(, mtu=)")
    private val SPP_NAME = Regex("(Using classic Bluetooth \\(SPP\\) to ).*")
    private val CAR_NAME = Regex("(GARAGE\\s+(?:recognised car|car recognition set up for|new car profile)) .*")
    private val ID_REPLY = Regex("(> (?:0902|22F18C|22F190|22F1A[0-2])\\w* <) .*")
    private val ID_FOUND = Regex("(Found 22 (?:F18C|F190|F1A[0-2]):) .*")
    private val EMAIL = Regex("[\\w.+-]+@[\\w-]+\\.[\\w.-]+")
    private val HOST = Regex("(?i)(resolve host|connect to) (?:\"[^\"]*\"|\\S+)")
    private val SERVER by lazy {
        runCatching { java.net.URI(BuiltIn.serverUrl).host }.getOrNull()?.takeIf { it.length > 3 }?.let { Regex("(?i)" + Regex.escape(it)) }
    }

    fun scrub(text: String): String = text.lineSequence().joinToString("\n") { scrubLine(it) }

    fun scrubLine(line: String): String {
        var s = line
        s = SCAN_NAMES.replace(s) { "${it.groupValues[1]}; names removed" }
        s = START_MODEL.replace(s) { "${it.groupValues[1].trimEnd()} ===" }
        s = LINK_NAME.replace(s) { it.groupValues[1] + "removed" + it.groupValues[2] }
        s = SPP_NAME.replace(s) { it.groupValues[1] + "(name removed)" }
        s = CAR_NAME.replace(s) { it.groupValues[1] + " (name removed)" }
        s = ID_REPLY.replace(s) { it.groupValues[1] + " (removed)" }
        s = ID_FOUND.replace(s) { it.groupValues[1] + " (removed)" }
        s = EMAIL.replace(s, "(e-mail removed)")
        s = HOST.replace(s) { it.groupValues[1] + " (removed)" }
        SERVER?.let { s = it.replace(s, "(server)") }
        s = MAC.replace(s) { "BT-" + alias(it.value.uppercase()) }
        s = VIN.replace(s) { it.groupValues[1] + "VIN-" + alias(it.groupValues[2].uppercase()) }
        return s
    }

    private fun alias(v: String): String =
        MessageDigest.getInstance("SHA-256").digest(("dashwise:" + v).toByteArray()).take(3).joinToString("") { "%02x".format(it) }
}
