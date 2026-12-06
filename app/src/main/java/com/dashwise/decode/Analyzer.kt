package com.dashwise.decode

import com.dashwise.elm.hex4
import com.dashwise.elm.toHex
import com.dashwise.scan.DidKey
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

enum class Category(val label: String) {
    TEMPERATURE("Temperature"),
    RPM("Engine speed"),
    THROTTLE("Throttle / pedal"),
    SPEED("Vehicle speed"),
    PRESSURE("Pressure / load"),
    VOLTAGE("Voltage"),
    MIXTURE("Mixture / fuel trim"),
    SWITCH("Switch / status"),
    CONSTANT("Constant"),
    UNKNOWN("Unclear"),
    NOT_ENOUGH_DATA("Not enough data"),
}

data class Correlation(val formula: String, val reference: String, val r: Double, val n: Int)

/**
 * The analyzer's *guess* for one DID. Nothing here is a fact until the user confirms it.
 */
data class Suggestion(
    val key: DidKey,
    val category: Category,
    val title: String,
    val detail: String,
    val suggestedName: String,
    val formula: String?,
    val unit: String,
    val confidence: Double,
    val best: Correlation?,
    val topCorrelations: List<Correlation>,
    val secondary: List<String>,
    val samples: Int,
    val length: Int,
    val varyingBytes: List<Int>,
    val minBytes: IntArray,
    val maxBytes: IntArray,
    val distinctPerByte: IntArray,
    val firstBytes: IntArray,
    val lastBytes: IntArray,
    /** Decoded value over time with the suggested formula, for the mini graph. */
    val series: List<Sample>,
    /** The best-matching standard PID over the same period, for the overlay. */
    val referenceSeries: List<Sample>,
)

/**
 * Tries common decodings of each DID's bytes, correlates them with the standard PIDs recorded
 * at the same time and classifies the behaviour. Pure Kotlin; no Android dependencies.
 */
object Analyzer {

    private const val MIN_SAMPLES = 8
    private const val MAX_ALIGN_GAP_MS = 5_000L
    private const val GRAPH_POINTS = 160

    /** Reference ids as written by the recorder (see Signals.DECODE_REFERENCES). */
    private val REF_LABEL = mapOf(
        "coolant" to "coolant", "iat" to "intake air temp", "rpm" to "RPM", "speed" to "speed",
        "map" to "MAP", "throttle" to "throttle", "battery" to "battery voltage",
        "stft" to "STFT", "ltft" to "LTFT",
    )

    private class Candidate(val formula: Formula, val bytes: List<Int>, val signed: Boolean, val order: Int)

    fun analyze(data: RecordingData): List<Suggestion> =
        data.dids.map { (key, samples) -> analyzeDid(key, samples, data.pids) }
            .sortedWith(compareByDescending<Suggestion> { it.category != Category.NOT_ENOUGH_DATA }.thenByDescending { it.confidence })

