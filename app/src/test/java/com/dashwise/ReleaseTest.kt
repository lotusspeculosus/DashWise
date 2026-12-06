package com.dashwise

import com.dashwise.update.Release
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35])
class ReleaseTest {

    private val sha = "a".repeat(64)

    private fun answer(update: String) = JSONObject("""{"ok":true,"update":$update}""")

    @Test
    fun parsesValidUpdate() {
        val r = Release.parse(answer("""{"version_code":500000,"version_name":"1.2","notes":"Fixes","size":1234,"sha256":"${sha.uppercase()}"}"""))
        assertNotNull(r)
        r!!
        assertEquals(500000, r.code)
        assertEquals("1.2", r.name)
        assertEquals("Fixes", r.notes)
        assertEquals(1234L, r.size)
        assertEquals(sha, r.sha256) // lower-cased
        assertTrue(r.newerThan(499999))
        assertFalse(r.newerThan(500000))
        assertFalse(r.newerThan(600000))
    }

    @Test
    fun noUpdateIsNull() {
        assertNull(Release.parse(JSONObject("""{"ok":true,"update":null}""")))
        assertNull(Release.parse(JSONObject("""{"ok":true}""")))
        assertNull(Release.parse(JSONObject("""{"ok":true,"update":"junk"}""")))
    }

    @Test
    fun rejectsBadFields() {
        fun u(code: String = "5", size: String = "10", s: String = "\"$sha\"") =
            Release.parse(answer("""{"version_code":$code,"size":$size,"sha256":$s}"""))
        assertNotNull(u())
        assertNull(u(code = "0"))
        assertNull(u(code = "-3"))
        assertNull(u(code = "\"abc\""))
        assertNull(u(size = "0"))
        assertNull(u(size = "-1"))
        assertNull(u(size = (Release.MAX_SIZE + 1).toString()))
        assertNull(u(s = "\"${"a".repeat(63)}\""))
        assertNull(u(s = "\"${"g".repeat(64)}\""))
        assertNull(u(s = "null"))
    }

    @Test
    fun blankNameFallsBackToCode_andLongTextIsCut() {
        val r = Release.parse(answer("""{"version_code":77,"version_name":"  ","notes":"${"x".repeat(5000)}","size":1,"sha256":"$sha"}"""))!!
        assertEquals("77", r.name)
        assertEquals(2000, r.notes.length)
    }

    @Test
    fun shaOfKnownBytes() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Release.sha256Bytes(ByteArray(0)))
        val f = java.io.File.createTempFile("rel", ".bin").apply { writeBytes("abc".toByteArray()); deleteOnExit() }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Release.sha256(f))
    }
}
