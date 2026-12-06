package com.dashwise.ui.connect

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
                "${found.size} devices, ${found.count { it.name == null }} unnamed; named: " +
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

    fun setAutoConnect(v: Boolean) {
        c.prefs.autoConnect = v
        _autoConnect.value = v
    }
}

/** Settings → Connection: permissions, connection details, adapters nearby, known adapters. */
@Composable
fun ConnectionSettings(vm: ConnectViewModel = viewModel()) {
    val context = LocalContext.current
    var showUnnamed by remember { mutableStateOf(false) }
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
        SectionCard(title = "Bluetooth permission needed", subtitle = "Used to find and talk to the OBD adapter. Location is never used.") {
            BigButton("Grant permissions", { permissionLauncher.launch(requiredPermissions()) }, Modifier.fillMaxWidth())
        }
    } else if (!btOn) {
        SectionCard(title = "Bluetooth is off") {
            BigButton("Turn Bluetooth on", { enableLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }, Modifier.fillMaxWidth())
        }
    }

    StatusCard(link, session, onDisconnect = vm::disconnect, onReinit = vm::reinit)

    SectionCard(
        title = "Adapters nearby",
        subtitle = if (scanning) "Scanning…" else "Plug the adapter in and switch the ignition on",
        trailing = {
            if (scanning) {
                CircularProgressIndicator(Modifier.size(24.dp), color = Palette.Accent, strokeWidth = 3.dp)
                Spacer(Modifier.width(12.dp))
                SmallTextButton("Stop", vm::stopScan)
            } else {
                BigButton("Scan", { vm.scan() }, enabled = permitted && btOn && !locked)
            }
        },
    ) {
        if (vm.simulatorAllowed) {
            DeviceRow(
                com.dashwise.sim.Simulator.NAME,
                "Test build only · a pretend car with moving values · nothing is uploaded or saved as a trip",
                highlight = false, enabled = !locked,
            ) { vm.connect(com.dashwise.sim.Simulator.ADDRESS, com.dashwise.sim.Simulator.NAME) }
        }
        error?.let { Text(it, color = Palette.Alarm, style = MaterialTheme.typography.bodyMedium) }
        if (devices.isEmpty() && !scanning) {
            Text("No devices yet. Tap Scan.", color = Palette.TextDim)
        }
        // Most nearby BLE devices (phones, watches, TVs, beacons) have no name. The adapter
        // advertises one (e.g. "Vlink", "OBDII", "ELM327"), so unnamed devices are hidden by default.
        val adapters = devices.filter { it.likelyObd }
        val named = devices.filter { !it.likelyObd && it.name != null }
        val unnamed = devices.filter { !it.likelyObd && it.name == null }
        if (adapters.isNotEmpty()) {
            Text("OBD adapter", style = MaterialTheme.typography.labelMedium, color = Palette.Accent)
            adapters.forEach { d ->
                DeviceRow(com.dashwise.ble.AdapterNames.display(d.name) ?: "OBD adapter", "${d.address} · signal ${d.rssi} dBm · tap to connect", highlight = true, enabled = !locked) { vm.connect(d.address, d.name) }
            }
        } else if (devices.isNotEmpty()) {
            Text(
                "No adapter recognised yet. Plug the adapter into the OBD port and switch the ignition on, then tap Scan again. If yours has an unusual name, look under Other devices.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Warn,
            )
        }
        if (named.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Other devices", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            named.forEach { d ->
                DeviceRow(com.dashwise.ble.AdapterNames.display(d.name) ?: "", "${d.address} · ${d.rssi} dBm", highlight = false, enabled = !locked) { vm.connect(d.address, d.name) }
            }
        }
        if (unnamed.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            SmallTextButton(
                if (showUnnamed) "Hide ${unnamed.size} unnamed devices" else "Show ${unnamed.size} unnamed devices",
                { showUnnamed = !showUnnamed }, color = Palette.TextDim,
            )
            if (showUnnamed) {
                unnamed.forEach { d ->
                    DeviceRow("Unnamed device", "${d.address} · ${d.rssi} dBm", highlight = false, enabled = !locked) { vm.connect(d.address, d.name) }
                }
            }
        }
    }

    if (known.isNotEmpty()) {
        SectionCard(title = "Known adapters") {
            known.forEach { k ->
                DeviceRow(com.dashwise.ble.AdapterNames.display(k.name) ?: "Adapter", k.address, highlight = false, enabled = !locked, onClick = { vm.connect(k.address, k.name) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-connect on start", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(
                    checked = autoConnect, onCheckedChange = vm::setAutoConnect, enabled = !locked,
                    colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
                )
            }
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
        title = "Adapter traffic",
        subtitle = "Read-only whitelist (01, 03, 09, 22 + safe AT) · also saved to the debug log (${logSize / 1024} KB)",
        trailing = {
            SmallTextButton("Share log", {
                scope.launch {
                    val files = withContext(Dispatchers.IO) { DebugLog.filesForSharing() }
                    if (files.isEmpty()) {
                        Toast.makeText(context, "The debug log is empty", Toast.LENGTH_SHORT).show()
                    } else {
                        Share.files(context, files, "DashWise debug log")
                    }
                }
            })
            SmallTextButton("Clear", { confirmClear = true }, color = Palette.TextDim, enabled = !locked)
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
                        "Commands and replies appear here once connected. If something goes wrong, " +
                            "tap Share log afterwards: the file keeps everything, including crashes.",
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
            title = { Text("Clear the debug log?") },
            text = { Text("Deletes the saved log file on this phone. Share it first if you still need it.") },
            confirmButton = {
                SmallTextButton("Clear", {
                    confirmClear = false
                    scope.launch {
                        withContext(Dispatchers.IO) { DebugLog.clear() }
                        logSize = 0
                    }
                }, color = Palette.Alarm)
            },
            dismissButton = { SmallTextButton("Cancel", { confirmClear = false }, color = Palette.TextDim) },
        )
    }
}

@Composable
private fun StatusCard(link: BleTransport.LinkState, session: ObdSession.State, onDisconnect: () -> Unit, onReinit: () -> Unit) {
    val obd = (LocalContext.current.applicationContext as com.dashwise.ObdApp).container.session
    val (headline, detail, color) = when (link) {
        is BleTransport.LinkState.Idle -> Triple("Not connected", "Pick an adapter below.", Palette.TextDim)
        is BleTransport.LinkState.Connecting -> Triple("Connecting", link.step, Palette.Warn)
        is BleTransport.LinkState.Waiting -> Triple(
            "Reconnecting", "Attempt ${link.attempt}: ${link.reason}. Next try in ${link.retryInMs / 1000} s.", Palette.Warn,
        )
        is BleTransport.LinkState.Ready -> when (session) {
            is ObdSession.State.Ready -> Triple("Connected", "${session.adapter} · engine answers as ${obd.obdRx} (asked via ${obd.obdHeader})", Palette.Ok)
            is ObdSession.State.Initializing -> Triple("Initializing adapter", session.step, Palette.Warn)
            is ObdSession.State.InitFailed -> Triple("ECU not answering", "${session.message} (attempt ${session.attempt})", Palette.Warn)
            ObdSession.State.Offline -> Triple("Connected", "Waiting for adapter…", Palette.Warn)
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
        if (link is BleTransport.LinkState.Ready && session is ObdSession.State.Ready) {
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Stat("VIN", session.vin ?: "—")
                Stat("MTU", "${link.mtu}")
                Stat("Adapter", com.dashwise.ble.AdapterNames.display(link.name) ?: "—")
            }
        }
        if (link !is BleTransport.LinkState.Idle) {
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val locked = LocalDriving.current
                GhostButton("Disconnect", onDisconnect, color = Palette.Alarm, enabled = !locked)
                if (link is BleTransport.LinkState.Ready) GhostButton("Re-initialize", onReinit, enabled = !locked)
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
        Text("Connect", style = MaterialTheme.typography.labelLarge, color = Palette.Accent)
    }
}
