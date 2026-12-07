package com.dashwise

import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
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
    fun statusScreenShowsSixLargeTextValues() {
        connect()
        val t = StatusScreen(carContext, app.container).onGetTemplate() as GridTemplate
        val items = t.singleList!!.items.map { it as GridItem }
        assertEquals(6, items.size)
        // Default tiles: RPM, speed, LTFT, coolant, oil temp, boost. Title = name, image = the big value.
        val titles = items.map { it.title.toString() }
        assertEquals(listOf("Engine speed", "Speed", "LTFT", "Coolant", "Oil temp", "Boost"), titles)
        assertTrue(items.all { it.image != null && it.imageType == GridItem.IMAGE_TYPE_LARGE })
        val shown = (StatusScreen(carContext, app.container).snapshot() as StatusScreen.Shown.Live).tiles
        assertEquals(listOf("3250", "87", "+3.1", "92", "101", "0.42"), shown.map { it.value })
        assertEquals("rpm", shown[0].unit)
        val actions = t.header!!.endHeaderActions.map { it.title.toString() }
        assertEquals(listOf("Log", "Codes"), actions)
    }

    @Test
    fun throttleAllowsOneUpdatePerOneAndAHalfSecondsAndOnlyOnChange() {
        connect()
        val screen = StatusScreen(carContext, app.container)
        screen.onGetTemplate() // what the car shows now
        val t0 = android.os.SystemClock.elapsedRealtime()
        assertFalse("nothing changed", screen.maybeRefresh(t0 + 2_000))
        setFlow(app.container.live, "_readings", app.container.live.readings.value + ("rpm" to LiveEngine.Reading(3300.0, System.currentTimeMillis())))
        assertFalse("too soon", screen.maybeRefresh(t0 + 500))
        assertTrue("changed and 1.5 s passed", screen.maybeRefresh(t0 + 2_000))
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
