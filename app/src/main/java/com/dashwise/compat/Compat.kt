package com.dashwise.compat

import android.content.Context
import android.os.Build
import com.dashwise.BuildConfig
import com.dashwise.DebugLog
import com.dashwise.Prefs
import com.dashwise.cloud.CloudSync
import com.dashwise.contrib.Outbox
import com.dashwise.elm.ElmParser
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.elm.u
import com.dashwise.garage.Vin
import com.dashwise.obd.LiveEngine
import com.dashwise.obd.Signals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * Compatibility reports: made automatically on the first connection to a car DashWise hasn't seen,
 * kept on the phone (files/compat), shown under Settings → Connection, and – only after the user
 * agreed once – uploaded anonymously through the [Outbox].
 *
 * Only read requests are sent (ATI, ATDPN, 01 00…01 C0, 09 02), all through the command guard.
 * The VIN is used for the maker code and model year and then dropped.
 */
class CompatManager(
    context: Context,
    private val prefs: Prefs,
    private val session: ObdSession,
    private val live: LiveEngine,
    private val cloud: CloudSync,
    private val outbox: Outbox,
    private val scope: CoroutineScope,
) {
    private val dir = File(context.filesDir, "compat").apply { mkdirs() }

    private val _current = MutableStateFlow<CompatReport?>(null)
    /** The report of the car connected now (or connected last). */
    val current: StateFlow<CompatReport?> = _current.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _askConsent = MutableStateFlow(false)
    /** True once a report exists and the user hasn't answered the one-time upload question yet. */
    val askConsent: StateFlow<Boolean> = _askConsent.asStateFlow()

    /** A report was made for a car seen for the first time (for "Help add your car", phase 4). */
    private val _newCar = MutableStateFlow<CompatReport?>(null)
    val newCar: StateFlow<CompatReport?> = _newCar.asStateFlow()

    init {
        _current.value = all().firstOrNull()
        scope.launch {
            combine(session.state, live.supported) { st, sup -> (st as? ObdSession.State.Ready)?.takeIf { sup != null } }
                .distinctUntilChanged()
                .collectLatest { ready -> if (ready != null) onConnected(ready) }
        }
    }

    /** All saved reports, newest first. */
    fun all(): List<CompatReport> =
        dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { runCatching { CompatReport.fromStorage(JSONObject(it.readText())) }.getOrNull() }
            .sortedByDescending { it.createdAt }

    private suspend fun onConnected(ready: ObdSession.State.Ready) {
        val vin = ready.vin?.takeIf { Vin.plausible(it) }
        if (vin != null) {
            load(Vin.key(vin, prefs.vinSalt))?.let {
                _current.value = it
                maybeAskConsent()
                return
            }
        }
        delay(3_000) // let the first live readings through before asking more
        val report = runCollect(ready) ?: return
        if (load(report.carKey) != null) { // car without VIN seen before (same fingerprint)
            _current.value = load(report.carKey)
            return
        }
        save(report)
        _current.value = report
        _newCar.value = report
        DebugLog.log("COMPAT", "new car: ${report.brand ?: "unknown"} ${report.modelYear ?: ""}, ${report.summary()}, ECUs ${report.ecus}")
        if (prefs.compatUpload == true) upload(report) else maybeAskConsent()
    }

    /** The simulator is a pretend car: its reports stay on the phone and are never uploaded. */
    private val simulated: Boolean get() = com.dashwise.sim.Simulator.active

    /** "Run again" on the report screen: collects a fresh report for the connected car. */
    fun runAgain() {
        val ready = session.state.value as? ObdSession.State.Ready ?: return
        scope.launch {
            val report = runCollect(ready) ?: return@launch
            save(report)
            _current.value = report
            if (prefs.compatUpload == true) upload(report)
        }
    }

    fun answerConsent(upload: Boolean, nickname: String) {
        prefs.compatUpload = upload
        prefs.testerNickname = nickname.trim()
        _askConsent.value = false
        DebugLog.log("COMPAT", "upload of compatibility reports " + if (upload) "allowed" else "declined")
        if (upload) _current.value?.let { upload(it) }
    }

    /** The question was seen; ask again only after the next new report. */
    fun dismissConsent() {
        _askConsent.value = false
    }

    private fun maybeAskConsent() {
        if (prefs.compatUpload == null && cloud.canContribute && !simulated) _askConsent.value = true
    }

    fun upload(report: CompatReport) {
        if (!cloud.canContribute || simulated) return
        val body = JSONObject()
            .put("report", report.toJson())
            .put("app_version", BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
            .put("android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
            .put("adapter", adapterName())
            .put("tester_id", prefs.testerId)
            .put("nickname", prefs.testerNickname)
        outbox.enqueue("compat_report", body, "Compatibility report " + (report.brand ?: ""))
    }

    private fun adapterName(): String = com.dashwise.ble.AdapterNames.display(prefs.lastName)?.take(40) ?: "unknown"

    private suspend fun runCollect(ready: ObdSession.State.Ready): CompatReport? {
        if (_running.value) return null
        _running.value = true
        return try {
            collect(ready)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.error("COMPAT", "compatibility report failed", e)
            null
        } finally {
            _running.value = false
        }
    }

    /** Asks the adapter and the car. Read-only requests only. */
    private suspend fun collect(ready: ObdSession.State.Ready): CompatReport {
        val elm = runCatching { ElmParser.oneLine(session.at("ATI")).ifBlank { null } }.getOrNull() ?: ready.adapter
        val dpn = runCatching { ElmParser.oneLine(session.at("ATDPN")).trim().ifBlank { null } }.getOrNull()

        // Every control unit that answers the broadcast 01 00 (headers are on, so each reply carries its ID).
        val ecus = try {
            session.request(ObdSession.BROADCAST, "0100", 3_000).frames
                .filter { (_, d) -> d.size >= 2 && d[0].u() == 0x41 && d[1].u() == 0x00 }
                .keys.sorted()
        } catch (e: ObdException) {
            listOfNotNull(session.obdRx.ifBlank { null })
        }

        // Supported-PID bitmaps 01 00 … 01 C0, following the "next range supported" bit.
        val bitmasks = LinkedHashMap<String, String?>()
        val pids = mutableSetOf<Int>()
        var next = true
        for (range in CompatReport.RANGES) {
            val base = range.substring(2).toInt(16)
            if (!next) {
                bitmasks[range] = null
                continue
            }
            val data = try {
                session.request(session.obdHeader, range).positive(0x01, intArrayOf(base), fromHeader = session.obdRx)
            } catch (e: ObdException) {
                null
            }
            if (data == null || data.size < 4) {
                bitmasks[range] = null
                next = false
                continue
            }
            bitmasks[range] = (0 until 4).joinToString("") { String.format(Locale.ROOT, "%02X", data[it]) }
            for (i in 0 until 32) if ((data[i / 8] shr (7 - i % 8)) and 1 == 1) pids.add(base + i + 1)
            next = (base + 0x20) in pids
        }

        // VIN: keep the maker code and model year, drop the rest right here.
        val vin = (ready.vin ?: runCatching { session.readVin() }.getOrNull())?.takeIf { Vin.plausible(it) }
        val wmi = vin?.take(3)
        val year = vin?.let { Vin.modelYear(it) }
        val carKey = vin?.let { Vin.key(it, prefs.vinSalt) } ?: fingerprint(ecus, bitmasks)

        return CompatReport(
            createdAt = System.currentTimeMillis(),
            carKey = carKey,
            elmVersion = elm.take(40),
            protocol = dpn?.take(4),
            ecus = ecus,
            bitmasks = bitmasks,
            pids = pids,
            wmi = wmi,
            modelYear = year,
            engineBlock = live.isSupported(Signals.OIL),
        )
    }

    private fun fingerprint(ecus: List<String>, bitmasks: Map<String, String?>): String =
        "fp-" + MessageDigest.getInstance("SHA-256").digest((ecus.joinToString(",") + "|" + bitmasks.values.joinToString(",")).toByteArray())
            .joinToString("") { "%02x".format(it) }.take(24)

    private fun fileFor(key: String) = File(dir, key.filter { it.isLetterOrDigit() || it == '-' }.take(40) + ".json")

    private fun load(key: String): CompatReport? =
        fileFor(key).takeIf { it.exists() }?.let { runCatching { CompatReport.fromStorage(JSONObject(it.readText())) }.getOrNull() }

    private fun save(r: CompatReport) {
        runCatching { fileFor(r.carKey).writeText(r.toStorageJson().toString()) }
            .onFailure { DebugLog.error("COMPAT", "could not save the report", it) }
    }
}
