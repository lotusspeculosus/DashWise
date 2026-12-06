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

    val entries: List<KnownDid> by lazy { load() }

    fun find(header: String, did: Int): KnownDid? =
        entries.firstOrNull { it.header == header && it.did == did }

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
    }
}
