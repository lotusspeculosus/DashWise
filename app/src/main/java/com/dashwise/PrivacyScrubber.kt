package com.dashwise

import java.security.MessageDigest

/**
 * Removes details from debug logs before they leave the phone ("collect less"):
 *  - Bluetooth addresses → a short stable alias (still useful to see "same adapter as before")
 *  - names of other people's Bluetooth devices from the scan summary
 *  - the phone model from the start line
 *  - the VIN where the log names it
 * Sharing the log yourself (Share log) is unchanged; this is only applied to uploads.
 */
object PrivacyScrubber {
    private val MAC = Regex("\\b([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\\b")
    // Only where the log labels it as a VIN ("vin=…"): raw OBD frames such as 7E8064100BE3FB813
    // are also 17 characters and must stay readable for debugging.
    private val VIN = Regex("(?i)(vin[=: ]+)([A-HJ-NPR-Z0-9]{17})")
    private val SCAN_NAMES = Regex("(BLESCAN\\s+\\d+ devices, \\d+ unnamed); named: .*")
    private val START_MODEL = Regex("(=== app start · [^·]+· Android [^·]+?)· .*? ===")

    fun scrub(text: String): String = text.lineSequence().joinToString("\n") { scrubLine(it) }

    fun scrubLine(line: String): String {
        var s = line
        s = SCAN_NAMES.replace(s) { "${it.groupValues[1]}; names removed" }
        s = START_MODEL.replace(s) { "${it.groupValues[1].trimEnd()} ===" }
        s = MAC.replace(s) { "BT-" + alias(it.value.uppercase()) }
        s = VIN.replace(s) { it.groupValues[1] + "VIN-" + alias(it.groupValues[2].uppercase()) }
        return s
    }

    private fun alias(v: String): String =
        MessageDigest.getInstance("SHA-256").digest(("dashwise:" + v).toByteArray()).take(3).joinToString("") { "%02x".format(it) }
}
