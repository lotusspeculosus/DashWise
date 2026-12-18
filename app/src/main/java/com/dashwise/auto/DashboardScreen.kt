package com.dashwise.auto

import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dashwise.AppContainer
import com.dashwise.GaugeSettings
import com.dashwise.ble.BleTransport
import com.dashwise.elm.ObdSession
import com.dashwise.i18n.t
import com.dashwise.obd.Signal
import com.dashwise.obd.Signals
import com.dashwise.obd.Units
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * What the dashboard shows, built from the live values (no drawing, no Android Auto classes), so
 * it can be tested on its own. Also feeds the preview in Settings → Android Auto.
 */
internal object DashModel {
    /** Left gauge, big gauge, right gauge and four values ([com.dashwise.LayoutStore.dashSlots]). */
    const val SLOTS = 7
    const val LEFT = 0
    const val BIG = 1
    const val RIGHT = 2

    /** Until the user picks something: rpm, boost, speed and the first car-screen tiles besides those. */
    fun defaultSlots(tiles: List<String>): List<String> {
        val gauges = listOf("rpm", Signals.BOOST.id, "speed")
        return gauges + (tiles + CarTiles.DEFAULT).distinct().filter { it !in gauges && it != Signals.MAP.id }.take(SLOTS - gauges.size)
    }

    private fun settings(c: AppContainer, id: String) = c.layouts.items().firstOrNull { it.signalId == id }?.settings ?: GaugeSettings()

    /** [preview]: on the phone, without the "Not connected" text over it. [peakRaw] is the big gauge's highest value. */
    fun build(c: AppContainer, peakRaw: Double?, now: Long = System.currentTimeMillis(), preview: Boolean = false): DashRenderer.Model {
        val slots = c.layouts.dashSlots.value
        val tiles = CarTiles.build(c, slots, now)
        val signals = slots.map { id -> c.live.catalog.value.firstOrNull { it.id == id } }
        fun gauge(i: Int): DashRenderer.Gauge {
            val tile = tiles[i]
            val max = settings(c, tile.id).max ?: signals[i]?.gauge?.max
            return DashRenderer.Gauge(
                label = tile.label,
                text = if (tile.value == "n/a") "—" else tile.value,
                unit = tile.unit,
                fraction = tile.fraction,
                zero = tile.zero,
                bucket = bucket(tile.severity),
                // By the longest value it can show, so the digits don't jump in size while driving.
                long = max != null && CarTiles.format(c, tile.id, max).first.length >= 4,
            )
        }
        val big = signals[BIG]
        val bigSettings = settings(c, slots[BIG])
        val lo = bigSettings.min ?: big?.gauge?.min ?: 0.0
        val hi = bigSettings.max ?: big?.gauge?.max ?: 1.0
        val span = (hi - lo).takeIf { it > 0 } ?: 1.0
        val rpmRaw = c.live.readings.value["rpm"]?.takeIf { now - it.updatedAt <= 5_000 }?.value
        val rpmMax = settings(c, "rpm").max ?: Signals.RPM.gauge.max
        val session = c.session.state.value
        val link = c.transport.state.value
        return DashRenderer.Model(
            left = gauge(LEFT),
            big = gauge(BIG),
            right = gauge(RIGHT),
            ticks = if (big == null) emptyList() else ticks(big, lo, hi, bigSettings),
            peak = peakRaw?.let { ((it - lo) / span).coerceIn(0.0, 1.0).toFloat() },
            peakText = peakRaw?.let { t("peak %1\$s", CarTiles.format(c, slots[BIG], it).first) } ?: "",
            cells = tiles.drop(RIGHT + 1).map { DashRenderer.Cell(it.label, if (it.value == "n/a") "—" else it.value, it.unit, bucket(it.severity)) },
            shift = rpmRaw?.let { (it / rpmMax).coerceIn(0.0, 1.0).toFloat() },
            live = session is ObdSession.State.Ready,
            overlay = when {
                preview -> null
                link is BleTransport.LinkState.Ready && session is ObdSession.State.Ready -> null
                link is BleTransport.LinkState.Idle -> t("Not connected") to t("Tap the screen, then Connect")
                link is BleTransport.LinkState.Ready && session is ObdSession.State.InitFailed -> t("ECU not answering") to t("Switch the ignition on. The app keeps trying.")
                else -> t("Connecting…") to t("Looking for the OBD adapter.")
            },
        )
    }

