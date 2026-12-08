package com.dashwise.auto

import com.dashwise.i18n.t

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.OnClickListener
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.car.app.model.ListTemplate
import androidx.car.app.constraints.ConstraintManager
import android.text.SpannableString
import android.text.Spanned
import com.dashwise.Prefs
import com.dashwise.drive.WarmUp
import com.dashwise.obd.Signals
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dashwise.AppContainer
import com.dashwise.DebugLog
import com.dashwise.ObdApp
import com.dashwise.R
import com.dashwise.ble.BleTransport
import com.dashwise.drive.Cooldown
import com.dashwise.elm.ObdSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/*
 * Android Auto: a plain template app in the IOT category. No navigation category, no drawing
 * surface. The main car screen is either six tiles (grid) or a status list (Settings → Android Auto),
 * both with "Log" and "Codes" in the header, a warm-up hint while the engine is cold, smart warnings
 * (engine hot, not charging), a details screen per value, a turbo cool-down pop-up and a trouble-code
 * list (mode 03, read-only).
 *
 * Nothing in here may crash Android Auto: every template, click and coroutine is wrapped, and a
 * failure is logged with the tag "DashWiseCar" (adb logcat -s DashWiseCar) and shown as a message.
 */

internal const val CAR_TAG = "DashWiseCar"

internal fun carLog(message: String) {
    Log.i(CAR_TAG, message)
    DebugLog.log("AUTO", message)
}

internal fun carError(message: String, e: Throwable) {
    Log.e(CAR_TAG, message, e)
    DebugLog.error("AUTO", message, e)
}

/** Runs [block]; on any failure logs it and returns [fallback] instead of letting it reach the host. */
internal inline fun <T> carGuard(what: String, fallback: () -> T, block: () -> T): T =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        carError("$what failed", e)
        fallback()
    }

/** A click listener that can never throw into Android Auto. */
internal fun safeClick(what: String, block: () -> Unit) = OnClickListener { carGuard(what, {}) { block() } }

/** For lifecycleScope.launch: logs instead of crashing the process. */
internal val carCoroutineErrors = CoroutineExceptionHandler { _, e -> carError("car screen background task failed", e) }

/** What the car shows when building a screen failed. Simple enough that it cannot fail itself. */
internal fun carErrorTemplate(): Template =
    MessageTemplate.Builder(t("Something went wrong on the car screen. Open DashWise on the phone."))
        .setHeader(Header.Builder().setTitle(t("DashWise")).setStartHeaderAction(Action.APP_ICON).build())
        .build()

class DashWiseCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        // Debug builds: any host (needed for the Desktop Head Unit). Release: only known Android Auto hosts.
        val debuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (debuggable) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreateSession(): Session = DashWiseSession()
}

class DashWiseSession : Session() {
    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                AutoLauncher.sessionOpen = true
                carLog("car session created")
                carGuard("remember the car screen", {}) { (carContext.applicationContext as ObdApp).container.prefs.autoSeenAt = System.currentTimeMillis() }
            }
            override fun onStart(owner: LifecycleOwner) = carLog("car session visible")
            override fun onStop(owner: LifecycleOwner) = carLog("car session hidden")
            override fun onDestroy(owner: LifecycleOwner) {
                AutoLauncher.sessionOpen = false
                carLog("car session closed")
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen = carGuard("creating the car screen", { ErrorScreen(carContext) }) {
        val c = (carContext.applicationContext as ObdApp).container
        carLog("car screen opened (Car API ${runCatching { carContext.carAppApiLevel }.getOrDefault(-1)})")
        carGuard("auto-connect", {}) { autoConnect(c) }
        StatusScreen(carContext, c)
    }

    override fun onNewIntent(intent: Intent) = carLog("car session reopened")

    /** If the phone isn't connected to the adapter yet, connect to the last one used. */
    private fun autoConnect(c: AppContainer) {
        if (c.transport.state.value !is BleTransport.LinkState.Idle) return
        val address = c.prefs.lastAddress ?: return
        if (!hasBluetoothPermission(carContext)) return
        connectFromCar(c, address)
    }
}

/** Shown only if even the main screen could not be created. */
internal class ErrorScreen(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template = carErrorTemplate()
}

// ---- helpers ------------------------------------------------------------------------------------

private fun hasBluetoothPermission(ctx: CarContext): Boolean {
    val perm = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.ACCESS_FINE_LOCATION
    return ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
}

