package com.dashwise.ui.decode


import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.Share
import com.dashwise.cloud.CloudSync
import com.dashwise.ui.cloud.AskClaudeDialog
import com.dashwise.ui.cloud.CloudViewModel
import com.dashwise.ui.cloud.UploadBadge
import com.dashwise.ui.drive.LocalDriving
import com.dashwise.ui.drive.LockedNotice
import com.dashwise.data.DidResultEntity
import com.dashwise.data.DidStatus
import com.dashwise.data.UserDidEntity
import com.dashwise.decode.Category
import com.dashwise.decode.Formula
import com.dashwise.decode.Suggestion
import com.dashwise.elm.hex4
import com.dashwise.scan.DidKey
import com.dashwise.scan.DidPoller
import com.dashwise.ui.components.Badge
import com.dashwise.ui.components.BadgeKind
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.ByteCells
import com.dashwise.ui.components.ConfidenceBar
import com.dashwise.ui.components.EmptyState
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.OverlayGraph
import com.dashwise.ui.components.ScreenTitle
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.Segmented
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.components.Sparkline
import com.dashwise.ui.components.Stat
import com.dashwise.ui.components.TwoPane
import com.dashwise.ui.components.formatDuration
import com.dashwise.ui.components.formatValue
import com.dashwise.ui.theme.Dimens
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DecodeScreen(vm: DecodeViewModel = viewModel()) {
    LifecycleStartEffect(Unit) {
        vm.setVisible(true)
        onStopOrDispose { vm.setVisible(false) }
    }
    val view = LocalView.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    val results by vm.results.collectAsStateWithLifecycle()
    val users by vm.userDids.collectAsStateWithLifecycle()
    val watched by vm.watched.collectAsStateWithLifecycle()
    val rec by vm.recorder.collectAsStateWithLifecycle()
    val locked = LocalDriving.current
    var section by rememberSaveable { mutableIntStateOf(1) }

    // Tablet: DID picker left, decode views right. Phone: stacked (picker on top).
    TwoPane(firstWeight = 0.32f, secondWeight = 0.68f, firstScrolls = false, compactSecondHeight = 900.dp, first = { compact ->
        // ---- DID picker ----
        SectionCard(
            modifier = if (compact) Modifier.fillMaxWidth().height(320.dp) else Modifier.fillMaxWidth().fillMaxHeight(),
            title = "DIDs to decode",
            subtitle = "${watched.size} of ${results.size} selected",
            trailing = { SmallTextButton("Clear", vm::clearWatched, color = Palette.TextDim, enabled = watched.isNotEmpty() && !rec.recording && !locked) },
            padding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        ) {
            if (results.isEmpty()) {
                EmptyState(
                    "Nothing to decode yet",
                    "Run the Mode 22 scanner, or connect to a Suzuki engine: its engine data block (21 00) appears here by itself.",
                )
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(results, key = { "${it.header}:${it.did}" }) { r ->
                        PickerRow(r, users.firstOrNull { it.header == r.header && it.did == r.did }, vm.known(DidKey(r.header, r.did))?.name, enabled = !rec.recording && !locked) {
                            vm.setWatched(r, it)
                        }
                    }
                }
            }
        }
    }, second = { paneModifier, compact ->
        Column(paneModifier, verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
            LockedNotice()
            if (compact) {
                ScreenTitle("Decode", "Record unknown DIDs next to standard PIDs")
                Segmented(listOf("Live bytes", "Suggestions", "Recordings", "Community"), section, { section = it })
            } else {
                ScreenTitle("Decode", "Record unknown DIDs next to standard PIDs") {
                    Segmented(listOf("Live bytes", "Suggestions", "Recordings", "Community"), section, { section = it })
                }
            }
            RecordCard(vm, rec.recording, rec.startedAt, rec.pidSamples, rec.didSamples, watched.size)
            if (vm.databaseErrors.isNotEmpty()) {
                SectionCard(title = "did_database.json has problems") {
                    vm.databaseErrors.take(5).forEach { Text(it, color = Palette.Alarm, style = MaterialTheme.typography.bodySmall) }
                }
            }
            Box(Modifier.weight(1f)) {
                when (section) {
                    0 -> LiveBytesSection(vm, watched, users)
                    1 -> SuggestionsSection(vm, users)
                    3 -> CommunitySection(vm, users)
                    else -> RecordingsSection(vm, rec.recording, rec.file) { section = 1 }
                }
            }
        }
    })
}

