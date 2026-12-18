package com.dashwise.ui.connect

import com.dashwise.i18n.t

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.DebugLog
import com.dashwise.Share
import com.dashwise.ble.BleTransport
import com.dashwise.ble.FoundDevice
import com.dashwise.data.KnownDeviceEntity
import com.dashwise.elm.ObdSession
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.ScreenTitle
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.Stat
import com.dashwise.ui.components.TwoPane
import com.dashwise.ui.container
import com.dashwise.ui.drive.DriveViewModel
import com.dashwise.ui.drive.DrivingSettingsCard
import com.dashwise.ui.drive.LocalDriving
import com.dashwise.ui.drive.LockedNotice
import com.dashwise.ui.theme.Dimens
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

fun requiredPermissions(): Array<String> = buildList {
    if (Build.VERSION.SDK_INT >= 31) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

/** Bluetooth permissions only (notifications are optional). */
fun hasBluetoothPermissions(context: Context): Boolean = requiredPermissions()
    .filter { it != Manifest.permission.POST_NOTIFICATIONS }
    .all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

class ConnectViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container

    val link = c.transport.state
    val session = c.session.state
    val traffic = c.session.traffic
    val known: StateFlow<List<KnownDeviceEntity>> =
        c.db.deviceDao().all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _devices = MutableStateFlow<List<FoundDevice>>(emptyList())
    val devices: StateFlow<List<FoundDevice>> = _devices.asStateFlow()
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    private val _autoConnect = MutableStateFlow(c.prefs.autoConnect)
    val autoConnect: StateFlow<Boolean> = _autoConnect.asStateFlow()

    private var scanJob: Job? = null
    private var triedAuto = false

    val bluetoothOn: Boolean get() = c.bleScanner.isBluetoothOn
    val simulatorAllowed: Boolean get() = c.transport.simulatorAllowed

    fun maybeAutoConnect() {
        if (triedAuto) return
        triedAuto = true
        val address = c.prefs.lastAddress ?: return
        if (c.prefs.autoConnect && c.transport.state.value is BleTransport.LinkState.Idle &&
            hasBluetoothPermissions(getApplication()) && bluetoothOn
        ) {
            c.connect(address, c.prefs.lastName)
        }
    }

    fun scan() {
        scanJob?.cancel()
        _devices.value = emptyList()
        _error.value = null
        _scanning.value = true
        scanJob = viewModelScope.launch {
            withTimeoutOrNull(12_000) {
                c.bleScanner.scan()
                    .catch { _error.value = it.message }
                    .collect { d ->
                        _devices.update { list ->
                            (list.filterNot { it.address == d.address } + d)
                                .sortedWith(compareByDescending<FoundDevice> { it.likelyObd }.thenByDescending { it.name != null }.thenByDescending { it.rssi })
                        }
                    }
            }
            _scanning.value = false
            val found = _devices.value
            com.dashwise.DebugLog.log(
                "BLESCAN",
                t("%1\$s devices, %2\$s unnamed; named: ", found.size, found.count { it.name == null }) +
                    found.filter { it.name != null }.joinToString { "${it.name} (${it.rssi} dBm${if (it.likelyObd) ", OBD" else ""})" },
            )
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        _scanning.value = false
    }

    fun connect(address: String, name: String?) {
        stopScan()
        c.connect(address, name)
    }

    fun disconnect() = c.disconnect()
    fun reinit() = c.session.reinitialize()

    private val _paired = MutableStateFlow<List<FoundDevice>>(emptyList())
    /** Paired classic-Bluetooth adapters (refreshed when the screen opens or after pairing). */
    val paired: StateFlow<List<FoundDevice>> = _paired.asStateFlow()
    fun refreshPaired() {
        _paired.value = c.bleScanner.pairedClassic()
    }

    fun setAutoConnect(v: Boolean) {
        c.prefs.autoConnect = v
        _autoConnect.value = v
    }

    private val _parkAfter = MutableStateFlow(c.prefs.parkAfterSec)
    val parkAfter: StateFlow<Int> = _parkAfter.asStateFlow()

    fun setParkAfter(sec: Int) {
        c.prefs.parkAfterSec = sec
        _parkAfter.value = sec
    }

    private val _boostFirst = MutableStateFlow(c.prefs.boostFirst)
    val boostFirst: StateFlow<Boolean> = _boostFirst.asStateFlow()

    fun setBoostFirst(v: Boolean) {
        c.prefs.boostFirst = v
        c.live.boostFirst = v
        _boostFirst.value = v
    }
}

/** "Disconnect when parked" choices, in seconds (0 = never). */
private val PARK_CHOICES = listOf(0, 30, 120, 300)

/** Settings → Connection: permissions, connection details, adapters nearby, known adapters. */
@Composable
fun ConnectionSettings(vm: ConnectViewModel = viewModel()) {
    val context = LocalContext.current
    var showUnnamed by remember { mutableStateOf(false) }
    var showNotObd by remember { mutableStateOf(false) }
    val locked = LocalDriving.current
    var permitted by remember { mutableStateOf(hasBluetoothPermissions(context)) }
    var btOn by remember { mutableStateOf(vm.bluetoothOn) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = hasBluetoothPermissions(context)
        btOn = vm.bluetoothOn
    }
    val enableLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        btOn = vm.bluetoothOn
    }

    val link by vm.link.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val devices by vm.devices.collectAsStateWithLifecycle()
    val known by vm.known.collectAsStateWithLifecycle()
    val scanning by vm.scanning.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val autoConnect by vm.autoConnect.collectAsStateWithLifecycle()

    if (!permitted) {
        SectionCard(title = t("Bluetooth permission needed"), subtitle = t("Used to find and talk to the OBD adapter. Location is never used.")) {
            BigButton(t("Grant permissions"), { permissionLauncher.launch(requiredPermissions()) }, Modifier.fillMaxWidth())
        }
    } else if (!btOn) {
        SectionCard(title = t("Bluetooth is off")) {
            BigButton(t("Turn Bluetooth on"), { enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }, Modifier.fillMaxWidth())
        }
    }

    StatusCard(link, session, onDisconnect = vm::disconnect, onReinit = vm::reinit)

    SectionCard(
        title = t("Adapters nearby"),
        subtitle = if (scanning) "Scanning…" else t("Plug the adapter in and switch the ignition on"),
        trailing = {
            if (scanning) {
                CircularProgressIndicator(Modifier.size(24.dp), color = Palette.Accent, strokeWidth = 3.dp)
                Spacer(Modifier.width(12.dp))
                SmallTextButton(t("Stop"), vm::stopScan)
            } else {
                BigButton(t("Scan"), { vm.scan() }, enabled = permitted && btOn && !locked)
            }
        },
    ) {
        if (vm.simulatorAllowed) {
            DeviceRow(
                com.dashwise.sim.Simulator.NAME,
                t("Test build only · a pretend car with moving values · nothing is uploaded or saved as a trip"),
                highlight = false, enabled = !locked,
            ) { vm.connect(com.dashwise.sim.Simulator.ADDRESS, com.dashwise.sim.Simulator.NAME) }
        }
        error?.let { Text(it, color = Palette.Alarm, style = MaterialTheme.typography.bodyMedium) }
        if (devices.isEmpty() && !scanning) {
            Text(t("No devices yet. Tap Scan."), color = Palette.TextDim)
        }
        // Most nearby BLE devices (phones, watches, TVs, beacons) have no name. The adapter
        // advertises one (e.g. "Vlink", "OBDII", "ELM327"), so unnamed devices are hidden by default.
        val adapters = devices.filter { it.likelyObd }
        val notObd = devices.filter { !it.likelyObd && com.dashwise.ble.AdapterNames.knownNotObd(it.name) }
        val named = devices.filter { !it.likelyObd && it.name != null && it !in notObd }
        val unnamed = devices.filter { !it.likelyObd && it.name == null }
        if (adapters.isNotEmpty()) {
            Text(t("OBD adapter"), style = MaterialTheme.typography.labelMedium, color = Palette.Accent)
            adapters.forEach { d ->
                DeviceRow(com.dashwise.ble.AdapterNames.display(d.name) ?: t("OBD adapter"), t("%1\$s · signal %2\$s dBm · tap to connect", d.address, d.rssi), highlight = true, enabled = !locked) { vm.connect(d.address, d.name) }
            }
        } else if (devices.isNotEmpty()) {
            Text(
                t("No adapter recognised yet. Plug the adapter into the OBD port and switch the ignition on, then tap Scan again. If yours has an unusual name, look under Other devices."),
                style = MaterialTheme.typography.bodyMedium, color = Palette.Warn,
            )
        }
        if (named.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(t("Other devices"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            named.forEach { d ->
                DeviceRow(com.dashwise.ble.AdapterNames.display(d.name) ?: "", "${d.address} · ${d.rssi} dBm", highlight = false, enabled = !locked) { vm.connect(d.address, d.name) }
            }
        }
        if (notObd.isNotEmpty()) {
            // Watches, headphones, GPS lap timers …: hidden by default, a user once picked one by mistake.
            Spacer(Modifier.height(4.dp))
            SmallTextButton(
                if (showNotObd) t("Hide %1\$s devices that are not OBD adapters", notObd.size) else t("Show %1\$s devices that are not OBD adapters", notObd.size),
                { showNotObd = !showNotObd }, color = Palette.TextDim,
            )
            if (showNotObd) {
                notObd.forEach { d ->
                    DeviceRow(com.dashwise.ble.AdapterNames.display(d.name) ?: "", d.address + t(" · not an OBD adapter"), highlight = false, enabled = !locked) { vm.connect(d.address, d.name) }
                }
            }
        }
        if (unnamed.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            SmallTextButton(
                if (showUnnamed) t("Hide %1\$s unnamed devices", unnamed.size) else t("Show %1\$s unnamed devices", unnamed.size),
                { showUnnamed = !showUnnamed }, color = Palette.TextDim,
            )
            if (showUnnamed) {
                unnamed.forEach { d ->
                    DeviceRow(t("Unnamed device"), "${d.address} · ${d.rssi} dBm", highlight = false, enabled = !locked) { vm.connect(d.address, d.name) }
                }
            }
        }
    }

    // Classic-Bluetooth adapters: paired once in Android's settings, then listed here.
    val paired by vm.paired.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(permitted, btOn) { if (permitted) vm.refreshPaired() }
    androidx.lifecycle.compose.LifecycleResumeEffect(permitted) {
        if (permitted) vm.refreshPaired()
        onPauseOrDispose { }
    }
    SectionCard(
        title = t("Paired adapters (classic Bluetooth)"),
        subtitle = t("Most cheap ELM327 adapters use classic Bluetooth. Pair them once in Android's Bluetooth settings ") +
            t("(the PIN is usually 1234 or 0000), then pick them here."),
    ) {
        if (!permitted) {
            Text(t("Allow Bluetooth above first."), color = Palette.TextDim)
        } else if (paired.isEmpty()) {
            Text(t("No paired classic-Bluetooth devices."), color = Palette.TextDim)
        } else {
            paired.forEach { d ->
                DeviceRow(
                    com.dashwise.ble.AdapterNames.display(d.name) ?: t("Paired device"),
                    d.address + when {
                        d.likelyObd -> t(" · looks like an OBD adapter · tap to connect")
                        com.dashwise.ble.AdapterNames.knownNotObd(d.name) -> t(" · not an OBD adapter")
                        else -> t(" · tap to connect")
                    },
                    highlight = d.likelyObd, enabled = !locked,
                ) { vm.connect(d.address, d.name) }
            }
        }
        SmallTextButton(t("Open Bluetooth settings to pair"), {
            try {
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
            } catch (e: android.content.ActivityNotFoundException) {
            }
        })
    }

    if (known.isNotEmpty()) {
        SectionCard(title = t("Known adapters")) {
            known.forEach { k ->
                DeviceRow(com.dashwise.ble.AdapterNames.display(k.name) ?: "Adapter", k.address + if (com.dashwise.ble.AdapterNames.knownNotObd(k.name)) t(" · not an OBD adapter") else "", highlight = false, enabled = !locked, onClick = { vm.connect(k.address, k.name) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("Auto-connect on start"), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = autoConnect, onCheckedChange = vm::setAutoConnect, enabled = !locked,
                    colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
                )
            }
            val parkAfter by vm.parkAfter.collectAsStateWithLifecycle()
            Spacer(Modifier.height(12.dp))
            Text(t("Disconnect when parked"), style = MaterialTheme.typography.bodyLarge)
            Text(
                t("After the engine is switched off, DashWise lets go of the adapter so it can sleep instead of draining the car battery."),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
            Spacer(Modifier.height(8.dp))
            com.dashwise.ui.components.Segmented(
                PARK_CHOICES.map { sec ->
                    when {
                        sec == 0 -> t("Off")
                        sec < 60 -> t("%1\$s s", sec)
                        else -> t("%1\$s min", sec / 60)
                    }
                },
                selected = PARK_CHOICES.indexOf(parkAfter).coerceAtLeast(0),
                onSelect = { i -> if (!locked) vm.setParkAfter(PARK_CHOICES[i]) },
            )
            val boostFirst by vm.boostFirst.collectAsStateWithLifecycle()
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("Boost first"), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = boostFirst, onCheckedChange = vm::setBoostFirst, enabled = !locked,
                    colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
                )
            }
            Text(
                t("Reads boost between the other values: about 5 times a second instead of 1.5. The other values update a little slower."),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
        }
    }
}

/** Settings → Advanced: what the app sends to the adapter and what comes back, plus the debug log. */
@Composable
fun AdapterTrafficCard(vm: ConnectViewModel = viewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var logSize by remember { mutableLongStateOf(0L) }
    var confirmClear by remember { mutableStateOf(false) }
    val locked = LocalDriving.current
    val traffic by vm.traffic.collectAsStateWithLifecycle()
    LaunchedEffect(traffic.size / 20) { logSize = withContext(Dispatchers.IO) { DebugLog.sizeBytes() } }

    SectionCard(
        title = t("Adapter traffic"),
        subtitle = t("Read-only whitelist (01, 03, 09, 22 + safe AT) · also saved to the debug log (%1\$s KB)", logSize / 1024),
        trailing = {
            SmallTextButton(t("Share log"), {
                scope.launch {
                    val files = withContext(Dispatchers.IO) { DebugLog.filesForSharing() }
                    if (files.isEmpty()) {
                        Toast.makeText(context, t("The debug log is empty"), Toast.LENGTH_SHORT).show()
                    } else {
                        Share.files(context, files, t("DashWise debug log"))
                    }
                }
            })
            SmallTextButton(t("Clear"), { confirmClear = true }, color = Palette.TextDim, enabled = !locked)
        },
    ) {
        val listState = rememberLazyListState()
        LaunchedEffect(traffic.size) { if (traffic.isNotEmpty()) listState.scrollToItem(traffic.size - 1) }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().height(380.dp).clip(RoundedCornerShape(14.dp)).background(Palette.Background).padding(12.dp),
        ) {
            if (traffic.isEmpty()) {
                item {
                    Text(
                        t("Commands and replies appear here once connected. If something goes wrong, ") +
                            t("tap Share log afterwards: the file keeps everything, including crashes."),
                        color = Palette.TextFaint, style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(traffic) { line ->
                Text(
                    line,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = when {
                        line.startsWith(">") -> Palette.Accent
                        line.startsWith("BLOCKED") -> Palette.Alarm
                        else -> Palette.TextDim
                    },
                )
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Palette.CardHigh,
            title = { Text(t("Clear the debug log?")) },
            text = { Text(t("Deletes the saved log file on this phone. Share it first if you still need it.")) },
            confirmButton = {
                SmallTextButton(t("Clear"), {
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) { DebugLog.clear() }
                        logSize = 0
                    }
                }, color = Palette.Alarm)
            },
            dismissButton = { SmallTextButton(t("Cancel"), { confirmClear = false }, color = Palette.TextDim) },
        )
    }
}

@Composable
private fun StatusCard(link: BleTransport.LinkState, liveSession: ObdSession.State, onDisconnect: () -> Unit, onReinit: () -> Unit) {
    val container = (LocalContext.current.applicationContext as com.dashwise.ObdApp).container
    val obd = container.session
    // Read on each recomposition; it changes together with the link state (Idle after giving up).
    val stoppedAfterRetries = link is BleTransport.LinkState.Idle && container.transport.stoppedAfterRetries
    val parkedAt by container.parking.parkedAt.collectAsStateWithLifecycle()
    val parked = link is BleTransport.LinkState.Idle && parkedAt != null
    // After a failed init the session retries every few seconds; keep the last failure (and its
    // report button) on screen during those retries instead of flipping back and forth.
    var lastFail by remember { mutableStateOf<ObdSession.State.InitFailed?>(null) }
    LaunchedEffect(liveSession, link is BleTransport.LinkState.Ready) {
        when {
            liveSession is ObdSession.State.InitFailed -> lastFail = liveSession
            liveSession !is ObdSession.State.Initializing || link !is BleTransport.LinkState.Ready -> lastFail = null
        }
    }
    val session: ObdSession.State = lastFail?.takeIf { liveSession is ObdSession.State.Initializing } ?: liveSession
    val (headline, detail, color) = when (link) {
        is BleTransport.LinkState.Idle -> Triple(
            t("Not connected"),
            if (parked) t("Parked: disconnected so the adapter can sleep. Starting Android Auto or opening DashWise connects again.")
            else if (stoppedAfterRetries) t("Stopped looking for the adapter after 30 minutes to save battery.")
            else t("Pick an adapter below."),
            Palette.TextDim,
        )
        is BleTransport.LinkState.Connecting -> Triple("Connecting", link.step, Palette.Warn)
        is BleTransport.LinkState.Waiting -> Triple(
            "Reconnecting", t("Attempt %1\$s: %2\$s. Next try in %3\$s s.", link.attempt, link.reason, link.retryInMs / 1000), Palette.Warn,
        )
        is BleTransport.LinkState.Ready -> when (session) {
            is ObdSession.State.Ready -> Triple("Connected", t("%1\$s · engine answers as %2\$s (asked via %3\$s)", session.adapter, obd.obdRx, obd.viaLabel), Palette.Ok)
            is ObdSession.State.Initializing -> Triple(t("Initializing adapter"), session.step, Palette.Warn)
            is ObdSession.State.InitFailed -> if (session.adapterRejected) Triple(
                t("Adapter rejects commands"),
                t("The adapter answers '?' to every command. Close other OBD apps, unplug the adapter for 10 seconds and try again."),
                Palette.Warn,
            ) else Triple(
                t("ECU not answering"),
                if (session.gaveUp) t("The engine answers, but refuses standard OBD on every protocol the adapter knows. Please send a connection report so DashWise can learn this car.")
                else if (session.ecuAnswered) t("The engine answered, but refused the standard OBD request. DashWise keeps trying (attempt %1\$s).", session.attempt)
                else t("No answer from the engine. Is the ignition on? DashWise keeps trying (attempt %1\$s).", session.attempt),
                Palette.Warn,
            )
            ObdSession.State.Offline -> Triple("Connected", t("Waiting for adapter…"), Palette.Warn)
        }
    }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(14.dp).clip(RoundedCornerShape(7.dp)).background(color))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(headline, style = MaterialTheme.typography.headlineSmall, color = color)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
            }
        }
        if (link is BleTransport.LinkState.Ready && session is ObdSession.State.InitFailed) {
            // The technical details stay in English: they are for the developer.
            Spacer(Modifier.height(8.dp))
            Text(session.message, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
            if (com.dashwise.ble.AdapterNames.isCarista(link.name)) {
                Spacer(Modifier.height(8.dp))
                Text(
                    t("Carista adapters often only work with the Carista app. Try an ordinary ELM327 adapter, for example a Vgate iCar Pro."),
                    style = MaterialTheme.typography.bodyMedium, color = Palette.Warn,
                )
            }
            val app = LocalContext.current.applicationContext as com.dashwise.ObdApp
            if (app.container.cloud.canSendFeedback) {
                Spacer(Modifier.height(8.dp))
                GhostButton(t("Send connection report"), {
                    com.dashwise.ui.settings.FeedbackPrefill.pending.value = t("Car (make, model, year):") + " \n\n" +
                        "Connection problem: ${session.message}\n" +
                        "Adapter: ${com.dashwise.ble.AdapterNames.display(link.name) ?: link.name}\n" +
                        "DashWise ${com.dashwise.BuildConfig.VERSION_NAME} (${com.dashwise.BuildConfig.VERSION_CODE})"
                    com.dashwise.ui.MainActivity.pendingPage.value = "feedback"
                })
            }
        }
        if (link is BleTransport.LinkState.Ready && session is ObdSession.State.Ready) {
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Stat("VIN", com.dashwise.garage.Vin.masked(session.vin))
                Stat(if (link.mtu > 0) "MTU" else "Link", if (link.mtu > 0) "${link.mtu}" else "Classic")
                Stat(t("Adapter"), com.dashwise.ble.AdapterNames.display(link.name) ?: "—")
            }
        }
        if (stoppedAfterRetries) {
            val address = container.prefs.lastAddress
            if (address != null) {
                Spacer(Modifier.height(16.dp))
                GhostButton(t("Try again"), { container.connect(address, container.prefs.lastName) }, enabled = !LocalDriving.current)
            }
        }
        if (link !is BleTransport.LinkState.Idle) {
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val locked = LocalDriving.current
                GhostButton(t("Disconnect"), onDisconnect, color = Palette.Alarm, enabled = !locked)
                if (link is BleTransport.LinkState.Ready) GhostButton(t("Re-initialize"), onReinit, enabled = !locked)
            }
        }
    }
}

@Composable
private fun DeviceRow(title: String, subtitle: String, highlight: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (highlight) Palette.Accent.copy(alpha = 0.10f) else Palette.Surface)
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (highlight) Palette.Accent else Palette.Text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
        }
        Text(t("Connect"), style = MaterialTheme.typography.labelLarge, color = Palette.Accent)
    }
}
