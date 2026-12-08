package com.dashwise.ui.drive

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dashwise.DebugLog
import com.dashwise.Prefs
import com.dashwise.i18n.t
import com.dashwise.ui.components.BigButton
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → Android Auto → "Set up Android Auto": what a DashWise that isn't from the Play Store needs
 * before Android Auto lists it – three steps, one "Do it now" button for the next one. What can be
 * checked is checked (Android Auto installed, the car has opened DashWise); Android Auto's own
 * developer switch can't be read or set by another app, so that step opens the right screen and says
 * exactly what to tap. Tested on a Pixel with the DHU: with "Unknown sources" on, Android Auto lists
 * DashWise whatever installed it, so the Google Play installer trick is only a last resort.
 */
object AutoSetup {
    const val GEARHEAD = "com.google.android.projection.gearhead"

    enum class Step { INSTALL_AA, UNKNOWN_SOURCES, OPEN_ON_CAR }

    data class Status(val aaInstalled: Boolean, val unknownSources: Boolean, val seenOnCar: Boolean) {
        fun done(s: Step) = when (s) {
            Step.INSTALL_AA -> aaInstalled
            Step.UNKNOWN_SOURCES -> unknownSources || seenOnCar // the car opened DashWise: the switch is on
            Step.OPEN_ON_CAR -> seenOnCar
        }
        val next: Step? get() = Step.entries.firstOrNull { !done(it) }
    }

    fun status(context: Context, prefs: Prefs) = Status(
        aaInstalled = installed(context, GEARHEAD),
        unknownSources = prefs.autoUnknownSourcesDone,
        seenOnCar = prefs.autoSeenAt > 0,
    )

    private fun installed(context: Context, pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    @Suppress("DEPRECATION")
    fun installer(context: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 30) context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        else context.packageManager.getInstallerPackageName(context.packageName)
    }.getOrNull()

