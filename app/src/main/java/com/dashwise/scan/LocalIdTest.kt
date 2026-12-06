package com.dashwise.scan

import com.dashwise.DebugLog
import com.dashwise.elm.ObdSession
import com.dashwise.elm.hex2
import com.dashwise.obd.LiveEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * One-off live check (debug builds, approved by the user): does the car answer the read-only
 * manufacturer requests from the Suzuki sensor definitions?
 *  - 21 00 to the engine (7E0): oil temperature, intake air, MAF, battery … in one block
 *  - 21 04 / 21 05 to the transmission (7E1)
 * Every sample logs the raw answers next to the current standard values (coolant, intake air,
 * MAF, rpm, battery …) so the bytes can be matched afterwards. Tag "LID21" in the debug log.
 * Nothing in the app uses these answers yet.
 */
class LocalIdTest(
    private val session: ObdSession,
    private val live: LiveEngine,
    private val scope: CoroutineScope,
    /** Folder for the test's own log file (the normal debug log rolls over at 2 MB). */
    private val dir: java.io.File?,
) {
    data class State(val running: Boolean = false, val sample: Int = 0, val total: Int = 0, val last: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    private val requests = listOf(ObdSession.ECU to 0x00)
    private val context = listOf("coolant", "iat", "maf", "rpm", "speed", "battery", "ltft", "stft")

    /** Default: 15 minutes, one sample every 2 s (long enough for a short drive). */
    fun start(durationMs: Long = 15 * 60_000L, intervalMs: Long = 2_000) {
        if (job?.isActive == true) return
        val samples = (durationMs / intervalMs).toInt()
        val file = dir?.let {
            it.mkdirs()
            java.io.File(it, "lid21_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(java.util.Date()) + ".txt")
        }
        val stamp = java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
        fun log(msg: String) {
            DebugLog.log("LID21", msg)
            runCatching { file?.appendText(stamp.format(java.util.Date()) + " " + msg + "\n") }
        }
        job = scope.launch {
            log("=== service 21 test start: 2100@7E0, $samples samples every ${intervalMs / 1000} s ===")
            _state.value = State(true, 0, samples)
            var skipTransmission = false
            var transmissionSilent = 0
            try {
                for (i in 1..samples) {
                    val now = System.currentTimeMillis()
                    val ctx = context.joinToString(" ") { id ->
                        val r = live.readings.value[id]
                        val v = r?.value?.takeIf { now - r.updatedAt < 10_000 }
                        "$id=" + (v?.let { String.format(Locale.ROOT, "%.1f", it) } ?: "-")
                    }
                    log("#$i $ctx")
                    val lines = mutableListOf<String>()
                    var engineRefused = false
                    for ((header, lid) in requests) {
                        if (header != ObdSession.ECU && skipTransmission) continue
                        val text = try {
                            val reply = session.readLocalId(header, lid)
                            val nrc = reply.negative(0x21)
                            if (nrc != null && header == ObdSession.ECU && (nrc == 0x11 || nrc == 0x7F)) engineRefused = true
                            if (nrc != null) "refused, NRC ${hex2(nrc)}" else reply.summary()
                        } catch (e: Exception) {
                            "error: ${e.message}"
                        }
                        log("#$i 21${hex2(lid)}@$header -> $text")
                        lines += "21 ${hex2(lid)} → $header: $text"
                        if (header != ObdSession.ECU && text == "NO DATA") transmissionSilent++
                    }
                    if (!skipTransmission && transmissionSilent >= 2) {
                        skipTransmission = true
                        log("transmission (7E1) does not answer – only asking the engine from now on")
                    }
                    _state.value = State(true, i, samples, lines.joinToString("\n"))
                    if (engineRefused) {
                        // "service not supported (in this session)": repeating teaches nothing.
                        log("engine refuses service 21 in the default session – stopping")
                        _state.update { it.copy(last = (it.last ?: "") + "\n\nThe engine refuses service 21 – test stopped.") }
                        break
                    }
                    delay(intervalMs)
                }
            } finally {
                log("=== service 21 test end ===")
                _state.update { it.copy(running = false) }
            }
        }
    }

    fun stop() {
        job?.cancel()
    }
}
