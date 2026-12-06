package com.dashwise

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyScrubberTest {

    @Test
    fun bluetoothAddressesBecomeStableAliases() {
        val a = PrivacyScrubber.scrubLine("LINK    Connecting(address=A4:C1:38:5E:91:07, step=Connecting)")
        val b = PrivacyScrubber.scrubLine("LINK    Ready(address=a4:c1:38:5e:91:07, name=IOS-Vlink, mtu=247)")
        assertFalse(a.contains("A4:C1"))
        val alias = Regex("BT-[0-9a-f]{6}").find(a)!!.value
        assertTrue("same adapter keeps the same alias", b.contains(alias))
    }

    @Test
    fun neighboursDeviceNamesAreRemoved() {
        val line = "2026-11-28 00:09:49.434 BLESCAN 57 devices, 46 unnamed; named: [TV] Samsung Q70 Series (55) (-77 dBm), Television Fam Example (-95 dBm)"
        val out = PrivacyScrubber.scrubLine(line)
        assertFalse(out.contains("Example"))
        assertFalse(out.contains("Samsung"))
        assertTrue(out.endsWith("BLESCAN 57 devices, 46 unnamed; names removed"))
    }

    @Test
    fun phoneModelIsRemovedFromStartLine() {
        val out = PrivacyScrubber.scrubLine("2026-11-27 21:20:42.431 APP     === app start · DashWise 1.0 · Android 17 (API 37) · Google Pixel 11 Pro XL ===")
        assertFalse(out.contains("Pixel"))
        assertTrue(out.contains("Android 17 (API 37)"))
    }

    @Test
    fun vinIsMaskedButObdFramesStay() {
        val ready = PrivacyScrubber.scrubLine("SESSION Ready(adapter=ELM327 v2.3, vin=TSMEZC11S00123456)")
        assertFalse(ready.contains("TSMEZC11S00123456"))
        assertTrue(ready.contains("vin=VIN-"))
        // A raw reply frame is also 17 characters and must stay readable.
        val frame = "ELM     < 7E8064100BE3FB813"
        assertEquals(frame, PrivacyScrubber.scrubLine(frame))
    }
}
