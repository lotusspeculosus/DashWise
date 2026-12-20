package com.dashwise.cloud

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.dashwise.DebugLog
import com.dashwise.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Upload queue + analysis requests for your own API.
 *
 * - Finished logs and decode recordings are queued automatically (if auto-upload is on) and sent
 *   when the tablet has internet (optionally Wi-Fi only). The queue survives app restarts.
 * - Analysis is only offered when the server reports an Anthropic key is configured.
 */
class CloudSync(private val context: Context, private val prefs: Prefs, private val scope: CoroutineScope) {

    enum class Status { PENDING, UPLOADING, DONE, ERROR }

    data class Item(
        val path: String,
        val kind: String,
        val status: Status,
        val remoteId: Int? = null,
        val error: String? = null,
        val size: Long = 0,
        val modified: Long = 0,
        val updatedAt: Long = System.currentTimeMillis(),
        /** Queued by auto-upload, not by tapping "Upload". */
        val auto: Boolean = false,
    )

    data class LocalAnalysis(
        val key: Long,
        val title: String,
        val question: String,
        val status: String,   // uploading | queued | running | done | error
        val remoteId: Int? = null,
        val result: String? = null,
        val notes: List<String> = emptyList(),
        val error: String? = null,
        val model: String? = null,
        val inputTokens: Int? = null,
        val outputTokens: Int? = null,
    ) {
        val finished: Boolean get() = status == "done" || status == "error"
    }

    sealed interface ServerState {
        data object NotSet : ServerState
        data object Unknown : ServerState
        data class Ok(val info: ServerInfo) : ServerState
        data class Failed(val message: String) : ServerState
    }

    private val client = CloudClient { config() }
    private val stateFile = File(context.filesDir, "cloud_state.json")
    private val lock = Any()

    private val _items = MutableStateFlow<Map<String, Item>>(emptyMap())
    val items: StateFlow<Map<String, Item>> = _items.asStateFlow()

    private val _analyses = MutableStateFlow<List<LocalAnalysis>>(emptyList())
    val analyses: StateFlow<List<LocalAnalysis>> = _analyses.asStateFlow()

    private val _server = MutableStateFlow<ServerState>(ServerState.Unknown)
    val server: StateFlow<ServerState> = _server.asStateFlow()

    private val _online = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private val _autoUpload = MutableStateFlow(prefs.cloudAutoUpload)
    val autoUpload: StateFlow<Boolean> = _autoUpload.asStateFlow()
    private val _wifiOnly = MutableStateFlow(prefs.cloudWifiOnly)
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    private val wake = MutableStateFlow(0)
    @Volatile private var lastCaps: NetworkCapabilities? = null

    private val _serverConfig = MutableStateFlow<ServerConfig?>(null)
    /** Sign-in details from the server (null until fetched, or on an old server without accounts). */
    val serverConfig: StateFlow<ServerConfig?> = _serverConfig.asStateFlow()

    private val _email = MutableStateFlow(prefs.cloudEmail)
    /** The signed-in Google account, "" when signed out. */
    val email: StateFlow<String> = _email.asStateFlow()

    private val _account = MutableStateFlow<AccountInfo?>(null)
    val account: StateFlow<AccountInfo?> = _account.asStateFlow()

    fun config() = CloudConfig(prefs.cloudUrl, prefs.cloudToken)

    /** Whether this build knows a server to send feedback to. */
    val canSendFeedback: Boolean get() = config().hasUrl

    /** Whether this build can send compatibility reports / deep scans (server address + contribution token). */
    val canContribute: Boolean get() = config().hasUrl && com.dashwise.BuiltIn.contribToken.length >= 16

    /** One contribution (see [CloudClient.postContribution]). */
    suspend fun contribute(action: String, body: org.json.JSONObject): org.json.JSONObject =
        client.postContribution(action, body, com.dashwise.BuiltIn.contribToken)

    /** Sends feedback anonymously (see [CloudClient.sendFeedback]); returns the feedback number. */
    suspend fun sendFeedback(kind: String, message: String, contact: String?, log: String?, appVersion: String, android: String): Int =
        client.sendFeedback(kind, message, contact, log, appVersion, android)

