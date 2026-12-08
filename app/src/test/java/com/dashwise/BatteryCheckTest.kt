package com.dashwise

import com.dashwise.drive.BatteryCheck
import com.dashwise.drive.BatteryCheck.Sample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The false alarms seen on real drives (2026-12-08) must stay gone. */
class BatteryCheckTest {
    private val start = 1_000_000_000L

    @Test
    fun restBeforeTheIgnitionIsPreferredAndLabelled() {
        val samples = listOf(
            Sample(start - 300_000, 12.55, ignitionOn = false), // adapter awake, ECU silent
            Sample(start - 290_000, 12.57, ignitionOn = false),
            Sample(start - 60_000, 12.05, ignitionOn = true),   // ignition on: fuel pump, ECU
            Sample(start - 50_000, 12.10, ignitionOn = true),
            Sample(start - 2_000, 9.4, ignitionOn = true),      // cranking
        )
        val r = BatteryCheck.atStart(samples, start)
        assertEquals(12.56, r.restV!!, 0.001)
        assertFalse(r.restIgnitionOn)
        assertEquals(9.4, r.crankV!!, 0.001)
    }

    @Test
    fun withoutAnIgnitionOffReadingTheRestIsMarkedIgnitionOn() {
        val samples = listOf(
            Sample(start - 60_000, 12.0, ignitionOn = true),
            Sample(start - 59_000, 12.0, ignitionOn = true),
            Sample(start - 1_000, 10.1, ignitionOn = true),
        )
        val r = BatteryCheck.atStart(samples, start)
        assertEquals(12.0, r.restV!!, 0.001)
        assertTrue(r.restIgnitionOn)
        // 12.0 with the ignition on is normal, not "battery low"
        assertFalse(BatteryCheck.restLow(r.restV!!, r.restIgnitionOn))
        assertFalse(BatteryCheck.restWeak(r.restV!!, r.restIgnitionOn))
        // the same value as a true rest is weak
        assertTrue(BatteryCheck.restWeak(12.0, ignitionOn = false))
    }

    @Test
    fun theIgnitionComingOnIsNotTakenForCranking() {
        // only ignition-off rest + ignition-on readings in the last 15 s, no real crank dip caught
        val samples = listOf(
            Sample(start - 200_000, 12.6, ignitionOn = false),
            Sample(start - 5_000, 12.1, ignitionOn = true),
        )
        assertNull(BatteryCheck.atStart(samples, start).crankV)
    }

    @Test
    fun readingsAfterTheEngineStoppedDoNotCount() {
        val since = start
        val later = start + 600_000
        assertFalse(BatteryCheck.countsAsCharging(rpm = null, now = later, runningSince = since))  // RPM empty
        assertFalse(BatteryCheck.countsAsCharging(rpm = 0.0, now = later, runningSince = since))
        assertTrue(BatteryCheck.countsAsCharging(rpm = 850.0, now = later, runningSince = since))
    }

    @Test
    fun theFirstSecondsAfterStartingDoNotCount() {
        assertFalse(BatteryCheck.countsAsCharging(850.0, start + 15_000, start))
        assertTrue(BatteryCheck.countsAsCharging(850.0, start + BatteryCheck.CHARGE_SETTLE_MS, start))
    }

    @Test
    fun chargingIsJudgedOnTheEcuVoltageWithAdapterFallback() {
        // the drive: ECU 13.9–14.0 V, adapter 13.1–13.2 V → no alarm either way
        assertTrue(BatteryCheck.chargingOk(13.95, fromEcu = true))
        assertTrue(BatteryCheck.chargingOk(13.15, fromEcu = false))
        assertTrue(BatteryCheck.readingOk(13.1, fromEcu = false))
        // a real charging fault still shows
        assertFalse(BatteryCheck.chargingOk(12.6, fromEcu = true))
        assertFalse(BatteryCheck.chargingOk(12.2, fromEcu = false))
        assertFalse(BatteryCheck.chargingOk(15.6, fromEcu = true))
    }
}
