package com.dashwise.ui.live

import com.dashwise.i18n.t

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.dashwise.GaugeSettings
import com.dashwise.obd.Kind
import com.dashwise.obd.LiveEngine
import com.dashwise.obd.Signal
import com.dashwise.obd.Units
import com.dashwise.ui.components.Segmented
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.formatValue
import com.dashwise.ui.theme.Palette
import java.util.Locale

/** One choosable entry in a [SignalPicker]. [supported] false = greyed out, can't be picked. */
class PickEntry(
    val id: String,
    val label: String,
    val detail: String,
    val supported: Boolean,
    val inUse: Boolean = false,
)

/** Turns the engine's catalog into picker entries: supported first, then unknown, then unsupported. */
fun pickEntries(catalog: List<Signal>, isSupported: (Signal) -> Boolean?, inUse: Set<String>): List<PickEntry> =
    catalog.map { s ->
        val sup = isSupported(s)
        val source = when (s.kind) {
            Kind.DID -> t("your confirmed DID %1\$s %2\$s", s.header, s.did?.let { String.format(Locale.ROOT, "%04X", it) })
            Kind.BATTERY -> t("adapter voltage")
            Kind.BOOST -> t("MAP − baro")
            Kind.LOCAL -> t("calculated by the engine · Suzuki data block 21 00")
            Kind.CALC -> t("calculated from air flow and fuel trims (or the engine's fuel rate)")
            Kind.PID -> "PID " + s.candidates.joinToString("/") { String.format(Locale.ROOT, "%02X", it.pid) }
        }
        val status = when (sup) {
            true -> ""
            null -> t(" · not checked yet (connect first)")
            false -> t(" · not supported by your car")
        }
        PickEntry(s.id, s.label, listOf(s.unit.ifEmpty { "count" }, source).joinToString(" · ") + status, sup != false, s.id in inUse)
    }.sortedWith(compareBy<PickEntry> { !it.supported }.thenBy { it.label.lowercase() })

/** Searchable list of values. Unsupported entries are shown (so you know they exist) but disabled. */
@Composable
fun SignalPicker(entries: List<PickEntry>, selected: String?, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    var query by remember { mutableStateOf("") }
    var showUnsupported by remember { mutableStateOf(false) }
    val q = query.trim().lowercase()
    val matching = entries.filter { q.isEmpty() || it.label.lowercase().contains(q) || it.detail.lowercase().contains(q) }
    val supported = matching.filter { it.supported }
    val unsupported = matching.filter { !it.supported }
    Column(modifier) {
        OutlinedTextField(
            query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(t("Search, e.g. oil, load, lambda")) },
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
            items(supported, key = { it.id }) { e -> PickRow(e, e.id == selected) { onPick(e.id) } }
            if (supported.isEmpty()) {
                item { Text(t("Nothing your car supports matches."), color = Palette.TextDim, modifier = Modifier.padding(8.dp)) }
            }
            if (unsupported.isNotEmpty()) {
                item {
                    SmallTextButton(
                        if (showUnsupported) t("Hide %1\$s values your car doesn't have", unsupported.size)
                        else t("Show %1\$s values your car doesn't have", unsupported.size),
                        { showUnsupported = !showUnsupported }, color = Palette.TextDim,
                    )
                }
                if (showUnsupported || q.isNotEmpty()) {
                    items(unsupported, key = { it.id }) { e -> PickRow(e, false, null) }
                }
            }
        }
    }
}

@Composable
private fun PickRow(e: PickEntry, selected: Boolean, onClick: (() -> Unit)?) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(shape)
            .background(if (selected) Palette.Accent.copy(alpha = 0.16f) else Palette.Surface)
            .border(1.dp, if (selected) Palette.Accent else Palette.Outline.copy(alpha = 0.4f), shape)
            .clickable(enabled = onClick != null && e.supported) { onClick?.invoke() }
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                e.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                color = if (e.supported) Palette.Text else Palette.TextFaint,
            )
            if (e.inUse && !selected) Text(t("on screen · swaps"), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
        }
        Text(e.detail, style = MaterialTheme.typography.bodySmall, color = if (e.supported) Palette.TextDim else Palette.TextFaint)
    }
}

/**
 * The window that opens when you tap a gauge: pick the value it shows, and set units, decimals,
 * range, your own warning/alarm limits and peak values.
 */
