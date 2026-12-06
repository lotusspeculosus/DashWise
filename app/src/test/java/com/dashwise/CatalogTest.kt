package com.dashwise

import com.dashwise.elm.ElmParser
import com.dashwise.obd.LiveEngine
import com.dashwise.obd.PidCatalog
import com.dashwise.obd.Signals
import com.dashwise.obd.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class CatalogTest {

    /** The real 0100 / 0120 / 0140 answers from a real car (2020 Suzuki K14C) (debug log 2026-11-28). */
    private val realCarSupported: Set<Int> by lazy {
        val r0 = ElmParser.parse("0100", "7E8064100BE3FB813\r").positive(0x01, intArrayOf(0x00), "7E8")!!
        val r1 = ElmParser.parse("0120", "7E8064120A005A001\r").positive(0x01, intArrayOf(0x20), "7E8")!!
        val r2 = ElmParser.parse("0140", "7E80641406AD00000\r").positive(0x01, intArrayOf(0x40), "7E8")!!
        LiveEngine.bitmapPids(0x00, r0) + LiveEngine.bitmapPids(0x20, r1) + LiveEngine.bitmapPids(0x40, r2)
    }

    @Test
    fun realBitmapsMatchTheLog() {
        val expected = listOf(
            0x01, 0x03, 0x04, 0x05, 0x06, 0x07, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10, 0x11, 0x13, 0x14, 0x15, 0x1C,
            0x1F, 0x20, 0x21, 0x23, 0x2E, 0x30, 0x31, 0x33, 0x40, 0x42, 0x43, 0x45, 0x47, 0x49, 0x4A, 0x4C,
        ).toSet()
        assertEquals(expected, realCarSupported)
        // Oil temperature (5C), fuel level (2F), ambient (46) and odometer (A6) are not offered.
        listOf(0x5C, 0x2F, 0x46, 0xA6).forEach { assertFalse(it in realCarSupported) }
    }

    @Test
    fun noDuplicateIdsAndCuratedPidsNotRepeated() {
        val ids = Signals.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        // RPM (0C) has a curated signal, so the catalog doesn't add "pid_0c".
        assertFalse("pid_0c" in ids)
        assertTrue(Signals.OIL_PID_ID in ids)
        assertTrue("pid_04" in ids)
    }

    @Test
    fun formulas() {
        fun eval(pid: Int, vararg bytes: Int) = PidCatalog.entry(pid)!!.fn(bytes)
        assertEquals(90.0, eval(0x5C, 130), 1e-9)               // oil temp A-40
        assertEquals(100.0, eval(0x04, 255), 1e-9)               // load
        assertEquals(12.5, eval(0x42, 0x30, 0xD4), 1e-9)         // module voltage 12500 mV
        assertEquals(1.0, eval(0x44, 0x80, 0x00), 1e-9)          // commanded lambda
        assertEquals(12345.6, eval(0xA6, 0x00, 0x01, 0xE2, 0x40), 1e-9) // odometer 123456 / 10
        assertEquals(-1.0, eval(0x32, 0xFF, 0xFC), 1e-9)         // signed evap pressure
        // From the log: 0142 not polled there, but 0105 = 2F → 7 °C, 010F = 2B → 3 °C.
        assertEquals(7.0, Signals.COOLANT.candidates[0].fn(intArrayOf(0x2F)), 1e-9)
    }

    @Test
    fun units() {
        assertEquals(212.0, Units.toDisplay(100.0, "°C", true), 1e-9)
        assertEquals(100.0, Units.fromDisplay(212.0, "°C", true), 1e-9)
        assertEquals(14.5038, Units.toDisplay(1.0, "bar", true), 1e-4)
        assertEquals("mph", Units.label("km/h", true))
        assertEquals("km/h", Units.label("km/h", false))
        assertEquals("%", Units.label("%", true)) // nothing to convert
        assertFalse(Units.convertible("%"))
    }

    @Test
    fun ownLimits() {
        val s = GaugeSettings(warnAbove = 100.0, alarmAbove = 110.0, warnBelow = 60.0)
        assertEquals(0f, s.severity(85.0), 1e-6f)
        assertEquals(0.5f, s.severity(100.0), 1e-6f)
        assertTrue(s.severity(105.0) in 0.5f..0.95f)
        assertEquals(1f, s.severity(112.0), 1e-6f)
        assertEquals(0.6f, s.severity(50.0), 1e-6f) // below warn, no alarm-below set
        assertFalse(GaugeSettings().hasLimits)

        val back = GaugeSettings.fromJson(s.copy(imperial = true, decimals = 2).toJson())
        assertEquals(s.copy(imperial = true, decimals = 2), back)
        assertNull(back.min)
        assertNotNull(back.warnBelow)
    }
}
