package com.dashwise.decode

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.util.Locale

/** An entry from assets/did_database.json (filled in by hand; the app ships it empty). */
data class KnownDid(
    val header: String,
    val did: Int,
    val name: String,
    val unit: String,
    val formula: String,
    val source: String?,
    val notes: String?,
) {
    val parsedFormula: Formula? by lazy { Formula.tryParse(formula) }
}

class DidDatabase(private val context: Context) {

    /** Problems found while loading, shown in the Decode screen so typos don't fail silently. */
    var loadErrors: List<String> = emptyList()
        private set

    private val assetEntries: List<KnownDid> by lazy { load() }

    /** Entries from a downloaded DashWise brand profile (see [com.dashwise.deepscan.ProfileStore]). */
    @Volatile
    var profileEntries: List<KnownDid> = emptyList()

    /** The shipped file first, then the downloaded profile for the current make. */
    val entries: List<KnownDid> get() = assetEntries + profileEntries

    fun find(header: String, did: Int): KnownDid? =
        assetEntries.firstOrNull { it.header == header && it.did == did }
            ?: profileEntries.firstOrNull { it.header == header && it.did == did }

    private fun load(): List<KnownDid> {
        val errors = mutableListOf<String>()
        val out = mutableListOf<KnownDid>()
        try {
            val text = context.assets.open(FILE).bufferedReader().use { it.readText() }
            val arr = JSONObject(text).optJSONArray("entries")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i)
                    if (o == null) {
                        errors += "entry $i is not an object"
                        continue
                    }
                    val header = o.optString("header").uppercase(Locale.ROOT)
                    val did = o.optString("did").toIntOrNull(16)
                    val formula = o.optString("formula")
                    when {
                        header.isEmpty() || did == null -> errors += "entry $i: header/did missing or not hex"
                        Formula.tryParse(formula) == null -> errors += "entry $i ($header ${o.optString("did")}): formula '$formula' does not parse"
                        else -> out += KnownDid(
                            header = header,
                            did = did,
                            name = o.optString("name"),
                            unit = o.optString("unit"),
                            formula = formula,
                            source = o.optString("source").ifEmpty { null },
                            notes = o.optString("notes").ifEmpty { null },
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("DidDatabase", "load failed", e)
            errors += "Could not read $FILE: ${e.message}"
        }
        loadErrors = errors
        return out
    }

    companion object {
        const val FILE = "did_database.json"

        /** Reads the "entries" of a profile in the same format as the shipped file; bad entries are skipped. */
        fun parseEntries(o: JSONObject, source: String): List<KnownDid> {
            val arr = o.optJSONArray("entries") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val e = arr.optJSONObject(i) ?: return@mapNotNull null
                val header = e.optString("header").uppercase(Locale.ROOT)
                val did = e.optString("did").toIntOrNull(16) ?: return@mapNotNull null
                val formula = e.optString("formula")
                if (!header.matches(Regex("7E[0-7]")) || did !in 0..0xFFFF || Formula.tryParse(formula) == null) return@mapNotNull null
                val name = e.optString("name").take(60).ifBlank { return@mapNotNull null }
                KnownDid(header, did, name, e.optString("unit").take(12), formula, source, e.optString("notes").take(200).ifEmpty { null })
            }
        }
    }
}