    fun analyzeDid(key: DidKey, all: List<RawSample>, refs: Map<String, List<Sample>>): Suggestion {
        val length = all.groupingBy { it.bytes.size }.eachCount().maxByOrNull { it.value }?.key ?: 0
        val samples = all.filter { it.bytes.size == length }.sortedBy { it.t }
        val minB = IntArray(length) { i -> samples.minOfOrNull { it.bytes[i] } ?: 0 }
        val maxB = IntArray(length) { i -> samples.maxOfOrNull { it.bytes[i] } ?: 0 }
        val distinct = IntArray(length) { i -> samples.map { it.bytes[i] }.distinct().size }
        val varying = (0 until length).filter { minB[it] != maxB[it] }
        val first = samples.firstOrNull()?.bytes ?: IntArray(0)
        val last = samples.lastOrNull()?.bytes ?: IntArray(0)

        fun base(
            category: Category, title: String, detail: String, name: String, formula: String?, unit: String,
            confidence: Double, best: Correlation? = null, top: List<Correlation> = emptyList(),
            secondary: List<String> = emptyList(), series: List<Sample> = emptyList(), ref: List<Sample> = emptyList(),
        ) = Suggestion(
            key, category, title, detail, name, formula, unit, confidence.coerceIn(0.05, 0.99), best, top,
            secondary, samples.size, length, varying, minB, maxB, distinct, first, last, series, ref,
        )

        if (samples.size < MIN_SAMPLES || length == 0) {
            return base(
                Category.NOT_ENOUGH_DATA, "Not enough data yet",
                "${samples.size} readings so far. Record longer (a cold start to warm engine works best).",
                (if (com.dashwise.obd.EngineBlock.isBlock(key.header)) "Byte ${key.did}" else "DID ${hex4(key.did)}"), null, "", 0.05,
            )
        }

        val sampleFactor = min(1.0, samples.size / 40.0)

        if (varying.isEmpty()) {
            val ascii = asciiOf(first)
            val detail = "All ${samples.size} readings identical (${first.toHex()})." +
                (ascii?.let { " Looks like text: \"$it\" – maybe a part number or software ID." } ?: "")
            return base(
                Category.CONSTANT, "Constant – probably configuration or an ID", detail,
                if (ascii != null) "ID / text ($ascii)" else "Constant ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", null, "",
                0.45 + 0.4 * sampleFactor,
            )
        }

        // ---- correlations -------------------------------------------------------------------
        val candidates = candidatesFor(length, varying)
        val usableRefs = refs.filter { (_, s) -> s.size >= MIN_SAMPLES && range(s.map { it.v }) > 1e-9 }
        val correlations = mutableListOf<Pair<Candidate, Correlation>>()
        for (c in candidates) {
            val decoded = samples.mapNotNull { s -> c.formula.eval(s.bytes)?.let { Sample(s.t, it) } }
            for ((refId, refSamples) in usableRefs) {
                val (x, y) = align(decoded, refSamples)
                if (x.size < MIN_SAMPLES) continue
                val r = pearson(x, y) ?: continue
                correlations += c to Correlation(c.formula.text, refId, r, x.size)
            }
        }
        val ranked = correlations.sortedWith(
            Comparator { a, b ->
                val d = abs(b.second.r) - abs(a.second.r)
                when {
                    abs(d) > 0.02 -> if (d > 0) 1 else -1
                    a.first.bytes.size != b.first.bytes.size -> a.first.bytes.size - b.first.bytes.size
                    else -> a.first.order - b.first.order
                }
            },
        )
        val top = ranked.distinctBy { it.second.reference }.take(4).map { it.second }

        // switch-like bytes: few distinct values
        val switchBytes = varying.filter { distinct[it] <= 3 }
        val secondaryFor = { used: List<Int> -> secondaryFindings(varying - used.toSet(), switchBytes, ranked, samples) }

        val bestPair = ranked.firstOrNull()
        if (bestPair == null || abs(bestPair.second.r) < 0.6) {
            // No clear relation. Slow rise → temperature? Few values → switch?
            val trendByte = varying.firstOrNull { it !in switchBytes } ?: varying.first()
            val f = Formula.parse("${Formula.letter(trendByte)}-40")
            val series = samples.mapNotNull { s -> f.eval(s.bytes)?.let { Sample(s.t, it) } }
            val bestText = bestPair?.let { " Best match: ${REF_LABEL[it.second.reference] ?: it.second.reference} r=${fmt(it.second.r)}." } ?: ""
            if (trendByte !in switchBytes && risesSlowly(series)) {
                return base(
                    Category.TEMPERATURE, "Probably a temperature (unclear which)",
                    "Byte ${Formula.letter(trendByte)} rises slowly after start like a temperature, but does not follow coolant or intake air closely.$bestText",
                    "Temperature ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", f.text, "°C", 0.4 * sampleFactor + 0.1,
                    bestPair?.second, top, secondaryFor(listOf(trendByte)), downsample(series),
                )
            }
            if (switchBytes.isNotEmpty() && switchBytes.size == varying.size) {
                val b = switchBytes.first()
                val values = samples.map { it.bytes[b] }.distinct().sorted().joinToString("/") { String.format(Locale.ROOT, "%02X", it) }
                val changes = samples.zipWithNext().count { (p, q) -> p.bytes[b] != q.bytes[b] }
                val sf = Formula.parse(Formula.letter(b))
                return base(
                    Category.SWITCH, "Probably a switch or status flag",
                    "Byte ${Formula.letter(b)} only takes the values $values ($changes changes).$bestText " +
                        "Try toggling lights, A/C, clutch, brake or gear to see what flips it.",
                    "Status ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", sf.text, "", 0.35 + 0.3 * sampleFactor,
                    bestPair?.second, top, secondaryFor(listOf(b)),
                    downsample(samples.mapNotNull { s -> sf.eval(s.bytes)?.let { Sample(s.t, it) } }),
                )
            }
            val uf = Formula.parse(Formula.letter(varying.first()))
            return base(
                Category.UNKNOWN, "Changes, but no clear relation",
                "Varying bytes: ${varying.joinToString(" ") { Formula.letter(it) }}.$bestText Record a drive with more variation (revs, throttle, speed).",
                "Unknown ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", uf.text, "",
                (bestPair?.second?.r?.let { abs(it) } ?: 0.2) * 0.5 * sampleFactor,
                bestPair?.second, top, secondaryFor(listOf(varying.first())),
                downsample(samples.mapNotNull { s -> uf.eval(s.bytes)?.let { Sample(s.t, it) } }),
            )
        }

        // ---- strong correlation: pick bytes + variant whose scale matches the reference -----
        // Affine variants (A, A-40, A*100/255) correlate identically, and a 16-bit pair often
        // correlates almost as well as its high byte. Among near-ties the one whose values match
        // the reference wins; otherwise the simplest (fewest bytes).
        val topCorr = bestPair.second
        val refId = topCorr.reference
        val refSamples = usableRefs.getValue(refId)
        val refRange = range(refSamples.map { it.v })

        fun bestVariant(group: Candidate): Pair<Candidate, Double> {
            var chosen = group
            var chosenMae = Double.MAX_VALUE
            for (c in candidates.filter { it.bytes == group.bytes && it.signed == group.signed }) {
                val decoded = samples.mapNotNull { s -> c.formula.eval(s.bytes)?.let { Sample(s.t, it) } }
                val (x, y) = align(decoded, refSamples)
                if (x.isEmpty()) continue
                val mae = x.indices.sumOf { abs(x[it] - y[it]) } / x.size
                if (mae < chosenMae) {
                    chosenMae = mae
                    chosen = c
                }
            }
            return chosen to chosenMae
        }

        val contenders = ranked
            .filter { it.second.reference == refId && abs(it.second.r) >= abs(topCorr.r) - 0.02 }
            .map { it.first }
            .distinctBy { it.bytes to it.signed }
            .take(6)
            .map { bestVariant(it) }
        val scaled = contenders.minByOrNull { it.second }?.takeIf { refRange > 0 && it.second / refRange < 0.08 }
        val (chosen, chosenMae) = scaled ?: contenders.first()
        val bestCorr = correlations.firstOrNull { it.first === chosen && it.second.reference == refId }?.second ?: topCorr

        val series = samples.mapNotNull { s -> chosen.formula.eval(s.bytes)?.let { Sample(s.t, it) } }
        val relMae = if (refRange > 0) chosenMae / refRange else 1.0
        val scaleMatch = relMae < 0.08
        val r = bestCorr.r
        val inverse = r < 0
        val refName = REF_LABEL[refId] ?: refId
        val refVariation = when (refId) {
            "rpm" -> min(1.0, refRange / 1500.0)
            "speed" -> min(1.0, refRange / 30.0)
            "throttle" -> min(1.0, refRange / 30.0)
            "coolant", "iat" -> min(1.0, refRange / 15.0)
            "map" -> min(1.0, refRange / 40.0)
            "battery" -> min(1.0, refRange / 1.0)
            else -> min(1.0, refRange / 10.0)
        }
        var confidence = abs(r) * sampleFactor * (0.5 + 0.5 * refVariation) + if (scaleMatch) 0.08 else 0.0
        val corrText = "correlation ${fmt(r)}"
        val f = chosen.formula.text
        val secondary = secondaryFor(chosen.bytes)
        val refSeries = downsample(refSamples.filter { it.t >= (series.firstOrNull()?.t ?: 0) && it.t <= (series.lastOrNull()?.t ?: Long.MAX_VALUE) })

        fun result(category: Category, title: String, detail: String, name: String, unit: String) =
            base(category, title, detail, name, f, unit, confidence, bestCorr, top, secondary, downsample(series), refSeries)

        return when (refId) {
            "coolant" -> {
                val lag = riseLagSeconds(series, refSamples)
                val meanDiff = meanDifference(series, refSamples)
                when {
                    scaleMatch && abs(meanDiff) < 3 -> result(
                        Category.TEMPERATURE, "Probably a temperature – likely coolant (a second copy)",
                        "$f matches coolant almost exactly ($corrText, average difference ${fmt1(meanDiff)} °C).",
                        "Coolant temperature (copy)", "°C",
                    )
                    (lag != null && lag > 30) || meanDiff < -3 -> result(
                        Category.TEMPERATURE, "Probably a temperature – likely oil temperature",
                        "$f follows coolant but rises more slowly ($corrText" +
                            (lag?.let { ", reaches its warm value ~${it.toInt()} s later" } ?: "") + ").",
                        "Oil temperature", "°C",
                    )
                    (lag != null && lag < -30) || meanDiff > 3 -> result(
                        Category.TEMPERATURE, "Probably a temperature – warms faster than coolant",
                        "$f follows coolant but runs ahead of it ($corrText). Could be a head/engine temperature.",
                        "Engine temperature", "°C",
                    )
                    else -> result(
                        Category.TEMPERATURE, "Probably a temperature",
                        "$f follows coolant ($corrText).", "Temperature ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", "°C",
                    )
                }
            }
            "iat" -> result(
                Category.TEMPERATURE, "Probably a temperature – intake or charge air",
                "$f follows intake air temperature ($corrText)" + if (scaleMatch) ", same scale." else ".",
                if (scaleMatch) "Intake air temperature (copy)" else "Charge-air temperature", "°C",
            )
            "rpm" -> if (scaleMatch) result(
                Category.RPM, "Probably engine RPM (another copy)", "$f matches RPM ($corrText).", "Engine RPM (copy)", "rpm",
            ) else result(
                Category.RPM, "Follows engine speed",
                "$f ${if (inverse) "moves opposite to" else "follows"} RPM ($corrText) but on a different scale – " +
                    "could be load, injection time, a pressure target or an idle-control value.",
                "RPM-related ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", "",
            )
            "throttle" -> result(
                Category.THROTTLE, "Probably throttle or accelerator pedal position",
                "$f ${if (inverse) "moves opposite to" else "follows"} throttle ($corrText)" + if (scaleMatch) ", same scale." else ".",
                if (scaleMatch) "Throttle position (copy)" else "Pedal / throttle related", if (scaleMatch) "%" else "",
            )
            "speed" -> result(
                Category.SPEED, "Probably vehicle or wheel speed",
                "$f follows vehicle speed ($corrText)" + if (scaleMatch) ", same scale." else ".",
                if (scaleMatch) "Vehicle speed (copy)" else "Speed related", if (scaleMatch) "km/h" else "",
            )
            "map" -> result(
                Category.PRESSURE, "Probably a pressure or engine-load value",
                "$f follows manifold pressure ($corrText) – boost, load or a turbo/wastegate value.",
                "Pressure / load ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", if (scaleMatch) "kPa" else "",
            )
            "battery" -> result(
                Category.VOLTAGE, "Probably a voltage",
                "$f follows battery voltage ($corrText).", "Voltage ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", "",
            )
            else -> {
                confidence *= 0.85
                result(
                    Category.MIXTURE, "Probably mixture / fuel-trim related",
                    "$f follows $refName ($corrText).", "Mixture ${com.dashwise.obd.EngineBlock.shortName(key.header, key.did)}", "",
                )
            }
        }
    }

