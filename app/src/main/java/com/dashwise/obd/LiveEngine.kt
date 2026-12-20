package com.dashwise.obd

import android.os.SystemClock
import com.dashwise.elm.LinkLostException
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.elm.hex2
import com.dashwise.elm.hex4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * Polls mode 01 PIDs, ATRV and confirmed mode 22 DIDs while anyone needs them (Live screen, CSV
 * logger, Decode recorder, driving features, Android Auto).
 *
 * Only signals somebody asked for are read ([setWanted] / [acquire] with ids), plus a few the driving
 * features always need. That keeps the cycle fast even though the catalog has ~60 values.
 * Fast signals are read every cycle, slow ones (temperatures, LTFT, baro, battery) every 5th. Boost,
 * rpm and speed are read in between, see [PollPlan].
 */
class LiveEngine(private val session: ObdSession, scope: CoroutineScope) {

    data class Reading(val value: Double?, val updatedAt: Long, val error: String? = null)

    /** Lowest and highest value since the last reset (per signal). */
    data class Extremes(val min: Double, val max: Double)

    /** One poll cycle; the logger writes one CSV row per snapshot. */
    data class Snapshot(val timestamp: Long, val values: Map<String, Double?>)

    private val _readings = MutableStateFlow<Map<String, Reading>>(emptyMap())
    val readings: StateFlow<Map<String, Reading>> = _readings.asStateFlow()

    private val _history = MutableStateFlow<Map<String, List<Float>>>(emptyMap())
    /** Last [HISTORY] values per signal, for sparklines. */
    val history: StateFlow<Map<String, List<Float>>> = _history.asStateFlow()

    private val _extremes = MutableStateFlow<Map<String, Extremes>>(emptyMap())
    val extremes: StateFlow<Map<String, Extremes>> = _extremes.asStateFlow()

    private val _supported = MutableStateFlow<Set<Int>?>(null)
    /** Mode 01 PIDs the ECU reports in its 0100/0120/… bitmaps; null until read. */
    val supported: StateFlow<Set<Int>?> = _supported.asStateFlow()

    private val customSignals = MutableStateFlow<List<Signal>>(emptyList())

    private val _engineBlock = MutableStateFlow<Pair<Long, IntArray>?>(null)
    /** Last answer to the engine data block 21 00 (time read, data bytes after "61 00"); for logging and decoding. */
    val engineBlock: StateFlow<Pair<Long, IntArray>?> = _engineBlock.asStateFlow()

    private val _catalog = MutableStateFlow(Signals.ALL)
    /** Every signal the app knows: curated + standard catalog + confirmed DIDs (supported or not). */
    val catalog: StateFlow<List<Signal>> = _catalog.asStateFlow()

    private val _available = MutableStateFlow(Signals.ALL)
    /** Signals the ECU supports (all until 0100/0120/… are read) + confirmed DIDs. */
    val available: StateFlow<List<Signal>> = _available.asStateFlow()

    private val _cycleMs = MutableStateFlow(0L)
    val cycleMs: StateFlow<Long> = _cycleMs.asStateFlow()

    private val _snapshots = MutableSharedFlow<Snapshot>(extraBufferCapacity = 32)
    val snapshots: SharedFlow<Snapshot> = _snapshots.asSharedFlow()

    private val clients = MutableStateFlow<Set<String>>(emptySet())
    private val wanted = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    /** Starts polling for [tag]; [wants] are the signal ids it needs (added to what is read). */
    fun acquire(tag: String, wants: Collection<String> = emptyList()) {
        if (wants.isNotEmpty()) setWanted(tag, wants)
        clients.update { it + tag }
    }

    fun release(tag: String) {
        clients.update { it - tag }
        wanted.update { it - tag }
    }

    /** What [tag] wants read, without starting the poll loop by itself (e.g. the current layout). */
    fun setWanted(tag: String, ids: Collection<String>) = wanted.update { it + (tag to ids.toSet()) }

    fun setCustomSignals(signals: List<Signal>) {
        customSignals.value = signals
        rebuildAvailable()
    }

