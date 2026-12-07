package com.dashwise.deepscan

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.dashwise.BuildConfig
import com.dashwise.DebugLog
import com.dashwise.Prefs
import com.dashwise.cloud.CloudSync
import com.dashwise.compat.CompatManager
import com.dashwise.compat.CompatReport
import com.dashwise.contrib.Outbox
import com.dashwise.deepscan.DeepScanPlan.Phase
import com.dashwise.elm.ElmParser
import com.dashwise.elm.ElmTimeoutException
import com.dashwise.elm.LinkLostException
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.elm.hex4
import com.dashwise.elm.toHex
import com.dashwise.obd.LiveEngine
import com.dashwise.obd.Signals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Locale

/** One DID that answered: request ID, DID and the raw bytes after "62 xx xx" (hex). */
data class FoundDid(val header: String, val did: Int, val hex: String)

/** Everything about one deep scan; saved to files/deepscan/state.json, so it survives restarts. */
data class DeepScanState(
    /** Shown to the user ("Uploaded, thank you! Scan ID ds-…") and used to delete it on the server. */
    val scanId: String,
    val carKey: String,
    val brand: String?,
    val wmi: String?,
    val modelYear: Int?,
    val protocol: String?,
    val ecus: List<String>,
    val targets: List<String>,
    val phase: Phase,
    val targetIndex: Int,
    val nextIndex: Int,
    val found: List<FoundDid>,
    val status: Status,
    val pauseReason: String? = null,
    val refused: List<String> = emptyList(),
    val asked: Long = 0,
    val activeMs: Long = 0,
    val startedAt: Long,
    val updatedAt: Long,
    /** How many of [found] are in the upload queue already, and the next chunk number. */
    val uploadedFound: Int = 0,
    val nextChunk: Int = 0,
    val recording: Recording? = null,
) {
    enum class Status { RUNNING, PAUSED, WAITING, FINISHED }

    data class Recording(val file: String, val startedAt: Long, val endsAt: Long, val running: Boolean, val uploaded: Boolean)

    /** DIDs still to ask in this phase (all control units). */
    val remaining: Int get() = if (status == Status.FINISHED) 0 else (targets.size - targetIndex).coerceAtLeast(0) * DeepScanPlan.size(phase) - nextIndex
    val total: Int get() = targets.size * DeepScanPlan.size(phase)
    val fraction: Float get() = if (total == 0) 1f else ((total - remaining).toFloat() / total).coerceIn(0f, 1f)

    /** Seconds left at the speed so far (null until there is enough to tell). */
    val secondsLeft: Long?
        get() = if (asked < 30 || activeMs < 5_000) null else (remaining * (activeMs.toDouble() / asked) / 1000).toLong()

    val currentTarget: String? get() = targets.getOrNull(targetIndex)

    fun toJson(): JSONObject = JSONObject()
        .put("scanId", scanId).put("carKey", carKey).put("brand", brand ?: JSONObject.NULL).put("wmi", wmi ?: JSONObject.NULL)
        .put("modelYear", modelYear ?: JSONObject.NULL).put("protocol", protocol ?: JSONObject.NULL)
        .put("ecus", JSONArray(ecus)).put("targets", JSONArray(targets)).put("phase", phase.name)
        .put("targetIndex", targetIndex).put("nextIndex", nextIndex)
        .put("found", JSONArray(found.map { JSONArray().put(it.header).put(it.did).put(it.hex) }))
        .put("status", status.name).put("pauseReason", pauseReason ?: JSONObject.NULL).put("refused", JSONArray(refused))
        .put("asked", asked).put("activeMs", activeMs).put("startedAt", startedAt).put("updatedAt", updatedAt)
        .put("uploadedFound", uploadedFound).put("nextChunk", nextChunk)
        .put("recording", recording?.let { JSONObject().put("file", it.file).put("startedAt", it.startedAt).put("endsAt", it.endsAt).put("running", it.running).put("uploaded", it.uploaded) } ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject): DeepScanState? = runCatching {
            fun strs(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
            fun optStr(k: String) = if (o.isNull(k)) null else o.optString(k).ifBlank { null }
            val f = o.optJSONArray("found") ?: JSONArray()
            val rec = o.optJSONObject("recording")
            DeepScanState(
                scanId = o.getString("scanId"), carKey = o.getString("carKey"), brand = optStr("brand"), wmi = optStr("wmi"),
                modelYear = if (o.isNull("modelYear")) null else o.optInt("modelYear"), protocol = optStr("protocol"),
                ecus = strs("ecus"), targets = strs("targets"), phase = Phase.valueOf(o.getString("phase")),
                targetIndex = o.getInt("targetIndex"), nextIndex = o.getInt("nextIndex"),
                found = List(f.length()) { i -> f.getJSONArray(i).let { FoundDid(it.getString(0), it.getInt(1), it.getString(2)) } },
                status = Status.valueOf(o.getString("status")), pauseReason = optStr("pauseReason"), refused = strs("refused"),
                asked = o.optLong("asked"), activeMs = o.optLong("activeMs"), startedAt = o.getLong("startedAt"), updatedAt = o.getLong("updatedAt"),
                uploadedFound = o.optInt("uploadedFound"), nextChunk = o.optInt("nextChunk"),
                recording = rec?.let { Recording(it.getString("file"), it.getLong("startedAt"), it.getLong("endsAt"), it.optBoolean("running"), it.optBoolean("uploaded")) },
            )
        }.getOrNull()

        fun newId(): String {
            val b = ByteArray(6).also { SecureRandom().nextBytes(it) }
            return "ds-" + b.joinToString("") { String.format(Locale.ROOT, "%02x", it) }
        }
    }
}

