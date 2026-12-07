package com.dashwise

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuiltInTest {
    /** Same mixing as obscure() in app/build.gradle.kts. */
    private fun mix(value: String, key: IntArray): IntArray {
        val b = value.toByteArray(Charsets.UTF_8)
        return IntArray(b.size) { i -> (b[i].toInt() xor key[i % key.size] xor ((i * 131 + 7) and 0xFF)) and 0xFF }
    }

    @Test
    fun revealUndoesTheBuildMixing() {
        val key = IntArray(32) { (it * 73 + 19) and 0xFF }
        val value = "https://example.com/api/api.php – ü"
        assertEquals(value, BuiltIn.reveal(mix(value, key), key))
    }

    @Test
    fun emptyStaysEmpty() {
        assertEquals("", BuiltIn.reveal(IntArray(0), IntArray(32)))
    }

    @Test
    fun builtInValuesAreNotStoredAsText() {
        // BuildConfig must not carry the address or token as String constants any more.
        val strings = BuildConfig::class.java.fields.filter { it.type == String::class.java }.map { it.get(null) as String }
        assertTrue(strings.none { it.startsWith("http") || it.startsWith("dwc_") })
    }
}
