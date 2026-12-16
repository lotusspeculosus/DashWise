package com.dashwise

import com.dashwise.ble.AdapterNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdapterNamesTest {
    @Test fun dropsIosPrefix() {
        assertEquals("Vgate iCar Pro", AdapterNames.display("IOS-Vlink"))
        assertEquals("Vgate iCar Pro", AdapterNames.display("ios vlink"))
        assertEquals("OBDII", AdapterNames.display("iOS_OBDII"))
    }
    @Test fun leavesOtherNamesAlone() {
        assertEquals("OBDII", AdapterNames.display("OBDII"))
        assertEquals("Biosphere", AdapterNames.display("Biosphere"))
        assertEquals("IOS", AdapterNames.display("IOS"))
        assertNull(AdapterNames.display(null))
        assertNull(AdapterNames.display("  "))
    }
    @Test fun knowsDevicesThatAreNotObdAdapters() {
        assertTrue(AdapterNames.knownNotObd("RaceBox Mini S 1234"))
        assertTrue(AdapterNames.knownNotObd("Galaxy Watch6"))
        assertTrue(AdapterNames.knownNotObd("JBL Flip 6"))
        assertFalse(AdapterNames.knownNotObd("IOS-Vlink"))
        assertFalse(AdapterNames.knownNotObd("vLinker MS 59663"))
        assertFalse(AdapterNames.knownNotObd("OBDII"))
        assertFalse(AdapterNames.knownNotObd(null))
    }
    @Test fun spotsCaristaAdapters() {
        assertTrue(AdapterNames.isCarista("Carista"))
        assertTrue(AdapterNames.isCarista("CARISTA EVO"))
        assertFalse(AdapterNames.isCarista("IOS-Vlink"))
    }
    @Test fun reconnectSlowsDown() {
        val waits = (1..14).map { com.dashwise.ble.BleTransport.retryDelayMs(it) }
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 15_000L), waits.take(4))
        assertTrue(waits.subList(4, 12).all { it == 15_000L })
        assertEquals(60_000L, waits.last())
        assertEquals(30 * 60_000L, com.dashwise.ble.BleTransport.GIVE_UP_AFTER_MS)
    }
}