    suspend fun shareDecodes(family: String, label: String, installId: String, decodes: List<com.dashwise.community.Community.Decode>): Int =
        client.shareDecodes(family, label, installId, decodes)

    suspend fun brandProfile(brand: String): org.json.JSONObject = client.brandProfile(brand)

    suspend fun communityDecodes(family: String): List<com.dashwise.community.Community.Decode> = client.communityDecodes(family)

    suspend fun updateCheck(currentCode: Int): com.dashwise.update.Release? = client.updateCheck(currentCode)

    suspend fun downloadUpdate(code: Int, dest: File, total: Long, onProgress: (Long) -> Unit) =
        client.downloadUpdate(code, dest, total, onProgress)

    init {
        load()
        if (!config().isComplete) _server.value = ServerState.NotSet
        watchNetwork()
        scope.launch {
            // One worker, never cancelled by a new wake-up (a newly queued file used to cancel the upload
            // in progress, which then stayed "uploading" forever). Wake-ups during a drain are merged.
            combine(wake, _online) { _, on -> on }
                .conflate()
                .collect { on -> if (on) drain() }
        }
        scope.launch {
            // Only once the app is on screen (the server config is only shown there): a process
            // started in the background often has no network yet.
            com.dashwise.AppVisibility.visible.first { it }
            if (config().hasUrl) refreshServerConfig()
            if (config().isComplete) test()
        }
    }

    // ---- account (Sign in with Google) -----------------------------------------------------------

    /** Sets the server address and asks it how to sign in. */
    fun setServerUrl(url: String) {
        prefs.cloudUrl = CloudConfig.normalizeUrl(url)
        scope.launch { refreshServerConfig() }
    }

    suspend fun refreshServerConfig(): ServerConfig? {
        val cfg = try {
            client.serverConfig().takeIf { it.api >= 2 }
        } catch (e: CloudException) {
            DebugLog.log("CLOUD", "server config: ${e.message}")
            null
        }
        _serverConfig.value = cfg
        return cfg
    }

    /** Called with the Google ID token from the sign-in sheet; stores this phone's own key. */
    suspend fun signInWithIdToken(idToken: String) {
        val (token, info) = client.signIn(idToken)
        prefs.cloudToken = token
        prefs.cloudEmail = info.email
        _email.value = info.email
        _account.value = info
        DebugLog.log("CLOUD", "signed in") // no e-mail address in the debug log
        retriedErrorsThisRun = false
        test()
    }

    /** Signs this phone out (the server forgets its key). Local files stay on the phone. */
    suspend fun signOut() {
        try {
            client.signOut()
        } catch (e: CloudException) {
            DebugLog.log("CLOUD", "sign out on server failed (${e.message}); signing out locally")
        }
        clearSignIn()
    }

    /** Deletes the account and all its data on the server. */
    suspend fun deleteAccount() {
        client.deleteAccount(_email.value)
        clearSignIn()
        DebugLog.log("CLOUD", "account deleted on the server")
    }

