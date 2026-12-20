package com.dashwise.log

import android.content.Context
import com.dashwise.obd.LiveEngine
import com.dashwise.obd.Signal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes one CSV row per live poll cycle. Numbers always use '.' (Locale.ROOT), so the file opens
 * correctly in any spreadsheet regardless of the tablet's language.
 */
class CsvLogger(private val context: Context, private val live: LiveEngine, private val scope: CoroutineScope) {

    data class State(
        val recording: Boolean = false,
        val file: File? = null,
        val rows: Int = 0,
        val startedAt: Long = 0,
        val error: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _files = MutableStateFlow<List<File>>(emptyList())
    val files: StateFlow<List<File>> = _files.asStateFlow()

    private var job: Job? = null

    init {
        refreshFiles()
    }

    fun dir(): File = File(context.getExternalFilesDir(null), "logs").apply { mkdirs() }

    fun refreshFiles() {
        _files.value = dir().listFiles { f -> f.extension == "csv" }?.sortedByDescending { it.lastModified() }.orEmpty()
    }

    fun delete(file: File) {
        if (file != _state.value.file || !_state.value.recording) file.delete()
        refreshFiles()
    }

    fun start(signals: List<Signal>) {
        if (job?.isActive == true || signals.isEmpty()) return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        // Logs recorded from the simulator get their own prefix so they are never uploaded.
        val prefix = if (com.dashwise.sim.Simulator.active) "sim_" else "log_"
        val file = File(dir(), "$prefix$stamp.csv")
        val tag = "$TAG-${file.name}" // its own, so a recording that is still closing can't switch off the next one
        live.acquire(tag, signals.map { it.id })
        job = scope.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT)
            try {
                file.bufferedWriter().use { w ->
                    // Last column: the raw Suzuki engine data block (21 00) as hex, in the rows where a new
                    // one arrived (every ~2 s), empty otherwise – for finding more values later.
                    w.write("timestamp,elapsed_ms," + signals.joinToString(",") { it.csvName } + "," + BLOCK_COLUMN)
                    w.newLine()
                    w.flush()
                    _state.value = State(recording = true, file = file, rows = 0, startedAt = t0)
                    refreshFiles()
                    var rows = 0
                    var lastFlush = t0
                    var lastBlockAt = 0L
                    live.snapshots.collect { snap ->
                        val line = buildString {
                            append(iso.format(Date(snap.timestamp)))
                            append(',')
                            append(snap.timestamp - t0)
                            for (s in signals) {
                                append(',')
                                snap.values[s.id]?.let { append(String.format(Locale.ROOT, "%.${s.decimals + 1}f", it)) }
                            }
                            append(',')
                            live.engineBlock.value?.let { (at, data) ->
                                if (at > lastBlockAt && at >= t0) {
                                    lastBlockAt = at
                                    data.forEach { b -> append(HEX[b shr 4]); append(HEX[b and 0x0F]) }
                                }
                            }
                        }
                        w.write(line)
                        w.newLine()
                        rows++
                        if (snap.timestamp - lastFlush > 2_000) {
                            w.flush()
                            lastFlush = snap.timestamp
                        }
                        _state.update { it.copy(rows = rows) }
                    }
                }
            } catch (e: java.io.IOException) {
                _state.update { it.copy(error = e.message) }
            } finally {
                live.release(tag)
                _state.update { if (it.file == file) it.copy(recording = false) else it }
                refreshFiles()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    companion object {
        private const val TAG = "logger"
        /** Column with the raw 21 00 engine block (hex, no spaces). Used by tools/engine_block_analyze.py. */
        const val BLOCK_COLUMN = "engine_block_2100"
        private val HEX = "0123456789ABCDEF".toCharArray()
    }
}
