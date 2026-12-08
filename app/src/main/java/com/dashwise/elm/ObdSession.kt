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
        data class Ready(val adapter: String, val vin: String?) : State {
            /** Logged as state changes: never with the full VIN (only the maker code). */
            override fun toString() = "Ready(adapter=$adapter, vin=${vin?.let { it.take(3) + "…" } ?: "none"})"
        }
        /** [ecuAnswered]: a control unit did reply (e.g. refused with 7F), so the ignition is on. */
        data class InitFailed(val message: String, val attempt: Int, val ecuAnswered: Boolean = false) : State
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

    /** The car's bus: 11-bit CAN (most cars, incl. Suzuki), 29-bit CAN, or K-line / J1850. */
    @Volatile var bus: BusMode = BusMode.CAN11
        private set

    /** ELM protocol number found by automatic detection (null = fixed CAN 11-bit 500k). */
    @Volatile var protocol: Char? = null
        private set

    /**
     * Adapter wait (ATST value, hex) found for a car whose broadcast reply comes too late for the
     * adapter's adaptive timing; applied with ATAT0 on every (re)init of this session. Null = defaults.
     */
    @Volatile private var slowTimingSt: String? = null
    private var lastEcuAnswered = false

    /** Whether automatic protocol detection (ATSP0) is on the command whitelist. */
    val autoProtocolAllowed: Boolean
        get() = com.dashwise.safety.CommandGuard.check("ATSP0") is com.dashwise.safety.CommandGuard.Verdict.Allowed

    /** Where mode 03 goes: the 11-bit broadcast on 11-bit CAN, otherwise the adapter's default. */
    private val dtcHeader: String get() = if (bus == BusMode.CAN11) BROADCAST else DEFAULT_HEADER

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

    /**
     * Sends [command] to the ECU at CAN ID [header] (sets ATSH first when it changes). [DEFAULT_HEADER]
     * keeps the adapter's own default (29-bit CAN, K-line). An 11-bit header is refused on other buses,
     * so a request meant for 11-bit CAN can never become an odd frame on a 29-bit or K-line bus.
     */
    suspend fun request(header: String, command: String, timeoutMs: Long = 1_500): ElmReply =
        opMutex.withLock {
            if (header != DEFAULT_HEADER && bus != BusMode.CAN11) {
                throw ElmErrorException("Not available on this car's protocol")
            }
            if (header != DEFAULT_HEADER && currentHeader != header) {
                val r = link.send("ATSH$header")
                if (!r.contains("OK")) throw ElmErrorException("ATSH$header answered '${ElmParser.oneLine(r)}'")
                currentHeader = header
            }
            // With a longer adapter wait (slowBroadcast) every reply takes that much longer too.
            val waitMs = timeoutMs + (slowTimingSt?.toInt(16)?.times(4L) ?: 0L)
            ElmParser.parse(command, link.send(command, waitMs), bus)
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

    private suspend fun finishInit(adapter: String) {
        com.dashwise.DebugLog.log("SESSION", "standard OBD via ${obdHeader.ifEmpty { "adapter default" }}, engine answers as $obdRx, bus $bus")
        val vin = try {
            if (bus == BusMode.LEGACY) null else readVin() // the VIN comes in numbered lines on K-line; not parsed
        } catch (e: ObdException) {
            null
        }
        _state.value = State.Ready(adapter, vin)
    }

    /** Sets the bus mode for ELM protocol number [p] (and turns headers off for K-line / J1850). */
    private suspend fun useBusFor(p: Char) {
        val mode = when (p) {
            '6', '8' -> BusMode.CAN11
            '7', '9' -> BusMode.CAN29
            else -> BusMode.LEGACY
        }
        if (mode == BusMode.LEGACY) opMutex.withLock { link.send("ATH0") }
        bus = mode
        currentHeader = null
    }

    /**
     * Automatic protocol search (ATSP0, only when whitelisted): asks 0100 while the adapter tries
     * every OBD2 protocol, reads which one answered (ATDPN) and sets the bus mode. True when found.
     */
    private suspend fun detectProtocol(): Boolean {
        _state.value = State.Initializing("Searching the car's protocol (can take 15 s)")
        val p = opMutex.withLock {
            link.send("ATSP0")
            currentHeader = null
            link.send("0100", 20_000) // the adapter prints SEARCHING… and settles on the protocol that answers
            ElmParser.oneLine(link.send("ATDPN")).uppercase().lastOrNull { it in '1'..'9' }
        } ?: return false
        protocol = p
        useBusFor(p)
        val header = if (bus == BusMode.CAN11) BROADCAST else DEFAULT_HEADER
        val r = request(header, "0100", 8_000)
        val rx = r.positiveHeader(0x01, intArrayOf(0x00), prefer = ECU_RX) ?: return false
        obdHeader = header
        obdRx = rx
        return true
    }

    suspend fun readVin(): String? {
        val data = request(obdHeader, "0902", 3_000).positive(0x09, intArrayOf(0x02), fromHeader = obdRx) ?: return null
        // First byte is the number of data items (01), then 17 ASCII characters.
        val chars = data.drop(1).filter { it in 0x20..0x7E }.map { it.toChar() }
        return chars.joinToString("").trim().ifEmpty { null }
    }

    /** The car's own odometer (mode 01 PID A6, read-only) in km; null when it doesn't have one. */
    suspend fun readOdometer(): Double? {
        val data = request(obdHeader, "01A6", 2_000).positive(0x01, intArrayOf(0xA6), fromHeader = obdRx) ?: return null
        if (data.size < 4) return null
        return com.dashwise.obd.PidCatalog.entry(0xA6)?.fn?.invoke(data.take(4).toIntArray())
    }

    /** Emission readiness (mode 01 PID 01, read-only) from the engine. Null when it doesn't answer. */
    suspend fun readReadiness(): com.dashwise.obd.Diagnostics.Readiness? {
        val data = request(obdHeader, "0101", 2_000).positive(0x01, intArrayOf(0x01), fromHeader = obdRx) ?: return null
        return com.dashwise.obd.Diagnostics.parseReadiness(data)
    }

    /** Whether freeze-frame requests (mode 02) are on the command whitelist. */
    val freezeFrameAllowed: Boolean
        get() = com.dashwise.safety.CommandGuard.check("020200") is com.dashwise.safety.CommandGuard.Verdict.Allowed

    /** A freeze frame: the code that stored it and the engine values at that moment. */
    data class FreezeFrame(val dtc: String?, val values: List<Pair<String, String>>)

    /**
     * Freeze frame 0 (mode 02, read-only): which code stored it (PID 02) and the standard values
     * saved at that moment. Null when not allowed by the whitelist or when there is no freeze frame.
     */
    suspend fun readFreezeFrame(): FreezeFrame? {
        if (!freezeFrameAllowed) return null
        val cause = request(obdHeader, "020200", 2_000).positive(0x02, intArrayOf(0x02, 0x00), fromHeader = obdRx)
        val dtc = cause?.takeIf { it.size >= 2 && (it[0] != 0 || it[1] != 0) }?.let { decodeDtc(it[0], it[1]) }
            ?: return null // no freeze frame stored
        val values = mutableListOf<Pair<String, String>>()
        for (pid in com.dashwise.obd.Diagnostics.FREEZE_PIDS) {
            if (pid == 0x02) continue
            val entry = com.dashwise.obd.PidCatalog.entry(pid) ?: continue
            val d = request(obdHeader, "02" + hex2(pid) + "00", 2_000)
                .positive(0x02, intArrayOf(pid, 0x00), fromHeader = obdRx) ?: continue
            if (d.size < entry.bytes) continue
            val v = entry.fn(d)
            values += entry.name to (String.format(java.util.Locale.ROOT, "%.${entry.decimals}f", v) + if (entry.unit.isNotEmpty()) " ${entry.unit}" else "")
        }
        return FreezeFrame(dtc, values)
    }

    /** Mode 03 sent to all emission ECUs (7DF). Returns codes per responding CAN ID. */
    suspend fun readDtcs(): Map<String, List<String>> {
        val reply = request(dtcHeader, "03", 3_000)
        val out = LinkedHashMap<String, List<String>>()
        for (header in reply.frames.keys) {
            val data = reply.positive(0x03, fromHeader = header) ?: continue
            // CAN: first byte is the DTC count, then two bytes per code. K-line / J1850: no count.
            val codes = (if (bus == BusMode.LEGACY) data.toList() else data.drop(1)).chunked(2)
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
            lastEcuAnswered = false
            try {
                val adapter = opMutex.withLock {
                    currentHeader = null
                    bus = BusMode.CAN11
                    _state.value = State.Initializing("ATZ (reset adapter)")
                    val banner = link.send("ATZ", 5_000)
                    delay(500)
                    // A protocol found earlier this session: use it straight away (faster reconnects).
                    val base = protocol?.takeIf { autoProtocolAllowed && it != '6' }
                        ?.let { p -> INIT_SEQUENCE.map { c -> if (c == "ATSP6") "ATSP$p" else c } } ?: INIT_SEQUENCE
                    val seq = base + (slowTimingSt?.let { listOf("ATAT0", "ATST$it") } ?: emptyList())
                    for (cmd in seq) {
                        _state.value = State.Initializing(cmd)
                        val r = link.send(cmd, 2_000)
                        if (!r.contains("OK")) throw ElmErrorException("$cmd answered '${ElmParser.oneLine(r)}'")
                    }
                    ElmParser.lines(banner).lastOrNull { it.contains("ELM", ignoreCase = true) }
                        ?: ElmParser.oneLine(banner).ifEmpty { "ELM327" }
                }
                val p = protocol
                if (p != null && p != '6' && p != '8' && autoProtocolAllowed) {
                    // Known non-11-bit protocol: set the bus mode and ask with the adapter's default header.
                    useBusFor(p)
                    val r = request(DEFAULT_HEADER, "0100", 8_000)
                    obdHeader = DEFAULT_HEADER
                    obdRx = r.positiveHeader(0x01, intArrayOf(0x00)) ?: throw ElmErrorException("ECU did not answer 0100 on protocol $p")
                    finishInit(adapter)
                    return
                }
                _state.value = State.Initializing("0100 (asking the ECU)")
                // Standard OBD first to the engine ECU directly (7E0). Some ECUs (e.g. Suzuki K14C)
                // refuse that with 7F 01 11 and only answer standard OBD on the functional
                // broadcast address 7DF – then use 7DF for all standard OBD reads.
                val direct = request(ECU, "0100", 6_000)
                lastEcuAnswered = direct.frames.isNotEmpty()
                val directRx = direct.positiveHeader(0x01, intArrayOf(0x00))
                if (directRx != null) {
                    obdHeader = ECU
                    obdRx = directRx
                } else {
                    _state.value = State.Initializing("0100 via 7DF (broadcast)")
                    val broadcast = request(BROADCAST, "0100", 6_000)
                    val rx = broadcast.positiveHeader(0x01, intArrayOf(0x00), prefer = ECU_RX)
                    if (rx != null) {
                        obdHeader = BROADCAST
                        obdRx = rx
                    } else if (broadcast.status == ReplyStatus.NO_DATA && slowBroadcast()) {
                        // found with a longer adapter wait (see slowBroadcast)
                    } else if (autoProtocolAllowed && detectProtocol()) {
                        com.dashwise.DebugLog.log("SESSION", "protocol $protocol found automatically ($bus)")
                    } else {
                        val slowTried = if (broadcast.status == ReplyStatus.NO_DATA) ", also with ATAT0 + ATSTFF" else ""
                        throw ElmErrorException(
                            "ECU did not answer 0100 (direct: ${direct.summary()}; broadcast: ${broadcast.summary()}$slowTried)." +
                                if (direct.frames.isEmpty()) " Is the ignition on?" else "",
                        )
                    }
                }
                finishInit(adapter)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: ObdException) {
                _state.value = State.InitFailed(e.message ?: "Init failed", attempt, lastEcuAnswered)
                delay(if (attempt < 3) 2_000 else 5_000)
            }
        }
    }

    /**
     * The broadcast got NO DATA. Some adapters (often clones) shorten their wait with adaptive
     * timing after the ECU's quick refusal on 7E0, and then miss a slower 7DF answer. Ask again with
     * adaptive timing off (ATAT0) and the longest wait (ATST FF ≈ 1 s); if the ECU answers, tune the
     * wait down to what this car needs so live data stays reasonably fast. Adapter settings only –
     * nothing extra is sent to the car.
     */
    private suspend fun slowBroadcast(): Boolean {
        _state.value = State.Initializing("0100 via 7DF, longer adapter wait")
        if (!at("ATAT0").contains("OK") || !at("ATSTFF").contains("OK")) return false
        val t0 = System.nanoTime()
        val r = request(BROADCAST, "0100", 8_000)
        val ms = (System.nanoTime() - t0) / 1_000_000
        val rx = r.positiveHeader(0x01, intArrayOf(0x00), prefer = ECU_RX)
        if (rx == null) {
            com.dashwise.DebugLog.log("SESSION", "7DF: no answer even with ATAT0 + ATSTFF (${ms} ms): ${r.summary()}")
            return false
        }
        // With adaptive timing off the adapter waits the full ATST (≈1020 ms) after the last answer,
        // so the ECU's own reply time is roughly what is left. Keep that plus half again, at least 100 ms
        // extra, and never below the adapter's default 200 ms.
        val replyMs = (ms - 1020).coerceAtLeast(0)
        val st = ((replyMs + maxOf(100L, replyMs / 2)) / 4).coerceIn(0x32L, 0xFFL).toInt()
        val hex = hex2(st)
        at("ATST$hex")
        slowTimingSt = hex
        obdHeader = BROADCAST
        obdRx = rx
        com.dashwise.DebugLog.log("SESSION", "7DF answered only with a longer adapter wait (round trip $ms ms) → ATAT0 + ATST$hex (${st * 4} ms)")
        return true
    }

    companion object {
        /** Init sequence after ATZ. Headers on so we can see which ECU answered and reassemble ISO-TP. */
        val INIT_SEQUENCE = listOf("ATE0", "ATL0", "ATS0", "ATH1", "ATSP6")

        const val ECU = "7E0"
        const val ECU_RX = "7E8"
        const val BROADCAST = "7DF"
        /** No ATSH: keep the adapter's default header (29-bit CAN functional, K-line). */
        const val DEFAULT_HEADER = ""
        private const val TRAFFIC_LINES = 80

        /** Physical request ID 7Ex → response ID 7Ex+8. Null for the functional 7DF. */
        fun responseHeaderFor(header: String): String? =
            if (header == BROADCAST || header == DEFAULT_HEADER) null
            else Integer.toHexString(header.toInt(16) + 8).uppercase()

        fun decodeDtc(a: Int, b: Int): String {
            val letter = "PCBU"[(a shr 6) and 0x03]
            val d1 = (a shr 4) and 0x03
            return "$letter$d1${hex2(a and 0x0F).last()}${hex2(b)}"
        }
    }
}
