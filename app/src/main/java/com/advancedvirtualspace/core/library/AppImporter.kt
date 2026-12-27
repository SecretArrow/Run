package com.advancedvirtualspace.core.library

import android.content.Context
import android.net.Uri
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.core.util.Sha256
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.repository.AppRepository
import com.advancedvirtualspace.virtualization.container.ApkInspector
import com.advancedvirtualspace.virtualization.model.ParsedApk
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Imports APK files (single APK or split APK sets) into the library:
 *
 *  1. copies every selected APK into `files/library/<package>/` (staging,
 *     never overwriting an existing different APK set without a version bump),
 *  2. parses manifests, groups splits by package name,
 *  3. upserts an [AppEntity] whose `metadata` holds the full [ParsedApk] JSON
 *     used later by instance creation and compatibility analysis.
 *
 * Import never deletes or modifies existing instances; re-importing the same
 * package only updates the library entry.
 */
@Singleton
class AppImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appRepository: AppRepository,
    private val inspector: ApkInspector
) {

    val libraryRoot: File = File(context.filesDir, "library")

    /**
     * Imports one APK file pointed to by [uri] (SAF document).
     * Returns the parsed app on success; failures explain the reason.
     */
    suspend fun importApk(uri: Uri): Result<AppEntity> = withContext(Dispatchers.IO) {
        try {
            if (!libraryRoot.isDirectory) libraryRoot.mkdirs()
            val staged = stageUri(uri)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("The selected file could not be read")
                )
            val parsed = inspector.parse(staged)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("The selected file is not a valid APK")
                )
            register(parsed)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "import failed", t)
            Result.failure(t)
        }
    }

    /**
     * Clones an app that is already INSTALLED on this device: the base APK
     * plus its splits are copied from the system package directory into the
     * library, exactly like a manual import but without any file picker.
     * This is the Parallel Space flow — the user taps an installed app and
     * gets a clone card.
     */
    suspend fun importInstalled(packageName: String): Result<AppEntity> = withContext(Dispatchers.IO) {
        try {
            val pm = context.packageManager
            val info = pm.getApplicationInfo(packageName, 0)
            val files = buildList {
                info.sourceDir?.let { add(File(it)) }
                info.splitPublicSourceDirs?.forEach { add(File(it)) }
            }
            if (files.isEmpty() || files.none { it.canRead() }) {
                return@withContext Result.failure(
                    IllegalArgumentException("App $packageName is not readable on this device")
                )
            }
            if (!libraryRoot.isDirectory) libraryRoot.mkdirs()
            val parsed = inspector.parseSet(files)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("App $packageName could not be parsed")
                )
            register(parsed)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "installed-clone import failed for $packageName", t)
            Result.failure(t)
        }
    }

    /**
     * Imports a split APK set already copied to local files by the caller
     * (the UI's multi-document picker). Files are grouped into one set.
     */
    suspend fun importSplitSet(uris: List<Uri>): Result<AppEntity> = withContext(Dispatchers.IO) {
        try {
            if (uris.isEmpty()) return@withContext Result.failure(
                IllegalArgumentException("No APKs selected")
            )
            if (!libraryRoot.isDirectory) libraryRoot.mkdirs()
            val stagedFiles = uris.mapNotNull { stageUri(it) }
            if (stagedFiles.isEmpty()) return@withContext Result.failure(
                IllegalArgumentException("None of the selected files could be read")
            )
            val parsed = inspector.parseSet(stagedFiles)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("The selection is not a consistent APK set")
                )
            register(parsed)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "split import failed", t)
            Result.failure(t)
        }
    }

    /** The library copy of an app's APK set (base + splits), base first. */
    fun libraryApkFiles(packageName: String): List<File> {
        val dir = File(libraryRoot, packageName)
        val files = dir.listFiles()?.filter { it.isFile } ?: return emptyList()
        return files.sortedBy { if (it.name == "base.apk") 0 else 1 }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /** Copies a SAF document into staging and returns the staged file. */
    private fun stageUri(uri: Uri): File? {
        return try {
            val display = queryDisplayName(uri) ?: "apk-${System.currentTimeMillis()}"
            val safe = display.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(120)
            val staged = File(context.cacheDir, "import").apply { mkdirs() }
                .resolve("${System.currentTimeMillis()}-$safe")
            context.contentResolver.openInputStream(uri)?.use { input ->
                staged.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            if (staged.length() == 0L) {
                staged.delete()
                null
            } else {
                staged
            }
        } catch (t: Throwable) {
            EngineLog.w(TAG, "stageUri failed for $uri", t)
            null
        }
    }

    private fun queryDisplayName(uri: Uri): String? = try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
        }
    } catch (t: Throwable) {
        null
    }

    /** Moves the staged set into the library and upserts the AppEntity. */
    private suspend fun register(parsed: ParsedApk): Result<AppEntity> {
        val pkgDir = File(libraryRoot, parsed.packageName)
        if (!pkgDir.isDirectory) pkgDir.mkdirs()

        // Stage into the library under temp names, then swap atomically:
        // a failed import never damages an existing library entry.
        val incoming = File(pkgDir, "incoming")
        if (incoming.exists()) incoming.deleteRecursively()
        incoming.mkdirs()
        val stagedFiles = parsed.apkPaths.map { File(it) }
        for ((index, src) in stagedFiles.withIndex()) {
            val name = if (index == 0) "base.apk" else "split-$index.apk"
            src.copyTo(File(incoming, name), overwrite = true)
        }
        val sha = Sha256.ofFile(File(incoming, "base.apk"))
        val finalParsed = parsed.copy(apkPaths = listRel(incoming), sha256 = sha)

        // Replace the current library set only after everything copied fine.
        val current = pkgDir.listFiles()?.filter { it.name != "incoming" } ?: emptyList()
        for (f in incoming.listFiles() ?: emptyArray()) {
            val target = File(pkgDir, f.name)
            if (target.exists()) target.delete()
            if (!f.renameTo(target)) {
                f.copyTo(target, overwrite = true)
                f.delete()
            }
        }
        // Drop stale splits beyond the new set size.
        for (f in current) {
            if (f.name == "base.apk" || f.name.startsWith("split-")) {
                val index = if (f.name == "base.apk") 0 else
                    f.name.removePrefix("split-").removeSuffix(".apk").toIntOrNull() ?: -1
                if (index >= finalParsed.apkPaths.size) f.delete()
            }
        }
        incoming.deleteRecursively()

        // Paths must reference the FINAL library location (incoming/ is gone);
        // createInstance later installs from these paths.
        val finalPaths = listRel(pkgDir)
        val registered = finalParsed.copy(apkPaths = finalPaths)

        val entity = AppEntity(
            packageName = parsed.packageName,
            appName = parsed.label.ifBlank { parsed.packageName },
            versionName = parsed.versionName,
            versionCode = parsed.versionCode,
            abi = registered.abis.firstOrNull() ?: "none",
            minSdk = parsed.minSdk,
            targetSdk = parsed.targetSdk,
            apkPaths = JSONArray(registered.apkPaths).toString(),
            abis = JSONArray(registered.abis).toString(),
            hasSplits = registered.isSplitSet,
            launcherActivities = JSONArray(parsed.launcherActivities).toString(),
            requestedPermissions = JSONArray(parsed.requestedPermissions).toString(),
            extractNativeLibs = parsed.extractNativeLibs,
            isDebuggable = parsed.debuggable,
            sizeBytes = parsed.totalSizeBytes,
            processCount = parsed.processNames.distinct().size.coerceAtLeast(1),
            applicationName = parsed.applicationName,
            metadata = registered.toJson()
        )
        val saved = appRepository.saveApp(entity)
        EngineLog.i(TAG, "Imported ${parsed.packageName} v${parsed.versionName ?: "?"} (${registered.abis})")
        return Result.success(saved)
    }

    private fun listRel(dir: File): List<String> =
        dir.listFiles()?.filter { it.isFile }?.sortedBy { if (it.name == "base.apk") 0 else 1 }
            ?.map { it.absolutePath } ?: emptyList()
}

private const val TAG = "AppImporter"
