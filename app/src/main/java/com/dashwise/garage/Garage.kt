package com.dashwise.garage


import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/**
 * One car in the garage. Distances are kept on DashWise's own counter ([trackedKm], the km it has
 * measured for this car); the odometer is that counter plus [odoOffset] once the user (or the car,
 * PID A6) has told us the real reading. So reminders work even before an odometer is entered.
 */
data class Car(
    val id: String,
    val name: String,
    val vin: String? = null,
    val fuelType: String = "PETROL",
    val fuelPrice: Double = 0.0,
    val trackedKm: Double = 0.0,
    val odoOffset: Double? = null,
    val odoFromCar: Boolean = false,
    val items: List<MaintItem> = Maintenance.defaults(),
    val services: List<ServiceEntry> = emptyList(),
    val created: Long = 0,
) {
    /** The real odometer, if known. */
    val odometerKm: Double? get() = odoOffset?.let { trackedKm + it }

    /** Odometer value (or counter value when unknown) → DashWise counter. */
    fun toTracked(odometer: Double): Double = odometer - (odoOffset ?: 0.0)
    fun toOdometer(tracked: Double): Double? = odoOffset?.let { tracked + it }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("vin", vin ?: JSONObject.NULL)
        .put("fuelType", fuelType).put("fuelPrice", fuelPrice)
        .put("trackedKm", trackedKm).put("odoOffset", odoOffset ?: JSONObject.NULL).put("odoFromCar", odoFromCar)
        .put("items", JSONArray(items.map { it.toJson() }))
        .put("services", JSONArray(services.map { it.toJson() }))
        .put("created", created)

    companion object {
        fun new(name: String, vin: String? = null, now: Long = System.currentTimeMillis()) =
            Car(UUID.randomUUID().toString(), name, vin, created = now)

        fun fromJson(o: JSONObject): Car? = runCatching {
            Car(
                id = o.getString("id"),
                name = o.optString("name", "Car").ifBlank { "Car" },
                vin = o.str("vin"),
                fuelType = o.optString("fuelType", "PETROL"),
                fuelPrice = o.optDouble("fuelPrice", 0.0).finite(0.0),
                trackedKm = o.optDouble("trackedKm", 0.0).finite(0.0),
                odoOffset = o.num("odoOffset"),
                odoFromCar = o.optBoolean("odoFromCar", false),
                items = o.optJSONArray("items")?.objects()?.mapNotNull { MaintItem.fromJson(it) } ?: Maintenance.defaults(),
                services = o.optJSONArray("services")?.objects()?.mapNotNull { ServiceEntry.fromJson(it) } ?: emptyList(),
                created = o.optLong("created", 0),
            )
        }.getOrNull()

        fun listToJson(cars: List<Car>, activeId: String?): String =
            JSONObject().put("format", 1).put("active", activeId ?: JSONObject.NULL)
                .put("cars", JSONArray(cars.map { it.toJson() })).toString()

        /** (cars, active id); empty list for missing or damaged data. */
        fun listFromJson(s: String?): Pair<List<Car>, String?> = runCatching {
            val o = JSONObject(s ?: return emptyList<Car>() to null)
            val cars = o.optJSONArray("cars")?.objects()?.mapNotNull { fromJson(it) }.orEmpty().distinctBy { it.id }
            cars to o.str("active")
        }.getOrDefault(emptyList<Car>() to null)
    }
}

/** Something that has to be done every so many km and/or months. */
data class MaintItem(
    val id: String,
    val name: String,
    val intervalKm: Int? = null,
    val intervalMonths: Int? = null,
    /** When it was last done, on the DashWise counter (see [Car.trackedKm]); null = never recorded. */
    val lastTracked: Double? = null,
    val lastDate: Long? = null,
    /** The status a notification was last shown for, so each change is announced once. */
    val notified: Maintenance.Due? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name)
        .put("km", intervalKm ?: JSONObject.NULL).put("months", intervalMonths ?: JSONObject.NULL)
        .put("lastTracked", lastTracked ?: JSONObject.NULL).put("lastDate", lastDate ?: JSONObject.NULL)
        .put("notified", notified?.name ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): MaintItem? = runCatching {
            MaintItem(
                id = o.getString("id"),
                name = o.getString("name"),
                intervalKm = o.num("km")?.toInt()?.takeIf { it > 0 },
                intervalMonths = o.num("months")?.toInt()?.takeIf { it > 0 },
                lastTracked = o.num("lastTracked"),
                lastDate = o.num("lastDate")?.toLong(),
                notified = o.str("notified")?.let { n -> Maintenance.Due.entries.firstOrNull { it.name == n } },
            )
        }.getOrNull()
    }
}