    // ---- helpers -------------------------------------------------------------------------------

    private fun candidatesFor(length: Int, varying: List<Int>): List<Candidate> {
        val out = mutableListOf<Candidate>()
        var order = 0
        for (i in varying) {
            val a = Formula.letter(i)
            listOf(a, "$a-40", "$a*100/255").forEach { out += Candidate(Formula.parse(it), listOf(i), false, order++) }
            out += Candidate(Formula.parse("s8($a)"), listOf(i), true, order++)
        }
        for (i in 0 until length - 1) {
            if (i !in varying && (i + 1) !in varying) continue
            val a = Formula.letter(i)
            val b = Formula.letter(i + 1)
            listOf("$a*256+$b", "($a*256+$b)/4", "($a*256+$b)/10", "($a*256+$b)/100")
                .forEach { out += Candidate(Formula.parse(it), listOf(i, i + 1), false, order++) }
            out += Candidate(Formula.parse("s16($a,$b)"), listOf(i, i + 1), true, order++)
        }
        return out
    }

    private fun secondaryFindings(
        others: List<Int>,
        switchBytes: List<Int>,
        ranked: List<Pair<Candidate, Correlation>>,
        samples: List<RawSample>,
    ): List<String> = others.take(4).map { i ->
        val letter = Formula.letter(i)
        val best = ranked.firstOrNull { it.first.bytes == listOf(i) }
        when {
            i in switchBytes -> {
                val values = samples.map { it.bytes[i] }.distinct().sorted()
                    .joinToString("/") { String.format(Locale.ROOT, "%02X", it) }
                "Byte $letter: on/off-like ($values)"
            }
            best != null && abs(best.second.r) >= 0.6 ->
                "Byte $letter: follows ${REF_LABEL[best.second.reference] ?: best.second.reference} (r=${fmt(best.second.r)})"
            else -> "Byte $letter: changes, no clear relation"
        }
    }

