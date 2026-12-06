package com.dashwise

import com.dashwise.ble.AdapterNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
