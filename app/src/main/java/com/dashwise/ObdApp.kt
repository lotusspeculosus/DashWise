package com.dashwise

import android.app.Application
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.dashwise.ble.BleScanner
import com.dashwise.ble.BleTransport
import com.dashwise.data.AppDatabase
import com.dashwise.data.KnownDeviceEntity
import com.dashwise.decode.DecodeRecorder
import com.dashwise.decode.DidDatabase
import com.dashwise.decode.Formula
import com.dashwise.elm.ObdSession
import com.dashwise.log.CsvLogger
import com.dashwise.obd.LiveEngine
import com.dashwise.obd.Signals
import com.dashwise.scan.DidKey
import com.dashwise.scan.DidPoller
import com.dashwise.scan.Mode22Scanner
import com.dashwise.service.ObdService
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class ObdApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        DebugLog.init(this)
        com.dashwise.i18n.I18n.init(this)
        container = AppContainer(this)
        if (com.dashwise.BuildConfig.ENABLE_ANDROID_AUTO) com.dashwise.auto.AutoLauncher.start(this, container)
        DebugLog.log("App", "Android Auto " + if (com.dashwise.BuildConfig.ENABLE_ANDROID_AUTO) "enabled in this build" else "not in this build")
        AppVisibility.track(this)
        if (container.updater.available && container.prefs.autoUpdate) {
            com.dashwise.update.UpdateJobService.schedule(this)
            // Only once the app is on screen: a process started in the background (Bluetooth wake-up,
            // a job) often has no network yet ("unable to resolve host"). The scheduled job, with its
            // network requirement, covers the background.
            container.scope.launch {
                AppVisibility.visible.first { it }
                container.updater.checkSoon() // at most every few hours, see Updater
            }
        }
    }
}

/** Whether one of the app's screens is started (on screen). */
object AppVisibility {
    private val _visible = kotlinx.coroutines.flow.MutableStateFlow(false)
    val visible: kotlinx.coroutines.flow.StateFlow<Boolean> = _visible

    private var started = 0

    fun track(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) { started++; _visible.value = true }
            override fun onActivityStopped(a: android.app.Activity) { started = maxOf(0, started - 1); _visible.value = started > 0 }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) = Unit
            override fun onActivityResumed(a: android.app.Activity) = Unit
            override fun onActivityPaused(a: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) = Unit
            override fun onActivityDestroyed(a: android.app.Activity) = Unit
        })
    }
}

