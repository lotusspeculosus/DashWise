package com.dashwise.ui.scanner


import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.Share
import com.dashwise.data.DidResultEntity
import com.dashwise.data.DidStatus
import com.dashwise.data.UserDidEntity
import com.dashwise.elm.hex4
import com.dashwise.scan.DidKey
import com.dashwise.ui.components.Badge
import com.dashwise.ui.components.BadgeKind
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.ChoiceChips
import com.dashwise.ui.components.ConfidenceBar
import com.dashwise.ui.components.EmptyState
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.ScreenTitle
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.Stat
import com.dashwise.ui.components.TwoPane
import androidx.compose.foundation.horizontalScroll
import com.dashwise.ui.container
import com.dashwise.ui.drive.LocalDriving
import com.dashwise.ui.drive.LockedNotice
import com.dashwise.ui.theme.Dimens
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

class ScannerViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val progress = c.scanner.progress
    val results: StateFlow<List<DidResultEntity>> =
        c.db.scanDao().results().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val userDids: StateFlow<List<UserDidEntity>> =
        c.db.userDidDao().all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val connected = c.session.state

    var header: String
        get() = c.prefs.scanHeader
        set(v) {
            c.prefs.scanHeader = v
        }

    fun start(header: String, start: Int, end: Int) = c.scanner.start(header, start, end)
    fun pause() = c.scanner.pause()
    fun resume() = c.scanner.resume()
    fun abandon() = c.scanner.abandon()

    fun setWatched(r: DidResultEntity, watched: Boolean) {
        viewModelScope.launch { c.db.scanDao().setWatched(r.header, r.did, watched) }
    }

    fun nameFor(key: DidKey, users: List<UserDidEntity>): String? =
        users.firstOrNull { it.header == key.header && it.did == key.did && it.status == DidStatus.CONFIRMED }?.name
            ?: c.didDatabase.find(key.header, key.did)?.name

    suspend fun export(): File {
        val users = userDids.value
        return c.scanner.export { h, d -> nameFor(DidKey(h, d), users) }
    }
}

private val HEADERS = (0..7).map { "7E$it" }

