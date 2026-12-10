package com.dashwise

import com.dashwise.safety.CommandGuard
import com.dashwise.safety.ForbiddenCommandException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CommandGuardTest {

    private fun allowed(cmd: String) =
        assertTrue("$cmd should be allowed", CommandGuard.check(cmd) is CommandGuard.Verdict.Allowed)

    private fun rejected(cmd: String) =
        assertTrue("$cmd should be rejected", CommandGuard.check(cmd) is CommandGuard.Verdict.Rejected)

    @Test
    fun initSequenceAndReadServicesAllowed() {
        listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH1", "ATSP6", "ATRV", "ATI").forEach(::allowed)
        listOf("0100", "0106", "0107", "010C", "010D0C05", "0110", "010B", "03", "0902", "22F190", "221234").forEach(::allowed)
        listOf("ATSH7E0", "ATSH7E1", "ATSH7DF", "ATSH7E7").forEach(::allowed)
        allowed("  01 0c ") // spaces and lower case are normalised
    }

    @Test
    fun writeAndControlServicesRejected() {
        listOf(
            "04", "0400", "1003", "1001", "1101", "2701", "2E123400", "2F123403", "3101FF00",
            "14FFFFFF", "19020F", "3E00", "85020000", "3400", "3601", "37", "2C01", "2803", "0A", "08",
        ).forEach(::rejected)
    }

    @Test
    fun malformedOrDangerousShapesRejected() {
        rejected("")             // bare CR repeats the previous command
        rejected("01")           // no PID
        rejected("010C0D0506070809") // more than 6 PIDs
        rejected("0300")         // 03 takes no data
        rejected("22F1")         // DID needs 2 bytes
        rejected("22F19000")     // only one DID
        rejected("010")          // odd length
        rejected("01 0C\r22")    // control characters
        rejected("0G00")         // not hex
    }

    @Test
    fun adapterCommandsOutsideListRejected() {
        listOf(
            "ATSH123", "ATSH7E8", "ATSH000", "ATSH18DA10F1", "ATCAF0", "ATMA", "ATCM7FF", "ATCF7E8",
            "ATBD", "ATPP2CSV81", "ATWS", "ATSPA6", "ATSP", "ATSP10", "ATTP3", "ATBRD23", "ATFE", "ATCRA7E8", "ATST", "ATSTXYZ",
        ).forEach(::rejected)
        allowed("ATST32")
        allowed("ATSTFF")
    }

    @Test
    fun protocolSelectionAllowed() {
        // Adapter-only (user-approved 2026-12-10): automatic search, every OBD2 protocol, headers off.
        ('0'..'9').forEach { allowed("ATSP$it") }
        allowed("ATH0")
        allowed("atsp 7")
    }

    @Test
    fun onlyAdaptiveTimingOffAllowed() {
        // ATAT0 (adaptive timing off) is adapter-only and user-approved; the other modes stay blocked.
        allowed("ATAT0")
        listOf("ATAT1", "ATAT2", "ATAT", "ATAT00").forEach(::rejected)
    }

    @Test
    fun service21OnlyTheEngineBlock() {
        allowed("2100")
        allowed("21 00")
        // every other local ID, wrong lengths and the real dangers stay blocked
        listOf("2101", "2104", "2105", "2108", "21FF", "21", "210000", "2100FF").forEach(::rejected)
        listOf("1003", "2E123400", "2F123403", "3101FF00", "04", "2701").forEach(::rejected)
        listOf("ATSH262", "ATSH18DB33F1").forEach(::rejected) // the INI files' non-diagnostic IDs
        // the Decode tool's pseudo header for the engine block must never become a CAN ID
        rejected("ATSH" + com.dashwise.obd.EngineBlock.HEADER)
    }

    @Test
    fun oilTemperatureFromAMultiFrameEngineBlock() {
        // 61 00 + 208 data bytes, byte 8 = 0x85 (93 °C), as on the drive; ISO-TP first + consecutive frames
        val data = IntArray(208) { 0xFF }.also { it[8] = 0x85; it[42] = 0x7E }
        val payload = intArrayOf(0x61, 0x00) + data
        fun h(v: Int) = String.format("%02X", v)
        val lines = mutableListOf("7E8" + h(0x10) + h(payload.size) + payload.take(6).joinToString("") { h(it) })
        var i = 6; var seq = 1
        while (i < payload.size) {
            val c = payload.drop(i).take(7)
            lines += "7E8" + h(0x20 or (seq and 0x0F)) + c.joinToString("") { h(it) } + "00".repeat(7 - c.size)
            i += 7; seq++
        }
        val reply = com.dashwise.elm.ElmParser.parse("2100", lines.joinToString("\r") + "\r\r>")
        val block = reply.positive(0x21, intArrayOf(0x00), "7E8")!!
        assertEquals(208, block.size)
        val oil = com.dashwise.obd.Signals.OIL
        assertEquals(93.0, oil.local!!.fn(block[oil.local!!.index]), 0.0)
        assertEquals(86, block[42] - 40) // coolant byte, same encoding
    }

    @Test
    fun requireAllowedThrows() {
        assertEquals("010C", CommandGuard.requireAllowed("010c"))
        try {
            CommandGuard.requireAllowed("2E000100")
            fail("expected exception")
        } catch (e: ForbiddenCommandException) {
            assertTrue(e.message!!.contains("2E"))
        }
    }
}