    /** For every DID sample, the latest reference value at or before it (within 5 s). */
    fun align(x: List<Sample>, ref: List<Sample>): Pair<DoubleArray, DoubleArray> {
        val xs = ArrayList<Double>()
        val ys = ArrayList<Double>()
        var j = 0
        for (s in x) {
            while (j + 1 < ref.size && ref[j + 1].t <= s.t) j++
            if (ref.isEmpty() || ref[j].t > s.t || s.t - ref[j].t > MAX_ALIGN_GAP_MS) continue
            xs += s.v
            ys += ref[j].v
        }
        return xs.toDoubleArray() to ys.toDoubleArray()
    }

    fun pearson(x: DoubleArray, y: DoubleArray): Double? {
        val n = x.size
        if (n < 2 || n != y.size) return null
        val mx = x.average()
        val my = y.average()
        var sxy = 0.0
        var sxx = 0.0
        var syy = 0.0
        for (i in 0 until n) {
            val dx = x[i] - mx
            val dy = y[i] - my
            sxy += dx * dy
            sxx += dx * dx
            syy += dy * dy
        }
        if (sxx < 1e-12 || syy < 1e-12) return null
        return sxy / sqrt(sxx * syy)
    }

    private fun range(v: List<Double>): Double = if (v.isEmpty()) 0.0 else v.max() - v.min()

