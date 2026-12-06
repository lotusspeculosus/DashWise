package com.dashwise.auto

import com.dashwise.i18n.t

import android.graphics.Color
import com.dashwise.AppContainer
import com.dashwise.GaugeSettings
import com.dashwise.GaugeStyle
import com.dashwise.Prefs
import com.dashwise.drive.WarmUp
import com.dashwise.obd.Units
import java.util.Locale

/**
 * Turns one value (signal id, or "@trip" / "@check") into what the car screen shows: a [TileArt.Card]
 * plus a short state line. Used by the tile grid and by the full-screen dashboard. Units, decimals
 * and limits follow that gauge's settings on the phone's Live layout.
 */
object AutoCards {
    private val TEXT = Color.rgb(0xE8, 0xEE, 0xF5)

    fun build(c: AppContainer, id: String): Pair<TileArt.Card, String> = when (id) {
        Prefs.TILE_TRIP -> trip(c)
        Prefs.TILE_CHECK -> check(c)
        else -> value(c, id)
    }

    /** Car-screen names (more readable than the short phone labels). */
    fun carLabel(id: String, fallback: String): String = when (id) {
        "rpm" -> t("Engine speed")
        "ltft" -> t("Long-term fuel trim")
        "stft" -> t("Short-term fuel trim")
        "iat" -> t("Intake air")
        "throttle" -> "Throttle"
        "oil" -> t("Oil temperature")
        else -> fallback
    }

    private fun fmt1(v: Double, decimals: Int, sign: Boolean = false) =
        String.format(Locale.ROOT, "%${if (sign) "+" else ""}.${decimals}f", v)

