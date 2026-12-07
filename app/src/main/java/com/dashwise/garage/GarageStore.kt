package com.dashwise.garage

import com.dashwise.i18n.t

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dashwise.DebugLog
import com.dashwise.Prefs
import com.dashwise.drive.TripSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * The cars and their maintenance, saved on the phone only (files/garage.json, never uploaded).
 * There is always at least one car and exactly one active car; the fuel settings in [Prefs] are
 * the active car's and are kept in step.
 */
class GarageStore(private val context: Context, private val prefs: Prefs, private val scope: CoroutineScope) {

    private val file = File(context.filesDir, "garage.json")
    private val lock = Any()

    private val _cars = MutableStateFlow<List<Car>>(emptyList())
    val cars: StateFlow<List<Car>> = _cars.asStateFlow()
    private val _activeId = MutableStateFlow("")
    val activeId: StateFlow<String> = _activeId.asStateFlow()

    /** "Recognised your other car" / "new car" messages for the UI. */
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val events: SharedFlow<String> = _events

    init {
        val (loaded, active) = Car.listFromJson(runCatching { file.takeIf { it.exists() }?.readText() }.getOrNull())
        val cars = loaded.ifEmpty {
            // First start (or after an update from a version without cars): one car with today's fuel settings.
            listOf(Car.new(t("My car")).copy(fuelType = prefs.fuelType, fuelPrice = prefs.fuelPrice))
        }
        // Older versions kept the full VIN in garage.json: keep only the hash, maker code and year.
        val migrated = cars.map { c -> c.legacyVin?.let { v -> if (Vin.plausible(v)) c.withVin(v, prefs.vinSalt) else c.copy(legacyVin = null) } ?: c }
        _cars.value = migrated
        _activeId.value = migrated.firstOrNull { it.id == active }?.id ?: migrated.first().id
        if (loaded.isEmpty() || migrated != cars) {
            if (migrated != cars) DebugLog.log("GARAGE", "removed stored VINs (kept a hash, maker code and model year)")
            save()
        }
    }

    val activeCar: StateFlow<Car> = combine(_cars, _activeId) { list, id -> list.firstOrNull { it.id == id } ?: list.first() }
        .stateIn(scope, SharingStarted.Eagerly, _cars.value.firstOrNull { it.id == _activeId.value } ?: _cars.value.first())

    val active: Car get() = _cars.value.firstOrNull { it.id == _activeId.value } ?: _cars.value.first()

    /** Trips made before cars existed have no car id: they belong to the first car. */
    fun ownerOf(trip: TripSummary): String = trip.carId ?: _cars.value.first().id

    fun tripsFor(carId: String, trips: List<TripSummary>): List<TripSummary> = trips.filter { ownerOf(it) == carId }

    // ---- editing ------------------------------------------------------------------------------

    fun update(id: String, change: (Car) -> Car) {
        synchronized(lock) {
            _cars.value = _cars.value.map { if (it.id == id) change(it) else it }
        }
        save()
    }

    fun updateActive(change: (Car) -> Car) = update(active.id, change)

    fun select(id: String) {
        val car = _cars.value.firstOrNull { it.id == id } ?: return
        _activeId.value = id
        // the fuel settings everywhere else in the app are the active car's
        prefs.fuelType = car.fuelType
        prefs.fuelPrice = car.fuelPrice
        save()
    }

    fun add(name: String, vin: String? = null): Car {
        val base = Car.new(name.trim().ifBlank { t("Car %1\$s", _cars.value.size + 1) })
        val car = if (vin != null && Vin.plausible(vin)) base.withVin(vin, prefs.vinSalt) else base
        synchronized(lock) { _cars.value = _cars.value + car }
        select(car.id)
        return car
    }

    /** The last car can't be deleted (there is always one). */
    fun delete(id: String): Boolean {
        if (_cars.value.size <= 1) return false
        synchronized(lock) { _cars.value = _cars.value.filterNot { it.id == id } }
        if (_activeId.value == id) select(_cars.value.first().id) else save()
        return true
    }

    fun setOdometer(km: Double) = updateActive { it.copy(odoOffset = km - it.trackedKm, odoFromCar = false) }

    fun setFuel(type: String? = null, price: Double? = null) = updateActive { c ->
        c.copy(fuelType = type ?: c.fuelType, fuelPrice = price ?: c.fuelPrice)
    }

    // ---- maintenance --------------------------------------------------------------------------

    fun saveItem(item: MaintItem) = updateActive { c ->
        val exists = c.items.any { it.id == item.id }
        c.copy(items = if (exists) c.items.map { if (it.id == item.id) item.copy(notified = null) else it } else c.items + item)
    }

    fun deleteItem(id: String) = updateActive { c -> c.copy(items = c.items.filterNot { it.id == id }) }

    fun newItemId(): String = "custom_" + UUID.randomUUID().toString().take(8)

