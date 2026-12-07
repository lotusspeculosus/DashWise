package com.dashwise.deepscan

import android.content.Context
import com.dashwise.DebugLog
import com.dashwise.cloud.CloudSync
import com.dashwise.decode.DidDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/**
 * Published DashWise profiles: DIDs the developer labelled from contributed deep scans, one file per
 * make (files/profiles/<make>.json, same entry format as assets/did_database.json). Downloaded for the
 * current make when the app starts or the car changes, and merged into the [DidDatabase].
 */
class ProfileStore(
    context: Context,
    private val cloud: CloudSync,
    private val database: DidDatabase,
    private val scope: CoroutineScope,
) {
    private val dir = File(context.filesDir, "profiles").apply { mkdirs() }

    private val _loaded = MutableStateFlow<Pair<String, Int>?>(null)
    /** Make and number of entries of the profile in use now. */
    val loaded: StateFlow<Pair<String, Int>?> = _loaded.asStateFlow()

    private fun file(brand: String) = File(dir, brand.filter { it.isLetterOrDigit() }.take(30).ifEmpty { "x" } + ".json")

    fun has(brand: String): Boolean = runCatching { JSONObject(file(brand).readText()).optJSONArray("entries")?.length() ?: 0 }.getOrDefault(0) > 0

    /** Uses the saved profile for [brand] right away, then asks the server for a newer one. */
    fun use(brand: String?) {
        if (brand == null) {
            database.profileEntries = emptyList()
            _loaded.value = null
            return
        }
        apply(brand)
        if (!cloud.canSendFeedback) return // no server in this build
        scope.launch {
            try {
                val o = cloud.brandProfile(brand)
                if (o.optBoolean("ok", true)) {
                    file(brand).writeText(o.toString())
                    apply(brand)
                }
            } catch (e: Exception) {
                DebugLog.log("PROFILE", "no profile download for $brand: ${e.message}")
            }
        }
    }

    private fun apply(brand: String) {
        val o = runCatching { JSONObject(file(brand).readText()) }.getOrNull()
        val entries = o?.let { DidDatabase.parseEntries(it, "DashWise profile ($brand)") }.orEmpty()
        database.profileEntries = entries
        _loaded.value = if (entries.isEmpty()) null else brand to entries.size
        if (entries.isNotEmpty()) DebugLog.log("PROFILE", "$brand profile: ${entries.size} DIDs")
    }
}
