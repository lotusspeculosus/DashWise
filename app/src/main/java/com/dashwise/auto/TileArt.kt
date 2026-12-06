package com.dashwise.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.createBitmap

/**
 * Android Auto only allows fixed templates for this kind of app, but a grid tile's image may be any
 * bitmap. These draw the "instrument" look: a dark dial with a coloured arc, the value in the middle.
 * Everything has its own dark background, so it reads the same in the car's day and night modes.
 */
object TileArt {
    const val SIZE = 256

    val ACCENT = Color.rgb(0x3C, 0xC8, 0xFF)
    val OK = Color.rgb(0x34, 0xD3, 0x99)
    val WARN = Color.rgb(0xFF, 0x9F, 0x43)
    val ALARM = Color.rgb(0xFF, 0x5A, 0x5F)
    private val DIM = Color.rgb(0x8D, 0x9B, 0xAD)
    private val TRACK = Color.rgb(0x2A, 0x37, 0x47)

    /** null = no limits (accent), else 0 = fine … 1 = alarm. */
    fun severityColor(s: Float?): Int = when {
        s == null -> ACCENT
        s < 0.34f -> OK
        s < 0.67f -> WARN
        else -> ALARM
    }

    // ---- dashboard cards (same look as the phone's Live screen) -------------------------------

    enum class CardStyle { ROUND, BAR, NUMBER }

    /** Everything one card shows. [fraction] 0…1 fills the arc/bar; [history] draws the mini graph. */
    class Card(
        val style: CardStyle,
        val label: String,
        val value: String,
        val unit: String,
        val color: Int,
        val fraction: Float? = null,
        val history: List<Float> = emptyList(),
        val topRight: String? = null,
        val bottom: String? = null,
        val rangeLo: String? = null,
        val rangeHi: String? = null,
        val warning: Boolean = false,
    )

    private const val CW = 400
    private const val CH = 400
    private val CARD_BG = Color.rgb(0x16, 0x1F, 0x2A)
    private val CARD_WARN_BG = Color.rgb(0x26, 0x1C, 0x15)
    private val CARD_LINE = Color.rgb(0x2A, 0x37, 0x47)
    private val TEXT = Color.rgb(0xE8, 0xEE, 0xF5)

    private fun paint(color: Int, size: Float = 0f, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            textAlign = align
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    /** Shrinks [p] until [s] fits in [max] pixels. */
    private fun fit(p: Paint, s: String, max: Float): Paint {
        val w = p.measureText(s)
        if (w > max) p.textSize *= max / w
        return p
    }

    fun card(d: Card): Bitmap {
        val bmp = createBitmap(CW, CH)
        val c = Canvas(bmp)
        val r = RectF(3f, 3f, CW - 3f, CH - 3f)
        val corner = 34f
        c.drawRoundRect(r, corner, corner, paint(if (d.warning) CARD_WARN_BG else CARD_BG))
        c.drawRoundRect(r, corner, corner, paint(if (d.warning) WARN else CARD_LINE).apply { style = Paint.Style.STROKE; strokeWidth = if (d.warning) 4f else 3f })

        val pad = 30f
        // Header: name left, extra info right.
        val labelColor = if (d.warning) WARN else DIM
        val right = d.topRight
        val rightPaint = paint(labelColor, 26f, align = Paint.Align.RIGHT)
        val rightW = if (right != null) fit(rightPaint, right, CW * 0.42f).measureText(right) else 0f
        val labelPaint = fit(paint(labelColor, 30f), d.label, CW - 2 * pad - rightW - 12f)
        c.drawText(d.label, pad, 62f, labelPaint)
        if (right != null) c.drawText(right, CW - pad, 62f, rightPaint)

        when (d.style) {
            CardStyle.ROUND -> {
                val cx = CW / 2f
                val cy = 205f
                val rad = 108f
                val oval = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
                c.drawArc(oval, 135f, 270f, false, paint(TRACK).apply { style = Paint.Style.STROKE; strokeWidth = 20f; strokeCap = Paint.Cap.ROUND })
                val f = d.fraction
                if (f != null && f > 0.005f) {
                    c.drawArc(oval, 135f, 270f * f.coerceIn(0f, 1f), false, paint(d.color).apply { style = Paint.Style.STROKE; strokeWidth = 20f; strokeCap = Paint.Cap.ROUND })
                }
                c.drawText(d.value, cx, cy + 22f, fit(paint(TEXT, 68f, bold = true, align = Paint.Align.CENTER), d.value, rad * 1.6f))
                if (d.unit.isNotEmpty()) c.drawText(d.unit, cx, cy + 66f, paint(DIM, 30f, align = Paint.Align.CENTER))
            }
            CardStyle.NUMBER, CardStyle.BAR -> {
                // Big coloured number with its unit.
                val numPaint = fit(paint(d.color, 118f, bold = true), d.value, CW * 0.66f)
                c.drawText(d.value, pad, 215f, numPaint)
                if (d.unit.isNotEmpty()) {
                    c.drawText(d.unit, pad + numPaint.measureText(d.value) + 10f, 215f, paint(DIM, 34f))
                }
                if (d.style == CardStyle.BAR) {
                    // Progress bar with range labels underneath.
                    val top = 278f
                    val bar = RectF(pad, top, CW - pad, top + 20f)
                    c.drawRoundRect(bar, 10f, 10f, paint(TRACK))
                    val f = (d.fraction ?: 0f).coerceIn(0f, 1f)
                    if (f > 0.01f) c.drawRoundRect(RectF(pad, top, pad + (CW - 2 * pad) * f, top + 20f), 10f, 10f, paint(d.color))
                    d.rangeLo?.let { c.drawText(it, pad, top + 58f, paint(DIM, 24f)) }
                    d.rangeHi?.let { c.drawText(it, CW - pad, top + 58f, paint(DIM, 24f, align = Paint.Align.RIGHT)) }
                } else {
                    sparkline(c, d.history, d.color, RectF(pad, 250f, CW - pad, 318f))
                }
            }
        }
        // Footer: min–max, average, status …
        d.bottom?.let {
            val p = fit(paint(DIM, 25f, align = if (d.style == CardStyle.ROUND) Paint.Align.CENTER else Paint.Align.LEFT), it, CW - 2 * pad)
            c.drawText(it, if (d.style == CardStyle.ROUND) CW / 2f else pad, CH - 30f, p)
        }
        return bmp
    }

    private fun sparkline(c: Canvas, values: List<Float>, color: Int, box: RectF) {
        val v = values.takeLast(40)
        if (v.size < 2) return
        val lo = v.min()
        val hi = v.max().let { if (it - lo < 1e-3f) lo + 1f else it }
        val path = Path()
        v.forEachIndexed { i, x ->
            val px = box.left + box.width() * i / (v.size - 1)
            val py = box.bottom - box.height() * (x - lo) / (hi - lo)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        c.drawPath(path, paint(color).apply { style = Paint.Style.STROKE; strokeWidth = 5f; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND })
    }

    private fun base(): Pair<Bitmap, Canvas> {
        val bmp = createBitmap(SIZE, SIZE)
        val c = Canvas(bmp)
        val r = SIZE / 2f
        // Dial face: dark radial gradient with a thin rim.
        c.drawCircle(r, r, r - 2, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(r, r * 0.8f, r, Color.rgb(0x22, 0x2E, 0x3D), Color.rgb(0x0E, 0x14, 0x1C), Shader.TileMode.CLAMP)
        })
        c.drawCircle(r, r, r - 3, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.argb(90, 255, 255, 255)
        })
        return bmp to c
    }