    /** [odometer]: the reading at the service (null = not known: the date still counts). */
    fun logService(date: Long, odometer: Double?, itemIds: List<String>, note: String, cost: Double?) = updateActive { c ->
        val tracked = odometer?.let { c.toTracked(it) }
        Maintenance.logService(c, ServiceEntry(UUID.randomUUID().toString(), date, tracked, itemIds, note.trim(), cost))
    }

    fun deleteService(entryId: String) = updateActive { Maintenance.deleteService(it, entryId) }

    // ---- from the car -------------------------------------------------------------------------

    /**
     * Called with the VIN when a car connects. A known VIN switches to that car; the first car
     * without a VIN adopts it; any other VIN makes a new car profile.
     */
    fun onVin(vin: String?) {
        if (!Vin.plausible(vin)) return
        val key = Vin.key(vin!!, prefs.vinSalt)
        val known = _cars.value.firstOrNull { it.vinKey == key }
        when {
            known != null -> if (known.id != _activeId.value) {
                select(known.id)
                _events.tryEmit(t("Recognised %1\$s", known.name))
                DebugLog.log("GARAGE", "recognised car ${known.name} by VIN")
            }
            active.vinKey == null -> {
                updateActive { it.withVin(vin, prefs.vinSalt) }
                DebugLog.log("GARAGE", "car recognition set up for ${active.name} (VIN hash only)")
            }
            else -> {
                val car = add(Vin.defaultName(vin), vin)
                _events.tryEmit(t("New car: %1\$s. Rename it in Settings → Cars.", car.name))
                DebugLog.log("GARAGE", "new car profile ${car.name}")
            }
        }
    }

    /** The car's own odometer (PID A6, when it has one) replaces anything typed in. */
    fun onCarOdometer(km: Double) {
        if (km <= 0 || !km.isFinite()) return
        updateActive { it.copy(odoOffset = km - it.trackedKm, odoFromCar = true) }
    }

    /** A real trip ended: add its distance and announce maintenance that is now due. */
    fun onTrip(trip: TripSummary) {
        val id = ownerOf(trip)
        if (trip.distanceKm <= 0 || !trip.distanceKm.isFinite()) return
        var due: List<Maintenance.Status> = emptyList()
        var name = ""
        update(id) { c ->
            val moved = c.copy(trackedKm = c.trackedKm + trip.distanceKm)
            val (changed, updated) = Maintenance.newlyDue(moved, System.currentTimeMillis())
            due = changed
            name = c.name
            updated
        }
        if (due.isNotEmpty()) notifyDue(name, due)
    }

    /** Date-based items also become due while the car isn't driven: checked when the app starts. */
    fun checkDates() {
        val c = active
        val (changed, updated) = Maintenance.newlyDue(c, System.currentTimeMillis())
        if (changed.isEmpty()) return
        update(c.id) { updated }
        notifyDue(c.name, changed)
    }

    // ---- storage / notification ---------------------------------------------------------------

    private fun save() {
        val json = synchronized(lock) { Car.listToJson(_cars.value, _activeId.value) }
        scope.launch(Dispatchers.IO) {
            synchronized(file) {
                runCatching {
                    val tmp = File(file.parentFile, file.name + ".tmp")
                    tmp.writeText(json)
                    if (!tmp.renameTo(file)) { file.writeText(json); tmp.delete() }
                }.onFailure { DebugLog.error("GARAGE", "could not save garage", it) }
            }
        }
    }

    private fun notifyDue(carName: String, due: List<Maintenance.Status>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Maintenance reminders", NotificationManager.IMPORTANCE_DEFAULT))
        val overdue = due.any { it.due == Maintenance.Due.DUE }
        val title = (if (overdue) t("Maintenance due") else t("Maintenance soon")) + if (_cars.value.size > 1) " · $carName" else ""
        val text = due.joinToString(" · ") { s -> s.item.name + " – " + describe(s) }
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            putExtra(EXTRA_OPEN, "maintenance")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP // reuse the open screen (onNewIntent)
        }
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .apply { open?.let { setContentIntent(PendingIntent.getActivity(context, 7, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)) } }
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
    }

    companion object {
        const val CHANNEL = "maintenance"
        const val NOTIFICATION_ID = 4711
        const val EXTRA_OPEN = "open"

        /** "in 800 km", "3 days overdue", "in 2 weeks or 1 200 km" … */
        fun describe(s: Maintenance.Status): String {
            val parts = mutableListOf<String>()
            s.kmLeft?.let { km ->
                parts += if (km <= 0) String.format(Locale.ROOT, t("%,.0f km overdue"), -km) else String.format(Locale.ROOT, t("in %,.0f km"), km)
            }
            s.daysLeft?.let { d ->
                parts += when {
                    d < 0 -> t("%1\$s days overdue", -d)
                    d == 0L -> "today"
                    d < 45 -> t("in %1\$s days", d)
                    else -> t("in %1\$s months", (d / 30.44).toInt())
                }
            }
            return parts.joinToString(" / ").ifEmpty { t("not recorded yet") }
        }
    }
}