private fun connectFromCar(c: AppContainer, address: String) {
    try {
        c.connect(address, c.prefs.lastName) // also starts the foreground service
    } catch (e: Exception) {
        carError("foreground service not allowed from the car, connecting without it", e)
        c.transport.connect(address)
    }
}

/** Car-screen Connect / Disconnect: connects to the last adapter used on the phone, or disconnects. */
internal fun toggleConnection(ctx: CarContext, c: AppContainer) {
    if (c.transport.state.value !is BleTransport.LinkState.Idle) {
        carLog("disconnect pressed on the car screen")
        c.disconnect()
        return
    }
    val address = c.prefs.lastAddress
    if (address == null) {
        CarToast.makeText(ctx, t("Pick your adapter in DashWise on the phone first"), CarToast.LENGTH_LONG).show()
        return
    }
    if (!hasBluetoothPermission(ctx)) {
        CarToast.makeText(ctx, t("Allow Bluetooth in DashWise on the phone first"), CarToast.LENGTH_LONG).show()
        return
    }
    carLog("connect pressed on the car screen")
    connectFromCar(c, address)
}

internal val ACCENT = CarColor.createCustom(0xFF3CC8FF.toInt(), 0xFF3CC8FF.toInt())
internal val GREY = CarColor.createCustom(0xFF7A828C.toInt(), 0xFF7A828C.toInt())

internal fun icon(ctx: CarContext, res: Int, tint: CarColor) =
    CarIcon.Builder(IconCompat.createWithResource(ctx, res)).setTint(tint).build()

/** Severity → 0 none, 1 green, 2 yellow, 3 red. A bucket, so tiny changes don't count as "changed". */
internal fun bucket(s: Float?): Int = when {
    s == null -> 0
    s < 0.34f -> 1
    s < 0.67f -> 2
    else -> 3
}

internal fun bucketColor(b: Int, supported: Boolean): CarColor = when {
    !supported -> GREY
    b == 1 -> CarColor.GREEN
    b == 2 -> CarColor.YELLOW
    b == 3 -> CarColor.RED
    else -> CarColor.DEFAULT
}

/** The word next to a value in the list layout: colour plus a word, so it never relies on colour alone. */
internal fun statusWord(b: Int): String? = when (b) {
    1 -> t("Normal")
    2 -> t("Attention")
    3 -> t("Warning")
    else -> null
}

internal fun tileIcon(id: String): Int = when (id) {
    "ltft", "stft" -> R.drawable.ic_auto_trim
    "coolant", "iat" -> R.drawable.ic_auto_coolant
    "oil", Signals.OIL_PID_ID -> R.drawable.ic_auto_oil
    "boost", "map" -> R.drawable.ic_auto_boost
    "battery", Signals.ECU_VOLTAGE_ID -> R.drawable.ic_auto_battery
    "speed" -> R.drawable.ic_auto_trip
    else -> R.drawable.ic_auto_gauge
}

/** Values that go into the "Electrical & codes" section of the list layout. */
private val ELECTRICAL = setOf("battery", Signals.ECU_VOLTAGE_ID)

/** How many items the car allows in a list / grid (at least 6 on every Android Auto head unit). */
internal fun contentLimit(ctx: CarContext, type: Int): Int = carGuard("content limit", { 6 }) {
    if (ctx.carAppApiLevel < 2) 6 else ctx.getCarService(ConstraintManager::class.java).getContentLimit(type)
}

// ---- main screen: tiles (grid) or status list ----------------------------------------------------

class StatusScreen(ctx: CarContext, private val c: AppContainer) : Screen(ctx) {

    /** Everything the car screen shows, as plain data: equal snapshots = nothing to redraw. */
    internal sealed interface Shown {
        data class Offline(val title: String, val text: String, val idle: Boolean) : Shown
        data class TileView(val id: String, val value: String, val unit: String, val label: String, val color: Int, val supported: Boolean) {
            val valueText: String get() = if (unit.isEmpty() || value == "—" || value == "n/a") value else "$value $unit"
        }
        /** Warm-up mode (cold engine): [temp] is "48 °C" of [source] ("oil" / "coolant"). */
        data class Warm(val source: String, val sourceId: String, val temp: String, val limit: Int?)
        data class Live(
            val list: Boolean,
            val tiles: List<TileView>,
            val logging: Boolean,
            val warm: Warm?,
            /** Text of the "Trouble codes" row (list layout only). */
            val codes: String,
        ) : Shown
    }

