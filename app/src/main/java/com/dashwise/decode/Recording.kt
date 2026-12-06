package com.dashwise.decode

import com.dashwise.scan.DidKey
import java.io.File

data class Sample(val t: Long, val v: Double)

class RawSample(val t: Long, val bytes: IntArray)

/**
 * A Decode recording: standard PIDs and raw DID bytes, each with its own timestamp.
 *
 * File format (long CSV, easy to append to and easy to paste elsewhere):
 * ```
 * # dashwise decode recording v1
 * timestamp_ms,elapsed_ms,type,key,value
 * 1764090000000,0,pid,coolant,23.0
 * 1764090000140,140,did,7E0:1234,1A2B0001
 * ```
 */
class RecordingData(
    val pids: Map<String, List<Sample>>,
    val dids: Map<DidKey, List<RawSample>>,
    val startedAt: Long,
) {
    val durationMs: Long
        get() {
            val all = pids.values.flatMap { l -> listOfNotNull(l.firstOrNull()?.t, l.lastOrNull()?.t) } +
                dids.values.flatMap { l -> listOfNotNull(l.firstOrNull()?.t, l.lastOrNull()?.t) }
            return if (all.isEmpty()) 0 else all.max() - all.min()
        }

    companion object {
        const val HEADER_COMMENT = "# dashwise decode recording v1"
        const val COLUMNS = "timestamp_ms,elapsed_ms,type,key,value"

        fun load(file: File): RecordingData = parse(file.readLines())

        fun parse(lines: List<String>): RecordingData {
            val pids = HashMap<String, MutableList<Sample>>()
            val dids = HashMap<DidKey, MutableList<RawSample>>()
            var start = Long.MAX_VALUE
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#") || line.startsWith("timestamp_ms")) continue
                val parts = line.split(',')
                if (parts.size < 5) continue
                val t = parts[0].toLongOrNull() ?: continue
                start = minOf(start, t)
                when (parts[2]) {
                    "pid" -> parts[4].toDoubleOrNull()?.let { pids.getOrPut(parts[3]) { mutableListOf() }.add(Sample(t, it)) }
                    "did" -> {
                        val key = DidKey.parse(parts[3]) ?: continue
                        val hex = parts[4]
                        if (hex.length % 2 != 0) continue
                        val bytes = IntArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16) }
                        dids.getOrPut(key) { mutableListOf() }.add(RawSample(t, bytes))
                    }
                }
            }
            return RecordingData(
                pids.mapValues { e -> e.value.sortedBy { it.t } },
                expandEngineBlock(dids).mapValues { e -> e.value.sortedBy { it.t } },
                if (start == Long.MAX_VALUE) 0 else start,
            )
        }

        /**
         * The engine data block (21 00) is recorded as one line per sample; for the analysis every
         * byte that changes becomes its own pseudo DID (two bytes each, so A = that byte and B = the
         * next one for 16-bit values). Bytes that never change are left out.
         */
        fun expandEngineBlock(dids: Map<DidKey, List<RawSample>>): Map<DidKey, List<RawSample>> {
            val out = LinkedHashMap<DidKey, List<RawSample>>()
            for ((key, list) in dids) {
                if (!com.dashwise.obd.EngineBlock.isWholeBlock(key.header, key.did)) {
                    out[key] = list
                    continue
                }
                val length = list.maxOfOrNull { it.bytes.size } ?: 0
                for (i in 0 until length) {
                    if (list.mapNotNull { it.bytes.getOrNull(i) }.distinct().size < 2) continue
                    out[DidKey(key.header, i)] = list.mapNotNull { s ->
                        com.dashwise.obd.EngineBlock.slice(s.bytes, i)?.let { RawSample(s.t, it) }
                    }
                }
            }
            return out
        }
    }
}
