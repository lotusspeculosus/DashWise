package com.dashwise.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.dashwise.BuildConfig
import com.dashwise.DebugLog
import com.dashwise.Prefs
import com.dashwise.cloud.CloudException
import com.dashwise.cloud.CloudSync
import com.dashwise.garage.GarageStore
import com.dashwise.i18n.t
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * App updates from your own server: asks for a newer build, downloads it (resuming broken
 * downloads), checks size, SHA-256, package name, build number and signing key, then offers it
 * with Android's own install screen. Nothing is ever installed without the driver's OK.
 */
class Updater(
    private val context: Context,
    private val prefs: Prefs,
    private val cloud: CloudSync,
    private val scope: CoroutineScope,
) {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class UpToDate(val at: Long) : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val done: Long) : State
        data class Ready(val release: Release, val file: File) : State
        data class Failed(val message: String, val release: Release? = null) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val lock = Mutex()
    private val dir = File(context.cacheDir, "updates")
    val currentCode: Int = BuildConfig.VERSION_CODE

    /** Only builds with a server address can update themselves. */
    val available: Boolean get() = cloud.canSendFeedback

    init {
        scope.launch(Dispatchers.IO) {
            lock.withLock { cleanup(); restoreReady() }
        }
    }

    fun checkSoon(manual: Boolean = false) {
        scope.launch { check(manual) }
    }

    /**
     * [manual] = the driver tapped "Check now" / "Download": no time limit, and downloads on any network.
     * Automatic checks run at most every few hours, only when switched on.
     */
    suspend fun check(manual: Boolean) {
        if (!available) return
        if (!manual && !prefs.autoUpdate) return
        try {
            checkLocked(manual)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Anything unexpected (disk full, broken file…): never leave the screen stuck on "Checking…".
            DebugLog.log("UPDATE", "check crashed: $e")
            val r = (_state.value as? State.Downloading)?.release ?: (_state.value as? State.Available)?.release
            _state.value = State.Failed(t("Update check failed: %1\$s", e.message ?: e.javaClass.simpleName), r)
        }
    }

    private suspend fun checkLocked(manual: Boolean) {
        lock.withLock {
            val now = System.currentTimeMillis()
            if (!manual && now - prefs.updateLastCheck in 0 until MIN_INTERVAL_MS) return
            if (manual) _state.value = State.Checking
            val release = try {
                cloud.updateCheck(currentCode)
            } catch (e: CloudException) {
                if (e.httpCode == 429) {
                    // The server's request limit: don't ask again on every app start, wait the normal interval.
                    prefs.updateLastCheck = now
                    if (manual) _state.value = State.Failed(t("The server is busy – DashWise tries again later."))
                } else if (manual) {
                    _state.value = State.Failed(t("Update check failed: %1\$s", e.message ?: ""))
                }
                DebugLog.log("UPDATE", "check failed (HTTP ${e.httpCode}): ${e.message}")
                return
            }
            prefs.updateLastCheck = now
            if (release == null || !release.newerThan(currentCode)) {
                _state.value = State.UpToDate(now)
                return
            }
            DebugLog.log("UPDATE", "build ${release.code} (${release.name}) offered, ${release.size} bytes")
            val file = apkFile(release.code)
            if (file.exists() && withContext(Dispatchers.IO) { file.length() == release.size && Release.sha256(file) == release.sha256 }) {
                ready(release, file)
                return
            }
            if (!manual && prefs.updateRejected == release.code) {
                _state.value = State.Failed(t("The update is signed with a different key and can’t be installed."), release)
                return
            }
            val mayDownload = manual || !prefs.updateWifiOnly || unmetered()
            if (!mayDownload) {
                _state.value = State.Available(release)
                notifyOnce(release, ready = false)
                return
            }
            download(release)
        }
    }

    /** Runs under [lock]. */
    private suspend fun download(r: Release) {
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            dir.listFiles()?.filter { it.name.endsWith(".part") && it.name != partFile(r.code).name }?.forEach { it.delete() }
        }
        val part = partFile(r.code)
        var lastError: String? = null
        try {
            // Only attempts that bring no new bytes count: a flaky mobile connection that keeps
            // dropping but keeps moving forward is followed to the end (the file size is fixed,
            // so this always ends).
            var failures = 0
            while (failures < MAX_ATTEMPTS) {
                if (part.exists() && part.length() >= r.size) break
                val before = if (part.exists()) part.length() else 0L
                _state.value = State.Downloading(r, before)
                try {
                    cloud.downloadUpdate(r.code, part, r.size) { done -> _state.value = State.Downloading(r, done) }
                    lastError = null
                    if (!part.exists() || part.length() <= before) failures++ // closed without sending anything
                } catch (e: CloudException) {
                    lastError = e.message
                    if (!e.retryable) break
                    val progressed = part.exists() && part.length() > before
                    failures = if (progressed) 0 else failures + 1
                    DebugLog.log("UPDATE", "download interrupted at ${part.length()} of ${r.size} bytes: ${e.message}")
                    delay(if (progressed) 1_000L else 3_000L * failures)
                }
            }
            if (!part.exists() || part.length() < r.size) {
                _state.value = State.Failed(t("Download failed: %1\$s", lastError ?: t("interrupted")), r)
                return
            }
            val sha = withContext(Dispatchers.IO) { Release.sha256(part) }
            if (part.length() != r.size || sha != r.sha256) {
                part.delete()
                _state.value = State.Failed(t("The download was damaged. It will be tried again."), r)
                return
            }
            val problem = withContext(Dispatchers.IO) { checkApk(part, r) }
            if (problem != null) {
                part.delete()
                prefs.updateRejected = r.code
                DebugLog.log("UPDATE", "build ${r.code} refused: $problem")
                _state.value = State.Failed(problem, r)
                return
            }
            val file = apkFile(r.code)
            withContext(Dispatchers.IO) {
                file.delete()
                if (!part.renameTo(file)) { part.copyTo(file, overwrite = true); part.delete() }
                File(dir, "dashwise-${r.code}.json").writeText(
                    JSONObject().put("update", JSONObject()
                        .put("version_code", r.code).put("version_name", r.name).put("notes", r.notes)
                        .put("size", r.size).put("sha256", r.sha256)).toString(),
                )
            }
            ready(r, file)
        } finally {
            // Cancelled (job stopped, network gone): the partial file stays and is continued next time.
            if (_state.value is State.Downloading) _state.value = State.Available(r)
        }
    }

    private fun ready(r: Release, file: File) {
        _state.value = State.Ready(r, file)
        notifyOnce(r, ready = true)
    }

    /**
     * Checks the downloaded file is a DashWise build with the promised number, signed with the same
     * key as this app (Android would refuse it otherwise). Returns a reason, or null when fine.
     */
    private fun checkApk(file: File, r: Release): String? {
        val pm = context.packageManager
        val info = archiveInfo(pm, file) ?: return t("This file is not a DashWise update.")
        if (info.packageName != context.packageName) return t("This file is not a DashWise update.")
        if (PackageInfoCompat.getLongVersionCode(info) != r.code.toLong()) return t("This file is not a DashWise update.")
        val theirs = signers(info)
        val mine = runCatching { signers(installedInfo(pm)) }.getOrDefault(emptySet())
        // Both readable and different: Android would refuse the install, so don't offer it.
        if (theirs.isNotEmpty() && mine.isNotEmpty() && theirs != mine) {
            return t("The update is signed with a different key and can’t be installed.")
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, file: File): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = pm.getPackageArchiveInfo(file.path, flags) ?: return null
        if (signers(info).isEmpty() && Build.VERSION.SDK_INT >= 28) {
            // Some Android versions leave signingInfo empty for files; the old field still works.
            pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES)?.let { return it }
        }
        return info
    }

    @Suppress("DEPRECATION")
    private fun installedInfo(pm: PackageManager): PackageInfo =
        pm.getPackageInfo(context.packageName, if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val certs = if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            val s = info.signingInfo!!
            if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory
        } else {
            info.signatures
        }
        return certs.orEmpty().filterNotNull().map { Release.sha256Bytes(it.toByteArray()) }.toSet()
    }

    // ---- installing --------------------------------------------------------------------------

    fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun installIntent(file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Opens Android's install screen for the downloaded build. Returns a hint for the driver when
     * DashWise first needs the "install unknown apps" permission (that screen is opened instead).
     */
    fun install(from: Context): String? {
        val ready = _state.value as? State.Ready ?: return null
        if (!ready.file.exists()) {
            _state.value = State.Available(ready.release)
            return null
        }
        return try {
            if (!canInstall()) {
                from.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                t("Allow DashWise to install apps, then tap Install again.")
            } else {
                from.startActivity(installIntent(ready.file))
                null
            }
        } catch (e: android.content.ActivityNotFoundException) {
            e.message
        }
    }

    /** True when the app was installed by something other than the Play Store tag (adb -i com.android.vending). */
    fun installedOutsidePlayTag(): Boolean = runCatching {
        val installer = if (Build.VERSION.SDK_INT >= 30) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION") context.packageManager.getInstallerPackageName(context.packageName)
        }
        installer != "com.android.vending"
    }.getOrDefault(false)

    // ---- housekeeping ------------------------------------------------------------------------

    private fun apkFile(code: Int) = File(dir, "dashwise-$code.apk")
    private fun partFile(code: Int) = File(dir, "dashwise-$code.apk.part")

    /** Removes downloads of this build or older (left over after an update was installed). */
    private fun cleanup() {
        dir.listFiles()?.forEach { f ->
            val code = Regex("dashwise-(\\d+)").find(f.name)?.groupValues?.get(1)?.toIntOrNull()
            if (code == null || code <= currentCode) f.delete()
        }
        if (prefs.updateRejected in 1..currentCode) prefs.updateRejected = 0
    }

    /** After a restart: a finished download is still there and still intact → offer it again. */
    private fun restoreReady() {
        val meta = dir.listFiles()?.filter { it.name.endsWith(".json") }?.maxByOrNull { it.name } ?: return
        val r = runCatching { Release.parse(JSONObject(meta.readText())) }.getOrNull() ?: return
        val file = apkFile(r.code)
        if (r.newerThan(currentCode) && file.exists() && file.length() == r.size && Release.sha256(file) == r.sha256) {
            _state.value = State.Ready(r, file)
        } else {
            meta.delete()
        }
    }

    private fun unmetered(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun notifyOnce(r: Release, ready: Boolean) {
        val key = if (ready) r.code else -r.code
        if (prefs.updateNotified == key) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, t("App updates"), NotificationManager.IMPORTANCE_DEFAULT))
        val file = apkFile(r.code)
        // Ready and allowed: one tap opens Android's install screen. Otherwise open Settings → About.
        val tap = if (ready && canInstall() && file.exists()) {
            runCatching { installIntent(file) }.getOrNull()
        } else {
            null
        } ?: context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            putExtra(GarageStore.EXTRA_OPEN, "about")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP // reuse the open screen (onNewIntent)
        }
        val text = if (ready) t("Tap to install version %1\$s", label(r)) else t("Tap to download version %1\$s", label(r))
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (ready) t("DashWise update ready") else t("DashWise update available"))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(if (r.notes.isBlank()) text else text + "\n\n" + r.notes))
            .setAutoCancel(true)
            .apply { tap?.let { setContentIntent(PendingIntent.getActivity(context, 8, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)) } }
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, n) }
        prefs.updateNotified = key
    }

    companion object {
        /** "1.1 (build 489302)": every build is called 1.1 until the version name changes. */
        fun label(r: Release): String = if (r.name == r.code.toString()) r.name else t("%1\$s (build %2\$s)", r.name, r.code)

        const val CHANNEL = "updates"
        const val NOTIFICATION_ID = 4712
        private const val MIN_INTERVAL_MS = 3 * 60 * 60 * 1000L
        private const val MAX_ATTEMPTS = 5
    }
}
