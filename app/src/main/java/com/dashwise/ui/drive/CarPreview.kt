package com.dashwise.ui.drive

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.dashwise.auto.DashRenderer
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import com.dashwise.auto.GaugeArt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.dashwise.R
import com.dashwise.auto.CarScreenModel
import com.dashwise.auto.StatusScreen
import com.dashwise.i18n.t

/*
 * A picture of the main car screen, drawn on the phone from the same items the car gets
 * (CarScreenModel). Sizes follow what Android Auto showed on an 800 × 480 head unit (DHU); real cars
 * lay the screen out themselves, so this is a close look, not a pixel copy.
 */

private val CarBackground = Color(0xFF202124)
private val CarText = Color(0xFFE8EAED)
private val CarTextDim = Color(0xFFBDC1C6)
private val CarDivider = Color(0xFF3C4043)
private val CarOutline = Color(0xFF9AA0A6)
private val CarPillFill = Color(0xFF2B2F34)

private fun tintColor(t: CarScreenModel.Tint): Color = when (t) {
    CarScreenModel.Tint.GREEN -> Color(0xFF6DD58C)
    CarScreenModel.Tint.YELLOW -> Color(0xFFFDD663)
    CarScreenModel.Tint.RED -> Color(0xFFF28B82)
    CarScreenModel.Tint.BLUE -> Color(0xFF8AB4F8)
    CarScreenModel.Tint.GREY -> Color(0xFF7A828C)
    CarScreenModel.Tint.DEFAULT -> CarText
}

/** Scales the car's 800-pixel-wide layout to the width available on the phone. */
private class CarScale(private val factor: Float, private val density: androidx.compose.ui.unit.Density) {
    fun d(px: Int): Dp = (px * factor).dp
    fun sp(px: Int): TextUnit = with(density) { (px * factor).dp.toSp() } // ignores the phone's font size, like a picture
}

@Composable
internal fun CarScreenPreview(shown: StatusScreen.Shown.Live, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            // Tiles: the car's screen shape. List: all rows (the car scrolls, a preview can't).
            .then(if (shown.list) Modifier else Modifier.aspectRatio(800f / 440f))
            .clip(RoundedCornerShape(14.dp))
            .background(CarBackground)
            .semantics { contentDescription = t("Preview of the car screen") },
    ) {
        val s = CarScale(maxWidth.value / 800f, density)
        Column {
            CarHeader(s, shown.logging)
            if (shown.list) CarList(s, shown) else CarGrid(s, shown)
        }
    }
}

@Composable
private fun CarHeader(s: CarScale, logging: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().height(s.d(96)).padding(horizontal = s.d(16)),
    ) {
        Box(
            Modifier.size(s.d(52)).clip(CircleShape).background(colorResource(R.color.launcher_background)),
            contentAlignment = Alignment.Center,
        ) {
            Image(painterResource(R.drawable.ic_launcher_foreground), null, Modifier.size(s.d(52)).scale(1.4f))
        }
        Spacer(Modifier.width(s.d(24)))
        Text(
            if (logging) t("DashWise · logging") else t("DashWise"),
            color = CarText, fontSize = s.sp(28), lineHeight = s.sp(35), modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        CarPill(s, t("Dashboard"))
        Spacer(Modifier.width(s.d(16)))
        CarPill(s, t("More"))
    }
}

@Composable
private fun CarPill(s: CarScale, label: String, height: Int = 62, filled: Boolean = false) {
    val shape = RoundedCornerShape(s.d(height / 2))
    Box(
        Modifier
            .height(s.d(height))
            .then(if (filled) Modifier.clip(shape).background(CarPillFill) else Modifier.border(s.d(2), CarOutline, shape))
            .padding(horizontal = s.d(height * 26 / 62)),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = CarText, fontSize = s.sp(height * 23 / 62), lineHeight = s.sp(height * 29 / 62), maxLines = 1)
    }
}

/**
 * The full-screen dashboard ("DashWise Dash"), drawn by the same code as on the car display
 * ([DashRenderer]) in the space Android Auto left for it on the DHU, below its own buttons.
 * [model] is read while drawing, so a new frame redraws the picture and nothing else. [onSlot] gets
 * the tapped gauge or value (see DashModel's slots).
 */
