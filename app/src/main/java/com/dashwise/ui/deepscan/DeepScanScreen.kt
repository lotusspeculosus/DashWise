package com.dashwise.ui.deepscan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.deepscan.DeepScanManager
import com.dashwise.deepscan.DeepScanPlan
import com.dashwise.deepscan.DeepScanState
import com.dashwise.deepscan.DeepScanState.Status
import com.dashwise.elm.ObdSession
import com.dashwise.i18n.t
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.container
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.delay

class DeepScanViewModel(app: android.app.Application) : AndroidViewModel(app) {
    private val c = container
    val scan = c.deepScan
    val state = scan.state
    val message = scan.message
    val session = c.session.state
    val report = c.compat.current
    val pending = c.outbox.pending
    val results = c.outbox.results
    val profile = c.profiles.loaded
}

/** Settings → Connection → This car → Help add your car. */
@Composable
fun DeepScanCard(vm: DeepScanViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val report by vm.report.collectAsStateWithLifecycle()
    val profile by vm.profile.collectAsStateWithLifecycle()
    val connected = session is ObdSession.State.Ready
    val scan = vm.scan

    SectionCard(
        title = t("Help add your car"),
        subtitle = t("DashWise reads more than the standard values only on cars it knows. A deep scan finds where your car keeps its own values, so they can be added for everyone with the same make."),
    ) {
        profile?.let { (brand, n) ->
            Text(t("A DashWise profile for %1\$s is in use (%2\$s values).", brand, n), style = MaterialTheme.typography.bodyMedium, color = Palette.Ok)
            Spacer(Modifier.height(8.dp))
        }
        Text(t("How it works"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            t("Park the car and keep the engine idling (the battery must stay above 12 V). The scan only reads – it asks the engine and gearbox control units which data they have, one number at a time. It pauses by itself when the car moves or the battery gets low, and continues where it was, even after the app was closed."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(12.dp))
        val cur = s
        if (cur == null) {
            BigButton(t("Start the scan (a few minutes)"), scan::start, Modifier.fillMaxWidth(), enabled = connected && report != null)
            if (!connected) Text(t("Connect to the car first."), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
        } else {
            Progress(cur, vm)
        }
        msg?.let { m ->
            Spacer(Modifier.height(8.dp))
            Text(messageText(m), style = MaterialTheme.typography.bodyMedium, color = Palette.Warn)
            LaunchedEffect(m) {
                delay(6_000)
                scan.clearMessage()
            }
        }
    }
    PrivacyCard(vm.scan.simulated)
}

@Composable
private fun Progress(s: DeepScanState, vm: DeepScanViewModel) {
    val scan = vm.scan
    val pending by vm.pending.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    // Ticks once a second so the recording countdown moves.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s.recording?.running) {
        while (s.recording?.running == true) {
            delay(1_000)
            now = System.currentTimeMillis()
        }
    }
    val phaseName = if (s.phase == DeepScanPlan.Phase.A) t("Common areas") else t("Everything (0000–FFFF)")
    Text(t("Scan ID: %1\$s", s.scanId), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
    Text(
        when (s.status) {
            Status.RUNNING -> t("Scanning %1\$s – %2\$s", s.currentTarget ?: "—", phaseName)
            Status.PAUSED -> t("Paused")
            Status.WAITING -> t("Waiting")
            Status.FINISHED -> if (s.phase == DeepScanPlan.Phase.A) t("Common areas done") else t("Full scan done")
        },
        style = MaterialTheme.typography.titleMedium,
        color = when (s.status) {
            Status.RUNNING -> Palette.Accent
            Status.FINISHED -> Palette.Ok
            else -> Palette.Warn
        },
    )
    s.pauseReason?.let { Text(reasonText(it), style = MaterialTheme.typography.bodyMedium, color = Palette.Warn) }
    if (s.status != Status.FINISHED) {
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(progress = { s.fraction }, modifier = Modifier.fillMaxWidth(), color = Palette.Accent, trackColor = Palette.CardHigh)
        Spacer(Modifier.height(4.dp))
    }
    Text(
        listOfNotNull(
            t("%1\$s values found", s.found.size),
            if (s.status != Status.FINISHED) "${(s.fraction * 100).toInt()} %" else null,
            s.secondsLeft?.takeIf { s.status != Status.FINISHED }?.let { t("about %1\$s left", duration(it)) },
            s.refused.takeIf { it.isNotEmpty() }?.let { t("no service 22: %1\$s", it.joinToString()) },
        ).joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
    )
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (s.status) {
            Status.RUNNING, Status.WAITING -> BigButton(t("Pause"), scan::pause, Modifier.weight(1f), color = Palette.CardHigh, contentColor = Palette.Text)
            Status.PAUSED -> BigButton(t("Continue"), scan::resume, Modifier.weight(1f))
            Status.FINISHED -> if (s.phase == DeepScanPlan.Phase.A && s.recording?.running != true) {
                BigButton(t("Scan everything (about an hour)"), scan::startPhaseB, Modifier.weight(1f), color = Palette.CardHigh, contentColor = Palette.Text)
            }
        }
    }
    if (s.status == Status.FINISHED && s.found.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        Text(t("Optional: cold-start recording"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        val rec = s.recording
        when {
            rec?.running == true -> {
                val left = ((rec.endsAt - now) / 1000).coerceAtLeast(0)
                Text(t("Recording – %1\$s left. You may drive normally.", duration(left)), style = MaterialTheme.typography.bodyMedium, color = Palette.Accent)
                SmallTextButton(t("Stop recording"), scan::stopRecording, color = Palette.Warn)
            }
            rec != null -> Text(t("Recording done."), style = MaterialTheme.typography.bodyMedium, color = Palette.Ok)
            else -> {
                Text(
                    t("Start this with a cold engine (parked overnight). For 15 minutes DashWise reads the values found above next to coolant temperature, rpm and speed – that shows which number is which. You may drive while it records."),
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                )
                SmallTextButton(t("Record a cold start (15 min)"), scan::startRecording)
            }
        }
    }
    // Upload state
    Spacer(Modifier.height(8.dp))
    if (scan.simulated) {
        Text(t("Simulator: nothing is uploaded."), style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
    } else if (scan.canUpload && s.nextChunk > 0) {
        val (queued, done) = scan.uploadStatus(s, pending, results)
        Text(
            when {
                done -> t("Uploaded, thank you! Scan ID %1\$s", s.scanId)
                else -> t("Waiting to upload (%1\$s) – sent when the phone is online", queued)
            },
            style = MaterialTheme.typography.bodyMedium, color = if (done) Palette.Ok else Palette.TextDim,
        )
    }
    if (s.status != Status.RUNNING && s.recording?.running != true) {
        SmallTextButton(t("Forget this scan on the phone"), scan::discard, color = Palette.TextDim)
    }
}

@Composable
private fun PrivacyCard(simulated: Boolean) {
    SectionCard(title = t("What is sent")) {
        Text(
            t("Only after the scan, and only what the control units answered: the number of each value and its raw bytes, the maker code (VIN 1–3), model year, protocol, which control units answered, app and Android version, adapter name, a random tester id and your nickname if you gave one. With the optional recording also coolant temperature, rpm, speed and the other standard values recorded at the same time."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            t("Never the full VIN, never your location. Anything that looks like a VIN or a serial number is dropped on the phone. Want something removed? Send the scan ID through Feedback and it is deleted."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
        if (simulated) Text(t("Simulator: nothing is uploaded."), style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
    }
}

/** The one-time question for a new car whose make has no DashWise profile yet. */
@Composable
fun DeepScanConsentDialog(brand: String?, onHelp: () -> Unit, onNo: () -> Unit) {
    AlertDialog(
        onDismissRequest = onNo,
        title = { Text(t("Help add your car?")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (brand != null && brand != com.dashwise.compat.CompatReport.OTHER) t("DashWise doesn't know the extra values of %1\$s cars yet.", brand)
                    else t("DashWise doesn't know the extra values of this car yet."),
                )
                Text(t("A deep scan (a few minutes, parked with the engine idling) finds them. After that the values can be named and added for everyone with this make. Read-only – nothing in the car is changed."))
                Text(t("Never the full VIN, never your location. Asked once for this car."), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
            }
        },
        confirmButton = { SmallTextButton(t("Yes, show me"), onHelp) },
        dismissButton = { SmallTextButton(t("No thanks"), onNo, color = Palette.TextDim) },
        containerColor = Palette.CardHigh,
    )
}

private fun duration(seconds: Long): String = when {
    seconds >= 3600 -> t("%1\$s h %2\$s min", seconds / 3600, (seconds % 3600) / 60)
    seconds >= 60 -> t("%1\$s min", (seconds + 30) / 60)
    else -> t("%1\$s s", seconds)
}

private fun reasonText(r: String): String = when (r) {
    DeepScanManager.REASON_MOVING -> t("The car is moving – the scan continues by itself once you are parked.")
    DeepScanManager.REASON_BATTERY -> t("Battery below 12 V – start the engine and let it idle; the scan continues by itself.")
    DeepScanManager.REASON_LINK -> t("Connection to the adapter lost – waiting for it to come back.")
    DeepScanManager.REASON_RESTART -> t("The app was closed. Connect to the same car and tap Continue.")
    else -> r
}

private fun messageText(m: String): String = when (m) {
    DeepScanManager.MSG_CONNECT -> t("Connect to the car first.")
    DeepScanManager.MSG_OTHER_CAR -> t("This scan belongs to another car. Connect to that car, or forget the scan.")
    DeepScanManager.MSG_NO_TARGETS -> t("No engine or gearbox control unit answered on CAN 7E0–7E7, so there is nothing to scan.")
    else -> m
}