@Composable
fun ScannerScreen(vm: ScannerViewModel = viewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p by vm.progress.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val users by vm.userDids.collectAsStateWithLifecycle()

    var header by remember { mutableStateOf(vm.header) }
    var startText by remember { mutableStateOf("0000") }
    var endText by remember { mutableStateOf("FFFF") }
    val start = startText.toIntOrNull(16)?.takeIf { it in 0..0xFFFF }
    val end = endText.toIntOrNull(16)?.takeIf { it in 0..0xFFFF }
    val rangeOk = start != null && end != null && start <= end
    val locked = LocalDriving.current

    // Tablet: settings + progress left, results right. Phone: stacked.
    TwoPane(firstWeight = 1f, secondWeight = 1.1f, compactSecondHeight = 560.dp, first = { _ ->
            ScreenTitle("Mode 22 scanner", "ReadDataByIdentifier sweep · read-only · positive replies (62 …) are saved")
            LockedNotice()

            SectionCard(title = "Target") {
                Text("ECU header", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
                Spacer(Modifier.height(8.dp))
                ChoiceChips(HEADERS, setOf(header), enabled = !p.running && !locked, onToggle = {
                    header = it
                    vm.header = it
                })
                Text(
                    "7E0 = engine ECU (default). 7E1 = transmission, if fitted.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    HexField("From DID", startText, Modifier.weight(1f), !locked) { startText = it }
                    HexField("To DID", endText, Modifier.weight(1f), !locked) { endText = it }
                }
                if (!rangeOk) Text("Enter a range between 0000 and FFFF.", color = Palette.Alarm, style = MaterialTheme.typography.bodySmall)
            }

            SectionCard(title = "Progress") {
                val s = p.session
                if (s != null) {
                    Text(
                        "${s.header} · 22 ${hex4(s.startDid)} … ${hex4(s.endDid)}",
                        style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        String.format(Locale.ROOT, "%.1f %%", p.fraction * 100),
                        style = MaterialTheme.typography.displayMedium, color = Palette.Text,
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        if (s != null) "at 0x${hex4(p.current.coerceAtMost(0xFFFF))}" else "",
                        style = MaterialTheme.typography.titleMedium, color = Palette.TextDim, modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                ConfidenceBar(p.fraction, Palette.Accent, Modifier.fillMaxWidth())
                Spacer(Modifier.height(16.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Stat("Found", "${p.found}", valueColor = Palette.Ok)
                    Stat("Negative", "${p.negative}")
                    Stat("No reply", "${p.noReply}")
                    Stat("Rate", String.format(Locale.ROOT, "%.1f/s", p.didsPerSecond))
                    if (s != null && p.didsPerSecond > 0.1) {
                        val left = (s.endDid - p.current + 1).coerceAtLeast(0)
                        Stat("ETA", "${(left / p.didsPerSecond / 60).toInt()} min")
                    }
                }
                when {
                    p.waitingForLink -> Text("Waiting for the connection to come back…", color = Palette.Warn, modifier = Modifier.padding(top = 8.dp))
                    p.paused -> Text("Paused", color = Palette.Warn, modifier = Modifier.padding(top = 8.dp))
                }
                p.lastEvent?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim, modifier = Modifier.padding(top = 8.dp)) }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    when {
                        p.running && !p.paused -> BigButton("Pause", vm::pause, color = Palette.Warn)
                        p.running && p.paused -> BigButton("Resume", vm::resume)
                        p.resumable -> {
                            BigButton("Resume from ${hex4(p.current)}", vm::resume, enabled = !locked)
                            GhostButton("Discard", vm::abandon, color = Palette.Alarm, enabled = !locked)
                        }
                        else -> BigButton(
                            "Start scan", { if (start != null && end != null) vm.start(header, start, end) },
                            enabled = rangeOk && !locked,
                        )
                    }
                    if (p.running) GhostButton("Abandon", vm::abandon, color = Palette.Alarm, enabled = !locked)
                }
                if (p.resumable || p.running) {
                    Text(
                        "Progress is saved continuously; the scan can be resumed after closing the app.",
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint, modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
    }, second = { paneModifier, _ ->
        SectionCard(
            modifier = paneModifier,
            title = "Found DIDs (${results.size})",
            subtitle = "Tick DIDs to watch and decode them in the Decode tab",
            trailing = {
                SmallTextButton("Export CSV", {
                    scope.launch { Share.files(context, listOf(vm.export())) }
                }, enabled = results.isNotEmpty() && !locked)
            },
        ) {
            if (results.isEmpty()) {
                EmptyState("Nothing found yet", "Run a scan with the ignition on. Positive replies appear here as they come in.")
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(results, key = { "${it.header}:${it.did}" }) { r ->
                        val key = DidKey(r.header, r.did)
                        val user = users.firstOrNull { it.header == r.header && it.did == r.did }
                        ResultRow(r, vm.nameFor(key, users), user?.status, !locked) { vm.setWatched(r, it) }
                    }
                }
            }
        }
    })
}

@Composable
private fun HexField(label: String, value: String, modifier: Modifier, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> onChange(v.uppercase(Locale.ROOT).filter { it in "0123456789ABCDEF" }.take(4)) },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        modifier = modifier,
        textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
    )
}

@Composable
private fun ResultRow(r: DidResultEntity, name: String?, status: String?, enabled: Boolean, onWatch: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Surface)
            .heightIn(min = 60.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = r.watched, onCheckedChange = onWatch, enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = Palette.Accent, checkmarkColor = Palette.OnAccent),
        )
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(com.dashwise.obd.EngineBlock.title(r.header, r.did), style = MaterialTheme.typography.titleSmall, fontFamily = FontFamily.Monospace)
                when (status) {
                    DidStatus.CONFIRMED -> Badge("Confirmed", BadgeKind.CONFIRMED)
                    DidStatus.REJECTED -> Badge("Rejected", BadgeKind.REJECTED)
                    else -> if (name != null) Badge("Database", BadgeKind.DATABASE)
                }
                name?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Accent) }
            }
            Text(
                r.dataHex.chunked(2).joinToString(" ") + "   (${r.length} B)" + asciiHint(r.dataHex),
                style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, color = Palette.TextDim,
                maxLines = 1,
            )
        }
    }
}

private fun asciiHint(hex: String): String {
    val chars = hex.chunked(2).mapNotNull { it.toIntOrNull(16) }
    val printable = chars.filter { it in 0x20..0x7E }
    if (printable.size < 4 || printable.size < chars.size * 0.8) return ""
    return "  \"" + printable.map { it.toChar() }.joinToString("") + "\""
}
