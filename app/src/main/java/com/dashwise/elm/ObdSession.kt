package com.dashwise.elm

import com.dashwise.ble.BleTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The ELM327 session: runs the init sequence each time the BLE link becomes ready,
 * tracks the current CAN header (ATSH) and offers [request] for OBD requests.
 */
class ObdSession(transport: BleTransport, scope: CoroutineScope) {

    sealed interface State {
        data object Offline : State
        data class Initializing(val step: String) : State
        data class Ready(val adapter: String, val vin: String?) : State
        data class InitFailed(val message: String, val attempt: Int) : State
    }

    private val link = ElmLink(transport)
    private val opMutex = Mutex()
    private var currentHeader: String? = null

    /** Where standard OBD requests (01, 09) go: 7E0 directly, or 7DF if the ECU only answers broadcast. */
    @Volatile var obdHeader: String = ECU
        private set

    /** The CAN ID the engine ECU answers standard OBD with (normally 7E8). */
    @Volatile var obdRx: String = ECU_RX
        private set

    private val _state = MutableStateFlow<State>(State.Offline)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _traffic = MutableStateFlow<List<String>>(emptyList())
    val traffic: StateFlow<List<String>> = _traffic.asStateFlow()

    private val retrigger = MutableStateFlow(0)

    init {
        link.traffic = { line ->
            android.util.Log.d("ELM", line) // follow live with: adb logcat -s ELM
            com.dashwise.DebugLog.log("ELM", line)
            _traffic.update { (it + line).takeLast(TRAFFIC_LINES) }
        }
        scope.launch {
            transport.state
                .map { it is BleTransport.LinkState.Ready }
                .distinctUntilChanged()
                .collectLatest { ready ->
                    currentHeader = null
                    if (ready) {
                        retrigger.collectLatest { initialize() }
                    } else {
                        _state.value = State.Offline
                    }
                }
        }
    }

    /** Run the init sequence again (e.g. after switching the ignition on). */
    fun reinitialize() {
        retrigger.update { it + 1 }
    }

    suspend fun awaitReady() {
        state.first { it is State.Ready }
    }

    /** Sends [command] to the ECU at CAN ID [header] (sets ATSH first when it changes). */
    suspend fun request(header: String, command: String, timeoutMs: Long = 1_500): ElmReply =
        opMutex.withLock {
            if (currentHeader != header) {
                val r = link.send("ATSH$header")
                if (!r.contains("OK")) throw ElmErrorException("ATSH$header answered '${ElmParser.oneLine(r)}'")
                currentHeader = header
            }
            ElmParser.parse(command, link.send(command, timeoutMs))
        }

    /**
     * Manufacturer service 0x21 "read data by local identifier" (read-only): the Suzuki engine data
     * block 21 00, only to the engine ECU (7E0) – never the 7DF broadcast. The command guard allows
     * no other local ID.
     */
    suspend fun readLocalId(header: String, lid: Int, timeoutMs: Long = 2_500): ElmReply {
        require(header == ECU) { "service 21 only to the engine (7E0)" }
        return request(header, String.format(java.util.Locale.ROOT, "21%02X", lid), timeoutMs)
    }

    /** Adapter-local AT command (e.g. ATRV). */
    suspend fun at(command: String, timeoutMs: Long = 1_500): String =
        opMutex.withLock { link.send(command, timeoutMs) }

    suspend fun readVin(): String? {
        val data = request(obdHeader, "0902", 3_000).positive(0x09, intArrayOf(0x02), fromHeader = obdRx) ?: return null
        // First byte is the number of data items (01), then 17 ASCII characters.
        val chars = data.drop(1).filter { it in 0x20..0x7E }.map { it.toChar() }
        return chars.joinToString("").trim().ifEmpty { null }
    }

    /** Mode 03 sent to all emission ECUs (7DF). Returns codes per responding CAN ID. */
    suspend fun readDtcs(): Map<String, List<String>> {
        val reply = request(BROADCAST, "03", 3_000)
        val out = LinkedHashMap<String, List<String>>()
        for (header in reply.frames.keys) {
            val data = reply.positive(0x03, fromHeader = header) ?: continue
            // CAN: first byte is the DTC count, then two bytes per code.
            val codes = data.drop(1).chunked(2)
                .filter { it.size == 2 && (it[0] != 0 || it[1] != 0) }
                .map { decodeDtc(it[0], it[1]) }
            out[header] = codes
        }
        return out
    }

    private suspend fun initialize() {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            attempt++
            try {
                val adapter = opMutex.withLock {
                    currentHeader = null
                    _state.value = State.Initializing("ATZ (reset adapter)")
                    val banner = link.send("ATZ", 5_000)
                    delay(500)
                    for (cmd in INIT_SEQUENCE) {
                        _state.value = State.Initializing(cmd)
                        val r = link.send(cmd, 2_000)
                        if (!r.contains("OK")) throw ElmErrorException("$cmd answered '${ElmParser.oneLine(r)}'")
                    }
                    ElmParser.lines(banner).lastOrNull { it.contains("ELM", ignoreCase = true) }
                        ?: ElmParser.oneLine(banner).ifEmpty { "ELM327" }
                }
                _state.value = State.Initializing("0100 (asking the ECU)")
                // Standard OBD first to the engine ECU directly (7E0). Some ECUs (e.g. Suzuki K14C)
                // refuse that with 7F 01 11 and only answer standard OBD on the functional
                // broadcast address 7DF – then use 7DF for all standard OBD reads.
                val direct = request(ECU, "0100", 6_000)
                val directRx = direct.positiveHeader(0x01, intArrayOf(0x00))
                if (directRx != null) {
                    obdHeader = ECU
                    obdRx = directRx
                } else {
                    _state.value = State.Initializing("0100 via 7DF (broadcast)")
                    val broadcast = request(BROADCAST, "0100", 6_000)
                    val rx = broadcast.positiveHeader(0x01, intArrayOf(0x00), prefer = ECU_RX)
                        ?: throw ElmErrorException(
                            "ECU did not answer 0100 (direct: ${direct.summary()}; broadcast: ${broadcast.summary()}). Is the ignition on?",
                        )
                    obdHeader = BROADCAST
                    obdRx = rx
                }
                com.dashwise.DebugLog.log("SESSION", "standard OBD via $obdHeader, engine answers as $obdRx")
                val vin = try {
                    readVin()
                } catch (e: ObdException) {
                    null
                }
                _state.value = State.Ready(adapter, vin)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: ObdException) {
                _state.value = State.InitFailed(e.message ?: "Init failed", attempt)
                delay(if (attempt < 3) 2_000 else 5_000)
            }
        }
    }

    companion object {
        /** Init sequence after ATZ. Headers on so we can see which ECU answered and reassemble ISO-TP. */
        val INIT_SEQUENCE = listOf("ATE0", "ATL0", "ATS0", "ATH1", "ATSP6")

        const val ECU = "7E0"
        const val ECU_RX = "7E8"
        const val BROADCAST = "7DF"
        private const val TRAFFIC_LINES = 80

        /** Physical request ID 7Ex → response ID 7Ex+8. Null for the functional 7DF. */
        fun responseHeaderFor(header: String): String? =
            if (header == BROADCAST) null
            else Integer.toHexString(header.toInt(16) + 8).uppercase()

        fun decodeDtc(a: Int, b: Int): String {
            val letter = "PCBU"[(a shr 6) and 0x03]
            val d1 = (a shr 4) and 0x03
            return "$letter$d1${hex2(a and 0x0F).last()}${hex2(b)}"
        }
    }
}
