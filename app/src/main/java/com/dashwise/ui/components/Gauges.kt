package com.dashwise.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dashwise.GaugeStyle
import com.dashwise.GaugeSettings
import com.dashwise.obd.LiveEngine
import com.dashwise.obd.Signal
import com.dashwise.obd.Units
import com.dashwise.ui.theme.Palette
import com.dashwise.ui.theme.severityColor

/**
 * Everything a gauge needs to draw one value, already in display units (°F, psi … when the gauge
 * is set to imperial). [severity] null = no limits (accent colour).
 */
class GaugeData(
    val label: String,
    val unit: String,
    val decimals: Int,
    val value: Double?,
    val stale: Boolean,
    val history: List<Float>,
    val min: Double,
    val max: Double,
    val autoRange: Boolean,
    val severity: Float?,
    val minSeen: Double? = null,
    val maxSeen: Double? = null,
) {
    companion object {
        /** Combines a signal, the gauge's own settings and the latest reading. */
        fun of(
            signal: Signal,
            settings: GaugeSettings,
            reading: LiveEngine.Reading?,
            history: List<Float>,
            extremes: LiveEngine.Extremes?,
            now: Long,
        ): GaugeData {
            val imp = settings.imperial && Units.convertible(signal.unit)
            fun d(v: Double) = Units.toDisplay(v, signal.unit, imp)
            val raw = reading?.value
            val severity: Float? = when {
                raw == null -> null
                settings.hasLimits -> settings.severity(raw)
                else -> signal.gauge.severity?.invoke(raw)
            }
            val hasCustomRange = settings.min != null || settings.max != null
            return GaugeData(
                label = signal.label,
                unit = Units.label(signal.unit, imp),
                decimals = settings.decimals ?: Units.decimals(signal.decimals, signal.unit, imp),
                value = raw?.let(::d),
                stale = reading == null || now - reading.updatedAt > 5_000,
                history = if (imp) history.map { d(it.toDouble()).toFloat() } else history,
                min = d(settings.min ?: signal.gauge.min),
                max = d(settings.max ?: signal.gauge.max),
                autoRange = signal.gauge.autoRange && !hasCustomRange,
                severity = if (settings.hasLimits || signal.gauge.severity != null) severity else null,
                minSeen = if (settings.showPeaks) extremes?.min?.let(::d) else null,
                maxSeen = if (settings.showPeaks) extremes?.max?.let(::d) else null,
            )
        }
    }
}

private fun rangeOf(d: GaugeData): Pair<Double, Double> {
    if (!d.autoRange || d.history.size < 2) return sane(d.min, d.max)
    val lo = d.history.min().toDouble()
    val hi = d.history.max().toDouble()
    val pad = ((hi - lo) * 0.1).coerceAtLeast(1.0)
    return sane(lo - pad, hi + pad)
}

/** A usable scale even from odd settings (min ≥ max, not a number): never divide by zero. */
private fun sane(lo: Double, hi: Double): Pair<Double, Double> = when {
    !lo.isFinite() || !hi.isFinite() -> 0.0 to 100.0
    hi > lo -> lo to hi
    hi < lo -> hi to lo
    else -> (lo - 1.0) to (hi + 1.0)
}

@Composable
private fun gaugeColor(d: GaugeData): Color {
    val target = when {
        d.value == null -> Palette.TextFaint
        d.severity == null -> Palette.Accent
        else -> severityColor(d.severity)
    }
    val c by animateColorAsState(target, tween(500), label = "gaugeColor")
    return c
}

/** "▼ 12  ▲ 98" – lowest and highest value since the trip started (or the last reset). */
@Composable
private fun Peaks(data: GaugeData) {
    val lo = data.minSeen ?: return
    val hi = data.maxSeen ?: return
    Text(
        "▼ ${formatValue(lo, data.decimals)}   ▲ ${formatValue(hi, data.decimals)}",
        style = MaterialTheme.typography.labelSmall,
        color = Palette.TextFaint,
        maxLines = 1,
    )
}

