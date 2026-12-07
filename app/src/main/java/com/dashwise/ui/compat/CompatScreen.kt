package com.dashwise.ui.compat

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.compat.CompatReport
import com.dashwise.contrib.Outbox
import com.dashwise.elm.ObdSession
import com.dashwise.i18n.t
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.container
import com.dashwise.ui.theme.Palette
import java.io.File
import java.text.DateFormat
import java.util.Date

class CompatViewModel(app: android.app.Application) : AndroidViewModel(app) {
    private val c = container
    val current = c.compat.current
    val running = c.compat.running
    val session = c.session.state
    val pending = c.outbox.pending
    val results = c.outbox.results
    val swiftFeatures = c.swiftFeatures
    val canUpload: Boolean get() = c.cloud.canContribute
    val consent: Boolean? get() = c.prefs.compatUpload
    val nickname: String get() = c.prefs.testerNickname
    val testerId: String get() = c.prefs.testerId
    fun runAgain() = c.compat.runAgain()
    fun setConsent(on: Boolean, nick: String) = c.compat.answerConsent(on, nick)
    fun uploadNow() = c.compat.current.value?.let { c.compat.upload(it) }
}

/** Settings → Connection → Compatibility report. */
@Composable
fun CompatCard(vm: CompatViewModel = viewModel(), onHelpAddCar: (() -> Unit)? = null) {
    val context = LocalContext.current
    val report by vm.current.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val swift by vm.swiftFeatures.collectAsStateWithLifecycle()
    val connected = session is ObdSession.State.Ready

    val r = report
    SectionCard(
        title = t("Compatibility report"),
        subtitle = t("Made automatically the first time DashWise connects to a car. Shows what this car reports and what works."),
    ) {
        when {
            running -> Text(t("Asking the car… (a few seconds)"), style = MaterialTheme.typography.bodyMedium, color = Palette.Accent)
            r == null -> Text(
                if (connected) t("Not made yet for this car.") else t("Connect to a car to make one."),
                style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
            )
            else -> ReportHeader(r)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (r != null) BigButton(t("Share report"), { shareReport(context, r) }, Modifier.weight(1f))
            BigButton(
                if (r == null) t("Make report") else t("Run again"), vm::runAgain, Modifier.weight(1f),
                enabled = connected && !running, color = Palette.CardHigh, contentColor = Palette.Text,
            )
        }
    }

    if (r != null) {
        SectionCard(title = t("Swift features"), subtitle = t("Suzuki engine data (oil temperature), warm-up rpm limit, turbo cool-down")) {
            Text(
                if (swift) t("Available for this car") else t("Not available for this car"),
                style = MaterialTheme.typography.bodyLarge, color = if (swift) Palette.Ok else Palette.TextFaint,
            )
            if (!r.isSuzuki && swift) {
                Text(t("The make is unknown (no VIN), so they stay on. They only answer on Suzuki engines."), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
            }
            if (onHelpAddCar != null && !r.isSuzuki) {
                Spacer(Modifier.height(8.dp))
                SmallTextButton(t("Help add your car ›"), onHelpAddCar)
            }
        }
        UploadCard(vm)
        SectionCard(title = t("Live values"), subtitle = r.summary()) {
            r.values.forEach { (s, ok) -> ValueRow(s.label, CompatReport.pidOf(s), ok) }
        }
    }
}

@Composable
private fun ReportHeader(r: CompatReport) {
    Text(
        listOfNotNull(r.brand ?: t("Unknown make"), r.modelYear?.toString()).joinToString(" "),
        style = MaterialTheme.typography.headlineSmall, color = Palette.Text,
    )
    Text(r.summary(), style = MaterialTheme.typography.titleMedium, color = if (r.supportedCount > 0) Palette.Ok else Palette.Warn)
    Spacer(Modifier.height(8.dp))
    Fact(t("Maker code (VIN 1–3)"), r.wmi ?: t("no VIN"))
    Fact(t("Adapter"), r.elmVersion ?: "—")
    Fact(t("Protocol"), r.protocolName)
    Fact(t("Control units that answered"), r.ecus.joinToString(", ").ifEmpty { "—" })
    Fact(t("Made"), DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.createdAt)))
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = Palette.Text)
    }
}

@Composable
private fun ValueRow(label: String, pid: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(if (ok) Palette.Ok else Palette.TextFaint, CircleShape))
        Spacer(Modifier.width(10.dp))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = if (ok) Palette.Text else Palette.TextFaint)
        Text(if (ok) "01 $pid" else "01 $pid · " + t("Not supported"), style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint)
    }
}

/** Anonymous upload: consent switch, optional nickname, queue state. */
@Composable
private fun UploadCard(vm: CompatViewModel) {
    if (!vm.canUpload) return
    val pending by vm.pending.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    var on by remember { mutableStateOf(vm.consent == true) }
    var nick by rememberSaveable { mutableStateOf(vm.nickname) }
    SectionCard(
        title = t("Share with the developer"),
        subtitle = t("Anonymous: the report above, app and Android version, adapter name and a random tester id. Never the full VIN, never your location."),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("Upload compatibility reports"), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = Palette.Text)
            Switch(
                checked = on,
                onCheckedChange = { on = it; vm.setConsent(it, nick) },
                colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
            )
        }
        OutlinedTextField(
            value = nick, onValueChange = { nick = it.take(60) },
            label = { Text(t("Nickname or car description (optional)")) },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            val queued = pending.count { it.action == "compat_report" }
            val lastSent = results.values.filterIsInstance<Outbox.Result.Sent>().maxOfOrNull { it.at }
            Text(
                when {
                    queued > 0 -> t("Waiting to upload (%1\$s) – sent when the phone is online", queued)
                    lastSent != null -> t("Uploaded, thank you!")
                    else -> t("Tester id: %1\$s", vm.testerId)
                },
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
            if (on) SmallTextButton(t("Save & upload"), { vm.setConsent(true, nick); vm.uploadNow() })
        }
    }
}

/** The one-time question after the first report (shown from MainActivity). */
@Composable
fun CompatConsentDialog(onAnswer: (Boolean, String) -> Unit, onLater: () -> Unit) {
    var nick by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(t("Share this compatibility report?")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t("DashWise made a report of what this car supports. Sharing it helps make DashWise work on more cars."))
                Text(
                    t("Sent anonymously: the report (maker code, model year, protocol, supported values), app and Android version, adapter name and a random tester id. Never the full VIN, never your location. Asked once; change it any time under Settings → Connection."),
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                )
                OutlinedTextField(
                    value = nick, onValueChange = { nick = it.take(60) },
                    label = { Text(t("Nickname or car description (optional)")) }, singleLine = true,
                )
            }
        },
        confirmButton = { SmallTextButton(t("Share"), { onAnswer(true, nick) }) },
        dismissButton = { SmallTextButton(t("No thanks"), { onAnswer(false, nick) }, color = Palette.TextDim) },
        containerColor = Palette.CardHigh,
    )
}

/** Shares the readable report (text) with the JSON attached. */
private fun shareReport(context: Context, r: CompatReport) {
    val dir = File(context.getExternalFilesDir(null), "exports").apply { mkdirs() }
    val json = File(dir, "dashwise_compat_${r.wmi ?: "car"}_${r.createdAt / 1000}.json")
    json.writeText(r.toJson().toString(2))
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", json)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, t("DashWise compatibility report"))
        .putExtra(Intent.EXTRA_TEXT, r.toText())
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(json.name, uri)
    context.startActivity(Intent.createChooser(send, t("Share report")))
}
