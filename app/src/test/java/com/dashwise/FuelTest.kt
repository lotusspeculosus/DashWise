package com.dashwise

import com.dashwise.obd.FuelType
import com.dashwise.obd.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FuelTest {
    @Test
    fun petrolFromMaf() {
        // 10 g/s air ÷ 14.7 = 0.680 g/s fuel = 2449 g/h ÷ 745 g/L = 3.29 L/h
        assertEquals(3.287, FuelType.PETROL.litresPerHour(10.0, 0.0)!!, 0.005)
        // +8 % fuel trim = 8 % more fuel
        assertEquals(3.287 * 1.08, FuelType.PETROL.litresPerHour(10.0, 8.0)!!, 0.005)
        // diesel can't use MAF
        assertNull(FuelType.DIESEL.litresPerHour(10.0, 0.0))
    }

    @Test
    fun per100kmAndMpg() {
        assertEquals(5.0, FuelType.per100km(5.0, 100.0)!!, 1e-9)
        assertNull("standing still", FuelType.per100km(0.8, 2.0))
        assertEquals(56.5, Units.toDisplay(5.0, "L/100km", true), 0.05) // UK mpg
        assertEquals("mpg", Units.label("L/100km", true))
    }
}
