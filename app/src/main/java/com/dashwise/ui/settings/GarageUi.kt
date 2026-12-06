package com.dashwise.ui.settings

import com.dashwise.i18n.t

import android.app.Application
import android.app.DatePickerDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.garage.Car
import com.dashwise.garage.GarageStore
import com.dashwise.garage.MaintItem
import com.dashwise.garage.Maintenance
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.ConfidenceBar
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.money
import com.dashwise.ui.container
import com.dashwise.ui.theme.Palette
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class GarageViewModel(app: Application) : AndroidViewModel(app) {
    val garage: GarageStore = container.garage
    val cars = garage.cars
    val activeCar = garage.activeCar
}

private fun km(v: Double): String = String.format(Locale.getDefault(), t("%,.0f km"), v)
private fun date(t: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(t))
private fun parseNumber(s: String): Double? = s.trim().replace(" ", "").replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
private fun digits(s: String, max: Int = 7) = s.filter { it.isDigit() }.take(max)

fun dueColor(d: Maintenance.Due): Color = when (d) {
    Maintenance.Due.DUE -> Palette.Alarm
    Maintenance.Due.SOON -> Palette.Warn
    Maintenance.Due.OK -> Palette.Ok
    Maintenance.Due.UNKNOWN -> Palette.TextFaint
}

// ---- Settings → Cars -----------------------------------------------------------------------------

@Composable
fun CarsCard(vm: GarageViewModel = viewModel()) {
    val cars by vm.cars.collectAsStateWithLifecycle()
    val active by vm.activeCar.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf<Car?>(null) }
    var deleting by remember { mutableStateOf<Car?>(null) }
    var newName by remember { mutableStateOf("") }

    SectionCard(
        title = t("Cars"),
        subtitle = t("Each car keeps its own trips, fuel settings, odometer and maintenance. When a car connects, DashWise recognises it by its VIN and switches to it."),
    ) {
        cars.forEach { car ->
            val isActive = car.id == active.id
            Row(
                Modifier.fillMaxWidth().clickable { vm.garage.select(car.id) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        car.name + if (isActive) t("  ·  in use") else "",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isActive) Palette.Accent else Palette.Text,
                    )
                    Text(
                        listOfNotNull(
                            car.vin?.let { "VIN …" + it.takeLast(6) } ?: t("VIN not read yet"),
                            car.odometerKm?.let { km(it) },
                            t(com.dashwise.obd.FuelType.of(car.fuelType).label),
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                    )
                }
                SmallTextButton(t("Rename"), { renaming = car })
                if (cars.size > 1) SmallTextButton(t("Delete"), { deleting = car }, color = Palette.TextDim)
            }
            HorizontalDivider(color = Palette.Outline.copy(alpha = 0.4f))
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newName, onValueChange = { newName = it.take(40) },
                label = { Text(t("Name of another car")) }, singleLine = true, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SmallTextButton(t("Add"), { vm.garage.add(newName); newName = "" })
        }
        Text(
            t("Tap a car to use it. A car that connects with a VIN DashWise hasn't seen yet gets its own profile automatically. The VIN stays on this phone."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
        )
    }

    renaming?.let { car ->
        var name by remember(car.id) { mutableStateOf(car.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            containerColor = Palette.CardHigh,
            title = { Text(t("Rename car")) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true) },
            confirmButton = {
                SmallTextButton(t("Save"), {
                    vm.garage.update(car.id) { it.copy(name = name.trim().ifBlank { it.name }) }
                    renaming = null
                })
            },
            dismissButton = { SmallTextButton(t("Cancel"), { renaming = null }, color = Palette.TextDim) },
        )
    }
    deleting?.let { car ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = Palette.CardHigh,
            title = { Text(t("Delete %1\$s?", car.name)) },
            text = { Text(t("Its odometer, maintenance reminders and service history are removed from this phone. Trips stay in the trip list files.")) },
            confirmButton = { SmallTextButton(t("Delete"), { vm.garage.delete(car.id); deleting = null }, color = Palette.Alarm) },
            dismissButton = { SmallTextButton(t("Cancel"), { deleting = null }, color = Palette.TextDim) },
        )
    }
}

// ---- Settings → Maintenance ----------------------------------------------------------------------

