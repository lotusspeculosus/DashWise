package com.dashwise.ui.settings

import com.dashwise.i18n.t

import android.app.Application
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.dashwise.drive.GForceMeter
import com.dashwise.drive.PerformanceTimer
import com.dashwise.obd.Signals
import com.dashwise.ui.components.SectionCard
import com.dashwise.ui.components.SmallTextButton
import com.dashwise.ui.container
import com.dashwise.ui.theme.Palette
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

/** Settings → Performance: acceleration timers from OBD speed and a G-force meter from the phone. */
class PerformanceViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container
    private val timer = PerformanceTimer()
    val gforce = GForceMeter(app)
    val session = c.session.state

    private val _results = MutableStateFlow(PerformanceTimer.fromJson(c.prefs.perfResults))
    val results: StateFlow<List<PerformanceTimer.Result>> = _results.asStateFlow()
    private val _phase = MutableStateFlow(PerformanceTimer.Phase.WAITING to PerformanceTimer.Phase.WAITING)
    val phase: StateFlow<Pair<PerformanceTimer.Phase, PerformanceTimer.Phase>> = _phase.asStateFlow()
    private var job: Job? = null

    /** Page visible: speed-only polling, sensors on, timers listening. */
    fun start() {
        if (job != null) return
        timer.reset()
        c.live.setFocus(setOf(Signals.SPEED.id, Signals.RPM.id))
        c.live.acquire(TAG)
        gforce.start()
        job = viewModelScope.launch {
            var lastAt = 0L
            c.live.readings.collect { m ->
                val r = m[Signals.SPEED.id] ?: return@collect
                val v = r.value ?: return@collect
                if (r.updatedAt == lastAt) return@collect
                lastAt = r.updatedAt
                gforce.onSpeed(r.updatedAt, v)
                val done = timer.onSpeed(r.updatedAt, v)
                if (done.isNotEmpty()) {
                    val list = (done + _results.value).take(50)
                    _results.value = list
                    c.prefs.perfResults = PerformanceTimer.toJson(list)
                }
                _phase.value = timer.zeroPhase to timer.midPhase
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        c.live.setFocus(null)
        c.live.release(TAG)
        gforce.stop()
    }

    fun clearResults() {
        _results.value = emptyList()
        c.prefs.perfResults = null
    }

    override fun onCleared() {
        stop()
    }

    companion object {
        private const val TAG = "performance"
    }
}

@Composable
fun PerformanceCard(vm: PerformanceViewModel = viewModel()) {
    DisposableEffect(Unit) {
        vm.start()
        onDispose { vm.stop() }
    }
    val results by vm.results.collectAsStateWithLifecycle()
    val phase by vm.phase.collectAsStateWithLifecycle()
    val g by vm.gforce.state.collectAsStateWithLifecycle()
    val session by vm.session.collectAsStateWithLifecycle()
    val connected = session is com.dashwise.elm.ObdSession.State.Ready

    SectionCard(
        title = t("Performance"),
        subtitle = t("Only on a closed track or where it is legal and safe. Results appear after the run – keep your eyes on the road."),
    ) {
        Text(
            if (connected) t("While this page is open only speed and rpm are read, as fast as possible, for accurate times. Other values pause.")
            else t("Connect to the car to use the timers."),
            style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
        )
    }

    SectionCard(title = t("Timers")) {
        PerformanceTimer.Kind.entries.forEach { kind ->
            val mine = results.filter { it.kind == kind }
            val best = mine.minByOrNull { it.seconds }
            val last = mine.firstOrNull()
            val status = when (kind) {
                PerformanceTimer.Kind.MID_80_120 -> when (phase.second) {
                    PerformanceTimer.Phase.ARMED -> t("Ready – accelerate through 80 km/h")
                    PerformanceTimer.Phase.RUNNING -> "Running…"
                    PerformanceTimer.Phase.WAITING -> t("Slow down below 75 km/h to arm")
                }
                else -> when (phase.first) {
                    PerformanceTimer.Phase.ARMED -> t("Ready – starts when you pull away")
                    PerformanceTimer.Phase.RUNNING -> "Running…"
                    PerformanceTimer.Phase.WAITING -> t("Stop the car to arm")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(t(kind.label), style = MaterialTheme.typography.titleMedium)
                    Text(status, style = MaterialTheme.typography.bodySmall, color = if ((if (kind == PerformanceTimer.Kind.MID_80_120) phase.second else phase.first) == PerformanceTimer.Phase.ARMED) Palette.Ok else Palette.TextDim)
                }
                Column {
                    Text(last?.let { fmt(it) } ?: "–", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text(best?.let { "best " + fmt(it) } ?: t("no run yet"), style = MaterialTheme.typography.bodySmall, color = Palette.TextDim)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        Text(t("Timed from the car's own speed (several samples a second, interpolated): about ±0.2 s."), style = MaterialTheme.typography.bodySmall, color = Palette.TextFaint)
        if (results.isNotEmpty()) SmallTextButton(t("Clear all results"), vm::clearResults, color = Palette.TextDim)
    }

    SectionCard(title = t("G-force"), subtitle = t("From the phone's motion sensors. Mount the phone firmly; any angle works.")) {
        if (!g.available) {
            Text(t("This phone has no suitable motion sensors."), color = Palette.TextDim)
            return@SectionCard
        }
        GBall(g, Modifier.widthIn(max = 360.dp).fillMaxWidth().aspectRatio(1f))
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            GStat(t("Accel"), g.maxAccel)
            GStat(t("Brake"), g.maxBrake)
            GStat(t("Left"), g.maxLeft)
            GStat(t("Right"), g.maxRight)
        }
        if (!g.calibrated) {
            Text(
                t("Pull away or brake firmly once: DashWise then learns which way is forward and shows cornering forces too."),
                style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
            )
        }
        SmallTextButton(t("Reset peaks"), vm.gforce::resetPeaks, color = Palette.TextDim)
    }
}

private fun fmt(r: PerformanceTimer.Result): String =
    String.format(Locale.ROOT, "%.2f s", r.seconds) + if (r.kind == PerformanceTimer.Kind.QUARTER_MILE) String.format(Locale.ROOT, " @ %.0f", r.endSpeedKmh) else ""

@Composable
private fun GStat(label: String, value: Double) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
        Text(String.format(Locale.ROOT, "%.2f g", value), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun GBall(g: GForceMeter.State, modifier: Modifier) {
    Canvas(modifier) {
        val cx = size.width / 2
        val cy = size.height / 2
        val r = size.minDimension / 2 * 0.92f
        val ring = Palette.Outline
        for (k in 1..3) drawCircle(ring, radius = r * k / 3, center = Offset(cx, cy), style = Stroke(width = if (k == 3) 3f else 1.5f))
        drawLine(ring, Offset(cx - r, cy), Offset(cx + r, cy), 1.5f)
        drawLine(ring, Offset(cx, cy - r), Offset(cx, cy + r), 1.5f)
        // 1.5 g at the outer ring; up = accelerating, right = turning right
        fun p(lat: Double, long: Double) = Offset(cx + (lat / 1.5 * r).toFloat(), cy - (long / 1.5 * r).toFloat())
        g.trail.forEachIndexed { i, (lat, long) ->
            drawCircle(Palette.Accent.copy(alpha = 0.08f + 0.5f * i / g.trail.size.coerceAtLeast(1)), radius = 5f, center = p(lat, long))
        }
        drawCircle(Palette.Accent, radius = 16f, center = p(g.lateral ?: 0.0, g.longitudinal))
    }
}