    fun resetExtremes(id: String? = null) {
        if (id == null) _extremes.value = emptyMap() else _extremes.update { it - id }
    }

    /** The fuel in the tank (consumption calculation); set from the app settings. */
    @Volatile var fuelType: () -> FuelType = { FuelType.PETROL }

    private fun fuelPossible(): Boolean? {
        if (_supported.value == null) return null
        val has5e = 0x5E in _supported.value!!
        return has5e || (decoderFor(Signals.MAF) != null && fuelType().afr != null)
    }

    /** true / false once the bitmaps are read, null before that (or for DIDs: always true). */
    fun isSupported(signal: Signal): Boolean? {
        if (signal.kind == Kind.CALC) return fuelPossible()
        if (signal.kind == Kind.DID || signal.kind == Kind.BATTERY) return true
        if (signal.kind == Kind.LOCAL) return localSupported[localKey(signal)]
        if (_supported.value == null) return null
        return when (signal.kind) {
            Kind.BOOST -> decoderFor(Signals.MAP) != null && decoderFor(Signals.BARO) != null
            else -> decoderFor(signal) != null
        }
    }

    init {
        scope.launch {
            combine(clients, session.state) { c, s -> c.isNotEmpty() && s is ObdSession.State.Ready }
                .distinctUntilChanged()
                .collectLatest { active -> if (active) pollLoop() }
        }
    }

    /**
     * Focus mode (performance timers): read only these ids, as fast as possible. Everything else
     * pauses until [setFocus] is called with null.
     */
    @Volatile private var focus: Set<String>? = null

    /**
     * Boost first: MAP is read again whenever [PollPlan.PRIORITY_MS] passed, between the other values, so
     * boost moves about 5× a second instead of once per cycle (~1.5×). Rpm and speed follow about
     * twice a second; the others get a little slower. Only the order changes – the same service 01
     * requests as always.
     */
    @Volatile var boostFirst: Boolean = true

    /** The app is on the phone's screen. If not, values only shown there are read less often. */
    @Volatile var screenVisible: Boolean = false

    fun setFocus(ids: Set<String>?) {
        focus = ids
    }

    /** Ids to read this cycle: everything wanted plus what the driving features rely on. */
    private fun pollIds(): Set<String> {
        focus?.let { return it }
        val ids = HashSet<String>(ESSENTIALS)
        wanted.value.values.forEach { ids.addAll(it) }
        if (Signals.BOOST.id in ids) {
            ids.add(Signals.MAP.id)
            ids.add(Signals.BARO.id)
        }
        if (Signals.FUEL_RATE.id in ids || Signals.ECONOMY.id in ids) {
            ids.addAll(listOf(Signals.MAF.id, Signals.SPEED.id, Signals.STFT.id, Signals.LTFT.id, PidCatalog.signalId(0x5E)))
        }
        return ids
    }

    /** The list remembered from the last connection, so pickers are right before connecting. */
    fun restoreSupported(set: Set<Int>) {
        if (set.isEmpty() || _supported.value != null) return
        _supported.value = set
        rebuildAvailable()
    }

    // ---- manufacturer data block (21 00 on the engine) ----

    /** Last block per "header:lid": time read + data bytes (null = no answer). Shared by all LOCAL signals. */
    private val localBlocks = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, IntArray?>>()
    private val localFailures = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** The poll loop and the Decode tool both read the block; one request at a time, shared cache. */
    private val localMutex = kotlinx.coroutines.sync.Mutex()
    /** null = not tried yet, true = answered, false = gave up for this connection. */
    private val localSupported = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    private fun localKey(signal: Signal) = "${signal.header}:${signal.local?.lid}"

    /**
     * The engine data block (21 00 on 7E0) from the shared cache, read again when older than
     * [LOCAL_INTERVAL_MS]. Null when the engine does not answer it. Used by the Decode tool.
     */
    suspend fun readEngineBlock(): IntArray? = localBlock(ObdSession.ECU, 0x00)

