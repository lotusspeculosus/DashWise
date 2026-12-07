package com.dashwise.ui.decode


import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dashwise.data.DidResultEntity
import com.dashwise.data.DidStatus
import com.dashwise.data.UserDidEntity
import com.dashwise.decode.Analyzer
import com.dashwise.decode.Formula
import com.dashwise.decode.KnownDid
import com.dashwise.decode.RecordingData
import com.dashwise.decode.Suggestion
import com.dashwise.obd.Signals
import com.dashwise.scan.DidKey
import com.dashwise.ui.container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class AnalysisInfo(
    val file: File,
    val durationMs: Long = 0,
    val dids: Int = 0,
    val analyzing: Boolean = false,
    val error: String? = null,
)

class DecodeViewModel(app: Application) : AndroidViewModel(app) {
    private val c = container

    val results: StateFlow<List<DidResultEntity>> =
        c.db.scanDao().results().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val userDids: StateFlow<List<UserDidEntity>> =
        c.db.userDidDao().all().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val watched = c.poller.watched
    val live = c.poller.live
    val recorder = c.recorder.state
    val recordings = c.recorder.files
    val sessionState = c.session.state

    /** Problems in assets/did_database.json (typos, bad formulas). */
    val databaseErrors: List<String> = c.didDatabase.entries.let { c.didDatabase.loadErrors }
    val databaseSize: Int = c.didDatabase.entries.size

    private val _suggestions = MutableStateFlow<List<Suggestion>>(emptyList())
    val suggestions: StateFlow<List<Suggestion>> = _suggestions.asStateFlow()

    private val _analysis = MutableStateFlow<AnalysisInfo?>(null)
    val analysis: StateFlow<AnalysisInfo?> = _analysis.asStateFlow()

    private var lastData: RecordingData? = null

    init {
        // While recording, refresh the suggestions every 15 s.
        viewModelScope.launch {
            c.recorder.state.map { it.recording to it.file }.distinctUntilChanged().collectLatest { (recording, file) ->
                if (recording && file != null) {
                    while (true) {
                        delay(15_000)
                        analyze(file)
                    }
                }
            }
        }
        // Analyse the newest recording on first open.
        c.recorder.files.value.firstOrNull()?.let { analyze(it) }
    }

    fun setVisible(visible: Boolean) = if (visible) c.poller.acquire("ui") else c.poller.release("ui")

    fun setWatched(r: DidResultEntity, watched: Boolean) {
        viewModelScope.launch { c.db.scanDao().setWatched(r.header, r.did, watched) }
    }

    fun clearWatched() {
        viewModelScope.launch { c.db.scanDao().clearWatched() }
    }

    fun resetLiveStats() = c.poller.resetStats()

    fun startRecording() = c.recorder.start()

    fun stopRecording() {
        val file = c.recorder.state.value.file
        c.recorder.stop()
        if (file != null) {
            viewModelScope.launch {
                delay(400) // let the writer close
                analyze(file)
            }
        }
    }

    fun deleteRecording(f: File) {
        c.recorder.delete(f)
        if (_analysis.value?.file == f) {
            _analysis.value = null
            _suggestions.value = emptyList()
        }
    }

