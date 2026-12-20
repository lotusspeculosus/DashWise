package com.dashwise.scan

import android.content.Context
import android.os.SystemClock
import com.dashwise.data.DidResultEntity
import com.dashwise.data.ScanDao
import com.dashwise.data.ScanSessionEntity
import com.dashwise.data.ScanStatus
import com.dashwise.deepscan.DeepScanPlan
import com.dashwise.elm.ElmParser
import com.dashwise.elm.ElmTimeoutException
import com.dashwise.elm.LinkLostException
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.elm.hex4
import com.dashwise.elm.nrcName
import com.dashwise.elm.toHex
import com.dashwise.elm.u
import com.dashwise.garage.Vin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sweeps "22 xxxx" over a DID range on one ECU and stores every positive (62 xx xx …) reply.
 * Progress is written to Room every ~1.5 s, so a scan resumes where it was after an app restart.
 */
class Mode22Scanner(
    private val context: Context,
    private val session: ObdSession,
    private val dao: ScanDao,
    private val scope: CoroutineScope,
) {
    data class Progress(
        val session: ScanSessionEntity? = null,
        val running: Boolean = false,
        val paused: Boolean = false,
        val current: Int = 0,
        val found: Int = 0,
        val negative: Int = 0,
        val noReply: Int = 0,
        val didsPerSecond: Double = 0.0,
        val lastEvent: String? = null,
        val waitingForLink: Boolean = false,
        /** The ECU answered "service not supported" to everything: mode 22 is not available there. */
        val serviceRefused: Boolean = false,
    ) {
        val fraction: Float
            get() {
                val s = session ?: return 0f
                val total = (s.endDid - s.startDid + 1).coerceAtLeast(1)
                return ((current - s.startDid).toFloat() / total).coerceIn(0f, 1f)
            }

        /** Something that can be resumed: unfinished, from this or an earlier app run. */
        val resumable: Boolean
            get() = !running && session != null &&
                (session.status == ScanStatus.PAUSED || session.status == ScanStatus.RUNNING)
    }

    private sealed interface Outcome {
        class Positive(val data: IntArray, val payload: IntArray) : Outcome
        class Negative(val nrc: Int) : Outcome
        data object NoReply : Outcome
        /** Never asked or never kept: the VIN and serial numbers (see DeepScanPlan.SKIP). */
        data object Private : Outcome
    }

    private val _progress = MutableStateFlow(Progress())
    val progress: StateFlow<Progress> = _progress.asStateFlow()

    private val pauseRequested = MutableStateFlow(false)
    private var job: Job? = null

    init {
        scope.launch {
            // Versions up to 1.2.8 also saved these: remove a VIN or serial number found back then.
            dao.resultsNow().filter { it.header.startsWith("7E") }
                .filter { it.did in DeepScanPlan.SKIP || Vin.isIn(ElmParser.hexToBytes(it.dataHex).let { b -> IntArray(b.size) { i -> b[i].u() } }) }
                .forEach { dao.deleteResult(it.header, it.did) }
            val s = dao.latestUnfinished()
            if (s != null) {
                _progress.value = Progress(
                    session = s, current = s.nextDid, found = s.found, negative = s.negative, noReply = s.noReply,
                    lastEvent = "Unfinished scan from earlier at 0x${hex4(s.nextDid)}",
                )
            }
        }
    }

    fun start(header: String, startDid: Int, endDid: Int) {
        if (job?.isActive == true) return
        scope.launch {
            val now = System.currentTimeMillis()
            // An earlier unfinished scan is replaced by the new one.
            _progress.value.session?.takeIf { _progress.value.resumable }?.let {
                dao.setStatus(it.id, ScanStatus.ABANDONED, now)
            }
            val id = dao.insertSession(
                ScanSessionEntity(
                    header = header, startDid = startDid, endDid = endDid, nextDid = startDid,
                    status = ScanStatus.RUNNING, createdAt = now, updatedAt = now,
                ),
            )
            run(id)
        }
    }

    fun pause() {
        pauseRequested.value = true
    }

    fun resume() {
        val p = _progress.value
        if (p.running) {
            pauseRequested.value = false
        } else {
            p.session?.let { s -> scope.launch { run(s.id) } }
        }
    }

    fun abandon() {
        job?.cancel()
        val s = _progress.value.session ?: return
        scope.launch {
            job?.join()
            dao.setStatus(s.id, ScanStatus.ABANDONED, System.currentTimeMillis())
            _progress.value = Progress(lastEvent = "Scan abandoned")
        }
    }

    private fun run(id: Long) {
        if (job?.isActive == true) return
        job = scope.launch {
            val s = dao.session(id) ?: return@launch
            pauseRequested.value = false
            var did = s.nextDid
            var found = s.found
            var negative = s.negative
            var noReply = s.noReply
            var status = ScanStatus.RUNNING
            dao.setStatus(id, status, System.currentTimeMillis())
            _progress.value = Progress(
                session = s.copy(status = status), running = true, current = did,
                found = found, negative = negative, noReply = noReply,
            )
            var lastSave = SystemClock.elapsedRealtime()
            var rateStart = lastSave
            var rateCount = 0
            var refusedInARow = 0
            var refused = false
            try {
                while (did <= s.endDid) {
                    if (pauseRequested.value) {
                        status = ScanStatus.PAUSED
                        dao.updateProgress(id, did, found, negative, noReply, status, System.currentTimeMillis())
                        _progress.update { it.copy(paused = true, session = it.session?.copy(status = status)) }
                        pauseRequested.first { !it }
                        status = ScanStatus.RUNNING
                        dao.setStatus(id, status, System.currentTimeMillis())
                        _progress.update { it.copy(paused = false, session = it.session?.copy(status = status)) }
                        rateStart = SystemClock.elapsedRealtime()
                        rateCount = 0
                    }
                    if (session.state.value !is ObdSession.State.Ready) {
                        _progress.update { it.copy(waitingForLink = true) }
                        session.awaitReady()
                        _progress.update { it.copy(waitingForLink = false) }
                    }
                    val outcome = try {
                        if (did in DeepScanPlan.SKIP) Outcome.Private else probe(s.header, did)
                    } catch (e: LinkLostException) {
                        continue // same DID again once the link is back
                    } catch (e: ElmTimeoutException) {
                        Outcome.NoReply
                    } catch (e: ObdException) {
                        _progress.update { it.copy(lastEvent = e.message) }
                        Outcome.NoReply
                    }
                    when (outcome) {
                        is Outcome.Positive -> {
                            found++
                            save(s, did, outcome)
                            _progress.update { it.copy(lastEvent = "Found 22 ${hex4(did)}: ${outcome.data.toHex()}") }
                        }
                        is Outcome.Negative -> negative++
                        Outcome.NoReply -> noReply++
                        Outcome.Private -> Unit
                    }
                    // NRC 11/7F means "I don't do service 22 at all" (not "this DID doesn't exist").
                    // After that many in a row with nothing found, scanning further is pointless.
                    val refusal = outcome is Outcome.Negative && (outcome.nrc == 0x11 || outcome.nrc == 0x7F)
                    refusedInARow = if (refusal) refusedInARow + 1 else 0
                    if (refusedInARow >= REFUSED_LIMIT && found == 0) {
                        did++
                        refused = true
                        _progress.update {
                            it.copy(
                                serviceRefused = true,
                                lastEvent = "ECU ${s.header} refuses service 22 completely (NRC 11 serviceNotSupported) – scan stopped",
                            )
                        }
                        break
                    }
                    did++
                    rateCount++
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSave > 1_500 || did > s.endDid) {
                        dao.updateProgress(id, did, found, negative, noReply, status, System.currentTimeMillis())
                        lastSave = now
                    }
                    if (rateCount % 4 == 0 || did > s.endDid) {
                        val secs = (now - rateStart) / 1000.0
                        _progress.update {
                            it.copy(
                                current = did, found = found, negative = negative, noReply = noReply,
                                didsPerSecond = if (secs > 0) rateCount / secs else 0.0,
                            )
                        }
                    }
                }
                status = ScanStatus.DONE
            } finally {
                withContext(NonCancellable) {
                    if (status != ScanStatus.DONE) status = ScanStatus.PAUSED
                    dao.updateProgress(id, did, found, negative, noReply, status, System.currentTimeMillis())
                    _progress.update {
                        it.copy(
                            running = false, paused = false, current = did, found = found,
                            negative = negative, noReply = noReply,
                            session = it.session?.copy(status = status, nextDid = did),
                            lastEvent = if (status == ScanStatus.DONE && !refused) "Scan finished: $found DIDs found" else it.lastEvent,
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val REFUSED_LIMIT = 32
    }

    private suspend fun probe(header: String, did: Int): Outcome {
        val rx = ObdSession.responseHeaderFor(header)
        val prefix = intArrayOf(did shr 8, did and 0xFF)
        for (attempt in 0 until 3) {
            val reply = session.request(header, "22" + hex4(did), 1_000)
            val data = reply.positive(0x22, prefix, rx)
            if (data != null) {
                if (Vin.isIn(data)) return Outcome.Private
                val payload = intArrayOf(0x62) + prefix + data
                return Outcome.Positive(data, payload)
            }
            val nrc = reply.negative(0x22, rx) ?: return Outcome.NoReply
            if (nrc == 0x78 || nrc == 0x21) { // pending / busy: ask again
                delay(100L * (attempt + 1))
                continue
            }
            if (nrc == 0x33 || nrc == 0x22) {
                _progress.update { it.copy(lastEvent = "22 ${hex4(did)}: ${nrcName(nrc)}") }
            }
            return Outcome.Negative(nrc)
        }
        return Outcome.Negative(0x78)
    }

    private suspend fun save(s: ScanSessionEntity, did: Int, p: Outcome.Positive) {
        val now = System.currentTimeMillis()
        val existing = dao.result(s.header, did)
        val entity = existing?.copy(
            sessionId = s.id, dataHex = p.data.toHex(""), responseHex = p.payload.toHex(""),
            length = p.data.size, lastSeen = now,
        ) ?: DidResultEntity(
            header = s.header, did = did, sessionId = s.id, dataHex = p.data.toHex(""),
            responseHex = p.payload.toHex(""), length = p.data.size, firstSeen = now, lastSeen = now,
        )
        dao.upsertResult(entity)
    }

    /** All found DIDs as CSV for sharing. */
    suspend fun export(nameFor: (String, Int) -> String?): File = withContext(Dispatchers.IO) {
        val dir = File(context.getExternalFilesDir(null), "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val file = File(dir, "mode22_dids_$stamp.csv")
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT)
        file.bufferedWriter().use { w ->
            w.write("header,did,length,data_hex,response_hex,name,first_seen,last_seen")
            w.newLine()
            for (r in dao.resultsNow()) {
                val name = nameFor(r.header, r.did)?.replace(",", " ") ?: ""
                w.write("${r.header},${hex4(r.did)},${r.length},${r.dataHex},${r.responseHex},$name,${iso.format(Date(r.firstSeen))},${iso.format(Date(r.lastSeen))}")
                w.newLine()
            }
        }
        file
    }
}
