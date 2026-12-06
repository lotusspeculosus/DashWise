package com.dashwise.ui.drive

import com.dashwise.i18n.t

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dashwise.drive.Cooldown
import com.dashwise.drive.Health
import com.dashwise.drive.TripSummary
import com.dashwise.drive.WarmUp
import com.dashwise.ui.components.Badge
import com.dashwise.ui.components.BadgeKind
import com.dashwise.ui.components.ChoiceChip
import com.dashwise.ui.components.EmptyState
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.Stat
import com.dashwise.ui.components.formatDuration
import com.dashwise.ui.container
import com.dashwise.ui.theme.NightState
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.delay
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** True while the car moves and "lock while driving" is on: editing controls are disabled. */
val LocalDriving = compositionLocalOf { false }

class DriveViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val drive = c.drive
    val moving = drive.moving
    val warmUp = drive.warmUp
    val cooldown = drive.cooldown
    val trip = drive.trip
    val health = drive.health
    val trips = c.activeTrips
    val arrivals = drive.arrivals
    val autoTrips = drive.autoTrips
    val cooldownOn = drive.cooldownOn
    val warmUpOn = drive.warmUpOn
    val lockOn = drive.lockOn
    val cloudItems = c.cloud.items
    val autoTiles = c.layouts.autoTiles
    val catalog = c.live.catalog
    val supported = c.live.supported

    fun isSupported(s: com.dashwise.obd.Signal) = c.live.isSupported(s)
    val sessionState = c.session.state

    /**
     * Cards for the Android Auto preview: with the car connected exactly what the car screen gets
     * (same code), otherwise realistic example values.
     */
    fun previewCards(ids: List<String>, live: Boolean): List<Pair<com.dashwise.auto.TileArt.Card, String>> = ids.map { id ->
        if (live) com.dashwise.auto.AutoCards.build(c, id)
        else com.dashwise.auto.DashSamples.card(id, com.dashwise.auto.AutoCards.carLabel(id, c.live.catalog.value.firstOrNull { it.id == id }?.label ?: id))
    }
    fun setAutoTile(index: Int, id: String) = c.layouts.setAutoTile(index, id)
    fun resetAutoTiles() = c.layouts.resetAutoTiles()
    val dashTiles = c.layouts.dashTiles
    val dashStyle = c.layouts.dashStyle
    val fullscreen = c.layouts.fullscreen
    fun setDashTile(index: Int, id: String) = c.layouts.setDashTile(index, id)
    fun resetDashTiles() = c.layouts.resetDashTiles()
    fun setDashStyle(name: String) = c.layouts.setDashStyle(name)
    fun setFullscreen(on: Boolean) = c.layouts.setFullscreen(on)
    // Fuel settings belong to the active car (Settings → Cars).
    val fuelType: StateFlow<String> = c.garage.activeCar.map { it.fuelType }.stateIn(viewModelScope, SharingStarted.Eagerly, c.prefs.fuelType)
    val fuelPrice: StateFlow<Double> = c.garage.activeCar.map { it.fuelPrice }.stateIn(viewModelScope, SharingStarted.Eagerly, c.prefs.fuelPrice)
    fun setFuelType(name: String) {
        c.prefs.fuelType = name
        c.garage.setFuel(type = name)
    }
    fun setFuelPrice(p: Double) {
        c.prefs.fuelPrice = p
        c.garage.setFuel(price = p)
    }
    private val _autoOpen = MutableStateFlow(c.prefs.autoOpen)
    val autoOpen: StateFlow<Boolean> = _autoOpen.asStateFlow()
    fun setAutoOpen(on: Boolean) {
        c.prefs.autoOpen = on
        _autoOpen.value = on
    }
    fun setImperialEverywhere(imperial: Boolean) = c.layouts.setImperialEverywhere(imperial)

    private val _nightMode = MutableStateFlow(c.prefs.nightMode)
    val nightMode: StateFlow<String> = _nightMode.asStateFlow()
    private val _nightDim = MutableStateFlow(c.prefs.nightDim)
    val nightDim: StateFlow<Boolean> = _nightDim.asStateFlow()

    fun setNightMode(v: String) {
        c.prefs.nightMode = v
        _nightMode.value = v
    }

    fun cycleNightMode() = setNightMode(
        when (_nightMode.value) {
            "AUTO" -> "NIGHT"
            "NIGHT" -> "DAY"
            else -> "AUTO"
        },
    )

    fun setNightDim(v: Boolean) {
        c.prefs.nightDim = v
        _nightDim.value = v
    }

    fun tripFile(t: TripSummary): java.io.File =
        java.io.File(
            getApplication<Application>().getExternalFilesDir(null),
            "trips/trip_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(t.start)) + ".json",
        )
}

