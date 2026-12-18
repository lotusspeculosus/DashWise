package com.dashwise.auto

import com.dashwise.AppContainer
import com.dashwise.GaugeSettings
import com.dashwise.i18n.t
import com.dashwise.obd.Units
import java.util.Locale

/**
 * What one tile on the car screen shows: plain text only (Android Auto draws it in its own grid).
 * Units and decimals follow that gauge's settings on the phone's Live layout. Also used for the
 * preview in Settings → Android Auto, so phone and car always agree.
 */
data class CarTile(
    val id: String,
    val label: String,
    /** "3,250", "92", "+3.1", "—" (no value yet) or "n/a" (the car doesn't report it). */
    val value: String,
    val unit: String,
    /** 0 = fine … 1 = alarm, null = no limits / no value. */
    val severity: Float?,
    val supported: Boolean,
    /** Where the value sits in the gauge's range, 0…1 (null = no value); [zero] is where 0 sits (LTFT ±). */
    val fraction: Float? = null,
    val zero: Float = 0f,
) {
    /** The big line of a tile: value plus unit. */
    val title: String get() = if (unit.isEmpty() || value == "—" || value == "n/a") value else "$value $unit"
}

object CarTiles {
    /**
     * The values the car screen can show, in order (Settings → Android Auto can change them); the
     * car shows the first [DEFAULT_COUNT] unless the user picks another number of tiles.
     */
    val DEFAULT = listOf("rpm", "speed", "ltft", "coolant", "oil", "boost", "iat", "stft", "battery", "throttle")
    const val MAX_COUNT = 10
    const val MIN_COUNT = 4
    const val DEFAULT_COUNT = 6
    /**
     * Numbers of tiles to choose from: one or two full rows on car screens with four or five tiles
     * per row (DHU 1024 × 800 and a Pioneer unit show five), plus the old six.
     */
    val COUNTS = listOf(4, 5, 6, 8, 10)

    /** Car-screen names: short enough for a grid tile (about 14 characters at 800 × 480). */
    fun label(id: String, fallback: String): String = when (id) {
        "rpm" -> t("Engine speed")
        "ltft" -> "LTFT"
        "stft" -> "STFT"
        "iat" -> t("Intake air")
        "oil" -> t("Oil temp")
        else -> fallback
    }

    fun build(c: AppContainer, ids: List<String>, now: Long = System.currentTimeMillis()): List<CarTile> = ids.map { tile(c, it, now) }

    private fun tile(c: AppContainer, id: String, now: Long): CarTile {
        val signal = c.live.catalog.value.firstOrNull { it.id == id }
            ?: return CarTile(id, t("Unknown value"), "—", "", null, supported = false)
        val supported = c.live.isSupported(signal) != false
        val settings = c.layouts.items().firstOrNull { it.signalId == id }?.settings ?: GaugeSettings()
        val r = c.live.readings.value[id]
        val maxAge = if (signal.fast) 5_000L else 20_000L
        val raw = r?.value?.takeIf { now - r.updatedAt <= maxAge && it.isFinite() }
        val f = format(c, id, raw ?: 0.0)
        val severity = raw?.let { if (settings.hasLimits) settings.severity(it) else signal.gauge.severity?.invoke(it) }
        val lo = settings.min ?: signal.gauge.min
        val hi = settings.max ?: signal.gauge.max
        val span = (hi - lo).takeIf { it > 0 }
        val fraction = if (raw == null || span == null) null else ((raw - lo) / span).coerceIn(0.0, 1.0).toFloat()
        val zero = if (span != null && lo < 0 && hi > 0) (-lo / span).toFloat() else 0f
        return CarTile(
            id = id,
            label = label(id, signal.label),
            value = if (raw == null) (if (supported) "—" else "n/a") else f.first,
            unit = f.second,
            severity = severity,
            supported = supported,
            fraction = fraction,
            zero = zero,
        )
    }

    /**
     * Any raw value of [id] as (number, unit), in that gauge's units and decimals. Also used for the
     * trip lowest/highest on the details screen and for warnings.
     */
    fun format(c: AppContainer, id: String, raw: Double): Pair<String, String> {
        val signal = c.live.catalog.value.firstOrNull { it.id == id } ?: return String.format(Locale.ROOT, "%.1f", raw) to ""
        val settings = c.layouts.items().firstOrNull { it.signalId == id }?.settings ?: GaugeSettings()
        val imp = settings.imperial && Units.convertible(signal.unit)
        val decimals = settings.decimals ?: Units.decimals(signal.decimals, signal.unit, imp)
        val signed = id == "ltft" || id == "stft"
        val value = when (id) {
            "rpm" -> raw.toInt().toString() // no thousands separator: a bigger number fits the tile
            else -> String.format(Locale.ROOT, "%${if (signed) "+" else ""}.${decimals}f", Units.toDisplay(raw, signal.unit, imp))
        }
        return value to if (id == "rpm") "rpm" else Units.label(signal.unit, imp)
    }

    /** "92 °C", "14.1 V": [format] joined. */
    fun text(c: AppContainer, id: String, raw: Double): String = format(c, id, raw).let { (v, u) -> if (u.isEmpty()) v else "$v $u" }
}
