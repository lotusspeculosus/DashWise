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
import kotlinx.coroutines.launch
import androidx.lifecycle.repeatOnLifecycle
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
    val swiftFeatures = c.swiftFeatures
    val prefs = c.prefs
    val cloudItems = c.cloud.items
    val autoTiles = c.layouts.autoTiles
    val autoLayout = c.layouts.autoLayout
    val autoAlerts = c.layouts.autoAlerts
    fun setAutoLayout(v: String) = c.layouts.setAutoLayout(v)
    fun setAutoAlerts(v: Boolean) = c.layouts.setAutoAlerts(v)
    val autoTileSize = c.layouts.autoTileSize
    val autoTileCount = c.layouts.autoTileCount
    fun setAutoTileCount(n: Int) = c.layouts.setAutoTileCount(n)
    fun setAutoTileSize(v: Int) = c.layouts.setAutoTileSize(v)
    val catalog = c.live.catalog
    val supported = c.live.supported

    fun isSupported(s: com.dashwise.obd.Signal) = c.live.isSupported(s)
    val sessionState = c.session.state

    /** The main car screen as the car would get it now (for the preview in Settings → Android Auto). */
    internal fun previewScreen(): com.dashwise.auto.StatusScreen.Shown.Live = com.dashwise.auto.CarScreenModel.live(c)
    fun setAutoTile(index: Int, id: String) = c.layouts.setAutoTile(index, id)
    fun resetAutoTiles() = c.layouts.resetAutoTiles()

    /** The car dashboard: left, big and right gauge and four values, and frames for its preview. */
    val dashSlots = c.layouts.dashSlots
    fun setDashSlot(index: Int, id: String) = c.layouts.setDashSlot(index, id)
    fun resetDashSlots() = c.layouts.resetDashSlots()
    internal fun dashPreview() = com.dashwise.auto.DashFrames(c, preview = true)
    val logState = c.logger.state

    /** Reads the dashboard's values while its preview is on screen. */
    fun setDashPreviewWants(ids: List<String>) = c.live.setWanted("dashPreview", ids)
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
            h.restV?.let { String.format(Locale.ROOT, if (h.restIgnitionOn) t("ignition on %.1f V") else t("rest %.1f V"), it) },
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
                            t.health.restV?.let { String.format(Locale.ROOT, if (t.health.restIgnitionOn) t("Ignition on %.1f V") else t("Rest %.1f V"), it) },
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
    val swift by vm.swiftFeatures.collectAsStateWithLifecycle()
    SectionCard(title = t("Driving"), subtitle = if (locked) t("Locked while driving") else t("Automatic features for long rides")) {
        Toggle(t("Record trips automatically (engine on → log, off → save & upload)"), autoTrips, !locked, vm.drive::setAutoTrips)
        // Tuned for the Swift's K14C engine: only for Suzuki (and while the make is unknown).
        Toggle(t("Turbo cool-down timer after hard driving"), cooldownOn && swift, !locked && swift, vm.drive::setCooldownOn)
        Toggle(t("Warm-up guide (lower rev limit while cold)"), warmUpOn && swift, !locked && swift, vm.drive::setWarmUpOn)
        if (!swift) {
            Text(t("Not available for this car: these two are tuned for Suzuki engines."), style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
        }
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
    AutoSetupCard(vm.prefs)
    SectionCard(
        title = t("Android Auto"),
        subtitle = t("Six values on the car screen, as tiles or as a list, with Log and Codes buttons. Tap a value on the car screen for its trip lowest and highest. Changes show up straight away."),
    ) {
        val autoOpen by vm.autoOpen.collectAsStateWithLifecycle()
        val layout by vm.autoLayout.collectAsStateWithLifecycle()
        val alerts by vm.autoAlerts.collectAsStateWithLifecycle()
        Toggle(t("Open DashWise when Android Auto starts"), autoOpen, !locked) { vm.setAutoOpen(it) }
        Text(
            t("If DashWise isn't on the car screen when Android Auto starts, the car screen shows \"Tap to open DashWise\"."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
        Spacer(Modifier.height(12.dp))
        Text(t("Car screen layout"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip(t("Tiles"), layout != com.dashwise.Prefs.AUTO_LAYOUT_LIST, enabled = !locked) { vm.setAutoLayout(com.dashwise.Prefs.AUTO_LAYOUT_TILES) }
            ChoiceChip(t("List"), layout == com.dashwise.Prefs.AUTO_LAYOUT_LIST, enabled = !locked) { vm.setAutoLayout(com.dashwise.Prefs.AUTO_LAYOUT_LIST) }
        }
        if (layout != com.dashwise.Prefs.AUTO_LAYOUT_LIST) {
            val tileSize by vm.autoTileSize.collectAsStateWithLifecycle()
            Spacer(Modifier.height(12.dp))
            Text(t("Tile size"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(t("Normal"), t("Bigger"), t("Biggest")).forEachIndexed { i, label ->
                    ChoiceChip(label, tileSize == i, enabled = !locked) { vm.setAutoTileSize(i) }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                t("Bigger tiles have bigger icons; Android Auto keeps the text size. On small car screens you may need to scroll to the last tiles."),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
        }
        Spacer(Modifier.height(8.dp))
        Toggle(t("Warnings on the car screen"), alerts, !locked) { vm.setAutoAlerts(it) }
        Text(
            t("A full-screen warning when the engine runs hot or the battery stops charging. Each problem shows once, until you tap OK."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
        Spacer(Modifier.height(12.dp))
        AutoPreview(vm, list = layout == com.dashwise.Prefs.AUTO_LAYOUT_LIST)
        Spacer(Modifier.height(12.dp))
        AutoTilesSetting(vm, enabled = !locked)
    }
    DashboardCard(vm, enabled = !locked)
}

/** The full-screen car dashboard: live preview (tap a part of it to change it) and the same choices as chips. */
@Composable
private fun DashboardCard(vm: DriveViewModel, enabled: Boolean) {
    val slots by vm.dashSlots.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val supported by vm.supported.collectAsStateWithLifecycle()
    val session by vm.sessionState.collectAsStateWithLifecycle()
    val log by vm.logState.collectAsStateWithLifecycle()
    val live = session is com.dashwise.elm.ObdSession.State.Ready
    val labels = catalog.associate { it.id to it.label }
    var editing by remember { mutableStateOf<Int?>(null) }
    fun slotName(i: Int) = when (i) {
        com.dashwise.auto.DashModel.LEFT -> t("Left gauge")
        com.dashwise.auto.DashModel.BIG -> t("Big gauge")
        com.dashwise.auto.DashModel.RIGHT -> t("Right gauge")
        else -> t("Value %1\$s", i - com.dashwise.auto.DashModel.RIGHT)
    }

    val frames = remember { vm.dashPreview() }
    var frame by remember { mutableStateOf(frames.next().first) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            try {
                launch { vm.dashSlots.collect { vm.setDashPreviewWants(it) } }
                while (true) {
                    val (next, moving) = frames.next()
                    frame = next
                    delay(if (moving) com.dashwise.auto.DashFrames.FRAME_MS else com.dashwise.auto.DashFrames.IDLE_MS)
                }
            } finally {
                vm.setDashPreviewWants(emptyList())
            }
        }
    }

    SectionCard(
        title = "DashWise Dash",
        subtitle = t("The full-screen dashboard on the car screen. Tap a gauge or a value in the preview to change it. Android Auto pauses Google Maps' directions while the dashboard is open."),
    ) {
        Text(
            if (live) t("Live – what the car screen shows") else t("Connect to the car to see your own values"),
            style = MaterialTheme.typography.labelMedium, color = if (live) Palette.Ok else Palette.TextDim,
        )
        Spacer(Modifier.height(8.dp))
        DashboardPreview({ frame }, log.recording, onSlot = if (enabled) { i -> editing = i } else null)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("Dashboard"), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            SmallTextButton(t("Default"), vm::resetDashSlots, color = Palette.TextDim, enabled = enabled)
        }
        Spacer(Modifier.height(6.dp))
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            slots.forEachIndexed { i, id -> ChoiceChip("${slotName(i)}: ${labels[id] ?: id}", false, enabled = enabled) { editing = i } }
        }
    }

    editing?.takeIf { it in slots.indices }?.let { index ->
        val entries = remember(catalog, supported, slots) { com.dashwise.ui.live.pickEntries(catalog, vm::isSupported, slots.toSet()) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(slotName(index)) },
            text = {
                com.dashwise.ui.live.SignalPicker(entries, slots[index], { id -> vm.setDashSlot(index, id); editing = null })
            },
            confirmButton = { SmallTextButton(t("Close"), { editing = null }) },
            containerColor = Palette.CardHigh,
        )
    }
}

/**
 * Preview of the car screen in the chosen layout, drawn from the same items the car gets (live values
 * when connected, dashes otherwise). Android Auto lays out the real screen itself.
 */
@Composable
private fun AutoPreview(vm: DriveViewModel, list: Boolean) {
    val session by vm.sessionState.collectAsStateWithLifecycle()
    val live = session is com.dashwise.elm.ObdSession.State.Ready
    val autoTiles by vm.autoTiles.collectAsStateWithLifecycle()
    val warm by vm.warmUp.collectAsStateWithLifecycle()
    var tick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(live) {
        while (live) {
            kotlinx.coroutines.delay(1_500)
            tick++
        }
    }
    val tileSize by vm.autoTileSize.collectAsStateWithLifecycle()
    val tileCount by vm.autoTileCount.collectAsStateWithLifecycle()
    val shown = remember(autoTiles, live, tick, list, warm, tileSize, tileCount) { vm.previewScreen() }
    Text(
        if (live) t("Live – what the car screen shows") else t("Connect to the car to see your own values"),
        style = MaterialTheme.typography.labelMedium, color = if (live) Palette.Ok else Palette.TextDim,
    )
    Spacer(Modifier.height(8.dp))
    CarScreenPreview(shown)
    Spacer(Modifier.height(4.dp))
    Text(
        t("Tap a value on the car screen for details. Each car draws the screen a little differently."),
        style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
    )
}

/** How many values the Android Auto screen shows, and which. */
@Composable
private fun AutoTilesSetting(vm: DriveViewModel, enabled: Boolean) {
    val allTiles by vm.autoTiles.collectAsStateWithLifecycle()
    val count by vm.autoTileCount.collectAsStateWithLifecycle()
    val tiles = allTiles.take(count)
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val supported by vm.supported.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Int?>(null) }
    val labels = catalog.associate { it.id to it.label }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(t("Android Auto tiles"), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        SmallTextButton(t("Default"), vm::resetAutoTiles, color = Palette.TextDim, enabled = enabled)
    }
    Spacer(Modifier.height(6.dp))
    Text(t("Number of tiles"), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        com.dashwise.auto.CarTiles.COUNTS.forEach { n -> ChoiceChip(n.toString(), count == n, enabled = enabled) { vm.setAutoTileCount(n) } }
    }
    Spacer(Modifier.height(4.dp))
    Text(
        t("Most car screens show four or five tiles per row: pick 5 or 10 to fill whole rows. The car may show fewer if it allows fewer."),
        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
    )
    Spacer(Modifier.height(8.dp))
    tiles.chunked(3).forEachIndexed { row, chunk ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp).horizontalScroll(rememberScrollState())) {
            chunk.forEachIndexed { col, id ->
                val index = row * 3 + col
                ChoiceChip("${index + 1}. ${labels[id] ?: id}", false, enabled = enabled) { editing = index }
            }
        }
    }

    editing?.let { index ->
        val entries = remember(catalog, supported, allTiles) { com.dashwise.ui.live.pickEntries(catalog, vm::isSupported, tiles.toSet()) }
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