    fun openPlayStore(context: Context) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$GEARHEAD")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!start(context, market)) {
            start(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$GEARHEAD")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Android Auto's own settings screen (where "Version" and the ⋮ menu are). */
    fun openAndroidAutoSettings(context: Context): Boolean {
        val tries = listOf(
            Intent().setComponent(ComponentName(GEARHEAD, "$GEARHEAD.companion.settings.DefaultSettingsActivity")),
            Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(GEARHEAD),
            context.packageManager.getLaunchIntentForPackage(GEARHEAD),
        )
        for (i in tries) if (i != null && start(context, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return true
        return false
    }

    // ---- last resort: reinstall DashWise through UnknownAuto (github.com/GitMag/UnknownAuto) -------
    // UnknownAuto uses Shizuku to install an APK as if Google Play had installed it, which is what
    // some Android Auto versions want. DashWise hands it its own APK; nothing is downloaded.

    const val SHIZUKU = "moe.shizuku.privileged.api"
    const val UNKNOWN_AUTO = "com.mag.unknownauto"
    const val UNKNOWN_AUTO_URL = "https://github.com/GitMag/UnknownAuto/releases/latest"

    fun shizukuInstalled(context: Context) = installed(context, SHIZUKU)
    fun unknownAutoInstalled(context: Context) = installed(context, UNKNOWN_AUTO)

    /** Opens Shizuku (to start it) or, when missing, its Play Store page. */
    fun openShizuku(context: Context) {
        val app = context.packageManager.getLaunchIntentForPackage(SHIZUKU)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (app != null && start(context, app)) return
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$SHIZUKU")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!start(context, market)) {
            start(context, Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$SHIZUKU")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun openUnknownAutoDownload(context: Context) =
        start(context, Intent(Intent.ACTION_VIEW, Uri.parse(UNKNOWN_AUTO_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /**
     * One fixed UnknownAuto release, checked by SHA-256 (taken from GitHub's asset digest and checked
     * by hand on 2026-12-08), so a changed or swapped file is never installed. Newer versions: from
     * its GitHub page. The request sends nothing about the user – it is a plain file download.
     */
    const val UNKNOWN_AUTO_APK = "https://github.com/GitMag/UnknownAuto/releases/download/v1.6/UnknownAuto-1.6.apk"
    const val UNKNOWN_AUTO_SHA256 = "9690ad703198be38db86441e8c1eb40f709c41956d864ade6800f8158e9219bd"
    private const val UNKNOWN_AUTO_MAX_BYTES = 4 * 1024 * 1024

    sealed interface Download {
        data class Ok(val file: java.io.File) : Download
        data object Failed : Download
        data object WrongFile : Download
    }

    /** Downloads and checks UnknownAuto (blocking – call off the main thread). */
    fun downloadUnknownAuto(context: Context): Download {
        val dir = java.io.File(context.cacheDir, "updates").apply { mkdirs() }
        val file = java.io.File(dir, "unknownauto-1.6.apk")
        val bytes = try {
            val conn = (java.net.URL(UNKNOWN_AUTO_APK).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true // GitHub redirects to its file server (https → https)
            }
            try {
                if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
                conn.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > UNKNOWN_AUTO_MAX_BYTES) throw java.io.IOException("file too large")
                    }
                    out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            DebugLog.log("AUTO", "UnknownAuto download failed: ${e.message}")
            return Download.Failed
        }
        if (sha256(bytes) != UNKNOWN_AUTO_SHA256) {
            DebugLog.log("AUTO", "UnknownAuto download: checksum mismatch (${bytes.size} bytes) – not installed")
            return Download.WrongFile
        }
        file.writeBytes(bytes)
        DebugLog.log("AUTO", "UnknownAuto 1.6 downloaded and checked (${bytes.size} bytes)")
        return Download.Ok(file)
    }

    internal fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * Opens Android's installer for the checked file. Returns a message for the user when DashWise
     * first needs "install unknown apps" (that settings screen is opened instead), else null.
     */
    fun installDownloaded(context: Context, file: java.io.File): String? {
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            start(context, Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return t("Allow DashWise to install apps, then tap Install again.")
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (start(context, view)) null else t("The download failed – check the internet connection and try again.")
    }

    /**
     * Copies DashWise's own installed APK into the cache (blocking – call off the main thread) and
     * returns a content URI UnknownAuto can read, or null when the app is split into several APKs
     * (UnknownAuto takes one file) or the copy failed.
     */
    fun prepareOwnApk(context: Context): Uri? = runCatching {
        val info = context.applicationInfo
        val splits = info.splitSourceDirs
        if (!splits.isNullOrEmpty()) {
            DebugLog.log("AUTO", "reinstall: app is split into ${splits.size + 1} APKs, UnknownAuto needs one")
            return null
        }
        val dir = java.io.File(context.cacheDir, "updates").apply { mkdirs() }
        val copy = java.io.File(dir, "dashwise-reinstall.apk") // the updater clears it on its next check
        java.io.File(info.sourceDir).copyTo(copy, overwrite = true)
        androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", copy)
    }.onFailure { DebugLog.log("AUTO", "reinstall: could not copy the APK: ${it.message}") }.getOrNull()

    /** Opens UnknownAuto's installer with DashWise's APK. False if UnknownAuto didn't take it. */
    fun sendToUnknownAuto(context: Context, apk: Uri): Boolean {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(apk, "application/vnd.android.package-archive")
            .setPackage(UNKNOWN_AUTO)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        view.clipData = ClipData.newRawUri("DashWise.apk", apk)
        val ok = start(context, view)
        DebugLog.log("AUTO", if (ok) "reinstall: handed the APK to UnknownAuto" else "reinstall: UnknownAuto did not accept the APK")
        return ok
    }

    private fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        DebugLog.log("AUTO", "could not open ${intent.component ?: intent.action}: ${e.message}")
        false
    }
}

@Composable
fun AutoSetupCard(prefs: Prefs) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    // Check again every time the user comes back (from the Play Store or Android Auto's settings).
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) refresh++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val status = remember(refresh) { AutoSetup.status(context, prefs) }
    var dialog by remember { mutableStateOf<AutoSetup.Step?>(null) }
    var showHelp by remember { mutableStateOf(false) }
    var showFix by remember { mutableStateOf(false) }

    SectionCard(
        title = t("Set up Android Auto"),
        subtitle = t("DashWise isn't from the Play Store, so Android Auto needs one switch before it shows DashWise. Three steps – DashWise checks what it can."),
    ) {
        AutoSetup.Step.entries.forEachIndexed { i, step ->
            StepRow(i + 1, title(step), status.done(step), status.next == step) { dialog = step }
        }
        Spacer(Modifier.height(12.dp))
        val next = status.next
        if (next == null) {
            Text(t("All set – DashWise is on your car screen."), style = MaterialTheme.typography.titleMedium, color = Palette.Ok)
            // Android Auto updates sometimes drop sideloaded apps again – keep the help reachable.
            SmallTextButton(t("Still not on the car screen?"), { showHelp = true }, color = Palette.TextDim)
        } else {
            BigButton(t("Do it now: %1\$s", title(next).lowercaseFirst()), { doNow(context, next) { dialog = it } }, Modifier.fillMaxWidth())
            if (next == AutoSetup.Step.OPEN_ON_CAR) {
                SmallTextButton(t("Still not on the car screen?"), { showHelp = true }, color = Palette.TextDim)
            }
        }
    }

    dialog?.let { step ->
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(title(step)) },
            text = { Text(howTo(step)) },
            confirmButton = {
                when (step) {
                    AutoSetup.Step.INSTALL_AA -> SmallTextButton(t("Open Play Store"), { dialog = null; AutoSetup.openPlayStore(context) })
                    AutoSetup.Step.UNKNOWN_SOURCES -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SmallTextButton(t("I did it"), { prefs.autoUnknownSourcesDone = true; dialog = null; refresh++ }, color = Palette.TextDim)
                        SmallTextButton(t("Open Android Auto"), {
                            if (!AutoSetup.openAndroidAutoSettings(context)) Toast.makeText(context, t("Android Auto is not installed"), Toast.LENGTH_SHORT).show()
                        })
                    }
                    AutoSetup.Step.OPEN_ON_CAR -> SmallTextButton(t("OK"), { dialog = null })
                }
            },
            dismissButton = if (step == AutoSetup.Step.OPEN_ON_CAR) null else ({ SmallTextButton(t("Close"), { dialog = null }, color = Palette.TextDim) }),
            containerColor = Palette.CardHigh,
        )
    }

    if (showHelp) {
        AlertDialog(
            onDismissRequest = { showHelp = false },
            title = { Text(t("Still not on the car screen?")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        t("1. Disconnect the phone from the car and connect again – Android Auto reads the switch when it starts.\n2. Check that Unknown sources is still ticked in Android Auto's developer settings.\n3. Last resort: some Android Auto versions only show apps that look like they came from Google Play. On a computer, install DashWise with:") +
                            "\n\n" + ADB_COMMAND,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(t("Or on the phone, without a computer:"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    BigButton(t("Fix it on this phone, step by step"), { showHelp = false; showFix = true }, Modifier.fillMaxWidth().padding(top = 6.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        t("Installed now by: %1\$s", AutoSetup.installer(context) ?: t("unknown")),
                        style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                    )
                }
            },
            confirmButton = {
                SmallTextButton(t("Copy command"), {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("adb", ADB_COMMAND))
                    Toast.makeText(context, t("Copied"), Toast.LENGTH_SHORT).show()
                })
            },
            dismissButton = { SmallTextButton(t("Close"), { showHelp = false }, color = Palette.TextDim) },
            containerColor = Palette.CardHigh,
        )
    }

    if (showFix) FixOnPhoneDialog(refresh) { showFix = false }
}

private const val ADB_COMMAND = "adb install -r -i com.android.vending DashWise.apk"

/**
 * "Fix it on this phone": the computer-free last resort as four guided steps for people who have never
 * heard of Shizuku or UnknownAuto. Each step has one button; what can be checked ticks itself when the
 * user comes back ([refresh]). UnknownAuto is downloaded and checked by DashWise, Shizuku comes from
 * the Play Store, and finally DashWise hands its own APK to UnknownAuto.
 */
@Composable
private fun FixOnPhoneDialog(refresh: Int, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shizuku = remember(refresh) { AutoSetup.shizukuInstalled(context) }
    val unknownAuto = remember(refresh) { AutoSetup.unknownAutoInstalled(context) }
    // Shizuku's running state can't be read without its library: the step counts as done once the
    // user has opened Shizuku and come back.
    var shizukuOpened by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var preparing by remember { mutableStateOf(false) }
    fun toast(msg: String) = Toast.makeText(context, msg, Toast.LENGTH_LONG).show()

    val done = listOf(shizuku, shizuku && shizukuOpened, unknownAuto, false)
    val current = done.indexOfFirst { !it }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(t("Fix it on this phone")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(t("Four steps, about 5 minutes. DashWise ticks off what it can check. Your settings and trips stay."),
                    style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
                Spacer(Modifier.height(12.dp))
                FixStep(1, t("Install Shizuku"), t("A free helper app from the Play Store."), done[0], current == 0,
                    t("Install"), enabled = true) { AutoSetup.openShizuku(context) }
                FixStep(2, t("Start Shizuku"),
                    t("Open Shizuku and tap Start under \"Start via Wireless debugging\". It walks you through it: switch on Developer options, then Wireless debugging, and type in the pairing code once. Needs Wi-Fi. After restarting the phone, start Shizuku again."),
                    done[1], current == 1, t("Open Shizuku"), enabled = shizuku) { shizukuOpened = true; AutoSetup.openShizuku(context) }
                FixStep(3, t("Install UnknownAuto"),
                    t("DashWise downloads it (66 KB, from its developer's GitHub page) and checks the file. Android asks once to allow installs from DashWise – allow it, come back and tap Install again."),
                    done[2], current == 2, if (downloading) t("Downloading…") else t("Install"), enabled = !downloading) {
                    downloading = true
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { AutoSetup.downloadUnknownAuto(context) }
                        downloading = false
                        when (r) {
                            is AutoSetup.Download.Ok -> AutoSetup.installDownloaded(context, r.file)?.let(::toast)
                            AutoSetup.Download.Failed -> toast(t("The download failed – check the internet connection and try again."))
                            AutoSetup.Download.WrongFile -> toast(t("The downloaded file did not match – nothing was installed."))
                        }
                    }
                }
                FixStep(4, t("Reinstall DashWise"),
                    t("UnknownAuto opens with DashWise loaded: tap Install DashWise for Android Auto (allow it to install apps if Android asks). If it says Shizuku is not running, do step 2 again. Then connect the phone to the car again."),
                    done[3], current == 3, if (preparing) t("Preparing…") else t("Reinstall"), enabled = shizuku && unknownAuto && !preparing) {
                    preparing = true
                    scope.launch {
                        val apk = withContext(Dispatchers.IO) { AutoSetup.prepareOwnApk(context) }
                        preparing = false
                        when {
                            apk == null -> toast(t("DashWise could not prepare its own installer file – use the computer command instead."))
                            !AutoSetup.sendToUnknownAuto(context, apk) -> toast(t("UnknownAuto did not open – update it to the latest version."))
                        }
                    }
                }
            }
        },
        confirmButton = { SmallTextButton(t("Close"), onClose, color = Palette.TextDim) },
        containerColor = Palette.CardHigh,
    )
}

@Composable
private fun FixStep(
    n: Int, title: String, hint: String, done: Boolean, current: Boolean,
    action: String, enabled: Boolean, onAction: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Box(
            Modifier.size(26.dp).background(if (done) Palette.Ok else if (current) Palette.Accent else Palette.Card, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (done) "✓" else n.toString(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                color = if (done || current) Palette.OnAccent else Palette.TextDim)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                color = if (done) Palette.TextDim else Palette.Text)
            // Finished steps fold away; the hint is shown for the open ones.
            if (!done) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                if (current) BigButton(action, onAction, Modifier.padding(top = 6.dp), enabled = enabled)
                else SmallTextButton(action, onAction, enabled = enabled)
            }
        }
    }
}

