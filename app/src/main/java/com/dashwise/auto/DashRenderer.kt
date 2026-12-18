package com.dashwise.auto

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/**
 * Draws the full-screen dashboard (design "E": shift strip, a big gauge with ticks and a peak mark
 * between two rings, four values; by default rpm, boost and speed) onto the car's drawing surface. Laid out on a 1024 × 600
 * grid and scaled to whatever part of the screen Android Auto gives us. Pure drawing: the values
 * come in [Model], already formatted in the user's units.
 */
object DashRenderer {

    /** One ring or the boost gauge. [fraction] 0…1 of the range (null = no value), [zero] where 0 sits. */
    data class Gauge(
        val label: String,
        val text: String,
        val unit: String,
        val fraction: Float?,
        val zero: Float = 0f,
        /** 0 none, 1 ok, 2 warning, 3 alarm (see bucket()). */
        val bucket: Int = 0,
        /** Shows four or more characters at its highest: smaller digits. */
        val long: Boolean = false,
    )

    /** A tick on the big gauge: where (0…1), long or short, red (past the warning limit), label. */
    data class Tick(val at: Float, val major: Boolean, val hot: Boolean, val label: String?)

    data class Cell(val label: String, val value: String, val unit: String, val bucket: Int)

    data class Model(
        val left: Gauge,
        val big: Gauge,
        val right: Gauge,
        val ticks: List<Tick>,
        /** Highest value of the big gauge since the dashboard opened, 0…1, and its text ("peak 1.02"). */
        val peak: Float?,
        val peakText: String,
        val cells: List<Cell>,
        /** Rpm 0…1 of the rev range for the shift strip. */
        val shift: Float?,
        val live: Boolean,
        /** Not connected / ECU not answering: drawn over a dimmed dashboard. */
        val overlay: Pair<String, String>? = null,
    )

    /** Design grid: at least this wide (wider screens spread out) and exactly this high. */
    const val W = 1024f
    const val H = 500f
    /** Wider than this and the dashboard stays centred instead of spreading further. */
    private const val MAX_W = 1400f

