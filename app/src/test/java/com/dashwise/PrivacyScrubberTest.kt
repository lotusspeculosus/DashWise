package com.dashwise

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivacyScrubberTest {

    @Test
    fun bluetoothAddressesBecomeStableAliases() {
        val a = PrivacyScrubber.scrubLine("LINK    Connecting(address=02:1A:2B:3C:4D:5E, step=Connecting)")
        val b = PrivacyScrubber.scrubLine("LINK    Ready(address=02:1a:2b:3c:4d:5e, name=IOS-Vlink, mtu=247)")
        assertFalse(a.contains("02:1A"))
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
    fun adapterAndCarNamesAreRemoved() {
        val link = PrivacyScrubber.scrubLine("LINK    Ready(address=02:1A:2B:3C:4D:5E, name=Jan's (old) adapter, mtu=247)")
        assertFalse(link.contains("Jan"))
        assertTrue(link.endsWith("name=removed, mtu=247)"))
        assertFalse(PrivacyScrubber.scrubLine("BLE     Using classic Bluetooth (SPP) to Jan's OBD").contains("Jan"))
        assertFalse(PrivacyScrubber.scrubLine("GARAGE  recognised car Jan's Swift by VIN").contains("Jan"))
    }

    @Test
    fun serverAndEmailAreRemoved() {
        val out = PrivacyScrubber.scrubLine("CLOUD   server config: No connection to the server: Unable to resolve host \"api.example.com\": No address associated with hostname")
        assertFalse(out.contains("example"))
        assertFalse(PrivacyScrubber.scrubLine("CLOUD   Failed to connect to api.example.com/192.0.2.7:443").contains("192.0.2.7"))
        assertFalse(PrivacyScrubber.scrubLine("CLOUD   failed for jan@example.com").contains("jan@"))
        for (e in listOf(java.net.UnknownHostException("Unable to resolve host \"api.example.com\""), java.net.ConnectException("Failed to connect to api.example.com/192.0.2.7"), java.io.IOException("api.example.com")))
            assertFalse(com.dashwise.cloud.reason(e).contains("example"))
    }

    @Test
    fun repliesThatHoldTheVinAreRemoved() {
        for (cmd in listOf("0902", "22F190", "22F18C")) {
            assertTrue(PrivacyScrubber.scrubLine("ELM     > $cmd < 7E81014490201545341 60ms").endsWith("> $cmd < (removed)"))
        }
        val normal = "ELM     > 22F40D < 7E80462F40D20 60ms"
        assertEquals(normal, PrivacyScrubber.scrubLine(normal))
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