    /** Downloads everything stored on the server as one ZIP into exports/. */
    suspend fun exportMyData(): File {
        val dir = File(context.getExternalFilesDir(null), "exports").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.ROOT).format(java.util.Date())
        return client.export(File(dir, "my_server_data_$stamp.zip"))
    }

    suspend fun refreshAccount() {
        if (!config().isComplete) return
        try {
            _account.value = client.me()
        } catch (e: CloudException) {
            if (e.signedOut) clearSignIn()
        }
    }

    private fun clearSignIn() {
        prefs.cloudToken = ""
        prefs.cloudEmail = ""
        _email.value = ""
        _account.value = null
        _server.value = ServerState.NotSet
    }

    // ---- settings ------------------------------------------------------------------------------

    fun saveConfig(url: String, token: String) {
        prefs.cloudUrl = CloudConfig.normalizeUrl(url)
        prefs.cloudToken = CloudConfig.normalizeToken(token)
        _server.value = if (config().isComplete) ServerState.Unknown else ServerState.NotSet
        retryFailed()
    }

    fun setAutoUpload(v: Boolean) {
        prefs.cloudAutoUpload = v
        _autoUpload.value = v
        // Off means off: what auto-upload still had waiting is not sent either.
        if (!v) _items.value.values.filter { it.auto && it.status != Status.DONE && it.status != Status.UPLOADING }.forEach { remove(it.path) }
    }

    fun setWifiOnly(v: Boolean) {
        prefs.cloudWifiOnly = v
        _wifiOnly.value = v
        recomputeOnline()
    }

    suspend fun test(): ServerState {
        if (!config().isComplete) return ServerState.NotSet.also { _server.value = it }
        val state = try {
            ServerState.Ok(client.ping())
        } catch (e: CloudException) {
            if (e.signedOut && _email.value.isNotEmpty()) { // only a Google sign-in is cleared, never the old access code
                // The key no longer works (signed out elsewhere, account deleted, old shared code).
                clearSignIn()
                return ServerState.NotSet
            }
            ServerState.Failed(e.message ?: "Error")
        }
        _server.value = state
        DebugLog.log("CLOUD", "test: $state")
        if (state is ServerState.Ok) {
            // Once per app start, give refused files another go (e.g. "Unknown kind." before the
            // server was updated). Files that still fail simply go back to "failed".
            if (!retriedErrorsThisRun) {
                retriedErrorsThisRun = true
                retryFailed()
            }
            wake.update { it + 1 }
        }
        return state
    }

    // ---- upload queue --------------------------------------------------------------------------

    /** Called when a log or recording is finished; queued only if auto-upload is on. */
    fun onFileFinished(file: File, kind: String) {
        if (_autoUpload.value) enqueue(file, kind, auto = true)
    }

    fun enqueue(file: File, kind: String, auto: Boolean = false) {
        if (!file.exists()) return
        if ((com.dashwise.sim.Simulator.active || file.name.startsWith("sim_")) && kind != "debug") {
            com.dashwise.DebugLog.log("CLOUD", "simulator: not uploading ${file.name}")
            return
        }
        val existing = _items.value[file.absolutePath]
        if (existing?.status == Status.DONE && existing.size == file.length() && existing.modified == file.lastModified()) return
        put(Item(file.absolutePath, kind, Status.PENDING, size = file.length(), modified = file.lastModified(), auto = auto))
        wake.update { it + 1 }
    }

    fun retryFailed() {
        _items.value.values.filter { it.status == Status.ERROR }.forEach { put(it.copy(status = Status.PENDING, error = null)) }
        wake.update { it + 1 }
    }

    fun statusFor(file: File): Item? = _items.value[file.absolutePath]

    private suspend fun drain() {
        if (!config().isComplete) return
        while (true) {
            val next = _items.value.values.filter { it.status == Status.PENDING }.minByOrNull { it.updatedAt } ?: return
            val ok = uploadOne(next)
            if (!ok) {
                // Offline or server unreachable: try again in a minute even if Android reports no network change.
                retryJob?.cancel()
                retryJob = scope.launch {
                    delay(60_000)
                    wake.update { it + 1 }
                }
                return
            }
        }
    }

    private var retryJob: kotlinx.coroutines.Job? = null
    private var retriedErrorsThisRun = false

    /** Returns false when the queue should pause (connection problem). */
    private suspend fun uploadOne(item: Item): Boolean {
        val file = File(item.path)
        if (!file.exists()) {
            remove(item.path)
            return true
        }
        put(item.copy(status = Status.UPLOADING, error = null))
        return try {
            val id = client.upload(file, item.kind, context.cacheDir)
            put(item.copy(status = Status.DONE, remoteId = id, size = file.length(), modified = file.lastModified(), error = null))
            DebugLog.log("CLOUD", "uploaded ${file.name} as #$id")
            true
        } catch (e: kotlinx.coroutines.CancellationException) {
            put(item.copy(status = Status.PENDING, error = null)) // never leave it stuck on "uploading"
            throw e
        } catch (e: CloudException) {
            DebugLog.log("CLOUD", "upload ${file.name} failed: ${e.message}")
            if (e.signedOut) {
                put(item.copy(status = Status.PENDING, error = "Sign in again to upload"))
                if (_email.value.isNotEmpty()) clearSignIn()
                return false
            }
            if (e.retryable) {
                put(item.copy(status = Status.PENDING, error = e.message))
                false
            } else {
                put(item.copy(status = Status.ERROR, error = e.message))
                true
            }
        } catch (e: Exception) {
            // Never let one odd file stop the whole queue (the worker coroutine would die with it).
            DebugLog.log("CLOUD", "upload ${file.name} crashed: $e")
            put(item.copy(status = Status.ERROR, error = e.message ?: e.javaClass.simpleName))
            true
        }
    }

    private suspend fun ensureUploaded(file: File, kind: String): Int {
        val existing = _items.value[file.absolutePath]
        if (existing?.status == Status.DONE && existing.remoteId != null &&
            existing.size == file.length() && existing.modified == file.lastModified()
        ) return existing.remoteId
        val item = Item(file.absolutePath, kind, Status.UPLOADING, size = file.length(), modified = file.lastModified())
        put(item)
        return try {
            val id = client.upload(file, kind, context.cacheDir)
            put(item.copy(status = Status.DONE, remoteId = id))
            id
        } catch (e: CloudException) {
            put(item.copy(status = Status.ERROR, error = e.message))
            throw e
        }
    }

    // ---- analysis ------------------------------------------------------------------------------

    val analysisEnabled: Boolean get() = (_server.value as? ServerState.Ok)?.info?.analysisEnabled == true

    /** Uploads [files] if needed, asks the server to analyse them and polls for the result. Returns the local key. */
    fun analyze(files: List<Pair<File, String>>, question: String, title: String): Long {
        val key = System.currentTimeMillis()
        putAnalysis(LocalAnalysis(key, title, question, "uploading"))
        scope.launch {
            try {
                val ids = files.map { (f, kind) -> ensureUploaded(f, kind) }
                updateAnalysis(key) { it.copy(status = "queued") }
                val remoteId = client.analyze(ids, question)
                updateAnalysis(key) { it.copy(remoteId = remoteId) }
                DebugLog.log("CLOUD", "analysis #$remoteId started for ${files.joinToString { it.first.name }}")
                val started = System.currentTimeMillis()
                while (true) {
                    delay(4_000)
                    val r = try {
                        client.analysis(remoteId)
                    } catch (e: CloudException) {
                        if (e.retryable && System.currentTimeMillis() - started < 25 * 60_000) continue else throw e
                    }
                    updateAnalysis(key) {
                        it.copy(
                            status = r.status, result = r.result, notes = r.notes, error = r.error,
                            model = r.model, inputTokens = r.inputTokens, outputTokens = r.outputTokens,
                        )
                    }
                    if (r.status == "done" || r.status == "error") break
                }
            } catch (e: CloudException) {
                updateAnalysis(key) { it.copy(status = "error", error = e.message) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                updateAnalysis(key) { it.copy(status = "error", error = e.message ?: e.javaClass.simpleName) }
            }
        }
        return key
    }

    fun deleteAnalysis(key: Long) {
        _analyses.update { list -> list.filterNot { it.key == key } }
        save()
    }

    // ---- network -------------------------------------------------------------------------------

    private fun watchNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    lastCaps = caps
                    recomputeOnline()
                }

                override fun onLost(network: Network) {
                    lastCaps = null
                    recomputeOnline()
                }
            })
        } catch (e: SecurityException) {
            DebugLog.error("CLOUD", "network callback", e)
        }
    }

    private fun recomputeOnline() {
        val caps = lastCaps
        val validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val unmetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
        val on = validated && (!_wifiOnly.value || unmetered)
        if (on != _online.value) DebugLog.log("CLOUD", if (on) "online" else "offline")
        _online.value = on
    }

    // ---- persistence ---------------------------------------------------------------------------

    private fun put(item: Item) {
        _items.update { it + (item.path to item.copy(updatedAt = System.currentTimeMillis())) }
        save()
    }

    private fun remove(path: String) {
        _items.update { it - path }
        save()
    }

    private fun putAnalysis(a: LocalAnalysis) {
        _analyses.update { (listOf(a) + it).take(50) }
        save()
    }

    private fun updateAnalysis(key: Long, transform: (LocalAnalysis) -> LocalAnalysis) {
        _analyses.update { list -> list.map { if (it.key == key) transform(it) else it } }
        save()
    }

    private fun save() {
        val items = _items.value.values.sortedByDescending { it.updatedAt }.take(300)
        val analyses = _analyses.value
        scope.launch(Dispatchers.IO) {
            synchronized(lock) {
                val o = JSONObject()
                o.put("items", JSONArray().apply {
                    items.forEach { i ->
                        put(
                            JSONObject().put("path", i.path).put("kind", i.kind).put("status", i.status.name)
                                .put("remoteId", i.remoteId ?: JSONObject.NULL).put("error", i.error ?: JSONObject.NULL)
                                .put("size", i.size).put("modified", i.modified).put("updatedAt", i.updatedAt).put("auto", i.auto),
                        )
                    }
                })
                o.put("analyses", JSONArray().apply {
                    analyses.forEach { a ->
                        put(
                            JSONObject().put("key", a.key).put("title", a.title).put("question", a.question)
                                .put("status", a.status).put("remoteId", a.remoteId ?: JSONObject.NULL)
                                .put("result", a.result ?: JSONObject.NULL).put("notes", JSONArray(a.notes))
                                .put("error", a.error ?: JSONObject.NULL).put("model", a.model ?: JSONObject.NULL)
                                .put("inputTokens", a.inputTokens ?: JSONObject.NULL)
                                .put("outputTokens", a.outputTokens ?: JSONObject.NULL),
                        )
                    }
                })
                val tmp = File(stateFile.parentFile, stateFile.name + ".tmp")
                tmp.writeText(o.toString())
                tmp.renameTo(stateFile)
            }
        }
    }

    private fun load() {
        if (!stateFile.exists()) return
        try {
            val o = JSONObject(stateFile.readText())
            val items = o.optJSONArray("items") ?: JSONArray()
            val map = HashMap<String, Item>()
            for (n in 0 until items.length()) {
                val j = items.getJSONObject(n)
                var status = runCatching { Status.valueOf(j.getString("status")) }.getOrDefault(Status.PENDING)
                if (status == Status.UPLOADING) status = Status.PENDING // interrupted by an app restart
                val item = Item(
                    path = j.getString("path"), kind = j.getString("kind"), status = status,
                    remoteId = if (j.isNull("remoteId")) null else j.getInt("remoteId"),
                    error = if (j.isNull("error")) null else j.getString("error"),
                    size = j.optLong("size"), modified = j.optLong("modified"), updatedAt = j.optLong("updatedAt"),
                    auto = j.optBoolean("auto"),
                )
                map[item.path] = item
            }
            _items.value = map
            val arr = o.optJSONArray("analyses") ?: JSONArray()
            _analyses.value = List(arr.length()) { n ->
                val j = arr.getJSONObject(n)
                val notes = j.optJSONArray("notes")?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
                var status = j.getString("status")
                if (status == "uploading" || status == "queued" || status == "running") status = "error"
                LocalAnalysis(
                    key = j.getLong("key"), title = j.getString("title"), question = j.optString("question"),
                    status = status,
                    remoteId = if (j.isNull("remoteId")) null else j.getInt("remoteId"),
                    result = if (j.isNull("result")) null else j.getString("result"), notes = notes,
                    error = if (j.isNull("error")) (if (status == "error") "Interrupted by an app restart." else null) else j.getString("error"),
                    model = if (j.isNull("model")) null else j.getString("model"),
                    inputTokens = if (j.isNull("inputTokens")) null else j.getInt("inputTokens"),
                    outputTokens = if (j.isNull("outputTokens")) null else j.getInt("outputTokens"),
                )
            }
        } catch (e: Exception) {
            DebugLog.error("CLOUD", "could not read cloud_state.json", e)
        }
    }

    companion object {
        /** Rough cost in US dollars for claude-opus-5-5 ($4 / $20 per million tokens). Null for other models. */
        fun estimateUsd(model: String?, input: Int?, output: Int?): Double? {
            if (model == null || input == null || output == null || !model.startsWith("claude-opus-5-5")) return null
            return input * 4.0 / 1_000_000 + output * 20.0 / 1_000_000
        }
    }
}
