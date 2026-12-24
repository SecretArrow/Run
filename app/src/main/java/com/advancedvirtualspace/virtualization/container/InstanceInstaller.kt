package com.advancedvirtualspace.virtualization.container

import android.os.Build
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.core.util.PathGuard
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Copies APK sets into an instance tree and extracts the native libraries the
 * host process can actually load.
 *
 * Every write is staged through a `.tmp` sibling, fsynced and renamed into
 * place, so an interrupted install never leaves a truncated file behind; a
 * failed rename falls back to delete-then-rename for upgrades over a live
 * destination. Sources are only ever read. Zip entry names are resolved
 * through [PathGuard] so a hostile APK cannot place files outside the
 * instance's native directory (ZIP-SLIP).
 */
@Singleton
class InstanceInstaller @Inject constructor() {

    /**
     * Copies [baseSource] and [splitSources] to [baseDest]/[splitDests]
     * (same index = same file). Destination directories are created as
     * needed and the copy is verified byte-for-byte by length. Returns
     * false on any failure; already-copied files are not rolled back —
     * the surrounding install journal owns recovery.
     */
    fun copyApkInto(
        baseSource: File,
        splitSources: List<File>,
        baseDest: File,
        splitDests: List<File>
    ): Boolean {
        if (splitSources.size != splitDests.size) {
            EngineLog.e(
                TAG,
                "copyApkInto: ${splitSources.size} split sources but " +
                    "${splitDests.size} destinations"
            )
            return false
        }
        val pairs = mutableListOf(baseSource to baseDest)
        pairs += splitSources.mapIndexed { i, source -> source to splitDests[i] }
        for ((source, dest) in pairs) {
            if (!source.isFile) {
                EngineLog.e(TAG, "copyApkInto: missing source ${source.path}")
                return false
            }
            if (!copyFileAtomically(source, dest)) return false
        }
        EngineLog.i(
            TAG,
            "Copied ${pairs.size} APK file(s) into ${baseDest.parentFile?.name ?: baseDest.path}"
        )
        return true
    }

