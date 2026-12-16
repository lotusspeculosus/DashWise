package com.dashwise.ui.car

import com.dashwise.i18n.t

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.ble.BleTransport
import com.dashwise.cloud.CloudSync
import com.dashwise.drive.Health
import com.dashwise.drive.TripSummary
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.ui.cloud.lastSession
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.ScreenTitle
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.Stat
import com.dashwise.ui.container
import com.dashwise.ui.drive.DriveViewModel
import com.dashwise.ui.drive.LocalDriving
import com.dashwise.ui.drive.LockedNotice
import com.dashwise.ui.drive.TripSummaryDialog
import com.dashwise.ui.settings.SettingsPage
import com.dashwise.ui.theme.Dimens
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class CarHomeViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val link = c.transport.state
    val session = c.session.state
    val readings = c.live.readings
    val supported = c.live.supported
    val health = c.drive.health
    val trips = c.activeTrips
    val trip = c.drive.trip
    val cloudItems = c.cloud.items
    val cloudEmail = c.cloud.email
    val lastName: String? get() = c.prefs.lastName
    val lastAddress: String? get() = c.prefs.lastAddress
    val obdHeader: String get() = c.session.viaLabel

    private val _dtcs = MutableStateFlow<String?>(null)
    val dtcs: StateFlow<String?> = _dtcs.asStateFlow()

    fun connect() {
        val address = c.prefs.lastAddress ?: return
        c.connect(address, c.prefs.lastName)
    }

    fun disconnect() = c.disconnect()

    fun readDtcs() {
        _dtcs.value = "Reading…"
        viewModelScope.launch {
            _dtcs.value = try {
                val result = c.session.readDtcs()
                val codes = result.values.flatten().distinct()
                if (codes.isEmpty()) t("No stored trouble codes.") else codes.joinToString(", ")
            } catch (e: ObdException) {
                t("Could not read codes: %1\$s", e.message)
            }
        }
    }

    fun closeDtcs() {
        _dtcs.value = null
    }
}

/**
 * Home screen: is the adapter connected, how is the car doing, how was the last drive, and did it
 * reach the cloud. Every setting lives in the Settings tab.
 */
@Composable
fun CarScreen(
    onOpenLive: () -> Unit,
    onOpenSettings: (SettingsPage) -> Unit,
    vm: CarHomeViewModel = viewModel(),
) {
    val wide = LocalConfiguration.current.screenWidthDp >= 700
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(Dimens.Gap),
    ) {
        ScreenTitle(t("Your car"), t("Health, last drive and connection at a glance"))
        LockedNotice()
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                    ConnectionCard(vm, onOpenLive, onOpenSettings)
                    HealthCard(vm, onOpenSettings)
                    com.dashwise.ui.settings.MaintenanceSummary({ onOpenSettings(SettingsPage.MAINTENANCE) })
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                    LastTripCard(vm)
                    QuickLinks(vm, onOpenSettings)
                }
            }
        } else {
            ConnectionCard(vm, onOpenLive, onOpenSettings)
            HealthCard(vm, onOpenSettings)
            com.dashwise.ui.settings.MaintenanceSummary({ onOpenSettings(SettingsPage.MAINTENANCE) })
            LastTripCard(vm)
            QuickLinks(vm, onOpenSettings)
        }
        Spacer(Modifier.height(8.dp))
    }

    val dtcs by vm.dtcs.collectAsStateWithLifecycle()
    dtcs?.let { text ->
        AlertDialog(
            onDismissRequest = vm::closeDtcs,
            title = { Text(t("Stored trouble codes")) },
            text = {
                Column {
                    Text(text, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(12.dp))
                    Text(t("Clearing codes (mode 04) is blocked by the safety whitelist."), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                }
            },
            confirmButton = { SmallTextButton(t("Close"), vm::closeDtcs) },
            containerColor = Palette.CardHigh,
        )
    }
}

// ---- connection --------------------------------------------------------------------------------

