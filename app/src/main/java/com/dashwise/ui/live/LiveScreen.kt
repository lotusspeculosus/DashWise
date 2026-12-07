package com.dashwise.ui.live

import com.dashwise.i18n.t

import android.app.Application
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.GaugeItem
import com.dashwise.GaugeStyle
import com.dashwise.elm.ObdException
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.ChoiceChip
import com.dashwise.ui.components.GaugeData
import com.dashwise.ui.components.Gauge
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.container
import com.dashwise.ui.drive.DriveBanners
import com.dashwise.ui.drive.DriveViewModel
import com.dashwise.ui.drive.LocalDriving
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.input.pointer.pointerInput
import com.dashwise.ui.theme.Dimens
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class LiveViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val readings = c.live.readings
    val history = c.live.history
    val available = c.live.available
    val catalog = c.live.catalog
    val supported = c.live.supported
    val extremes = c.live.extremes
    val cycleMs = c.live.cycleMs
    val layouts = c.layouts.layouts
    val currentLayout = c.layouts.current
    val sessionState = c.session.state

    private val _dtcs = MutableStateFlow<String?>(null)
    val dtcs: StateFlow<String?> = _dtcs.asStateFlow()

    fun setVisible(visible: Boolean) = if (visible) c.live.acquire("ui") else c.live.release("ui")

    fun selectLayout(name: String) = c.layouts.select(name)
    fun saveLayoutAs(name: String) = c.layouts.saveAs(name)
    fun deleteLayout() = c.layouts.deleteCurrent()

    private fun edit(transform: (MutableList<GaugeItem>) -> Unit) {
        val items = c.layouts.items().toMutableList()
        transform(items)
        c.layouts.update(items)
    }

    fun move(id: String, delta: Int) = edit { items ->
        val i = items.indexOfFirst { it.signalId == id }
        val j = i + delta
        if (i >= 0 && j in items.indices) items.add(j, items.removeAt(i))
    }

    fun cycleSize(id: String) = edit { items ->
        val i = items.indexOfFirst { it.signalId == id }
        if (i >= 0) items[i] = items[i].copy(span = items[i].span % 3 + 1)
    }

    fun cycleStyle(id: String) = edit { items ->
        val i = items.indexOfFirst { it.signalId == id }
        if (i >= 0) {
            val next = GaugeStyle.entries[(items[i].style.ordinal + 1) % GaugeStyle.entries.size]
            items[i] = items[i].copy(style = next)
        }
    }

    fun isSupported(s: com.dashwise.obd.Signal) = c.live.isSupported(s)
    fun changeSignal(oldId: String, newId: String) = c.layouts.changeSignal(oldId, newId)
    fun updateSettings(id: String, settings: com.dashwise.GaugeSettings) = c.layouts.updateSettings(id, settings)
    fun resetPeaks(id: String) = c.live.resetExtremes(id)

    fun hide(id: String) = edit { items -> items.removeAll { it.signalId == id } }
    fun add(id: String) = edit { items -> if (items.none { it.signalId == id }) items.add(GaugeItem(id, GaugeStyle.NUMBER, 1)) }

    fun readDtcs() {
        _dtcs.value = "Reading…"
        viewModelScope.launch {
            _dtcs.value = try {
                val result = c.session.readDtcs()
                if (result.isEmpty() || result.values.all { it.isEmpty() }) t("No stored trouble codes.")
                else result.entries.joinToString("\n") { (ecu, codes) -> "$ecu: ${codes.ifEmpty { listOf("none") }.joinToString(", ")}" }
            } catch (e: ObdException) {
                t("Could not read codes: %1\$s", e.message)
            }
        }
    }

    fun closeDtcs() {
        _dtcs.value = null
    }
}

