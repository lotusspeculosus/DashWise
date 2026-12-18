package com.dashwise

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class GaugeStyle { ROUND, BAR, NUMBER }

/** One gauge on the Live screen. [span] is its width in grid columns (1–3). */
data class GaugeItem(
    val signalId: String,
    val style: GaugeStyle,
    val span: Int,
    val settings: GaugeSettings = GaugeSettings(),
)

/**
 * The user's own choices for one gauge. Limits and range are stored in the signal's own (metric)
 * unit, so switching to imperial keeps them correct. Null means "use the app default".
 */
data class GaugeSettings(
    val imperial: Boolean = false,
    val decimals: Int? = null,
    val min: Double? = null,
    val max: Double? = null,
    val warnAbove: Double? = null,
    val alarmAbove: Double? = null,
    val warnBelow: Double? = null,
    val alarmBelow: Double? = null,
    val showPeaks: Boolean = true,
) {
    val hasLimits: Boolean get() = warnAbove != null || alarmAbove != null || warnBelow != null || alarmBelow != null

    /**
     * 0 = fine … 0.5 = warning … 1 = alarm, from the user's own limits. Between a warning and an
     * alarm limit the colour moves gradually from orange towards red.
     */
    fun severity(v: Double): Float {
        fun side(warn: Double?, alarm: Double?, past: (Double, Double) -> Boolean, dist: (Double, Double) -> Double): Float = when {
            alarm != null && past(v, alarm) -> 1f
            warn != null && past(v, warn) ->
                if (alarm != null && dist(alarm, warn) > 0) (0.5 + 0.45 * dist(v, warn) / dist(alarm, warn)).toFloat().coerceIn(0.5f, 0.95f)
                else 0.6f
            else -> 0f
        }
        val above = side(warnAbove, alarmAbove, { x, l -> x >= l }, { x, l -> x - l })
        val below = side(warnBelow, alarmBelow, { x, l -> x <= l }, { x, l -> l - x })
        return maxOf(above, below)
    }

    fun toJson(): JSONObject = JSONObject().apply {
        if (imperial) put("imperial", true)
        decimals?.let { put("decimals", it) }
        min?.let { put("min", it) }
        max?.let { put("max", it) }
        warnAbove?.let { put("warnAbove", it) }
        alarmAbove?.let { put("alarmAbove", it) }
        warnBelow?.let { put("warnBelow", it) }
        alarmBelow?.let { put("alarmBelow", it) }
        if (!showPeaks) put("showPeaks", false)
    }

    companion object {
        private fun JSONObject.d(key: String): Double? = if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null

        fun fromJson(o: JSONObject?): GaugeSettings {
            if (o == null) return GaugeSettings()
            return GaugeSettings(
                imperial = o.optBoolean("imperial", false),
                decimals = if (o.has("decimals")) o.optInt("decimals").coerceIn(0, 4) else null,
                min = o.d("min"),
                max = o.d("max"),
                warnAbove = o.d("warnAbove"),
                alarmAbove = o.d("alarmAbove"),
                warnBelow = o.d("warnBelow"),
                alarmBelow = o.d("alarmBelow"),
                showPeaks = o.optBoolean("showPeaks", true),
            )
        }
    }
}

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("dashwise", Context.MODE_PRIVATE)

    /** The OBD protocol (ELM number) found per adapter, kept on the phone only; never for the simulator. */
    fun protocolMemory() = object : com.dashwise.elm.ObdSession.ProtocolMemory {
        private fun key(address: String) = "obdProtocol_" + address.replace(":", "")
        override fun get(address: String): Char? =
            if (address == com.dashwise.sim.Simulator.ADDRESS) null else sp.getString(key(address), null)?.firstOrNull()
        override fun put(address: String, protocol: Char?) {
            if (address == com.dashwise.sim.Simulator.ADDRESS) return
            sp.edit().apply { if (protocol == null) remove(key(address)) else putString(key(address), protocol.toString()) }.apply()
        }
    }

    var lastAddress: String?
        get() = sp.getString("lastAddress", null)
        set(v) = sp.edit().putString("lastAddress", v).apply()

    var lastName: String?
        get() = sp.getString("lastName", null)
        set(v) = sp.edit().putString("lastName", v).apply()

    /** Random per install: salt for the VIN hash that recognises cars (the VIN itself is never stored). */
    val vinSalt: String
        get() = sp.getString("vinSalt", null) ?: java.util.UUID.randomUUID().toString().also { sp.edit().putString("vinSalt", it).apply() }

    /** Random anonymous tester id for compatibility reports and deep scans, made once per install. */
    val testerId: String
        get() = sp.getString("testerId", null) ?: ("t-" + java.util.UUID.randomUUID().toString().replace("-", "").take(16))
            .also { sp.edit().putString("testerId", it).apply() }

    /** Upload compatibility reports: null = not asked yet, true/false = the answer (asked once). */
    var compatUpload: Boolean?
        get() = if (sp.contains("compatUpload")) sp.getBoolean("compatUpload", false) else null
        set(v) = sp.edit().apply { if (v == null) remove("compatUpload") else putBoolean("compatUpload", v) }.apply()

    /** Optional nickname / car description sent with compatibility reports. */
    /** Cars (salted key) already asked "Help add your car" – never asked again, whatever the answer. */
    var deepScanAnswered: Set<String>
        get() = sp.getStringSet("deepScanAnswered", emptySet()).orEmpty().toSet()
        set(v) = sp.edit().putStringSet("deepScanAnswered", v.toList().takeLast(200).toSet()).apply()

    var testerNickname: String
        get() = sp.getString("testerNickname", "") ?: ""
        set(v) = sp.edit().putString("testerNickname", v.take(60)).apply()

    var autoConnect: Boolean
        get() = sp.getBoolean("autoConnect", true)
        set(v) = sp.edit().putBoolean("autoConnect", v).apply()

    /** Let go of the adapter this long after the engine went silent (0 = never). See drive/ParkRules. */
    var parkAfterSec: Int
        get() = sp.getInt("parkAfterSec", 120)
        set(v) = sp.edit().putInt("parkAfterSec", v).apply()

    /** Read boost between the other values (about 5× a second). See LiveEngine.boostFirst. */
    var boostFirst: Boolean
        get() = sp.getBoolean("boostFirst", true)
        set(v) = sp.edit().putBoolean("boostFirst", v).apply()

    var logSignals: Set<String>
        get() = sp.getStringSet("logSignals", null) ?: setOf("rpm", "speed", "stft", "ltft", "maf", "map", "coolant", "iat")
        set(v) = sp.edit().putStringSet("logSignals", v).apply()

    var scanHeader: String
        get() = sp.getString("scanHeader", "7E0") ?: "7E0"
        set(v) = sp.edit().putString("scanHeader", v).apply()

    // ---- Cloud (your own API) ----------------------------------------------------------------

    /** The server is built into the app (BuiltIn.serverUrl); it is never typed in or shown. */
    var cloudUrl: String
        get() = BuiltIn.serverUrl.ifBlank { sp.getString("cloudUrl", "") ?: "" }
        set(v) = sp.edit().putString("cloudUrl", v).apply()

    val serverBuiltIn: Boolean get() = BuiltIn.serverUrl.isNotBlank()

    var cloudToken: String
        get() = sp.getString("cloudToken", "") ?: ""
        set(v) = sp.edit().putString("cloudToken", v).apply()

    /**
     * Uploading is off until the user switches it on (privacy by default). Phones that were already
     * set up before this default changed (they have a stored key) keep uploading as before.
     */
    var cloudAutoUpload: Boolean
        get() = sp.getBoolean("cloudAutoUpload", (sp.getString("cloudToken", "") ?: "").isNotEmpty())
        set(v) = sp.edit().putBoolean("cloudAutoUpload", v).apply()

    /** The Google account this phone is signed in with ("" = signed out). */
    var cloudEmail: String
        get() = sp.getString("cloudEmail", "") ?: ""
        set(v) = sp.edit().putString("cloudEmail", v).apply()

    var cloudWifiOnly: Boolean
        get() = sp.getBoolean("cloudWifiOnly", false)
        set(v) = sp.edit().putBoolean("cloudWifiOnly", v).apply()

    // ---- Driving features ---------------------------------------------------------------------

    /** Start/stop the CSV logger with the engine and upload afterwards. */
    var autoTrips: Boolean
        get() = sp.getBoolean("autoTrips", true)
        set(v) = sp.edit().putBoolean("autoTrips", v).apply()

    var cooldownTimer: Boolean
        get() = sp.getBoolean("cooldownTimer", true)
        set(v) = sp.edit().putBoolean("cooldownTimer", v).apply()

    var warmUpGuide: Boolean
        get() = sp.getBoolean("warmUpGuide", true)
        set(v) = sp.edit().putBoolean("warmUpGuide", v).apply()

    var lockWhileDriving: Boolean
        get() = sp.getBoolean("lockWhileDriving", true)
        set(v) = sp.edit().putBoolean("lockWhileDriving", v).apply()

    /** AUTO (light sensor), DAY or NIGHT. */
    var nightMode: String
        get() = sp.getString("nightMode", "AUTO") ?: "AUTO"
        set(v) = sp.edit().putString("nightMode", v).apply()

    var nightDim: Boolean
        get() = sp.getBoolean("nightDim", true)
        set(v) = sp.edit().putBoolean("nightDim", v).apply()

    // ---- Live layouts ------------------------------------------------------------------------

    var currentLayout: String
        get() = sp.getString("currentLayout", DEFAULT_LAYOUT) ?: DEFAULT_LAYOUT
        set(v) = sp.edit().putString("currentLayout", v).apply()

    fun layouts(): Map<String, List<GaugeItem>> {
        val text = sp.getString("layouts", null) ?: return emptyMap()
        return try {
            val o = JSONObject(text)
            o.keys().asSequence().associateWith { name ->
                val arr = o.getJSONArray(name)
                (0 until arr.length()).mapNotNull { i ->
                    val g = arr.getJSONObject(i)
                    val style = runCatching { GaugeStyle.valueOf(g.getString("style")) }.getOrNull() ?: return@mapNotNull null
                    GaugeItem(
                        g.getString("id"), style, g.optInt("span", 1).coerceIn(1, 3),
                        GaugeSettings.fromJson(g.optJSONObject("settings")),
                    )
                }.distinctBy { it.signalId }
            }
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun saveLayouts(layouts: Map<String, List<GaugeItem>>) {
        val o = JSONObject()
        for ((name, items) in layouts) {
            val arr = JSONArray()
            items.forEach {
                val g = JSONObject().put("id", it.signalId).put("style", it.style.name).put("span", it.span)
                val s = it.settings.toJson()
                if (s.length() > 0) g.put("settings", s)
                arr.put(g)
            }
            o.put(name, arr)
        }
        sp.edit().putString("layouts", o.toString()).apply()
    }

    // ---- Android Auto ------------------------------------------------------------------------

    /**
     * The values on the car screen (signal ids), always [AUTO_TILE_COUNT] of them; the car shows the
     * first [autoTileCount]. Lists saved by older versions (six tiles) are filled up with the defaults
     * they don't have yet, so nobody loses their choice.
     */
    var autoTiles: List<String>
        get() {
            val raw = sp.getString("carTiles", null) ?: return DEFAULT_AUTO_TILES
            val list = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("@") }.distinct()
            if (list.size < com.dashwise.auto.CarTiles.MIN_COUNT) return DEFAULT_AUTO_TILES
            return (list + DEFAULT_AUTO_TILES.filter { it !in list }).take(AUTO_TILE_COUNT)
        }
        set(v) = sp.edit().putString("carTiles", v.take(AUTO_TILE_COUNT).joinToString(",")).apply()

    /** How many tiles the car screen shows (one of [com.dashwise.auto.CarTiles.COUNTS]). */
    var autoTileCount: Int
        get() = sp.getInt("carTileCount", com.dashwise.auto.CarTiles.DEFAULT_COUNT).let { n ->
            if (n in com.dashwise.auto.CarTiles.COUNTS) n else com.dashwise.auto.CarTiles.DEFAULT_COUNT
        }
        set(v) = sp.edit().putInt("carTileCount", v).apply()

    /** Car screen layout: "tiles" (grid with icons) or "list" (rows with a status word). */
    var autoLayout: String
        get() = sp.getString("carLayout", AUTO_LAYOUT_TILES)?.takeIf { it == AUTO_LAYOUT_TILES || it == AUTO_LAYOUT_LIST } ?: AUTO_LAYOUT_TILES
        set(v) = sp.edit().putString("carLayout", v).apply()

    /** The car screen opens on the full-screen dashboard instead of the tiles (last choice). */
    var autoDashboard: Boolean
        get() = sp.getBoolean("carDashboard", false)
        set(v) = sp.edit().putBoolean("carDashboard", v).apply()

    /**
     * What the car dashboard shows: left, big and right gauge, then the four values
     * ([com.dashwise.auto.DashModel.SLOTS] ids). Null = never changed: follow the defaults.
     */
    var dashSlots: List<String>?
        get() = sp.getString("carDashSlots", null)?.split(',')?.map { it.trim() }
            ?.takeIf { l -> l.size == com.dashwise.auto.DashModel.SLOTS && l.all { it.isNotEmpty() } && l.distinct().size == l.size }
        set(v) = sp.edit().apply { if (v == null) remove("carDashSlots") else putString("carDashSlots", v.joinToString(",")) }.apply()

    /** Tile size on the car screen: 0 = Android Auto's normal, 1 = bigger (medium), 2 = biggest (large). */
    var autoTileSize: Int
        get() = sp.getInt("carTileSize", 0).coerceIn(0, 2)
        set(v) = sp.edit().putInt("carTileSize", v.coerceIn(0, 2)).apply()

    /** Full-screen warnings on the car screen (engine hot, battery not charging). */
    var autoAlerts: Boolean
        get() = sp.getBoolean("carAlerts", true)
        set(v) = sp.edit().putBoolean("carAlerts", v).apply()

    /** Performance timer results (JSON, newest first, see [com.dashwise.drive.PerformanceTimer]). */
    var perfResults: String?
        get() = sp.getString("perfResults", null)
        set(v) = sp.edit().putString("perfResults", v).apply()

    /** The fuel in the tank, for the consumption calculation ([com.dashwise.obd.FuelType] name). */
    var fuelType: String
        get() = sp.getString("fuelType", "PETROL") ?: "PETROL"
        set(v) = sp.edit().putString("fuelType", v).apply()

    /** Fuel price per litre (0 = not set: no cost shown). */
    var fuelPrice: Double
        get() = sp.getFloat("fuelPrice", 0f).toDouble()
        set(v) = sp.edit().putFloat("fuelPrice", v.toFloat()).apply()

    /** When Android Auto starts and DashWise isn't open on the car screen: show a "tap to open" pop-up there. */
    /** Set up Android Auto: the user said they ticked "Unknown sources" in Android Auto's developer settings. */
    var autoUnknownSourcesDone: Boolean
        get() = sp.getBoolean("autoUnknownSources", false)
        set(v) = sp.edit().putBoolean("autoUnknownSources", v).apply()

    /** When the car screen last opened DashWise (0 = never): proves the Android Auto setup works. */
    var autoSeenAt: Long
        get() = sp.getLong("autoSeenAt", 0L)
        set(v) = sp.edit().putLong("autoSeenAt", v).apply()

    /** "Tap to open DashWise" on the car screen when Android Auto starts. Off unless switched on (user, 2026-12-16). */
    var autoOpen: Boolean
        get() = sp.getBoolean("autoOpen", false)
        set(v) = sp.edit().putBoolean("autoOpen", v).apply()

    /** Share confirmed decodes with drivers of the same kind of car (off until switched on). */
    var communityShare: Boolean
        get() = sp.getBoolean("communityShare", false)
        set(v) = sp.edit().putBoolean("communityShare", v).apply()

    /** App updates from your own server: look for them and download them by themselves. */
    var autoUpdate: Boolean
        get() = sp.getBoolean("autoUpdate", true)
        set(v) = sp.edit().putBoolean("autoUpdate", v).apply()

    /** Download updates only on Wi-Fi (an APK is ~20 MB). */
    var updateWifiOnly: Boolean
        get() = sp.getBoolean("updateWifiOnly", true)
        set(v) = sp.edit().putBoolean("updateWifiOnly", v).apply()

    var updateLastCheck: Long
        get() = sp.getLong("updateLastCheck", 0L)
        set(v) = sp.edit().putLong("updateLastCheck", v).apply()

    /** Build that failed the checks (other signing key …): not downloaded again automatically. */
    var updateRejected: Int
        get() = sp.getInt("updateRejected", 0)
        set(v) = sp.edit().putInt("updateRejected", v).apply()

    /** Build we already notified about, so the same update does not ring twice. */
    var updateNotified: Int
        get() = sp.getInt("updateNotified", 0)
        set(v) = sp.edit().putInt("updateNotified", v).apply()

    /** Random id of this installation, only so one phone counts once per community decode. */
    val installId: String
        get() = sp.getString("installId", null) ?: java.util.UUID.randomUUID().toString().also { sp.edit().putString("installId", it).apply() }

    /** Decodes taken over from the community ("header:did"); never shared back. */
    var communityAdopted: Set<String>
        get() = sp.getStringSet("communityAdopted", null) ?: emptySet()
        set(v) = sp.edit().putStringSet("communityAdopted", v).apply()

    /** Mode 01 PIDs the car reported last time (hex, comma separated). */
    var supportedPids: Set<Int>
        get() = (sp.getString("supportedPids", "") ?: "").split(',').mapNotNull { it.trim().toIntOrNull(16) }.toSet()
        set(v) = sp.edit().putString("supportedPids", v.sorted().joinToString(",") { Integer.toHexString(it) }).apply()

    /** Hash of the last car profile sent to the server (so it is only uploaded when it changes). */
    var carProfileHash: String?
        get() = sp.getString("carProfileHash", null)
        set(v) = sp.edit().putString("carProfileHash", v).apply()

    companion object {
        const val DEFAULT_LAYOUT = "Default"
        const val AUTO_TILE_COUNT = com.dashwise.auto.CarTiles.MAX_COUNT
        const val AUTO_LAYOUT_TILES = "tiles"
        const val AUTO_LAYOUT_LIST = "list"
        val DEFAULT_AUTO_TILES = com.dashwise.auto.CarTiles.DEFAULT
    }
}
