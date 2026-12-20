package com.dashwise.community

import com.dashwise.data.DidStatus
import com.dashwise.data.UserDidEntity
import com.dashwise.decode.Formula
import com.dashwise.deepscan.DeepScanPlan
import com.dashwise.garage.Vin
import com.dashwise.obd.EngineBlock
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Community decodes: drivers who opt in share the DIDs / engine-block bytes they confirmed; others
 * with the same kind of car see them as suggestions. They are always guesses from strangers – the
 * app never adds one by itself, never puts them into did_database.json, and does not share back a
 * decode that was taken over from the community (that would only echo votes).
 *
 * Cars are grouped by a "family": a hash of VIN positions 1–8 (maker, model, body, engine) and 10
 * (model year). Thousands of cars share it; the serial number (positions 11–17) is never used.
 */
object Community {

    data class Decode(
        val header: String,
        val did: Int,
        val name: String,
        val unit: String,
        val formula: String,
        /** How many different phones shared exactly this (0 for our own outgoing ones). */
        val cars: Int = 0,
    ) {
        fun toJson(): JSONObject = JSONObject().put("header", header).put("did", did).put("name", name).put("unit", unit).put("formula", formula)
    }

    data class Family(val key: String, val label: String)

    fun family(vin: String?): Family? {
        if (!Vin.plausible(vin)) return null
        val v = vin!!
        val basis = v.substring(0, 8) + v[9]
        val hash = MessageDigest.getInstance("SHA-256").digest(("dashwise-family|" + basis).toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
        return Family(hash, Vin.defaultName(v))
    }

    private val canHeader = Regex("^7E[0-7]$|^7DF$|^[0-7][0-9A-F]{2}$")

    /** Headers worth sharing: an 11-bit CAN ID or the engine-block pseudo header. */
    fun shareableHeader(h: String): Boolean = h == EngineBlock.HEADER || canHeader.matches(h)

    /** The user's own confirmed decodes that may be shared (not taken from the community). */
    fun toShare(users: List<UserDidEntity>, adopted: Set<String>): List<Decode> =
        users.asSequence()
            .filter { it.status == DidStatus.CONFIRMED && shareableHeader(it.header) && it.did in 0..0xFFFF && it.did !in DeepScanPlan.SKIP }
            .filter { key(it.header, it.did) !in adopted }
            .filter { !EngineBlock.isWholeBlock(it.header, it.did) }
            .mapNotNull { u ->
                val f = Formula.tryParse(u.formula) ?: return@mapNotNull null
                Decode(u.header, u.did, clean(u.name, 40), clean(u.unit, 12), f.text).takeIf { it.name.isNotEmpty() }
            }
            .take(MAX_SHARE)
            .toList()

    fun key(header: String, did: Int) = "$header:$did"

    /** Server reply → suggestions; anything malformed or not parseable as a formula is dropped. */
    fun parseList(o: JSONObject): List<Decode> {
        val a = o.optJSONArray("decodes") ?: JSONArray()
        return List(a.length()) { a.optJSONObject(it) }.filterNotNull().mapNotNull { d ->
            val header = d.optString("header")
            val did = d.optInt("did", -1)
            val formula = d.optString("formula")
            if (!shareableHeader(header) || did !in 0..0xFFFF || did in DeepScanPlan.SKIP || Formula.tryParse(formula) == null) return@mapNotNull null
            Decode(header, did, clean(d.optString("name"), 40).ifEmpty { "?" }, clean(d.optString("unit"), 12), formula, d.optInt("cars", 1))
        }
    }

    /** Printable text only, trimmed and cut to [max] characters. */
    fun clean(s: String, max: Int): String = s.filter { it >= ' ' && it != '\u007F' }.trim().take(max)

    const val MAX_SHARE = 100
}
