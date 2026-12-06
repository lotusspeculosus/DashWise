package com.dashwise.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.zip.GZIPOutputStream

/** Address of the API plus this phone's own key (received after "Sign in with Google"). */
data class CloudConfig(val url: String, val token: String) {
    val hasUrl: Boolean get() = normalizeUrl(url).contains('.')
    val isComplete: Boolean get() = hasUrl && normalizeToken(token).length >= 16

    /** Accepts ".../obd/api.php", ".../obd/" or ".../obd" and returns the api.php URL. */
    val endpoint: String
        get() {
            val u = normalizeUrl(url).trimEnd('?')
            return when {
                u.endsWith(".php") -> u
                u.endsWith("/") -> u + "api.php"
                else -> "$u/api.php"
            }
        }

    companion object {
        /**
         * Forgiving address input: trims spaces, fixes a capitalised "Https://" (tablet keyboards
         * do that) and adds "https://" when it was left out.
         */
        fun normalizeUrl(input: String): String {
            // Lower case throughout: keyboards autocorrect "api" to "API", and the paths on your
            // host (obd/api.php, api/api.php) are all lower case.
            val u = input.trim().replace(" ", "").lowercase()
            if (u.isEmpty()) return ""
            val lower = u.lowercase()
            return when {
                lower.startsWith("https://") -> "https://" + u.substring(8)
                lower.startsWith("http://") -> "http://" + u.substring(7)
                else -> "https://$u"
            }
        }

        /** Access codes are lower case; tolerate spaces and capitals from the keyboard. */
        fun normalizeToken(input: String): String = input.trim().replace(" ", "").lowercase()
    }
}

class CloudException(message: String, val retryable: Boolean = false, val httpCode: Int = 0) : Exception(message) {
    /** The server no longer accepts this phone's key (signed out elsewhere, account deleted). */
    val signedOut: Boolean get() = httpCode == 401
}

/** What the server tells the app before sign-in (nothing secret). */
data class ServerConfig(val api: Int, val googleClientId: String?, val privacyUrl: String?, val accountUrl: String?)

data class AccountInfo(val email: String, val files: Int, val bytes: Long, val quotaBytes: Long, val retentionDays: Int)

data class ServerInfo(val analysisEnabled: Boolean, val model: String?)

data class RemoteAnalysis(
    val id: Int,
    val status: String,
    val result: String?,
    val notes: List<String>,
    val error: String?,
    val model: String?,
    val inputTokens: Int?,
    val outputTokens: Int?,
)

/** Talks to server/public/obd/api.php. Every call runs on Dispatchers.IO. */
class CloudClient(private val config: () -> CloudConfig) {

    /** Public: whether sign-in is set up, and the client id to sign in with. */
    suspend fun serverConfig(): ServerConfig = call("config", "GET", auth = false) { json ->
        ServerConfig(
            api = json.optInt("api"),
            googleClientId = json.optStringOrNull("google_client_id"),
            privacyUrl = json.optStringOrNull("privacy_url"),
            accountUrl = json.optStringOrNull("account_url"),
        )
    }

    /** Exchanges a Google ID token for this phone's own key. Returns (key, account). */
    suspend fun signIn(idToken: String): Pair<String, AccountInfo> =
        postJson("signin", JSONObject().put("id_token", idToken), auth = false) { json ->
            json.getString("token") to account(json.getJSONObject("account"))
        }

    suspend fun me(): AccountInfo = call("me", "GET") { account(it.getJSONObject("account")) }

    suspend fun signOut() = postJson("signout", JSONObject()) { }

    /** Deletes the account and everything in it. [confirmEmail] must be the account's address. */
    suspend fun deleteAccount(confirmEmail: String) = postJson("delete_account", JSONObject().put("confirm_email", confirmEmail)) { }

    /** "Download my data": saves the server's ZIP to [dest]. */
    suspend fun export(dest: File): File = withContext(Dispatchers.IO) {
        val conn = open("export", "GET", readTimeoutMs = 180_000)
        try {
            val code = conn.responseCode
            if (code !in 200..299) readJson(conn) // throws with the server's message
            conn.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
            dest
        } catch (e: IOException) {
            throw CloudException("No connection to the server: ${e.message}", retryable = true)
        } finally {
            conn.disconnect()
        }
    }

    private fun account(a: JSONObject) = AccountInfo(
        email = a.optString("email"),
        files = a.optInt("files"),
        bytes = a.optLong("bytes"),
        quotaBytes = a.optLong("quota_bytes"),
        retentionDays = a.optInt("retention_days"),
    )