    private fun clock(seconds: Long): String =
        if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60)
        else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)

    private fun fresh(c: AppContainer, id: String, maxAgeMs: Long): Double? {
        val r = c.live.readings.value[id] ?: return null
        return if (System.currentTimeMillis() - r.updatedAt <= maxAgeMs) r.value else null
    }

    private fun value(c: AppContainer, id: String): Pair<TileArt.Card, String> {
        val signal = c.live.catalog.value.firstOrNull { it.id == id }
            ?: return TileArt.Card(TileArt.CardStyle.NUMBER, t("Unknown value"), "—", "", TileArt.ACCENT) to "Unknown"
        val item = c.layouts.items().firstOrNull { it.signalId == id }
        val settings = item?.settings ?: GaugeSettings()
        val style = when (item?.style) {
            GaugeStyle.ROUND -> TileArt.CardStyle.ROUND
            GaugeStyle.BAR -> TileArt.CardStyle.BAR
            GaugeStyle.NUMBER -> TileArt.CardStyle.NUMBER
            null -> when (id) {
                "rpm", "boost" -> TileArt.CardStyle.ROUND
                "coolant", "iat", "oil" -> TileArt.CardStyle.BAR
                else -> TileArt.CardStyle.NUMBER
            }
        }
        val maxAge = if (signal.fast) 5_000L else 20_000L
        val raw = fresh(c, id, maxAge)
        val imp = settings.imperial && Units.convertible(signal.unit)
        val decimals = settings.decimals ?: Units.decimals(signal.decimals, signal.unit, imp)
        val unit = Units.label(signal.unit, imp)
        val signed = id == "ltft" || id == "stft"
        fun disp(v: Double) = fmt1(Units.toDisplay(v, signal.unit, imp), decimals, signed)
        val value = raw?.let { v ->
            if (id == "rpm") String.format(Locale.ROOT, "%,d", v.toInt()) else disp(v)
        } ?: if (c.live.isSupported(signal) == false) "n/a" else "—"
        val severity = raw?.let { if (settings.hasLimits) settings.severity(it) else signal.gauge.severity?.invoke(it) }
        val lo = settings.min ?: signal.gauge.min
        val hi = settings.max ?: signal.gauge.max
        val fraction = raw?.let { if (hi > lo) ((it - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f) else null }
        val warning = severity != null && severity >= 0.34f
        val color = when {
            raw == null -> TileArt.ACCENT
            severity == null -> if (id == "rpm" || id == "boost") TileArt.ACCENT else TEXT
            else -> TileArt.severityColor(severity)
        }
        val ext = c.live.extremes.value[id]
        val warm = c.drive.warmUp.value.level
        val trip = c.drive.trip.value
        val health = c.drive.health.value

        val topRight = when {
            id == "boost" && ext != null -> t("Max boost ") + disp(ext.max)
            id == "speed" && trip?.maxSpeed != null -> "Top " + fmt1(Units.toDisplay(trip.maxSpeed, "km/h", imp), 0) + " " + Units.label("km/h", imp)
            signed && warning -> "Mixture"
            else -> null
        }
        val bottom = when {
            id == "speed" && trip != null && trip.durationS > 60 ->
                t("Avg speed ") + fmt1(Units.toDisplay(trip.distanceKm / (trip.durationS / 3600.0), "km/h", imp), 0) + " " + Units.label("km/h", imp)
            id == "oil" && raw != null && raw < 70 -> t("Calculated · warming up")
            id == "oil" -> t("Calculated by the engine")
            id == "coolant" && style == TileArt.CardStyle.BAR -> when (warm) {
                WarmUp.Level.COLD -> t("Cold – keep revs low")
                WarmUp.Level.WARMING -> t("Warming up")
                else -> null
            }
            id == "battery" && health != null -> listOfNotNull(
                health.crankV?.let { "Cranking " + fmt1(it, 1) + " V" },
                health.restV?.let { "rest " + fmt1(it, 1) + " V" },
            ).joinToString(" · ").ifEmpty { null }
            ext != null && style != TileArt.CardStyle.ROUND -> "Min–max " + disp(ext.min) + " / " + disp(ext.max)
            else -> null
        }
        val card = TileArt.Card(
            style = style,
            label = carLabel(id, signal.label),
            value = value,
            unit = if (id == "rpm") "rpm" else unit,
            color = color,
            fraction = fraction,
            history = c.live.history.value[id].orEmpty().let { h -> if (imp) h.map { Units.toDisplay(it.toDouble(), signal.unit, true).toFloat() } else h },
            topRight = topRight,
            bottom = bottom,
            rangeLo = fmt1(Units.toDisplay(lo, signal.unit, imp), 0),
            rangeHi = fmt1(Units.toDisplay(hi, signal.unit, imp), 0),
            warning = warning,
        )
        val state = when {
            raw == null -> if (c.live.isSupported(signal) == false) t("Not supported") else "Waiting…"
            id == "coolant" && warm == WarmUp.Level.COLD -> "Cold"
            id == "coolant" && warm == WarmUp.Level.WARMING -> t("Warming up")
            id == "battery" && health?.runV != null && (health.runV in 13.2..15.0) -> t("Charging OK")
            severity == null -> carLabel(id, signal.label)
            severity < 0.34f -> "Normal"
            severity < 0.67f -> "Check"
            else -> "Alarm"
        }
        return card to state
    }

    private fun trip(c: AppContainer): Pair<TileArt.Card, String> {
        val trip = c.drive.trip.value
        val card = if (trip != null) {
            val avg = if (trip.durationS > 60) trip.distanceKm / (trip.durationS / 3600.0) else null
            TileArt.Card(
                TileArt.CardStyle.NUMBER, "Trip", fmt1(trip.distanceKm, 1), "km", TEXT,
                topRight = clock(trip.durationS),
                bottom = listOfNotNull(avg?.let { "Avg " + fmt1(it, 0) + " km/h" }, trip.maxSpeed?.let { "max " + fmt1(it, 0) }).joinToString(" · ").ifEmpty { null },
            )
        } else {
            TileArt.Card(TileArt.CardStyle.NUMBER, "Trip", "—", "", TileArt.ACCENT, bottom = t("Starts with the engine"))
        }
        return card to if (trip != null) t("Tap for details") else t("Engine off")
    }

    private fun check(c: AppContainer): Pair<TileArt.Card, String> {
        val health = c.drive.health.value
        val (value, color) = when {
            health == null -> "—" to TileArt.ACCENT
            !health.ok -> "Check" to TileArt.ALARM
            health.complete -> "OK" to TileArt.OK
            else -> "…" to TileArt.OK
        }
        val bottom = when {
            health == null -> t("Runs at engine start")
            !health.ok -> health.problems.firstOrNull()
            else -> listOfNotNull(
                health.restV?.let { "Rest " + fmt1(it, 1) + " V" },
                health.crankV?.let { "crank " + fmt1(it, 1) + " V" },
            ).joinToString(" · ").ifEmpty { t("No trouble codes") }
        }
        val card = TileArt.Card(TileArt.CardStyle.NUMBER, t("Car check"), value, "", color, bottom = bottom, warning = health != null && !health.ok)
        val state = when {
            health == null -> t("Not run yet")
            !health.ok -> t("Attention · tap")
            health.complete -> t("All good")
            else -> "Checking…"
        }
        return card to state
    }
}
