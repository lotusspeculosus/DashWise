package com.dashwise.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface

/**
 * A tile's live gauge as a picture: a 270° ring filled up to the value, the number big in the middle
 * and the unit in the ring's opening. Android Auto draws template text in one small, fixed size; a
 * picture is the only way to get a number that can be read at a glance.
 *
 * Everything is white on transparent with different opacity, so the car can tint the whole picture
 * (green / yellow / red / its own text colour) and keep it readable on a dark or a light background.
 * Drawn once per value and kept in a small cache, so an unchanged value is never drawn twice.
 */
object GaugeArt {
    /** What one gauge shows. [fraction] 0…1 is the value's place in its range, null = no value. */
    data class Face(val value: String, val unit: String, val fraction: Float?, val zero: Float = 0f)

    /** Picture size in pixels per tile size (0 normal, 1 bigger, 2 biggest); the car scales it to its icon. */
    fun sizeFor(tileSize: Int): Int = when (tileSize) {
        2 -> 192
        1 -> 144
        else -> 112
    }

    private const val START = 135f
    private const val SWEEP = 270f

    private val cache = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 40
    }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(0x48, 0xFF, 0xFF, 0xFF)
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.WHITE
    }
    private val number = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.argb(0xD0, 0xFF, 0xFF, 0xFF)
    }

    /** The fill in 1/60 steps: values that look the same share one picture. */
    private fun step(f: Float?): Int = if (f == null) -1 else (f.coerceIn(0f, 1f) * 60).toInt()

    @Synchronized
    fun draw(face: Face, size: Int): Bitmap {
        val fill = step(face.fraction)
        val zeroStep = (face.zero.coerceIn(0f, 1f) * 60).toInt()
        val key = "${face.value}|${face.unit}|$fill|$zeroStep|$size"
        cache[key]?.let { return it }

        val s = size.toFloat()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val stroke = s * 0.085f
        val inset = stroke / 2f + s * 0.02f
        val ring = RectF(inset, inset, s - inset, s - inset)
        track.strokeWidth = stroke
        arc.strokeWidth = stroke
        c.drawArc(ring, START, SWEEP, false, track)
        if (fill >= 0) {
            val from = zeroStep / 60f
            val to = fill / 60f
            val a = minOf(from, to)
            val b = maxOf(from, to)
            // At least a dot, so "0" and "the lowest value" still show where the value is.
            val sweep = ((b - a) * SWEEP).coerceAtLeast(1f)
            c.drawArc(ring, START + a * SWEEP, sweep, false, arc)
        }

        // The number: as big as fits inside the ring ("3250", "-10.5", "—").
        var text = s * 0.36f
        number.textSize = text
        val room = s * 0.66f
        while (text > s * 0.14f && number.measureText(face.value) > room) {
            text -= 1f
            number.textSize = text
        }
        val centreY = s * 0.50f - (number.ascent() + number.descent()) / 2f
        c.drawText(face.value, s / 2f, centreY, number)

        if (face.unit.isNotEmpty()) {
            var u = s * 0.14f
            unitPaint.textSize = u
            while (u > s * 0.08f && unitPaint.measureText(face.unit) > s * 0.42f) {
                u -= 1f
                unitPaint.textSize = u
            }
            c.drawText(face.unit, s / 2f, s * 0.90f, unitPaint)
        }
        cache[key] = bmp
        return bmp
    }
}
