package com.dashwise

import com.dashwise.compat.CompatReport
import com.dashwise.obd.Signals
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatReportTest {

    private fun pidsOf(vararg masks: Pair<Int, String>): Set<Int> {
        val out = mutableSetOf<Int>()
        for ((base, hex) in masks) {
            val bytes = hex.chunked(2).map { it.toInt(16) }
            for (i in 0 until 32) if ((bytes[i / 8] shr (7 - i % 8)) and 1 == 1) out.add(base + i + 1)
        }
        return out
    }

    private val swift = CompatReport(
        createdAt = 1_765_000_000_000L,
        carKey = "secret-car-key",
        elmVersion = "ELM327 v2.3",
        protocol = "A6",
        ecus = listOf("7E8", "7E9"),
        bitmasks = mapOf("0100" to "BE3FB813", "0120" to "A005B001", "0140" to "FED08400") + CompatReport.RANGES.drop(3).associateWith { null },
        pids = pidsOf(0x00 to "BE3FB813", 0x20 to "A005B001", 0x40 to "FED08400"),
        wmi = "TSM",
        modelYear = 2020,
        engineBlock = true,
    )

    @Test
    fun protocolNames() {
        assertEquals("ISO 15765-4 CAN (11 bit, 500 kbaud)", CompatReport.protocolName("A6"))
        assertEquals("ISO 15765-4 CAN (11 bit, 500 kbaud)", CompatReport.protocolName("6"))
        assertEquals("ISO 9141-2", CompatReport.protocolName("a3"))
        assertEquals("—", CompatReport.protocolName(null))
        assertEquals("XYZ", CompatReport.protocolName("XYZ"))
    }

    @Test
    fun brandAndCounts() {
        assertEquals("Suzuki", swift.brand)
        assertTrue(swift.isSuzuki)
        assertEquals("Other", swift.copy(wmi = "ZZZ").brand)
        assertNull(swift.copy(wmi = null).brand)
        assertEquals(CompatReport.liveValues().size, swift.totalCount)
        assertTrue(swift.supportedCount in 1 until swift.totalCount)
        // rpm (0C) and speed (0D) are in the first bitmap
        val rpm = swift.values.first { it.first.id == "rpm" }
        assertTrue(rpm.second)
        val boost = CompatReport.liveValues().first { it.id == Signals.BOOST.id }
        assertEquals("0B+33", CompatReport.pidOf(boost))
        assertEquals(0x0B in swift.pids && 0x33 in swift.pids, CompatReport.supports(boost, swift.pids))
        assertEquals("${swift.supportedCount} of ${swift.totalCount} live values supported", swift.summary())
    }

    @Test
    fun uploadJsonHasNoCarKeyAndNoVin() {
        val j = swift.toJson()
        val s = j.toString()
        assertFalse(s.contains("secret-car-key"))
        assertFalse(j.has("car_key"))
        assertFalse(j.has("vin"))
        assertEquals("TSM", j.getString("manufacturer_code"))
        assertEquals(2020, j.getInt("model_year"))
        assertEquals("BE3FB813", j.getJSONObject("bitmasks").getString("0100"))
        assertTrue(j.getJSONObject("bitmasks").isNull("01C0"))
        assertEquals(swift.totalCount, j.getJSONArray("values").length())
        // everything the server accepts: two-digit hex PIDs, ids in [a-z0-9_]
        val pids = j.getJSONArray("pids")
        for (i in 0 until pids.length()) assertTrue(pids.getString(i).matches(Regex("[0-9A-F]{2}")))
        val values = j.getJSONArray("values")
        for (i in 0 until values.length()) {
            val v = values.getJSONObject(i)
            assertTrue(v.getString("id"), v.getString("id").matches(Regex("[a-z0-9_]{1,40}")))
            assertTrue(v.getString("pid"), v.getString("pid").matches(Regex("[0-9A-F+/]{2,12}")))
        }
        // A sample upload body for the server test (tools: curl it to a local PHP server).
        val body = JSONObject().put("report", j).put("app_version", "test").put("android", "test").put("adapter", "test")
            .put("tester_id", "t-0123456789abcdef").put("nickname", "unit test")
        File("build").mkdirs()
        File("build/compat_sample.json").writeText(body.toString())
    }

    @Test
    fun storageRoundTrip() {
        val back = CompatReport.fromStorage(swift.toStorageJson())
        assertEquals(swift, back)
        assertEquals(swift.copy(wmi = null, modelYear = null, engineBlock = null, protocol = null),
            CompatReport.fromStorage(swift.copy(wmi = null, modelYear = null, engineBlock = null, protocol = null).toStorageJson()))
        assertNull(CompatReport.fromStorage(JSONObject().put("no", "key")))
    }

    @Test
    fun readableText() {
        val t = swift.toText()
        assertTrue(t.contains("Suzuki 2020 (TSM)"))
        assertTrue(t.contains("7E8, 7E9"))
        assertTrue(t.contains("✓ "))
        assertFalse(t.contains("secret-car-key"))
    }
}
