package com.dashwise.ui

import com.dashwise.i18n.t

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.AppContainer
import com.dashwise.ObdApp
import com.dashwise.R
import com.dashwise.ble.BleTransport
import com.dashwise.elm.ObdSession
import com.dashwise.ui.components.StatusPill
import com.dashwise.ui.components.formatValue
import com.dashwise.ui.car.CarScreen
import com.dashwise.ui.live.LiveScreen
import com.dashwise.ui.logger.LoggerScreen
import com.dashwise.ui.settings.SettingsPage
import com.dashwise.ui.settings.SettingsScreen
import com.dashwise.ui.drive.DriveViewModel
import com.dashwise.ui.drive.LocalDriving
import com.dashwise.ui.drive.NightModeController
import com.dashwise.ui.drive.TripSummaryDialog
import com.dashwise.ui.theme.NightState
import com.dashwise.ui.theme.Palette
import androidx.compose.foundation.clickable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.dashwise.ui.theme.DashWiseTheme
import com.dashwise.ui.theme.severityColor
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Always light status/navigation icons: the app is dark regardless of the system theme.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        intent?.getStringExtra(com.dashwise.garage.GarageStore.EXTRA_OPEN)?.let { pendingPage.value = it }
        setContent { DashWiseTheme { AppRoot() } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(com.dashwise.garage.GarageStore.EXTRA_OPEN)?.let { pendingPage.value = it }
    }

    companion object {
        /** A page a notification asked to open ("maintenance"). */
        val pendingPage = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    }

    override fun onStart() {
        super.onStart()
        (application as ObdApp).container.live.screenVisible = true
    }

    override fun onStop() {
        super.onStop()
        (application as ObdApp).container.live.screenVisible = false
        com.dashwise.DebugLog.flushSoon()
    }
}

val AndroidViewModel.container: AppContainer get() = getApplication<ObdApp>().container

enum class Tab(val label: String, @param:DrawableRes val icon: Int) {
    CAR("Car", R.drawable.ic_nav_car),
    LIVE("Live", R.drawable.ic_nav_live),
    LOGGER("Logger", R.drawable.ic_nav_logger),
    SETTINGS("Settings", R.drawable.ic_nav_settings),
}

enum class ConnLevel { OK, BUSY, PROBLEM, OFF }

