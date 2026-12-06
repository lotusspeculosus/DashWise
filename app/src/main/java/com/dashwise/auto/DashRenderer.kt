package com.dashwise.auto

import com.dashwise.i18n.t

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.dashwise.auto.TileArt.Card
import com.dashwise.auto.TileArt.CardStyle
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the full-screen Android Auto dashboard straight onto the car's display surface (no
 * templates). The same code renders the preview images, so what you see in a preview is exactly
 * what the car shows. Every size is derived from the area it gets, so it fits any head unit.
 */
object DashRenderer {

    /** The dashboard designs. [cards] = how many cards the design uses. */
    enum class Style(val title: String, val cards: Int) {
        GRID("Cards", 8),
        COCKPIT("Cockpit", 8),
        BIG(t("Big numbers"), 6),
        SPORT("Sport", 6),
    }

    /** Shown across the dashboard when there is no live data (adapter off, engine off …). */
    class Overlay(val title: String, val text: String)

    val BG = Color.rgb(0x0B, 0x0F, 0x14)
    private val BLACK = Color.rgb(0x02, 0x03, 0x05)
    private val CARD_BG = Color.rgb(0x16, 0x1F, 0x2A)
    private val CARD_WARN_BG = Color.rgb(0x26, 0x1C, 0x15)
    private val CARD_ALARM_BG = Color.rgb(0x2A, 0x14, 0x17)
    private val LINE = Color.rgb(0x2A, 0x37, 0x47)
    private val TRACK = Color.rgb(0x22, 0x2D, 0x3A)
    private val TEXT = Color.rgb(0xE8, 0xEE, 0xF5)
    private val DIM = Color.rgb(0x8D, 0x9B, 0xAD)
    private val FAINT = Color.rgb(0x55, 0x63, 0x74)

    fun draw(c: Canvas, area: RectF, style: Style, cards: List<Card>, overlay: Overlay? = null, nowMs: Long = System.currentTimeMillis()) {
        c.drawColor(if (style == Style.BIG) BLACK else BG)
        val r = RectF(area)
        when (style) {
            Style.GRID -> grid(c, r, cards)
            Style.COCKPIT -> cockpit(c, r, cards)
            Style.BIG -> big(c, r, cards)
            Style.SPORT -> sport(c, r, cards, nowMs)
        }
        overlay?.let { drawOverlay(c, r, it) }
    }

    /**
     * Approximation of the classic template grid (full screen off), for the preview in Settings:
     * Android Auto lays it out itself (header, square cards with a state line, scrolls when full).
     */
    fun drawClassic(c: Canvas, area: RectF, tiles: List<Pair<Card, String>>) {
        c.drawColor(Color.rgb(0x20, 0x21, 0x24))
        val h = area.height()
        val headH = h * 0.2f
        val pad = h * 0.03f
        // header: app icon, title, two pill buttons
        val iconR = headH * 0.3f
        c.drawCircle(area.left + pad + iconR, area.top + headH / 2, iconR, paint(Color.rgb(0x0B, 0x0F, 0x14)))
        c.drawArc(RectF(area.left + pad + iconR * 0.4f, area.top + headH / 2 - iconR * 0.6f, area.left + pad + iconR * 1.6f, area.top + headH / 2 + iconR * 0.6f),
            150f, 240f, false, paint(TileArt.ACCENT).apply { style = Paint.Style.STROKE; strokeWidth = iconR * 0.18f; strokeCap = Paint.Cap.ROUND })
        c.drawText("DashWise", area.left + pad * 2 + iconR * 2, area.top + headH * 0.62f, paint(TEXT, headH * 0.32f))
        var x = area.right - pad
        for (label in listOf("Trip", "Codes")) {
            val p = paint(TEXT, headH * 0.26f, align = Paint.Align.CENTER)
            val w = p.measureText(label) + headH * 0.6f
            val r = RectF(x - w, area.top + headH * 0.2f, x, area.top + headH * 0.8f)
            c.drawRoundRect(r, r.height(), r.height(), paint(LINE).apply { style = Paint.Style.STROKE; strokeWidth = 2f })
            c.drawText(label, r.centerX(), r.centerY() + headH * 0.09f, p)
            x -= w + pad
        }
        // cards: 4 per row on a standard screen, 6 on a wide one; the rest scrolls (cut off here, like in the car)
        val cols = if (area.width() / h >= 2.4f) 6 else 4
        val gap = pad
        val cw = (area.width() - gap * (cols + 1)) / cols
        val labelH = cw * 0.28f
        tiles.forEachIndexed { i, (card, state) ->
            val col = i % cols
            val row = i / cols
            val left = area.left + gap + col * (cw + gap)
            val top = area.top + headH + row * (cw + labelH + gap)
            if (top > area.bottom) return@forEachIndexed
            drawCard(c, RectF(left, top, left + cw, top + cw), card)
            c.drawText(state, left + cw / 2, top + cw + labelH * 0.7f, fit(paint(TEXT, labelH * 0.55f, align = Paint.Align.CENTER), state, cw))
        }
    }

