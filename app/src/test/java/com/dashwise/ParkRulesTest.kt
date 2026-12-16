package com.dashwise

import com.dashwise.drive.ParkRules
import com.dashwise.drive.ParkRules.Engine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParkRulesTest {
    private val twoMin = 120_000L

    /** Ticks once a second from [from] to [to] (ms, inclusive); returns the time and reason of the first park. */
    private fun ParkRules.run(
        from: Long, to: Long, engine: (Long) -> Engine,
        linkReady: (Long) -> Boolean = { true }, linkLost: (Long) -> Boolean = { false },
        projecting: (Long) -> Boolean = { false }, delayMs: Long = twoMin,
    ): Pair<Long, String>? {
        var t = from
        while (t <= to) {
            tick(t, linkReady(t), linkLost(t), engine(t), projecting(t), delayMs)?.let { return t to it }
            t += 1_000
        }
        return null
    }

    @Test fun drivingNeverParks() {
        assertNull(ParkRules().run(0, 3_600_000, engine = { Engine.ALIVE }))
    }

    @Test fun ignitionOnEngineOffNeverParks() {
        // The ECU answers (rpm 0), so it is not silent.
        assertNull(ParkRules().run(0, 1_800_000, engine = { Engine.ALIVE }))
    }

    @Test fun engineOffParksAfterTheDelay() {
        val r = ParkRules().run(0, 600_000, engine = { if (it < 60_000) Engine.ALIVE else Engine.SILENT })
        assertNotNull(r)
        assertEquals(60_000 + twoMin, r!!.first)
        assertTrue(r.second.startsWith("engine off"))
    }

    @Test fun shortStopDoesNotPark() {
        // Engine off for 90 s (fuel stop), then running again.
        val r = ParkRules().run(0, 600_000, engine = { if (it in 60_000 until 150_000) Engine.SILENT else Engine.ALIVE })
        assertNull(r)
    }

    @Test fun unknownTicksDoNotResetTheTimer() {
        // Init retries flip between silent and "initializing" (unknown).
        val r = ParkRules().run(0, 600_000, engine = { if ((it / 1000) % 3 == 0L) Engine.SILENT else Engine.UNKNOWN })
        assertEquals(twoMin, r!!.first)
    }

    @Test fun offSettingNeverParks() {
        assertNull(ParkRules().run(0, 3_600_000, engine = { Engine.SILENT }, delayMs = 0))
    }

    @Test fun androidAutoOnScreenNeverParks() {
        assertNull(ParkRules().run(0, 1_800_000, engine = { Engine.SILENT }, projecting = { true }))
    }

    @Test fun androidAutoClosingParksAfter30s() {
        // Engine silent from 60 s, Android Auto closes at 70 s.
        val r = ParkRules().run(
            0, 600_000,
            engine = { if (it < 60_000) Engine.ALIVE else Engine.SILENT },
            projecting = { it < 70_000 },
        )
        assertEquals(70_000 + ParkRules.AA_GRACE_MS, r!!.first)
        assertTrue(r.second.startsWith("Android Auto"))
    }

    @Test fun androidAutoClosedLongBeforeUsesTheNormalDelay() {
        // Phone unplugged from the car at 10 s, kept driving, engine off at 600 s.
        val r = ParkRules().run(
            0, 1_200_000,
            engine = { if (it < 600_000) Engine.ALIVE else Engine.SILENT },
            projecting = { it < 10_000 },
        )
        assertEquals(600_000 + twoMin, r!!.first)
    }

    @Test fun walkingAwayParksAtOnce() {
        // Engine silent from 60 s; link lost at 100 s (out of range).
        val r = ParkRules().run(
            0, 600_000,
            engine = { if (it < 60_000) Engine.ALIVE else if (it < 100_000) Engine.SILENT else Engine.UNKNOWN },
            linkReady = { it < 100_000 }, linkLost = { it >= 100_000 },
        )
        assertEquals(100_000L, r!!.first)
        assertTrue(r.second.contains("lost"))
    }

    @Test fun linkDropWhileDrivingIsRetried() {
        val r = ParkRules().run(
            0, 600_000,
            engine = { if (it in 100_000 until 130_000) Engine.UNKNOWN else Engine.ALIVE },
            linkReady = { it !in 100_000 until 130_000 }, linkLost = { it in 100_000 until 130_000 },
        )
        assertNull(r)
    }

    @Test fun linkDropRightAfterTheEngineStopsIsRetriedFirst() {
        // Silent for only 5 s when the link drops: a BLE hiccup is possible, so no park yet.
        val r = ParkRules().run(
            0, 70_000,
            engine = { if (it < 60_000) Engine.ALIVE else if (it < 65_000) Engine.SILENT else Engine.UNKNOWN },
            linkReady = { it < 65_000 }, linkLost = { it >= 65_000 },
        )
        assertNull(r)
    }
}