data class AppStatus(
    val text: String = "Off",
    val level: ConnLevel = ConnLevel.OFF,
    val battery: Double? = null,
    val logging: Boolean = false,
    val decodeRecording: Boolean = false,
    val scanPercent: Int? = null,
    val vin: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    val garageEvents = c.garage.events
    val askCompatConsent = c.compat.askConsent
    fun answerCompat(yes: Boolean, nick: String) = c.compat.answerConsent(yes, nick)
    fun laterCompat() = c.compat.dismissConsent()
    val askDeepScan = c.deepScan.askConsent
    fun answerDeepScan(help: Boolean) = c.deepScan.answerConsent(help)
    val status: StateFlow<AppStatus> = combine(
        c.transport.state, c.session.state, c.live.readings, c.logger.state,
        combine(c.recorder.state, c.scanner.progress) { r, s -> r to s },
    ) { link, session, readings, log, (rec, scan) ->
        val (text, level) = when (link) {
            is BleTransport.LinkState.Idle -> t("Off") to ConnLevel.OFF
            is BleTransport.LinkState.Connecting -> "${link.step}…" to ConnLevel.BUSY
            is BleTransport.LinkState.Waiting -> t("Reconnecting in %1\$s s", link.retryInMs / 1000) to ConnLevel.BUSY
            is BleTransport.LinkState.Ready -> when (session) {
                is ObdSession.State.Ready -> t("Connected") to ConnLevel.OK
                is ObdSession.State.Initializing -> t("Initializing · %1\$s", session.step) to ConnLevel.BUSY
                is ObdSession.State.InitFailed -> t("Adapter OK · ECU not answering") to ConnLevel.PROBLEM
                ObdSession.State.Offline -> t("Connected") to ConnLevel.BUSY
            }
        }
        AppStatus(
            text = text,
            level = level,
            battery = readings["battery"]?.value,
            logging = log.recording,
            decodeRecording = rec.recording,
            scanPercent = if (scan.running) (scan.fraction * 100).toInt() else null,
            vin = (session as? ObdSession.State.Ready)?.vin?.let { com.dashwise.garage.Vin.masked(it) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppStatus())
}

@Composable
fun AppRoot(vm: MainViewModel = viewModel()) {
    var tab by rememberSaveable { mutableStateOf(Tab.CAR) }
    var leftConnectOnce by rememberSaveable { mutableStateOf(false) }
    var settingsPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    val status by vm.status.collectAsStateWithLifecycle()

    // Opened from a maintenance or update notification.
    val pending by MainActivity.pendingPage.collectAsStateWithLifecycle()
    LaunchedEffect(pending) {
        val page = when (pending) {
            "maintenance" -> SettingsPage.MAINTENANCE
            "about" -> SettingsPage.ABOUT // update notification
            "deepscan" -> SettingsPage.DEEP_SCAN // "Help add your car?" → Yes
            "feedback" -> SettingsPage.FEEDBACK // "Send connection report"
            else -> null
        }
        if (page != null) {
            settingsPage = page
            tab = Tab.SETTINGS
            leftConnectOnce = true
        }
        if (pending != null) MainActivity.pendingPage.value = null
    }
    // "Recognised your other car" etc.
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        vm.garageEvents.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
    }

    // One-time question after the first compatibility report: may it be uploaded?
    val askCompat by vm.askCompatConsent.collectAsStateWithLifecycle()
    if (askCompat) {
        com.dashwise.ui.compat.CompatConsentDialog(
            onAnswer = { yes, nick -> vm.answerCompat(yes, nick) },
            onLater = vm::laterCompat,
        )
    }

    // One-time question for a new car whose make has no DashWise profile (after the compat question).
    val askDeep by vm.askDeepScan.collectAsStateWithLifecycle()
    askDeep?.takeIf { !askCompat }?.let { r ->
        com.dashwise.ui.deepscan.DeepScanConsentDialog(
            brand = r.brand,
            onHelp = { vm.answerDeepScan(true); MainActivity.pendingPage.value = "deepscan" },
            onNo = { vm.answerDeepScan(false) },
        )
    }

    // First time the ECU is ready, jump to the Live screen.
    LaunchedEffect(status.level) {
        if (status.level == ConnLevel.OK && tab == Tab.CAR && !leftConnectOnce) {
            tab = Tab.LIVE
            leftConnectOnce = true
        }
    }

    // ---- driving features: night mode, dimming, lock while driving, arrival summary ----
    val driveVm: DriveViewModel = viewModel()
    val nightMode by driveVm.nightMode.collectAsStateWithLifecycle()
    val nightDim by driveVm.nightDim.collectAsStateWithLifecycle()
    val moving by driveVm.moving.collectAsStateWithLifecycle()
    val lockOn by driveVm.lockOn.collectAsStateWithLifecycle()
    val cooldown by driveVm.cooldown.collectAsStateWithLifecycle()
    val cloudItems by driveVm.cloudItems.collectAsStateWithLifecycle()
    NightModeController(nightMode)
    val night = NightState.isNight
    val activity = androidx.activity.compose.LocalActivity.current
    LaunchedEffect(night, nightDim) {
        activity?.window?.let { w ->
            val lp = w.attributes
            lp.screenBrightness = if (night && nightDim) 0.12f else android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            w.attributes = lp
        }
    }
    var arrival by remember { mutableStateOf<com.dashwise.drive.TripSummary?>(null) }
    LaunchedEffect(Unit) { driveVm.arrivals.collect { arrival = it } }
    arrival?.let { t ->
        val item = cloudItems[driveVm.tripFile(t).absolutePath]
        TripSummaryDialog(t, uploaded = item?.let { it.status == com.dashwise.cloud.CloudSync.Status.DONE }, onDismiss = { arrival = null })
    }

    CompositionLocalProvider(LocalDriving provides (moving && lockOn)) {
    Scaffold(
        containerColor = Palette.Background,
        topBar = { TopStatusBar(status, cooldown, nightMode, night, driveVm::cycleNightMode) },
        bottomBar = {
            NavigationBar(containerColor = Palette.Surface, tonalElevation = 0.dp) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = {
                            // Tapping Settings again goes back to its list.
                            if (t == Tab.SETTINGS && tab == Tab.SETTINGS) settingsPage = null
                            tab = t
                            leftConnectOnce = true
                        },
                        icon = { Icon(painterResource(t.icon), contentDescription = null) },
                        label = { Text(com.dashwise.i18n.I18n.t(t.label), style = MaterialTheme.typography.labelMedium) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Palette.OnAccent,
                            selectedTextColor = Palette.Accent,
                            indicatorColor = Palette.Accent,
                            unselectedIconColor = Palette.TextDim,
                            unselectedTextColor = Palette.TextDim,
                        ),
                    )
                }
            }
        },
    ) { padding ->
        AnimatedContent(
            targetState = tab,
            transitionSpec = {
                (fadeIn(tween(220)) + slideInHorizontally(tween(260)) { it / 16 }) togetherWith fadeOut(tween(120))
            },
            modifier = Modifier.padding(padding).fillMaxSize(),
            label = "tabs",
        ) { t ->
            when (t) {
                Tab.CAR -> CarScreen(
                    onOpenLive = { tab = Tab.LIVE; leftConnectOnce = true },
                    onOpenSettings = { p -> settingsPage = p; tab = Tab.SETTINGS; leftConnectOnce = true },
                )
                Tab.LIVE -> LiveScreen()
                Tab.LOGGER -> LoggerScreen()
                Tab.SETTINGS -> SettingsScreen(settingsPage) { settingsPage = it }
            }
        }
    }
    }
}

