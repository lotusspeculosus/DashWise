package com.dashwise

import com.dashwise.ble.BleTransport
import com.dashwise.elm.BusMode
import com.dashwise.elm.ObdSession
import com.dashwise.sim.Simulator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The connect flow against the simulator posing as different cars: 11-bit CAN (no search),
 * 29-bit CAN and K-line (found by the automatic protocol search, remembered per adapter), and a car
 * that refuses standard OBD everywhere (gives up after a few tries instead of retrying forever).
 * Runs in real time (the simulator mimics adapter delays), about a minute in total.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProtocolSearchTest {

    private class Memory : ObdSession.ProtocolMemory {
        val map = HashMap<String, Char>()
        override fun get(address: String) = map[address]
        override fun put(address: String, protocol: Char?) {
            if (protocol == null) map.remove(address) else map[address] = protocol
        }
    }

    private val scopes = mutableListOf<CoroutineScope>()
    private val transports = mutableListOf<BleTransport>()

    @After
    fun cleanUp() {
        transports.forEach { it.disconnect() }
        scopes.forEach { it.cancel() }
        Simulator.testProtocol = null
        Simulator.testNeverAnswers = false
        Simulator.testRejectsAll = false
        Simulator.testVin = null
        Simulator.testVinDelayMs = 0
    }

    private val vin = "TSMAZC53SL0123456"
    private val vinHex = vin.map { "%02X".format(it.code) }.joinToString("")

    /** The VIN as it would show in a log line: the frames, with their CAN ID and counter in between. */
    private fun logsVin(lines: Collection<String>) = lines.any { l -> vinHex.chunked(8).any { it in l } || vin in l }

    @Test
    fun theVinIsReadButNeverLogged() {
        Simulator.testVin = vin
        val s = connect(Memory())
        assertEquals(vin, s.ready().vin)
        assertTrue(!logsVin(s.traffic.value))
    }

    @Test
    fun aVinThatComesTooLateIsNotLoggedEither() {
        Simulator.testVin = vin
        Simulator.testVinDelayMs = 5_500 // 0902 gives up after 3 s, the next command waits 1.5 s more
        val s = connect(Memory())
        assertEquals(null, s.ready().vin)
        val seen = LinkedHashSet<String>() // the traffic list only keeps the last 80 lines
        runBlocking {
            val end = System.currentTimeMillis() + 4_000
            while (System.currentTimeMillis() < end) {
                try { s.at("ATRV") } catch (e: com.dashwise.elm.ObdException) { }
                seen += s.traffic.value
            }
        }
        assertTrue(seen.toString(), !logsVin(seen))
        assertTrue("the late reply did arrive: $seen", seen.any { "VIN reply" in it && vin.length * 2 < Regex("\\d+").find(it)!!.value.toInt() })
    }

    private fun connect(memory: Memory): ObdSession {
        val app = RuntimeEnvironment.getApplication()
        app.applicationInfo.flags = app.applicationInfo.flags or android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val transport = BleTransport(app, scope).also { transports += it }
        val session = ObdSession(transport, scope, memory)
        transport.connect(Simulator.ADDRESS)
        return session
    }

    private fun ObdSession.await(timeoutMs: Long, done: (ObdSession.State) -> Boolean): ObdSession.State =
        runBlocking { withTimeout(timeoutMs) { state.first(done) } }

    private fun ObdSession.ready(timeoutMs: Long = 60_000) =
        await(timeoutMs) { it is ObdSession.State.Ready } as ObdSession.State.Ready

    private fun ObdSession.searched() = traffic.value.any { it.contains("ATSP0") }

    @Test
    fun standardCanCarNeedsNoSearch() {
        val mem = Memory()
        val s = connect(mem)
        s.ready()
        assertEquals(BusMode.CAN11, s.bus)
        assertEquals("7DF", s.obdHeader)
        assertEquals('6', mem.map[Simulator.ADDRESS])
        assertTrue("no protocol search for an 11-bit car", !s.searched())
    }

    @Test
    fun car29BitFoundAndRemembered() {
        Simulator.testProtocol = '7'
        val mem = Memory()
        val s = connect(mem)
        s.ready()
        assertEquals(BusMode.CAN29, s.bus)
        assertEquals('7', s.protocol)
        assertEquals(ObdSession.ECU_RX_29, s.obdRx)
        assertTrue(s.viaLabel.contains("29-bit"))
        assertTrue(s.searched())
        val rpm = runBlocking { s.request(s.obdHeader, "010C").positive(0x01, intArrayOf(0x0C), fromHeader = s.obdRx) }
        assertNotNull("live data on 29-bit CAN", rpm)
        // 11-bit-only requests (mode 22 / 21 00 to 7E0) are refused on this bus, never sent.
        val refused = runCatching { runBlocking { s.request(ObdSession.ECU, "2100") } }.exceptionOrNull()
        assertTrue(refused is com.dashwise.elm.ObdException)
        assertEquals('7', mem.map[Simulator.ADDRESS])

        // Next connect with the same adapter: straight to the remembered protocol, no search.
        transports.forEach { it.disconnect() }
        val again = connect(mem)
        again.ready(20_000)
        assertEquals(BusMode.CAN29, again.bus)
        assertTrue("remembered protocol: no search", !again.searched())
    }

    @Test
    fun kLineCarFound() {
        Simulator.testProtocol = '3'
        val mem = Memory()
        val s = connect(mem)
        s.ready()
        assertEquals(BusMode.LEGACY, s.bus)
        assertEquals('3', s.protocol)
        assertTrue(s.viaLabel.contains("ISO 9141-2"))
        val speed = runBlocking { s.request(s.obdHeader, "010D").positive(0x01, intArrayOf(0x0D), fromHeader = s.obdRx) }
        assertNotNull("live data on K-line", speed)
        val dtcs = runBlocking { s.readDtcs() }
        assertTrue(dtcs.values.all { it.isEmpty() })
    }

    @Test
    fun refusingCarGivesUp() {
        Simulator.testNeverAnswers = true
        val s = connect(Memory())
        val failed = s.await(150_000) { it is ObdSession.State.InitFailed && it.gaveUp } as ObdSession.State.InitFailed
        assertTrue(failed.ecuAnswered)
        assertEquals(ObdSession.GIVE_UP_AFTER, failed.attempt)
        assertTrue(failed.message.contains("automatic protocol search found nothing"))
    }

    @Test
    fun adapterThatRejectsEveryCommandGivesUp() {
        Simulator.testRejectsAll = true
        val s = connect(Memory())
        val failed = s.await(60_000) { it is ObdSession.State.InitFailed && it.gaveUp } as ObdSession.State.InitFailed
        assertTrue(failed.adapterRejected)
        assertTrue("the car was never asked", !failed.ecuAnswered)
        assertTrue(failed.message, failed.message.startsWith("ATE0 answered"))
        assertTrue("no OBD request sent", s.traffic.value.none { it.contains("0100") })
    }
}
