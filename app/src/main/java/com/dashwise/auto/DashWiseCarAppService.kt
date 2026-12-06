package com.dashwise.auto

import com.dashwise.i18n.t

import android.Manifest
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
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
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dashwise.AppContainer
import com.dashwise.DebugLog
import com.dashwise.ObdApp
import com.dashwise.R
import com.dashwise.ble.BleTransport
import com.dashwise.drive.Cooldown
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.GaugeSettings
import com.dashwise.Prefs
import com.dashwise.obd.Units
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Android Auto entry point. Shows a templated status screen (6 tiles) on the car display, pops up
 * the turbo cool-down countdown, and offers stored trouble codes (mode 03, read-only) and trip info.
 * Everything comes from the same [AppContainer] as the phone UI – nothing new is sent to the car.
 */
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
        lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onCreate(owner: androidx.lifecycle.LifecycleOwner) { AutoLauncher.sessionOpen = true }
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) { AutoLauncher.sessionOpen = false }
        })
    }

    /** The bottom screen: full-screen dashboard or classic grid. */
    private var main: Screen? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val c = (carContext.applicationContext as ObdApp).container
        autoConnect(c)
        // Full-screen dashboard (drawn by us) or the classic template grid …
        val first = mainScreen(c, c.layouts.fullscreen.value)
        main = first
        // … and switch right away when the setting changes on the phone (the session lives as long as
        // Android Auto stays connected, so waiting for the next session would mean a reconnect).
        lifecycleScope.launch {
            c.layouts.fullscreen.collect { full -> switchMain(c, full) }
        }
        return first
    }

    private fun mainScreen(c: AppContainer, full: Boolean): Screen =
        if (full) DashboardScreen(carContext, c) else StatusScreen(carContext, c)

    private fun switchMain(c: AppContainer, full: Boolean) {
        val old = main ?: return
        if ((old is DashboardScreen) == full) return
        val sm = carContext.getCarService(androidx.car.app.ScreenManager::class.java)
        val next = mainScreen(c, full)
        sm.popToRoot()   // close Codes / Trip / cool-down on top
        sm.push(next)
        sm.remove(old)
        main = next
        DebugLog.log("AUTO", "car screen switched to " + if (full) "full-screen dashboard" else "classic grid")
    }

    /** If the phone isn't connected to the adapter yet, connect to the last one used. */
    private fun autoConnect(c: AppContainer) {
        if (c.transport.state.value !is BleTransport.LinkState.Idle) return
        val address = c.prefs.lastAddress ?: return
        val perm = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.ACCESS_FINE_LOCATION
        if (ContextCompat.checkSelfPermission(carContext, perm) != PackageManager.PERMISSION_GRANTED) return
        try {
            c.connect(address, c.prefs.lastName) // also starts the foreground service
        } catch (e: Exception) {
            DebugLog.error("AUTO", "foreground service not allowed from the car, connecting without it", e)
            c.transport.connect(address)
        }
    }
}

// ---- helpers ------------------------------------------------------------------------------------

/** Car-screen Connect / Disconnect: connects to the last adapter used on the phone, or disconnects. */
internal fun toggleConnection(ctx: CarContext, c: AppContainer) {
    if (c.transport.state.value !is BleTransport.LinkState.Idle) {
        c.disconnect()
        return
    }
    val address = c.prefs.lastAddress
    if (address == null) {
        androidx.car.app.CarToast.makeText(ctx, t("Pick your adapter in DashWise on the phone first"), androidx.car.app.CarToast.LENGTH_LONG).show()
        return
    }
    val perm = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.ACCESS_FINE_LOCATION
    if (ContextCompat.checkSelfPermission(ctx, perm) != PackageManager.PERMISSION_GRANTED) {
        androidx.car.app.CarToast.makeText(ctx, t("Allow Bluetooth in DashWise on the phone first"), androidx.car.app.CarToast.LENGTH_LONG).show()
        return
    }
    try {
        c.connect(address, c.prefs.lastName)
    } catch (e: Exception) {
        DebugLog.error("AUTO", "foreground service not allowed from the car, connecting without it", e)
        c.transport.connect(address)
    }
}

private val ACCENT = CarColor.createCustom(0xFF3CC8FF.toInt(), 0xFF3CC8FF.toInt())

private fun icon(ctx: CarContext, res: Int, tint: CarColor) =
    CarIcon.Builder(IconCompat.createWithResource(ctx, res)).setTint(tint).build()

/** Severity 0…1 → green / yellow / red (Android Auto's own palette, readable in day and night). */
private fun severityColor(s: Float?): CarColor = when {
    s == null -> ACCENT
    s < 0.34f -> CarColor.GREEN
    s < 0.67f -> CarColor.YELLOW
    else -> CarColor.RED
}

