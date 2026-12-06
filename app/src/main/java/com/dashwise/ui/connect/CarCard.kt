package com.dashwise.ui.connect

import com.dashwise.i18n.t

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.CarProfile
import com.dashwise.GaugeItem
import com.dashwise.GaugeStyle
import com.dashwise.elm.ObdSession
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.Stat
import com.dashwise.ui.container
import com.dashwise.ui.drive.LocalDriving
import com.dashwise.ui.theme.Palette
import java.util.Locale

class CarViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val supported = c.live.supported
    val session = c.session.state
    val scan = c.scanner.progress
    val layouts = c.layouts.layouts
    val current = c.layouts.current
    val obdHeader: String get() = c.session.obdHeader

    fun addToLive(id: String) {
        val items = c.layouts.items()
        if (items.none { it.signalId == id }) c.layouts.update(items + GaugeItem(id, GaugeStyle.NUMBER, 1))
    }
}

/** "What does my car support": counts here, the full list in a window. */
@Composable
fun CarCard(vm: CarViewModel = viewModel()) {
    val supported by vm.supported.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val scan by vm.scan.collectAsStateWithLifecycle()
    val layouts by vm.layouts.collectAsStateWithLifecycle()
    val current by vm.current.collectAsStateWithLifecycle()
    val locked = LocalDriving.current
    var open by remember { mutableStateOf(false) }

    val sup = supported
    SectionCard(
        title = t("Your car"),
        subtitle = if (sup == null) t("Connect once with the ignition on to see what the engine ECU offers")
        else t("What the engine ECU reported it supports"),
        trailing = { if (sup != null) GhostButton(t("Show list"), { open = true }) },
    ) {
        if (sup == null) {
            Text(t("Not read yet."), color = Palette.TextDim)
        } else {
            val rows = remember(sup) { CarProfile.rows(sup) }
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Stat(t("Standard values"), "${rows.count { it.supported && it.signalId != null }} of ${rows.count { it.signalId != null }}")
                Stat(t("Asked via"), if (session is ObdSession.State.Ready) vm.obdHeader else "—")
                Stat(
                    t("Mode 22"),
                    when {
                        scan.serviceRefused -> "refused"
                        scan.found > 0 -> "${scan.found} DIDs"
                        else -> t("not scanned")
                    },
                    valueColor = if (scan.serviceRefused) Palette.Warn else Palette.Text,
                )
            }
            if (scan.serviceRefused) {
                Spacer(Modifier.height(8.dp))
                Text(
                    t("The ECU answers \"service not supported\" (NRC 11) to every mode 22 request, so manufacturer ") +
                        t("values can't be read this way. Standard values still work, and on Suzuki engines the oil temperature ") +
                        t("comes from the engine data block (21 00) instead."),
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                )
            }
        }
    }

    if (open && sup != null) {
        val rows = remember(sup) { CarProfile.rows(sup) }
        val onLayout = layouts[current].orEmpty().map { it.signalId }.toSet()
        var showMissing by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { open = false },
            containerColor = Palette.CardHigh,
            title = { Text(t("What your car supports")) },
            text = {
                Column {
                    Text(
                        t("From the 0100/0120/0140 answers of the engine ECU. \"+ Live\" adds it to the current layout (%1\$s).", current),
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                    )
                    Spacer(Modifier.height(8.dp))
                    val shown = if (showMissing) rows else rows.filter { it.supported }
                    LazyColumn(Modifier.heightIn(max = 420.dp)) {
                        items(shown, key = { it.pid }) { r ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(r.name, color = if (r.supported) Palette.Text else Palette.TextFaint, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        String.format(Locale.ROOT, "PID %02X", r.pid) + (if (r.unit.isNotEmpty()) " · ${r.unit}" else "") +
                                            if (r.supported) "" else t(" · not supported"),
                                        style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
                                    )
                                }
                                val id = r.signalId
                                when {
                                    !r.supported || id == null -> Unit
                                    id in onLayout -> Text(t("on Live"), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                                    else -> SmallTextButton(t("+ Live"), { vm.addToLive(id) }, enabled = !locked)
                                }
                            }
                        }
                        item {
                            SmallTextButton(
                                if (showMissing) t("Hide what your car doesn't have") else t("Also show what your car doesn't have (%1\$s)", rows.count { !it.supported }),
                                { showMissing = !showMissing }, color = Palette.TextDim,
                            )
                        }
                    }
                }
            },
            confirmButton = { SmallTextButton(t("Close"), { open = false }) },
        )
    }
}