    private val BG = Color.rgb(0x0B, 0x0D, 0x10)
    private val TEXT = Color.rgb(0xED, 0xF1, 0xF5)
    private val DIM = Color.rgb(0x8A, 0x94, 0xA0)
    private val HAIR = Color.rgb(0x1E, 0x23, 0x2A)
    private val MINOR = Color.rgb(0x3A, 0x42, 0x4D)
    private val GREEN = Color.rgb(0x6D, 0xD5, 0x8C)
    private val YELLOW = Color.rgb(0xFD, 0xD6, 0x63)
    private val RED = Color.rgb(0xF2, 0x8B, 0x82)
    private val BLUE = Color.rgb(0x8A, 0xB4, 0xF8)

    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        fontFeatureSettings = "tnum"
    }

    fun colorOf(bucket: Int, normal: Int = TEXT): Int = when (bucket) {
        2 -> YELLOW
        3 -> RED
        else -> normal
    }

    /** Blue for a cold engine (warm-up), used by the caller for the bottom cells. */
    const val COLD = 4

    @Synchronized
    fun draw(canvas: Canvas, surfaceW: Int, surfaceH: Int, area: RectF, m: Model) {
        canvas.drawColor(BG)
        // Fill the height, use the width: gauges and the value row spread out on wide car screens.
        val scale = minOf(area.width() / W, area.height() / H)
        val wv = minOf(area.width() / scale, MAX_W)
        val hv = area.height() / scale
        canvas.save()
        canvas.translate(area.centerX() - wv * scale / 2f, area.top + (hv - H) / 2f * scale)
        canvas.scale(scale, scale)
        drawDash(canvas, m, wv)
        canvas.restore()
        m.overlay?.let { (title, body) -> drawOverlay(canvas, surfaceW, surfaceH, area, title, body) }
    }

    /**
     * Which slot of the dashboard is at ([x], [y]): 0 left, 1 big, 2 right gauge, 3…6 the values
     * (the order of DashModel's slots), or null. Same layout as [draw]; for tapping the preview.
     */
    fun slotAt(x: Float, y: Float, area: RectF): Int? {
        if (!area.contains(x, y)) return null
        val scale = minOf(area.width() / W, area.height() / H)
        val wv = minOf(area.width() / scale, MAX_W)
        val dx = (x - (area.centerX() - wv * scale / 2f)) / scale
        val dy = (y - area.top) / scale - (area.height() / scale - H) / 2f
        if (dx !in 0f..wv) return null
        return if (dy < 390f) (dx / (wv / 3f)).toInt().coerceIn(0, 2)
        else 3 + ((dx - 40f) / ((wv - 80f) / 4f)).toInt().coerceIn(0, 3)
    }

    private fun label(c: Canvas, s: String, x: Float, y: Float, max: Float) {
        text.typeface = regular
        text.textSize = 12f
        text.letterSpacing = 0.12f
        text.color = DIM
        c.drawText(fit(s.uppercase(), max), x, y, text)
        text.letterSpacing = 0f
    }

    /** Shift strip: 24 segments between [x0] and [x1]. */
    private fun shiftStrip(c: Canvas, m: Model, x0: Float, x1: Float) {
        val n = 24
        val gap = 4f
        val segW = (x1 - x0 - gap * (n - 1)) / n
        val lit = ((m.shift ?: 0f) * n).toInt()
        for (i in 0 until n) {
            val base = if (i < 17) TEXT else if (i < 21) YELLOW else RED
            fill.color = if (i < lit) base else HAIR
            val x = x0 + i * (segW + gap)
            c.drawRect(x, 12f, x + segW, 18f, fill)
        }
    }

    private fun drawDash(c: Canvas, m: Model, w: Float) {
        shiftStrip(c, m, 40f, w - 40f)

        val cy = 218f
        val left = maxOf(150f, w * 0.16f)
        val right = w - left
        ring(c, left, cy, 104f, 4f, m.left, if (m.left.long) 46f else 54f)
        label(c, m.left.label, left, cy + 128f, 250f)
        ring(c, right, cy, 104f, 4f, m.right, if (m.right.long) 46f else 54f)
        label(c, m.right.label, right, cy + 128f, 250f)
        big(c, w / 2f, cy, m)

        // Four values between two hairlines.
        val top = 428f
        val bottom = 482f
        fill.color = HAIR
        c.drawRect(40f, top, w - 40f, top + 1f, fill)
        c.drawRect(40f, bottom, w - 40f, bottom + 1f, fill)
        val cellW = (w - 80f) / 4f
        m.cells.take(4).forEachIndexed { i, cell ->
            val x0 = 40f + i * cellW
            if (i > 0) c.drawRect(x0, top + 1f, x0 + 1f, bottom, fill)
            cell(c, cell, x0, top, cellW)
        }
    }

    /** One value cell: label left, value + unit right, baseline about 35 below [top]. */
    private fun cell(c: Canvas, cell: Cell, x0: Float, top: Float, cellW: Float) {
        run {
            text.textAlign = Paint.Align.LEFT
            text.typeface = regular
            text.textSize = 14f
            text.color = DIM
            c.drawText(fit(cell.label, cellW * 0.48f), x0 + 16f, top + 33f, text)
            text.textAlign = Paint.Align.RIGHT
            text.typeface = medium
            text.textSize = 24f
            text.color = if (cell.bucket == COLD) BLUE else colorOf(cell.bucket)
            val unitW = if (cell.unit.isEmpty()) 0f else run {
                text.textSize = 13f
                text.typeface = regular
                text.measureText(cell.unit) + 5f
            }
            if (cell.unit.isNotEmpty()) {
                text.color = DIM
                c.drawText(cell.unit, x0 + cellW - 16f, top + 34f, text)
            }
            text.typeface = medium
            text.textSize = 24f
            text.color = if (cell.bucket == COLD) BLUE else colorOf(cell.bucket)
            c.drawText(cell.value, x0 + cellW - 16f - unitW, top + 35f, text)
            text.textAlign = Paint.Align.CENTER
            fill.color = HAIR
        }
    }

    /** Shortens [s] with "…" until it is at most [max] wide in the current text paint. */
    private fun fit(s: String, max: Float): String {
        if (text.measureText(s) <= max) return s
        var t = s
        while (t.length > 1 && text.measureText("$t…") > max) t = t.dropLast(1)
        return "$t…"
    }

    private fun arcOval(cx: Float, cy: Float, r: Float) = RectF(cx - r, cy - r, cx + r, cy + r)

    private fun ring(c: Canvas, cx: Float, cy: Float, r: Float, w: Float, g: Gauge, size: Float) {
        val oval = arcOval(cx, cy, r)
        stroke.strokeWidth = w
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.color = HAIR
        c.drawArc(oval, 135f, 270f, false, stroke)
        val color = colorOf(g.bucket)
        g.fraction?.let { f ->
            val a = 135f + 270f * g.zero
            val b = 135f + 270f * f.coerceIn(0f, 1f)
            stroke.color = color
            c.drawArc(oval, minOf(a, b), maxOf(0.6f, kotlin.math.abs(b - a)), false, stroke)
        }
        text.typeface = medium
        text.color = color
        text.textSize = size
        while (text.textSize > 20f && text.measureText(g.text) > r * 1.7f) text.textSize -= 2f
        c.drawText(g.text, cx, cy + text.textSize * 0.3f, text)
        text.typeface = regular
        text.textSize = 14f
        text.color = DIM
        c.drawText(g.unit, cx, cy + size * 0.3f + 26f, text)
    }

    private fun big(c: Canvas, cx: Float, cy: Float, m: Model) {
        val g = m.big
        val r = 130f
        val oval = arcOval(cx, cy, r)
        fun pt(at: Float, rr: Float): Pair<Float, Float> {
            val a = Math.toRadians((135.0 + 270.0 * at)).toFloat()
            return (cx + rr * kotlin.math.cos(a)) to (cy + rr * kotlin.math.sin(a))
        }
        // Ticks outside the ring, red past the warning limit; labels further out.
        for (t in m.ticks) {
            val (x1, y1) = pt(t.at, r + 11f)
            val (x2, y2) = pt(t.at, r + if (t.major) 24f else 17f)
            stroke.strokeWidth = if (t.major) 2f else 1f
            stroke.color = if (t.hot) RED else if (t.major) DIM else MINOR
            c.drawLine(x1, y1, x2, y2, stroke)
            t.label?.let { l ->
                val (lx, ly) = pt(t.at, r + 40f)
                text.typeface = regular
                text.textSize = 14f
                text.color = DIM
                c.drawText(l, lx, ly + 5f, text)
            }
        }
        stroke.strokeWidth = 6f
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.color = HAIR
        c.drawArc(oval, 135f, 270f, false, stroke)
        val color = colorOf(g.bucket, GREEN)
        g.fraction?.let { f ->
            val a = 135f + 270f * g.zero
            val b = 135f + 270f * f.coerceIn(0f, 1f)
            stroke.color = color
            c.drawArc(oval, minOf(a, b), maxOf(0.6f, kotlin.math.abs(b - a)), false, stroke)
        }
        m.peak?.let { p ->
            val (x1, y1) = pt(p, r - 8f)
            val (x2, y2) = pt(p, r + 8f)
            stroke.strokeWidth = 3f
            stroke.color = YELLOW
            c.drawLine(x1, y1, x2, y2, stroke)
        }
        label(c, if (g.unit.isEmpty()) g.label else g.label + " · " + g.unit, cx, cy - 46f, 215f)
        text.typeface = medium
        text.color = if (g.fraction == null) DIM else color
        text.textSize = 76f
        while (text.textSize > 30f && text.measureText(g.text) > 236f) text.textSize -= 2f
        c.drawText(g.text, cx, cy + 26f, text)
        text.typeface = regular
        text.textSize = 14f
        text.color = DIM
        c.drawText(m.peakText, cx, cy + 58f, text)
    }

    private fun drawOverlay(c: Canvas, w: Int, h: Int, area: RectF, title: String, body: String) {
        fill.color = Color.argb(0xD8, 0x0B, 0x0D, 0x10)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), fill)
        val scale = minOf(area.width() / W, area.height() / H)
        text.typeface = medium
        text.color = TEXT
        text.textSize = 34f * scale
        c.drawText(title, area.centerX(), area.centerY() - 8f * scale, text)
        text.typeface = regular
        text.color = DIM
        text.textSize = 18f * scale
        c.drawText(body, area.centerX(), area.centerY() + 30f * scale, text)
    }
}