@Composable
fun MaintenanceCard(vm: GarageViewModel = viewModel()) {
    val car by vm.activeCar.collectAsStateWithLifecycle()
    val cars by vm.cars.collectAsStateWithLifecycle()
    val now = System.currentTimeMillis()
    var editing by remember { mutableStateOf<MaintItem?>(null) }
    var logging by remember { mutableStateOf(false) }
    var odoText by remember(car.id) { mutableStateOf("") }

    SectionCard(
        title = if (cars.size > 1) t("Odometer · %1\$s", car.name) else "Odometer",
        subtitle = when {
            car.odometerKm == null -> t("Enter the reading once; DashWise then adds the distance of every trip.")
            car.odoFromCar -> t("Read from the car itself.")
            else -> t("Your reading plus the distance DashWise measured since. Correct it now and then.")
        },
    ) {
        Text(car.odometerKm?.let { km(it) } ?: t("Not set"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(t("Measured by DashWise for this car: %1\$s", km(car.trackedKm)), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = odoText, onValueChange = { odoText = digits(it) },
                label = { Text(t("Odometer now (km)")) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            SmallTextButton(t("Set"), {
                parseNumber(odoText)?.let { vm.garage.setOdometer(it); odoText = "" }
            }, enabled = parseNumber(odoText) != null)
        }
    }

    SectionCard(
        title = t("Reminders"),
        subtitle = t("Common intervals to start with – check your service book and adjust them. You get a notification when something is due."),
    ) {
        val statuses = Maintenance.statuses(car, now)
        if (statuses.isEmpty()) Text(t("No reminders. Add one below."), color = Palette.TextDim)
        statuses.forEach { s ->
            Column(Modifier.fillMaxWidth().clickable { editing = s.item }.padding(vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.item.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text(
                        when (s.due) {
                            Maintenance.Due.DUE -> "Due"
                            Maintenance.Due.SOON -> "Soon"
                            Maintenance.Due.OK -> "OK"
                            Maintenance.Due.UNKNOWN -> "–"
                        },
                        color = dueColor(s.due), fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    intervalText(s.item) + " · " + if (s.due == Maintenance.Due.UNKNOWN) t("not recorded yet – log a service to start") else GarageStore.describe(s),
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                )
                s.used?.let { Spacer(Modifier.height(4.dp)); ConfidenceBar(it, dueColor(s.due), Modifier.fillMaxWidth()) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallTextButton(t("Add reminder"), { editing = MaintItem(vm.garage.newItemId(), "", 10_000, 12) })
            SmallTextButton(t("Restore common ones"), {
                vm.garage.updateActive { c ->
                    val have = c.items.map { it.id }.toSet()
                    c.copy(items = c.items + Maintenance.defaults().filter { it.id !in have })
                }
            }, color = Palette.TextDim)
        }
        Spacer(Modifier.height(8.dp))
        BigButton(t("Log a service"), { logging = true })
    }

    SectionCard(title = t("Service history")) {
        if (car.services.isEmpty()) Text(t("Nothing logged yet."), color = Palette.TextDim)
        car.services.forEach { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        date(e.date) + (e.tracked?.let { t -> car.toOdometer(t)?.let { " · " + km(it) } } ?: "") +
                            (e.cost?.let { " · " + money(it) } ?: ""),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    val names = e.itemIds.mapNotNull { id -> car.items.firstOrNull { it.id == id }?.name }
                    Text(
                        (names.ifEmpty { listOf("Service") }.joinToString(", ") + if (e.note.isNotBlank()) " – " + e.note else ""),
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                    )
                }
                SmallTextButton(t("Delete"), { vm.garage.deleteService(e.id) }, color = Palette.TextDim)
            }
        }
        val total = car.services.mapNotNull { it.cost }.sum()
        if (total > 0) Text(t("Total spent: ") + money(total), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
    }

    editing?.let { item -> ItemDialog(item, isNew = car.items.none { it.id == item.id }, vm) { editing = null } }
    if (logging) ServiceDialog(car, vm) { logging = false }
}

private fun intervalText(i: MaintItem): String = listOfNotNull(
    i.intervalKm?.let { String.format(Locale.getDefault(), t("every %,d km"), it) },
    i.intervalMonths?.let { if (it % 12 == 0) "${it / 12} year" + (if (it > 12) "s" else "") else "$it months" },
).joinToString(" or ").ifEmpty { t("no interval") }

@Composable
private fun ItemDialog(item: MaintItem, isNew: Boolean, vm: GarageViewModel, close: () -> Unit) {
    var name by remember { mutableStateOf(item.name) }
    var kmText by remember { mutableStateOf(item.intervalKm?.toString() ?: "") }
    var monthText by remember { mutableStateOf(item.intervalMonths?.toString() ?: "") }
    val kmVal = kmText.toIntOrNull()?.takeIf { it > 0 }
    val monthVal = monthText.toIntOrNull()?.takeIf { it > 0 }
    val ok = name.isNotBlank() && (kmVal != null || monthVal != null)
    AlertDialog(
        onDismissRequest = close,
        containerColor = Palette.CardHigh,
        title = { Text(if (isNew) t("New reminder") else t("Edit reminder")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text(t("What")) }, singleLine = true)
                OutlinedTextField(
                    kmText, { kmText = digits(it, 6) }, label = { Text(t("Every … km (empty = no distance limit)")) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    monthText, { monthText = digits(it, 3) }, label = { Text(t("Every … months (empty = no time limit)")) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                if (!ok) Text(t("Give it a name and at least one interval."), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                if (!isNew) SmallTextButton(t("Delete this reminder"), { vm.garage.deleteItem(item.id); close() }, color = Palette.Alarm)
            }
        },
        confirmButton = {
            SmallTextButton(t("Save"), {
                vm.garage.saveItem(item.copy(name = name.trim(), intervalKm = kmVal, intervalMonths = monthVal))
                close()
            }, enabled = ok)
        },
        dismissButton = { SmallTextButton(t("Cancel"), close, color = Palette.TextDim) },
    )
}

@Composable
private fun ServiceDialog(car: Car, vm: GarageViewModel, close: () -> Unit) {
    val context = LocalContext.current
    var day by remember { mutableStateOf(System.currentTimeMillis()) }
    var odoText by remember { mutableStateOf(car.odometerKm?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "") }
    var chosen by remember { mutableStateOf(setOf<String>()) }
    var costText by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val future = day > System.currentTimeMillis() + 60_000
    AlertDialog(
        onDismissRequest = close,
        containerColor = Palette.CardHigh,
        title = { Text(t("Log a service")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                GhostButton(t("Date: ") + date(day), {
                    val cal = Calendar.getInstance().apply { timeInMillis = day }
                    DatePickerDialog(context, { _, y, m, d ->
                        day = Calendar.getInstance().apply { set(y, m, d, 12, 0, 0) }.timeInMillis
                    }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH))
                        .apply { datePicker.maxDate = System.currentTimeMillis() }
                        .show()
                })
                OutlinedTextField(
                    odoText, { odoText = digits(it) },
                    label = { Text(if (car.odometerKm == null) t("Odometer at the service (km) – optional") else t("Odometer at the service (km)")) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text(t("What was done"), style = MaterialTheme.typography.labelLarge)
                car.items.forEach { item ->
                    Row(
                        Modifier.fillMaxWidth().clickable { chosen = if (item.id in chosen) chosen - item.id else chosen + item.id },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(item.id in chosen, { on -> chosen = if (on) chosen + item.id else chosen - item.id })
                        Text(item.name)
                    }
                }
                OutlinedTextField(
                    costText, { costText = it.filter { c -> c.isDigit() || c == '.' || c == ',' }.take(9) },
                    label = { Text(t("Cost (%1\$s) – optional", com.dashwise.ui.components.currencySymbol())) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                OutlinedTextField(note, { note = it.take(200) }, label = { Text(t("Note – optional")) })
                if (car.odometerKm == null && odoText.isNotEmpty()) {
                    Text(
                        t("No odometer is set for this car yet, so this reading is also used as today's odometer."),
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                    )
                }
            }
        },
        confirmButton = {
            SmallTextButton(t("Save"), {
                val odo = parseNumber(odoText)
                // Without any odometer yet, a reading at a service done today sets it.
                if (car.odometerKm == null && odo != null) vm.garage.setOdometer(odo)
                vm.garage.logService(day, odo, chosen.toList(), note, parseNumber(costText))
                close()
            }, enabled = chosen.isNotEmpty() && !future)
        },
        dismissButton = { SmallTextButton(t("Cancel"), close, color = Palette.TextDim) },
    )
}

// ---- Car screen summary --------------------------------------------------------------------------

/** The most urgent reminders on the Car screen (nothing when all are fine and recorded). */
@Composable
fun MaintenanceSummary(onOpen: () -> Unit, vm: GarageViewModel = viewModel()) {
    val car by vm.activeCar.collectAsStateWithLifecycle()
    val cars by vm.cars.collectAsStateWithLifecycle()
    val statuses = Maintenance.statuses(car, System.currentTimeMillis())
    val urgent = statuses.filter { it.due == Maintenance.Due.DUE || it.due == Maintenance.Due.SOON }
    val unknown = statuses.all { it.due == Maintenance.Due.UNKNOWN }
    SectionCard(
        title = if (cars.size > 1) t("Maintenance · %1\$s", car.name) else "Maintenance",
        trailing = { SmallTextButton(t("Open ›"), onOpen) },
    ) {
        when {
            unknown -> Text(t("Log your last service to get oil-change and service reminders."), color = Palette.TextDim)
            urgent.isEmpty() -> {
                val next = statuses.firstOrNull { it.due == Maintenance.Due.OK }
                Text(t("All good.") + (next?.let { t(" Next: %1\$s ", it.item.name) + GarageStore.describe(it) + "." } ?: ""), color = Palette.TextDim)
            }
            else -> urgent.take(3).forEach { s ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(s.item.name, modifier = Modifier.weight(1f))
                    Text(GarageStore.describe(s), color = dueColor(s.due))
                }
            }
        }
    }
}