    /**
     * Extracts the native libraries of the best matching ABI from
     * [baseApk] + [splits] into `nativeRoot/<abi>/`.
     *
     * The ABI is chosen by device preference: the first entry of
     * [Build.SUPPORTED_ABIS] that the APK set ships libraries for. The
     * return value is that ABI, or null when there is nothing to extract
     * (no native libraries at all — callers treat that plus an empty
     * `ParsedApk.abis` as success) or when extraction is impossible (no
     * supported ABI, unreadable archive, hostile entry). Existing files of
     * the same name are overwritten, which is how upgrades refresh them.
     */
    fun extractNativeLibs(baseApk: File, splits: List<File>, nativeRoot: File): String? {
        val entriesByAbi = collectNativeEntries(baseApk, splits) ?: return null
        if (entriesByAbi.isEmpty()) {
            EngineLog.i(
                TAG,
                "No native libraries in ${splits.size + 1} APK(s); nothing to extract"
            )
            return null
        }
        val chosen = Build.SUPPORTED_ABIS.firstOrNull { entriesByAbi.containsKey(it) }
        if (chosen == null) {
            EngineLog.e(
                TAG,
                "Native libs for ${entriesByAbi.keys} match none of the device ABIs " +
                    "${Build.SUPPORTED_ABIS.toList()}"
            )
            return null
        }
        val outDir = File(nativeRoot, chosen)
        if (!outDir.isDirectory && !outDir.mkdirs()) {
            EngineLog.e(TAG, "extractNativeLibs: cannot create $outDir")
            return null
        }
        var extracted = 0
        for ((apkFile, entries) in entriesByAbi[chosen].orEmpty().groupBy { it.apk }) {
            try {
                ZipFile(apkFile).use { zip ->
                    for (entry in entries) {
                        val zipEntry = zip.getEntry(entry.name)
                        if (zipEntry == null || !extractOne(zip, zipEntry, nativeRoot)) {
                            return null
                        }
                        extracted++
                    }
                }
            } catch (t: Throwable) {
                EngineLog.e(TAG, "extractNativeLibs: failed reading $apkFile", t)
                return null
            }
        }
        EngineLog.i(TAG, "Extracted $extracted native librar(y/ies) for $chosen into $outDir")
        return chosen
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Staged copy: write `<dest>.tmp` in the destination directory, fsync,
     * verify the length, then rename over [dest] (deleting an existing dest
     * first if the rename is refused). The source is never modified.
     */
    private fun copyFileAtomically(source: File, dest: File): Boolean {
        val parent = dest.parentFile
        if (parent == null || (!parent.isDirectory && !parent.mkdirs())) {
            EngineLog.e(TAG, "copyFileAtomically: cannot create directory for $dest")
            return false
        }
        val tmp = File(parent, dest.name + ".tmp")
        try {
            source.inputStream().use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output, IO_BUFFER_BYTES)
                    output.flush()
                    output.fd.sync()
                }
            }
            if (tmp.length() != source.length()) {
                EngineLog.e(
                    TAG,
                    "copyFileAtomically: length mismatch for ${source.path} " +
                        "(${source.length()}) -> ${tmp.path} (${tmp.length()})"
                )
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(dest)) {
                // Some filesystems refuse a rename over an existing file
                // (the upgrade path): drop the old one, then retry.
                if (dest.exists() && !dest.delete()) {
                    EngineLog.e(TAG, "copyFileAtomically: cannot replace ${dest.path}")
                    tmp.delete()
                    return false
                }
                if (!tmp.renameTo(dest)) {
                    EngineLog.e(
                        TAG,
                        "copyFileAtomically: rename failed: ${tmp.path} -> ${dest.path}"
                    )
                    tmp.delete()
                    return false
                }
            }
            return true
        } catch (t: Throwable) {
            EngineLog.e(TAG, "copyFileAtomically: ${source.path} -> ${dest.path}", t)
            tmp.delete()
            return false
        }
    }

    /** One native-lib zip member (ABI + file name), remembered with its file. */
    private class NativeEntry(val apk: File, val name: String)

    /**
     * Groups the native-lib entries of the whole APK set per ABI. A null
     * return means an archive could not be read at all (an extraction
     * failure); an empty map means the app genuinely has no native code.
     */
    private fun collectNativeEntries(
        baseApk: File,
        splits: List<File>
    ): Map<String, List<NativeEntry>>? {
        val byAbi = LinkedHashMap<String, MutableList<NativeEntry>>()
        for (apk in listOf(baseApk) + splits) {
            if (!apk.isFile) {
                EngineLog.e(TAG, "collectNativeEntries: missing APK ${apk.path}")
                return null
            }
            try {
                ZipFile(apk).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val parts = entry.name.split('/')
                        if (parts.size == 3 && parts[0] == "lib" &&
                            parts[1].isNotBlank() && parts[2].endsWith(".so")
                        ) {
                            byAbi.getOrPut(parts[1]) { mutableListOf() }
                                .add(NativeEntry(apk, entry.name))
                        }
                    }
                }
            } catch (t: Throwable) {
                EngineLog.e(TAG, "collectNativeEntries: cannot read $apk", t)
                return null
            }
        }
        return byAbi
    }

    /**
     * Extracts a single entry into `nativeRoot/<abi>/<soname>` (the zip
     * `lib/` prefix is stripped). ZIP-SLIP guarded: the name may not
     * contain ".." nor start with "/", and the resolved target must stay
     * inside [nativeRoot] (canonical path check via [PathGuard]). The file
     * is written through a `.tmp` sibling, length-verified against the zip
     * entry, then made rw-r--r-x so the app process can load it.
     */
    private fun extractOne(zip: ZipFile, entry: ZipEntry, nativeRoot: File): Boolean {
        val entryName = entry.name
        if (entryName.contains("..") || entryName.startsWith("/")) {
            EngineLog.e(TAG, "extractOne: refusing suspicious zip entry: $entryName")
            return false
        }
        val target = try {
            PathGuard.resolveInside(nativeRoot, entryName.removePrefix(LIB_DIR_PREFIX))
        } catch (t: Throwable) {
            EngineLog.e(TAG, "extractOne: entry escapes native root: $entryName", t)
            return false
        }
        val parent = target.parentFile
        if (parent == null || (!parent.isDirectory && !parent.mkdirs())) {
            EngineLog.e(TAG, "extractOne: cannot create directory for $target")
            return false
        }
        val tmp = File(parent, target.name + ".tmp")
        try {
            zip.getInputStream(entry).use { input ->
                FileOutputStream(tmp).use { output ->
                    input.copyTo(output, IO_BUFFER_BYTES)
                    output.flush()
                    output.fd.sync()
                }
            }
            if (tmp.length() != entry.size) {
                EngineLog.e(
                    TAG,
                    "extractOne: size mismatch for $entryName: " +
                        "${tmp.length()} != ${entry.size}"
                )
                tmp.delete()
                return false
            }
            if (!tmp.renameTo(target)) {
                if (target.exists() && !target.delete()) {
                    EngineLog.e(TAG, "extractOne: cannot replace ${target.path}")
                    tmp.delete()
                    return false
                }
                if (!tmp.renameTo(target)) {
                    EngineLog.e(
                        TAG,
                        "extractOne: rename failed: ${tmp.path} -> ${target.path}"
                    )
                    tmp.delete()
                    return false
                }
            }
            // rw-r--r-x: readable and executable by any process, writable
            // only by the owner — what a native lib directory entry needs.
            target.setReadable(true, false)
            target.setExecutable(true, false)
            return true
        } catch (t: Throwable) {
            EngineLog.e(TAG, "extractOne: extraction failed for $entryName", t)
            tmp.delete()
            return false
        }
    }
}

private const val TAG = "InstanceInstaller"
private const val IO_BUFFER_BYTES = 64 * 1024
private const val LIB_DIR_PREFIX = "lib/"
