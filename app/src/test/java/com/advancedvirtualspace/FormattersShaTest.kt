package com.advancedvirtualspace

import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.core.util.Sha256
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Calendar
import java.util.TimeZone

/**
 * Unit tests for [Formatters] and [Sha256].
 */
class FormattersShaTest {

    @get:Rule
    val folder = TemporaryFolder()

    // ------------------------------------------------------------------
    // Formatters.bytes
    // ------------------------------------------------------------------

    @Test
    fun bytesFormattingThresholds() {
        assertEquals("0 B", Formatters.bytes(0))
        assertEquals("512 B", Formatters.bytes(512))
        assertEquals("1023 B", Formatters.bytes(1023))
        assertEquals("2.0 KB", Formatters.bytes(2048))
        assertEquals("5.0 MB", Formatters.bytes(5L * 1024 * 1024))
        assertEquals("2.00 GB", Formatters.bytes(2L * 1024 * 1024 * 1024))
        assertEquals("?", Formatters.bytes(-1))
    }

    @Test
    fun percentClampsOutsideZeroAndOne() {
        assertEquals("0%", Formatters.percent(-0.5f))
        assertEquals("0%", Formatters.percent(0f))
        assertEquals("50%", Formatters.percent(0.5f))
        assertEquals("100%", Formatters.percent(1f))
        assertEquals("100%", Formatters.percent(1.5f))
    }

    @Test
    fun relativeTimeBuckets() {
        val now = 1_700_000_000_000L
        assertEquals("just now", Formatters.relativeTime(now - 30_000, now))   // < 1 min
        assertEquals("just now", Formatters.relativeTime(now + 5_000, now))    // future
        assertEquals("5 min ago", Formatters.relativeTime(now - 5L * 60_000, now))
        assertEquals("2 h ago", Formatters.relativeTime(now - 2L * 3600_000, now))
        assertEquals("3 d ago", Formatters.relativeTime(now - 3L * 24 * 3600_000, now))
    }

    @Test
    fun relativeTimeFallsBackToDateBeyondOneWeek() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val then = Date0(2020, Calendar.JANUARY, 15, 12, 0, 0)
        val now = then + 30L * 24 * 3600_000
        // MEDIUM US date-only format is deterministic in the UTC zone
        assertEquals("Jan 15, 2020", Formatters.relativeTime(then, now))
    }

    @Test
    fun releaseApkFileNameExactFormat() {
        assertEquals(
            "Run_2.0.0_arm64-v8a.apk",
            Formatters.releaseApkFileName("Run", "2.0.0", "arm64-v8a")
        )
    }

    // ------------------------------------------------------------------
    // Sha256
    // ------------------------------------------------------------------

    @Test
    fun sha256StandardAbcVector() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.ofStream("abc".byteInputStream())
        )
    }

    @Test
    fun sha256OfBytesHexEncodesARawDigest() {
        // ofBytes hex-encodes a digest — it is not a hash function.
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("abc".toByteArray())
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.ofBytes(digest)
        )
    }

    @Test
    fun sha256OfStreamEqualsOfFileForTempFile() {
        val f = folder.newFile("data.bin")
        val bytes = ByteArray(100_000) { (it % 251).toByte() }
        f.writeBytes(bytes)
        assertEquals(Sha256.ofFile(f), Sha256.ofStream(f.inputStream()))
        val expectedDigest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        assertEquals(Sha256.ofBytes(expectedDigest), Sha256.ofFile(f))
    }

    private fun Date0(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
        java.util.Date.UTC(year - 1900, month, day, hour, minute, second)
}