    /** Mostly rising over > 2 minutes, like something warming up. */
    fun risesSlowly(series: List<Sample>): Boolean {
        if (series.size < MIN_SAMPLES) return false
        val duration = (series.last().t - series.first().t) / 1000.0
        val values = series.map { it.v }
        val r = range(values)
        if (duration < 120 || r < 3) return false
        val net = values.takeLast(5).average() - values.take(5).average()
        val time = DoubleArray(series.size) { series[it].t.toDouble() }
        val trend = pearson(time, values.toDoubleArray()) ?: return false
        return net > 0.5 * r && trend > 0.85 && values.all { it in -40.0..215.0 }
    }

    /** Seconds the DID needs longer than the reference to reach 90 % of its rise (negative = faster). */
    private fun riseLagSeconds(series: List<Sample>, ref: List<Sample>): Double? {
        val tDid = timeTo90(series) ?: return null
        val inWindow = ref.filter { it.t >= series.first().t && it.t <= series.last().t }
        val tRef = timeTo90(inWindow) ?: return null
        return (tDid - tRef) / 1000.0
    }

    private fun timeTo90(s: List<Sample>): Long? {
        if (s.size < MIN_SAMPLES) return null
        val start = s.take(3).map { it.v }.average()
        val peak = s.maxOf { it.v }
        if (peak - start < 3) return null
        val target = start + 0.9 * (peak - start)
        return s.firstOrNull { it.v >= target }?.t
    }

