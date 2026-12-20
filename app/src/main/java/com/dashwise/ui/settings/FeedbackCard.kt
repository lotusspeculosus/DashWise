package com.dashwise.ui.settings

import com.dashwise.i18n.t

import android.app.Application
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.BuildConfig
import com.dashwise.DebugLog
import com.dashwise.PrivacyScrubber
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.ChoiceChip
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.container
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A report waiting to be opened in the feedback form (set by "Send connection report"). */
object FeedbackPrefill {
    val pending = MutableStateFlow<String?>(null)
}

/** Settings → Feedback & ideas: send an idea, problem or question to the developer, anonymously. */
class FeedbackViewModel(app: Application) : AndroidViewModel(app) {
    private val cloud = container.cloud

    data class Form(
        val kind: String = "idea",
        val message: String = "",
        val contact: String = "",
        val attachLog: Boolean = false,
        val sending: Boolean = false,
        val sentNumber: Int? = null,
        val error: String? = null,
    ) {
        val canSend: Boolean get() = !sending && message.trim().length >= 5
    }

    private val _form = MutableStateFlow(Form())
    val form: StateFlow<Form> = _form.asStateFlow()

    init {
        // "Send connection report" from the connection card: a problem report with the log attached.
        viewModelScope.launch {
            FeedbackPrefill.pending.collect { msg ->
                if (msg != null) {
                    _form.value = Form(kind = "problem", message = msg, attachLog = true)
                    FeedbackPrefill.pending.value = null
                }
            }
        }
    }
    val available: Boolean get() = cloud.canSendFeedback

    fun update(f: (Form) -> Form) = _form.update { f(it).copy(error = null, sentNumber = null) }

    fun send() {
        val f = _form.value
        if (!f.canSend) return
        _form.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                val log = if (f.attachLog) withContext(Dispatchers.IO) { scrubbedLog() } else null
                val number = cloud.sendFeedback(
                    f.kind, f.message.trim(), f.contact.trim().ifEmpty { null }, log,
                    appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})" + if (BuildConfig.DEBUG && BuildConfig.TEST_TOOLS) " test" else "",
                    android = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                )
                DebugLog.log("FEEDBACK", "sent (#$number, ${f.kind}${if (log != null) ", with log" else ""})")
                _form.value = Form(kind = f.kind, sentNumber = number) // clear the text after sending
            } catch (e: Exception) {
                _form.update { it.copy(sending = false, error = e.message ?: t("Could not send – try again later.")) }
            }
        }
    }

    /** The last ~250 kB of the debug log with Bluetooth addresses, device names, phone model and VIN removed. */
    private fun scrubbedLog(): String? {
        val kept = ArrayDeque<String>()
        var length = 0
        files@ for (file in DebugLog.filesForSharing().asReversed()) { // newest first: older ones are rarely needed
            for (line in file.readLines().asReversed()) {
                val s = PrivacyScrubber.scrubLine(line)
                if (length + s.length > 250_000) break@files
                kept.addFirst(s)
                length += s.length + 1
            }
        }
        return if (kept.isEmpty()) null else kept.joinToString("\n", postfix = "\n")
    }
}

@Composable
fun FeedbackCard(vm: FeedbackViewModel = viewModel()) {
    val f by vm.form.collectAsStateWithLifecycle()
    SectionCard(
        title = t("Feedback & ideas"),
        subtitle = t("Missing a value, a gauge, a feature? Found a bug? Every message is read and helps make DashWise better."),
    ) {
        if (!vm.available) {
            Text(t("This build has no feedback server set up."), style = MaterialTheme.typography.bodyMedium, color = Palette.Warn)
            return@SectionCard
        }
        Text(t("What is it about?"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("idea" to "Idea", "problem" to "Problem", "question" to "Question", "other" to "Other").forEach { (k, label) ->
                ChoiceChip(label, f.kind == k, enabled = !f.sending) { vm.update { it.copy(kind = k) } }
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = f.message,
            onValueChange = { v -> vm.update { it.copy(message = v.take(4000)) } },
            label = {
                Text(
                    when (f.kind) {
                        "idea" -> t("Your idea – what should DashWise do?")
                        "problem" -> t("What happened, and what did you expect?")
                        "question" -> t("Your question")
                        else -> t("Your message")
                    },
                )
            },
            enabled = !f.sending,
            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
        )
        Text("${f.message.length} / 4000", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = f.contact,
            onValueChange = { v -> vm.update { it.copy(contact = v.take(200)) } },
            label = { Text(t("Your e-mail (optional – only if you'd like a reply)")) },
            singleLine = true,
            enabled = !f.sending,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                f.attachLog, { c -> vm.update { it.copy(attachLog = c) } }, enabled = !f.sending,
                colors = CheckboxDefaults.colors(checkedColor = Palette.Accent, checkmarkColor = Palette.OnAccent),
            )
            Text(
                t("Attach the debug log (helps with problems). Bluetooth addresses, nearby device names, the phone model and your VIN are removed first."),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
        }
        Spacer(Modifier.height(12.dp))
        BigButton(if (f.sending) "Sending…" else "Send", vm::send, enabled = f.canSend)
        Spacer(Modifier.height(8.dp))
        when {
            f.sentNumber != null -> Text(t("Thank you! Your message arrived (#%1\$s).", f.sentNumber), style = MaterialTheme.typography.bodyMedium, color = Palette.Ok)
            f.error != null -> Text(f.error!!, style = MaterialTheme.typography.bodyMedium, color = Palette.Alarm)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            t("Sent anonymously: not linked to your account, no location. Sent along: your message, the type, the app and ") +
                t("Android version, your e-mail only if you fill it in, and the debug log only if ticked. See Settings → Privacy."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
        )
    }
}