/**
 * Sets [NightState] from the setting: DAY, NIGHT, or AUTO via the ambient light sensor
 * (dark for 10 s → night, bright for 10 s → day). Without a light sensor AUTO follows the clock (20:00–07:00).
 */
@Composable
fun NightModeController(mode: String) {
    val context = LocalContext.current
    DisposableEffect(mode) {
        if (mode != "AUTO") {
            NightState.isNight = mode == "NIGHT"
            return@DisposableEffect onDispose { }
        }
        val sm = context.getSystemService(SensorManager::class.java)
        val sensor = sm?.getDefaultSensor(Sensor.TYPE_LIGHT)
        if (sm == null || sensor == null) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            NightState.isNight = hour >= 20 || hour < 7
            return@DisposableEffect onDispose { }
        }
        var first = true
        var darkSince: Long? = null
        var brightSince: Long? = null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val lux = event.values.firstOrNull() ?: return
                val now = System.currentTimeMillis()
                if (first) {
                    first = false
                    NightState.isNight = lux < 8
                }
                when {
                    lux < 8 -> {
                        brightSince = null
                        val since = darkSince ?: now.also { darkSince = it }
                        if (now - since > 10_000) NightState.isNight = true
                    }
                    lux > 40 -> {
                        darkSince = null
                        val since = brightSince ?: now.also { brightSince = it }
                        if (now - since > 10_000) NightState.isNight = false
                    }
                    else -> {
                        darkSince = null
                        brightSince = null
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        onDispose { sm.unregisterListener(listener) }
    }
}

/** Banners on the Live screen: car check, warm-up guide, turbo cool-down. */
@Composable
fun DriveBanners(vm: DriveViewModel) {
    val warm by vm.warmUp.collectAsStateWithLifecycle()
    val cd by vm.cooldown.collectAsStateWithLifecycle()
    val health by vm.health.collectAsStateWithLifecycle()
    val trip by vm.trip.collectAsStateWithLifecycle()

    // Show "warm" briefly after the engine warms up, then hide.
    var warmShownAt by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    LaunchedEffect(warm.level) {
        if (warm.level == WarmUp.Level.WARM) warmShownAt = System.currentTimeMillis()
    }
    val tripAge = trip?.let { now - it.start }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 6.dp)) {
        // Car check: shown for 2 minutes after engine start, or as long as there's a problem.
        val h = health
        AnimatedVisibility(h != null && trip != null && (tripAge ?: 0) < 120_000 || (h != null && trip != null && !h.ok), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            if (h != null) HealthBanner(h)
        }
        AnimatedVisibility(cd.active, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            CooldownBanner(cd)
        }
        val warmVisible = trip != null && (warm.level == WarmUp.Level.COLD || warm.level == WarmUp.Level.WARMING ||
            (warm.level == WarmUp.Level.WARM && now - warmShownAt < 10_000 && warmShownAt > 0))
        AnimatedVisibility(warmVisible, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            WarmUpBanner(warm)
        }
    }
}

@Composable
private fun Banner(color: Color, title: String, body: String?, trailing: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(color.copy(alpha = 0.12f))
            .border(1.dp, color.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = color)
            body?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = Palette.Text) }
        }
        trailing?.let { Text(it, style = MaterialTheme.typography.displaySmall, color = color) }
    }
}

