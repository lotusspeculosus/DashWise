package com.dashwise.ui.logger

import com.dashwise.i18n.t

import android.app.Application
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.Share
import com.dashwise.cloud.CloudSync
import com.dashwise.ui.cloud.AskClaudeDialog
import com.dashwise.ui.cloud.CloudViewModel
import com.dashwise.ui.cloud.UploadBadge
import com.dashwise.ui.components.Segmented
import com.dashwise.ui.components.TwoPane
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.dashwise.ui.drive.DriveViewModel
import com.dashwise.ui.drive.LocalDriving
import com.dashwise.ui.drive.LockedNotice
import com.dashwise.ui.drive.TripsList
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import com.dashwise.ui.components.ChoiceChip
import com.dashwise.ui.components.EmptyState
import com.dashwise.ui.components.ScreenTitle
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.Stat
import com.dashwise.ui.components.formatDuration
import com.dashwise.ui.container
import com.dashwise.ui.theme.Dimens
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

class LoggerViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val available = c.live.available
    val state = c.logger.state
    val files = c.logger.files

    private val _selected = MutableStateFlow(c.prefs.logSignals)
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    fun toggle(id: String) {
        _selected.value = if (id in _selected.value) _selected.value - id else _selected.value + id
        c.prefs.logSignals = _selected.value
    }

    fun selectAll(all: Boolean) {
        _selected.value = if (all) available.value.map { it.id }.toSet() else emptySet()
        c.prefs.logSignals = _selected.value
    }

    fun start() {
        val ids = _selected.value
        c.logger.start(available.value.filter { it.id in ids })
    }

    fun stop() = c.logger.stop()
    fun delete(f: File) = c.logger.delete(f)
    fun refresh() = c.logger.refreshFiles()
}

