package com.dashwise

import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.PaneTemplate
import androidx.car.app.testing.TestCarContext
import com.dashwise.auto.CodesScreen
import com.dashwise.auto.CooldownScreen
import com.dashwise.auto.StatusScreen
import com.dashwise.auto.TripScreen
import com.dashwise.ble.BleTransport
import com.dashwise.drive.Cooldown
import com.dashwise.elm.ObdSession
import com.dashwise.obd.LiveEngine
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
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
                "coolant" to LiveEngine.Reading(92.0, now),
                "battery" to LiveEngine.Reading(14.1, now),
                "boost" to LiveEngine.Reading(0.42, now),
                "ltft" to LiveEngine.Reading(3.1, now),
            ),
        )
    }

    @Test
    fun statusScreenWhenNotConnectedShowsMessage() {
        val t = StatusScreen(carContext, app.container).onGetTemplate()
        assertTrue(t is MessageTemplate)
    }

    @Test
    fun statusScreenShowsSixTilesWithValues() {
        connect()
        val t = StatusScreen(carContext, app.container).onGetTemplate() as GridTemplate
        val items = t.singleList!!.items.map { it as GridItem }
        assertEquals(6, items.size)
        // Each tile is a drawn dashboard card; the line under it is a short state, never empty.
        val titles = items.map { it.title.toString() }
        assertTrue(titles.toString(), titles.all { it.isNotBlank() })
        assertEquals("Not run yet", titles[5]) // car check before the engine started
        assertTrue(items.all { it.image != null && it.imageType == GridItem.IMAGE_TYPE_LARGE })
        assertEquals(2, t.header!!.endHeaderActions.size) // Codes + Trip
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
    fun codesAndTripScreensBuild() {
        connect()
        assertTrue(CodesScreen(carContext, app.container).onGetTemplate() is PaneTemplate)
        assertTrue(TripScreen(carContext, app.container).onGetTemplate() is PaneTemplate)
    }
}
