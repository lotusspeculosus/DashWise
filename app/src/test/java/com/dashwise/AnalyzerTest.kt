package com.dashwise

import com.dashwise.decode.Analyzer
import com.dashwise.decode.Category
import com.dashwise.decode.RawSample
import com.dashwise.decode.RecordingData
import com.dashwise.decode.Sample
import com.dashwise.scan.DidKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.sin

/** Synthetic 15-minute warm-up: checks the analyzer classifies obvious cases. */
class AnalyzerTest {

    private val t0 = 1_700_000_000_000L
    private val seconds = 0 until 900 step 2

    private fun coolantAt(s: Int) = 20.0 + 70.0 * (1 - exp(-s / 240.0))
    private fun oilAt(s: Int) = 20.0 + 70.0 * (1 - exp(-s / 480.0))     // warms slower
    private fun rpmAt(s: Int) = 800.0 + 1500.0 * (0.5 + 0.5 * sin(s / 20.0)) + (if (s > 400) 1200.0 else 0.0)

    private fun refs(): Map<String, List<Sample>> = mapOf(
        "coolant" to seconds.map { Sample(t0 + it * 1000L, coolantAt(it)) },
        "rpm" to seconds.map { Sample(t0 + it * 1000L + 300, rpmAt(it)) },
    )

    @Test
    fun oilTemperatureLikeDid() {
        val samples = seconds.map { s -> RawSample(t0 + s * 1000L + 500, intArrayOf(0x12, (oilAt(s) + 40).toInt(), 0x00)) }
        val sug = Analyzer.analyzeDid(DidKey("7E0", 0x1100), samples, refs())
        assertEquals(Category.TEMPERATURE, sug.category)
        assertEquals("B-40", sug.formula)
        assertTrue(sug.title, sug.title.contains("oil", ignoreCase = true))
        assertTrue(sug.confidence > 0.6)
    }

    @Test
    fun rpmCopyDid() {
        val samples = seconds.map { s ->
            val raw = (rpmAt(s) * 4).toInt()
            RawSample(t0 + s * 1000L + 600, intArrayOf(raw shr 8, raw and 0xFF))
        }
        val sug = Analyzer.analyzeDid(DidKey("7E0", 0x1200), samples, refs())
        assertEquals(Category.RPM, sug.category)
        assertEquals("(A*256+B)/4", sug.formula)
    }

    @Test
    fun constantAndSwitchDids() {
        val constant = seconds.map { s -> RawSample(t0 + s * 1000L, intArrayOf(0x33, 0x34, 0x35, 0x36)) }
        assertEquals(Category.CONSTANT, Analyzer.analyzeDid(DidKey("7E0", 1), constant, refs()).category)

        val switch = seconds.map { s -> RawSample(t0 + s * 1000L, intArrayOf(if ((s / 60) % 2 == 0) 0 else 1)) }
        assertEquals(Category.SWITCH, Analyzer.analyzeDid(DidKey("7E0", 2), switch, refs()).category)
    }

    /** The 21 00 engine block: recorded as one line, split per changing byte, oil temp found at byte 8. */
    @Test
    fun engineBlockIsSplitPerByteAndOilIsFound() {
        val block = com.dashwise.obd.EngineBlock
        fun hex(b: IntArray) = b.joinToString("") { String.format("%02X", it) }
        val lines = mutableListOf(RecordingData.HEADER_COMMENT, RecordingData.COLUMNS)
        for (s in seconds) {
            val t = t0 + s * 1000L
            lines += "$t,${s * 1000},pid,coolant,${coolantAt(s)}"
            lines += "${t + 300},${s * 1000 + 300},pid,rpm,${rpmAt(s)}"
            val data = IntArray(208) { 0xFF }
            data[8] = (oilAt(s) + 40).toInt()          // oil temperature
            data[42] = (coolantAt(s) + 40).toInt()     // coolant copy
            data[100] = if ((s / 60) % 2 == 0) 0 else 1 // a switch
            lines += "${t + 500},${s * 1000 + 500},did,${block.HEADER}:2100,${hex(data)}"
        }
        val d = RecordingData.parse(lines)
        // only the 3 bytes that change become pseudo DIDs, each 2 bytes long (A = byte, B = next)
        assertEquals(setOf(8, 42, 100), d.dids.keys.map { it.did }.toSet())
        assertTrue(d.dids.keys.all { it.header == block.HEADER })
        assertEquals(2, d.dids[DidKey(block.HEADER, 8)]!!.first().bytes.size)

        val oil = Analyzer.analyze(d).first { it.key.did == 8 }
        assertEquals(Category.TEMPERATURE, oil.category)
        assertEquals("A-40", oil.formula)
        // it lags coolant, so the analyzer recognises it as oil temperature by itself
        assertTrue(oil.suggestedName, oil.suggestedName.contains("oil", ignoreCase = true))
        assertEquals("21 00 · byte 8", block.title(block.HEADER, 8))
        assertEquals("Engine data block 21 00", block.title(block.HEADER, 0x2100))
    }

    @Test
    fun recordingRoundTrip() {
        val lines = listOf(
            RecordingData.HEADER_COMMENT,
            RecordingData.COLUMNS,
            "1000,0,pid,coolant,20.5",
            "1100,100,did,7E0:1234,1A2B",
            "1200,200,did,7E0:1234,1A2C",
            "garbage line",
        )
        val d = RecordingData.parse(lines)
        assertEquals(1, d.pids["coolant"]!!.size)
        assertEquals(2, d.dids[DidKey("7E0", 0x1234)]!!.size)
        assertEquals(200L, d.durationMs)
    }
}