@Composable
private fun PickerRow(r: DidResultEntity, user: UserDidEntity?, knownName: String?, enabled: Boolean, onCheck: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (r.watched) Palette.Accent.copy(alpha = 0.10f) else Palette.Surface)
            .clickable(enabled = enabled) { onCheck(!r.watched) }
            .heightIn(min = 56.dp)
            .padding(end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            r.watched, onCheck, enabled = enabled,
            colors = CheckboxDefaults.colors(checkedColor = Palette.Accent, checkmarkColor = Palette.OnAccent),
        )
        Column(Modifier.weight(1f)) {
            Text(com.dashwise.obd.EngineBlock.title(r.header, r.did), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleSmall)
            val name = if (user?.status == DidStatus.CONFIRMED) user.name else knownName
            Text(
                name ?: if (com.dashwise.obd.EngineBlock.isWholeBlock(r.header, r.did)) "${r.length} bytes · oil temp, coolant … and much more unknown" else "${r.length} bytes",
                style = MaterialTheme.typography.bodySmall,
                color = if (name != null) Palette.Accent else Palette.TextDim,
                maxLines = 1,
            )
        }
        when (user?.status) {
            DidStatus.CONFIRMED -> Badge("✓", BadgeKind.CONFIRMED)
            DidStatus.REJECTED -> Badge("✕", BadgeKind.REJECTED)
            else -> Unit
        }
    }
}