@Composable
fun GaugeDialog(
    signal: Signal,
    settings: GaugeSettings,
    entries: List<PickEntry>,
    extremes: LiveEngine.Extremes?,
    onPick: (String) -> Unit,
    onSave: (GaugeSettings) -> Unit,
    onResetPeaks: () -> Unit,
    onDismiss: () -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    var imperial by remember { mutableStateOf(settings.imperial) }
    val convertible = Units.convertible(signal.unit)
    val imp = imperial && convertible
    fun show(v: Double?) = v?.let { formatValue(Units.toDisplay(it, signal.unit, imp), maxOf(signal.decimals, 1)) } ?: ""
    var decimals by remember { mutableStateOf(settings.decimals) }
    var minText by remember { mutableStateOf(show(settings.min)) }
    var maxText by remember { mutableStateOf(show(settings.max)) }
    var warnAbove by remember { mutableStateOf(show(settings.warnAbove)) }
    var alarmAbove by remember { mutableStateOf(show(settings.alarmAbove)) }
    var warnBelow by remember { mutableStateOf(show(settings.warnBelow)) }
    var alarmBelow by remember { mutableStateOf(show(settings.alarmBelow)) }
    var showPeaks by remember { mutableStateOf(settings.showPeaks) }
    val unitLabel = Units.label(signal.unit, imp)

    // Text fields are in display units; store in the signal's own unit.
    // Only plain finite numbers: Kotlin also reads "NaN" / "Infinity", which can't be saved as JSON.
    fun number(t: String): Double? = t.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
    fun parse(t: String): Double? = number(t)?.let { Units.fromDisplay(it, signal.unit, imp) }
    val fields = listOf(minText, maxText, warnAbove, alarmAbove, warnBelow, alarmBelow)
    val badRange = number(minText)?.let { lo -> number(maxText)?.let { hi -> hi <= lo } } == true
    val invalid = badRange || fields.any { it.isNotBlank() && number(it) == null }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.CardHigh,
        title = { Text(signal.label) },
        text = {
            Column {
                Segmented(listOf("Value", "Settings"), tab, { tab = it }, Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                if (tab == 0) {
                    SignalPicker(entries, signal.id, onPick)
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState()).heightIn(max = 460.dp)) {
                        if (convertible) {
                            Label("Units")
                            Segmented(
                                listOf(signal.unit, Units.label(signal.unit, true)), if (imperial) 1 else 0,
                                { new ->
                                    // Re-show the entered numbers in the newly chosen unit.
                                    val wasImp = imperial
                                    fun conv(t: String) = t.trim().replace(',', '.').toDoubleOrNull()?.let {
                                        val base = Units.fromDisplay(it, signal.unit, wasImp)
                                        formatValue(Units.toDisplay(base, signal.unit, new == 1), maxOf(signal.decimals, 1))
                                    } ?: t
                                    minText = conv(minText); maxText = conv(maxText)
                                    warnAbove = conv(warnAbove); alarmAbove = conv(alarmAbove)
                                    warnBelow = conv(warnBelow); alarmBelow = conv(alarmBelow)
                                    imperial = new == 1
                                },
                                Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                        Label("Decimals")
                        val options = listOf<Int?>(null, 0, 1, 2)
                        Segmented(
                            options.map { it?.toString() ?: "Auto" }, options.indexOf(decimals).coerceAtLeast(0),
                            { decimals = options[it] }, Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(12.dp))
                        Label(t("Gauge range (%1\$s) – empty = default", unitLabel))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumberField("Min", minText, { minText = it }, Modifier.weight(1f))
                            NumberField("Max", maxText, { maxText = it }, Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(12.dp))
                        Label(t("Your own limits (%1\$s) – orange = warning, red = alarm", unitLabel))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumberField(t("Warn above"), warnAbove, { warnAbove = it }, Modifier.weight(1f))
                            NumberField(t("Alarm above"), alarmAbove, { alarmAbove = it }, Modifier.weight(1f))
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            NumberField(t("Warn below"), warnBelow, { warnBelow = it }, Modifier.weight(1f))
                            NumberField(t("Alarm below"), alarmBelow, { alarmBelow = it }, Modifier.weight(1f))
                        }
                        Text(
                            if (signal.gauge.severity != null) t("Leave all four empty to keep the app's built-in colours.")
                            else t("Without limits the gauge stays blue."),
                            style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(t("Show lowest / highest"), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Switch(
                                showPeaks, { showPeaks = it },
                                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val d = Units.decimals(signal.decimals, signal.unit, imp)
                            Text(
                                extremes?.let {
                                    t("This trip: lowest %1\$s, ", formatValue(Units.toDisplay(it.min, signal.unit, imp), d)) +
                                        "highest ${formatValue(Units.toDisplay(it.max, signal.unit, imp), d)} $unitLabel"
                                } ?: t("No values yet this trip."),
                                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                            )
                            Spacer(Modifier.width(8.dp))
                            SmallTextButton(t("Reset"), onResetPeaks, enabled = extremes != null)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (tab == 1) {
                SmallTextButton(t("Save"), {
                    onSave(
                        GaugeSettings(
                            imperial = imperial,
                            decimals = decimals,
                            min = parse(minText),
                            max = parse(maxText),
                            warnAbove = parse(warnAbove),
                            alarmAbove = parse(alarmAbove),
                            warnBelow = parse(warnBelow),
                            alarmBelow = parse(alarmBelow),
                            showPeaks = showPeaks,
                        ),
                    )
                }, enabled = !invalid)
            } else {
                SmallTextButton(t("Close"), onDismiss)
            }
        },
        dismissButton = {
            if (tab == 1) SmallTextButton(t("Cancel"), onDismiss, color = Palette.TextDim)
        },
    )
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
    Spacer(Modifier.height(6.dp))
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier) {
    OutlinedTextField(
        value, onChange, modifier = modifier, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        isError = value.isNotBlank() && value.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() } == null,
    )
}