@Composable
private fun WarmUpBanner(w: WarmUp) {
    val temp = w.temperature?.let { String.format(Locale.ROOT, "%.0f °C", it) } ?: "–"
    val what = if (w.source == "oil") "oil" else "coolant"
    when (w.level) {
        WarmUp.Level.COLD -> Banner(Palette.Alarm, t("Engine cold – keep below %1\$s rpm", w.rpmLimit), t("Gentle throttle until it warms up (%1\$s %2\$s).", what, temp), temp)
        WarmUp.Level.WARMING -> Banner(Palette.Warn, t("Warming up – keep below %1\$s rpm", w.rpmLimit), t("Almost there (%1\$s %2\$s).", what, temp), temp)
        WarmUp.Level.WARM -> Banner(Palette.Ok, t("Engine warm ✓"), t("Full power available (%1\$s %2\$s).", what, temp), temp)
        WarmUp.Level.UNKNOWN -> Unit
    }
}

@Composable
private fun CooldownBanner(c: Cooldown) {
    if (c.done) {
        Banner(Palette.Ok, t("OK to switch off ✓"), t("The turbo has cooled down."))
    } else {
        Banner(
            Palette.Warn, t("Turbo cool-down"),
            t("You drove hard just now. Let the engine idle before switching off."),
            String.format(Locale.ROOT, "0:%02d", c.remainingS),
        )
    }
}

@Composable
private fun HealthBanner(h: Health) {
    if (h.ok) {
        val parts = listOfNotNull(
            h.restV?.let { String.format(Locale.ROOT, t("rest %.1f V"), it) },
            h.crankV?.let { String.format(Locale.ROOT, t("cranking %.1f V"), it) },
            h.runV?.let { String.format(Locale.ROOT, t("charging %.1f V"), it) },
            h.dtcs?.let { if (it.isEmpty()) t("no trouble codes") else null },
        )
        Banner(Palette.Ok, if (h.complete) t("Car check: OK ✓") else t("Car check running…"), parts.joinToString(" · ").ifEmpty { null })
    } else {
        Banner(Palette.Alarm, t("Car check: attention"), h.problems.joinToString("\n"))
    }
}

/** Arrival summary shown when a trip ends (and from the trip list). */
@Composable
fun TripSummaryDialog(t: TripSummary, uploaded: Boolean?, onDismiss: () -> Unit, onDelete: (() -> Unit)? = null) {
    val df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.CardHigh,
        title = { Text(t("Trip summary")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(df.format(Date(t.start)), color = Palette.TextDim)
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Stat(t("Distance"), String.format(Locale.ROOT, t("%.1f km"), t.distanceKm))
                    Stat(t("Time"), formatDuration(t.durationS * 1000))
                    Stat(t("Avg speed"), t.avgSpeed?.let { String.format(Locale.ROOT, t("%.0f km/h"), it) } ?: "–")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Stat(t("Max coolant"), t.maxCoolant?.let { String.format(Locale.ROOT, "%.0f °C", it) } ?: "–")
                    t.maxOil?.let { Stat(t("Max oil"), String.format(Locale.ROOT, "%.0f °C", it)) }
                    Stat(t("Max boost"), t.maxBoost?.let { String.format(Locale.ROOT, t("%.2f bar"), it) } ?: "–")
                    Stat(t("Max rpm"), t.maxRpm?.let { String.format(Locale.ROOT, "%.0f", it) } ?: "–")
                }
                if (t.fuelUsedL != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        Stat(t("Fuel used"), String.format(Locale.ROOT, "%.2f L", t.fuelUsedL))
                        t.avgL100?.let { Stat(t("Average"), String.format(Locale.ROOT, t("%.1f L/100 km"), it)) }
                        t.fuelCost?.let { Stat(t("Cost"), com.dashwise.ui.components.money(it)) }
                    }
                    Text(t("Calculated from air flow and fuel trims – usually within 5–10 % of the pump."), style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Stat(t("LTFT (warm)"), t.avgLtftWarm?.let { String.format(Locale.ROOT, "%+.1f %%", it) } ?: "–")
                    Stat(t("Warm-up"), t.warmUpS?.let { formatDuration(it * 1000) } ?: "–")
                }
                Text(t("Car check"), style = MaterialTheme.typography.titleSmall)
                if (t.health.ok) {
                    Text(
                        listOfNotNull(
                            t.health.restV?.let { String.format(Locale.ROOT, t("Rest %.1f V"), it) },
                            t.health.crankV?.let { String.format(Locale.ROOT, t("Cranking %.1f V"), it) },
                            t.health.runV?.let { String.format(Locale.ROOT, t("Charging %.1f V"), it) },
                            t.health.dtcs?.let { if (it.isEmpty()) t("No trouble codes") else null },
                        ).joinToString(" · ").ifEmpty { t("Not measured (app connected after the engine started).") },
                        color = Palette.Ok,
                    )
                } else {
                    t.health.problems.forEach { Text("• $it", color = Palette.Alarm) }
                }
                if (t.warnings.isNotEmpty()) {
                    Text(t("Warnings"), style = MaterialTheme.typography.titleSmall)
                    t.warnings.forEach { Text("• $it", color = Palette.Warn) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (uploaded) {
                        true -> Badge(t("Uploaded ✓"), BadgeKind.CONFIRMED)
                        false -> Badge(t("Upload waiting"), BadgeKind.NEUTRAL)
                        null -> Badge(t("Not uploaded"), BadgeKind.NEUTRAL)
                    }
                    t.logFile?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint) }
                }
            }
        },
        confirmButton = { SmallTextButton(t("Close"), onDismiss) },
        dismissButton = { onDelete?.let { SmallTextButton(t("Delete"), it, color = Palette.Alarm) } },
    )
}