@Composable
internal fun DashboardPreview(model: () -> DashRenderer.Model, logging: Boolean, onSlot: ((Int) -> Unit)?, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val tap by rememberUpdatedState(onSlot)
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .aspectRatio(800f / 484f)
            .clip(RoundedCornerShape(14.dp))
            .semantics { contentDescription = t("Preview of the dashboard") },
    ) {
        val s = CarScale(maxWidth.value / 800f, density)
        fun area(width: Float) = (width / 800f).let { f -> RectF(10f * f, 70f * f, 790f * f, 474f * f) }
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { p -> DashRenderer.slotAt(p.x, p.y, area(size.width.toFloat()))?.let { tap?.invoke(it) } }
            },
        ) {
            val m = model()
            clipRect {
                drawIntoCanvas { DashRenderer.draw(it.nativeCanvas, size.width.toInt(), size.height.toInt(), area(size.width), m) }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(s.d(12)),
            modifier = Modifier.align(Alignment.TopEnd).padding(top = s.d(14), end = s.d(14)),
        ) {
            CarPill(s, t("Tiles"), 48, filled = true)
            CarPill(s, if (logging) t("Stop log") else t("Log"), 48, filled = true)
            CarPill(s, t("Codes"), 48, filled = true)
        }
    }
}

/**
 * A: Android Auto's grid: gauge picture, name, status word. Five tiles per row, as on the DHU at
 * 1024 × 800 and the user's Pioneer unit. The tile size only changes the picture and the row height
 * (measured on the DHU, 2026-12-16: the text and the tiles per row stay the same); rows that don't
 * fit are cut off here, the car scrolls them.
 */
@Composable
private fun CarGrid(s: CarScale, shown: StatusScreen.Shown.Live) {
    val items = CarScreenModel.gridItems(shown)
    val perRow = 5
    val (rowHeight, iconSize) = when (shown.tileSize) {
        2 -> 270 to 150
        1 -> 190 to 80
        else -> 170 to 64
    }
    Column(Modifier.padding(horizontal = s.d(8))) {
        items.chunked(perRow).forEach { row ->
            Row(Modifier.fillMaxWidth().height(s.d(rowHeight))) {
                row.forEach { item ->
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.weight(1f).padding(top = s.d(14)),
                    ) {
                        val tint = ColorFilter.tint(tintColor(item.tint))
                        val gauge = item.gauge
                        if (gauge != null) {
                            val bmp = remember(gauge, shown.tileSize) { GaugeArt.draw(gauge, GaugeArt.sizeFor(shown.tileSize)).asImageBitmap() }
                            Image(bmp, null, Modifier.size(s.d(iconSize)), colorFilter = tint)
                        } else {
                            Image(painterResource(item.icon), null, Modifier.size(s.d(iconSize)), colorFilter = tint)
                        }
                        Spacer(Modifier.height(s.d(14)))
                        Text(item.title, color = CarText, fontSize = s.sp(22), lineHeight = s.sp(28), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        Text(item.text, color = CarTextDim, fontSize = s.sp(20), lineHeight = s.sp(25), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    }
                }
                repeat(perRow - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** B: the status list with its fixed section names, all rows (the car shows the first ones and scrolls). */
@Composable
private fun CarList(s: CarScale, shown: StatusScreen.Shown.Live) {
    val items = CarScreenModel.listItems(shown)
    Column(Modifier.padding(start = s.d(16), end = s.d(16), bottom = s.d(12))) {
        CarScreenModel.sectionNames.forEachIndexed { index, name ->
            val rows = items.filter { it.section == index }
            if (rows.isEmpty()) return@forEachIndexed
            Text(name, color = CarText, fontSize = s.sp(22), lineHeight = s.sp(28), fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = s.d(8), top = s.d(6), bottom = s.d(10)))
            rows.forEachIndexed { i, item ->
                if (i > 0) Box(Modifier.fillMaxWidth().height(s.d(1)).background(CarDivider))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(s.d(88))) {
                    Spacer(Modifier.width(s.d(24)))
                    Image(painterResource(item.icon), null, Modifier.size(s.d(32)), colorFilter = ColorFilter.tint(tintColor(item.tint)))
                    Spacer(Modifier.width(s.d(32)))
                    Column(verticalArrangement = Arrangement.Center) {
                        Text(item.title, color = CarText, fontSize = s.sp(24), lineHeight = s.sp(30), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            buildAnnotatedString {
                                append(item.text)
                                item.status?.let { word ->
                                    append(" · ")
                                    withStyle(SpanStyle(color = tintColor(item.statusTint))) { append(word) }
                                }
                            },
                            color = CarTextDim, fontSize = s.sp(21), lineHeight = s.sp(26), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
