package com.dashwise

import com.dashwise.garage.Car
import com.dashwise.garage.MaintItem
import com.dashwise.garage.Maintenance
import com.dashwise.garage.Maintenance.Due
import com.dashwise.garage.ServiceEntry
import com.dashwise.garage.Vin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class GarageTest {
    private val day = 86_400_000L
    private val t0 = 1_700_000_000_000L
    private val oil = MaintItem("oil", "Oil", 15_000, 12)

    private fun car(tracked: Double, vararg items: MaintItem) = Car("c", "Car", trackedKm = tracked, items = items.toList())

    @Test
    fun statusByDistanceAndTime() {
        val done = oil.copy(lastTracked = 1_000.0, lastDate = t0)
        assertEquals(Due.UNKNOWN, Maintenance.status(oil, car(0.0, oil), t0).due)
        assertEquals(Due.OK, Maintenance.status(done, car(5_000.0, done), t0 + 30 * day).due)
        // 15 000 km after 1 000 → due at 16 000; 900 left = soon
        val soon = Maintenance.status(done, car(15_100.0, done), t0 + 30 * day)
        assertEquals(Due.SOON, soon.due)
        assertEquals(900.0, soon.kmLeft!!, 0.01)
        assertEquals(Due.DUE, Maintenance.status(done, car(16_000.0, done), t0 + 30 * day).due)
        // time runs out even without driving
        assertEquals(Due.DUE, Maintenance.status(done, car(1_000.0, done), t0 + 370 * day).due)
        assertEquals(Due.SOON, Maintenance.status(done, car(1_000.0, done), t0 + 345 * day).due)
    }

    @Test
    fun logAndDeleteService() {
        var c = car(20_000.0, oil, MaintItem("air", "Air", 30_000, 24))
        c = Maintenance.logService(c, ServiceEntry("a", t0, 10_000.0, listOf("oil", "air")))
        c = Maintenance.logService(c, ServiceEntry("b", t0 + 100 * day, 18_000.0, listOf("oil")))
        assertEquals(18_000.0, c.items.first { it.id == "oil" }.lastTracked!!, 0.0)
        assertEquals(10_000.0, c.items.first { it.id == "air" }.lastTracked!!, 0.0)
        // an older entry logged afterwards doesn't move the item back
        c = Maintenance.logService(c, ServiceEntry("old", t0 - 400 * day, 2_000.0, listOf("oil")))
        assertEquals(18_000.0, c.items.first { it.id == "oil" }.lastTracked!!, 0.0)
        assertEquals(listOf("b", "a", "old"), c.services.map { it.id })
        // deleting the newest falls back to the one before
        c = Maintenance.deleteService(c, "b")
        assertEquals(10_000.0, c.items.first { it.id == "oil" }.lastTracked!!, 0.0)
        c = Maintenance.deleteService(c, "a")
        c = Maintenance.deleteService(c, "old")
        assertNull(c.items.first { it.id == "oil" }.lastTracked)
        assertEquals(Due.UNKNOWN, Maintenance.status(c.items.first(), c, t0).due)
    }

    @Test
    fun notifiesEachChangeOnce() {
        var c = car(15_500.0, oil.copy(lastTracked = 1_000.0, lastDate = t0))
        var (due, next) = Maintenance.newlyDue(c, t0 + day)
        assertEquals(listOf(Due.SOON), due.map { it.due })
        c = next
        assertTrue(Maintenance.newlyDue(c, t0 + day).first.isEmpty()) // same state: quiet
        c = c.copy(trackedKm = 16_100.0)
        due = Maintenance.newlyDue(c, t0 + day).first
        assertEquals(listOf(Due.DUE), due.map { it.due })
    }

    @Test
    fun odometerOffset() {
        val c = Car("c", "Car", trackedKm = 300.0, odoOffset = 45_000.0 - 300.0)
        assertEquals(45_000.0, c.odometerKm!!, 0.0)
        assertEquals(100.0, c.toTracked(44_800.0), 0.0)
        assertNull(Car("d", "Car").odometerKm)
    }

    @Test
    fun jsonRoundTripAndDamagedData() {
        val c = Maintenance.logService(
            Car("c", "Swift", vinKey = "abc123", wmi = "TSM", modelYear = 2020, fuelType = "E10", fuelPrice = 1.9, trackedKm = 1234.5, odoOffset = 50_000.0, created = 5),
            ServiceEntry("s", t0, 1_000.0, listOf("oil"), "5W-30", 89.0),
        )
        val (list, active) = Car.listFromJson(Car.listToJson(listOf(c), "c"))
        assertEquals(listOf(c), list)
        assertEquals("c", active)
        assertTrue(Car.listFromJson("not json").first.isEmpty())
        assertTrue(Car.listFromJson(null).first.isEmpty())
        // one broken car doesn't lose the others
        val mixed = """{"cars":[{"name":"no id"},${c.toJson()}]}"""
        assertEquals(listOf("c"), Car.listFromJson(mixed).first.map { it.id })
    }

    @Test
    fun vinNames() {
        assertTrue(Vin.plausible("TSMAZC53S00123456"))
        assertFalse(Vin.plausible("TSMAZC53S0012345"))    // 16
        assertFalse(Vin.plausible("TSMAZC53SO0123456"))   // letter O is never used
        assertFalse(Vin.plausible("00000000000000000"))
        assertFalse(Vin.plausible(null))
        assertEquals("Suzuki", Vin.maker("TSMAZC53S00123456"))
        assertEquals(2020, Vin.modelYear("TSMAZC53SL0123456", thisYear = 2026))
        assertEquals(2009, Vin.modelYear("TSMAZC53S90123456", thisYear = 2026))
        assertEquals(2026, Vin.modelYear("TSMAZC53ST0123456", thisYear = 2026))
        assertEquals("Suzuki (2020)", Vin.defaultName("TSMAZC53SL0123456").replace(Regex("\\(\\d+\\)"), "(2020)"))
        assertEquals("Car", Vin.defaultName("garbage"))
    }

    @Test
    fun vinIsNeverStored() {
        val vin = "TSMAZC53SL0123456"
        // A car saved by an older version still has the VIN: it is read once and replaced by the hash.
        val old = Car.fromJson(org.json.JSONObject().put("id", "c").put("name", "Swift").put("vin", vin))!!
        assertEquals(vin, old.legacyVin)
        val migrated = old.withVin(old.legacyVin!!, "salt-1")
        val json = migrated.toJson().toString()
        assertFalse(json.contains(vin))
        assertFalse(json.contains("\"vin\""))
        assertEquals("TSM", migrated.wmi)
        assertEquals(Vin.key(vin, "salt-1"), migrated.vinKey)
        assertTrue(migrated.hasVin)
        // same car, other install: other key
        assertFalse(Vin.key(vin, "salt-1") == Vin.key(vin, "salt-2"))
        assertEquals("TSM…", Vin.masked(vin))
        assertEquals(null, Car.fromJson(org.json.JSONObject(json))!!.legacyVin)
    }
}
