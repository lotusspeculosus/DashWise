package com.dashwise.ui.settings

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.BuildConfig
import com.dashwise.cloud.CloudSync
import com.dashwise.ui.cloud.CloudCard
import com.dashwise.ui.components.ScreenTitle
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.connect.AdapterTrafficCard
import com.dashwise.ui.connect.CarCard
import com.dashwise.ui.connect.ConnectionSettings
import com.dashwise.ui.container
import com.dashwise.ui.decode.DecodeScreen
import com.dashwise.ui.drive.AutoTilesCard
import com.dashwise.ui.drive.DisplaySettingsCard
import com.dashwise.ui.drive.DriveViewModel
import com.dashwise.ui.drive.DrivingSettingsCard
import com.dashwise.ui.drive.LockedNotice
import com.dashwise.ui.scanner.ScannerScreen
import com.dashwise.ui.theme.Dimens
import com.dashwise.ui.theme.Palette

/** The pages of the Settings tab. [inList] false = only reachable from inside another page. */
enum class SettingsPage(val title: String, val subtitle: String, val inList: Boolean = true) {
    CONNECTION("Connection", "Adapter, scanning, auto-connect, simulator"),
    CLOUD("Cloud backup", "Google sign-in, uploading, download or delete your data"),
    DRIVING("Driving", "Automatic trips, cool-down timer, warm-up guide, lock while driving"),
    ANDROID_AUTO("Android Auto", "The six cards on the car screen"),
    DISPLAY("Display", "Night mode, dimming, metric or imperial"),
    YOUR_CAR("Your car", "Which values your engine supports"),
    PRIVACY("Privacy", "What is stored, what is uploaded"),
    ADVANCED("Advanced", "Scanner, Decode, adapter traffic, debug log"),
    ABOUT("About", "Version, what you need, safety, legal"),
    SCANNER("Scanner", "Mode 22 DID scanner", inList = false),
    DECODE("Decode", "Find what manufacturer values and engine data bytes mean", inList = false),
}

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val server = c.cloud.server
    val serverConfig = c.cloud.serverConfig
    val localIdTest = c.localIdTest
    val session = c.session.state
}

/**
 * Settings tab: a list of sections; each opens its own page. Back (system back or "‹ Settings")
 * returns to the list. [page] is owned by the caller so the Car screen can open a page directly.
 */
@Composable
fun SettingsScreen(page: SettingsPage?, onPage: (SettingsPage?) -> Unit) {
    BackHandler(enabled = page != null) {
        onPage(if (page == SettingsPage.SCANNER || page == SettingsPage.DECODE) SettingsPage.ADVANCED else null)
    }
    when (page) {
        null -> SettingsList(onPage)
        // Scanner and Decode are full screens of their own, with a small back bar on top.
        SettingsPage.SCANNER, SettingsPage.DECODE -> Column(Modifier.fillMaxSize()) {
            BackBar(page.title) { onPage(SettingsPage.ADVANCED) }
            Box(Modifier.weight(1f)) { if (page == SettingsPage.SCANNER) ScannerScreen() else DecodeScreen() }
        }
        else -> Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(Dimens.Gap),
        ) {
            BackBar(page.title) { onPage(null) }
            LockedNotice()
            Column(Modifier.widthIn(max = 900.dp), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                PageContent(page, onPage)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SettingsList(onPage: (SettingsPage) -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.ScreenPadding, vertical = 12.dp),
    ) {
        ScreenTitle("Settings")
        Spacer(Modifier.height(8.dp))
        SectionCard(modifier = Modifier.widthIn(max = 900.dp)) {
            SettingsPage.entries.filter { it.inList }.forEach { p ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onPage(p) }
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(p.title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(p.subtitle, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                    }
                    Text("›", style = MaterialTheme.typography.headlineSmall, color = Palette.TextFaint)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun BackBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SmallTextButton("‹ Settings", onBack, color = Palette.Accent)
        Spacer(Modifier.weight(1f))
        Text(title, style = MaterialTheme.typography.titleLarge, color = Palette.Text, modifier = Modifier.padding(end = 8.dp))
    }
}

@Composable
private fun PageContent(page: SettingsPage, onPage: (SettingsPage?) -> Unit) {
    val driveVm: DriveViewModel = viewModel()
    when (page) {
        SettingsPage.CONNECTION -> ConnectionSettings()
        SettingsPage.CLOUD -> CloudCard()
        SettingsPage.DRIVING -> DrivingSettingsCard(driveVm)
        SettingsPage.ANDROID_AUTO -> AutoTilesCard(driveVm)
        SettingsPage.DISPLAY -> DisplaySettingsCard(driveVm)
        SettingsPage.YOUR_CAR -> CarCard()
        SettingsPage.PRIVACY -> PrivacyCard()
        SettingsPage.ADVANCED -> {
            SectionCard(title = "Tools", subtitle = "For finding values the standard OBD list doesn't have. Kept out of the way here because most people never need them.") {
                ToolRow("Scanner (mode 22)", "Sweeps manufacturer DIDs on one control unit. Many engines refuse mode 22 – Suzuki engines too, so on those it finds nothing") { onPage(SettingsPage.SCANNER) }
                ToolRow("Decode", "Works out what a value means: DIDs the scanner found, or the bytes of the engine data block 21 00 (appears by itself on Suzuki engines). Suggestions stay guesses until you confirm") { onPage(SettingsPage.DECODE) }
            }
            if (BuildConfig.DEBUG) LocalIdTestCard()
            AdapterTrafficCard()
        }
        SettingsPage.ABOUT -> AboutCard()
        SettingsPage.SCANNER, SettingsPage.DECODE -> Unit // handled in SettingsScreen
    }
}

@Composable
private fun ToolRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).heightIn(min = 64.dp).padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
        }
        Text("›", style = MaterialTheme.typography.headlineSmall, color = Palette.TextFaint)
    }
}

