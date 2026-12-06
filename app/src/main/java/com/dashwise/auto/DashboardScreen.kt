package com.dashwise.auto

import com.dashwise.i18n.t

import android.graphics.Rect
import android.graphics.RectF
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dashwise.AppContainer
import com.dashwise.DebugLog
import com.dashwise.R
import com.dashwise.ble.BleTransport
import com.dashwise.elm.ObdSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen dashboard: draws [DashRenderer] straight onto the car display's surface, five times a
 * second. Needs the navigation category + surface access, which Android Auto only grants to apps it
 * trusts (Play, or a sideloaded app marked by UnknownAuto). The small action strip switches the
 * design and opens trouble codes / trip.
 */
class DashboardScreen(ctx: CarContext, private val c: AppContainer) : Screen(ctx), SurfaceCallback {

    private val lock = Any()
    private var container: SurfaceContainer? = null
    private var visible: Rect? = null
    private var stable: Rect? = null
    private var cooldownDismissed = false
    private var frames = 0L
    private var failures = 0
    private var fellBack = false
    private var reRegistered = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                active = this@DashboardScreen
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(this@DashboardScreen)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                // When switching designs a new dashboard may already own the surface: only clear our own.
                if (active === this@DashboardScreen) {
                    active = null
                    carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                }
            }
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                synchronized(lock) { failures = 0; fellBack = false } // each time the dashboard is shown again
                withContext(Dispatchers.Default) {
                    while (true) {
                        render()
                        delay(200)
                    }
                }
            }
        }
        // Connect / Disconnect button follows the adapter state.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var wasIdle: Boolean? = null
                c.transport.state.collect { st ->
                    val idle = st is BleTransport.LinkState.Idle
                    if (idle != wasIdle) {
                        wasIdle = idle
                        invalidate()
                    }
                }
            }
        }
        // Turbo cool-down: push the countdown screen automatically (once per stop).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                c.drive.cooldown.collect { cd ->
                    if (!cd.active) cooldownDismissed = false
                    if (cd.active && !cd.done && !cooldownDismissed && screenManager.top === this@DashboardScreen) {
                        screenManager.push(CooldownScreen(carContext, c) { cooldownDismissed = true })
                    }
                }
            }
        }
    }

    private fun style(): DashRenderer.Style =
        runCatching { DashRenderer.Style.valueOf(c.layouts.dashStyle.value) }.getOrDefault(DashRenderer.Style.GRID)

    private fun overlay(): DashRenderer.Overlay? {
        val link = c.transport.state.value
        val session = c.session.state.value
        return when {
            link is BleTransport.LinkState.Ready && session is ObdSession.State.Ready -> null
            link is BleTransport.LinkState.Idle -> DashRenderer.Overlay(t("Not connected"), t("Tap the screen, then Connect"))
            link is BleTransport.LinkState.Ready && session is ObdSession.State.InitFailed -> DashRenderer.Overlay(t("Engine not answering"), t("Switch the ignition on – DashWise keeps trying"))
            else -> DashRenderer.Overlay("Connecting…", t("Looking for the OBD adapter"))
        }
    }

    private fun render() {
        synchronized(lock) {
            val sc = container ?: return
            val surface = sc.surface ?: return
            if (!surface.isValid) return
            // The whole surface: the action strip hides itself after a few seconds and only floats over
            // the top-right corner while you touch the screen, so no band is kept free for it.
            val area = RectF(0f, 0f, sc.width.toFloat(), sc.height.toFloat())
            val style = style()
            val cards = c.layouts.dashTiles.value.take(style.cards).map { AutoCards.build(c, it).first }
            // Software canvas on purpose: a hardware canvas on the car's surface can abort the whole
            // app in the render thread (seen after a reinstall while connected); this one only throws.
            val canvas = try {
                surface.lockCanvas(null)
            } catch (e: Exception) {
                onDrawFailed(e)
                return
            }
            if (failures > 0) DebugLog.log("AUTO", "drawing works again after $failures failed frames")
            failures = 0
            fellBack = false
            try {
                DashRenderer.draw(canvas, area, style, cards, overlay())
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
            if (frames++ == 0L) DebugLog.log("AUTO", "dashboard drawing on ${sc.width}×${sc.height} (dpi ${sc.dpi}), area $area, style $style")
        }
    }

    /**
     * The surface can't be drawn on. Seen when the app was restarted (e.g. updated) while Android Auto
     * stayed connected: the host hands over a surface the old app still holds. First ask for a fresh
     * one; if that doesn't help, show the classic card screen instead of a frozen picture.
     */
    private fun onDrawFailed(e: Exception) {
        failures++
        if (failures == 1) DebugLog.error("AUTO", "could not draw on the car display", e)
        if (failures == 15 && !reRegistered) {
            reRegistered = true
            DebugLog.log("AUTO", "asking Android Auto for a fresh drawing surface")
            lifecycleScope.launch {
                val am = carContext.getCarService(AppManager::class.java)
                am.setSurfaceCallback(null)
                am.setSurfaceCallback(this@DashboardScreen)
            }
        }
        if (failures == 45 && !fellBack) {
            fellBack = true
            DebugLog.log("AUTO", "drawing surface still unusable – showing the classic cards")
            lifecycleScope.launch {
                androidx.car.app.CarToast.makeText(carContext, t("Dashboard unavailable – reopen DashWise to retry"), androidx.car.app.CarToast.LENGTH_LONG).show()
                if (screenManager.top === this@DashboardScreen) screenManager.push(StatusScreen(carContext, c))
            }
        }
    }

    // ---- SurfaceCallback ----

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        DebugLog.log("AUTO", "surface available ${surfaceContainer.width}×${surfaceContainer.height}")
        synchronized(lock) { container = surfaceContainer; frames = 0 }
        render()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        synchronized(lock) { visible = visibleArea }
        render()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        synchronized(lock) { stable = stableArea }
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        DebugLog.log("AUTO", "surface destroyed")
        synchronized(lock) { container = null }
    }

    // ---- template: only the small action strip on top of our drawing ----

    override fun onGetTemplate(): Template {
        val idle = c.transport.state.value is BleTransport.LinkState.Idle
        // Android Auto allows one text button here; the others are icons.
        val strip = ActionStrip.Builder()
            .addAction(
                Action.Builder().setTitle(if (idle) "Connect" else "Disconnect").setOnClickListener {
                    toggleConnection(carContext, c)
                    invalidate()
                }.build(),
            )
            .addAction(
                Action.Builder().setIcon(icon(R.drawable.ic_auto_style)).setOnClickListener {
                    val next = DashRenderer.Style.entries[(style().ordinal + 1) % DashRenderer.Style.entries.size]
                    c.layouts.setDashStyle(next.name)
                    androidx.car.app.CarToast.makeText(carContext, next.title, androidx.car.app.CarToast.LENGTH_SHORT).show()
                    lifecycleScope.launch(Dispatchers.Default) { render() }
                }.build(),
            )
            .addAction(Action.Builder().setIcon(icon(R.drawable.ic_auto_check)).setOnClickListener { screenManager.push(CodesScreen(carContext, c)) }.build())
            .addAction(Action.Builder().setIcon(icon(R.drawable.ic_auto_trip)).setOnClickListener { screenManager.push(TripScreen(carContext, c)) }.build())
            .build()
        return NavigationTemplate.Builder().setActionStrip(strip).build()
    }

    private fun icon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).setTint(CarColor.DEFAULT).build()

    companion object {
        /** The dashboard that currently owns the car surface. */
        @Volatile
        private var active: DashboardScreen? = null
    }
}
