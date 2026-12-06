package com.dashwise

import com.dashwise.elm.BusMode
import com.dashwise.elm.ElmParser
import com.dashwise.elm.ObdSession
import com.dashwise.elm.ReplyStatus
import com.dashwise.obd.LiveEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ElmParserTest {

    @Test
    fun singleFrameWithHeaders() {
        val r = ElmParser.parse("010C", "7E804410C1AF8\r\r")
        assertEquals(ReplyStatus.OK, r.status)
        assertArrayEquals(intArrayOf(0x1A, 0xF8), r.positive(0x01, intArrayOf(0x0C), "7E8"))
    }

    @Test
    fun paddedFramesAndSpacesAreHandled() {
        val r = ElmParser.parse("010D", "7E8 03 41 0D 32 AA AA AA AA\r")
        assertArrayEquals(intArrayOf(0x32), r.positive(0x01, intArrayOf(0x0D)))
    }

    @Test
    fun multiFrameVin() {
        // First frame: 10 14 = 20 bytes total (49 02 01 + 17 VIN chars), then two consecutive frames.
        val raw = "7E81014490201575A30\r7E8214D5A3333533031\r7E82232333435363738\r\r"
        val r = ElmParser.parse("0902", raw)
        val data = r.positive(0x09, intArrayOf(0x02), "7E8")!!
        assertEquals(1, data[0]) // number of items
        val vin = data.drop(1).map { it.toChar() }.joinToString("")
        assertEquals("WZ0MZ33S012345678", vin)

        // An incomplete multi-frame reply must not produce a payload.
        val partial = ElmParser.parse("0902", "7E81014490201575A30\r7E8214D5A3333533031\r")
        assertNull(partial.positive(0x09, intArrayOf(0x02)))
    }

    @Test
    fun negativeResponseAndNoData() {
        val neg = ElmParser.parse("221234", "7E8037F2231\r")
        assertEquals(0x31, neg.negative(0x22, "7E8"))
        assertNull(neg.positive(0x22, intArrayOf(0x12, 0x34)))

        val none = ElmParser.parse("221234", "NO DATA\r")
        assertEquals(ReplyStatus.NO_DATA, none.status)

        val err = ElmParser.parse("0100", "SEARCHING...\rUNABLE TO CONNECT\r")
        assertEquals(ReplyStatus.ERROR, err.status)
    }

    @Test
    fun mode22PositiveMustMatchDid() {
        val r = ElmParser.parse("221234", "7E80562123401A0\r")
        assertArrayEquals(intArrayOf(0x01, 0xA0), r.positive(0x22, intArrayOf(0x12, 0x34), "7E8"))
        assertNull(r.positive(0x22, intArrayOf(0x12, 0x35), "7E8"))
        assertNull(r.positive(0x22, intArrayOf(0x12, 0x34), "7E9"))
    }

    @Test
    fun ecuRefusesDirectOBDButAnswersBroadcast() {
        // Real reply from a real car to "0100" sent to 7E0: serviceNotSupported.
        val direct = ElmParser.parse("0100", "7E8037F0111\r")
        assertNull(direct.positiveHeader(0x01, intArrayOf(0x00)))
        assertEquals(0x11, direct.negative(0x01, "7E8"))

        // Broadcast (7DF): engine (7E8) and another ECU (7E9) answer; the engine is preferred.
        val broadcast = ElmParser.parse("0100", "7E906410088000000\r7E8064100BE3EB811\r")
        assertEquals("7E8", broadcast.positiveHeader(0x01, intArrayOf(0x00), prefer = "7E8"))
        assertArrayEquals(intArrayOf(0xBE, 0x3E, 0xB8, 0x11), broadcast.positive(0x01, intArrayOf(0x00), "7E8"))
        // Without the engine among them, any answering ECU is taken.
        val other = ElmParser.parse("0100", "7E906410088000000\r")
        assertEquals("7E9", other.positiveHeader(0x01, intArrayOf(0x00), prefer = "7E8"))
    }

    @Test
    fun can29BitReplies() {
        // 29-bit CAN, headers on: 8-digit IDs; engine answers as 18DAF110
        val r = ElmParser.parse("0100", "18DAF110064100BE3EB811\r18DAF11806410088000000\r", BusMode.CAN29)
        assertEquals("18DAF110", r.positiveHeader(0x01, intArrayOf(0x00), prefer = "18DAF110"))
        assertArrayEquals(intArrayOf(0xBE, 0x3E, 0xB8, 0x11), r.positive(0x01, intArrayOf(0x00), "18DAF110"))
        // the same line is NOT a valid 11-bit frame set (wrong length parity), so modes don't mix up
        assertEquals(ReplyStatus.NO_DATA, ElmParser.parse("0100", "18DAF110064100BE3EB811\r", BusMode.CAN11).status)
    }

    @Test
    fun legacyKLineReplies() {
        // K-line / J1850, headers off: every line is a whole reply; "BUS INIT" chatter is ignored
        val r = ElmParser.parse("0100", "BUS INIT: ...OK\r4100BE3EB811\r", BusMode.LEGACY)
        assertEquals(ReplyStatus.OK, r.status)
        assertArrayEquals(intArrayOf(0xBE, 0x3E, 0xB8, 0x11), r.positive(0x01, intArrayOf(0x00)))
        // mode 03 on K-line: no count byte, 3 codes per line, several lines
        val d = ElmParser.parse("03", "430171030200000\r".replace("0171030200000", "017103020000"), BusMode.LEGACY)
        assertArrayEquals(intArrayOf(0x01, 0x71, 0x03, 0x02, 0x00, 0x00), d.positive(0x03))
    }

    @Test
    fun helpers() {
        assertEquals("7E8", ObdSession.responseHeaderFor("7E0"))
        assertEquals("7E9", ObdSession.responseHeaderFor("7E1"))
        assertNull(ObdSession.responseHeaderFor("7DF"))
        assertNull(ObdSession.responseHeaderFor(ObdSession.DEFAULT_HEADER))
        assertEquals("P0301", ObdSession.decodeDtc(0x03, 0x01))
        assertEquals("U0100", ObdSession.decodeDtc(0xC1, 0x00))
        assertEquals(12.6, LiveEngine.parseVolts("12.6V")!!, 1e-9)
    }
}