/** Debug builds: the one-off service 21 live check (see scan/LocalIdTest.kt). */
@Composable
private fun LocalIdTestCard(vm: SettingsViewModel = viewModel()) {
    val st by vm.localIdTest.state.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val ready = session is com.dashwise.elm.ObdSession.State.Ready
    SectionCard(
        title = "Service 21 test (test build)",
        subtitle = "Sends the read-only engine request 21 00 every 2 s for 15 minutes " +
            "and logs the raw answers next to coolant, intake air, MAF, rpm and battery. Start it parked, then drive. " +
            "Nothing else in the app uses this.",
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (st.running) {
                SmallTextButton("Stop", { vm.localIdTest.stop() }, color = Palette.Alarm)
            } else {
                SmallTextButton("Start test", { vm.localIdTest.start() }, color = Palette.Accent, enabled = ready)
            }
            Spacer(Modifier.weight(1f))
            Text(
                when {
                    st.running -> "Sample ${st.sample} / ${st.total} · ${(st.total - st.sample) * 2 / 60} min left"
                    !ready -> "Connect to the car first"
                    st.sample > 0 -> "Done – ${st.sample} samples logged"
                    else -> "Not run yet"
                },
                style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
            )
        }
        st.last?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = Palette.Text)
        }
    }
}

@Composable
private fun PrivacyCard(vm: SettingsViewModel = viewModel()) {
    val cfg by vm.serverConfig.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SectionCard(title = "Privacy") {
        Text("On this phone", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            "Logs, trips and recordings stay on the phone unless you switch on uploading (Settings → Cloud backup). " +
                "The app does not use GPS or your location.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(10.dp))
        Text("When uploading", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            "The server stores your e-mail address, your Google account id and the files you upload. Only you can see them. " +
                "Before upload the app removes Bluetooth addresses, names of nearby devices, the phone model and your VIN.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(10.dp))
        Text("Your rights", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            "Download or delete everything at any time in Settings → Cloud backup, or on the account web page.",
            style = MaterialTheme.typography.bodyMedium,
        )
        cfg?.privacyUrl?.let { url ->
            Spacer(Modifier.height(6.dp))
            Row {
                SmallTextButton("Privacy policy", { open(context, url) })
                cfg?.accountUrl?.let { a -> SmallTextButton("Account page", { open(context, a) }) }
            }
        }
    }
}

@Composable
private fun AboutCard(vm: SettingsViewModel = viewModel()) {
    val server by vm.server.collectAsStateWithLifecycle()
    val cfg by vm.serverConfig.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SectionCard(title = "DashWise", subtitle = "Live engine data, trip logging and car health for Android and Android Auto") {
        AboutRow(
            "Version",
            "${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})" + if (BuildConfig.DEBUG) " · test build" else "",
        )
        AboutRow(
            "Cloud backup",
            when (val s = server) {
                is CloudSync.ServerState.Ok -> "Connected"
                is CloudSync.ServerState.Failed -> "Not reachable right now"
                CloudSync.ServerState.NotSet -> "Not signed in"
                CloudSync.ServerState.Unknown -> "Checking…"
            },
        )
    }
    SectionCard(title = "What you need") {
        AboutRow("Adapter", "An ELM327-compatible Bluetooth LE (Bluetooth 4.0) OBD2 adapter. Tested with the Vgate iCar Pro BLE.")
        AboutRow("Car", "Any car whose OBD2 port uses CAN 11-bit at 500 kbit/s – that is most petrol and diesel cars from about 2008 on.")
        AboutRow("Phone", "Android 8.0 or newer. Android Auto is optional.")
    }
    SectionCard(title = "Safe by design") {
        Text(
            "DashWise only reads. It can send nothing but the standard read requests (OBD services 01, 03, 09 and 22) " +
                "and one Suzuki read request for the engine data block (21 00). " +
                "Writing settings, clearing trouble codes, actuator tests and resets are blocked in the code, so the app cannot change anything in your car.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Keep your eyes on the road. Values are for information only and are not a replacement for a workshop diagnosis.",
            style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
        )
    }
    SectionCard(title = "Legal") {
        Text(
            "DashWise is an independent app. It is not made by, affiliated with or endorsed by any car maker, Vgate or Google. " +
                "Product names are used only to describe compatibility. Android and Android Auto are trademarks of Google LLC.",
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
        cfg?.privacyUrl?.let { url ->
            Spacer(Modifier.height(6.dp))
            Row {
                SmallTextButton("Privacy policy", { open(context, url) })
                cfg?.accountUrl?.let { a -> SmallTextButton("Manage your data", { open(context, a) }) }
            }
        }
    }
}

@Composable
private fun AboutRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun open(context: android.content.Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: android.content.ActivityNotFoundException) {
        // no browser – nothing to do
    }
}