@Composable
fun LoggerScreen(vm: LoggerViewModel = viewModel()) {
    val context = LocalContext.current
    val available by vm.available.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val files by vm.files.collectAsStateWithLifecycle()
    val cloudVm: CloudViewModel = viewModel()
    val cloudItems by cloudVm.items.collectAsStateWithLifecycle()
    val server by cloudVm.server.collectAsStateWithLifecycle()
    val cloudReady = server is CloudSync.ServerState.Ok
    var askFile by remember { mutableStateOf<File?>(null) }
    val locked = LocalDriving.current
    val driveVm: DriveViewModel = viewModel()
    var rightTab by rememberSaveable { mutableIntStateOf(0) }
    val exportVm: ExportViewModel = viewModel()
    val drives by exportVm.drives.collectAsStateWithLifecycle()
    var exporting by rememberSaveable { mutableStateOf(false) }
    if (exporting) ExportDialog({ exporting = false }, exportVm)
    askFile?.let { f ->
        AskClaudeDialog(t("Logger CSV"), listOf(f to "log"), onDismiss = { askFile = null }, vm = cloudVm)
    }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.recording) {
        vm.refresh()
        while (state.recording) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }

    // Tablet: recorder + values left, trips/logs right. Phone: stacked.
    TwoPane(firstWeight = 1.2f, secondWeight = 1f, firstScrolls = false, compactSecondHeight = 560.dp, first = { compact ->
            ScreenTitle(t("Logger"), t("Timestamped CSV, one row per poll cycle. Keeps running with the screen off."))
            LockedNotice()

            SectionCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RecordButton(state.recording, enabled = state.recording || selected.isNotEmpty(), size = if (compact) 88.dp else 120.dp) {
                        if (state.recording) vm.stop() else vm.start()
                    }
                    Spacer(Modifier.size(if (compact) 16.dp else 28.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            if (state.recording) "Recording" else t("Ready to record"),
                            style = MaterialTheme.typography.headlineSmall,
                            color = if (state.recording) Palette.Alarm else Palette.Text,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(if (compact) 18.dp else 32.dp)) {
                            Stat(t("Time"), if (state.recording) formatDuration(now - state.startedAt) else "0:00")
                            Stat(t("Rows"), "${state.rows}")
                            Stat(t("Values"), "${selected.size}")
                        }
                        state.file?.let { Text(it.name, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim) }
                        state.error?.let { Text(it, color = Palette.Alarm) }
                    }
                }
            }

            SectionCard(
                modifier = if (compact) Modifier.fillMaxWidth().height(380.dp) else Modifier.weight(1f),
                title = t("Values to record"),
                trailing = {
                    SmallTextButton(t("All"), { vm.selectAll(true) }, enabled = !state.recording && !locked)
                    SmallTextButton(t("None"), { vm.selectAll(false) }, enabled = !state.recording && !locked, color = Palette.TextDim)
                },
            ) {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(170.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(available, key = { it.id }) { s ->
                        Box(Modifier.fillMaxWidth()) {
                            ChoiceChip("${s.label} (${s.unit})", s.id in selected, enabled = !state.recording && !locked) { vm.toggle(s.id) }
                        }
                    }
                }
            }
    }, second = { paneModifier, _ ->
        SectionCard(
            modifier = paneModifier,
            title = if (rightTab == 0) "Trips" else t("Saved logs"),
            subtitle = if (rightTab == 0) t("Recorded automatically with the engine") else t("Share to Drive, e-mail, Files …"),
            trailing = {
                Segmented(listOf("Trips", "Logs"), rightTab, { rightTab = it })
                SmallTextButton(t("Export"), { exporting = true }, enabled = !locked && drives.isNotEmpty())
            },
        ) {
            if (rightTab == 0) {
                TripsList(driveVm, locked)
            } else if (files.isEmpty()) {
                EmptyState(t("No logs yet"), t("Start a recording and it will appear here."))
            } else {
                val byDay = remember(drives, files) {
                    val present = files.toSet()
                    drives.filter { it.file in present }.distinctBy { it.file }.groupBy { it.day() }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    byDay.forEach { (day, list) ->
                    item(key = day.toString()) { DayHeader(day) }
                    items(list, key = { it.key }) { d ->
                        val f = d.file ?: return@items
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(Palette.Surface)
                                .heightIn(min = 64.dp)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            val active = state.recording && state.file == f
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(driveTitle(d), style = MaterialTheme.typography.titleSmall)
                                    UploadBadge(cloudItems[f.absolutePath])
                                }
                                Text(
                                    t("%1\$s · %2\$s KB", f.name, f.length() / 1024),
                                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                                )
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState())) {
                                if (cloudReady && !active && !locked) {
                                    if (cloudItems[f.absolutePath]?.status != CloudSync.Status.DONE) {
                                        SmallTextButton(t("Upload"), { cloudVm.cloud.enqueue(f, "log") })
                                    }
                                    if (cloudVm.cloud.analysisEnabled) SmallTextButton(t("Ask Claude"), { askFile = f })
                                }
                                SmallTextButton(t("Share"), { Share.files(context, listOf(f)) })
                                SmallTextButton(t("Delete"), { vm.delete(f) }, color = Palette.Alarm, enabled = !(state.recording && state.file == f) && !locked)
                            }
                        }
                    }
                    }
                }
            }
        }
    })
}

@Composable
private fun RecordButton(recording: Boolean, enabled: Boolean, size: androidx.compose.ui.unit.Dp = 120.dp, onClick: () -> Unit) {
    val t = rememberInfiniteTransition(label = "rec")
    val pulse by t.animateFloat(1f, 1.08f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "pulse")
    Box(
        Modifier
            .size(size)
            .scale(if (recording) pulse else 1f)
            .clip(CircleShape)
            .background(Palette.Alarm.copy(alpha = if (enabled) 0.16f else 0.06f))
            .border(3.dp, if (enabled) Palette.Alarm else Palette.Outline, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (recording) {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)).background(Palette.Alarm))
        } else {
            Box(Modifier.size(52.dp).clip(CircleShape).background(if (enabled) Palette.Alarm else Palette.Outline))
        }
    }
    Spacer(Modifier.height(0.dp))
}