    private var shown: Shown? = null
    private var lastRefresh = 0L
    private var cooldownDismissed = false
    private val alerts = CarAlerts()
    private var pendingAlert: CarAlerts.Alert? = null
    internal var refreshes = 0
        private set
    private var minuteStart = SystemClock.elapsedRealtime()
    private var minuteCount = 0

    init {
        lifecycleScope.launch(carCoroutineErrors) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(POLL_MS)
                    checkAlerts()?.let { showAlert(it) }
                    maybeRefresh()
                }
            }
        }
        // Turbo cool-down: push the countdown screen automatically (once per stop).
        lifecycleScope.launch(carCoroutineErrors) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                c.drive.cooldown.collect { cd ->
                    carGuard("cool-down pop-up", {}) {
                        if (!cd.active) cooldownDismissed = false
                        if (cd.active && !cd.done && !cooldownDismissed && screenManager.top === this@StatusScreen) {
                            carLog("turbo cool-down shown on the car screen")
                            screenManager.push(CooldownScreen(carContext, c) { cooldownDismissed = true })
                        }
                    }
                }
            }
        }
    }

    private fun fresh(id: String, maxAge: Long = 20_000L): Double? {
        val r = c.live.readings.value[id] ?: return null
        return r.value?.takeIf { System.currentTimeMillis() - r.updatedAt <= maxAge && it.isFinite() }
    }

    /**
     * Smart warnings (engine hot, not charging, voltage too high). Each fires once per problem; see
     * [CarAlerts]. Returns the warning to show now, or null.
     */
    internal fun checkAlerts(now: Long = SystemClock.elapsedRealtime()): CarAlerts.Alert? = carGuard("warning check", { null }) {
        if (!c.layouts.autoAlerts.value) return@carGuard null
        if (c.session.state.value !is ObdSession.State.Ready) return@carGuard null
        val ecuV = fresh(Signals.ECU_VOLTAGE_ID)
        val alert = alerts.check(
            now = now,
            rpm = fresh("rpm", 5_000),
            coolant = fresh("coolant"),
            oil = fresh(Signals.OIL.id) ?: fresh(Signals.OIL_PID_ID),
            volts = ecuV ?: fresh("battery"),
            voltsFromEcu = ecuV != null,
        )
        alert ?: pendingAlert?.takeIf { screenManager.top !is AlertScreen }?.also { pendingAlert = null }
    }

    private fun showAlert(a: CarAlerts.Alert) = carGuard("showing a warning", {}) {
        if (screenManager.top is AlertScreen) {
            pendingAlert = a // one at a time: the next one after OK
            return@carGuard
        }
        carLog("car screen warning: ${a.kind} (${a.value})")
        screenManager.push(AlertScreen(carContext, c, a))
    }

    /**
     * At most one template update every [MIN_REFRESH_MS], and only when something shown changed.
     * Android Auto limits how often an app may refresh its template.
     */
    internal fun maybeRefresh(now: Long = SystemClock.elapsedRealtime()): Boolean = carGuard("refresh check", { false }) {
        if (now - lastRefresh < MIN_REFRESH_MS) return@carGuard false
        val next = snapshot()
        if (next == shown) return@carGuard false
        if ((shown is Shown.Offline) != (next is Shown.Offline)) {
            carLog("car screen: " + if (next is Shown.Live) "live values" else "not connected")
        }
        lastRefresh = now
        refreshes++
        if (now - minuteStart >= 60_000) {
            carLog("car screen: ${refreshes - minuteCount} template updates in the last minute")
            minuteStart = now
            minuteCount = refreshes
        }
        invalidate()
        true
    }

    internal fun snapshot(): Shown {
        val link = c.transport.state.value
        val session = c.session.state.value
        if (link !is BleTransport.LinkState.Ready || session !is ObdSession.State.Ready) {
            return when {
                link is BleTransport.LinkState.Idle ->
                    Shown.Offline(t("Not connected"), t("Open DashWise on the phone once and connect to the adapter."), idle = true)
                link is BleTransport.LinkState.Ready && session is ObdSession.State.InitFailed ->
                    Shown.Offline(t("ECU not answering"), t("Switch the ignition on. The app keeps trying."), idle = false)
                else -> Shown.Offline(t("Connecting…"), t("Looking for the OBD adapter."), idle = false)
            }
        }
        val ids = c.layouts.autoTiles.value
        val tiles = CarTiles.build(c, ids).map { Shown.TileView(it.id, it.value, it.unit, it.label, bucket(it.severity), it.supported) }
        val w = c.drive.warmUp.value
        val warm = if ((w.level == WarmUp.Level.COLD || w.level == WarmUp.Level.WARMING) && w.temperature != null) {
            val sourceId = if (w.source == "oil") {
                listOf(Signals.OIL.id, Signals.OIL_PID_ID).firstOrNull { it in ids || fresh(it) != null } ?: Signals.OIL.id
            } else "coolant"
            Shown.Warm(w.source, sourceId, String.format(Locale.ROOT, "%.0f °C", w.temperature), w.rpmLimit)
        } else null
        val h = c.drive.health.value
        val codes = when {
            h?.dtcs == null -> t("Tap to read")
            h.dtcs.isEmpty() -> t("None stored")
            else -> h.dtcs.joinToString(", ")
        }
        val list = c.layouts.autoLayout.value == Prefs.AUTO_LAYOUT_LIST
        return Shown.Live(list, tiles, c.logger.state.value.recording, warm, codes)
    }

    override fun onGetTemplate(): Template = carGuard("building the car screen", ::carErrorTemplate) {
        val s = snapshot()
        shown = s
        lastRefresh = SystemClock.elapsedRealtime()
        when (s) {
            is Shown.Offline -> offline(s)
            is Shown.Live -> if (s.list) list(s) else grid(s)
        }
    }

    private fun offline(s: Shown.Offline): Template =
        MessageTemplate.Builder(s.text)
            .setHeader(Header.Builder().setTitle(s.title).setStartHeaderAction(Action.APP_ICON).build())
            .setIcon(icon(carContext, R.drawable.ic_auto_link, if (s.idle) GREY else ACCENT))
            .addAction(
                Action.Builder()
                    .setTitle(if (s.idle) t("Connect") else t("Disconnect"))
                    .setOnClickListener(safeClick("connect button") {
                        toggleConnection(carContext, c)
                        invalidate()
                    })
                    .build(),
            )
            .build()

    /** The header both layouts share: app icon, "DashWise", Log and Codes. Never changes with warm-up. */
    private fun header(s: Shown.Live): Header {
        val log = Action.Builder()
            .setTitle(if (s.logging) t("Stop log") else t("Log"))
            .setOnClickListener(safeClick("log button") { toggleLog() })
            .build()
        val codes = Action.Builder()
            .setTitle(t("Codes"))
            .setOnClickListener(safeClick("codes button") { openCodes() })
            .build()
        // "Log" and "Codes" as labelled buttons in the header's action area (top right).
        return Header.Builder()
            .setTitle(t("DashWise"))
            .setStartHeaderAction(Action.APP_ICON)
            .addEndHeaderAction(log)
            .addEndHeaderAction(codes)
            .build()
    }

    private fun openCodes() {
        carLog("codes opened on the car screen")
        screenManager.push(CodesScreen(carContext, c))
    }

    private fun openDetails(id: String) {
        carLog("details opened on the car screen: $id")
        screenManager.push(DetailScreen(carContext, c, id))
    }

    /** Warm-up: is [tile] the temperature the warm-up follows? */
    private fun isWarmSource(tile: Shown.TileView, w: Shown.Warm?) =
        w != null && (tile.id == w.sourceId || (w.source == "oil" && tile.id in setOf(Signals.OIL.id, Signals.OIL_PID_ID)))

    private fun rpmLimitText(limit: Int) = t("max %1\$s", limit.toString()) // no separator, like the rpm value

    /** A: tiles. Title = the name, second line = the value, icon coloured by status. Tap = details. */
    private fun grid(s: Shown.Live): Template {
        val items = ItemList.Builder()
        val max = contentLimit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        for (tile in s.tiles.take(max)) {
            val warmSource = isWarmSource(tile, s.warm)
            val text = when {
                !tile.supported -> t("Not supported by this car")
                warmSource -> tile.valueText + " · " + t("cold") // short: a tile's second line fits ~14 characters
                tile.id == "rpm" && s.warm?.limit != null -> tile.valueText + " · " + rpmLimitText(s.warm.limit)
                else -> tile.valueText
            }
            val tint = if (warmSource && tile.supported) CarColor.BLUE else bucketColor(tile.color, tile.supported)
            items.addItem(
                GridItem.Builder()
                    .setTitle(tile.label)
                    .setText(text)
                    .setImage(icon(carContext, tileIcon(tile.id), tint), GridItem.IMAGE_TYPE_LARGE)
                    .setOnClickListener(safeClick("tile ${tile.id}") { openDetails(tile.id) })
                    .build(),
            )
        }
        return GridTemplate.Builder()
            .setHeader(header(s))
            .setSingleList(items.build())
            .apply {
                // Bigger tiles where the car supports it (Car API 7+); older head units use their default size.
                val api = runCatching { carContext.carAppApiLevel }.getOrDefault(1) // unknown before the host handshake
                if (api >= 7 && LARGE_TILES) largeItems(this)
            }
            .build()
    }

    /** "87 km/h · Normal" with the status word coloured. */
    private fun valueWithStatus(tile: Shown.TileView, warmSource: Boolean): CharSequence {
        if (!tile.supported) return t("Not supported by this car")
        if (warmSource && tile.value != "—") return tile.valueText + " · " + t("cold")
        val word = statusWord(tile.color) ?: return tile.valueText
        val text = SpannableString(tile.valueText + " · " + word)
        text.setSpan(ForegroundCarColorSpan.create(bucketColor(tile.color, true)), text.length - word.length, text.length, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        return text
    }

    /** B: status list in two fixed sections. Warm-up adds one row on top; section names never change. */
    private fun list(s: Shown.Live): Template {
        val max = contentLimit(carContext, ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val engine = mutableListOf<Row>()
        val electrical = mutableListOf<Row>()
        var budget = max
        s.warm?.let { w ->
            val what = if (w.source == "oil") t("Oil %1\$s", w.temp) else t("Coolant %1\$s", w.temp)
            val text = if (w.limit != null) what + " · " + t("keep below %1\$s rpm", w.limit.toString()) else what
            engine += Row.Builder()
                .setTitle(t("Warming up"))
                .addText(text)
                .setImage(icon(carContext, R.drawable.ic_auto_warm, CarColor.BLUE))
                .setOnClickListener(safeClick("warm-up row") { openDetails(w.sourceId) })
                .build()
            budget--
        }
        // Rows for the values, then the codes row if there is room left.
        val shownTiles = s.tiles.take(minOf(s.tiles.size, budget))
        val codesFits = budget - shownTiles.size >= 1
        for (tile in shownTiles) {
            val row = Row.Builder()
                .setTitle(tile.label)
                .addText(valueWithStatus(tile, isWarmSource(tile, s.warm)))
                .setImage(icon(carContext, tileIcon(tile.id), if (isWarmSource(tile, s.warm) && tile.supported) CarColor.BLUE else bucketColor(tile.color, tile.supported)))
                .setOnClickListener(safeClick("row ${tile.id}") { openDetails(tile.id) })
                .build()
            if (tile.id in ELECTRICAL) electrical += row else engine += row
        }
        if (codesFits) {
            electrical += Row.Builder()
                .setTitle(t("Trouble codes"))
                .addText(s.codes)
                .setImage(icon(carContext, R.drawable.ic_auto_check, CarColor.DEFAULT))
                .setOnClickListener(safeClick("codes row") { openCodes() })
                .build()
        }
        val b = ListTemplate.Builder().setHeader(header(s))
        fun section(rows: List<Row>, name: String) {
            if (rows.isEmpty()) return
            val il = ItemList.Builder()
            rows.forEach { il.addItem(it) }
            b.addSectionedList(SectionedItemList.create(il.build(), name))
        }
        section(engine, t("Engine"))
        section(electrical, t("Electrical & codes"))
        return b.build()
    }

    /** Car API 7+ only (checked by the caller); the library marks the size setting experimental. Medium:
     *  bigger tiles than the default, and all six still fit on an 800 × 480 screen. */
    @androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
    private fun largeItems(b: GridTemplate.Builder) {
        b.setItemSize(GridTemplate.ITEM_SIZE_MEDIUM)
    }

    private fun toggleLog() {
        if (c.logger.state.value.recording) {
            c.logger.stop()
            carLog("logging stopped from the car screen")
            CarToast.makeText(carContext, t("Log saved"), CarToast.LENGTH_SHORT).show()
        } else {
            val ids = c.prefs.logSignals
            val available = c.live.available.value
            val signals = available.filter { it.id in ids }.ifEmpty { available.take(8) }
            c.logger.start(signals)
            carLog("logging started from the car screen (${signals.size} values)")
            CarToast.makeText(carContext, t("Logging started"), CarToast.LENGTH_SHORT).show()
        }
        invalidate()
    }

    companion object {
        /** Minimum time between two template updates. */
        const val MIN_REFRESH_MS = 1_500L
        private const val POLL_MS = 500L
        /** Medium tiles: on 800 × 480 the second row then needs scrolling (name + value lines), so off. */
        private const val LARGE_TILES = false
    }
}

// ---- turbo cool-down ----------------------------------------------------------------------------

class CooldownScreen(ctx: CarContext, private val c: AppContainer, private val onDismiss: () -> Unit) : Screen(ctx) {
    private var shownS = -1L

    init {
        lifecycleScope.launch(carCoroutineErrors) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val cd = c.drive.cooldown.value
                    if (!cd.active && screenManager.top === this@CooldownScreen) {
                        screenManager.pop()
                        break
                    }
                    // A countdown in whole seconds: refresh when the shown text changes, at most every 1.5 s.
                    val s = if (cd.done) -2L else cd.remainingS.toLong()
                    if (s != shownS) invalidate()
                    delay(StatusScreen.MIN_REFRESH_MS)
                }
            }
        }
    }

    override fun onGetTemplate(): Template = carGuard("building the cool-down screen", ::carErrorTemplate) {
        val cd: Cooldown = c.drive.cooldown.value
        shownS = if (cd.done) -2L else cd.remainingS.toLong()
        val ok = Action.Builder().setTitle(t("OK")).setOnClickListener(safeClick("cool-down OK") {
            onDismiss()
            screenManager.pop()
        }).build()
        if (cd.done) {
            MessageTemplate.Builder(t("The turbo has cooled down."))
                .setIcon(icon(carContext, R.drawable.ic_auto_check, CarColor.GREEN))
                .setHeader(Header.Builder().setTitle(t("OK to switch off")).setStartHeaderAction(Action.BACK).build())
                .addAction(ok)
                .build()
        } else {
            MessageTemplate.Builder(
                String.format(Locale.ROOT, "%d:%02d", cd.remainingS / 60, cd.remainingS % 60) +
                    t("\nLet the engine idle before switching off."),
            )
                .setIcon(icon(carContext, R.drawable.ic_auto_timer, CarColor.YELLOW))
                .setHeader(Header.Builder().setTitle(t("Turbo cool-down")).setStartHeaderAction(Action.BACK).build())
                .addAction(ok)
                .build()
        }
    }
}