@Composable
private fun ConnectionCard(vm: CarHomeViewModel, onOpenLive: () -> Unit, onOpenSettings: (SettingsPage) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val connVm: com.dashwise.ui.connect.ConnectViewModel = viewModel()
    var permitted by remember { mutableStateOf(com.dashwise.ui.connect.hasBluetoothPermissions(context)) }
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { permitted = com.dashwise.ui.connect.hasBluetoothPermissions(context) }
    // When the app opens: connect to the last adapter by itself (if auto-connect is on).
    androidx.compose.runtime.LaunchedEffect(permitted) {
        if (permitted && connVm.bluetoothOn) connVm.maybeAutoConnect()
    }
    val link by vm.link.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val locked = LocalDriving.current
    val ready = link is BleTransport.LinkState.Ready && session is ObdSession.State.Ready
    val adapterName = com.dashwise.ble.AdapterNames.display(vm.lastName) ?: t("your adapter")

    val (headline, detail, color) = when {
        ready -> Triple("Connected", t("Live data from the engine via %1\$s", vm.obdHeader), Palette.Ok)
        link is BleTransport.LinkState.Idle -> Triple(t("Not connected"), if (vm.lastAddress != null) t("Plug in %1\$s and switch the ignition on", adapterName) else t("No adapter set up yet"), Palette.TextDim)
        link is BleTransport.LinkState.Ready && session is ObdSession.State.InitFailed -> Triple(
            t("Engine not answering"),
            if ((session as ObdSession.State.InitFailed).adapterRejected) t("The adapter rejects commands. Details are on the phone.")
            else if ((session as ObdSession.State.InitFailed).ecuAnswered) t("The engine answered but refused standard OBD – see Settings → Connection")
            else t("Switch the ignition on – the app keeps trying"),
            Palette.Warn,
        )
        link is BleTransport.LinkState.Waiting -> Triple(t("Looking for %1\$s", adapterName), t("Next try in %1\$s s", (link as BleTransport.LinkState.Waiting).retryInMs / 1000), Palette.Warn)
        else -> Triple("Connecting…", t("Talking to %1\$s", adapterName), Palette.Warn)
    }

    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp).clip(RoundedCornerShape(8.dp)).background(color))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(headline, style = MaterialTheme.typography.headlineSmall, color = color)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                !permitted -> BigButton(t("Allow Bluetooth"), { permissionLauncher.launch(com.dashwise.ui.connect.requiredPermissions()) })
                ready -> {
                    BigButton(t("Open Live"), onOpenLive)
                    GhostButton(t("Disconnect"), vm::disconnect, color = Palette.Alarm, enabled = !locked)
                }
                link is BleTransport.LinkState.Idle && vm.lastAddress != null ->
                    BigButton(t("Connect to %1\$s", adapterName), vm::connect, enabled = !locked)
                link is BleTransport.LinkState.Idle ->
                    BigButton(t("Find your adapter"), { onOpenSettings(SettingsPage.CONNECTION) }, enabled = !locked)
                else -> GhostButton(t("Stop"), vm::disconnect, color = Palette.Alarm, enabled = !locked)
            }
        }
    }
}

// ---- health ------------------------------------------------------------------------------------