@Composable
fun Gauge(data: GaugeData, style: GaugeStyle, modifier: Modifier = Modifier) {
    val dim = if (data.stale) 0.45f else 1f
    Box(modifier.alpha(dim)) {
        when (style) {
            GaugeStyle.ROUND -> RoundGauge(data)
            GaugeStyle.BAR -> BarGauge(data)
            GaugeStyle.NUMBER -> NumberGauge(data)
        }
    }
}

@Composable
private fun GaugeLabel(data: GaugeData) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // The name is measured first (unweighted); the peaks get what is left and shrink/cut instead.
        Text(
            data.label.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = Palette.TextDim,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { Peaks(data) }
    }
}

@Composable
fun RoundGauge(data: GaugeData) {
    val (lo, hi) = rangeOf(data)
    val target = data.value?.let { ((it - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat() } ?: 0f
    val fraction by animateFloatAsState(target, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow), label = "round")
    val color = gaugeColor(data)
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        GaugeLabel(data)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val side = minOf(maxWidth, maxHeight)
            Box(Modifier.width(side).aspectRatio(1f), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(6.dp)) {
                    val stroke = size.minDimension * 0.085f
                    val inset = stroke / 2
                    val arcSize = Size(size.width - stroke, size.height - stroke)
                    val topLeft = Offset(inset, inset)
                    drawArc(Palette.Outline, 135f, 270f, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                    if (fraction > 0.002f) {
                        drawArc(
                            Brush.sweepGradient(listOf(color.copy(alpha = 0.55f), color, color.copy(alpha = 0.55f))),
                            135f, 270f * fraction, false, topLeft, arcSize,
                            style = Stroke(stroke, cap = StrokeCap.Round),
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val fontSize = (side.value * 0.22f).coerceIn(26f, 72f).sp
                    Text(
                        formatValue(data.value, data.decimals),
                        style = MaterialTheme.typography.displayLarge.copy(fontSize = fontSize),
                        color = Palette.Text,
                        maxLines = 1,
                    )
                    Text(data.unit, style = MaterialTheme.typography.titleSmall, color = color)
                }
            }
        }
        Sparkline(data.history, color, Modifier.fillMaxWidth().height(28.dp))
    }
}

@Composable
fun BarGauge(data: GaugeData) {
    val (lo, hi) = rangeOf(data)
    val target = data.value?.let { ((it - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat() } ?: 0f
    val fraction by animateFloatAsState(target, spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessLow), label = "bar")
    val color = gaugeColor(data)
    Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.SpaceBetween) {
        GaugeLabel(data)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                formatValue(data.value, data.decimals),
                style = MaterialTheme.typography.displayLarge,
                color = Palette.Text,
                maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
            Text(data.unit, style = MaterialTheme.typography.titleMedium, color = color, modifier = Modifier.padding(bottom = 10.dp))
        }
        Sparkline(data.history, color, Modifier.fillMaxWidth().height(36.dp))
        Box(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(Palette.Outline)) {
            Box(
                Modifier.fillMaxWidth(fraction).height(14.dp).clip(CircleShape)
                    .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.6f), color))),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatValue(lo, 0), style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
            Text(formatValue(hi, 0), style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
        }
    }
}

@Composable
fun NumberGauge(data: GaugeData) {
    val color = gaugeColor(data)
    BoxWithConstraints(Modifier.fillMaxSize().padding(18.dp)) {
    // Phone tiles are ~160 dp wide: scale the number so value + unit fit on one line.
    val text = formatValue(data.value, data.decimals)
    val chars = (text.length + data.unit.length * 0.6f).coerceAtLeast(3f)
    val numberSize = (maxWidth.value * 1.55f / chars).coerceIn(30f, 80f).sp
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        GaugeLabel(data)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text,
                style = MaterialTheme.typography.displayLarge.copy(fontSize = numberSize),
                color = color,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                data.unit, style = MaterialTheme.typography.titleLarge, color = Palette.TextDim,
                maxLines = 1, softWrap = false, modifier = Modifier.padding(bottom = 10.dp),
            )
        }
        Sparkline(data.history, color, Modifier.fillMaxWidth().height(44.dp))
    }
    }
}
