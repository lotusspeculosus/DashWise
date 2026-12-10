package com.dashwise

import com.dashwise.elm.ObdSession
import com.dashwise.elm.hex2
import com.dashwise.obd.PidCatalog
import com.dashwise.obd.Signals
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * "What does my car support": the mode 01 PID list plus names from [PidCatalog], saved as JSON and
 * uploaded (kind "car") so the admin area can show it. Only uploaded again when the list changes.
 */
object CarProfile {

    data class Row(val pid: Int, val name: String, val unit: String, val supported: Boolean, val signalId: String?)

    /** Every catalog value with whether this ECU has it (supported ones first). */
    fun rows(supported: Set<Int>): List<Row> {
        val curatedByPid = HashMap<Int, String>()
        Signals.CURATED.forEach { s -> s.candidates.forEach { d -> curatedByPid.putIfAbsent(d.pid, s.id) } }
        val known = PidCatalog.entries.map { e ->
            Row(e.pid, e.name, e.unit, e.pid in supported, curatedByPid[e.pid] ?: PidCatalog.signalId(e.pid))
        }
        // Supported PIDs that are not in the catalog (bitmaps, status words, manufacturer extras).
        val other = supported.filter { PidCatalog.entry(it) == null && it % 0x20 != 0 }
            .map { Row(it, "PID ${hex2(it)} (no formula in the app)", "", true, null) }
        return (known + other).sortedWith(compareByDescending<Row> { it.supported }.thenBy { it.pid })
    }

    fun toJson(c: AppContainer, supported: Set<Int>, ready: ObdSession.State.Ready): JSONObject {
        val scan = c.scanner.progress.value
        return JSONObject()
            .put("created", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.ROOT).format(Date()))
            .put("adapter", ready.adapter)
            .put("vin_offered", ready.vin != null) // the VIN itself is never uploaded
            .put("obd_header", c.session.obdHeader)
            .put("engine_rx", c.session.obdRx)
            .put("protocol", c.session.protocol?.toString() ?: "")
            .put("supported_pids", JSONArray(supported.sorted().map { hex2(it) }))
            .put(
                "values",
                JSONArray(
                    rows(supported).map { r ->
                        JSONObject().put("pid", hex2(r.pid)).put("name", r.name).put("unit", r.unit).put("supported", r.supported)
                    },
                ),
            )
            .put(
                "mode22",
                JSONObject()
                    .put("header", scan.session?.header ?: JSONObject.NULL)
                    .put("scanned_up_to", scan.session?.let { hex2(scan.current shr 8) + hex2(scan.current) } ?: JSONObject.NULL)
                    .put("found", scan.found)
                    .put("negative", scan.negative)
                    .put("no_reply", scan.noReply)
                    .put("service_refused", scan.serviceRefused),
            )
    }

    fun publish(c: AppContainer, supported: Set<Int>, ready: ObdSession.State.Ready) {
        if (com.dashwise.sim.Simulator.active) return // the simulator is a pretend car; don't overwrite the real profile
        val hash = sha1(ready.adapter + "|" + c.session.obdHeader + "|" + supported.sorted().joinToString(","))
        if (hash == c.prefs.carProfileHash) return
        val json = toJson(c, supported, ready)
        val dir = File(c.app.getExternalFilesDir(null), "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
        val file = File(dir, "car_profile_$stamp.json")
        file.writeText(json.toString(2))
        c.prefs.carProfileHash = hash
        DebugLog.log("CAR", "car profile saved (${supported.size} PIDs) → ${file.name}")
        c.cloud.onFileFinished(file, "car")
    }

    private fun sha1(s: String): String =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