    // ---- layouts --------------------------------------------------------------------------------

    /** Equal cards in rows: 4×2 for eight on a wide screen, 3×2 for six, 2 columns on narrow screens. */
    private fun grid(c: Canvas, r: RectF, cards: List<Card>) {
        if (cards.isEmpty()) return
        val gap = gapFor(r)
        val aspect = r.width() / r.height()
        val cols = when {
            cards.size <= 3 -> cards.size
            aspect < 1.1f -> 2
            cards.size <= 6 || aspect < 1.5f -> 3
            else -> 4
        }
        val rows = (cards.size + cols - 1) / cols
        val inner = RectF(r.left + gap, r.top + gap, r.right - gap, r.bottom - gap)
        val cw = (inner.width() - gap * (cols - 1)) / cols
        val ch = (inner.height() - gap * (rows - 1)) / rows
        cards.forEachIndexed { i, card ->
            val x = inner.left + (i % cols) * (cw + gap)
            val y = inner.top + (i / cols) * (ch + gap)
            drawCard(c, RectF(x, y, x + cw, y + ch), card)
        }
    }

    /** A big round instrument in the middle (card 1 as the ring, card 2 as the big number), cards left and right. */
    private fun cockpit(c: Canvas, r: RectF, cards: List<Card>) {
        val gap = gapFor(r)
        val inner = RectF(r.left + gap, r.top + gap, r.right - gap, r.bottom - gap)
        val ring = cards.getOrNull(0)
        val centre = cards.getOrNull(1)
        val side = cards.drop(2)
        val perSide = (side.size + 1) / 2
        val sideW = if (side.isEmpty()) 0f else min(inner.width() * 0.27f, inner.height() * 0.62f)
        val mid = RectF(inner.left + sideW + (if (sideW > 0) gap else 0f), inner.top, inner.right - sideW - (if (sideW > 0) gap else 0f), inner.bottom)

        // Centre instrument.
        val cx = mid.centerX()
        val cy = mid.centerY() + mid.height() * 0.03f
        val rad = min(mid.width(), mid.height()) * 0.46f
        val stroke = rad * 0.11f
        val oval = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        // Tick marks around the ring.
        val tick = paint(FAINT).apply { strokeWidth = max(2f, rad * 0.012f); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        for (i in 0..27) {
            val a = Math.toRadians((135.0 + 270.0 * i / 27))
            val r1 = rad - stroke * 1.25f
            val r2 = r1 - (if (i % 3 == 0) rad * 0.07f else rad * 0.035f)
            c.drawLine(cx + (r1 * Math.cos(a)).toFloat(), cy + (r1 * Math.sin(a)).toFloat(), cx + (r2 * Math.cos(a)).toFloat(), cy + (r2 * Math.sin(a)).toFloat(), tick)
        }
        c.drawArc(oval, 135f, 270f, false, paint(TRACK).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND })
        ring?.fraction?.let { f ->
            if (f > 0.003f) {
                val col = ring.color
                c.drawArc(oval, 135f, 270f * f.coerceIn(0f, 1f), false, paint(withAlpha(col, 45)).apply { style = Paint.Style.STROKE; strokeWidth = stroke * 1.5f; strokeCap = Paint.Cap.ROUND })
                c.drawArc(oval, 135f, 270f * f.coerceIn(0f, 1f), false, paint(col).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND })
            }
        }
        if (centre != null) {
            val numP = fit(paint(colourOrText(centre), rad * 0.62f, bold = true, align = Paint.Align.CENTER), centre.value, rad * 1.3f)
            c.drawText(centre.value, cx, cy + rad * 0.12f, numP)
            c.drawText(centre.unit, cx, cy + rad * 0.34f, paint(DIM, rad * 0.13f, align = Paint.Align.CENTER))
        }
        if (ring != null) {
            val label = ring.value + if (ring.unit.isNotEmpty()) " " + ring.unit else ""
            c.drawText(label, cx, cy + rad * 0.72f, fit(paint(colourOrText(ring), rad * 0.15f, bold = true, align = Paint.Align.CENTER), label, rad * 0.9f))
            c.drawText(ring.label, cx, cy + rad * 0.90f, fit(paint(DIM, rad * 0.085f, align = Paint.Align.CENTER), ring.label, rad * 0.9f))
            ring.topRight?.let { c.drawText(it, cx, cy - rad * 0.40f, fit(paint(DIM, rad * 0.085f, align = Paint.Align.CENTER), it, rad))}
        }