/** The button runs the step right away where it can; otherwise it shows how. */
private fun doNow(context: Context, step: AutoSetup.Step, show: (AutoSetup.Step) -> Unit) {
    when (step) {
        AutoSetup.Step.INSTALL_AA -> AutoSetup.openPlayStore(context)
        else -> show(step)
    }
}

private fun title(step: AutoSetup.Step): String = when (step) {
    AutoSetup.Step.INSTALL_AA -> t("Install Android Auto")
    AutoSetup.Step.UNKNOWN_SOURCES -> t("Turn on unknown sources in Android Auto")
    AutoSetup.Step.OPEN_ON_CAR -> t("Open DashWise on the car screen")
}

private fun howTo(step: AutoSetup.Step): String = when (step) {
    AutoSetup.Step.INSTALL_AA -> t("Android Auto comes from the Google Play Store. Install it, then come back here.")
    AutoSetup.Step.UNKNOWN_SOURCES -> t(
        "1. Tap Open Android Auto.\n2. Scroll to the bottom and tap Version about 10 times, then OK (this switches on Android Auto's developer settings).\n3. Tap ⋮ (top right) → Developer settings.\n4. Tick Unknown sources.\n5. Come back and tap I did it.",
    )
    AutoSetup.Step.OPEN_ON_CAR -> t(
        "Connect the phone to the car (cable or wireless). Tap the app list on the car screen and open DashWise. This step ticks itself once the car has opened DashWise.",
    )
}

private fun String.lowercaseFirst() = replaceFirstChar { it.lowercaseChar() }

@Composable
private fun StepRow(n: Int, title: String, done: Boolean, current: Boolean, onHow: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(26.dp).background(if (done) Palette.Ok else if (current) Palette.Accent else Palette.CardHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(if (done) "✓" else n.toString(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                color = if (done || current) Palette.OnAccent else Palette.TextDim)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (done) Palette.TextDim else Palette.Text)
        }
        SmallTextButton(t("How?"), onHow, color = Palette.TextDim)
    }
}
