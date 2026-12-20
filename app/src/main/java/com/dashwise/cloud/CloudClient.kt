package com.dashwise.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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

private const val UNEXPECTED = "Unexpected answer from the server. Is the server up to date?"

/** Why a connection failed, in words. Android's own message names the server's address, which is never shown or logged. */
internal fun reason(e: IOException): String = when (e) {
    is java.net.UnknownHostException -> "no internet, or the server can't be found"
    is java.net.SocketTimeoutException -> "no answer in time"
    is java.net.ConnectException -> "the server can't be reached"
    is javax.net.ssl.SSLException -> "no secure connection"
    else -> "the connection broke (${e.javaClass.simpleName})"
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
            throw CloudException("No connection to the server: ${reason(e)}", retryable = true)
        } catch (e: JSONException) {
            throw CloudException(UNEXPECTED)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Compatibility reports and deep-scan chunks: no sign-in, authorised with the build's
     * contribution token in X-App-Token. Returns the server's answer.
     */
    suspend fun postContribution(action: String, body: JSONObject, token: String): JSONObject =
        withContext(Dispatchers.IO) {
            val conn = open(action, "POST", auth = false)
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("X-App-Token", token)
            try {
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                readJson(conn)
            } catch (e: IOException) {
                throw CloudException("No connection to the server: ${reason(e)}", retryable = true)
            } catch (e: JSONException) {
                throw CloudException(UNEXPECTED)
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
                throw CloudException("No connection to the server: ${reason(e)}", retryable = true)
            } catch (e: JSONException) {
                throw CloudException(UNEXPECTED)
            } finally {
                conn.disconnect()
            }
        }

    /**
     * Feedback (idea / problem / question / other). Always anonymous: sent without the device key,
     * so it is never linked to an account. [log] is an already scrubbed debug log, or null.
     */
    suspend fun sendFeedback(kind: String, message: String, contact: String?, log: String?, appVersion: String, android: String): Int =
        postJson(
            "feedback",
            JSONObject()
                .put("kind", kind).put("message", message)
                .put("contact", contact ?: "").put("log", log ?: "")
                .put("app_version", appVersion).put("android", android),
            auth = false,
        ) { it.optInt("id") }

    /**
     * Community decodes. Anonymous like feedback: no device key, only a random install id (so one
     * phone counts once), the car family hash and the decodes themselves.
     */
    suspend fun shareDecodes(family: String, label: String, installId: String, decodes: List<com.dashwise.community.Community.Decode>): Int =
        postJson(
            "community_share",
            JSONObject().put("family", family).put("label", label).put("contributor", installId)
                .put("decodes", org.json.JSONArray(decodes.map { it.toJson() })),
            auth = false,
        ) { it.optInt("stored") }

    /** The published DID profile for one make (public, no token): the raw JSON. */
    suspend fun brandProfile(brand: String): JSONObject =
        call("profiles", "GET", "&brand=" + java.net.URLEncoder.encode(brand, "UTF-8"), auth = false) { it }

    suspend fun communityDecodes(family: String): List<com.dashwise.community.Community.Decode> =
        call("community_list", "GET", "&family=" + java.net.URLEncoder.encode(family, "UTF-8"), auth = false) {
            com.dashwise.community.Community.parseList(it)
        }

    /** Newest app build on the server if it is newer than [currentCode], else null. Sends only the build number. */
    suspend fun updateCheck(currentCode: Int): com.dashwise.update.Release? =
        call("update_check", "GET", "&code=$currentCode", auth = false) { com.dashwise.update.Release.parse(it) }

    /**
     * Downloads build [code] into [dest], continuing a partial file (HTTP Range) when the server
     * allows it. [onProgress] gets the bytes on disk so far. Returns when the server closed the
     * stream; the caller checks size and checksum.
     */
    suspend fun downloadUpdate(code: Int, dest: File, total: Long, onProgress: (Long) -> Unit) = withContext(Dispatchers.IO) {
        val have = if (dest.exists()) dest.length() else 0L
        if (total > 0 && have >= total) return@withContext
        val conn = open("update_download", "GET", "&code=$code", readTimeoutMs = 60_000, auth = false)
        try {
            if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
            val status = conn.responseCode
            if (status == 416) {
                // The part on disk doesn't fit the file on the server any more: start over next attempt.
                dest.delete()
                throw CloudException("Download restarted.", retryable = true)
            }
            if (status !in 200..299) {
                readJson(conn) // throws with the server's own message
                throw CloudException("HTTP $status")
            }
            val append = status == 206 && have > 0 // 200 = the server sent the whole file again
            var done = if (append) have else 0L
            conn.inputStream.use { input ->
                java.io.FileOutputStream(dest, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        ensureActive() // job stopped by Android: keep the part, continue next time
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0 && done > total) throw CloudException("The download is bigger than announced.")
                        if (done - lastReport > 256 * 1024) { onProgress(done); lastReport = done }
                    }
                }
            }
            onProgress(done)
        } catch (e: IOException) {
            throw CloudException("Download interrupted: ${reason(e)}", retryable = true)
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
            try {
                GZIPOutputStream(gz.outputStream().buffered()).use { out -> file.inputStream().use { it.copyTo(out) } }
            } catch (e: IOException) {
                throw CloudException("Could not read ${file.name}: ${e.message}") // deleted meanwhile, disk full …
            }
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
                throw CloudException("Upload interrupted: ${reason(e)}", retryable = true)
            } catch (e: JSONException) {
                throw CloudException(UNEXPECTED)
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
            throw CloudException("No connection to your server: ${reason(e)}", retryable = true)
        } catch (e: JSONException) {
            throw CloudException(UNEXPECTED)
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
                throw CloudException("No connection to your server: ${reason(e)}", retryable = true)
            } catch (e: JSONException) {
                throw CloudException(UNEXPECTED)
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
