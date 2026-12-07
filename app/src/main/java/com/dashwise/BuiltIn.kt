package com.dashwise

/**
 * The server address and contribution token baked in at build time (from local.properties).
 * They are stored mixed with a per-build key (see obscure() in app/build.gradle.kts) so they don't
 * show up as plain text in the APK. Decoded once, on first use. Empty in builds without a server.
 */
object BuiltIn {
    val serverUrl: String by lazy { reveal(BuildConfig.S1, BuildConfig.S2) }
    val contribToken: String by lazy { reveal(BuildConfig.T1, BuildConfig.T2) }

    internal fun reveal(data: IntArray, key: IntArray): String {
        if (data.isEmpty() || key.isEmpty()) return ""
        val out = ByteArray(data.size) { i -> (data[i] xor key[i % key.size] xor ((i * 131 + 7) and 0xFF)).toByte() }
        return String(out, Charsets.UTF_8)
    }
}