@Composable
private fun HealthCard(vm: CarHomeViewModel, onOpenSettings: (SettingsPage) -> Unit) {
    val readings by vm.readings.collectAsStateWithLifecycle()
    val liveHealth by vm.health.collectAsStateWithLifecycle()
    val trips by vm.trips.collectAsStateWithLifecycle()
    val link by vm.link.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val ready = link is BleTransport.LinkState.Ready && session is ObdSession.State.Ready
    val locked = LocalDriving.current
    // The car check from this drive, else the one saved with the last trip.
    val health: Health? = liveHealth ?: trips.firstOrNull()?.health
    val now = System.currentTimeMillis()

    SectionCard(title = t("Car health"), subtitle = if (liveHealth != null) t("From this engine start") else if (health != null) t("From your last drive") else t("Measured every time the engine starts")) {
        // Battery: from this start, else from the most recent drive that measured it.
        // The ECU's own voltage (PID 42) when the car has it – the adapter's reading is lower under load.
        val liveV = (readings[com.dashwise.obd.Signals.ECU_VOLTAGE_ID] ?: readings["battery"])?.takeIf { now - it.updatedAt < 20_000 }?.value
        val measured = trips.firstOrNull { it.health.restV != null || it.health.crankV != null }
        val bat: Health? = liveHealth?.takeIf { it.restV != null || it.crankV != null } ?: measured?.health
        val batteryText = buildList {
            liveV?.let { add(String.format(Locale.ROOT, t("%.1f V now"), it)) }
            bat?.let { b -> b.restV?.let { add(String.format(Locale.ROOT, if (b.restIgnitionOn) t("ignition on %.1f V") else t("rest %.1f V"), it)) } }
            bat?.crankV?.let { add(String.format(Locale.ROOT, t("cranking %.1f V"), it)) }
        }.joinToString(" · ").ifEmpty { "—" } +
            if (bat != null && bat !== liveHealth && measured != null) " · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(measured.start)) else ""
        val batteryWeak = (bat?.restV?.let { com.dashwise.drive.BatteryCheck.restWeak(it, bat.restIgnitionOn) } == true) ||
            (bat?.crankV?.let { it < 9.6 } == true)
        HealthRow(
            "Battery", batteryText,
            when {
                bat == null && liveV == null -> null // nothing measured: no verdict
                batteryWeak -> t("Weak – have it tested") to Palette.Warn
                else -> "OK" to Palette.Ok
            },
        )

        // Trouble codes
        val codes = health?.dtcs
        HealthRow(
            t("Trouble codes"),
            when {
                codes == null -> t("Read at engine start")
                codes.isEmpty() -> t("None stored") + if (health.mil == true) t(" · warning light on") else ""
                else -> codes.joinToString(", ")
            },
            when {
                codes == null -> null
                codes.isEmpty() && health.mil != true -> "OK" to Palette.Ok
                else -> "Check" to Palette.Alarm
            },
        )

        // Long-term fuel trim, average over the last 5 trips with a warm engine
        val ltft = trips.mapNotNull { it.avgLtftWarm }.take(5)
        val avg = if (ltft.isNotEmpty()) ltft.average() else null
        HealthRow(
            t("Fuel trim (long-term)"),
            avg?.let { String.format(Locale.ROOT, "%+.1f %%", it) + " · " + if (ltft.size == 1) t("last trip") else t("last %1\$s trips", ltft.size) } ?: t("After the first warm drive"),
            when {
                avg == null -> null
                abs(avg) > 10 -> "High" to Palette.Alarm
                abs(avg) > 5 -> t("Slightly high") to Palette.Warn
                else -> "OK" to Palette.Ok
            },
        )

        health?.problems?.takeIf { it.isNotEmpty() }?.let { problems ->
            Spacer(Modifier.height(6.dp))
            problems.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, color = Palette.Warn) }
        }
        if (ready) {
            Spacer(Modifier.height(6.dp))
            Row {
                SmallTextButton(t("Read trouble codes now"), vm::readDtcs, enabled = !locked)
                SmallTextButton(t("Diagnosis ›"), { onOpenSettings(SettingsPage.DIAGNOSIS) })
            }
        }
    }
}

@Composable
private fun HealthRow(label: String, value: String, status: Pair<String, Color>?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            Text(value, style = MaterialTheme.typography.bodyLarge, color = Palette.Text)
        }
        status?.let { (text, color) ->
            Text(
                text,
                Modifier.clip(RoundedCornerShape(10.dp)).background(color.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelLarge, color = color,
            )
        }
    }
}

// ---- last trip ---------------------------------------------------------------------------------

