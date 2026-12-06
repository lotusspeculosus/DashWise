package com.dashwise.ui.cloud

import com.dashwise.i18n.t

import android.app.Application
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.dashwise.PrivacyScrubber
import com.dashwise.DebugLog
import com.dashwise.Share
import com.dashwise.cloud.CloudSync
import com.dashwise.ui.components.Badge
import com.dashwise.ui.components.BadgeKind
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.container
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class CloudViewModel(app: Application) : AndroidViewModel(app) {
    val cloud: CloudSync = container.cloud
    val items = cloud.items
    val analyses = cloud.analyses
    val server = cloud.server
    val online = cloud.online
    val autoUpload = cloud.autoUpload
    val wifiOnly = cloud.wifiOnly
    val email = cloud.email
    val account = cloud.account
    val serverConfig = cloud.serverConfig

    private val _busy = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** What is happening right now ("Signing in…"), for a small progress line. */
    val busy: kotlinx.coroutines.flow.StateFlow<String?> = _busy

    private val _message = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    val message: kotlinx.coroutines.flow.StateFlow<String?> = _message

    fun clearMessage() { _message.value = null }

    fun test() = viewModelScope.launch { cloud.test() }

    fun retryServer() = viewModelScope.launch {
        _busy.value = t("Contacting the server…")
        cloud.refreshServerConfig()
        _busy.value = null
    }

    /** Google sign-in sheet → ID token → this phone's own key from the server. */
    fun signIn(activity: android.app.Activity, clientId: String) = viewModelScope.launch {
        _busy.value = t("Signing in…")
        try {
            val option = GetSignInWithGoogleOption.Builder(clientId).build()
            val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
            val result = CredentialManager.create(activity).getCredential(activity, request)
            val c = result.credential
            if (c is CustomCredential && c.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                cloud.signInWithIdToken(GoogleIdTokenCredential.createFrom(c.data).idToken)
            } else {
                _message.value = t("Sign-in returned an unexpected credential.")
            }
        } catch (e: GetCredentialCancellationException) {
            // closed the sheet – nothing to say
        } catch (e: GetCredentialException) {
            DebugLog.log("CLOUD", "Google sign-in failed: ${e.type}: ${e.message}")
            _message.value = t("Google sign-in failed: %1\$s", e.message ?: e.type)
        } catch (e: com.dashwise.cloud.CloudException) {
            _message.value = t("The server refused the sign-in: %1\$s", e.message)
        } finally {
            _busy.value = null
        }
    }

    fun signOut() = viewModelScope.launch {
        _busy.value = t("Signing out…")
        cloud.signOut()
        _busy.value = null
    }

    fun deleteAccount() = viewModelScope.launch {
        _busy.value = t("Deleting your account…")
        try {
            cloud.deleteAccount()
            _message.value = t("Your account and all your data on the server have been deleted. Files on this phone are untouched.")
        } catch (e: com.dashwise.cloud.CloudException) {
            _message.value = t("Could not delete: %1\$s", e.message)
        } finally {
            _busy.value = null
        }
    }

    /** "Download my data" from the server, then the share sheet so you can save it anywhere. */
    fun exportMyData(context: android.content.Context) = viewModelScope.launch {
        _busy.value = t("Downloading your data…")
        try {
            val file = cloud.exportMyData()
            Share.files(context, listOf(file), t("My DashWise data"))
        } catch (e: com.dashwise.cloud.CloudException) {
            _message.value = t("Could not download: %1\$s", e.message)
        } finally {
            _busy.value = null
        }
    }

    /** Snapshot of the debug log, uploaded as its own file – with private details scrubbed. */
    fun uploadDebugLog() = viewModelScope.launch {
        val dir = File(getApplication<Application>().getExternalFilesDir(null), "exports").apply { mkdirs() }
        val copy = withContext(Dispatchers.IO) {
            val files = DebugLog.filesForSharing()
            if (files.isEmpty()) return@withContext null
            val out = File(dir, "debug_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(java.util.Date()) + ".txt")
            out.bufferedWriter().use { w ->
                files.forEach { f -> f.bufferedReader().useLines { lines -> lines.forEach { w.write(PrivacyScrubber.scrubLine(it)); w.newLine() } } }
            }
            out
        }
        if (copy != null) cloud.enqueue(copy, "debug")
    }
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Account and upload card for the Connect screen. The server address is built in and never shown. */
@Composable
fun CloudCard(vm: CloudViewModel = viewModel()) {
    val server by vm.server.collectAsStateWithLifecycle()
    val online by vm.online.collectAsStateWithLifecycle()
    val items by vm.items.collectAsStateWithLifecycle()
    val analyses by vm.analyses.collectAsStateWithLifecycle()
    val autoUpload by vm.autoUpload.collectAsStateWithLifecycle()
    val wifiOnly by vm.wifiOnly.collectAsStateWithLifecycle()
    val email by vm.email.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val serverConfig by vm.serverConfig.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf<Long?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val locked = com.dashwise.ui.drive.LocalDriving.current
    val cfg = vm.cloud.config()
    val signedIn = email.isNotEmpty() && cfg.isComplete
    val legacy = email.isEmpty() && cfg.isComplete // still on the old shared access code
    LaunchedEffect(signedIn) { if (signedIn) vm.cloud.refreshAccount() }

    val (statusText, statusKind) = when {
        signedIn && server is CloudSync.ServerState.Ok -> t("Signed in") to BadgeKind.CONFIRMED
        signedIn && server is CloudSync.ServerState.Failed -> "Problem" to BadgeKind.REJECTED
        signedIn -> "Checking…" to BadgeKind.NEUTRAL
        legacy -> t("Old access code") to BadgeKind.NEUTRAL
        else -> t("Not signed in") to BadgeKind.NEUTRAL
    }

    SectionCard(
        title = t("Cloud backup"),
        subtitle = t("Keep your drives on the server and look back at your car's history"),
        trailing = { Badge(statusText, statusKind) },
    ) {
        busy?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = Palette.Accent, strokeWidth = 2.dp)
                Spacer(Modifier.size(10.dp))
                Text(it, color = Palette.TextDim)
            }
            Spacer(Modifier.height(8.dp))
        }
        message?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Warn)
            SmallTextButton("OK", vm::clearMessage, color = Palette.TextDim)
        }
        (server as? CloudSync.ServerState.Failed)?.takeIf { signedIn || legacy }?.let {
            Text(it.message, color = Palette.Alarm, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
        }

        if (!signedIn) {
            val clientId = serverConfig?.googleClientId
            when {
                !vm.cloud.config().hasUrl -> Text(
                    t("This build has no server built in (dashwise.serverUrl in local.properties)."),
                    color = Palette.Warn, style = MaterialTheme.typography.bodyMedium,
                )
                clientId == null -> {
                    Text(
                        if (serverConfig == null) t("Sign-in is not available yet (the server could not be reached, or it still runs the old version).")
                        else t("Sign-in is not set up on the server yet."),
                        style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                    )
                    SmallTextButton(t("Try again"), vm::retryServer, enabled = busy == null)
                }
                else -> {
                    Text(
                        t("Sign in with your Google account to back up your drives. Only you can see your data. ") +
                            t("The server stores your e-mail address and the files you choose to upload – nothing else. ") +
                            t("Bluetooth addresses, nearby devices, your phone model and your VIN are removed before upload."),
                        style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        BigButton(t("Sign in with Google"), {
                            context.findActivity()?.let { vm.signIn(it, clientId) }
                        }, enabled = busy == null && !locked)
                        serverConfig?.privacyUrl?.let { url -> SmallTextButton(t("Privacy policy"), { openUrl(context, url) }, color = Palette.TextDim) }
                    }
                }
            }
            if (legacy) {
                Spacer(Modifier.height(8.dp))
                Text(
                    t("This phone still uses the old shared access code. Sign in with Google to switch to your own account."),
                    style = MaterialTheme.typography.bodySmall, color = Palette.Warn,
                )
                Spacer(Modifier.height(10.dp))
            }
        }

        if (signedIn || legacy) {
            if (signedIn) {
                Text(t("Signed in as %1\$s", email), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                account?.let { a ->
                    val mb = { b: Long -> String.format(Locale.ROOT, "%.1f MB", b / 1048576.0) }
                    Text(
                        "${mb(a.bytes)}" + (if (a.quotaBytes > 0) t(" of %1\$s used", mb(a.quotaBytes)) else " used") +
                            (if (a.retentionDays > 0) t(" · files are kept %1\$s days", a.retentionDays) else ""),
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            val last = lastSession(items.values)
            val failed = items.values.any { it.status == CloudSync.Status.ERROR }
            val (lastText, lastColor) = when {
                !autoUpload -> t("Uploading is off") to Palette.TextDim
                last == null -> t("No drive uploaded yet") to Palette.TextDim
                last.any { it.status == CloudSync.Status.ERROR } ->
                    (t("Last drive: upload failed – ") + (last.first { it.status == CloudSync.Status.ERROR }.error ?: "error")) to Palette.Alarm
                last.any { it.status == CloudSync.Status.UPLOADING } -> t("Last drive: uploading…") to Palette.Accent
                last.any { it.status == CloudSync.Status.PENDING } ->
                    (if (online) t("Last drive: waiting to upload") else if (wifiOnly) t("Last drive: waiting for Wi-Fi") else t("Last drive: waiting for internet")) to Palette.Warn
                else -> t("Last drive uploaded ✓") to Palette.Ok
            }
            Text(lastText, style = MaterialTheme.typography.bodyLarge, color = lastColor)
            ToggleRow(t("Upload my drives automatically"), autoUpload, !locked, vm.cloud::setAutoUpload)
            ToggleRow(t("Only over Wi-Fi"), wifiOnly, !locked, vm.cloud::setWifiOnly)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SmallTextButton(t("Upload debug log"), { vm.uploadDebugLog() }, enabled = !locked)
                if (failed) SmallTextButton(t("Retry"), { vm.cloud.retryFailed() })
            }
            if (signedIn) {
                Spacer(Modifier.height(6.dp))
                Text(t("Your data"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmallTextButton(t("Download my data"), { vm.exportMyData(context) }, enabled = busy == null)
                    SmallTextButton(t("Delete account"), { confirmDelete = true }, color = Palette.Alarm, enabled = busy == null && !locked)
                    SmallTextButton(t("Sign out"), vm::signOut, color = Palette.TextDim, enabled = busy == null && !locked)
                }
                serverConfig?.privacyUrl?.let { url -> SmallTextButton(t("Privacy policy"), { openUrl(context, url) }, color = Palette.TextDim) }
            }
            if (server is CloudSync.ServerState.Ok && vm.cloud.analysisEnabled && analyses.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(t("Analyses"), style = MaterialTheme.typography.titleSmall)
                analyses.take(6).forEach { a ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Palette.Surface)
                            .clickable { open = a.key }
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(a.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        AnalysisStatusBadge(a)
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        var typed by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(t("Delete your account?")) },
            text = {
                Column {
                    Text(
                        t("This permanently deletes your account and every file and analysis stored on the server. ") +
                            t("Logs on this phone are not touched. Type your e-mail address to confirm."),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(typed, { typed = it }, singleLine = true, placeholder = { Text(email) }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                SmallTextButton(t("Delete everything"), {
                    confirmDelete = false
                    vm.deleteAccount()
                }, color = Palette.Alarm, enabled = typed.trim().equals(email, ignoreCase = true))
            },
            dismissButton = { SmallTextButton(t("Cancel"), { confirmDelete = false }, color = Palette.TextDim) },
            containerColor = Palette.CardHigh,
        )
    }

    open?.let { key ->
        AnalysisDialog(vm, key, onDismiss = { open = null })
    }
}

private fun openUrl(context: android.content.Context, url: String) {
    try {
        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: android.content.ActivityNotFoundException) {
        Toast.makeText(context, t("No browser found"), Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.heightIn(min = 52.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
        )
    }
}

/**
 * The files of the most recent drive or recording: the newest log/trip/decode file plus anything
 * finished within 10 minutes before it (a drive produces a CSV and a trip summary together).
 * Debug logs and car profiles are not "drives" and don't count.
 */
fun lastSession(items: Collection<CloudSync.Item>): List<CloudSync.Item>? {
    val drives = items.filter { it.kind == "log" || it.kind == "trip" || it.kind == "decode" }
    val newest = drives.maxOfOrNull { it.modified } ?: return null
    return drives.filter { newest - it.modified <= 10 * 60_000 }
}

/** Small badge next to a log or recording: uploaded / waiting / failed. */
@Composable
fun UploadBadge(item: CloudSync.Item?) {
    when (item?.status) {
        null -> Unit
        CloudSync.Status.DONE -> Badge(t("Uploaded"), BadgeKind.CONFIRMED)
        CloudSync.Status.UPLOADING -> Badge(t("Uploading"), BadgeKind.DATABASE)
        CloudSync.Status.PENDING -> Badge(t("Waiting"), BadgeKind.NEUTRAL)
        CloudSync.Status.ERROR -> Badge(t("Upload failed"), BadgeKind.REJECTED)
    }
}

@Composable
private fun AnalysisStatusBadge(a: CloudSync.LocalAnalysis) {
    when (a.status) {
        "done" -> Badge(t("Done"), BadgeKind.CONFIRMED)
        "error" -> Badge(t("Failed"), BadgeKind.REJECTED)
        else -> Badge(t("Working"), BadgeKind.DATABASE)
    }
}

/**
 * "Ask Claude" for one or more files: optional question, then the live status and the answer.
 * Only call when the server reports analysis is enabled.
 */
@Composable
fun AskClaudeDialog(
    title: String,
    files: List<Pair<File, String>>,
    onDismiss: () -> Unit,
    vm: CloudViewModel = viewModel(),
) {
    var key by remember { mutableStateOf<Long?>(null) }
    var question by remember { mutableStateOf("") }
    val k = key
    if (k != null) {
        AnalysisDialog(vm, k, onDismiss)
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.CardHigh,
        title = { Text(t("Ask Claude")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(
                    files.joinToString("\n") { "• ${it.first.name}" },
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                )
                OutlinedTextField(
                    question, { question = it }, label = { Text(t("Question (optional)")) },
                    placeholder = { Text(t("e.g. Is the warm-up normal? What could DID 1100 be?")) },
                    modifier = Modifier.fillMaxWidth(), minLines = 2,
                )
                Text(
                    t("Runs on your server with your Anthropic key; billed per use (typically a few cents)."),
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
                )
            }
        },
        confirmButton = { SmallTextButton(t("Send"), { key = vm.cloud.analyze(files, question.trim(), title) }) },
        dismissButton = { SmallTextButton(t("Cancel"), onDismiss, color = Palette.TextDim) },
    )
}

/** Shows one analysis (live while it runs). */
@Composable
fun AnalysisDialog(vm: CloudViewModel, key: Long, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val analyses by vm.analyses.collectAsStateWithLifecycle()
    val a = analyses.firstOrNull { it.key == key }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(a?.finished) {
        while (a != null && !a.finished) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.CardHigh,
        title = { Text(a?.title ?: "Analysis") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                when {
                    a == null -> Text(t("Not found."))
                    !a.finished -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), color = Palette.Accent, strokeWidth = 3.dp)
                        Spacer(Modifier.size(12.dp))
                        val secs = (now - a.key) / 1000
                        Text(
                            when (a.status) {
                                "uploading" -> t("Uploading files…")
                                "queued" -> t("Waiting for the server…")
                                else -> t("Claude is analysing… %1\$s:%2\$s", secs / 60, String.format(Locale.ROOT, "%02d", secs % 60))
                            },
                        )
                    }
                    a.status == "error" -> Text(a.error ?: "Failed.", color = Palette.Alarm)
                    else -> {
                        if (a.question.isNotBlank()) {
                            Text(t("Question: %1\$s", a.question), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                            Spacer(Modifier.height(8.dp))
                        }
                        SelectionContainer { Text(a.result.orEmpty(), style = MaterialTheme.typography.bodyLarge) }
                        a.notes.forEach {
                            Spacer(Modifier.height(6.dp))
                            Text(t("Note: %1\$s", it), style = MaterialTheme.typography.bodySmall, color = Palette.Guess)
                        }
                        Spacer(Modifier.height(8.dp))
                        val cost = CloudSync.estimateUsd(a.model, a.inputTokens, a.outputTokens)
                        Text(
                            listOfNotNull(
                                a.model,
                                a.inputTokens?.let { t("%1\$s in / %2\$s out tokens", it, a.outputTokens) },
                                cost?.let { String.format(Locale.ROOT, "≈ $%.2f", it) },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint,
                        )
                    }
                }
            }
        },
        confirmButton = { SmallTextButton(t("Close"), onDismiss) },
        dismissButton = {
            if (a?.status == "done") {
                Row {
                    SmallTextButton(t("Copy"), {
                        Share.copyText(context, "Analysis", a.result.orEmpty())
                        Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                    })
                    SmallTextButton(t("Delete"), {
                        vm.cloud.deleteAnalysis(key)
                        onDismiss()
                    }, color = Palette.Alarm)
                }
            }
        },
    )
}