    /**
     * Ticks of the big gauge, red past the warning limit. Boost: every 0.125 bar, long ones every 0.5,
     * labelled at whole bars. Other values: round steps in the unit shown, about four labels.
     */
    fun ticks(signal: Signal, lo: Double, hi: Double, settings: GaugeSettings): List<DashRenderer.Tick> {
        val span = hi - lo
        if (span <= 0) return emptyList()
        val imperial = settings.imperial && Units.convertible(signal.unit)
        fun hot(raw: Double) = (if (settings.hasLimits) settings.severity(raw) else signal.gauge.severity?.invoke(raw) ?: 0f) > 0f
        val out = mutableListOf<DashRenderer.Tick>()
        if (signal.id == Signals.BOOST.id) {
            var k = ceil(lo / 0.125).toInt()
            while (k * 0.125 <= hi + 1e-9) {
                val v = k * 0.125
                val label = if (k % 8 == 0) number(Units.toDisplay(v, signal.unit, imperial), 0, plus = true) else null
                out += DashRenderer.Tick(((v - lo) / span).toFloat(), major = k % 4 == 0, hot = hot(v), label = label)
                k++
            }
            return out
        }
        val a = Units.toDisplay(lo, signal.unit, imperial)
        val b = Units.toDisplay(hi, signal.unit, imperial)
        if (!(b > a)) return emptyList()
        val step = roundStep((b - a) / 5)
        val decimals = (0..3).firstOrNull { d -> (step * 10.0.pow(d)).let { abs(it - Math.rint(it)) < 1e-6 } } ?: 3
        val small = step / 4
        var k = ceil(a / small - 1e-9).toLong()
        while (k * small <= b + small * 1e-6) {
            val d = k * small
            val at = ((d - a) / (b - a)).coerceIn(0.0, 1.0)
            val label = if (k % 4 == 0L) number(d, decimals, plus = signal.id == "ltft" || signal.id == "stft") else null
            out += DashRenderer.Tick(at.toFloat(), major = k % 2 == 0L, hot = hot(lo + at * span), label = label)
            k++
        }
        return out
    }

    private fun number(d: Double, decimals: Int, plus: Boolean): String = when {
        abs(d) < 1e-9 -> "0"
        d < 0 -> String.format(Locale.ROOT, "−%.${decimals}f", -d)
        else -> String.format(Locale.ROOT, "${if (plus) "+" else ""}%.${decimals}f", d)
    }

    /** The first of 1, 2, 2.5, 5, 10 (× a power of ten) that is at least [x]. */
    internal fun roundStep(x: Double): Double {
        val p = 10.0.pow(floor(log10(x)))
        return listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it * p >= x * (1 - 1e-9) } * p
    }
}

/**
 * The dashboard over time: eases the gauges towards the live values and remembers the big gauge's
 * peak. One per place that shows it (the car screen, the preview on the phone). Not thread-safe.
 */
internal class DashFrames(private val c: AppContainer, private val preview: Boolean = false) {
    private var peakId: String? = null
    private var peak: Double? = null
    private val eased = HashMap<String, Float>()

    /** The next frame, and whether a gauge is still moving towards its value. */
    fun next(now: Long = System.currentTimeMillis()): Pair<DashRenderer.Model, Boolean> {
        val bigId = c.layouts.dashSlots.value[DashModel.BIG]
        if (bigId != peakId) {
            peakId = bigId
            peak = null
        }
        c.live.readings.value[bigId]?.let { r ->
            r.value?.takeIf { now - r.updatedAt <= 5_000 && it.isFinite() }?.let { peak = maxOf(peak ?: it, it) }
        }
        val m = DashModel.build(c, peak, now, preview)
        val (left, a) = ease("left", m.left.fraction)
        val (right, b) = ease("right", m.right.fraction)
        val (big, d) = ease("big", m.big.fraction)
        val (shift, e) = ease("shift", m.shift)
        return m.copy(
            left = m.left.copy(fraction = left),
            right = m.right.copy(fraction = right),
            big = m.big.copy(fraction = big),
            shift = shift,
        ) to (a || b || d || e)
    }

    private fun ease(key: String, target: Float?): Pair<Float?, Boolean> {
        if (target == null) {
            eased.remove(key)
            return null to false
        }
        val now = eased[key] ?: target
        val next = now + (target - now) * EASE
        val moving = abs(target - next) > 0.002f
        eased[key] = if (moving) next else target
        return eased[key] to moving
    }