@Composable
private fun RecordCard(vm: DecodeViewModel, recording: Boolean, startedAt: Long, pidSamples: Int, didSamples: Int, watchedCount: Int) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(recording) {
        while (recording) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            if (recording) {
                BigButton("Stop recording", vm::stopRecording, color = Palette.Alarm, contentColor = Palette.Text)
                Stat("Time", formatDuration(now - startedAt))
                Stat("PID samples", "$pidSamples")
                Stat("DID samples", "$didSamples")
            } else {
                BigButton("Start recording", vm::startRecording, enabled = watchedCount > 0)
                Text(
                    if (watchedCount == 0) "Tick the DIDs to decode in the list first."
                    else "Records $watchedCount DIDs + coolant, intake temp, RPM, speed, MAP, throttle, battery, STFT, LTFT. " +
                        "Best: start with a cold engine, let it warm up, then drive with some revs and throttle.",
                    style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

// ---- Live bytes -----------------------------------------------------------------------------

@Composable
private fun LiveBytesSection(vm: DecodeViewModel, watched: List<DidResultEntity>, users: List<UserDidEntity>) {
    val live by vm.live.collectAsStateWithLifecycle()
    val session by vm.sessionState.collectAsStateWithLifecycle()
    if (watched.isEmpty()) {
        EmptyState("Nothing selected", "Tick DIDs on the left to see their raw bytes live.")
        return
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (session is com.dashwise.elm.ObdSession.State.Ready) "Bytes that just changed glow. Min–max since opened."
                else "Not connected – connect first to see live bytes.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, modifier = Modifier.weight(1f),
            )
            SmallTextButton("Reset min/max", vm::resetLiveStats)
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(watched, key = { "${it.header}:${it.did}" }) { r ->
                val key = DidKey(r.header, r.did)
                val lb = live[key]
                val user = users.firstOrNull { it.header == r.header && it.did == r.did && it.status == DidStatus.CONFIRMED }
                LiveBytesCard(key, lb, user?.name ?: vm.known(key)?.name, r)
            }
        }
    }
}

@Composable
private fun LiveBytesCard(key: DidKey, lb: DidPoller.LiveBytes?, name: String?, r: DidResultEntity) {
    SectionCard(padding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(com.dashwise.obd.EngineBlock.title(key.header, key.did), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium)
            name?.let { Text(it, color = Palette.Accent, style = MaterialTheme.typography.bodyMedium) }
            Box(Modifier.weight(1f))
            if (lb != null) {
                Text("${lb.samples} samples", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
                lb.error?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Palette.Warn) }
            }
        }
        Spacer(Modifier.height(10.dp))
        if (lb == null || lb.bytes.isEmpty()) {
            val stored = r.dataHex.chunked(2).mapNotNull { it.toIntOrNull(16) }.toIntArray()
            Text("Stored from scan:", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
            ByteCells(stored)
        } else {
            val block = com.dashwise.obd.EngineBlock.isWholeBlock(key.header, key.did)
            if (block) {
                // 208 bytes: after a few samples only the bytes that change, numbered (byte 8 = oil temp …).
                val changing = lb.bytes.indices.filter { lb.min[it] != lb.max[it] }
                val shown = if (lb.samples >= 3 && changing.isNotEmpty()) changing else lb.bytes.indices.toList()
                if (shown.size < lb.bytes.size) {
                    Text(
                        "${shown.size} of ${lb.bytes.size} bytes change – the ${lb.bytes.size - shown.size} constant ones are hidden.",
                        style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                ByteCells(lb.bytes, changedAt = lb.changedAt, min = lb.min, max = lb.max, indices = shown, numbered = true)
            } else {
                ByteCells(lb.bytes, changedAt = lb.changedAt, min = lb.min, max = lb.max)
            }
            val varying = lb.bytes.indices.filter { lb.min[it] != lb.max[it] }.take(6)
            if (varying.isNotEmpty() && lb.history.size > 2) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    varying.forEach { i ->
                        Column(Modifier.weight(1f)) {
                            Text(if (block) "Byte $i" else "Byte ${Formula.letter(i)}", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                            Sparkline(
                                lb.history.map { (it.getOrNull(i) ?: 0).toFloat() }, Palette.Accent,
                                Modifier.fillMaxWidth().height(36.dp), min = 0f, max = 255f,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---- Suggestions ----------------------------------------------------------------------------

@Composable
private fun SuggestionsSection(vm: DecodeViewModel, users: List<UserDidEntity>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val list by vm.suggestions.collectAsStateWithLifecycle()
    val info by vm.analysis.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Suggestion?>(null) }
    val cloudVm: CloudViewModel = viewModel()
    val server by cloudVm.server.collectAsStateWithLifecycle()
    var askFiles by remember { mutableStateOf<List<Pair<File, String>>?>(null) }
    askFiles?.let { files ->
        AskClaudeDialog("Decode: recording + summary", files, onDismiss = { askFiles = null }, vm = cloudVm)
    }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                val i = info
                Text(
                    if (i == null) "No recording analysed yet."
                    else "${i.file.name} · ${formatDuration(i.durationMs)} · ${i.dids} DIDs",
                    style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                )
                Text(
                    "Every suggestion is an automatic guess until you confirm it.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.Guess,
                )
                i?.error?.let { Text(it, color = Palette.Alarm, style = MaterialTheme.typography.bodySmall) }
            }
            if (info?.analyzing == true) CircularProgressIndicator(Modifier.size(22.dp), color = Palette.Accent, strokeWidth = 3.dp)
            info?.let { i -> SmallTextButton("Re-analyse", { vm.analyze(i.file) }) }
            SmallTextButton("Copy summary", {
                Share.copyText(context, "Decode summary", vm.summaryText())
                Toast.makeText(context, "Summary copied – paste it into Claude", Toast.LENGTH_SHORT).show()
            }, enabled = list.isNotEmpty())
            if (server is CloudSync.ServerState.Ok && cloudVm.cloud.analysisEnabled) {
                SmallTextButton("Ask Claude", {
                    scope.launch {
                        val files = vm.exportFiles() // [recording CSV, summary TXT]
                        if (files.size == 2) askFiles = listOf(files[0] to "decode", files[1] to "summary")
                    }
                }, enabled = list.isNotEmpty() && !LocalDriving.current)
            }
            GhostButton("Export", {
                scope.launch { Share.files(context, vm.exportFiles(), "DashWise decode") }
            }, enabled = list.isNotEmpty())
        }
        Spacer(Modifier.height(10.dp))
        if (list.isEmpty()) {
            EmptyState(
                "No suggestions yet",
                "Select DIDs, press Start recording and warm up / drive for a while. Suggestions refresh every 15 s while recording.",
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                items(list, key = { it.key.text }) { s ->
                    val user = users.firstOrNull { it.header == s.key.header && it.did == s.key.did }
                    SuggestionCard(
                        s, user, vm.known(s.key)?.let { "${it.name} = ${it.formula} ${it.unit}".trimEnd() to it },
                        live[s.key]?.bytes,
                        onConfirm = { name, unit, formula -> vm.confirm(s.key, name, unit, formula) },
                        onRename = { editing = s },
                        onReject = { vm.reject(s) },
                        onUndo = { vm.clearVerdict(s.key) },
                    )
                }
            }
        }
    }

    editing?.let { s ->
        val user = users.firstOrNull { it.header == s.key.header && it.did == s.key.did && it.status == DidStatus.CONFIRMED }
        EditDidDialog(
            title = "Name " + com.dashwise.obd.EngineBlock.title(s.key.header, s.key.did),
            initialName = user?.name ?: s.suggestedName,
            initialUnit = user?.unit ?: s.unit,
            initialFormula = user?.formula ?: s.formula ?: "A",
            sampleBytes = live[s.key]?.bytes?.takeIf { it.isNotEmpty() } ?: s.lastBytes,
            onDismiss = { editing = null },
            onSave = { name, unit, formula ->
                val err = vm.confirm(s.key, name, unit, formula)
                if (err == null) editing = null
                err
            },
        )
    }
}

@Composable
private fun SuggestionCard(
    s: Suggestion,
    user: UserDidEntity?,
    known: Pair<String, com.dashwise.decode.KnownDid>?,
    liveBytes: IntArray?,
    onConfirm: (String, String, String) -> String?,
    onRename: () -> Unit,
    onReject: () -> Unit,
    onUndo: () -> Unit,
) {
    val confirmed = user?.status == DidStatus.CONFIRMED
    val rejected = user?.status == DidStatus.REJECTED
    val context = LocalContext.current
    val locked = LocalDriving.current
    SectionCard {
        // header row
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(com.dashwise.obd.EngineBlock.title(s.key.header, s.key.did), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleSmall, color = Palette.TextDim)
            when {
                confirmed -> Badge("Confirmed", BadgeKind.CONFIRMED)
                rejected -> Badge("Rejected", BadgeKind.REJECTED)
                else -> Badge("Guess", BadgeKind.GUESS)
            }
            if (known != null) Badge("In database", BadgeKind.DATABASE)
            Badge(s.category.label, BadgeKind.NEUTRAL)
            Box(Modifier.weight(1f))
            if (s.category != Category.NOT_ENOUGH_DATA) {
                Text("${(s.confidence * 100).toInt()} %", style = MaterialTheme.typography.titleLarge, color = Palette.Guess)
            }
        }
        Spacer(Modifier.height(8.dp))

        if (confirmed) {
            Text(user.name, style = MaterialTheme.typography.headlineSmall, color = Palette.Ok)
            Text("${user.formula} ${user.unit}".trimEnd() + " · shown on the Live screen", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
            Spacer(Modifier.height(6.dp))
            Text("Original guess: ${s.title}", style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
        } else {
            Text(s.title, style = MaterialTheme.typography.headlineSmall, color = if (rejected) Palette.TextDim else Palette.Text)
            Text(s.detail, style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim)
            known?.let { (text, _) ->
                Spacer(Modifier.height(6.dp))
                Text("Database: $text", style = MaterialTheme.typography.bodyMedium, color = Palette.Accent)
            }
        }

        if (s.category != Category.NOT_ENOUGH_DATA) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Confidence (guess)", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim, modifier = Modifier.width(130.dp))
                ConfidenceBar(s.confidence.toFloat(), Palette.Guess, Modifier.weight(1f))
            }
        }

        // graph + raw bytes
        if (s.series.size > 2) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Legend(Palette.Accent, s.formula ?: "value")
                s.best?.takeIf { s.referenceSeries.isNotEmpty() }?.let { Legend(Palette.TextDim, "${it.reference} (scaled)") }
                Box(Modifier.weight(1f))
                val shownFormula = if (confirmed) user.formula else s.formula
                val nowValue = liveBytes?.let { b -> shownFormula?.let { Formula.tryParse(it)?.eval(b) } }
                if (nowValue != null) {
                    Text("now ${formatValue(nowValue, 1)} ${if (confirmed) user.unit else s.unit}", style = MaterialTheme.typography.titleMedium, color = Palette.Accent)
                }
            }
            OverlayGraph(
                s.series.map { it.t to it.v }, s.referenceSeries.map { it.t to it.v },
                Palette.Accent, Palette.TextDim,
                Modifier.fillMaxWidth().height(110.dp).padding(vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        val bytes = liveBytes?.takeIf { it.isNotEmpty() } ?: s.lastBytes
        if (bytes.isNotEmpty()) {
            Text(if (liveBytes != null && liveBytes.isNotEmpty()) "Raw bytes (live)" else "Raw bytes (last recorded)", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
            ByteCells(bytes, min = s.minBytes, max = s.maxBytes)
        }
        if (s.secondary.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            s.secondary.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim) }
        }
        if (s.topCorrelations.isNotEmpty()) {
            Text(
                "Correlations: " + s.topCorrelations.joinToString("  ") { "${it.reference} ${String.format(Locale.ROOT, "%.2f", it.r)}" },
                style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint, modifier = Modifier.padding(top = 6.dp),
            )
        }

        // actions
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                confirmed || rejected -> {
                    GhostButton("Rename / edit", onRename, enabled = !locked)
                    SmallTextButton(if (confirmed) "Un-confirm" else "Undo reject", onUndo, color = Palette.TextDim, enabled = !locked)
                }
                else -> {
                    val canConfirm = s.formula != null || known != null
                    BigButton("Confirm", {
                        val err = if (known != null) onConfirm(known.second.name, known.second.unit, known.second.formula)
                        else onConfirm(s.suggestedName, s.unit, s.formula ?: "A")
                        err?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                    }, color = Palette.Ok, enabled = canConfirm && !locked)
                    GhostButton("Rename", onRename, enabled = !locked)
                    GhostButton("Reject", onReject, color = Palette.Alarm, enabled = !locked)
                    Text(
                        "Confirm saves “${known?.second?.name ?: s.suggestedName}” = ${known?.second?.formula ?: s.formula ?: "A"}",
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
                    )
                }
            }
        }
    }
}

@Composable
private fun Legend(color: androidx.compose.ui.graphics.Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 18.dp, height = 4.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
    }
}

@Composable
private fun EditDidDialog(
    title: String,
    initialName: String,
    initialUnit: String,
    initialFormula: String,
    sampleBytes: IntArray,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> String?,
) {
    var name by remember { mutableStateOf(initialName) }
    var unit by remember { mutableStateOf(initialUnit) }
    var formula by remember { mutableStateOf(initialFormula) }
    var error by remember { mutableStateOf<String?>(null) }
    val parsed = Formula.tryParse(formula)
    val preview = parsed?.eval(sampleBytes)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.CardHigh,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(formula, { formula = it }, label = { Text("Formula (A, B, C …)") }, singleLine = true, modifier = Modifier.weight(2f))
                    OutlinedTextField(unit, { unit = it }, label = { Text("Unit") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                Text(
                    when {
                        parsed == null -> "Formula does not parse yet. Examples: A-40   (A*256+B)/4   s8(A)   bit(C,3)"
                        preview == null -> "Formula uses more bytes than this DID has (${sampleBytes.size})."
                        else -> "With current bytes: ${formatValue(preview, 2)} $unit"
                    },
                    color = if (parsed != null && preview != null) Palette.Ok else Palette.Warn,
                    style = MaterialTheme.typography.bodyMedium,
                )
                AnimatedVisibility(error != null) { Text(error.orEmpty(), color = Palette.Alarm) }
            }
        },
        confirmButton = { SmallTextButton("Save as confirmed", { error = onSave(name, unit, formula) }, enabled = parsed != null && name.isNotBlank()) },
        dismissButton = { SmallTextButton("Cancel", onDismiss, color = Palette.TextDim) },
    )
}

