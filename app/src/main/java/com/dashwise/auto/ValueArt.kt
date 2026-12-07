package com.dashwise.auto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/**
 * Draws a tile's value as a small picture: a big number with its unit under it. Android Auto shows
 * template text in one fixed, fairly small size; a picture is the only way to get a number that
 * can be read at a glance. Kept small (128 × 128 px, about 64 KB) so six of them stay far below
 * Android's limit for one template, and cached so an unchanged value is not drawn again.
 */
object ValueArt {
    const val W = 128
    const val H = 128

    private val cache = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 24
    }

    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 26f
    }

    /** Colours per severity bucket (0 none, 1 ok, 2 warning, 3 alarm); grey when not supported. */
    fun color(bucket: Int, supported: Boolean): Int = when {
        !supported -> Color.rgb(0x7A, 0x82, 0x8C)
        bucket == 2 -> Color.rgb(0xFF, 0xC1, 0x07)
        bucket == 3 -> Color.rgb(0xFF, 0x52, 0x52)
        else -> Color.rgb(0xF2, 0xF5, 0xF8)
    }

    @Synchronized
    fun draw(value: String, unit: String, color: Int): Bitmap {
        val key = "$value|$unit|$color"
        cache[key]?.let { return it }
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        valuePaint.color = color
        // As big as fits: shrink long values ("12,345", "-10.5") until they fit the width.
        var size = 72f
        valuePaint.textSize = size
        while (size > 20f && valuePaint.measureText(value) > W - 4) {
            size -= 2f
            valuePaint.textSize = size
        }
        val hasUnit = unit.isNotEmpty()
        val baseline = if (hasUnit) 78f else (H / 2f - (valuePaint.ascent() + valuePaint.descent()) / 2f)
        c.drawText(value, W / 2f, baseline, valuePaint)
        if (hasUnit) {
            unitPaint.color = Color.argb(0xC0, Color.red(color), Color.green(color), Color.blue(color))
            c.drawText(unit, W / 2f, 116f, unitPaint)
        }
        cache[key] = bmp
        return bmp
    }
}