    /**
     * The 21 xx block for [signal], read at most every [LOCAL_INTERVAL_MS] (about 30 CAN frames
     * per answer, so not every cycle). After 3 answers without data the engine is taken not to
     * have it (other makes) and it is not asked again until the next connection.
     */
    private suspend fun localBlock(signal: Signal): IntArray? {
        val header = signal.header ?: return null
        val lid = signal.local?.lid ?: return null
        return localBlock(header, lid)
    }

    /** Whether the Suzuki engine data block may be asked for at all (only Suzuki, or an unknown make). */
    @Volatile var localBlocksAllowed: () -> Boolean = { true }

    private suspend fun localBlock(header: String, lid: Int): IntArray? = localMutex.withLock {
        val key = "$header:$lid"
        if (localSupported[key] == false) return@withLock null
        if (!localBlocksAllowed()) { // another make: never send 21 00 there
            localSupported[key] = false
            rebuildAvailable()
            return@withLock null
        }
        if (session.bus != com.dashwise.elm.BusMode.CAN11) { // the Suzuki block lives on 11-bit CAN only
            localSupported[key] = false
            rebuildAvailable()
            return@withLock null
        }
        val now = SystemClock.elapsedRealtime()
        localBlocks[key]?.let { (at, data) -> if (now - at < LOCAL_INTERVAL_MS) return@withLock data }
        val data = session.readLocalId(header, lid)
            .positive(0x21, intArrayOf(lid), ObdSession.responseHeaderFor(header))
        localBlocks[key] = now to data
        if (data != null) {
            localFailures[key] = 0
            localSupported[key] = true
            if (header == ObdSession.ECU && lid == 0x00) _engineBlock.value = System.currentTimeMillis() to data
        } else {
            val n = (localFailures[key] ?: 0) + 1
            localFailures[key] = n
            if (n >= 3 && localSupported[key] != true) {
                localSupported[key] = false
                com.dashwise.DebugLog.log("PIDS", "engine data block $key not answered – not asking again this connection")
                rebuildAvailable()
            }
        }
        data
    }

    private suspend fun pollLoop() {
        localBlocks.clear(); localFailures.clear(); localSupported.clear()
        rebuildAvailable()
        detectSupported() // every connection: cheap (3 requests) and catches a different car/adapter
        var cycle = 0
        val plan = PollPlan()
        while (currentCoroutineContext().isActive) {
            val started = SystemClock.elapsedRealtime()
            val slowTurn = cycle % 5 == 0
            val ids = pollIds()
            val priority = if (boostFirst && focus == null && Signals.BOOST.id in ids) {
                _available.value.firstOrNull { it.id == Signals.MAP.id && it.kind == Kind.PID }
            } else null
            val gauges = if (priority == null) emptyList() else _available.value.filter { it.id in GAUGES && it.kind == Kind.PID }
            val gaugeIds = gauges.map { it.id }
            val background = if (focus == null) PollPlan.background(wanted.value, ESSENTIALS, screenVisible) else emptySet()
            var inBackground = 0
            var reads = 0
            suspend fun readPriority() {
                val p = priority ?: return
                read(p)
                updateBoost()
                plan.read(p.id, SystemClock.elapsedRealtime())
                reads++
            }
            suspend fun readPriorityIfDue() {
                if (priority != null && plan.due(priority.id, SystemClock.elapsedRealtime(), PollPlan.PRIORITY_MS)) readPriority()
            }
            /** Boost when it is due and at most one gauge value, so the others keep moving on any adapter. */
            suspend fun readBetween() {
                readPriorityIfDue()
                val id = plan.gaugeDue(gaugeIds, SystemClock.elapsedRealtime(), _cycleMs.value) ?: return
                read(gauges.first { it.id == id })
                plan.read(id, SystemClock.elapsedRealtime())
                reads++
                readPriorityIfDue()
            }
            readBetween()
            for (signal in _available.value) {
                if (signal.kind == Kind.BOOST || signal.kind == Kind.CALC) continue
                if (signal.kind != Kind.DID && signal.id !in ids) continue
                if (focus != null && signal.kind == Kind.DID) continue
                if (!signal.fast && !slowTurn && signal.kind != Kind.LOCAL) continue // LOCAL paces itself
                if (signal === priority || signal in gauges) continue // read between the others
                // Not visible anywhere: take turns, so every cycle stays about as long.
                if (signal.fast && signal.id in background && (cycle + inBackground++) % PollPlan.BACKGROUND_EVERY != 0) continue
                read(signal)
                if (signal.kind != Kind.LOCAL) reads++ // usually from the cache, not a request
                readBetween()
            }
            if (reads == 0) readPriority() // nothing else to read: boost sets the pace
            updateBoost()
            updateFuel()
            val values = _readings.value.mapValues { it.value.value }
            _snapshots.tryEmit(Snapshot(System.currentTimeMillis(), values))
            appendHistory(values)
            _cycleMs.value = SystemClock.elapsedRealtime() - started
            cycle++
            delay(5) // let the scanner/recorder get a turn on the queue
        }
    }