/**
 * "Help add your car": scans the engine (and gearbox) for manufacturer DIDs with read-only service
 * 22, parked with the engine idling, and – after the one-time consent – uploads what answered so
 * the developer can label the values and publish a profile for that make.
 */
class DeepScanManager(
    context: Context,
    private val prefs: Prefs,
    private val session: ObdSession,
    private val live: LiveEngine,
    private val cloud: CloudSync,
    private val outbox: Outbox,
    private val compat: CompatManager,
    private val profiles: ProfileStore,
    private val scope: CoroutineScope,
) {
    private val dir = File(context.filesDir, "deepscan").apply { mkdirs() }
    private val stateFile = File(dir, "state.json")

    private val _state = MutableStateFlow<DeepScanState?>(null)
    val state: StateFlow<DeepScanState?> = _state.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    /** A short note for the screen ("Connect to the same car first" …). */
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _askConsent = MutableStateFlow<CompatReport?>(null)
    /** A new car whose make has no published profile yet: ask once if the user wants to help. */
    val askConsent: StateFlow<CompatReport?> = _askConsent.asStateFlow()

    private var job: Job? = null
    private var recJob: Job? = null
    private val pauseRequested = MutableStateFlow(false)

    init {
        _state.value = runCatching { DeepScanState.fromJson(JSONObject(stateFile.readText())) }.getOrNull()?.let {
            // The app was closed in the middle: continue only when the user says so.
            when {
                it.status == DeepScanState.Status.RUNNING || it.status == DeepScanState.Status.WAITING ->
                    it.copy(status = DeepScanState.Status.PAUSED, pauseReason = REASON_RESTART)
                it.recording?.running == true -> it.copy(recording = it.recording.copy(running = false))
                else -> it
            }
        }
        scope.launch {
            compat.newCar.collect { r -> if (r != null) maybeAsk(r) }
        }
    }

    val simulated: Boolean get() = com.dashwise.sim.Simulator.active
    val canUpload: Boolean get() = cloud.canContribute

    /** The make has a published DashWise profile: no need to ask. */
    fun hasProfile(brand: String?) = brand != null && profiles.has(brand)

    private fun maybeAsk(r: CompatReport) {
        if (simulated || !cloud.canContribute) return
        if (r.carKey in prefs.deepScanAnswered || hasProfile(r.brand)) return
        _askConsent.value = r
    }

    /** The answer to the one-time question (never asked again for this car, whatever the answer). */
    fun answerConsent(help: Boolean) {
        val r = _askConsent.value ?: return
        prefs.deepScanAnswered = prefs.deepScanAnswered + r.carKey
        _askConsent.value = null
        DebugLog.log("DEEPSCAN", "help-add-your-car " + if (help) "accepted" else "declined")
    }

    // ---- scanning -------------------------------------------------------------------------------

    /** Starts phase A for the connected car (replaces an older finished scan). */
    fun start() {
        if (job?.isActive == true) return
        val ready = session.state.value as? ObdSession.State.Ready
        val report = compat.current.value
        if (ready == null || report == null) {
            _message.value = MSG_CONNECT
            return
        }
        val targets = DeepScanPlan.targets(report.ecus)
        if (targets.isEmpty()) {
            _message.value = MSG_NO_TARGETS
            return
        }
        val now = System.currentTimeMillis()
        val s = DeepScanState(
            scanId = DeepScanState.newId(), carKey = report.carKey, brand = report.brand, wmi = report.wmi, modelYear = report.modelYear,
            protocol = report.protocol, ecus = report.ecus, targets = targets, phase = Phase.A, targetIndex = 0, nextIndex = 0,
            found = emptyList(), status = DeepScanState.Status.RUNNING, startedAt = now, updatedAt = now,
        )
        save(s)
        DebugLog.log("DEEPSCAN", "start ${s.scanId}: phase A on ${targets.joinToString()} (${DeepScanPlan.size(Phase.A)} DIDs each)")
        run()
    }

    /** Phase B: every other DID 0000–FFFF on the same control units. */
    fun startPhaseB() {
        val s = _state.value ?: return
        if (job?.isActive == true || s.phase == Phase.B && s.status != DeepScanState.Status.FINISHED) return
        if (!sameCar(s)) return
        save(s.copy(phase = Phase.B, targetIndex = 0, nextIndex = 0, status = DeepScanState.Status.RUNNING, pauseReason = null, asked = 0, activeMs = 0,
            targets = s.targets.filter { it !in s.refused }))
        DebugLog.log("DEEPSCAN", "phase B ${s.scanId}")
        run()
    }

    fun pause() {
        pauseRequested.value = true
    }

    fun resume() {
        val s = _state.value ?: return
        if (s.status == DeepScanState.Status.FINISHED) return
        if (job?.isActive == true) {
            pauseRequested.value = false
            return
        }
        if (!sameCar(s)) return
        save(s.copy(status = DeepScanState.Status.RUNNING, pauseReason = null))
        run()
    }

    /** Stops for good and forgets the scan on the phone (what is queued for upload stays queued). */
    fun discard() {
        job?.cancel()
        recJob?.cancel()
        _state.value?.recording?.let { File(it.file).delete() }
        _state.value = null
        stateFile.delete()
    }

    fun clearMessage() {
        _message.value = null
    }

    private fun sameCar(s: DeepScanState): Boolean {
        val report = compat.current.value
        if (session.state.value !is ObdSession.State.Ready || report == null) {
            _message.value = MSG_CONNECT
            return false
        }
        if (report.carKey != s.carKey) {
            _message.value = MSG_OTHER_CAR
            return false
        }
        return true
    }

    private fun save(s: DeepScanState) {
        _state.value = s
        runCatching { stateFile.writeText(s.toJson().toString()) }.onFailure { DebugLog.error("DEEPSCAN", "could not save", it) }
    }

    private fun run() {
        if (job?.isActive == true) return
        pauseRequested.value = false
        job = scope.launch {
            var s = _state.value ?: return@launch
            val vin = (session.state.value as? ObdSession.State.Ready)?.vin
            var lastSave = SystemClock.elapsedRealtime()
            var activeStart = lastSave
            var sinceCheck = CHECK_EVERY // check the conditions right away
            var refusedInARow = 0
            var foundOnTarget = s.found.count { it.header == s.currentTarget }
            try {
                while (s.targetIndex < s.targets.size) {
                    if (pauseRequested.value) {
                        s = s.copy(status = DeepScanState.Status.PAUSED, pauseReason = null, activeMs = s.activeMs + (SystemClock.elapsedRealtime() - activeStart))
                        save(s)
                        return@launch
                    }
                    if (session.state.value !is ObdSession.State.Ready) {
                        s = s.copy(status = DeepScanState.Status.WAITING, pauseReason = REASON_LINK)
                        save(s)
                        session.awaitReady()
                        s = s.copy(status = DeepScanState.Status.RUNNING, pauseReason = null)
                        save(s)
                    }
                    if (++sinceCheck >= CHECK_EVERY) {
                        sinceCheck = 0
                        val why = blockReason()
                        if (why != null) {
                            s = s.copy(status = DeepScanState.Status.WAITING, pauseReason = why, activeMs = s.activeMs + (SystemClock.elapsedRealtime() - activeStart))
                            save(s)
                            DebugLog.log("DEEPSCAN", "auto-pause: $why")
                            // Wait until parked with enough voltage again (or the user pauses).
                            while (blockReason() != null && !pauseRequested.value) delay(5_000)
                            if (pauseRequested.value) continue
                            s = s.copy(status = DeepScanState.Status.RUNNING, pauseReason = null)
                            save(s)
                            activeStart = SystemClock.elapsedRealtime()
                            DebugLog.log("DEEPSCAN", "resumed by itself")
                        }
                    }
                    val header = s.targets[s.targetIndex]
                    val did = DeepScanPlan.didAt(s.phase, s.nextIndex)
                    val outcome = try {
                        probe(header, did)
                    } catch (e: LinkLostException) {
                        continue // same DID again once the link is back
                    } catch (e: ElmTimeoutException) {
                        null
                    } catch (e: ObdException) {
                        null
                    }
                    var found = s.found
                    if (outcome is IntArray) {
                        if (DeepScanPlan.keep(outcome, vin)) {
                            found = found + FoundDid(header, did, outcome.toHex(""))
                            foundOnTarget++
                        } else {
                            DebugLog.log("DEEPSCAN", "$header ${hex4(did)} dropped (looks like an ID / VIN)")
                        }
                    }
                    // NRC 11 / 7F to everything: this unit doesn't do service 22 at all.
                    refusedInARow = if (outcome == REFUSED) refusedInARow + 1 else 0
                    var next = s.copy(found = found, nextIndex = s.nextIndex + 1, asked = s.asked + 1)
                    val refusedAll = refusedInARow >= REFUSED_LIMIT && foundOnTarget == 0
                    if (refusedAll || next.nextIndex >= DeepScanPlan.size(s.phase)) {
                        if (refusedAll) DebugLog.log("DEEPSCAN", "$header refuses service 22 – next control unit")
                        next = next.copy(targetIndex = s.targetIndex + 1, nextIndex = 0, refused = if (refusedAll) s.refused + header else s.refused)
                        refusedInARow = 0
                        foundOnTarget = 0
                    }
                    s = next
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSave > 2_000) {
                        s = s.copy(activeMs = s.activeMs + (now - activeStart), updatedAt = System.currentTimeMillis())
                        activeStart = now
                        save(s)
                        lastSave = now
                    } else {
                        _state.value = s
                    }
                }
                s = s.copy(status = DeepScanState.Status.FINISHED, pauseReason = null, activeMs = s.activeMs + (SystemClock.elapsedRealtime() - activeStart), updatedAt = System.currentTimeMillis())
                save(s)
                DebugLog.log("DEEPSCAN", "phase ${s.phase} finished: ${s.found.size} DIDs answered")
                uploadFound()
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    _state.value?.let { if (it.status == DeepScanState.Status.RUNNING || it.status == DeepScanState.Status.WAITING) save(it.copy(status = DeepScanState.Status.PAUSED)) }
                }
                throw e
            } catch (e: Exception) {
                DebugLog.error("DEEPSCAN", "scan stopped", e)
                _state.value?.let { save(it.copy(status = DeepScanState.Status.PAUSED, pauseReason = e.message)) }
            }
        }
    }

    /** Positive data, [REFUSED] for "no service 22 here", or null (no such DID / no answer). */
    private suspend fun probe(header: String, did: Int): Any? {
        val rx = ObdSession.responseHeaderFor(header)
        val prefix = intArrayOf(did shr 8, did and 0xFF)
        repeat(3) { attempt ->
            val reply = session.request(header, "22" + hex4(did), 1_000)
            reply.positive(0x22, prefix, rx)?.let { return it }
            val nrc = reply.negative(0x22, rx) ?: return null
            if (nrc == 0x78 || nrc == 0x21) { // pending / busy: ask again
                delay(100L * (attempt + 1))
                return@repeat
            }
            return if (nrc == 0x11 || nrc == 0x7F) REFUSED else null
        }
        return null
    }

    /** Why the scan has to wait right now: moving, or battery low. Null = fine. */
    private suspend fun blockReason(): String? {
        val speed = runCatching {
            session.request(session.obdHeader, "010D").positive(0x01, intArrayOf(0x0D), fromHeader = session.obdRx)?.getOrNull(0)
        }.getOrNull()
        if (speed != null && speed > 0) return REASON_MOVING
        val volts = runCatching { Regex("(\\d+(?:\\.\\d+)?)").find(ElmParser.oneLine(session.at("ATRV")))?.value?.toDouble() }.getOrNull()
        if (volts != null && volts < MIN_VOLTS) return REASON_BATTERY
        return null
    }

    // ---- cold-start recording ------------------------------------------------------------------

    /** Records the DIDs found in phase A next to coolant, rpm, speed … for 15 minutes from a cold start. */
    fun startRecording() {
        val s = _state.value ?: return
        if (recJob?.isActive == true || job?.isActive == true || s.found.isEmpty()) return
        if (!sameCar(s)) return
        val dids = recordList(s)
        val file = File(dir, "${s.scanId}_rec.csv")
        val now = System.currentTimeMillis()
        save(s.copy(recording = DeepScanState.Recording(file.path, now, now + RECORD_MS, running = true, uploaded = false)))
        live.acquire(REC_TAG, Signals.DECODE_REFERENCES.map { it.id })
        DebugLog.log("DEEPSCAN", "recording ${dids.size} DIDs for 15 min")
        recJob = scope.launch {
            val lastWritten = HashMap<String, Long>()
            try {
                file.bufferedWriter().use { w ->
                    w.write(com.dashwise.decode.RecordingData.HEADER_COMMENT); w.newLine()
                    w.write(com.dashwise.decode.RecordingData.COLUMNS); w.newLine()
                    while (System.currentTimeMillis() < now + RECORD_MS) {
                        if (session.state.value !is ObdSession.State.Ready) session.awaitReady()
                        for (d in dids) {
                            val data = try {
                                probe(d.header, d.did) as? IntArray
                            } catch (e: ObdException) {
                                null
                            } ?: continue
                            val t = System.currentTimeMillis()
                            w.write("$t,${t - now},did,${d.header}:${hex4(d.did)},${data.toHex("")}"); w.newLine()
                        }
                        val readings = live.readings.value
                        for (ref in Signals.DECODE_REFERENCES) {
                            val r = readings[ref.id] ?: continue
                            val v = r.value ?: continue
                            if (lastWritten[ref.id] == r.updatedAt) continue
                            lastWritten[ref.id] = r.updatedAt
                            w.write("${r.updatedAt},${r.updatedAt - now},pid,${ref.id},${String.format(Locale.ROOT, "%.3f", v)}"); w.newLine()
                        }
                        w.flush()
                    }
                }
                DebugLog.log("DEEPSCAN", "recording finished")
            } finally {
                live.release(REC_TAG)
                withContext(NonCancellable) {
                    _state.value?.let { cur -> cur.recording?.let { save(cur.copy(recording = it.copy(running = false))) } }
                }
            }
            uploadRecording()
        }
    }

    fun stopRecording() {
        recJob?.cancel()
    }

    /** Up to 40 short values from the engine and gearbox (long blocks would slow every round down). */
    private fun recordList(s: DeepScanState): List<FoundDid> =
        s.found.filter { it.hex.length in 2..16 }.sortedBy { if (it.header == "7E0") 0 else 1 }.take(40)

    // ---- upload ---------------------------------------------------------------------------------

    private fun meta(s: DeepScanState): JSONObject = JSONObject()
        .put("brand", s.brand ?: JSONObject.NULL).put("manufacturer_code", s.wmi ?: JSONObject.NULL)
        .put("model_year", s.modelYear ?: JSONObject.NULL).put("protocol", s.protocol ?: JSONObject.NULL)
        .put("ecus", JSONArray(s.ecus)).put("targets", JSONArray(s.targets)).put("refused", JSONArray(s.refused))
        .put("phase", s.phase.name).put("asked", s.asked).put("scan_seconds", s.activeMs / 1000)
        .put("app_version", BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
        .put("android", Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")")
        .put("adapter", com.dashwise.ble.AdapterNames.display(prefs.lastName)?.take(40) ?: "unknown")

    private fun body(s: DeepScanState, kind: String, chunk: Int): JSONObject = JSONObject()
        .put("scan_id", s.scanId).put("tester_id", prefs.testerId).put("nickname", prefs.testerNickname)
        .put("kind", kind).put("chunk", chunk).put("meta", meta(s))

    /** Queues the DIDs found since the last upload, [CHUNK_DIDS] per request. */
    fun uploadFound() {
        var s = _state.value ?: return
        if (simulated || !cloud.canContribute) return
        val fresh = s.found.drop(s.uploadedFound)
        val parts = if (fresh.isEmpty()) listOf(emptyList()) else fresh.chunked(CHUNK_DIDS)
        for (part in parts) {
            val b = body(s, "dids", s.nextChunk).put("dids", JSONArray(part.map { JSONObject().put("h", it.header).put("d", hex4(it.did)).put("b", it.hex) }))
            outbox.enqueue("deep_scan", b, "Deep scan ${s.scanId} part ${s.nextChunk + 1}", "${s.scanId}-${s.nextChunk}")
            s = s.copy(nextChunk = s.nextChunk + 1)
        }
        save(s.copy(uploadedFound = s.found.size))
    }

    private fun uploadRecording() {
        var s = _state.value ?: return
        val rec = s.recording ?: return
        if (simulated || !cloud.canContribute || rec.uploaded) return
        val lines = runCatching { File(rec.file).readLines().filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("timestamp_ms") } }.getOrDefault(emptyList())
        for (part in lines.chunked(CHUNK_LINES)) {
            val b = body(s, "recording", s.nextChunk).put("lines", JSONArray(part))
            outbox.enqueue("deep_scan", b, "Deep scan ${s.scanId} recording ${s.nextChunk + 1}", "${s.scanId}-${s.nextChunk}")
            s = s.copy(nextChunk = s.nextChunk + 1)
        }
        save(s.copy(recording = rec.copy(uploaded = true)))
    }

    /** Upload state of the current scan: queued parts, and whether everything queued arrived. */
    fun uploadStatus(s: DeepScanState, pending: List<Outbox.Pending>, results: Map<String, Outbox.Result>): Pair<Int, Boolean> {
        val queued = pending.count { it.id.startsWith(s.scanId + "-") }
        val sent = (0 until s.nextChunk).count { results["${s.scanId}-$it"] is Outbox.Result.Sent }
        return queued to (s.nextChunk > 0 && queued == 0 && sent == s.nextChunk)
    }

    companion object {
        const val REASON_MOVING = "moving"
        const val REASON_BATTERY = "battery"
        const val REASON_LINK = "link"
        const val REASON_RESTART = "restart"
        const val MSG_CONNECT = "connect"
        const val MSG_OTHER_CAR = "other_car"
        const val MSG_NO_TARGETS = "no_targets"
        private const val MIN_VOLTS = 12.0
        private const val CHECK_EVERY = 32
        private const val REFUSED_LIMIT = 32
        private const val CHUNK_DIDS = 300
        private const val CHUNK_LINES = 1_500
        const val RECORD_MS = 15 * 60_000L
        private const val REC_TAG = "deepscan-rec"
        private val REFUSED = Any()
    }
}