/** Trip list (Logger screen). */
@Composable
fun TripsList(vm: DriveViewModel, locked: Boolean) {
    val trips by vm.trips.collectAsStateWithLifecycle()
    val items by vm.cloudItems.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<TripSummary?>(null) }
    if (trips.isEmpty()) {
        EmptyState(t("No trips yet"), t("Trips are recorded automatically when the engine runs while the adapter is connected."))
    } else {
        val df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(trips, key = { it.start }) { t ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Palette.Surface)
                        .clickable { open = t }
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(df.format(Date(t.start)), style = MaterialTheme.typography.titleSmall)
                        Text(
                            String.format(Locale.ROOT, t("%.1f km · "), t.distanceKm) + formatDuration(t.durationS * 1000) +
                                (t.maxCoolant?.let { String.format(Locale.ROOT, t(" · max %.0f °C"), it) } ?: ""),
                            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                        )
                    }
                    when {
                        !t.health.ok -> Badge(t("Check"), BadgeKind.REJECTED)
                        t.warnings.isNotEmpty() -> Badge("${t.warnings.size} warning" + if (t.warnings.size > 1) "s" else "", BadgeKind.GUESS)
                        else -> Badge("OK", BadgeKind.CONFIRMED)
                    }
                }
            }
        }
    }
    open?.let { t ->
        val item = items[vm.tripFile(t).absolutePath]
        TripSummaryDialog(
            t, uploaded = item?.let { it.status == com.dashwise.cloud.CloudSync.Status.DONE },
            onDismiss = { open = null },
            onDelete = if (locked) null else ({ vm.drive.deleteTrip(t.start); open = null }),
        )
    }
}

/** Settings for the driving features (Connect screen). */
@Composable
fun DrivingSettingsCard(vm: DriveViewModel) {
    val locked = LocalDriving.current
    val autoTrips by vm.autoTrips.collectAsStateWithLifecycle()
    val cooldownOn by vm.cooldownOn.collectAsStateWithLifecycle()
    val warmUpOn by vm.warmUpOn.collectAsStateWithLifecycle()
    val lockOn by vm.lockOn.collectAsStateWithLifecycle()
    SectionCard(title = t("Driving"), subtitle = if (locked) t("Locked while driving") else t("Automatic features for long rides")) {
        Toggle(t("Record trips automatically (engine on → log, off → save & upload)"), autoTrips, !locked, vm.drive::setAutoTrips)
        Toggle(t("Turbo cool-down timer after hard driving"), cooldownOn, !locked, vm.drive::setCooldownOn)
        Toggle(t("Warm-up guide (lower rev limit while cold)"), warmUpOn, !locked, vm.drive::setWarmUpOn)
        Toggle(t("Lock settings and editing while driving"), lockOn, !locked, vm.drive::setLockOn)
    }
    FuelSettingsCard(vm, !locked)
}