private fun AppContainer.fresh(id: String, maxAgeMs: Long = 15_000): Double? {
    val r = live.readings.value[id] ?: return null
    return if (System.currentTimeMillis() - r.updatedAt <= maxAgeMs) r.value else null
}

private fun fmt(v: Double?, pattern: String) = v?.let { String.format(Locale.ROOT, pattern, it) } ?: "—"

private fun clock(seconds: Long): String =
    if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)

// ---- status screen ------------------------------------------------------------------------------

class StatusScreen(ctx: CarContext, private val c: AppContainer) : Screen(ctx) {

    private var cooldownDismissed = false

    init {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    invalidate() // refresh the tiles (the host rate-limits this)
                    delay(2_000)
                }
            }
        }
        // Turbo cool-down: push the countdown screen automatically (once per stop).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                c.drive.cooldown.collect { cd ->
                    if (!cd.active) cooldownDismissed = false
                    if (cd.active && !cd.done && !cooldownDismissed && screenManager.top === this@StatusScreen) {
                        screenManager.push(CooldownScreen(carContext, c) { cooldownDismissed = true })
                    }
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val link = c.transport.state.value
        val session = c.session.state.value
        if (link !is BleTransport.LinkState.Ready || session !is ObdSession.State.Ready) {
            val (title, text) = when {
                link is BleTransport.LinkState.Idle -> t("Not connected") to t("Open DashWise on the phone once and connect to the adapter.")
                link is BleTransport.LinkState.Ready && session is ObdSession.State.InitFailed -> t("ECU not answering") to t("Switch the ignition on. The app keeps trying.")
                else -> "Connecting…" to t("Looking for the OBD adapter.")
            }
            return MessageTemplate.Builder(text)
                .setHeader(Header.Builder().setTitle(t("DashWise · %1\$s", title)).setStartHeaderAction(Action.APP_ICON).build())
                .setIcon(icon(carContext, R.drawable.ic_auto_link, ACCENT))
                .addAction(
                    Action.Builder().setTitle(if (link is BleTransport.LinkState.Idle) "Connect" else "Disconnect").setOnClickListener {
                        toggleConnection(carContext, c)
                        invalidate()
                    }.build(),
                )
                .build()
        }

        val items = ItemList.Builder()
        for (id in c.layouts.autoTiles.value) {
            items.addItem(
                when (id) {
                    Prefs.TILE_TRIP -> tripTile()
                    Prefs.TILE_CHECK -> checkTile()
                    else -> valueTile(id)
                },
            )
        }

        return GridTemplate.Builder()
            .setHeader(
                Header.Builder()
                    .setTitle(t("DashWise"))
                    .setStartHeaderAction(Action.APP_ICON)
                    .addEndHeaderAction(Action.Builder().setTitle(t("Codes")).setOnClickListener { screenManager.push(CodesScreen(carContext, c)) }.build())
                    .addEndHeaderAction(Action.Builder().setTitle(t("Trip")).setOnClickListener { screenManager.push(TripScreen(carContext, c)) }.build())
                    .build(),
            )
            .setSingleList(items.build())
            .apply {
                // Bigger tiles where the car supports it (Car API 7+); older head units use their default size.
                val api = runCatching { carContext.carAppApiLevel }.getOrDefault(1) // unknown before the host handshake
                if (api >= 7) largeItems(this)
            }
            .build()
    }

    /** Car API 7+ only (checked by the caller); the library marks the size setting experimental. */
    @androidx.annotation.OptIn(androidx.car.app.annotations.ExperimentalCarApi::class)
    private fun largeItems(b: GridTemplate.Builder) {
        b.setItemSize(GridTemplate.ITEM_SIZE_LARGE)
    }

    private fun valueTile(id: String): GridItem {
        val (card, state) = AutoCards.build(c, id)
        return artTile(TileArt.card(card), state, null)
    }

    private fun tripTile(): GridItem {
        val (card, state) = AutoCards.build(c, Prefs.TILE_TRIP)
        return artTile(TileArt.card(card), state, null) { screenManager.push(TripScreen(carContext, c)) }
    }

    private fun checkTile(): GridItem {
        val (card, state) = AutoCards.build(c, Prefs.TILE_CHECK)
        return artTile(TileArt.card(card), state, null) { screenManager.push(TripScreen(carContext, c)) }
    }

    /** A tile whose image is our own drawing (large image type, no tint so the colours stay). */
    private fun artTile(art: android.graphics.Bitmap, title: String, text: String?, onClick: (() -> Unit)? = null): GridItem {
        val b = GridItem.Builder()
            .setTitle(title)
            .setImage(CarIcon.Builder(IconCompat.createWithBitmap(art)).build(), GridItem.IMAGE_TYPE_LARGE)
        if (text != null) b.setText(text)
        if (onClick != null) b.setOnClickListener(onClick)
        return b.build()
    }

    private fun tile(value: String, label: String, res: Int, tint: CarColor, onClick: (() -> Unit)? = null): GridItem {
        val b = GridItem.Builder()
            .setTitle(value)
            .setText(label)
            .setImage(icon(carContext, res, tint), GridItem.IMAGE_TYPE_ICON)
        if (onClick != null) b.setOnClickListener(onClick)
        return b.build()
    }
}