    private suspend fun read(signal: Signal) {
        val now = System.currentTimeMillis()
        try {
            val value: Double? = when (signal.kind) {
                Kind.BATTERY -> parseVolts(session.at("ATRV"))
                Kind.PID -> {
                    val decoder = decoderFor(signal) ?: return
                    val data = session.request(session.obdHeader, "01" + hex2(decoder.pid))
                        .positive(0x01, intArrayOf(decoder.pid), fromHeader = session.obdRx)
                    if (data != null && data.size >= decoder.bytes) decoder.fn(data) else null
                }
                Kind.DID -> {
                    val header = signal.header ?: return
                    val did = signal.did ?: return
                    if (EngineBlock.isBlock(header)) {
                        // A byte of the engine data block, confirmed in the Decode tool: no request of its own.
                        val bytes = readEngineBlock()?.let { EngineBlock.slice(it, did) }
                        put(signal.id, Reading(bytes?.let { signal.formula?.eval(it) }, now, if (bytes == null) "no data" else null))
                        return
                    }
                    val data = session.request(header, "22" + hex4(did))
                        .positive(0x22, intArrayOf(did shr 8, did and 0xFF), ObdSession.responseHeaderFor(header))
                    data?.let { signal.formula?.eval(it) }
                }
                Kind.LOCAL -> {
                    val field = signal.local ?: return
                    val block = localBlock(signal)
                    block?.getOrNull(field.index)?.let(field.fn)
                }
                Kind.BOOST, Kind.CALC -> return
            }
            put(signal.id, Reading(value, now, if (value == null) "no data" else null))
        } catch (e: LinkLostException) {
            put(signal.id, Reading(null, now, e.message))
            delay(500) // the session state change will stop this loop
        } catch (e: ObdException) {
            put(signal.id, Reading(null, now, e.message))
        }
    }

    /**
     * Boost = MAP − baro. Only from a MAP value read just now: when MAP stops answering (ignition
     * off), boost goes blank too instead of repeating the last value. Baro changes slowly and is
     * read less often, so an older baro value is fine.
     */
    private fun updateBoost() {
        val now = System.currentTimeMillis()
        val mapReading = _readings.value[Signals.MAP.id]
        val map = mapReading?.value?.takeIf { now - mapReading.updatedAt < 5_000 }
        val baro = _readings.value[Signals.BARO.id]?.value
        if (map != null && baro != null) {
            put(Signals.BOOST.id, Reading((map - baro) / 100.0, now))
        } else if (_readings.value[Signals.BOOST.id]?.value != null) {
            put(Signals.BOOST.id, Reading(null, now, "no MAP"))
        }
    }

