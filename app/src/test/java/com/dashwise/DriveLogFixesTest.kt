package com.dashwise

import com.dashwise.drive.WarmUp
import com.dashwise.drive.WarmUpTimer
import com.dashwise.obd.PollPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the drives of 19 and 20 December 2026 showed must stay fixed. */
class DriveLogFixesTest {

    // ---- warm-up time ----

    private val t0 = 1_000_000L
    private fun oil(c: Double) = WarmUp(
        when { c < 50 -> WarmUp.Level.COLD; c < 70 -> WarmUp.Level.WARMING; else -> WarmUp.Level.WARM }, c, "oil",
    )
    private fun coolant(c: Double) = WarmUp(
        when { c < 60 -> WarmUp.Level.COLD; c < 75 -> WarmUp.Level.WARMING; else -> WarmUp.Level.WARM }, c, "coolant",
    )

    @Test
    fun warmUpCountsWhenTheTemperatureArrivesAfterTheTripStarted() {
        val t = WarmUpTimer(t0)
        t.update(t0, WarmUp())                       // connected with the engine running: nothing read yet
        t.update(t0 + 2_000, coolant(10.0))          // coolant first …
        t.update(t0 + 3_000, oil(9.0))
        t.update(t0 + 400_000, coolant(85.0))        // … and warm long before the oil
        assertNull(t.seconds)
        t.update(t0 + 534_000, oil(70.0))
        t.update(t0 + 900_000, oil(95.0))
        assertEquals(534L, t.seconds)
    }

    @Test
    fun aWarmEngineHasNoWarmUpTime() {
        val t = WarmUpTimer(t0)
        t.update(t0 + 1_000, coolant(40.0))          // not trusted yet: the oil may still come
        t.update(t0 + 2_000, oil(90.0))
        t.update(t0 + 60_000, oil(65.0))
        t.update(t0 + 90_000, oil(90.0))
        assertNull(t.seconds)
    }

    @Test
    fun coolantIsUsedWhenThereIsNoOilTemperature() {
        val t = WarmUpTimer(t0)
        t.update(t0 + 1_000, coolant(12.0))
        t.update(t0 + 11_000, coolant(13.0))
        t.update(t0 + 300_000, coolant(75.0))
        assertEquals(300L, t.seconds)
    }

    // ---- reading order ----

    /** The cycle of LiveEngine.pollLoop with [loop] other values, each request taking [requestMs]. */
    private fun intervals(loop: Int, requestMs: Long, ms: Long = 60_000): Map<String, Double> {
        val plan = PollPlan()
        val count = HashMap<String, Int>()
        var now = 0L
        var cycleMs = 0L
        fun read(id: String) { now += requestMs; plan.read(id, now); count.merge(id, 1, Int::plus) }
        fun between() {
            if (plan.due("map", now, PollPlan.PRIORITY_MS)) read("map")
            read(plan.gaugeDue(listOf("rpm", "speed"), now, cycleMs) ?: return)
            if (plan.due("map", now, PollPlan.PRIORITY_MS)) read("map")
        }
        while (now < ms) {
            val started = now
            between()
            repeat(loop) { read("other$it"); between() }
            cycleMs = now - started
        }
        return count.mapValues { now / 1000.0 / it.value }
    }

    @Test
    fun rpmAndSpeedComeTwiceASecondAndBoostKeepsItsPace() {
        val s = intervals(loop = 5, requestMs = 60)
        assertTrue("boost every ${s["map"]} s", s["map"]!! < 0.22)
        assertTrue("rpm every ${s["rpm"]} s", s["rpm"]!! < 0.55)
        assertTrue("speed every ${s["speed"]} s", s["speed"]!! < 0.55)
        assertTrue("others every ${s["other0"]} s", s["other0"]!! < 1.3)
    }

    @Test
    fun onASlowAdapterTheOtherValuesStillGetTheirTurn() {
        val s = intervals(loop = 8, requestMs = 400)
        assertTrue("others every ${s["other7"]} s", s["other7"]!! < 10)
        assertTrue("rpm every ${s["rpm"]} s", s["rpm"]!! < s["other7"]!!)
    }

    @Test
    fun onlyValuesNobodySeesGoToTheBackground() {
        val wanted = mapOf(
            PollPlan.SCREEN to setOf("throttle", "timing", "rpm", "maf", "o2"),
            "dash" to setOf("o2"), "LOG" to setOf("maf"),
        )
        assertEquals(setOf("throttle", "timing"), PollPlan.background(wanted, setOf("rpm"), screenVisible = false))
        assertEquals(emptySet<String>(), PollPlan.background(wanted, setOf("rpm"), screenVisible = true))
    }

    // ---- debug log ----

    private fun ElmLines.text(time: Long, tag: String, msg: String) = add(time, tag, msg).map { "${it.time} ${it.tag} ${it.message}" }

    @Test
    fun aCommandAndItsAnswerShareOneLine() {
        val e = ElmLines()
        assertEquals(emptyList<String>(), e.text(100, "ELM", "> 010B"))
        assertEquals(listOf("100 ELM > 010B < 7E803410BD7 60ms"), e.text(160, "ELM", "< 7E803410BD7"))
        // something else in between: nothing lost, order kept
        assertEquals(emptyList<String>(), e.text(200, "ELM", "> 010C"))
        assertEquals(listOf("200 ELM > 010C", "210 AUTO tiles"), e.text(210, "AUTO", "tiles"))
        assertEquals(listOf("260 ELM < 7E804410C1B00"), e.text(260, "ELM", "< 7E804410C1B00"))
        // no answer at all
        e.text(300, "ELM", "> 010D")
        assertEquals(listOf("300 ELM > 010D"), e.text(400, "ELM", "> 010B"))
        assertEquals("> 010B", e.takeWaiting()?.message)
        assertNull(e.takeWaiting())
    }

    @Test
    fun theLogRollsOverIntoThreeOldFilesOldestFirst() {
        val dir = java.nio.file.Files.createTempDirectory("dash").toFile()
        try {
            val field = DebugLog::class.java.getDeclaredField("dir").apply { isAccessible = true }
            val before = field.get(DebugLog)
            field.set(DebugLog, dir)
            try {
                DebugLog.clear()
                val filler = "x".repeat(999_900)
                for (n in 1..22) DebugLog.log("TEST", "block$n $filler")
                val files = DebugLog.filesForSharing()
                assertEquals(listOf("debug_log.3.txt", "debug_log.2.txt", "debug_log.1.txt", "debug_log.txt"), files.map { it.name })
                val blocks = files.flatMap { f -> Regex("block(\\d+)").findAll(f.readText()).map { it.groupValues[1].toInt() } }
                assertEquals("no block lost or out of order", (blocks.first()..22).toList(), blocks)
                assertTrue("about 16 MB kept: ${DebugLog.sizeBytes()}", DebugLog.sizeBytes() in 12_000_000L..17_000_000L)
                DebugLog.clear()
            } finally {
                field.set(DebugLog, before)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
