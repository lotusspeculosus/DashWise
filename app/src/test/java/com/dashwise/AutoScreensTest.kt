package com.dashwise

import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import com.dashwise.auto.AlertScreen
import com.dashwise.auto.CarAlerts
import com.dashwise.auto.DetailScreen
import com.dashwise.drive.WarmUp
import androidx.car.app.testing.TestCarContext
import com.dashwise.auto.CodesScreen
import com.dashwise.auto.CooldownScreen
import com.dashwise.auto.StatusScreen
import com.dashwise.auto.carGuard
import com.dashwise.ble.BleTransport
import com.dashwise.drive.Cooldown
import com.dashwise.elm.ObdSession
import com.dashwise.obd.LiveEngine
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Builds every Android Auto screen the way the car host would (the Car App Library's builders
 * enforce Android Auto's template rules and throw on violations).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutoScreensTest {

    @org.junit.Before
    fun logToStdout() {
        org.robolectric.shadows.ShadowLog.stream = System.out
    }

    private val app get() = RuntimeEnvironment.getApplication() as ObdApp
    private val carContext get() = TestCarContext.createCarContext(RuntimeEnvironment.getApplication())

    /** Test-only: set a private MutableStateFlow field (the real app sets these from the BLE link). */
    @Suppress("UNCHECKED_CAST")
    private fun <T> setFlow(owner: Any, field: String, value: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        (f.get(owner) as MutableStateFlow<T>).value = value
    }

    private fun connect() {
        val c = app.container
        // Stop the real background work (adapter init, polling) so it can't overwrite the fake state.
        kotlinx.coroutines.runBlocking { c.scope.coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.cancel(); it.join() } }
        setFlow(c.transport, "_state", BleTransport.LinkState.Ready("00:11:22:33:44:55", "IOS-Vlink", 247))
        setFlow(c.session, "_state", ObdSession.State.Ready("ELM327 v2.2", "TSMEZ00000000000"))
        val now = System.currentTimeMillis()
        setFlow(
            c.live, "_readings",
            mapOf(
                "rpm" to LiveEngine.Reading(3250.0, now),
                "speed" to LiveEngine.Reading(87.0, now),
                "oil" to LiveEngine.Reading(101.0, now),
                "coolant" to LiveEngine.Reading(92.0, now),
                "battery" to LiveEngine.Reading(14.1, now),
                "boost" to LiveEngine.Reading(0.42, now),
                "ltft" to LiveEngine.Reading(3.1, now),
            ),
        )
    }

    @Test
    fun statusScreenWhenNotConnectedShowsMessage() {
        val t = StatusScreen(carContext, app.container).onGetTemplate() as MessageTemplate
        assertEquals("Not connected", t.header!!.title.toString())
        assertEquals("Connect", t.actions.single().title.toString())
    }

    @Test
    fun dashboardAndTilesAreSeparateCarApps() {
        val ctx = TestCarContext.createCarContext(RuntimeEnvironment.getApplication())
        StatusScreen(ctx, app.container).openDashboard()
        assertEquals("com.dashwise.auto.DashboardCarAppService", ctx.startCarAppIntents.last().component!!.className)
        com.dashwise.auto.switchMode(ctx, dashboard = false)
        assertEquals("com.dashwise.auto.DashWiseCarAppService", ctx.startCarAppIntents.last().component!!.className)
    }

    @Test
    fun onlyTheDashboardIsANavigationApp() {
        val pm = RuntimeEnvironment.getApplication().packageManager
        fun services(category: String) = pm.queryIntentServices(
            android.content.Intent("androidx.car.app.CarAppService").addCategory("androidx.car.app.category.$category"), 0,
        ).map { it.serviceInfo.name.substringAfterLast('.') }
        assertEquals(listOf("DashboardCarAppService"), services("NAVIGATION"))
        assertEquals(listOf("DashWiseCarAppService"), services("IOT"))
    }

    @Test
    fun eachModeOpensItsOwnScreenAndIsRemembered() {
        for (dashboard in listOf(true, false)) {
            val ctx = TestCarContext.createCarContext(RuntimeEnvironment.getApplication())
            val session = androidx.car.app.testing.SessionController(
                com.dashwise.auto.DashWiseSession(dashboard), ctx, android.content.Intent(),
            )
            session.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            val top = ctx.getCarService(androidx.car.app.ScreenManager::class.java).top
            assertEquals(dashboard, top is com.dashwise.auto.DashboardScreen)
            assertEquals(dashboard, app.container.prefs.autoDashboard)
            assertTrue(com.dashwise.auto.AutoLauncher.sessionOpen)
            session.moveToState(androidx.lifecycle.Lifecycle.State.DESTROYED)
            assertFalse(com.dashwise.auto.AutoLauncher.sessionOpen)
        }
    }

    @Test
    fun statusScreenShowsSixTilesWithNameAndValue() {
        connect()
        app.container.layouts.setAutoLayout(Prefs.AUTO_LAYOUT_TILES)
        val t = StatusScreen(carContext, app.container).onGetTemplate() as GridTemplate
        val items = t.singleList!!.items.map { it as GridItem }
        assertEquals(6, items.size)
        // Default tiles: RPM, speed, LTFT, coolant, oil temp, boost. Title = name, second line = the status.
        val titles = items.map { it.title.toString() }
        assertEquals(listOf("Engine speed", "Speed", "LTFT", "Coolant", "Oil temp", "Boost"), titles)
        assertEquals("rpm · Normal", items[0].text.toString())
        // A live gauge picture (with the value) and a tap action on every tile.
        assertTrue(items.all { it.image?.icon?.type == androidx.core.graphics.drawable.IconCompat.TYPE_BITMAP })
        assertTrue(items.all { it.imageType == GridItem.IMAGE_TYPE_LARGE && it.onClickDelegate != null })
        val shown = (StatusScreen(carContext, app.container).snapshot() as StatusScreen.Shown.Live).tiles
        assertEquals(listOf("3250", "87", "+3.1", "92", "101", "0.42"), shown.map { it.value })
        assertEquals("rpm", shown[0].unit)
        val actions = t.header!!.endHeaderActions.map { it.title.toString() }
        assertEquals(listOf("Dashboard", "More"), actions)
    }

    @Test
    fun tileCountFillsRowsAndOldSixTileListsKeepTheirChoice() {
        connect()
        val prefs = app.container.prefs
        // A list saved by 1.2.5 (six tiles) keeps its order and gets the missing defaults after it.
        prefs.autoTiles = listOf("maf", "iat", "ltft", "stft", "oil", "boost")
        assertEquals(listOf("maf", "iat", "ltft", "stft", "oil", "boost", "rpm", "speed", "coolant", "battery"), prefs.autoTiles)
        prefs.autoTiles = com.dashwise.auto.CarTiles.DEFAULT
        app.container.layouts.setAutoTileCount(10)
        try {
            val shown = StatusScreen(carContext, app.container).snapshot() as StatusScreen.Shown.Live
            assertEquals(10, shown.tiles.size)
            assertEquals(10, com.dashwise.auto.CarScreenModel.gridItems(shown).size)
            // The car never gets more tiles than it allows.
            assertEquals(6, com.dashwise.auto.CarScreenModel.gridItems(shown, 6).size)
        } finally {
            app.container.layouts.setAutoTileCount(com.dashwise.auto.CarTiles.DEFAULT_COUNT)
        }
        // Unknown numbers fall back to the default.
        prefs.autoTileCount = 7
        assertEquals(com.dashwise.auto.CarTiles.DEFAULT_COUNT, prefs.autoTileCount)
    }

    @Test
    fun moreScreenHasLogAndCodes() {
        connect()
        val t = com.dashwise.auto.MoreScreen(carContext, app.container).onGetTemplate() as ListTemplate
        val rows = t.singleList!!.items.map { (it as Row).title.toString() }
        assertEquals(listOf("Log", "Trouble codes"), rows)
    }

    @Test
    fun dashboardModelUsesLiveValuesAndBoostTicks() {
        connect()
        val m = com.dashwise.auto.DashModel.build(app.container, peakRaw = 1.02)
        assertEquals("3250", m.left.text)
        assertEquals("0.42", m.big.text.removePrefix("+"))
        assertEquals("87", m.right.text)
        assertTrue(m.live)
        assertEquals(null, m.overlay)
        // -1 … 1.6 bar: a tick every 0.125, labels at -1, 0 and +1, red past the 1.2 bar warning.
        assertEquals(listOf("−1", "0", "+1"), m.ticks.mapNotNull { it.label })
        assertTrue(m.ticks.filter { it.hot }.all { it.at > (1.2f + 1f) / 2.6f - 0.01f })
        assertTrue(m.ticks.any { it.hot })
        assertTrue(m.peak!! > m.big.fraction!!)
        // The bottom row: the car-screen tiles without rpm, speed and boost.
        assertEquals(listOf("LTFT", "Coolant", "Oil temp", "Intake air"), m.cells.map { it.label })
        // Drawing it must not throw (software canvas, the car's size).
        val bmp = android.graphics.Bitmap.createBitmap(1024, 600, android.graphics.Bitmap.Config.ARGB_8888)
        com.dashwise.auto.DashRenderer.draw(android.graphics.Canvas(bmp), 1024, 600, android.graphics.RectF(0f, 0f, 1024f, 600f), m)
    }

    @Test
    fun dashboardSlotsAreFreeAndRemembered() {
        connect()
        val l = app.container.layouts
        val prefs = app.container.prefs
        try {
            assertEquals(listOf("rpm", "boost", "speed", "ltft", "coolant", "oil", "iat"), l.dashSlots.value)
            // Never changed: the values follow the tiles, as in 1.2.6.
            l.setAutoTile(2, "battery")
            assertEquals("battery", l.dashSlots.value[3])
            assertEquals(null, prefs.dashSlots)
            // Coolant on the big gauge: boost takes coolant's old place, nothing shows twice.
            l.setDashSlot(com.dashwise.auto.DashModel.BIG, "coolant")
            assertEquals(listOf("rpm", "coolant", "speed", "battery", "boost", "oil", "iat"), l.dashSlots.value)
            assertEquals(l.dashSlots.value, Prefs(app).dashSlots)
            l.setAutoTile(2, "throttle") // own choice now: the tiles no longer change it
            assertEquals("battery", l.dashSlots.value[3])
            val (m, _) = com.dashwise.auto.DashFrames(app.container).next()
            assertEquals("92", m.big.text)
            assertEquals("0.42", m.cells[1].value)
            assertEquals("the peak is the big gauge's", "peak 92", m.peakText)
            assertTrue(m.ticks.count { it.label != null } in 3..7)
            assertTrue(m.ticks.all { it.at in 0f..1f })
            l.resetDashSlots()
            assertEquals("boost", l.dashSlots.value[com.dashwise.auto.DashModel.BIG])
            assertEquals(null, prefs.dashSlots)
        } finally {
            l.resetAutoTiles()
            l.resetDashSlots()
        }
    }

    @Test
    fun everyValueCanBeTheBigGauge() {
        connect()
        val c = app.container
        val bmp = android.graphics.Bitmap.createBitmap(800, 484, android.graphics.Bitmap.Config.ARGB_8888)
        for (s in c.live.catalog.value) for (imperial in listOf(false, true)) {
            val ticks = com.dashwise.auto.DashModel.ticks(s, s.gauge.min, s.gauge.max, com.dashwise.GaugeSettings(imperial = imperial))
            assertTrue("${s.id}: ${ticks.size} ticks", ticks.size in 3..60)
            assertTrue("${s.id}: labels", ticks.count { it.label != null } in 1..7)
        }
        try {
            for (s in c.live.catalog.value) {
                c.layouts.setDashSlot(com.dashwise.auto.DashModel.BIG, s.id)
                val (m, _) = com.dashwise.auto.DashFrames(c, preview = true).next()
                com.dashwise.auto.DashRenderer.draw(android.graphics.Canvas(bmp), 800, 484, android.graphics.RectF(10f, 70f, 790f, 474f), m)
            }
        } finally {
            c.layouts.resetDashSlots()
        }
    }

    @Test
    fun tappingThePreviewFindsTheRightSlot() {
        val area = android.graphics.RectF(10f, 70f, 790f, 474f)
        fun at(x: Float, y: Float) = com.dashwise.auto.DashRenderer.slotAt(x, y, area)
        assertEquals(listOf(0, 1, 2), listOf(at(130f, 250f), at(400f, 250f), at(670f, 250f)))
        assertEquals(listOf(3, 4, 5, 6), listOf(at(100f, 425f), at(300f, 425f), at(500f, 425f), at(700f, 425f)))
        assertEquals("the car's own buttons", null, at(700f, 30f))
    }

    @Test
    fun previewHasNoNotConnectedText() {
        val c = app.container
        setFlow(c.transport, "_state", BleTransport.LinkState.Idle)
        assertTrue(com.dashwise.auto.DashFrames(c).next().first.overlay != null)
        assertEquals(null, com.dashwise.auto.DashFrames(c, preview = true).next().first.overlay)
    }

    @Test
    fun gaugePictureFillsByValueAndIsCached() {
        val a = com.dashwise.auto.GaugeArt.draw(com.dashwise.auto.GaugeArt.Face("3250", "rpm", 0.5f), 112)
        assertEquals(112, a.width)
        assertTrue(a === com.dashwise.auto.GaugeArt.draw(com.dashwise.auto.GaugeArt.Face("3250", "rpm", 0.5f), 112))
        assertEquals(192, com.dashwise.auto.GaugeArt.sizeFor(2))
    }

    @Test
    fun listLayoutShowsSectionsWithValueAndStatus() {
        connect()
        app.container.layouts.setAutoLayout(Prefs.AUTO_LAYOUT_LIST)
        try {
            val t = StatusScreen(carContext, app.container).onGetTemplate() as ListTemplate
            assertEquals("DashWise", t.header!!.title.toString())
            assertEquals(listOf("Dashboard", "More"), t.header!!.endHeaderActions.map { it.title.toString() })
            val sections = t.sectionedLists
            // The "Trouble codes" row (and with it the second section) only when the car allows > 6 rows.
            assertEquals(listOf("Engine", "Electrical & codes").take(sections.size), sections.map { it.header.toString() })
            val engine = sections[0].itemList.items.map { it as Row }
            assertEquals(6, engine.size)
            assertEquals("Engine speed", engine[0].title.toString())
            assertTrue(engine[0].texts.single().toString().startsWith("3250 rpm"))
            val codes = sections.getOrNull(1)?.itemList?.items?.map { it as Row }.orEmpty()
            codes.forEach { assertEquals("Trouble codes", it.title.toString()) }
            assertTrue((engine + codes).all { it.onClickDelegate != null && it.image != null })
        } finally {
            app.container.layouts.setAutoLayout(Prefs.AUTO_LAYOUT_TILES)
        }
    }

    @Test
    fun warmUpShowsInsideTheMainScreenWithoutChangingTitles() {
        connect()
        setFlow(app.container.drive, "_warmUp", WarmUp(WarmUp.Level.COLD, 41.0, "coolant", 3000))
        val grid = StatusScreen(carContext, app.container).onGetTemplate() as GridTemplate
        val items = grid.singleList!!.items.map { it as GridItem }
        assertEquals("DashWise", grid.header!!.title.toString())
        assertEquals(listOf("Engine speed", "Speed", "LTFT", "Coolant", "Oil temp", "Boost"), items.map { it.title.toString() })
        assertTrue(items[3].text.toString().endsWith("cold"))
        assertTrue(items[0].text.toString().endsWith("max 3000"))

        app.container.layouts.setAutoLayout(Prefs.AUTO_LAYOUT_LIST)
        try {
            val list = StatusScreen(carContext, app.container).onGetTemplate() as ListTemplate
            assertEquals("Engine", list.sectionedLists[0].header.toString())
            assertTrue("still within the car's row limit", list.sectionedLists.sumOf { it.itemList.items.size } <= 6 || list.sectionedLists.size == 2)
            val first = list.sectionedLists[0].itemList.items.first() as Row
            assertEquals("Warming up", first.title.toString())
            assertEquals("Coolant 41 °C · keep below 3000 rpm", first.texts.single().toString())
        } finally {
            app.container.layouts.setAutoLayout(Prefs.AUTO_LAYOUT_TILES)
            setFlow(app.container.drive, "_warmUp", WarmUp())
        }
    }

    @Test
    fun hotCoolantWarnsOnceAndTheWarningBuilds() {
        connect()
        val c = app.container
        setFlow(c.live, "_readings", c.live.readings.value + ("coolant" to LiveEngine.Reading(112.0, System.currentTimeMillis())))
        val screen = StatusScreen(carContext, c)
        val first = screen.checkAlerts(1_000)
        assertEquals(CarAlerts.Kind.COOLANT_HOT, first!!.kind)
        assertEquals(null, screen.checkAlerts(2_000))
        val t = AlertScreen(carContext, c, first).onGetTemplate() as MessageTemplate
        assertEquals("Coolant 112 °C", t.header!!.title.toString())
        assertEquals(listOf("OK", "Show values"), t.actions.map { it.title.toString() })

        c.layouts.setAutoAlerts(false)
        try {
            assertEquals("switched off", null, StatusScreen(carContext, c).checkAlerts(1_000))
        } finally {
            c.layouts.setAutoAlerts(true)
        }
    }

    @Test
    fun detailScreenShowsNowAndTrip() {
        connect()
        val t = DetailScreen(carContext, app.container, "coolant").onGetTemplate() as PaneTemplate
        assertEquals("Coolant", t.header!!.title.toString())
        val rows = t.pane.rows.map { it.title.toString() }
        assertEquals(listOf("Now", "This trip"), rows)
        assertTrue(t.pane.rows[0].texts.single().toString().startsWith("92"))
    }

    @Test
    fun throttleAllowsOneUpdatePerHalfSecondAndOnlyOnChange() {
        connect()
        val screen = StatusScreen(carContext, app.container)
        screen.onGetTemplate() // what the car shows now
        val t0 = android.os.SystemClock.elapsedRealtime()
        assertFalse("nothing changed", screen.maybeRefresh(t0 + 2_000))
        setFlow(app.container.live, "_readings", app.container.live.readings.value + ("rpm" to LiveEngine.Reading(3300.0, System.currentTimeMillis())))
        assertFalse("too soon", screen.maybeRefresh(t0 + 200))
        assertTrue("changed and 0.5 s passed", screen.maybeRefresh(t0 + 2_000))
        assertFalse("again too soon", screen.maybeRefresh(t0 + 2_100))
        assertEquals(1, screen.refreshes)
    }

    @Test
    fun guardTurnsExceptionsIntoFallback() {
        val r = carGuard("test", { "fallback" }) { throw IllegalStateException("boom") }
        assertEquals("fallback", r)
    }

    @Test
    fun cooldownScreenCountsDownAndFinishes() {
        connect()
        setFlow(app.container.drive, "_cooldown", Cooldown(active = true, remainingS = 42, totalS = 60))
        val running = CooldownScreen(carContext, app.container) {}.onGetTemplate() as MessageTemplate
        assertTrue(running.message.toString().startsWith("0:42"))
        assertEquals("Turbo cool-down", running.header!!.title.toString())

        setFlow(app.container.drive, "_cooldown", Cooldown(active = true, remainingS = 0, totalS = 60, done = true))
        val done = CooldownScreen(carContext, app.container) {}.onGetTemplate() as MessageTemplate
        assertEquals("OK to switch off", done.header!!.title.toString())
    }

    @Test
    fun codesScreenBuildsConnectedAndNot() {
        assertTrue(CodesScreen(carContext, app.container).onGetTemplate() is PaneTemplate)
        connect()
        assertTrue(CodesScreen(carContext, app.container).onGetTemplate() is PaneTemplate)
    }
}
