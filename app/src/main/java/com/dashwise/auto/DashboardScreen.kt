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
import com.dashwise.obd.Signals
import com.dashwise.obd.Units
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * What the dashboard shows, built from the live values (no drawing, no Android Auto classes), so
 * it can be tested on its own.
 */
internal object DashModel {
    private val GAUGES = setOf("rpm", "speed", "boost", "map")

    /** The four values along the bottom: the user's car-screen tiles without the three gauges. */
    fun cellIds(c: AppContainer): List<String> = c.layouts.autoTiles.value.filter { it !in GAUGES }.take(4)

    fun build(c: AppContainer, peakRaw: Double?, now: Long = System.currentTimeMillis()): DashRenderer.Model {
        val cells = cellIds(c)
        val tiles = CarTiles.build(c, listOf("rpm", "speed", "boost") + cells, now).associateBy { it.id }
        fun gauge(id: String, label: String) = tiles.getValue(id).let { tile ->
            DashRenderer.Gauge(
                label = label,
                text = if (tile.value == "n/a") "—" else tile.value,
                unit = tile.unit,
                fraction = tile.fraction,
                zero = tile.zero,
                bucket = bucket(tile.severity),
            )
        }
        val boostSettings = c.layouts.items().firstOrNull { it.signalId == Signals.BOOST.id }?.settings ?: GaugeSettings()
        val lo = boostSettings.min ?: Signals.BOOST.gauge.min
        val hi = boostSettings.max ?: Signals.BOOST.gauge.max
        val span = (hi - lo).takeIf { it > 0 } ?: 1.0
        val rpmRaw = c.live.readings.value["rpm"]?.takeIf { now - it.updatedAt <= 5_000 }?.value
        val rpmMax = c.layouts.items().firstOrNull { it.signalId == "rpm" }?.settings?.max ?: Signals.RPM.gauge.max
        val session = c.session.state.value
        val link = c.transport.state.value
        return DashRenderer.Model(
            rpm = gauge("rpm", t("Engine speed")),
            speed = gauge("speed", t("Speed")),
            boost = gauge("boost", t("Boost")),
            ticks = ticks(lo, hi, boostSettings, imperial = boostSettings.imperial),
            peak = peakRaw?.let { ((it - lo) / span).coerceIn(0.0, 1.0).toFloat() },
            peakText = peakRaw?.let { t("peak %1\$s", CarTiles.format(c, Signals.BOOST.id, it).first) } ?: "",
            cells = cells.map { id ->
                tiles.getValue(id).let { DashRenderer.Cell(it.label, if (it.value == "n/a") "—" else it.value, it.unit, bucket(it.severity)) }
            },
            shift = rpmRaw?.let { (it / rpmMax).coerceIn(0.0, 1.0).toFloat() },
            live = session is ObdSession.State.Ready,
            overlay = when {
                link is BleTransport.LinkState.Ready && session is ObdSession.State.Ready -> null
                link is BleTransport.LinkState.Idle -> t("Not connected") to t("Tap the screen, then Connect")
                link is BleTransport.LinkState.Ready && session is ObdSession.State.InitFailed -> t("ECU not answering") to t("Switch the ignition on. The app keeps trying.")
                else -> t("Connecting…") to t("Looking for the OBD adapter.")
            },
        )
    }

    /** Boost ticks every 0.125 bar, long ones every 0.5, labelled at whole bars, red past the warning limit. */
    fun ticks(lo: Double, hi: Double, settings: GaugeSettings, imperial: Boolean): List<DashRenderer.Tick> {
        val span = hi - lo
        if (span <= 0) return emptyList()
        val out = mutableListOf<DashRenderer.Tick>()
        var k = kotlin.math.ceil(lo / 0.125).toInt()
        while (k * 0.125 <= hi + 1e-9) {
            val v = k * 0.125
            val major = k % 4 == 0
            val hot = (if (settings.hasLimits) settings.severity(v) else Signals.BOOST.gauge.severity?.invoke(v) ?: 0f) > 0f
            val label = if (k % 8 == 0) {
                val d = Units.toDisplay(v, Signals.BOOST.unit, imperial && Units.convertible(Signals.BOOST.unit))
                when {
                    kotlin.math.abs(d) < 1e-9 -> "0"
                    d > 0 -> String.format(Locale.ROOT, "+%.0f", d)
                    else -> String.format(Locale.ROOT, "−%.0f", -d)
                }
            } else null
            out += DashRenderer.Tick(((v - lo) / span).toFloat(), major, hot, label)
            k++
        }
        return out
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

    /** Highest boost while the dashboard is open (raw bar). */
    private var peak: Double? = null

    /** Shown fractions, eased towards the live ones so the gauges move smoothly between readings. */
    private val eased = HashMap<String, Float>()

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
                            delay(((if (moving) FRAME_MS else IDLE_MS) - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(1))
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

    private fun ease(key: String, target: Float?): Pair<Float?, Boolean> {
        if (target == null) {
            eased.remove(key)
            return null to false
        }
        val now = eased[key] ?: target
        val next = now + (target - now) * EASE
        val moving = kotlin.math.abs(target - next) > 0.002f
        eased[key] = if (moving) next else target
        return eased[key] to moving
    }

    /** Draws one frame. True while a gauge is still moving towards its value. */
    private fun render(): Boolean = synchronized(lock) {
        val sc = container ?: return false
        val surface = sc.surface ?: return false
        if (!surface.isValid || gaveUp) return false
        val raw = c.live.readings.value[Signals.BOOST.id]
        val boostNow = raw?.value?.takeIf { System.currentTimeMillis() - raw.updatedAt <= 5_000 && it.isFinite() }
        if (boostNow != null) peak = maxOf(peak ?: boostNow, boostNow)
        var m = carGuard("building the dashboard", { return false }) { DashModel.build(c, peak) }
        val (rpmF, a) = ease("rpm", m.rpm.fraction)
        val (speedF, b) = ease("speed", m.speed.fraction)
        val (boostF, d) = ease("boost", m.boost.fraction)
        val (shiftF, e) = ease("shift", m.shift)
        m = m.copy(
            rpm = m.rpm.copy(fraction = rpmF),
            speed = m.speed.copy(fraction = speedF),
            boost = m.boost.copy(fraction = boostF),
            shift = shiftF,
        )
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
        a || b || d || e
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
        /** 30 frames a second while a gauge moves (more is not needed), a few when everything is still. */
        private const val FRAME_MS = 33L
        private const val IDLE_MS = 150L
        private const val EASE = 0.35f

        /** The dashboard that currently owns the car surface. */
        @Volatile
        private var active: DashboardScreen? = null
    }
}