    /**
     * Fuel use: the engine's own fuel rate (PID 5E) when it has one, otherwise from MAF and the fuel
     * trims for the chosen fuel. Only from values read just now, so it goes blank with the engine.
     */
    private fun updateFuel() {
        val now = System.currentTimeMillis()
        fun fresh(id: String, ms: Long) = _readings.value[id]?.takeIf { now - it.updatedAt < ms }?.value
        val lh = fresh(PidCatalog.signalId(0x5E), 5_000) ?: fresh(Signals.MAF.id, 5_000)?.let { maf ->
            val trim = (fresh(Signals.STFT.id, 10_000) ?: 0.0) + (fresh(Signals.LTFT.id, 30_000) ?: 0.0)
            fuelType().litresPerHour(maf, trim)
        }
        if (lh == null) {
            if (_readings.value[Signals.FUEL_RATE.id]?.value != null) {
                put(Signals.FUEL_RATE.id, Reading(null, now, "no data"))
                put(Signals.ECONOMY.id, Reading(null, now, "no data"))
            }
            return
        }
        put(Signals.FUEL_RATE.id, Reading(lh, now))
        val speed = fresh(Signals.SPEED.id, 5_000)
        put(Signals.ECONOMY.id, Reading(speed?.let { FuelType.per100km(lh, it) }, now, if (speed == null || speed < 5) "standing still" else null))
    }

    private fun appendHistory(values: Map<String, Double?>) {
        _history.update { old ->
            val next = HashMap(old)
            for ((id, v) in values) {
                if (v == null) continue
                val list = old[id].orEmpty()
                next[id] = (if (list.size >= HISTORY) list.drop(list.size - HISTORY + 1) else list) + v.toFloat()
            }
            next
        }
    }

    private fun put(id: String, r: Reading) {
        _readings.update { it + (id to r) }
        val v = r.value ?: return
        if (v.isNaN() || v.isInfinite()) return
        _extremes.update { map ->
            val e = map[id]
            if (e != null && v >= e.min && v <= e.max) map
            else map + (id to Extremes(minOf(e?.min ?: v, v), maxOf(e?.max ?: v, v)))
        }
    }

    fun decoderFor(signal: Signal): Decoder? {
        val sup = _supported.value ?: return signal.candidates.firstOrNull()
        return signal.candidates.firstOrNull { it.pid in sup }
    }

    private fun rebuildAvailable() {
        // Values from the engine data block count as available until the engine fails to answer it.
        val standard = if (_supported.value == null) Signals.ALL
        else Signals.ALL.filter { s -> isSupported(s) == true || (s.kind == Kind.LOCAL && isSupported(s) != false) }
        _available.value = standard + customSignals.value
        _catalog.value = Signals.ALL + customSignals.value
    }

    /** Reads the 0100, 0120, 0140 … bitmaps. */
    private suspend fun detectSupported() {
        val set = mutableSetOf<Int>()
        var base = 0x00
        try {
            while (base <= 0xC0) {
                val data = session.request(session.obdHeader, "01" + hex2(base))
                    .positive(0x01, intArrayOf(base), fromHeader = session.obdRx) ?: break
                if (data.size < 4) break
                for (i in 0 until 32) {
                    if ((data[i / 8] shr (7 - i % 8)) and 1 == 1) set.add(base + i + 1)
                }
                if ((base + 0x20) !in set) break
                base += 0x20
            }
        } catch (e: ObdException) {
            // keep what we have
        }
        if (set.isEmpty()) return
        _supported.value = set
        rebuildAvailable()
    }

    companion object {
        const val HISTORY = 90

        /** Always read while polling: trips, warm-up guide, cool-down timer and car check use them. */
        val ESSENTIALS = setOf("rpm", "speed", "coolant", "iat", "boost", "map", "baro", "stft", "ltft", "battery", Signals.ECU_VOLTAGE_ID, Signals.OIL_PID_ID, Signals.OIL.id, "fuel_lh")

        /** How often the 21 00 engine block is read (oil temperature changes ≤ 1 °C per 2 s). */
        const val LOCAL_INTERVAL_MS = 2_000L
        /** Read between the others, about twice a second. */
        private val GAUGES = setOf("rpm", "speed")

        private val VOLTS = Regex("(\\d+(?:\\.\\d+)?)\\s*V")
        fun parseVolts(raw: String): Double? = VOLTS.find(raw)?.groupValues?.get(1)?.toDoubleOrNull()

        /** Decodes a 4-byte "supported PIDs" bitmap answer to 01 [base]. */
        fun bitmapPids(base: Int, data: IntArray): Set<Int> =
            (0 until 32).filter { (data[it / 8] shr (7 - it % 8)) and 1 == 1 }.map { base + it + 1 }.toSet()
    }
}
