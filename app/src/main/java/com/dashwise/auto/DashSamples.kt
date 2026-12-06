package com.dashwise.auto

import com.dashwise.i18n.t

import android.graphics.Color
import com.dashwise.Prefs
import com.dashwise.auto.TileArt.Card
import com.dashwise.auto.TileArt.CardStyle
import kotlin.math.sin

/**
 * Realistic example values for the Android Auto preview in Settings when the car is not connected
 * (warm engine, normal driving). Clearly shown as examples in the app – never stored or uploaded.
 */
object DashSamples {
    private val TEXT = Color.rgb(0xE8, 0xEE, 0xF5)
    private fun wave(base: Float, amp: Float, slope: Float = 0f) = List(30) { base + amp * sin(it * 0.7f) + slope * it }

    /** Example card + the short state line under a classic tile. */
    fun card(id: String, label: String): Pair<Card, String> = when (id) {
        "rpm" -> Card(CardStyle.ROUND, label, "2,450", "rpm", TileArt.ACCENT, fraction = 0.35f) to "Normal"
        "speed" -> Card(CardStyle.NUMBER, label, "64", "km/h", TEXT, topRight = t("Top 112 km/h"), bottom = t("Avg speed 54 km/h")) to label
        "boost" -> Card(CardStyle.ROUND, label, "0.42", "bar", TileArt.ACCENT, fraction = 0.45f, topRight = t("Max boost 0.58")) to "Normal"
        "coolant" -> Card(CardStyle.BAR, label, "88", "°C", TileArt.OK, fraction = 0.72f, rangeLo = "-20", rangeHi = "130") to "Normal"
        "oil" -> Card(CardStyle.BAR, label, "93", "°C", TileArt.OK, fraction = 0.61f, bottom = t("Calculated by the engine"), rangeLo = "20", rangeHi = "140") to "Normal"
        "ltft" -> Card(CardStyle.NUMBER, label, "+7.4", "%", TileArt.WARN, history = wave(5f, 0.2f, 0.09f), topRight = "Mixture",
            bottom = t("Min–max +4.6 / +7.9"), warning = true) to "Check"
        "stft" -> Card(CardStyle.NUMBER, label, "+2.3", "%", TEXT, history = wave(0f, 2f), bottom = t("Min–max −3.1 / +4.7")) to label
        "iat" -> Card(CardStyle.BAR, label, "14", "°C", TEXT, fraction = 0.31f, rangeLo = "-20", rangeHi = "90") to label
        "battery" -> Card(CardStyle.NUMBER, label, "14.3", "V", TileArt.OK, bottom = t("Cranking 10.4 V · rest 12.6 V")) to t("Charging OK")
        "maf" -> Card(CardStyle.NUMBER, label, "12.6", "g/s", TEXT, history = wave(12f, 4f)) to label
        "map" -> Card(CardStyle.NUMBER, label, "142", "kPa", TEXT, history = wave(120f, 25f)) to label
        "throttle" -> Card(CardStyle.BAR, label, "18", "%", TEXT, fraction = 0.18f, rangeLo = "0", rangeHi = "100") to label
        "timing" -> Card(CardStyle.NUMBER, label, "14.5", "°", TEXT, history = wave(14f, 3f)) to label
        "rail" -> Card(CardStyle.NUMBER, label, "128", "bar", TEXT, history = wave(120f, 15f)) to label
        Prefs.TILE_TRIP -> Card(CardStyle.NUMBER, "Trip", "12.4", "km", TEXT, topRight = "18:32", bottom = t("Avg 41 km/h · max 112")) to t("Tap for details")
        Prefs.TILE_CHECK -> Card(CardStyle.NUMBER, t("Car check"), "OK", "", TileArt.OK, bottom = t("Rest 12.6 V · crank 10.4 V")) to t("All good")
        else -> Card(CardStyle.NUMBER, label, "42", "", TEXT, history = wave(40f, 6f)) to label
    }
}
