package com.dashwise.ui.components


import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dashwise.ui.theme.Dimens
import com.dashwise.ui.theme.Palette
import java.util.Locale

/** Width below which screens stack their two halves (phones; tablets in portrait stay two-pane above it). */
val CompactWidth: Dp = 700.dp

/**
 * Two halves side by side on a wide screen (tablet), stacked and scrolling on a narrow one (phone).
 * [first] gets a ColumnScope (weights work only when not compact) and the compact flag;
 * [second] gets the modifier for its outer card: fills the height when wide, [compactSecondHeight] when stacked.
 */
@Composable
fun TwoPane(
    firstWeight: Float = 1f,
    secondWeight: Float = 1f,
    firstScrolls: Boolean = true,
    compactSecondHeight: Dp = 520.dp,
    first: @Composable ColumnScope.(compact: Boolean) -> Unit,
    second: @Composable (modifier: Modifier, compact: Boolean) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth < CompactWidth) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(Dimens.Gap),
            ) {
                first(true)
                second(Modifier.fillMaxWidth().height(compactSecondHeight), true)
            }
        } else {
            Row(Modifier.fillMaxSize().padding(Dimens.ScreenPadding), horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                val col = Modifier.weight(firstWeight).fillMaxHeight()
                Column(
                    if (firstScrolls) col.verticalScroll(rememberScrollState()) else col,
                    verticalArrangement = Arrangement.spacedBy(Dimens.Gap),
                ) { first(false) }
                second(Modifier.weight(secondWeight).fillMaxHeight(), false)
            }
        }
    }
}

/** Rounded card used on every screen. */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(20.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(Dimens.CardRadius),
        color = Palette.Card,
        border = androidx.compose.foundation.BorderStroke(1.dp, Palette.Outline.copy(alpha = 0.5f)),
    ) {
        Column(Modifier.padding(padding).animateContentSize()) {
            if (title != null || trailing != null) {
                val heading: @Composable () -> Unit = {
                    title?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                    subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.TextDim) }
                }
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    // In a narrow card the actions go under the title instead of squeezing it.
                    if (trailing != null && title != null && maxWidth < 460.dp) {
                        Column {
                            heading()
                            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) { trailing() }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { heading() }
                            trailing?.invoke(this)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            content()
        }
    }
}

@Composable
fun ScreenTitle(title: String, subtitle: String? = null, trailing: (@Composable RowScope.() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineMedium)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing?.invoke(this)
    }
}

/** Big primary action, 56 dp tall. */
@Composable
fun BigButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = Palette.Accent,
    contentColor: Color = Palette.OnAccent,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = Dimens.Touch),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            contentColor = contentColor,
            disabledContainerColor = Palette.CardHigh,
            disabledContentColor = Palette.TextFaint,
        ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun GhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = Palette.Text,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = Dimens.Touch),
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Palette.Outline),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun SmallTextButton(text: String, onClick: () -> Unit, color: Color = Palette.Accent, enabled: Boolean = true) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(text, color = if (enabled) color else Palette.TextFaint, style = MaterialTheme.typography.labelLarge)
    }
}

/** Coloured dot + text; the dot pulses while something is in progress. */
@Composable
fun StatusPill(text: String, color: Color, pulsing: Boolean = false, modifier: Modifier = Modifier) {
    val alpha = if (pulsing) {
        val t = rememberInfiniteTransition(label = "pulse")
        val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a")
        a
    } else 1f
    Row(
        modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(color.copy(alpha = alpha)))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

enum class BadgeKind(val color: Color) {
    GUESS(Palette.Guess), CONFIRMED(Palette.Ok), REJECTED(Palette.Alarm), DATABASE(Palette.Accent), NEUTRAL(Palette.TextDim)
}

@Composable
fun Badge(text: String, kind: BadgeKind) {
    Text(
        text.uppercase(Locale.ROOT),
        style = MaterialTheme.typography.labelSmall,
        color = kind.color,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(kind.color.copy(alpha = 0.14f))
            .border(1.dp, kind.color.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** Small label/value pair for stats rows. */
@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Palette.Text) {
    Column(modifier) {
        Text(label.uppercase(Locale.ROOT), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
        Text(value, style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"), color = valueColor)
    }
}

/** Pill-shaped segmented control. */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Palette.Surface)
            .border(1.dp, Palette.Outline, RoundedCornerShape(16.dp))
            .padding(4.dp),
    ) {
        options.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (on) Palette.Accent else Color.Transparent)
                    .clickable { onSelect(i) }
                    .heightIn(min = 44.dp)
                    .widthIn(min = 64.dp)
                    .padding(horizontal = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) Palette.OnAccent else Palette.TextDim)
            }
        }
    }
}

/** Chip row that scrolls horizontally, for header/signal pickers. */
@Composable
fun ChoiceChips(
    options: List<String>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { opt -> ChoiceChip(opt, opt in selected, enabled) { onToggle(opt) } }
    }
}

@Composable
fun ChoiceChip(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val bg = if (selected) Palette.Accent.copy(alpha = 0.18f) else Palette.Surface
    val border = if (selected) Palette.Accent else Palette.Outline
    Box(
        Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, style = MaterialTheme.typography.labelLarge,
            color = when {
                !enabled -> Palette.TextFaint
                selected -> Palette.Accent
                else -> Palette.TextDim
            },
        )
    }
}