@Composable
private fun TopStatusBar(
    s: AppStatus,
    cooldown: com.dashwise.drive.Cooldown,
    nightMode: String,
    night: Boolean,
    onNightClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Palette.Background)
            .statusBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val compact = LocalConfiguration.current.screenWidthDp < 700
        if (!compact) {
            Text("DASHWISE", style = MaterialTheme.typography.titleSmall, color = Palette.Accent)
            Spacer(Modifier.width(6.dp))
        }
        val color = when (s.level) {
            ConnLevel.OK -> Palette.Ok
            ConnLevel.BUSY -> Palette.Warn
            ConnLevel.PROBLEM -> Palette.Warn
            ConnLevel.OFF -> Palette.TextDim
        }
        StatusPill(s.text, color, pulsing = s.level == ConnLevel.BUSY)
        AnimatedVisibility(s.logging) { StatusPill(t("REC log"), Palette.Alarm, pulsing = true) }
        AnimatedVisibility(s.decodeRecording) { StatusPill(t("REC decode"), Palette.Alarm, pulsing = true) }
        s.scanPercent?.let { StatusPill(t("Scan %1\$s %", it), Palette.Accent) }
        AnimatedVisibility(cooldown.active) {
            StatusPill(
                if (cooldown.done) t("Turbo cooled ✓") else String.format(java.util.Locale.ROOT, t("Turbo cool-down 0:%02d"), cooldown.remainingS),
                if (cooldown.done) Palette.Ok else Palette.Warn, pulsing = !cooldown.done,
            )
        }
        Box(Modifier.weight(1f))
        Box(Modifier.clickable(onClick = onNightClick)) {
            StatusPill(
                when (nightMode) {
                    "AUTO" -> if (night) t("☾ Auto") else t("☀ Auto")
                    "NIGHT" -> t("☾ Night")
                    else -> t("☀ Day")
                },
                Palette.TextDim,
            )
        }
        if (!compact) s.vin?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Palette.TextFaint) }
        s.battery?.let { v ->
            val sev = com.dashwise.obd.Signals.BATTERY.gauge.severity?.invoke(v) ?: 0f
            StatusPill("${formatValue(v, 1)} V", severityColor(sev))
        }
    }
}
