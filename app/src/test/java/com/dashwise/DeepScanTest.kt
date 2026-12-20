package com.dashwise

import com.dashwise.deepscan.DeepScanPlan
import com.dashwise.deepscan.DeepScanPlan.Phase
import com.dashwise.deepscan.DeepScanState
import com.dashwise.deepscan.FoundDid
import com.dashwise.safety.CommandGuard
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class DeepScanTest {

    @Test
    fun onlyEngineAndGearboxStyleIds() {
        assertEquals(listOf("7E0", "7E1"), DeepScanPlan.targets(listOf("7E9", "7E8")))
        assertEquals(listOf("7E0", "7E1", "7E2"), DeepScanPlan.targets(listOf("7EA", "7E8", "7E9", "7E8")))
        // airbag/ABS/body-style IDs and 29-bit IDs are never scanned
        assertEquals(emptyList<String>(), DeepScanPlan.targets(listOf("760", "7B8", "18DAF110", "7E0", "7DF")))
    }

    @Test
    fun plansCoverEverythingExceptSkippedOnce() {
        val a = (0 until DeepScanPlan.size(Phase.A)).map { DeepScanPlan.didAt(Phase.A, it) }
        val b = (0 until DeepScanPlan.size(Phase.B)).map { DeepScanPlan.didAt(Phase.B, it) }
        assertTrue(a.size in 4_000..6_000)
        assertEquals(0x10000 - DeepScanPlan.SKIP.size, a.size + b.size)
        assertTrue((a + b).toSet().size == a.size + b.size) // no DID twice
        for (skip in DeepScanPlan.SKIP) assertFalse(skip in a || skip in b)
        assertFalse(0xF190 in a) // the VIN DID
    }

    @Test
    fun everyRequestPassesTheGuard() {
        for (did in listOf(0x0000, 0x1005, 0xF40D, 0xFFFF)) {
            val cmd = "22" + String.format("%04X", did)
            assertTrue(cmd, CommandGuard.check(cmd) is CommandGuard.Verdict.Allowed)
        }
        // what a deep scan must never be able to send
        for (bad in listOf("2E1005FF", "2F100503", "3101FF00", "1003", "1101", "2701", "04", "2210")) {
            assertFalse(bad, CommandGuard.check(bad) is CommandGuard.Verdict.Allowed)
        }
    }

    @Test
    fun vinAndLongRepliesAreDropped() {
        val vin = "TSMAZC53SL0123456"
        fun bytes(s: String) = s.map { it.code }.toIntArray()
        assertFalse(DeepScanPlan.keep(bytes(vin), vin))
        assertFalse(DeepScanPlan.keep(bytes("xx" + vin.takeLast(8)), vin)) // the real VIN's serial part
        assertFalse(DeepScanPlan.keep(bytes("WVWZZZ1KZAW000001"), null)) // anything that looks like a VIN
        assertFalse(DeepScanPlan.keep(IntArray(DeepScanPlan.MAX_BYTES + 1), null))
        assertTrue(com.dashwise.elm.VinReply.asks("22F190") && com.dashwise.elm.VinReply.asks("0902"))
        assertFalse(com.dashwise.elm.VinReply.asks("221005") || com.dashwise.elm.VinReply.asks("010C"))
        assertTrue(com.dashwise.elm.VinReply.holdsVin("7E8101462123454534D\r7E821415A433533534C\r7E82230313233343536\r\r"))
        assertTrue(DeepScanPlan.keep(intArrayOf(0x7B), vin))
        assertTrue(DeepScanPlan.keep(bytes("SW 1.02.03"), vin))
    }

    @Test
    fun stateSurvivesSaving() {
        val s = DeepScanState(
            scanId = DeepScanState.newId(), carKey = "k", brand = "Suzuki", wmi = "TSM", modelYear = 2020, protocol = "A6",
            ecus = listOf("7E8", "7E9"), targets = listOf("7E0", "7E1"), phase = Phase.A, targetIndex = 1, nextIndex = 42,
            found = listOf(FoundDid("7E0", 0x1005, "7B")), status = DeepScanState.Status.PAUSED, pauseReason = "moving",
            refused = listOf("7E1"), asked = 5_000, activeMs = 120_000, startedAt = 1, updatedAt = 2, uploadedFound = 1, nextChunk = 3,
            recording = DeepScanState.Recording("/x.csv", 10, 20, running = false, uploaded = true),
        )
        assertTrue(s.scanId.matches(Regex("ds-[0-9a-f]{12}")))
        assertEquals(s, DeepScanState.fromJson(JSONObject(s.toJson().toString())))
        assertEquals(DeepScanPlan.size(Phase.A) - 42, s.remaining)
        assertTrue(s.secondsLeft!! > 0)
        assertEquals(null, DeepScanState.fromJson(JSONObject().put("x", 1)))
    }
}