// ---- Community ------------------------------------------------------------------------------

@Composable
private fun CommunitySection(vm: DecodeViewModel, users: List<UserDidEntity>) {
    val st by vm.community.collectAsStateWithLifecycle()
    val family = vm.family
    var trying by remember { mutableStateOf<com.dashwise.community.Community.Decode?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        SectionCard(
            title = "Community decodes",
            subtitle = "Decodes other drivers confirmed for the same kind of car. They are guesses from strangers: " +
                "compare with a value you know (a dashboard gauge, a standard PID) before trusting one.",
        ) {
            Text(
                family?.let { "Your car: ${it.label} – grouped with cars of the same model, engine and year." }
                    ?: "DashWise hasn't read this car's VIN yet. Connect once; without it, it can't tell which cars are like yours.",
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Share my confirmed decodes", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Sent anonymously: the car type code (not your VIN), name, unit and formula. Nothing else.",
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                    )
                }
                androidx.compose.material3.Switch(st.share, vm::setCommunityShare, enabled = vm.serverAvailable)
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallTextButton("Check for decodes", vm::fetchCommunity, enabled = !st.busy && family != null && vm.serverAvailable)
                if (st.share) SmallTextButton("Share now", { vm.shareNow() }, enabled = !st.busy && family != null, color = Palette.TextDim)
            }
            if (!vm.serverAvailable) Text("Not available in this build (no server).", color = Palette.TextDim, style = MaterialTheme.typography.bodySmall)
            st.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim) }
        }
        st.list?.groupBy { it.header to it.did }?.forEach { (key, options) ->
            val mine = users.firstOrNull { it.header == key.first && it.did == key.second }
            SectionCard(
                title = com.dashwise.obd.EngineBlock.title(key.first, key.second),
                subtitle = mine?.let { "Yours: ${it.name} = ${it.formula} ${it.unit}".trim() + if (it.status == com.dashwise.data.DidStatus.REJECTED) " (rejected)" else "" },
                padding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            ) {
                options.sortedByDescending { it.cars }.forEach { d ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${d.name}  ·  ${d.formula} ${d.unit}".trim(), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                (if (d.cars == 1) "1 car" else "${d.cars} cars") + " · guess until you check it",
                                style = MaterialTheme.typography.bodySmall, color = Palette.Guess,
                            )
                        }
                        SmallTextButton("Check", { trying = d })
                    }
                }
            }
        }
    }
    trying?.let { d ->
        EditDidDialog(
            title = "Check " + com.dashwise.obd.EngineBlock.title(d.header, d.did),
            initialName = d.name,
            initialUnit = d.unit,
            initialFormula = d.formula,
            sampleBytes = vm.sampleFor(d.header, d.did),
            onDismiss = { trying = null },
            onSave = { name, unit, formula ->
                val err = vm.adopt(d, name, unit, formula)
                if (err == null) trying = null
                err
            },
        )
    }
}

