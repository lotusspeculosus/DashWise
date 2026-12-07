package com.dashwise.compat

import com.dashwise.garage.Vin
import com.dashwise.i18n.t
import com.dashwise.obd.Kind
import com.dashwise.obd.Signal
import com.dashwise.obd.Signals
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * "Does DashWise work on this car?": what the adapter and the engine told us on the first
 * connection. Holds no VIN – only the maker code (VIN 1–3) and the model year (from VIN 10).
 */
data class CompatReport(
    val createdAt: Long,
    /** Which car this is about (salted VIN hash, or a fingerprint when the car gives no VIN). Never uploaded. */
    val carKey: String,
    val elmVersion: String?,
    /** ATDPN answer, e.g. "A6" (A = found automatically). */
    val protocol: String?,
    /** Response IDs that answered 0100, e.g. 7E8, 7E9. */
    val ecus: List<String>,
    /** "0100" → "BE3FB813" (hex of the 4 bitmap bytes), null = range not supported / no answer. */
    val bitmasks: Map<String, String?>,
    val pids: Set<Int>,
    val wmi: String?,
    val modelYear: Int?,
    val engineBlock: Boolean?,
) {
    val brand: String? get() = wmi?.let { Vin.maker(it) ?: OTHER }
    val isSuzuki: Boolean get() = brand == "Suzuki"

    /** Every standard live value: supported or not by this car. */
    val values: List<Pair<Signal, Boolean>> get() = liveValues().map { it to supports(it, pids) }
    val supportedCount: Int get() = values.count { it.second }
    val totalCount: Int get() = values.size

    val protocolName: String get() = protocolName(protocol)

    fun summary(): String = t("%1\$s of %2\$s live values supported", supportedCount, totalCount)

    /** For the server (and the JSON in "Share report"). No car key, no VIN. */
    fun toJson(): JSONObject = JSONObject()
        .put("format", 1)
        .put("created_at", createdAt / 1000)
        .put("elm_version", elmVersion ?: JSONObject.NULL)
        .put("protocol", protocol ?: JSONObject.NULL)
        .put("protocol_name", protocolName)
        .put("ecus", JSONArray(ecus))
        .put("bitmasks", JSONObject().apply { RANGES.forEach { r -> put(r, bitmasks[r] ?: JSONObject.NULL) } })
        .put("pids", JSONArray(pids.sorted().map { hex(it) }))
        .put("manufacturer_code", wmi ?: JSONObject.NULL)
        .put("model_year", modelYear ?: JSONObject.NULL)
        .put("brand", brand ?: JSONObject.NULL)
        .put("engine_block_2100", engineBlock ?: JSONObject.NULL)
        .put("supported_count", supportedCount)
        .put("total_count", totalCount)
        .put("values", JSONArray(values.map { (s, ok) -> JSONObject().put("id", s.id).put("name", s.labelEn).put("pid", pidOf(s)).put("supported", ok) }))

    /** Saved on the phone: the JSON above plus the car key. */
    fun toStorageJson(): JSONObject = toJson().put("car_key", carKey).put("created_ms", createdAt)

    /** Readable report for sharing. */
    fun toText(): String = buildString {
        appendLine(t("DashWise compatibility report"))
        appendLine(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(createdAt)))
        appendLine()
        appendLine(t("Car: %1\$s", listOfNotNull(brand, modelYear?.toString(), wmi?.let { "($it)" }).joinToString(" ").ifEmpty { t("unknown (no VIN)") }))
        appendLine(t("Adapter: %1\$s", elmVersion ?: "—"))
        appendLine(t("Protocol: %1\$s", protocolName))
        appendLine(t("Control units that answered: %1\$s", ecus.joinToString(", ").ifEmpty { "—" }))
        appendLine(summary())
        appendLine()
        values.forEach { (s, ok) -> appendLine((if (ok) "✓ " else "✗ ") + s.label + " (01 " + pidOf(s) + ")") }
    }

    companion object {
        const val OTHER = "Other"
        val RANGES = listOf("0100", "0120", "0140", "0160", "0180", "01A0", "01C0")

        private fun hex(v: Int) = String.format(Locale.ROOT, "%02X", v)

        /** Standard mode 01 values (plus boost, which is calculated from two of them). */
        fun liveValues(): List<Signal> = Signals.ALL.filter { (it.kind == Kind.PID && it.candidates.isNotEmpty()) || it.kind == Kind.BOOST }

        fun supports(s: Signal, pids: Set<Int>): Boolean = when (s.kind) {
            Kind.BOOST -> 0x0B in pids && 0x33 in pids
            else -> s.candidates.any { it.pid in pids }
        }

        fun pidOf(s: Signal): String = when (s.kind) {
            Kind.BOOST -> "0B+33"
            else -> s.candidates.joinToString("/") { hex(it.pid) }
        }

        fun protocolName(p: String?): String {
            // ATDPN answers "6", or "A6" when the adapter found it automatically.
            val n = p?.trim()?.uppercase()?.let { if (it.length == 2 && it[0] == 'A') it.substring(1) else it }?.singleOrNull()
            return when (n) {
                '1' -> "SAE J1850 PWM"
                '2' -> "SAE J1850 VPW"
                '3' -> "ISO 9141-2"
                '4' -> "ISO 14230-4 KWP (5 baud init)"
                '5' -> "ISO 14230-4 KWP (fast init)"
                '6' -> "ISO 15765-4 CAN (11 bit, 500 kbaud)"
                '7' -> "ISO 15765-4 CAN (29 bit, 500 kbaud)"
                '8' -> "ISO 15765-4 CAN (11 bit, 250 kbaud)"
                '9' -> "ISO 15765-4 CAN (29 bit, 250 kbaud)"
                else -> p?.ifBlank { null } ?: "—"
            }
        }

        /** Reads a saved report; null if damaged. */
        fun fromStorage(o: JSONObject): CompatReport? = runCatching {
            val bm = o.optJSONObject("bitmasks")
            CompatReport(
                createdAt = o.optLong("created_ms", o.optLong("created_at") * 1000),
                carKey = o.getString("car_key"),
                elmVersion = o.optString("elm_version").takeIf { !o.isNull("elm_version") && it.isNotBlank() },
                protocol = o.optString("protocol").takeIf { !o.isNull("protocol") && it.isNotBlank() },
                ecus = o.optJSONArray("ecus")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty(),
                bitmasks = RANGES.associateWith { r -> bm?.takeIf { !it.isNull(r) }?.optString(r)?.ifBlank { null } },
                pids = o.optJSONArray("pids")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).toIntOrNull(16) }.toSet() }.orEmpty(),
                wmi = o.optString("manufacturer_code").takeIf { !o.isNull("manufacturer_code") && it.length == 3 },
                modelYear = if (o.isNull("model_year")) null else o.optInt("model_year").takeIf { it in 1980..2100 },
                engineBlock = if (o.isNull("engine_block_2100") || !o.has("engine_block_2100")) null else o.optBoolean("engine_block_2100"),
            )
        }.getOrNull()
    }
}
