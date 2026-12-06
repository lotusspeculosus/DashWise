package com.dashwise.scan

import com.dashwise.data.DidResultEntity
import com.dashwise.data.ScanDao
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.elm.hex4
import com.dashwise.elm.nrcName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Identifies a DID on one ECU, e.g. 7E0 / 0x1234. */
data class DidKey(val header: String, val did: Int) {
    val text: String get() = "$header:${hex4(did)}"

    companion object {
        fun parse(text: String): DidKey? {
            val parts = text.split(':')
            if (parts.size != 2) return null
            return DidKey(parts[0], parts[1].toIntOrNull(16) ?: return null)
        }
    }
}

/**
 * Reads the DIDs marked "watched" over and over while someone needs them
 * (the Decode screen's live bytes view or the Decode recorder).
 */
class DidPoller(
    private val session: ObdSession,
    dao: ScanDao,
    scope: CoroutineScope,
    /** For the engine data block entry (21 00): read through the live engine's shared cache. */
    private val engine: com.dashwise.obd.LiveEngine,
) {
    private var lastBlockAt = 0L

    data class DidSample(val key: DidKey, val timestamp: Long, val bytes: IntArray)

    class LiveBytes(
        val bytes: IntArray,
        val min: IntArray,
        val max: IntArray,
        val changedAt: LongArray,
        val history: List<IntArray>,
        val samples: Int,
        val updatedAt: Long,
        val error: String? = null,
    )

    val watched: StateFlow<List<DidResultEntity>> =
        dao.watched().stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _live = MutableStateFlow<Map<DidKey, LiveBytes>>(emptyMap())
    val live: StateFlow<Map<DidKey, LiveBytes>> = _live.asStateFlow()

    private val _samples = MutableSharedFlow<DidSample>(extraBufferCapacity = 256)
    val samples: SharedFlow<DidSample> = _samples.asSharedFlow()

    private val clients = MutableStateFlow<Set<String>>(emptySet())

    fun acquire(tag: String) = clients.update { it + tag }
    fun release(tag: String) = clients.update { it - tag }

    fun resetStats() {
        _live.value = emptyMap()
    }

    init {
        scope.launch {
            combine(clients, session.state) { c, s -> c.isNotEmpty() && s is ObdSession.State.Ready }
                .distinctUntilChanged()
                .collectLatest { active -> if (active) loop() }
        }
    }

    private suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            val list = watched.value
            if (list.isEmpty()) {
                delay(300)
                continue
            }
            for (item in list) {
                if (com.dashwise.obd.EngineBlock.isBlock(item.header)) readBlock(DidKey(item.header, item.did))
                else read(DidKey(item.header, item.did))
                delay(5)
            }
            if (list.all { com.dashwise.obd.EngineBlock.isBlock(it.header) }) delay(250) // the block only changes every ~2 s
        }
    }

    private suspend fun read(key: DidKey) {
        val now = System.currentTimeMillis()
        try {
            val reply = session.request(key.header, "22" + hex4(key.did), 1_000)
            val rx = ObdSession.responseHeaderFor(key.header)
            val data = reply.positive(0x22, intArrayOf(key.did shr 8, key.did and 0xFF), rx)
            if (data == null) {
                val nrc = reply.negative(0x22, rx)
                markError(key, nrc?.let { nrcName(it) } ?: reply.summary(), now)
                return
            }
            _samples.tryEmit(DidSample(key, now, data))
            _live.update { m -> m + (key to merge(m[key], data, now)) }
        } catch (e: ObdException) {
            markError(key, e.message ?: "error", now)
        }
    }

    /** The engine data block: one sample per new block (it is re-read about every 2 s), never a mode 22 request. */
    private suspend fun readBlock(key: DidKey) {
        val now = System.currentTimeMillis()
        try {
            val data = engine.readEngineBlock()
            if (data == null) {
                markError(key, "engine does not answer 21 00", now)
                return
            }
            val at = engine.engineBlock.value?.first ?: now
            if (at <= lastBlockAt) return
            lastBlockAt = at
            _samples.tryEmit(DidSample(key, at, data))
            _live.update { m -> m + (key to merge(m[key], data, at)) }
        } catch (e: ObdException) {
            markError(key, e.message ?: "error", now)
        }
    }

    private fun markError(key: DidKey, error: String, now: Long) {
        _live.update { m ->
            val prev = m[key]
            m + (key to (prev?.let {
                LiveBytes(it.bytes, it.min, it.max, it.changedAt, it.history, it.samples, it.updatedAt, error)
            } ?: LiveBytes(IntArray(0), IntArray(0), IntArray(0), LongArray(0), emptyList(), 0, now, error)))
        }
    }

    private fun merge(prev: LiveBytes?, data: IntArray, now: Long): LiveBytes {
        if (prev == null || prev.bytes.size != data.size) {
            return LiveBytes(data, data.copyOf(), data.copyOf(), LongArray(data.size), listOf(data), 1, now)
        }
        val history = (if (prev.history.size >= HISTORY) prev.history.drop(1) else prev.history) + data
        return LiveBytes(
            bytes = data,
            min = IntArray(data.size) { minOf(prev.min[it], data[it]) },
            max = IntArray(data.size) { maxOf(prev.max[it], data[it]) },
            changedAt = LongArray(data.size) { if (data[it] != prev.bytes[it]) now else prev.changedAt[it] },
            history = history,
            samples = prev.samples + 1,
            updatedAt = now,
        )
    }

    companion object {
        const val HISTORY = 120
    }
}