// ---- trouble codes (mode 03, read-only) ---------------------------------------------------------

class CodesScreen(ctx: CarContext, private val c: AppContainer) : Screen(ctx) {
    private var text: String? = null

    init {
        lifecycleScope.launch(carCoroutineErrors) {
            text = when {
                c.session.state.value !is ObdSession.State.Ready -> t("Not connected to the car.")
                else -> try {
                    val codes = c.session.readDtcs().values.flatten().distinct()
                    if (codes.isEmpty()) t("No stored trouble codes.") else codes.joinToString(", ")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    carError("reading trouble codes for the car screen", e)
                    t("Could not read codes: %1\$s", e.message ?: e.javaClass.simpleName)
                }
            }
            carLog("car screen codes: $text")
            invalidate()
        }
    }

    override fun onGetTemplate(): Template = carGuard("building the codes screen", ::carErrorTemplate) {
        val txt = text
        val pane = Pane.Builder()
        if (txt == null) {
            pane.setLoading(true)
        } else {
            pane.addRow(Row.Builder().setTitle(t("Stored trouble codes")).addText(txt).build())
            pane.addRow(Row.Builder().setTitle(t("Clearing codes")).addText(t("Not possible: the app only reads (safety whitelist).")).build())
        }
        PaneTemplate.Builder(pane.build())
            .setHeader(Header.Builder().setTitle(t("Trouble codes")).setStartHeaderAction(Action.BACK).build())
            .build()
    }
}
