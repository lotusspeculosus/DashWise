package com.dashwise.ui.settings

import com.dashwise.i18n.t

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
    CONNECTION("Connection", t("Adapter, scanning, auto-connect, simulator")),
    CLOUD(t("Cloud backup"), t("Google sign-in, uploading, download or delete your data")),
    DRIVING("Driving", t("Automatic trips, cool-down timer, warm-up guide, lock while driving")),
    ANDROID_AUTO(t("Android Auto"), t("Car screen: tiles or list, warnings"), inList = com.dashwise.BuildConfig.ENABLE_ANDROID_AUTO),
    DISPLAY("Display", t("Night mode, dimming, metric or imperial")),
    CARS("Cars", t("Several cars, each with its own trips and settings, recognised by VIN")),
    MAINTENANCE("Maintenance", t("Oil change and service reminders, odometer, service history")),
    YOUR_CAR(t("Your car"), t("Which values your engine supports")),
    DIAGNOSIS("Diagnosis", t("Trouble codes explained, emission readiness, freeze frame")),
    PERFORMANCE("Performance", t("0–100, 80–120 and 1/4 mile timers, G-force meter")),
    PRIVACY("Privacy", t("What is stored, what is uploaded")),
    ADVANCED("Advanced", t("Scanner, Decode, adapter traffic, debug log")),
    FEEDBACK(t("Feedback & ideas"), t("Send an idea, a problem or a question to the developer")),
    ABOUT("About", t("Version, what you need, safety, legal")),
    SCANNER("Scanner", t("Mode 22 DID scanner"), inList = false),
    DECODE("Decode", t("Find what manufacturer values and engine data bytes mean"), inList = false),
    COMPAT(t("Compatibility report"), t("What this car supports"), inList = false),
    DEEP_SCAN(t("Help add your car"), t("Find your car's own values"), inList = false),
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
            BackBar(t(page.title)) { onPage(SettingsPage.ADVANCED) }
            Box(Modifier.weight(1f)) { if (page == SettingsPage.SCANNER) ScannerScreen() else DecodeScreen() }
        }
        else -> Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(Dimens.Gap),
        ) {
            BackBar(t(page.title)) { onPage(null) }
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
        ScreenTitle(t("Settings"))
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
                        Text(t(p.title), style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                        Text(t(p.subtitle), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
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
        SmallTextButton(t("‹ Settings"), onBack, color = Palette.Accent)
        Spacer(Modifier.weight(1f))
        Text(title, style = MaterialTheme.typography.titleLarge, color = Palette.Text, modifier = Modifier.padding(end = 8.dp))
    }
}

@Composable
private fun PageContent(page: SettingsPage, onPage: (SettingsPage?) -> Unit) {
    val driveVm: DriveViewModel = viewModel()
    when (page) {
        SettingsPage.CONNECTION -> {
            ConnectionSettings()
            SectionCard(title = t("This car")) {
                ToolRow(t("Compatibility report"), t("What this car reports and which values work. Made automatically on the first connection")) { onPage(SettingsPage.COMPAT) }
                ToolRow(t("Help add your car"), t("A read-only deep scan that finds your car's own values, so they can be added for your make")) { onPage(SettingsPage.DEEP_SCAN) }
            }
        }
        SettingsPage.COMPAT -> com.dashwise.ui.compat.CompatCard(onHelpAddCar = { onPage(SettingsPage.DEEP_SCAN) })
        SettingsPage.DEEP_SCAN -> com.dashwise.ui.deepscan.DeepScanCard()
        SettingsPage.CLOUD -> CloudCard()
        SettingsPage.DRIVING -> DrivingSettingsCard(driveVm)
        SettingsPage.ANDROID_AUTO -> AutoTilesCard(driveVm)
        SettingsPage.DISPLAY -> DisplaySettingsCard(driveVm)
        SettingsPage.CARS -> CarsCard()
        SettingsPage.MAINTENANCE -> MaintenanceCard()
        SettingsPage.YOUR_CAR -> CarCard()
        SettingsPage.DIAGNOSIS -> DiagnosisCard()
        SettingsPage.PERFORMANCE -> PerformanceCard()
        SettingsPage.PRIVACY -> PrivacyCard()
        SettingsPage.ADVANCED -> {
            SectionCard(title = t("Tools"), subtitle = t("For finding values the standard OBD list doesn't have. Kept out of the way here because most people never need them.")) {
                ToolRow(t("Scanner (mode 22)"), t("Sweeps manufacturer DIDs on one control unit. Many engines refuse mode 22 – Suzuki engines too, so on those it finds nothing")) { onPage(SettingsPage.SCANNER) }
                ToolRow("Decode", t("Works out what a value means: DIDs the scanner found, or the bytes of the engine data block 21 00 (appears by itself on Suzuki engines). Suggestions stay guesses until you confirm")) { onPage(SettingsPage.DECODE) }
            }
            if (BuildConfig.DEBUG && BuildConfig.TEST_TOOLS) LocalIdTestCard()
            AdapterTrafficCard()
        }
        SettingsPage.FEEDBACK -> FeedbackCard()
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
        title = t("Service 21 test (test build)"),
        subtitle = t("Sends the read-only engine request 21 00 every 2 s for 15 minutes ") +
            t("and logs the raw answers next to coolant, intake air, MAF, rpm and battery. Start it parked, then drive. ") +
            t("Nothing else in the app uses this."),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (st.running) {
                SmallTextButton(t("Stop"), { vm.localIdTest.stop() }, color = Palette.Alarm)
            } else {
                SmallTextButton(t("Start test"), { vm.localIdTest.start() }, color = Palette.Accent, enabled = ready)
            }
            Spacer(Modifier.weight(1f))
            Text(
                when {
                    st.running -> t("Sample %1\$s / %2\$s · %3\$s min left", st.sample, st.total, (st.total - st.sample) * 2 / 60)
                    !ready -> t("Connect to the car first")
                    st.sample > 0 -> t("Done – %1\$s samples logged", st.sample)
                    else -> t("Not run yet")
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
    SectionCard(title = t("Privacy")) {
        Text(t("On this phone"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            t("Logs, trips and recordings stay on the phone unless you switch on uploading (Settings → Cloud backup). ") +
                t("The app does not use GPS or your location."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(10.dp))
        Text(t("When uploading"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            t("The server stores your e-mail address, your Google account id and the files you upload. Only you can see them. ") +
                t("Before upload the app removes Bluetooth addresses, names of nearby devices, the phone model and your VIN."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(10.dp))
        Text(t("Feedback"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            t("Feedback (Settings → Feedback & ideas) is sent anonymously: your message, its type, the app and Android version, ") +
                t("your e-mail only if you fill it in, and a scrubbed debug log only if you tick it."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(10.dp))
        Text(t("Compatibility reports"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            t("Only uploaded if you agree (asked once): which standard values the car supports, the protocol, the maker code (VIN 1–3) and model year, ") +
                t("the app and Android version, the adapter name, a random tester id and a nickname if you give one. Never the full VIN, never your location."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(10.dp))
        Text(t("Your rights"), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
        Text(
            t("Download or delete everything at any time in Settings → Cloud backup, or on the account web page."),
            style = MaterialTheme.typography.bodyMedium,
        )
        cfg?.privacyUrl?.let { url ->
            Spacer(Modifier.height(6.dp))
            Row {
                SmallTextButton(t("Privacy policy"), { open(context, url) })
                cfg?.accountUrl?.let { a -> SmallTextButton(t("Account page"), { open(context, a) }) }
            }
        }
    }
}

@Composable
private fun AboutCard(vm: SettingsViewModel = viewModel()) {
    val server by vm.server.collectAsStateWithLifecycle()
    val cfg by vm.serverConfig.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SectionCard(title = t("DashWise"), subtitle = t("Live engine data, trip logging and car health for Android and Android Auto")) {
        AboutRow(
            t("Version"),
            t("%1\$s (build %2\$s)", BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE) + if (BuildConfig.DEBUG && BuildConfig.TEST_TOOLS) t(" · test build") else "",
        )
        AboutRow(
            t("Cloud backup"),
            when (val s = server) {
                is CloudSync.ServerState.Ok -> t("Connected")
                is CloudSync.ServerState.Failed -> t("Not reachable right now")
                CloudSync.ServerState.NotSet -> t("Not signed in")
                CloudSync.ServerState.Unknown -> t("Checking…")
            },
        )
    }
    UpdateCard()
    SectionCard(title = t("What you need")) {
        AboutRow(t("Adapter"), t("An ELM327-compatible OBD2 adapter with Bluetooth LE or classic Bluetooth. Tested with the Vgate iCar Pro BLE."))
        AboutRow(t("Car"), t("Any car whose OBD2 port uses CAN 11-bit at 500 kbit/s – that is most petrol and diesel cars from about 2008 on."))
        AboutRow(t("Phone"), t("Android 8.0 or newer. Android Auto is optional."))
    }
    SectionCard(title = t("Safe by design")) {
        Text(
            t("DashWise only reads. It can send nothing but the standard read requests (OBD services 01, 03, 09 and 22) ") +
                t("and one Suzuki read request for the engine data block (21 00). ") +
                t("Writing settings, clearing trouble codes, actuator tests and resets are blocked in the code, so the app cannot change anything in your car."),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            t("Keep your eyes on the road. Values are for information only and are not a replacement for a workshop diagnosis."),
            style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim,
        )
    }
    SectionCard(title = t("Legal")) {
        Text(
            t("DashWise is an independent app. It is not made by, affiliated with or endorsed by any car maker, Vgate or Google. ") +
                t("Product names are used only to describe compatibility. Android and Android Auto are trademarks of Google LLC."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
        cfg?.privacyUrl?.let { url ->
            Spacer(Modifier.height(6.dp))
            Row {
                SmallTextButton(t("Privacy policy"), { open(context, url) })
                cfg?.accountUrl?.let { a -> SmallTextButton(t("Manage your data"), { open(context, a) }) }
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