        // Side columns.
        if (side.isNotEmpty()) {
            val chH = (inner.height() - gap * (perSide - 1)) / perSide
            side.forEachIndexed { i, card ->
                val left = i < perSide
                val row = if (left) i else i - perSide
                val x = if (left) inner.left else inner.right - sideW
                val y = inner.top + row * (chH + gap)
                drawCard(c, RectF(x, y, x + sideW, y + chH), card, compact = true)
            }
        }
    }

    /** No boxes: huge numbers on black, made to be read at a glance at night. */
    private fun big(c: Canvas, r: RectF, cards: List<Card>) {
        val list = cards.take(6)
        if (list.isEmpty()) return
        val cols = if (list.size <= 4) 2 else 3
        val rows = (list.size + cols - 1) / cols
        val pad = gapFor(r) * 1.5f
        val inner = RectF(r.left + pad, r.top + pad * 0.6f, r.right - pad, r.bottom - pad * 0.6f)
        val cw = inner.width() / cols
        val ch = inner.height() / rows
        val line = paint(Color.rgb(0x1A, 0x22, 0x2C)).apply { strokeWidth = max(2f, ch * 0.006f) }
        for (i in 1 until cols) c.drawLine(inner.left + cw * i, inner.top + ch * 0.12f, inner.left + cw * i, inner.bottom - ch * 0.12f, line)
        for (j in 1 until rows) c.drawLine(inner.left + cw * 0.06f, inner.top + ch * j, inner.right - cw * 0.06f, inner.top + ch * j, line)
        list.forEachIndexed { i, d ->
            val x = inner.left + (i % cols) * cw
            val y = inner.top + (i / cols) * ch
            val px = x + cw * 0.09f
            val labelSize = ch * 0.11f
            val col = colourOrText(d)
            c.drawText(d.label.uppercase(), px, y + ch * 0.22f, fit(paint(if (d.warning) col else DIM, labelSize, bold = true).apply { letterSpacing = 0.08f }, d.label.uppercase(), cw * 0.82f))
            val numP = fit(paint(col, ch * 0.50f, bold = true), d.value, cw * 0.62f)
            val base = y + ch * 0.70f
            c.drawText(d.value, px, base, numP)
            if (d.unit.isNotEmpty()) c.drawText(d.unit, px + numP.measureText(d.value) + cw * 0.025f, base, fit(paint(DIM, ch * 0.13f), d.unit, cw * 0.2f))
            // Thin level line under the number.
            d.fraction?.let { f ->
                val ly = y + ch * 0.84f
                val lw = cw * 0.8f
                c.drawRoundRect(RectF(px, ly, px + lw, ly + ch * 0.025f), ch, ch, paint(Color.rgb(0x16, 0x1D, 0x26)))
                c.drawRoundRect(RectF(px, ly, px + lw * f.coerceIn(0.02f, 1f), ly + ch * 0.025f), ch, ch, paint(withAlpha(col, 210)))
            }
        }
    }

    /** Shift-light bar on top, big revs and speed, four compact cards below. */
    private fun sport(c: Canvas, r: RectF, cards: List<Card>, nowMs: Long) {
        val gap = gapFor(r)
        val inner = RectF(r.left + gap, r.top + gap, r.right - gap, r.bottom - gap)
        val rpm = cards.getOrNull(0)
        val speed = cards.getOrNull(1)
        val rest = cards.drop(2).take(4)

        // LED bar.
        val ledH = inner.height() * 0.11f
        val n = 21
        val lg = inner.width() * 0.006f
        val lw = (inner.width() - lg * (n - 1)) / n
        val f = (rpm?.fraction ?: 0f).coerceIn(0f, 1f)
        val lit = (f * n + 0.5f).toInt()
        val flash = f >= 0.92f && (nowMs / 120) % 2 == 0L
        for (i in 0 until n) {
            val x = inner.left + i * (lw + lg)
            val base = when {
                i < n * 0.55 -> TileArt.OK
                i < n * 0.8 -> Color.rgb(0xFF, 0xD1, 0x4A)
                else -> TileArt.ALARM
            }
            val on = i < lit && !(f >= 0.92f && !flash)
            val col = if (f >= 0.92f && flash) TileArt.ALARM else base
            c.drawRoundRect(RectF(x, inner.top, x + lw, inner.top + ledH), ledH * 0.25f, ledH * 0.25f, paint(if (on) col else withAlpha(base, 38)))
        }

        // Revs and speed.
        val midTop = inner.top + ledH + gap
        val bottomH = if (rest.isEmpty()) 0f else inner.height() * 0.36f
        val mid = RectF(inner.left, midTop, inner.right, inner.bottom - bottomH - (if (rest.isEmpty()) 0f else gap))
        val halfW = mid.width() / 2
        fun bigValue(d: Card?, x: Float, align: Paint.Align) {
            if (d == null) return
            val tx = if (align == Paint.Align.LEFT) x + halfW * 0.06f else x + halfW * 0.94f
            c.drawText(d.label.uppercase(), tx, mid.top + mid.height() * 0.2f, paint(DIM, mid.height() * 0.11f, bold = true, align = align).apply { letterSpacing = 0.08f })
            val base = mid.top + mid.height() * 0.84f
            val unitP = paint(DIM, mid.height() * 0.13f, align = align)
            val unitW = if (d.unit.isNotEmpty()) unitP.measureText(d.unit) + halfW * 0.03f else 0f
            val p = fit(paint(colourOrText(d), mid.height() * 0.62f, bold = true, align = align), d.value, halfW * 0.85f - unitW)
            if (align == Paint.Align.LEFT) {
                c.drawText(d.value, tx, base, p)
                if (d.unit.isNotEmpty()) c.drawText(d.unit, tx + p.measureText(d.value) + halfW * 0.03f, base, unitP)
            } else {
                c.drawText(d.value, tx - unitW, base, p)
                if (d.unit.isNotEmpty()) c.drawText(d.unit, tx, base, unitP)
            }
            d.topRight?.let { c.drawText(it, tx, mid.top + mid.height() * 0.99f, paint(DIM, mid.height() * 0.1f, align = align)) }
        }
        bigValue(rpm, mid.left, Paint.Align.LEFT)
        bigValue(speed, mid.left + halfW, Paint.Align.RIGHT)

        if (rest.isNotEmpty()) {
            val cols = rest.size
            val cw = (inner.width() - gap * (cols - 1)) / cols
            rest.forEachIndexed { i, d ->
                val x = inner.left + i * (cw + gap)
                drawCard(c, RectF(x, inner.bottom - bottomH, x + cw, inner.bottom), d, compact = true)
            }
        }
    }

    // ---- one card -------------------------------------------------------------------------------

    /**
     * Dashboard card: name (and extra info) on top, the value as arc / big number with bar / big
     * number with mini graph, footer underneath. [compact] = small side cards (no ring, smaller footer).
     */
    fun drawCard(c: Canvas, r: RectF, d: Card, compact: Boolean = false) {
        val w = r.width()
        val h = r.height()
        val u = min(w, h * 1.25f) / 400f // 1 unit = 1 px on a 400 px card
        val corner = 30f * u
        val alarm = d.warning && d.color == TileArt.ALARM
        c.drawRoundRect(r, corner, corner, paint(when {
            alarm -> CARD_ALARM_BG
            d.warning -> CARD_WARN_BG
            else -> CARD_BG
        }))
        c.drawRoundRect(r, corner, corner, paint(if (d.warning) d.color else LINE).apply { style = Paint.Style.STROKE; strokeWidth = if (d.warning) 3.5f * u else 2.5f * u })

        val pad = 26f * u
        val headSize = (if (compact) 30f else 28f) * u
        val labelColor = if (d.warning) d.color else DIM
        val right = d.topRight
        val rightP = paint(labelColor, headSize * 0.92f, align = Paint.Align.RIGHT)
        val rightW = if (right != null) fit(rightP, right, w * 0.45f).measureText(right) else 0f
        val headY = r.top + pad + headSize * 0.85f
        c.drawText(d.label, r.left + pad, headY, fit(paint(labelColor, headSize), d.label, w - 2 * pad - rightW - 10f * u))
        if (right != null) c.drawText(right, r.right - pad, headY, rightP)

        val footSize = 24f * u
        val footer = d.bottom
        val contentTop = headY + 14f * u
        val contentBottom = r.bottom - pad - (if (footer != null || d.style == CardStyle.BAR) footSize * 1.5f else 0f)
        val ch = contentBottom - contentTop

        val style = if (compact && d.style == CardStyle.ROUND && h < w * 0.7f) CardStyle.NUMBER else d.style
        when (style) {
            CardStyle.ROUND -> {
                val cx = r.centerX()
                val cy = contentTop + ch * 0.5f
                val rad = min(ch * 0.5f, w * 0.3f) * 0.92f
                val sw = rad * 0.16f
                val oval = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
                c.drawArc(oval, 135f, 270f, false, paint(TRACK).apply { this.style = Paint.Style.STROKE; strokeWidth = sw; strokeCap = Paint.Cap.ROUND })
                d.fraction?.let { f -> if (f > 0.005f) c.drawArc(oval, 135f, 270f * f.coerceIn(0f, 1f), false, paint(arcColour(d)).apply { this.style = Paint.Style.STROKE; strokeWidth = sw; strokeCap = Paint.Cap.ROUND }) }
                c.drawText(d.value, cx, cy + rad * 0.2f, fit(paint(TEXT, rad * 0.58f, bold = true, align = Paint.Align.CENTER), d.value, rad * 1.55f))
                if (d.unit.isNotEmpty()) c.drawText(d.unit, cx, cy + rad * 0.55f, paint(DIM, rad * 0.24f, align = Paint.Align.CENTER))
            }
            CardStyle.NUMBER, CardStyle.BAR -> {
                val graphH = if (style == CardStyle.BAR) 18f * u else min(ch * 0.26f, 60f * u)
                val numZone = ch - graphH - 12f * u
                val numP = fit(paint(colourOrText(d), min(numZone * 0.92f, 120f * u * (if (compact) 0.9f else 1f)), bold = true), d.value, w * 0.66f)
                val base = contentTop + numZone * 0.5f + numP.textSize * 0.36f
                c.drawText(d.value, r.left + pad, base, numP)
                if (d.unit.isNotEmpty()) c.drawText(d.unit, r.left + pad + numP.measureText(d.value) + 10f * u, base, paint(DIM, numP.textSize * 0.3f))
                if (style == CardStyle.BAR) {
                    val top = contentBottom - graphH
                    val bar = RectF(r.left + pad, top, r.right - pad, top + graphH)
                    c.drawRoundRect(bar, graphH, graphH, paint(TRACK))
                    val f = (d.fraction ?: 0f).coerceIn(0f, 1f)
                    if (f > 0.01f) c.drawRoundRect(RectF(bar.left, top, bar.left + bar.width() * max(f, 0.06f), top + graphH), graphH, graphH, paint(colourOrAccent(d)))
                } else {
                    sparkline(c, d.history, colourOrAccent(d), RectF(r.left + pad, contentBottom - graphH, r.right - pad, contentBottom), 4.5f * u)
                }
            }
        }

        // Footer: range lo · text · range hi for bars, otherwise the text alone.
        val fy = r.bottom - pad
        if (style == CardStyle.BAR) {
            d.rangeLo?.let { c.drawText(it, r.left + pad, fy, paint(DIM, footSize)) }
            d.rangeHi?.let { c.drawText(it, r.right - pad, fy, paint(DIM, footSize, align = Paint.Align.RIGHT)) }
            footer?.let { c.drawText(it, r.centerX(), fy, fit(paint(DIM, footSize, align = Paint.Align.CENTER), it, w * 0.55f)) }
        } else if (footer != null) {
            val centre = style == CardStyle.ROUND
            c.drawText(footer, if (centre) r.centerX() else r.left + pad, fy, fit(paint(DIM, footSize, align = if (centre) Paint.Align.CENTER else Paint.Align.LEFT), footer, w - 2 * pad))
        }
    }

    private fun drawOverlay(c: Canvas, r: RectF, o: Overlay) {
        c.drawRect(r, paint(Color.argb(185, 5, 8, 12)))
        val s = min(r.width(), r.height())
        val box = RectF(r.centerX() - s * 0.75f, r.centerY() - s * 0.2f, r.centerX() + s * 0.75f, r.centerY() + s * 0.2f)
        box.intersect(RectF(r.left + 20, r.top, r.right - 20, r.bottom))
        c.drawRoundRect(box, s * 0.05f, s * 0.05f, paint(CARD_BG))
        c.drawRoundRect(box, s * 0.05f, s * 0.05f, paint(LINE).apply { style = Paint.Style.STROKE; strokeWidth = 3f })
        c.drawText(o.title, box.centerX(), box.centerY() - s * 0.02f, fit(paint(TEXT, s * 0.09f, bold = true, align = Paint.Align.CENTER), o.title, box.width() * 0.9f))
        c.drawText(o.text, box.centerX(), box.centerY() + s * 0.09f, fit(paint(DIM, s * 0.05f, align = Paint.Align.CENTER), o.text, box.width() * 0.9f))
    }

    // ---- helpers --------------------------------------------------------------------------------

    private fun gapFor(r: RectF) = max(6f, min(r.width(), r.height()) * 0.022f)

    /** Neutral values in white; values with limits in their severity colour. */
    private fun colourOrText(d: Card) = if (d.color == TileArt.ACCENT) TEXT else d.color

    private fun colourOrAccent(d: Card) = if (d.color == TEXT) TileArt.ACCENT else d.color

    private fun arcColour(d: Card) = if (d.color == TEXT) TileArt.ACCENT else d.color

    private fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private fun paint(color: Int, size: Float = 0f, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            textAlign = align
            typeface = Typeface.create(Typeface.DEFAULT, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }

    private fun fit(p: Paint, s: String, maxW: Float): Paint {
        val w = p.measureText(s)
        if (w > maxW && w > 0f) p.textSize *= maxW / w
        return p
    }

    private fun sparkline(c: Canvas, values: List<Float>, color: Int, box: RectF, stroke: Float) {
        val v = values.takeLast(60)
        if (v.size < 2) return
        val lo = v.min()
        val hi = v.max().let { if (it - lo < 1e-3f) lo + 1f else it }
        val path = Path()
        v.forEachIndexed { i, x ->
            val px = box.left + box.width() * i / (v.size - 1)
            val py = box.bottom - box.height() * (x - lo) / (hi - lo)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        c.drawPath(path, paint(color).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND })
    }
}
