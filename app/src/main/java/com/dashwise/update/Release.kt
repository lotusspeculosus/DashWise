package com.dashwise.update

import org.json.JSONObject

/** A DashWise build offered by your server (see server AppRelease.php). */
data class Release(
    val code: Int,
    val name: String,
    val notes: String,
    val size: Long,
    val sha256: String,
) {
    fun newerThan(currentCode: Int): Boolean = code > currentCode

    companion object {
        const val MAX_SIZE = 300L * 1024 * 1024

        /** Reads `{"ok":true,"update":{…}}`; null when there is no update or the answer looks wrong. */
        fun parse(json: JSONObject): Release? {
            val u = json.optJSONObject("update") ?: return null
            val code = u.optInt("version_code", 0)
            val size = u.optLong("size", 0L)
            val sha = u.optString("sha256", "").lowercase()
            if (code <= 0 || size <= 0 || size > MAX_SIZE || !sha.matches(Regex("[0-9a-f]{64}"))) return null
            return Release(
                code = code,
                name = u.optString("version_name", "").take(40).ifBlank { code.toString() },
                notes = u.optString("notes", "").take(2000),
                size = size,
                sha256 = sha,
            )
        }

        fun sha256Bytes(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        fun sha256(file: java.io.File): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
