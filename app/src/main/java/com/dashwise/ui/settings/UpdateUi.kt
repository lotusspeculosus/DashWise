package com.dashwise.ui.settings

import android.app.Application
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.ObdApp
import com.dashwise.i18n.t
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.ConfidenceBar
import com.dashwise.ui.components.GhostButton
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.theme.Palette
import com.dashwise.update.UpdateJobService
import com.dashwise.update.Updater

class UpdateViewModel(app: Application) : AndroidViewModel(app) {
    private val c = (app as ObdApp).container
    val updater: Updater = c.updater
    val state = updater.state
    val available: Boolean get() = updater.available

    var auto by mutableStateOf(c.prefs.autoUpdate)
        private set
    var wifiOnly by mutableStateOf(c.prefs.updateWifiOnly)
        private set
    val lastCheck: Long get() = c.prefs.updateLastCheck
    val outsidePlayTag: Boolean by lazy { updater.installedOutsidePlayTag() }

    fun changeAuto(on: Boolean) {
        auto = on
        c.prefs.autoUpdate = on
        if (on) {
            UpdateJobService.schedule(getApplication())
            updater.checkSoon()
        } else {
            UpdateJobService.cancel(getApplication())
        }
    }

    fun changeWifiOnly(on: Boolean) {
        wifiOnly = on
        c.prefs.updateWifiOnly = on
    }

    fun checkNow() = updater.checkSoon(manual = true)
}

/** Settings → About: app updates from your own server. */
@Composable
fun UpdateCard(vm: UpdateViewModel = viewModel()) {
    val context = LocalContext.current
    val st by vm.state.collectAsStateWithLifecycle()
    SectionCard(title = t("App updates")) {
        if (!vm.available) {
            Text(t("No update server in this build."), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
            return@SectionCard
        }
        val busy = st is Updater.State.Checking || st is Updater.State.Downloading
        when (val s = st) {
            Updater.State.Idle -> if (vm.lastCheck > 0) StatusLine(t("Last checked: %1\$s", stamp(vm.lastCheck)), Palette.TextDim)
            Updater.State.Checking -> StatusLine(t("Checking for updates…"), Palette.TextDim)
            is Updater.State.UpToDate -> StatusLine(t("DashWise is up to date") + " ✓", Palette.Ok)
            is Updater.State.Available -> StatusLine(t("Update %1\$s is available", Updater.label(s.release)), Palette.Accent)
            is Updater.State.Downloading -> {
                val pct = if (s.release.size > 0) (s.done * 100 / s.release.size).toInt().coerceIn(0, 100) else 0
                StatusLine(t("Downloading update %1\$s… %2\$s", Updater.label(s.release), "$pct %"), Palette.Accent)
                ConfidenceBar(pct / 100f, Palette.Accent, Modifier.fillMaxWidth())
            }
            is Updater.State.Ready -> StatusLine(t("Update %1\$s is ready to install", Updater.label(s.release)), Palette.Ok)
            is Updater.State.Failed -> StatusLine(s.message, Palette.Warn)
        }
        val release = when (val s = st) {
            is Updater.State.Available -> s.release
            is Updater.State.Downloading -> s.release
            is Updater.State.Ready -> s.release
            else -> null
        }
        if (release != null && release.notes.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(t("What’s new"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
            Text(release.notes, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            when (st) {
                is Updater.State.Ready -> BigButton(t("Install"), {
                    vm.updater.install(context)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                })
                is Updater.State.Available -> BigButton(t("Download"), vm::checkNow)
                else -> {}
            }
            GhostButton(t("Check now"), vm::checkNow, enabled = !busy)
        }
        Spacer(Modifier.height(8.dp))
        Toggle(t("Download updates automatically"), vm.auto, true, vm::changeAuto)
        Toggle(t("Only download on Wi-Fi"), vm.wifiOnly, vm.auto, vm::changeWifiOnly)
        Spacer(Modifier.height(4.dp))
        Text(
            t("Updates come from your own server. Android shows its own install screen – nothing is installed without your OK."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
        if (vm.outsidePlayTag || st is Updater.State.Ready) {
            Spacer(Modifier.height(6.dp))
            Text(
                t("After an update installed this way, Android Auto may treat DashWise as sideloaded. If it disappears from the car screen, install it once more over USB with adb install -i com.android.vending, or turn on Unknown sources in Android Auto’s developer settings."),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint,
            )
        }
    }
}

@Composable
private fun StatusLine(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = color)
}

@Composable
private fun Toggle(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (enabled) Palette.Text else Palette.TextFaint)
        Switch(
            checked = checked, onCheckedChange = onChange, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnAccent),
        )
    }
}

private fun stamp(ms: Long): String =
    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(ms))
