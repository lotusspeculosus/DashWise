package com.dashwise.ui.settings

import com.dashwise.i18n.t

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.obd.Diagnostics
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.container
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Settings → Diagnosis: trouble codes explained, emission readiness, freeze frame (all read-only). */
class DiagnosisViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val session = c.session.state

    data class State(
        val busy: String? = null,
        val codes: Map<String, List<String>>? = null,
        val readiness: Diagnostics.Readiness? = null,
        val readinessMissing: Boolean = false,
        val freeze: ObdSession.FreezeFrame? = null,
        val freezeRead: Boolean = false,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val freezeAllowed: Boolean get() = c.session.freezeFrameAllowed

    init {
        Diagnostics.load(app)
    }

    fun readAll() = viewModelScope.launch {
        try {
            _state.update { it.copy(busy = t("Reading trouble codes…"), error = null) }
            val codes = c.session.readDtcs()
            _state.update { it.copy(codes = codes, busy = t("Reading emission readiness…")) }
            val r = c.session.readReadiness()
            _state.update { it.copy(readiness = r, readinessMissing = r == null) }
            if (freezeAllowed) {
                _state.update { it.copy(busy = t("Reading freeze frame…")) }
                val f = c.session.readFreezeFrame()
                _state.update { it.copy(freeze = f, freezeRead = true) }
            }
            _state.update { it.copy(busy = null) }
        } catch (e: ObdException) {
            _state.update { it.copy(busy = null, error = e.message ?: t("Could not read – is the ignition on?")) }
        }
    }
}

@Composable
fun DiagnosisCard(vm: DiagnosisViewModel = viewModel()) {
    val st by vm.state.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val ready = session is ObdSession.State.Ready

    SectionCard(title = t("Diagnosis"), subtitle = t("Trouble codes in plain language, emission readiness and freeze frame. Read-only: nothing is changed or cleared.")) {
        BigButton(st.busy ?: t("Read now"), vm::readAll, enabled = ready && st.busy == null)
        if (!ready) Text(t("Connect to the car first (ignition on)."), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
        st.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.Alarm) }
    }

    // ---- trouble codes ----
    SectionCard(title = t("Trouble codes")) {
        val codes = st.codes
        when {
            codes == null -> Text(t("Not read yet."), color = Palette.TextDim)
            codes.values.all { it.isEmpty() } -> Text(t("No stored trouble codes ✓"), color = Palette.Ok, style = MaterialTheme.typography.titleMedium)
            else -> codes.forEach { (ecu, list) ->
                list.forEach { code -> DtcRow(Diagnostics.describe(code), ecu) }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            t("DashWise cannot clear codes (read-only on purpose). A code that stays after repair is cleared by a workshop or comes back if the fault is still there."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
        )
    }

    // ---- readiness ----
    SectionCard(title = t("Emission readiness"), subtitle = t("The engine's own self-tests. An emission test that uses OBD wants them all complete and no warning light.")) {
        val r = st.readiness
        when {
            r == null && st.readinessMissing -> Text(t("The engine does not report readiness."), color = Palette.TextDim)
            r == null -> Text(t("Not read yet."), color = Palette.TextDim)
            else -> {
                val (headline, color) = when {
                    r.milOn -> t("Warning light is on – not ready") to Palette.Alarm
                    r.ready -> t("Ready – all %1\$s self-tests complete ✓", r.supported.size) to Palette.Ok
                    else -> t("Not ready yet – %1\$s of %2\$s self-tests still running", r.incomplete.size, r.supported.size) to Palette.Warn
                }
                Text(headline, style = MaterialTheme.typography.titleMedium, color = color)
                Spacer(Modifier.height(8.dp))
                r.supported.forEach { m ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (m.complete) "✓" else "…", color = if (m.complete) Palette.Ok else Palette.Warn, modifier = Modifier.width(24.dp))
                        Text(m.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text(if (m.complete) "complete" else t("not yet"), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                    }
                }
                if (!r.ready) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        t("Self-tests finish during normal driving: a cold start, then 15–20 minutes of mixed town and steady motorway driving, sometimes spread over a few days. ") +
                            t("They start again after the battery was disconnected or codes were cleared."),
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                    )
                }
                Text(t("%1\$s engine · %2\$s stored code(s) reported", if (r.diesel) "Diesel" else "Petrol", r.dtcCount), style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
            }
        }
    }

    // ---- freeze frame ----
    SectionCard(title = t("Freeze frame"), subtitle = t("The engine values saved at the moment a trouble code was stored – speed, temperature, load …")) {
        when {
            !vm.freezeAllowed -> Text(
                t("Not available yet: reading freeze frames (OBD mode 02) is not on the app's safety whitelist."),
                style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
            )
            !st.freezeRead -> Text(t("Not read yet."), color = Palette.TextDim)
            st.freeze == null -> Text(t("No freeze frame stored ✓"), color = Palette.Ok)
            else -> {
                val f = st.freeze!!
                f.dtc?.let { Text(t("Stored by %1\$s – %2\$s", it, Diagnostics.describe(it).description), style = MaterialTheme.typography.titleSmall) }
                Spacer(Modifier.height(6.dp))
                f.values.forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                        Text(value, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}

@Composable
private fun DtcRow(info: Diagnostics.DtcInfo, ecu: String) {
    val (sevText, sevColor) = when (info.severity) {
        3 -> t("Serious – have it checked now") to Palette.Alarm
        2 -> t("Have it checked soon") to Palette.Warn
        else -> t("Check when convenient") to Palette.TextDim
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(info.code, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
            Text(sevText, style = MaterialTheme.typography.labelMedium, color = sevColor)
        }
        Text(info.description, style = MaterialTheme.typography.bodyLarge)
        Text(
            info.system + (if (info.manufacturerSpecific) t(" · manufacturer-specific") else "") + t(" · reported by ") + ecuName(ecu),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
        )
    }
}

private fun ecuName(header: String): String = when (header) {
    "7E8" -> t("the engine (7E8)")
    "7E9" -> t("the transmission (7E9)")
    else -> header
}