    private suspend fun <T> postJson(action: String, body: JSONObject, auth: Boolean = true, parse: (JSONObject) -> T): T =
        withContext(Dispatchers.IO) {
            val conn = open(action, "POST", auth = auth)
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                parse(readJson(conn))
            } catch (e: IOException) {
                throw CloudException("No connection to the server: ${e.message}", retryable = true)
            } finally {
                conn.disconnect()
            }
        }

    suspend fun ping(): ServerInfo = call("ping", "GET") { json ->
        ServerInfo(json.optBoolean("analysis_enabled"), json.optString("model").takeIf { it.isNotEmpty() && it != "null" })
    }

    /** Uploads [file] gzip-compressed; returns the server's upload id. */
    suspend fun upload(file: File, kind: String, cacheDir: File, meta: JSONObject? = null): Int = withContext(Dispatchers.IO) {
        val gz = File(cacheDir, "upload_${System.nanoTime()}.gz")
        try {
            GZIPOutputStream(gz.outputStream().buffered()).use { out -> file.inputStream().use { it.copyTo(out) } }
            val boundary = "----dashwise" + UUID.randomUUID().toString().replace("-", "")
            fun field(name: String, value: String) =
                "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray()
            val head = buildList {
                add(field("kind", kind))
                add(field("name", file.name))
                add(field("gzip", "1"))
                meta?.let { add(field("meta", it.toString())) }
                add(
                    ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${file.name}.gz\"\r\n" +
                        "Content-Type: application/gzip\r\n\r\n").toByteArray(),
                )
            }
            val tail = "\r\n--$boundary--\r\n".toByteArray()
            val length = head.sumOf { it.size.toLong() } + gz.length() + tail.size

            val conn = open("upload", "POST", readTimeoutMs = 180_000)
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.setFixedLengthStreamingMode(length)
            try {
                conn.outputStream.use { out ->
                    head.forEach { out.write(it) }
                    gz.inputStream().use { it.copyTo(out) }
                    out.write(tail)
                }
                readJson(conn).getJSONObject("upload").getInt("id")
            } catch (e: IOException) {
                throw CloudException("Upload interrupted: ${e.message}", retryable = true)
            } finally {
                conn.disconnect()
            }
        } finally {
            gz.delete()
        }
    }

    suspend fun analyze(uploadIds: List<Int>, question: String): Int = withContext(Dispatchers.IO) {
        val conn = open("analyze", "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json")
        try {
            val body = JSONObject().put("upload_ids", JSONArray(uploadIds)).put("question", question)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            readJson(conn).getJSONObject("analysis").getInt("id")
        } catch (e: IOException) {
            throw CloudException("No connection to your server: ${e.message}", retryable = true)
        } finally {
            conn.disconnect()
        }
    }

    suspend fun analysis(id: Int): RemoteAnalysis = call("analysis", "GET", "&id=$id") { json ->
        val a = json.getJSONObject("analysis")
        val notes = a.optJSONArray("notes")?.let { arr -> List(arr.length()) { arr.optString(it) } }.orEmpty()
        RemoteAnalysis(
            id = a.getInt("id"),
            status = a.getString("status"),
            result = a.optStringOrNull("result"),
            notes = notes,
            error = a.optStringOrNull("error"),
            model = a.optStringOrNull("model"),
            inputTokens = if (a.isNull("input_tokens")) null else a.optInt("input_tokens"),
            outputTokens = if (a.isNull("output_tokens")) null else a.optInt("output_tokens"),
        )
    }

    private suspend fun <T> call(action: String, method: String, query: String = "", auth: Boolean = true, parse: (JSONObject) -> T): T =
        withContext(Dispatchers.IO) {
            val conn = open(action, method, query = query, auth = auth)
            try {
                parse(readJson(conn))
            } catch (e: IOException) {
                throw CloudException("No connection to your server: ${e.message}", retryable = true)
            } finally {
                conn.disconnect()
            }
        }

    private fun open(action: String, method: String, query: String = "", readTimeoutMs: Int = 60_000, auth: Boolean = true): HttpURLConnection {
        val cfg = config()
        if (!cfg.hasUrl) throw CloudException("Fill in the server address first.")
        if (auth && !cfg.isComplete) throw CloudException("Sign in with Google first.", httpCode = 401)
        val url = URL(cfg.endpoint + "?action=" + URLEncoder.encode(action, "UTF-8") + query)
        return (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = readTimeoutMs
            if (auth) setRequestProperty("X-App-Token", CloudConfig.normalizeToken(cfg.token))
            setRequestProperty("Accept", "application/json")
        }
    }

    private fun readJson(conn: HttpURLConnection): JSONObject {
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw CloudException("Server answered HTTP $code without JSON. Check the address.", retryable = code >= 500, httpCode = code)
        }
        if (!json.optBoolean("ok", false)) {
            // 429 (too many requests) and 5xx are temporary: the queue tries again later.
            throw CloudException(json.optString("error", "HTTP $code"), retryable = code >= 500 || code == 429, httpCode = code)
        }
        return json
    }

    private fun JSONObject.optStringOrNull(key: String): String? = if (isNull(key)) null else optString(key)
}