/** Fuel type (for the consumption calculation) and price per litre (for trip costs). */
@Composable
private fun FuelSettingsCard(vm: DriveViewModel, enabled: Boolean) {
    val fuel by vm.fuelType.collectAsStateWithLifecycle()
    val price by vm.fuelPrice.collectAsStateWithLifecycle()
    var priceText by remember(price) { mutableStateOf(if (price > 0) String.format(Locale.ROOT, "%.3f", price) else "") }
    SectionCard(title = t("Fuel"), subtitle = t("For fuel use, economy (L/100 km) and the cost of every trip.")) {
        Text(t("Fuel type"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            com.dashwise.obd.FuelType.entries.forEach { f ->
                ChoiceChip(t(f.label), f.name == fuel, enabled = enabled) { vm.setFuelType(f.name) }
            }
        }
        if (fuel == com.dashwise.obd.FuelType.DIESEL.name) {
            Text(
                t("Diesel engines run lean at a changing mixture, so consumption can only be shown when the engine reports its own fuel rate (PID 5E)."),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
        }
        Spacer(Modifier.height(12.dp))
        androidx.compose.material3.OutlinedTextField(
            value = priceText,
            onValueChange = { v ->
                priceText = v.filter { it.isDigit() || it == '.' || it == ',' }.take(7)
                vm.setFuelPrice(priceText.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: 0.0)
            },
            label = { Text(t("Price per litre (%1\$s) – optional", com.dashwise.ui.components.currencySymbol())) },
            singleLine = true,
            enabled = enabled,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Night mode, dimming and units (Settings → Display). */
@Composable
fun DisplaySettingsCard(vm: DriveViewModel) {
    val locked = LocalDriving.current
    val nightMode by vm.nightMode.collectAsStateWithLifecycle()
    val nightDim by vm.nightDim.collectAsStateWithLifecycle()
    SectionCard(title = t("Display")) {
        Text(t("Night mode"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            listOf("AUTO" to t("Auto (light sensor)"), "DAY" to "Day", "NIGHT" to "Night").forEach { (value, label) ->
                ChoiceChip(label, nightMode == value) { vm.setNightMode(value) }
            }
        }
        Toggle(t("Dim the screen at night"), nightDim, true, vm::setNightDim)
        Spacer(Modifier.height(10.dp))
        Text(t("Units for all gauges"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            t("Sets every gauge on every layout at once. You can still change single gauges by tapping them."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(t("Metric (°C, bar, km/h)"), false, enabled = !locked) { vm.setImperialEverywhere(false) }
            ChoiceChip(t("Imperial (°F, psi, mph)"), false, enabled = !locked) { vm.setImperialEverywhere(true) }
        }
    }
}

/** The six Android Auto tiles (Settings → Android Auto). */
@Composable
fun AutoTilesCard(vm: DriveViewModel) {
    val locked = LocalDriving.current
    val fullscreen by vm.fullscreen.collectAsStateWithLifecycle()
    val styleName by vm.dashStyle.collectAsStateWithLifecycle()
    SectionCard(
        title = t("Android Auto"),
        subtitle = t("Full-screen dashboard drawn by DashWise, or the classic Android Auto card grid. Changes show up on the car screen straight away."),
    ) {
        val autoOpen by vm.autoOpen.collectAsStateWithLifecycle()
        Toggle(t("Open DashWise when Android Auto starts"), autoOpen, !locked) { vm.setAutoOpen(it) }
        Text(
            t("Android Auto reopens the last navigation app it showed – usually DashWise. If another app comes up instead, the car screen shows \"Tap to open DashWise\"."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
        Spacer(Modifier.height(8.dp))
        Toggle(t("Full-screen dashboard"), fullscreen, !locked) { vm.setFullscreen(it) }
        Text(
            if (fullscreen) t("Needs Android Auto to trust the app (Play, or UnknownAuto for sideloaded builds). Switch off if the car shows an error.")
            else t("Classic grid: six cards in Android Auto's own layout."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
        Spacer(Modifier.height(12.dp))
        AutoPreview(vm, fullscreen, styleName)
        Spacer(Modifier.height(12.dp))
        if (fullscreen) {
            Text(t("Design"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                com.dashwise.auto.DashRenderer.Style.entries.forEach { st ->
                    ChoiceChip(st.title, st.name == styleName, enabled = !locked) { vm.setDashStyle(st.name) }
                }
            }
            val style = runCatching { com.dashwise.auto.DashRenderer.Style.valueOf(styleName) }.getOrDefault(com.dashwise.auto.DashRenderer.Style.GRID)
            Text(
                when (style) {
                    com.dashwise.auto.DashRenderer.Style.GRID -> t("Eight cards, 4 × 2 – like the phone's Live screen.")
                    com.dashwise.auto.DashRenderer.Style.COCKPIT -> t("Big ring in the middle (value 1 around value 2), three cards left and right.")
                    com.dashwise.auto.DashRenderer.Style.BIG -> t("Six huge numbers on black, no boxes – easiest to read at night. Uses values 1–6.")
                    com.dashwise.auto.DashRenderer.Style.SPORT -> t("Shift-light bar from value 1, big value 1 and 2, four cards below. Uses values 1–6.")
                },
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
            Spacer(Modifier.height(12.dp))
            DashTilesSetting(vm, enabled = !locked)
        } else {
            AutoTilesSetting(vm, enabled = !locked)
        }
    }
}

/**
 * Preview of the car screen: live values when connected (drawn by the same code as in the car),
 * example values otherwise. Updates when the design or a slot changes, and every second while live.
 */
@Composable
private fun AutoPreview(vm: DriveViewModel, fullscreen: Boolean, styleName: String) {
    val session by vm.sessionState.collectAsStateWithLifecycle()
    val live = session is com.dashwise.elm.ObdSession.State.Ready
    val dashTiles by vm.dashTiles.collectAsStateWithLifecycle()
    val autoTiles by vm.autoTiles.collectAsStateWithLifecycle()
    var wide by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var tick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(live) {
        while (live) {
            kotlinx.coroutines.delay(1_000)
            tick++
        }
    }
    val style = runCatching { com.dashwise.auto.DashRenderer.Style.valueOf(styleName) }.getOrDefault(com.dashwise.auto.DashRenderer.Style.GRID)
    val ids = if (fullscreen) dashTiles.take(style.cards) else autoTiles
    val cards = remember(ids, live, tick, fullscreen, style) { vm.previewCards(ids, live) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (live) t("Live – exactly what the car screen shows") else t("Example values – connect to the car to see your own"),
            Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = if (live) Palette.Ok else Palette.TextDim,
        )
        ChoiceChip(t("Standard"), !wide) { wide = false }
        Spacer(Modifier.width(6.dp))
        ChoiceChip(t("Wide"), wide) { wide = true }
    }
    Spacer(Modifier.height(8.dp))
    androidx.compose.foundation.Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(if (wide) 2.6f else 2f)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .border(1.dp, Palette.Outline, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)),
    ) {
        drawIntoCanvas { cv ->
            val area = android.graphics.RectF(0f, 0f, size.width, size.height)
            if (fullscreen) com.dashwise.auto.DashRenderer.draw(cv.nativeCanvas, area, style, cards.map { it.first })
            else com.dashwise.auto.DashRenderer.drawClassic(cv.nativeCanvas, area, cards)
        }
    }
    Text(
        when {
            !fullscreen -> t("Classic grid: Android Auto arranges these cards itself – an approximation.")
            wide -> t("Wide: head units with a long, low screen.")
            else -> t("Standard: most head units (and the test head unit).")
        },
        style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
    )
}

/** The eight values of the full-screen dashboard. */
@Composable
private fun DashTilesSetting(vm: DriveViewModel, enabled: Boolean) {
    val tiles by vm.dashTiles.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Int?>(null) }
    val labels = catalog.associate { it.id to it.label } +
        mapOf(com.dashwise.Prefs.TILE_TRIP to "Trip", com.dashwise.Prefs.TILE_CHECK to t("Car check"))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(t("Dashboard values"), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        SmallTextButton(t("Default"), vm::resetDashTiles, color = Palette.TextDim, enabled = enabled)
    }
    Spacer(Modifier.height(6.dp))
    tiles.chunked(4).forEachIndexed { row, chunk ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp).horizontalScroll(rememberScrollState())) {
            chunk.forEachIndexed { col, id ->
                val index = row * 4 + col
                ChoiceChip("${index + 1}. ${labels[id] ?: id}", false, enabled = enabled) { editing = index }
            }
        }
    }
    editing?.let { index ->
        val entries = remember(catalog, tiles) {
            listOf(
                com.dashwise.ui.live.PickEntry(com.dashwise.Prefs.TILE_TRIP, t("Trip (distance · time)"), t("special card"), true, com.dashwise.Prefs.TILE_TRIP in tiles),
                com.dashwise.ui.live.PickEntry(com.dashwise.Prefs.TILE_CHECK, t("Car check"), t("special card · battery + trouble codes at start"), true, com.dashwise.Prefs.TILE_CHECK in tiles),
            ) + com.dashwise.ui.live.pickEntries(catalog, vm::isSupported, tiles.toSet())
        }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(t("Dashboard value %1\$s", index + 1)) },
            text = { com.dashwise.ui.live.SignalPicker(entries, tiles[index], { id -> vm.setDashTile(index, id); editing = null }) },
            confirmButton = { SmallTextButton(t("Close"), { editing = null }) },
            containerColor = Palette.CardHigh,
        )
    }
}

/** Which six tiles the Android Auto status screen shows. */
@Composable
private fun AutoTilesSetting(vm: DriveViewModel, enabled: Boolean) {
    val tiles by vm.autoTiles.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val supported by vm.supported.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Int?>(null) }
    val labels = catalog.associate { it.id to it.label } +
        mapOf(com.dashwise.Prefs.TILE_TRIP to t("Trip (distance · time)"), com.dashwise.Prefs.TILE_CHECK to t("Car check"))

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(t("Android Auto tiles"), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        SmallTextButton(t("Default"), vm::resetAutoTiles, color = Palette.TextDim, enabled = enabled)
    }
    Spacer(Modifier.height(6.dp))
    tiles.chunked(3).forEachIndexed { row, chunk ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp).horizontalScroll(rememberScrollState())) {
            chunk.forEachIndexed { col, id ->
                val index = row * 3 + col
                ChoiceChip("${index + 1}. ${labels[id] ?: id}", false, enabled = enabled) { editing = index }
            }
        }
    }

    editing?.let { index ->
        val entries = remember(catalog, supported, tiles) {
            listOf(
                com.dashwise.ui.live.PickEntry(com.dashwise.Prefs.TILE_TRIP, t("Trip (distance · time)"), t("special tile · opens trip details"), true, com.dashwise.Prefs.TILE_TRIP in tiles),
                com.dashwise.ui.live.PickEntry(com.dashwise.Prefs.TILE_CHECK, t("Car check"), t("special tile · battery + trouble codes at start"), true, com.dashwise.Prefs.TILE_CHECK in tiles),
            ) + com.dashwise.ui.live.pickEntries(catalog, vm::isSupported, tiles.toSet())
        }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(t("Tile %1\$s on the car screen", index + 1)) },
            text = {
                com.dashwise.ui.live.SignalPicker(entries, tiles[index], { id -> vm.setAutoTile(index, id); editing = null })
            },
            confirmButton = { SmallTextButton(t("Close"), { editing = null }) },
            containerColor = Palette.CardHigh,
        )
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 52.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (enabled) Palette.Text else Palette.TextFaint)
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
        )
    }
}

/** Notice at the top of screens whose controls are locked while driving. */
@Composable
fun LockedNotice() {
    val locked = LocalDriving.current
    AnimatedVisibility(locked) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Palette.Warn.copy(alpha = 0.12f))
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(t("Driving – settings and editing are locked until you stop."), color = Palette.Warn, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