/** One visit to the garage (or a DIY job): what was done, when, at what distance, what it cost. */
data class ServiceEntry(
    val id: String,
    val date: Long,
    val tracked: Double?,
    val itemIds: List<String>,
    val note: String = "",
    val cost: Double? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("date", date).put("tracked", tracked ?: JSONObject.NULL)
        .put("items", JSONArray(itemIds)).put("note", note).put("cost", cost ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): ServiceEntry? = runCatching {
            val a = o.optJSONArray("items") ?: JSONArray()
            ServiceEntry(
                o.getString("id"), o.getLong("date"), o.num("tracked"),
                List(a.length()) { a.getString(it) }, o.optString("note", ""), o.num("cost"),
            )
        }.getOrNull()
    }
}

object Maintenance {
    enum class Due { OK, SOON, DUE, UNKNOWN }

    data class Status(val item: MaintItem, val kmLeft: Double?, val daysLeft: Long?, val due: Due) {
        /** 0 = just done … 1 = due now (for a progress bar); null when unknown. */
        val used: Float? get() {
            val byKm = if (kmLeft != null && item.intervalKm != null) 1 - kmLeft / item.intervalKm else null
            val byTime = if (daysLeft != null && item.intervalMonths != null) 1 - daysLeft / (item.intervalMonths * 30.44) else null
            return listOfNotNull(byKm, byTime).maxOrNull()?.toFloat()?.coerceIn(0f, 1f)
        }
    }

    const val SOON_KM = 1_000.0
    const val SOON_DAYS = 30L
    private const val DAY_MS = 86_400_000L

    /**
     * Common intervals as a starting point only; every car differs, so the screen says to check the
     * service book and the user can change or delete them.
     */
    fun defaults(): List<MaintItem> = listOf(
        MaintItem("oil", "Engine oil & filter", 15_000, 12),
        MaintItem("air", "Air filter", 30_000, 24),
        MaintItem("cabin", "Cabin (pollen) filter", 15_000, 12),
        MaintItem("plugs", "Spark plugs", 60_000, 48),
        MaintItem("brake_fluid", "Brake fluid", null, 24),
        MaintItem("coolant", "Coolant", null, 60),
    )

    fun status(item: MaintItem, car: Car, now: Long): Status {
        val kmLeft = if (item.intervalKm != null && item.lastTracked != null) item.lastTracked + item.intervalKm - car.trackedKm else null
        val daysLeft = if (item.intervalMonths != null && item.lastDate != null) {
            Math.floorDiv(addMonths(item.lastDate, item.intervalMonths) - now, DAY_MS)
        } else null
        val due = when {
            kmLeft == null && daysLeft == null -> Due.UNKNOWN
            (kmLeft != null && kmLeft <= 0) || (daysLeft != null && daysLeft <= 0) -> Due.DUE
            (kmLeft != null && kmLeft <= SOON_KM) || (daysLeft != null && daysLeft <= SOON_DAYS) -> Due.SOON
            else -> Due.OK
        }
        return Status(item, kmLeft, daysLeft, due)
    }

    /** All items, most urgent first (unknown ones last). */
    fun statuses(car: Car, now: Long): List<Status> =
        car.items.map { status(it, car, now) }.sortedWith(
            compareBy<Status> { when (it.due) { Due.DUE -> 0; Due.SOON -> 1; Due.OK -> 2; Due.UNKNOWN -> 3 } }
                .thenBy { it.used?.let { u -> -u } ?: 0f },
        )

    /** Record a service: the chosen items count from that date and distance. */
    fun logService(car: Car, entry: ServiceEntry): Car {
        val items = car.items.map { item ->
            if (item.id !in entry.itemIds) return@map item
            // An older entry than what is already recorded doesn't move the item back.
            if (item.lastDate != null && item.lastDate > entry.date) return@map item
            item.copy(lastTracked = entry.tracked ?: item.lastTracked, lastDate = entry.date, notified = null)
        }
        return car.copy(items = items, services = (listOf(entry) + car.services).sortedByDescending { it.date })
    }

    /** Remove a service entry and recompute each item from the entries that remain. */
    fun deleteService(car: Car, entryId: String): Car {
        val rest = car.services.filterNot { it.id == entryId }
        val items = car.items.map { item ->
            val last = rest.filter { item.id in it.itemIds }.maxByOrNull { it.date }
            item.copy(lastTracked = last?.tracked, lastDate = last?.date, notified = null)
        }
        return car.copy(items = items, services = rest)
    }

