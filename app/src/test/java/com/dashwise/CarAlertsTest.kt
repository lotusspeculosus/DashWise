package com.dashwise

import com.dashwise.auto.CarAlerts
import com.dashwise.drive.BatteryCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarAlertsTest {
    private val settle = BatteryCheck.CHARGE_SETTLE_MS

    @Test
    fun coolantFiresOnceAndReArmsOnlyAfterClearlyCooler() {
        val a = CarAlerts()
        assertNull(a.check(0, 2000.0, 108.0, null, null, true))
        assertEquals(CarAlerts.Kind.COOLANT_HOT, a.check(1, 2000.0, 111.0, null, null, true)!!.kind)
        assertNull("hovering above the limit", a.check(2, 2000.0, 112.0, null, null, true))
        assertNull("just below, not re-armed", a.check(3, 2000.0, 106.0, null, null, true))
        assertNull(a.check(4, 2000.0, 110.5, null, null, true))
        assertNull("clearly cooler: re-armed", a.check(5, 2000.0, 100.0, null, null, true))
        assertEquals(CarAlerts.Kind.COOLANT_HOT, a.check(6, 2000.0, 111.0, null, null, true)!!.kind)
    }

    @Test
    fun oilHot() {
        val a = CarAlerts()
        assertNull(a.check(0, 3000.0, 95.0, 130.0, null, true))
        assertEquals(CarAlerts.Kind.OIL_HOT, a.check(1, 3000.0, 95.0, 136.0, null, true)!!.kind)
    }

    @Test
    fun notChargingNeedsEngineRunningSettledAndAMinute() {
        val a = CarAlerts()
        // Engine off: never.
        assertNull(a.check(0, 0.0, 90.0, null, 12.0, true))
        // Running: first 30 s are the alternator settling.
        var t = 1_000L
        assertNull(a.check(t, 800.0, 90.0, null, 12.4, true))
        t += settle
        assertNull("low, but not for a minute yet", a.check(t, 800.0, 90.0, null, 12.4, true))
        t += 59_000
        assertNull(a.check(t, 800.0, 90.0, null, 12.4, true))
        t += 2_000
        assertEquals(CarAlerts.Kind.NOT_CHARGING, a.check(t, 800.0, 90.0, null, 12.4, true)!!.kind)
        t += 10_000
        assertNull("only once", a.check(t, 800.0, 90.0, null, 12.4, true))
    }

    @Test
    fun adapterVoltageGetsTheLowerLimit() {
        val a = CarAlerts()
        var t = 0L
        a.check(t, 800.0, null, null, 12.5, false)
        t += settle + 70_000
        assertNull("12.5 V at the adapter is ~13.2 V at the ECU: fine", a.check(t, 800.0, null, null, 12.5, false))
    }

    @Test
    fun overVoltageAfterThirtySeconds() {
        val a = CarAlerts()
        var t = 0L
        a.check(t, 900.0, null, null, 15.8, true)
        t += settle
        assertNull(a.check(t, 900.0, null, null, 15.8, true))
        t += 31_000
        assertEquals(CarAlerts.Kind.OVER_VOLTAGE, a.check(t, 900.0, null, null, 15.8, true)!!.kind)
    }

    @Test
    fun aShortDipDoesNotWarn() {
        val a = CarAlerts()
        var t = 0L
        a.check(t, 900.0, null, null, 14.0, true)
        t += settle
        a.check(t, 900.0, null, null, 12.0, true)
        t += 20_000
        assertNull(a.check(t, 900.0, null, null, 14.0, true))
        t += 50_000
        assertNull(a.check(t, 900.0, null, null, 14.0, true))
    }
}