    fun analyze(file: File) {
        viewModelScope.launch {
            _analysis.value = (_analysis.value?.takeIf { it.file == file } ?: AnalysisInfo(file)).copy(analyzing = true, error = null)
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val data = RecordingData.load(file)
                    data to Analyzer.analyze(data)
                }
            }
            result.onSuccess { (data, list) ->
                lastData = data
                _suggestions.value = list
                _analysis.value = AnalysisInfo(file, data.durationMs, data.dids.size, analyzing = false)
            }.onFailure {
                _analysis.value = AnalysisInfo(file, analyzing = false, error = it.message ?: "Analysis failed")
            }
        }
    }

    // ---- community decodes ----------------------------------------------------------------------

    data class CommunityState(
        val share: Boolean = false,
        val busy: Boolean = false,
        val message: String? = null,
        val list: List<com.dashwise.community.Community.Decode>? = null,
    )

    private val _community = MutableStateFlow(CommunityState(share = c.prefs.communityShare))
    val community: StateFlow<CommunityState> = _community.asStateFlow()

    /** The car family of the car in use (null until its VIN has been read once). */
    val family: com.dashwise.community.Community.Family? get() = c.garage.active.let { car ->
        car.familyKey?.let { com.dashwise.community.Community.Family(it, car.familyLabel ?: "Car") }
    }
    val serverAvailable: Boolean get() = c.cloud.canSendFeedback

    fun setCommunityShare(on: Boolean) {
        c.prefs.communityShare = on
        _community.value = _community.value.copy(share = on)
        if (on) shareNow()
    }

    fun shareNow(quiet: Boolean = false) {
        val fam = family ?: run {
            if (!quiet) _community.value = _community.value.copy(message = "Connect to the car once so DashWise can read its VIN.")
            return
        }
        viewModelScope.launch {
            val mine = com.dashwise.community.Community.toShare(c.db.userDidDao().all().first(), c.prefs.communityAdopted)
            if (mine.isEmpty()) {
                if (!quiet) _community.value = _community.value.copy(message = "Nothing to share yet: confirm a decode first.")
                return@launch
            }
            if (!quiet) _community.value = _community.value.copy(busy = true, message = null)
            val msg = try {
                val n = c.cloud.shareDecodes(fam.key, fam.label, c.prefs.installId, mine)
                "Shared $n decode" + (if (n == 1) "" else "s") + ". Thank you!"
            } catch (e: Exception) {
                "Could not share: ${e.message}"
            }
            if (!quiet) _community.value = _community.value.copy(busy = false, message = msg)
            com.dashwise.DebugLog.log("COMMUNITY", msg)
        }
    }

    fun fetchCommunity() {
        val fam = family ?: run {
            _community.value = _community.value.copy(message = "Connect to the car once so DashWise can read its VIN.")
            return
        }
        _community.value = _community.value.copy(busy = true, message = null)
        viewModelScope.launch {
            _community.value = try {
                val list = c.cloud.communityDecodes(fam.key)
                _community.value.copy(busy = false, list = list, message = if (list.isEmpty()) "No shared decodes for ${fam.label} yet." else null)
            } catch (e: Exception) {
                _community.value.copy(busy = false, message = "Could not load: ${e.message}")
            }
        }
    }

    /** The bytes last seen for a DID or engine-block byte (for the formula preview); empty if never seen. */
    fun sampleFor(header: String, did: Int): IntArray {
        if (com.dashwise.obd.EngineBlock.isBlock(header)) {
            val block = c.live.engineBlock.value?.second ?: results.value.firstOrNull { com.dashwise.obd.EngineBlock.isWholeBlock(it.header, it.did) }
                ?.dataHex?.chunked(2)?.mapNotNull { it.toIntOrNull(16) }?.toIntArray()
            return block?.let { com.dashwise.obd.EngineBlock.slice(it, did) } ?: IntArray(0)
        }
        live.value[DidKey(header, did)]?.bytes?.takeIf { it.isNotEmpty() }?.let { return it }
        return results.value.firstOrNull { it.header == header && it.did == did }?.dataHex
            ?.chunked(2)?.mapNotNull { it.toIntOrNull(16) }?.toIntArray() ?: IntArray(0)
    }

    /** The user checked a community decode and saves it as their own (never shared back). */
    fun adopt(d: com.dashwise.community.Community.Decode, name: String, unit: String, formula: String): String? {
        val err = confirm(DidKey(d.header, d.did), name, unit, formula, share = false)
        if (err == null) c.prefs.communityAdopted = c.prefs.communityAdopted + com.dashwise.community.Community.key(d.header, d.did)
        return err
    }

    fun known(key: DidKey): KnownDid? = c.didDatabase.find(key.header, key.did)

    /** Saves a confirmed DID. Returns an error message when the formula does not parse. */
    fun confirm(key: DidKey, name: String, unit: String, formula: String, share: Boolean = true): String? {
        val f = Formula.tryParse(formula) ?: return "Formula does not parse. Use A, B, C … and + - * / ( )."
        if (name.isBlank()) return "Give it a name."
        viewModelScope.launch {
            c.db.userDidDao().upsert(
                UserDidEntity(key.header, key.did, DidStatus.CONFIRMED, name.trim(), unit.trim(), f.text, System.currentTimeMillis()),
            )
            c.layouts.addEverywhere(Signals.didSignalId(key.header, key.did))
            if (share) {
                // Confirmed it yourself: it is no longer "taken from the community".
                c.prefs.communityAdopted = c.prefs.communityAdopted - com.dashwise.community.Community.key(key.header, key.did)
                if (c.prefs.communityShare) shareNow(quiet = true)
            }
        }
        return null
    }

    fun reject(s: Suggestion) {
        viewModelScope.launch {
            c.db.userDidDao().upsert(
                UserDidEntity(s.key.header, s.key.did, DidStatus.REJECTED, s.suggestedName, s.unit, s.formula ?: "A", System.currentTimeMillis()),
            )
            c.layouts.removeEverywhere(Signals.didSignalId(s.key.header, s.key.did))
        }
    }

    fun clearVerdict(key: DidKey) {
        viewModelScope.launch {
            c.db.userDidDao().delete(key.header, key.did)
            c.layouts.removeEverywhere(Signals.didSignalId(key.header, key.did))
        }
    }

    fun summaryText(): String {
        val data = lastData ?: return "No analysed recording yet."
        val users = userDids.value
        return Analyzer.summaryText(
            _suggestions.value, data,
            verdictFor = { key ->
                val u = users.firstOrNull { it.header == key.header && it.did == key.did }
                when (u?.status) {
                    DidStatus.CONFIRMED -> "CONFIRMED by user as \"${u.name}\" = ${u.formula} ${u.unit}".trimEnd()
                    DidStatus.REJECTED -> "REJECTED by user"
                    else -> "GUESS (not confirmed)"
                }
            },
            knownName = { key -> known(key)?.let { "${it.name} = ${it.formula} ${it.unit}".trimEnd() } },
        )
    }

    /** Writes the summary next to the recording and returns [csv, txt] for sharing. */
    suspend fun exportFiles(): List<File> = withContext(Dispatchers.IO) {
        val info = _analysis.value ?: return@withContext emptyList()
        val dir = File(getApplication<Application>().getExternalFilesDir(null), "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val txt = File(dir, "decode_summary_$stamp.txt")
        txt.writeText(summaryText())
        listOf(info.file, txt)
    }
}
