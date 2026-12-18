package com.dashwise.auto

import com.dashwise.AppContainer
import com.dashwise.Prefs
import com.dashwise.R
import com.dashwise.drive.WarmUp
import com.dashwise.i18n.t
import com.dashwise.obd.Signals
import java.util.Locale

/**
 * What the main car screen shows, item by item, as plain data (no Android Auto classes). The car
 * ([StatusScreen]) turns it into templates, the phone (Settings → Android Auto) draws a preview from
 * the same items, so both always agree.
 */
internal object CarScreenModel {

    enum class Tint { DEFAULT, GREEN, YELLOW, RED, BLUE, GREY }

    sealed interface Target {
        data class Details(val id: String) : Target
        data object Codes : Target
    }

    /**
     * One grid tile or list row. [text] is the second line; in the list a coloured [status] word
     * ("Normal" …) follows it, coloured like [statusTint].
     */
    data class Item(
        val key: String,
        val title: String,
        val text: String,
        val icon: Int,
        val tint: Tint,
        val target: Target,
        val status: String? = null,
        val statusTint: Tint = Tint.DEFAULT,
        /** List layout: 0 = Engine, 1 = Electrical & codes. */
        val section: Int = 0,
        /** Tiles: a live gauge picture instead of [icon] (null = use the icon). */
        val gauge: GaugeArt.Face? = null,
    )

    /** Values that go into the "Electrical & codes" section of the list layout. */
    private val ELECTRICAL = setOf("battery", Signals.ECU_VOLTAGE_ID)

    val sectionNames: List<String> get() = listOf(t("Engine"), t("Electrical & codes"))

    /** The connected main screen, built from the live values (dashes when there are none yet). */
    fun live(c: AppContainer): StatusScreen.Shown.Live {
        val ids = c.layouts.shownAutoTiles()
        val tiles = CarTiles.build(c, ids).map {
            StatusScreen.Shown.TileView(
                it.id, it.value, it.unit, it.label, bucket(it.severity), it.supported,
                fill = it.fraction?.let { f -> (f * 60).toInt() }, zero = it.zero,
            )
        }
        val w = c.drive.warmUp.value
        val warm = if ((w.level == WarmUp.Level.COLD || w.level == WarmUp.Level.WARMING) && w.temperature != null) {
            val sourceId = if (w.source == "oil") {
                listOf(Signals.OIL.id, Signals.OIL_PID_ID).firstOrNull { it in ids || c.live.readings.value.containsKey(it) } ?: Signals.OIL.id
            } else "coolant"
            StatusScreen.Shown.Warm(w.source, sourceId, String.format(Locale.ROOT, "%.0f °C", w.temperature), w.rpmLimit)
        } else null
        val h = c.drive.health.value
        val codes = when {
            h?.dtcs == null -> t("Tap to read")
            h.dtcs.isEmpty() -> t("None stored")
            else -> h.dtcs.joinToString(", ")
        }
        val list = c.layouts.autoLayout.value == Prefs.AUTO_LAYOUT_LIST
        return StatusScreen.Shown.Live(list, tiles, c.logger.state.value.recording, warm, codes, c.layouts.autoTileSize.value)
    }

    fun bucketTint(b: Int, supported: Boolean): Tint = when {
        !supported -> Tint.GREY
        b == 1 -> Tint.GREEN
        b == 2 -> Tint.YELLOW
        b == 3 -> Tint.RED
        else -> Tint.DEFAULT
    }

    /** Warm-up: is [tile] the temperature the warm-up follows? */
    private fun isWarmSource(tile: StatusScreen.Shown.TileView, w: StatusScreen.Shown.Warm?) =
        w != null && (tile.id == w.sourceId || (w.source == "oil" && tile.id in setOf(Signals.OIL.id, Signals.OIL_PID_ID)))

    /**
     * A: tiles. Title = the name, picture = a live gauge with the value (coloured by status), second
     * line = what the colour means ("Normal", "cold", "max 3000"). [max] = how many the car allows.
     */
    fun gridItems(s: StatusScreen.Shown.Live, max: Int = CarTiles.MAX_COUNT): List<Item> = s.tiles.take(max).map { tile ->
        val warmSource = isWarmSource(tile, s.warm)
        val limit = s.warm?.limit
        val hasValue = tile.value != "—" && tile.value != "n/a"
        val text = when {
            !tile.supported -> t("Not supported by this car")
            !hasValue -> t("Waiting")
            warmSource -> t("cold")
            tile.id == "rpm" && limit != null -> t("max %1\$s", limit.toString())
            else -> statusWord(tile.color)
        }.let { word ->
            // Small pictures: the unit is too small to read inside the gauge, so it goes in front of the word.
            if (s.tileSize == 0 && tile.supported && hasValue && tile.unit.isNotEmpty()) listOfNotNull(tile.unit, word).joinToString(" · ")
            else word ?: t("Live")
        }
        Item(
            key = tile.id,
            title = tile.label,
            text = text,
            icon = tileIcon(tile.id),
            tint = if (warmSource && tile.supported) Tint.BLUE else bucketTint(tile.color, tile.supported),
            target = Target.Details(tile.id),
            gauge = if (tile.supported) GaugeArt.Face(tile.value, if (hasValue && s.tileSize > 0) tile.unit else "", tile.fill?.let { it / 60f }, tile.zero) else null,
        )
    }

    /**
     * B: status list. Warm-up adds one row on top; the "Trouble codes" row comes last and is the
     * first to go when the car allows only [max] rows.
     */
    fun listItems(s: StatusScreen.Shown.Live, max: Int = 6): List<Item> {
        val out = mutableListOf<Item>()
        s.warm?.let { w ->
            val what = if (w.source == "oil") t("Oil %1\$s", w.temp) else t("Coolant %1\$s", w.temp)
            val text = if (w.limit != null) what + " · " + t("keep below %1\$s rpm", w.limit.toString()) else what
            out += Item("warm", t("Warming up"), text, R.drawable.ic_auto_warm, Tint.BLUE, Target.Details(w.sourceId))
        }
        val room = (max - out.size).coerceAtLeast(0)
        for (tile in s.tiles.take(room)) {
            val warmSource = isWarmSource(tile, s.warm)
            val (text, status) = when {
                !tile.supported -> t("Not supported by this car") to null
                warmSource && tile.value != "—" -> tile.valueText + " · " + t("cold") to null
                else -> tile.valueText to statusWord(tile.color)
            }
            out += Item(
                key = tile.id,
                title = tile.label,
                text = text,
                icon = tileIcon(tile.id),
                tint = if (warmSource && tile.supported) Tint.BLUE else bucketTint(tile.color, tile.supported),
                target = Target.Details(tile.id),
                status = status,
                statusTint = bucketTint(tile.color, true),
                section = if (tile.id in ELECTRICAL) 1 else 0,
            )
        }
        if (out.size < max) {
            out += Item("codes", t("Trouble codes"), s.codes, R.drawable.ic_auto_check, Tint.DEFAULT, Target.Codes, section = 1)
        }
        return out
    }
}