@Composable
fun ConfidenceBar(fraction: Float, color: Color, modifier: Modifier = Modifier) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(700), label = "confidence")
    Box(modifier.height(8.dp).clip(CircleShape).background(Palette.Outline.copy(alpha = 0.6f))) {
        Box(
            Modifier
                .fillMaxWidth(f)
                .height(8.dp)
                .clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(color.copy(alpha = 0.6f), color))),
        )
    }
}

/** Line graph of [values]; scales to its own min/max unless [min]/[max] are given. */
@Composable
fun Sparkline(
    values: List<Float>,
    color: Color,
    modifier: Modifier = Modifier,
    min: Float? = null,
    max: Float? = null,
    fill: Boolean = true,
    strokeWidth: Dp = 2.dp,
) {
    Canvas(modifier) {
        if (values.size < 2) return@Canvas
        val lo = min ?: values.min()
        val hi = max ?: values.max()
        val span = (hi - lo).takeIf { it > 1e-6f } ?: 1f
        val dx = size.width / (values.size - 1)
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = i * dx
            val y = size.height - ((v - lo) / span).coerceIn(0f, 1f) * size.height
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (fill) {
            val area = Path().apply {
                addPath(path)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), Color.Transparent)))
        }
        drawPath(path, color, style = Stroke(strokeWidth.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Two series over the same time axis, each normalised to its own range (shape comparison). */
@Composable
fun OverlayGraph(
    a: List<Pair<Long, Double>>,
    b: List<Pair<Long, Double>>,
    colorA: Color,
    colorB: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val all = a + b
        if (all.size < 2) return@Canvas
        val t0 = all.minOf { it.first }
        val t1 = all.maxOf { it.first }
        val tSpan = (t1 - t0).coerceAtLeast(1L).toFloat()
        fun draw(series: List<Pair<Long, Double>>, color: Color, width: Float) {
            if (series.size < 2) return
            val lo = series.minOf { it.second }
            val hi = series.maxOf { it.second }
            val span = (hi - lo).takeIf { it > 1e-9 } ?: 1.0
            val path = Path()
            series.forEachIndexed { i, (t, v) ->
                val x = (t - t0) / tSpan * size.width
                val y = size.height - ((v - lo) / span).toFloat() * size.height
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        // grid
        for (i in 1..3) {
            val y = size.height * i / 4f
            drawLine(Palette.Outline.copy(alpha = 0.5f), Offset(0f, y), Offset(size.width, y), 1f)
        }
        draw(b, colorB, 2.dp.toPx())
        draw(a, colorA, 3.dp.toPx())
    }
}

/** Raw bytes as cells: letter, hex, decimal; recently changed bytes glow. */
@Composable
fun ByteCells(
    bytes: IntArray,
    modifier: Modifier = Modifier,
    changedAt: LongArray? = null,
    min: IntArray? = null,
    max: IntArray? = null,
    now: Long = System.currentTimeMillis(),
    /** Only these byte positions (null = all). */
    indices: List<Int>? = null,
    /** Label cells 0, 1, 2 … and wrap into rows (long blocks) instead of A, B, C … in one scrolling row. */
    numbered: Boolean = false,
) {
    val cells: @Composable () -> Unit = {
        (indices ?: bytes.indices.toList()).forEach { i ->
            val b = bytes.getOrNull(i) ?: return@forEach
            val recent = changedAt != null && i < changedAt.size && changedAt[i] > 0 && now - changedAt[i] < 1_500
            val constant = min != null && max != null && i < min.size && min[i] == max[i]
            val bg = when {
                recent -> Palette.Accent.copy(alpha = 0.25f)
                constant -> Palette.Surface
                else -> Palette.CardHigh
            }
            Column(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(bg)
                    .border(1.dp, if (recent) Palette.Accent else Palette.Outline.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                    .widthIn(min = 54.dp)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(if (numbered) "$i" else ('A' + i).toString(), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                Text(
                    String.format(Locale.ROOT, "%02X", b),
                    fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 22.sp,
                    color = if (constant) Palette.TextDim else Palette.Text,
                )
                Text("$b", style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                if (min != null && max != null && i < min.size && !constant) {
                    Text("${min[i]}–${max[i]}", style = MaterialTheme.typography.labelSmall, color = Palette.TextFaint)
                }
            }
        }
    }
    if (numbered) {
        androidx.compose.foundation.layout.FlowRow(
            modifier,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { cells() }
    } else {
        Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { cells() }
    }
}

@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Column(modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Palette.Text)
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyLarge, color = Palette.TextDim)
        action?.let {
            Spacer(Modifier.height(20.dp))
            it()
        }
    }
}

fun formatValue(v: Double?, decimals: Int): String =
    if (v == null) "—" else String.format(Locale.ROOT, "%.${decimals}f", v)

fun formatDuration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
    else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}


/** The phone's currency symbol (€ when unknown). */
fun currencySymbol(): String = runCatching { java.util.Currency.getInstance(java.util.Locale.getDefault()).symbol }.getOrDefault("€")

/** An amount of money in the phone's currency, e.g. "€ 3.12". */
fun money(amount: Double): String = currencySymbol() + " " + String.format(java.util.Locale.ROOT, "%.2f", amount)
