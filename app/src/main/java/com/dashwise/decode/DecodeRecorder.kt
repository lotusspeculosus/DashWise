package com.dashwise.decode

import android.content.Context
import com.dashwise.elm.toHex
import com.dashwise.obd.LiveEngine
import com.dashwise.obd.Signals
import com.dashwise.scan.DidPoller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records the watched DIDs (raw bytes) together with the reference PIDs
 * (coolant, IAT, RPM, speed, MAP, throttle, battery, STFT, LTFT) to a long-format CSV.
 */
class DecodeRecorder(
    private val context: Context,
    private val live: LiveEngine,
    private val poller: DidPoller,
    private val scope: CoroutineScope,
) {
    data class State(
        val recording: Boolean = false,
        val file: File? = null,
        val startedAt: Long = 0,
        val pidSamples: Int = 0,
        val didSamples: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _files = MutableStateFlow<List<File>>(emptyList())
    val files: StateFlow<List<File>> = _files.asStateFlow()

    private var job: Job? = null

    init {
        refreshFiles()
    }

    fun dir(): File = File(context.getExternalFilesDir(null), "decode").apply { mkdirs() }

    fun refreshFiles() {
        _files.value = dir().listFiles { f -> f.name.startsWith("rec_") && f.extension == "csv" }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
    }

    fun delete(file: File) {
        if (!(_state.value.recording && _state.value.file == file)) file.delete()
        refreshFiles()
    }

    private sealed interface Event {
        class Pids(val snap: LiveEngine.Snapshot) : Event
        class Did(val sample: DidPoller.DidSample) : Event
    }

    fun start() {
        if (job?.isActive == true) return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val file = File(dir(), "rec_$stamp.csv")
        live.acquire(TAG, Signals.DECODE_REFERENCES.map { it.id })
        poller.acquire(TAG)
        job = scope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val lastWritten = HashMap<String, Long>()
            var pidCount = 0
            var didCount = 0
            try {
                file.bufferedWriter().use { w ->
                    w.write(RecordingData.HEADER_COMMENT)
                    w.newLine()
                    w.write("# DIDs: " + poller.watched.value.joinToString(" ") { "${it.header}:%04X".format(Locale.ROOT, it.did) })
                    w.newLine()
                    w.write(RecordingData.COLUMNS)
                    w.newLine()
                    w.flush()
                    _state.value = State(recording = true, file = file, startedAt = t0)
                    refreshFiles()
                    var lastFlush = t0
                    merge(
                        live.snapshots.map { Event.Pids(it) },
                        poller.samples.map { Event.Did(it) },
                    ).collect { e ->
                        when (e) {
                            is Event.Pids -> {
                                val readings = live.readings.value
                                for (ref in Signals.DECODE_REFERENCES) {
                                    val r = readings[ref.id] ?: continue
                                    val v = r.value ?: continue
                                    if (lastWritten[ref.id] == r.updatedAt) continue // slow PID not re-read this cycle
                                    lastWritten[ref.id] = r.updatedAt
                                    w.write("${r.updatedAt},${r.updatedAt - t0},pid,${ref.id},${String.format(Locale.ROOT, "%.3f", v)}")
                                    w.newLine()
                                    pidCount++
                                }
                            }
                            is Event.Did -> {
                                val s = e.sample
                                w.write("${s.timestamp},${s.timestamp - t0},did,${s.key.text},${s.bytes.toHex("")}")
                                w.newLine()
                                didCount++
                            }
                        }
                        val now = System.currentTimeMillis()
                        if (now - lastFlush > 2_000) {
                            w.flush()
                            lastFlush = now
                            _state.update { it.copy(pidSamples = pidCount, didSamples = didCount) }
                        }
                    }
                }
            } finally {
                live.release(TAG)
                poller.release(TAG)
                _state.update { it.copy(recording = false, pidSamples = pidCount, didSamples = didCount) }
                refreshFiles()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    companion object {
        private const val TAG = "decode"
    }
}