// ---- Recordings -----------------------------------------------------------------------------

@Composable
private fun RecordingsSection(vm: DecodeViewModel, recording: Boolean, recordingFile: File?, onAnalyzed: () -> Unit) {
    val context = LocalContext.current
    val files by vm.recordings.collectAsStateWithLifecycle()
    val cloudVm: CloudViewModel = viewModel()
    val cloudItems by cloudVm.items.collectAsStateWithLifecycle()
    val server by cloudVm.server.collectAsStateWithLifecycle()
    val cloudReady = server is CloudSync.ServerState.Ok
    var askFile by remember { mutableStateOf<File?>(null) }
    askFile?.let { f -> AskClaudeDialog("Decode recording", listOf(f to "decode"), onDismiss = { askFile = null }, vm = cloudVm) }
    if (files.isEmpty()) {
        EmptyState("No recordings", "Recordings are saved as CSV and can be analysed again later.")
        return
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(files, key = { it.absolutePath }) { f ->
            val active = recording && f == recordingFile
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Palette.Card)
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(f.name, style = MaterialTheme.typography.titleSmall)
                        UploadBadge(cloudItems[f.absolutePath])
                    }
                    Text(
                        "${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(f.lastModified()))} · ${f.length() / 1024} KB" +
                            if (active) " · recording" else "",
                        style = MaterialTheme.typography.bodySmall, color = if (active) Palette.Alarm else Palette.TextDim,
                    )
                }
                SmallTextButton("Analyse", { vm.analyze(f); onAnalyzed() })
                if (cloudReady && !active && !LocalDriving.current) {
                    if (cloudItems[f.absolutePath]?.status != CloudSync.Status.DONE) {
                        SmallTextButton("Upload", { cloudVm.cloud.enqueue(f, "decode") })
                    }
                    if (cloudVm.cloud.analysisEnabled) SmallTextButton("Ask Claude", { askFile = f })
                }
                SmallTextButton("Share", { Share.files(context, listOf(f)) })
                SmallTextButton("Delete", { vm.deleteRecording(f) }, color = Palette.Alarm, enabled = !active && !LocalDriving.current)
            }
        }
    }
}
