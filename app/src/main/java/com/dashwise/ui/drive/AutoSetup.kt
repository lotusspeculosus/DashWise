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

/**
 * Settings → Android Auto → "Set up Android Auto": the four things a sideloaded DashWise needs before
 * Android Auto lists it, with one "Do it now" button for the next step. What can be checked is checked
 * (Android Auto installed, installed through Google Play, the car has opened DashWise before); Android
 * Auto's own developer switch can't be read or set by another app, so that step opens the right
 * screen and says exactly what to tap.
 */
object AutoSetup {
    const val GEARHEAD = "com.google.android.projection.gearhead"
    private const val PLAY = "com.android.vending"

    enum class Step { INSTALL_AA, PLAY_INSTALLER, UNKNOWN_SOURCES, OPEN_ON_CAR }

    data class Status(val aaInstalled: Boolean, val fromPlay: Boolean, val unknownSources: Boolean, val seenOnCar: Boolean) {
        fun done(s: Step) = when (s) {
            Step.INSTALL_AA -> aaInstalled
            Step.PLAY_INSTALLER -> fromPlay
            Step.UNKNOWN_SOURCES -> unknownSources || seenOnCar // the car opened DashWise: the switch is on
            Step.OPEN_ON_CAR -> seenOnCar
        }
        val next: Step? get() = Step.entries.firstOrNull { !done(it) }
    }

    fun status(context: Context, prefs: Prefs) = Status(
        aaInstalled = installed(context, GEARHEAD),
        fromPlay = installer(context) == PLAY,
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

    SectionCard(
        title = t("Set up Android Auto"),
        subtitle = t("Four steps before DashWise shows up on the car screen. DashWise checks what it can."),
    ) {
        AutoSetup.Step.entries.forEachIndexed { i, step ->
            StepRow(i + 1, title(step), status.done(step), status.next == step) { dialog = step }
        }
        Spacer(Modifier.height(12.dp))
        val next = status.next
        if (next == null) {
            Text(t("All set – DashWise is on your car screen."), style = MaterialTheme.typography.titleMedium, color = Palette.Ok)
        } else {
            BigButton(t("Do it now: %1\$s", title(next).lowercaseFirst()), { doNow(context, next) { dialog = it } }, Modifier.fillMaxWidth())
        }
    }

    dialog?.let { step ->
        AlertDialog(
            onDismissRequest = { dialog = null },
            title = { Text(title(step)) },
            text = { Text(howTo(step, status)) },
            confirmButton = {
                when (step) {
                    AutoSetup.Step.INSTALL_AA -> SmallTextButton(t("Open Play Store"), { dialog = null; AutoSetup.openPlayStore(context) })
                    AutoSetup.Step.PLAY_INSTALLER -> SmallTextButton(t("Copy command"), {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("adb", ADB_COMMAND))
                        Toast.makeText(context, t("Copied"), Toast.LENGTH_SHORT).show()
                    })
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
}

private const val ADB_COMMAND = "adb install -r -i com.android.vending DashWise.apk"

/** The button runs the step right away where it can; otherwise it shows how. */
private fun doNow(context: Context, step: AutoSetup.Step, show: (AutoSetup.Step) -> Unit) {
    when (step) {
        AutoSetup.Step.INSTALL_AA -> AutoSetup.openPlayStore(context)
        else -> show(step)
    }
}

private fun title(step: AutoSetup.Step): String = when (step) {
    AutoSetup.Step.INSTALL_AA -> t("Install Android Auto")
    AutoSetup.Step.PLAY_INSTALLER -> t("Install DashWise so Android Auto trusts it")
    AutoSetup.Step.UNKNOWN_SOURCES -> t("Allow unknown sources in Android Auto")
    AutoSetup.Step.OPEN_ON_CAR -> t("Open DashWise on the car screen")
}

private fun howTo(step: AutoSetup.Step, s: AutoSetup.Status): String = when (step) {
    AutoSetup.Step.INSTALL_AA -> t("Android Auto comes from the Google Play Store. Install it, then come back here.")
    AutoSetup.Step.PLAY_INSTALLER ->
        (if (s.fromPlay) t("Done: Android Auto sees DashWise as installed from Google Play.") + "\n\n" else "") +
            t("Android Auto only lists apps it thinks came from Google Play. On a computer, install DashWise with:") + "\n\n" + ADB_COMMAND + "\n\n" +
            t("Or use an app such as UnknownAuto (with Shizuku) on the phone. An in-app update can undo this – then install it this way again.")
    AutoSetup.Step.UNKNOWN_SOURCES -> t(
        "1. Tap Open Android Auto.\n2. Scroll to the bottom and tap Version about 10 times, then OK.\n3. Tap ⋮ (top right) → Developer settings.\n4. Tick Unknown sources.\n5. Come back and tap I did it.",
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