@Composable
fun LiveScreen(vm: LiveViewModel = viewModel()) {
    LifecycleStartEffect(Unit) {
        vm.setVisible(true)
        onStopOrDispose { vm.setVisible(false) }
    }
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val readings by vm.readings.collectAsStateWithLifecycle()
    val history by vm.history.collectAsStateWithLifecycle()
    val available by vm.available.collectAsStateWithLifecycle()
    val cycleMs by vm.cycleMs.collectAsStateWithLifecycle()
    val layouts by vm.layouts.collectAsStateWithLifecycle()
    val current by vm.currentLayout.collectAsStateWithLifecycle()
    val dtcs by vm.dtcs.collectAsStateWithLifecycle()
    val catalog by vm.catalog.collectAsStateWithLifecycle()
    val supportedPids by vm.supported.collectAsStateWithLifecycle()
    val extremes by vm.extremes.collectAsStateWithLifecycle()
    var openGauge by remember { mutableStateOf<String?>(null) }
    var addDialog by remember { mutableStateOf(false) }

    var editing by remember { mutableStateOf(false) }
    val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 700
    var saveDialog by remember { mutableStateOf(false) }
    val driveVm: DriveViewModel = viewModel()
    val locked = LocalDriving.current
    LaunchedEffect(locked) { if (locked) editing = false }
    val layoutNames = layouts.keys.toList()
    val swipe = Modifier.pointerInput(layoutNames, current) {
        // Swipe left/right to switch between saved layouts (allowed while driving).
        var dx = 0f
        detectHorizontalDragGestures(
            onDragStart = { dx = 0f },
            onDragEnd = {
                val i = layoutNames.indexOf(current)
                if (layoutNames.size > 1 && i >= 0 && kotlin.math.abs(dx) > 160f) {
                    val next = if (dx < 0) (i + 1) % layoutNames.size else (i - 1 + layoutNames.size) % layoutNames.size
                    vm.selectLayout(layoutNames[next])
                }
            },
        ) { _, amount -> dx += amount }
    }

    val byId = available.associateBy { it.id }
    val items = layouts[current].orEmpty().filter { it.signalId in byId }
    val onScreen = layouts[current].orEmpty().map { it.signalId }.toSet()
    val entries = remember(catalog, supportedPids, onScreen) { pickEntries(catalog, vm::isSupported, onScreen) }
    LaunchedEffect(locked) { if (locked) { openGauge = null; addDialog = false } }
    val now = System.currentTimeMillis()

    Column(Modifier.fillMaxSize().padding(horizontal = Dimens.ScreenPadding)) {
        // ---- toolbar ----
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                layouts.keys.forEach { name -> ChoiceChip(name, name == current) { vm.selectLayout(name) } }
            }
            Text(if (cycleMs > 0) "$cycleMs ms/cycle" else "", style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
            if (editing) {
                SmallTextButton(t("Save as…"), { saveDialog = true })
                SmallTextButton(t("Delete"), vm::deleteLayout, color = Palette.Alarm, enabled = layouts.size > 1)
                BigButton(t("Done"), { editing = false })
            } else {
                GhostButton(if (compact) "DTCs" else t("Read DTCs"), vm::readDtcs)
                GhostButton(if (locked) t("Parked only") else if (compact) "Edit" else t("Edit layout"), { editing = true }, enabled = !locked)
            }
        }

        DriveBanners(driveVm)

        AnimatedVisibility(editing, enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChoiceChip(t("+ Add gauge"), false) { addDialog = true }
                Text(t("Tap a gauge to change its value, units, limits or peaks."), color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium)
            }
        }

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = if (compact) 160.dp else 250.dp),
            modifier = Modifier.fillMaxSize().then(if (editing) Modifier else swipe),
            contentPadding = PaddingValues(bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(Dimens.Gap),
            verticalArrangement = Arrangement.spacedBy(Dimens.Gap),
        ) {
            itemsIndexed(items, key = { _, it -> it.signalId }, span = { _, it -> GridItemSpan(it.span.coerceAtMost(maxLineSpan)) }) { index, item ->
                val signal = byId.getValue(item.signalId)
                val data = GaugeData.of(signal, item.settings, readings[signal.id], history[signal.id].orEmpty(), extremes[signal.id], now)
                GaugeTile(
                    data, item, editing, isFirst = index == 0, isLast = index == items.lastIndex, height = if (compact) 190.dp else 250.dp,
                    unsupported = supportedPids != null && vm.isSupported(signal) == false,
                    modifier = Modifier.animateItem(),
                    onOpen = if (locked) null else ({ openGauge = item.signalId }),
                    onMove = { vm.move(item.signalId, it) },
                    onSize = { vm.cycleSize(item.signalId) },
                    onStyle = { vm.cycleStyle(item.signalId) },
                    onHide = { vm.hide(item.signalId) },
                )
            }
        }
    }

    openGauge?.let { id ->
        val item = layouts[current].orEmpty().firstOrNull { it.signalId == id }
        val signal = byId[id]
        if (item == null || signal == null) {
            openGauge = null
        } else {
            // Keyed on the id: picking another value re-opens the window for that value.
            androidx.compose.runtime.key(id) {
                GaugeDialog(
                    signal = signal,
                    settings = item.settings,
                    entries = entries,
                    extremes = extremes[id],
                    onPick = { newId -> vm.changeSignal(id, newId); openGauge = newId },
                    onSave = { vm.updateSettings(id, it); openGauge = null },
                    onResetPeaks = { vm.resetPeaks(id) },
                    onDismiss = { openGauge = null },
                )
            }
        }
    }

    if (addDialog) {
        AlertDialog(
            onDismissRequest = { addDialog = false },
            title = { Text(t("Add a gauge")) },
            text = {
                SignalPicker(entries.filter { !it.inUse }, null, { id -> vm.add(id); addDialog = false })
            },
            confirmButton = { SmallTextButton(t("Close"), { addDialog = false }) },
            containerColor = Palette.CardHigh,
        )
    }

    if (saveDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saveDialog = false },
            title = { Text(t("Save layout as")) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, placeholder = { Text(t("e.g. Track, Warm-up")) }) },
            confirmButton = { SmallTextButton(t("Save"), { vm.saveLayoutAs(name); saveDialog = false }, enabled = name.isNotBlank()) },
            dismissButton = { SmallTextButton(t("Cancel"), { saveDialog = false }, color = Palette.TextDim) },
            containerColor = Palette.CardHigh,
        )
    }

    dtcs?.let { text ->
        AlertDialog(
            onDismissRequest = vm::closeDtcs,
            title = { Text(t("Stored trouble codes (mode 03)")) },
            text = {
                Column {
                    Text(text, style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        t("Clearing codes (mode 04) is blocked by the safety whitelist."),
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                    )
                }
            },
            confirmButton = { SmallTextButton(t("Close"), vm::closeDtcs) },
            containerColor = Palette.CardHigh,
        )
    }
}