// ---- turbo cool-down ----------------------------------------------------------------------------

class CooldownScreen(ctx: CarContext, private val c: AppContainer, private val onDismiss: () -> Unit) : Screen(ctx) {
    init {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val cd = c.drive.cooldown.value
                    if (!cd.active && screenManager.top === this@CooldownScreen) {
                        screenManager.pop()
                        break
                    }
                    invalidate()
                    delay(1_000)
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val cd: Cooldown = c.drive.cooldown.value
        val ok = Action.Builder().setTitle("OK").setOnClickListener {
            onDismiss()
            screenManager.pop()
        }.build()
        return if (cd.done) {
            MessageTemplate.Builder(t("The turbo has cooled down."))
                .setIcon(icon(carContext, R.drawable.ic_auto_check, CarColor.GREEN))
                .setHeader(Header.Builder().setTitle(t("OK to switch off")).setStartHeaderAction(Action.BACK).build())
                .addAction(ok)
                .build()
        } else {
            MessageTemplate.Builder(
                String.format(Locale.ROOT, "%d:%02d", cd.remainingS / 60, cd.remainingS % 60) +
                    t("\nYou drove hard just now. Let the engine idle before switching off."),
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
        lifecycleScope.launch {
            text = try {
                val result = c.session.readDtcs()
                val codes = result.values.flatten().distinct()
                if (codes.isEmpty()) t("No stored trouble codes.") else codes.joinToString(", ")
            } catch (e: ObdException) {
                t("Could not read codes: %1\$s", e.message)
            }
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val t = text
        val pane = Pane.Builder()
        if (t == null) {
            pane.setLoading(true)
        } else {
            pane.addRow(Row.Builder().setTitle(t("Stored trouble codes")).addText(t).build())
            pane.addRow(Row.Builder().setTitle(t("Clearing codes")).addText(t("Not possible: the app only reads (safety whitelist).")).build())
        }
        return PaneTemplate.Builder(pane.build())
            .setHeader(Header.Builder().setTitle(t("Trouble codes")).setStartHeaderAction(Action.BACK).build())
            .build()
    }
}

// ---- trip + car check ---------------------------------------------------------------------------

class TripScreen(ctx: CarContext, private val c: AppContainer) : Screen(ctx) {
    init {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(5_000)
                    invalidate()
                }
            }
        }
    }

    override fun onGetTemplate(): Template {
        val trip = c.drive.trip.value
        val last = c.activeTrips.value.firstOrNull()
        val h = c.drive.health.value
        val pane = Pane.Builder()
        if (trip != null) {
            pane.addRow(
                Row.Builder().setTitle(t("This trip"))
                    .addText(String.format(Locale.ROOT, t("%.1f km · "), trip.distanceKm) + clock(trip.durationS) +
                        (trip.maxSpeed?.let { String.format(Locale.ROOT, t(" · max %.0f km/h"), it) } ?: ""))
                    .build(),
            )
        } else if (last != null) {
            pane.addRow(
                Row.Builder().setTitle(t("Last trip"))
                    .addText(String.format(Locale.ROOT, t("%.1f km · "), last.distanceKm) + clock(last.durationS) +
                        (last.maxCoolant?.let { String.format(Locale.ROOT, t(" · max %.0f °C"), it) } ?: ""))
                    .build(),
            )
        }
        if (h != null) {
            pane.addRow(
                Row.Builder().setTitle(if (h.ok) t("Car check: OK") else t("Car check: attention"))
                    .addText(
                        if (h.ok) {
                            listOfNotNull(
                                h.restV?.let { String.format(Locale.ROOT, t("Rest %.1f V"), it) },
                                h.crankV?.let { String.format(Locale.ROOT, t("Cranking %.1f V"), it) },
                                h.runV?.let { String.format(Locale.ROOT, t("Charging %.1f V"), it) },
                            ).joinToString(" · ").ifEmpty { t("Measured at engine start.") }
                        } else {
                            h.problems.joinToString(" · ")
                        },
                    )
                    .build(),
            )
        }
        if (trip == null && last == null && h == null) {
            pane.addRow(Row.Builder().setTitle(t("No trip yet")).addText(t("Start the engine with the adapter connected.")).build())
        }
        return PaneTemplate.Builder(pane.build())
            .setHeader(Header.Builder().setTitle(t("Trip")).setStartHeaderAction(Action.BACK).build())
            .build()
    }
}
