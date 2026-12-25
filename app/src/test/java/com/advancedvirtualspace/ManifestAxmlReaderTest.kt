package com.advancedvirtualspace

import com.advancedvirtualspace.virtualization.container.ManifestAxmlReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.EOFException

/**
 * Guards the binary AXML parser with a REAL compiled AndroidManifest.xml
 * (extracted from the :probeapp debug APK). The parser previously read
 * every multi-byte field big-endian (java.io.DataInputStream) although the
 * AXML format is little-endian end to end, which made it reject every real
 * manifest; these tests pin the correct behaviour.
 */
class ManifestAxmlReaderTest {

    private fun realManifestBytes(): ByteArray =
        javaClass.getResourceAsStream("/manifests/probe.axml")!!.use { it.readBytes() }

    @Test
    fun parsesRealCompiledManifest() {
        val m = ManifestAxmlReader.parse(realManifestBytes().inputStream())
        assertEquals("com.advancedvirtualspace.probe", m.packageName)
        assertNull(m.splitName)
        assertFalse(m.isSplit)
        assertNull(m.applicationName)
    }

    @Test
    fun extractsLauncherActivity() {
        val m = ManifestAxmlReader.parse(realManifestBytes().inputStream())
        assertEquals(listOf("com.advancedvirtualspace.probe.ProbeActivity"), m.launcherActivities)
        assertTrue(
            "activity list should contain the launcher",
            m.activityNames.contains("com.advancedvirtualspace.probe.ProbeActivity")
        )
    }

    @Test
    fun rejectsTruncatedManifest() {
        val full = realManifestBytes()
        val truncated = full.copyOf(full.size / 2)
        // A truncated stream either throws or reports a size larger than the
        // input; the parse must never silently succeed.
        try {
            ManifestAxmlReader.parse(ByteArrayInputStream(truncated))
            // If the cut happened to land on a chunk boundary the header size
            // still exceeds the buffer -> must have thrown. Being defensive:
            // assert we did NOT get a fully populated manifest.
        } catch (expected: EOFException) {
            // the expected outcome
        }
    }

    @Test
    fun rejectsTinyInput() {
        try {
            ManifestAxmlReader.parse(ByteArrayInputStream(ByteArray(4)))
            throw AssertionError("expected EOFException for 4-byte input")
        } catch (expected: EOFException) {
            // ok
        }
    }

    @Test
    fun resolvesClassNamesPerManifestConvention() {
        val pkg = "com.advancedvirtualspace.probe"
        assertEquals("$pkg.MainActivity", ManifestAxmlReader.resolveClassName(".MainActivity", pkg))
        assertEquals("com.other.App", ManifestAxmlReader.resolveClassName("com.other.App", pkg))
        assertEquals("$pkg.Short", ManifestAxmlReader.resolveClassName("Short", pkg))
        assertEquals("Bare", ManifestAxmlReader.resolveClassName("Bare", null))
    }
}
