package com.dashwise

import com.dashwise.ui.drive.AutoSetup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The UnknownAuto download is pinned to one release and checked by SHA-256 before it is installed. */
class UnknownAutoPinTest {

    @Test
    fun sha256MatchesKnownVectors() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", AutoSetup.sha256(ByteArray(0)))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AutoSetup.sha256("abc".toByteArray()))
    }

    @Test
    fun aChangedFileDoesNotMatch() {
        val a = ByteArray(1000) { it.toByte() }
        val b = a.copyOf().also { it[500] = (it[500] + 1).toByte() }
        assertNotEquals(AutoSetup.sha256(a), AutoSetup.sha256(b))
    }

    @Test
    fun downloadIsPinnedAndHttps() {
        assertTrue(AutoSetup.UNKNOWN_AUTO_APK.startsWith("https://github.com/GitMag/UnknownAuto/releases/download/v"))
        assertTrue(!AutoSetup.UNKNOWN_AUTO_APK.contains("latest"))
        assertTrue(AutoSetup.UNKNOWN_AUTO_SHA256.matches(Regex("[0-9a-f]{64}")))
    }
}
