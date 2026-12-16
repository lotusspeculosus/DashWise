package com.dashwise.drive

import android.content.Context
import com.dashwise.DebugLog
import com.dashwise.Prefs
import com.dashwise.cloud.CloudSync
import com.dashwise.elm.ObdException
import com.dashwise.elm.ObdSession
import com.dashwise.log.CsvLogger
import com.dashwise.obd.Kind
import com.dashwise.obd.LiveEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Watches the live values and runs the driving features:
 * trips (auto start/stop logging, arrival summary), engine-start health check, warm-up guide,
 * turbo cool-down timer and the "moving" flag that locks controls while driving.
 * Everything here only reads data; nothing is ever sent to the car except whitelisted reads.
 */
class DriveMonitor(
    private val context: Context,
    private val prefs: Prefs,
    private val session: ObdSession,
    private val live: LiveEngine,
    private val logger: CsvLogger,
    private val cloud: CloudSync,
    private val scope: CoroutineScope,
) {
    /** Which car is driving (set by the app container from the garage). */
    var carId: () -> String? = { null }
    /** Called for each real (not simulated, not too short) trip that was saved. */
    var onTripSaved: (TripSummary) -> Unit = {}

    private val _moving = MutableStateFlow(false)
    val moving: StateFlow<Boolean> = _moving.asStateFlow()

    private val _warmUp = MutableStateFlow(WarmUp())
    val warmUp: StateFlow<WarmUp> = _warmUp.asStateFlow()

    private val _cooldown = MutableStateFlow(Cooldown())
    val cooldown: StateFlow<Cooldown> = _cooldown.asStateFlow()

    private val _trip = MutableStateFlow<TripLive?>(null)
    val trip: StateFlow<TripLive?> = _trip.asStateFlow()

    private val _health = MutableStateFlow<Health?>(null)
    /** Health check of the current (or last) trip. */
    val health: StateFlow<Health?> = _health.asStateFlow()

    private val _trips = MutableStateFlow<List<TripSummary>>(emptyList())
    val trips: StateFlow<List<TripSummary>> = _trips.asStateFlow()

    private val _arrivals = MutableSharedFlow<TripSummary>(extraBufferCapacity = 4)
    /** Emits when a trip ends (the UI shows the arrival summary). */
    val arrivals: SharedFlow<TripSummary> = _arrivals.asSharedFlow()

    // settings (mirrored as flows so the UI updates)
    private val _autoTrips = MutableStateFlow(prefs.autoTrips)
    val autoTrips: StateFlow<Boolean> = _autoTrips.asStateFlow()
    private val _cooldownOn = MutableStateFlow(prefs.cooldownTimer)
    val cooldownOn: StateFlow<Boolean> = _cooldownOn.asStateFlow()
    private val _warmUpOn = MutableStateFlow(prefs.warmUpGuide)
    val warmUpOn: StateFlow<Boolean> = _warmUpOn.asStateFlow()
    private val _lockOn = MutableStateFlow(prefs.lockWhileDriving)
    val lockOn: StateFlow<Boolean> = _lockOn.asStateFlow()

    fun setAutoTrips(v: Boolean) { prefs.autoTrips = v; _autoTrips.value = v }
    fun setCooldownOn(v: Boolean) { prefs.cooldownTimer = v; _cooldownOn.value = v; if (!v) _cooldown.value = Cooldown() }
    fun setWarmUpOn(v: Boolean) { prefs.warmUpGuide = v; _warmUpOn.value = v }

    /** Warm-up rpm limit and turbo cool-down are Swift (Suzuki K14C) features; false for other makes. */
    @Volatile var swiftFeatures: () -> Boolean = { true }
    fun setLockOn(v: Boolean) { prefs.lockWhileDriving = v; _lockOn.value = v }

    /** Trip in progress (accumulators). */
    private class Accum(val start: Long, val startedCold: Boolean) {
        /** Started while connected to the simulator: never saved as a trip or uploaded. */
        val simulated = com.dashwise.sim.Simulator.active
        var lastTick = start
        var distanceKm = 0.0
        var maxSpeed: Double? = null
        var maxRpm: Double? = null
        var maxCoolant: Double? = null
        var maxOil: Double? = null
        var fuelL = 0.0
        var fuelSeen = false
        var maxIat: Double? = null
        var maxBoost: Double? = null
        var stftSum = 0.0; var stftN = 0
        var ltftSum = 0.0; var ltftN = 0
        var runVSum = 0.0; var runVN = 0           // ECU voltage (PID 42) while charging
        var runAdapterSum = 0.0; var runAdapterN = 0 // adapter reading (ATRV), used when the car has no PID 42
        var badVoltageTicks = 0
        var warmAt: Long? = null
        var autoLogger = false
        var logFile: String? = null
        val warnings = LinkedHashMap<String, String>()
        var health = Health()
        var healthJob: Job? = null
    }

    private var acc: Accum? = null
    private var lastRunningAt = 0L
    /** When the engine last started (running after ≥ 5 s not running). */
    private var runningSince = 0L
    private var lastReadyAt = 0L
    private var lastSpeedAt = 0L
    private var slowSince: Long? = null
    private var stoppedSince: Long? = null
    private var cooldownHandledForStop = false
    private var cooldownStartedAt = 0L
    private var cooldownDoneAt = 0L
    private val boostSamples = ArrayDeque<Pair<Long, Double>>()
    private val batterySamples = ArrayDeque<BatteryCheck.Sample>()
    private val lock = Any()

    private val tripsFile = File(context.filesDir, "trips.json")

    init {
        loadTrips()
        live.acquire(TAG) // keep live values flowing whenever the ECU is connected
        scope.launch {
            while (true) {
                try {
                    tick()
                } catch (e: Exception) {
                    DebugLog.error("DRIVE", "tick failed", e)
                }
                delay(1_000)
            }
        }
        scope.launch { batterySampler() }
    }

    // ---- main loop ---------------------------------------------------------------------------

    private fun fresh(id: String, maxAgeMs: Long): Double? {
        val r = live.readings.value[id] ?: return null
        return if (System.currentTimeMillis() - r.updatedAt <= maxAgeMs) r.value else null
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        val ready = session.state.value is ObdSession.State.Ready
        if (ready) lastReadyAt = now
        val rpm = fresh("rpm", 4_000)
        val speed = fresh("speed", 4_000)
        val running = rpm != null && rpm > 300
        if (running) {
            if (now - lastRunningAt > 5_000) runningSince = now
            lastRunningAt = now
        }

        updateMoving(speed, now)
        updateWarmUp(now)

        if (acc == null && running) startTrip(now)
        acc?.let { a ->
            accumulate(a, now, rpm, speed)
            val ended = when {
                !ready -> now - lastReadyAt > 120_000 || now - lastRunningAt > 120_000 // link gone (grace for BLE drops)
                rpm != null && rpm <= 300 -> now - lastRunningAt > 10_000             // engine off
                else -> now - lastRunningAt > 15_000                                  // ECU silent: ignition off
            }
            if (ended) endTrip(lastRunningAt)
        }
        updateCooldown(now, running, speed)
        _trip.value = acc?.let { a -> TripLive(a.start, (now - a.start) / 1000, a.distanceKm, a.maxSpeed) }
    }

    private fun updateMoving(speed: Double?, now: Long) {
        if (speed != null) lastSpeedAt = now
        when {
            speed != null && speed > 5 -> {
                _moving.value = true
                slowSince = null
            }
            speed != null && speed <= 1 -> {
                val since = slowSince ?: now.also { slowSince = it }
                if (now - since > 3_000) _moving.value = false
            }
            speed == null && now - lastSpeedAt > 10_000 -> _moving.value = false
        }
    }

    private fun updateWarmUp(now: Long) {
        if (!_warmUpOn.value || !swiftFeatures()) {
            _warmUp.value = WarmUp()
            setLimits(null)
            return
        }
        // Oil temperature: the Suzuki engine block (21 00), the standard PID 5C, else a confirmed DID named "…oil…".
        val oilSignal = live.available.value.firstOrNull { it.id == com.dashwise.obd.Signals.OIL.id && live.isSupported(it) == true }
            ?: live.available.value.firstOrNull { it.id == com.dashwise.obd.Signals.OIL_PID_ID }
            ?: live.available.value.firstOrNull { it.kind == Kind.DID && it.labelEn.contains("oil", ignoreCase = true) }
        val oil = oilSignal?.let { fresh(it.id, 20_000) }
        val (temp, source) = if (oil != null) oil to "oil" else fresh("coolant", 20_000) to "coolant"
        val level = when {
            temp == null -> WarmUp.Level.UNKNOWN
            source == "oil" && temp < 50 -> WarmUp.Level.COLD
            source == "oil" && temp < 70 -> WarmUp.Level.WARMING
            source == "coolant" && temp < 60 -> WarmUp.Level.COLD
            source == "coolant" && temp < 75 -> WarmUp.Level.WARMING
            else -> WarmUp.Level.WARM
        }
        setLimits(level)
        val limit = when (level) {
            WarmUp.Level.COLD -> 3000
            WarmUp.Level.WARMING -> 4000
            else -> null
        }
        _warmUp.value = WarmUp(level, temp, source, limit)
        acc?.let { a -> if (a.startedCold && a.warmAt == null && level == WarmUp.Level.WARM) a.warmAt = now }
    }

    private fun setLimits(level: WarmUp.Level?) {
        when (level) {
            WarmUp.Level.COLD -> { DriveLimits.rpmOkUntil = 2500.0; DriveLimits.rpmLimit = 3000.0 }
            WarmUp.Level.WARMING -> { DriveLimits.rpmOkUntil = 3500.0; DriveLimits.rpmLimit = 4000.0 }
            else -> { DriveLimits.rpmOkUntil = 5000.0; DriveLimits.rpmLimit = 6300.0 }
        }
    }

    private fun accumulate(a: Accum, now: Long, rpm: Double?, speed: Double?) {
        val dt = (now - a.lastTick).coerceIn(0, 5_000) / 1000.0
        a.lastTick = now
        if (speed != null) {
            a.distanceKm += speed * dt / 3600.0
            a.maxSpeed = maxOf(a.maxSpeed ?: speed, speed)
        }
        if (rpm != null) a.maxRpm = maxOf(a.maxRpm ?: rpm, rpm)
        fresh(com.dashwise.obd.Signals.FUEL_RATE.id, 5_000)?.let { lh ->
            a.fuelL += lh * dt / 3600.0
            a.fuelSeen = true
        }
        val coolant = fresh("coolant", 20_000)
        val iat = fresh("iat", 20_000)
        val boost = fresh("boost", 4_000)
        fresh(com.dashwise.obd.Signals.OIL.id, 20_000)?.let {
            a.maxOil = maxOf(a.maxOil ?: it, it)
            if (it > 130) a.warnings.putIfAbsent("oil", String.format(Locale.ROOT, "Oil temperature reached %.0f °C", it))
        }
        coolant?.let {
            a.maxCoolant = maxOf(a.maxCoolant ?: it, it)
            if (it > 105) a.warnings.putIfAbsent("coolant", String.format(Locale.ROOT, "Coolant reached %.0f °C", it))
        }
        iat?.let {
            a.maxIat = maxOf(a.maxIat ?: it, it)
            if (it > 70) a.warnings.putIfAbsent("iat", String.format(Locale.ROOT, "Intake air reached %.0f °C", it))
        }
        boost?.let {
            a.maxBoost = maxOf(a.maxBoost ?: it, it)
        }
        val warm = coolant != null && coolant >= 75
        if (warm) {
            fresh("stft", 4_000)?.let { a.stftSum += it; a.stftN++ }
            fresh("ltft", 20_000)?.let {
                a.ltftSum += it; a.ltftN++
                if (abs(it) > 15) a.warnings.putIfAbsent("ltft", String.format(Locale.ROOT, "Long-term fuel trim reached %.1f %%", it))
            }
        }
        // Charging voltage: only while the engine runs (not the rows after it stopped) and not in the
        // first 30 s after each start. The ECU's own voltage (PID 42) when the car has it – the
        // adapter's reading is ~0.7 V low under load – else the adapter with wider limits.
        if (BatteryCheck.countsAsCharging(rpm, now, runningSince)) {
            val ecuV = fresh(com.dashwise.obd.Signals.ECU_VOLTAGE_ID, 20_000)
            val v = ecuV ?: fresh("battery", 20_000)
            if (v != null) {
                val fromEcu = ecuV != null
                if (fromEcu) { a.runVSum += v; a.runVN++ } else { a.runAdapterSum += v; a.runAdapterN++ }
                if (!BatteryCheck.readingOk(v, fromEcu)) a.badVoltageTicks++ else a.badVoltageTicks = 0
                if (a.badVoltageTicks >= 10) {
                    a.warnings.putIfAbsent("voltage", String.format(Locale.ROOT, "Battery voltage %.1f V while driving", v))
                }
            }
        } else {
            a.badVoltageTicks = 0
        }
    }

    // ---- trips ---------------------------------------------------------------------------------

    private fun startTrip(now: Long) {
        val level = _warmUp.value.level
        val a = Accum(now, startedCold = level == WarmUp.Level.COLD || level == WarmUp.Level.WARMING)
        acc = a
        live.resetExtremes() // peak values on the gauges are per trip
        DebugLog.log("DRIVE", "trip started (engine running)")

        // Battery: resting = before the ignition if the adapter was awake then, else with the ignition
        // on (labelled so); cranking = lowest just before the start. See BatteryCheck.
        val samples = synchronized(lock) { batterySamples.toList() }
        val bat = BatteryCheck.atStart(samples, now)
        a.health = Health(restV = bat.restV, crankV = bat.crankV, restIgnitionOn = bat.restIgnitionOn)
        _health.value = a.health

        if (_autoTrips.value && !logger.state.value.recording) {
            val ids = prefs.logSignals
            val signals = live.available.value.filter { it.id in ids }.ifEmpty { live.available.value.take(8) }
            logger.start(signals)
            a.autoLogger = true
        }

        a.healthJob = scope.launch {
            delay(5_000)
            val dtcs = try {
                session.readDtcs().values.flatten().distinct()
            } catch (e: ObdException) {
                null
            }
            val mil = try {
                session.request(session.obdHeader, "0101").positive(0x01, intArrayOf(0x01), session.obdRx)
                    ?.firstOrNull()?.let { (it and 0x80) != 0 }
            } catch (e: ObdException) {
                null
            }
            a.health = a.health.copy(dtcs = dtcs, mil = mil)
            _health.value = finishHealth(a, complete = false)
            delay(55_000) // charging voltage after about a minute of running
            a.health = finishHealth(a, complete = true)
            _health.value = a.health
            DebugLog.log("DRIVE", "health check: ${a.health}")
        }
    }

    private fun finishHealth(a: Accum, complete: Boolean): Health {
        val fromEcu = a.runVN > 0
        val runV = when {
            fromEcu -> a.runVSum / a.runVN
            a.runAdapterN > 0 -> a.runAdapterSum / a.runAdapterN
            else -> null
        }
        val h = a.health.copy(runV = runV, runFromEcu = runV?.let { fromEcu })
        val problems = buildList {
            h.restV?.let {
                if (BatteryCheck.restLow(it, h.restIgnitionOn)) add(
                    String.format(Locale.ROOT, if (h.restIgnitionOn) "Battery low with the ignition on (%.1f V)" else "Battery low with the engine off (%.1f V)", it),
                )
            }
            h.crankV?.let { if (it < 9.6) add(String.format(Locale.ROOT, "Weak cranking voltage (%.1f V): battery or starter", it)) }
            h.runV?.let {
                if (!BatteryCheck.chargingOk(it, fromEcu)) add(
                    String.format(Locale.ROOT, if (fromEcu) "Charging voltage out of range (%.1f V)" else "Charging voltage out of range (%.1f V at the adapter)", it),
                )
            }
            h.dtcs?.let { if (it.isNotEmpty()) add("Stored trouble codes: " + it.joinToString(", ")) }
            if (h.mil == true) add("Check-engine light is on")
        }
        return h.copy(problems = problems, complete = complete || h.complete)
    }

    private fun endTrip(endTime: Long) {
        val a = acc ?: return
        acc = null
        a.healthJob?.cancel()
        a.health = finishHealth(a, complete = true)
        _health.value = a.health
        if (a.autoLogger) {
            a.logFile = logger.state.value.file?.name
            logger.stop()
        }
        val cd = _cooldown.value
        val cutShort = if (cd.active && !cd.done && cd.remainingS > 0) cd.remainingS else null
        _cooldown.value = Cooldown()
        val durationS = (endTime - a.start) / 1000
        val summary = TripSummary(
            start = a.start,
            end = endTime,
            distanceKm = a.distanceKm,
            avgSpeed = if (durationS > 0) a.distanceKm / (durationS / 3600.0) else null,
            maxSpeed = a.maxSpeed,
            maxRpm = a.maxRpm,
            maxCoolant = a.maxCoolant,
            maxOil = a.maxOil,
            fuelUsedL = if (a.fuelSeen) a.fuelL else null,
            fuelCost = if (a.fuelSeen && prefs.fuelPrice > 0) a.fuelL * prefs.fuelPrice else null,
            maxIat = a.maxIat,
            maxBoost = a.maxBoost,
            avgStftWarm = if (a.stftN > 0) a.stftSum / a.stftN else null,
            avgLtftWarm = if (a.ltftN > 0) a.ltftSum / a.ltftN else null,
            warmUpS = a.warmAt?.let { (it - a.start) / 1000 },
            health = a.health,
            warnings = a.warnings.values.toList() +
                listOfNotNull(cutShort?.let { "Engine switched off $it s before the turbo cool-down finished" }),
            cooldownCutShortS = cutShort,
            logFile = a.logFile,
            carId = carId(),
        )
        DebugLog.log("DRIVE", "trip ended: ${durationS}s, ${"%.1f".format(Locale.ROOT, a.distanceKm)} km, warnings=${summary.warnings.size}")
        if (durationS < 60 && a.distanceKm < 0.2) return // ignore very short starts
        if (a.simulated) {
            // Simulated drive: show the arrival card, but keep it out of the real trip history and uploads.
            _arrivals.tryEmit(summary)
            return
        }
        _trips.value = (listOf(summary) + _trips.value).take(300)
        runCatching { onTripSaved(summary) }.onFailure { DebugLog.error("DRIVE", "trip hook failed", it) }
        scope.launch(Dispatchers.IO) {
            saveTrips()
            val dir = File(context.getExternalFilesDir(null), "trips").apply { mkdirs() }
            val file = File(dir, "trip_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(a.start)) + ".json")
            file.writeText(summary.toJson().toString(2))
            cloud.onFileFinished(file, "trip")
        }
        _arrivals.tryEmit(summary)
    }

    // ---- turbo cool-down -----------------------------------------------------------------------

    private fun updateCooldown(now: Long, running: Boolean, speed: Double?) {
        fresh("boost", 4_000)?.let { boostSamples.addLast(now to it) }
        while (boostSamples.isNotEmpty() && boostSamples.first().first < now - 180_000) boostSamples.removeFirst()

        stoppedSince = if (running && speed != null && speed < 1) (stoppedSince ?: now) else null
        if (stoppedSince == null && (speed ?: 0.0) > 3) cooldownHandledForStop = false
        if (!_cooldownOn.value || !swiftFeatures()) return

        val cd = _cooldown.value
        val since = stoppedSince
        if (running && since != null && now - since >= 2_000 && !cd.active && !cooldownHandledForStop) {
            cooldownHandledForStop = true
            val maxBoost = boostSamples.filter { it.first > now - 120_000 }.maxOfOrNull { it.second } ?: 0.0
            val secs = when {
                maxBoost >= 0.8 -> 60
                maxBoost >= 0.4 -> 30
                else -> 0
            }
            if (secs > 0) {
                cooldownStartedAt = now
                _cooldown.value = Cooldown(active = true, remainingS = secs, totalS = secs)
                DebugLog.log("DRIVE", "turbo cool-down ${secs}s (max boost ${"%.2f".format(Locale.ROOT, maxBoost)} bar)")
            }
            return
        }
        if (cd.active && !cd.done) {
            if (speed != null && speed > 3) {
                _cooldown.value = Cooldown() // drove off again
            } else {
                val remaining = cd.totalS - ((now - cooldownStartedAt) / 1000).toInt()
                if (remaining <= 0) {
                    _cooldown.value = cd.copy(remainingS = 0, done = true)
                    cooldownDoneAt = now
                } else {
                    _cooldown.value = cd.copy(remainingS = remaining)
                }
            }
        } else if (cd.done && now - cooldownDoneAt > 20_000) {
            _cooldown.value = Cooldown()
        }
    }

    // ---- battery sampling while the engine is off ---------------------------------------------

    /**
     * Adapter voltage (ATRV, adapter-only – nothing goes on the bus) between trips. With the ECU
     * answering = ignition on (every 250 ms, for rest + cranking). With the adapter awake but the
     * engine ECU silent = ignition off: every 3 s, the real resting voltage.
     */
    private suspend fun batterySampler() {
        while (true) {
            val st = session.state.value
            val ignitionOn = st is ObdSession.State.Ready
            val ignitionOff = st is ObdSession.State.InitFailed && !st.ecuAnswered && !st.adapterRejected
            if (acc == null && (ignitionOn || ignitionOff)) {
                val v = try {
                    LiveEngine.parseVolts(session.at("ATRV", 800))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null // link dropped or adapter busy: next round
                }
                if (v != null) {
                    val now = System.currentTimeMillis()
                    synchronized(lock) {
                        batterySamples.addLast(BatteryCheck.Sample(now, v, ignitionOn))
                        while (batterySamples.isNotEmpty() && batterySamples.first().at < now - BatteryCheck.KEEP_MS) batterySamples.removeFirst()
                    }
                }
                delay(if (ignitionOn) 250 else 3_000)
            } else {
                delay(1_000)
            }
        }
    }

    // ---- persistence ---------------------------------------------------------------------------

    fun deleteTrip(start: Long) {
        _trips.value = _trips.value.filterNot { it.start == start }
        scope.launch(Dispatchers.IO) {
            saveTrips()
            tripFileFor(start).delete() // otherwise the rebuild at start-up would bring it back
        }
    }

    private fun tripsDir() = File(context.getExternalFilesDir(null), "trips")

    private fun tripFileFor(start: Long) =
        File(tripsDir(), "trip_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date(start)) + ".json")

    private fun saveTrips() {
        synchronized(tripsFile) {
            val arr = JSONArray()
            _trips.value.forEach { arr.put(it.toJson()) }
            val tmp = File(tripsFile.parentFile, tripsFile.name + ".tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(tripsFile)
        }
    }

    /**
     * The trip list (trips.json) plus every individual trip file in trips/. A trip that is missing
     * from the list (damaged or overwritten file) is taken from its own file, so trips are never lost.
     */
    private fun loadTrips() {
        val fromList = try {
            if (tripsFile.exists()) {
                val arr = JSONArray(tripsFile.readText())
                List(arr.length()) { TripSummary.fromJson(arr.getJSONObject(it)) }
            } else emptyList()
        } catch (e: Exception) {
            DebugLog.error("DRIVE", "could not read trips.json – rebuilding from the trip files", e)
            emptyList()
        }
        val known = fromList.map { it.start }.toHashSet()
        val fromFiles = tripsDir().listFiles { f -> f.name.startsWith("trip_") && f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { f -> runCatching { TripSummary.fromJson(org.json.JSONObject(f.readText())) }.getOrNull() }
            .filter { it.start !in known }
        _trips.value = (fromList + fromFiles).sortedByDescending { it.start }.take(300)
        if (fromFiles.isNotEmpty()) {
            DebugLog.log("DRIVE", "restored ${fromFiles.size} trip(s) from their own files")
            saveTrips()
        }
    }

    companion object {
        private const val TAG = "drive"

        fun median(values: List<Double>): Double? {
            if (values.isEmpty()) return null
            val s = values.sorted()
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
        }
    }
}