@Composable
private fun LastTripCard(vm: CarHomeViewModel) {
    val trips by vm.trips.collectAsStateWithLifecycle()
    val live by vm.trip.collectAsStateWithLifecycle()
    val cloudItems by vm.cloudItems.collectAsStateWithLifecycle()
    val driveVm: DriveViewModel = viewModel()
    var open by remember { mutableStateOf<TripSummary?>(null) }
    val last = trips.firstOrNull()

    SectionCard(title = if (live != null) t("Driving now") else t("Last drive"), subtitle = if (live == null && last != null) t("Tap for details") else null) {
        when {
            live != null -> {
                val t = live!!
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Stat(t("Distance"), String.format(Locale.ROOT, t("%.1f km"), t.distanceKm))
                    Stat(t("Time"), clock(t.durationS))
                    t.maxSpeed?.let { Stat(t("Top speed"), String.format(Locale.ROOT, t("%.0f km/h"), it)) }
                }
            }
            last == null -> Text(t("No drives yet. They are recorded automatically while the adapter is connected and the engine runs."), color = Palette.TextDim)
            else -> Column(Modifier.fillMaxWidth().clickable { open = last }) {
                Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(last.start)), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Stat(t("Distance"), String.format(Locale.ROOT, t("%.1f km"), last.distanceKm))
                    Stat(t("Time"), clock(last.durationS))
                    last.avgSpeed?.let { Stat(t("Average"), String.format(Locale.ROOT, t("%.0f km/h"), it)) }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    last.maxCoolant?.let { Stat(t("Max coolant"), String.format(Locale.ROOT, "%.0f °C", it)) }
                    last.maxOil?.let { Stat(t("Max oil"), String.format(Locale.ROOT, "%.0f °C", it)) }
                    last.maxBoost?.let { Stat(t("Max boost"), String.format(Locale.ROOT, t("%.2f bar"), it)) }
                }
                if (last.fuelUsedL != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                        last.avgL100?.let { Stat(t("Economy"), String.format(Locale.ROOT, t("%.1f L/100 km"), it)) }
                        Stat(t("Fuel"), String.format(Locale.ROOT, "%.2f L", last.fuelUsedL))
                        last.fuelCost?.let { Stat(t("Cost"), com.dashwise.ui.components.money(it)) }
                    }
                }
                if (last.warnings.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    last.warnings.take(3).forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, color = Palette.Warn) }
                }
            }
        }
    }

    open?.let { t ->
        val item = cloudItems[driveVm.tripFile(t).absolutePath]
        TripSummaryDialog(t, uploaded = item?.let { it.status == CloudSync.Status.DONE }, onDismiss = { open = null })
    }
}

// ---- cloud + car summary -----------------------------------------------------------------------

@Composable
private fun QuickLinks(vm: CarHomeViewModel, onOpenSettings: (SettingsPage) -> Unit) {
    val items by vm.cloudItems.collectAsStateWithLifecycle()
    val email by vm.cloudEmail.collectAsStateWithLifecycle()
    val supported by vm.supported.collectAsStateWithLifecycle()
    val last = lastSession(items.values)
    val (cloudText, cloudColor) = when {
        last == null -> t("No drive uploaded yet") to Palette.TextDim
        last.any { it.status == CloudSync.Status.ERROR } -> t("Last drive: upload failed") to Palette.Alarm
        last.any { it.status == CloudSync.Status.PENDING || it.status == CloudSync.Status.UPLOADING } -> t("Last drive: waiting to upload") to Palette.Warn
        else -> t("Last drive uploaded ✓") to Palette.Ok
    }
    SectionCard {
        LinkRow(t("Cloud backup"), cloudText + if (email.isNotEmpty()) " · $email" else "", cloudColor) { onOpenSettings(SettingsPage.CLOUD) }
        LinkRow(
            t("What your car supports"),
            supported?.let { t("%1\$s standard values reported", it.size) } ?: t("Read the first time you connect"),
            Palette.TextDim,
        ) { onOpenSettings(SettingsPage.YOUR_CAR) }
    }
}

@Composable
private fun LinkRow(title: String, value: String, valueColor: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).heightIn(min = 60.dp).padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor)
        }
        Text("›", style = MaterialTheme.typography.headlineSmall, color = Palette.TextFaint)
    }
}

private fun clock(seconds: Long): String =
    if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
