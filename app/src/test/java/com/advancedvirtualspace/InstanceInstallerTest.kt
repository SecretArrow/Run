package com.advancedvirtualspace

import android.os.Build
import com.advancedvirtualspace.virtualization.container.InstanceInstaller
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Unit tests for [InstanceInstaller]: native-lib extraction with ABI
 * selection, ZIP-SLIP defence and staged APK copies.
 *
 * Robolectric is required because extractNativeLibs reads
 * android.os.Build.SUPPORTED_ABIS directly. The archives are built to ship
 * libraries for every ABI the (Robolectric) device reports plus the common
 * fixed set, so the test passes whatever SUPPORTED_ABIS contains.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstanceInstallerTest {

    private val installer = InstanceInstaller()

    @get:Rule
    val folder = TemporaryFolder()

    private fun buildZip(target: File, entries: List<Pair<String, ByteArray>>): File {
        ZipOutputStream(FileOutputStream(target)).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content)
                zos.closeEntry()
            }
        }
        return target
    }

    /** All ABIs any test archive ships libraries for (covers SUPPORTED_ABIS). */
    private fun allDeviceAbis(): List<String> =
        (listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "armeabi", "mips", "mips64", "riscv64") +
            Build.SUPPORTED_ABIS.orEmpty().toList()).distinct()

    // ------------------------------------------------------------------
    // extractNativeLibs — ABI selection
    // ------------------------------------------------------------------

    @Test
    fun extractNativeLibsPicksFirstSupportedDeviceAbi() {
        assumeTrue(Build.SUPPORTED_ABIS.isNotEmpty())
        val abis = allDeviceAbis()
        val apk = buildZip(
            File(folder.newFolder("apk"), "base.apk"),
            abis.map { "lib/$it/libtest.so" to "so-for-$it".toByteArray() }
        )
        val nativeRoot = File(folder.newFolder("inst"), "native")

        val chosen = installer.extractNativeLibs(apk, emptyList(), nativeRoot)

        assertNotNull(chosen)
        assertEquals(Build.SUPPORTED_ABIS.first(), chosen)
        val so = File(nativeRoot, "$chosen/libtest.so")
        assertTrue(so.isFile)
        assertEquals("so-for-$chosen", so.readText())
    }

    @Test
    fun extractNativeLibsReturnsNullWhenNoNativeLibraries() {
        val apk = buildZip(
            folder.newFile("pure.apk"),
            listOf("classes.dex" to "dex-bytes".toByteArray())
        )
        val nativeRoot = File(folder.newFolder("inst"), "native")
        assertNull(installer.extractNativeLibs(apk, emptyList(), nativeRoot))
    }

    @Test
    fun extractNativeLibsReturnsNullWhenApkMissing() {
        val nativeRoot = File(folder.newFolder("inst"), "native")
        assertNull(
            installer.extractNativeLibs(File(folder.root, "missing.apk"), emptyList(), nativeRoot)
        )
    }

    // ------------------------------------------------------------------
    // extractNativeLibs — ZIP-SLIP
    // ------------------------------------------------------------------

    @Test
    fun extractNativeLibsRejectsArchiveWithOnlyZipSlipEntry() {
        // "lib/../../evil.so" is grouped under the bogus ABI ".." by
        // collectNativeEntries, which no device supports — extraction fails
        // (null) and nothing is written outside the native root.
        val apk = buildZip(
            folder.newFile("evil.apk"),
            listOf("lib/../../evil.so" to "evil".toByteArray())
        )
        val instDir = folder.newFolder("inst")
        val nativeRoot = File(instDir, "native")

        val result = installer.extractNativeLibs(apk, emptyList(), nativeRoot)

        assertNull(result)
        assertFalse(File(instDir, "evil.so").exists()) // nativeRoot/lib/../.. resolves here
        assertFalse(File(nativeRoot, "lib").exists())
    }

    @Test
    fun extractNativeLibsIgnoresAbsoluteEntryNames() {
        // "/data/evil.so" is not a lib/<abi>/*.so member — it is not even
        // collected; the archive simply has no native libraries (null result).
        val apk = buildZip(
            folder.newFile("absolute.apk"),
            listOf("/data/evil.so" to "evil".toByteArray())
        )
        val nativeRoot = File(folder.newFolder("inst"), "native")

        assertNull(installer.extractNativeLibs(apk, emptyList(), nativeRoot))
        assertEquals(0, nativeRoot.listFiles()?.size ?: 0)
        assertFalse(File("/data/evil.so").exists())
    }

    @Test
    fun extractNativeLibsMixedArchiveExtractsOnlySafeEntries() {
        assumeTrue(Build.SUPPORTED_ABIS.isNotEmpty())
        val safe = allDeviceAbis().map { "lib/$it/libgood.so" to "good-$it".toByteArray() }
        val hostile = listOf(
            "lib/../../evil.so" to "evil".toByteArray(),
            "/data/evil.so" to "evil".toByteArray()
        )
        val apk = buildZip(folder.newFile("mixed.apk"), safe + hostile)
        val instDir = folder.newFolder("inst")
        val nativeRoot = File(instDir, "native")

        val chosen = installer.extractNativeLibs(apk, emptyList(), nativeRoot)

        assertNotNull(chosen)
        val so = File(nativeRoot, "$chosen/libgood.so")
        assertTrue(so.isFile)
        assertEquals("good-$chosen", so.readText())
        // the hostile entries never materialise anywhere
        assertFalse(File(instDir, "evil.so").exists())
        assertFalse(File("/data/evil.so").exists())
    }

    // ------------------------------------------------------------------
    // copyApkInto
    // ------------------------------------------------------------------

    @Test
    fun copyApkIntoCopiesBaseAndSplitsByteIdentical() {
        val srcDir = folder.newFolder("src")
        val base = File(srcDir, "base.apk").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        val split = File(srcDir, "split_config.arm64_v8a.apk")
            .apply { writeBytes(byteArrayOf(9, 8, 7)) }
        val apkDest = File(folder.newFolder("dst"), "apk")
        val baseDest = File(apkDest, "base.apk")
        val splitDest = File(apkDest, "split_config.arm64_v8a.apk")

        assertTrue(installer.copyApkInto(base, listOf(split), baseDest, listOf(splitDest)))

        assertArrayEquals(base.readBytes(), baseDest.readBytes())
        assertArrayEquals(split.readBytes(), splitDest.readBytes())
    }

    @Test
    fun copyApkIntoRefusesMissingSource() {
        val srcDir = folder.newFolder("src")
        val base = File(srcDir, "base.apk") // never written
        val baseDest = File(File(folder.newFolder("dst"), "apk"), "base.apk")
        assertFalse(installer.copyApkInto(base, emptyList(), baseDest, emptyList()))
        assertFalse(baseDest.exists())
    }

    @Test
    fun copyApkIntoRefusesMismatchedSplitLists() {
        val srcDir = folder.newFolder("src")
        val base = File(srcDir, "base.apk").apply { writeBytes(byteArrayOf(1)) }
        val split = File(srcDir, "split.apk").apply { writeBytes(byteArrayOf(2)) }
        val baseDest = File(File(folder.newFolder("dst"), "apk"), "base.apk")
        assertFalse(installer.copyApkInto(base, listOf(split), baseDest, emptyList()))
    }

    @Test
    fun copyApkIntoOverwritesExistingDestinationOnUpgrade() {
        val srcDir = folder.newFolder("src")
        val base = File(srcDir, "base.apk").apply { writeBytes(byteArrayOf(1, 1, 1)) }
        val baseDest = File(File(folder.newFolder("dst"), "apk"), "base.apk")

        assertTrue(installer.copyApkInto(base, emptyList(), baseDest, emptyList()))
        assertArrayEquals(byteArrayOf(1, 1, 1), baseDest.readBytes())

        // upgrade: the source changes, the copy over the live destination succeeds
        base.writeBytes(byteArrayOf(2, 2, 2, 2, 2))
        assertTrue(installer.copyApkInto(base, emptyList(), baseDest, emptyList()))
        assertArrayEquals(byteArrayOf(2, 2, 2, 2, 2), baseDest.readBytes())
    }
}
