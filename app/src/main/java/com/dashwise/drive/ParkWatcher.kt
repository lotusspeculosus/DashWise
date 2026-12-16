package com.dashwise.drive

import com.dashwise.DebugLog
import com.dashwise.Prefs
import com.dashwise.ble.BleTransport
import com.dashwise.elm.ObdSession
import com.dashwise.obd.LiveEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Watches the link, the engine ECU and Android Auto, and parks (lets go of the adapter) by the
 * [ParkRules]. [onPark] disconnects; [onBack] connects again when the app comes back on screen
 * after parking (Android Auto starting connects by itself).
 */
class ParkWatcher(
    private val prefs: Prefs,
    private val transport: BleTransport,
    private val session: ObdSession,
    private val live: LiveEngine,
    private val scope: CoroutineScope,
    private val onPark: () -> Unit,
    private val onBack: () -> Unit,
) {
    private val rules = ParkRules()
    private val _parkedAt = MutableStateFlow<Long?>(null)
    /** When DashWise last parked (null after any new connect). */
    val parkedAt: StateFlow<Long?> = _parkedAt.asStateFlow()

    /** Android Auto is on the car screen (set by AutoLauncher). */
    @Volatile var projecting = false

    private var sessionReadyAt = 0L
    private var wasSessionReady = false

    init {
        scope.launch {
            while (true) {
                try {
                    tick()
                } catch (e: Exception) {
                    DebugLog.error("PARK", "tick failed", e)
                }
                delay(1_000)
            }
        }
        scope.launch {
            com.dashwise.AppVisibility.visible.collect { visible ->
                if (visible && _parkedAt.value != null && prefs.autoConnect &&
                    transport.state.value is BleTransport.LinkState.Idle && prefs.lastAddress != null
                ) {
                    DebugLog.log("PARK", "app opened after parking: connecting again")
                    onBack()
                }
            }
        }
    }

    /** A new connect (by the user, Android Auto or [onBack]): not parked any more. */
    fun clear() {
        _parkedAt.value = null
        rules.reset()
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        val link = transport.state.value
        val s = session.state.value
        if (com.dashwise.sim.Simulator.active || link is BleTransport.LinkState.Idle) {
            rules.reset()
            wasSessionReady = false
            return
        }
        val ready = s is ObdSession.State.Ready
        if (ready && !wasSessionReady) sessionReadyAt = now
        wasSessionReady = ready
        val engine = engineState(now, link, s)
        val delayMs = prefs.parkAfterSec * 1000L
        val reason = rules.tick(
            now,
            linkReady = link is BleTransport.LinkState.Ready,
            linkLost = link is BleTransport.LinkState.Waiting,
            engine = engine,
            projecting = projecting,
            delayMs = delayMs,
        ) ?: return
        DebugLog.log("PARK", "parked ($reason): letting go of the adapter so it can sleep")
        rules.reset()
        _parkedAt.value = now
        onPark()
    }

    private fun engineState(now: Long, link: BleTransport.LinkState, s: ObdSession.State): ParkRules.Engine {
        if (link !is BleTransport.LinkState.Ready) return ParkRules.Engine.UNKNOWN
        return when (s) {
            is ObdSession.State.Ready -> {
                val newest = live.readings.value.values.filter { it.value != null }.maxOfOrNull { it.updatedAt }
                when {
                    newest != null && now - newest <= ParkRules.SILENT_AFTER_MS -> ParkRules.Engine.ALIVE
                    now - sessionReadyAt > ParkRules.SILENT_AFTER_MS -> ParkRules.Engine.SILENT
                    else -> ParkRules.Engine.UNKNOWN
                }
            }
            is ObdSession.State.InitFailed -> when {
                s.ecuAnswered -> ParkRules.Engine.ALIVE
                s.adapterRejected -> ParkRules.Engine.UNKNOWN
                else -> ParkRules.Engine.SILENT
            }
            else -> ParkRules.Engine.UNKNOWN
        }
    }
}