    private fun meanDifference(series: List<Sample>, ref: List<Sample>): Double {
        val (x, y) = align(series, ref)
        if (x.isEmpty()) return 0.0
        return x.indices.sumOf { x[it] - y[it] } / x.size
    }

    private fun asciiOf(bytes: IntArray): String? {
        val printable = bytes.filter { it in 0x20..0x7E }
        if (printable.size < 4 || printable.size < bytes.size * 0.8) return null
        return printable.map { it.toChar() }.joinToString("").trim().ifEmpty { null }
    }

    fun downsample(s: List<Sample>, points: Int = GRAPH_POINTS): List<Sample> {
        if (s.size <= points) return s
        val step = s.size.toDouble() / points
        return List(points) { s[(it * step).toInt()] }
    }

    fun fmt(r: Double): String = String.format(Locale.ROOT, "%.2f", r)
    private fun fmt1(v: Double): String = String.format(Locale.ROOT, "%.1f", v)

    // ---- text summary for export -----------------------------------------------------------

    fun summaryText(
        suggestions: List<Suggestion>,
        data: RecordingData,
        verdictFor: (DidKey) -> String,
        knownName: (DidKey) -> String?,
    ): String = buildString {
        appendLine("DashWise – mode 22 decode summary")
        appendLine("Bus: CAN 11-bit 500k")
        appendLine("Recording: ${data.durationMs / 1000} s, ${data.dids.size} DIDs, reference PIDs: ${data.pids.keys.sorted().joinToString()}")
        for ((id, s) in data.pids.toSortedMap()) {
            val v = s.map { it.v }
            appendLine("  $id: ${s.size} samples, ${fmt1(v.min())} … ${fmt1(v.max())}")
        }
        appendLine("Byte letters: A = first data byte after the DID. Suggestions are automatic GUESSES unless marked CONFIRMED.")
        appendLine()
        for (s in suggestions) {
            appendLine("=== ${com.dashwise.obd.EngineBlock.title(s.key.header, s.key.did)} (length ${s.length}) ===")
            knownName(s.key)?.let { appendLine("In DID database as: $it") }
            appendLine("Status: ${verdictFor(s.key)}")
            appendLine("Samples: ${s.samples}")
            if (s.length > 0) {
                appendLine("Raw first: ${s.firstBytes.toHex()}   last: ${s.lastBytes.toHex()}")
                val perByte = (0 until s.length).joinToString("  ") { i ->
                    val l = Formula.letter(i)
                    if (s.minBytes[i] == s.maxBytes[i]) "$l=${String.format(Locale.ROOT, "%02X", s.minBytes[i])} const"
                    else "$l ${String.format(Locale.ROOT, "%02X..%02X", s.minBytes[i], s.maxBytes[i])} (${s.distinctPerByte[i]} values)"
                }
                appendLine("Bytes: $perByte")
            }
            if (s.topCorrelations.isNotEmpty()) {
                appendLine("Best correlations: " + s.topCorrelations.joinToString("; ") { "${it.formula} vs ${it.reference} r=${fmt(it.r)} (n=${it.n})" })
            }
            appendLine("GUESS (${(s.confidence * 100).toInt()}%): ${s.title}. ${s.detail}")
            s.formula?.let { appendLine("Suggested formula: $it ${s.unit}".trimEnd()) }
            s.secondary.forEach { appendLine("  - $it") }
            appendLine()
        }
    }
}