/** App-wide singletons. They live as long as the process; the foreground service keeps it alive. */
class AppContainer(val app: Application) {
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
            Log.e("DashWise", "Uncaught", e)
            DebugLog.error("ERROR", "Uncaught exception in background task", e)
        },
    )
    val prefs = Prefs(app)
    val layouts = LayoutStore(prefs)
    val db = AppDatabase.build(app)
    val didDatabase = DidDatabase(app)

    /** Which car-screen warnings were already shown; shared by the tiles and the dashboard. */
    val carAlerts = com.dashwise.auto.CarAlerts()

    val bleScanner = BleScanner(app)
    val transport = BleTransport(app, scope)
    val session = ObdSession(transport, scope, prefs.protocolMemory())
    val live = LiveEngine(session, scope).also { it.boostFirst = prefs.boostFirst }
    val logger = CsvLogger(app, live, scope)
    val scanner = Mode22Scanner(app, session, db.scanDao(), scope)
    val poller = DidPoller(session, db.scanDao(), scope, live)
    val recorder = DecodeRecorder(app, live, poller, scope)
    val cloud = com.dashwise.cloud.CloudSync(app, prefs, scope)
    val drive = com.dashwise.drive.DriveMonitor(app, prefs, session, live, logger, cloud, scope)
    /** Lets go of the adapter after the car is switched off, so it can sleep (see drive/ParkRules). */
    val parking = com.dashwise.drive.ParkWatcher(
        prefs, transport, session, live, scope,
        onPark = { disconnect() },
        onBack = {
            val address = prefs.lastAddress
            if (address != null && bleScanner.isBluetoothOn &&
                com.dashwise.ui.connect.hasBluetoothPermissions(app)
            ) connect(address, prefs.lastName)
        },
    )

    val garage = com.dashwise.garage.GarageStore(app, prefs, scope)
    val outbox = com.dashwise.contrib.Outbox(app, cloud, scope)
    val compat = com.dashwise.compat.CompatManager(app, prefs, session, live, cloud, outbox, scope)

    /**
     * The make of the connected car (from the VIN's maker code), or of the car used last. Null when
     * no VIN is known: then nothing is switched off.
     */
    val carBrand: StateFlow<String?> = kotlinx.coroutines.flow.combine(session.state, garage.activeCar) { st, car ->
        val vin = (st as? ObdSession.State.Ready)?.vin?.takeIf { com.dashwise.garage.Vin.plausible(it) }
        (vin ?: car.wmi)?.let { com.dashwise.garage.Vin.maker(it) ?: com.dashwise.compat.CompatReport.OTHER }
    }.stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)

    /**
     * Swift features (Suzuki engine data block 21 00 / oil temperature, warm-up rpm limit, turbo
     * cool-down): on for Suzuki, and while the make is unknown; "Not available for this car" for
     * any other make.
     */
    val swiftFeatures: StateFlow<Boolean> = carBrand.map { it == null || it == "Suzuki" }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, true)
    val profiles = com.dashwise.deepscan.ProfileStore(app, cloud, didDatabase, scope)
    val deepScan = com.dashwise.deepscan.DeepScanManager(app, prefs, session, live, cloud, outbox, compat, profiles, scope)
    val updater = com.dashwise.update.Updater(app, prefs, cloud, scope)
    /** Trips of the car that is selected now. */
    val activeTrips = kotlinx.coroutines.flow.combine(drive.trips, garage.activeId) { t, id -> garage.tripsFor(id, t) }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    init {
        live.fuelType = { com.dashwise.obd.FuelType.of(prefs.fuelType) }
        live.localBlocksAllowed = { swiftFeatures.value }
        drive.swiftFeatures = { swiftFeatures.value }
        outbox.kick() // anything left from last time
        // The published DID profile of the current make: downloaded on start and when the car changes.
        scope.launch { carBrand.collect { profiles.use(it) } }
        drive.carId = { garage.activeId.value }
        drive.onTripSaved = { garage.onTrip(it) }
        garage.checkDates()
        // A connected car is recognised by its VIN; its own odometer (PID A6) is used when it has one.
        scope.launch {
            kotlinx.coroutines.flow.combine(session.state, live.supported) { st, sup -> st to sup }
                .distinctUntilChanged()
                .collect { (st, sup) ->
                    if (st !is ObdSession.State.Ready || com.dashwise.sim.Simulator.active) return@collect
                    garage.onVin(st.vin)
                    if (sup != null && 0xA6 in sup) {
                        runCatching { session.readOdometer() }.getOrNull()?.let { garage.onCarOdometer(it) }
                    }
                }
        }
    }
    val localIdTest = com.dashwise.scan.LocalIdTest(session, live, scope, app.getExternalFilesDir("debug"))

    init {
        // The adapter stayed unreachable for half an hour: stop the foreground service (and its
        // wake lock) too. Opening the app or Android Auto connects again.
        transport.onGaveUp = {
            logger.stop()
            recorder.stop()
            app.stopService(Intent(app, ObdService::class.java))
        }
        logStateChanges()
        // The first time the engine answers the 21 00 data block: offer it in the Decode tool (once;
        // re-adding would reset the user's tick).
        scope.launch {
            var offered = false
            live.engineBlock.collect { b ->
                if (b == null || offered) return@collect
                offered = true
                val dao = db.scanDao()
                if (dao.resultsNow().none { com.dashwise.obd.EngineBlock.isWholeBlock(it.header, it.did) }) {
                    val hex = b.second.joinToString("") { String.format(java.util.Locale.ROOT, "%02X", it) }
                    dao.upsertResult(
                        com.dashwise.data.DidResultEntity(
                            com.dashwise.obd.EngineBlock.HEADER, com.dashwise.obd.EngineBlock.BLOCK_DID, 0, hex, "6100$hex",
                            b.second.size, b.first, b.first,
                        ),
                    )
                    DebugLog.log("DECODE", "engine data block 21 00 added to the Decode tool (${b.second.size} bytes)")
                }
            }
        }
        // Only what is on screen (current layout) and on the car display is polled, plus the essentials.
        scope.launch {
            kotlinx.coroutines.flow.combine(layouts.layouts, layouts.current) { all, cur -> all[cur].orEmpty().map { it.signalId } }
                .distinctUntilChanged()
                .collect { live.setWanted(com.dashwise.obd.PollPlan.SCREEN, it) }
        }
        // Android Auto: the values on the car screen (only in builds with Android Auto).
        if (BuildConfig.ENABLE_ANDROID_AUTO) scope.launch {
            kotlinx.coroutines.flow.combine(layouts.autoTiles, layouts.autoTileCount) { tiles, n -> tiles.take(n) }
                .distinctUntilChanged()
                .collect { tiles -> live.setWanted("auto", tiles) }
        }
        live.restoreSupported(prefs.supportedPids)
        scope.launch { live.supported.collect { if (it != null && it != prefs.supportedPids) prefs.supportedPids = it } }
        // Once the supported PIDs are known: save a car profile and send it to the server if it changed.
        scope.launch {
            kotlinx.coroutines.flow.combine(live.supported, session.state) { sup, st -> sup to st }
                .collect { (sup, st) ->
                    if (sup != null && st is ObdSession.State.Ready) CarProfile.publish(this@AppContainer, sup, st)
                }
        }
        // Confirmed DIDs become normal gauges on the Live screen.
        scope.launch {
            db.userDidDao().confirmed().collect { list ->
                live.setCustomSignals(
                    list.mapNotNull { d ->
                        Formula.tryParse(d.formula)?.let { f -> Signals.forDid(d.header, d.did, d.name, d.unit, f) }
                    },
                )
            }
        }
    }

    /** Connection, ECU, logger, recorder and scanner events go to the debug log file. */
    private fun logStateChanges() {
        scope.launch { transport.state.collect { DebugLog.log("LINK", it.toString()) } }
        scope.launch { session.state.collect { DebugLog.log("SESSION", it.toString()) } }
        scope.launch {
            live.supported.collect { set ->
                if (set != null) DebugLog.log("PIDS", "ECU supports mode 01 PIDs: " + set.sorted().joinToString(" ") { com.dashwise.elm.hex2(it) })
            }
        }
        // When a log or recording finishes, it is also queued for upload (if auto-upload is on).
        scope.launch {
            logger.state.map { it.recording to it.file }.distinctUntilChanged().collect { (on, file) ->
                DebugLog.log("LOGGER", if (on) "recording to ${file?.name}" else "stopped (${file?.name})")
                if (!on && file != null) cloud.onFileFinished(file, "log")
            }
        }
        scope.launch {
            recorder.state.map { it.recording to it.file }.distinctUntilChanged().collect { (on, file) ->
                DebugLog.log("DECODE", if (on) "recording to ${file?.name}" else "stopped (${file?.name})")
                if (!on && file != null) cloud.onFileFinished(file, "decode")
            }
        }
        scope.launch {
            scanner.progress.map { Triple(it.running, it.paused, it.waitingForLink) }.distinctUntilChanged().collect { (running, paused, waiting) ->
                val p = scanner.progress.value
                DebugLog.log(
                    "SCAN",
                    "running=$running paused=$paused waitingForLink=$waiting at ${com.dashwise.elm.hex4(p.current)} " +
                        "found=${p.found} negative=${p.negative} noReply=${p.noReply}",
                )
            }
        }
        scope.launch {
            scanner.progress.map { it.lastEvent }.distinctUntilChanged().collect { e -> if (e != null) DebugLog.log("SCAN", e) }
        }
    }

    /** Name from the user's confirmed DIDs or the bundled DID database. */
    fun knownName(key: DidKey, confirmed: Map<DidKey, String>): String? =
        confirmed[key] ?: didDatabase.find(key.header, key.did)?.name

    fun connect(address: String, name: String?) {
        when {
            com.dashwise.ble.AdapterNames.knownNotObd(name) -> DebugLog.log("BLE", "note: the picked device looks like it is not an OBD adapter")
            com.dashwise.ble.AdapterNames.isCarista(name) -> DebugLog.log("BLE", "note: Carista adapter (other users' logs: refuses standard OBD outside the Carista app)")
        }
        if (address != com.dashwise.sim.Simulator.ADDRESS) { // the simulator is never remembered for auto-connect
            prefs.lastAddress = address
            prefs.lastName = name
            scope.launch { db.deviceDao().upsert(KnownDeviceEntity(address, name, System.currentTimeMillis())) }
        }
        parking.clear()
        ContextCompat.startForegroundService(app, Intent(app, ObdService::class.java))
        transport.connect(address)
    }

    fun disconnect() {
        logger.stop()
        recorder.stop()
        transport.disconnect()
        app.stopService(Intent(app, ObdService::class.java))
    }
}