    private fun text(c: Canvas, s: String, y: Float, size: Float, color: Int, bold: Boolean = true) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
            textSize = size
        }
        // Shrink long values so they always fit inside the dial.
        val max = SIZE * 0.70f
        val w = p.measureText(s)
        if (w > max) p.textSize = size * max / w
        c.drawText(s, SIZE / 2f, y, p)
    }

    /** A gauge: 270° arc filled to [fraction] in [color], big [value] and small [unit]. */
    fun gauge(fraction: Float?, color: Int, value: String, unit: String): Bitmap {
        val (bmp, c) = base()
        val inset = 30f
        val oval = RectF(inset, inset, SIZE - inset, SIZE - inset)
        val stroke = 22f
        c.drawArc(oval, 135f, 270f, false, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND; this.color = TRACK
        })
        if (fraction != null && fraction > 0.005f) {
            val sweep = 270f * fraction.coerceIn(0f, 1f)
            // Soft glow under the arc, then the arc itself with a light-to-full gradient.
            c.drawArc(oval, 135f, sweep, false, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = stroke + 14; strokeCap = Paint.Cap.ROUND
                this.color = Color.argb(60, Color.red(color), Color.green(color), Color.blue(color))
            })
            c.drawArc(oval, 135f, sweep, false, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
                shader = LinearGradient(0f, SIZE.toFloat(), SIZE.toFloat(), 0f,
                    Color.argb(170, Color.red(color), Color.green(color), Color.blue(color)), color, Shader.TileMode.CLAMP)
            })
        }
        text(c, value, SIZE * 0.56f, 70f, Color.WHITE)
        if (unit.isNotEmpty()) text(c, unit, SIZE * 0.74f, 34f, color, bold = false)
        return bmp
    }

    /** Trip: distance in the middle and a small route line underneath. */
    fun trip(distance: String, time: String): Bitmap {
        val (bmp, c) = base()
        val path = Path().apply {
            moveTo(SIZE * 0.24f, SIZE * 0.80f)
            cubicTo(SIZE * 0.40f, SIZE * 0.66f, SIZE * 0.55f, SIZE * 0.92f, SIZE * 0.76f, SIZE * 0.74f)
        }
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 8f; strokeCap = Paint.Cap.ROUND; color = ACCENT
        })
        c.drawCircle(SIZE * 0.24f, SIZE * 0.80f, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT })
        c.drawCircle(SIZE * 0.76f, SIZE * 0.74f, 10f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        text(c, distance, SIZE * 0.47f, 66f, Color.WHITE)
        text(c, time, SIZE * 0.62f, 30f, DIM, bold = false)
        return bmp
    }

    /** Car check: a full ring in green/orange/red with a tick, "!" or "…". */
    fun check(state: String, color: Int): Bitmap {
        val (bmp, c) = base()
        val inset = 34f
        c.drawArc(RectF(inset, inset, SIZE - inset, SIZE - inset), 0f, 360f, false, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 16f; this.color = color
        })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 20f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; this.color = color
        }
        when (state) {
            "OK" -> c.drawPath(Path().apply {
                moveTo(SIZE * 0.33f, SIZE * 0.52f); lineTo(SIZE * 0.45f, SIZE * 0.64f); lineTo(SIZE * 0.68f, SIZE * 0.38f)
            }, p)
            "!" -> {
                c.drawLine(SIZE / 2f, SIZE * 0.32f, SIZE / 2f, SIZE * 0.56f, p)
                c.drawPoint(SIZE / 2f, SIZE * 0.68f, p)
            }
            else -> text(c, "…", SIZE * 0.58f, 80f, color)
        }
        return bmp
    }
}
