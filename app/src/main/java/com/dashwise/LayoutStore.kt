package com.dashwise

import com.dashwise.obd.Signals
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Named Live-screen layouts, saved in SharedPreferences. Edits are saved immediately. */
class LayoutStore(private val prefs: Prefs) {

    private val _layouts = MutableStateFlow(prefs.layouts().ifEmpty { mapOf(Prefs.DEFAULT_LAYOUT to defaultLayout()) })
    val layouts: StateFlow<Map<String, List<GaugeItem>>> = _layouts.asStateFlow()

    private val _current = MutableStateFlow(
        prefs.currentLayout.takeIf { it in _layouts.value } ?: _layouts.value.keys.first(),
    )
    val current: StateFlow<String> = _current.asStateFlow()

    fun items(): List<GaugeItem> = _layouts.value[_current.value].orEmpty()

    fun select(name: String) {
        if (name !in _layouts.value) return
        _current.value = name
        prefs.currentLayout = name
    }

    fun update(items: List<GaugeItem>) {
        _layouts.value = _layouts.value + (_current.value to items)
        persist()
    }

    fun saveAs(name: String) {
        val clean = name.trim().ifEmpty { return }
        _layouts.value = _layouts.value + (clean to items())
        persist()
        select(clean)
    }

    fun deleteCurrent() {
        if (_layouts.value.size <= 1) return
        _layouts.value = _layouts.value - _current.value
        persist()
        select(_layouts.value.keys.first())
    }

    /** A newly confirmed DID shows up on every layout. */
    fun addEverywhere(signalId: String) {
        _layouts.value = _layouts.value.mapValues { (_, items) ->
            if (items.any { it.signalId == signalId }) items else items + GaugeItem(signalId, GaugeStyle.NUMBER, 1)
        }
        persist()
    }

    fun removeEverywhere(signalId: String) {
        _layouts.value = _layouts.value.mapValues { (_, items) -> items.filterNot { it.signalId == signalId } }
        persist()
    }

    /**
     * Gauge [oldId] shows [newId] from now on. If [newId] is already elsewhere on this layout the two
     * gauges swap values (each id appears at most once). Settings belong to the value, so they move too.
     */
    fun changeSignal(oldId: String, newId: String) {
        if (oldId == newId) return
        val items = items().toMutableList()
        val i = items.indexOfFirst { it.signalId == oldId }
        if (i < 0) return
        val j = items.indexOfFirst { it.signalId == newId }
        if (j >= 0) {
            val a = items[i]
            val b = items[j]
            items[i] = a.copy(signalId = b.signalId, settings = b.settings)
            items[j] = b.copy(signalId = a.signalId, settings = a.settings)
        } else {
            items[i] = items[i].copy(signalId = newId, settings = GaugeSettings())
        }
        update(items)
    }

    fun updateSettings(id: String, settings: GaugeSettings) {
        update(items().map { if (it.signalId == id) it.copy(settings = settings) else it })
    }

    /** Metric or imperial for every gauge on every layout (Settings → Display). */
    fun setImperialEverywhere(imperial: Boolean) {
        _layouts.value = _layouts.value.mapValues { (_, items) -> items.map { it.copy(settings = it.settings.copy(imperial = imperial)) } }
        persist()
    }

    // ---- Android Auto tiles ----

    private val _autoTiles = MutableStateFlow(prefs.autoTiles)
    val autoTiles: StateFlow<List<String>> = _autoTiles.asStateFlow()

    fun setAutoTile(index: Int, id: String) {
        val list = _autoTiles.value.toMutableList()
        if (index !in list.indices) return
        val other = list.indexOf(id)
        if (other >= 0 && other != index) list[other] = list[index] // swap, no duplicates
        list[index] = id
        _autoTiles.value = list
        prefs.autoTiles = list
        refreshDash()
    }

    fun resetAutoTiles() {
        _autoTiles.value = Prefs.DEFAULT_AUTO_TILES
        prefs.autoTiles = Prefs.DEFAULT_AUTO_TILES
        refreshDash()
    }

    // ---- Android Auto dashboard ----

    private fun dashNow() = prefs.dashSlots ?: com.dashwise.auto.DashModel.defaultSlots(_autoTiles.value)
    private val _dashSlots = MutableStateFlow(dashNow())
    /** Left, big and right gauge, then the four values (see [Prefs.dashSlots]). */
    val dashSlots: StateFlow<List<String>> = _dashSlots.asStateFlow()

    private fun refreshDash() {
        _dashSlots.value = dashNow()
    }

    fun setDashSlot(index: Int, id: String) {
        val list = _dashSlots.value.toMutableList()
        if (index !in list.indices) return
        val other = list.indexOf(id)
        if (other >= 0 && other != index) list[other] = list[index] // swap, no duplicates
        list[index] = id
        prefs.dashSlots = list
        refreshDash()
    }

    fun resetDashSlots() {
        prefs.dashSlots = null
        refreshDash()
    }

    private val _autoLayout = MutableStateFlow(prefs.autoLayout)
    /** "tiles" or "list" (see [Prefs.autoLayout]). */
    val autoLayout: StateFlow<String> = _autoLayout.asStateFlow()

    fun setAutoLayout(v: String) {
        prefs.autoLayout = v
        _autoLayout.value = prefs.autoLayout
    }

    private val _autoTileCount = MutableStateFlow(prefs.autoTileCount)
    /** How many of [autoTiles] the car screen shows (see [Prefs.autoTileCount]). */
    val autoTileCount: StateFlow<Int> = _autoTileCount.asStateFlow()

    fun setAutoTileCount(n: Int) {
        prefs.autoTileCount = n
        _autoTileCount.value = prefs.autoTileCount
    }

    /** The tiles the car screen shows right now: the first [autoTileCount] of [autoTiles]. */
    fun shownAutoTiles(): List<String> = _autoTiles.value.take(_autoTileCount.value)

    private val _autoTileSize = MutableStateFlow(prefs.autoTileSize)
    /** 0 normal, 1 bigger, 2 biggest (see [Prefs.autoTileSize]). */
    val autoTileSize: StateFlow<Int> = _autoTileSize.asStateFlow()

    fun setAutoTileSize(v: Int) {
        prefs.autoTileSize = v
        _autoTileSize.value = prefs.autoTileSize
    }

    private val _autoAlerts = MutableStateFlow(prefs.autoAlerts)
    val autoAlerts: StateFlow<Boolean> = _autoAlerts.asStateFlow()

    fun setAutoAlerts(v: Boolean) {
        prefs.autoAlerts = v
        _autoAlerts.value = v
    }

    private fun persist() = prefs.saveLayouts(_layouts.value)

    companion object {
        fun defaultLayout(): List<GaugeItem> = Signals.CURATED.map { s ->
            val style = when (s.id) {
                "rpm", "speed", "boost" -> GaugeStyle.ROUND
                "stft", "ltft", "throttle", "coolant" -> GaugeStyle.BAR
                else -> GaugeStyle.NUMBER
            }
            GaugeItem(s.id, style, 1)
        }
    }
}