@Composable
private fun GaugeTile(
    data: GaugeData,
    item: GaugeItem,
    editing: Boolean,
    isFirst: Boolean,
    isLast: Boolean,
    height: androidx.compose.ui.unit.Dp,
    unsupported: Boolean,
    modifier: Modifier,
    onOpen: (() -> Unit)?,
    onMove: (Int) -> Unit,
    onSize: () -> Unit,
    onStyle: () -> Unit,
    onHide: () -> Unit,
) {
    Box(
        modifier
            .height(height)
            .clip(RoundedCornerShape(Dimens.CardRadius))
            .background(Palette.Card)
            .border(1.dp, if (editing) Palette.Accent.copy(alpha = 0.6f) else Palette.Outline.copy(alpha = 0.5f), RoundedCornerShape(Dimens.CardRadius))
            .animateContentSize()
            .then(
                if (onOpen != null) Modifier.combinedClickable(onClick = onOpen, onLongClick = onOpen, onClickLabel = t("Gauge settings"))
                else Modifier,
            ),
    ) {
        // A value this car doesn't report: greyed out, with the reason (compatibility report).
        Gauge(data, item.style, Modifier.fillMaxSize().then(if (unsupported) Modifier.alpha(0.3f) else Modifier))
        if (unsupported && !editing) {
            Text(
                t("Not supported by this car"),
                Modifier.align(Alignment.Center).background(Palette.Card.copy(alpha = 0.85f), RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                style = MaterialTheme.typography.labelLarge, color = Palette.TextDim,
            )
        }
        AnimatedVisibility(editing, modifier = Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Palette.Background.copy(alpha = 0.85f))
                    .padding(8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EditKey("◀", enabled = !isFirst) { onMove(-1) }
                EditKey("▶", enabled = !isLast) { onMove(1) }
                EditKey("${"SML"[item.span - 1]}") { onSize() }
                EditKey(
                    when (item.style) {
                        GaugeStyle.ROUND -> "◔"
                        GaugeStyle.BAR -> "▬"
                        GaugeStyle.NUMBER -> "123"
                    },
                ) { onStyle() }
                EditKey("✕", color = Palette.Alarm) { onHide() }
            }
        }
    }
}

@Composable
private fun EditKey(label: String, enabled: Boolean = true, color: androidx.compose.ui.graphics.Color = Palette.Text, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.CardHigh)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) color else Palette.TextFaint, style = MaterialTheme.typography.titleMedium)
    }
}
