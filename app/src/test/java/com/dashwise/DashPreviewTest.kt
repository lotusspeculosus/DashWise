package com.dashwise

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.dashwise.auto.DashRenderer
import com.dashwise.auto.TileArt
import com.dashwise.auto.TileArt.Card
import com.dashwise.auto.TileArt.CardStyle
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.sin

/** Renders every dashboard design to PNG (app/build/dash_previews) with realistic sample values. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashPreviewTest {

    private val text = Color.rgb(0xE8, 0xEE, 0xF5)
    private fun wave(n: Int, base: Float, amp: Float, slope: Float = 0f) = List(n) { base + amp * sin(it * 0.7f).toFloat() + slope * it }

    private val sample = listOf(
        Card(CardStyle.ROUND, "Engine speed", "2,450", "rpm", TileArt.ACCENT, fraction = 0.35f),
        Card(CardStyle.NUMBER, "Speed", "64", "km/h", text, bottom = "Avg speed 54 km/h"),
        Card(CardStyle.ROUND, "Boost", "0.42", "bar", TileArt.ACCENT, fraction = 0.45f, topRight = "Max boost 0.58"),
        Card(CardStyle.BAR, "Coolant", "62", "°C", TileArt.WARN, fraction = 0.27f, bottom = "Warming up", rangeLo = "40", rangeHi = "120"),
        Card(CardStyle.NUMBER, "Long-term fuel trim", "+7.4", "%", TileArt.WARN, history = wave(30, 5f, 0.2f, 0.09f), topRight = "Mixture", bottom = "Min–max since opened +4.6 / +7.9", warning = true),
        Card(CardStyle.NUMBER, "Short-term fuel trim", "+2.3", "%", text, history = wave(30, 0f, 2f), bottom = "Min–max since opened −3.1 / +4.7"),
        Card(CardStyle.BAR, "Intake air", "14", "°C", text, fraction = 0.34f, rangeLo = "−20", rangeHi = "80"),
        Card(CardStyle.NUMBER, "Battery", "14.3", "V", TileArt.OK, bottom = "Cranking 10.4 V · rest 12.6 V"),
    )

    /** Cockpit / Sport use card 1 as revs and card 2 as speed. */
    private val sportSample = listOf(
        sample[0].let { Card(it.style, "Revs", "4,870", "rpm", TileArt.ACCENT, fraction = 0.74f) },
        Card(CardStyle.NUMBER, "Speed", "96", "km/h", text, topRight = "Top 128 km/h"),
        sample[2].let { Card(CardStyle.BAR, it.label, "0.91", "bar", TileArt.ACCENT, fraction = 0.8f, topRight = "Max 0.98", rangeLo = "−1", rangeHi = "1.2") },
        sample[3].let { Card(CardStyle.BAR, it.label, "91", "°C", TileArt.OK, fraction = 0.64f, rangeLo = "40", rangeHi = "120") },
        sample[6],
        sample[7],
    )

    private fun render(name: String, w: Int, h: Int, style: DashRenderer.Style, cards: List<Card>, overlay: DashRenderer.Overlay? = null) {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        DashRenderer.draw(Canvas(bmp), RectF(0f, 0f, w.toFloat(), h.toFloat()), style, cards, overlay, nowMs = 1)
        val dir = File("build/dash_previews").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(File(dir, "$name.png").length() > 1000)
    }

    @Test
    fun renderAll() {
        // A wide car screen (like the mockup) and the 800×480 test head unit minus its bar.
        for ((tag, w, h) in listOf(Triple("wide", 1920, 800), Triple("dhu", 800, 400))) {
            render("A_cards_$tag", w, h, DashRenderer.Style.GRID, sample)
            render("B_cockpit_$tag", w, h, DashRenderer.Style.COCKPIT, listOf(sportSample[0], sportSample[1]) + sample.drop(2))
            render("C_bignumbers_$tag", w, h, DashRenderer.Style.BIG, listOf(sample[1], sample[0], sample[3], sample[2], sample[4], sample[7]))
            render("D_sport_$tag", w, h, DashRenderer.Style.SPORT, sportSample)
        }
        // Settings preview of the classic grid (approximation), standard + wide
        for ((tag, w, h) in listOf(Triple("std", 1000, 500), Triple("wide", 1300, 500))) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val tiles = listOf("coolant", "battery", "boost", "ltft", com.dashwise.Prefs.TILE_TRIP, com.dashwise.Prefs.TILE_CHECK)
                .map { com.dashwise.auto.DashSamples.card(it, com.dashwise.auto.AutoCards.carLabel(it, it.replaceFirstChar { c -> c.uppercase() })) }
            DashRenderer.drawClassic(Canvas(bmp), RectF(0f, 0f, w.toFloat(), h.toFloat()), tiles)
            File("build/dash_previews/F_classic_$tag.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        render("E_not_connected_wide", 1920, 800, DashRenderer.Style.GRID, sample.map { Card(it.style, it.label, "—", it.unit, TileArt.ACCENT) },
            DashRenderer.Overlay("Not connected", "Open DashWise on the phone and connect to the adapter"))
    }
}
