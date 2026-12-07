package com.dashwise.contrib

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.dashwise.DebugLog
import com.dashwise.ObdApp
import com.dashwise.cloud.CloudException
import com.dashwise.cloud.CloudSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Queue for contributions to the server (compatibility reports, deep-scan chunks): every item is a
 * file in files/outbox, sent in order when the phone is online, and kept until the server accepted
 * it. Temporary problems (offline, server busy) are retried with a growing pause; an answer that
 * will never change (the server refused the data) drops the item and keeps the reason.
 */
class Outbox(private val context: Context, private val cloud: CloudSync, private val scope: CoroutineScope) {

    data class Pending(val id: String, val action: String, val label: String, val created: Long, val attempts: Int, val lastError: String?)

    sealed interface Result {
        data class Sent(val response: JSONObject, val at: Long) : Result
        data class Refused(val message: String, val at: Long) : Result
    }

    private val dir = File(context.filesDir, "outbox").apply { mkdirs() }
    private val resultsFile = File(context.filesDir, "outbox_results.json")
    private val mutex = Mutex()

    private val _pending = MutableStateFlow<List<Pending>>(emptyList())
    val pending: StateFlow<List<Pending>> = _pending.asStateFlow()

    private val _results = MutableStateFlow<Map<String, Result>>(emptyMap())
    /** What happened to finished items, by item id (the last 100). */
    val results: StateFlow<Map<String, Result>> = _results.asStateFlow()

    private val wake = MutableStateFlow(0)

    init {
        loadResults()
        refresh()
        scope.launch {
            combine(wake, cloud.online) { _, online -> online }.collectLatest { online ->
                if (!online) return@collectLatest
                var failures = 0
                while (true) {
                    when (flushOnce()) {
                        FlushResult.EMPTY -> break
                        FlushResult.PROGRESS -> failures = 0
                        FlushResult.RETRY_LATER -> {
                            failures++
                            delay((30_000L shl (failures - 1).coerceAtMost(5)).coerceAtMost(15 * 60_000L))
                        }
                    }
                }
            }
        }
    }

    /** Adds one item; returns its id (to look up its [Result] later). */
    fun enqueue(action: String, body: JSONObject, label: String, id: String = UUID.randomUUID().toString()): String {
        val item = JSONObject().put("id", id).put("action", action).put("label", label)
            .put("created", System.currentTimeMillis()).put("attempts", 0).put("body", body)
        File(dir, "${System.currentTimeMillis()}_$id.json").writeText(item.toString())
        DebugLog.log("OUTBOX", "queued $action ($label)")
        refresh()
        kick()
        return id
    }

    /** Try sending now (also called when the app starts and by [OutboxJobService]). */
    fun kick() {
        wake.value++
        if (_pending.value.isNotEmpty()) OutboxJobService.schedule(context)
    }

    /** Sends everything that can be sent right now. For the background job. */
    suspend fun flushAll() {
        while (flushOnce() == FlushResult.PROGRESS) Unit
    }

    private enum class FlushResult { EMPTY, PROGRESS, RETRY_LATER }

    private suspend fun flushOnce(): FlushResult = mutex.withLock {
        val file = files().firstOrNull() ?: return@withLock FlushResult.EMPTY
        val item = runCatching { JSONObject(file.readText()) }.getOrNull()
        if (item == null) {
            file.delete()
            refresh()
            return@withLock FlushResult.PROGRESS
        }
        val id = item.optString("id")
        val action = item.optString("action")
        if (!cloud.canContribute) return@withLock FlushResult.RETRY_LATER
        try {
            val answer = cloud.contribute(action, item.getJSONObject("body"))
            file.delete()
            putResult(id, Result.Sent(answer, System.currentTimeMillis()))
            DebugLog.log("OUTBOX", "sent $action (${item.optString("label")})")
            refresh()
            FlushResult.PROGRESS
        } catch (e: CancellationException) {
            throw e
        } catch (e: CloudException) {
            // 401 / 503: token not set up on the server yet, or uploads switched off for now – keep it.
            if (e.retryable || e.httpCode == 0 || e.httpCode == 401 || e.httpCode == 503) {
                item.put("attempts", item.optInt("attempts") + 1).put("lastError", e.message)
                file.writeText(item.toString())
                DebugLog.log("OUTBOX", "$action not sent yet: ${e.message}")
                refresh()
                FlushResult.RETRY_LATER
            } else {
                file.delete()
                putResult(id, Result.Refused(e.message ?: "Refused", System.currentTimeMillis()))
                DebugLog.log("OUTBOX", "$action refused by the server: ${e.message}")
                refresh()
                FlushResult.PROGRESS
            }
        } catch (e: Exception) {
            item.put("attempts", item.optInt("attempts") + 1).put("lastError", e.message)
            file.writeText(item.toString())
            DebugLog.error("OUTBOX", "$action failed", e)
            refresh()
            FlushResult.RETRY_LATER
        }
    }

    private fun files(): List<File> = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()

    private fun refresh() {
        _pending.value = files().mapNotNull { f ->
            runCatching {
                val o = JSONObject(f.readText())
                Pending(o.getString("id"), o.getString("action"), o.optString("label"), o.optLong("created"), o.optInt("attempts"),
                    if (o.isNull("lastError")) null else o.optString("lastError").ifBlank { null })
            }.getOrNull()
        }
    }

    private fun putResult(id: String, r: Result) {
        val next = (_results.value + (id to r)).entries.sortedByDescending { at(it.value) }.take(100).associate { it.key to it.value }
        _results.value = next
        runCatching {
            val o = JSONObject()
            next.forEach { (k, v) ->
                o.put(k, when (v) {
                    is Result.Sent -> JSONObject().put("sent", v.response).put("at", v.at)
                    is Result.Refused -> JSONObject().put("refused", v.message).put("at", v.at)
                })
            }
            resultsFile.writeText(o.toString())
        }
    }

    private fun at(r: Result) = when (r) {
        is Result.Sent -> r.at
        is Result.Refused -> r.at
    }

    private fun loadResults() {
        val o = runCatching { JSONObject(resultsFile.readText()) }.getOrNull() ?: return
        _results.value = o.keys().asSequence().mapNotNull { k ->
            val v = o.optJSONObject(k) ?: return@mapNotNull null
            val r: Result = when {
                v.has("sent") -> Result.Sent(v.getJSONObject("sent"), v.optLong("at"))
                v.has("refused") -> Result.Refused(v.optString("refused"), v.optLong("at"))
                else -> return@mapNotNull null
            }
            k to r
        }.toMap()
    }
}

/** Sends queued contributions when the phone is online, also after DashWise was closed. */
class OutboxJobService : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val container = (application as ObdApp).container
        job = container.scope.launch {
            try {
                container.outbox.flushAll()
            } finally {
                jobFinished(params, container.outbox.pending.value.isNotEmpty())
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }

    companion object {
        private const val JOB_ID = 4721

        fun schedule(context: Context) {
            val js = context.getSystemService(JobScheduler::class.java) ?: return
            if (js.getPendingJob(JOB_ID) != null) return
            runCatching {
                js.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(context, OutboxJobService::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                        .setPersisted(true)
                        .build(),
                )
            }
        }
    }
}
