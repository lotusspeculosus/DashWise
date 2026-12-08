package com.dashwise.drive

import org.json.JSONArray
import org.json.JSONObject

/** Warm-up state from coolant (or a confirmed oil-temperature DID). */
data class WarmUp(
    val level: Level = Level.UNKNOWN,
    val temperature: Double? = null,
    val source: String = "coolant",
    val rpmLimit: Int? = null,
) {
    enum class Level { UNKNOWN, COLD, WARMING, WARM }
}

/** Turbo cool-down countdown after hard driving. */
data class Cooldown(
    val active: Boolean = false,
    val remainingS: Int = 0,
    val totalS: Int = 0,
    val done: Boolean = false,
)

/** Battery + trouble-code check done at engine start. Values are null when not measured. */
data class Health(
    val restV: Double? = null,
    val crankV: Double? = null,
    val runV: Double? = null,
    /** False when the resting value was read before the ignition came on (a true rest). */
    val restIgnitionOn: Boolean = true,
    /** True = charging judged on the ECU's voltage (PID 42), false = the adapter's reading. */
    val runFromEcu: Boolean? = null,
    val dtcs: List<String>? = null,
    val mil: Boolean? = null,
    val problems: List<String> = emptyList(),
    val complete: Boolean = false,
) {
    val ok: Boolean get() = problems.isEmpty()
}

/** Live numbers of the trip in progress. */
data class TripLive(
    val start: Long,
    val durationS: Long = 0,
    val distanceKm: Double = 0.0,
    val maxSpeed: Double? = null,
)

/** Arrival summary of one trip; also uploaded to your server as JSON (kind "trip"). */
data class TripSummary(
    val start: Long,
    val end: Long,
    val distanceKm: Double,
    val avgSpeed: Double?,
    val maxSpeed: Double?,
    val maxRpm: Double?,
    val maxCoolant: Double?,
    val maxIat: Double?,
    val maxBoost: Double?,
    val avgStftWarm: Double?,
    val avgLtftWarm: Double?,
    val warmUpS: Long?,
    val health: Health,
    val warnings: List<String>,
    val cooldownCutShortS: Int?,
    val logFile: String?,
    /** Highest engine oil temperature (calculated by the ECU, Suzuki 21 00 block); null if not available. */
    val maxOil: Double? = null,
    /** Fuel used in litres (calculated), its cost with the price set at the time, and that price. */
    val fuelUsedL: Double? = null,
    val fuelCost: Double? = null,
    /** Which car of the garage drove it (null for trips from before there were several cars). */
    val carId: String? = null,
) {
    /** Average consumption over the trip (L/100 km). */
    val avgL100: Double? get() = fuelUsedL?.takeIf { distanceKm > 0.5 }?.let { it / distanceKm * 100.0 }

    val durationS: Long get() = (end - start) / 1000

    fun toJson(): JSONObject = JSONObject()
        .put("format", 1)
        .put("start", start).put("end", end)
        .put("duration_s", durationS)
        .put("distance_km", round(distanceKm))
        .put("avg_speed_kmh", avgSpeed.json())
        .put("max_speed_kmh", maxSpeed.json())
        .put("max_rpm", maxRpm.json())
        .put("max_coolant_c", maxCoolant.json())
        .put("max_oil_c", maxOil.json())
        .put("fuel_used_l", fuelUsedL.json())
        .put("fuel_cost", fuelCost.json())
        .put("max_iat_c", maxIat.json())
        .put("max_boost_bar", maxBoost.json())
        .put("avg_stft_warm_pct", avgStftWarm.json())
        .put("avg_ltft_warm_pct", avgLtftWarm.json())
        .put("warmup_s", warmUpS ?: JSONObject.NULL)
        .put("battery_rest_v", health.restV.json())
        .put("battery_crank_v", health.crankV.json())
        .put("battery_run_v", health.runV.json())
        .put("battery_rest_ign_on", health.restIgnitionOn)
        .put("battery_run_ecu", health.runFromEcu ?: JSONObject.NULL)
        .put("dtcs", health.dtcs?.let { JSONArray(it) } ?: JSONObject.NULL)
        .put("mil", health.mil ?: JSONObject.NULL)
        .put("health_problems", JSONArray(health.problems))
        .put("warnings", JSONArray(warnings))
        .put("cooldown_cut_short_s", cooldownCutShortS ?: JSONObject.NULL)
        .put("log_file", logFile ?: JSONObject.NULL)
        .put("car_id", carId ?: JSONObject.NULL)

    companion object {
        private fun Double?.json(): Any = this?.let { round(it) } ?: JSONObject.NULL
        private fun round(v: Double) = Math.round(v * 100.0) / 100.0

        fun fromJson(o: JSONObject): TripSummary {
            fun d(k: String): Double? = if (o.isNull(k)) null else o.optDouble(k).takeIf { !it.isNaN() }
            fun strings(k: String): List<String> =
                o.optJSONArray(k)?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
            return TripSummary(
                start = o.getLong("start"), end = o.getLong("end"),
                distanceKm = o.optDouble("distance_km", 0.0),
                avgSpeed = d("avg_speed_kmh"), maxSpeed = d("max_speed_kmh"), maxRpm = d("max_rpm"),
                maxCoolant = d("max_coolant_c"), maxIat = d("max_iat_c"), maxBoost = d("max_boost_bar"),
                maxOil = d("max_oil_c"),
                fuelUsedL = d("fuel_used_l"), fuelCost = d("fuel_cost"),
                avgStftWarm = d("avg_stft_warm_pct"), avgLtftWarm = d("avg_ltft_warm_pct"),
                warmUpS = if (o.isNull("warmup_s")) null else o.optLong("warmup_s"),
                health = Health(
                    restV = d("battery_rest_v"), crankV = d("battery_crank_v"), runV = d("battery_run_v"),
                    // older trips only measured with the ignition on
                    restIgnitionOn = o.optBoolean("battery_rest_ign_on", true),
                    runFromEcu = if (o.isNull("battery_run_ecu") || !o.has("battery_run_ecu")) null else o.optBoolean("battery_run_ecu"),
                    dtcs = if (o.isNull("dtcs")) null else strings("dtcs"),
                    mil = if (o.isNull("mil")) null else o.optBoolean("mil"),
                    problems = strings("health_problems"),
                    complete = true,
                ),
                warnings = strings("warnings"),
                cooldownCutShortS = if (o.isNull("cooldown_cut_short_s")) null else o.optInt("cooldown_cut_short_s"),
                logFile = if (o.isNull("log_file")) null else o.optString("log_file"),
                carId = if (!o.has("car_id") || o.isNull("car_id")) null else o.optString("car_id"),
            )
        }
    }
}

/**
 * RPM limits the RPM gauge colours use; lowered while the engine is cold.
 * Read by the gauge severity function, written by [DriveMonitor].
 */
object DriveLimits {
    @Volatile var rpmOkUntil: Double = 5000.0
    @Volatile var rpmLimit: Double = 6300.0
}