    /** Items whose status got worse (to SOON or DUE) since the last notification, with the car updated to remember it. */
    fun newlyDue(car: Car, now: Long): Pair<List<Status>, Car> {
        val changed = mutableListOf<Status>()
        val items = car.items.map { item ->
            val s = status(item, car, now)
            val rank = { d: Due? -> when (d) { Due.SOON -> 1; Due.DUE -> 2; else -> 0 } }
            if (rank(s.due) > rank(item.notified)) {
                changed += s
                item.copy(notified = s.due)
            } else if (s.due == Due.OK && item.notified != null) item.copy(notified = null) else item
        }
        return changed to car.copy(items = items)
    }

    fun addMonths(t: Long, months: Int): Long =
        Calendar.getInstance().apply { timeInMillis = t; add(Calendar.MONTH, months) }.timeInMillis
}

/** VIN checks and a friendly default name from the manufacturer code (WMI) and model year. */
object Vin {
    private val valid = Regex("^[A-HJ-NPR-Z0-9]{17}$")

    fun plausible(vin: String?): Boolean = vin != null && valid.matches(vin) && vin.toSet().size > 3

    /** Only the most common European/Asian/US makers; anything else is just "Car". */
    private val makers = mapOf(
        "JS" to "Suzuki", "TSM" to "Suzuki", "MA3" to "Suzuki",
        "WVW" to "Volkswagen", "WVG" to "Volkswagen", "WV1" to "Volkswagen", "WV2" to "Volkswagen",
        "WAU" to "Audi", "WUA" to "Audi", "WBA" to "BMW", "WBS" to "BMW", "WMW" to "Mini",
        "WDB" to "Mercedes-Benz", "WDD" to "Mercedes-Benz", "W1K" to "Mercedes-Benz", "W1N" to "Mercedes-Benz",
        "W0L" to "Opel", "W0V" to "Opel", "WF0" to "Ford", "1FA" to "Ford", "1FT" to "Ford", "1FM" to "Ford",
        "WP0" to "Porsche", "WP1" to "Porsche", "TMB" to "Škoda", "VSS" to "SEAT", "VR3" to "Peugeot",
        "VF1" to "Renault", "VF3" to "Peugeot", "VF7" to "Citroën", "UU1" to "Dacia", "ZFA" to "Fiat", "ZAR" to "Alfa Romeo",
        "YV1" to "Volvo", "YS3" to "Saab", "SAL" to "Land Rover", "SAJ" to "Jaguar",
        "JT" to "Toyota", "SB1" to "Toyota", "NMT" to "Toyota", "VNK" to "Toyota", "JH" to "Honda", "SHH" to "Honda",
        "JN" to "Nissan", "SJN" to "Nissan", "VSK" to "Nissan", "JM" to "Mazda", "JF" to "Subaru", "JA" to "Mitsubishi",
        "KMH" to "Hyundai", "TMA" to "Hyundai", "NLH" to "Hyundai", "KNA" to "Kia", "KND" to "Kia", "U5Y" to "Kia", "U6Y" to "Kia",
        "LRW" to "Tesla", "5YJ" to "Tesla", "XP7" to "Tesla", "LVS" to "Ford", "1G1" to "Chevrolet", "1C4" to "Jeep",
    )

    fun maker(vin: String): String? = makers[vin.take(3)] ?: makers[vin.take(2)]

    /** Model year from position 10 (30-year cycle): the most recent year not after next year. */
    fun modelYear(vin: String, thisYear: Int = Calendar.getInstance().get(Calendar.YEAR)): Int? {
        val codes = "ABCDEFGHJKLMNPRSTVWXY123456789"
        val i = codes.indexOf(vin.getOrNull(9) ?: return null)
        if (i < 0) return null
        var year = 1980 + i
        while (year + 30 <= thisYear + 1) year += 30
        return year
    }

    fun defaultName(vin: String?): String {
        if (!plausible(vin)) return "Car"
        val m = maker(vin!!) ?: "Car"
        return modelYear(vin)?.let { "$m ($it)" } ?: m
    }
}

private fun JSONObject.str(key: String): String? = if (has(key) && !isNull(key)) optString(key).ifBlank { null } else null
private fun JSONObject.num(key: String): Double? = if (has(key) && !isNull(key)) optDouble(key).takeIf { it.isFinite() } else null
private fun Double.finite(d: Double) = if (isFinite()) this else d
private fun JSONArray.objects(): List<JSONObject> = List(length()) { optJSONObject(it) }.filterNotNull()
