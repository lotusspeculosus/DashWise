package com.dashwise

import com.dashwise.obd.Diagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DiagnosticsTest {

    @Test
    fun readinessPetrolAllComplete() {
        // 00 07 E5 00 = what the user's Swift answers: MIL off, 0 codes, petrol, every supported test done
        val r = Diagnostics.parseReadiness(intArrayOf(0x00, 0x07, 0xE5, 0x00))!!
        assertFalse(r.milOn)
        assertEquals(0, r.dtcCount)
        assertFalse(r.diesel)
        assertTrue(r.ready)
        val names = r.supported.map { it.name }
        assertTrue(names.containsAll(listOf("Misfire", "Fuel system", "Components", "Catalyst", "Evaporative system", "Oxygen sensor", "Oxygen sensor heater", "EGR / VVT system")))
        assertFalse("heated catalyst is not supported (bit 1 of C is 0)", "Heated catalyst" in names)
    }

    @Test
    fun readinessIncompleteAndMil() {
        // MIL on + 2 codes; catalyst (C bit 0) and O2 sensor (C bit 5) still incomplete (D bits)
        val r = Diagnostics.parseReadiness(intArrayOf(0x82, 0x07, 0x21, 0x21))!!
        assertTrue(r.milOn)
        assertEquals(2, r.dtcCount)
        assertFalse(r.ready)
        assertEquals(setOf("Catalyst", "Oxygen sensor"), r.incomplete.map { it.name }.toSet())
    }

    @Test
    fun readinessDieselUsesDieselNames() {
        val r = Diagnostics.parseReadiness(intArrayOf(0x00, 0x0F, 0x48, 0x40))!! // B bit 3 = compression ignition
        assertTrue(r.diesel)
        assertTrue(r.supported.any { it.name == "Particulate filter" })
        assertFalse(r.monitors.any { it.name == "Catalyst" })
        assertEquals(listOf("Particulate filter"), r.incomplete.map { it.name })
    }

    @Test
    fun codesAreExplained() {
        val table = Diagnostics.parseTable(File("src/main/assets/dtc/codes_en.tsv").readLines())
        assertTrue("table has the common codes", table.size > 200)
        Diagnostics.setTable(table)

        val lean = Diagnostics.describe("p0171")
        assertTrue(lean.known)
        assertEquals("System too lean (bank 1)", lean.description)
        assertEquals(2, lean.severity)

        val misfire = Diagnostics.describe("P0302")
        assertEquals(3, misfire.severity)
        assertEquals("Ignition system or misfire", misfire.system)

        val maker = Diagnostics.describe("P1504")
        assertFalse(maker.known)
        assertTrue(maker.manufacturerSpecific)
        assertTrue(maker.description.contains("Manufacturer-specific"))

        assertTrue(Diagnostics.isManufacturerSpecific("P3001"))
        assertFalse(Diagnostics.isManufacturerSpecific("P3400"))
        assertTrue(Diagnostics.isManufacturerSpecific("B1234"))
        assertFalse(Diagnostics.isManufacturerSpecific("U0100"))
        assertEquals("Network communication between control units", Diagnostics.describe("U0100").system)
        assertNotNull(table["U0100"])
    }
}