    companion object {
        /** 30 frames a second while a gauge moves (more is not needed), a few when everything is still. */
        const val FRAME_MS = 33L
        const val IDLE_MS = 150L
        private const val EASE = 0.35f
    }
}

/**
 * Full-screen dashboard drawn straight onto the car display ([DashRenderer]). Android Auto only
 * lets navigation apps draw, so this is the only screen of a separate car service in the navigation
 * category ([DashboardCarAppService]); "Dashboard" on the tiles opens it and "Tiles" goes back. While
 * it is on screen Android Auto pauses Google Maps' route guidance. If drawing keeps failing (the car doesn't give a
 * usable surface) it goes back to the tiles.
 */
class DashboardScreen(ctx: CarContext, private val c: AppContainer, private val status: StatusScreen) : Screen(ctx), SurfaceCallback {

    private val lock = Any()
    private var container: SurfaceContainer? = null
    private var visible: Rect? = null
    private var stable: Rect? = null
    private var frames = 0L
    private var failures = 0
    private var gaveUp = false
    private var reRegistered = false
    private var cooldownDismissed by CooldownPopup::dismissed

    private val picture = DashFrames(c)

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                active = this@DashboardScreen
                carGuard("asking for the drawing surface", { giveUp("no surface access") }) {
                    carContext.getCarService(AppManager::class.java).setSurfaceCallback(this@DashboardScreen)
                }
                carLog("dashboard opened")
            }

            override fun onDestroy(owner: LifecycleOwner) {
                if (active === this@DashboardScreen) {
                    active = null
                    carGuard("releasing the drawing surface", {}) {
                        carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                    }
                }
                synchronized(lock) { releaseSurface() }
                carLog("dashboard closed after $frames frames")
            }
        })
        lifecycleScope.launch(carCoroutineErrors) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                // Opened (again): a fresh chance, also after it gave up earlier in this session.
                synchronized(lock) { failures = 0; gaveUp = false; reRegistered = false }
                withContext(Dispatchers.Default) {
                    var movingFrames = 0
                    var movingMs = 0L
                    try {
                        while (true) {
                            val start = SystemClock.elapsedRealtime()
                            val moving = render()
                            // Drawing time counts, so a moving gauge gets 30 frames a second and never more.
                            delay(((if (moving) DashFrames.FRAME_MS else DashFrames.IDLE_MS) - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(1))
                            if (moving) {
                                movingFrames++
                                movingMs += SystemClock.elapsedRealtime() - start
                            }
                        }
                    } finally {
                        if (movingMs > 0) carLog("dashboard drew ${movingFrames * 1000L / movingMs} frames a second while moving ($movingFrames frames)")
                    }
                }
            }
        }
        // Read the dashboard's values only while it is on screen, so the tiles keep their speed.
        lifecycleScope.launch(carCoroutineErrors) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    c.layouts.dashSlots.collect { c.live.setWanted("dash", it) }
                } finally {
                    c.live.setWanted("dash", emptyList())
                }
            }
        }
        // Warnings and the Connect button, like on the tiles.
        lifecycleScope.launch(carCoroutineErrors) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var wasIdle: Boolean? = null
                var wasLogging: Boolean? = null
                while (true) {
                    status.checkAlerts()?.let { status.showAlert(it) }
                    val idle = c.transport.state.value is BleTransport.LinkState.Idle
                    val logging = c.logger.state.value.recording
                    if (idle != wasIdle || logging != wasLogging) {
                        wasIdle = idle
                        wasLogging = logging
                        invalidate()
                    }
                    delay(250)
                }
            }
        }
        lifecycleScope.launch(carCoroutineErrors) {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                c.drive.cooldown.collect { cd ->
                    carGuard("cool-down pop-up", {}) {
                        if (!cd.active) cooldownDismissed = false
                        if (cd.active && !cd.done && !cooldownDismissed && screenManager.top === this@DashboardScreen) {
                            screenManager.push(CooldownScreen(carContext, c) { cooldownDismissed = true })
                        }
                    }
                }
            }
        }
    }

    /** Draws one frame. True while a gauge is still moving towards its value. */
    private fun render(): Boolean = synchronized(lock) {
        val sc = container ?: return false
        val surface = sc.surface ?: return false
        if (!surface.isValid || gaveUp) return false
        val (m, moving) = carGuard("building the dashboard", { return false }) { picture.next() }
        val s = stable ?: visible
        val area = if (s != null && !s.isEmpty) RectF(s) else RectF(0f, 0f, sc.width.toFloat(), sc.height.toFloat())
        // Software canvas on purpose: a hardware canvas on the car's surface can take the whole app
        // down in the render thread (seen after a reinstall while connected); this one only throws.
        val canvas = try {
            surface.lockCanvas(null)
        } catch (ex: Exception) {
            onDrawFailed(ex)
            return false
        }
        if (failures > 0) carLog("dashboard draws again after $failures failed frames")
        failures = 0
        try {
            DashRenderer.draw(canvas, sc.width, sc.height, area, m)
        } finally {
            surface.unlockCanvasAndPost(canvas)
        }
        if (frames++ == 0L) carLog("dashboard drawing on ${sc.width}×${sc.height} (dpi ${sc.dpi}), area $area")
        moving
    }

    /**
     * The surface can't be drawn on (seen when the app restarted while Android Auto stayed
     * connected). First ask for a fresh one; if that doesn't help either, go back to the tiles.
     */
    private fun onDrawFailed(e: Exception) {
        failures++
        if (failures == 1) carError("could not draw on the car display", e)
        if (failures == 15 && !reRegistered) {
            reRegistered = true
            carLog("asking Android Auto for a fresh drawing surface")
            lifecycleScope.launch(carCoroutineErrors) {
                val am = carContext.getCarService(AppManager::class.java)
                am.setSurfaceCallback(null)
                am.setSurfaceCallback(this@DashboardScreen)
            }
        }
        if (failures == 45) giveUp("surface still unusable")
    }

    private fun giveUp(why: String) {
        if (gaveUp) return
        gaveUp = true
        carLog("dashboard unavailable ($why) – back to the tiles")
        lifecycleScope.launch(carCoroutineErrors) {
            CarToast.makeText(carContext, t("Dashboard unavailable – showing the tiles"), CarToast.LENGTH_LONG).show()
            if (screenManager.top === this@DashboardScreen) switchMode(carContext, dashboard = false)
        }
    }

    // ---- SurfaceCallback ----

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        carLog("surface available ${surfaceContainer.width}×${surfaceContainer.height}")
        synchronized(lock) {
            if (container?.surface !== surfaceContainer.surface) releaseSurface()
            container = surfaceContainer
            frames = 0
        }
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        synchronized(lock) { visible = visibleArea }
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        synchronized(lock) { stable = stableArea }
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        carLog("surface destroyed")
        synchronized(lock) { releaseSurface() }
    }

    /**
     * Lets go of our connection to the car surface. Without this the connection outlives the
     * screen, and if the app is then restarted (an update while Android Auto stays connected)
     * the car keeps the surface tied to the old process: "already connected", nothing can draw
     * until Android Auto reconnects. Call with [lock] held, never while a frame is being drawn.
     */
    private fun releaseSurface() {
        val s = container?.surface
        container = null
        if (s != null) carGuard("releasing the car surface", {}) { s.release() }
    }

    // ---- template: only the action strip over the drawing ----

    override fun onGetTemplate(): Template = carGuard("building the dashboard template", ::carErrorTemplate) {
        val idle = c.transport.state.value is BleTransport.LinkState.Idle
        val logging = c.logger.state.value.recording
        val strip = ActionStrip.Builder()
            .addAction(
                Action.Builder().setTitle(t("Tiles")).setOnClickListener(safeClick("tiles button") {
                    switchMode(carContext, dashboard = false)
                }).build(),
            )
            .addAction(
                Action.Builder().setTitle(if (logging) t("Stop log") else t("Log")).setOnClickListener(safeClick("log button") {
                    toggleCarLog(carContext, c)
                    invalidate()
                }).build(),
            )
            .addAction(
                Action.Builder().setTitle(t("Codes")).setOnClickListener(safeClick("codes button") {
                    screenManager.push(CodesScreen(carContext, c))
                }).build(),
            )
            .apply {
                if (idle) {
                    addAction(
                        Action.Builder().setTitle(t("Connect")).setOnClickListener(safeClick("connect button") {
                            toggleConnection(carContext, c)
                            invalidate()
                        }).build(),
                    )
                }
            }
            .build()
        NavigationTemplate.Builder().setActionStrip(strip).build()
    }

    companion object {
        /** The dashboard that currently owns the car surface. */
        @Volatile
        private var active: DashboardScreen? = null
    }
}
