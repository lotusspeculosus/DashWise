package com.dashwise.i18n

import android.content.Context
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Translations keyed by the English text itself, so code reads naturally and anything not yet
 * translated simply stays English. The language follows the phone (or the per-app language chosen in
 * Android's settings); there is nothing to configure in the app.
 *
 * Files: assets/i18n/<language>.tsv, one "English<TAB>Translation" per line, with \n and \t escaped.
 * Placeholders %1$s, %2$s … are kept as they are in the translation (their order may change).
 */
object I18n {
    /** The 24 official EU languages (English is the source). */
    val LANGUAGES = listOf(
        "bg", "cs", "da", "de", "el", "en", "es", "et", "fi", "fr", "ga", "hr",
        "hu", "it", "lt", "lv", "mt", "nl", "pl", "pt", "ro", "sk", "sl", "sv",
    )

    @Volatile private var context: Context? = null
    private val tables = ConcurrentHashMap<String, Map<String, String>>()

    /** Test hook / override: null = follow the phone. */
    @Volatile var forced: String? = null

    fun init(c: Context) {
        context = c.applicationContext
    }

    val language: String
        get() = forced ?: Locale.getDefault().language.let { if (it == "nb" || it == "nn") "da" else it } // no Norwegian file: Danish reads closest

    private fun table(lang: String): Map<String, String> {
        if (lang == "en" || lang !in LANGUAGES) return emptyMap()
        return tables.getOrPut(lang) { load(lang) }
    }

    private fun load(lang: String): Map<String, String> {
        val c = context ?: return emptyMap()
        return runCatching { c.assets.open("i18n/$lang.tsv").bufferedReader().use { parse(it.readText()) } }.getOrDefault(emptyMap())
    }

    fun parse(text: String): Map<String, String> {
        val out = HashMap<String, String>()
        text.lineSequence().forEach { line ->
            if (line.isBlank() || line.startsWith("#")) return@forEach
            val tab = line.indexOf('\t')
            if (tab <= 0) return@forEach
            val en = unescape(line.substring(0, tab))
            val tr = unescape(line.substring(tab + 1))
            if (tr.isNotEmpty() && compatible(en, tr)) out[en] = tr
        }
        return out
    }

    /** For tests and tools: install a table directly. */
    fun install(lang: String, table: Map<String, String>) {
        tables[lang] = table
    }

    fun unescape(s: String) = s.replace("\\n", "\n").replace("\\t", "\t")
    fun escape(s: String) = s.replace("\t", "\\t").replace("\n", "\\n")

    private val ph = Regex("%(\\d+)\\$[sd]")
    fun placeholders(s: String): Set<String> = ph.findAll(s).map { it.value }.toSet()

    /** String.format specifiers without a position (%.1f, %d, %%, %,.0f …): their order matters. */
    private val fmt = Regex("%(?!\\d+\\$)[-+#0,(]*\\d*(?:\\.\\d+)?[a-zA-Z%]")
    fun formats(s: String): List<String> = fmt.findAll(s).map { it.value }.toList()

    /** A translation is only used when it keeps exactly the same placeholders (otherwise: English). */
    fun compatible(en: String, tr: String): Boolean = placeholders(en) == placeholders(tr) && formats(en) == formats(tr)

    /** The text in the phone's language (English when there is no translation). */
    fun t(en: String): String = table(language)[en] ?: en

    /** With values: "%1$s km left" style placeholders. */
    fun t(en: String, vararg args: Any?): String {
        var s = t(en)
        args.forEachIndexed { i, a ->
            val v = a?.toString() ?: ""
            s = s.replace("%${i + 1}\$s", v).replace("%${i + 1}\$d", v)
        }
        return s
    }
}

/** Short form used all over the UI. */
fun t(en: String): String = I18n.t(en)
fun t(en: String, vararg args: Any?): String = I18n.t(en, *args)
