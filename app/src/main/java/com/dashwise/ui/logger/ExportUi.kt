package com.dashwise.ui.logger

import com.dashwise.i18n.t

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.DebugLog
import com.dashwise.Share
import com.dashwise.log.DriveExport
import com.dashwise.log.LoggedDrive
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.ChoiceChip
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.formatDuration
import com.dashwise.ui.container
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

class ExportViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container

    sealed interface State {
        data object Idle : State
        data object Busy : State
        /** Written to the place the user picked. */
        data class Saved(val name: String) : State
        /** Ready in the cache, to be handed to the share sheet once. */
        data class ToShare(val file: File) : State
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** The log being written now. */
    val recording: StateFlow<File?> = c.logger.state.map { s -> s.file.takeIf { s.recording } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Every drive, newest first. Looked at again when a recording ends: only then is its length known. */
    val drives: StateFlow<List<LoggedDrive>> = combine(c.logger.files, c.drive.trips, recording) { files, trips, _ -> DriveExport.drives(files, trips) }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var job: Job? = null

    fun reset() { if (_state.value != State.Busy) _state.value = State.Idle }

    fun cancel() { job?.cancel() }

    /**
     * [keys]: the drives chosen before the save screen opened. Android may have closed DashWise behind
     * that screen, so they are looked up again, once the drives are loaded.
     */
    fun save(to: Uri, keys: Set<String>, debug: Boolean) = run({ drives.first { it.isNotEmpty() }.filter { it.key in keys } }, debug) { chosen, write ->
        val resolver = getApplication<Application>().contentResolver
        try {
            write(resolver.openOutputStream(to, "wt") ?: throw IOException("no access"))
        } catch (e: Exception) {
            // Never leave half a zip behind.
            runCatching { android.provider.DocumentsContract.deleteDocument(resolver, to) }
            throw e
        }
        State.Saved(DriveExport.fileName(chosen))
    }

    fun share(drives: List<LoggedDrive>, debug: Boolean) = run({ drives }, debug) { chosen, write ->
        val dir = File(getApplication<Application>().cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, DriveExport.fileName(chosen))
        write(file.outputStream())
        State.ToShare(file)
    }

    private fun run(choose: suspend () -> List<LoggedDrive>, debug: Boolean, block: (List<LoggedDrive>, (OutputStream) -> Unit) -> State) {
        if (_state.value == State.Busy) return
        _state.value = State.Busy
        job = viewModelScope.launch {
            _state.value = try {
                val drives = choose()
                if (drives.isEmpty()) throw IOException("the chosen drives are no longer there")
                withContext(Dispatchers.IO) {
                    val names = c.garage.cars.value.associate { it.id to it.name }
                    val logs = if (debug) DebugLog.filesForSharing() else emptyList()
                    block(drives) { out -> DriveExport.write(out, drives, logs, carName = names::get, checkpoint = { ensureActive() }) }
                }.also { DebugLog.log("EXPORT", "${drives.size} drives exported") }
            } catch (e: CancellationException) {
                State.Idle
            } catch (e: Exception) { // storage full, file provider gone …
                DebugLog.error("EXPORT", "failed", e)
                State.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }
}

private enum class Period { LAST, TODAY, WEEK, MONTH, ALL, PICKED }

/** Choose drives by period or one by one, then save them as a zip or share it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportDialog(onDismiss: () -> Unit, vm: ExportViewModel = viewModel()) {
    val context = LocalContext.current
    val all by vm.drives.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val busy = state == ExportViewModel.State.Busy
    val recording by vm.recording.collectAsStateWithLifecycle()
    val drives = remember(all, recording) { DriveExport.exportable(all, recording) }
    var period by rememberSaveable { mutableStateOf(Period.LAST) }
    var picked by rememberSaveable { mutableStateOf<Pair<LocalDate, LocalDate>?>(null) }
    var unticked by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var debug by rememberSaveable { mutableStateOf(false) }
    var saving by rememberSaveable { mutableStateOf(emptySet<String>()) } // what the open save screen is for
    var calendar by remember { mutableStateOf(false) }

    val shown = remember(drives, period, picked) {
        val today = LocalDate.now()
        when (period) {
            Period.LAST -> drives.take(1)
            Period.TODAY -> DriveExport.between(drives, today, today)
            Period.WEEK -> DriveExport.between(drives, today.minusDays(6), today)
            Period.MONTH -> DriveExport.between(drives, today.withDayOfMonth(1), today)
            Period.ALL -> drives
            Period.PICKED -> picked?.let { (a, b) -> DriveExport.between(drives, a, b) }.orEmpty()
        }
    }
    val chosen = remember(shown, unticked) { shown.filter { it.key !in unticked } }
    val size by produceState(0L, chosen, debug) {
        value = withContext(Dispatchers.IO) { DriveExport.estimate(chosen, if (debug) DebugLog.sizeBytes() else 0) }
    }
    fun choose(p: Period) { period = p; unticked = emptySet(); vm.reset() }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) vm.save(uri, saving, debug)
    }
    LaunchedEffect(Unit) { vm.reset() }
    LaunchedEffect(state) {
        (state as? ExportViewModel.State.ToShare)?.let { vm.reset(); Share.files(context, listOf(it.file)) }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Palette.CardHigh,
        title = { Text(t("Export drives")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    t("You get one zip file: the log of every drive and an Excel file with a summary row per drive."),
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip(t("Last drive"), period == Period.LAST, !busy) { choose(Period.LAST) }
                    ChoiceChip(t("Today"), period == Period.TODAY, !busy) { choose(Period.TODAY) }
                    ChoiceChip(t("Last 7 days"), period == Period.WEEK, !busy) { choose(Period.WEEK) }
                    ChoiceChip(t("This month"), period == Period.MONTH, !busy) { choose(Period.MONTH) }
                    ChoiceChip(picked?.takeIf { period == Period.PICKED }?.let { rangeText(it) } ?: t("Pick dates"), period == Period.PICKED, !busy) { calendar = true }
                    ChoiceChip(t("Everything"), period == Period.ALL, !busy) { choose(Period.ALL) }
                }
                if (shown.isEmpty()) {
                    Text(t("No drives in this period"), color = Palette.TextDim)
                } else {
                    if (shown.size > 1) Row {
                        SmallTextButton(t("All"), { unticked = emptySet() }, enabled = !busy)
                        SmallTextButton(t("None"), { unticked = shown.map { it.key }.toSet() }, enabled = !busy, color = Palette.TextDim)
                    }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                        shown.groupBy { it.day() }.forEach { (day, list) ->
                            item(key = day.toString()) { DayHeader(day) }
                            items(list, key = { it.key }) { d ->
                                TickRow(driveTitle(d), d.key !in unticked, !busy) { on -> unticked = if (on) unticked - d.key else unticked + d.key }
                            }
                        }
                    }
                }
                TickRow(
                    t("Add the debug log of these days. Bluetooth addresses, device names and the phone model are removed."),
                    debug, !busy, small = true,
                ) { debug = it }
                if (chosen.isNotEmpty()) Text(
                    t(
                        "Drives: %1\$s · %2\$s km · about %3\$s MB", chosen.size,
                        String.format(Locale.ROOT, "%.1f", chosen.sumOf { it.km }), String.format(Locale.ROOT, "%.1f", maxOf(0.1, size / 1e6)),
                    ),
                    style = MaterialTheme.typography.titleSmall,
                )
                when (val s = state) {
                    is ExportViewModel.State.Saved -> Text(t("Exported: %1\$s", s.name), color = Palette.Ok)
                    is ExportViewModel.State.Failed -> Text(t("Export failed: %1\$s", s.reason), color = Palette.Alarm)
                    else -> Unit
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BigButton(t("Save to phone"), { saving = chosen.map { it.key }.toSet(); saver.launch(DriveExport.fileName(chosen)) }, Modifier.weight(1f), enabled = chosen.isNotEmpty() && !busy)
                    if (busy) CircularProgressIndicator(Modifier.size(28.dp), color = Palette.Accent, strokeWidth = 3.dp)
                    else GhostButton(t("Share"), { vm.share(chosen, debug) }, enabled = chosen.isNotEmpty())
                }
            }
        },
        confirmButton = {
            if (busy) SmallTextButton(t("Cancel"), vm::cancel) else SmallTextButton(t("Close"), onDismiss)
        },
    )

    if (calendar) {
        val range = rememberDateRangePickerState(
            initialSelectedStartDateMillis = picked?.first?.utcMillis(),
            initialSelectedEndDateMillis = picked?.second?.utcMillis(),
            selectableDates = remember {
                object : SelectableDates {
                    val today = LocalDate.now()
                    override fun isSelectableDate(utcTimeMillis: Long) = utcDay(utcTimeMillis) <= today
                    override fun isSelectableYear(year: Int) = year <= today.year
                }
            },
        )
        DatePickerDialog(
            onDismissRequest = { calendar = false },
            confirmButton = {
                SmallTextButton(t("Done"), {
                    range.selectedStartDateMillis?.let(::utcDay)?.let { from ->
                        picked = from to (range.selectedEndDateMillis?.let(::utcDay) ?: from) // one tap = one day
                        choose(Period.PICKED)
                    }
                    calendar = false
                }, enabled = range.selectedStartDateMillis != null)
            },
            dismissButton = { SmallTextButton(t("Cancel"), { calendar = false }, color = Palette.TextDim) },
        ) {
            DateRangePicker(
                range, Modifier.weight(1f), showModeToggle = false,
                title = { Text(t("Pick dates"), Modifier.padding(start = 64.dp, top = 20.dp), style = MaterialTheme.typography.titleMedium) },
            )
        }
    }
}

// The date picker works with midnight UTC of the chosen day.
private fun LocalDate.utcMillis() = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun utcDay(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()

private fun rangeText(r: Pair<LocalDate, LocalDate>): String {
    val f = DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT)
    return if (r.first == r.second) r.first.format(f) else "${r.first.format(f)} – ${r.second.format(f)}"
}

@Composable
internal fun DayHeader(day: LocalDate) = Text(
    day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)),
    Modifier.padding(top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim,
)

/** "13:07 · 48.6 km · 34:32" */
internal fun driveTitle(d: LoggedDrive): String = listOfNotNull(
    Instant.ofEpochMilli(d.start).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)),
    d.trip?.let { String.format(Locale.ROOT, t("%.1f km"), it.distanceKm) },
    formatDuration(d.durationMs),
).joinToString(" · ")

@Composable
private fun TickRow(text: String, checked: Boolean, enabled: Boolean, small: Boolean = false, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange, enabled = enabled, colors = CheckboxDefaults.colors(checkedColor = Palette.Accent, checkmarkColor = Palette.OnAccent))
        Spacer(Modifier.size(4.dp))
        Text(text, style = if (small) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium)
    }
}
