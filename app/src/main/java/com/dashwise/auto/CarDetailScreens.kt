package com.dashwise.auto

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.Header
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dashwise.AppContainer
import com.dashwise.R
import com.dashwise.drive.WarmUp
import com.dashwise.i18n.t
import com.dashwise.obd.Signals
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---- details of one value (tap on a tile or row) -------------------------------------------------

class DetailScreen(ctx: CarContext, private val c: AppContainer, private val id: String) : Screen(ctx) {

    internal data class Shown(val title: String, val now: String, val trip: String, val warm: String?, val color: Int, val supported: Boolean)

    private var shown: Shown? = null

    init {
        lifecycleScope.launch(carCoroutineErrors) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(StatusScreen.MIN_REFRESH_MS)
                    carGuard("details refresh", {}) { if (snapshot() != shown) invalidate() }
                }
            }
        }
    }

    internal fun snapshot(): Shown {
        val tile = CarTiles.build(c, listOf(id)).single()
        val b = bucket(tile.severity)
        val ex = c.live.extremes.value[id]
        val trip = if (ex == null) "—" else t("Lowest %1\$s · highest %2\$s", CarTiles.text(c, id, ex.min), CarTiles.text(c, id, ex.max))
        val w = c.drive.warmUp.value
        val isSource = (w.source == "oil" && id in setOf(Signals.OIL.id, Signals.OIL_PID_ID)) || (w.source == "coolant" && id == "coolant")
        val warm = if (isSource && (w.level == WarmUp.Level.COLD || w.level == WarmUp.Level.WARMING)) {
            t("Ready at %1\$s", if (w.source == "oil") "70 °C" else "75 °C")
        } else null
        val now = when {
            !tile.supported -> t("Not supported by this car")
            warm != null && tile.value != "—" -> tile.title + " · " + t("cold")
            else -> listOfNotNull(tile.title, statusWord(b)).joinToString(" · ")
        }
        return Shown(tile.label, now, trip, warm, b, tile.supported)
    }

    override fun onGetTemplate(): Template = carGuard("building the details screen", ::carErrorTemplate) {
        val s = snapshot()
        shown = s
        val pane = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(t("Now"))
                    .addText(s.now)
                    .setImage(icon(carContext, tileIcon(id), if (s.warm != null) CarColor.BLUE else bucketColor(s.color, s.supported)))
                    .build(),
            )
            .addRow(Row.Builder().setTitle(t("This trip")).addText(s.trip).build())
        s.warm?.let { pane.addRow(Row.Builder().setTitle(t("Warming up")).addText(it).build()) }
        PaneTemplate.Builder(pane.build())
            .setHeader(Header.Builder().setTitle(s.title).setStartHeaderAction(Action.BACK).build())
            .build()
    }
}

// ---- smart warning (engine hot, not charging, voltage too high) ----------------------------------

/**
 * A full-screen warning. Stays until the driver taps OK (no timer), and each problem shows only
 * once (see [CarAlerts]).
 */
class AlertScreen(ctx: CarContext, private val c: AppContainer, private val alert: CarAlerts.Alert) : Screen(ctx) {

    /** The value the warning is about, for "Show values". */
    internal val valueId: String = when (alert.kind) {
        CarAlerts.Kind.COOLANT_HOT -> "coolant"
        CarAlerts.Kind.OIL_HOT -> if (c.live.readings.value.containsKey(Signals.OIL.id)) Signals.OIL.id else Signals.OIL_PID_ID
        else -> if (c.live.readings.value.containsKey(Signals.ECU_VOLTAGE_ID)) Signals.ECU_VOLTAGE_ID else "battery"
    }

    override fun onGetTemplate(): Template = carGuard("building the warning screen", ::carErrorTemplate) {
        val v = CarTiles.text(c, valueId, alert.value)
        val (title, message) = when (alert.kind) {
            CarAlerts.Kind.COOLANT_HOT -> t("Coolant %1\$s", v) to
                t("Engine running hot. Drive gently. If it keeps rising, stop safely and switch off.")
            CarAlerts.Kind.OIL_HOT -> t("Oil %1\$s", v) to
                t("The oil is very hot. Drive gently for a few minutes so it can cool down.")
            CarAlerts.Kind.NOT_CHARGING -> t("Battery not charging") to
                t("%1\$s with the engine running: the alternator may not be charging. Get it checked.", v)
            CarAlerts.Kind.OVER_VOLTAGE -> t("Voltage too high") to
                t("%1\$s with the engine running. This can harm the battery. Get the charging checked.", v)
        }
        val tint = if (alert.kind == CarAlerts.Kind.NOT_CHARGING) CarColor.YELLOW else CarColor.RED
        val ok = Action.Builder()
            .setTitle(t("OK"))
            .setFlags(Action.FLAG_PRIMARY)
            .setOnClickListener(safeClick("warning OK") { screenManager.pop() })
            .build()
        val details = Action.Builder()
            .setTitle(t("Show values"))
            .setOnClickListener(safeClick("warning details") {
                screenManager.pop()
                screenManager.push(DetailScreen(carContext, c, valueId))
            })
            .build()
        MessageTemplate.Builder(message)
            .setHeader(Header.Builder().setTitle(title).setStartHeaderAction(Action.APP_ICON).build())
            .setIcon(icon(carContext, R.drawable.ic_auto_warning, tint))
            .addAction(ok)
            .addAction(details)
            .build()
    }
}
